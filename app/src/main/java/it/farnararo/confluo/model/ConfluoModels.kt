package it.farnararo.confluo.model

import androidx.compose.ui.graphics.Color
import org.matrix.rustcomponents.sdk.MediaSource

enum class BridgeCategory(val label: String) {
    MESSAGING("Messaggistica"),
    SOCIAL("Social"),
    MARKETPLACE("Marketplace"),
    AI("Assistenti AI"),
    MATRIX("Matrix"),
}

/**
 * Reti supportate da Confluo (Mautrix bridges, canali social e bot AI su Matrix).
 */
enum class BridgeNetwork(
    val displayName: String,
    val shortLabel: String,
    val badgeColor: Color,
    val category: BridgeCategory,
    val botLocalpartPrefixes: List<String>,
    val userIdMarkers: List<String>,
) {
    WHATSAPP(
        displayName = "WhatsApp",
        shortLabel = "WA",
        badgeColor = Color(0xFF25D366),
        category = BridgeCategory.MESSAGING,
        botLocalpartPrefixes = listOf("whatsappbot"),
        userIdMarkers = listOf("@whatsapp_", "whatsappbot", "whatsapp"),
    ),
    INSTAGRAM(
        displayName = "Instagram",
        shortLabel = "IG",
        badgeColor = Color(0xFFE4405F),
        category = BridgeCategory.SOCIAL,
        botLocalpartPrefixes = listOf("instagrambot"),
        userIdMarkers = listOf("@instagram_", "@ig_", "instagrambot", "instagram"),
    ),
    MESSENGER(
        displayName = "Messenger",
        shortLabel = "FB",
        badgeColor = Color(0xFF0084FF),
        category = BridgeCategory.MESSAGING,
        botLocalpartPrefixes = listOf("facebookbot", "metabot", "messengerbot"),
        userIdMarkers = listOf("@meta_", "@facebook_", "@fb_", "facebookbot", "metabot", "messenger"),
    ),
    TELEGRAM(
        displayName = "Telegram",
        shortLabel = "TG",
        badgeColor = Color(0xFF26A5E4),
        category = BridgeCategory.MESSAGING,
        botLocalpartPrefixes = listOf("telegrambot"),
        userIdMarkers = listOf("@telegram_", "telegrambot", "telegram"),
    ),
    SIGNAL(
        displayName = "Signal",
        shortLabel = "SG",
        badgeColor = Color(0xFF3A76F0),
        category = BridgeCategory.MESSAGING,
        botLocalpartPrefixes = listOf("signalbot"),
        userIdMarkers = listOf("@signal_", "signalbot", "signal"),
    ),
    GOOGLE_MESSAGES(
        displayName = "Google Messages",
        shortLabel = "SMS",
        badgeColor = Color(0xFF1A73E8),
        category = BridgeCategory.MESSAGING,
        botLocalpartPrefixes = listOf("gmessagesbot"),
        userIdMarkers = listOf("@gmessages_", "gmessagesbot", "gmessages"),
    ),
    GOOGLE_CHAT(
        displayName = "Google Chat",
        shortLabel = "GC",
        badgeColor = Color(0xFF00AC47),
        category = BridgeCategory.MESSAGING,
        botLocalpartPrefixes = listOf("googlechatbot", "gchatbot"),
        userIdMarkers = listOf("@googlechat_", "@gchat_", "googlechatbot", "gchatbot"),
    ),
    GOOGLE_VOICE(
        displayName = "Google Voice",
        shortLabel = "GV",
        badgeColor = Color(0xFF34A853),
        category = BridgeCategory.MESSAGING,
        botLocalpartPrefixes = listOf("gvoicebot", "googlevoicebot"),
        userIdMarkers = listOf("@gvoice_", "@googlevoice_", "gvoicebot", "googlevoice"),
    ),
    DISCORD(
        displayName = "Discord",
        shortLabel = "DC",
        badgeColor = Color(0xFF5865F2),
        category = BridgeCategory.MESSAGING,
        botLocalpartPrefixes = listOf("discordbot"),
        userIdMarkers = listOf("@discord_", "discordbot", "discord"),
    ),
    SLACK(
        displayName = "Slack",
        shortLabel = "SL",
        badgeColor = Color(0xFFE01E5A),
        category = BridgeCategory.MESSAGING,
        botLocalpartPrefixes = listOf("slackbot"),
        userIdMarkers = listOf("@slack_", "slackbot", "slack"),
    ),
    LINKEDIN(
        displayName = "LinkedIn",
        shortLabel = "IN",
        badgeColor = Color(0xFF0A66C2),
        category = BridgeCategory.SOCIAL,
        botLocalpartPrefixes = listOf("linkedinbot"),
        userIdMarkers = listOf("@linkedin_", "linkedinbot", "linkedin"),
    ),
    X(
        displayName = "X",
        shortLabel = "X",
        badgeColor = Color(0xFF1F2328),
        category = BridgeCategory.SOCIAL,
        botLocalpartPrefixes = listOf("twitterbot", "xbot"),
        userIdMarkers = listOf("@twitter_", "@x_", "twitterbot", "xbot"),
    ),
    REDDIT(
        displayName = "Reddit",
        shortLabel = "RD",
        badgeColor = Color(0xFFFF4500),
        category = BridgeCategory.SOCIAL,
        botLocalpartPrefixes = listOf("redditbot"),
        userIdMarkers = listOf("@reddit_", "redditbot", "reddit"),
    ),
    TUMBLR(
        displayName = "Tumblr",
        shortLabel = "TB",
        badgeColor = Color(0xFF001935),
        category = BridgeCategory.SOCIAL,
        botLocalpartPrefixes = listOf("tumblrbot"),
        userIdMarkers = listOf("@tumblr_", "tumblrbot", "tumblr"),
    ),
    LINE(
        displayName = "LINE",
        shortLabel = "LN",
        badgeColor = Color(0xFF06C755),
        category = BridgeCategory.MESSAGING,
        botLocalpartPrefixes = listOf("linebot"),
        userIdMarkers = listOf("@line_", "linebot"),
    ),
    VIBER(
        displayName = "Viber",
        shortLabel = "VB",
        badgeColor = Color(0xFF7360F2),
        category = BridgeCategory.MESSAGING,
        botLocalpartPrefixes = listOf("viberbot"),
        userIdMarkers = listOf("@viber_", "viberbot", "viber"),
    ),
    SNAPCHAT(
        displayName = "Snapchat",
        shortLabel = "SC",
        badgeColor = Color(0xFFE5C100),
        category = BridgeCategory.SOCIAL,
        botLocalpartPrefixes = listOf("snapchatbot"),
        userIdMarkers = listOf("@snapchat_", "snapchatbot", "snapchat"),
    ),
    WECHAT(
        displayName = "WeChat",
        shortLabel = "WC",
        badgeColor = Color(0xFF07C160),
        category = BridgeCategory.MESSAGING,
        botLocalpartPrefixes = listOf("wechatbot"),
        userIdMarkers = listOf("@wechat_", "wechatbot", "wechat"),
    ),
    GROUPME(
        displayName = "GroupMe",
        shortLabel = "GM",
        badgeColor = Color(0xFF00AFF0),
        category = BridgeCategory.MESSAGING,
        botLocalpartPrefixes = listOf("groupmebot"),
        userIdMarkers = listOf("@groupme_", "groupmebot", "groupme"),
    ),
    SUBITO(
        displayName = "Subito.it",
        shortLabel = "SB",
        badgeColor = Color(0xFFF9423A),
        category = BridgeCategory.MARKETPLACE,
        botLocalpartPrefixes = listOf("subitobot"),
        userIdMarkers = listOf("@subito_", "subitobot", "subito"),
    ),
    VINTED(
        displayName = "Vinted",
        shortLabel = "VT",
        badgeColor = Color(0xFF007782),
        category = BridgeCategory.MARKETPLACE,
        botLocalpartPrefixes = listOf("vintedbot"),
        userIdMarkers = listOf("@vinted_", "vintedbot", "vinted"),
    ),
    EBAY(
        displayName = "eBay",
        shortLabel = "EB",
        badgeColor = Color(0xFFE53238),
        category = BridgeCategory.MARKETPLACE,
        botLocalpartPrefixes = listOf("ebaybot"),
        userIdMarkers = listOf("@ebay_", "ebaybot", "ebay"),
    ),
    AIRBNB(
        displayName = "Airbnb",
        shortLabel = "AB",
        badgeColor = Color(0xFFFF5A5F),
        category = BridgeCategory.MARKETPLACE,
        botLocalpartPrefixes = listOf("airbnbbot"),
        userIdMarkers = listOf("@airbnb_", "airbnbbot", "airbnb"),
    ),
    WALLAPOP(
        displayName = "Wallapop",
        shortLabel = "WP",
        badgeColor = Color(0xFF13C1AC),
        category = BridgeCategory.MARKETPLACE,
        botLocalpartPrefixes = listOf("wallapopbot"),
        userIdMarkers = listOf("@wallapop_", "wallapopbot", "wallapop"),
    ),
    EMAIL(
        displayName = "Email",
        shortLabel = "@",
        badgeColor = Color(0xFF1A73E8),
        category = BridgeCategory.MESSAGING,
        botLocalpartPrefixes = listOf("emailbot"),
        userIdMarkers = listOf("@email_", "emailbot"),
    ),
    CLAUDE(
        displayName = "Claude Duet",
        shortLabel = "CL",
        badgeColor = Color(0xFFD97757),
        category = BridgeCategory.AI,
        botLocalpartPrefixes = listOf("claudebot", "claude", "anthropicbot"),
        userIdMarkers = listOf("@claude_", "@claudebot", "claudebot", "claude duet", "anthropic"),
    ),
    CHATGPT(
        displayName = "ChatGPT",
        shortLabel = "GP",
        badgeColor = Color(0xFF10A37F),
        category = BridgeCategory.AI,
        botLocalpartPrefixes = listOf("chatgptbot", "openaibot", "gptbot"),
        userIdMarkers = listOf("@chatgpt", "@openai", "chatgptbot", "chatgpt"),
    ),
    GROK(
        displayName = "Grok Bot",
        shortLabel = "GK",
        badgeColor = Color(0xFF374151),
        category = BridgeCategory.AI,
        botLocalpartPrefixes = listOf("grokbot", "grok"),
        userIdMarkers = listOf("@grok", "grokbot"),
    ),
    MUSE(
        displayName = "Muse",
        shortLabel = "MS",
        badgeColor = Color(0xFF2563EB),
        category = BridgeCategory.AI,
        botLocalpartPrefixes = listOf("musebot", "muse"),
        userIdMarkers = listOf("@muse", "musebot"),
    ),
    MATRIX(
        displayName = "Matrix",
        shortLabel = "MX",
        badgeColor = Color(0xFF0DBD8B),
        category = BridgeCategory.MATRIX,
        botLocalpartPrefixes = emptyList(),
        userIdMarkers = emptyList(),
    );

    companion object {
        val filterableNetworks: List<BridgeNetwork> = entries
    }
}

