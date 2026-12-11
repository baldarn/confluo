import AppKit
import ConfluoCore
import SwiftUI
import UserNotifications

@main
struct ConfluoMacApp: App {
    @State private var store = ConfluoStore()
    @AppStorage(ThemeMode.userDefaultsKey) private var themeModeRaw: String = ThemeMode.system.rawValue
    @State private var showNewChatSheet: Bool = false
    @State private var focusSearchTrigger: Int = 0
    @State private var selectedSection: MacSection = .inbox
    @State private var columnVisibility: NavigationSplitViewVisibility = .all

    var body: some Scene {
        WindowGroup(id: "main") {
            ConfluoMacRootView(
                store: store,
                selectedSection: $selectedSection,
                showNewChatSheet: $showNewChatSheet,
                columnVisibility: $columnVisibility,
                focusSearchTrigger: focusSearchTrigger
            )
            .preferredColorScheme(ThemeMode.from(rawValue: themeModeRaw).preferredColorScheme)
            .tint(ConfluoColors.primary)
            .frame(minWidth: 520, minHeight: 500)
            .task {
                configureNotifications()
                await store.restoreSession()
            }
            .onChange(of: store.totalUnreadCount) { _, count in
                updateDockBadge(count: count)
            }
        }
        .windowStyle(.hiddenTitleBar)
        .commands {
            CommandGroup(after: .newItem) {
                Button("Nuova chat") {
                    showNewChatSheet = true
                }
                .keyboardShortcut("n", modifiers: .command)

                Button("Cerca conversazioni") {
                    selectedSection = .inbox
                    if columnVisibility == .detailOnly {
                        columnVisibility = .doubleColumn
                    }
                    focusSearchTrigger += 1
                }
                .keyboardShortcut("k", modifiers: .command)

                Button("Mostra/Nascondi inbox") {
                    withAnimation {
                        columnVisibility = (columnVisibility == .detailOnly) ? .all : .detailOnly
                    }
                }
                .keyboardShortcut("b", modifiers: .command)
            }

            CommandMenu("Navigazione") {
                Button("Inbox") {
                    selectedSection = .inbox
                    store.selectedTab = .inbox
                }
                .keyboardShortcut("1", modifiers: .command)

                Button("Non lette") {
                    selectedSection = .inbox
                    store.selectedTab = .unread
                }
                .keyboardShortcut("2", modifiers: .command)

                Button("Archivio") {
                    selectedSection = .inbox
                    store.selectedTab = .archive
                }
                .keyboardShortcut("3", modifiers: .command)

                Divider()

                Button("Hub Bridge") {
                    selectedSection = .bridges
                }
                .keyboardShortcut("4", modifiers: .command)
            }
        }

        Settings {
            SettingsView(store: store)
                .preferredColorScheme(ThemeMode.from(rawValue: themeModeRaw).preferredColorScheme)
                .frame(width: 540, height: 520)
        }

        MenuBarExtra {
            ConfluoMenuBarView(store: store)
        } label: {
            HStack(spacing: 4) {
                Image(systemName: store.totalUnreadCount > 0 ? "bubble.left.and.exclamationmark.bubble.right.fill" : "bubble.left.and.bubble.right.fill")
                if store.totalUnreadCount > 0 {
                    Text("\(store.totalUnreadCount)")
                }
            }
        }
        .menuBarExtraStyle(.window)
    }

    private func updateDockBadge(count: Int) {
        NSApp.dockTile.badgeLabel = count > 0 ? "\(count)" : nil
    }

    private func configureNotifications() {
        let center = UNUserNotificationCenter.current()
        center.requestAuthorization(options: [.alert, .badge, .sound]) { _, _ in }
        store.onNewIncomingMessage = { room, message in
            let content = UNMutableNotificationContent()
            content.title = "\(room.displayName) · \(room.network.displayName)"
            content.body = message.body
            content.sound = .default
            content.threadIdentifier = room.id
            let request = UNNotificationRequest(
                identifier: "confluo-\(message.id)",
                content: content,
                trigger: nil
            )
            UNUserNotificationCenter.current().add(request)
        }
        store.onRoomRead = { roomId in
            UNUserNotificationCenter.current().getDeliveredNotifications { delivered in
                let ids = delivered
                    .filter { $0.request.content.threadIdentifier == roomId }
                    .map { $0.request.identifier }
                if !ids.isEmpty {
                    UNUserNotificationCenter.current().removeDeliveredNotifications(withIdentifiers: ids)
                }
            }
        }
    }
}

