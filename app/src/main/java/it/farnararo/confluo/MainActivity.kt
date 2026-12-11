package it.farnararo.confluo

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import it.farnararo.confluo.data.AppLockPolicy
import it.farnararo.confluo.push.NotificationHelper
import it.farnararo.confluo.ui.ConfluoViewModel
import it.farnararo.confluo.ui.BridgesScreen
import it.farnararo.confluo.ui.ChatScreen
import it.farnararo.confluo.ui.InboxScreen
import it.farnararo.confluo.ui.LoginScreen
import it.farnararo.confluo.ui.MergeChatsScreen
import it.farnararo.confluo.ui.OnboardingScreen
import it.farnararo.confluo.ui.SettingsScreen
import it.farnararo.confluo.ui.theme.ConfluoBackground
import it.farnararo.confluo.ui.theme.ConfluoPrimary
import it.farnararo.confluo.ui.theme.ConfluoTextPrimary
import it.farnararo.confluo.ui.theme.ConfluoTextSecondary
import it.farnararo.confluo.ui.theme.ConfluoTheme
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

class MainActivity : FragmentActivity() {
    private var pendingDeepLinkRoomId by mutableStateOf<String?>(null)
    private var pendingPairingUri by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingDeepLinkRoomId = intent?.getStringExtra(NotificationHelper.EXTRA_ROOM_ID)
        pendingPairingUri = intent?.dataString?.takeIf { it.startsWith("confluo://pair") }
        enableEdgeToEdge()
        setContent {
            ConfluoRoot(
                deepLinkRoomId = pendingDeepLinkRoomId,
                onConsumeDeepLink = { pendingDeepLinkRoomId = null },
                pairingUri = pendingPairingUri,
                onConsumePairingUri = { pendingPairingUri = null },
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val roomId = intent.getStringExtra(NotificationHelper.EXTRA_ROOM_ID)
        if (!roomId.isNullOrBlank()) {
            pendingDeepLinkRoomId = roomId
        }
        val pair = intent.dataString?.takeIf { it.startsWith("confluo://pair") }
        if (!pair.isNullOrBlank()) {
            pendingPairingUri = pair
        }
    }
}

@Composable
private fun ConfluoRoot(
    deepLinkRoomId: String? = null,
    onConsumeDeepLink: () -> Unit = {},
    pairingUri: String? = null,
    onConsumePairingUri: () -> Unit = {},
    vm: ConfluoViewModel = viewModel(),
) {
    val isRestoring by vm.isRestoring.collectAsState()
    val isLoggedIn by vm.isLoggedIn.collectAsState()
    val isLoggingIn by vm.isLoggingIn.collectAsState()
    val loginError by vm.loginError.collectAsState()
    val showOnboarding by vm.showOnboarding.collectAsState()
    val appLockSettings by vm.appLockSettings.collectAsState()
    val themeMode by vm.themeMode.collectAsState()

    ConfluoTheme(themeMode = themeMode) {
        ConfluoRootContent(
            deepLinkRoomId = deepLinkRoomId,
            onConsumeDeepLink = onConsumeDeepLink,
            pairingUri = pairingUri,
            onConsumePairingUri = onConsumePairingUri,
            vm = vm,
            isRestoring = isRestoring,
            isLoggedIn = isLoggedIn,
            isLoggingIn = isLoggingIn,
            loginError = loginError,
            showOnboarding = showOnboarding,
            appLockSettings = appLockSettings,
            themeMode = themeMode,
        )
    }
}

@Composable
private fun ConfluoRootContent(
    deepLinkRoomId: String?,
    onConsumeDeepLink: () -> Unit,
    pairingUri: String? = null,
    onConsumePairingUri: () -> Unit = {},
    vm: ConfluoViewModel,
    isRestoring: Boolean,
    isLoggedIn: Boolean,
    isLoggingIn: Boolean,
    loginError: String?,
    showOnboarding: Boolean,
    appLockSettings: it.farnararo.confluo.data.AppLockSettings,
    themeMode: it.farnararo.confluo.data.ThemeMode,
) {

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var isAppLocked by rememberSaveable { mutableStateOf(false) }
    var lastBackgroundAtMs by rememberSaveable { mutableLongStateOf(0L) }
    var lockInitialized by rememberSaveable { mutableStateOf(false) }
    var lockError by remember { mutableStateOf<String?>(null) }

    // With app lock on, keep chat content out of screenshots and the recent-apps thumbnail.
    LaunchedEffect(appLockSettings.enabled) {
        val window = (context as? Activity)?.window ?: return@LaunchedEffect
        if (appLockSettings.enabled) {
            window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    LaunchedEffect(appLockSettings.enabled, isLoggedIn) {
        if (!appLockSettings.enabled || !isLoggedIn) {
            isAppLocked = false
            lockInitialized = true
        } else if (!lockInitialized) {
            isAppLocked = true
            lockInitialized = true
        }
    }

    val launchBiometricPrompt = remember(context) {
        {
            val activity = context as? FragmentActivity
            if (activity != null) {
                lockError = null
                val executor = ContextCompat.getMainExecutor(activity)
                val prompt = BiometricPrompt(
                    activity,
                    executor,
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                            isAppLocked = false
                            lockError = null
                        }

                        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                            if (errorCode != BiometricPrompt.ERROR_USER_CANCELED &&
                                errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON
                            ) {
                                lockError = errString.toString()
                            }
                        }
                    },
                )
                val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
                    BiometricManager.Authenticators.BIOMETRIC_WEAK or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL
                val info = BiometricPrompt.PromptInfo.Builder()
                    .setTitle("Sblocca Confluo")
                    .setSubtitle("Usa impronta, volto o credenziali del dispositivo")
                    .setAllowedAuthenticators(authenticators)
                    .build()
                prompt.authenticate(info)
            }
        }
    }

