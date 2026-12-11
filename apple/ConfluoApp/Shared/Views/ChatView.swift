import AVFoundation
import AVKit
import ConfluoCore
import SwiftUI
import UniformTypeIdentifiers
#if os(iOS)
import UIKit
#elseif os(macOS)
import AppKit
#endif

/// Full-featured conversation view with Markdown bubbles, replies, edits, reactions, attachments, and bridge bot quick commands.
public struct ChatView: View {
    @Bindable var store: ConfluoStore
    let room: ChatRoomSummary

    @State private var draftText: String = ""
    @State private var showFileImporter: Bool = false
    @State private var isDropTargeted: Bool = false
    #if os(macOS)
    @State private var macPasteMonitor: Any?
    #endif

    private let quickReactions = ["👍", "❤️", "😂", "🔥", "👀"]
    private let bridgeQuickCommands = ["help", "login", "login-qr", "list-logins", "ping"]

    public init(store: ConfluoStore, room: ChatRoomSummary) {
        self.store = store
        self.room = room
    }

    private var messages: [ChatMessage] {
        store.messagesByRoom[room.id] ?? []
    }

    private var typingUsers: [String] {
        store.typingUsersByRoom[room.id] ?? []
    }

    public var body: some View {
        VStack(spacing: 0) {
            chatHeader

            Divider()
                .overlay(ConfluoColors.divider)

            if room.isBridgeBotRoom {
                bridgeCommandStrip
            }

            messagesTimeline

            if let error = store.errorMessage {
                ConfluoErrorBanner(message: error) {
                    store.dismissError()
                }
                .padding(.horizontal, 14)
                .padding(.bottom, 6)
            }

            composerBar
        }
        .background(ConfluoColors.background)
        .overlay {
            if isDropTargeted {
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .strokeBorder(ConfluoColors.primary, style: StrokeStyle(lineWidth: 2.5, dash: [8, 5]))
                    .background(ConfluoColors.primary.opacity(0.08))
                    .overlay {
                        VStack(spacing: 8) {
                            Image(systemName: "arrow.down.doc.fill")
                                .font(.largeTitle)
                                .foregroundStyle(ConfluoColors.primaryBright)
                            Text("Rilascia per inviare allegato")
                                .font(.headline)
                                .foregroundStyle(ConfluoColors.textPrimary)
                        }
                    }
                    .padding(10)
            }
        }
        .dropDestination(for: URL.self) { urls, _ in
            guard let url = urls.first else { return false }
            handleImportedURL(url)
            return true
        } isTargeted: { targeted in
            isDropTargeted = targeted
        }
        .fileImporter(
            isPresented: $showFileImporter,
            allowedContentTypes: [.image, .audio, .movie, .pdf, .data],
            allowsMultipleSelection: false
        ) { result in
            if case .success(let urls) = result, let url = urls.first {
                handleImportedURL(url)
            }
        }
        .onChange(of: store.editingMessage) { _, editing in
            if let editing {
                draftText = editing.body
            }
        }
        #if os(macOS)
        .onAppear {
            installMacPasteMonitor()
        }
        .onDisappear {
            removeMacPasteMonitor()
        }
        #endif
    }

    private var chatHeader: some View {
        HStack(spacing: 12) {
            ConfluoAvatarView(
                displayName: room.displayName,
                network: room.network,
                size: 40,
                showNetworkBadge: true
            )

            VStack(alignment: .leading, spacing: 2) {
                HStack(spacing: 6) {
                    Text(room.displayName)
                        .font(.headline.weight(.semibold))
                        .foregroundStyle(ConfluoColors.textPrimary)
                        .lineLimit(1)

                    if room.isEncrypted {
                        Image(systemName: "lock.fill")
                            .font(.caption2)
                            .foregroundStyle(ConfluoColors.success)
                            .help("Stanza cifrata end-to-end")
                    }
                }

                if !typingUsers.isEmpty {
                    Text("Sta scrivendo...")
                        .font(.caption)
                        .foregroundStyle(ConfluoColors.primaryBright)
                } else {
                    HStack(spacing: 6) {
                        Text(room.network.displayName)
                            .font(.caption.weight(.medium))
                            .foregroundStyle(room.network.badgeColor)
                        if !room.isDirect && room.joinedMembersCount > 2 {
                            Text("· \(room.joinedMembersCount) membri")
                                .font(.caption)
                                .foregroundStyle(ConfluoColors.textSecondary)
                        }
                    }
                }
            }

            Spacer()

            SyncStatusPill(status: store.syncStatus)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 10)
        .background(ConfluoColors.surface)
    }

