import Foundation
import Observation

/// Central `@Observable` application state for Confluo on iOS and macOS.
@MainActor
@Observable
public final class ConfluoStore {
    // MARK: - Session & Sync

    public var credentials: SessionCredentials?
    public var syncStatus: SyncStatus = .disconnected
    public var isRestoringSession: Bool = false
    public var isLoggingIn: Bool = false
    public var errorMessage: String?

    public var isAuthenticated: Bool {
        credentials != nil
    }

    // MARK: - Inbox & Filters

    public var rooms: [ChatRoomSummary] = []
    public var activeRoomId: String?
    public var selectedTab: InboxTab = .inbox
    public var selectedNetwork: BridgeNetwork?
    public var searchQuery: String = ""

    // MARK: - Chat & Composer

    public var messagesByRoom: [String: [ChatMessage]] = [:]
    public var typingUsersByRoom: [String: [String]] = [:]
    public var isLoadingHistory: Bool = false
    public var replyingTo: ChatMessage?
    public var editingMessage: ChatMessage?

    // MARK: - User Search

    public var userSearchResults: [UserSearchHit] = []
    public var isSearchingUsers: Bool = false

    // MARK: - Preferences

    public var notificationsEnabled: Bool {
        didSet {
            UserDefaults.standard.set(notificationsEnabled, forKey: Self.notificationsKey)
        }
    }

    public var autoTranscribeAudio: Bool {
        didSet {
            UserDefaults.standard.set(autoTranscribeAudio, forKey: Self.autoTranscribeKey)
        }
    }

    public var sttBaseURL: String {
        didSet {
            UserDefaults.standard.set(sttBaseURL, forKey: Self.sttBaseURLKey)
        }
    }

    // MARK: - Voice Transcriptions (STT)

    public var transcriptionsByEventId: [String: String] = [:]
    public var transcribingEventIds: Set<String> = []
    public var transcriptionErrorsByEventId: [String: String] = [:]

    /// Optional callback invoked when a new incoming message arrives during live sync.
    public var onNewIncomingMessage: (@MainActor (ChatRoomSummary, ChatMessage) -> Void)?

    /// Optional callback invoked immediately when a room is opened or marked as read so the
    /// host app can dismiss delivered system notifications for that room without waiting for sync.
    public var onRoomRead: (@MainActor (String) -> Void)?

    // MARK: - Internal State

    private let client: any MatrixSessionProtocol
    private let credentialStore: any CredentialStoreProtocol
    private let sttClient = SttClient()
    private let optimisticReadTracker = OptimisticReadTracker()
    private var syncTask: Task<Void, Never>?
    private var nextBatchToken: String?
    private var directRoomIds: Set<String> = []
    private var prevBatchByRoom: [String: String] = [:]
    private var roomTopics: [String: String] = [:]
    private var roomAliases: [String: String] = [:]
    private var memberNamesByRoom: [String: [String: String]] = [:]
    private var reactionEventIndex: [String: [String: [String: String]]] = [:] // roomId -> targetEventId -> (sender+emoji -> eventId)
    private var ownBridgeGhostIds: Set<String> = []
    private var confirmedOwnCustomGhosts: Set<String> = []

    private static let notificationsKey = "confluo.notifications.enabled"
    private static let autoTranscribeKey = "confluo.stt.autoTranscribe"
    private static let sttBaseURLKey = "confluo.stt.baseURL"

    public init(
        client: any MatrixSessionProtocol = MatrixHTTPClient(),
        credentialStore: any CredentialStoreProtocol = KeychainStore()
    ) {
        self.client = client
        self.credentialStore = credentialStore
        if UserDefaults.standard.object(forKey: Self.notificationsKey) == nil {
            self.notificationsEnabled = true
        } else {
            self.notificationsEnabled = UserDefaults.standard.bool(forKey: Self.notificationsKey)
        }
        self.autoTranscribeAudio = UserDefaults.standard.bool(forKey: Self.autoTranscribeKey)
        self.sttBaseURL = UserDefaults.standard.string(forKey: Self.sttBaseURLKey) ?? ""
    }

    // MARK: - Computed Views

    public var activeRoom: ChatRoomSummary? {
        guard let activeRoomId else { return nil }
        return rooms.first(where: { $0.id == activeRoomId })
    }

    public var activeMessages: [ChatMessage] {
        guard let activeRoomId else { return [] }
        return messagesByRoom[activeRoomId] ?? []
    }

    // MARK: - Voice Transcription (STT)

