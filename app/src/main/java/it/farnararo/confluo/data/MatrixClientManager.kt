package it.farnararo.confluo.data

import android.content.Context
import android.util.Log
import it.farnararo.confluo.BuildConfig
import it.farnararo.confluo.model.BridgeCategory
import it.farnararo.confluo.model.BridgeNetwork
import it.farnararo.confluo.model.BridgeNetworkDetector
import it.farnararo.confluo.model.BridgeStatus
import it.farnararo.confluo.model.ChatMessage
import it.farnararo.confluo.model.ChatRoomSummary
import it.farnararo.confluo.model.DeviceContact
import it.farnararo.confluo.model.InitialSyncState
import it.farnararo.confluo.model.MERGED_CHATS_ACCOUNT_DATA_TYPE
import it.farnararo.confluo.model.MergedChatGroup
import it.farnararo.confluo.model.MergedChatsPayload
import it.farnararo.confluo.model.MergedPayloadSource
import it.farnararo.confluo.model.pickNewerMergedPayload
import it.farnararo.confluo.model.MessageKind
import it.farnararo.confluo.model.ReactionCount
import it.farnararo.confluo.model.SendStatus
import it.farnararo.confluo.model.SyncStatus
import it.farnararo.confluo.model.UserSearchHit
import it.farnararo.confluo.model.applyAutoMerge
import it.farnararo.confluo.model.isInvalidSingleWordHandleGroup
import it.farnararo.confluo.model.unmergeGroupInPayload
import it.farnararo.confluo.model.updateGroupInPayload
import it.farnararo.confluo.push.NotificationHelper
import it.farnararo.confluo.ui.parseBridgeLogins
import it.farnararo.confluo.widget.InboxWidgetUpdater
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID
import org.matrix.rustcomponents.sdk.AttachmentKind
import org.matrix.rustcomponents.sdk.AudioInfo
import org.matrix.rustcomponents.sdk.Client
import org.matrix.rustcomponents.sdk.ClientBuilder
import org.matrix.rustcomponents.sdk.CreateRoomParameters
import org.matrix.rustcomponents.sdk.EmbeddedEventDetails
import org.matrix.rustcomponents.sdk.EventOrTransactionId
import org.matrix.rustcomponents.sdk.EventSendState
import org.matrix.rustcomponents.sdk.EventTimelineItem
import org.matrix.rustcomponents.sdk.FileInfo
import org.matrix.rustcomponents.sdk.HttpPusherData
import org.matrix.rustcomponents.sdk.ImageInfo
import org.matrix.rustcomponents.sdk.InReplyToDetails
import org.matrix.rustcomponents.sdk.LatestEventValue
import org.matrix.rustcomponents.sdk.MediaSource
import org.matrix.rustcomponents.sdk.Membership
import org.matrix.rustcomponents.sdk.MessageType
import org.matrix.rustcomponents.sdk.MsgLikeKind
import org.matrix.rustcomponents.sdk.ProfileDetails
import org.matrix.rustcomponents.sdk.PushFormat
import org.matrix.rustcomponents.sdk.PusherIdentifiers
import org.matrix.rustcomponents.sdk.PusherKind
import org.matrix.rustcomponents.sdk.ReceiptType
import org.matrix.rustcomponents.sdk.RecoveryState
import org.matrix.rustcomponents.sdk.Room
import org.matrix.rustcomponents.sdk.RoomList
import org.matrix.rustcomponents.sdk.RoomListDynamicEntriesController
import org.matrix.rustcomponents.sdk.RoomListEntriesDynamicFilterKind
import org.matrix.rustcomponents.sdk.RoomListEntriesListener
import org.matrix.rustcomponents.sdk.RoomListEntriesUpdate
import org.matrix.rustcomponents.sdk.RoomListEntriesWithDynamicAdaptersResult
import org.matrix.rustcomponents.sdk.RoomListService
import org.matrix.rustcomponents.sdk.RoomListServiceState
import org.matrix.rustcomponents.sdk.RoomListServiceStateListener
import org.matrix.rustcomponents.sdk.RoomPreset
import org.matrix.rustcomponents.sdk.RoomVisibility
import org.matrix.rustcomponents.sdk.Session
import org.matrix.rustcomponents.sdk.SlidingSyncVersion
import org.matrix.rustcomponents.sdk.SlidingSyncVersionBuilder
import org.matrix.rustcomponents.sdk.SyncService
import org.matrix.rustcomponents.sdk.SyncServiceState
import org.matrix.rustcomponents.sdk.SyncServiceStateObserver
import org.matrix.rustcomponents.sdk.TaskHandle
import org.matrix.rustcomponents.sdk.Timeline
import org.matrix.rustcomponents.sdk.TimelineDiff
import org.matrix.rustcomponents.sdk.TimelineItem
import org.matrix.rustcomponents.sdk.TimelineItemContent
import org.matrix.rustcomponents.sdk.TimelineListener
import org.matrix.rustcomponents.sdk.UploadParameters
import org.matrix.rustcomponents.sdk.UploadSource
import org.matrix.rustcomponents.sdk.VerificationState
import org.matrix.rustcomponents.sdk.messageEventContentFromMarkdown
import java.io.File
import java.util.Locale
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** app_id dei pusher Matrix registrati da Confluo. */
const val PUSHER_APP_ID = "it.farnararo.confluo"
private const val INITIAL_SYNC_AUTO_READ_WINDOW_MS = 180_000L
private const val POST_LINK_SYNC_INITIAL_MS = 90_000L
private const val POST_LINK_SYNC_IDLE_EXTEND_MS = 45_000L
private const val POST_LINK_SYNC_MAX_MS = 300_000L
private const val TEARDOWN_TIMEOUT_MS = 5_000L
private const val FRESH_ROOMS_SETTLE_MS = 5_000L

/** Log di debug: contengono ID di stanze e utenti, quindi solo nelle build di debug. */
private fun logDebug(tag: String, message: String) {
    if (BuildConfig.DEBUG) Log.d(tag, message)
}

internal fun effectiveUnreadCount(rawUnreadCount: Int, isLatestFromMe: Boolean): Int {
    return if (isLatestFromMe) 0 else rawUnreadCount.coerceAtLeast(0)
}

private val CUSTOM_BRIDGE_SELF_GHOST_NETWORKS = setOf(
    BridgeNetwork.SUBITO,
    BridgeNetwork.VINTED,
    BridgeNetwork.EBAY,
    BridgeNetwork.AIRBNB,
    BridgeNetwork.WALLAPOP,
)

internal fun isOwnCustomBridgeGhost(
    senderUserId: String,
    senderDisplayName: String?,
    homeserverDomain: String?,
): Boolean {
    if (!senderDisplayName.equals("Tu", ignoreCase = true) || homeserverDomain.isNullOrBlank()) return false
    val network = BridgeNetworkDetector.detectBridgeGhostNetwork(senderUserId, homeserverDomain)
    return network in CUSTOM_BRIDGE_SELF_GHOST_NETWORKS
}

internal fun findOwnBridgeGhostIds(
    dmGhostsByNetwork: Map<BridgeNetwork, List<Set<String>>>,
): Set<String> {
    val result = mutableSetOf<String>()
    for ((network, roomGhostSets) in dmGhostsByNetwork) {
        if (network == BridgeNetwork.EMAIL) continue
        // Deduplica le coppie di membri e scarta i sottoinsiemi stretti (es. una stanza
        // duplicata dove ha parlato solo il peer) così stanze duplicate su Vinted/Subito
        // non fanno scambiare il peer per noi, ma supportiamo più ghost propri sulla stessa
        // rete (es. WhatsApp numero di telefono + LID).
        val distinctSets = roomGhostSets.filter { it.isNotEmpty() }.distinct()
        val maximalSets = distinctSets.filter { candidate ->
            distinctSets.none { other -> other.size > candidate.size && other.containsAll(candidate) }
        }
        if (maximalSets.size < 2) continue
        val counts = mutableMapOf<String, Int>()
        for (ghosts in maximalSets) {
            for (uid in ghosts) {
                counts[uid] = (counts[uid] ?: 0) + 1
            }
        }
        for ((uid, count) in counts) {
            if (count >= 2) {
                result.add(uid)
            }
        }
    }
    return result
}

private val LEGACY_SERVICE_PREVIEW_TEXTS = setOf("Cambio membri", "Profilo aggiornato")

internal fun isLegacyServicePreviewText(text: String): Boolean =
    text.trim() in LEGACY_SERVICE_PREVIEW_TEXTS

internal data class RoomMessagePreview(
    val text: String,
    val timestampMs: Long,
    val senderId: String? = null,
    val isOwn: Boolean = false,
    val isLocalPending: Boolean = false,
)

internal data class ResolvedRoomPreview(
    val text: String,
    val timestampMs: Long,
    val isFromMe: Boolean,
    val needsTimelineFallback: Boolean,
)

internal fun resolveRoomPreview(
    livePreview: RoomMessagePreview?,
    serviceEventTimestampMs: Long,
    cachedPreview: RoomMessagePreview?,
    currentUserId: String?,
    ownGhostIds: Set<String>,
): ResolvedRoomPreview {
    if (livePreview != null) {
        val fromMe = livePreview.isLocalPending ||
            livePreview.isOwn ||
            (currentUserId != null && livePreview.senderId == currentUserId) ||
            (livePreview.senderId != null && livePreview.senderId in ownGhostIds)
        return ResolvedRoomPreview(
            text = livePreview.text,
            timestampMs = livePreview.timestampMs,
            isFromMe = fromMe,
            needsTimelineFallback = false,
        )
    }
    if (cachedPreview != null) {
        val fromMe = cachedPreview.isOwn ||
            (currentUserId != null && cachedPreview.senderId == currentUserId) ||
            (cachedPreview.senderId != null && cachedPreview.senderId in ownGhostIds)
        return ResolvedRoomPreview(
            text = cachedPreview.text,
            timestampMs = cachedPreview.timestampMs,
            isFromMe = fromMe,
            needsTimelineFallback = false,
        )
    }
    return ResolvedRoomPreview(
        text = "",
        timestampMs = serviceEventTimestampMs,
        isFromMe = false,
        needsTimelineFallback = serviceEventTimestampMs > 0L,
    )
}