enum MacSection: Hashable {
    case inbox
    case bridges
}

private struct ConfluoMacRootView: View {
    @Bindable var store: ConfluoStore
    @Binding var selectedSection: MacSection
    @Binding var showNewChatSheet: Bool
    @Binding var columnVisibility: NavigationSplitViewVisibility
    let focusSearchTrigger: Int

    var body: some View {
        Group {
            if store.isRestoringSession {
                splashView
            } else if !store.isAuthenticated {
                LoginView(store: store)
            } else {
                NavigationSplitView(columnVisibility: $columnVisibility) {
                    networkSidebarRail
                        .navigationSplitViewColumnWidth(min: 150, ideal: 190, max: 240)
                } content: {
                    switch selectedSection {
                    case .inbox:
                        InboxListView(
                            store: store,
                            showNewChatSheet: $showNewChatSheet,
                            focusSearchTrigger: focusSearchTrigger
                        ) { room in
                            store.selectRoom(room.id)
                        }
                        .navigationSplitViewColumnWidth(min: 200, ideal: 270, max: 400)
                    case .bridges:
                        BridgesHubView(store: store) { botRoom in
                            store.selectRoom(botRoom.id)
                        }
                        .navigationSplitViewColumnWidth(min: 260, ideal: 360, max: 520)
                    }
                } detail: {
                    if let room = store.activeRoom {
                        ChatView(store: store, room: room)
                    } else {
                        emptyChatPlaceholder
                    }
                }
            }
        }
        .background(ConfluoColors.background)
    }

    private var splashView: some View {
        ZStack {
            ConfluoColors.background.ignoresSafeArea()
            ConfluoGradients.heroGlow.ignoresSafeArea()
            VStack(spacing: 16) {
                Image("ConfluoLogo")
                    .resizable()
                    .scaledToFit()
                    .frame(width: 72, height: 72)
                    .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
                ProgressView()
                    .tint(ConfluoColors.primary)
            }
        }
    }

    private var networkSidebarRail: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(spacing: 10) {
                Image("ConfluoLogo")
                    .resizable()
                    .scaledToFit()
                    .frame(width: 30, height: 30)
                    .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                VStack(alignment: .leading, spacing: 1) {
                    Text("Confluo")
                        .font(.headline.weight(.bold))
                        .foregroundStyle(ConfluoColors.textPrimary)
                    Text(store.credentials?.homeserverDomain ?? "")
                        .font(.caption2)
                        .foregroundStyle(ConfluoColors.textSecondary)
                        .lineLimit(1)
                }
                Spacer()
            }
            .padding(.horizontal, 14)
            .padding(.top, 14)