    public func transcribeAudio(for message: ChatMessage) async {
        guard message.kind == .audio,
              let eventId = message.eventId, !eventId.isEmpty,
              let mxcUrl = message.mediaMxcUrl, !mxcUrl.isEmpty else {
            return
        }
        guard transcriptionsByEventId[eventId] == nil,
              !transcribingEventIds.contains(eventId) else {
            return
        }
        guard let creds = credentials else {
            transcriptionErrorsByEventId[eventId] = "Sessione non attiva"
            return
        }

        transcribingEventIds.insert(eventId)
        transcriptionErrorsByEventId.removeValue(forKey: eventId)
        defer { transcribingEventIds.remove(eventId) }

        let baseURL = SttClient.resolveBaseURL(
            homeserverURL: creds.homeserverURL,
            overrideURL: sttBaseURL
        )
        if let cached = await sttClient.getCached(
            baseURL: baseURL,
            accessToken: creds.accessToken,
            eventId: eventId
        ) {
            transcriptionsByEventId[eventId] = cached
            return
        }

        do {
            let audioData = try await client.downloadMedia(mxcUrl: mxcUrl)
            let text = try await sttClient.transcribe(
                baseURL: baseURL,
                accessToken: creds.accessToken,
                audioData: audioData,
                filename: message.filename ?? message.body,
                mimeType: message.mimeType,
                eventId: eventId
            )
            transcriptionsByEventId[eventId] = text
        } catch {
            transcriptionErrorsByEventId[eventId] = error.localizedDescription
        }
    }

    public var activeTypingUsers: [String] {
        guard let activeRoomId else { return [] }
        let names = memberNamesByRoom[activeRoomId] ?? [:]
        return (typingUsersByRoom[activeRoomId] ?? []).map { names[$0] ?? Self.shortLocalpart($0) }
    }

    public var totalUnreadCount: Int {
        rooms
            .filter { $0.isConversation && !$0.isLowPriority }
            .reduce(0) { partial, room in
                partial + (room.unreadCount > 0 ? room.unreadCount : (room.isMarkedUnread ? 1 : 0))
            }
    }

    public var activeNetworks: [BridgeNetwork] {
        let present = Set(rooms.filter(\.isConversation).map(\.network))
        return BridgeNetwork.filterableNetworks.filter { present.contains($0) }
    }

    public var filteredRooms: [ChatRoomSummary] {
        let query = searchQuery.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let filtered = rooms.filter { room in
            guard room.isConversation else { return false }

            switch selectedTab {
            case .inbox:
                if room.isLowPriority { return false }
            case .unread:
                if room.isLowPriority || !room.hasUnread { return false }
            case .archive:
                if !room.isLowPriority { return false }
            }

            if let selectedNetwork, room.network != selectedNetwork {
                return false
            }

            if !query.isEmpty {
                let matchesName = room.displayName.lowercased().contains(query)
                let matchesMsg = room.lastMessage.lowercased().contains(query)
                let matchesNet = room.network.displayName.lowercased().contains(query)
                if !matchesName && !matchesMsg && !matchesNet {
                    return false
                }
            }
            return true
        }

        return filtered.sorted { lhs, rhs in
            if lhs.isPinned != rhs.isPinned {
                return lhs.isPinned && !rhs.isPinned
            }
            if lhs.lastTimestampMs != rhs.lastTimestampMs {
                return lhs.lastTimestampMs > rhs.lastTimestampMs
            }
            return lhs.displayName.localizedCaseInsensitiveCompare(rhs.displayName) == .orderedAscending
        }
    }

    public var bridgeStatuses: [BridgeStatus] {
        let domain = credentials?.homeserverDomain ?? "matrix.org"
        return BridgeNetwork.allCases
            .filter { $0 != .matrix }
            .map { network in
                let botLocalpart = network.primaryBotLocalpart ?? "\(network.rawValue.lowercased())bot"
                let botUserId = "@\(botLocalpart):\(domain)"
                let botRoom = rooms.first { room in
                    room.isBridgeBotRoom && room.network == network
                }
                let hasBridgedChats = rooms.contains { $0.isConversation && $0.network == network }
                let isConnected = hasBridgedChats || botRoom != nil
                let summary: String
                if hasBridgedChats {
                    let count = rooms.filter { $0.isConversation && $0.network == network }.count
                    summary = count == 1 ? "1 chat attiva" : "\(count) chat attive"
                } else if botRoom != nil {
                    summary = "Bot pronto — invia `login` per collegare"
                } else {
                    summary = "Non configurato"
                }
                return BridgeStatus(
                    network: network,
                    botUserId: botUserId,
                    roomId: botRoom?.id,
                    isConnected: isConnected,
                    summary: summary
                )
            }
    }

    // MARK: - Session Lifecycle

    public func restoreSession() async {
        isRestoringSession = true
        defer { isRestoringSession = false }

        do {
            if let saved = try credentialStore.load() {
                self.credentials = saved
                await client.restore(credentials: saved)
                startSyncLoop()
            }
        } catch {
            self.errorMessage = error.localizedDescription
        }
    }

