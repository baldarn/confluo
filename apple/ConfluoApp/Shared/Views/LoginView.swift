import ConfluoCore
import SwiftUI
#if os(iOS)
import AVFoundation
import UIKit
#endif

/// Centered Confluo sign-in experience with ambient violet glow and homeserver auto-discovery.
public struct LoginView: View {
    @Bindable var store: ConfluoStore

    @State private var homeserver: String = ""
    @State private var username: String = ""
    @State private var password: String = ""
    @State private var showPassword: Bool = false
    @State private var showPairingSheet: Bool = false
    @State private var showQRScannerSheet: Bool = false
    @State private var pendingOpenQRScanner: Bool = false
    @State private var showSetupInfoSheet: Bool = false
    @State private var showResetPasswordSheet: Bool = false
    @State private var pendingOpenPairing: Bool = false
    @State private var pairingInput: String = ""
    @State private var pairingMessage: String?
    /// A confluo://pair link opened from outside the app must not log in silently:
    /// anyone can craft one pointing at their own homeserver.
    @State private var externalPairingToConfirm: PairingPayload?

    public init(store: ConfluoStore) {
        self.store = store
    }

    private var canSubmit: Bool {
        !homeserver.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            && !username.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            && !password.isEmpty
            && !store.isLoggingIn
    }

