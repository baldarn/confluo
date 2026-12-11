import Foundation

public enum MatrixError: Error, LocalizedError, Equatable, Sendable {
    case invalidHomeserver
    case notAuthenticated
    case unauthorized
    case httpError(statusCode: Int, message: String)
    case decodingFailed(String)
    case networkError(String)
    case invalidMediaURL

    public var errorDescription: String? {
        switch self {
        case .invalidHomeserver:
            return "Indirizzo homeserver non valido."
        case .notAuthenticated:
            return "Sessione non autenticata. Effettua di nuovo l'accesso."
        case .unauthorized:
            return "Credenziali non valide o token scaduto."
        case .httpError(let code, let message):
            return message.isEmpty ? "Errore del server (HTTP \(code))." : "\(message) (HTTP \(code))"
        case .decodingFailed(let detail):
            return "Risposta del server non valida: \(detail)"
        case .networkError(let detail):
            return "Errore di rete: \(detail)"
        case .invalidMediaURL:
            return "URL media Matrix non valido."
        }
    }
}

/// Incremental update for a single joined room extracted from `/_matrix/client/v3/sync`.
public struct SyncedRoomUpdate: Hashable, Sendable {
    public let roomId: String
    public let name: String?
    public let topic: String?
    public let canonicalAlias: String?
    public let avatarMxcUrl: String?
    public let isEncrypted: Bool
    public let isPinned: Bool?
    public let isLowPriority: Bool?
    public let unreadCount: Int?
    public let joinedMemberCount: Int?
    public let memberUserIds: [String]
    public let memberDisplayNames: [String: String]
    public let memberAvatarUrls: [String: String]
    public let typingUserIds: [String]?
    public let timelineMessages: [ChatMessage]
    public let reactionEvents: [ReactionEventUpdate]
    public let editEvents: [EditEventUpdate]
    public let redactedEventIds: [String]
    public let prevBatch: String?

    public init(
        roomId: String,
        name: String? = nil,
        topic: String? = nil,
        canonicalAlias: String? = nil,
        avatarMxcUrl: String? = nil,
        isEncrypted: Bool = false,
        isPinned: Bool? = nil,
        isLowPriority: Bool? = nil,
        unreadCount: Int? = nil,
        joinedMemberCount: Int? = nil,
        memberUserIds: [String] = [],
        memberDisplayNames: [String: String] = [:],
        memberAvatarUrls: [String: String] = [:],
        typingUserIds: [String]? = nil,
        timelineMessages: [ChatMessage] = [],
        reactionEvents: [ReactionEventUpdate] = [],
        editEvents: [EditEventUpdate] = [],
        redactedEventIds: [String] = [],
        prevBatch: String? = nil
    ) {
        self.roomId = roomId
        self.name = name
        self.topic = topic
        self.canonicalAlias = canonicalAlias
        self.avatarMxcUrl = avatarMxcUrl
        self.isEncrypted = isEncrypted
        self.isPinned = isPinned
        self.isLowPriority = isLowPriority
        self.unreadCount = unreadCount
        self.joinedMemberCount = joinedMemberCount
        self.memberUserIds = memberUserIds
        self.memberDisplayNames = memberDisplayNames
        self.memberAvatarUrls = memberAvatarUrls
        self.typingUserIds = typingUserIds
        self.timelineMessages = timelineMessages
        self.reactionEvents = reactionEvents
        self.editEvents = editEvents
        self.redactedEventIds = redactedEventIds
        self.prevBatch = prevBatch
    }
}

public struct ReactionEventUpdate: Hashable, Sendable {
    public let eventId: String
    public let targetEventId: String
    public let senderId: String
    public let emoji: String

    public init(eventId: String, targetEventId: String, senderId: String, emoji: String) {
        self.eventId = eventId
        self.targetEventId = targetEventId
        self.senderId = senderId
        self.emoji = emoji
    }
}

public struct EditEventUpdate: Hashable, Sendable {
    public let targetEventId: String
    public let newBody: String