enum class InboxTab(val label: String) {
    INBOX("Inbox"),
    UNREAD("Non lette"),
    ARCHIVE("Archivio"),
}

/**
 * Rileva la rete di origine e se la stanza e' una chat di gestione del bridge Mautrix.
 */
object BridgeNetworkDetector {

    fun detectNetwork(
        displayName: String?,
        topic: String?,
        canonicalAlias: String?,
        memberUserIds: List<String>,
    ): BridgeNetwork {
        val haystack = buildString {
            memberUserIds.forEach { append(it.lowercase()).append(' ') }
            displayName?.let { append(it.lowercase()).append(' ') }
            canonicalAlias?.let { append(it.lowercase()).append(' ') }
            topic?.let { append(it.lowercase()) }
        }

        networkProvenByMembers(memberUserIds)?.let { return it }

        // Controlla se il displayName corrisponde esattamente al nome di una rete (es. bot room "X", "WhatsApp", "Telegram")
        val trimmedName = displayName?.trim()?.lowercase().orEmpty()
        if (trimmedName.isNotEmpty()) {
            BridgeNetwork.entries
                .firstOrNull { it != BridgeNetwork.MATRIX && it.displayName.lowercase() == trimmedName }
                ?.let { return it }
        }

        // Controlla prima i prefissi dei ghost user / bot (es. @whatsapp_12345:example.org)
        for (network in BridgeNetwork.entries) {
            if (network == BridgeNetwork.MATRIX) continue
            if (memberUserIds.any { uid ->
                    val lower = uid.lowercase()
                    val localpart = lower.removePrefix("@").substringBefore(":")
                    network.botLocalpartPrefixes.any { prefix -> localpart == prefix } ||
                        network.userIdMarkers.any { marker -> lower.contains(marker) }
                }
            ) {
                return network
            }
        }

        // Fallback su nome stanza / alias / topic (es. "WhatsApp bridge bot", "(WA)")
        for (network in BridgeNetwork.entries) {
            if (network == BridgeNetwork.MATRIX) continue
            if (network.userIdMarkers.any { marker ->
                    !marker.startsWith("@") && haystack.contains(marker)
                }
            ) {
                return network
            }
        }

        return BridgeNetwork.MATRIX
    }

