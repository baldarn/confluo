import Foundation

/// High-level grouping for supported bridge networks.
public enum BridgeCategory: String, CaseIterable, Codable, Hashable, Sendable, Identifiable {
    case messaging = "MESSAGING"
    case social = "SOCIAL"
    case marketplace = "MARKETPLACE"
    case ai = "AI"
    case matrix = "MATRIX"

    public var id: String { rawValue }

    public var label: String {
        switch self {
        case .messaging: return "Messaggistica"
        case .social: return "Social"
        case .marketplace: return "Marketplace"
        case .ai: return "Assistenti AI"
        case .matrix: return "Matrix"
        }
    }

    public var symbolName: String {
        switch self {
        case .messaging: return "message.fill"
        case .social: return "sparkles"
        case .marketplace: return "bag.fill"
        case .ai: return "cpu.fill"
        case .matrix: return "square.grid.2x2.fill"
        }
    }
}

/// Supported messaging networks, social channels, marketplaces, and AI bots bridged over Matrix.
public enum BridgeNetwork: String, CaseIterable, Codable, Hashable, Sendable, Identifiable {
    case whatsapp = "WHATSAPP"
    case instagram = "INSTAGRAM"
    case messenger = "MESSENGER"
    case telegram = "TELEGRAM"
    case signal = "SIGNAL"
    case googleMessages = "GOOGLE_MESSAGES"
    case googleChat = "GOOGLE_CHAT"
    case googleVoice = "GOOGLE_VOICE"
    case discord = "DISCORD"
    case slack = "SLACK"
    case linkedin = "LINKEDIN"
    case x = "X"
    case reddit = "REDDIT"
    case tumblr = "TUMBLR"
    case line = "LINE"
    case viber = "VIBER"
    case snapchat = "SNAPCHAT"
    case wechat = "WECHAT"
    case groupme = "GROUPME"
    case subito = "SUBITO"
    case vinted = "VINTED"
    case ebay = "EBAY"
    case airbnb = "AIRBNB"
    case wallapop = "WALLAPOP"
    case claude = "CLAUDE"
    case chatgpt = "CHATGPT"
    case grok = "GROK"
    case muse = "MUSE"
    case matrix = "MATRIX"

    public var id: String { rawValue }

    public static var filterableNetworks: [BridgeNetwork] {
        Array(Self.allCases)
    }

    public var displayName: String {
        switch self {
        case .whatsapp: return "WhatsApp"
        case .instagram: return "Instagram"
        case .messenger: return "Messenger"
        case .telegram: return "Telegram"
        case .signal: return "Signal"
        case .googleMessages: return "Google Messages"
        case .googleChat: return "Google Chat"
        case .googleVoice: return "Google Voice"
        case .discord: return "Discord"
        case .slack: return "Slack"
        case .linkedin: return "LinkedIn"
        case .x: return "X"
        case .reddit: return "Reddit"
        case .tumblr: return "Tumblr"
        case .line: return "LINE"
        case .viber: return "Viber"
        case .snapchat: return "Snapchat"
        case .wechat: return "WeChat"
        case .groupme: return "GroupMe"
        case .subito: return "Subito.it"
        case .vinted: return "Vinted"
        case .ebay: return "eBay"
        case .airbnb: return "Airbnb"
        case .wallapop: return "Wallapop"
        case .claude: return "Claude Duet"
        case .chatgpt: return "ChatGPT"
        case .grok: return "Grok Bot"
        case .muse: return "Muse"
        case .matrix: return "Matrix"
        }
    }

    public var shortLabel: String {
        switch self {
        case .whatsapp: return "WA"
        case .instagram: return "IG"
        case .messenger: return "FB"
        case .telegram: return "TG"
        case .signal: return "SG"
        case .googleMessages: return "SMS"
        case .googleChat: return "GC"
        case .googleVoice: return "GV"
        case .discord: return "DC"
        case .slack: return "SL"
        case .linkedin: return "IN"
        case .x: return "X"
        case .reddit: return "RD"
        case .tumblr: return "TB"
        case .line: return "LN"
        case .viber: return "VB"
        case .snapchat: return "SC"
        case .wechat: return "WC"
        case .groupme: return "GM"
        case .subito: return "SB"
        case .vinted: return "VT"
        case .ebay: return "EB"
        case .airbnb: return "AB"
        case .wallapop: return "WP"
        case .claude: return "CL"
        case .chatgpt: return "GP"
        case .grok: return "GK"
        case .muse: return "MS"
        case .matrix: return "MX"
        }
    }