    private var bridgeCommandStrip: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                Label("Comandi rapidi:", systemImage: "terminal.fill")
                    .font(.caption2.weight(.semibold))
                    .foregroundStyle(ConfluoColors.textSecondary)

                ForEach(bridgeQuickCommands, id: \.self) { cmd in
                    Button {
                        Task { await store.sendMessage(cmd, in: room.id) }
                    } label: {
                        Text(cmd)
                            .font(.caption.monospaced().weight(.semibold))
                            .foregroundStyle(ConfluoColors.primaryBright)
                            .padding(.horizontal, 10)
                            .padding(.vertical, 5)
                            .background(
                                Capsule(style: .continuous)
                                    .fill(ConfluoColors.primaryContainer.opacity(0.85))
                                    .overlay(
                                        Capsule(style: .continuous)
                                            .strokeBorder(ConfluoColors.primary.opacity(0.45), lineWidth: 1)
                                    )
                            )
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 8)
        }
        .background(ConfluoColors.surface.opacity(0.75))
    }

    private var messagesTimeline: some View {
        ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(spacing: 10) {
                    Button {
                        Task { await store.loadMoreMessages(for: room.id) }
                    } label: {
                        HStack(spacing: 6) {
                            if store.isLoadingHistory {
                                ProgressView()
                                    .controlSize(.mini)
                                    .tint(ConfluoColors.primaryBright)
                            }
                            Text(store.isLoadingHistory ? "Caricamento..." : "Carica messaggi precedenti")
                                .font(.caption.weight(.medium))
                                .foregroundStyle(ConfluoColors.textSecondary)
                        }
                        .padding(.horizontal, 14)
                        .padding(.vertical, 7)
                        .background(ConfluoColors.surfaceElevated, in: Capsule())
                    }
                    .buttonStyle(.plain)
                    .padding(.top, 8)
                    .disabled(store.isLoadingHistory)

                    ForEach(messages) { message in
                        MessageBubbleRow(
                            message: message,
                            showSenderName: !room.isDirect && !message.isOwn,
                            quickReactions: quickReactions,
                            onReply: {
                                store.editingMessage = nil
                                store.replyingTo = message
                            },
                            onEdit: {
                                store.replyingTo = nil
                                store.editingMessage = message
                            },
                            onDelete: {
                                Task { await store.redactMessage(message, in: room.id) }
                            },
                            onReact: { emoji in
                                Task { await store.toggleReaction(emoji, on: message, in: room.id) }
                            },
                            onDownloadMedia: { mxcUrl, filename, mimeType in
                                try await store.downloadMediaCached(
                                    mxcUrl: mxcUrl,
                                    filename: filename,
                                    mimeType: mimeType
                                )
                            }
                        )
                        .id(message.id)
                    }
                }
                .padding(.horizontal, 14)
                .padding(.bottom, 14)
            }
            .onChange(of: messages.last?.id) { _, lastId in
                guard let lastId else { return }
                withAnimation(.easeOut(duration: 0.2)) {
                    proxy.scrollTo(lastId, anchor: .bottom)
                }
            }
            .onAppear {
                if let lastId = messages.last?.id {
                    proxy.scrollTo(lastId, anchor: .bottom)
                }
            }
        }
    }

    private var composerBar: some View {
        VStack(spacing: 6) {
            if let replying = store.replyingTo {
                composerContextBanner(
                    icon: "arrowshape.turn.up.left.fill",
                    title: "Risposta a \(replying.senderName)",
                    preview: replying.body
                ) {
                    store.replyingTo = nil
                }
            } else if let editing = store.editingMessage {
                composerContextBanner(
                    icon: "pencil",
                    title: "Modifica messaggio",
                    preview: editing.body
                ) {
                    store.editingMessage = nil
                    draftText = ""
                }
            }

            HStack(alignment: .bottom, spacing: 10) {
                Button {
                    showFileImporter = true
                } label: {
                    Image(systemName: "plus.circle.fill")
                        .font(.system(size: 24))
                        .foregroundStyle(ConfluoColors.textSecondary)
                }
                .buttonStyle(.plain)
                .padding(.bottom, 6)
                .help("Allega file o immagine")

                #if os(iOS)
                Button {
                    pasteFromIOSPasteboard()
                } label: {
                    Image(systemName: "doc.on.clipboard")
                        .font(.system(size: 19))
                        .foregroundStyle(ConfluoColors.textSecondary)
                }
                .buttonStyle(.plain)
                .padding(.bottom, 8)
                .help("Incolla foto, video o file dagli appunti")
                #endif

                TextField("Scrivi un messaggio...", text: $draftText, axis: .vertical)
                    .textFieldStyle(.plain)
                    .font(.body)
                    .foregroundStyle(ConfluoColors.textPrimary)
                    .lineLimit(1 ... 5)
                    .padding(.horizontal, 14)
                    .padding(.vertical, 10)
                    .background(
                        RoundedRectangle(cornerRadius: 18, style: .continuous)
                            .fill(ConfluoColors.surfaceElevated)
                            .overlay(
                                RoundedRectangle(cornerRadius: 18, style: .continuous)
                                    .strokeBorder(ConfluoColors.divider, lineWidth: 1)
                            )
                    )
                    .onChange(of: draftText) { _, newValue in
                        store.sendTyping(isTyping: !newValue.isEmpty, in: room.id)
                    }
                    #if os(macOS)
                    .onSubmit {
                        sendCurrentDraft()
                    }
                    #endif

                let hasText = !draftText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                Button {
                    sendCurrentDraft()
                } label: {
                    Image(systemName: store.editingMessage != nil ? "checkmark" : "arrow.up")
                        .font(.system(size: 16, weight: .bold))
                        .foregroundStyle(.white)
                        .frame(width: 38, height: 38)
                        .background(
                            Circle()
                                .fill(ConfluoGradients.violetAccent)
                                .opacity(hasText ? 1.0 : 0.35)
                        )
                        .shadow(color: ConfluoColors.primary.opacity(hasText ? 0.42 : 0), radius: 8, y: 2)
                }
                .buttonStyle(.plain)
                .disabled(!hasText)
                .padding(.bottom, 1)
            }
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 10)
        .background(
            ConfluoColors.surface
                .overlay(alignment: .top) {
                    Divider().overlay(ConfluoColors.divider)
                }
        )
    }

    private func composerContextBanner(
        icon: String,
        title: String,
        preview: String,
        onCancel: @escaping () -> Void
    ) -> some View {
        HStack(spacing: 10) {
            Rectangle()
                .fill(ConfluoColors.primary)
                .frame(width: 3, height: 32)
                .clipShape(Capsule())

            VStack(alignment: .leading, spacing: 2) {
                Label(title, systemImage: icon)
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(ConfluoColors.primaryBright)
                Text(preview)
                    .font(.caption)
                    .foregroundStyle(ConfluoColors.textSecondary)
                    .lineLimit(1)
            }

            Spacer()

            Button(action: onCancel) {
                Image(systemName: "xmark.circle.fill")
                    .foregroundStyle(ConfluoColors.textSecondary)
            }
            .buttonStyle(.plain)
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 6)
        .background(ConfluoColors.surfaceElevated, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
    }

    private func sendCurrentDraft() {
        let text = draftText
        draftText = ""
        store.sendTyping(isTyping: false, in: room.id)
        #if os(iOS)
        let generator = UIImpactFeedbackGenerator(style: .light)
        generator.impactOccurred()
        #endif
        Task {
            await store.sendMessage(text, in: room.id)
        }
    }

    #if os(macOS)
    private func installMacPasteMonitor() {
        removeMacPasteMonitor()
        macPasteMonitor = NSEvent.addLocalMonitorForEvents(matching: .keyDown) { event in
            let flags = event.modifierFlags.intersection(.deviceIndependentFlagsMask)
            let isCmdV = flags == .command && event.charactersIgnoringModifiers?.lowercased() == "v"
            if isCmdV && tryPasteFromMacPasteboard() {
                return nil
            }
            return event
        }
    }

    private func removeMacPasteMonitor() {
        if let monitor = macPasteMonitor {
            NSEvent.removeMonitor(monitor)
            macPasteMonitor = nil
        }
    }

    private func tryPasteFromMacPasteboard() -> Bool {
        let pasteboard = NSPasteboard.general
        if let urls = pasteboard.readObjects(
            forClasses: [NSURL.self],
            options: [.urlReadingFileURLsOnly: true]
        ) as? [URL], !urls.isEmpty {
            for url in urls {
                handleImportedURL(url)
            }
            return true
        }

        if let image = NSImage(pasteboard: pasteboard),
           let tiff = image.tiffRepresentation,
           let rep = NSBitmapImageRep(data: tiff),
           let pngData = rep.representation(using: .png, properties: [:]) {
            let roomId = room.id
            let filename = ClipboardAttachment.generatedImageFilename()
            Task {
                await store.sendAttachment(
                    data: pngData,
                    filename: filename,
                    mimeType: "image/png",
                    kind: .image,
                    in: roomId
                )
            }
            return true
        }

        return false
    }
    #endif

    #if os(iOS)
    private func pasteFromIOSPasteboard() {
        let pasteboard = UIPasteboard.general
        if let image = pasteboard.image, let pngData = image.pngData() {
            let roomId = room.id
            let filename = ClipboardAttachment.generatedImageFilename()
            Task {
                await store.sendAttachment(
                    data: pngData,
                    filename: filename,
                    mimeType: "image/png",
                    kind: .image,
                    in: roomId
                )
            }
            return
        }

        if let urls = pasteboard.urls {
            let fileURLs = urls.filter(\.isFileURL)
            if !fileURLs.isEmpty {
                for url in fileURLs {
                    handleImportedURL(url)
                }
                return
            }
        }

        for provider in pasteboard.itemProviders {
            for type in [UTType.movie, UTType.audio, UTType.pdf, UTType.image] {
                if provider.hasItemConformingToTypeIdentifier(type.identifier) {
                    let roomId = room.id
                    provider.loadDataRepresentation(forTypeIdentifier: type.identifier) { data, _ in
                        guard let data else { return }
                        let ext = type.preferredFilenameExtension ?? "bin"
                        let filename = provider.suggestedName.map { "\($0).\(ext)" } ?? "allegato.\(ext)"
                        let info = ClipboardAttachment.inferMediaInfo(filename: filename)
                        Task { @MainActor in
                            await store.sendAttachment(
                                data: data,
                                filename: filename,
                                mimeType: type.preferredMIMEType ?? info.mimeType,
                                kind: info.kind,
                                in: roomId
                            )
                        }
                    }
                    return
                }
            }
        }

        if let text = pasteboard.string, !text.isEmpty {
            draftText += text
        }
    }
    #endif

    private func handleImportedURL(_ url: URL) {
        let roomId = room.id
        let maxAttachmentBytes = 25 * 1024 * 1024
        Task {
            let result: Result<(Data, String, String, MessageKind), Error> = await Task.detached(priority: .userInitiated) {
                let accessed = url.startAccessingSecurityScopedResource()
                defer {
                    if accessed { url.stopAccessingSecurityScopedResource() }
                }
                let resourceValues = try url.resourceValues(forKeys: [.fileSizeKey])
                if let fileSize = resourceValues.fileSize, fileSize > maxAttachmentBytes {
                    throw NSError(
                        domain: "ConfluoAttachment",
                        code: 1,
                        userInfo: [NSLocalizedDescriptionKey: "Allegato troppo grande (limite 25 MB)."]
                    )
                }
                let data = try Data(contentsOf: url)
                let filename = url.lastPathComponent
                let type = UTType(filenameExtension: url.pathExtension)
                let mimeType = type?.preferredMIMEType ?? "application/octet-stream"
                let kind: MessageKind
                if type?.conforms(to: .image) == true {
                    kind = .image
                } else if type?.conforms(to: .audio) == true {
                    kind = .audio
                } else if type?.conforms(to: .movie) == true {
                    kind = .video
                } else {
                    kind = .file
                }
                return (data, filename, mimeType, kind)
            }.result

            switch result {
            case .success(let (data, filename, mimeType, kind)):
                await store.sendAttachment(data: data, filename: filename, mimeType: mimeType, kind: kind, in: roomId)
            case .failure(let error):
                store.errorMessage = "Impossibile leggere l'allegato: \(error.localizedDescription)"
            }
        }
    }
}

