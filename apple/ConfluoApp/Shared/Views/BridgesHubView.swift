import ConfluoCore
import SwiftUI

/// Categorized source directory with guided, transparent account linking.
public struct BridgesHubView: View {
    @Bindable var store: ConfluoStore
    let onOpenBotRoom: (ChatRoomSummary) -> Void

    @State private var searchQuery: String = ""
    @State private var selectedCategory: BridgeCategory? = nil
    @State private var installingSourceName: String? = nil
    @State private var installingStatusMessage: String = ""
    @State private var installErrorMessage: String? = nil
    @State private var activationRequiredTarget: BridgeStatus? = nil
    #if os(macOS)
    @State private var pendingTelegramInstall: (status: BridgeStatus, target: BackendSetupTarget)? = nil
    @State private var telegramApiId: String = ""
    @State private var telegramApiHash: String = ""
    @State private var telegramCredsError: String? = nil
    #endif

    private func canProvision(_ network: BridgeNetwork) -> Bool {
        #if os(macOS)
        return resolveManageableBackendTarget() != nil
            && BackendSetupRunner.dockerProfile(for: network) != nil
        #else
        return false
        #endif
    }

    private let displayCategories: [BridgeCategory] = [.messaging, .social, .marketplace, .ai]

    private var preferQR: Bool {
        #if os(macOS)
        return true
        #else
        return false
        #endif
    }

    public init(store: ConfluoStore, onOpenBotRoom: @escaping (ChatRoomSummary) -> Void) {
        self.store = store
        self.onOpenBotRoom = onOpenBotRoom
    }

    private var groupedStatuses: [(BridgeCategory, [BridgeStatus])] {
        let q = searchQuery.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let statuses = store.bridgeStatuses.filter { status in
            q.isEmpty
                || status.network.displayName.lowercased().contains(q)
                || status.network.category.label.lowercased().contains(q)
        }
        let categories = selectedCategory.map { [$0] } ?? displayCategories
        return categories.compactMap { category in
            let items = statuses
                .filter { $0.network.category == category }
                .sorted { lhs, rhs in
                    let lhsBlocked = !canProvision(lhs.network) && lhs.requiresServerActivation
                    let rhsBlocked = !canProvision(rhs.network) && rhs.requiresServerActivation
                    if lhsBlocked != rhsBlocked { return !lhsBlocked }
                    if lhs.isConnected != rhs.isConnected { return lhs.isConnected }
                    return lhs.network.displayName < rhs.network.displayName
                }
            return items.isEmpty ? nil : (category, items)
        }
    }

    public var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                headerBanner

                // Search bar
                HStack(spacing: 8) {
                    Image(systemName: "magnifyingglass")
                        .foregroundStyle(ConfluoColors.textSecondary)
                    TextField("Cerca un'app o un assistente AI...", text: $searchQuery)
                        .textFieldStyle(.plain)
                        .foregroundStyle(ConfluoColors.textPrimary)
                    if !searchQuery.isEmpty {
                        Button {
                            searchQuery = ""
                        } label: {
                            Image(systemName: "xmark.circle.fill")
                                .foregroundStyle(ConfluoColors.textSecondary)
                        }
                        .buttonStyle(.plain)
                    }
                }
                .padding(.horizontal, 12)
                .padding(.vertical, 9)
                .background(
                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                        .fill(ConfluoColors.surface)
                        .overlay(
                            RoundedRectangle(cornerRadius: 12, style: .continuous)
                                .strokeBorder(ConfluoColors.divider, lineWidth: 1)
                        )
                )
                .padding(.horizontal, 16)

