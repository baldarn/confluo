package it.farnararo.confluo.model

internal fun testRoom(
    id: String,
    name: String = id,
    network: BridgeNetwork = BridgeNetwork.MATRIX,
    bot: Boolean = false,
    direct: Boolean = true,
    whatsAppStatus: Boolean = false,
    mergedRooms: List<ChatRoomSummary> = emptyList(),
) = ChatRoomSummary(
    id = id,
    displayName = name,
    lastMessage = "",
    lastTimestampMs = 0L,
    unreadCount = 0,
    isEncrypted = false,
    isDirect = direct,
    isPinned = false,
    isLowPriority = false,
    network = network,
    avatarUrl = null,
    isBridgeBotRoom = bot,
    mergedGroupId = if (mergedRooms.isEmpty()) null else "group-$id",
    mergedRooms = mergedRooms,
    isWhatsAppStatus = whatsAppStatus,
)