    public var body: some View {
        ZStack {
            ConfluoColors.background
                .ignoresSafeArea()

            ConfluoGradients.heroGlow
                .ignoresSafeArea()

            ScrollView {
                VStack(spacing: 26) {
                    Spacer(minLength: 28)

                    // Brand Hero
                    VStack(spacing: 14) {
                        ZStack {
                            Circle()
                                .fill(ConfluoColors.primary.opacity(0.20))
                                .frame(width: 102, height: 102)
                                .blur(radius: 16)

                            Image("ConfluoLogo")
                                .resizable()
                                .scaledToFit()
                                .frame(width: 78, height: 78)
                                .clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
                                .overlay(
                                    RoundedRectangle(cornerRadius: 20, style: .continuous)
                                        .strokeBorder(Color.white.opacity(0.14), lineWidth: 1)
                                )
                                .shadow(color: ConfluoColors.primary.opacity(0.45), radius: 18, y: 6)
                        }

                        VStack(spacing: 6) {
                            Text("Confluo")
                                .font(.system(size: 32, weight: .bold, design: .rounded))
                                .foregroundStyle(ConfluoColors.textPrimary)

                            Text("Tutte le tue chat, un'unica inbox su Matrix.")
                                .font(.subheadline)
                                .foregroundStyle(ConfluoColors.textSecondary)
                                .multilineTextAlignment(.center)
                        }
                    }

                    // Form Card
                    VStack(spacing: 16) {
                        fieldGroup(
                            title: "Homeserver",
                            systemImage: "server.rack",
                            placeholder: "es. matrix.tuodominio.it",
                            text: $homeserver,
                            isSecure: false,
                            isURL: true
                        )

                        fieldGroup(
                            title: "Nome utente",
                            systemImage: "person.fill",
                            placeholder: "utente o @utente:dominio",
                            text: $username,
                            isSecure: false,
                            isURL: false
                        )

                        fieldGroup(
                            title: "Password",
                            systemImage: "lock.fill",
                            placeholder: "La tua password Matrix",
                            text: $password,
                            isSecure: true,
                            isURL: false
                        )

                        if let pairingMessage {
                            Text(pairingMessage)
                                .font(.caption)
                                .foregroundStyle(ConfluoColors.primary)
                                .frame(maxWidth: .infinity, alignment: .leading)
                        }

                        if let error = store.errorMessage {
                            ConfluoErrorBanner(message: error) {
                                store.dismissError()
                            }
                            .transition(.move(edge: .top).combined(with: .opacity))
                        }

                        Button {
                            Task {
                                await store.login(
                                    homeserver: homeserver,
                                    username: username,
                                    password: password
                                )
                            }
                        } label: {
                            HStack(spacing: 10) {
                                if store.isLoggingIn {
                                    ProgressView()
                                        .controlSize(.small)
                                        .tint(.white)
                                }
                                Text(store.isLoggingIn ? "Accesso in corso..." : "Accedi a Confluo")
                                    .font(.headline.weight(.semibold))
                            }
                            .frame(maxWidth: .infinity)
                            .frame(height: 50)
                            .foregroundStyle(.white)
                            .background(
                                RoundedRectangle(cornerRadius: 14, style: .continuous)
                                    .fill(ConfluoGradients.violetAccent)
                                    .opacity(canSubmit ? 1.0 : 0.45)
                            )
                            .shadow(
                                color: ConfluoColors.primary.opacity(canSubmit ? 0.42 : 0),
                                radius: 14,
                                y: 6
                            )
                        }
                        .buttonStyle(.plain)
                        .disabled(!canSubmit)
                        .padding(.top, 4)

                        Button {
                            showPairingSheet = true
                        } label: {
                            Label("Collega da Desktop (link / QR)", systemImage: "qrcode")
                                .font(.subheadline.weight(.medium))
                                .frame(maxWidth: .infinity)
                                .frame(height: 42)
                                .foregroundStyle(ConfluoColors.textPrimary)
                                .background(
                                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                                        .fill(ConfluoColors.surfaceElevated)
                                        .overlay(
                                            RoundedRectangle(cornerRadius: 12, style: .continuous)
                                                .strokeBorder(ConfluoColors.divider, lineWidth: 1)
                                        )
                                )
                        }
                        .buttonStyle(.plain)

                        Button {
                            showResetPasswordSheet = true
                        } label: {
                            #if os(macOS)
                            Text("Password dimenticata? Reimposta sul server…")
                                .font(.caption.weight(.medium))
                                .foregroundStyle(ConfluoColors.primaryBright)
                            #else
                            Text("Password dimenticata?")
                                .font(.caption.weight(.medium))
                                .foregroundStyle(ConfluoColors.primaryBright)
                            #endif
                        }
                        .buttonStyle(.plain)

                        Button {
                            showSetupInfoSheet = true
                        } label: {
                            Text("Non hai ancora un server? Configuralo in 2 minuti")
                                .font(.caption)
                                .foregroundStyle(ConfluoColors.textSecondary)
                        }
                        .buttonStyle(.plain)
                    }
                    .padding(22)
                    .background(
                        RoundedRectangle(cornerRadius: 22, style: .continuous)
                            .fill(ConfluoColors.surface)
                            .overlay(
                                RoundedRectangle(cornerRadius: 22, style: .continuous)
                                    .fill(ConfluoGradients.cardHighlight)
                            )
                            .overlay(
                                RoundedRectangle(cornerRadius: 22, style: .continuous)
                                    .strokeBorder(ConfluoColors.divider, lineWidth: 1)
                            )
                    )
                    .frame(maxWidth: 420)

                    // Network Preview Strip
                    HStack(spacing: 8) {
                        ForEach([BridgeNetwork.whatsapp, .telegram, .instagram, .signal, .slack, .discord], id: \.self) { net in
                            NetworkBadgeView(network: net, style: .compactCircle(size: 26))
                        }
                        Text("+23 reti")
                            .font(.caption.weight(.medium))
                            .foregroundStyle(ConfluoColors.textSecondary)
                            .padding(.leading, 4)
                    }
                    .padding(.top, 4)

                    Spacer(minLength: 24)
                }
                .padding(.horizontal, 20)
                .frame(maxWidth: .infinity)
            }
        }
        .preferredColorScheme(.dark)
        .animation(.spring(response: 0.32, dampingFraction: 0.85), value: store.errorMessage)
        .onOpenURL { url in
            applyPairingUri(url.absoluteString, requireConfirmation: true)
        }
        .alert(
            "Confermi l'accesso?",
            isPresented: Binding(
                get: { externalPairingToConfirm != nil },
                set: { if !$0 { externalPairingToConfirm = nil } }
            ),
            presenting: externalPairingToConfirm
        ) { payload in
            Button("Accedi") {
                externalPairingToConfirm = nil
                loginWithPairingToken(payload)
            }
            Button("Annulla", role: .cancel) {
                externalPairingToConfirm = nil
                pairingMessage = "Accesso annullato. Server precompilato: inserisci la password."
            }
        } message: { payload in
            Text("Un link sta per collegare Confluo all'account \(payload.username) su \(payload.homeserver). Conferma solo se hai generato tu il link dal tuo Confluo Desktop: chi controlla quel server vedrebbe le chat che colleghi.")
        }
        .sheet(isPresented: $showPairingSheet, onDismiss: {
            if pendingOpenQRScanner {
                pendingOpenQRScanner = false
                showQRScannerSheet = true
            }
        }) {
            VStack(alignment: .leading, spacing: 14) {
                Text("Collega da Confluo Desktop")
                    .font(.title3.bold())
                #if os(iOS)
                Button {
                    pendingOpenQRScanner = true
                    showPairingSheet = false
                } label: {
                    Label("Scansiona QR con fotocamera", systemImage: "qrcode.viewfinder")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)
                .tint(ConfluoColors.primary)
                #endif
                Text("Oppure incolla il link confluo://pair generato dal client desktop (valido 5 minuti).")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                TextField("confluo://pair?...", text: $pairingInput)
                    .textFieldStyle(.roundedBorder)
                HStack {
                    Spacer()
                    Button("Annulla") { showPairingSheet = false }
                    Button("Applica") {
                        applyPairingUri(pairingInput)
                        showPairingSheet = false
                    }
                    .buttonStyle(.borderedProminent)
                }
            }
            .padding(20)
            .frame(minWidth: 320)
        }
        #if os(iOS)
        .sheet(isPresented: $showQRScannerSheet) {
            QRCodeScannerSheet(
                onScanned: { code in
                    showQRScannerSheet = false
                    applyPairingUri(code)
                },
                onError: { message in
                    showQRScannerSheet = false
                    pairingMessage = message
                },
                onCancel: {
                    showQRScannerSheet = false
                }
            )
        }
        #endif
        .sheet(isPresented: $showSetupInfoSheet) {
            VStack(alignment: .leading, spacing: 12) {
                Text("Configura il tuo server Confluo")
                    .font(.title3.bold())
                Text("1. Avvia lo stack Docker sul tuo Mac, PC o NAS con `backend/confluo_setup.py --access-mode relay` (30 giorni gratis senza carta, poi €2,99/mese o €29/anno) oppure con Tailscale gratuito.")
                    .font(.subheadline)
                Text("2. I bridge (WhatsApp, Telegram, Instagram, ecc.) restano sempre sulla tua rete di casa.")
                    .font(.subheadline)
                Text("3. Genera il link `confluo://pair` da Impostazioni → Collega telefono e aprilo o incollalo qui.")
                    .font(.subheadline)
                HStack {
                    Spacer()
                    Button("Chiudi") { showSetupInfoSheet = false }
                        .buttonStyle(.borderedProminent)
                }
            }
            .padding(20)
            .frame(minWidth: 320)
        }
        .sheet(isPresented: $showResetPasswordSheet, onDismiss: {
            if pendingOpenPairing {
                pendingOpenPairing = false
                showPairingSheet = true
            }
        }) {
            #if os(macOS)
            MacResetPasswordSheet(
                initialUsername: username,
                onSuccess: { newHomeserver, newUsername, newPassword in
                    if !newHomeserver.isEmpty {
                        homeserver = newHomeserver
                    }
                    if !newUsername.isEmpty {
                        username = newUsername
                    }
                    password = newPassword
                    store.dismissError()
                    pairingMessage = "Password aggiornata sul server. Ora puoi accedere."
                    showResetPasswordSheet = false
                },
                onCancel: {
                    showResetPasswordSheet = false
                }
            )
            #else
            IOSForgotPasswordSheet(
                username: username,
                onOpenPairing: {
                    pendingOpenPairing = true
                    showResetPasswordSheet = false
                },
                onClose: {
                    showResetPasswordSheet = false
                }
            )
            #endif
        }
    }