    public func login(homeserver: String, username: String, password: String) async {
        guard !isLoggingIn else { return }
        isLoggingIn = true
        errorMessage = nil
        defer { isLoggingIn = false }

        do {
            let creds = try await client.login(homeserver: homeserver, username: username, password: password)
            try credentialStore.save(creds)
            self.credentials = creds
            startSyncLoop()
        } catch {
            self.errorMessage = error.localizedDescription
        }
    }

    public func logout() async {
        stopSyncLoop()
        try? await client.logout()
        try? credentialStore.clear()
        credentials = nil
        rooms = []
        activeRoomId = nil
        messagesByRoom = [:]
        typingUsersByRoom = [:]
        prevBatchByRoom = [:]
        roomTopics = [:]
        roomAliases = [:]
        memberNamesByRoom = [:]
        reactionEventIndex = [:]
        ownBridgeGhostIds = []
        confirmedOwnCustomGhosts = []
        optimisticReadTracker.clearAll()
        transcriptionsByEventId = [:]
        transcribingEventIds = []
        transcriptionErrorsByEventId = [:]
        directRoomIds = []
        nextBatchToken = nil
        replyingTo = nil
        editingMessage = nil
        syncStatus = .disconnected
    }

    public func dismissError() {
        errorMessage = nil
    }

    // MARK: - Sync Loop

    public func startSyncLoop() {
        guard syncTask == nil, credentials != nil else { return }
        syncStatus = .connecting

        syncTask = Task { [weak self] in
            guard let self else { return }
            var backoffSeconds: UInt64 = 2

            while !Task.isCancelled {
                do {
                    let isInitial = self.nextBatchToken == nil
                    let batch = try await self.client.sync(
                        since: self.nextBatchToken,
                        timeoutMs: isInitial ? 0 : 25_000
                    )
                    if Task.isCancelled { break }
                    self.applySyncBatch(batch, isInitialSync: isInitial)
                    self.syncStatus = .running
                    backoffSeconds = 2
                } catch is CancellationError {
                    break
                } catch MatrixError.unauthorized {
                    self.syncStatus = .error
                    self.errorMessage = MatrixError.unauthorized.errorDescription
                    break
                } catch {
                    self.syncStatus = .offline
                    try? await Task.sleep(nanoseconds: backoffSeconds * 1_000_000_000)
                    backoffSeconds = min(backoffSeconds * 2, 30)
                }
            }
        }
    }

    public func stopSyncLoop() {
        syncTask?.cancel()
        syncTask = nil
    }

