package it.farnararo.confluo.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.CallMerge
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import it.farnararo.confluo.model.BookmarkedMessage
import it.farnararo.confluo.model.BridgeNetwork
import it.farnararo.confluo.model.ChatRoomSummary
import it.farnararo.confluo.model.ContactBook
import it.farnararo.confluo.model.InboxTab
import it.farnararo.confluo.model.InitialSyncState
import it.farnararo.confluo.model.MergeSuggestion
import it.farnararo.confluo.model.MergedChatGroup
import it.farnararo.confluo.model.RoomDraft
import it.farnararo.confluo.model.SyncStatus
import it.farnararo.confluo.model.UnifiedContact
import it.farnararo.confluo.model.UserSearchHit
import it.farnararo.confluo.model.contactRoomIds
import it.farnararo.confluo.ui.components.AvatarWithNetworkBadge
import it.farnararo.confluo.ui.components.MergeChatsDialog
import it.farnararo.confluo.ui.components.NetworkPill
import it.farnararo.confluo.ui.components.ScheduleTimeDialog
import it.farnararo.confluo.ui.components.UnmergeConfirmDialog
import it.farnararo.confluo.ui.components.UserAvatar
import it.farnararo.confluo.ui.contacts.ContactCallbacks
import it.farnararo.confluo.ui.contacts.ContactEntryPoint
import it.farnararo.confluo.ui.theme.ConfluoBackground
import it.farnararo.confluo.ui.theme.ConfluoDivider
import it.farnararo.confluo.ui.theme.ConfluoError
import it.farnararo.confluo.ui.theme.ConfluoPrimary
import it.farnararo.confluo.ui.theme.ConfluoSuccess
import it.farnararo.confluo.ui.theme.ConfluoSurface
import it.farnararo.confluo.ui.theme.ConfluoSurfaceElevated
import it.farnararo.confluo.ui.theme.ConfluoTextPrimary
import it.farnararo.confluo.ui.theme.ConfluoTextSecondary
import it.farnararo.confluo.ui.theme.ConfluoWarning
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InboxScreen(
    rooms: List<ChatRoomSummary>,
    allRooms: List<ChatRoomSummary>,
    mergeSuggestions: List<MergeSuggestion> = emptyList(),
    mergedGroups: List<MergedChatGroup> = emptyList(),
    roomDrafts: Map<String, RoomDraft> = emptyMap(),
    bookmarks: List<BookmarkedMessage> = emptyList(),
    onRemoveBookmark: (roomId: String, eventId: String) -> Unit = { _, _ -> },
    onScheduleRoomReminder: (room: ChatRoomSummary, remindAtMs: Long) -> Unit = { _, _ -> },
    contacts: List<UnifiedContact> = emptyList(),
    contactCallbacks: ContactCallbacks = ContactCallbacks(),
    selectedTab: InboxTab,
    selectedNetwork: BridgeNetwork?,
    searchQuery: String,
    syncStatus: SyncStatus,
    initialSyncState: InitialSyncState,
    userSearchResults: List<UserSearchHit>,
    hasContactsPermission: Boolean = true,
    onRequestContactsPermission: () -> Unit = {},
    onSelectTab: (InboxTab) -> Unit,
    onSelectNetwork: (BridgeNetwork?) -> Unit,
    onSearchChange: (String) -> Unit,
    onOpenRoom: (String) -> Unit,
    onTogglePin: (roomId: String, currentlyPinned: Boolean) -> Unit,
    onToggleArchive: (roomId: String, currentlyArchived: Boolean) -> Unit,
    onToggleUnread: (roomId: String, currentlyUnread: Boolean) -> Unit,
    incognitoSettings: it.farnararo.confluo.data.IncognitoSettings = it.farnararo.confluo.data.IncognitoSettings(),
    onToggleIncognito: (roomId: String) -> Unit = {},
    onSearchUsers: (String) -> Unit,
    onClearUserSearch: () -> Unit,
    onStartDirectChat: (userId: String, title: String?) -> Unit,
    onCreateGroupChat: (name: String, inviteIds: List<String>) -> Unit,
    onOpenBridges: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenMergeScreen: (initialRoomId: String?) -> Unit = {},
    onMergeRooms: (roomIds: List<String>, customName: String, defaultRoomId: String?) -> Unit = { _, _, _ -> },
    onUpdateMergedGroup: (groupId: String, customName: String, defaultRoomId: String?, roomIds: List<String>) -> Unit = { _, _, _, _ -> },
    onUnmergeGroup: (groupId: String) -> Unit = {},
    onDismissMergeSuggestion: (String) -> Unit = {},
    onLoadAvatar: suspend (String) -> ByteArray? = { null },
) {
    var searchExpanded by remember { mutableStateOf(false) }
    var showNewChatDialog by remember { mutableStateOf(false) }
    var showMergeDialog by remember { mutableStateOf(false) }
    var showBookmarksDialog by remember { mutableStateOf(false) }
    var reminderRoom by remember { mutableStateOf<ChatRoomSummary?>(null) }
    var contactRoom by remember { mutableStateOf<ChatRoomSummary?>(null) }
    val contactBook = remember(contacts) { ContactBook(contacts) }
    var mergeInitialRoomIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var editingGroup by remember { mutableStateOf<MergedChatGroup?>(null) }
    var unmergeTargetGroupId by remember { mutableStateOf<String?>(null) }
    var dismissedWaitingKey by remember { mutableStateOf<String?>(null) }
    var contactsBannerDismissed by remember { mutableStateOf(false) }
    val waitingKey = remember(initialSyncState.waitingNetworks, initialSyncState.recentSyncNetworks.keys) {
        (initialSyncState.waitingNetworks + initialSyncState.recentSyncNetworks.keys)
            .distinct()
            .joinToString(",") { it.name }
    }

    Scaffold(
        containerColor = ConfluoBackground,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = ConfluoSurface),
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "Inbox",
                            fontWeight = FontWeight.Bold,
                            fontSize = 22.sp,
                            color = ConfluoTextPrimary,
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        SyncStatusPill(syncStatus, initialSyncState)
                    }
                },
                actions = {
                    IconButton(onClick = {
                        searchExpanded = !searchExpanded
                        if (!searchExpanded) onSearchChange("")
                    }) {
                        Icon(
                            imageVector = if (searchExpanded) Icons.Default.Close else Icons.Default.Search,
                            contentDescription = "Cerca",
                            tint = ConfluoTextPrimary,
                        )
                    }
                    IconButton(onClick = { showBookmarksDialog = true }) {
                        Box {
                            Icon(
                                imageVector = Icons.Default.Bookmarks,
                                contentDescription = "Segnalibri",
                                tint = ConfluoTextPrimary,
                            )
                            if (bookmarks.isNotEmpty()) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(ConfluoPrimary),
                                )
                            }
                        }
                    }
                    IconButton(onClick = { onOpenMergeScreen(null) }) {
                        Box {
                            Icon(
                                imageVector = Icons.Default.CallMerge,
                                contentDescription = "Unisci chat",
                                tint = ConfluoTextPrimary,
                            )
                            if (mergeSuggestions.isNotEmpty()) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(ConfluoPrimary),
                                )
                            }
                        }
                    }
                    IconButton(onClick = onOpenBridges) {
                        Icon(
                            imageVector = Icons.Default.Hub,
                            contentDescription = "Collega account",
                            tint = ConfluoTextPrimary,
                        )
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(
                            imageVector = Icons.Default.Settings,
                            contentDescription = "Impostazioni",
                            tint = ConfluoTextPrimary,
                        )
                    }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { showNewChatDialog = true },
                containerColor = ConfluoPrimary,
                contentColor = Color.White,
            ) {
                Icon(Icons.Default.Edit, contentDescription = "Nuova chat")
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            if (searchExpanded) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = onSearchChange,
                    placeholder = { Text("Cerca chat o messaggi...") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }

            TabRow(
                selectedTabIndex = selectedTab.ordinal,
                containerColor = ConfluoSurface,
                contentColor = ConfluoPrimary,
                indicator = { tabPositions ->
                    TabRowDefaults.SecondaryIndicator(
                        Modifier.tabIndicatorOffset(tabPositions[selectedTab.ordinal]),
                        color = ConfluoPrimary,
                    )
                },
            ) {
                InboxTab.entries.forEach { tab ->
                    Tab(
                        selected = selectedTab == tab,
                        onClick = { onSelectTab(tab) },
                        text = {
                            Text(
                                text = tab.label,
                                fontWeight = if (selectedTab == tab) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (selectedTab == tab) ConfluoTextPrimary else ConfluoTextSecondary,
                            )
                        },
                    )
                }
            }

            NetworkFilterRow(
                allRooms = allRooms,
                selectedNetwork = selectedNetwork,
                onSelectNetwork = onSelectNetwork,
            )

            HorizontalDivider(color = ConfluoDivider)

            val showBanner = initialSyncState.isMatrixSyncing ||
                initialSyncState.isAutoJoining ||
                ((initialSyncState.waitingNetworks.isNotEmpty() || initialSyncState.recentSyncNetworks.isNotEmpty()) &&
                    dismissedWaitingKey != waitingKey)
            if (showBanner) {
                InitialSyncBanner(
                    state = initialSyncState,
                    canDismiss = !initialSyncState.isMatrixSyncing && !initialSyncState.isAutoJoining,
                    onDismiss = { dismissedWaitingKey = waitingKey },
                )
            }

            if (!hasContactsPermission && !contactsBannerDismissed) {
                ContactsPermissionBanner(
                    onGrant = onRequestContactsPermission,
                    onDismiss = { contactsBannerDismissed = true },
                )
            }

            if (rooms.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 32.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (initialSyncState.isActive || syncStatus == SyncStatus.CONNECTING) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(
                                color = ConfluoPrimary,
                                modifier = Modifier.size(32.dp),
                                strokeWidth = 3.dp,
                            )
                            Spacer(modifier = Modifier.height(14.dp))
                            Text(
                                text = if (initialSyncState.isAutoJoining) {
                                    "Accettazione chat (${initialSyncState.autoJoinCompleted}/${initialSyncState.autoJoinTotal})..."
                                } else {
                                    "Sincronizzazione iniziale in corso..."
                                },
                                color = ConfluoTextPrimary,
                                fontWeight = FontWeight.SemiBold,
                                textAlign = TextAlign.Center,
                            )
                            val nets = initialSyncState.activeNetworks.joinToString(", ") { it.displayName }
                            if (nets.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "Recupero delle chat da $nets",
                                    color = ConfluoTextSecondary,
                                    fontSize = 13.sp,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    } else {
                        InboxEmptyState(
                            hasAnyChats = allRooms.any { it.isConversation },
                            selectedTab = selectedTab,
                            selectedNetwork = selectedNetwork,
                            searchQuery = searchQuery,
                            onClearSearch = { onSearchChange("") },
                            onClearNetwork = { onSelectNetwork(null) },
                            onOpenBridges = onOpenBridges,
                        )
                    }
                }
            } else {
                val statusRoom = allRooms.firstOrNull { it.isWhatsAppStatus }
                val showStatusEntry = statusRoom != null &&
                    selectedTab == InboxTab.INBOX &&
                    searchQuery.isBlank() &&
                    (selectedNetwork == null || selectedNetwork == BridgeNetwork.WHATSAPP)
                val listState = rememberLazyListState()
                // La voce delle storie compare dopo che la lista è già disegnata: LazyColumn resterebbe
                // ancorata alla prima chat e la nasconderebbe sopra il bordo. Se eravamo in cima, ci restiamo.
                LaunchedEffect(showStatusEntry) {
                    if (showStatusEntry && listState.firstVisibleItemIndex <= 1) {
                        listState.scrollToItem(0)
                    }
                }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 84.dp, top = 4.dp),
                ) {
                    if (showStatusEntry && statusRoom != null) {
                        item(key = "whatsapp_status_entry") {
                            WhatsAppStatusEntry(
                                room = statusRoom,
                                onClick = { onOpenRoom(statusRoom.id) },
                            )
                        }
                    }
                    items(rooms, key = { it.id }) { room ->
                        val roomIncognito = it.farnararo.confluo.data.IncognitoPolicy.isIncognito(
                            settings = incognitoSettings,
                            roomId = room.id,
                            memberRoomIds = room.mergedRooms.map { it.id },
                        )
                        RoomRow(
                            room = room,
                            draftText = roomDrafts[room.id]?.text?.takeIf { it.isNotBlank() },
                            isIncognito = roomIncognito,
                            isGlobalIncognito = incognitoSettings.globalEnabled,
                            onClick = { onOpenRoom(room.id) },
                            onTogglePin = { onTogglePin(room.id, room.isPinned) },
                            onToggleArchive = { onToggleArchive(room.id, room.isLowPriority) },
                            onToggleUnread = {
                                onToggleUnread(room.id, room.unreadCount > 0 || room.isMarkedUnread)
                            },
                            onToggleIncognito = { onToggleIncognito(room.id) },
                            onRemindMe = { reminderRoom = room },
                            onManageContact = if (room.isConversation) {
                                { contactRoom = room }
                            } else {
                                null
                            },
                            onUnlinkContact = if (contactBook.contactFor(room) != null) {
                                { room.contactRoomIds().forEach(contactCallbacks.onUnlinkRoom) }
                            } else {
                                null
                            },
                            onStartMerge = if (!room.isMerged && room.isConversation) {
                                { onOpenMergeScreen(room.id) }
                            } else {
                                null
                            },
                            onManageMerge = if (room.isMerged && room.mergedGroupId != null) {
                                {
                                    val g = mergedGroups.firstOrNull { it.id == room.mergedGroupId }
                                    if (g != null) {
                                        editingGroup = g
                                        mergeInitialRoomIds = emptySet()
                                        showMergeDialog = true
                                    }
                                }
                            } else {
                                null
                            },
                            onUnmerge = if (room.isMerged && room.mergedGroupId != null) {
                                { unmergeTargetGroupId = room.mergedGroupId }
                            } else {
                                null
                            },
                            onLoadAvatar = onLoadAvatar,
                        )
                    }
                }
            }
        }
    }

    if (showNewChatDialog) {
        NewChatDialog(
            userSearchResults = userSearchResults,
            onSearchUsers = onSearchUsers,
            onLoadAvatar = onLoadAvatar,
            onDismiss = {
                onClearUserSearch()
                showNewChatDialog = false
            },
            onStartDirect = { userId, title ->
                onClearUserSearch()
                showNewChatDialog = false
                onStartDirectChat(userId, title)
            },
            onCreateGroup = { name, invites ->
                onClearUserSearch()
                showNewChatDialog = false
                onCreateGroupChat(name, invites)
            },
        )
    }

    if (showMergeDialog) {
        MergeChatsDialog(
            allRooms = allRooms,
            suggestions = mergeSuggestions,
            initialSelectedRoomIds = mergeInitialRoomIds,
            editingGroup = editingGroup,
            mergedGroups = mergedGroups,
            onDismiss = {
                showMergeDialog = false
                editingGroup = null
                mergeInitialRoomIds = emptySet()
            },
            onDismissSuggestion = onDismissMergeSuggestion,
            onAcceptSuggestion = { suggestion ->
                val ids = suggestion.rooms.map { it.id }
                onMergeRooms(ids, "", ids.firstOrNull())
            },
            onConfirm = { roomIds, customName, defaultRoomId ->
                val editing = editingGroup
                if (editing != null) {
                    onUpdateMergedGroup(editing.id, customName, defaultRoomId, roomIds)
                } else {
                    onMergeRooms(roomIds, customName, defaultRoomId)
                }
                showMergeDialog = false
                editingGroup = null
                mergeInitialRoomIds = emptySet()
            },
        )
    }

    val pendingUnmergeId = unmergeTargetGroupId
    if (pendingUnmergeId != null) {
        UnmergeConfirmDialog(
            onDismiss = { unmergeTargetGroupId = null },
            onConfirm = {
                onUnmergeGroup(pendingUnmergeId)
                unmergeTargetGroupId = null
            },
        )
    }

    if (showBookmarksDialog) {
        BookmarksDialog(
            bookmarks = bookmarks,
            onOpenRoom = { roomId ->
                showBookmarksDialog = false
                onOpenRoom(roomId)
            },
            onRemoveBookmark = onRemoveBookmark,
            onDismiss = { showBookmarksDialog = false },
        )
    }

    reminderRoom?.let { targetRoom ->
        ScheduleTimeDialog(
            title = "Promemoria per ${targetRoom.displayName}",
            subtitle = targetRoom.lastMessage.takeIf { it.isNotBlank() },
            onSelectTimestamp = { ts ->
                onScheduleRoomReminder(targetRoom, ts)
                reminderRoom = null
            },
            onDismiss = { reminderRoom = null },
        )
    }

    contactRoom?.let { targetRoom ->
        ContactEntryPoint(
            room = targetRoom,
            allRooms = allRooms,
            contacts = contacts,
            callbacks = contactCallbacks,
            onOpenLinkedRoom = onOpenRoom,
            onLoadAvatar = onLoadAvatar,
            onDismiss = { contactRoom = null },
        )
    }
}