            List {
                Section("Spazi") {
                    railRow(
                        title: "Inbox",
                        icon: "tray.full.fill",
                        badge: store.totalUnreadCount,
                        isSelected: selectedSection == .inbox && store.selectedNetwork == nil
                    ) {
                        selectedSection = .inbox
                        store.selectedNetwork = nil
                    }

                    railRow(
                        title: "Hub Bridge",
                        icon: "point.3.connected.trianglepath.dotted",
                        badge: 0,
                        isSelected: selectedSection == .bridges
                    ) {
                        selectedSection = .bridges
                    }
                }

                if !store.activeNetworks.isEmpty {
                    Section("Reti attive") {
                        ForEach(store.activeNetworks) { network in
                            let unread = store.rooms
                                .filter { $0.isConversation && !$0.isLowPriority && $0.network == network }
                                .reduce(0) { $0 + $1.unreadCount }

                            Button {
                                selectedSection = .inbox
                                store.selectedNetwork = network
                            } label: {
                                HStack(spacing: 10) {
                                    NetworkBadgeView(network: network, style: .compactCircle(size: 22))
                                    Text(network.displayName)
                                        .font(.subheadline.weight(.medium))
                                        .foregroundStyle(ConfluoColors.textPrimary)
                                    Spacer()
                                    if unread > 0 {
                                        Text("\(unread)")
                                            .font(.caption2.weight(.bold))
                                            .foregroundStyle(.white)
                                            .padding(.horizontal, 6)
                                            .padding(.vertical, 2)
                                            .background(Capsule().fill(ConfluoColors.primary))
                                    }
                                }
                                .padding(.vertical, 3)
                            }
                            .buttonStyle(.plain)
                            .listRowBackground(
                                RoundedRectangle(cornerRadius: 9, style: .continuous)
                                    .fill(
                                        selectedSection == .inbox && store.selectedNetwork == network
                                            ? ConfluoColors.primaryContainer.opacity(0.7)
                                            : Color.clear
                                    )
                            )
                        }
                    }
                }
            }
            .listStyle(.sidebar)
            .scrollContentBackground(.hidden)
        }
        .background(ConfluoColors.surface)
    }

    private func railRow(
        title: String,
        icon: String,
        badge: Int,
        isSelected: Bool,
        action: @escaping () -> Void
    ) -> some View {
        Button(action: action) {
            HStack(spacing: 10) {
                Image(systemName: icon)
                    .foregroundStyle(isSelected ? ConfluoColors.primaryBright : ConfluoColors.textSecondary)
                    .frame(width: 20)
                Text(title)
                    .font(.subheadline.weight(isSelected ? .semibold : .medium))
                    .foregroundStyle(ConfluoColors.textPrimary)
                Spacer()
                if badge > 0 {
                    Text("\(badge)")
                        .font(.caption2.weight(.bold))
                        .foregroundStyle(.white)
                        .padding(.horizontal, 6)
                        .padding(.vertical, 2)
                        .background(Capsule().fill(ConfluoGradients.violetAccent))
                }
            }
            .padding(.vertical, 3)
        }
        .buttonStyle(.plain)
        .listRowBackground(
            RoundedRectangle(cornerRadius: 9, style: .continuous)
                .fill(isSelected ? ConfluoColors.primaryContainer.opacity(0.75) : Color.clear)
        )
    }

    private var emptyChatPlaceholder: some View {
        VStack(spacing: 14) {
            Image("ConfluoLogo")
                .resizable()
                .scaledToFit()
                .frame(width: 68, height: 68)
                .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                .opacity(0.88)
            Text("Nessuna chat selezionata")
                .font(.title3.weight(.semibold))
                .foregroundStyle(ConfluoColors.textPrimary)
            Text("Premi ⌘K per cercare o ⌘N per avviare una nuova conversazione.")
                .font(.subheadline)
                .foregroundStyle(ConfluoColors.textSecondary)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(ConfluoColors.background)
    }
}

private struct ConfluoMenuBarView: View {
    @Bindable var store: ConfluoStore
    @AppStorage(ThemeMode.userDefaultsKey) private var themeModeRaw: String = ThemeMode.system.rawValue

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Text("Confluo")
                    .font(.headline.weight(.bold))
                    .foregroundStyle(ConfluoColors.textPrimary)
                Spacer()
                SyncStatusPill(status: store.syncStatus)
            }

            if store.totalUnreadCount == 0 {
                Text("Nessun messaggio non letto.")
                    .font(.subheadline)
                    .foregroundStyle(ConfluoColors.textSecondary)
                    .padding(.vertical, 6)
            } else {
                ForEach(store.rooms.filter { $0.isConversation && $0.hasUnread }.prefix(4)) { room in
                    Button {
                        store.selectRoom(room.id)
                        NSApp.activate()
                    } label: {
                        HStack(spacing: 8) {
                            NetworkBadgeView(network: room.network, style: .compactCircle(size: 20))
                            VStack(alignment: .leading, spacing: 1) {
                                Text(room.displayName)
                                    .font(.caption.weight(.semibold))
                                    .foregroundStyle(ConfluoColors.textPrimary)
                                    .lineLimit(1)
                                Text(room.lastMessage)
                                    .font(.caption2)
                                    .foregroundStyle(ConfluoColors.textSecondary)
                                    .lineLimit(1)
                            }
                            Spacer()
                        }
                    }
                    .buttonStyle(.plain)
                }
            }

            Divider().overlay(ConfluoColors.divider)

            HStack {
                Button("Apri Confluo") {
                    NSApp.activate()
                }
                .buttonStyle(.borderedProminent)
                .tint(ConfluoColors.primary)

                Spacer()

                Button("Esci") {
                    NSApp.terminate(nil)
                }
                .buttonStyle(.plain)
                .font(.caption)
                .foregroundStyle(ConfluoColors.textSecondary)
            }
        }
        .padding(14)
        .frame(width: 280)
        .background(ConfluoColors.surface)
        .preferredColorScheme(ThemeMode.from(rawValue: themeModeRaw).preferredColorScheme)
    }
}