    /// Merges a `SyncBatch` into store state. Exposed as public for deterministic unit testing.
    public func applySyncBatch(_ batch: SyncBatch, isInitialSync: Bool = false) {
        nextBatchToken = batch.nextBatch
        if !batch.directRoomIds.isEmpty {
            directRoomIds.formUnion(batch.directRoomIds)
        }

        if !batch.leftRoomIds.isEmpty {
            let leftSet = Set(batch.leftRoomIds)
            rooms.removeAll { leftSet.contains($0.id) }
            if let activeRoomId, leftSet.contains(activeRoomId) {
                self.activeRoomId = nil
            }
        }

        let ownUserId = credentials?.userId ?? ""

        var pendingNotifications: [(String, ChatMessage)] = []
        for update in batch.joinedRooms {
            if let topic = update.topic {
                roomTopics[update.roomId] = topic
            }
            if let alias = update.canonicalAlias {
                roomAliases[update.roomId] = alias
            }
            if !update.memberDisplayNames.isEmpty {
                var existing = memberNamesByRoom[update.roomId] ?? [:]
                for (uid, name) in update.memberDisplayNames {
                    existing[uid] = name
                }
                memberNamesByRoom[update.roomId] = existing
            }
            if let prevBatch = update.prevBatch, prevBatchByRoom[update.roomId] == nil {
                prevBatchByRoom[update.roomId] = prevBatch
            }
            if let typing = update.typingUserIds {
                typingUsersByRoom[update.roomId] = typing
            }

            // Merge timeline messages
            var roomMessages = messagesByRoom[update.roomId] ?? []
            var newIncoming: [ChatMessage] = []
            for var msg in update.timelineMessages {
                if let knownName = memberNamesByRoom[update.roomId]?[msg.senderId] {
                    msg.senderName = knownName
                }
                if let existingIdx = roomMessages.firstIndex(where: { $0.id == msg.id || ($0.eventId != nil && $0.eventId == msg.eventId) }) {
                    roomMessages[existingIdx] = msg
                } else {
                    roomMessages.append(msg)
                    if !isInitialSync && !msg.isOwn {
                        newIncoming.append(msg)
                    }
                }
            }

            // Apply edits
            for edit in update.editEvents {
                if let idx = roomMessages.firstIndex(where: { $0.eventId == edit.targetEventId || $0.id == edit.targetEventId }) {
                    roomMessages[idx].body = edit.newBody
                    roomMessages[idx].isEdited = true
                }
            }

            // Apply redactions
            for redactedId in update.redactedEventIds {
                if let idx = roomMessages.firstIndex(where: { $0.eventId == redactedId || $0.id == redactedId }) {
                    roomMessages[idx].body = "Messaggio eliminato"
                    roomMessages[idx].kind = .redacted
                }
            }

            // Apply reactions
            for reaction in update.reactionEvents {
                var roomReactionMap = reactionEventIndex[update.roomId] ?? [:]
                var targetMap = roomReactionMap[reaction.targetEventId] ?? [:]
                let key = "\(reaction.senderId)|\(reaction.emoji)"
                targetMap[key] = reaction.eventId
                roomReactionMap[reaction.targetEventId] = targetMap
                reactionEventIndex[update.roomId] = roomReactionMap

                if let idx = roomMessages.firstIndex(where: { $0.eventId == reaction.targetEventId || $0.id == reaction.targetEventId }) {
                    roomMessages[idx].reactions = Self.computeReactionCounts(
                        from: targetMap,
                        ownUserId: ownUserId
                    )
                }
            }

            roomMessages.sort { $0.timestampMs < $1.timestampMs }
            messagesByRoom[update.roomId] = roomMessages

            // Upsert ChatRoomSummary
            let existing = rooms.first(where: { $0.id == update.roomId })
            let mergedMembers = Array(Set((existing?.memberUserIds ?? []) + update.memberUserIds))
            let otherMembers = mergedMembers.filter { $0 != ownUserId }
            let computedName: String
            if let explicitName = update.name, !explicitName.isEmpty {
                computedName = explicitName
            } else if let existingName = existing?.displayName, !existingName.isEmpty, existingName != update.roomId {
                computedName = existingName
            } else if let firstOther = otherMembers.first {
                computedName = memberNamesByRoom[update.roomId]?[firstOther] ?? Self.shortLocalpart(firstOther)
            } else {
                computedName = "Chat senza nome"
            }

            let topic = roomTopics[update.roomId]
            let alias = roomAliases[update.roomId]
            let network = BridgeNetworkDetector.detectNetwork(
                displayName: computedName,
                topic: topic,
                canonicalAlias: alias,
                memberUserIds: mergedMembers
            )
            let isDirect = directRoomIds.contains(update.roomId)
                || existing?.isDirect == true
                || (update.joinedMemberCount ?? mergedMembers.count) <= 2
            let joinedCount = update.joinedMemberCount ?? existing?.joinedMembersCount ?? max(mergedMembers.count, 2)
            let latestMessage = roomMessages.last
            let lastBody = latestMessage?.body ?? existing?.lastMessage ?? ""
            let lastTs = latestMessage?.timestampMs ?? existing?.lastTimestampMs ?? 0

            let isBotRoom = BridgeNetworkDetector.isBridgeBotRoom(
                displayName: computedName,
                memberUserIds: mergedMembers,
                lastMessage: lastBody,
                isDirect: isDirect,
                joinedMembersCount: joinedCount
            )
            let isWAStatus = BridgeNetworkDetector.isWhatsAppStatusRoom(
                rawName: update.name ?? computedName,
                topic: topic,
                canonicalAlias: alias
            )

            let avatarUrl = update.avatarMxcUrl
                ?? existing?.avatarUrl
                ?? otherMembers.first.flatMap { update.memberAvatarUrls[$0] }

            let rawUnread = update.unreadCount ?? existing?.unreadCount ?? 0
            let rawMarkedUnread = existing?.isMarkedUnread ?? false
            // Only query the tracker when /sync actually reports an unread count or local flag;
            // ephemeral-only updates with unreadCount == nil must not evict suppression prematurely.
            let suppressUnread = (update.unreadCount != nil || rawMarkedUnread) &&
                optimisticReadTracker.shouldSuppressUnread(
                    roomId: update.roomId,
                    rawUnreadCount: rawUnread,
                    rawIsMarkedUnread: rawMarkedUnread,
                    lastTimestampMs: lastTs
                )
            let summary = ChatRoomSummary(
                id: update.roomId,
                displayName: computedName,
                lastMessage: lastBody,
                lastTimestampMs: lastTs,
                unreadCount: suppressUnread ? 0 : rawUnread,
                isMarkedUnread: suppressUnread ? false : rawMarkedUnread,
                isEncrypted: update.isEncrypted || (existing?.isEncrypted ?? false),
                isDirect: isDirect,
                isPinned: update.isPinned ?? existing?.isPinned ?? false,
                isLowPriority: update.isLowPriority ?? existing?.isLowPriority ?? false,
                network: network,
                avatarUrl: avatarUrl,
                isBridgeBotRoom: isBotRoom,
                memberUserIds: mergedMembers,
                joinedMembersCount: joinedCount,
                isWhatsAppStatus: isWAStatus
            )

            if let idx = rooms.firstIndex(where: { $0.id == update.roomId }) {
                rooms[idx] = summary
            } else {
                rooms.append(summary)
            }

            if notificationsEnabled, summary.isConversation, summary.id != activeRoomId {
                for incoming in newIncoming {
                    pendingNotifications.append((summary.id, incoming))
                }
            }
        }

        refreshOwnBridgeGhosts()

        for idx in rooms.indices {
            if rooms[idx].unreadCount > 0,
               messagesByRoom[rooms[idx].id]?.last?.isOwn == true {
                rooms[idx].unreadCount = 0
            }
        }

        if !pendingNotifications.isEmpty {
            let domain = credentials?.homeserverDomain ?? ""
            for (roomId, incoming) in pendingNotifications {
                let isOwnGhost = ownBridgeGhostIds.contains(incoming.senderId) ||
                    BridgeNetworkDetector.isOwnCustomBridgeGhost(
                        incoming.senderId,
                        displayName: incoming.senderName,
                        homeserverDomain: domain
                    )
                if !isOwnGhost, let summary = rooms.first(where: { $0.id == roomId }) {
                    onNewIncomingMessage?(summary, incoming)
                }
            }
        }
    }