    private fun networkProvenByMembers(memberUserIds: List<String>): BridgeNetwork? {
        val lowerUserIds = memberUserIds.map { it.lowercase() }
        return BridgeNetwork.entries.firstOrNull { network ->
            network != BridgeNetwork.MATRIX && lowerUserIds.any { isAuthoritativeMember(network, it) }
        }
    }

    private fun isAuthoritativeMember(network: BridgeNetwork, lowerUserId: String): Boolean {
        val localpart = lowerUserId.removePrefix("@").substringBefore(":")
        return localpart in network.botLocalpartPrefixes ||
            network.userIdMarkers.any { marker -> marker.startsWith("@") && lowerUserId.startsWith(marker) }
    }

    /**
     * Riconosce la stanza "WhatsApp Status Broadcast" creata da mautrix-whatsapp per il JID
     * `status@broadcast`: nome e topic sono fissi nel bridge, l'alias (se c'è) contiene il JID.
     */
    fun isWhatsAppStatusRoom(
        rawName: String?,
        topic: String?,
        canonicalAlias: String? = null,
    ): Boolean {
        val name = rawName?.trim()?.lowercase().orEmpty()
        val lowerTopic = topic?.trim()?.lowercase().orEmpty()
        val alias = canonicalAlias?.lowercase().orEmpty()
        return name == WHATSAPP_STATUS_ROOM_NAME ||
            lowerTopic == WHATSAPP_STATUS_ROOM_TOPIC ||
            alias.contains("status@broadcast") ||
            alias.contains("status_broadcast")
    }