    /// 24-bit RGB hex color matching the Android Confluo palette.
    public var badgeColorHex: UInt32 {
        switch self {
        case .whatsapp: return 0x25D366
        case .instagram: return 0xE4405F
        case .messenger: return 0x0084FF
        case .telegram: return 0x26A5E4
        case .signal: return 0x3A76F0
        case .googleMessages: return 0x1A73E8
        case .googleChat: return 0x00AC47
        case .googleVoice: return 0x34A853
        case .discord: return 0x5865F2
        case .slack: return 0xE01E5A
        case .linkedin: return 0x0A66C2
        case .x: return 0x1F2328
        case .reddit: return 0xFF4500
        case .tumblr: return 0x001935
        case .line: return 0x06C755
        case .viber: return 0x7360F2
        case .snapchat: return 0xE5C100
        case .wechat: return 0x07C160
        case .groupme: return 0x00AFF0
        case .subito: return 0xF9423A
        case .vinted: return 0x007782
        case .ebay: return 0xE53238
        case .airbnb: return 0xFF5A5F
        case .wallapop: return 0x13C1AC
        case .claude: return 0xD97757
        case .chatgpt: return 0x10A37F
        case .grok: return 0x374151
        case .muse: return 0x2563EB
        case .matrix: return 0x0DBD8B
        }
    }

    public var category: BridgeCategory {
        switch self {
        case .whatsapp, .messenger, .telegram, .signal, .googleMessages, .googleChat, .googleVoice,
             .discord, .slack, .line, .viber, .wechat, .groupme:
            return .messaging
        case .instagram, .linkedin, .x, .reddit, .tumblr, .snapchat:
            return .social
        case .subito, .vinted, .ebay, .airbnb, .wallapop:
            return .marketplace
        case .claude, .chatgpt, .grok, .muse:
            return .ai
        case .matrix:
            return .matrix
        }
    }

    public var botLocalpartPrefixes: [String] {
        switch self {
        case .whatsapp: return ["whatsappbot"]
        case .instagram: return ["instagrambot"]
        case .messenger: return ["facebookbot", "metabot", "messengerbot"]
        case .telegram: return ["telegrambot"]
        case .signal: return ["signalbot"]
        case .googleMessages: return ["gmessagesbot"]
        case .googleChat: return ["googlechatbot", "gchatbot"]
        case .googleVoice: return ["gvoicebot", "googlevoicebot"]
        case .discord: return ["discordbot"]
        case .slack: return ["slackbot"]
        case .linkedin: return ["linkedinbot"]
        case .x: return ["twitterbot", "xbot"]
        case .reddit: return ["redditbot"]
        case .tumblr: return ["tumblrbot"]
        case .line: return ["linebot"]
        case .viber: return ["viberbot"]
        case .snapchat: return ["snapchatbot"]
        case .wechat: return ["wechatbot"]
        case .groupme: return ["groupmebot"]
        case .subito: return ["subitobot"]
        case .vinted: return ["vintedbot"]
        case .ebay: return ["ebaybot"]
        case .airbnb: return ["airbnbbot"]
        case .wallapop: return ["wallapopbot"]
        case .claude: return ["claudebot", "claude", "anthropicbot"]
        case .chatgpt: return ["chatgptbot", "openaibot", "gptbot"]
        case .grok: return ["grokbot", "grok"]
        case .muse: return ["musebot", "muse"]
        case .matrix: return []
        }
    }

    public var userIdMarkers: [String] {
        switch self {
        case .whatsapp: return ["@whatsapp_", "whatsappbot", "whatsapp"]
        case .instagram: return ["@instagram_", "@ig_", "instagrambot", "instagram"]
        case .messenger: return ["@meta_", "@facebook_", "@fb_", "facebookbot", "metabot", "messenger"]
        case .telegram: return ["@telegram_", "telegrambot", "telegram"]
        case .signal: return ["@signal_", "signalbot", "signal"]
        case .googleMessages: return ["@gmessages_", "gmessagesbot", "gmessages"]
        case .googleChat: return ["@googlechat_", "@gchat_", "googlechatbot", "gchatbot"]
        case .googleVoice: return ["@gvoice_", "@googlevoice_", "gvoicebot", "googlevoice"]
        case .discord: return ["@discord_", "discordbot", "discord"]
        case .slack: return ["@slack_", "slackbot", "slack"]
        case .linkedin: return ["@linkedin_", "linkedinbot", "linkedin"]
        case .x: return ["@twitter_", "@x_", "twitterbot", "xbot"]
        case .reddit: return ["@reddit_", "redditbot", "reddit"]
        case .tumblr: return ["@tumblr_", "tumblrbot", "tumblr"]
        case .line: return ["@line_", "linebot"]
        case .viber: return ["@viber_", "viberbot", "viber"]
        case .snapchat: return ["@snapchat_", "snapchatbot", "snapchat"]
        case .wechat: return ["@wechat_", "wechatbot", "wechat"]
        case .groupme: return ["@groupme_", "groupmebot", "groupme"]
        case .subito: return ["@subito_", "subitobot", "subito"]
        case .vinted: return ["@vinted_", "vintedbot", "vinted"]
        case .ebay: return ["@ebay_", "ebaybot", "ebay"]
        case .airbnb: return ["@airbnb_", "airbnbbot", "airbnb"]
        case .wallapop: return ["@wallapop_", "wallapopbot", "wallapop"]
        case .claude: return ["@claude_", "@claudebot", "claudebot", "claude duet", "anthropic"]
        case .chatgpt: return ["@chatgpt", "@openai", "chatgptbot", "chatgpt"]
        case .grok: return ["@grok", "grokbot"]
        case .muse: return ["@muse", "musebot"]
        case .matrix: return []
        }
    }