    private func refreshOwnBridgeGhosts() {
        guard let credentials else { return }
        let domain = credentials.homeserverDomain
        guard !domain.isEmpty else { return }
        let ownUserId = credentials.userId

        for msgs in messagesByRoom.values {
            for msg in msgs where BridgeNetworkDetector.isOwnCustomBridgeGhost(
                msg.senderId,
                displayName: msg.senderName,
                homeserverDomain: domain
            ) {
                confirmedOwnCustomGhosts.insert(msg.senderId)
            }
        }

        var dmGhostsByNetwork: [BridgeNetwork: [Set<String>]] = [:]
        for room in rooms {
            guard (2...4).contains(room.joinedMembersCount) else { continue }
            var candidates = Set(room.memberUserIds)
            if let msgs = messagesByRoom[room.id] {
                for msg in msgs {
                    candidates.insert(msg.senderId)
                }
            }
            let nonBot = candidates.filter { uid in
                let withoutAt = uid.hasPrefix("@") ? String(uid.dropFirst()) : uid
                let localpart = withoutAt.split(separator: ":", maxSplits: 1).first.map(String.init)?.lowercased() ?? ""
                return uid != ownUserId &&
                    !BridgeNetworkDetector.isBridgeBotUserId(uid, homeserverDomain: domain) &&
                    localpart != "subito_subito"
            }
            guard (1...2).contains(nonBot.count) else { continue }
            var ghostsByNet: [BridgeNetwork: Set<String>] = [:]
            for uid in nonBot {
                if let net = BridgeNetworkDetector.detectBridgeGhostNetwork(uid, homeserverDomain: domain) {
                    ghostsByNet[net, default: []].insert(uid)
                }
            }
            for (net, ghosts) in ghostsByNet {
                dmGhostsByNetwork[net, default: []].append(ghosts)
            }
        }

        var detected = BridgeNetworkDetector.findOwnBridgeGhostIds(dmGhostsByNetwork)
        detected.formUnion(confirmedOwnCustomGhosts)
        ownBridgeGhostIds = detected

        for (roomId, var msgs) in messagesByRoom {
            var changed = false
            for idx in msgs.indices {
                if !msgs[idx].isOwn && (
                    ownBridgeGhostIds.contains(msgs[idx].senderId) ||
                    BridgeNetworkDetector.isOwnCustomBridgeGhost(
                        msgs[idx].senderId,
                        displayName: msgs[idx].senderName,
                        homeserverDomain: domain
                    )
                ) {
                    msgs[idx].isOwn = true
                    changed = true
                }
            }
            if changed {
                messagesByRoom[roomId] = msgs
            }
        }
    }

    // MARK: - Room Selection & History

    public func selectRoom(_ roomId: String?) {
        activeRoomId = roomId
        replyingTo = nil
        editingMessage = nil
        guard let roomId else { return }

        if let idx = rooms.firstIndex(where: { $0.id == roomId }) {
            optimisticReadTracker.markRead(
                roomId: roomId,
                lastTimestampMs: rooms[idx].lastTimestampMs,
                unreadCount: rooms[idx].unreadCount
            )
            rooms[idx].unreadCount = 0
            rooms[idx].isMarkedUnread = false
        }
        onRoomRead?(roomId)

        if let latestEventId = messagesByRoom[roomId]?.last?.eventId {
            Task {
                try? await client.markRead(roomId: roomId, eventId: latestEventId)
            }
        }

        if (messagesByRoom[roomId]?.count ?? 0) < 15 {
            Task {
                await loadMoreMessages(for: roomId)
            }
        }
    }