class MatrixClientManager(
    private val context: Context,
    private val sessionStore: SessionStore,
) {
    /** Scope di processo: solo per lavori non legati alla sessione (es. lettura rubrica). */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var currentIncognitoSettings: IncognitoSettings = IncognitoSettings()

    init {
        scope.launch {
            sessionStore.incognitoSettingsFlow.collect { settings ->
                currentIncognitoSettings = settings
            }
        }
    }

    fun updateIncognitoSettings(settings: IncognitoSettings) {
        currentIncognitoSettings = settings
    }

    fun isRoomIncognito(roomId: String): Boolean =
        IncognitoPolicy.isIncognito(currentIncognitoSettings, roomId)

    /**
     * Scope della sessione Matrix corrente: viene cancellato in [releaseSession] (logout, clear cache,
     * attach fallito), così nessun lavoro della sessione precedente sopravvive al teardown.
     */
    @Volatile
    private var sessionJob: Job = SupervisorJob()

    @Volatile
    private var sessionScope: CoroutineScope = CoroutineScope(sessionJob + Dispatchers.IO)

    /** Incrementata a ogni teardown: i lavori della sessione precedente non devono più scrivere. */
    private val sessionGeneration = AtomicLong(0)

    private val clientMutex = Mutex()
    private val contactNameResolver = ContactNameResolver(context)
    private val roomCacheStore = RoomCacheStore(context)

    private val _deviceContacts = MutableStateFlow<List<DeviceContact>>(emptyList())

    /** Rubrica del dispositivo, caricata su Dispatchers.IO. */
    val deviceContactsFlow: StateFlow<List<DeviceContact>> = _deviceContacts.asStateFlow()
    private val contactsLoading = AtomicBoolean(false)

    /**
     * Contatti in cache, senza mai interrogare la rubrica sul thread chiamante (può essere Main):
     * se non ancora caricati restituisce una lista vuota e avvia il caricamento in background.
     */
    val deviceContacts: List<DeviceContact>
        get() = contactNameResolver.cachedDeviceContacts() ?: run {
            requestDeviceContactsLoad()
            emptyList()
        }

    private fun requestDeviceContactsLoad() {
        if (!contactsLoading.compareAndSet(false, true)) return
        scope.launch {
            try {
                _deviceContacts.value = contactNameResolver.loadDeviceContacts()
            } finally {
                contactsLoading.set(false)
            }
        }
    }

    /** Legge la rubrica su Dispatchers.IO e aggiorna [deviceContactsFlow]. */
    private suspend fun loadDeviceContacts(): List<DeviceContact> =
        contactNameResolver.loadDeviceContacts().also { _deviceContacts.value = it }

    fun refreshContacts() {
        contactNameResolver.clearCache()
        requestDeviceContactsLoad()
        scheduleRoomRefresh()
    }

    @Volatile
    private var client: Client? = null
    private var syncService: SyncService? = null
    private var roomListService: RoomListService? = null
    private var allRoomsList: RoomList? = null
    private var roomEntriesResult: RoomListEntriesWithDynamicAdaptersResult? = null
    private var roomListController: RoomListDynamicEntriesController? = null
    private var roomListStateHandle: TaskHandle? = null
    private var loadedRoomPages = 1

    /** Serializza tutte le modifiche (read-modify-write) del payload delle chat unite. */
    private val mergedMutex = Mutex()

    /**
     * Diventa true solo dopo aver letto l'account data remoto dopo la prima sync della sessione:
     * prima di allora non scriviamo nulla sul server, per non sovrascrivere le chat unite dell'utente.
     */
    @Volatile
    private var remoteMergedLoaded = false
    private val mergedReconcileStarted = AtomicBoolean(false)

    /** Scritture di account data serializzate: vince sempre l'ultima (canale conflated). */
    @Volatile
    private var accountDataWrites: Channel<String>? = null

    @Volatile
    private var lastAutoMergeInput: Any? = null

    @Volatile
    private var lastPersistedRooms: List<ChatRoomSummary>? = null

    private val syncControlMutex = Mutex()

    @Volatile
    private var syncPausedInBackground = false

    /** True quando la lista stanze ha ricevuto almeno una risposta dal server in questa sessione. */
    private val roomListSynced = MutableStateFlow(false)
    private val roomsRefreshCount = MutableStateFlow(0L)

    private companion object {
        const val ROOM_PAGE_SIZE = 150
        const val MAX_ROOM_PAGES = 10
        val mergeJson = Json { ignoreUnknownKeys = true }
    }

    private val _mergedPayload = MutableStateFlow(MergedChatsPayload())
    val mergedPayload: StateFlow<MergedChatsPayload> = _mergedPayload.asStateFlow()

    private val autoMarkedOwnReadTimestamps = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val initialSyncAutoReadDeadlines = java.util.concurrent.ConcurrentHashMap<BridgeNetwork, Long>()
    private val postLinkSyncDeadlines = java.util.concurrent.ConcurrentHashMap<BridgeNetwork, Long>()
    private val postLinkSyncStartedAt = java.util.concurrent.ConcurrentHashMap<BridgeNetwork, Long>()
    private val postLinkSyncLastCount = java.util.concurrent.ConcurrentHashMap<BridgeNetwork, Int>()
    private var postLinkSyncExpiryJob: Job? = null
    private val ownBridgeGhostIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val confirmedOwnCustomGhosts = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val dmRoomNonBotMembersCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Int, Set<String>>>()
    private val lastValidMessageCache = java.util.concurrent.ConcurrentHashMap<String, RoomMessagePreview>()
    private val previewFallbackAttemptedRooms = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val previewFallbackQueue = ArrayDeque<String>()
    private val previewFallbackQueuedIds = mutableSetOf<String>()
    private var previewFallbackJob: Job? = null
    private var syncStateHandle: TaskHandle? = null
    private var roomEntriesHandle: TaskHandle? = null
    private val attemptedAutoJoinRooms = mutableSetOf<String>()
    private val pendingAutoJoinQueue = ArrayDeque<Room>()
    private val pendingAutoJoinNetworks = mutableMapOf<String, BridgeNetwork>()
    private var autoJoinTotalCount = 0
    private var autoJoinCompletedCount = 0
    private var autoJoinJob: Job? = null
    private var hasCompletedInitialRoomRefresh = false

    private val rawRooms = mutableListOf<Room>()
    private val hiddenLeavingRoomIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val optimisticReadTracker = OptimisticReadTracker()
    private val refreshLock = Any()
    private var refreshJob: Job? = null
    private var refreshDirty = false
    private var syncRetryJob: Job? = null
    private var syncRetryCount = 0

    private val _isLoggedIn = MutableStateFlow(false)
    val isLoggedIn: StateFlow<Boolean> = _isLoggedIn.asStateFlow()

    private val _currentUserId = MutableStateFlow<String?>(null)
    val currentUserId: StateFlow<String?> = _currentUserId.asStateFlow()

    private val _homeserverDomain = MutableStateFlow("")
    val homeserverDomain: StateFlow<String> = _homeserverDomain.asStateFlow()

    private val _syncStatus = MutableStateFlow(SyncStatus.DISCONNECTED)
    val syncStatus: StateFlow<SyncStatus> = _syncStatus.asStateFlow()

    private val _rooms = MutableStateFlow<List<ChatRoomSummary>>(emptyList())
    val rooms: StateFlow<List<ChatRoomSummary>> = _rooms.asStateFlow()

    private val _bridgeStatuses = MutableStateFlow<List<BridgeStatus>>(emptyList())
    val bridgeStatuses: StateFlow<List<BridgeStatus>> = _bridgeStatuses.asStateFlow()

    private val provisionedNetworks = MutableStateFlow<Map<BridgeNetwork, Boolean>>(emptyMap())

    private val _initialSyncState = MutableStateFlow(InitialSyncState())
    val initialSyncState: StateFlow<InitialSyncState> = _initialSyncState.asStateFlow()

    private val disconnectedBridges = MutableStateFlow<Set<BridgeNetwork>>(emptySet())

    private val _recoveryState = MutableStateFlow("UNKNOWN")
    val recoveryState: StateFlow<String> = _recoveryState.asStateFlow()

    private val _verificationState = MutableStateFlow("UNKNOWN")
    val verificationState: StateFlow<String> = _verificationState.asStateFlow()

    suspend fun tryRestoreSession(): Boolean = clientMutex.restoreUnlessAttached(isAttached = { client != null }) {
        withContext(Dispatchers.IO) {
            val saved = sessionStore.loadSession() ?: return@withContext false
            var builtClient: Client? = null
            try {
                val c = buildClient(saved.homeserverUrl, discover = false)
                builtClient = c
                c.restoreSession(saved)
                attachClient(c)
                true
            } catch (err: Exception) {
                Log.w("ConfluoMatrix", "tryRestoreSession failed", err)
                builtClient?.let { runCatching { it.destroy() } }
                false
            }
        }
    }

    suspend fun login(
        homeserverUrl: String,
        username: String,
        password: String,
    ): Result<Unit> = clientMutex.withLock {
        withContext(Dispatchers.IO) {
            runCatching {
                val server = homeserverUrl.trim().removeSuffix("/")
                require(server.isNotEmpty()) { "Inserisci il server Matrix" }
                // Nessun client deve restare vivo mentre cancelliamo gli store su disco.
                releaseSession()
                // Un nuovo login crea una nuova sessione/device: rimuovi eventuali residui
                // dello store SQLite precedente che farebbero fallire builtClient.login().
                clearLocalMatrixStores()
                val builtClient = buildClient(server)
                try {
                    builtClient.login(
                        username = username.trim(),
                        password = password,
                        initialDeviceName = "Confluo Android",
                        deviceId = null,
                    )
                    sessionStore.saveSession(builtClient.session())
                } catch (err: Throwable) {
                    runCatching { builtClient.destroy() }
                    throw err
                }
                attachClient(builtClient)
            }.onFailure { err ->
                Log.e("ConfluoMatrix", "Login failed", err)
            }
        }
    }

    suspend fun loginWithToken(
        homeserverUrl: String,
        loginToken: String,
    ): Result<Unit> = clientMutex.withLock {
        withContext(Dispatchers.IO) {
            runCatching {
                val rawServer = homeserverUrl.trim().removeSuffix("/")
                require(rawServer.isNotEmpty()) { "Server Matrix mancante nel QR" }
                val server = if (rawServer.startsWith("http://") || rawServer.startsWith("https://")) {
                    rawServer
                } else {
                    "https://$rawServer"
                }
                val token = loginToken.trim()
                require(token.isNotEmpty()) { "Token di accesso mancante" }

                val conn = (URL("$server/_matrix/client/v3/login").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 15_000
                    readTimeout = 15_000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Accept", "application/json")
                }
                val payload = JSONObject()
                    .put("type", "m.login.token")
                    .put("token", token)
                    .put("initial_device_display_name", "Confluo Android")
                    .toString()
                val responseBody = try {
                    conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                    val status = conn.responseCode
                    val stream = if (status in 200..299) conn.inputStream else conn.errorStream
                    val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                    if (status !in 200..299) {
                        val apiErr = runCatching { JSONObject(body).optString("error") }
                            .getOrNull()
                            ?.takeIf { it.isNotBlank() }
                        if (status == 401 || status == 403) {
                            error("Token QR scaduto o già usato. Inserisci la password o genera un nuovo QR.")
                        }
                        error(apiErr ?: "Accesso con QR non riuscito (HTTP $status)")
                    }
                    body
                } finally {
                    conn.disconnect()
                }

                val json = JSONObject(responseBody)
                val accessToken = json.optString("access_token").takeIf { it.isNotBlank() }
                    ?: error("Risposta login priva di access_token")
                val userId = json.optString("user_id").takeIf { it.isNotBlank() }
                    ?: error("Risposta login priva di user_id")
                val deviceId = json.optString("device_id").takeIf { it.isNotBlank() }
                    ?: "CONFLUO_ANDROID"
                val refreshToken = json.optString("refresh_token").takeIf { it.isNotBlank() }

                releaseSession()
                clearLocalMatrixStores()
                val builtClient = buildClient(server, discover = false)
                try {
                    val session = Session(
                        accessToken = accessToken,
                        refreshToken = refreshToken,
                        userId = userId,
                        deviceId = deviceId,
                        homeserverUrl = server,
                        oauthData = null,
                        slidingSyncVersion = SlidingSyncVersion.STABLE,
                    )
                    builtClient.restoreSession(session)
                    sessionStore.saveSession(builtClient.session())
                } catch (err: Throwable) {
                    runCatching { builtClient.destroy() }
                    throw err
                }
                attachClient(builtClient)
            }.onFailure { err ->
                Log.e("ConfluoMatrix", "Token login failed", err)
            }
        }
    }

    suspend fun logout() = clientMutex.withLock {
        withContext(Dispatchers.IO) {
            teardownClientAndClearCaches(logoutFromServer = true)
        }
    }

    suspend fun clearCacheAndResync(): Result<Unit> = clientMutex.withLock {
        withContext(Dispatchers.IO) {
            runCatching {
                teardownClientAndClearCaches(logoutFromServer = false)
                contactNameResolver.clearCache()
                val saved = sessionStore.loadSession()
                    ?: error("Nessuna sessione salvata")
                val builtClient = buildClient(saved.homeserverUrl, discover = false)
                try {
                    builtClient.restoreSession(saved)
                } catch (err: Throwable) {
                    runCatching { builtClient.destroy() }
                    throw err
                }
                attachClient(builtClient)
            }.onFailure { err ->
                Log.e("ConfluoMatrix", "clearCacheAndResync failed", err)
            }
        }
    }

    private suspend fun teardownClientAndClearCaches(logoutFromServer: Boolean) {
        releaseSession { oldClient, oldSync ->
            if (logoutFromServer) {
                runCatching { oldClient.logout() }
                    .onFailure { Log.w("ConfluoMatrix", "Server logout failed", it) }
            } else if (oldSync != null) {
                // Svuota stato ed event cache tramite l'SDK, che azzera anche la posizione sliding sync.
                // Cancellare i file a mano lascia la connessione sliding sync a metà: il server manda solo
                // aggiornamenti per stanze che l'SDK non conosce più e l'inbox resta vuota.
                runCatching { oldClient.clearCaches(oldSync) }
                    .onFailure { Log.w("ConfluoMatrix", "clearCaches failed", it) }
            }
        }
        resetSessionState(clearAccount = logoutFromServer)
        if (logoutFromServer) {
            sessionStore.clearSession()
            NotificationHelper.cancelAccountNotifications(context)
        }
        roomCacheStore.clear()
        InboxWidgetUpdater.clear(context)
        // Solo ora che il client è distrutto possiamo cancellare gli store su disco. Senza logout la
        // sessione (stesso device_id) continua: gli store restano, ci ha già pensato clearCaches, e lo
        // store crypto con le chiavi Olm/Megolm del dispositivo non va mai toccato.
        if (logoutFromServer) clearLocalMatrixStores()
    }

    /**
     * Chiude la sessione in memoria: invalida la generazione (i lavori in corso non scrivono più),
     * cancella i job della sessione, ferma la sync e distrugge gli oggetti dell'SDK.
     * Non tocca gli store su disco né lo stato esposto alla UI (vedi [resetSessionState]).
     * [beforeDestroy] riceve il client ancora vivo, dopo lo stop della sync (es. per il logout sul server).
     */
    private suspend fun releaseSession(beforeDestroy: suspend (Client, SyncService?) -> Unit = { _, _ -> }) {
        sessionGeneration.incrementAndGet()
        val oldJob = sessionJob
        val newJob = SupervisorJob()
        sessionJob = newJob
        sessionScope = CoroutineScope(newJob + Dispatchers.IO)
        oldJob.cancel()
        synchronized(refreshLock) {
            refreshJob = null
            refreshDirty = false
        }
        syncRetryJob = null
        syncRetryCount = 0
        autoJoinJob = null
        accountDataWrites?.close()
        accountDataWrites = null
        remoteMergedLoaded = false
        mergedReconcileStarted.set(false)
        roomListSynced.value = false
        syncPausedInBackground = false
        lastAutoMergeInput = null
        lastPersistedRooms = null

        val oldClient = client
        val oldSync = syncService
        val oldRoomListService = roomListService
        val oldRoomsList = allRoomsList
        val oldEntriesResult = roomEntriesResult
        val oldController = roomListController
        val handles = listOfNotNull(syncStateHandle, roomEntriesHandle, roomListStateHandle)
        client = null
        syncService = null
        roomListService = null
        allRoomsList = null
        roomEntriesResult = null
        roomListController = null
        syncStateHandle = null
        roomEntriesHandle = null
        roomListStateHandle = null
        loadedRoomPages = 1

        handles.forEach { runCatching { it.cancel() } }
        if (oldSync != null) {
            runCatching { withTimeoutOrNull(TEARDOWN_TIMEOUT_MS) { oldSync.stop() } }
                .onFailure { Log.w("ConfluoMatrix", "SyncService stop failed", it) }
        }
        if (oldClient != null) beforeDestroy(oldClient, oldSync)
        // Attendi che i lavori cancellati escano dalle chiamate FFI prima di distruggere gli oggetti.
        withTimeoutOrNull(TEARDOWN_TIMEOUT_MS) { oldJob.join() }

        val oldRooms = synchronized(rawRooms) {
            rawRooms.toList().also { rawRooms.clear() }
        }
        val queuedRooms = synchronized(attemptedAutoJoinRooms) {
            pendingAutoJoinQueue.toList().also { pendingAutoJoinQueue.clear() }
        }
        handles.forEach { runCatching { it.destroy() } }
        oldController?.let { runCatching { it.destroy() } }
        oldEntriesResult?.let { runCatching { it.destroy() } }
        oldRoomsList?.let { runCatching { it.destroy() } }
        oldRoomListService?.let { runCatching { it.destroy() } }
        oldSync?.let { runCatching { it.destroy() } }
        (oldRooms + queuedRooms).distinct().forEach { runCatching { it.destroy() } }
        oldClient?.let { runCatching { it.destroy() } }
    }

    /** Azzera lo stato derivato dalla sessione. Con [clearAccount] anche lo stato dell'account (logout). */
    private fun resetSessionState(clearAccount: Boolean) {
        hiddenLeavingRoomIds.clear()
        optimisticReadTracker.clearAll()
        initialSyncAutoReadDeadlines.clear()
        postLinkSyncDeadlines.clear()
        postLinkSyncStartedAt.clear()
        postLinkSyncLastCount.clear()
        postLinkSyncExpiryJob?.cancel()
        postLinkSyncExpiryJob = null
        synchronized(attemptedAutoJoinRooms) {
            attemptedAutoJoinRooms.clear()
            pendingAutoJoinQueue.clear()
            pendingAutoJoinNetworks.clear()
            autoJoinTotalCount = 0
            autoJoinCompletedCount = 0
        }
        autoMarkedOwnReadTimestamps.clear()
        ownBridgeGhostIds.clear()
        confirmedOwnCustomGhosts.clear()
        dmRoomNonBotMembersCache.clear()
        lastValidMessageCache.clear()
        previewFallbackAttemptedRooms.clear()
        synchronized(previewFallbackQueue) {
            previewFallbackQueue.clear()
            previewFallbackQueuedIds.clear()
            previewFallbackJob?.cancel()
            previewFallbackJob = null
        }
        syncedDmMemberRoomIds.clear()
        hasCompletedInitialRoomRefresh = false
        _rooms.value = emptyList()
        _mergedPayload.value = MergedChatsPayload()
        _syncStatus.value = SyncStatus.DISCONNECTED
        _initialSyncState.value = InitialSyncState()
        if (clearAccount) {
            disconnectedBridges.value = emptySet()
            provisionedNetworks.value = emptyMap()
            _bridgeStatuses.value = emptyList()
            _currentUserId.value = null
            _isLoggedIn.value = false
            _recoveryState.value = "UNKNOWN"
            _verificationState.value = "UNKNOWN"
        }
    }

    private fun clearLocalMatrixStores() {
        File(context.filesDir, "matrix_data").deleteRecursively()
        File(context.cacheDir, "matrix_cache").deleteRecursively()
    }

    /**
     * Al login accetta sia un nome server (example.com, risolto via .well-known) sia un URL completo.
     * Al ripristino usa l'URL salvato senza scoperta, così funziona anche offline.
     */
    private suspend fun buildClient(serverNameOrUrl: String, discover: Boolean = true): Client {
        val dataDir = File(context.filesDir, "matrix_data").apply { mkdirs() }
        val cacheDir = File(context.cacheDir, "matrix_cache").apply { mkdirs() }
        val builder = ClientBuilder()
        return (if (discover) builder.serverNameOrHomeserverUrl(serverNameOrUrl) else builder.homeserverUrl(serverNameOrUrl))
            .sessionPaths(dataDir.absolutePath, cacheDir.absolutePath)
            .slidingSyncVersionBuilder(SlidingSyncVersionBuilder.DISCOVER)
            .autoEnableCrossSigning(true)
            .autoEnableBackups(true)
            .build()
    }

    /**
     * Collega il client alla UI e avvia la sync. [client] e [isLoggedIn] vengono impostati solo
     * dopo l'avvio della sync: se qualcosa fallisce la sessione viene chiusa e lo stato azzerato,
     * così il manager non resta mai "mezzo collegato". In caso di errore [builtClient] viene distrutto.
     */
    private suspend fun attachClient(builtClient: Client) {
        val gen = sessionGeneration.get()
        try {
            val uid = runCatching { builtClient.userId() }.getOrNull()
            _currentUserId.value = uid
            _homeserverDomain.value = runCatching { builtClient.userIdServerName() }.getOrNull()
                ?: uid?.substringAfter(":", "").orEmpty()
            _syncStatus.value = SyncStatus.CONNECTING
            hasCompletedInitialRoomRefresh = false
            val cachedRooms = roomCacheStore.loadRooms().map { cached ->
                if (isLegacyServicePreviewText(cached.lastMessage)) {
                    cached.copy(lastMessage = "")
                } else {
                    cached
                }
            }
            cachedRooms.forEach { cached ->
                if (cached.lastMessage.isNotBlank() && cached.lastTimestampMs > 0L) {
                    lastValidMessageCache[cached.id] = RoomMessagePreview(
                        text = cached.lastMessage,
                        timestampMs = cached.lastTimestampMs,
                    )
                }
            }
            if (cachedRooms.isNotEmpty()) {
                _rooms.value = cachedRooms
            }
            lastPersistedRooms = cachedRooms
            refreshInitialSyncState()

            refreshEncryptionStatus(builtClient)
            loadLocalMergedChats()
            startAccountDataWriter(builtClient)
            disconnectedBridges.value = sessionStore.loadDisconnectedBridges()
                .mapNotNull { name -> BridgeNetwork.entries.firstOrNull { it.name == name } }
                .toSet()
            updateBridgeStatuses(cachedRooms)

            val sync = builtClient.syncService().finish()
            syncService = sync

            syncStateHandle = sync.state(object : SyncServiceStateObserver {
                override fun onUpdate(state: SyncServiceState) {
                    if (gen != sessionGeneration.get()) return
                    onSyncServiceState(state)
                }
            })

            val rls = sync.roomListService()
            roomListService = rls
            roomListStateHandle = rls.state(object : RoomListServiceStateListener {
                override fun onUpdate(state: RoomListServiceState) {
                    if (gen != sessionGeneration.get()) return
                    onRoomListServiceState(builtClient, state, gen)
                }
            })
            val roomsList = rls.allRooms()
            allRoomsList = roomsList

            loadedRoomPages = 1
            val result = roomsList.entriesWithDynamicAdapters(
                pageSize = ROOM_PAGE_SIZE.toUInt(),
                listener = object : RoomListEntriesListener {
                    override fun onUpdate(roomEntriesUpdate: List<RoomListEntriesUpdate>) {
                        if (gen != sessionGeneration.get()) return
                        applyRoomListUpdates(roomEntriesUpdate)
                    }
                },
            )
            roomEntriesResult = result
            val controller = result.controller()
            roomListController = controller
            roomEntriesHandle = result.entriesStream()
            controller.setFilter(
                RoomListEntriesDynamicFilterKind.All(
                    listOf(
                        RoomListEntriesDynamicFilterKind.NonLeft,
                        RoomListEntriesDynamicFilterKind.NonSpace,
                    ),
                ),
            )

            sync.start()
            client = builtClient
            _isLoggedIn.value = true
            refreshInitialSyncState()
        } catch (err: Throwable) {
            Log.w("ConfluoMatrix", "attachClient failed, rolling back", err)
            withContext(NonCancellable) {
                releaseSession()
                runCatching { builtClient.destroy() }
                resetSessionState(clearAccount = true)
            }
            throw err
        }
    }

    private fun onSyncServiceState(state: SyncServiceState) {
        logDebug("ConfluoMatrix", "SyncService state -> $state")
        val mapped = when (state) {
            SyncServiceState.IDLE -> SyncStatus.CONNECTING
            SyncServiceState.RUNNING -> SyncStatus.RUNNING
            SyncServiceState.TERMINATED -> SyncStatus.DISCONNECTED
            SyncServiceState.ERROR -> SyncStatus.ERROR
            SyncServiceState.OFFLINE -> SyncStatus.OFFLINE
        }
        _syncStatus.value = mapped
        refreshInitialSyncState()
        if (state == SyncServiceState.RUNNING) {
            syncRetryCount = 0
            syncRetryJob?.cancel()
        } else if (state == SyncServiceState.ERROR && _isLoggedIn.value && syncRetryCount < 5) {
            val attempt = ++syncRetryCount
            syncRetryJob?.cancel()
            syncRetryJob = sessionScope.launch {
                delay(3000L * attempt)
                if (_isLoggedIn.value && _syncStatus.value == SyncStatus.ERROR) {
                    logDebug("ConfluoMatrix", "Retrying syncService.start() (attempt $attempt)")
                    runCatching { syncService?.start() }
                        .onFailure { Log.w("ConfluoMatrix", "Sync retry failed", it) }
                }
            }
        }
    }

    /**
     * La RoomListService passa a SETTING_UP/RUNNING dopo la prima risposta del server: da lì
     * l'account data remoto è affidabile e possiamo riconciliare le chat unite.
     */
    private fun onRoomListServiceState(c: Client, state: RoomListServiceState, gen: Long) {
        if (state != RoomListServiceState.SETTING_UP && state != RoomListServiceState.RUNNING) return
        roomListSynced.value = true
        if (remoteMergedLoaded || !mergedReconcileStarted.compareAndSet(false, true)) return
        sessionScope.launch { reconcileRemoteMergedChats(c, gen) }
    }

    /**
     * Ferma la sync se [shouldPause] è vero (valutato sotto lock). Usato dai worker in background
     * che hanno ripristinato la sessione solo per leggere i nuovi messaggi.
     */
    suspend fun pauseSyncIf(shouldPause: () -> Boolean) {
        syncControlMutex.withLock {
            if (!shouldPause()) return
            val sync = syncService ?: return
            syncPausedInBackground = true
            runCatching { withTimeoutOrNull(TEARDOWN_TIMEOUT_MS) { sync.stop() } }
                .onFailure { Log.w("ConfluoMatrix", "Background sync pause failed", it) }
        }
    }

    /** Riavvia la sync se era stata messa in pausa da [pauseSyncIf]. Restituisce true se l'ha riavviata. */
    suspend fun resumeSyncIfPaused(): Boolean = syncControlMutex.withLock {
        if (!syncPausedInBackground) return@withLock false
        syncPausedInBackground = false
        val sync = syncService ?: return@withLock false
        runCatching { sync.start() }
            .onFailure { Log.w("ConfluoMatrix", "Sync resume failed", it) }
            .isSuccess
    }

    /**
     * Attende che la lista stanze rifletta la sync con il server (al massimo [timeoutMs]).
     * Se la sync era già attiva aspetta il prossimo aggiornamento della lista (es. il messaggio del push).
     */
    suspend fun awaitFreshRooms(timeoutMs: Long): Boolean = withTimeoutOrNull(timeoutMs) {
        val alreadySynced = roomListSynced.value
        val base = roomsRefreshCount.value
        roomListSynced.first { it }
        if (alreadySynced) {
            roomsRefreshCount.first { it > base }
        } else {
            // La prima risposta porta con sé gli aggiornamenti della lista: aspetta il refresh successivo.
            val afterSync = roomsRefreshCount.value
            withTimeoutOrNull(FRESH_ROOMS_SETTLE_MS) { roomsRefreshCount.first { it > afterSync } }
        }
        true
    } ?: false

    /**
     * Registra sul homeserver un pusher HTTP che invia le notifiche (`event_id_only`) al gateway
     * push Matrix Sygnal (es. https://push.getconfluo.it/_matrix/push/v1/notify) con pushkey = token FCM.
     */
    suspend fun registerPusher(endpoint: String, gatewayUrl: String): Result<Unit> = withContext(Dispatchers.IO) {
        val c = client ?: return@withContext Result.failure(IllegalStateException("Non connesso"))
        runCatching {
            c.setPusher(
                identifiers = PusherIdentifiers(pushkey = endpoint, appId = PUSHER_APP_ID),
                kind = PusherKind.Http(
                    HttpPusherData(url = gatewayUrl, format = PushFormat.EVENT_ID_ONLY, defaultPayload = null),
                ),
                appDisplayName = "Confluo",
                deviceDisplayName = "Confluo Android",
                profileTag = null,
                lang = Locale.getDefault().toLanguageTag(),
                append = false,
            )
        }
    }

    suspend fun unregisterPusher(endpoint: String): Result<Unit> = withContext(Dispatchers.IO) {
        val c = client ?: return@withContext Result.failure(IllegalStateException("Non connesso"))
        runCatching {
            c.deletePusher(PusherIdentifiers(pushkey = endpoint, appId = PUSHER_APP_ID))
        }
    }

    private fun refreshEncryptionStatus(c: Client) {
        runCatching {
            val enc = c.encryption()
            _recoveryState.value = when (enc.recoveryState()) {
                RecoveryState.ENABLED -> "ENABLED"
                RecoveryState.DISABLED -> "DISABLED"
                RecoveryState.INCOMPLETE -> "INCOMPLETE"
                RecoveryState.UNKNOWN -> "UNKNOWN"
            }
            _verificationState.value = when (enc.verificationState()) {
                VerificationState.VERIFIED -> "VERIFIED"
                VerificationState.UNVERIFIED -> "UNVERIFIED"
                VerificationState.UNKNOWN -> "UNKNOWN"
            }
        }
    }

    suspend fun recoverEncryption(recoveryKey: String): Result<Unit> = withContext(Dispatchers.IO) {
        val c = client ?: return@withContext Result.failure(IllegalStateException("Non connesso"))
        runCatching {
            c.encryption().recover(recoveryKey.trim())
            refreshEncryptionStatus(c)
        }
    }

    private fun applyRoomListUpdates(updates: List<RoomListEntriesUpdate>) {
        synchronized(rawRooms) {
            logDebug("ConfluoMatrix", "applyRoomListUpdates: updates=${updates.size}, rawBefore=${rawRooms.size}")
            for (update in updates) {
                when (update) {
                    is RoomListEntriesUpdate.Reset -> {
                        // Non azzerare hiddenLeavingRoomIds: le stanze che stiamo lasciando
                        // ricomparirebbero finché il server non conferma l'uscita.
                        rawRooms.clear()
                        rawRooms.addAll(update.values)
                    }
                    is RoomListEntriesUpdate.Append -> rawRooms.addAll(update.values)
                    is RoomListEntriesUpdate.PushBack -> rawRooms.add(update.value)
                    is RoomListEntriesUpdate.PushFront -> rawRooms.add(0, update.value)
                    is RoomListEntriesUpdate.Insert -> {
                        val idx = update.index.toInt().coerceIn(0, rawRooms.size)
                        rawRooms.add(idx, update.value)
                    }
                    is RoomListEntriesUpdate.Set -> {
                        val idx = update.index.toInt()
                        if (idx in rawRooms.indices) rawRooms[idx] = update.value
                    }
                    is RoomListEntriesUpdate.Remove -> {
                        val idx = update.index.toInt()
                        if (idx in rawRooms.indices) rawRooms.removeAt(idx)
                    }
                    is RoomListEntriesUpdate.PopBack -> if (rawRooms.isNotEmpty()) rawRooms.removeAt(rawRooms.lastIndex)
                    is RoomListEntriesUpdate.PopFront -> if (rawRooms.isNotEmpty()) rawRooms.removeAt(0)
                    is RoomListEntriesUpdate.Truncate -> {
                        val len = update.length.toInt()
                        while (rawRooms.size > len) rawRooms.removeAt(rawRooms.lastIndex)
                    }
                    is RoomListEntriesUpdate.Clear -> rawRooms.clear()
                }
            }
        }
        val shouldLoadNextPage = synchronized(rawRooms) {
            if (rawRooms.size >= loadedRoomPages * ROOM_PAGE_SIZE && loadedRoomPages < MAX_ROOM_PAGES) {
                loadedRoomPages++
                true
            } else {
                false
            }
        }
        if (shouldLoadNextPage) {
            sessionScope.launch {
                runCatching { roomListController?.addOnePage() }
                    .onFailure { Log.w("ConfluoMatrix", "addOnePage failed", it) }
            }
        }
        scheduleRoomRefresh()
    }

    private fun scheduleRoomRefresh() {
        synchronized(refreshLock) {
            refreshDirty = true
            if (refreshJob?.isActive == true) return
            refreshJob = sessionScope.launch {
                while (true) {
                    synchronized(refreshLock) {
                        if (!refreshDirty) {
                            refreshJob = null
                            return@launch
                        }
                    }
                    delay(250)
                    synchronized(refreshLock) {
                        refreshDirty = false
                    }
                    refreshRoomsOnce()
                }
            }
        }
    }

    private suspend fun refreshRoomsOnce() {
            val gen = sessionGeneration.get()
            val snapshot = synchronized(rawRooms) { rawRooms.toList() }
            val joinedRooms = mutableListOf<Room>()
            val pendingBridgeInvites = mutableListOf<Pair<Room, BridgeNetwork>>()
            val domain = _homeserverDomain.value
            for (room in snapshot) {
                val roomId = runCatching { room.id() }.getOrNull() ?: continue
                val membership = runCatching { room.membership() }.getOrNull()
                if (roomId in hiddenLeavingRoomIds) {
                    if (membership != null && membership != Membership.JOINED) {
                        hiddenLeavingRoomIds.remove(roomId)
                    }
                    continue
                }
                if (membership == Membership.INVITED) {
                    val inviteNetwork = detectBridgeInviteNetwork(room, domain)
                    if (inviteNetwork != null && inviteNetwork !in disconnectedBridges.value) {
                        pendingBridgeInvites.add(room to inviteNetwork)
                    }
                    continue
                }
                if (membership != null && membership != Membership.JOINED) {
                    continue
                }
                joinedRooms.add(room)
            }
            refreshOwnBridgeGhostIds(joinedRooms, domain, _currentUserId.value)
            val summaries = mutableListOf<ChatRoomSummary>()
            for (room in joinedRooms) {
                runCatching { mapRoomSummary(room) }
                    .onFailure { err ->
                        if (err is kotlinx.coroutines.CancellationException) throw err
                        Log.w("ConfluoMatrix", "mapRoomSummary failed", err)
                    }
                    .getOrNull()
                    ?.let { summaries.add(it) }
            }
            val bots = summaries.count { it.isBridgeBotRoom }
            val lowPrio = summaries.count { it.isLowPriority }
            logDebug("ConfluoMatrix", "scheduleRoomRefresh: snapshot=${snapshot.size}, mapped=${summaries.size}, bots=$bots, lowPrio=$lowPrio, bridgeInvites=${pendingBridgeInvites.size}")
            val sorted = summaries.sortedWith(
                compareByDescending<ChatRoomSummary> { it.isPinned }
                    .thenByDescending { it.lastTimestampMs },
            )
            // Un teardown (logout/clear cache) nel frattempo: non scrivere dati della sessione vecchia.
            if (gen != sessionGeneration.get()) return
            val finalSorted = sorted.map { room ->
                if ((room.unreadCount > 0 || room.isMarkedUnread) &&
                    optimisticReadTracker.shouldSuppressUnread(
                        roomId = room.id,
                        rawUnreadCount = room.unreadCount,
                        rawIsMarkedUnread = room.isMarkedUnread,
                        lastTimestampMs = room.lastTimestampMs,
                    )
                ) {
                    room.copy(unreadCount = 0, isMarkedUnread = false)
                } else {
                    room
                }
            }
            val isFirstRefresh = !hasCompletedInitialRoomRefresh
            _rooms.value = finalSorted
            hasCompletedInitialRoomRefresh = true
            roomsRefreshCount.value = roomsRefreshCount.value + 1
            if (finalSorted != lastPersistedRooms) {
                lastPersistedRooms = finalSorted
                roomCacheStore.saveRooms(finalSorted)
                sessionScope.launch {
                    if (gen == sessionGeneration.get()) InboxWidgetUpdater.update(context, finalSorted)
                }
            }
            updateBridgeStatuses(finalSorted)
            runAutoMergeIfEnabled(finalSorted)
            if (pendingBridgeInvites.isNotEmpty()) {
                // Al primo refresh gli inviti pendenti non indicano un bridge appena collegato.
                if (!isFirstRefresh) {
                    val existingChatsByNet = _rooms.value
                        .filter { !it.isBridgeBotRoom && it.network != BridgeNetwork.MATRIX }
                        .map { it.network }
                        .toSet()
                    val connectedNets = _bridgeStatuses.value
                        .filter { it.isConnected && !it.isSyncing }
                        .map { it.network }
                        .toSet()
                    pendingBridgeInvites
                        .map { it.second }
                        .distinct()
                        .filter { it !in existingChatsByNet && it !in connectedNets }
                        .forEach { beginBridgeInitialSync(it) }
                }
                enqueueBridgeAutoJoins(pendingBridgeInvites)
            }
    }

    private suspend fun detectBridgeInviteNetwork(room: Room, homeserverDomain: String): BridgeNetwork? {
        val info = runCatching { room.roomInfo() }.getOrNull() ?: return null
        val inviterId = runCatching { room.inviter()?.userId }.getOrNull()
        val candidateIds = buildList {
            if (!inviterId.isNullOrBlank()) add(inviterId)
            info.serviceMembers.forEach { add(it) }
            info.heroes.forEach { add(it.userId) }
        }
        return candidateIds.firstNotNullOfOrNull {
            BridgeNetworkDetector.detectBridgeNetworkFromUserId(it, homeserverDomain)
        }
    }

    private fun cancelPendingAutoJoinsForNetwork(network: BridgeNetwork) {
        synchronized(attemptedAutoJoinRooms) {
            val matchingRoomIds = pendingAutoJoinNetworks
                .filterValues { it == network }
                .keys
                .toSet()
            if (matchingRoomIds.isEmpty()) return

            var removedFromQueue = 0
            val iter = pendingAutoJoinQueue.iterator()
            while (iter.hasNext()) {
                if (iter.next().id() in matchingRoomIds) {
                    iter.remove()
                    removedFromQueue++
                }
            }
            matchingRoomIds.forEach { roomId ->
                pendingAutoJoinNetworks.remove(roomId)
                attemptedAutoJoinRooms.remove(roomId)
            }
            if (pendingAutoJoinQueue.isEmpty()) {
                autoJoinTotalCount = 0
                autoJoinCompletedCount = 0
            } else {
                autoJoinTotalCount = (autoJoinTotalCount - removedFromQueue).coerceAtLeast(autoJoinCompletedCount)
            }
        }
    }

    private fun enqueueBridgeAutoJoins(rooms: List<Pair<Room, BridgeNetwork>>) {
        val shouldStart = synchronized(attemptedAutoJoinRooms) {
            if (autoJoinJob?.isActive != true && pendingAutoJoinQueue.isEmpty()) {
                autoJoinTotalCount = 0
                autoJoinCompletedCount = 0
            }
            var added = false
            for ((room, network) in rooms) {
                val id = room.id()
                if (attemptedAutoJoinRooms.add(id)) {
                    pendingAutoJoinQueue.addLast(room)
                    pendingAutoJoinNetworks[id] = network
                    autoJoinTotalCount++
                    added = true
                }
            }
            added && autoJoinJob?.isActive != true
        }
        refreshInitialSyncState()
        updateBridgeStatuses(_rooms.value)
        if (!shouldStart) return

        autoJoinJob = sessionScope.launch {
            var joinedAny = false
            while (true) {
                val nextRoom = synchronized(attemptedAutoJoinRooms) {
                    if (pendingAutoJoinQueue.isEmpty()) null else pendingAutoJoinQueue.removeFirst()
                } ?: break

                val roomId = nextRoom.id()
                val roomNetwork = synchronized(attemptedAutoJoinRooms) { pendingAutoJoinNetworks[roomId] }
                if (roomNetwork != null && roomNetwork in disconnectedBridges.value) {
                    synchronized(attemptedAutoJoinRooms) {
                        attemptedAutoJoinRooms.remove(roomId)
                        pendingAutoJoinNetworks.remove(roomId)
                        autoJoinCompletedCount++
                    }
                    refreshInitialSyncState()
                    continue
                }
                var joined = false
                for (attempt in 1..3) {
                    val res = runCatching { nextRoom.join() }
                    if (res.isSuccess) {
                        if (roomNetwork != null && roomNetwork in disconnectedBridges.value) {
                            runCatching { leaveAndForgetRoom(nextRoom) }
                        } else {
                            if (roomNetwork != null && isInitialSyncAutoReadActive(roomNetwork)) {
                                runCatching { nextRoom.markAsRead(ReceiptType.READ) }
                            }
                            joined = true
                            joinedAny = true
                            logDebug("ConfluoMatrix", "Auto-joined bridge invite room=$roomId")
                        }
                        break
                    }
                    val msg = res.exceptionOrNull()?.message.orEmpty()
                    val isRateLimit = msg.contains("429") || msg.contains("M_LIMIT_EXCEEDED", ignoreCase = true)
                    if (!isRateLimit || attempt == 3) {
                        Log.w("ConfluoMatrix", "Auto-join failed for $roomId (attempt=$attempt): $msg")
                        break
                    }
                    delay(2000L * attempt)
                }
                synchronized(attemptedAutoJoinRooms) {
                    if (!joined) {
                        attemptedAutoJoinRooms.remove(roomId)
                    }
                    autoJoinCompletedCount++
                    pendingAutoJoinNetworks.remove(roomId)
                }
                refreshInitialSyncState()
                if (joined) {
                    delay(300L)
                }
            }
            synchronized(attemptedAutoJoinRooms) {
                if (pendingAutoJoinQueue.isEmpty()) {
                    autoJoinTotalCount = 0
                    autoJoinCompletedCount = 0
                    pendingAutoJoinNetworks.clear()
                }
            }
            refreshInitialSyncState()
            updateBridgeStatuses(_rooms.value)
            if (joinedAny) {
                scheduleRoomRefresh()
            }
        }
    }

    private suspend fun mapRoomSummary(room: Room): ChatRoomSummary {
        val info = room.roomInfo()
        val latest = room.latestEvent()
        val myId = _currentUserId.value
        val homeserverDomain = myId?.substringAfter(':', "")?.takeIf { it.isNotBlank() }
        val heroNames = info.heroes.associate { it.userId to it.displayName }
        val (livePreview, serviceTs) = extractLiveMessagePreview(latest, heroNames, homeserverDomain)
        val currentOwnGhosts = synchronized(ownBridgeGhostIds) {
            ownBridgeGhostIds.toSet() + synchronized(confirmedOwnCustomGhosts) { confirmedOwnCustomGhosts.toSet() }
        }
        if (livePreview != null && !livePreview.isLocalPending) {
            lastValidMessageCache[info.id] = livePreview
            previewFallbackAttemptedRooms.remove(info.id)
        }
        val resolvedPreview = resolveRoomPreview(
            livePreview = livePreview,
            serviceEventTimestampMs = serviceTs,
            cachedPreview = lastValidMessageCache[info.id],
            currentUserId = myId,
            ownGhostIds = currentOwnGhosts,
        )
        if (resolvedPreview.needsTimelineFallback && info.id !in previewFallbackAttemptedRooms) {
            enqueuePreviewFallback(info.id)
        }
        val lastText = resolvedPreview.text
        val lastTs = resolvedPreview.timestampMs
        val memberIds = buildList {
            info.serviceMembers.forEach { add(it) }
            info.heroes.forEach { add(it.userId) }
        }
        val rawDisplayName = info.displayName?.takeIf { it.isNotBlank() }
            ?: info.heroes.firstNotNullOfOrNull { hero ->
                hero.displayName?.takeIf { it.isNotBlank() && !ContactNameResolver.isMatrixId(it) }
            }
            ?: info.rawName?.takeIf { it.isNotBlank() }
            ?: info.id
        // Le stanze con un nome non hanno heroes: dopo un login nuovo memberIds può essere vuoto e la chat
        // risulterebbe "Matrix". Per riconoscere la rete usiamo anche i membri già in cache e il mittente
        // dell'ultimo evento (nelle chat bridged è un ghost, es. @subito_123).
        val detectionIds = buildList {
            addAll(memberIds)
            dmRoomNonBotMembersCache[info.id]?.second?.let { addAll(it) }
            (latest as? LatestEventValue.Remote)?.sender?.let { add(it) }
        }.distinct()
        val network = BridgeNetworkDetector.detectNetwork(
            displayName = rawDisplayName,
            topic = info.topic,
            canonicalAlias = info.canonicalAlias,
            memberUserIds = detectionIds,
        )
        val isWhatsAppStatus = BridgeNetworkDetector.isWhatsAppStatusRoom(
            rawName = info.rawName ?: rawDisplayName,
            topic = info.topic,
            canonicalAlias = info.canonicalAlias,
        )
        val displayName = if (isWhatsAppStatus) {
            "Storie WhatsApp"
        } else {
            contactNameResolver.resolveRoomDisplayName(rawDisplayName, memberIds)
        }
        val isBotRoom = !isWhatsAppStatus && BridgeNetworkDetector.isBridgeBotRoom(
            displayName = rawDisplayName,
            memberUserIds = memberIds,
            lastMessage = lastText,
            isDirect = info.isDirect || info.isDm,
            joinedMembersCount = info.joinedMembersCount.toInt(),
        )
        val isLatestFromMe = resolvedPreview.isFromMe
        val rawUnreadCount = info.numUnreadMessages.toInt()
        val suppressUnreadForInitialSync = network != BridgeNetwork.MATRIX &&
            !isBotRoom &&
            isInitialSyncAutoReadActive(network)
        val suppressOptimistically = optimisticReadTracker.shouldSuppressUnread(
            roomId = info.id,
            rawUnreadCount = rawUnreadCount,
            rawIsMarkedUnread = info.isMarkedUnread,
            lastTimestampMs = lastTs,
        )
        val unreadCount = if (suppressOptimistically) {
            0
        } else {
            effectiveUnreadCount(rawUnreadCount, isLatestFromMe || suppressUnreadForInitialSync)
        }
        val isMarkedUnread = if (suppressOptimistically) false else info.isMarkedUnread
        if ((isLatestFromMe || suppressUnreadForInitialSync) && rawUnreadCount > 0 && lastTs > 0L) {
            markOwnLatestRoomAsRead(room, info.id, lastTs)
        }
        val cachedDmMembers = dmRoomNonBotMembersCache[info.id]?.second
        val isDirectRoom = info.isDirect || info.isDm || (
            network != BridgeNetwork.MATRIX &&
                !isBotRoom &&
                cachedDmMembers != null &&
                cachedDmMembers.size <= 2 &&
                cachedDmMembers.any { it in currentOwnGhosts }
            )
        val avatarUrl = info.avatarUrl?.takeIf { it.isNotBlank() }
            ?: if (isDirectRoom) {
                info.heroes.firstOrNull { !it.avatarUrl.isNullOrBlank() }?.avatarUrl
            } else {
                null
            }
        return ChatRoomSummary(
            id = info.id,
            displayName = displayName,
            lastMessage = lastText,
            lastTimestampMs = lastTs,
            unreadCount = unreadCount,
            isMarkedUnread = isMarkedUnread,
            isEncrypted = info.encryptionState.name == "ENCRYPTED",
            isDirect = isDirectRoom,
            isPinned = info.isFavourite,
            isLowPriority = info.isLowPriority,
            network = network,
            avatarUrl = avatarUrl,
            isBridgeBotRoom = isBotRoom,
            memberUserIds = memberIds,
            joinedMembersCount = info.joinedMembersCount.toInt(),
            isWhatsAppStatus = isWhatsAppStatus,
        )
    }

    private fun extractPreviewText(content: TimelineItemContent): String? {
        return when (content) {
            is TimelineItemContent.MsgLike -> when (val kind = content.content.kind) {
                is MsgLikeKind.Message -> kind.content.body
                is MsgLikeKind.Redacted -> "Messaggio eliminato"
                is MsgLikeKind.Sticker -> "Sticker"
                is MsgLikeKind.Poll -> "Sondaggio: ${kind.question}"
                else -> "Messaggio"
            }
            is TimelineItemContent.CallInvite -> "Chiamata"
            else -> null
        }
    }

    private fun extractLiveMessagePreview(
        latest: LatestEventValue,
        heroDisplayNames: Map<String, String?>,
        homeserverDomain: String?,
    ): Pair<RoomMessagePreview?, Long> {
        return when (latest) {
            is LatestEventValue.Remote -> {
                val ts = latest.timestamp.toLong()
                val text = extractPreviewText(latest.content)
                val senderName = heroDisplayNames[latest.sender]
                val isCustomSelf = isOwnCustomBridgeGhost(latest.sender, senderName, homeserverDomain)
                if (isCustomSelf) {
                    confirmedOwnCustomGhosts.add(latest.sender)
                }
                if (text != null) {
                    RoomMessagePreview(
                        text = text,
                        timestampMs = ts,
                        senderId = latest.sender,
                        isOwn = latest.isOwn || isCustomSelf,
                    ) to ts
                } else {
                    null to ts
                }
            }
            is LatestEventValue.Local -> {
                val now = System.currentTimeMillis()
                RoomMessagePreview(
                    text = "Invio in corso...",
                    timestampMs = now,
                    isOwn = true,
                    isLocalPending = true,
                ) to now
            }
            else -> null to 0L
        }
    }

    private fun enqueuePreviewFallback(roomId: String) {
        synchronized(previewFallbackQueue) {
            if (!previewFallbackQueuedIds.add(roomId)) return
            previewFallbackQueue.addLast(roomId)
            if (previewFallbackJob?.isActive == true) return
            val gen = sessionGeneration.get()
            previewFallbackJob = sessionScope.launch {
                var resolvedSinceRefresh = 0
                try {
                    while (true) {
                        if (gen != sessionGeneration.get()) return@launch
                        val nextRoomId = synchronized(previewFallbackQueue) {
                            if (previewFallbackQueue.isEmpty()) {
                                previewFallbackJob = null
                                null
                            } else {
                                previewFallbackQueue.removeFirst().also { previewFallbackQueuedIds.remove(it) }
                            }
                        } ?: break
                        if (lastValidMessageCache.containsKey(nextRoomId) || !previewFallbackAttemptedRooms.add(nextRoomId)) {
                            continue
                        }
                        val found = runCatching { resolveRoomPreviewFromTimeline(nextRoomId) }
                            .onFailure { err ->
                                if (err is kotlinx.coroutines.CancellationException) throw err
                                Log.w("ConfluoMatrix", "Preview fallback failed for $nextRoomId", err)
                            }
                            .getOrNull()
                        if (found != null && gen == sessionGeneration.get()) {
                            lastValidMessageCache[nextRoomId] = found
                            resolvedSinceRefresh++
                            if (resolvedSinceRefresh >= 4) {
                                resolvedSinceRefresh = 0
                                scheduleRoomRefresh()
                            }
                        }
                        delay(50L)
                    }
                } finally {
                    if (resolvedSinceRefresh > 0 && gen == sessionGeneration.get()) {
                        scheduleRoomRefresh()
                    }
                }
            }
        }
    }

    private suspend fun resolveRoomPreviewFromTimeline(roomId: String): RoomMessagePreview? {
        val room = getRoom(roomId) ?: return null
        val timeline = room.timeline()
        val items = mutableListOf<TimelineItem>()
        val initialUpdate = CompletableDeferred<Unit>()
        var handle: TaskHandle? = null
        try {
            handle = timeline.addListener(object : TimelineListener {
                override fun onUpdate(diff: List<TimelineDiff>) {
                    synchronized(items) {
                        applyTimelineDiff(items, diff)
                    }
                    initialUpdate.complete(Unit)
                }
            })
            withTimeoutOrNull(2_000L) { initialUpdate.await() }
            findLatestValidPreviewInItems(items)?.let { return it }
            repeat(2) {
                val hitStart = runCatching { timeline.paginateBackwards(20u) }.getOrDefault(true)
                delay(150L)
                findLatestValidPreviewInItems(items)?.let { return it }
                if (hitStart) return null
            }
            return null
        } finally {
            runCatching { handle?.destroy() }
            runCatching { timeline.close() }
        }
    }

    private fun findLatestValidPreviewInItems(items: List<TimelineItem>): RoomMessagePreview? {
        val homeserverDomain = _currentUserId.value?.substringAfter(':', "")?.takeIf { it.isNotBlank() }
        synchronized(items) {
            for (i in items.lastIndex downTo 0) {
                val event = items[i].asEvent() ?: continue
                val text = extractPreviewText(event.content) ?: continue
                val senderName = (event.senderProfile as? ProfileDetails.Ready)?.displayName
                val isCustomSelf = isOwnCustomBridgeGhost(event.sender, senderName, homeserverDomain)
                if (isCustomSelf) {
                    confirmedOwnCustomGhosts.add(event.sender)
                }
                return RoomMessagePreview(
                    text = text,
                    timestampMs = event.timestamp.toLong(),
                    senderId = event.sender,
                    isOwn = event.isOwn || isCustomSelf,
                )
            }
            return null
        }
    }

    private val syncedDmMemberRoomIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    private suspend fun refreshOwnBridgeGhostIds(
        joinedRooms: List<Room>,
        homeserverDomain: String?,
        currentUserId: String?,
    ) {
        val domain = homeserverDomain.orEmpty()
        val dmGhostsByNetwork = mutableMapOf<BridgeNetwork, MutableList<Set<String>>>()
        var remoteMemberFetches = 0
        for (room in joinedRooms) {
            val joinedCount = runCatching { room.joinedMembersCount().toInt() }.getOrNull() ?: continue
            if (joinedCount !in 2..5) continue
            val roomInfo = runCatching { room.roomInfo() }.getOrNull()
            val isDirect = roomInfo?.let { it.isDirect || it.isDm } ?: false
            val maxJoined = if (isDirect) 5 else 4
            val maxNonBot = if (isDirect) 3 else 2
            if (joinedCount > maxJoined) continue
            val roomId = room.id()
            val cached = dmRoomNonBotMembersCache[roomId]
            val nonBotMembers = if (cached != null && cached.first == joinedCount) {
                cached.second
            } else {
                val collected = mutableSetOf<String>()
                roomInfo?.heroes?.forEach { hero ->
                    collected.add(hero.userId)
                    if (isOwnCustomBridgeGhost(hero.userId, hero.displayName, domain)) {
                        confirmedOwnCustomGhosts.add(hero.userId)
                    }
                }
                runCatching {
                    room.membersNoSync().use { iter ->
                        val chunk = iter.nextChunk(10u)
                        chunk?.forEach { m ->
                            collected.add(m.userId)
                            if (isOwnCustomBridgeGhost(m.userId, m.displayName, domain)) {
                                confirmedOwnCustomGhosts.add(m.userId)
                            }
                        }
                    }
                }
                (runCatching { room.latestEvent() }.getOrNull() as? LatestEventValue.Remote)
                    ?.sender
                    ?.let { collected.add(it) }
                var fetchedFromServer = false
                if (collected.size < joinedCount &&
                    remoteMemberFetches < 6 &&
                    roomId !in syncedDmMemberRoomIds
                ) {
                    remoteMemberFetches++
                    syncedDmMemberRoomIds.add(roomId)
                    runCatching {
                        room.members().use { iter ->
                            val chunk = iter.nextChunk(10u)
                            chunk?.forEach { m ->
                                collected.add(m.userId)
                                if (isOwnCustomBridgeGhost(m.userId, m.displayName, domain)) {
                                    confirmedOwnCustomGhosts.add(m.userId)
                                }
                            }
                        }
                        fetchedFromServer = true
                    }
                }
                val filtered = collected.filterTo(mutableSetOf()) { uid ->
                    val localpart = uid.removePrefix("@").substringBefore(":").lowercase()
                    uid != currentUserId &&
                        !BridgeNetworkDetector.isBridgeBotUserId(uid, domain) &&
                        localpart != "subito_subito"
                }
                // Dopo un tentativo dal server (riuscito o no) teniamo il risultato in cache finché il
                // numero di membri non cambia: evita di rileggere i membri a ogni refresh della lista.
                if (fetchedFromServer || collected.size >= joinedCount || roomId in syncedDmMemberRoomIds) {
                    dmRoomNonBotMembersCache[roomId] = joinedCount to filtered
                }
                filtered
            }
            if (nonBotMembers.size !in 1..maxNonBot) continue
            val ghostsByNet = mutableMapOf<BridgeNetwork, MutableSet<String>>()
            for (uid in nonBotMembers) {
                val net = BridgeNetworkDetector.detectBridgeGhostNetwork(uid, domain) ?: continue
                ghostsByNet.getOrPut(net) { mutableSetOf() }.add(uid)
            }
            for ((net, ghosts) in ghostsByNet) {
                dmGhostsByNetwork.getOrPut(net) { mutableListOf() }.add(ghosts)
            }
        }
        val detected = findOwnBridgeGhostIds(dmGhostsByNetwork) +
            synchronized(confirmedOwnCustomGhosts) { confirmedOwnCustomGhosts.toSet() }
        val changed = synchronized(ownBridgeGhostIds) {
            if (ownBridgeGhostIds == detected) {
                false
            } else {
                ownBridgeGhostIds.clear()
                ownBridgeGhostIds.addAll(detected)
                true
            }
        }
        if (changed) {
            logDebug("ConfluoMatrix", "Updated own bridge ghosts: $detected")
        }
    }

    private fun markOwnLatestRoomAsRead(room: Room, roomId: String, timestampMs: Long) {
        if (!IncognitoPolicy.shouldSendAutoReadReceipt(currentIncognitoSettings, roomId)) return
        val previous = autoMarkedOwnReadTimestamps[roomId]
        if (previous != null && previous >= timestampMs) return
        autoMarkedOwnReadTimestamps[roomId] = timestampMs
        sessionScope.launch {
            runCatching { room.markAsRead(ReceiptType.READ) }
                .onFailure {
                    autoMarkedOwnReadTimestamps.remove(roomId, timestampMs)
                    Log.w("ConfluoMatrix", "Auto markAsRead failed for own latest message in $roomId", it)
                }
        }
    }

    private val readyNetworks = setOf(
        BridgeNetwork.WHATSAPP,
        BridgeNetwork.INSTAGRAM,
        BridgeNetwork.MESSENGER,
        BridgeNetwork.TELEGRAM,
        BridgeNetwork.SIGNAL,
        BridgeNetwork.GOOGLE_MESSAGES,
        BridgeNetwork.DISCORD,
        BridgeNetwork.SLACK,
        BridgeNetwork.LINKEDIN,
        BridgeNetwork.SUBITO,
        BridgeNetwork.VINTED,
        BridgeNetwork.EBAY,
        BridgeNetwork.AIRBNB,
        BridgeNetwork.WALLAPOP,
        BridgeNetwork.EMAIL,
        BridgeNetwork.MUSE,
    )

    suspend fun refreshBridgeProvisioning() = withContext(Dispatchers.IO) {
        val saved = sessionStore.loadSession() ?: return@withContext
        val server = saved.homeserverUrl.trim().removeSuffix("/")
        val token = saved.accessToken.trim()
        val domain = _homeserverDomain.value.trim()
        if (server.isEmpty() || token.isEmpty() || domain.isEmpty()) return@withContext

        val currentStatuses = _bridgeStatuses.value.associateBy { it.network }
        val candidates = BridgeNetwork.entries.filter { net ->
            if (net == BridgeNetwork.MATRIX) return@filter false
            val st = currentStatuses[net]
            st == null || (!st.isConnected && st.roomId == null && !st.isWorkInProgress)
        }
        if (candidates.isEmpty()) return@withContext

        val semaphore = Semaphore(4)
        val probed: List<Pair<BridgeNetwork, Boolean?>> = coroutineScope {
            candidates.map { net ->
                async {
                    semaphore.withPermit {
                        net to probeNetworkProvisioned(server, token, domain, net)
                    }
                }
            }.awaitAll()
        }
        val updates = probed.mapNotNull { (net, value) -> value?.let { net to it } }
        val currentSession = sessionStore.loadSession()
        if (updates.isNotEmpty() &&
            currentSession?.accessToken?.trim() == token &&
            _homeserverDomain.value.trim() == domain
        ) {
            provisionedNetworks.update { prev -> prev + updates }
            updateBridgeStatuses(_rooms.value)
        }
    }

    private fun probeNetworkProvisioned(
        server: String,
        accessToken: String,
        domain: String,
        network: BridgeNetwork,
    ): Boolean? {
        val prefixes = network.botLocalpartPrefixes.ifEmpty {
            listOf("${network.name.lowercase()}bot")
        }
        var sawUnknown = false
        for (prefix in prefixes) {
            when (probeMatrixUserExists(server, accessToken, "@$prefix:$domain")) {
                true -> return true
                false -> Unit
                null -> sawUnknown = true
            }
        }
        return if (sawUnknown) null else false
    }

    private fun probeMatrixUserExists(
        server: String,
        accessToken: String,
        userId: String,
    ): Boolean? {
        var conn: HttpURLConnection? = null
        return try {
            val encodedUser = URLEncoder.encode(userId, "UTF-8").replace("+", "%20")
            conn = (URL("$server/_matrix/client/v3/profile/$encodedUser").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("Authorization", "Bearer $accessToken")
                connectTimeout = 5_000
                readTimeout = 5_000
            }
            when (conn.responseCode) {
                in 200..299 -> true
                404 -> false
                else -> null
            }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun updateBridgeStatuses(summaries: List<ChatRoomSummary>) {
        val activeAutoJoinNetworks = synchronized(attemptedAutoJoinRooms) {
            pendingAutoJoinNetworks.values.toSet()
        }
        val statuses = buildBridgeStatuses(
            summaries = summaries,
            domain = _homeserverDomain.value,
            readyNetworks = readyNetworks,
            disconnectedNetworks = disconnectedBridges.value,
            autoJoiningNetworks = activeAutoJoinNetworks,
            provisionedNetworks = provisionedNetworks.value,
            nowMs = System.currentTimeMillis(),
        )
        _bridgeStatuses.value = statuses
        refreshInitialSyncState(statuses)
    }

    private fun refreshInitialSyncState(statuses: List<BridgeStatus> = _bridgeStatuses.value) {
        val status = _syncStatus.value
        val isMatrixSyncing = _isLoggedIn.value &&
            _rooms.value.isEmpty() && (
            status == SyncStatus.CONNECTING ||
                (status == SyncStatus.RUNNING && !hasCompletedInitialRoomRefresh)
            )
        val (total, completed, joinNetworks) = synchronized(attemptedAutoJoinRooms) {
            Triple(
                autoJoinTotalCount,
                autoJoinCompletedCount,
                pendingAutoJoinNetworks.values.distinct(),
            )
        }
        val waitingNetworks = if (_isLoggedIn.value && status != SyncStatus.DISCONNECTED) {
            statuses
                .filter { it.isConnected && it.isSyncing && it.network !in joinNetworks }
                .map { it.network }
        } else {
            emptyList()
        }
        val now = System.currentTimeMillis()
        val summaries = _rooms.value
        val activeRecent = mutableMapOf<BridgeNetwork, Int>()
        if (_isLoggedIn.value && status != SyncStatus.DISCONNECTED) {
            val iterator = postLinkSyncDeadlines.entries.iterator()
            while (iterator.hasNext()) {
                val (net, deadline) = iterator.next()
                if (now > deadline || net in disconnectedBridges.value) {
                    iterator.remove()
                    postLinkSyncStartedAt.remove(net)
                    postLinkSyncLastCount.remove(net)
                } else {
                    val count = summaries.count { it.network == net && it.isConversation }
                    val prev = postLinkSyncLastCount.put(net, count)
                    if (prev != null && count > prev) {
                        val started = postLinkSyncStartedAt[net] ?: now
                        val maxDeadline = started + POST_LINK_SYNC_MAX_MS
                        val extended = (now + POST_LINK_SYNC_IDLE_EXTEND_MS).coerceAtMost(maxDeadline)
                        if (extended > deadline) {
                            postLinkSyncDeadlines[net] = extended
                        }
                    }
                    activeRecent[net] = count
                }
            }
            schedulePostLinkSyncExpiry(now)
        }
        _initialSyncState.value = InitialSyncState(
            isMatrixSyncing = isMatrixSyncing,
            autoJoinTotal = total,
            autoJoinCompleted = completed,
            autoJoinNetworks = joinNetworks,
            waitingNetworks = waitingNetworks,
            recentSyncNetworks = activeRecent,
        )
    }

    private fun schedulePostLinkSyncExpiry(now: Long) {
        postLinkSyncExpiryJob?.cancel()
        val nextDeadline = postLinkSyncDeadlines.values.minOrNull() ?: return
        val delayMs = (nextDeadline - now).coerceAtLeast(1_000L) + 250L
        postLinkSyncExpiryJob = scope.launch {
            delay(delayMs)
            refreshInitialSyncState()
        }
    }

    fun beginBridgeInitialSync(network: BridgeNetwork) {
        if (network == BridgeNetwork.MATRIX || network.category == BridgeCategory.AI) return
        val now = System.currentTimeMillis()
        initialSyncAutoReadDeadlines[network] = now + INITIAL_SYNC_AUTO_READ_WINDOW_MS
        postLinkSyncStartedAt.putIfAbsent(network, now)
        val maxDeadline = (postLinkSyncStartedAt[network] ?: now) + POST_LINK_SYNC_MAX_MS
        postLinkSyncDeadlines[network] = (now + POST_LINK_SYNC_INITIAL_MS).coerceAtMost(maxDeadline)
        postLinkSyncLastCount.putIfAbsent(
            network,
            _rooms.value.count { it.network == network && it.isConversation },
        )
        refreshInitialSyncState()
    }

    private fun isInitialSyncAutoReadActive(network: BridgeNetwork): Boolean {
        val deadline = initialSyncAutoReadDeadlines[network] ?: return false
        if (System.currentTimeMillis() <= deadline) return true
        initialSyncAutoReadDeadlines.remove(network, deadline)
        return false
    }

    suspend fun markBridgeDisconnected(network: BridgeNetwork, disconnected: Boolean) {
        disconnectedBridges.value = if (disconnected) {
            disconnectedBridges.value + network
        } else {
            hiddenLeavingRoomIds.clear()
            disconnectedBridges.value - network
        }
        if (disconnected) {
            initialSyncAutoReadDeadlines.remove(network)
            postLinkSyncDeadlines.remove(network)
            postLinkSyncStartedAt.remove(network)
            postLinkSyncLastCount.remove(network)
            cancelPendingAutoJoinsForNetwork(network)
        } else {
            beginBridgeInitialSync(network)
        }
        sessionStore.setBridgeDisconnected(network.name, disconnected)
        updateBridgeStatuses(_rooms.value)
    }

    /** Carica il payload locale. Il server viene letto solo dopo la prima sync (vedi [reconcileRemoteMergedChats]). */
    private suspend fun loadLocalMergedChats() {
        val localPayload = sessionStore.loadMergedChatsJson()?.let { raw ->
            runCatching { mergeJson.decodeFromString<MergedChatsPayload>(raw) }.getOrNull()
        }
        mergedMutex.withLock {
            _mergedPayload.value = localPayload ?: MergedChatsPayload()
        }
    }

    /** Un solo scrittore per sessione: le scritture di account data non si sovrappongono e vince l'ultima. */
    private fun startAccountDataWriter(c: Client) {
        val writes = Channel<String>(Channel.CONFLATED)
        accountDataWrites = writes
        sessionScope.launch {
            for (encoded in writes) {
                runCatching { c.setAccountData(MERGED_CHATS_ACCOUNT_DATA_TYPE, encoded) }
                    .onFailure { Log.w("ConfluoMatrix", "Failed to sync merged_chats account data", it) }
            }
        }
    }

    /**
     * Dopo la prima sync l'account data remoto è affidabile: confronta con il payload locale,
     * adotta il più recente e solo da qui abilita le scritture sul server e l'auto-merge.
     * Così un login su un dispositivo nuovo non sovrascrive le chat unite salvate sul server.
     */
    private suspend fun reconcileRemoteMergedChats(c: Client, gen: Long) {
        val remoteRaw = try {
            c.accountData(MERGED_CHATS_ACCOUNT_DATA_TYPE)
        } catch (err: Exception) {
            if (err is kotlinx.coroutines.CancellationException) throw err
            Log.w("ConfluoMatrix", "Failed to read merged_chats account data", err)
            // Riproveremo al prossimo cambio di stato della lista stanze.
            mergedReconcileStarted.set(false)
            return
        }
        val remotePayload = remoteRaw?.let { raw ->
            runCatching { mergeJson.decodeFromString<MergedChatsPayload>(raw) }.getOrNull()
        }
        mergedMutex.withLock {
            if (gen != sessionGeneration.get()) return
            val local = _mergedPayload.value.takeIf { it.updatedAtMs > 0L }
            when (pickNewerMergedPayload(local = local, remote = remotePayload)) {
                MergedPayloadSource.REMOTE -> {
                    val remote = remotePayload ?: return
                    _mergedPayload.value = remote
                    sessionStore.saveMergedChatsJson(mergeJson.encodeToString(MergedChatsPayload.serializer(), remote))
                }
                MergedPayloadSource.LOCAL -> {
                    val newer = local ?: return
                    accountDataWrites?.trySend(mergeJson.encodeToString(MergedChatsPayload.serializer(), newer))
                }
                MergedPayloadSource.NONE -> Unit
            }
            remoteMergedLoaded = true
        }
        runAutoMergeIfEnabled(_rooms.value, force = true)
    }

    /** Da chiamare con [mergedMutex] acquisito. */
    private suspend fun persistMergedPayloadLocked(updated: MergedChatsPayload) {
        _mergedPayload.value = updated
        val encoded = mergeJson.encodeToString(MergedChatsPayload.serializer(), updated)
        sessionStore.saveMergedChatsJson(encoded)
        // Prima di aver letto il remoto non scriviamo sul server (lo faremo in reconcile se il locale è più recente).
        if (remoteMergedLoaded) {
            accountDataWrites?.trySend(encoded)
        }
    }

    /**
     * Read-modify-write atomico del payload: [transform] riceve il valore corrente e restituisce
     * il nuovo payload (o null per non cambiare nulla).
     */
    private suspend fun mutateMergedPayload(transform: (MergedChatsPayload) -> MergedChatsPayload?): MergedChatsPayload? {
        val gen = sessionGeneration.get()
        return mergedMutex.withLock {
            if (gen != sessionGeneration.get()) return@withLock null
            val next = transform(_mergedPayload.value) ?: return@withLock null
            persistMergedPayloadLocked(next)
            next
        }
    }

    suspend fun mergeRooms(
        roomIds: List<String>,
        customName: String = "",
        defaultRoomId: String? = null,
    ): MergedChatGroup? = withContext(Dispatchers.IO) {
        val distinctIds = roomIds.distinct().filter { it.isNotBlank() }
        if (distinctIds.size < 2) return@withContext null
        val now = System.currentTimeMillis()
        val newGroup = MergedChatGroup(
            id = UUID.randomUUID().toString(),
            customName = customName.trim(),
            roomIds = distinctIds,
            defaultRoomId = defaultRoomId?.takeIf { it in distinctIds } ?: distinctIds.first(),
            updatedAtMs = now,
        )
        mutateMergedPayload { current ->
            val remainingGroups = current.groups.mapNotNull { g ->
                val filtered = g.roomIds.filterNot { it in distinctIds }
                if (filtered.size >= 2) g.copy(roomIds = filtered) else null
            }
            current.copy(
                groups = remainingGroups + newGroup,
                updatedAtMs = now,
            )
        } ?: return@withContext null
        newGroup
    }

    suspend fun updateMergedGroup(
        groupId: String,
        customName: String,
        defaultRoomId: String?,
        roomIds: List<String>,
    ) = withContext(Dispatchers.IO) {
        val roomsById = _rooms.value.associateBy { it.id }
        val contacts = loadDeviceContacts()
        val now = System.currentTimeMillis()
        mutateMergedPayload { current ->
            updateGroupInPayload(
                payload = current,
                groupId = groupId,
                customName = customName,
                defaultRoomId = defaultRoomId,
                roomIds = roomIds,
                roomsById = roomsById,
                nowMs = now,
                deviceContacts = contacts,
            )
        }
        Unit
    }

    suspend fun unmergeGroup(groupId: String) = withContext(Dispatchers.IO) {
        val roomsById = _rooms.value.associateBy { it.id }
        val contacts = loadDeviceContacts()
        val now = System.currentTimeMillis()
        mutateMergedPayload { current ->
            unmergeGroupInPayload(
                payload = current,
                groupId = groupId,
                roomsById = roomsById,
                nowMs = now,
                deviceContacts = contacts,
            )
        }
        Unit
    }

    suspend fun setAutoMergeEnabled(enabled: Boolean) = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val updated = mutateMergedPayload { current ->
            if (current.autoMergeEnabled == enabled) null else current.copy(autoMergeEnabled = enabled, updatedAtMs = now)
        }
        if (updated != null && enabled) {
            runAutoMergeIfEnabled(_rooms.value, force = true)
        }
    }

    private data class AutoMergeRoomSignature(
        val id: String,
        val displayName: String,
        val network: BridgeNetwork,
        val isDirect: Boolean,
        val isBridgeBotRoom: Boolean,
        val isMerged: Boolean,
        val memberUserIds: List<String>,
    )

    private data class AutoMergeInput(
        val rooms: List<AutoMergeRoomSignature>,
        val payload: MergedChatsPayload,
        val contactsCount: Int,
    )

    private suspend fun runAutoMergeIfEnabled(rooms: List<ChatRoomSummary>, force: Boolean = false) {
        // Finché non conosciamo il payload remoto, i gruppi automatici sovrascriverebbero quelli dell'utente.
        if (!remoteMergedLoaded) return
        val contacts = loadDeviceContacts()
        val signatures = rooms.map {
            AutoMergeRoomSignature(
                id = it.id,
                displayName = it.displayName,
                network = it.network,
                isDirect = it.isDirect,
                isBridgeBotRoom = !it.isConversation,
                isMerged = it.isMerged,
                memberUserIds = it.memberUserIds,
            )
        }
        val gen = sessionGeneration.get()
        mergedMutex.withLock {
            if (gen != sessionGeneration.get()) return
            val current = _mergedPayload.value
            val input = AutoMergeInput(signatures, current, contacts.size)
            // Stesse stanze, stesso payload, stessa rubrica: il risultato non cambierebbe.
            if (!force && input == lastAutoMergeInput) return
            lastAutoMergeInput = input
            val roomsById = rooms.associateBy { it.id }
            val cleanedGroups = current.groups.filterNot { isInvalidSingleWordHandleGroup(it, roomsById) }
            val basePayload = if (cleanedGroups.size != current.groups.size) {
                current.copy(groups = cleanedGroups, updatedAtMs = System.currentTimeMillis())
            } else {
                current
            }
            val next = applyAutoMerge(
                rooms = rooms,
                payload = basePayload,
                nowMs = System.currentTimeMillis(),
                deviceContacts = contacts,
            ) ?: if (basePayload !== current) basePayload else return
            val addedCount = next.groups.size - current.groups.size
            logDebug(
                "ConfluoMerge",
                "Auto-merge applied: totalGroups=${next.groups.size}, deltaGroups=$addedCount, eligibleRooms=${rooms.count { !it.isBridgeBotRoom && it.isDirect }}",
            )
            persistMergedPayloadLocked(next)
            lastAutoMergeInput = AutoMergeInput(signatures, next, contacts.size)
        }
    }

    suspend fun dismissMergeSuggestion(key: String) = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        mutateMergedPayload { current ->
            if (key in current.dismissedSuggestionKeys) {
                null
            } else {
                current.copy(
                    dismissedSuggestionKeys = current.dismissedSuggestionKeys + key,
                    updatedAtMs = now,
                )
            }
        }
        Unit
    }

    private suspend fun leaveAndForgetRoom(room: Room) {
        val roomId = room.id()
        hiddenLeavingRoomIds.add(roomId)
        runCatching { room.leave() }
            .onFailure { err -> Log.w("ConfluoMatrix", "leave failed for $roomId", err) }
        runCatching { room.forget() }
            .onFailure { err -> Log.w("ConfluoMatrix", "forget failed for $roomId", err) }
    }

    suspend fun clearNetworkChats(
        network: BridgeNetwork,
        extraRoomIds: Set<String> = emptySet(),
    ): Int = withContext(Dispatchers.IO) {
        cancelPendingAutoJoinsForNetwork(network)
        val knownRoomIds = _rooms.value.map { it.id }.toSet()
        val matchingIds = _rooms.value
            .filter { room ->
                room.network == network &&
                    (network.category == BridgeCategory.AI || !room.isBridgeBotRoom)
            }
            .map { it.id }
            .toSet() + extraRoomIds

        val unmappedRoomsToLeave = synchronized(rawRooms) { rawRooms.toList() }
            .filter { room ->
                val id = room.id()
                id !in knownRoomIds &&
                    id !in matchingIds &&
                    runCatching { room.membership() }.getOrNull() == Membership.JOINED
            }
            .filter { room ->
                val summary = runCatching { mapRoomSummary(room) }.getOrNull() ?: return@filter false
                summary.network == network && (network.category == BridgeCategory.AI || !summary.isBridgeBotRoom)
            }

        val allIdsToHide = matchingIds + unmappedRoomsToLeave.map { it.id() }
        if (allIdsToHide.isEmpty()) {
            updateBridgeStatuses(_rooms.value)
            return@withContext 0
        }

        hiddenLeavingRoomIds.addAll(allIdsToHide)
        val remaining = _rooms.value.filterNot { it.id in allIdsToHide }
        _rooms.value = remaining
        updateBridgeStatuses(remaining)

        val roomsToLeave = (matchingIds.mapNotNull { getRoom(it) } + unmappedRoomsToLeave)
            .distinctBy { it.id() }
        val semaphore = Semaphore(4)
        coroutineScope {
            roomsToLeave.map { room ->
                async {
                    semaphore.withPermit {
                        leaveAndForgetRoom(room)
                    }
                }
            }.awaitAll()
        }
        scheduleRoomRefresh()
        roomsToLeave.size
    }

    suspend fun leaveRoom(roomId: String): Result<Unit> = withContext(Dispatchers.IO) {
        val room = getRoom(roomId)
            ?: return@withContext Result.failure(IllegalStateException("Stanza non trovata"))
        runCatching {
            leaveAndForgetRoom(room)
            val remaining = _rooms.value.filterNot { it.id == roomId }
            _rooms.value = remaining
            updateBridgeStatuses(remaining)
            scheduleRoomRefresh()
        }
    }

    fun getRoom(roomId: String): Room? {
        synchronized(rawRooms) {
            rawRooms.firstOrNull { it.id() == roomId }?.let { return it }
        }
        return runCatching { roomListService?.room(roomId) }.getOrNull()
    }

    suspend fun setRoomPinned(roomId: String, pinned: Boolean) = withContext(Dispatchers.IO) {
        val room = getRoom(roomId) ?: return@withContext
        runCatching {
            room.setIsFavourite(pinned, null)
            scheduleRoomRefresh()
        }
    }

    suspend fun setRoomArchived(roomId: String, archived: Boolean) = withContext(Dispatchers.IO) {
        val room = getRoom(roomId) ?: return@withContext
        runCatching {
            room.setIsLowPriority(archived, null)
            scheduleRoomRefresh()
        }
    }

    /**
     * Azzera subito il contatore non letti in memoria e sopprime eventuali refresh intermedi
     * dello sync finché il homeserver non conferma il read receipt.
     */
    fun markRoomsReadOptimistically(roomIds: Collection<String>) {
        if (roomIds.isEmpty()) return
        val targetSet = roomIds.toSet()
        var updatedSnapshot: List<ChatRoomSummary>? = null
        _rooms.update { current ->
            val byId = current.associateBy { it.id }
            for (roomId in targetSet) {
                val summary = byId[roomId]
                optimisticReadTracker.markRead(
                    roomId = roomId,
                    lastTimestampMs = summary?.lastTimestampMs ?: 0L,
                    unreadCount = summary?.unreadCount ?: 0,
                )
            }
            var changed = false
            val updated = current.map { room ->
                if (room.id in targetSet && (room.unreadCount > 0 || room.isMarkedUnread)) {
                    changed = true
                    room.copy(unreadCount = 0, isMarkedUnread = false)
                } else {
                    room
                }
            }
            if (changed) {
                updatedSnapshot = updated
                updated
            } else {
                current
            }
        }
        updatedSnapshot?.let { updated ->
            val gen = sessionGeneration.get()
            sessionScope.launch {
                if (gen == sessionGeneration.get()) {
                    InboxWidgetUpdater.update(context, updated)
                }
            }
        }
    }

    /** Invia in background i read receipt per le stanze indicate (es. chat già aperta che torna in primo piano). */
    fun markRoomsReadOnServer(roomIds: Collection<String>, force: Boolean = false) {
        if (roomIds.isEmpty()) return
        val targetIds = roomIds.distinct().filter { id ->
            force || IncognitoPolicy.shouldSendAutoReadReceipt(currentIncognitoSettings, id)
        }
        if (targetIds.isEmpty()) return
        sessionScope.launch {
            for (roomId in targetIds) {
                val room = getRoom(roomId) ?: continue
                runCatching { room.markAsRead(ReceiptType.READ) }
                runCatching { room.setUnreadFlag(false) }
            }
            scheduleRoomRefresh()
        }
    }

    suspend fun setRoomUnread(roomId: String, unread: Boolean) = withContext(Dispatchers.IO) {
        if (!unread) {
            markRoomsReadOptimistically(listOf(roomId))
        } else {
            optimisticReadTracker.clear(roomId)
            _rooms.update { current ->
                var changed = false
                val updated = current.map { summary ->
                    if (summary.id == roomId && !summary.isMarkedUnread) {
                        changed = true
                        summary.copy(isMarkedUnread = true)
                    } else {
                        summary
                    }
                }
                if (changed) updated else current
            }
        }
        val room = getRoom(roomId) ?: return@withContext
        runCatching { room.setUnreadFlag(unread) }
        if (!unread) {
            runCatching { room.markAsRead(ReceiptType.READ) }
        }
        scheduleRoomRefresh()
    }

    suspend fun sendTyping(roomId: String, typing: Boolean) = withContext(Dispatchers.IO) {
        if (!IncognitoPolicy.shouldSendTyping(currentIncognitoSettings, roomId)) return@withContext
        val room = getRoom(roomId) ?: return@withContext
        runCatching { room.typingNotice(typing) }
    }

    suspend fun searchUsers(query: String): List<UserSearchHit> = withContext(Dispatchers.IO) {
        val c = client ?: return@withContext emptyList()
        if (query.isBlank()) return@withContext emptyList()
        runCatching {
            val res = c.searchUsers(query.trim(), 20u)
            res.results.map {
                UserSearchHit(
                    userId = it.userId,
                    displayName = it.displayName,
                    avatarUrl = it.avatarUrl,
                )
            }
        }.getOrDefault(emptyList())
    }

    suspend fun openOrCreateDirectRoom(
        targetUserId: String,
        roomName: String? = null,
        encrypted: Boolean = true,
    ): Result<String> = withContext(Dispatchers.IO) {
        val c = client ?: return@withContext Result.failure(IllegalStateException("Non connesso"))
        val cleanId = targetUserId.trim()
        findExistingDirectRoomId(c, cleanId)?.let { return@withContext Result.success(it) }

        runCatching {
            val params = CreateRoomParameters(
                name = roomName,
                topic = null,
                isEncrypted = encrypted,
                isDirect = true,
                visibility = RoomVisibility.Private,
                preset = RoomPreset.TRUSTED_PRIVATE_CHAT,
                invite = listOf(cleanId),
                avatar = null,
                powerLevelContentOverride = null,
                joinRuleOverride = null,
                historyVisibilityOverride = null,
                canonicalAlias = null,
                isSpace = false,
            )
            val newRoomId = c.createRoom(params)
            runCatching { c.awaitRoomRemoteEcho(newRoomId) }
            scheduleRoomRefresh()
            newRoomId
        }
    }

    private suspend fun findExistingDirectRoomId(c: Client, targetUserId: String): String? {
        if (targetUserId.isEmpty()) return null
        val matchingSummaries = _rooms.value.filter { summary ->
            summary.isDirect &&
                summary.joinedMembersCount >= 2 && (
                    summary.memberUserIds.any { it.equals(targetUserId, ignoreCase = true) } ||
                        summary.displayName.equals(targetUserId, ignoreCase = true) ||
                        summary.id == targetUserId
                    )
        }
        if (matchingSummaries.isNotEmpty()) {
            val preferred = matchingSummaries.firstOrNull {
                val msg = it.lastMessage.trim().lowercase()
                !msg.contains("not your management room") && msg != "login" && msg != "login instagram"
            } ?: return null
            return preferred.id
        }

        runCatching {
            c.getDmRoom(targetUserId)?.use { dmRoom ->
                val info = dmRoom.roomInfo()
                if (info.joinedMembersCount >= 2u) info.id else null
            }
        }.getOrNull()?.let { return it }

        val snapshot = synchronized(rawRooms) { rawRooms.toList() }
        for (room in snapshot) {
            val info = runCatching { room.roomInfo() }.getOrNull() ?: continue
            if ((!info.isDirect && !info.isDm) || info.joinedMembersCount < 2u) continue
            val matches = info.heroes.any { it.userId.equals(targetUserId, ignoreCase = true) } ||
                info.serviceMembers.any { it.equals(targetUserId, ignoreCase = true) }
            if (matches) return info.id
        }
        return null
    }

    suspend fun createGroupRoom(
        name: String,
        inviteUserIds: List<String>,
        encrypted: Boolean = true,
    ): Result<String> = withContext(Dispatchers.IO) {
        val c = client ?: return@withContext Result.failure(IllegalStateException("Non connesso"))
        runCatching {
            val params = CreateRoomParameters(
                name = name.trim(),
                topic = null,
                isEncrypted = encrypted,
                isDirect = false,
                visibility = RoomVisibility.Private,
                preset = RoomPreset.PRIVATE_CHAT,
                invite = inviteUserIds.map { it.trim() }.filter { it.isNotEmpty() },
                avatar = null,
                powerLevelContentOverride = null,
                joinRuleOverride = null,
                historyVisibilityOverride = null,
                canonicalAlias = null,
                isSpace = false,
            )
            val newRoomId = c.createRoom(params)
            runCatching { c.awaitRoomRemoteEcho(newRoomId) }
            scheduleRoomRefresh()
            newRoomId
        }
    }

    private val avatarMemoryCache = object : android.util.LruCache<String, ByteArray>(4 * 1024) {
        override fun sizeOf(key: String, value: ByteArray): Int =
            ((value.size + 1023) / 1024).coerceAtLeast(1)
    }

    fun clearMemoryCaches() {
        avatarMemoryCache.evictAll()
    }

    suspend fun loadMediaBytes(source: MediaSource): ByteArray? = withContext(Dispatchers.IO) {
        runCatching { client?.getMediaContent(source) }.getOrNull()
    }

    suspend fun loadAvatarBytes(avatarUrl: String?, sizePx: Int = 128): ByteArray? {
        val url = avatarUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        avatarMemoryCache.get(url)?.let { return it }
        if (!url.startsWith("mxc://")) return null
        return withContext(Dispatchers.IO) {
            val c = client ?: return@withContext null
            val source = runCatching { MediaSource.fromUrl(url) }.getOrNull() ?: return@withContext null
            val bytes = runCatching {
                c.getCachedMediaThumbnail(source, sizePx.toULong(), sizePx.toULong(), false)
            }.getOrNull()
                ?: runCatching {
                    c.getMediaThumbnail(source, sizePx.toULong(), sizePx.toULong(), false)
                }.getOrNull()
                ?: runCatching {
                    c.getCachedMediaContent(source)
                }.getOrNull()
                ?: runCatching {
                    c.getMediaContent(source)
                }.getOrNull()
            if (bytes != null && bytes.isNotEmpty() && bytes.size <= 512 * 1024) {
                avatarMemoryCache.put(url, bytes)
            }
            bytes
        }
    }

    suspend fun openTimeline(
        roomId: String,
        network: BridgeNetwork? = null,
        onMessagesUpdated: (List<ChatMessage>) -> Unit,
    ): TimelineSession? = withContext(Dispatchers.IO) {
        val room = getRoom(roomId) ?: return@withContext null
        val resolvedNetwork = network ?: _rooms.value.firstOrNull { it.id == roomId }?.network
        val timeline = room.timeline()
        val items = mutableListOf<TimelineItem>()
        val handle = timeline.addListener(object : TimelineListener {
            override fun onUpdate(diff: List<TimelineDiff>) {
                synchronized(items) {
                    applyTimelineDiff(items, diff)
                    val mapped = items.mapNotNull { mapTimelineItem(it, roomId, resolvedNetwork) }
                    mapped.lastOrNull()?.let { last ->
                        val updated = RoomMessagePreview(
                            text = last.body,
                            timestampMs = last.timestampMs,
                            senderId = last.senderId,
                            isOwn = last.isOwn,
                        )
                        val prev = lastValidMessageCache.put(roomId, updated)
                        if (prev != updated) {
                            val currentSummary = _rooms.value.firstOrNull { it.id == roomId }
                            if (currentSummary != null &&
                                (currentSummary.lastMessage != updated.text || currentSummary.lastTimestampMs != updated.timestampMs)
                            ) {
                                scheduleRoomRefresh()
                            }
                        }
                    }
                    onMessagesUpdated(mapped)
                }
            }
        })
        if (IncognitoPolicy.shouldSendAutoReadReceipt(currentIncognitoSettings, roomId)) {
            markRoomsReadOptimistically(listOf(roomId))
            sessionScope.launch {
                runCatching { room.markAsRead(ReceiptType.READ) }
                runCatching { room.setUnreadFlag(false) }
                scheduleRoomRefresh()
            }
        }
        TimelineSession(room = room, timeline = timeline, handle = handle)
    }

    private fun applyTimelineDiff(items: MutableList<TimelineItem>, diffs: List<TimelineDiff>) {
        for (diff in diffs) {
            when (diff) {
                is TimelineDiff.Reset -> {
                    items.clear()
                    items.addAll(diff.values)
                }
                is TimelineDiff.Append -> items.addAll(diff.values)
                is TimelineDiff.PushBack -> items.add(diff.value)
                is TimelineDiff.PushFront -> items.add(0, diff.value)
                is TimelineDiff.Insert -> {
                    val idx = diff.index.toInt().coerceIn(0, items.size)
                    items.add(idx, diff.value)
                }
                is TimelineDiff.Set -> {
                    val idx = diff.index.toInt()
                    if (idx in items.indices) items[idx] = diff.value
                }
                is TimelineDiff.Remove -> {
                    val idx = diff.index.toInt()
                    if (idx in items.indices) items.removeAt(idx)
                }
                is TimelineDiff.PopBack -> if (items.isNotEmpty()) items.removeAt(items.lastIndex)
                is TimelineDiff.PopFront -> if (items.isNotEmpty()) items.removeAt(0)
                is TimelineDiff.Truncate -> {
                    val len = diff.length.toInt()
                    while (items.size > len) items.removeAt(items.lastIndex)
                }
                is TimelineDiff.Clear -> items.clear()
            }
        }
    }

    private fun mapTimelineItem(
        item: TimelineItem,
        roomId: String,
        network: BridgeNetwork?,
    ): ChatMessage? {
        val event: EventTimelineItem = item.asEvent() ?: return null
        val uniqueId = "$roomId:${item.uniqueId()}"
        val eventId = when (val id = event.eventOrTransactionId) {
            is EventOrTransactionId.EventId -> id.eventId
            is EventOrTransactionId.TransactionId -> null
        }
        val rawSenderName = when (val p = event.senderProfile) {
            is ProfileDetails.Ready -> p.displayName ?: event.sender
            else -> event.sender
        }
        val myId = _currentUserId.value
        val homeserverDomain = myId?.substringAfter(':', "")?.takeIf { it.isNotBlank() }
        val isOwnMessage = event.isOwn ||
            synchronized(ownBridgeGhostIds) { event.sender in ownBridgeGhostIds } ||
            isOwnCustomBridgeGhost(event.sender, rawSenderName, homeserverDomain)
        val senderAvatarUrl = (event.senderProfile as? ProfileDetails.Ready)?.avatarUrl
        val senderName = contactNameResolver.resolveSenderDisplayName(
            rawSenderName = rawSenderName,
            senderUserId = event.sender,
            isOwn = isOwnMessage,
        )
        val sendStatus = when (event.localSendState) {
            is EventSendState.NotSentYet -> SendStatus.SENDING
            is EventSendState.SendingFailed -> SendStatus.FAILED
            else -> SendStatus.SENT
        }
        val reactions = event.reactions.map { r ->
            ReactionCount(
                emoji = r.key,
                count = r.senders.size,
                reactedByMe = myId != null && r.senders.any { it.senderId == myId },
            )
        }

        val content = event.content
        if (content !is TimelineItemContent.MsgLike) {
            val sysText = when (content) {
                is TimelineItemContent.CallInvite -> "Chiamata"
                else -> return null
            }
            return ChatMessage(
                id = uniqueId,
                eventId = eventId,
                senderId = event.sender,
                senderName = senderName,
                isOwn = isOwnMessage,
                timestampMs = event.timestamp.toLong(),
                body = sysText,
                kind = MessageKind.NOTICE,
                sendStatus = sendStatus,
            )
        }

        val msgLike = content.content
        val (replySender, replyBody) = extractReplyInfo(msgLike.inReplyTo)

        return when (val kind = msgLike.kind) {
            is MsgLikeKind.Message -> {
                val mc = kind.content
                var msgKind = MessageKind.TEXT
                var mediaSource: MediaSource? = null
                var filename: String? = null
                var mimeType: String? = null

                when (val mt = mc.msgType) {
                    is MessageType.Text -> msgKind = MessageKind.TEXT
                    is MessageType.Notice -> msgKind = MessageKind.NOTICE
                    is MessageType.Image -> {
                        msgKind = MessageKind.IMAGE
                        mediaSource = mt.content.source
                        filename = mt.content.filename
                        mimeType = mt.content.info?.mimetype
                    }
                    is MessageType.Audio -> {
                        msgKind = MessageKind.AUDIO
                        mediaSource = mt.content.source
                        filename = mt.content.filename
                        mimeType = mt.content.info?.mimetype
                    }
                    is MessageType.Video -> {
                        msgKind = MessageKind.VIDEO
                        mediaSource = mt.content.source
                        filename = mt.content.filename
                        mimeType = mt.content.info?.mimetype
                    }
                    is MessageType.File -> {
                        msgKind = MessageKind.FILE
                        mediaSource = mt.content.source
                        filename = mt.content.filename
                        mimeType = mt.content.info?.mimetype
                    }
                    else -> msgKind = MessageKind.OTHER
                }

                ChatMessage(
                    id = uniqueId,
                    eventId = eventId,
                    senderId = event.sender,
                    senderName = senderName,
                    senderAvatarUrl = senderAvatarUrl,
                    isOwn = isOwnMessage,
                    timestampMs = event.timestamp.toLong(),
                    body = mc.body,
                    kind = msgKind,
                    mediaSource = mediaSource,
                    mimeType = mimeType,
                    filename = filename,
                    replyToBody = replyBody,
                    replyToSender = replySender,
                    reactions = reactions,
                    sendStatus = sendStatus,
                    isEdited = mc.isEdited,
                    roomId = roomId,
                    network = network,
                )
            }
            is MsgLikeKind.Redacted -> ChatMessage(
                id = uniqueId,
                eventId = eventId,
                senderId = event.sender,
                senderName = senderName,
                isOwn = isOwnMessage,
                timestampMs = event.timestamp.toLong(),
                body = "Messaggio eliminato",
                kind = MessageKind.REDACTED,
                sendStatus = sendStatus,
                roomId = roomId,
                network = network,
            )
            else -> null
        }
    }

    private fun extractReplyInfo(inReplyTo: InReplyToDetails?): Pair<String?, String?> {
        if (inReplyTo == null) return null to null
        val details = runCatching { inReplyTo.event() }.getOrNull()
        if (details is EmbeddedEventDetails.Ready) {
            val rawSender = when (val p = details.senderProfile) {
                is ProfileDetails.Ready -> p.displayName ?: details.sender
                else -> details.sender
            }
            val myId = _currentUserId.value
            val homeserverDomain = myId?.substringAfter(':', "")?.takeIf { it.isNotBlank() }
            val isOwnReply = (myId != null && details.sender == myId) ||
                synchronized(ownBridgeGhostIds) { details.sender in ownBridgeGhostIds } ||
                isOwnCustomBridgeGhost(details.sender, rawSender, homeserverDomain)
            val sender = contactNameResolver.resolveSenderDisplayName(
                rawSenderName = rawSender,
                senderUserId = details.sender,
                isOwn = isOwnReply,
            )
            val body = when (val c = details.content) {
                is TimelineItemContent.MsgLike -> when (val k = c.content.kind) {
                    is MsgLikeKind.Message -> k.content.body
                    is MsgLikeKind.Redacted -> "Messaggio eliminato"
                    else -> "Messaggio"
                }
                else -> "Messaggio"
            }
            return sender to body
        }
        return null to "In risposta a un messaggio"
    }

    suspend fun sendText(timeline: Timeline, text: String, replyToEventId: String?) {
        withContext(Dispatchers.IO) {
            val content = messageEventContentFromMarkdown(text)
            if (replyToEventId != null) {
                timeline.sendReply(content, replyToEventId)
            } else {
                timeline.send(content)
            }
        }
    }

    suspend fun sendTextToRoom(roomId: String, text: String, replyToEventId: String? = null): Boolean =
        withContext(Dispatchers.IO) {
            val room = getRoom(roomId) ?: return@withContext false
            runCatching {
                val timeline = room.timeline()
                try {
                    sendText(timeline, text, replyToEventId)
                    true
                } finally {
                    timeline.close()
                }
            }.getOrDefault(false)
        }

    suspend fun editMessage(roomId: String, eventId: String, newText: String) {
        withContext(Dispatchers.IO) {
            val room = getRoom(roomId) ?: return@withContext
            val content = messageEventContentFromMarkdown(newText)
            runCatching { room.edit(eventId, content) }
        }
    }

    suspend fun redactMessage(timeline: Timeline, eventId: String) {
        withContext(Dispatchers.IO) {
            syncRetryJob?.cancel()
            syncRetryJob = null
            syncRetryCount = 0
            runCatching {
                timeline.redactEvent(EventOrTransactionId.EventId(eventId), null)
            }
        }
    }

    suspend fun toggleReaction(timeline: Timeline, eventId: String, emoji: String) {
        withContext(Dispatchers.IO) {
            syncRetryJob?.cancel()
            syncRetryJob = null
            syncRetryCount = 0
            runCatching {
                timeline.toggleReaction(EventOrTransactionId.EventId(eventId), emoji)
            }
        }
    }

    suspend fun sendImageFile(timeline: Timeline, file: File, mimeType: String?) {
        withContext(Dispatchers.IO) {
            val params = UploadParameters(
                source = UploadSource.File(file.absolutePath),
                caption = null,
                formattedCaption = null,
                mentions = null,
                inReplyTo = null,
                extraContentJson = null,
            )
            val imageInfo = ImageInfo(
                height = null,
                width = null,
                mimetype = mimeType,
                size = file.length().toULong(),
                thumbnailInfo = null,
                thumbnailSource = null,
                blurhash = null,
                isAnimated = null,
            )
            timeline.sendAttachment(params, AttachmentKind.Image(imageInfo = imageInfo, thumbnailSource = null))
        }
    }

    suspend fun sendGenericFile(timeline: Timeline, file: File, mimeType: String?) {
        withContext(Dispatchers.IO) {
            val params = UploadParameters(
                source = UploadSource.File(file.absolutePath),
                caption = null,
                formattedCaption = null,
                mentions = null,
                inReplyTo = null,
                extraContentJson = null,
            )
            val fileInfo = FileInfo(
                mimetype = mimeType,
                size = file.length().toULong(),
                thumbnailInfo = null,
                thumbnailSource = null,
            )
            timeline.sendAttachment(params, AttachmentKind.File(fileInfo = fileInfo))
        }
    }

    suspend fun sendAudioFile(
        timeline: Timeline,
        file: File,
        mimeType: String?,
        durationMs: Long,
    ) {
        withContext(Dispatchers.IO) {
            val params = UploadParameters(
                source = UploadSource.File(file.absolutePath),
                caption = null,
                formattedCaption = null,
                mentions = null,
                inReplyTo = null,
                extraContentJson = null,
            )
            val audioInfo = AudioInfo(
                duration = Duration.ofMillis(durationMs.coerceAtLeast(500L)),
                size = file.length().toULong(),
                mimetype = mimeType ?: "audio/mp4",
            )
            timeline.sendAttachment(params, AttachmentKind.Audio(audioInfo = audioInfo))
        }
    }
}