    /// Marketplace networks that support an in-app web login flow via `BridgeWebViewSheet`.
    public var webLoginURL: URL? {
        switch self {
        case .linkedin: return URL(string: "https://www.linkedin.com/login")
        case .messenger: return URL(string: "https://www.facebook.com/login")
        case .subito: return URL(string: "https://areariservata.subito.it/login")
        case .vinted: return URL(string: "https://www.vinted.it/member/signup/select_type")
        case .ebay: return URL(string: "https://signin.ebay.it/ws/eBayISAPI.dll?SignIn")
        case .airbnb: return URL(string: "https://www.airbnb.it/login")
        case .wallapop: return URL(string: "https://it.wallapop.com/login")
        default: return nil
        }
    }

    /// Primary bot localpart used to open or create a management DM on the user's homeserver.
    public var primaryBotLocalpart: String? {
        botLocalpartPrefixes.first
    }
}

public enum InboxTab: String, CaseIterable, Hashable, Sendable, Identifiable {
    case inbox = "INBOX"
    case unread = "UNREAD"
    case archive = "ARCHIVE"

    public var id: String { rawValue }

    public var label: String {
        switch self {
        case .inbox: return "Inbox"
        case .unread: return "Non lette"
        case .archive: return "Archivio"
        }
    }
}

public struct ChatRoomSummary: Identifiable, Hashable, Codable, Sendable {
    public let id: String
    public var displayName: String
    public var lastMessage: String
    public var lastTimestampMs: Int64
    public var unreadCount: Int
    public var isMarkedUnread: Bool
    public var isEncrypted: Bool
    public var isDirect: Bool
    public var isPinned: Bool
    public var isLowPriority: Bool
    public var network: BridgeNetwork
    public var avatarUrl: String?
    public var isBridgeBotRoom: Bool
    public var memberUserIds: [String]
    public var joinedMembersCount: Int
    public var mergedGroupId: String?
    public var mergedRooms: [ChatRoomSummary]
    public var isWhatsAppStatus: Bool

    public init(
        id: String,
        displayName: String,
        lastMessage: String,
        lastTimestampMs: Int64,
        unreadCount: Int,
        isMarkedUnread: Bool = false,
        isEncrypted: Bool,
        isDirect: Bool,
        isPinned: Bool,
        isLowPriority: Bool,
        network: BridgeNetwork,
        avatarUrl: String? = nil,
        isBridgeBotRoom: Bool,
        memberUserIds: [String] = [],
        joinedMembersCount: Int = 2,
        mergedGroupId: String? = nil,
        mergedRooms: [ChatRoomSummary] = [],
        isWhatsAppStatus: Bool = false
    ) {
        self.id = id
        self.displayName = displayName
        self.lastMessage = lastMessage
        self.lastTimestampMs = lastTimestampMs
        self.unreadCount = unreadCount
        self.isMarkedUnread = isMarkedUnread
        self.isEncrypted = isEncrypted
        self.isDirect = isDirect
        self.isPinned = isPinned
        self.isLowPriority = isLowPriority
        self.network = network
        self.avatarUrl = avatarUrl
        self.isBridgeBotRoom = isBridgeBotRoom
        self.memberUserIds = memberUserIds
        self.joinedMembersCount = joinedMembersCount
        self.mergedGroupId = mergedGroupId
        self.mergedRooms = mergedRooms
        self.isWhatsAppStatus = isWhatsAppStatus
    }

    public var isMerged: Bool {
        mergedGroupId != nil && mergedRooms.count > 1
    }

    /// True for actual conversations (neither a bridge management room nor WhatsApp status broadcast).
    public var isConversation: Bool {
        !isBridgeBotRoom && !isWhatsAppStatus
    }

    public var hasUnread: Bool {
        unreadCount > 0 || isMarkedUnread
    }
}

