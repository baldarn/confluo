package it.farnararo.confluo.ui

import android.Manifest
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.ScheduleSend
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import it.farnararo.confluo.model.BridgeNetwork
import it.farnararo.confluo.model.ChatMessage
import it.farnararo.confluo.model.ChatRoomSummary
import it.farnararo.confluo.model.MergedChatGroup
import it.farnararo.confluo.model.MessageKind
import it.farnararo.confluo.model.RoomDraft
import it.farnararo.confluo.model.ScheduledMessage
import it.farnararo.confluo.model.SendStatus
import it.farnararo.confluo.model.UnifiedContact
import it.farnararo.confluo.ui.components.AvatarWithNetworkBadge
import it.farnararo.confluo.ui.components.MergeChatsDialog
import it.farnararo.confluo.ui.components.NetworkPill
import it.farnararo.confluo.ui.components.ScheduleTimeDialog
import it.farnararo.confluo.ui.components.UnmergeConfirmDialog
import it.farnararo.confluo.ui.components.UserAvatar
import it.farnararo.confluo.ui.contacts.ContactCallbacks
import it.farnararo.confluo.ui.contacts.ContactSheet
import it.farnararo.confluo.ui.theme.ConfluoBackground
import it.farnararo.confluo.ui.theme.ConfluoDivider
import it.farnararo.confluo.ui.theme.ConfluoError
import it.farnararo.confluo.ui.theme.ConfluoIncomingLinkThemeColor
import it.farnararo.confluo.ui.theme.ConfluoOnPrimary
import it.farnararo.confluo.ui.theme.ConfluoPrimary
import it.farnararo.confluo.ui.theme.ConfluoSurface
import it.farnararo.confluo.ui.theme.ConfluoSurfaceElevated
import it.farnararo.confluo.ui.theme.ConfluoTextPrimary
import it.farnararo.confluo.ui.theme.ConfluoTextSecondary
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.matrix.rustcomponents.sdk.MediaSource
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, FlowPreview::class)
@Composable
fun ChatScreen(
    room: ChatRoomSummary?,
    messages: List<ChatMessage>,
    replyingTo: ChatMessage?,
    editingMessage: ChatMessage?,
    activeOutgoingRoomId: String? = null,
    activeNetworkFilter: BridgeNetwork? = null,
    allRooms: List<ChatRoomSummary> = emptyList(),
    editingGroup: MergedChatGroup? = null,
    mergedGroups: List<MergedChatGroup> = emptyList(),
    initialDraft: RoomDraft? = null,
    errorMessage: String? = null,
    onErrorShown: () -> Unit = {},
    onDraftChanged: (String, ChatMessage?) -> Unit = { _, _ -> },
    bookmarkedEventIds: Set<String> = emptySet(),
    onToggleBookmark: (ChatMessage) -> Unit = {},
    scheduledMessages: List<ScheduledMessage> = emptyList(),
    onScheduleMessage: (text: String, scheduledAtMs: Long) -> Unit = { _, _ -> },
    onUpdateScheduledMessage: (id: String, text: String, scheduledAtMs: Long) -> Unit = { _, _, _ -> },
    onCancelScheduledMessage: (id: String) -> Unit = {},
    onScheduleReminder: (ChatMessage, Long) -> Unit = { _, _ -> },
    onBack: () -> Unit,
    onPaginateBackwards: () -> Unit,
    /** Returns false when the message was not queued; the callback receives the text of a later failure. */
    onSendMessage: (text: String, onFailed: (String) -> Unit) -> Boolean,
    onSendImage: (Uri) -> Unit,
    onSendFile: (Uri) -> Unit,
    onSendVoiceNote: (File, Long) -> Unit,
    onReplyTo: (ChatMessage?) -> Unit,
    onEditMessage: (ChatMessage?) -> Unit,
    onRedactMessage: (String?) -> Unit,
    onToggleReaction: (eventId: String?, emoji: String) -> Unit,
    onTypingChanged: (Boolean) -> Unit,
    isIncognito: Boolean = false,
    isGlobalIncognito: Boolean = false,
    onToggleIncognito: () -> Unit = {},
    onMarkAsRead: () -> Unit = {},
    onSelectOutgoingRoom: (String) -> Unit = {},
    onToggleNetworkFilter: (BridgeNetwork?) -> Unit = {},
    onUpdateMergedGroup: (groupId: String, customName: String, defaultRoomId: String?, roomIds: List<String>) -> Unit = { _, _, _, _ -> },
    onUnmergeGroup: (String) -> Unit = {},
    contacts: List<UnifiedContact> = emptyList(),
    contactCallbacks: ContactCallbacks = ContactCallbacks(),
    onOpenLinkedRoom: (roomId: String) -> Unit = {},
    onLoadMedia: suspend (MediaSource) -> ByteArray?,
    onLoadAvatar: suspend (String) -> ByteArray? = { null },
    transcriptions: Map<String, String> = emptyMap(),
    transcribingEventIds: Set<String> = emptySet(),
    transcriptionErrors: Map<String, String> = emptyMap(),
    autoTranscribeAudio: Boolean = false,
    onTranscribeAudio: (eventId: String, source: MediaSource, filename: String?, mimeType: String?) -> Unit = { _, _, _, _ -> },
) {
    var showHeaderMenu by remember { mutableStateOf(false) }
    var showContactSheet by remember { mutableStateOf(false) }
    var showManageMergeDialog by remember { mutableStateOf(false) }
    var showUnmergeDialog by remember { mutableStateOf(false) }
    var showScheduleSendDialog by remember { mutableStateOf(false) }
    var reschedulingItem by remember { mutableStateOf<ScheduledMessage?>(null) }
    var reminderTargetMsg by remember { mutableStateOf<ChatMessage?>(null) }
    val context = LocalContext.current
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    var draft by remember(room?.id) { mutableStateOf(initialDraft?.text.orEmpty()) }
    var restoredReplyDraft by remember(room?.id) { mutableStateOf(false) }
    val listState = rememberLazyListState()

    var isRecording by remember { mutableStateOf(false) }
    var recorder by remember { mutableStateOf<MediaRecorder?>(null) }
    var recordFile by remember { mutableStateOf<File?>(null) }
    var recordStartMs by remember { mutableStateOf(0L) }

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri: Uri? ->
        if (uri != null) onSendImage(uri)
    }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri: Uri? ->
        if (uri != null) onSendFile(uri)
    }

    fun startRecording() {
        val outFile = File(context.cacheDir, "voice_${System.currentTimeMillis()}.m4a")
        val mr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(context)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }
        runCatching {
            mr.setAudioSource(MediaRecorder.AudioSource.MIC)
            mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            mr.setAudioEncodingBitRate(64000)
            mr.setAudioSamplingRate(44100)
            mr.setOutputFile(outFile.absolutePath)
            mr.prepare()
            mr.start()
            recorder = mr
            recordFile = outFile
            recordStartMs = System.currentTimeMillis()
            isRecording = true
        }.onFailure {
            runCatching { mr.release() }
        }
    }

    fun stopRecordingAndSend() {
        val mr = recorder ?: return
        val file = recordFile
        val duration = System.currentTimeMillis() - recordStartMs
        recorder = null
        recordFile = null
        isRecording = false
        runCatching {
            mr.stop()
            mr.release()
            if (file != null && file.exists() && duration >= 400L) {
                onSendVoiceNote(file, duration)
            } else {
                file?.delete()
            }
        }.onFailure {
            runCatching { mr.release() }
            file?.delete()
        }
    }

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) startRecording()
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching {
                recorder?.stop()
                recorder?.release()
            }
        }
    }

    LaunchedEffect(room?.id, messages.size) {
        if (!restoredReplyDraft && initialDraft?.replyToEventId != null && replyingTo == null) {
            val target = messages.firstOrNull { it.eventId == initialDraft.replyToEventId }
            if (target != null) {
                restoredReplyDraft = true
                onReplyTo(target)
            }
        }
    }

    LaunchedEffect(editingMessage?.id) {
        if (editingMessage != null) {
            draft = editingMessage.body
        }
    }

    val currentReplyingTo by rememberUpdatedState(replyingTo)
    val currentEditingMessage by rememberUpdatedState(editingMessage)
    val currentOnDraftChanged by rememberUpdatedState(onDraftChanged)

    // Persist the draft at most every 500 ms while typing, and once more when leaving the chat.
    LaunchedEffect(room?.id) {
        if (room?.id == null) return@LaunchedEffect
        snapshotFlow { Triple(draft, currentReplyingTo, currentEditingMessage) }
            .drop(1)
            .debounce(500L)
            .collect { (text, reply, editing) ->
                if (editing == null) currentOnDraftChanged(text, reply)
            }
    }
    DisposableEffect(room?.id) {
        onDispose {
            if (room?.id != null && currentEditingMessage == null) {
                currentOnDraftChanged(draft, currentReplyingTo)
            }
        }
    }

    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(errorMessage) {
        val message = errorMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        onErrorShown()
    }

    // Auto-scroll only when the newest message changes (not when older ones are prepended) and
    // the user is already at the bottom or just sent it. Item 0 is the "load more" button.
    val lastMessage = messages.lastOrNull()
    val lastMessageKey = lastMessage?.let { "${it.roomId}:${it.id}" }
    val scrollMemo = remember(room?.id) { arrayOfNulls<String>(1) }
    LaunchedEffect(lastMessageKey) {
        if (lastMessageKey == null) return@LaunchedEffect
        val isFirstLoad = scrollMemo[0] == null
        scrollMemo[0] = lastMessageKey
        val lastItemIndex = messages.size
        if (isFirstLoad) {
            listState.scrollToItem(lastItemIndex)
            return@LaunchedEffect
        }
        val layoutInfo = listState.layoutInfo
        val lastVisible = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
        val nearBottom = lastVisible >= layoutInfo.totalItemsCount - 3
        if (nearBottom || lastMessage?.isOwn == true) {
            listState.animateScrollToItem(lastItemIndex)
        }
    }

    fun submitDraft() {
        val text = draft
        val accepted = onSendMessage(text) { failedText ->
            // Restore the text if the send failed later and the user has not typed something else.
            if (draft.isEmpty()) draft = failedText
        }
        if (accepted) draft = ""
    }

    Scaffold(
        containerColor = ConfluoBackground,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = ConfluoSurface),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Indietro",
                            tint = ConfluoTextPrimary,
                        )
                    }
                },
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (room != null) {
                            AvatarWithNetworkBadge(
                                name = room.displayName,
                                network = room.network,
                                avatarUrl = room.avatarUrl,
                                size = 42.dp,
                                onLoadAvatar = onLoadAvatar,
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                        }
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = room?.displayName ?: "Chat",
                                    color = ConfluoTextPrimary,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 16.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                if (room?.isEncrypted == true) {
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Icon(
                                        imageVector = Icons.Default.Lock,
                                        contentDescription = null,
                                        tint = ConfluoTextSecondary,
                                        modifier = Modifier.size(14.dp),
                                    )
                                }
                                if (isIncognito) {
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Icon(
                                        imageVector = Icons.Default.VisibilityOff,
                                        contentDescription = "Modalità Incognito attiva",
                                        tint = ConfluoPrimary,
                                        modifier = Modifier.size(14.dp),
                                    )
                                }
                            }
                            if (room != null) {
                                Spacer(modifier = Modifier.height(2.dp))
                                if (room.isMerged) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    ) {
                                        room.mergedRooms.map { it.network }.distinct().forEach { net ->
                                            val isSelected = activeNetworkFilter == net
                                            Surface(
                                                color = if (isSelected) net.badgeColor.copy(alpha = 0.25f) else Color.Transparent,
                                                shape = RoundedCornerShape(8.dp),
                                                modifier = Modifier.selectable(
                                                    selected = isSelected,
                                                    onClick = { onToggleNetworkFilter(net) },
                                                    role = Role.Tab,
                                                ),
                                            ) {
                                                Box(modifier = Modifier.padding(horizontal = 2.dp, vertical = 1.dp)) {
                                                    NetworkPill(network = net)
                                                }
                                            }
                                        }
                                        if (activeNetworkFilter != null) {
                                            Text(
                                                text = "Tutte",
                                                color = ConfluoPrimary,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier
                                                    .clickable { onToggleNetworkFilter(null) }
                                                    .padding(horizontal = 4.dp),
                                            )
                                        }
                                    }
                                } else {
                                    NetworkPill(network = room.network)
                                }
                            }
                        }
                    }
                },
                actions = {
                    if (room != null && room.isConversation) {
                        IconButton(onClick = { showContactSheet = true }) {
                            Icon(
                                imageVector = Icons.Default.Person,
                                contentDescription = "Contatto",
                                tint = ConfluoTextPrimary,
                            )
                        }
                    }
                    Box {
                        IconButton(onClick = { showHeaderMenu = true }) {
                            Icon(
                                imageVector = Icons.Default.MoreVert,
                                contentDescription = "Opzioni chat",
                                tint = ConfluoTextPrimary,
                            )
                        }
                        DropdownMenu(
                            expanded = showHeaderMenu,
                            onDismissRequest = { showHeaderMenu = false },
                        ) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        when {
                                            isGlobalIncognito -> "Incognito attivo (globale)"
                                            isIncognito -> "Disattiva Incognito"
                                            else -> "Attiva Incognito"
                                        },
                                    )
                                },
                                enabled = !isGlobalIncognito,
                                onClick = {
                                    showHeaderMenu = false
                                    onToggleIncognito()
                                },
                            )
                            if (isIncognito) {
                                DropdownMenuItem(
                                    text = { Text("Segna come letta") },
                                    onClick = {
                                        showHeaderMenu = false
                                        onMarkAsRead()
                                    },
                                )
                            }
                            if (room?.isMerged == true && room.mergedGroupId != null) {
                                DropdownMenuItem(
                                    text = { Text("Gestisci chat unita") },
                                    onClick = {
                                        showHeaderMenu = false
                                        showManageMergeDialog = true
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Dividi chat", color = ConfluoError) },
                                    onClick = {
                                        showHeaderMenu = false
                                        showUnmergeDialog = true
                                    },
                                )
                            }
                        }
                    }
                },
            )
        },
        bottomBar = {
            if (room?.isWhatsAppStatus == true) {
                // Il bridge non inoltra a WhatsApp risposte e reazioni alle storie: niente campo di testo.
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(ConfluoSurface)
                        .navigationBarsPadding(),
                ) {
                    HorizontalDivider(color = ConfluoDivider)
                    Text(
                        text = "Per rispondere a una storia usa WhatsApp: da qui le risposte non arrivano.",
                        color = ConfluoTextSecondary,
                        fontSize = 13.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                    )
                }
                return@Scaffold
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(ConfluoSurface)
                    .navigationBarsPadding()
                    .imePadding(),
            ) {
                HorizontalDivider(color = ConfluoDivider)
                if (room?.isMerged == true) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Invia su:",
                            color = ConfluoTextSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        room.mergedRooms.forEach { member ->
                            val isSelected = member.id == activeOutgoingRoomId
                            Surface(
                                color = if (isSelected) member.network.badgeColor.copy(alpha = 0.22f) else ConfluoSurfaceElevated,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .clip(RoundedCornerShape(14.dp))
                                    .selectable(
                                        selected = isSelected,
                                        onClick = { onSelectOutgoingRoom(member.id) },
                                        role = Role.RadioButton,
                                    ),
                            ) {
                                Text(
                                    text = member.network.displayName,
                                    color = if (isSelected) member.network.badgeColor else ConfluoTextSecondary,
                                    fontSize = 11.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }
                }
                if (room?.isBridgeBotRoom == true) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        listOf("help", "login qr", "login phone", "list-logins", "ping").forEach { cmd ->
                            SuggestionChip(
                                onClick = { onSendMessage(cmd) {} },
                                label = { Text(cmd, fontSize = 12.sp) },
                            )
                        }
                    }
                }
                if (scheduledMessages.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(ConfluoSurfaceElevated)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        scheduledMessages.forEach { sched ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Schedule,
                                    contentDescription = null,
                                    tint = ConfluoPrimary,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Programmato · ${formatMessageTime(sched.scheduledAtMs)}",
                                        color = ConfluoPrimary,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = sched.text,
                                        color = ConfluoTextPrimary,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                IconButton(
                                    onClick = { reschedulingItem = sched },
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Schedule,
                                        contentDescription = "Riprogramma",
                                        tint = ConfluoTextSecondary,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                                IconButton(
                                    onClick = { onCancelScheduledMessage(sched.id) },
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Annulla invio programmato",
                                        tint = ConfluoTextSecondary,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        }
                    }
                }
                val bannerTitle = when {
                    editingMessage != null -> "Modifica messaggio"
                    replyingTo != null -> "Risposta a ${replyingTo.senderName}"
                    else -> null
                }
                val bannerBody = editingMessage?.body ?: replyingTo?.body
                if (bannerTitle != null && bannerBody != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(ConfluoSurfaceElevated)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = bannerTitle,
                                color = ConfluoPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = bannerBody,
                                color = ConfluoTextSecondary,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(
                            onClick = {
                                onReplyTo(null)
                                if (editingMessage != null) {
                                    onEditMessage(null)
                                    draft = ""
                                }
                            },
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Annulla",
                                tint = ConfluoTextSecondary,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { imagePicker.launch("image/*") }) {
                        Icon(
                            imageVector = Icons.Default.Image,
                            contentDescription = "Allega immagine",
                            tint = ConfluoTextSecondary,
                        )
                    }
                    IconButton(onClick = { filePicker.launch("*/*") }) {
                        Icon(
                            imageVector = Icons.Default.AttachFile,
                            contentDescription = "Allega file",
                            tint = ConfluoTextSecondary,
                        )
                    }
                    OutlinedTextField(
                        value = draft,
                        onValueChange = {
                            val wasEmpty = draft.isEmpty()
                            draft = it
                            if (wasEmpty && it.isNotEmpty()) {
                                onTypingChanged(true)
                            } else if (!wasEmpty && it.isEmpty()) {
                                onTypingChanged(false)
                            }
                        },
                        placeholder = {
                            Text(if (isRecording) "Registrazione vocale..." else "Scrivi un messaggio...")
                        },
                        enabled = !isRecording,
                        maxLines = 4,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(22.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    if (draft.isNotBlank()) {
                        if (editingMessage == null) {
                            IconButton(
                                onClick = { showScheduleSendDialog = true },
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ScheduleSend,
                                    contentDescription = "Programma invio",
                                    tint = ConfluoTextSecondary,
                                )
                            }
                        }
                        IconButton(
                            onClick = { submitDraft() },
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Send,
                                contentDescription = "Invia",
                                tint = ConfluoPrimary,
                            )
                        }
                    } else {
                        IconButton(
                            onClick = {
                                if (isRecording) {
                                    stopRecordingAndSend()
                                } else {
                                    val granted = ContextCompat.checkSelfPermission(
                                        context,
                                        Manifest.permission.RECORD_AUDIO,
                                    ) == PackageManager.PERMISSION_GRANTED
                                    if (granted) startRecording()
                                    else audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                }
                            },
                        ) {
                            Icon(
                                imageVector = if (isRecording) Icons.Default.Stop else Icons.Default.Mic,
                                contentDescription = if (isRecording) "Ferma e invia" else "Nota vocale",
                                tint = if (isRecording) ConfluoError else ConfluoTextSecondary,
                            )
                        }
                    }
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            if (isIncognito) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(ConfluoPrimary.copy(alpha = 0.12f))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Default.VisibilityOff,
                        contentDescription = null,
                        tint = ConfluoPrimary,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Incognito attivo: nessuna conferma di lettura né stato di scrittura",
                        color = ConfluoTextSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (room != null && (room.unreadCount > 0 || room.isMarkedUnread)) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Segna letta",
                            color = ConfluoPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clickable { onMarkAsRead() }
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                        )
                    }
                }
                HorizontalDivider(color = ConfluoDivider)
            }
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
            item(key = "load_more") {
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    TextButton(onClick = onPaginateBackwards) {
                        Text("Carica messaggi precedenti", color = ConfluoTextSecondary, fontSize = 12.sp)
                    }
                }
            }

            val distinctOtherSenders = messages.asSequence()
                .filter { !it.isOwn }
                .map { it.senderId }
                .distinct()
                .take(2)
                .count()
            val isSingleChat = room != null && isSingleCorrespondentChat(
                isDirect = room.isDirect,
                isBridgeBotRoom = room.isBridgeBotRoom,
                network = room.network,
                joinedMembersCount = room.joinedMembersCount,
                distinctOtherSenders = distinctOtherSenders,
            )

            itemsIndexed(messages, key = { _, it -> "${it.roomId}:${it.id}" }) { index, msg ->
                val isBookmarked = msg.eventId != null && msg.eventId in bookmarkedEventIds
                val isNewSenderGroup = index > 0 &&
                    messages[index - 1].senderId != msg.senderId &&
                    messages[index - 1].kind != MessageKind.NOTICE &&
                    msg.kind != MessageKind.NOTICE
                MessageBubble(
                    message = msg,
                    isDirectRoom = isSingleChat,
                    showNetworkBadge = room?.isMerged == true,
                    isBookmarked = isBookmarked,
                    extraTopSpacing = isNewSenderGroup,
                    onReply = { onReplyTo(msg) },
                    onCopy = { clipboard.setText(AnnotatedString(msg.body)) },
                    onEdit = { onEditMessage(msg) },
                    onDelete = { onRedactMessage(msg.eventId) },
                    onToggleBookmark = { onToggleBookmark(msg) },
                    onRemindMe = { reminderTargetMsg = msg },
                    onReact = { emoji -> onToggleReaction(msg.eventId, emoji) },
                    onLoadMedia = onLoadMedia,
                    onLoadAvatar = onLoadAvatar,
                    transcription = msg.eventId?.let { transcriptions[it] },
                    isTranscribing = msg.eventId != null && msg.eventId in transcribingEventIds,
                    transcriptionError = msg.eventId?.let { transcriptionErrors[it] },
                    autoTranscribeAudio = autoTranscribeAudio,
                    onTranscribeAudio = {
                        val eid = msg.eventId
                        val src = msg.mediaSource
                        if (eid != null && src != null) {
                            onTranscribeAudio(eid, src, msg.filename, msg.mimeType)
                        }
                    },
                )
            }
            }
        }
    }

    if (showContactSheet && room != null) {
        ContactSheet(
            room = room,
            currentRoom = room,
            allRooms = allRooms,
            contacts = contacts,
            callbacks = contactCallbacks,
            onOpenLinkedRoom = onOpenLinkedRoom,
            onLoadAvatar = onLoadAvatar,
            onDismiss = { showContactSheet = false },
        )
    }

    if (showManageMergeDialog && editingGroup != null) {
        MergeChatsDialog(
            allRooms = allRooms,
            suggestions = emptyList(),
            editingGroup = editingGroup,
            mergedGroups = mergedGroups,
            onDismiss = { showManageMergeDialog = false },
            onDismissSuggestion = {},
            onConfirm = { roomIds, customName, defaultRoomId ->
                onUpdateMergedGroup(editingGroup.id, customName, defaultRoomId, roomIds)
                showManageMergeDialog = false
            },
        )
    }

    if (showUnmergeDialog && room?.mergedGroupId != null) {
        val targetGroupId = room.mergedGroupId
        UnmergeConfirmDialog(
            onDismiss = { showUnmergeDialog = false },
            onConfirm = {
                showUnmergeDialog = false
                onUnmergeGroup(targetGroupId)
            },
        )
    }

    if (showScheduleSendDialog && draft.isNotBlank()) {
        ScheduleTimeDialog(
            title = "Programma invio",
            subtitle = draft,
            onSelectTimestamp = { ts ->
                onScheduleMessage(draft, ts)
                draft = ""
                showScheduleSendDialog = false
            },
            onDismiss = { showScheduleSendDialog = false },
        )
    }

    reschedulingItem?.let { item ->
        ScheduleTimeDialog(
            title = "Riprogramma invio",
            subtitle = item.text,
            onSelectTimestamp = { ts ->
                onUpdateScheduledMessage(item.id, item.text, ts)
                reschedulingItem = null
            },
            onDismiss = { reschedulingItem = null },
        )
    }

    reminderTargetMsg?.let { msg ->
        ScheduleTimeDialog(
            title = "Imposta promemoria",
            subtitle = msg.body.ifBlank { msg.filename ?: "Messaggio" },
            onSelectTimestamp = { ts ->
                onScheduleReminder(msg, ts)
                reminderTargetMsg = null
            },
            onDismiss = { reminderTargetMsg = null },
        )
    }
}