    private func applyPairingUri(_ raw: String, requireConfirmation: Bool = false) {
        do {
            let payload = try PairingUri.parse(raw)
            homeserver = payload.homeserver
            username = payload.username
            if let token = payload.loginToken, !token.isEmpty {
                if requireConfirmation {
                    pairingMessage = "Link di pairing ricevuto: conferma l'accesso."
                    externalPairingToConfirm = payload
                } else {
                    loginWithPairingToken(payload)
                }
            } else {
                pairingMessage = "Server precompilato dal link di pairing. Inserisci la password per accedere."
            }
        } catch {
            pairingMessage = error.localizedDescription
        }
    }

    private func loginWithPairingToken(_ payload: PairingPayload) {
        guard let token = payload.loginToken, !token.isEmpty else { return }
        pairingMessage = "QR riconosciuto, accesso automatico in corso..."
        Task {
            await store.loginWithToken(homeserver: payload.homeserver, loginToken: token)
            if store.errorMessage != nil {
                pairingMessage = "Token QR scaduto o non valido: inserisci la password oppure genera un nuovo QR."
            }
        }
    }

    @ViewBuilder
    private func fieldGroup(
        title: String,
        systemImage: String,
        placeholder: String,
        text: Binding<String>,
        isSecure: Bool,
        isURL: Bool
    ) -> some View {
        VStack(alignment: .leading, spacing: 7) {
            Text(title)
                .font(.caption.weight(.semibold))
                .foregroundStyle(ConfluoColors.textSecondary)

            HStack(spacing: 10) {
                Image(systemName: systemImage)
                    .font(.subheadline)
                    .foregroundStyle(ConfluoColors.primaryBright)
                    .frame(width: 20)

                if isSecure && !showPassword {
                    SecureField(placeholder, text: text)
                        .textFieldStyle(.plain)
                        .foregroundStyle(ConfluoColors.textPrimary)
                        .onSubmit {
                            if canSubmit {
                                Task {
                                    await store.login(
                                        homeserver: homeserver,
                                        username: username,
                                        password: password
                                    )
                                }
                            }
                        }
                } else {
                    TextField(placeholder, text: text)
                        .textFieldStyle(.plain)
                        .foregroundStyle(ConfluoColors.textPrimary)
                        .autocorrectionDisabled(true)
                        #if os(iOS)
                        .textInputAutocapitalization(.never)
                        .keyboardType(isURL ? .URL : .default)
                        #endif
                }

                if isSecure {
                    Button {
                        showPassword.toggle()
                    } label: {
                        Image(systemName: showPassword ? "eye.slash.fill" : "eye.fill")
                            .font(.caption)
                            .foregroundStyle(ConfluoColors.textSecondary)
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(.horizontal, 14)
            .frame(height: 46)
            .background(
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .fill(ConfluoColors.surfaceElevated)
                    .overlay(
                        RoundedRectangle(cornerRadius: 12, style: .continuous)
                            .strokeBorder(ConfluoColors.divider, lineWidth: 1)
                    )
            )
        }
    }
}

#if os(macOS)
private struct MacResetPasswordSheet: View {
    let initialUsername: String
    let onSuccess: (String, String, String) -> Void
    let onCancel: () -> Void

    @State private var isSshRemote: Bool = UserDefaults.standard.bool(forKey: "confluo.backendIsSsh")
    @State private var sshHost: String = UserDefaults.standard.string(forKey: "confluo.backendSshHost") ?? ""
    @State private var accountUser: String = ""
    @State private var newPassword: String = ""
    @State private var confirmPassword: String = ""
    @State private var statusMessage: String?
    @State private var errorMessage: String?
    @State private var isRunning: Bool = false

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            Text("Reimposta password sul server")
                .font(.title3.bold())

            Text("Aggiorna la password del tuo account Matrix direttamente sul server Confluo (Docker locale o via SSH).")
                .font(.caption)
                .foregroundStyle(.secondary)

            Picker("Destinazione", selection: $isSshRemote) {
                Text("Questo Mac (Docker locale)").tag(false)
                Text("Server remoto (SSH)").tag(true)
            }
            .pickerStyle(.segmented)
            .disabled(isRunning)

            if isSshRemote {
                TextField("Host SSH (es. user@192.168.1.10)", text: $sshHost)
                    .textFieldStyle(.roundedBorder)
                    .disabled(isRunning)
            }

            TextField("Username o Matrix ID", text: $accountUser)
                .textFieldStyle(.roundedBorder)
                .disabled(isRunning)

            SecureField("Nuova password (min. 8 caratteri)", text: $newPassword)
                .textFieldStyle(.roundedBorder)
                .disabled(isRunning)

            SecureField("Conferma nuova password", text: $confirmPassword)
                .textFieldStyle(.roundedBorder)
                .disabled(isRunning)

            if let statusMessage {
                HStack(spacing: 8) {
                    if isRunning {
                        ProgressView().controlSize(.small)
                    }
                    Text(statusMessage)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }

            if let errorMessage {
                Text(errorMessage)
                    .font(.caption)
                    .foregroundStyle(.red)
                    .fixedSize(horizontal: false, vertical: true)
            }

            HStack {
                Spacer()
                Button("Annulla", action: onCancel)
                    .disabled(isRunning)
                Button("Reimposta password") {
                    submitReset()
                }
                .buttonStyle(.borderedProminent)
                .disabled(isRunning)
            }
        }
        .padding(20)
        .frame(minWidth: 420)
        .onAppear {
            let trimmed = initialUsername.trimmingCharacters(in: .whitespacesAndNewlines)
            accountUser = trimmed.isEmpty ? "lorenzo" : trimmed
        }
    }

    private func submitReset() {
        errorMessage = nil
        let trimmedUser = accountUser.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmedUser.isEmpty else {
            errorMessage = "Inserisci lo username dell'account."
            return
        }
        if let err = BackendSetupRunner.validateAdminPassword(password: newPassword, confirm: confirmPassword) {
            errorMessage = err
            return
        }

        let target: BackendSetupTarget
        let trimmedSsh = sshHost.trimmingCharacters(in: .whitespacesAndNewlines)
        if isSshRemote {
            guard !trimmedSsh.isEmpty else {
                errorMessage = "Inserisci l'host SSH (es. user@192.168.1.10)."
                return
            }
            target = .sshRemote(destination: trimmedSsh, remoteScript: "~/confluo/backend/confluo_setup.py")
        } else {
            guard let scriptPath = BackendSetupRunner.locateLocalSetupScript() else {
                errorMessage = "Script backend/confluo_setup.py non trovato in locale."
                return
            }
            target = .localDocker(scriptPath: scriptPath)
        }

        isRunning = true
        statusMessage = "Aggiornamento password sul server…"
        let chosenPassword = newPassword
        Task { @MainActor in
            do {
                let readyEvent = try await BackendSetupRunner.resetPassword(
                    target: target,
                    username: trimmedUser,
                    newPassword: chosenPassword
                ) { ev in
                    if ev.event == "step", let msg = ev.message, !msg.isEmpty {
                        statusMessage = msg
                    }
                }
                let readyHomeserver = readyEvent?.homeserver ?? ""
                let readyUsername = (readyEvent?.username?.isEmpty == false ? readyEvent?.username : nil) ?? trimmedUser
                UserDefaults.standard.set(isSshRemote, forKey: "confluo.backendIsSsh")
                UserDefaults.standard.set(isSshRemote ? trimmedSsh : "", forKey: "confluo.backendSshHost")
                isRunning = false
                onSuccess(readyHomeserver, readyUsername, chosenPassword)
            } catch {
                isRunning = false
                statusMessage = nil
                errorMessage = error.localizedDescription
            }
        }
    }
}
#endif

#if os(iOS)
private struct IOSForgotPasswordSheet: View {
    let username: String
    let onOpenPairing: () -> Void
    let onClose: () -> Void

    @State private var copied: Bool = false

    private var commandText: String {
        BackendSetupRunner.resetPasswordManualCommand(username: username)
    }

    var body: some View {
        NavigationStack {
            VStack(alignment: .leading, spacing: 14) {
                Text("La password del tuo account Matrix è gestita direttamente dal tuo server Confluo.")
                    .font(.subheadline)
                    .foregroundStyle(.secondary)

                Text("1. Dal client Confluo Desktop (Linux, Windows o macOS) clicca \"Password dimenticata? Reimposta sul server…\" oppure genera un nuovo QR di pairing da Impostazioni → Collega telefono.")
                    .font(.subheadline)

                Text("2. Oppure esegui questo comando sul PC/server dove gira Confluo:")
                    .font(.subheadline)

                Text(commandText)
                    .font(.system(.caption, design: .monospaced))
                    .textSelection(.enabled)
                    .padding(12)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(
                        RoundedRectangle(cornerRadius: 10, style: .continuous)
                            .fill(Color.secondary.opacity(0.14))
                    )

                HStack(spacing: 12) {
                    Button {
                        UIPasteboard.general.string = commandText
                        copied = true
                    } label: {
                        Label(copied ? "Comando copiato" : "Copia comando", systemImage: copied ? "checkmark" : "doc.on.doc")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(ConfluoColors.primary)

                    Button("Usa QR / Link") {
                        onOpenPairing()
                    }
                    .buttonStyle(.bordered)
                }

                Spacer()
            }
            .padding(20)
            .navigationTitle("Password dimenticata")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Chiudi", action: onClose)
                }
            }
        }
    }
}

private struct QRCodeScannerSheet: View {
    let onScanned: (String) -> Void
    let onError: (String) -> Void
    let onCancel: () -> Void