    public func loadMoreMessages(for roomId: String) async {
        guard !isLoadingHistory else { return }
        isLoadingHistory = true
        defer { isLoadingHistory = false }

        do {
            let page = try await client.loadMessages(roomId: roomId, from: prevBatchByRoom[roomId], limit: 40)
            if let nextPrev = page.prevBatch {
                prevBatchByRoom[roomId] = nextPrev
            }
            var existing = messagesByRoom[roomId] ?? []
            let existingIds = Set(existing.map(\.id))
            let additions = page.messages.filter { !existingIds.contains($0.id) }
            existing.append(contentsOf: additions)
            existing.sort { $0.timestampMs < $1.timestampMs }
            messagesByRoom[roomId] = existing
            refreshOwnBridgeGhosts()
        } catch {
            errorMessage = error.localizedDescription
        }
    }

    // MARK: - Messaging Actions

    public func sendMessage(_ rawText: String, in roomId: String) async {
        let text = rawText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty else { return }

        if let editing = editingMessage, let targetEventId = editing.eventId {
            editingMessage = nil
            do {
                _ = try await client.editMessage(roomId: roomId, targetEventId: targetEventId, newBody: text)
                if var list = messagesByRoom[roomId],
                   let idx = list.firstIndex(where: { $0.id == editing.id }) {
                    list[idx].body = text
                    list[idx].isEdited = true
                    messagesByRoom[roomId] = list
                }
            } catch {
                errorMessage = error.localizedDescription
            }
            return
        }

        let replyTarget = replyingTo
        replyingTo = nil

        let localId = "local-\(UUID().uuidString)"
        let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
        let ownId = credentials?.userId ?? "@me:matrix.org"

        let optimistic = ChatMessage(
            id: localId,
            eventId: nil,
            senderId: ownId,
            senderName: "Tu",
            isOwn: true,
            timestampMs: nowMs,
            body: text,
            kind: .text,
            replyToEventId: replyTarget?.eventId,
            replyToBody: replyTarget?.body,
            replyToSender: replyTarget?.senderName,
            sendStatus: .sending,
            roomId: roomId
        )

        var list = messagesByRoom[roomId] ?? []
        list.append(optimistic)
        messagesByRoom[roomId] = list

        do {
            let eventId = try await client.sendText(
                roomId: roomId,
                body: text,
                replyToEventId: replyTarget?.eventId,
                replyToSender: replyTarget?.senderName,
                replyToBody: replyTarget?.body
            )
            if var updated = messagesByRoom[roomId],
               let idx = updated.firstIndex(where: { $0.id == localId }) {
                updated[idx].eventId = eventId
                updated[idx].sendStatus = .sent
                messagesByRoom[roomId] = updated
            }
            if let roomIdx = rooms.firstIndex(where: { $0.id == roomId }) {
                rooms[roomIdx].lastMessage = text
                rooms[roomIdx].lastTimestampMs = nowMs
            }
        } catch {
            if var updated = messagesByRoom[roomId],
               let idx = updated.firstIndex(where: { $0.id == localId }) {
                updated[idx].sendStatus = .failed
                messagesByRoom[roomId] = updated
            }
            errorMessage = error.localizedDescription
        }
    }

    public func sendAttachment(
        data: Data,
        filename: String,
        mimeType: String,
        kind: MessageKind,
        in roomId: String
    ) async {
        do {
            let mxcUrl = try await client.uploadMedia(data: data, mimeType: mimeType, filename: filename)
            let eventId = try await client.sendMedia(
                roomId: roomId,
                mxcUrl: mxcUrl,
                filename: filename,
                mimeType: mimeType,
                kind: kind,
                size: data.count
            )
            let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
            let ownId = credentials?.userId ?? "@me:matrix.org"
            let msg = ChatMessage(
                id: eventId,
                eventId: eventId,
                senderId: ownId,
                senderName: "Tu",
                isOwn: true,
                timestampMs: nowMs,
                body: filename,
                kind: kind,
                mediaMxcUrl: mxcUrl,
                mimeType: mimeType,
                filename: filename,
                sendStatus: .sent,
                roomId: roomId
            )
            var list = messagesByRoom[roomId] ?? []
            list.append(msg)
            messagesByRoom[roomId] = list
        } catch {
            errorMessage = error.localizedDescription
        }
    }

    /// Downloads a Matrix `mxc://` attachment once and caches it locally in a temporary media directory.
    public func downloadMediaCached(
        mxcUrl: String,
        filename: String? = nil,
        mimeType: String? = nil
    ) async throws -> URL {
        let cacheDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("confluo-media", isDirectory: true)
        try FileManager.default.createDirectory(at: cacheDir, withIntermediateDirectories: true)

        let stripped = mxcUrl.hasPrefix("mxc://") ? String(mxcUrl.dropFirst(6)) : mxcUrl
        let safeKey = String(stripped.map { $0.isASCII && ($0.isLetter || $0.isNumber) ? $0 : "_" })
        let ext = Self.mediaFileExtension(filename: filename, mimeType: mimeType)
        let targetURL = cacheDir.appendingPathComponent("\(safeKey).\(ext)")

        if FileManager.default.fileExists(atPath: targetURL.path) {
            return targetURL
        }

        let data = try await client.downloadMedia(mxcUrl: mxcUrl)
        try data.write(to: targetURL, options: .atomic)
        return targetURL
    }