class TimelineSession(
    val room: Room,
    val timeline: Timeline,
    private val handle: TaskHandle,
) {
    fun close() {
        handle.cancel()
        timeline.close()
    }
}

private const val INITIAL_SYNC_WAIT_MS = 2 * 60 * 1000L

/**
 * Calcola lo stato dei bridge a partire dalle stanze sincronizzate.
 */
internal fun buildBridgeStatuses(
    summaries: List<ChatRoomSummary>,
    domain: String,
    readyNetworks: Set<BridgeNetwork>,
    disconnectedNetworks: Set<BridgeNetwork> = emptySet(),
    autoJoiningNetworks: Set<BridgeNetwork> = emptySet(),
    provisionedNetworks: Map<BridgeNetwork, Boolean> = emptyMap(),
    nowMs: Long = 0L,
): List<BridgeStatus> {
    val botRooms = summaries.filter { it.isBridgeBotRoom || it.network.category == BridgeCategory.AI }
    return BridgeNetwork.entries
        .filter { it != BridgeNetwork.MATRIX }
        .map { net ->
            val matchingBots = botRooms
                .filter { bot ->
                    bot.network == net &&
                        (net.category == BridgeCategory.AI || bot.joinedMembersCount >= 2)
                }
                .sortedByDescending { it.lastTimestampMs }
            val matchingBot = matchingBots.firstOrNull { bot ->
                val msg = bot.lastMessage.trim().lowercase()
                !msg.contains("not your management room") && msg != "login" && msg != "login instagram"
            }
            val hasBotConfirmedLogin = matchingBots.any { bot ->
                val msg = bot.lastMessage.lowercase()
                msg.contains("successfully logged in") || msg.contains("logged in as")
            }
            val hasBotConfirmedLogout = matchingBots.any { bot ->
                val msg = bot.lastMessage.lowercase()
                msg.contains("successfully logged out") ||
                    msg.contains("you have been logged out") ||
                    msg.contains("logout successful") ||
                    msg.contains("not logged in") ||
                    msg.contains("no logins") ||
                    msg.contains("no usable logins") ||
                    msg.contains("no active logins") ||
                    msg.contains("don't have any logins") ||
                    msg.contains("have no logins") ||
                    msg.contains("logged out") ||
                    msg.contains("scollegata") ||
                    msg.contains("scollegato") ||
                    ((msg.contains("your logins:") || msg.contains("logout <login id>")) &&
                        parseBridgeLogins(bot.lastMessage).isEmpty())
            }
            val hasBridgedChats = summaries.any { !it.isBridgeBotRoom && it.network == net }
            val isExplicitlyDisconnected = hasBotConfirmedLogout || net in disconnectedNetworks
            val isLinked = if (net.category == BridgeCategory.AI) {
                matchingBot != null
            } else {
                !isExplicitlyDisconnected && (hasBridgedChats || hasBotConfirmedLogin)
            }
            val isPresent = matchingBot != null || hasBridgedChats
            val isWip = !isPresent && net !in readyNetworks
            val isAutoJoining = net in autoJoiningNetworks
            val latestLoginTimestampMs = matchingBots
                .firstOrNull { bot ->
                    val msg = bot.lastMessage.lowercase()
                    msg.contains("successfully logged in") || msg.contains("logged in as")
                }
                ?.lastTimestampMs
                ?: 0L
            val isInitialSyncPending = hasBotConfirmedLogin && !hasBridgedChats && (
                nowMs <= 0L ||
                    latestLoginTimestampMs <= 0L ||
                    (nowMs - latestLoginTimestampMs) < INITIAL_SYNC_WAIT_MS
                )
            val isBridgeSyncing = isLinked && net.category != BridgeCategory.AI && (isAutoJoining || isInitialSyncPending)
            val isServerProvisioned: Boolean? = if (isPresent || isLinked) {
                true
            } else {
                provisionedNetworks[net]
            }
            val defaultBotName = net.botLocalpartPrefixes.firstOrNull() ?: "${net.name.lowercase()}bot"
            BridgeStatus(
                network = net,
                botUserId = "@$defaultBotName:$domain",
                roomId = matchingBot?.id,
                isConnected = isLinked,
                isWorkInProgress = isWip,
                isSyncing = isBridgeSyncing,
                isServerProvisioned = isServerProvisioned,
                summary = when {
                    isExplicitlyDisconnected -> "Scollegato • tocca per collegare"
                    isAutoJoining -> "Sincronizzazione chat in corso..."
                    hasBridgedChats -> "Attivo • chat sincronizzate"
                    isInitialSyncPending -> "Collegato • sincronizzazione iniziale..."
                    hasBotConfirmedLogin -> "Collegato • nessuna chat ancora"
                    matchingBot != null && net.category == BridgeCategory.AI -> "Assistente pronto"
                    matchingBot != null -> "Non collegato • tocca per collegare"
                    isWip -> "In arrivo"
                    isServerProvisioned == false -> "Non attivo sul server • attiva da desktop o server"
                    else -> "Non collegato • tocca per collegare"
                },
            )
        }
}