private val MESSAGE_TEXT_SIZE = 13.5.sp
private val MESSAGE_TEXT_LINE_HEIGHT = 18.sp
private val MESSAGE_META_TEXT_SIZE = 10.sp
private val MESSAGE_META_LINE_HEIGHT = 13.sp
private val MESSAGE_SENDER_TEXT_SIZE = 12.sp
private val MESSAGE_SENDER_LINE_HEIGHT = 15.sp

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageBubble(
    message: ChatMessage,
    isDirectRoom: Boolean,
    showNetworkBadge: Boolean = false,
    isBookmarked: Boolean = false,
    extraTopSpacing: Boolean = false,
    onReply: () -> Unit,
    onCopy: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onToggleBookmark: () -> Unit = {},
    onRemindMe: () -> Unit = {},
    onReact: (String) -> Unit,
    onLoadMedia: suspend (MediaSource) -> ByteArray?,
    onLoadAvatar: suspend (String) -> ByteArray?,
    transcription: String? = null,
    isTranscribing: Boolean = false,
    transcriptionError: String? = null,
    autoTranscribeAudio: Boolean = false,
    onTranscribeAudio: () -> Unit = {},
) {
    if (message.kind == MessageKind.NOTICE) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            contentAlignment = Alignment.Center,
        ) {
            LinkifiedMessageText(
                text = message.body,
                color = ConfluoTextSecondary,
                linkColor = ConfluoIncomingLinkColor,
                fontSize = 11.sp,
                lineHeight = 14.sp,
            )
        }
        return
    }

    var menuExpanded by remember { mutableStateOf(false) }
    val alignment = if (message.isOwn) Alignment.CenterEnd else Alignment.CenterStart
    val bubbleColor = if (message.isOwn) ConfluoPrimary else ConfluoSurfaceElevated

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = if (extraTopSpacing) 4.dp else 0.dp),
        contentAlignment = alignment,
    ) {
        Row(verticalAlignment = Alignment.Bottom) {
            if (!message.isOwn && !isDirectRoom) {
                UserAvatar(
                    name = message.senderName,
                    avatarUrl = message.senderAvatarUrl,
                    accentColor = ConfluoPrimary,
                    size = 34.dp,
                    onLoadAvatar = onLoadAvatar,
                )
                Spacer(modifier = Modifier.width(6.dp))
            }
            Column(
                horizontalAlignment = if (message.isOwn) Alignment.End else Alignment.Start,
                modifier = Modifier.widthIn(max = 300.dp),
            ) {
            Surface(
                color = bubbleColor,
                shape = RoundedCornerShape(
                    topStart = 14.dp,
                    topEnd = 14.dp,
                    bottomStart = if (message.isOwn) 14.dp else 4.dp,
                    bottomEnd = if (message.isOwn) 4.dp else 14.dp,
                ),
                modifier = Modifier.combinedClickable(
                    onClick = {},
                    onLongClick = { menuExpanded = true },
                ),
            ) {
                val bubbleContentColor = if (message.isOwn) ConfluoOnPrimary else ConfluoTextPrimary
                val bubbleSecondaryColor = if (message.isOwn) ConfluoOnPrimary.copy(alpha = 0.78f) else ConfluoTextSecondary
                Column(modifier = Modifier.padding(start = 10.dp, end = 10.dp, top = 6.dp, bottom = 5.dp)) {
                    if (!message.isOwn && !isDirectRoom) {
                        Text(
                            text = message.senderName,
                            color = ConfluoPrimary,
                            fontSize = MESSAGE_SENDER_TEXT_SIZE,
                            lineHeight = MESSAGE_SENDER_LINE_HEIGHT,
                            letterSpacing = 0.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(modifier = Modifier.height(1.dp))
                    }

                    if (message.replyToBody != null) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(
                                    if (message.isOwn) Color.Black.copy(alpha = 0.2f) else ConfluoDivider.copy(alpha = 0.6f),
                                )
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            if (message.replyToSender != null) {
                                Text(
                                    text = message.replyToSender,
                                    color = bubbleContentColor,
                                    fontSize = 11.sp,
                                    lineHeight = 14.sp,
                                    letterSpacing = 0.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Text(
                                text = message.replyToBody,
                                color = bubbleSecondaryColor,
                                fontSize = 12.sp,
                                lineHeight = 15.sp,
                                letterSpacing = 0.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                    }

                    val linkColor = if (message.isOwn) ConfluoOnPrimary else ConfluoIncomingLinkThemeColor
                    val inlineMetaModifier = if (message.replyToBody != null) Modifier.fillMaxWidth() else Modifier
                    when (message.kind) {
                        MessageKind.IMAGE -> {
                            val source = message.mediaSource
                            if (source != null) {
                                MatrixImageAttachment(source = source, onLoadMedia = onLoadMedia)
                            }
                            if (message.body.isNotBlank() && message.body != message.filename) {
                                Spacer(modifier = Modifier.height(4.dp))
                                MessageTextWithMeta(
                                    modifier = Modifier.fillMaxWidth(),
                                    text = {
                                        LinkifiedMessageText(
                                            text = message.body,
                                            color = bubbleContentColor,
                                            linkColor = linkColor,
                                            fontSize = MESSAGE_TEXT_SIZE,
                                            lineHeight = MESSAGE_TEXT_LINE_HEIGHT,
                                        )
                                    },
                                    meta = {
                                        MessageMetaRow(
                                            message = message,
                                            showNetworkBadge = showNetworkBadge,
                                            isBookmarked = isBookmarked,
                                        )
                                    },
                                )
                            } else {
                                Spacer(modifier = Modifier.height(2.dp))
                                MessageMetaRow(
                                    message = message,
                                    showNetworkBadge = showNetworkBadge,
                                    isBookmarked = isBookmarked,
                                    modifier = Modifier.align(Alignment.End),
                                )
                            }
                        }
                        MessageKind.AUDIO -> {
                            MatrixAudioAttachment(
                                eventId = message.eventId,
                                label = message.filename ?: "Messaggio vocale",
                                source = message.mediaSource,
                                contentColor = bubbleContentColor,
                                secondaryColor = bubbleSecondaryColor,
                                isOwn = message.isOwn,
                                onLoadMedia = onLoadMedia,
                                transcription = transcription,
                                isTranscribing = isTranscribing,
                                transcriptionError = transcriptionError,
                                autoTranscribeAudio = autoTranscribeAudio,
                                onTranscribe = onTranscribeAudio,
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            MessageMetaRow(
                                message = message,
                                showNetworkBadge = showNetworkBadge,
                                isBookmarked = isBookmarked,
                                modifier = Modifier.align(Alignment.End),
                            )
                        }
                        MessageKind.FILE, MessageKind.VIDEO -> {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.AttachFile, contentDescription = null, tint = bubbleContentColor, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = message.filename ?: message.body,
                                    color = bubbleContentColor,
                                    fontSize = MESSAGE_TEXT_SIZE,
                                    lineHeight = MESSAGE_TEXT_LINE_HEIGHT,
                                    letterSpacing = 0.sp,
                                )
                            }
                            Spacer(modifier = Modifier.height(2.dp))
                            MessageMetaRow(
                                message = message,
                                showNetworkBadge = showNetworkBadge,
                                isBookmarked = isBookmarked,
                                modifier = Modifier.align(Alignment.End),
                            )
                        }
                        MessageKind.REDACTED -> {
                            MessageTextWithMeta(
                                modifier = inlineMetaModifier,
                                text = {
                                    Text(
                                        text = message.body,
                                        color = bubbleSecondaryColor,
                                        fontSize = MESSAGE_TEXT_SIZE,
                                        lineHeight = MESSAGE_TEXT_LINE_HEIGHT,
                                        letterSpacing = 0.sp,
                                    )
                                },
                                meta = {
                                    MessageMetaRow(
                                        message = message,
                                        showNetworkBadge = showNetworkBadge,
                                        isBookmarked = isBookmarked,
                                    )
                                },
                            )
                        }
                        else -> {
                            MessageTextWithMeta(
                                modifier = inlineMetaModifier,
                                text = {
                                    LinkifiedMessageText(
                                        text = message.body,
                                        color = bubbleContentColor,
                                        linkColor = linkColor,
                                        fontSize = MESSAGE_TEXT_SIZE,
                                        lineHeight = MESSAGE_TEXT_LINE_HEIGHT,
                                    )
                                },
                                meta = {
                                    MessageMetaRow(
                                        message = message,
                                        showNetworkBadge = showNetworkBadge,
                                        isBookmarked = isBookmarked,
                                    )
                                },
                            )
                        }
                    }
                }
            }

            if (message.reactions.isNotEmpty()) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(top = 3.dp),
                ) {
                    for (r in message.reactions) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(
                                    if (r.reactedByMe) ConfluoPrimary.copy(alpha = 0.35f) else ConfluoSurfaceElevated,
                                )
                                .clickable { onReact(r.emoji) }
                                .padding(horizontal = 7.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = "${r.emoji} ${r.count}",
                                color = ConfluoTextPrimary,
                                fontSize = 11.sp,
                                lineHeight = 14.sp,
                                letterSpacing = 0.sp,
                            )
                        }
                    }
                }
            }

            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
            ) {
                Row(modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
                    listOf("👍", "❤️", "😂", "😮", "😢", "🙏").forEach { emoji ->
                        Text(
                            text = emoji,
                            fontSize = 20.sp,
                            modifier = Modifier
                                .clickable {
                                    menuExpanded = false
                                    onReact(emoji)
                                }
                                .padding(horizontal = 6.dp, vertical = 4.dp),
                        )
                    }
                }
                DropdownMenuItem(
                    text = { Text("Rispondi") },
                    onClick = {
                        menuExpanded = false
                        onReply()
                    },
                )
                if (message.body.isNotBlank()) {
                    DropdownMenuItem(
                        text = { Text("Copia testo") },
                        onClick = {
                            menuExpanded = false
                            onCopy()
                        },
                    )
                }
                if (message.eventId != null && message.kind != MessageKind.REDACTED) {
                    DropdownMenuItem(
                        text = { Text(if (isBookmarked) "Rimuovi segnalibro" else "Salva segnalibro") },
                        onClick = {
                            menuExpanded = false
                            onToggleBookmark()
                        },
                    )
                }
                if (message.kind != MessageKind.REDACTED) {
                    DropdownMenuItem(
                        text = { Text("Promemoria") },
                        onClick = {
                            menuExpanded = false
                            onRemindMe()
                        },
                    )
                }
                if (message.isOwn && message.kind == MessageKind.TEXT && message.eventId != null) {
                    DropdownMenuItem(
                        text = { Text("Modifica") },
                        onClick = {
                            menuExpanded = false
                            onEdit()
                        },
                    )
                }
                if (message.isOwn && message.kind != MessageKind.REDACTED && message.eventId != null) {
                    DropdownMenuItem(
                        text = { Text("Elimina", color = ConfluoError) },
                        onClick = {
                            menuExpanded = false
                            onDelete()
                        },
                    )
                }
            }
        }
        }
    }
}