    private static func mediaFileExtension(filename: String?, mimeType: String?) -> String {
        if let filename {
            let ext = (filename as NSString).pathExtension.lowercased()
            if !ext.isEmpty && ext.count <= 6 && ext.allSatisfy({ $0.isASCII && ($0.isLetter || $0.isNumber) }) {
                return ext
            }
        }
        switch mimeType?.lowercased() ?? "" {
        case "image/png": return "png"
        case "image/jpeg": return "jpg"
        case "image/webp": return "webp"
        case "image/gif": return "gif"
        case "video/mp4": return "mp4"
        case "video/quicktime": return "mov"
        case "video/webm": return "webm"
        case "audio/mpeg": return "mp3"
        case "audio/ogg", "audio/opus": return "ogg"
        case "audio/wav": return "wav"
        case "audio/mp4": return "m4a"
        case "application/pdf": return "pdf"
        default: return "bin"
        }
    }

    public func toggleReaction(_ emoji: String, on message: ChatMessage, in roomId: String) async {
        guard let targetEventId = message.eventId else { return }
        let ownId = credentials?.userId ?? ""
        let key = "\(ownId)|\(emoji)"
        if let existingReactionEventId = reactionEventIndex[roomId]?[targetEventId]?[key] {
            do {
                try await client.redactEvent(roomId: roomId, eventId: existingReactionEventId, reason: nil)
                reactionEventIndex[roomId]?[targetEventId]?[key] = nil
                updateReactions(roomId: roomId, targetEventId: targetEventId, ownUserId: ownId)
            } catch {
                errorMessage = error.localizedDescription
            }
        } else {
            do {
                let reactionEventId = try await client.sendReaction(roomId: roomId, targetEventId: targetEventId, emoji: emoji)
                var roomMap = reactionEventIndex[roomId] ?? [:]
                var targetMap = roomMap[targetEventId] ?? [:]
                targetMap[key] = reactionEventId
                roomMap[targetEventId] = targetMap
                reactionEventIndex[roomId] = roomMap
                updateReactions(roomId: roomId, targetEventId: targetEventId, ownUserId: ownId)
            } catch {
                errorMessage = error.localizedDescription
            }
        }
    }

    public func redactMessage(_ message: ChatMessage, in roomId: String) async {
        guard let eventId = message.eventId else { return }
        do {
            try await client.redactEvent(roomId: roomId, eventId: eventId, reason: nil)
            if var list = messagesByRoom[roomId],
               let idx = list.firstIndex(where: { $0.id == message.id }) {
                list[idx].body = "Messaggio eliminato"
                list[idx].kind = .redacted
                messagesByRoom[roomId] = list
            }
        } catch {
            errorMessage = error.localizedDescription
        }
    }

    public func sendTyping(isTyping: Bool, in roomId: String) {
        Task {
            try? await client.sendTyping(roomId: roomId, isTyping: isTyping, timeoutMs: 12_000)
        }
    }

    // MARK: - Room Actions (Pin / Archive / Unread)

    public func togglePin(roomId: String) async {
        guard let idx = rooms.firstIndex(where: { $0.id == roomId }) else { return }
        let nextState = !rooms[idx].isPinned
        rooms[idx].isPinned = nextState
        do {
            if nextState {
                try await client.setRoomTag(roomId: roomId, tag: "m.favourite", order: 0.5)
            } else {
                try await client.removeRoomTag(roomId: roomId, tag: "m.favourite")
            }
        } catch {
            rooms[idx].isPinned = !nextState
            errorMessage = error.localizedDescription
        }
    }

    public func toggleArchive(roomId: String) async {
        guard let idx = rooms.firstIndex(where: { $0.id == roomId }) else { return }
        let nextState = !rooms[idx].isLowPriority
        rooms[idx].isLowPriority = nextState
        do {
            if nextState {
                try await client.setRoomTag(roomId: roomId, tag: "m.lowpriority", order: 0.5)
            } else {
                try await client.removeRoomTag(roomId: roomId, tag: "m.lowpriority")
            }
        } catch {
            rooms[idx].isLowPriority = !nextState
            errorMessage = error.localizedDescription
        }
    }