@Composable
private fun BookmarksDialog(
    bookmarks: List<BookmarkedMessage>,
    onOpenRoom: (String) -> Unit,
    onRemoveBookmark: (roomId: String, eventId: String) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ConfluoSurface,
        titleContentColor = ConfluoTextPrimary,
        textContentColor = ConfluoTextPrimary,
        title = { Text("Messaggi salvati", fontWeight = FontWeight.Bold) },
        text = {
            if (bookmarks.isEmpty()) {
                Text(
                    text = "Nessun segnalibro salvato. Tieni premuto un messaggio in chat per salvarlo qui.",
                    color = ConfluoTextSecondary,
                    fontSize = 13.sp,
                )
            } else {
                LazyColumn(
                    modifier = Modifier.heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(bookmarks, key = { "${it.roomId}:${it.eventId}" }) { item ->
                        Surface(
                            color = ConfluoSurfaceElevated,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onOpenRoom(item.roomId) },
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${item.roomName} · ${item.senderName}",
                                        color = ConfluoPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = item.body,
                                        color = ConfluoTextPrimary,
                                        fontSize = 13.sp,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = formatTimestamp(item.timestampMs),
                                        color = ConfluoTextSecondary,
                                        fontSize = 11.sp,
                                    )
                                }
                                IconButton(onClick = { onRemoveBookmark(item.roomId, item.eventId) }) {
                                    Icon(
                                        imageVector = Icons.Default.Delete,
                                        contentDescription = "Rimuovi",
                                        tint = ConfluoTextSecondary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Chiudi", color = ConfluoPrimary)
            }
        },
    )
}

@Composable
private fun NewChatDialog(
    userSearchResults: List<UserSearchHit>,
    onSearchUsers: (String) -> Unit,
    onLoadAvatar: suspend (String) -> ByteArray?,
    onDismiss: () -> Unit,
    onStartDirect: (userId: String, title: String?) -> Unit,
    onCreateGroup: (name: String, inviteIds: List<String>) -> Unit,
) {
    var targetInput by remember { mutableStateOf("") }
    var groupName by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ConfluoSurface,
        titleContentColor = ConfluoTextPrimary,
        textContentColor = ConfluoTextPrimary,
        title = { Text("Nuova chat", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = targetInput,
                    onValueChange = {
                        targetInput = it
                        onSearchUsers(it)
                    },
                    label = { Text("Cerca contatto o username") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = groupName,
                    onValueChange = { groupName = it },
                    label = { Text("Nome gruppo (opzionale)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (userSearchResults.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Risultati", color = ConfluoTextSecondary, fontSize = 12.sp)
                        userSearchResults.take(4).forEach { hit ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(ConfluoSurfaceElevated)
                                    .clickable { onStartDirect(hit.userId, hit.displayName) }
                                    .padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                UserAvatar(
                                    name = hit.displayName ?: hit.userId,
                                    avatarUrl = hit.avatarUrl,
                                    accentColor = ConfluoPrimary,
                                    size = 42.dp,
                                    onLoadAvatar = onLoadAvatar,
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column {
                                    Text(
                                        text = hit.displayName ?: hit.userId,
                                        color = ConfluoTextPrimary,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 14.sp,
                                    )
                                    Text(
                                        text = hit.userId,
                                        color = ConfluoTextSecondary,
                                        fontSize = 11.sp,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val clean = targetInput.trim()
                    if (groupName.isNotBlank()) {
                        val invites = clean.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                        onCreateGroup(groupName.trim(), invites)
                    } else if (clean.isNotEmpty()) {
                        onStartDirect(clean, null)
                    }
                },
            ) {
                Text(if (groupName.isNotBlank()) "Crea gruppo" else "Avvia chat", color = ConfluoPrimary)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Annulla", color = ConfluoTextSecondary)
            }
        },
    )
}

@Composable
private fun SyncStatusPill(
    status: SyncStatus,
    initialSyncState: InitialSyncState,
) {
    val isInitialSyncRunning = initialSyncState.isMatrixSyncing ||
        initialSyncState.isAutoJoining ||
        initialSyncState.recentSyncNetworks.isNotEmpty()
    val (color, label) = when {
        status == SyncStatus.OFFLINE -> ConfluoTextSecondary to "Offline"
        status == SyncStatus.ERROR -> ConfluoError to "Errore"
        status == SyncStatus.DISCONNECTED -> ConfluoTextSecondary to "Off"
        initialSyncState.isAutoJoining ->
            ConfluoWarning to "Sync ${initialSyncState.autoJoinCompleted}/${initialSyncState.autoJoinTotal}"
        initialSyncState.isMatrixSyncing || initialSyncState.recentSyncNetworks.isNotEmpty() || status == SyncStatus.CONNECTING ->
            ConfluoWarning to "Sync..."
        else -> ConfluoSuccess to "Live"
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(color.copy(alpha = 0.15f))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        if (isInitialSyncRunning && status != SyncStatus.OFFLINE && status != SyncStatus.ERROR && status != SyncStatus.DISCONNECTED) {
            CircularProgressIndicator(
                color = color,
                strokeWidth = 1.6.dp,
                modifier = Modifier.size(9.dp),
            )
        } else {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(color),
            )
        }
        Spacer(modifier = Modifier.width(5.dp))
        Text(text = label, color = color, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun ContactsPermissionBanner(
    onGrant: () -> Unit,
    onDismiss: () -> Unit,
) {
    Surface(
        color = ConfluoPrimary.copy(alpha = 0.12f),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, ConfluoPrimary.copy(alpha = 0.35f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Accesso alla rubrica disattivato",
                    color = ConfluoTextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "Attivalo per mostrare i nomi dei contatti al posto dei numeri",
                    color = ConfluoTextSecondary,
                    fontSize = 12.sp,
                )
            }
            TextButton(onClick = onGrant) {
                Text("Attiva", color = ConfluoPrimary, fontWeight = FontWeight.SemiBold)
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(28.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Chiudi",
                    tint = ConfluoTextSecondary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
private fun InitialSyncBanner(
    state: InitialSyncState,
    canDismiss: Boolean,
    onDismiss: () -> Unit,
) {
    val activeNames = state.activeNetworks.joinToString(", ") { it.displayName }
    val importedCount = state.recentSyncNetworks.values.sum()
    val title = when {
        state.isAutoJoining ->
            "Sincronizzazione chat in corso (${state.autoJoinCompleted}/${state.autoJoinTotal})"
        state.isMatrixSyncing ->
            "Sync iniziale in corso..."
        state.recentSyncNetworks.isNotEmpty() && importedCount > 0 ->
            "Sincronizzazione ${activeNames.ifEmpty { "bridge" }} ($importedCount chat importate)..."
        else ->
            "Sync iniziale ${activeNames.ifEmpty { "bridge" }}..."
    }
    val subtitle = when {
        state.isAutoJoining && activeNames.isNotEmpty() ->
            "Accettazione automatica delle stanze $activeNames"
        state.isAutoJoining ->
            "Accettazione automatica delle stanze bridge"
        state.isMatrixSyncing && activeNames.isNotEmpty() ->
            "Caricamento conversazioni e sync $activeNames"
        state.isMatrixSyncing ->
            "Caricamento delle conversazioni dal server"
        state.recentSyncNetworks.isNotEmpty() ->
            "Le chat e lo storico dei messaggi arrivano progressivamente nei prossimi 1–2 minuti"
        else ->
            "In attesa delle prime chat dal bridge"
    }

    Surface(
        color = ConfluoPrimary.copy(alpha = 0.12f),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, ConfluoPrimary.copy(alpha = 0.35f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(
                    color = ConfluoPrimary,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        color = ConfluoTextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = subtitle,
                        color = ConfluoTextSecondary,
                        fontSize = 12.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (canDismiss) {
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Nascondi avviso",
                            tint = ConfluoTextSecondary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            if (state.isAutoJoining && state.autoJoinTotal > 0) {
                LinearProgressIndicator(
                    progress = { (state.autoJoinCompleted.toFloat() / state.autoJoinTotal).coerceIn(0f, 1f) },
                    color = ConfluoPrimary,
                    trackColor = ConfluoPrimary.copy(alpha = 0.2f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp)),
                )
            } else {
                LinearProgressIndicator(
                    color = ConfluoPrimary,
                    trackColor = ConfluoPrimary.copy(alpha = 0.2f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp)),
                )
            }
        }
    }
}

@Composable
private fun NetworkFilterRow(
    allRooms: List<ChatRoomSummary>,
    selectedNetwork: BridgeNetwork?,
    onSelectNetwork: (BridgeNetwork?) -> Unit,
) {
    val nonBotRooms = remember(allRooms) { allRooms.filter { it.isConversation && !it.isLowPriority } }
    val activeNetworks = remember(nonBotRooms) {
        val present = nonBotRooms.map { it.network }.toSet()
        BridgeNetwork.entries.filter { it in present }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val totalUnread = nonBotRooms.sumOf { it.unreadCount }
        FilterChip(
            selected = selectedNetwork == null,
            onClick = { onSelectNetwork(null) },
            label = {
                Text(if (totalUnread > 0) "Tutte ($totalUnread)" else "Tutte")
            },
            colors = FilterChipDefaults.filterChipColors(
                selectedContainerColor = ConfluoPrimary,
                selectedLabelColor = Color.White,
                containerColor = ConfluoSurfaceElevated,
                labelColor = ConfluoTextPrimary,
            ),
        )

        for (network in activeNetworks) {
            val unread = nonBotRooms.filter { it.network == network }.sumOf { it.unreadCount }
            val selected = selectedNetwork == network
            FilterChip(
                selected = selected,
                onClick = { onSelectNetwork(network) },
                label = {
                    Text(if (unread > 0) "${network.displayName} ($unread)" else network.displayName)
                },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = network.badgeColor,
                    selectedLabelColor = Color.White,
                    containerColor = ConfluoSurfaceElevated,
                    labelColor = ConfluoTextPrimary,
                ),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RoomRow(
    room: ChatRoomSummary,
    draftText: String? = null,
    isIncognito: Boolean = false,
    isGlobalIncognito: Boolean = false,
    onClick: () -> Unit,
    onTogglePin: () -> Unit,
    onToggleArchive: () -> Unit,
    onToggleUnread: () -> Unit,
    onToggleIncognito: () -> Unit = {},
    onRemindMe: () -> Unit = {},
    onManageContact: (() -> Unit)? = null,
    onUnlinkContact: (() -> Unit)? = null,
    onStartMerge: (() -> Unit)? = null,
    onManageMerge: (() -> Unit)? = null,
    onUnmerge: (() -> Unit)? = null,
    onLoadAvatar: suspend (String) -> ByteArray?,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val hasUnread = room.unreadCount > 0 || room.isMarkedUnread

    Box {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = { menuExpanded = true },
                )
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AvatarWithNetworkBadge(
                name = room.displayName,
                network = room.network,
                avatarUrl = room.avatarUrl,
                size = 54.dp,
                onLoadAvatar = onLoadAvatar,
            )

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = room.displayName,
                        color = ConfluoTextPrimary,
                        fontWeight = if (hasUnread) FontWeight.Bold else FontWeight.SemiBold,
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (room.isMerged) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                            modifier = Modifier.padding(end = 6.dp),
                        ) {
                            room.mergedRooms.map { it.network }.distinct().take(3).forEach { net ->
                                NetworkPill(network = net)
                            }
                        }
                    }
                    if (isIncognito) {
                        Icon(
                            imageVector = Icons.Default.VisibilityOff,
                            contentDescription = "Modalità Incognito attiva",
                            tint = ConfluoPrimary,
                            modifier = Modifier
                                .size(14.dp)
                                .padding(end = 3.dp),
                        )
                    }
                    if (room.isPinned) {
                        Icon(
                            imageVector = Icons.Default.PushPin,
                            contentDescription = null,
                            tint = ConfluoTextSecondary,
                            modifier = Modifier
                                .size(14.dp)
                                .padding(end = 2.dp),
                        )
                    }
                    if (room.isEncrypted) {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = null,
                            tint = ConfluoTextSecondary,
                            modifier = Modifier
                                .size(13.dp)
                                .padding(end = 4.dp),
                        )
                    }
                    Text(
                        text = formatTimestamp(room.lastTimestampMs),
                        color = if (hasUnread) ConfluoPrimary else ConfluoTextSecondary,
                        fontSize = 12.sp,
                    )
                }

                Spacer(modifier = Modifier.height(3.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = if (draftText != null) {
                            "Bozza: $draftText"
                        } else {
                            room.lastMessage.ifBlank { "Nessun messaggio" }
                        },
                        color = when {
                            draftText != null -> ConfluoPrimary
                            hasUnread -> ConfluoTextPrimary
                            else -> ConfluoTextSecondary
                        },
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (room.unreadCount > 0) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(ConfluoPrimary)
                                .padding(horizontal = 7.dp, vertical = 2.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = room.unreadCount.toString(),
                                color = Color.White,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    } else if (room.isMarkedUnread) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(ConfluoPrimary),
                        )
                    }
                }
            }
        }

        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false },
        ) {
            DropdownMenuItem(
                text = { Text(if (room.isPinned) "Rimuovi pin" else "Fissa in alto") },
                onClick = {
                    menuExpanded = false
                    onTogglePin()
                },
            )
            DropdownMenuItem(
                text = { Text(if (hasUnread) "Segna come letto" else "Segna come non letto") },
                onClick = {
                    menuExpanded = false
                    onToggleUnread()
                },
            )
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
                    menuExpanded = false
                    onToggleIncognito()
                },
            )
            DropdownMenuItem(
                text = { Text(if (room.isLowPriority) "Ripristina in Inbox" else "Archivia chat") },
                onClick = {
                    menuExpanded = false
                    onToggleArchive()
                },
            )
            DropdownMenuItem(
                text = { Text("Promemoria") },
                onClick = {
                    menuExpanded = false
                    onRemindMe()
                },
            )
            if (onManageContact != null) {
                DropdownMenuItem(
                    text = { Text(if (onUnlinkContact != null) "Gestisci contatto" else "Collega a contatto…") },
                    onClick = {
                        menuExpanded = false
                        onManageContact()
                    },
                )
            }
            if (onUnlinkContact != null) {
                DropdownMenuItem(
                    text = { Text("Scollega dal contatto") },
                    onClick = {
                        menuExpanded = false
                        onUnlinkContact()
                    },
                )
            }
            if (onStartMerge != null) {
                DropdownMenuItem(
                    text = { Text("Unisci con altre chat...") },
                    onClick = {
                        menuExpanded = false
                        onStartMerge()
                    },
                )
            }
            if (onManageMerge != null) {
                DropdownMenuItem(
                    text = { Text("Gestisci chat unita") },
                    onClick = {
                        menuExpanded = false
                        onManageMerge()
                    },
                )
            }
            if (onUnmerge != null) {
                DropdownMenuItem(
                    text = { Text("Dividi chat", color = ConfluoError) },
                    onClick = {
                        menuExpanded = false
                        onUnmerge()
                    },
                )
            }
        }
    }
}

@Composable
private fun InboxEmptyState(
    hasAnyChats: Boolean,
    selectedTab: InboxTab,
    selectedNetwork: BridgeNetwork?,
    searchQuery: String,
    onClearSearch: () -> Unit,
    onClearNetwork: () -> Unit,
    onOpenBridges: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        when {
            searchQuery.isNotBlank() -> {
                Text(
                    text = "Nessun risultato per \"$searchQuery\"",
                    color = ConfluoTextPrimary,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 16.sp,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = "Prova con un altro nome o parola chiave.",
                    color = ConfluoTextSecondary,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                )
                OutlinedButton(
                    onClick = onClearSearch,
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Text("Cancella ricerca", color = ConfluoPrimary)
                }
            }

            selectedNetwork != null -> {
                Text(
                    text = "Nessuna chat su ${selectedNetwork.displayName}",
                    color = ConfluoTextPrimary,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 16.sp,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = "Le conversazioni di ${selectedNetwork.displayName} appariranno qui appena sincronizzate.",
                    color = ConfluoTextSecondary,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = onClearNetwork,
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Text("Tutte le reti", color = ConfluoTextPrimary)
                    }
                    Button(
                        onClick = onOpenBridges,
                        colors = ButtonDefaults.buttonColors(containerColor = ConfluoPrimary),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Text("Account")
                    }
                }
            }

            selectedTab == InboxTab.UNREAD -> {
                Text(
                    text = "Tutto in ordine",
                    color = ConfluoTextPrimary,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 16.sp,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = "Non hai messaggi non letti al momento.",
                    color = ConfluoTextSecondary,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                )
            }

            selectedTab == InboxTab.ARCHIVE -> {
                Text(
                    text = "Archivio vuoto",
                    color = ConfluoTextPrimary,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 16.sp,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = "Tieni premuto su una chat per archiviarla qui.",
                    color = ConfluoTextSecondary,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                )
            }

            !hasAnyChats -> {
                Text(
                    text = "La tua inbox è pronta",
                    color = ConfluoTextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = "Collega WhatsApp, Telegram, Instagram, marketplace o assistenti AI per iniziare.",
                    color = ConfluoTextSecondary,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Button(
                    onClick = onOpenBridges,
                    colors = ButtonDefaults.buttonColors(containerColor = ConfluoPrimary),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text("Collega un account", fontWeight = FontWeight.SemiBold)
                }
            }

            else -> {
                Text(
                    text = "Nessuna chat in questa vista",
                    color = ConfluoTextSecondary,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

private fun formatTimestamp(tsMs: Long): String {
    if (tsMs <= 0L) return ""
    val cal = Calendar.getInstance()
    val todayDay = cal.get(Calendar.DAY_OF_YEAR)
    val todayYear = cal.get(Calendar.YEAR)

    val msgCal = Calendar.getInstance().apply { timeInMillis = tsMs }
    return if (msgCal.get(Calendar.YEAR) == todayYear && msgCal.get(Calendar.DAY_OF_YEAR) == todayDay) {
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(tsMs))
    } else {
        SimpleDateFormat("dd/MM", Locale.getDefault()).format(Date(tsMs))
    }
}


/** Voce fissa in cima all'inbox che apre la stanza delle storie WhatsApp, tenuta fuori dalla lista chat. */
@Composable
private fun WhatsAppStatusEntry(
    room: ChatRoomSummary,
    onClick: () -> Unit,
) {
    val hasNew = room.unreadCount > 0 || room.isMarkedUnread
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(BridgeNetwork.WHATSAPP.badgeColor.copy(alpha = 0.18f)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "WA",
                color = BridgeNetwork.WHATSAPP.badgeColor,
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Storie WhatsApp",
                color = ConfluoTextPrimary,
                fontWeight = if (hasNew) FontWeight.Bold else FontWeight.SemiBold,
                fontSize = 16.sp,
            )
            Text(
                text = if (hasNew) "Nuovi aggiornamenti di stato" else "Aggiornamenti di stato dei tuoi contatti",
                color = ConfluoTextSecondary,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (hasNew) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(BridgeNetwork.WHATSAPP.badgeColor),
            )
        }
    }
    HorizontalDivider(color = ConfluoDivider)
}