private struct MessageBubbleRow: View {
    let message: ChatMessage
    let showSenderName: Bool
    let quickReactions: [String]
    let onReply: () -> Void
    let onEdit: () -> Void
    let onDelete: () -> Void
    let onReact: (String) -> Void
    let onDownloadMedia: (String, String?, String?) async throws -> URL

    var body: some View {
        HStack(alignment: .bottom, spacing: 8) {
            if message.isOwn {
                Spacer(minLength: 48)
            } else {
                ConfluoAvatarView(
                    displayName: message.senderName,
                    network: nil,
                    size: 28,
                    showNetworkBadge: false
                )
            }

            VStack(alignment: message.isOwn ? .trailing : .leading, spacing: 4) {
                if showSenderName {
                    Text(message.senderName)
                        .font(.caption2.weight(.semibold))
                        .foregroundStyle(ConfluoColors.primaryBright)
                        .padding(.leading, 4)
                }

                VStack(alignment: .leading, spacing: 6) {
                    if let replyBody = message.replyToBody {
                        VStack(alignment: .leading, spacing: 2) {
                            if let replySender = message.replyToSender, !replySender.isEmpty {
                                Text(replySender)
                                    .font(.caption2.weight(.bold))
                                    .foregroundStyle(message.isOwn ? Color.white.opacity(0.9) : ConfluoColors.primaryBright)
                            }
                            Text(replyBody)
                                .font(.caption)
                                .foregroundStyle(message.isOwn ? Color.white.opacity(0.8) : ConfluoColors.textSecondary)
                                .lineLimit(2)
                        }
                        .padding(.horizontal, 9)
                        .padding(.vertical, 6)
                        .background(
                            RoundedRectangle(cornerRadius: 8, style: .continuous)
                                .fill(Color.black.opacity(0.20))
                        )
                    }

                    messageContentView

                    HStack(spacing: 5) {
                        Spacer(minLength: 0)
                        if message.isEdited {
                            Text("modificato")
                                .font(.system(size: 10))
                                .foregroundStyle(metaColor)
                        }
                        Text(ConfluoDateFormatter.messageTime(ms: message.timestampMs))
                            .font(.system(size: 10, weight: .medium))
                            .foregroundStyle(metaColor)
                        if message.isOwn {
                            statusIcon
                        }
                    }
                }
                .padding(.horizontal, 13)
                .padding(.vertical, 9)
                .background(bubbleBackground)
                .contextMenu {
                    if !message.body.isEmpty && message.kind != .redacted {
                        Button {
                            #if os(macOS)
                            NSPasteboard.general.clearContents()
                            NSPasteboard.general.setString(message.body, forType: .string)
                            #elseif os(iOS)
                            UIPasteboard.general.string = message.body
                            #endif
                        } label: {
                            Label("Copia", systemImage: "doc.on.doc")
                        }
                    }

                    Button(action: onReply) {
                        Label("Rispondi", systemImage: "arrowshape.turn.up.left")
                    }

                    if message.isOwn && message.kind == .text {
                        Button(action: onEdit) {
                            Label("Modifica", systemImage: "pencil")
                        }
                    }

                    Menu {
                        ForEach(quickReactions, id: \.self) { emoji in
                            Button(emoji) { onReact(emoji) }
                        }
                    } label: {
                        Label("Reagisci", systemImage: "face.smiling")
                    }

                    if message.isOwn && message.kind != .redacted {
                        Divider()
                        Button(role: .destructive, action: onDelete) {
                            Label("Elimina", systemImage: "trash")
                        }
                    }
                }

                if !message.reactions.isEmpty {
                    HStack(spacing: 5) {
                        ForEach(message.reactions) { reaction in
                            Button {
                                onReact(reaction.emoji)
                            } label: {
                                HStack(spacing: 3) {
                                    Text(reaction.emoji)
                                        .font(.caption)
                                    Text("\(reaction.count)")
                                        .font(.caption2.weight(.semibold))
                                        .foregroundStyle(reaction.reactedByMe ? .white : ConfluoColors.textSecondary)
                                }
                                .padding(.horizontal, 7)
                                .padding(.vertical, 3)
                                .background(
                                    Capsule(style: .continuous)
                                        .fill(reaction.reactedByMe ? ConfluoColors.primaryContainer : ConfluoColors.surfaceElevated)
                                        .overlay(
                                            Capsule(style: .continuous)
                                                .strokeBorder(
                                                    reaction.reactedByMe ? ConfluoColors.primary : ConfluoColors.divider,
                                                    lineWidth: 1
                                                )
                                        )
                                )
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }
            }

            if !message.isOwn {
                Spacer(minLength: 48)
            }
        }
    }

    @ViewBuilder
    private var messageContentView: some View {
        switch message.kind {
        case .redacted:
            Label("Messaggio eliminato", systemImage: "nosign")
                .font(.footnote.italic())
                .foregroundStyle(metaColor)

        case .image, .audio, .video, .file:
            if let mediaUrl = message.mediaMxcUrl, !mediaUrl.isEmpty {
                MediaAttachmentBubbleView(
                    message: message,
                    mediaUrl: mediaUrl,
                    metaColor: metaColor,
                    onDownloadMedia: onDownloadMedia
                )
            } else {
                HStack(spacing: 8) {
                    Image(systemName: mediaIcon)
                        .font(.title3)
                        .foregroundStyle(message.isOwn ? .white : ConfluoColors.primaryBright)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(message.filename ?? message.body)
                            .font(.subheadline.weight(.medium))
                            .foregroundStyle(message.isOwn ? .white : ConfluoColors.textPrimary)
                            .lineLimit(2)
                        if let mime = message.mimeType {
                            Text(mime)
                                .font(.caption2)
                                .foregroundStyle(metaColor)
                        }
                    }
                }
            }

        default:
            markdownText(message.body)
                .font(.subheadline)
                .foregroundStyle(message.isOwn ? .white : ConfluoColors.textPrimary)
                .textSelection(.enabled)
        }
    }

    private func markdownText(_ raw: String) -> Text {
        if let attributed = try? AttributedString(
            markdown: raw,
            options: .init(interpretedSyntax: .inlineOnlyPreservingWhitespace)
        ) {
            return Text(attributed)
        }
        return Text(raw)
    }

    @ViewBuilder
    private var bubbleBackground: some View {
        let shape = RoundedRectangle(cornerRadius: 17, style: .continuous)
        if message.isOwn {
            shape
                .fill(ConfluoGradients.ownBubble)
                .shadow(color: ConfluoColors.primary.opacity(0.24), radius: 6, y: 2)
        } else {
            shape
                .fill(ConfluoColors.surfaceElevated)
                .overlay(shape.strokeBorder(ConfluoColors.divider, lineWidth: 1))
        }
    }

    private var metaColor: Color {
        message.isOwn ? Color.white.opacity(0.75) : ConfluoColors.textSecondary
    }

    private var mediaIcon: String {
        switch message.kind {
        case .image: return "photo.fill"
        case .audio: return "waveform"
        case .video: return "play.rectangle.fill"
        default: return "doc.fill"
        }
    }

    @ViewBuilder
    private var statusIcon: some View {
        switch message.sendStatus {
        case .sending:
            Image(systemName: "clock")
                .font(.system(size: 9))
                .foregroundStyle(metaColor)
        case .sent:
            Image(systemName: "checkmark")
                .font(.system(size: 9, weight: .bold))
                .foregroundStyle(metaColor)
        case .failed:
            Image(systemName: "exclamationmark.circle.fill")
                .font(.system(size: 10))
                .foregroundStyle(ConfluoColors.error)
        }
    }
}

private struct MediaAttachmentBubbleView: View {
    let message: ChatMessage
    let mediaUrl: String
    let metaColor: Color
    let onDownloadMedia: (String, String?, String?) async throws -> URL

    @State private var localURL: URL?
    @State private var isLoading: Bool = false
    @State private var loadError: String?
    @State private var player: AVPlayer?
    @State private var isPlayingAudio: Bool = false

    private var caption: String? {
        let trimmed = message.body.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.isEmpty || trimmed == message.filename {
            return nil
        }
        return trimmed
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            switch message.kind {
            case .image:
                imageContent
            case .video:
                videoContent
            case .audio:
                audioContent
            default:
                fileContent
            }

            if let caption {
                Text(caption)
                    .font(.subheadline)
                    .foregroundStyle(message.isOwn ? .white : ConfluoColors.textPrimary)
                    .textSelection(.enabled)
            }

            if let loadError {
                Text(loadError)
                    .font(.caption2)
                    .foregroundStyle(ConfluoColors.error)
            }
        }
        .onDisappear {
            player?.pause()
            player = nil
            isPlayingAudio = false
        }
    }

    @ViewBuilder
    private var imageContent: some View {
        Group {
            if let localURL {
                #if os(macOS)
                if let nsImage = NSImage(contentsOf: localURL) {
                    Button {
                        NSWorkspace.shared.open(localURL)
                    } label: {
                        Image(nsImage: nsImage)
                            .resizable()
                            .scaledToFit()
                            .frame(maxWidth: 280, maxHeight: 220)
                            .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
                    }
                    .buttonStyle(.plain)
                    .help("Apri immagine")
                } else {
                    openFileButton(label: message.filename ?? "Apri immagine", systemImage: "photo.fill")
                }
                #elseif os(iOS)
                if let uiImage = UIImage(contentsOfFile: localURL.path) {
                    Image(uiImage: uiImage)
                        .resizable()
                        .scaledToFit()
                        .frame(maxWidth: 260, maxHeight: 220)
                        .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
                } else {
                    openFileButton(label: message.filename ?? "Apri immagine", systemImage: "photo.fill")
                }
                #endif
            } else if isLoading {
                HStack(spacing: 8) {
                    ProgressView().controlSize(.small)
                    Text("Caricamento immagine...")
                        .font(.caption)
                        .foregroundStyle(metaColor)
                }
                .padding(.vertical, 6)
            } else {
                openFileButton(label: "Carica immagine", systemImage: "photo.fill")
            }
        }
        .task(id: mediaUrl) {
            if localURL == nil && !isLoading {
                await downloadIfNeeded(autoPlay: false)
            }
        }
    }

    @ViewBuilder
    private var videoContent: some View {
        if let player, let localURL {
            VStack(alignment: .leading, spacing: 6) {
                VideoPlayer(player: player)
                    .frame(width: 300, height: 200)
                    .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
                #if os(macOS)
                Button {
                    NSWorkspace.shared.open(localURL)
                } label: {
                    Label("Apri nel player di sistema", systemImage: "arrow.up.right.square")
                        .font(.caption)
                        .foregroundStyle(metaColor)
                }
                .buttonStyle(.plain)
                #endif
            }
        } else {
            Button {
                Task { await downloadIfNeeded(autoPlay: true) }
            } label: {
                HStack(spacing: 8) {
                    if isLoading {
                        ProgressView().controlSize(.small)
                    } else {
                        Image(systemName: "play.circle.fill")
                            .font(.title2)
                            .foregroundStyle(message.isOwn ? .white : ConfluoColors.primaryBright)
                    }
                    VStack(alignment: .leading, spacing: 2) {
                        Text(isLoading ? "Download video..." : "Riproduci video")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(message.isOwn ? .white : ConfluoColors.textPrimary)
                        if let name = message.filename, !name.isEmpty {
                            Text(name)
                                .font(.caption2)
                                .foregroundStyle(metaColor)
                                .lineLimit(1)
                        }
                    }
                }
                .padding(.horizontal, 10)
                .padding(.vertical, 8)
                .background(
                    RoundedRectangle(cornerRadius: 10, style: .continuous)
                        .fill(Color.black.opacity(message.isOwn ? 0.18 : 0.08))
                )
            }
            .buttonStyle(.plain)
            .disabled(isLoading)
        }
    }

    @ViewBuilder
    private var audioContent: some View {
        HStack(spacing: 10) {
            Button {
                if let player {
                    if isPlayingAudio {
                        player.pause()
                        isPlayingAudio = false
                    } else {
                        player.play()
                        isPlayingAudio = true
                    }
                } else {
                    Task { await downloadIfNeeded(autoPlay: true) }
                }
            } label: {
                HStack(spacing: 8) {
                    if isLoading {
                        ProgressView().controlSize(.small)
                    } else {
                        Image(systemName: isPlayingAudio ? "pause.circle.fill" : "play.circle.fill")
                            .font(.title2)
                            .foregroundStyle(message.isOwn ? .white : ConfluoColors.primaryBright)
                    }
                    VStack(alignment: .leading, spacing: 2) {
                        Text(isLoading ? "Download audio..." : (isPlayingAudio ? "Pausa audio" : "Ascolta audio"))
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(message.isOwn ? .white : ConfluoColors.textPrimary)
                        if let name = message.filename, !name.isEmpty {
                            Text(name)
                                .font(.caption2)
                                .foregroundStyle(metaColor)
                                .lineLimit(1)
                        }
                    }
                }
            }
            .buttonStyle(.plain)
            .disabled(isLoading)

            #if os(macOS)
            if let localURL {
                Button {
                    NSWorkspace.shared.open(localURL)
                } label: {
                    Image(systemName: "arrow.up.right.square")
                        .font(.caption)
                        .foregroundStyle(metaColor)
                }
                .buttonStyle(.plain)
                .help("Apri nel player di sistema")
            }
            #endif
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 8)
        .background(
            RoundedRectangle(cornerRadius: 10, style: .continuous)
                .fill(Color.black.opacity(message.isOwn ? 0.18 : 0.08))
        )
    }

    @ViewBuilder
    private var fileContent: some View {
        #if os(iOS)
        if let localURL {
            ShareLink(item: localURL) {
                Label(message.filename ?? "Condividi allegato", systemImage: "square.and.arrow.up")
                    .font(.subheadline.weight(.medium))
                    .foregroundStyle(message.isOwn ? .white : ConfluoColors.textPrimary)
            }
        } else {
            openFileButton(label: message.filename ?? "Scarica file", systemImage: "doc.fill")
        }
        #else
        openFileButton(label: message.filename ?? "Apri file", systemImage: "doc.fill")
        #endif
    }

    @ViewBuilder
    private func openFileButton(label: String, systemImage: String) -> some View {
        Button {
            Task {
                await downloadIfNeeded(autoPlay: false)
                #if os(macOS)
                if let localURL {
                    NSWorkspace.shared.open(localURL)
                }
                #endif
            }
        } label: {
            HStack(spacing: 8) {
                if isLoading {
                    ProgressView().controlSize(.small)
                } else {
                    Image(systemName: systemImage)
                        .font(.title3)
                        .foregroundStyle(message.isOwn ? .white : ConfluoColors.primaryBright)
                }
                VStack(alignment: .leading, spacing: 2) {
                    Text(isLoading ? "Download..." : label)
                        .font(.subheadline.weight(.medium))
                        .foregroundStyle(message.isOwn ? .white : ConfluoColors.textPrimary)
                        .lineLimit(2)
                    if let mime = message.mimeType {
                        Text(mime)
                            .font(.caption2)
                            .foregroundStyle(metaColor)
                    }
                }
            }
        }
        .buttonStyle(.plain)
        .disabled(isLoading)
    }

    @MainActor
    private func downloadIfNeeded(autoPlay: Bool) async {
        isLoading = true
        loadError = nil
        defer { isLoading = false }

        do {
            let url: URL
            if let existing = localURL {
                url = existing
            } else {
                url = try await onDownloadMedia(mediaUrl, message.filename, message.mimeType)
                localURL = url
            }

            if autoPlay && (message.kind == .video || message.kind == .audio) {
                let avPlayer = AVPlayer(url: url)
                player = avPlayer
                avPlayer.play()
                if message.kind == .audio {
                    isPlayingAudio = true
                }
            }
        } catch {
            loadError = "Errore download: \(error.localizedDescription)"
        }
    }
}