    public init(targetEventId: String, newBody: String) {
        self.targetEventId = targetEventId
        self.newBody = newBody
    }
}

public struct SyncBatch: Hashable, Sendable {
    public let nextBatch: String
    public let joinedRooms: [SyncedRoomUpdate]
    public let invitedRoomIds: [String]
    public let leftRoomIds: [String]
    public let directRoomIds: Set<String>

    public init(
        nextBatch: String,
        joinedRooms: [SyncedRoomUpdate] = [],
        invitedRoomIds: [String] = [],
        leftRoomIds: [String] = [],
        directRoomIds: Set<String> = []
    ) {
        self.nextBatch = nextBatch
        self.joinedRooms = joinedRooms
        self.invitedRoomIds = invitedRoomIds
        self.leftRoomIds = leftRoomIds
        self.directRoomIds = directRoomIds
    }
}

public struct TimelinePage: Hashable, Sendable {
    public let messages: [ChatMessage]
    public let prevBatch: String?

    public init(messages: [ChatMessage], prevBatch: String?) {
        self.messages = messages
        self.prevBatch = prevBatch
    }
}

/// Async/await abstraction over Matrix client operations.
/// Allows swapping the native HTTP client with `matrix-rust-components-swift` (E2EE) without changing UI code.
public protocol MatrixSessionProtocol: Sendable {
    var credentials: SessionCredentials? { get async }

    func restore(credentials: SessionCredentials) async
    func login(homeserver: String, username: String, password: String) async throws -> SessionCredentials
    func login(homeserver: String, loginToken: String) async throws -> SessionCredentials
    func requestLoginToken() async throws -> (token: String, expiresInMs: Int)
    func logout() async throws
    func sync(since: String?, timeoutMs: Int) async throws -> SyncBatch
    func loadMessages(roomId: String, from: String?, limit: Int) async throws -> TimelinePage
    func sendText(
        roomId: String,
        body: String,
        replyToEventId: String?,
        replyToSender: String?,
        replyToBody: String?
    ) async throws -> String
    func editMessage(roomId: String, targetEventId: String, newBody: String) async throws -> String
    func redactEvent(roomId: String, eventId: String, reason: String?) async throws
    func sendReaction(roomId: String, targetEventId: String, emoji: String) async throws -> String
    func uploadMedia(data: Data, mimeType: String, filename: String) async throws -> String
    func sendMedia(
        roomId: String,
        mxcUrl: String,
        filename: String,
        mimeType: String,
        kind: MessageKind,
        size: Int
    ) async throws -> String
    func downloadMedia(mxcUrl: String) async throws -> Data
    func markRead(roomId: String, eventId: String) async throws
    func sendTyping(roomId: String, isTyping: Bool, timeoutMs: Int) async throws
    func setRoomTag(roomId: String, tag: String, order: Double?) async throws
    func removeRoomTag(roomId: String, tag: String) async throws
    func searchUsers(query: String, limit: Int) async throws -> [UserSearchHit]
    func userExists(userId: String) async -> Bool?
    func createDirectRoom(with userId: String) async throws -> String
    func joinRoom(roomIdOrAlias: String) async throws -> String
    func leaveRoom(roomId: String) async throws
    func forgetRoom(roomId: String) async throws
    func mxcThumbnailURL(mxcUrl: String?, width: Int, height: Int) async -> URL?
}

public extension MatrixSessionProtocol {
    func login(homeserver: String, loginToken: String) async throws -> SessionCredentials {
        throw MatrixError.httpError(statusCode: 501, message: "Login con token non supportato")
    }

    func requestLoginToken() async throws -> (token: String, expiresInMs: Int) {
        throw MatrixError.httpError(statusCode: 501, message: "Generazione token QR non supportata")
    }

    func leaveRoom(roomId: String) async throws {}
    func forgetRoom(roomId: String) async throws {}
    func userExists(userId: String) async -> Bool? { nil }
}