                // Category filter chips
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        categoryChip(title: "Tutti", isSelected: selectedCategory == nil) {
                            selectedCategory = nil
                        }
                        ForEach(displayCategories) { cat in
                            categoryChip(title: cat.label, isSelected: selectedCategory == cat) {
                                selectedCategory = (selectedCategory == cat) ? nil : cat
                            }
                        }
                    }
                    .padding(.horizontal, 16)
                }

                // Categorized grids
                ForEach(groupedStatuses, id: \.0) { category, statuses in
                    VStack(alignment: .leading, spacing: 12) {
                        HStack(spacing: 8) {
                            Image(systemName: category.symbolName)
                                .font(.subheadline.weight(.semibold))
                                .foregroundStyle(ConfluoColors.primaryBright)
                            Text(category.label)
                                .font(.title3.weight(.bold))
                                .foregroundStyle(ConfluoColors.textPrimary)
                            Spacer()
                            Text("\(statuses.filter(\.isConnected).count)/\(statuses.count)")
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(ConfluoColors.textSecondary)
                        }
                        .padding(.horizontal, 16)

                        LazyVGrid(
                            columns: [GridItem(.adaptive(minimum: 200), spacing: 12)],
                            spacing: 12
                        ) {
                            ForEach(statuses) { status in
                                SourceCardView(
                                    status: status,
                                    needsExternalActivation: !canProvision(status.network) && status.requiresServerActivation
                                ) {
                                    handleSourceTap(status)
                                }
                            }
                        }
                        .padding(.horizontal, 16)
                    }
                }
            }
            .padding(.vertical, 16)
        }
        .background(ConfluoColors.background)
        .task {
            await store.refreshBridgeProvisioning()
        }
        .sheet(item: Binding(
            get: { store.sourceWizardState },
            set: { if $0 == nil { store.closeSourceWizard() } }
        )) { wizardState in
            SourceWizardSheet(store: store, state: wizardState)
        }
        .overlay {
            if let sourceName = installingSourceName {
                ZStack {
                    Color.black.opacity(0.45).ignoresSafeArea()
                    VStack(spacing: 12) {
                        ProgressView()
                            .controlSize(.regular)
                        Text("Attivazione \(sourceName)")
                            .font(.headline)
                            .foregroundStyle(ConfluoColors.textPrimary)
                        Text(installingStatusMessage)
                            .font(.caption)
                            .foregroundStyle(ConfluoColors.textSecondary)
                            .multilineTextAlignment(.center)
                    }
                    .padding(22)
                    .frame(maxWidth: 320)
                    .background(
                        RoundedRectangle(cornerRadius: 16, style: .continuous)
                            .fill(ConfluoColors.surface)
                            .overlay(
                                RoundedRectangle(cornerRadius: 16, style: .continuous)
                                    .strokeBorder(ConfluoColors.divider, lineWidth: 1)
                            )
                    )
                }
            }
        }
        .alert("Impossibile attivare la sorgente", isPresented: Binding(
            get: { installErrorMessage != nil },
            set: { if !$0 { installErrorMessage = nil } }
        )) {
            Button("OK", role: .cancel) { installErrorMessage = nil }
        } message: {
            Text(installErrorMessage ?? "")
        }
        .alert(
            "\(activationRequiredTarget?.network.displayName ?? "Sorgente") non attivo sul server",
            isPresented: Binding(
                get: { activationRequiredTarget != nil },
                set: { if !$0 { activationRequiredTarget = nil } }
            )
        ) {
            Button("Ricontrolla") {
                activationRequiredTarget = nil
                Task { await store.refreshBridgeProvisioning() }
            }
            Button("Chiudi", role: .cancel) {
                activationRequiredTarget = nil
            }
        } message: {
            Text("Il container per \(activationRequiredTarget?.network.displayName ?? "questa sorgente") non risulta ancora attivo sul tuo server. Attivalo prima dall'app desktop Confluo (Linux, macOS o Windows) oppure dal tuo server / Home Assistant; una volta attivo potrai collegarlo e gestirlo anche da qui.")
        }
        #if os(macOS)
        .sheet(isPresented: Binding(
            get: { pendingTelegramInstall != nil },
            set: { if !$0 { pendingTelegramInstall = nil } }
        )) {
            telegramCredentialsSheet
        }
        #endif
    }

    #if os(macOS)
    private var telegramCredentialsSheet: some View {
        VStack(alignment: .leading, spacing: 14) {
            Text("Credenziali API Telegram")
                .font(.title3.bold())
            Text("Telegram richiede che ogni server self-hosted usi una propria app gratuita (si crea una sola volta in 1 minuto):")
                .font(.subheadline)
            Text(
                "1. Apri my.telegram.org/apps nel browser.\n" +
                "2. Accedi col tuo numero Telegram (con prefisso, es. +39...) e inserisci il codice ricevuto nell'app Telegram.\n" +
                "3. Clicca su \"API development tools\".\n" +
                "4. Compila App title (es. Confluo), Short name (es. confluo), lascia URL vuoto, scegli Platform: Desktop e premi \"Create application\".\n" +
                "5. Copia App api_id e App api_hash nei campi qui sotto.\n" +
                "(Se Telegram risponde \"ERROR\", disattiva temporaneamente eventuali VPN/ad-blocker e riprova.)"
            )
            .font(.caption)
            .foregroundStyle(.secondary)

            Link("Apri my.telegram.org/apps nel browser", destination: URL(string: "https://my.telegram.org/apps")!)
                .font(.subheadline.weight(.medium))

            TextField("App api_id (es. 12345678)", text: $telegramApiId)
                .textFieldStyle(.roundedBorder)
            SecureField("App api_hash (stringa esadecimale)", text: $telegramApiHash)
                .textFieldStyle(.roundedBorder)

            if let err = telegramCredsError {
                Text(err)
                    .font(.caption)
                    .foregroundStyle(ConfluoColors.error)
            }

            HStack {
                Spacer()
                Button("Annulla") {
                    pendingTelegramInstall = nil
                    telegramCredsError = nil
                }
                Button("Attiva bridge Telegram") {
                    if let err = BackendSetupRunner.validateTelegramCredentials(
                        apiId: telegramApiId,
                        apiHash: telegramApiHash
                    ) {
                        telegramCredsError = err
                        return
                    }
                    guard let pending = pendingTelegramInstall else { return }
                    let id = telegramApiId.trimmingCharacters(in: .whitespacesAndNewlines)
                    let hash = telegramApiHash.trimmingCharacters(in: .whitespacesAndNewlines)
                    pendingTelegramInstall = nil
                    telegramCredsError = nil
                    installProfile(
                        status: pending.status,
                        target: pending.target,
                        profile: "telegram",
                        telegramApiId: id,
                        telegramApiHash: hash
                    )
                }
                .buttonStyle(.borderedProminent)
            }
        }
        .padding(20)
        .frame(width: 460)
    }

    private func resolveManageableBackendTarget() -> BackendSetupTarget? {
        let isSsh = UserDefaults.standard.bool(forKey: "confluo.backendIsSsh")
        let sshHost = (UserDefaults.standard.string(forKey: "confluo.backendSshHost") ?? "")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        if isSsh && !sshHost.isEmpty {
            return .sshRemote(destination: sshHost, remoteScript: "~/confluo/backend/confluo_setup.py")
        }
        if let scriptPath = BackendSetupRunner.locateLocalSetupScript(),
           BackendSetupRunner.isLocalBackendConfigured(scriptPath: scriptPath) {
            return .localDocker(scriptPath: scriptPath)
        }
        return nil
    }

    private func installProfile(
        status: BridgeStatus,
        target: BackendSetupTarget,
        profile: String,
        telegramApiId: String = "",
        telegramApiHash: String = ""
    ) {
        installingSourceName = status.network.displayName
        installingStatusMessage = "Preparazione container \(status.network.displayName) in corso…"
        Task { @MainActor in
            do {
                try await BackendSetupRunner.addProfile(
                    target: target,
                    profile: profile,
                    telegramApiId: telegramApiId,
                    telegramApiHash: telegramApiHash
                ) { ev in
                    if ev.event == "step", let msg = ev.message, !msg.isEmpty {
                        if let step = ev.step, let total = ev.total {
                            installingStatusMessage = "(\(step)/\(total)) \(msg)"
                        } else {
                            installingStatusMessage = msg
                        }
                    }
                }
                installingSourceName = nil
                await store.refreshBridgeProvisioning()
                proceedOpenSource(status)
            } catch {
                installingSourceName = nil
                installErrorMessage = error.localizedDescription
            }
        }
    }
    #endif

    private func handleSourceTap(_ status: BridgeStatus) {
        #if os(macOS)
        guard installingSourceName == nil else { return }
        if !status.isConnected,
           status.roomId == nil,
           let profile = BackendSetupRunner.dockerProfile(for: status.network),
           let target = resolveManageableBackendTarget() {
            if status.network == .telegram {
                telegramCredsError = nil
                pendingTelegramInstall = (status: status, target: target)
            } else {
                installProfile(status: status, target: target, profile: profile)
            }
            return
        }
        #endif
        if !canProvision(status.network) && status.requiresServerActivation {
            activationRequiredTarget = status
            return
        }
        proceedOpenSource(status)
    }

    private func proceedOpenSource(_ status: BridgeStatus) {
        if status.network.category == .ai {
            Task {
                if let roomId = await store.openBridgeBotChat(for: status.network),
                   let room = store.rooms.first(where: { $0.id == roomId }) {
                    onOpenBotRoom(room)
                }
            }
            return
        }
        store.startSourceWizard(for: status, preferQR: preferQR)
    }

    private var headerBanner: some View {
        let connectedCount = store.bridgeStatuses.filter(\.isConnected).count
        return VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 10) {
                Text("Sorgenti")
                    .font(.system(size: 26, weight: .bold, design: .rounded))
                    .foregroundStyle(ConfluoColors.textPrimary)
                Text("\(connectedCount) collegate")
                    .font(.caption.weight(.bold))
                    .foregroundStyle(ConfluoColors.success)
                    .padding(.horizontal, 10)
                    .padding(.vertical, 4)
                    .background(Capsule(style: .continuous).fill(ConfluoColors.success.opacity(0.14)))
            }
            Text("Collega le tue app di messaggistica, social, marketplace e assistenti AI.")
                .font(.subheadline)
                .foregroundStyle(ConfluoColors.textSecondary)
        }
        .padding(.horizontal, 16)
    }

    private func categoryChip(title: String, isSelected: Bool, action: @escaping () -> Void) -> some View {
        Button {
            withAnimation(.easeInOut(duration: 0.18)) { action() }
        } label: {
            Text(title)
                .font(.caption.weight(.semibold))
                .foregroundStyle(isSelected ? .white : ConfluoColors.textSecondary)
                .padding(.horizontal, 13)
                .padding(.vertical, 7)
                .background(
                    Capsule(style: .continuous)
                        .fill(isSelected ? ConfluoColors.primary : ConfluoColors.surfaceElevated)
                        .overlay(
                            Capsule(style: .continuous)
                                .strokeBorder(isSelected ? ConfluoColors.primaryBright : ConfluoColors.divider, lineWidth: 1)
                        )
                )
        }
        .buttonStyle(.plain)
    }
}