    private const val WHATSAPP_STATUS_ROOM_NAME = "whatsapp status broadcast"
    private const val WHATSAPP_STATUS_ROOM_TOPIC = "whatsapp status updates from your contacts"

    fun isBridgeBotRoom(
        displayName: String?,
        memberUserIds: List<String>,
        lastMessage: String? = null,
        isDirect: Boolean = true,
        joinedMembersCount: Int? = null,
    ): Boolean {
        if (joinedMembersCount != null && joinedMembersCount > 2) return false

        val hasGhostUser = memberUserIds.any { uid ->
            val lower = uid.lowercase()
            BridgeNetwork.entries.any { net ->
                net != BridgeNetwork.MATRIX &&
                    net.userIdMarkers.any { marker -> marker.startsWith("@") && lower.contains(marker) }
            }
        }
        if (hasGhostUser) return false

        val lowerName = displayName?.trim()?.lowercase().orEmpty()
        if (lowerName.endsWith("bridge bot") || lowerName.contains("mautrix-")) return true

        val isExactNetworkName = lowerName.isNotEmpty() && BridgeNetwork.entries.any {
            it != BridgeNetwork.MATRIX &&
                it.category != BridgeCategory.AI &&
                it.displayName.lowercase() == lowerName
        }
        if (isExactNetworkName) return true

        val botPrefixes = BridgeNetwork.entries
            .filter { it.category != BridgeCategory.AI }
            .flatMap { it.botLocalpartPrefixes }
        val hasOnlyBotAndSelf = isDirect && memberUserIds.isNotEmpty() && memberUserIds.any { uid ->
            val localpart = uid.removePrefix("@").substringBefore(":").lowercase()
            botPrefixes.any { prefix -> localpart == prefix }
        }
        if (hasOnlyBotAndSelf && memberUserIds.size <= 2) return true

        val lowerMsg = lastMessage?.lowercase().orEmpty()
        if (lowerMsg.isNotEmpty()) {
            val botMsgMarkers = listOf(
                "bridge bot",
                "management room",
                "use `help` for help",
                "specify a login flow",
                "successfully logged in as",
            )
            if (botMsgMarkers.any { lowerMsg.contains(it) }) return true
        }

        return false
    }