/**
 * Places message text and metadata (timestamp/status) inline when they fit on one row
 * (WhatsApp/Telegram style), or stacks the metadata tightly at bottom-right otherwise.
 */
@Composable
private fun MessageTextWithMeta(
    modifier: Modifier = Modifier,
    inlineGap: Dp = 8.dp,
    stackedGap: Dp = 2.dp,
    text: @Composable () -> Unit,
    meta: @Composable () -> Unit,
) {
    Layout(
        content = {
            text()
            meta()
        },
        modifier = modifier,
    ) { measurables, constraints ->
        val looseConstraints = constraints.copy(minWidth = 0, minHeight = 0)
        val textPlaceable = measurables[0].measure(looseConstraints)
        val metaPlaceable = measurables[1].measure(looseConstraints)
        val inlineGapPx = inlineGap.roundToPx()
        val stackedGapPx = stackedGap.roundToPx()

        val fitsInline = textPlaceable.width + inlineGapPx + metaPlaceable.width <= constraints.maxWidth
        if (fitsInline) {
            val width = maxOf(constraints.minWidth, textPlaceable.width + inlineGapPx + metaPlaceable.width)
            val height = maxOf(constraints.minHeight, maxOf(textPlaceable.height, metaPlaceable.height))
            layout(width, height) {
                textPlaceable.placeRelative(0, 0)
                metaPlaceable.placeRelative(
                    x = width - metaPlaceable.width,
                    y = height - metaPlaceable.height,
                )
            }
        } else {
            val width = maxOf(constraints.minWidth, maxOf(textPlaceable.width, metaPlaceable.width))
            val height = maxOf(constraints.minHeight, textPlaceable.height + stackedGapPx + metaPlaceable.height)
            layout(width, height) {
                textPlaceable.placeRelative(0, 0)
                metaPlaceable.placeRelative(
                    x = width - metaPlaceable.width,
                    y = textPlaceable.height + stackedGapPx,
                )
            }
        }
    }
}