private struct SourceCardView: View {
    let status: BridgeStatus
    let needsExternalActivation: Bool
    let onTap: () -> Void

    private var displaySummary: String {
        if !needsExternalActivation && status.requiresServerActivation {
            return status.network.category == .ai
                ? "Attiva l'assistente AI nella tua Inbox"
                : "Tocca per attivare e collegare"
        }
        return status.summary
    }

    private var actionTitle: String {
        if needsExternalActivation {
            return "Da attivare su server"
        }
        if status.network.category == .ai {
            return status.isConnected ? "Apri chat" : "Attiva"
        }
        return status.isConnected ? "Gestisci" : "Collega"
    }

    private var actionSymbol: String {
        if needsExternalActivation {
            return "desktopcomputer"
        }
        if status.network.category == .ai {
            return status.isConnected ? "bubble.left.and.bubble.right.fill" : "sparkles"
        }
        return status.isConnected ? "slider.horizontal.3" : "link"
    }

    var body: some View {
        Button(action: onTap) {
            VStack(alignment: .leading, spacing: 12) {
                HStack(spacing: 12) {
                    NetworkBadgeView(network: status.network, style: .compactCircle(size: 38))

                    VStack(alignment: .leading, spacing: 2) {
                        Text(status.network.displayName)
                            .font(.headline.weight(.semibold))
                            .foregroundStyle(ConfluoColors.textPrimary)
                        Text(displaySummary)
                            .font(.caption)
                            .foregroundStyle(ConfluoColors.textSecondary)
                            .lineLimit(1)
                    }

                    Spacer()

                    statusPill
                }

                Label(actionTitle, systemImage: actionSymbol)
                    .font(.caption.weight(.semibold))
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 8)
                    .foregroundStyle(
                        needsExternalActivation
                            ? ConfluoColors.textSecondary
                            : (status.isConnected ? ConfluoColors.textPrimary : .white)
                    )
                    .background(
                        RoundedRectangle(cornerRadius: 10, style: .continuous)
                            .fill(
                                (status.isConnected || needsExternalActivation)
                                    ? ConfluoColors.surfaceElevated
                                    : ConfluoColors.primary
                            )
                    )
            }
            .padding(14)
            .opacity(needsExternalActivation ? 0.72 : 1.0)
            .background(
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .fill(ConfluoColors.surface)
                    .overlay(
                        RoundedRectangle(cornerRadius: 16, style: .continuous)
                            .strokeBorder(
                                status.isConnected ? status.network.badgeColor.opacity(0.35) : ConfluoColors.divider,
                                lineWidth: 1
                            )
                    )
            )
        }
        .buttonStyle(.plain)
    }

    private var statusPill: some View {
        Text(
            status.isConnected
                ? "Collegata"
                : (needsExternalActivation ? "Solo server" : "Disponibile")
        )
            .font(.caption2.weight(.bold))
            .foregroundStyle(status.isConnected ? ConfluoColors.success : ConfluoColors.textSecondary)
            .padding(.horizontal, 8)
            .padding(.vertical, 4)
            .background(
                Capsule(style: .continuous)
                    .fill(status.isConnected ? ConfluoColors.success.opacity(0.14) : ConfluoColors.surfaceElevated)
            )
    }
}
