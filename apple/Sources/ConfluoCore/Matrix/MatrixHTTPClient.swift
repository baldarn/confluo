import Foundation

/// Native `URLSession` Matrix Client-Server API v3 client.
public actor MatrixHTTPClient: MatrixSessionProtocol {
    private let session: URLSession
    private var activeCredentials: SessionCredentials?
    private var baseURL: URL?

    public init(session: URLSession = .shared) {
        self.session = session
    }

    public var credentials: SessionCredentials? {
        activeCredentials
    }

    public func restore(credentials: SessionCredentials) async {
        self.activeCredentials = credentials
        self.baseURL = Self.normalizeHomeserverInput(credentials.homeserverURL)
    }

    // MARK: - Discovery & Auth

    public func login(homeserver: String, username: String, password: String) async throws -> SessionCredentials {
        guard let initialURL = Self.normalizeHomeserverInput(homeserver) else {
            throw MatrixError.invalidHomeserver
        }

        let resolvedBase = await discoverHomeserver(from: initialURL) ?? initialURL
        let loginURL = resolvedBase.appendingPathComponent("_matrix/client/v3/login")

        let trimmedUser = username.trimmingCharacters(in: .whitespacesAndNewlines)
        let payload: [String: Any] = [
            "type": "m.login.password",
            "identifier": [
                "type": "m.id.user",
                "user": trimmedUser,
            ],
            "password": password,
            "initial_device_display_name": "Confluo Apple",
        ]

        let data = try await performJSONRequest(url: loginURL, method: "POST", body: payload, authenticated: false)

        guard let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let userId = json["user_id"] as? String,
              let accessToken = json["access_token"] as? String else {
            throw MatrixError.decodingFailed("risposta login incompleta")
        }

        let deviceId = (json["device_id"] as? String) ?? UUID().uuidString
        let creds = SessionCredentials(
            homeserverURL: resolvedBase.absoluteString,
            userId: userId,
            accessToken: accessToken,
            deviceId: deviceId
        )
        self.activeCredentials = creds
        self.baseURL = resolvedBase
        return creds
    }

    public func login(homeserver: String, loginToken: String) async throws -> SessionCredentials {
        guard let initialURL = Self.normalizeHomeserverInput(homeserver) else {
            throw MatrixError.invalidHomeserver
        }

        let resolvedBase = await discoverHomeserver(from: initialURL) ?? initialURL
        let loginURL = resolvedBase.appendingPathComponent("_matrix/client/v3/login")

        let trimmedToken = loginToken.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmedToken.isEmpty else {
            throw MatrixError.unauthorized
        }

        let payload: [String: Any] = [
            "type": "m.login.token",
            "token": trimmedToken,
            "initial_device_display_name": "Confluo Apple",
        ]

        let data = try await performJSONRequest(url: loginURL, method: "POST", body: payload, authenticated: false)

        guard let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let userId = json["user_id"] as? String,
              let accessToken = json["access_token"] as? String else {
            throw MatrixError.decodingFailed("risposta login incompleta")
        }

        let deviceId = (json["device_id"] as? String) ?? UUID().uuidString
        let creds = SessionCredentials(
            homeserverURL: resolvedBase.absoluteString,
            userId: userId,
            accessToken: accessToken,
            deviceId: deviceId
        )
        self.activeCredentials = creds
        self.baseURL = resolvedBase
        return creds
    }

    public func requestLoginToken() async throws -> (token: String, expiresInMs: Int) {
        let (base, _) = try requireSession()
        let url = base.appendingPathComponent("_matrix/client/v1/login/get_token")
        let data = try await performJSONRequest(url: url, method: "POST", body: [:], authenticated: true)
        guard let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let token = (json["login_token"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines),
              !token.isEmpty else {
            throw MatrixError.decodingFailed("login_token mancante")
        }
        let expiresInMs = (json["expires_in_ms"] as? Int) ?? 300_000
        return (token, expiresInMs)
    }

    public func logout() async throws {
        defer {
            self.activeCredentials = nil
            self.baseURL = nil
        }
        guard let baseURL else { return }
        let url = baseURL.appendingPathComponent("_matrix/client/v3/logout")
        _ = try? await performJSONRequest(url: url, method: "POST", body: [:], authenticated: true)
    }

    // MARK: - Sync

    public func sync(since: String?, timeoutMs: Int = 25_000) async throws -> SyncBatch {
        let (base, creds) = try requireSession()
        var components = URLComponents(url: base.appendingPathComponent("_matrix/client/v3/sync"), resolvingAgainstBaseURL: false)
        var items: [URLQueryItem] = [
            URLQueryItem(name: "timeout", value: String(max(0, timeoutMs))),
        ]
        if let since, !since.isEmpty {
            items.append(URLQueryItem(name: "since", value: since))
        } else {
            items.append(URLQueryItem(name: "full_state", value: "false"))
        }
        components?.queryItems = items

        guard let url = components?.url else {
            throw MatrixError.invalidHomeserver
        }

        let data = try await performRequest(
            url: url,
            method: "GET",
            bodyData: nil,
            contentType: nil,
            authenticated: true,
            timeoutInterval: TimeInterval(max(30, timeoutMs / 1000 + 20))
        )
        return try Self.decodeSyncResponse(data, ownUserId: creds.userId)
    }

    // MARK: - Timeline & Messaging

    public func loadMessages(roomId: String, from: String?, limit: Int = 40) async throws -> TimelinePage {
        let (base, creds) = try requireSession()
        let encodedRoom = encodePathSegment(roomId)
        guard var components = URLComponents(
            string: "\(base.absoluteString)/_matrix/client/v3/rooms/\(encodedRoom)/messages"
        ) else {
            throw MatrixError.invalidHomeserver
        }

        var queryItems = [
            URLQueryItem(name: "dir", value: "b"),
            URLQueryItem(name: "limit", value: String(limit)),
        ]
        if let from, !from.isEmpty {
            queryItems.append(URLQueryItem(name: "from", value: from))
        }
        components.queryItems = queryItems

        guard let url = components.url else {
            throw MatrixError.invalidHomeserver
        }

        let data = try await performRequest(url: url, method: "GET", bodyData: nil, contentType: nil, authenticated: true)
        guard let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            throw MatrixError.decodingFailed("impossibile leggere la cronologia")
        }

        let chunk = json["chunk"] as? [[String: Any]] ?? []
        let parsed = Self.parseTimelineEvents(
            chunk,
            roomId: roomId,
            ownUserId: creds.userId,
            memberDisplayNames: [:],
            memberAvatarUrls: [:]
        )
        // `dir=b` returns newest-first; reverse to chronological order.
        let ordered = parsed.messages.reversed()
        let endToken = json["end"] as? String
        return TimelinePage(messages: Array(ordered), prevBatch: endToken)
    }

    public func sendText(
        roomId: String,
        body: String,
        replyToEventId: String?,
        replyToSender: String?,
        replyToBody: String?
    ) async throws -> String {
        let (base, _) = try requireSession()
        let txnId = UUID().uuidString
        let encodedRoom = encodePathSegment(roomId)
        guard let url = URL(
            string: "\(base.absoluteString)/_matrix/client/v3/rooms/\(encodedRoom)/send/m.room.message/\(txnId)"
        ) else {
            throw MatrixError.invalidHomeserver
        }

        var content: [String: Any] = [
            "msgtype": "m.text",
            "body": body,
        ]

        if let replyToEventId, !replyToEventId.isEmpty {
            let quoted = Self.buildReplyFallback(sender: replyToSender ?? "", body: replyToBody ?? "", reply: body)
            content["body"] = quoted
            content["m.relates_to"] = [
                "m.in_reply_to": [
                    "event_id": replyToEventId,
                ],
            ]
        }

        let data = try await performJSONRequest(url: url, method: "PUT", body: content, authenticated: true)
        return try extractEventId(from: data)
    }

    public func editMessage(roomId: String, targetEventId: String, newBody: String) async throws -> String {
        let (base, _) = try requireSession()
        let txnId = UUID().uuidString
        let encodedRoom = encodePathSegment(roomId)
        guard let url = URL(
            string: "\(base.absoluteString)/_matrix/client/v3/rooms/\(encodedRoom)/send/m.room.message/\(txnId)"
        ) else {
            throw MatrixError.invalidHomeserver
        }

        let content: [String: Any] = [
            "msgtype": "m.text",
            "body": "* \(newBody)",
            "m.new_content": [
                "msgtype": "m.text",
                "body": newBody,
            ],
            "m.relates_to": [
                "rel_type": "m.replace",
                "event_id": targetEventId,
            ],
        ]

        let data = try await performJSONRequest(url: url, method: "PUT", body: content, authenticated: true)
        return try extractEventId(from: data)
    }

    public func redactEvent(roomId: String, eventId: String, reason: String?) async throws {
        let (base, _) = try requireSession()
        let txnId = UUID().uuidString
        let encodedRoom = encodePathSegment(roomId)
        let encodedEvent = encodePathSegment(eventId)
        guard let url = URL(
            string: "\(base.absoluteString)/_matrix/client/v3/rooms/\(encodedRoom)/redact/\(encodedEvent)/\(txnId)"
        ) else {
            throw MatrixError.invalidHomeserver
        }

        var body: [String: Any] = [:]
        if let reason, !reason.isEmpty {
            body["reason"] = reason
        }
        _ = try await performJSONRequest(url: url, method: "PUT", body: body, authenticated: true)
    }

    public func sendReaction(roomId: String, targetEventId: String, emoji: String) async throws -> String {
        let (base, _) = try requireSession()
        let txnId = UUID().uuidString
        let encodedRoom = encodePathSegment(roomId)
        guard let url = URL(
            string: "\(base.absoluteString)/_matrix/client/v3/rooms/\(encodedRoom)/send/m.reaction/\(txnId)"
        ) else {
            throw MatrixError.invalidHomeserver
        }

        let content: [String: Any] = [
            "m.relates_to": [
                "rel_type": "m.annotation",
                "event_id": targetEventId,
                "key": emoji,
            ],
        ]
        let data = try await performJSONRequest(url: url, method: "PUT", body: content, authenticated: true)
        return try extractEventId(from: data)
    }

    // MARK: - Media

    public func uploadMedia(data: Data, mimeType: String, filename: String) async throws -> String {
        let (base, _) = try requireSession()
        var components = URLComponents(
            url: base.appendingPathComponent("_matrix/media/v3/upload"),
            resolvingAgainstBaseURL: false
        )
        components?.queryItems = [URLQueryItem(name: "filename", value: filename)]
        guard let url = components?.url else {
            throw MatrixError.invalidHomeserver
        }

        let responseData = try await performRequest(
            url: url,
            method: "POST",
            bodyData: data,
            contentType: mimeType,
            authenticated: true
        )
        guard let json = try? JSONSerialization.jsonObject(with: responseData) as? [String: Any],
              let mxcUrl = json["content_uri"] as? String else {
            throw MatrixError.decodingFailed("risposta upload media mancante")
        }
        return mxcUrl
    }

    public func sendMedia(
        roomId: String,
        mxcUrl: String,
        filename: String,
        mimeType: String,
        kind: MessageKind,
        size: Int
    ) async throws -> String {
        let (base, _) = try requireSession()
        let txnId = UUID().uuidString
        let encodedRoom = encodePathSegment(roomId)
        guard let url = URL(
            string: "\(base.absoluteString)/_matrix/client/v3/rooms/\(encodedRoom)/send/m.room.message/\(txnId)"
        ) else {
            throw MatrixError.invalidHomeserver
        }

        let msgtype: String
        switch kind {
        case .image: msgtype = "m.image"
        case .audio: msgtype = "m.audio"
        case .video: msgtype = "m.video"
        default: msgtype = "m.file"
        }

        let content: [String: Any] = [
            "msgtype": msgtype,
            "body": filename,
            "filename": filename,
            "url": mxcUrl,
            "info": [
                "mimetype": mimeType,
                "size": size,
            ],
        ]

        let data = try await performJSONRequest(url: url, method: "PUT", body: content, authenticated: true)
        return try extractEventId(from: data)
    }

    public func downloadMedia(mxcUrl: String) async throws -> Data {
        let (base, _) = try requireSession()
        guard let (serverName, mediaId) = Self.parseMXC(mxcUrl) else {
            throw MatrixError.invalidMediaURL
        }
        let encodedServer = encodePathSegment(serverName)
        let encodedMedia = encodePathSegment(mediaId)

        // Try authenticated Matrix v1.11 media endpoint first, then fallback to v3.
        if let v1URL = URL(string: "\(base.absoluteString)/_matrix/client/v1/media/download/\(encodedServer)/\(encodedMedia)") {
            do {
                return try await performRequest(url: v1URL, method: "GET", bodyData: nil, contentType: nil, authenticated: true)
            } catch MatrixError.httpError(let code, _) where code == 404 {
                // Fall back to legacy v3 endpoint on older homeservers.
            }
        }

        guard let v3URL = URL(string: "\(base.absoluteString)/_matrix/media/v3/download/\(encodedServer)/\(encodedMedia)") else {
            throw MatrixError.invalidMediaURL
        }
        return try await performRequest(url: v3URL, method: "GET", bodyData: nil, contentType: nil, authenticated: true)
    }

    public func mxcThumbnailURL(mxcUrl: String?, width: Int = 96, height: Int = 96) async -> URL? {
        guard let mxcUrl, let baseURL else { return nil }
        return Self.resolveMXCThumbnailURL(mxcUrl: mxcUrl, homeserverURL: baseURL, width: width, height: height)
    }

    // MARK: - Receipts, Typing, Tags, Directory, Rooms

    public func markRead(roomId: String, eventId: String) async throws {
        let (base, _) = try requireSession()
        let encodedRoom = encodePathSegment(roomId)
        let encodedEvent = encodePathSegment(eventId)
        guard let url = URL(
            string: "\(base.absoluteString)/_matrix/client/v3/rooms/\(encodedRoom)/receipt/m.read/\(encodedEvent)"
        ) else {
            throw MatrixError.invalidHomeserver
        }
        _ = try await performJSONRequest(url: url, method: "POST", body: [:], authenticated: true)
    }

    public func sendTyping(roomId: String, isTyping: Bool, timeoutMs: Int = 15_000) async throws {
        let (base, creds) = try requireSession()
        let encodedRoom = encodePathSegment(roomId)
        let encodedUser = encodePathSegment(creds.userId)
        guard let url = URL(
            string: "\(base.absoluteString)/_matrix/client/v3/rooms/\(encodedRoom)/typing/\(encodedUser)"
        ) else {
            throw MatrixError.invalidHomeserver
        }
        var body: [String: Any] = ["typing": isTyping]
        if isTyping {
            body["timeout"] = timeoutMs
        }
        _ = try await performJSONRequest(url: url, method: "PUT", body: body, authenticated: true)
    }

    public func setRoomTag(roomId: String, tag: String, order: Double? = 0.5) async throws {
        let (base, creds) = try requireSession()
        let encodedUser = encodePathSegment(creds.userId)
        let encodedRoom = encodePathSegment(roomId)
        let encodedTag = encodePathSegment(tag)
        guard let url = URL(
            string: "\(base.absoluteString)/_matrix/client/v3/user/\(encodedUser)/rooms/\(encodedRoom)/tags/\(encodedTag)"
        ) else {
            throw MatrixError.invalidHomeserver
        }
        var body: [String: Any] = [:]
        if let order { body["order"] = order }
        _ = try await performJSONRequest(url: url, method: "PUT", body: body, authenticated: true)
    }

    public func removeRoomTag(roomId: String, tag: String) async throws {
        let (base, creds) = try requireSession()
        let encodedUser = encodePathSegment(creds.userId)
        let encodedRoom = encodePathSegment(roomId)
        let encodedTag = encodePathSegment(tag)
        guard let url = URL(
            string: "\(base.absoluteString)/_matrix/client/v3/user/\(encodedUser)/rooms/\(encodedRoom)/tags/\(encodedTag)"
        ) else {
            throw MatrixError.invalidHomeserver
        }
        _ = try await performRequest(url: url, method: "DELETE", bodyData: nil, contentType: nil, authenticated: true)
    }

    public func searchUsers(query: String, limit: Int = 20) async throws -> [UserSearchHit] {
        let (base, _) = try requireSession()
        let url = base.appendingPathComponent("_matrix/client/v3/user_directory/search")
        let body: [String: Any] = [
            "search_term": query,
            "limit": limit,
        ]
        let data = try await performJSONRequest(url: url, method: "POST", body: body, authenticated: true)
        guard let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let results = json["results"] as? [[String: Any]] else {
            return []
        }
        return results.compactMap { entry in
            guard let userId = entry["user_id"] as? String else { return nil }
            return UserSearchHit(
                userId: userId,
                displayName: entry["display_name"] as? String,
                avatarUrl: entry["avatar_url"] as? String
            )
        }
    }

    public func userExists(userId: String) async -> Bool? {
        guard let creds = activeCredentials,
              let base = URL(string: creds.homeserverUrl.trimmingCharacters(in: CharacterSet(charactersIn: "/"))) else {
            return nil
        }
        let encoded = encodePathSegment(userId)
        guard let url = URL(string: "\(base.absoluteString)/_matrix/client/v3/profile/\(encoded)") else {
            return nil
        }
        var request = URLRequest(url: url)
        request.httpMethod = "GET"
        request.timeoutInterval = 5
        request.setValue("Bearer \(creds.accessToken)", forHTTPHeaderField: "Authorization")
        do {
            let (_, response) = try await session.data(for: request)
            guard let http = response as? HTTPURLResponse else { return nil }
            switch http.statusCode {
            case 200...299:
                return true
            case 404:
                return false
            default:
                return nil
            }
        } catch {
            return nil
        }
    }

    public func createDirectRoom(with userId: String) async throws -> String {
        let (base, _) = try requireSession()
        let url = base.appendingPathComponent("_matrix/client/v3/createRoom")
        let body: [String: Any] = [
            "is_direct": true,
            "invite": [userId],
            "preset": "trusted_private_chat",
        ]
        let data = try await performJSONRequest(url: url, method: "POST", body: body, authenticated: true)
        guard let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let roomId = json["room_id"] as? String else {
            throw MatrixError.decodingFailed("room_id mancante nella creazione stanza")
        }
        return roomId
    }

    public func joinRoom(roomIdOrAlias: String) async throws -> String {
        let (base, _) = try requireSession()
        let encoded = encodePathSegment(roomIdOrAlias)
        guard let url = URL(string: "\(base.absoluteString)/_matrix/client/v3/join/\(encoded)") else {
            throw MatrixError.invalidHomeserver
        }
        let data = try await performJSONRequest(url: url, method: "POST", body: [:], authenticated: true)
        guard let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let roomId = json["room_id"] as? String else {
            return roomIdOrAlias
        }
        return roomId
    }

    public func leaveRoom(roomId: String) async throws {
        let (base, _) = try requireSession()
        let encoded = encodePathSegment(roomId)
        guard let url = URL(string: "\(base.absoluteString)/_matrix/client/v3/rooms/\(encoded)/leave") else {
            throw MatrixError.invalidHomeserver
        }
        _ = try await performJSONRequest(url: url, method: "POST", body: [:], authenticated: true)
    }

    public func forgetRoom(roomId: String) async throws {
        let (base, _) = try requireSession()
        let encoded = encodePathSegment(roomId)
        guard let url = URL(string: "\(base.absoluteString)/_matrix/client/v3/rooms/\(encoded)/forget") else {
            throw MatrixError.invalidHomeserver
        }
        _ = try await performJSONRequest(url: url, method: "POST", body: [:], authenticated: true)
    }

    // MARK: - Pure Static Helpers (Unit-Testable)

    /// Normalizes a user-entered homeserver string (bare domain or full URL) into a clean base URL.
    public static func normalizeHomeserverInput(_ raw: String) -> URL? {
        var trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        if !trimmed.contains("://") {
            trimmed = "https://\(trimmed)"
        }
        while trimmed.hasSuffix("/") {
            trimmed.removeLast()
        }
        guard let url = URL(string: trimmed),
              let scheme = url.scheme?.lowercased(),
              scheme == "https" || scheme == "http",
              let host = url.host,
              !host.isEmpty else {
            return nil
        }
        return url
    }

    /// Parses a `/.well-known/matrix/client` JSON payload and returns the normalized homeserver URL.
    public static func parseWellKnown(_ data: Data) -> URL? {
        guard let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let homeserver = json["m.homeserver"] as? [String: Any],
              let baseURLString = homeserver["base_url"] as? String else {
            return nil
        }
        return normalizeHomeserverInput(baseURLString)
    }

    /// Parses `mxc://server/mediaId` into `(server, mediaId)`.
    public static func parseMXC(_ mxcUrl: String) -> (server: String, mediaId: String)? {
        guard mxcUrl.hasPrefix("mxc://") else { return nil }
        let stripped = String(mxcUrl.dropFirst("mxc://".count))
        let parts = stripped.split(separator: "/", maxSplits: 1)
        guard parts.count == 2, !parts[0].isEmpty, !parts[1].isEmpty else { return nil }
        return (String(parts[0]), String(parts[1]))
    }

    public static func resolveMXCThumbnailURL(
        mxcUrl: String,
        homeserverURL: URL,
        width: Int = 96,
        height: Int = 96
    ) -> URL? {
        guard let (server, mediaId) = parseMXC(mxcUrl) else { return nil }
        let encodedServer = server.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? server
        let encodedMediaId = mediaId.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? mediaId
        var components = URLComponents(
            string: "\(homeserverURL.absoluteString)/_matrix/media/v3/thumbnail/\(encodedServer)/\(encodedMediaId)"
        )
        components?.queryItems = [
            URLQueryItem(name: "width", value: String(width)),
            URLQueryItem(name: "height", value: String(height)),
            URLQueryItem(name: "method", value: "crop"),
        ]
        return components?.url
    }

    /// Decodes a `/_matrix/client/v3/sync` JSON payload into a strongly typed `SyncBatch`.
    public static func decodeSyncResponse(_ data: Data, ownUserId: String) throws -> SyncBatch {
        guard let root = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let nextBatch = root["next_batch"] as? String else {
            throw MatrixError.decodingFailed("next_batch mancante")
        }

        // Parse global account_data for `m.direct`
        var directRoomIds: Set<String> = []
        if let accountData = root["account_data"] as? [String: Any],
           let events = accountData["events"] as? [[String: Any]] {
            for event in events where (event["type"] as? String) == "m.direct" {
                if let content = event["content"] as? [String: Any] {
                    for (_, value) in content {
                        if let ids = value as? [String] {
                            directRoomIds.formUnion(ids)
                        }
                    }
                }
            }
        }

        let roomsObj = root["rooms"] as? [String: Any] ?? [:]
        let joinMap = roomsObj["join"] as? [String: [String: Any]] ?? [:]
        let inviteMap = roomsObj["invite"] as? [String: Any] ?? [:]
        let leaveMap = roomsObj["leave"] as? [String: Any] ?? [:]

        var joinedRooms: [SyncedRoomUpdate] = []
        joinedRooms.reserveCapacity(joinMap.count)

        for (roomId, roomData) in joinMap {
            var name: String?
            var topic: String?
            var canonicalAlias: String?
            var avatarMxcUrl: String?
            var isEncrypted = false
            var isSpace = false
            var memberUserIds: [String] = []
            var memberDisplayNames: [String: String] = [:]
            var memberAvatarUrls: [String: String] = [:]

            let stateEvents = (roomData["state"] as? [String: Any])?["events"] as? [[String: Any]] ?? []
            let timelineObj = roomData["timeline"] as? [String: Any] ?? [:]
            let timelineEvents = timelineObj["events"] as? [[String: Any]] ?? []
            let prevBatch = timelineObj["prev_batch"] as? String

            for event in stateEvents + timelineEvents {
                guard let type = event["type"] as? String else { continue }
                let content = event["content"] as? [String: Any] ?? [:]
                switch type {
                case "m.room.create":
                    if (content["type"] as? String) == "m.space" {
                        isSpace = true
                    }
                case "m.space.child":
                    isSpace = true
                case "m.room.name":
                    if let n = content["name"] as? String, !n.isEmpty {
                        name = n
                    }
                case "m.room.topic":
                    if let t = content["topic"] as? String {
                        topic = t
                    }
                case "m.room.canonical_alias":
                    if let a = content["alias"] as? String {
                        canonicalAlias = a
                    }
                case "m.room.avatar":
                    if let u = content["url"] as? String, !u.isEmpty {
                        avatarMxcUrl = u
                    }
                case "m.room.encryption":
                    isEncrypted = true
                case "m.room.member":
                    if let stateKey = event["state_key"] as? String {
                        let membership = content["membership"] as? String ?? ""
                        if membership == "join" || membership == "invite" {
                            if !memberUserIds.contains(stateKey) {
                                memberUserIds.append(stateKey)
                            }
                            if let dn = content["displayname"] as? String, !dn.isEmpty {
                                memberDisplayNames[stateKey] = dn
                            }
                            if let av = content["avatar_url"] as? String, !av.isEmpty {
                                memberAvatarUrls[stateKey] = av
                            }
                        }
                    }
                default:
                    break
                }
            }

            if isSpace {
                continue
            }

            // Room account_data tags (`m.favourite`, `m.lowpriority`)
            var isPinned: Bool?
            var isLowPriority: Bool?
            if let roomAccountData = roomData["account_data"] as? [String: Any],
               let events = roomAccountData["events"] as? [[String: Any]] {
                for event in events where (event["type"] as? String) == "m.tag" {
                    let tags = (event["content"] as? [String: Any])?["tags"] as? [String: Any] ?? [:]
                    isPinned = tags["m.favourite"] != nil
                    isLowPriority = tags["m.lowpriority"] != nil
                }
            }

            // Ephemeral typing
            var typingUserIds: [String]?
            if let ephemeral = roomData["ephemeral"] as? [String: Any],
               let events = ephemeral["events"] as? [[String: Any]] {
                for event in events where (event["type"] as? String) == "m.typing" {
                    if let ids = (event["content"] as? [String: Any])?["user_ids"] as? [String] {
                        typingUserIds = ids.filter { $0 != ownUserId }
                    }
                }
            }

            // Summary & unread counts
            let summary = roomData["summary"] as? [String: Any] ?? [:]
            let joinedCount = summary["m.joined_member_count"] as? Int
            if let heroes = summary["m.heroes"] as? [String] {
                for hero in heroes where !memberUserIds.contains(hero) {
                    memberUserIds.append(hero)
                }
            }

            let unreadNotifications = roomData["unread_notifications"] as? [String: Any]
            let unreadCount = unreadNotifications?["notification_count"] as? Int

            let parsedTimeline = parseTimelineEvents(
                timelineEvents,
                roomId: roomId,
                ownUserId: ownUserId,
                memberDisplayNames: memberDisplayNames,
                memberAvatarUrls: memberAvatarUrls
            )

            joinedRooms.append(
                SyncedRoomUpdate(
                    roomId: roomId,
                    name: name,
                    topic: topic,
                    canonicalAlias: canonicalAlias,
                    avatarMxcUrl: avatarMxcUrl,
                    isEncrypted: isEncrypted,
                    isPinned: isPinned,
                    isLowPriority: isLowPriority,
                    unreadCount: unreadCount,
                    joinedMemberCount: joinedCount,
                    memberUserIds: memberUserIds,
                    memberDisplayNames: memberDisplayNames,
                    memberAvatarUrls: memberAvatarUrls,
                    typingUserIds: typingUserIds,
                    timelineMessages: parsedTimeline.messages,
                    reactionEvents: parsedTimeline.reactions,
                    editEvents: parsedTimeline.edits,
                    redactedEventIds: parsedTimeline.redactedIds,
                    prevBatch: prevBatch
                )
            )
        }

        let filteredInviteIds: [String] = inviteMap.compactMap { roomId, value in
            guard let inviteDict = value as? [String: Any],
                  let inviteState = inviteDict["invite_state"] as? [String: Any],
                  let events = inviteState["events"] as? [[String: Any]] else {
                return roomId
            }
            let isSpaceInvite = events.contains { ev in
                (ev["type"] as? String) == "m.room.create"
                    && ((ev["content"] as? [String: Any])?["type"] as? String) == "m.space"
            }
            return isSpaceInvite ? nil : roomId
        }

        return SyncBatch(
            nextBatch: nextBatch,
            joinedRooms: joinedRooms,
            invitedRoomIds: filteredInviteIds,
            leftRoomIds: Array(leaveMap.keys),
            directRoomIds: directRoomIds
        )
    }

    private struct ParsedTimeline {
        var messages: [ChatMessage] = []
        var reactions: [ReactionEventUpdate] = []
        var edits: [EditEventUpdate] = []
        var redactedIds: [String] = []
    }

    private static func parseTimelineEvents(
        _ events: [[String: Any]],
        roomId: String,
        ownUserId: String,
        memberDisplayNames: [String: String],
        memberAvatarUrls: [String: String]
    ) -> ParsedTimeline {
        var result = ParsedTimeline()

        for event in events {
            guard let type = event["type"] as? String else { continue }
            let eventId = event["event_id"] as? String ?? UUID().uuidString
            let senderId = event["sender"] as? String ?? ""
            let timestamp = (event["origin_server_ts"] as? NSNumber)?.int64Value ?? 0
            let content = event["content"] as? [String: Any] ?? [:]

            switch type {
            case "m.room.redaction":
                if let redacts = event["redacts"] as? String {
                    result.redactedIds.append(redacts)
                }

            case "m.reaction":
                if let relates = content["m.relates_to"] as? [String: Any],
                   let targetId = relates["event_id"] as? String,
                   let key = relates["key"] as? String {
                    result.reactions.append(
                        ReactionEventUpdate(
                            eventId: eventId,
                            targetEventId: targetId,
                            senderId: senderId,
                            emoji: key
                        )
                    )
                }

            case "m.room.encrypted":
                let senderName = memberDisplayNames[senderId] ?? shortSenderName(senderId)
                result.messages.append(
                    ChatMessage(
                        id: eventId,
                        eventId: eventId,
                        senderId: senderId,
                        senderName: senderName,
                        senderAvatarUrl: memberAvatarUrls[senderId],
                        isOwn: senderId == ownUserId,
                        timestampMs: timestamp,
                        body: "Messaggio cifrato (E2EE)",
                        kind: .other,
                        roomId: roomId
                    )
                )

            case "m.room.message":
                if let relates = content["m.relates_to"] as? [String: Any],
                   (relates["rel_type"] as? String) == "m.replace",
                   let targetEventId = relates["event_id"] as? String {
                    let newContent = content["m.new_content"] as? [String: Any]
                    let newBody = (newContent?["body"] as? String) ?? (content["body"] as? String) ?? ""
                    result.edits.append(EditEventUpdate(targetEventId: targetEventId, newBody: newBody))
                    continue
                }

                let msgtype = content["msgtype"] as? String ?? "m.text"
                let rawBody = content["body"] as? String ?? ""
                let (cleanBody, replySender, replyBody) = stripReplyFallback(rawBody)
                let replyToEventId = ((content["m.relates_to"] as? [String: Any])?["m.in_reply_to"] as? [String: Any])?["event_id"] as? String

                let kind: MessageKind
                switch msgtype {
                case "m.text", "m.emote": kind = .text
                case "m.notice": kind = .notice
                case "m.image": kind = .image
                case "m.audio": kind = .audio
                case "m.video": kind = .video
                case "m.file": kind = .file
                default: kind = .other
                }

                let info = content["info"] as? [String: Any]
                let senderName = memberDisplayNames[senderId] ?? shortSenderName(senderId)
                result.messages.append(
                    ChatMessage(
                        id: eventId,
                        eventId: eventId,
                        senderId: senderId,
                        senderName: senderName,
                        senderAvatarUrl: memberAvatarUrls[senderId],
                        isOwn: senderId == ownUserId,
                        timestampMs: timestamp,
                        body: cleanBody,
                        kind: kind,
                        mediaMxcUrl: content["url"] as? String,
                        mimeType: info?["mimetype"] as? String,
                        filename: (content["filename"] as? String) ?? (kind != .text ? rawBody : nil),
                        replyToEventId: replyToEventId,
                        replyToBody: replyBody,
                        replyToSender: replySender,
                        roomId: roomId
                    )
                )

            default:
                break
            }
        }

        return result
    }

    // MARK: - Private Networking Helpers

    private func discoverHomeserver(from initialURL: URL) async -> URL? {
        guard var components = URLComponents(url: initialURL, resolvingAgainstBaseURL: false) else {
            return nil
        }
        components.path = "/.well-known/matrix/client"
        components.query = nil
        guard let wellKnownURL = components.url else { return nil }

        var request = URLRequest(url: wellKnownURL)
        request.timeoutInterval = 8
        do {
            let (data, response) = try await session.data(for: request)
            guard let http = response as? HTTPURLResponse, (200 ..< 300).contains(http.statusCode) else {
                return nil
            }
            return Self.parseWellKnown(data)
        } catch {
            return nil
        }
    }

    private func requireSession() throws -> (URL, SessionCredentials) {
        guard let creds = activeCredentials, let base = baseURL else {
            throw MatrixError.notAuthenticated
        }
        return (base, creds)
    }

    private func performJSONRequest(
        url: URL,
        method: String,
        body: [String: Any],
        authenticated: Bool
    ) async throws -> Data {
        let data = try JSONSerialization.data(withJSONObject: body)
        return try await performRequest(
            url: url,
            method: method,
            bodyData: data,
            contentType: "application/json",
            authenticated: authenticated
        )
    }

    private func performRequest(
        url: URL,
        method: String,
        bodyData: Data?,
        contentType: String?,
        authenticated: Bool,
        timeoutInterval: TimeInterval = 30
    ) async throws -> Data {
        var request = URLRequest(url: url)
        request.httpMethod = method
        request.timeoutInterval = timeoutInterval
        if let contentType {
            request.setValue(contentType, forHTTPHeaderField: "Content-Type")
        }
        if authenticated {
            guard let token = activeCredentials?.accessToken else {
                throw MatrixError.notAuthenticated
            }
            request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        }
        request.httpBody = bodyData

        let data: Data
        let response: URLResponse
        do {
            (data, response) = try await session.data(for: request)
        } catch {
            throw MatrixError.networkError(error.localizedDescription)
        }

        guard let http = response as? HTTPURLResponse else {
            throw MatrixError.networkError("Risposta HTTP non valida")
        }

        if http.statusCode == 401 {
            throw MatrixError.unauthorized
        }

        guard (200 ..< 300).contains(http.statusCode) else {
            let serverMsg = (try? JSONSerialization.jsonObject(with: data) as? [String: Any])?["error"] as? String ?? ""
            throw MatrixError.httpError(statusCode: http.statusCode, message: serverMsg)
        }

        return data
    }

    private func extractEventId(from data: Data) throws -> String {
        guard let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let eventId = json["event_id"] as? String else {
            throw MatrixError.decodingFailed("event_id mancante")
        }
        return eventId
    }

    private func encodePathSegment(_ raw: String) -> String {
        var allowed = CharacterSet.urlPathAllowed
        allowed.remove(charactersIn: "/:?#[]@!$&'()*+,;=")
        return raw.addingPercentEncoding(withAllowedCharacters: allowed) ?? raw
    }

    private static func shortSenderName(_ userId: String) -> String {
        let stripped = userId.hasPrefix("@") ? String(userId.dropFirst()) : userId
        if let colon = stripped.firstIndex(of: ":") {
            return String(stripped[..<colon])
        }
        return stripped
    }

    private static func buildReplyFallback(sender: String, body: String, reply: String) -> String {
        let quotedLines = body.split(separator: "\n", omittingEmptySubsequences: false).enumerated().map { idx, line in
            idx == 0 ? "> <\(sender)> \(line)" : "> \(line)"
        }
        return quotedLines.joined(separator: "\n") + "\n\n" + reply
    }

    private static func stripReplyFallback(_ body: String) -> (clean: String, sender: String?, quoted: String?) {
        guard body.hasPrefix("> ") else {
            return (body, nil, nil)
        }
        let lines = body.components(separatedBy: "\n")
        var idx = 0
        var quoteLines: [String] = []
        while idx < lines.count, lines[idx].hasPrefix("> ") {
            quoteLines.append(String(lines[idx].dropFirst(2)))
            idx += 1
        }
        while idx < lines.count, lines[idx].isEmpty {
            idx += 1
        }
        let clean = lines[idx...].joined(separator: "\n")
        var sender: String?
        if let first = quoteLines.first, first.hasPrefix("<"), let close = first.firstIndex(of: ">") {
            sender = String(first[first.index(after: first.startIndex)..<close])
            let remainder = first[first.index(after: close)...].trimmingCharacters(in: .whitespaces)
            quoteLines[0] = remainder
        }
        let quoted = quoteLines.joined(separator: "\n").trimmingCharacters(in: .whitespacesAndNewlines)
        return (clean.isEmpty ? body : clean, sender, quoted.isEmpty ? nil : quoted)
    }
}
