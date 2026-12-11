package it.farnararo.confluo.ui

import android.app.Application
import android.net.Uri
import android.util.Log
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import it.farnararo.confluo.BuildConfig
import it.farnararo.confluo.ConfluoApp
import it.farnararo.confluo.data.AppLockSettings
import it.farnararo.confluo.data.AppLockTimeout
import it.farnararo.confluo.data.IncognitoPolicy
import it.farnararo.confluo.data.IncognitoSettings
import it.farnararo.confluo.data.PushSettings
import it.farnararo.confluo.data.SttClient
import it.farnararo.confluo.data.SttSettings
import it.farnararo.confluo.data.ThemeMode
import it.farnararo.confluo.data.TimelineSession
import it.farnararo.confluo.model.AutoArchivePolicy
import it.farnararo.confluo.model.AutoArchiveRule
import it.farnararo.confluo.model.BookmarkedMessage
import it.farnararo.confluo.model.BridgeNetwork
import it.farnararo.confluo.model.ChatReminder
import it.farnararo.confluo.model.UnifiedContact
import it.farnararo.confluo.ui.contacts.ContactActions
import it.farnararo.confluo.model.RoomDraft
import it.farnararo.confluo.model.ScheduledMessage
import it.farnararo.confluo.push.ReminderWorker
import it.farnararo.confluo.push.ScheduledMessageWorker
import java.util.UUID
import it.farnararo.confluo.model.BridgeStatus
import it.farnararo.confluo.model.InitialSyncState
import it.farnararo.confluo.model.ChatMessage
import it.farnararo.confluo.model.ChatRoomSummary
import it.farnararo.confluo.model.InboxTab
import it.farnararo.confluo.model.MergeSuggestion
import it.farnararo.confluo.model.MergedChatGroup
import it.farnararo.confluo.model.MessageKind
import it.farnararo.confluo.model.SyncStatus
import it.farnararo.confluo.model.UserSearchHit
import it.farnararo.confluo.model.buildInboxEntries
import it.farnararo.confluo.model.computeMergeSuggestions
import it.farnararo.confluo.model.extractMergedGroupId
import it.farnararo.confluo.model.isMergedRoomId
import it.farnararo.confluo.model.mergeTimelines
import it.farnararo.confluo.model.mergedRoomIdFor
import it.farnararo.confluo.model.resolveOutgoingRoomId
import it.farnararo.confluo.push.NotificationHelper
import it.farnararo.confluo.push.PushRegistrar
import it.farnararo.confluo.push.PushSyncWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.matrix.rustcomponents.sdk.MediaSource
import org.matrix.rustcomponents.sdk.Timeline
import java.io.File

enum class WizardStep {
    MANAGE_CONNECTED,
    SELECT_LOGOUT_LOGIN,
    CHOOSING_METHOD,
    CONNECTING_ROOM,
    WAITING_BOT,
    SHOWING_QR,
    BOT_PROMPT,
    SUCCESS,
    DISCONNECT_SUCCESS,
    ERROR,
}

data class BridgeLoginEntry(
    val id: String,
    val label: String,
)

data class BridgeWizardState(
    val bridge: BridgeStatus,
    val roomId: String? = null,
    val step: WizardStep = WizardStep.CHOOSING_METHOD,
    val qrImageBytes: ByteArray? = null,
    val botMessage: String? = null,
    val errorMessage: String? = null,
    val logoutLogins: List<BridgeLoginEntry> = emptyList(),
)

private val BRIDGE_LOGIN_LINE_REGEX = Regex("""^\s*[*-]\s+`([^`]+)`(.*)$""")

internal fun parseBridgeLogins(message: String): List<BridgeLoginEntry> {
    return message.lines().mapNotNull { line ->
        val match = BRIDGE_LOGIN_LINE_REGEX.find(line) ?: return@mapNotNull null
        val id = match.groupValues[1].trim()
        if (id.isEmpty()) return@mapNotNull null
        val rawExtra = match.groupValues[2]
            .replace("`", "")
            .replace(Regex("""\s*-\s*CONNECTED\s*$""", RegexOption.IGNORE_CASE), "")
            .trim()
        val cleanExtra = rawExtra.removePrefix("(").removeSuffix(")").trim()
        val label = when {
            cleanExtra.isEmpty() || cleanExtra == id -> id
            else -> "$cleanExtra ($id)"
        }
        BridgeLoginEntry(id = id, label = label)
    }
}

private val CANCEL_CMD_BACKTICK_REGEX = Regex("""`([^`]*\bcancel)`""", RegexOption.IGNORE_CASE)

internal fun isOngoingLoginMessage(bodyLower: String): Boolean {
    if (bodyLower.contains("cancelled") || bodyLower.contains("canceled")) return false
    return bodyLower.contains("already have a login in progress") ||
        bodyLower.contains("login already in progress") ||
        bodyLower.contains("login in progress") ||
        bodyLower.contains("ongoing login") ||
        bodyLower.contains("already logging in")
}

/**
 * Describes a bridge command for logging without leaking its arguments: login commands can carry
 * cookies, JWTs, passwords or phone numbers, so only the verb and the overall length are kept.
 */
internal fun describeWizardCommand(command: String): String {
    val trimmed = command.trim()
    val tokens = trimmed.split(Regex("""\s+""")).filter { it.isNotEmpty() }
    val verbTokens = if (tokens.firstOrNull()?.startsWith("!") == true) tokens.take(2) else tokens.take(1)
    val verb = verbTokens.joinToString(" ").take(40)
    return "'$verb' (length=${trimmed.length})"
}

private fun wizardDebugLog(message: String) {
    if (BuildConfig.DEBUG) Log.d("ConfluoWizard", message)
}

internal fun extractCancelCommand(body: String): String {
    return CANCEL_CMD_BACKTICK_REGEX.find(body)?.groupValues?.getOrNull(1)?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?: "cancel"
}

private const val ERROR_CHAT_NOT_READY = "Chat non ancora pronta, riprova tra un attimo"
private const val UPLOAD_TEMP_FILE_GRACE_MS = 5L * 60L * 1000L
private const val UI_PREFS_NAME = "confluo_ui_state"
private const val PREF_RESTORED_FROM_ARCHIVE = "restored_from_archive"

class ConfluoViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as ConfluoApp
    private val manager = app.matrixManager
    private val sessionStore = app.sessionStore

    val isLoggedIn: StateFlow<Boolean> = manager.isLoggedIn
    val currentUserId: StateFlow<String?> = manager.currentUserId
    val syncStatus: StateFlow<SyncStatus> = manager.syncStatus
    val initialSyncState: StateFlow<InitialSyncState> = manager.initialSyncState
    val bridgeStatuses: StateFlow<List<BridgeStatus>> = manager.bridgeStatuses
    val recoveryState: StateFlow<String> = manager.recoveryState
    val verificationState: StateFlow<String> = manager.verificationState
    val pushSettings: StateFlow<PushSettings> = sessionStore.pushSettingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), PushSettings())
    val appLockSettings: StateFlow<AppLockSettings> = sessionStore.appLockSettingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppLockSettings())
    val incognitoSettings: StateFlow<IncognitoSettings> = sessionStore.incognitoSettingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), IncognitoSettings())
    val roomDrafts: StateFlow<Map<String, RoomDraft>> = sessionStore.roomDraftsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())
    val bookmarks: StateFlow<List<BookmarkedMessage>> = sessionStore.bookmarksFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val autoArchiveRule: StateFlow<AutoArchiveRule> = sessionStore.autoArchiveRuleFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AutoArchiveRule.OFF)
    val themeMode: StateFlow<ThemeMode> = sessionStore.themeModeFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ThemeMode.SYSTEM)
    val scheduledMessages: StateFlow<List<ScheduledMessage>> = sessionStore.scheduledMessagesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val reminders: StateFlow<List<ChatReminder>> = sessionStore.remindersFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val sttSettings: StateFlow<SttSettings> = sessionStore.sttSettingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), SttSettings())

    private val _transcriptions = MutableStateFlow<Map<String, String>>(emptyMap())
    val transcriptions: StateFlow<Map<String, String>> = _transcriptions.asStateFlow()

    private val _transcribingEventIds = MutableStateFlow<Set<String>>(emptySet())
    val transcribingEventIds: StateFlow<Set<String>> = _transcribingEventIds.asStateFlow()

    private val _transcriptionErrors = MutableStateFlow<Map<String, String>>(emptyMap())
    val transcriptionErrors: StateFlow<Map<String, String>> = _transcriptionErrors.asStateFlow()

    val contacts: StateFlow<List<UnifiedContact>> = app.contactStore.contactsFlow(currentUserId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val contactActions = ContactActions(app.contactStore, viewModelScope, currentUserId)

    private val uiPrefs = application.getSharedPreferences(UI_PREFS_NAME, android.content.Context.MODE_PRIVATE)
    private val autoArchiveTracker = AutoArchiveTracker(loadRestoredFromArchive())

    /** Serialises read-modify-write updates of scheduled messages and reminders. */
    private val productivityStoreMutex = Mutex()

    private val _isRestoring = MutableStateFlow(true)
    val isRestoring: StateFlow<Boolean> = _isRestoring.asStateFlow()

    private val _isLoggingIn = MutableStateFlow(false)
    val isLoggingIn: StateFlow<Boolean> = _isLoggingIn.asStateFlow()

    private val _loginError = MutableStateFlow<String?>(null)
    val loginError: StateFlow<String?> = _loginError.asStateFlow()

    private val _selectedTab = MutableStateFlow(InboxTab.INBOX)
    val selectedTab: StateFlow<InboxTab> = _selectedTab.asStateFlow()

    private val _selectedNetwork = MutableStateFlow<BridgeNetwork?>(null)
    val selectedNetwork: StateFlow<BridgeNetwork?> = _selectedNetwork.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _showBridgeBots = MutableStateFlow(false)
    val showBridgeBots: StateFlow<Boolean> = _showBridgeBots.asStateFlow()

    private val _showOnboarding = MutableStateFlow(false)
    val showOnboarding: StateFlow<Boolean> = _showOnboarding.asStateFlow()

    val allRooms: StateFlow<List<ChatRoomSummary>> = manager.rooms

    val mergedGroups: StateFlow<List<MergedChatGroup>> = manager.mergedPayload
        .combine(manager.rooms) { payload, _ -> payload.groups }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val autoMergeEnabled: StateFlow<Boolean> = manager.mergedPayload
        .combine(manager.rooms) { payload, _ -> payload.autoMergeEnabled }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    val inboxRooms: StateFlow<List<ChatRoomSummary>> = combine(
        manager.rooms,
        manager.mergedPayload,
    ) { rooms, payload ->
        buildInboxEntries(rooms, payload.groups)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val mergeSuggestions: StateFlow<List<MergeSuggestion>> = combine(
        manager.rooms,
        manager.mergedPayload,
        manager.deviceContactsFlow,
    ) { rooms, payload, loadedContacts ->
        computeMergeSuggestions(
            rooms = rooms,
            existingGroups = payload.groups,
            dismissedKeys = payload.dismissedSuggestionKeys.toSet(),
            // manager.deviceContacts avvia il caricamento in background se la rubrica non è ancora in cache.
            deviceContacts = loadedContacts.ifEmpty { manager.deviceContacts },
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val filteredRooms: StateFlow<List<ChatRoomSummary>> = combine(
        inboxRooms,
        _selectedTab,
        _selectedNetwork,
        _searchQuery,
        _showBridgeBots,
    ) { rooms, tab, network, query, showBots ->
        rooms.filter { room ->
            val matchesBot = showBots || !room.isBridgeBotRoom
            // Le storie WhatsApp hanno una voce dedicata in cima all'inbox.
            val isNotStatus = !room.isWhatsAppStatus
            val matchesTab = when (tab) {
                InboxTab.INBOX -> !room.isLowPriority
                InboxTab.UNREAD -> !room.isLowPriority && (room.unreadCount > 0 || room.isMarkedUnread)
                InboxTab.ARCHIVE -> room.isLowPriority
            }
            val matchesNetwork = network == null ||
                room.network == network ||
                room.mergedRooms.any { it.network == network }
            val matchesQuery = query.isBlank() ||
                room.displayName.contains(query, ignoreCase = true) ||
                room.lastMessage.contains(query, ignoreCase = true)
            isNotStatus && matchesBot && matchesTab && matchesNetwork && matchesQuery
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Timeline state
    // All of this is only touched on the main thread (SDK callbacks hop there first).
    private val activeTimelineSessions = mutableMapOf<String, TimelineSession>()
    private val timelinesByRoom = mutableMapOf<String, List<ChatMessage>>()
    private val openingMemberIds = mutableSetOf<String>()
    private val timelineJobs = mutableListOf<Job>()
    /** Bumped on every open/close: callbacks and jobs from an older chat are ignored. */
    private var openGeneration = 0L
    private var openGroupDefaultRoomId: String? = null
    private var openMemberIds: Set<String> = emptySet()
    private var outgoingSelector: MergedOutgoingSelector? = null
    private val _activeRoomId = MutableStateFlow<String?>(null)
    val activeRoomId: StateFlow<String?> = _activeRoomId.asStateFlow()

    private val _activeOutgoingRoomId = MutableStateFlow<String?>(null)
    val activeOutgoingRoomId: StateFlow<String?> = _activeOutgoingRoomId.asStateFlow()

    private val _activeTimelineNetworkFilter = MutableStateFlow<BridgeNetwork?>(null)
    val activeTimelineNetworkFilter: StateFlow<BridgeNetwork?> = _activeTimelineNetworkFilter.asStateFlow()

    private val _rawMessages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val messages: StateFlow<List<ChatMessage>> = combine(
        _rawMessages,
        _activeTimelineNetworkFilter,
    ) { msgs, netFilter ->
        if (netFilter == null) msgs else msgs.filter { it.network == netFilter }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _replyingTo = MutableStateFlow<ChatMessage?>(null)
    val replyingTo: StateFlow<ChatMessage?> = _replyingTo.asStateFlow()

    private val _editingMessage = MutableStateFlow<ChatMessage?>(null)
    val editingMessage: StateFlow<ChatMessage?> = _editingMessage.asStateFlow()

    private val _chatError = MutableStateFlow<String?>(null)
    /** Last error of the open chat (send failures, attachments...), cleared by the UI once shown. */
    val chatError: StateFlow<String?> = _chatError.asStateFlow()

    private val _userSearchResults = MutableStateFlow<List<UserSearchHit>>(emptyList())
    val userSearchResults: StateFlow<List<UserSearchHit>> = _userSearchResults.asStateFlow()

    private var wizardTimelineSession: TimelineSession? = null
    private var wizardTimeoutJob: Job? = null
    private var wizardStartMs: Long = 0L
    private val _wizardState = MutableStateFlow<BridgeWizardState?>(null)
    val wizardState: StateFlow<BridgeWizardState?> = _wizardState.asStateFlow()
    private var lastWizardCommand: String? = null
    private var retriedLoginAfterCancel = false
    private var retriedAfterSetManagement = false
    private var handledLoginInProgressMsgId: String? = null
    private var pendingRetryAfterCancel: String? = null
    private var pendingRetryAfterSetManagement: String? = null
    private var autoCancelFallbackJob: Job? = null
    private val ignoredWizardBotMsgIds = mutableSetOf<String>()

    init {
        viewModelScope.launch {
            val restored = manager.tryRestoreSession()
            _isRestoring.value = false
            // Notifiche attive: registra FCM (anche in migrazione da UnifiedPush) o ritenta syncPusher.
            val push = sessionStore.pushSettings()
            if (restored && push.enabled) {
                when {
                    push.endpoint.isBlank() || PushRegistrar.isLegacyUnifiedPushEndpoint(push.endpoint) ->
                        PushRegistrar.register(app)
                    push.registeredGateway.isBlank() ->
                        PushRegistrar.syncPusher(app)
                }
            }
            sessionStore.loadScheduledMessages().forEach { item ->
                ScheduledMessageWorker.enqueue(app, item.id, item.scheduledAtMs)
            }
            sessionStore.loadReminders().forEach { item ->
                ReminderWorker.enqueue(app, item.id, item.remindAtMs)
            }
        }
        viewModelScope.launch {
            combine(manager.rooms, autoArchiveRule) { rooms, rule ->
                val candidates = AutoArchivePolicy.roomIdsToAutoArchive(rooms, rule, System.currentTimeMillis())
                if (candidates.isEmpty()) emptyList() else autoArchiveTracker.select(candidates, rooms.associateBy { it.id })
            }.collect { toArchive ->
                toArchive.forEach { roomId ->
                    manager.setRoomArchived(roomId, true)
                }
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { purgeStaleChatTempFiles(app.cacheDir, System.currentTimeMillis()) }
        }
    }

    private fun loadRestoredFromArchive(): Map<String, Long> =
        uiPrefs.getStringSet(PREF_RESTORED_FROM_ARCHIVE, emptySet()).orEmpty().mapNotNull { entry ->
            val sep = entry.lastIndexOf('|')
            if (sep <= 0) return@mapNotNull null
            val ts = entry.substring(sep + 1).toLongOrNull() ?: return@mapNotNull null
            entry.substring(0, sep) to ts
        }.toMap()

    private fun persistRestoredFromArchive() {
        val encoded = autoArchiveTracker.restoredSnapshot().map { (id, ts) -> "$id|$ts" }.toSet()
        uiPrefs.edit().putStringSet(PREF_RESTORED_FROM_ARCHIVE, encoded).apply()
    }

    fun login(
        homeserverUrl: String,
        username: String,
        password: String,
    ) {
        val trimmedServer = homeserverUrl.trim()
        val trimmedUser = username.trim()
        if (trimmedServer.isBlank() || trimmedUser.isBlank() || password.isBlank()) {
            _loginError.value = "Inserisci server, username e password"
            return
        }
        viewModelScope.launch {
            _isLoggingIn.value = true
            _loginError.value = null
            val res = manager.login(trimmedServer, trimmedUser, password)
            res.onFailure { err ->
                _loginError.value = WhiteGloveCopy.humanizeLoginError(err.localizedMessage ?: err.message)
            }
            res.onSuccess {
                val push = sessionStore.pushSettings()
                if (push.enabled) {
                    PushRegistrar.register(app)
                    PushSyncWorker.schedule(app)
                } else if (PushRegistrar.hasInstantPushProvider(app)) {
                    sessionStore.updatePushSettings(enabled = true, gatewayUrl = push.gatewayUrl)
                    PushRegistrar.register(app)
                    PushSyncWorker.schedule(app)
                }
                _showOnboarding.value = !sessionStore.isOnboardingCompleted()
            }
            _isLoggingIn.value = false
        }
    }

    fun loginWithToken(
        homeserverUrl: String,
        loginToken: String,
    ) {
        if (_isLoggingIn.value) return
        val trimmedServer = homeserverUrl.trim()
        val trimmedToken = loginToken.trim()
        if (trimmedServer.isBlank() || trimmedToken.isBlank()) {
            _loginError.value = "Token QR non valido: inserisci la password per accedere."
            return
        }
        viewModelScope.launch {
            _isLoggingIn.value = true
            _loginError.value = null
            val res = manager.loginWithToken(trimmedServer, trimmedToken)
            res.onFailure { err ->
                _loginError.value = WhiteGloveCopy.humanizeLoginError(err.localizedMessage ?: err.message)
            }
            res.onSuccess {
                val push = sessionStore.pushSettings()
                if (push.enabled) {
                    PushRegistrar.register(app)
                    PushSyncWorker.schedule(app)
                } else if (PushRegistrar.hasInstantPushProvider(app)) {
                    sessionStore.updatePushSettings(enabled = true, gatewayUrl = push.gatewayUrl)
                    PushRegistrar.register(app)
                    PushSyncWorker.schedule(app)
                }
                _showOnboarding.value = !sessionStore.isOnboardingCompleted()
            }
            _isLoggingIn.value = false
        }
    }

    fun logout() {
        viewModelScope.launch {
            closeRoom()
            PushSyncWorker.cancel(app)
            PushRegistrar.unregister(app)
            _showOnboarding.value = false
            manager.logout()
        }
    }

    fun completeOnboarding() {
        _showOnboarding.value = false
        viewModelScope.launch {
            sessionStore.setOnboardingCompleted(true)
        }
    }

    fun openOnboarding() {
        _showOnboarding.value = true
    }

    fun clearCacheAndResync(onResult: (Result<Unit>) -> Unit) {
        viewModelScope.launch {
            closeRoom()
            onResult(manager.clearCacheAndResync())
        }
    }

    fun refreshContacts() {
        manager.refreshContacts()
    }

    fun selectTab(tab: InboxTab) {
        _selectedTab.value = tab
    }

    fun selectNetworkFilter(network: BridgeNetwork?) {
        _selectedNetwork.value = if (_selectedNetwork.value == network) null else network
    }

    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun toggleShowBridgeBots() {
        _showBridgeBots.value = !_showBridgeBots.value
    }

    private fun resolveTargetRoomIds(roomId: String): List<String> {
        val groupId = extractMergedGroupId(roomId) ?: return listOf(roomId)
        val group = manager.mergedPayload.value.groups.firstOrNull { it.id == groupId }
        return group?.roomIds?.distinct().orEmpty()
    }

    fun togglePinRoom(roomId: String, currentlyPinned: Boolean) {
        viewModelScope.launch {
            resolveTargetRoomIds(roomId).forEach { id ->
                manager.setRoomPinned(id, !currentlyPinned)
            }
        }
    }

    fun toggleArchiveRoom(roomId: String, currentlyArchived: Boolean) {
        val targetIds = resolveTargetRoomIds(roomId)
        val roomsById = manager.rooms.value.associateBy { it.id }
        targetIds.forEach { id ->
            if (currentlyArchived) {
                // Manual restore: auto-archive must not undo it until the chat has new activity.
                autoArchiveTracker.markRestoredByUser(id, roomsById[id]?.lastTimestampMs ?: 0L)
            } else {
                autoArchiveTracker.markArchivedByUser(id)
            }
        }
        persistRestoredFromArchive()
        viewModelScope.launch {
            targetIds.forEach { id ->
                manager.setRoomArchived(id, !currentlyArchived)
            }
        }
    }

    fun toggleUnreadRoom(roomId: String, currentlyUnread: Boolean) {
        val targetIds = resolveTargetRoomIds(roomId)
        if (currentlyUnread) {
            manager.markRoomsReadOptimistically(targetIds)
            viewModelScope.launch(Dispatchers.IO) {
                NotificationHelper.syncNotificationAfterRead(app)
            }
        }
        viewModelScope.launch {
            targetIds.forEach { id ->
                manager.setRoomUnread(id, !currentlyUnread)
            }
        }
    }

    fun setActiveOutgoingRoom(roomId: String) {
        outgoingSelector?.markManualChoice()
        _activeOutgoingRoomId.value = roomId
    }

    fun setActiveTimelineNetworkFilter(network: BridgeNetwork?) {
        _activeTimelineNetworkFilter.value = if (_activeTimelineNetworkFilter.value == network) null else network
    }

    fun mergeRooms(
        roomIds: List<String>,
        customName: String,
        defaultRoomId: String?,
        onMerged: ((String) -> Unit)? = null,
    ) {
        viewModelScope.launch {
            val group = manager.mergeRooms(roomIds, customName, defaultRoomId)
            if (group != null) {
                onMerged?.invoke(mergedRoomIdFor(group.id))
            }
        }
    }

    fun updateMergedGroup(
        groupId: String,
        customName: String,
        defaultRoomId: String?,
        roomIds: List<String>,
    ) {
        viewModelScope.launch {
            manager.updateMergedGroup(groupId, customName, defaultRoomId, roomIds)
        }
    }

    fun unmergeGroup(groupId: String, onUnmerged: (() -> Unit)? = null) {
        viewModelScope.launch {
            manager.unmergeGroup(groupId)
            onUnmerged?.invoke()
        }
    }

    fun dismissMergeSuggestion(key: String) {
        viewModelScope.launch {
            manager.dismissMergeSuggestion(key)
        }
    }

    fun setAutoMergeEnabled(enabled: Boolean) {
        viewModelScope.launch {
            manager.setAutoMergeEnabled(enabled)
        }
    }

    fun openRoom(roomId: String) {
        if (_activeRoomId.value == roomId &&
            (activeTimelineSessions.isNotEmpty() || timelineJobs.any { it.isActive })
        ) {
            val unreadMembers = openMemberSummaries()
                .filter { (it.unreadCount > 0 || it.isMarkedUnread) && !manager.isRoomIncognito(it.id) }
                .map { it.id }
            if (unreadMembers.isNotEmpty()) {
                manager.markRoomsReadOptimistically(unreadMembers)
                manager.markRoomsReadOnServer(unreadMembers)
                viewModelScope.launch(Dispatchers.IO) {
                    NotificationHelper.syncNotificationAfterRead(app)
                }
            }
            return
        }
        closeRoom()
        val generation = ++openGeneration
        _activeRoomId.value = roomId
        _rawMessages.value = emptyList()
        _replyingTo.value = null
        _editingMessage.value = null
        _activeTimelineNetworkFilter.value = null

        val groupId = extractMergedGroupId(roomId)
        val group = groupId?.let { gid -> manager.mergedPayload.value.groups.firstOrNull { it.id == gid } }
        val targetRoomIds = group?.roomIds?.distinct()?.takeIf { it.isNotEmpty() } ?: listOf(roomId)
        val nonIncognitoTargets = targetRoomIds.filterNot { manager.isRoomIncognito(it) }
        if (nonIncognitoTargets.isNotEmpty()) {
            manager.markRoomsReadOptimistically(nonIncognitoTargets)
            viewModelScope.launch(Dispatchers.IO) {
                NotificationHelper.syncNotificationAfterRead(app)
            }
        }
        openGroupDefaultRoomId = group?.defaultRoomId
        openMemberIds = targetRoomIds.toSet()
        outgoingSelector = if (groupId != null) MergedOutgoingSelector(openedAtMs = System.currentTimeMillis()) else null

        _activeOutgoingRoomId.value = if (group == null) {
            roomId
        } else {
            resolveOutgoingRoomId(
                memberRooms = openMemberSummaries(),
                defaultRoomId = group.defaultRoomId,
                latestMessage = null,
                currentTargetRoomId = null,
                isFirstResolution = true,
                nowMs = System.currentTimeMillis(),
            )
        }

        timelineJobs += viewModelScope.launch {
            openMemberSessions(generation, targetRoomIds)
        }
        if (groupId != null) {
            timelineJobs += viewModelScope.launch {
                manager.mergedPayload
                    .map { payload -> payload.groups.firstOrNull { it.id == groupId } }
                    .distinctUntilChanged { old, new ->
                        old?.roomIds == new?.roomIds && old?.defaultRoomId == new?.defaultRoomId
                    }
                    .collect { updated ->
                        if (generation == openGeneration && updated != null) {
                            onOpenGroupChanged(generation, updated)
                        }
                    }
            }
        }
    }

    /** Summaries of the member rooms of the open chat, in the current member order. */
    private fun openMemberSummaries(): List<ChatRoomSummary> {
        val roomsById = manager.rooms.value.associateBy { it.id }
        return openMemberIds.mapNotNull { roomsById[it] }
    }

    /**
     * Opens a timeline session for every id in [memberIds] that is still part of the chat opened
     * with [generation]. Runs on the main thread; stale results are closed instead of being kept.
     */
    private suspend fun openMemberSessions(generation: Long, memberIds: List<String>) {
        for (memberId in memberIds) {
            if (generation != openGeneration) return
            if (memberId !in openMemberIds) continue
            if (memberId in activeTimelineSessions || !openingMemberIds.add(memberId)) continue
            val roomNetwork = manager.rooms.value.firstOrNull { it.id == memberId }?.network
            val session = try {
                // Not cancellable: a session created after a cancellation must still be closed below.
                withContext(NonCancellable) {
                    manager.openTimeline(memberId, roomNetwork) { msgs ->
                        onMemberTimelineUpdated(generation, memberId, msgs)
                    }
                }
            } finally {
                openingMemberIds.remove(memberId)
            }
            if (session == null) continue
            if (generation != openGeneration || memberId !in openMemberIds) {
                session.close()
                continue
            }
            activeTimelineSessions[memberId] = session
            if (timelinesByRoom[memberId].isNullOrEmpty()) {
                withContext(Dispatchers.IO) {
                    runCatching { session.timeline.paginateBackwards(30u) }
                }
            }
        }
    }

    /** Called by the SDK on its own thread: hop to the main thread before touching any state. */
    private fun onMemberTimelineUpdated(generation: Long, memberId: String, msgs: List<ChatMessage>) {
        viewModelScope.launch(Dispatchers.Main) {
            if (generation != openGeneration || memberId !in openMemberIds) return@launch
            timelinesByRoom[memberId] = msgs
            publishMergedTimeline()
        }
    }

    private fun publishMergedTimeline() {
        val merged = mergeTimelines(timelinesByRoom.filterKeys { it in openMemberIds })
        _rawMessages.value = merged
        val selector = outgoingSelector ?: return
        val nextTarget = selector.onTimelineChanged(
            merged = merged,
            memberRooms = openMemberSummaries(),
            defaultRoomId = openGroupDefaultRoomId,
            currentTargetRoomId = _activeOutgoingRoomId.value,
            nowMs = System.currentTimeMillis(),
        )
        if (nextTarget != null) {
            _activeOutgoingRoomId.value = nextTarget
        }
    }

    /** Keeps the sessions of the open merged chat in line with its (possibly edited) member set. */
    private fun onOpenGroupChanged(generation: Long, group: MergedChatGroup) {
        val newIds = group.roomIds.distinct()
        val removed = openMemberIds - newIds.toSet()
        val added = newIds.filter { it !in openMemberIds }
        openMemberIds = newIds.toSet()
        openGroupDefaultRoomId = group.defaultRoomId
        if (removed.isEmpty() && added.isEmpty()) return

        removed.forEach { id ->
            activeTimelineSessions.remove(id)?.close()
            timelinesByRoom.remove(id)
        }
        if (_replyingTo.value?.roomId in removed) _replyingTo.value = null
        if (_editingMessage.value?.roomId in removed) _editingMessage.value = null
        publishMergedTimeline()

        val currentTarget = _activeOutgoingRoomId.value
        if (currentTarget == null || currentTarget !in openMemberIds) {
            _activeOutgoingRoomId.value = resolveOutgoingRoomId(
                memberRooms = openMemberSummaries(),
                defaultRoomId = group.defaultRoomId,
                latestMessage = _rawMessages.value.lastOrNull(),
                currentTargetRoomId = null,
                isFirstResolution = true,
                nowMs = System.currentTimeMillis(),
            ) ?: newIds.firstOrNull()
        }
        if (added.isNotEmpty()) {
            manager.markRoomsReadOptimistically(added)
            viewModelScope.launch(Dispatchers.IO) {
                NotificationHelper.syncNotificationAfterRead(app)
            }
            timelineJobs += viewModelScope.launch {
                openMemberSessions(generation, added)
            }
        }
    }

    fun closeRoom() {
        openGeneration++
        timelineJobs.forEach { it.cancel() }
        timelineJobs.clear()
        val closingRoomId = _activeRoomId.value
        val outgoing = _activeOutgoingRoomId.value
        if (outgoing != null) {
            viewModelScope.launch { manager.sendTyping(outgoing, false) }
        }
        if (closingRoomId != null) {
            val closingRoom = manager.rooms.value.firstOrNull { it.id == closingRoomId }
            if (closingRoom != null && AutoArchivePolicy.shouldAutoArchiveOnRead(closingRoom, autoArchiveRule.value)) {
                viewModelScope.launch { manager.setRoomArchived(closingRoomId, true) }
            }
        }
        activeTimelineSessions.values.forEach { it.close() }
        activeTimelineSessions.clear()
        timelinesByRoom.clear()
        openGroupDefaultRoomId = null
        openMemberIds = emptySet()
        outgoingSelector = null
        _activeRoomId.value = null
        _activeOutgoingRoomId.value = null
        _activeTimelineNetworkFilter.value = null
        _rawMessages.value = emptyList()
        _replyingTo.value = null
        _editingMessage.value = null
    }

    fun paginateBackwards() {
        val sessions = activeTimelineSessions.values.toList()
        if (sessions.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            sessions.forEach { session ->
                runCatching { session.timeline.paginateBackwards(30u) }
            }
        }
    }

    fun setReplyingTo(message: ChatMessage?) {
        _editingMessage.value = null
        _replyingTo.value = message
        if (message != null && message.roomId in activeTimelineSessions) {
            _activeOutgoingRoomId.value = message.roomId
        }
    }

    fun setEditingMessage(message: ChatMessage?) {
        _replyingTo.value = null
        _editingMessage.value = message
    }

    fun onTypingChanged(isTyping: Boolean) {
        val roomId = _activeOutgoingRoomId.value ?: return
        if (manager.isRoomIncognito(roomId)) return
        viewModelScope.launch {
            manager.sendTyping(roomId, isTyping)
        }
    }

    /**
     * Sends [text] to the open chat. Returns false (and reports an error) when the message could
     * not even be queued, so the caller keeps the draft. [onFailed] is invoked with the original
     * text if the send fails later, so the caller can restore it.
     */
    fun sendMessage(text: String, onFailed: (String) -> Unit = {}): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        val editing = _editingMessage.value
        if (editing != null && editing.eventId != null) {
            val editRoomId = editing.roomId.takeIf { it.isNotBlank() } ?: _activeOutgoingRoomId.value
            if (editRoomId == null) {
                reportChatError(ERROR_CHAT_NOT_READY)
                return false
            }
            _editingMessage.value = null
            viewModelScope.launch {
                val result = runCatching { manager.editMessage(editRoomId, editing.eventId, trimmed) }
                if (result.isFailure) {
                    reportChatError("Modifica non riuscita")
                    onFailed(text)
                }
            }
            return true
        }
        val replyMsg = _replyingTo.value
        val targetRoomId = replyMsg?.roomId?.takeIf { it in activeTimelineSessions }
            ?: _activeOutgoingRoomId.value
            ?: activeTimelineSessions.keys.firstOrNull()
        val timeline = targetRoomId?.let { activeTimelineSessions[it]?.timeline }
        if (targetRoomId == null || timeline == null) {
            reportChatError(ERROR_CHAT_NOT_READY)
            return false
        }
        val replyId = if (replyMsg?.roomId == targetRoomId) replyMsg.eventId else null
        val activeRootId = _activeRoomId.value
        _replyingTo.value = null
        viewModelScope.launch {
            manager.sendTyping(targetRoomId, false)
            val result = runCatching { manager.sendText(timeline, trimmed, replyId) }
            if (result.isSuccess) {
                sessionStore.saveRoomDraft(targetRoomId, null)
                if (activeRootId != null && activeRootId != targetRoomId) {
                    sessionStore.saveRoomDraft(activeRootId, null)
                }
            } else {
                reportChatError("Messaggio non inviato")
                if (replyMsg != null && _activeRoomId.value == activeRootId && _replyingTo.value == null) {
                    _replyingTo.value = replyMsg
                }
                onFailed(text)
            }
        }
        return true
    }

    private fun reportChatError(message: String) {
        _chatError.value = message
    }

    fun clearChatError() {
        _chatError.value = null
    }

    /** Room id and timeline where attachments of the open chat are sent, or null if not ready. */
    private fun attachmentTarget(): Pair<String, Timeline>? {
        val targetRoomId = _activeOutgoingRoomId.value
            ?: activeTimelineSessions.keys.firstOrNull()
            ?: return null
        val timeline = activeTimelineSessions[targetRoomId]?.timeline ?: return null
        return targetRoomId to timeline
    }

    fun saveDraft(roomId: String, text: String, replyTo: ChatMessage?) {
        viewModelScope.launch {
            val draft = if (text.isBlank() && replyTo == null) {
                null
            } else {
                RoomDraft(
                    text = text,
                    replyToEventId = replyTo?.eventId,
                    replyToSender = replyTo?.senderName,
                    replyToBody = replyTo?.body,
                    updatedAtMs = System.currentTimeMillis(),
                )
            }
            sessionStore.saveRoomDraft(roomId, draft)
        }
    }

    fun toggleBookmark(roomId: String, roomName: String, message: ChatMessage) {
        val eventId = message.eventId ?: return
        viewModelScope.launch {
            val current = bookmarks.value
            val exists = current.any { it.roomId == roomId && it.eventId == eventId }
            val updated = if (exists) {
                current.filterNot { it.roomId == roomId && it.eventId == eventId }
            } else {
                listOf(
                    BookmarkedMessage(
                        roomId = roomId,
                        roomName = roomName,
                        eventId = eventId,
                        senderName = message.senderName,
                        body = message.body.ifBlank { message.filename ?: "Allegato" },
                        timestampMs = message.timestampMs,
                        savedAtMs = System.currentTimeMillis(),
                    ),
                ) + current
            }
            sessionStore.saveBookmarks(updated)
        }
    }

    fun removeBookmark(roomId: String, eventId: String) {
        viewModelScope.launch {
            sessionStore.saveBookmarks(
                bookmarks.value.filterNot { it.roomId == roomId && it.eventId == eventId },
            )
        }
    }

    fun setAutoArchiveRule(rule: AutoArchiveRule) {
        viewModelScope.launch {
            sessionStore.setAutoArchiveRule(rule)
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch {
            sessionStore.setThemeMode(mode)
        }
    }

    fun saveSttSettings(autoTranscribe: Boolean, baseUrl: String) {
        viewModelScope.launch {
            sessionStore.saveSttSettings(autoTranscribe, baseUrl)
        }
    }

    fun transcribeAudio(
        eventId: String,
        source: MediaSource,
        filename: String?,
        mimeType: String?,
    ) {
        if (eventId.isBlank()) return
        if (_transcriptions.value.containsKey(eventId)) return
        if (!_transcribingEventIds.value.contains(eventId)) {
            _transcribingEventIds.value = _transcribingEventIds.value + eventId
            _transcriptionErrors.value = _transcriptionErrors.value - eventId
        } else {
            return
        }
        viewModelScope.launch {
            try {
                val session = sessionStore.loadSession()
                if (session == null) {
                    _transcriptionErrors.value = _transcriptionErrors.value + (eventId to "Sessione non attiva")
                    return@launch
                }
                val baseUrl = SttClient.resolveBaseUrl(session.homeserverUrl, sttSettings.value.baseUrl)
                val cached = SttClient.getCached(baseUrl, session.accessToken, eventId)
                if (cached != null) {
                    _transcriptions.value = _transcriptions.value + (eventId to cached)
                    return@launch
                }
                val bytes = loadMedia(source)
                if (bytes == null || bytes.isEmpty()) {
                    _transcriptionErrors.value = _transcriptionErrors.value + (eventId to "Audio non disponibile")
                    return@launch
                }
                val result = SttClient.transcribe(
                    baseUrl = baseUrl,
                    accessToken = session.accessToken,
                    audioBytes = bytes,
                    filename = filename ?: "voice.m4a",
                    mimeType = mimeType,
                    eventId = eventId,
                )
                result.onSuccess { text ->
                    _transcriptions.value = _transcriptions.value + (eventId to text)
                }.onFailure { err ->
                    _transcriptionErrors.value = _transcriptionErrors.value + (
                        eventId to (err.message ?: "Trascrizione non riuscita")
                    )
                }
            } finally {
                _transcribingEventIds.value = _transcribingEventIds.value - eventId
            }
        }
    }

    fun scheduleMessage(
        roomId: String,
        roomName: String,
        text: String,
        replyToEventId: String?,
        scheduledAtMs: Long,
    ) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            val item = ScheduledMessage(
                id = UUID.randomUUID().toString(),
                roomId = roomId,
                roomName = roomName,
                text = trimmed,
                replyToEventId = replyToEventId,
                scheduledAtMs = scheduledAtMs,
            )
            productivityStoreMutex.withLock {
                sessionStore.saveScheduledMessages(sessionStore.loadScheduledMessages() + item)
            }
            ScheduledMessageWorker.enqueue(app, item.id, item.scheduledAtMs)
            sessionStore.saveRoomDraft(roomId, null)
            _replyingTo.value = null
        }
    }

    fun updateScheduledMessage(id: String, newText: String, newScheduledAtMs: Long) {
        val trimmed = newText.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            productivityStoreMutex.withLock {
                val updated = sessionStore.loadScheduledMessages().map {
                    if (it.id == id) it.copy(text = trimmed, scheduledAtMs = newScheduledAtMs) else it
                }
                sessionStore.saveScheduledMessages(updated)
            }
            ScheduledMessageWorker.enqueue(app, id, newScheduledAtMs)
        }
    }

    fun cancelScheduledMessage(id: String) {
        viewModelScope.launch {
            productivityStoreMutex.withLock {
                sessionStore.saveScheduledMessages(sessionStore.loadScheduledMessages().filterNot { it.id == id })
            }
            ScheduledMessageWorker.cancel(app, id)
        }
    }

    fun scheduleReminder(
        roomId: String,
        roomName: String,
        eventId: String? = null,
        previewText: String,
        remindAtMs: Long,
    ) {
        viewModelScope.launch {
            val item = ChatReminder(
                id = UUID.randomUUID().toString(),
                roomId = roomId,
                roomName = roomName,
                eventId = eventId,
                previewText = previewText,
                remindAtMs = remindAtMs,
            )
            productivityStoreMutex.withLock {
                sessionStore.saveReminders(sessionStore.loadReminders() + item)
            }
            ReminderWorker.enqueue(app, item.id, item.remindAtMs)
        }
    }

    fun cancelReminder(id: String) {
        viewModelScope.launch {
            productivityStoreMutex.withLock {
                sessionStore.saveReminders(sessionStore.loadReminders().filterNot { it.id == id })
            }
            ReminderWorker.cancel(app, id)
        }
    }

    fun redactMessage(eventId: String?) {
        if (eventId == null) return
        val msgRoomId = _rawMessages.value.firstOrNull { it.eventId == eventId }?.roomId
        val timeline = (msgRoomId?.let { activeTimelineSessions[it] }
            ?: _activeOutgoingRoomId.value?.let { activeTimelineSessions[it] }
            ?: activeTimelineSessions.values.firstOrNull())?.timeline ?: return
        viewModelScope.launch {
            manager.redactMessage(timeline, eventId)
        }
    }

    fun toggleReaction(eventId: String?, emoji: String) {
        if (eventId == null) return
        val msgRoomId = _rawMessages.value.firstOrNull { it.eventId == eventId }?.roomId
        val timeline = (msgRoomId?.let { activeTimelineSessions[it] }
            ?: _activeOutgoingRoomId.value?.let { activeTimelineSessions[it] }
            ?: activeTimelineSessions.values.firstOrNull())?.timeline ?: return
        viewModelScope.launch {
            manager.toggleReaction(timeline, eventId, emoji)
        }
    }

    fun sendImageFromUri(uri: Uri) {
        sendUriAttachment(uri, forceImage = true)
    }

    fun sendFileFromUri(uri: Uri) {
        sendUriAttachment(uri, forceImage = false)
    }

    private fun sendUriAttachment(uri: Uri, forceImage: Boolean) {
        val (_, timeline) = attachmentTarget() ?: run {
            reportChatError(ERROR_CHAT_NOT_READY)
            return
        }
        viewModelScope.launch {
            val stagingDir = File(File(app.cacheDir, OUTGOING_ATTACHMENTS_DIR), UUID.randomUUID().toString())
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val resolver = app.contentResolver
                    val mimeType = resolver.getType(uri) ?: if (forceImage) "image/jpeg" else "application/octet-stream"
                    val displayName = sanitizeAttachmentFileName(
                        raw = resolveFileName(uri),
                        fallback = "allegato_${System.currentTimeMillis()}",
                    )
                    check(stagingDir.mkdirs() || stagingDir.isDirectory) { "Cannot create staging dir" }
                    val tempFile = File(stagingDir, displayName)
                    val input = resolver.openInputStream(uri) ?: error("Cannot open attachment")
                    input.use { inp -> tempFile.outputStream().use { out -> inp.copyTo(out) } }
                    check(tempFile.length() > 0L) { "Empty attachment" }
                    if (forceImage || mimeType.startsWith("image/")) {
                        manager.sendImageFile(timeline, tempFile, mimeType)
                    } else {
                        manager.sendGenericFile(timeline, tempFile, mimeType)
                    }
                }
            }
            if (result.isFailure) {
                withContext(Dispatchers.IO) { stagingDir.deleteRecursively() }
                reportChatError("Allegato non inviato")
            } else {
                deleteAfterUpload(stagingDir)
            }
        }
    }

    fun sendVoiceNote(file: File, durationMs: Long) {
        val (_, timeline) = attachmentTarget() ?: run {
            reportChatError("Nota vocale non inviata: ${ERROR_CHAT_NOT_READY.replaceFirstChar { it.lowercase() }}")
            viewModelScope.launch(Dispatchers.IO) { file.delete() }
            return
        }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    check(file.exists() && file.length() > 0L) { "Empty voice note" }
                    manager.sendAudioFile(timeline, file, "audio/mp4", durationMs)
                }
            }
            if (result.isFailure) {
                withContext(Dispatchers.IO) { file.delete() }
                reportChatError("Nota vocale non inviata")
            } else {
                deleteAfterUpload(file)
            }
        }
    }

    /**
     * The SDK reads the staged file asynchronously after sendAttachment returns, so it is removed
     * after a grace period (stale leftovers are also purged at startup).
     */
    private fun deleteAfterUpload(file: File) {
        app.appScope.launch {
            delay(UPLOAD_TEMP_FILE_GRACE_MS)
            file.deleteRecursively()
        }
    }

    private fun resolveFileName(uri: Uri): String? {
        val cursor = app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        cursor?.use {
            if (it.moveToFirst()) {
                val idx = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) return it.getString(idx)
            }
        }
        return null
    }

    suspend fun loadMedia(source: MediaSource): ByteArray? = withContext(Dispatchers.IO) {
        manager.loadMediaBytes(source)
    }

    suspend fun loadAvatar(avatarUrl: String?): ByteArray? = withContext(Dispatchers.IO) {
        manager.loadAvatarBytes(avatarUrl)
    }

    fun searchUsers(query: String) {
        viewModelScope.launch {
            _userSearchResults.value = manager.searchUsers(query)
        }
    }

    fun clearUserSearch() {
        _userSearchResults.value = emptyList()
    }

    fun openOrCreateDirectChat(
        userId: String,
        roomName: String? = null,
        encrypted: Boolean = true,
        onRoomReady: (String) -> Unit,
    ) {
        viewModelScope.launch {
            val res = manager.openOrCreateDirectRoom(userId, roomName, encrypted = encrypted)
            res.onSuccess { onRoomReady(it) }
        }
    }

    fun createGroupChat(
        name: String,
        inviteUserIds: List<String>,
        onRoomReady: (String) -> Unit,
    ) {
        viewModelScope.launch {
            val res = manager.createGroupRoom(name, inviteUserIds)
            res.onSuccess { onRoomReady(it) }
        }
    }

    fun recoverEncryption(recoveryKey: String, onResult: (Result<Unit>) -> Unit) {
        viewModelScope.launch {
            val res = manager.recoverEncryption(recoveryKey)
            onResult(res)
        }
    }

    fun hasPushDistributor(): Boolean = PushRegistrar.hasInstantPushProvider(app)

    fun savePushSettings(enabled: Boolean, gatewayUrl: String) {
        viewModelScope.launch {
            val before = sessionStore.pushSettings()
            sessionStore.updatePushSettings(enabled, gatewayUrl)
            if (enabled) {
                // Il polling periodico resta come riserva anche con FCM attivo.
                PushSyncWorker.schedule(app)
                if (before.endpoint.isBlank() || PushRegistrar.isLegacyUnifiedPushEndpoint(before.endpoint) || !before.enabled) {
                    PushRegistrar.register(app)
                } else if (before.gatewayUrl != gatewayUrl.trim() || before.registeredGateway.isBlank()) {
                    PushRegistrar.syncPusher(app)
                }
            } else {
                PushSyncWorker.cancel(app)
                PushRegistrar.unregister(app)
            }
        }
    }

    fun setAppLockEnabled(enabled: Boolean) {
        viewModelScope.launch {
            sessionStore.setAppLockEnabled(enabled)
        }
    }

    fun setAppLockTimeout(timeout: AppLockTimeout) {
        viewModelScope.launch {
            sessionStore.setAppLockTimeout(timeout)
        }
    }

    fun setGlobalIncognito(enabled: Boolean) {
        val updated = incognitoSettings.value.copy(globalEnabled = enabled)
        manager.updateIncognitoSettings(updated)
        viewModelScope.launch {
            sessionStore.setGlobalIncognito(enabled)
        }
    }

    fun toggleRoomIncognito(roomId: String) {
        val targetIds = resolveTargetRoomIds(roomId)
        val current = incognitoSettings.value
        val currentlyPerRoom = roomId in current.incognitoRoomIds ||
            targetIds.any { it in current.incognitoRoomIds }
        val enable = !currentlyPerRoom
        val idsToStore = (targetIds + roomId).distinct()
        val updatedRooms = if (enable) {
            current.incognitoRoomIds + idsToStore
        } else {
            current.incognitoRoomIds - idsToStore.toSet()
        }
        manager.updateIncognitoSettings(current.copy(incognitoRoomIds = updatedRooms))
        viewModelScope.launch {
            sessionStore.setRoomsIncognito(idsToStore, enable)
        }
    }

    fun markRoomExplicitlyRead(roomId: String) {
        val targetIds = resolveTargetRoomIds(roomId)
        manager.markRoomsReadOptimistically(targetIds)
        viewModelScope.launch(Dispatchers.IO) {
            NotificationHelper.syncNotificationAfterRead(app)
        }
        viewModelScope.launch {
            targetIds.forEach { id ->
                manager.setRoomUnread(id, false)
            }
        }
    }

    fun refreshBridgeProvisioning() {
        viewModelScope.launch {
            manager.refreshBridgeProvisioning()
        }
    }

    fun startBridgeWizard(bridge: BridgeStatus) {
        if (bridge.requiresServerActivation) return
        closeBridgeWizard()
        wizardStartMs = System.currentTimeMillis()
        if (bridge.isConnected) {
            _wizardState.value = BridgeWizardState(
                bridge = bridge,
                roomId = bridge.roomId,
                step = WizardStep.MANAGE_CONNECTED,
            )
            return
        }
        val immediateCmd = BridgePromptParser.immediateStartCommand(bridge.network)
        _wizardState.value = BridgeWizardState(
            bridge = bridge,
            roomId = bridge.roomId,
            step = if (immediateCmd != null) WizardStep.CONNECTING_ROOM else WizardStep.CHOOSING_METHOD,
        )
        if (immediateCmd != null) {
            runWizardCommand(immediateCmd)
        }
    }

    fun retryWizard() {
        val current = _wizardState.value ?: return
        val cmd = lastWizardCommand ?: BridgePromptParser.immediateStartCommand(current.bridge.network)
        if (cmd != null) {
            runWizardCommand(cmd)
        } else {
            _wizardState.value = current.copy(
                step = WizardStep.CHOOSING_METHOD,
                errorMessage = null,
            )
        }
    }

    fun switchWizardToLink() {
        val current = _wizardState.value ?: return
        _wizardState.value = current.copy(
            step = WizardStep.CHOOSING_METHOD,
            errorMessage = null,
        )
    }

    fun disconnectAiBot(bridge: BridgeStatus) {
        val extra = bridge.roomId?.let { setOf(it) } ?: emptySet()
        viewModelScope.launch {
            manager.clearNetworkChats(bridge.network, extra)
            if (_selectedNetwork.value == bridge.network) {
                _selectedNetwork.value = null
            }
        }
    }

    fun runWizardCommand(command: String) {
        val current = _wizardState.value ?: return
        val trimmed = command.trim()
        if (trimmed.isEmpty()) return
        if (trimmed.equals("sync", ignoreCase = true) && current.step == WizardStep.MANAGE_CONNECTED && current.roomId != null) {
            viewModelScope.launch {
                val session = wizardTimelineSession?.takeIf { it.room.id() == current.roomId }
                    ?: manager.openTimeline(current.roomId) {}
                val tl = session?.timeline ?: return@launch
                runCatching { manager.sendText(tl, "sync", null) }
                if (session !== wizardTimelineSession) {
                    session.close()
                }
            }
            return
        }
        viewModelScope.launch {
            val isNewRoom = current.roomId == null
            val roomId = current.roomId ?: run {
                _wizardState.value = current.copy(step = WizardStep.CONNECTING_ROOM, errorMessage = null)
                val res = manager.openOrCreateDirectRoom(
                    current.bridge.botUserId,
                    current.bridge.network.displayName,
                    encrypted = false,
                )
                val created = res.getOrNull()
                if (created == null) {
                    _wizardState.value = current.copy(
                        step = WizardStep.ERROR,
                        errorMessage = "Impossibile avviare il collegamento con ${current.bridge.network.displayName}. Controlla la connessione e riprova.",
                    )
                    return@launch
                }
                _wizardState.value = _wizardState.value?.copy(roomId = created)
                created
            }

            if (wizardTimelineSession == null || wizardTimelineSession?.room?.id() != roomId) {
                wizardTimelineSession?.close()
                wizardTimelineSession = manager.openTimeline(roomId) { msgs ->
                    // SDK thread: wizard state is only mutated on the main thread.
                    viewModelScope.launch(Dispatchers.Main) { handleWizardMessages(msgs) }
                }
            }

            if (isNewRoom) {
                // Attendi che il bot accetti l'invito e invii il saluto iniziale prima del comando
                delay(1500)
            }

            val timeline = wizardTimelineSession?.timeline
            if (timeline == null) {
                _wizardState.value = _wizardState.value?.copy(
                    roomId = roomId,
                    step = WizardStep.ERROR,
                    errorMessage = "Collegamento non disponibile al momento. Riprova.",
                )
                return@launch
            }

            _wizardState.value = _wizardState.value?.copy(
                roomId = roomId,
                step = WizardStep.WAITING_BOT,
                qrImageBytes = null,
                errorMessage = null,
            )
            wizardStartMs = System.currentTimeMillis()
            lastWizardCommand = trimmed
            if (trimmed.lowercase().startsWith("login")) {
                retriedLoginAfterCancel = false
                retriedAfterSetManagement = false
            }
            wizardDebugLog("Sending ${describeWizardCommand(trimmed)} to ${current.bridge.network} roomId=$roomId (isNewRoom=$isNewRoom)")
            runCatching { manager.sendText(timeline, trimmed, null) }.onFailure { err ->
                Log.w("ConfluoWizard", "sendText failed", err)
                val netName = _wizardState.value?.bridge?.network?.displayName ?: "il bridge"
                _wizardState.value = _wizardState.value?.copy(
                    step = WizardStep.ERROR,
                    errorMessage = "Errore durante il collegamento con $netName. Riprova.",
                )
                return@launch
            }
            wizardTimeoutJob?.cancel()
            startWizardTimeout()
        }
    }

    private fun startWizardTimeout() {
        wizardTimeoutJob?.cancel()
        wizardTimeoutJob = viewModelScope.launch {
            delay(wizardReplyTimeoutMillis(_wizardState.value?.bridge?.network, lastWizardCommand))
            val latest = _wizardState.value
            if (latest != null && latest.step == WizardStep.WAITING_BOT) {
                val pendingCmd = lastWizardCommand
                if (!retriedAfterSetManagement &&
                    pendingCmd != null &&
                    canResendAfterSetManagement(latest.bridge.network, pendingCmd) &&
                    bridgeCommandPrefix(latest.bridge.network) != null
                ) {
                    trySetManagementRoomAndRetry(latest.bridge.network, pendingCmd)
                    return@launch
                }
                Log.w("ConfluoWizard", "Timeout waiting bot reply for ${latest.bridge.botUserId} in ${latest.roomId}")
                _wizardState.value = latest.copy(
                    step = WizardStep.ERROR,
                    errorMessage = "${latest.bridge.network.displayName} non risponde al momento. Controlla che il servizio sia attivo e riprova.",
                )
            }
        }
    }

    private fun bridgeCommandPrefix(network: BridgeNetwork): String? = when (network) {
        BridgeNetwork.WHATSAPP -> "!wa"
        BridgeNetwork.TELEGRAM -> "!tg"
        BridgeNetwork.SIGNAL -> "!signal"
        BridgeNetwork.MESSENGER -> "!meta"
        BridgeNetwork.INSTAGRAM -> "!ig"
        BridgeNetwork.GOOGLE_MESSAGES -> "!gm"
        BridgeNetwork.DISCORD -> "!discord"
        BridgeNetwork.SLACK -> "!slack"
        BridgeNetwork.LINKEDIN -> "!linkedin"
        BridgeNetwork.SUBITO -> "!subito"
        BridgeNetwork.VINTED -> "!vinted"
        BridgeNetwork.EBAY -> "!ebay"
        BridgeNetwork.AIRBNB -> "!airbnb"
        BridgeNetwork.WALLAPOP -> "!wallapop"
        BridgeNetwork.EMAIL -> "!email"
        else -> null
    }

    private fun trySetManagementRoomAndRetry(network: BridgeNetwork, pendingCmd: String) {
        val prefix = bridgeCommandPrefix(network) ?: return
        val timeline = wizardTimelineSession?.timeline ?: return
        retriedAfterSetManagement = true
        pendingRetryAfterSetManagement = pendingCmd
        wizardStartMs = System.currentTimeMillis()
        wizardDebugLog("Setting management room ($prefix set-management-room) before retrying ${describeWizardCommand(pendingCmd)}")
        viewModelScope.launch {
            runCatching { manager.sendText(timeline, "$prefix set-management-room", null) }.onFailure { err ->
                Log.w("ConfluoWizard", "set-management-room failed", err)
                pendingRetryAfterSetManagement = null
                val netName = _wizardState.value?.bridge?.network?.displayName ?: "il bridge"
                _wizardState.value = _wizardState.value?.copy(
                    step = WizardStep.ERROR,
                    errorMessage = "Errore durante il collegamento con $netName. Riprova.",
                )
                return@launch
            }
            startWizardTimeout()
        }
    }

    private fun sendPendingRetryAfterSetManagement() {
        val pendingCmd = pendingRetryAfterSetManagement ?: return
        pendingRetryAfterSetManagement = null
        val timeline = wizardTimelineSession?.timeline ?: return
        viewModelScope.launch {
            wizardStartMs = System.currentTimeMillis()
            wizardDebugLog("Retrying ${describeWizardCommand(pendingCmd)} after set-management-room")
            runCatching { manager.sendText(timeline, pendingCmd, null) }.onFailure { err ->
                val netName = _wizardState.value?.bridge?.network?.displayName ?: "il bridge"
                _wizardState.value = _wizardState.value?.copy(
                    step = WizardStep.ERROR,
                    errorMessage = "Errore durante il collegamento con $netName. Riprova.",
                )
                return@launch
            }
            startWizardTimeout()
        }
    }

    private fun sendPendingRetryAfterCancel() {
        val pendingCmd = pendingRetryAfterCancel ?: return
        pendingRetryAfterCancel = null
        autoCancelFallbackJob?.cancel()
        autoCancelFallbackJob = null
        val timeline = wizardTimelineSession?.timeline ?: return
        viewModelScope.launch {
            wizardStartMs = System.currentTimeMillis()
            wizardDebugLog("Retrying ${describeWizardCommand(pendingCmd)} after cancel")
            runCatching { manager.sendText(timeline, pendingCmd, null) }.onFailure { err ->
                val netName = _wizardState.value?.bridge?.network?.displayName ?: "il bridge"
                _wizardState.value = _wizardState.value?.copy(
                    step = WizardStep.ERROR,
                    errorMessage = "Errore durante il collegamento con $netName. Riprova.",
                )
                return@launch
            }
            startWizardTimeout()
        }
    }

    private fun handleWizardMessages(msgs: List<ChatMessage>) {
        val state = _wizardState.value ?: return
        val recentBotMsgs = msgs.filter { msg ->
            !msg.isOwn &&
                msg.id !in ignoredWizardBotMsgIds &&
                msg.timestampMs >= wizardStartMs - 10_000L &&
                !msg.body.trim().lowercase().startsWith("hello, i'm a ")
        }
        val latestBot = recentBotMsgs.lastOrNull() ?: return
        val bodyLower = latestBot.body.lowercase()

        if (pendingRetryAfterSetManagement != null) {
            if (bodyLower.contains("management room updated") ||
                (bodyLower.contains("management room") && !bodyLower.contains("not your management room"))
            ) {
                ignoredWizardBotMsgIds.add(latestBot.id)
                wizardTimeoutJob?.cancel()
                sendPendingRetryAfterSetManagement()
            }
            return
        }

        if (bodyLower.contains("not your management room")) {
            val pendingCmd = lastWizardCommand
            if (!retriedAfterSetManagement && pendingCmd != null && bridgeCommandPrefix(state.bridge.network) != null) {
                ignoredWizardBotMsgIds.add(latestBot.id)
                wizardTimeoutJob?.cancel()
                trySetManagementRoomAndRetry(state.bridge.network, pendingCmd)
                return
            }
        }

        if (pendingRetryAfterCancel != null) {
            if (bodyLower.contains("cancelled") ||
                bodyLower.contains("canceled") ||
                bodyLower.contains("no login") ||
                bodyLower.contains("no ongoing") ||
                bodyLower.contains("aborted")
            ) {
                ignoredWizardBotMsgIds.add(latestBot.id)
                sendPendingRetryAfterCancel()
            }
            return
        }

        wizardTimeoutJob?.cancel()
        wizardDebugLog("Bot reply (${state.bridge.network}): kind=${latestBot.kind} length=${latestBot.body.length}")

        if (isOngoingLoginMessage(bodyLower)) {
            ignoredWizardBotMsgIds.add(latestBot.id)
            if (!retriedLoginAfterCancel && latestBot.id != handledLoginInProgressMsgId) {
                val pendingCmd = lastWizardCommand
                val timeline = wizardTimelineSession?.timeline
                if (pendingCmd != null && pendingCmd.lowercase().startsWith("login") && timeline != null) {
                    val cancelCmd = extractCancelCommand(latestBot.body)
                    retriedLoginAfterCancel = true
                    handledLoginInProgressMsgId = latestBot.id
                    pendingRetryAfterCancel = pendingCmd
                    _wizardState.value = state.copy(
                        step = WizardStep.WAITING_BOT,
                        qrImageBytes = null,
                        errorMessage = null,
                    )
                    viewModelScope.launch {
                        wizardDebugLog("Cancelling previous login and retrying ${describeWizardCommand(pendingCmd)}")
                        runCatching { manager.sendText(timeline, cancelCmd, null) }
                    }
                    autoCancelFallbackJob?.cancel()
                    autoCancelFallbackJob = viewModelScope.launch {
                        delay(1500)
                        if (pendingRetryAfterCancel != null) {
                            sendPendingRetryAfterCancel()
                        }
                    }
                    return
                }
            }
        }

        val isLogoutCommand = lastWizardCommand?.lowercase()?.startsWith("logout") == true
        val isLogoutConfirmed = bodyLower.contains("successfully logged out") ||
            bodyLower.contains("you have been logged out") ||
            bodyLower.contains("logout successful") ||
            (isLogoutCommand && (
                bodyLower.contains("logged out") ||
                    bodyLower.contains("not logged in") ||
                    bodyLower.contains("no logins") ||
                    bodyLower.contains("no active logins") ||
                    bodyLower.contains("don't have any logins") ||
                    bodyLower.contains("have no logins") ||
                    bodyLower.contains("deleted login") ||
                    bodyLower.contains("removed login") ||
                    bodyLower.contains("scollegata") ||
                    bodyLower.contains("scollegato") ||
                    bodyLower.contains("non connesso")
                ))
        if (isLogoutConfirmed) {
            val network = state.bridge.network
            viewModelScope.launch {
                manager.markBridgeDisconnected(network, true)
                manager.clearNetworkChats(network)
                if (_selectedNetwork.value == network) {
                    _selectedNetwork.value = null
                }
            }
            _wizardState.value = state.copy(
                step = WizardStep.DISCONNECT_SUCCESS,
                botMessage = latestBot.body,
                qrImageBytes = null,
                logoutLogins = emptyList(),
            )
            return
        }

        if (isLogoutCommand && (bodyLower.contains("your logins:") || bodyLower.contains("logout <login id>"))) {
            val logins = parseBridgeLogins(latestBot.body)
            ignoredWizardBotMsgIds.add(latestBot.id)
            if (logins.isNotEmpty()) {
                if (logins.size == 1 && lastWizardCommand.equals("logout", ignoreCase = true)) {
                    runWizardCommand("logout ${logins.first().id}")
                } else {
                    _wizardState.value = state.copy(
                        step = WizardStep.SELECT_LOGOUT_LOGIN,
                        logoutLogins = logins,
                        botMessage = latestBot.body,
                        qrImageBytes = null,
                    )
                }
                return
            }
            val network = state.bridge.network
            viewModelScope.launch {
                manager.markBridgeDisconnected(network, true)
                manager.clearNetworkChats(network)
                if (_selectedNetwork.value == network) {
                    _selectedNetwork.value = null
                }
            }
            _wizardState.value = state.copy(
                step = WizardStep.DISCONNECT_SUCCESS,
                botMessage = latestBot.body,
                qrImageBytes = null,
                logoutLogins = emptyList(),
            )
            return
        }

        if (bodyLower.contains("successfully logged in") ||
            bodyLower.contains("logged in as") ||
            bodyLower.contains("already logged in")
        ) {
            viewModelScope.launch {
                manager.markBridgeDisconnected(state.bridge.network, false)
            }
            _wizardState.value = state.copy(
                step = WizardStep.SUCCESS,
                botMessage = latestBot.body,
                qrImageBytes = null,
            )
            return
        }

        if (latestBot.kind == MessageKind.IMAGE && latestBot.mediaSource != null) {
            val source = latestBot.mediaSource
            viewModelScope.launch {
                val bytes = manager.loadMediaBytes(source)
                if (bytes != null) {
                    _wizardState.value = _wizardState.value?.copy(
                        step = WizardStep.SHOWING_QR,
                        qrImageBytes = bytes,
                        botMessage = "Inquadra il QR code con l'app ${state.bridge.network.displayName}",
                    )
                }
            }
            return
        }

        val displayBotBody = if (
            bodyLower.trimStart().startsWith("login url:") &&
            !state.botMessage.isNullOrBlank() &&
            !state.botMessage.contains(latestBot.body)
        ) {
            "${state.botMessage}\n\n${latestBot.body}"
        } else {
            latestBot.body
        }

        _wizardState.value = state.copy(
            step = WizardStep.BOT_PROMPT,
            botMessage = displayBotBody,
        )
    }

    fun closeBridgeWizard() {
        wizardTimeoutJob?.cancel()
        wizardTimeoutJob = null
        autoCancelFallbackJob?.cancel()
        autoCancelFallbackJob = null
        wizardTimelineSession?.close()
        wizardTimelineSession = null
        lastWizardCommand = null
        retriedLoginAfterCancel = false
        retriedAfterSetManagement = false
        handledLoginInProgressMsgId = null
        pendingRetryAfterCancel = null
        pendingRetryAfterSetManagement = null
        ignoredWizardBotMsgIds.clear()
        _wizardState.value = null
    }

    override fun onCleared() {
        super.onCleared()
        closeRoom()
        closeBridgeWizard()
    }
}