@Composable
private fun MessageMetaRow(
    message: ChatMessage,
    showNetworkBadge: Boolean,
    isBookmarked: Boolean,
    modifier: Modifier = Modifier,
) {
    val metaColor = if (message.isOwn) ConfluoOnPrimary.copy(alpha = 0.72f) else ConfluoTextSecondary
    val metaStrongColor = if (message.isOwn) ConfluoOnPrimary.copy(alpha = 0.88f) else ConfluoTextPrimary.copy(alpha = 0.8f)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.End,
        modifier = modifier,
    ) {
        if (showNetworkBadge && message.network != null) {
            Text(
                text = "${message.network.shortLabel} • ",
                color = if (message.isOwn) metaStrongColor else message.network.badgeColor,
                fontSize = MESSAGE_META_TEXT_SIZE,
                lineHeight = MESSAGE_META_LINE_HEIGHT,
                letterSpacing = 0.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        if (isBookmarked) {
            Icon(
                imageVector = Icons.Default.Bookmark,
                contentDescription = "Segnalibro",
                tint = metaStrongColor,
                modifier = Modifier
                    .size(11.dp)
                    .padding(end = 2.dp),
            )
        }
        if (message.isEdited) {
            Text(
                text = "modificato • ",
                color = metaColor,
                fontSize = MESSAGE_META_TEXT_SIZE,
                lineHeight = MESSAGE_META_LINE_HEIGHT,
                letterSpacing = 0.sp,
            )
        }
        Text(
            text = formatMessageTime(message.timestampMs),
            color = metaColor,
            fontSize = MESSAGE_META_TEXT_SIZE,
            lineHeight = MESSAGE_META_LINE_HEIGHT,
            letterSpacing = 0.sp,
        )
        if (message.sendStatus == SendStatus.SENDING) {
            Text(
                text = " • …",
                color = metaColor,
                fontSize = MESSAGE_META_TEXT_SIZE,
                lineHeight = MESSAGE_META_LINE_HEIGHT,
                letterSpacing = 0.sp,
            )
        } else if (message.sendStatus == SendStatus.FAILED) {
            Text(
                text = " • !",
                color = ConfluoError,
                fontSize = MESSAGE_META_TEXT_SIZE,
                lineHeight = MESSAGE_META_LINE_HEIGHT,
                letterSpacing = 0.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

/** Owns the MediaPlayer and the temp file of one audio bubble; [release] frees both. */
private class AudioPlayback {
    var player: MediaPlayer? = null
    var tempFile: File? = null

    fun release() {
        player?.let { mp ->
            runCatching { mp.stop() }
            runCatching { mp.release() }
        }
        player = null
        tempFile?.delete()
        tempFile = null
    }
}

@Composable
private fun MatrixAudioAttachment(
    eventId: String?,
    label: String,
    source: MediaSource?,
    contentColor: Color,
    secondaryColor: Color,
    isOwn: Boolean,
    onLoadMedia: suspend (MediaSource) -> ByteArray?,
    transcription: String?,
    isTranscribing: Boolean,
    transcriptionError: String?,
    autoTranscribeAudio: Boolean,
    onTranscribe: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var isPlaying by remember { mutableStateOf(false) }
    var isPreparing by remember { mutableStateOf(false) }
    var hasError by remember { mutableStateOf(false) }
    val playback = remember { AudioPlayback() }

    LaunchedEffect(eventId, autoTranscribeAudio) {
        if (autoTranscribeAudio && eventId != null && source != null && transcription == null && !isTranscribing && transcriptionError == null) {
            onTranscribe()
        }
    }

    DisposableEffect(Unit) {
        onDispose { playback.release() }
    }

    fun stopPlayback() {
        playback.release()
        isPlaying = false
        isPreparing = false
    }

    fun startPlayback(mediaSource: MediaSource) {
        if (isPreparing) return
        isPreparing = true
        hasError = false
        scope.launch {
            try {
                val bytes = onLoadMedia(mediaSource) ?: error("Media not available")
                val temp = withContext(Dispatchers.IO) {
                    File.createTempFile("play_", ".m4a", context.cacheDir).apply { writeBytes(bytes) }
                }
                playback.release()
                playback.tempFile = temp
                val mp = MediaPlayer()
                playback.player = mp
                mp.setOnPreparedListener {
                    runCatching { it.start() }
                        .onSuccess { isPlaying = true }
                        .onFailure {
                            stopPlayback()
                            hasError = true
                        }
                    isPreparing = false
                }
                mp.setOnCompletionListener { stopPlayback() }
                mp.setOnErrorListener { _, _, _ ->
                    stopPlayback()
                    hasError = true
                    true
                }
                mp.setDataSource(temp.absolutePath)
                mp.prepareAsync()
            } catch (e: CancellationException) {
                playback.release()
                throw e
            } catch (e: Exception) {
                stopPlayback()
                hasError = true
            }
        }
    }

    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(
                onClick = {
                    if (isPlaying || isPreparing) {
                        stopPlayback()
                    } else if (source != null) {
                        startPlayback(source)
                    }
                },
            ) {
                Icon(
                    imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = if (isPlaying) "Pausa" else "Riproduci",
                    tint = contentColor,
                )
            }
            Spacer(modifier = Modifier.width(4.dp))
            Icon(Icons.Default.Mic, contentDescription = null, tint = contentColor.copy(alpha = 0.8f), modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = if (hasError) "Impossibile riprodurre l'audio" else label,
                color = contentColor,
                fontSize = MESSAGE_TEXT_SIZE,
                lineHeight = MESSAGE_TEXT_LINE_HEIGHT,
                letterSpacing = 0.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (eventId != null && source != null && transcription == null) {
                Spacer(modifier = Modifier.width(6.dp))
                if (isTranscribing) {
                    CircularProgressIndicator(
                        color = contentColor,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(16.dp),
                    )
                } else {
                    Text(
                        text = if (transcriptionError != null) "Riprova" else "Trascrivi",
                        color = contentColor.copy(alpha = 0.9f),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(
                                if (isOwn) Color.Black.copy(alpha = 0.18f) else ConfluoDivider.copy(alpha = 0.55f),
                            )
                            .clickable { onTranscribe() }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
        }
        if (transcription != null) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = transcription,
                color = contentColor,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(
                        if (isOwn) Color.Black.copy(alpha = 0.16f) else ConfluoDivider.copy(alpha = 0.45f),
                    )
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            )
        } else if (transcriptionError != null) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = transcriptionError,
                color = secondaryColor,
                fontSize = 11.sp,
                lineHeight = 14.sp,
            )
        }
    }
}

/** Max decoded size of inline images: enough for a chat bubble, far below camera resolution. */
private const val INLINE_IMAGE_MAX_PX = 1080

@Composable
private fun MatrixImageAttachment(
    source: MediaSource,
    onLoadMedia: suspend (MediaSource) -> ByteArray?,
) {
    val context = LocalContext.current
    val bytes by produceState<ByteArray?>(initialValue = null, key1 = source) {
        value = onLoadMedia(source)
    }
    // Coil decodes off the main thread and downsamples to the requested size.
    val request = remember(bytes) {
        bytes?.let {
            ImageRequest.Builder(context)
                .data(it)
                .size(INLINE_IMAGE_MAX_PX)
                .build()
        }
    }
    if (request != null) {
        AsyncImage(
            model = request,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 220.dp)
                .clip(RoundedCornerShape(10.dp)),
        )
    } else {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(120.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Color.Black.copy(alpha = 0.25f)),
            contentAlignment = Alignment.Center,
        ) {
            Text("Caricamento immagine...", color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp)
        }
    }
}

private fun formatMessageTime(tsMs: Long): String {
    if (tsMs <= 0L) return ""
    return SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(tsMs))
}