    DisposableEffect(lifecycleOwner, appLockSettings, isLoggedIn) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    if (appLockSettings.enabled && isLoggedIn) {
                        lastBackgroundAtMs = System.currentTimeMillis()
                    }
                }
                Lifecycle.Event.ON_START -> {
                    if (AppLockPolicy.shouldLock(
                            enabled = appLockSettings.enabled && isLoggedIn,
                            timeout = appLockSettings.timeout,
                            lastBackgroundAtMs = lastBackgroundAtMs,
                            nowMs = System.currentTimeMillis(),
                        )
                    ) {
                        isAppLocked = true
                    }
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(isAppLocked, isLoggedIn, isRestoring) {
        if (isAppLocked && isLoggedIn && !isRestoring) {
            launchBiometricPrompt()
        }
    }
    var hasContactsPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_CONTACTS,
            ) == PackageManager.PERMISSION_GRANTED,
        )
    }
    var hasNotificationsPermission by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) == PackageManager.PERMISSION_GRANTED,
        )
    }
    var contactsPromptedThisSession by remember { mutableStateOf(false) }

    val permissionsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        val contactsNowGranted = results[Manifest.permission.READ_CONTACTS] == true ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_CONTACTS,
            ) == PackageManager.PERMISSION_GRANTED
        hasContactsPermission = contactsNowGranted
        if (contactsNowGranted) vm.refreshContacts()

        hasNotificationsPermission = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            results[Manifest.permission.POST_NOTIFICATIONS] == true ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val grantedNow = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.READ_CONTACTS,
                ) == PackageManager.PERMISSION_GRANTED
                if (grantedNow != hasContactsPermission) {
                    hasContactsPermission = grantedNow
                    if (grantedNow) vm.refreshContacts()
                }
                hasNotificationsPermission = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                    ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.POST_NOTIFICATIONS,
                    ) == PackageManager.PERMISSION_GRANTED
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val requestContactsPermission: () -> Unit = {
        val activity = context as? Activity
        val canAskSystem = activity == null ||
            !contactsPromptedThisSession ||
            ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.READ_CONTACTS)
        if (canAskSystem) {
            contactsPromptedThisSession = true
            permissionsLauncher.launch(arrayOf(Manifest.permission.READ_CONTACTS))
        } else {
            val intent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.packageName, null),
            )
            context.startActivity(intent)
        }
    }

    val requestNotificationsPermission: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissionsLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
        }
    }

    LaunchedEffect(isLoggedIn, showOnboarding) {
        if (!isLoggedIn || showOnboarding) return@LaunchedEffect
        val missing = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val notifGranted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) == PackageManager.PERMISSION_GRANTED
                if (!notifGranted) add(Manifest.permission.POST_NOTIFICATIONS)
            }
            if (!hasContactsPermission) {
                add(Manifest.permission.READ_CONTACTS)
            }
        }
        if (missing.isNotEmpty()) {
            if (Manifest.permission.READ_CONTACTS in missing) {
                contactsPromptedThisSession = true
            }
            permissionsLauncher.launch(missing.toTypedArray())
        }
    }

    if (isRestoring) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(ConfluoBackground),
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator(color = ConfluoPrimary)
        }
        return
    }

    if (!isLoggedIn) {
        LoginScreen(
            isLoggingIn = isLoggingIn,
            error = loginError,
            onLogin = { hs, user, pass -> vm.login(hs, user, pass) },
            onLoginWithToken = { hs, token -> vm.loginWithToken(hs, token) },
            initialPairingUri = pairingUri,
        )
        LaunchedEffect(pairingUri) {
            if (pairingUri != null) onConsumePairingUri()
        }
        return
    }

    if (isAppLocked && appLockSettings.enabled) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(ConfluoBackground)
                .padding(32.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Lock,
                    contentDescription = null,
                    tint = ConfluoPrimary,
                    modifier = Modifier.size(56.dp),
                )
                Text(
                    text = "Confluo bloccata",
                    color = ConfluoTextPrimary,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = lockError ?: "Autenticati per accedere ai tuoi messaggi",
                    color = ConfluoTextSecondary,
                    fontSize = 13.sp,
                )
                Spacer(modifier = Modifier.height(8.dp))
                Button(
                    onClick = launchBiometricPrompt,
                    colors = ButtonDefaults.buttonColors(containerColor = ConfluoPrimary),
                ) {
                    Text("Sblocca")
                }
            }
        }
        return
    }

    val navController = rememberNavController()
    val rooms by vm.filteredRooms.collectAsState()
    val inboxRooms by vm.inboxRooms.collectAsState()
    val allRooms by vm.allRooms.collectAsState()
    val mergeSuggestions by vm.mergeSuggestions.collectAsState()
    val mergedGroups by vm.mergedGroups.collectAsState()
    val selectedTab by vm.selectedTab.collectAsState()
    val selectedNetwork by vm.selectedNetwork.collectAsState()
    val searchQuery by vm.searchQuery.collectAsState()
    val syncStatus by vm.syncStatus.collectAsState()
    val initialSyncState by vm.initialSyncState.collectAsState()
    val messages by vm.messages.collectAsState()
    val replyingTo by vm.replyingTo.collectAsState()
    val editingMessage by vm.editingMessage.collectAsState()
    val activeOutgoingRoomId by vm.activeOutgoingRoomId.collectAsState()
    val activeTimelineNetworkFilter by vm.activeTimelineNetworkFilter.collectAsState()
    val bridgeStatuses by vm.bridgeStatuses.collectAsState()
    val wizardState by vm.wizardState.collectAsState()
    val currentUserId by vm.currentUserId.collectAsState()
    val recoveryState by vm.recoveryState.collectAsState()
    val verificationState by vm.verificationState.collectAsState()
    val pushSettings by vm.pushSettings.collectAsState()
    val incognitoSettings by vm.incognitoSettings.collectAsState()
    val sttSettings by vm.sttSettings.collectAsState()
    val transcriptions by vm.transcriptions.collectAsState()
    val transcribingEventIds by vm.transcribingEventIds.collectAsState()
    val transcriptionErrors by vm.transcriptionErrors.collectAsState()
    val showBridgeBots by vm.showBridgeBots.collectAsState()
    val autoMergeEnabled by vm.autoMergeEnabled.collectAsState()
    val roomDrafts by vm.roomDrafts.collectAsState()
    val bookmarks by vm.bookmarks.collectAsState()
    val autoArchiveRule by vm.autoArchiveRule.collectAsState()
    val scheduledMessages by vm.scheduledMessages.collectAsState()
    val userSearchResults by vm.userSearchResults.collectAsState()
    val chatError by vm.chatError.collectAsState()
    val contacts by vm.contacts.collectAsState()
    val contactCallbacks = remember(vm) { vm.contactActions.callbacks() }

    fun mergeManually(roomIds: List<String>, defaultRoomId: String?, existingGroupId: String?) {
        val existing = existingGroupId?.let { gid -> mergedGroups.firstOrNull { it.id == gid } }
        if (existing != null) {
            // Extend the existing merged chat: same id, same custom name.
            vm.updateMergedGroup(existing.id, existing.customName, defaultRoomId, roomIds)
        } else {
            vm.mergeRooms(roomIds, "", defaultRoomId)
        }
    }

    fun navigateToRoom(roomId: String) {
        val encoded = URLEncoder.encode(roomId, StandardCharsets.UTF_8.name())
        navController.navigate("chat/$encoded")
    }

    fun navigateToLinkedRoom(roomId: String) {
        val encoded = URLEncoder.encode(roomId, StandardCharsets.UTF_8.name())
        navController.navigate("chat/$encoded") {
            popUpTo("inbox")
        }
    }

    LaunchedEffect(deepLinkRoomId, isLoggedIn, isAppLocked) {
        if (!deepLinkRoomId.isNullOrBlank() && isLoggedIn && !isAppLocked) {
            navigateToRoom(deepLinkRoomId)
            onConsumeDeepLink()
        }
    }

    NavHost(navController = navController, startDestination = "inbox") {
        composable("inbox") {
            InboxScreen(
                rooms = rooms,
                allRooms = allRooms,
                mergeSuggestions = mergeSuggestions,
                mergedGroups = mergedGroups,
                roomDrafts = roomDrafts,
                bookmarks = bookmarks,
                onRemoveBookmark = vm::removeBookmark,
                contacts = contacts,
                contactCallbacks = contactCallbacks,
                onScheduleRoomReminder = { room, remindAtMs ->
                    vm.scheduleReminder(
                        roomId = room.id,
                        roomName = room.displayName,
                        previewText = room.lastMessage,
                        remindAtMs = remindAtMs,
                    )
                },
                selectedTab = selectedTab,
                selectedNetwork = selectedNetwork,
                searchQuery = searchQuery,
                syncStatus = syncStatus,
                initialSyncState = initialSyncState,
                userSearchResults = userSearchResults,
                hasContactsPermission = hasContactsPermission,
                onRequestContactsPermission = requestContactsPermission,
                onSelectTab = vm::selectTab,
                onSelectNetwork = vm::selectNetworkFilter,
                onSearchChange = vm::updateSearchQuery,
                onOpenRoom = ::navigateToRoom,
                onTogglePin = vm::togglePinRoom,
                onToggleArchive = vm::toggleArchiveRoom,
                onToggleUnread = vm::toggleUnreadRoom,
                incognitoSettings = incognitoSettings,
                onToggleIncognito = vm::toggleRoomIncognito,
                onSearchUsers = vm::searchUsers,
                onClearUserSearch = vm::clearUserSearch,
                onStartDirectChat = { userId, title ->
                    vm.openOrCreateDirectChat(userId, title, onRoomReady = ::navigateToRoom)
                },
                onCreateGroupChat = { name, invites ->
                    vm.createGroupChat(name, invites, ::navigateToRoom)
                },
                onOpenBridges = { navController.navigate("bridges") },
                onOpenSettings = { navController.navigate("settings") },
                onOpenMergeScreen = { initialRoomId ->
                    if (initialRoomId == null) {
                        navController.navigate("merge")
                    } else {
                        val encoded = URLEncoder.encode(initialRoomId, StandardCharsets.UTF_8.name())
                        navController.navigate("merge?roomId=$encoded")
                    }
                },
                onMergeRooms = { roomIds, customName, defaultRoomId ->
                    vm.mergeRooms(roomIds, customName, defaultRoomId)
                },
                onUpdateMergedGroup = vm::updateMergedGroup,
                onUnmergeGroup = { gid -> vm.unmergeGroup(gid) },
                onDismissMergeSuggestion = vm::dismissMergeSuggestion,
                onLoadAvatar = vm::loadAvatar,
            )
        }

        composable("chat/{roomId}") { backStackEntry ->
            val encodedId = backStackEntry.arguments?.getString("roomId") ?: return@composable
            val roomId = URLDecoder.decode(encodedId, StandardCharsets.UTF_8.name())
            val roomSummary = inboxRooms.firstOrNull { it.id == roomId }
                ?: allRooms.firstOrNull { it.id == roomId }
            val editingGroup = roomSummary?.mergedGroupId?.let { gid ->
                mergedGroups.firstOrNull { it.id == gid }
            }

            LaunchedEffect(roomId) {
                vm.openRoom(roomId)
            }
            val leaveChat: () -> Unit = {
                vm.closeRoom()
                navController.popBackStack()
            }
            // System back must run the same cleanup as the toolbar back arrow.
            BackHandler(onBack = leaveChat)
            // Scheduled messages of a merged chat are stored with the member room they go to.
            val scheduledRoomIds = remember(editingGroup, roomId) {
                editingGroup?.roomIds?.toSet().orEmpty() + roomId
            }

            ChatScreen(
                room = roomSummary,
                messages = messages,
                replyingTo = replyingTo,
                editingMessage = editingMessage,
                activeOutgoingRoomId = activeOutgoingRoomId,
                activeNetworkFilter = activeTimelineNetworkFilter,
                allRooms = allRooms,
                editingGroup = editingGroup,
                mergedGroups = mergedGroups,
                initialDraft = roomDrafts[roomId],
                errorMessage = chatError,
                onErrorShown = vm::clearChatError,
                onDraftChanged = { text, reply -> vm.saveDraft(roomId, text, reply) },
                bookmarkedEventIds = remember(bookmarks, roomId) {
                    bookmarks.filter { it.roomId == roomId }.map { it.eventId }.toSet()
                },
                onToggleBookmark = { msg ->
                    vm.toggleBookmark(roomId, roomSummary?.displayName ?: roomId, msg)
                },
                scheduledMessages = remember(scheduledMessages, scheduledRoomIds) {
                    scheduledMessages.filter { it.roomId in scheduledRoomIds }.sortedBy { it.scheduledAtMs }
                },
                onScheduleMessage = { text, scheduledAtMs ->
                    val targetOut = activeOutgoingRoomId ?: roomId
                    vm.scheduleMessage(
                        roomId = targetOut,
                        roomName = roomSummary?.displayName ?: roomId,
                        text = text,
                        replyToEventId = replyingTo?.eventId,
                        scheduledAtMs = scheduledAtMs,
                    )
                },
                onUpdateScheduledMessage = vm::updateScheduledMessage,
                onCancelScheduledMessage = vm::cancelScheduledMessage,
                onScheduleReminder = { msg, remindAtMs ->
                    vm.scheduleReminder(
                        roomId = roomId,
                        roomName = roomSummary?.displayName ?: roomId,
                        eventId = msg.eventId,
                        previewText = msg.body.ifBlank { msg.filename ?: "Messaggio" },
                        remindAtMs = remindAtMs,
                    )
                },
                onBack = leaveChat,
                onPaginateBackwards = vm::paginateBackwards,
                onSendMessage = { text, onFailed -> vm.sendMessage(text, onFailed) },
                onSendImage = vm::sendImageFromUri,
                onSendFile = vm::sendFileFromUri,
                onSendVoiceNote = vm::sendVoiceNote,
                onReplyTo = vm::setReplyingTo,
                onEditMessage = vm::setEditingMessage,
                onRedactMessage = vm::redactMessage,
                onToggleReaction = vm::toggleReaction,
                onTypingChanged = vm::onTypingChanged,
                isIncognito = it.farnararo.confluo.data.IncognitoPolicy.isIncognito(
                    settings = incognitoSettings,
                    roomId = roomId,
                    memberRoomIds = editingGroup?.roomIds.orEmpty(),
                ),
                isGlobalIncognito = incognitoSettings.globalEnabled,
                onToggleIncognito = { vm.toggleRoomIncognito(roomId) },
                onMarkAsRead = { vm.markRoomExplicitlyRead(roomId) },
                onSelectOutgoingRoom = vm::setActiveOutgoingRoom,
                onToggleNetworkFilter = vm::setActiveTimelineNetworkFilter,
                onUpdateMergedGroup = vm::updateMergedGroup,
                onUnmergeGroup = { gid ->
                    vm.unmergeGroup(gid) {
                        vm.closeRoom()
                        navController.popBackStack()
                    }
                },
                contacts = contacts,
                contactCallbacks = contactCallbacks,
                onOpenLinkedRoom = ::navigateToLinkedRoom,
                onLoadMedia = vm::loadMedia,
                onLoadAvatar = vm::loadAvatar,
                transcriptions = transcriptions,
                transcribingEventIds = transcribingEventIds,
                transcriptionErrors = transcriptionErrors,
                autoTranscribeAudio = sttSettings.autoTranscribe,
                onTranscribeAudio = vm::transcribeAudio,
            )
        }

        composable("merge") {
            val mergedIds = remember(mergedGroups) {
                mergedGroups.flatMap { it.roomIds }.toSet()
            }
            MergeChatsScreen(
                allRooms = inboxRooms,
                mergedRoomIds = mergedIds,
                suggestions = mergeSuggestions,
                initialRoomId = null,
                onBack = { navController.popBackStack() },
                onAcceptSuggestion = { suggestion ->
                    val ids = suggestion.rooms.map { it.id }
                    vm.mergeRooms(ids, "", ids.firstOrNull())
                },
                onDismissSuggestion = vm::dismissMergeSuggestion,
                onMergeManual = ::mergeManually,
                onLoadAvatar = vm::loadAvatar,
            )
        }

        composable("merge?roomId={roomId}") { backStackEntry ->
            val encodedId = backStackEntry.arguments?.getString("roomId")
            val initialRoomId = encodedId?.let { URLDecoder.decode(it, StandardCharsets.UTF_8.name()) }
            val mergedIds = remember(mergedGroups) {
                mergedGroups.flatMap { it.roomIds }.toSet()
            }
            MergeChatsScreen(
                allRooms = inboxRooms,
                mergedRoomIds = mergedIds,
                suggestions = mergeSuggestions,
                initialRoomId = initialRoomId,
                onBack = { navController.popBackStack() },
                onAcceptSuggestion = { suggestion ->
                    val ids = suggestion.rooms.map { it.id }
                    vm.mergeRooms(ids, "", ids.firstOrNull())
                },
                onDismissSuggestion = vm::dismissMergeSuggestion,
                onMergeManual = ::mergeManually,
                onLoadAvatar = vm::loadAvatar,
            )
        }

        composable("bridges") {
            val leaveBridges: () -> Unit = {
                vm.closeBridgeWizard()
                navController.popBackStack()
            }
            BackHandler(onBack = leaveBridges)
            BridgesScreen(
                bridges = bridgeStatuses,
                initialSyncState = initialSyncState,
                wizardState = wizardState,
                onBack = leaveBridges,
                onOpenBotRoom = ::navigateToRoom,
                onConnectAiBot = { botUserId, displayName ->
                    vm.openOrCreateDirectChat(botUserId, displayName, encrypted = false, onRoomReady = ::navigateToRoom)
                },
                onDisconnectAiBot = vm::disconnectAiBot,
                onStartWizard = vm::startBridgeWizard,
                onSwitchWizardToLink = vm::switchWizardToLink,
                onSendWizardCommand = vm::runWizardCommand,
                onRetryWizard = vm::retryWizard,
                onCloseWizard = vm::closeBridgeWizard,
                onRefreshProvisioning = vm::refreshBridgeProvisioning,
            )
        }

        composable("settings") {
            SettingsScreen(
                userId = currentUserId,
                syncStatus = syncStatus,
                recoveryState = recoveryState,
                verificationState = verificationState,
                pushSettings = pushSettings,
                appLockSettings = appLockSettings,
                onToggleAppLock = vm::setAppLockEnabled,
                onSelectAppLockTimeout = vm::setAppLockTimeout,
                incognitoSettings = incognitoSettings,
                onToggleGlobalIncognito = vm::setGlobalIncognito,
                hasPushDistributor = remember { vm.hasPushDistributor() },
                hasContactsPermission = hasContactsPermission,
                onRequestContactsPermission = requestContactsPermission,
                onRefreshContacts = vm::refreshContacts,
                showBridgeBots = showBridgeBots,
                onToggleShowBridgeBots = vm::toggleShowBridgeBots,
                autoMergeEnabled = autoMergeEnabled,
                onToggleAutoMerge = vm::setAutoMergeEnabled,
                autoArchiveRule = autoArchiveRule,
                onSelectAutoArchiveRule = vm::setAutoArchiveRule,
                themeMode = themeMode,
                onSelectThemeMode = vm::setThemeMode,
                sttSettings = sttSettings,
                onSaveSttSettings = vm::saveSttSettings,
                onRecoverEncryption = vm::recoverEncryption,
                onSavePushSettings = vm::savePushSettings,
                onClearCacheAndResync = vm::clearCacheAndResync,
                onOpenOnboarding = vm::openOnboarding,
                onLogout = vm::logout,
                onBack = { navController.popBackStack() },
            )
        }
    }

    if (showOnboarding) {
        OnboardingScreen(
            syncStatus = syncStatus,
            initialSyncState = initialSyncState,
            connectedBridgesCount = bridgeStatuses.count { it.isConnected },
            hasNotificationsPermission = hasNotificationsPermission,
            hasPushDistributor = remember { vm.hasPushDistributor() },
            hasContactsPermission = hasContactsPermission,
            onRequestNotificationsPermission = requestNotificationsPermission,
            onRequestContactsPermission = requestContactsPermission,
            onOpenBridges = {
                vm.completeOnboarding()
                navController.navigate("bridges") {
                    popUpTo("inbox")
                }
            },
            onFinish = {
                vm.completeOnboarding()
                navController.popBackStack("inbox", inclusive = false)
            },
        )
    }
}