    fun isBridgeUserId(userId: String, homeserverDomain: String): Boolean {
        return detectBridgeNetworkFromUserId(userId, homeserverDomain) != null
    }

    fun detectBridgeNetworkFromUserId(userId: String, homeserverDomain: String): BridgeNetwork? {
        val clean = userId.trim().lowercase()
        if (!clean.startsWith("@") || !clean.contains(":")) return null
        val domain = homeserverDomain.trim().lowercase()
        if (domain.isNotEmpty() && !clean.endsWith(":$domain")) return null
        val localpart = clean.removePrefix("@").substringBefore(":")
        return BridgeNetwork.entries.firstOrNull { net ->
            net != BridgeNetwork.MATRIX && (
                net.botLocalpartPrefixes.any { localpart == it } ||
                    net.userIdMarkers.any { marker -> marker.startsWith("@") && clean.contains(marker) }
                )
        }
    }

    fun isBridgeBotUserId(userId: String, homeserverDomain: String): Boolean {
        val clean = userId.trim().lowercase()
        if (!clean.startsWith("@") || !clean.contains(":")) return false
        val domain = homeserverDomain.trim().lowercase()
        if (domain.isNotEmpty() && !clean.endsWith(":$domain")) return false
        val localpart = clean.removePrefix("@").substringBefore(":")
        return BridgeNetwork.entries.any { net ->
            net != BridgeNetwork.MATRIX && net.botLocalpartPrefixes.any { localpart == it }
        }
    }

    fun detectBridgeGhostNetwork(userId: String, homeserverDomain: String): BridgeNetwork? {
        if (isBridgeBotUserId(userId, homeserverDomain)) return null
        val clean = userId.trim().lowercase()
        if (!clean.startsWith("@") || !clean.contains(":")) return null
        val domain = homeserverDomain.trim().lowercase()
        if (domain.isNotEmpty() && !clean.endsWith(":$domain")) return null
        return BridgeNetwork.entries.firstOrNull { net ->
            net != BridgeNetwork.MATRIX &&
                net.userIdMarkers.any { marker -> marker.startsWith("@") && clean.contains(marker) }
        }
    }
}