    var body: some View {
        NavigationStack {
            QRCodeScannerRepresentable(onScanned: onScanned, onError: onError)
                .ignoresSafeArea()
                .navigationTitle("Scansiona QR Confluo")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Chiudi", action: onCancel)
                    }
                }
        }
    }
}

private struct QRCodeScannerRepresentable: UIViewControllerRepresentable {
    let onScanned: (String) -> Void
    let onError: (String) -> Void

    func makeUIViewController(context: Context) -> QRCodeScannerViewController {
        QRCodeScannerViewController(onScanned: onScanned, onError: onError)
    }

    func updateUIViewController(_ uiViewController: QRCodeScannerViewController, context: Context) {}
}

private final class QRCodeScannerViewController: UIViewController, AVCaptureMetadataOutputObjectsDelegate {
    private let onScanned: (String) -> Void
    private let onError: (String) -> Void
    private let captureSession = AVCaptureSession()
    private let sessionQueue = DispatchQueue(label: "it.farnararo.confluo.qr.session")
    private var previewLayer: AVCaptureVideoPreviewLayer?
    private var didFinish = false

    init(onScanned: @escaping (String) -> Void, onError: @escaping (String) -> Void) {
        self.onScanned = onScanned
        self.onError = onError
        super.init(nibName: nil, bundle: nil)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    private func reportError(_ message: String) {
        DispatchQueue.main.async { [weak self] in
            self?.onError(message)
        }
    }

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .black

        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .authorized:
            configureSession()
        case .notDetermined:
            AVCaptureDevice.requestAccess(for: .video) { [weak self] granted in
                DispatchQueue.main.async {
                    guard let self else { return }
                    if granted {
                        self.configureSession()
                    } else {
                        self.reportError("Permesso fotocamera negato. Abilitalo nelle Impostazioni o incolla il link.")
                    }
                }
            }
        default:
            reportError("Permesso fotocamera negato. Abilitalo nelle Impostazioni o incolla il link.")
        }
    }

    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        previewLayer?.frame = view.layer.bounds
    }

    override func viewWillDisappear(_ animated: Bool) {
        super.viewWillDisappear(animated)
        sessionQueue.async { [captureSession] in
            if captureSession.isRunning {
                captureSession.stopRunning()
            }
        }
    }

    private func configureSession() {
        guard let device = AVCaptureDevice.default(for: .video),
              let input = try? AVCaptureDeviceInput(device: device),
              captureSession.canAddInput(input) else {
            reportError("Fotocamera non disponibile su questo dispositivo.")
            return
        }
        captureSession.addInput(input)

        let metadataOutput = AVCaptureMetadataOutput()
        guard captureSession.canAddOutput(metadataOutput) else {
            reportError("Scanner QR non disponibile su questo dispositivo.")
            return
        }
        captureSession.addOutput(metadataOutput)
        guard metadataOutput.availableMetadataObjectTypes.contains(.qr) else {
            reportError("Scansione QR non supportata da questa fotocamera.")
            return
        }
        metadataOutput.setMetadataObjectsDelegate(self, queue: DispatchQueue.main)
        metadataOutput.metadataObjectTypes = [.qr]

        let layer = AVCaptureVideoPreviewLayer(session: captureSession)
        layer.frame = view.layer.bounds
        layer.videoGravity = .resizeAspectFill
        view.layer.addSublayer(layer)
        previewLayer = layer

        sessionQueue.async { [captureSession] in
            if !captureSession.isRunning {
                captureSession.startRunning()
            }
        }
    }

    func metadataOutput(
        _ output: AVCaptureMetadataOutput,
        didOutput metadataObjects: [AVMetadataObject],
        from connection: AVCaptureConnection
    ) {
        guard !didFinish,
              let obj = metadataObjects.first as? AVMetadataMachineReadableCodeObject,
              let value = obj.stringValue,
              !value.isEmpty else {
            return
        }
        didFinish = true
        sessionQueue.async { [captureSession] in
            if captureSession.isRunning {
                captureSession.stopRunning()
            }
        }
        onScanned(value)
    }
}
#endif