public enum MessageKind: String, Codable, Hashable, Sendable {
    case text = "TEXT"
    case image = "IMAGE"
    case audio = "AUDIO"
    case video = "VIDEO"
    case file = "FILE"
    case notice = "NOTICE"
    case redacted = "REDACTED"
    case other = "OTHER"
}

public enum SendStatus: String, Codable, Hashable, Sendable {
    case sent = "SENT"
    case sending = "SENDING"
    case failed = "FAILED"
}

public struct ReactionCount: Hashable, Codable, Sendable, Identifiable {
    public var id: String { emoji }
    public let emoji: String
    public let count: Int
    public let reactedByMe: Bool

    public init(emoji: String, count: Int, reactedByMe: Bool) {
        self.emoji = emoji
        self.count = count
        self.reactedByMe = reactedByMe
    }
}

public struct ChatMessage: Identifiable, Hashable, Codable, Sendable {
    public let id: String
    public var eventId: String?
    public let senderId: String
    public var senderName: String
    public var senderAvatarUrl: String?
    public var isOwn: Bool
    public let timestampMs: Int64
    public var body: String
    public var kind: MessageKind
    public var mediaMxcUrl: String?
    public var mimeType: String?
    public var filename: String?
    public var replyToEventId: String?
    public var replyToBody: String?
    public var replyToSender: String?
    public var reactions: [ReactionCount]
    public var sendStatus: SendStatus
    public var isEdited: Bool
    public var roomId: String
    public var network: BridgeNetwork?

    public init(
        id: String,
        eventId: String? = nil,
        senderId: String,
        senderName: String,
        senderAvatarUrl: String? = nil,
        isOwn: Bool,
        timestampMs: Int64,
        body: String,
        kind: MessageKind,
        mediaMxcUrl: String? = nil,
        mimeType: String? = nil,
        filename: String? = nil,
        replyToEventId: String? = nil,
        replyToBody: String? = nil,
        replyToSender: String? = nil,
        reactions: [ReactionCount] = [],
        sendStatus: SendStatus = .sent,
        isEdited: Bool = false,
        roomId: String = "",
        network: BridgeNetwork? = nil
    ) {
        self.id = id
        self.eventId = eventId
        self.senderId = senderId
        self.senderName = senderName
        self.senderAvatarUrl = senderAvatarUrl
        self.isOwn = isOwn
        self.timestampMs = timestampMs
        self.body = body
        self.kind = kind
        self.mediaMxcUrl = mediaMxcUrl
        self.mimeType = mimeType
        self.filename = filename
        self.replyToEventId = replyToEventId
        self.replyToBody = replyToBody
        self.replyToSender = replyToSender
        self.reactions = reactions
        self.sendStatus = sendStatus
        self.isEdited = isEdited
        self.roomId = roomId
        self.network = network
    }
}

public struct BridgeStatus: Identifiable, Hashable, Codable, Sendable {
    public var id: BridgeNetwork { network }
    public let network: BridgeNetwork
    public let botUserId: String
    public let roomId: String?
    public let isConnected: Bool
    public let isWorkInProgress: Bool
    public let isSyncing: Bool
    public let isServerProvisioned: Bool?
    public let summary: String

    /// True when the homeserver confirmed the bridge bot user does not exist yet.
    public var requiresServerActivation: Bool {
        !isConnected && !isWorkInProgress && isServerProvisioned == false
    }

    public init(
        network: BridgeNetwork,
        botUserId: String,
        roomId: String?,
        isConnected: Bool,
        isWorkInProgress: Bool = false,
        isSyncing: Bool = false,
        isServerProvisioned: Bool? = nil,
        summary: String
    ) {
        self.network = network
        self.botUserId = botUserId
        self.roomId = roomId
        self.isConnected = isConnected
        self.isWorkInProgress = isWorkInProgress
        self.isSyncing = isSyncing
        self.isServerProvisioned = isServerProvisioned
        self.summary = summary
    }
}

public struct UserSearchHit: Identifiable, Hashable, Codable, Sendable {
    public var id: String { userId }
    public let userId: String
    public let displayName: String?
    public let avatarUrl: String?

    public init(userId: String, displayName: String? = nil, avatarUrl: String? = nil) {
        self.userId = userId
        self.displayName = displayName
        self.avatarUrl = avatarUrl
    }
}

public enum SyncStatus: String, Codable, Hashable, Sendable {
    case disconnected = "DISCONNECTED"
    case connecting = "CONNECTING"
    case running = "RUNNING"
    case offline = "OFFLINE"
    case error = "ERROR"

    public var label: String {
        switch self {
        case .disconnected: return "Disconnesso"
        case .connecting: return "Connessione..."
        case .running: return "Sincronizzato"
        case .offline: return "Offline"
        case .error: return "Errore sync"
        }
    }
}