data class ChatRoomSummary(
    val id: String,
    val displayName: String,
    val lastMessage: String,
    val lastTimestampMs: Long,
    val unreadCount: Int,
    val isMarkedUnread: Boolean = false,
    val isEncrypted: Boolean,
    val isDirect: Boolean,
    val isPinned: Boolean,
    val isLowPriority: Boolean,
    val network: BridgeNetwork,
    val avatarUrl: String?,
    val isBridgeBotRoom: Boolean,
    val memberUserIds: List<String> = emptyList(),
    val joinedMembersCount: Int = 2,
    val mergedGroupId: String? = null,
    val mergedRooms: List<ChatRoomSummary> = emptyList(),
    /** Stanza in cui mautrix-whatsapp inoltra gli stati (storie) dei contatti. */
    val isWhatsAppStatus: Boolean = false,
) {
    val isMerged: Boolean get() = mergedGroupId != null && mergedRooms.size > 1

    /** Chat vera e propria: né la stanza di gestione di un bridge né quella delle storie WhatsApp. */
    val isConversation: Boolean get() = !isBridgeBotRoom && !isWhatsAppStatus
}

enum class MessageKind {
    TEXT,
    IMAGE,
    AUDIO,
    VIDEO,
    FILE,
    NOTICE,
    REDACTED,
    OTHER,
}

enum class SendStatus {
    SENT,
    SENDING,
    FAILED,
}

data class ReactionCount(
    val emoji: String,
    val count: Int,
    val reactedByMe: Boolean,
)

data class ChatMessage(
    val id: String,
    val eventId: String?,
    val senderId: String,
    val senderName: String,
    val senderAvatarUrl: String? = null,
    val isOwn: Boolean,
    val timestampMs: Long,
    val body: String,
    val kind: MessageKind,
    val mediaSource: MediaSource? = null,
    val mimeType: String? = null,
    val filename: String? = null,
    val replyToBody: String? = null,
    val replyToSender: String? = null,
    val reactions: List<ReactionCount> = emptyList(),
    val sendStatus: SendStatus = SendStatus.SENT,
    val isEdited: Boolean = false,
    val roomId: String = "",
    val network: BridgeNetwork? = null,
)

data class BridgeStatus(
    val network: BridgeNetwork,
    val botUserId: String,
    val roomId: String?,
    val isConnected: Boolean,
    val isWorkInProgress: Boolean = false,
    val isSyncing: Boolean = false,
    val isServerProvisioned: Boolean? = null,
    val summary: String,
) {
    /** True when the homeserver confirmed the bridge bot user does not exist yet. */
    val requiresServerActivation: Boolean
        get() = !isConnected && !isWorkInProgress && isServerProvisioned == false
}

data class InitialSyncState(
    val isMatrixSyncing: Boolean = false,
    val autoJoinTotal: Int = 0,
    val autoJoinCompleted: Int = 0,
    val autoJoinNetworks: List<BridgeNetwork> = emptyList(),
    val waitingNetworks: List<BridgeNetwork> = emptyList(),
    val recentSyncNetworks: Map<BridgeNetwork, Int> = emptyMap(),
) {
    val isAutoJoining: Boolean get() = autoJoinTotal > autoJoinCompleted
    val isActive: Boolean
        get() = isMatrixSyncing || isAutoJoining || waitingNetworks.isNotEmpty() || recentSyncNetworks.isNotEmpty()
    val activeNetworks: List<BridgeNetwork>
        get() = (autoJoinNetworks + waitingNetworks + recentSyncNetworks.keys).distinct()
}

data class UserSearchHit(
    val userId: String,
    val displayName: String?,
    val avatarUrl: String?,
)

enum class SyncStatus {
    DISCONNECTED,
    CONNECTING,
    RUNNING,
    OFFLINE,
    ERROR,
}