    public func toggleMarkUnread(roomId: String) {
        guard let idx = rooms.firstIndex(where: { $0.id == roomId }) else { return }
        if rooms[idx].hasUnread {
            optimisticReadTracker.markRead(
                roomId: roomId,
                lastTimestampMs: rooms[idx].lastTimestampMs,
                unreadCount: rooms[idx].unreadCount
            )
            rooms[idx].unreadCount = 0
            rooms[idx].isMarkedUnread = false
            onRoomRead?(roomId)
            if let latestEventId = messagesByRoom[roomId]?.last?.eventId {
                Task {
                    try? await client.markRead(roomId: roomId, eventId: latestEventId)
                }
            }
        } else {
            optimisticReadTracker.clear(roomId: roomId)
            rooms[idx].isMarkedUnread = true
        }
    }

    // MARK: - Bridges & New Chat

    public func openBridgeBotChat(for network: BridgeNetwork) async -> String? {
        if let existing = rooms.first(where: { $0.isBridgeBotRoom && $0.network == network }) {
            selectRoom(existing.id)
            return existing.id
        }
        guard let domain = credentials?.homeserverDomain,
              let botLocalpart = network.primaryBotLocalpart else {
            return nil
        }
        let botUserId = "@\(botLocalpart):\(domain)"
        do {
            let roomId = try await client.createDirectRoom(with: botUserId)
            let summary = ChatRoomSummary(
                id: roomId,
                displayName: "\(network.displayName) Bridge Bot",
                lastMessage: "Invia `help` o `login` per iniziare",
                lastTimestampMs: Int64(Date().timeIntervalSince1970 * 1000),
                unreadCount: 0,
                isEncrypted: false,
                isDirect: true,
                isPinned: false,
                isLowPriority: false,
                network: network,
                isBridgeBotRoom: true,
                memberUserIds: [botUserId]
            )
            rooms.append(summary)
            selectRoom(roomId)
            return roomId
        } catch {
            errorMessage = error.localizedDescription
            return nil
        }
    }

    public func searchUsers(query: String) async {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else {
            userSearchResults = []
            return
        }
        isSearchingUsers = true
        defer { isSearchingUsers = false }
        do {
            userSearchResults = try await client.searchUsers(query: trimmed, limit: 20)
        } catch {
            errorMessage = error.localizedDescription
        }
    }

    public func startDirectChat(with userId: String) async -> String? {
        do {
            let roomId = try await client.createDirectRoom(with: userId)
            if !rooms.contains(where: { $0.id == roomId }) {
                let summary = ChatRoomSummary(
                    id: roomId,
                    displayName: Self.shortLocalpart(userId),
                    lastMessage: "",
                    lastTimestampMs: Int64(Date().timeIntervalSince1970 * 1000),
                    unreadCount: 0,
                    isEncrypted: false,
                    isDirect: true,
                    isPinned: false,
                    isLowPriority: false,
                    network: BridgeNetworkDetector.detectNetwork(
                        displayName: nil,
                        topic: nil,
                        canonicalAlias: nil,
                        memberUserIds: [userId]
                    ),
                    isBridgeBotRoom: false,
                    memberUserIds: [userId]
                )
                rooms.append(summary)
            }
            selectRoom(roomId)
            return roomId
        } catch {
            errorMessage = error.localizedDescription
            return nil
        }
    }

    public func thumbnailURL(for mxcUrl: String?, size: Int = 96) async -> URL? {
        await client.mxcThumbnailURL(mxcUrl: mxcUrl, width: size, height: size)
    }

    // MARK: - Helpers

    private func updateReactions(roomId: String, targetEventId: String, ownUserId: String) {
        let targetMap = reactionEventIndex[roomId]?[targetEventId] ?? [:]
        if var list = messagesByRoom[roomId],
           let idx = list.firstIndex(where: { $0.eventId == targetEventId || $0.id == targetEventId }) {
            list[idx].reactions = Self.computeReactionCounts(from: targetMap, ownUserId: ownUserId)
            messagesByRoom[roomId] = list
        }
    }

    private static func computeReactionCounts(
        from targetMap: [String: String],
        ownUserId: String
    ) -> [ReactionCount] {
        var counts: [String: (Int, Bool)] = [:]
        for compositeKey in targetMap.keys {
            let parts = compositeKey.split(separator: "|", maxSplits: 1)
            guard parts.count == 2 else { continue }
            let sender = String(parts[0])
            let emoji = String(parts[1])
            let current = counts[emoji] ?? (0, false)
            counts[emoji] = (current.0 + 1, current.1 || sender == ownUserId)
        }
        return counts
            .map { ReactionCount(emoji: $0.key, count: $0.value.0, reactedByMe: $0.value.1) }
            .sorted { $0.count > $1.count }
    }

    private static func shortLocalpart(_ userId: String) -> String {
        let stripped = userId.hasPrefix("@") ? String(userId.dropFirst()) : userId
        if let colon = stripped.firstIndex(of: ":") {
            return String(stripped[..<colon])
        }
        return stripped
    }
}
