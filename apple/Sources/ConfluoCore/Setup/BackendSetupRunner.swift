import Foundation

public enum BackendAccessMode: String, CaseIterable, Sendable {
    case relay
    case tailscale
    case domain
}

public enum BackendSetupTarget: Equatable, Sendable {
    case localDocker(scriptPath: String)
    case sshRemote(destination: String, remoteScript: String)
}

public struct BackendSetupRequest: Equatable, Sendable {
    public let target: BackendSetupTarget
    public let accessMode: BackendAccessMode
    public let domain: String
    public let adminUser: String
    public let adminPassword: String
    public let profiles: [String]
    public let relayUrl: String

    public init(
        target: BackendSetupTarget,
        accessMode: BackendAccessMode = .relay,
        domain: String = "",
        adminUser: String = "lorenzo",
        adminPassword: String = "",
        profiles: [String] = [],
        relayUrl: String = "https://relay.getconfluo.it"
    ) {
        self.target = target
        self.accessMode = accessMode
        self.domain = domain
        self.adminUser = adminUser
        self.adminPassword = adminPassword
        self.profiles = profiles
        self.relayUrl = relayUrl
    }
}

public struct BackendSetupEvent: Decodable, Equatable, Sendable {
    public let event: String
    public let step: Int?
    public let total: Int?
    public let id: String?
    public let message: String?
    public let homeserver: String?
    public let username: String?
    public let adminPassword: String?
    public let pairingUri: String?
    public let relayTrialExpires: String?

    enum CodingKeys: String, CodingKey {
        case event, step, total, id, message, homeserver, username
        case adminPassword = "admin_password"
        case pairingUri = "pairing_uri"
        case relayTrialExpires = "relay_trial_expires"
    }
}

public enum BackendSetupRunner {
    public static func buildCommand(for req: BackendSetupRequest) -> (executable: String, arguments: [String]) {
        var pyArgs: [String] = [
            "--non-interactive",
            "--json-events",
            "--access-mode", req.accessMode.rawValue,
            "--admin-user", req.adminUser.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "lorenzo" : req.adminUser,
        ]
        if !req.domain.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            pyArgs += ["--domain", req.domain.trimmingCharacters(in: .whitespacesAndNewlines)]
        }
        if !req.adminPassword.isEmpty {
            pyArgs += ["--admin-password-stdin"]
        }
        if !req.profiles.isEmpty {
            pyArgs += ["--profiles", req.profiles.joined(separator: ",")]
        }
        if req.accessMode == .relay && !req.relayUrl.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            pyArgs += ["--relay-url", req.relayUrl.trimmingCharacters(in: .whitespacesAndNewlines)]
        }

        switch req.target {
        case .localDocker(let scriptPath):
            return ("/usr/bin/env", ["python3", scriptPath] + pyArgs)
        case .sshRemote(let destination, let remoteScript):
            let scriptArg = remoteScript.hasPrefix("~/")
                ? "\"$HOME/\"\(shellQuote(String(remoteScript.dropFirst(2))))"
                : shellQuote(remoteScript)
            let quoted = (["python3", scriptArg] + pyArgs.map(shellQuote)).joined(separator: " ")
            return ("/usr/bin/ssh", ["-o", "BatchMode=yes", "--", destination, quoted])
        }
    }

    public static func dockerProfile(for network: BridgeNetwork) -> String? {
        switch network {
        case .whatsapp: return "whatsapp"
        case .telegram: return "telegram"
        case .signal: return "signal"
        case .messenger: return "meta"
        case .instagram: return "instagram"
        case .discord: return "discord"
        case .linkedin: return "linkedin"
        case .googleMessages: return "gmessages"
        case .slack: return "slack"
        case .subito, .vinted, .ebay, .wallapop, .airbnb: return "custom"
        case .claude, .chatgpt, .grok, .muse: return "ai"
        default: return nil
        }
    }

    public static func validateAdminPassword(password: String, confirm: String) -> String? {
        if password.count < 8 {
            return "La password admin deve avere almeno 8 caratteri."
        }
        if password != confirm {
            return "Le due password non coincidono."
        }
        return nil
    }

    public static func buildResetPasswordCommand(
        target: BackendSetupTarget,
        username: String
    ) -> (executable: String, arguments: [String]) {
        let trimmedUser = username.trimmingCharacters(in: .whitespacesAndNewlines)
        let pyArgs: [String] = [
            "--reset-password",
            "--admin-user", trimmedUser.isEmpty ? "lorenzo" : trimmedUser,
            "--admin-password-stdin",
            "--json-events",
        ]
        switch target {
        case .localDocker(let scriptPath):
            return ("/usr/bin/env", ["python3", scriptPath] + pyArgs)
        case .sshRemote(let destination, let remoteScript):
            let scriptArg = remoteScript.hasPrefix("~/")
                ? "\"$HOME/\"\(shellQuote(String(remoteScript.dropFirst(2))))"
                : shellQuote(remoteScript)
            let quoted = (["python3", scriptArg] + pyArgs.map(shellQuote)).joined(separator: " ")
            return ("/usr/bin/ssh", ["-o", "BatchMode=yes", "--", destination, quoted])
        }
    }

    public static func resetPasswordManualCommand(username: String) -> String {
        let trimmed = username.trimmingCharacters(in: .whitespacesAndNewlines)
        let userArg = trimmed.isEmpty ? "lorenzo" : trimmed
        let safeUser = userArg.allSatisfy({ $0.isASCII && ($0.isLetter || $0.isNumber || $0 == "_" || $0 == "-" || $0 == "." || $0 == "@" || $0 == ":") })
            ? userArg
            : shellQuote(userArg)
        return "python3 backend/confluo_setup.py --reset-password --admin-user \(safeUser)"
    }

    public static func validateTelegramCredentials(apiId: String, apiHash: String) -> String? {
        let id = apiId.trimmingCharacters(in: .whitespacesAndNewlines)
        let hash = apiHash.trimmingCharacters(in: .whitespacesAndNewlines)
        if id.isEmpty {
            return "Inserisci l'App api_id ottenuto da my.telegram.org/apps."
        }
        if !id.allSatisfy({ $0.isASCII && $0.isNumber }) {
            return "L'App api_id deve contenere solo cifre."
        }
        if hash.isEmpty {
            return "Inserisci l'App api_hash ottenuto da my.telegram.org/apps."
        }
        if hash.contains(where: \.isWhitespace) {
            return "L'App api_hash non deve contenere spazi."
        }
        return nil
    }

    public static func buildAddProfileCommand(
        target: BackendSetupTarget,
        profile: String,
        telegramApiId: String = "",
        telegramApiHash: String = ""
    ) -> (executable: String, arguments: [String]) {
        var pyArgs = ["--add-profile", profile.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(), "--json-events"]
        let id = telegramApiId.trimmingCharacters(in: .whitespacesAndNewlines)
        let hash = telegramApiHash.trimmingCharacters(in: .whitespacesAndNewlines)
        if !id.isEmpty {
            pyArgs += ["--telegram-api-id", id]
        }
        if !hash.isEmpty {
            pyArgs += ["--telegram-api-hash", hash]
        }
        switch target {
        case .localDocker(let scriptPath):
            return ("/usr/bin/env", ["python3", scriptPath] + pyArgs)
        case .sshRemote(let destination, let remoteScript):
            let scriptArg = remoteScript.hasPrefix("~/")
                ? "\"$HOME/\"\(shellQuote(String(remoteScript.dropFirst(2))))"
                : shellQuote(remoteScript)
            let quoted = (["python3", scriptArg] + pyArgs.map(shellQuote)).joined(separator: " ")
            return ("/usr/bin/ssh", ["-o", "BatchMode=yes", "--", destination, quoted])
        }
    }

    #if os(macOS)
    private static let bundleFingerprintFile = ".confluo-bundle-fingerprint"
    private static let managedBackendSubdirs = ["ai-bot", "custom-bridge", "stt", "relay"]

    private static func userBackendDirectory(fileManager: FileManager = .default) -> URL? {
        guard let appSupport = fileManager.urls(for: .applicationSupportDirectory, in: .userDomainMask).first else {
            return nil
        }
        return appSupport
            .appendingPathComponent("Confluo", isDirectory: true)
            .appendingPathComponent("backend", isDirectory: true)
    }

    private static func computeBundleFingerprint(
        for resolvedSource: URL,
        fileManager: FileManager
    ) -> String {
        let sourceBase = resolvedSource.path.hasSuffix("/") ? resolvedSource.path : resolvedSource.path + "/"
        var items: [(String, URL)] = []
        if let enumerator = fileManager.enumerator(
            at: resolvedSource,
            includingPropertiesForKeys: [.isDirectoryKey, .isSymbolicLinkKey],
            options: []
        ) {
            for case let itemURL as URL in enumerator {
                let values = try? itemURL.resourceValues(forKeys: [.isDirectoryKey, .isSymbolicLinkKey])
                if values?.isSymbolicLink == true { continue }
                let resolvedPath = itemURL.resolvingSymlinksInPath().standardizedFileURL.path
                guard resolvedPath.hasPrefix(sourceBase) else { continue }
                let relPath = String(resolvedPath.dropFirst(sourceBase.count))
                if relPath.isEmpty { continue }
                if relPath == "data" || relPath.hasPrefix("data/") {
                    if values?.isDirectory == true {
                        enumerator.skipDescendants()
                    }
                    continue
                }
                if relPath == ".env" || values?.isDirectory == true { continue }
                items.append((relPath, itemURL))
            }
        }
        items.sort { $0.0 < $1.0 }

        var hash: UInt64 = 0xcbf29ce484222325
        func mix(_ bytes: [UInt8]) {
            for b in bytes {
                hash ^= UInt64(b)
                hash = hash &* 0x100000001b3
            }
        }
        for (relPath, url) in items {
            mix(Array(relPath.utf8))
            mix([0])
            if let data = try? Data(contentsOf: url) {
                mix(Array(data))
            }
        }
        return String(format: "%016llx", hash)
    }

    internal static func materializeBundledBackend(
        from sourceDir: URL,
        to targetDir: URL,
        fileManager: FileManager = .default
    ) throws -> URL {
        let resolvedSource = sourceDir.resolvingSymlinksInPath().standardizedFileURL
        let sourceBase = resolvedSource.path.hasSuffix("/") ? resolvedSource.path : resolvedSource.path + "/"
        let scriptURL = targetDir.appendingPathComponent("confluo_setup.py")
        let markerURL = targetDir.appendingPathComponent(bundleFingerprintFile)
        let fingerprint = computeBundleFingerprint(for: resolvedSource, fileManager: fileManager)

        try fileManager.createDirectory(at: targetDir, withIntermediateDirectories: true)
        if fileManager.fileExists(atPath: scriptURL.path),
           let existing = try? String(contentsOf: markerURL, encoding: .utf8),
           existing.trimmingCharacters(in: .whitespacesAndNewlines) == fingerprint {
            return scriptURL
        }

        for subdir in managedBackendSubdirs {
            let dirURL = targetDir.appendingPathComponent(subdir, isDirectory: true)
            if fileManager.fileExists(atPath: dirURL.path) {
                try? fileManager.removeItem(at: dirURL)
            }
        }

        guard let enumerator = fileManager.enumerator(
            at: resolvedSource,
            includingPropertiesForKeys: [.isDirectoryKey, .isSymbolicLinkKey],
            options: []
        ) else {
            return scriptURL
        }
        for case let itemURL as URL in enumerator {
            let values = try? itemURL.resourceValues(forKeys: [.isDirectoryKey, .isSymbolicLinkKey])
            if values?.isSymbolicLink == true { continue }
            let resolvedPath = itemURL.resolvingSymlinksInPath().standardizedFileURL.path
            guard resolvedPath.hasPrefix(sourceBase) else { continue }
            let relPath = String(resolvedPath.dropFirst(sourceBase.count))
            if relPath.isEmpty { continue }

            // Never touch user runtime state if it somehow appears.
            if relPath == "data" || relPath.hasPrefix("data/") {
                if values?.isDirectory == true {
                    enumerator.skipDescendants()
                }
                continue
            }
            if relPath == ".env" { continue }

            let isDir = values?.isDirectory ?? false
            let destURL = targetDir.appendingPathComponent(relPath, isDirectory: isDir)
            if isDir {
                try fileManager.createDirectory(at: destURL, withIntermediateDirectories: true)
            } else {
                try fileManager.createDirectory(
                    at: destURL.deletingLastPathComponent(),
                    withIntermediateDirectories: true
                )
                if fileManager.fileExists(atPath: destURL.path) {
                    try fileManager.removeItem(at: destURL)
                }
                try fileManager.copyItem(at: itemURL, to: destURL)
            }
        }
        try fingerprint.write(to: markerURL, atomically: true, encoding: .utf8)
        return scriptURL
    }

    public static func locateLocalSetupScript() -> String? {
        let fm = FileManager.default
        let env = ProcessInfo.processInfo.environment
        if let explicit = env["CONFLUO_SETUP_SCRIPT"]?.trimmingCharacters(in: .whitespacesAndNewlines),
           !explicit.isEmpty,
           fm.fileExists(atPath: explicit) {
            return explicit
        }
        if let backendDir = env["CONFLUO_BACKEND_DIR"]?.trimmingCharacters(in: .whitespacesAndNewlines),
           !backendDir.isEmpty {
            let candidate = URL(fileURLWithPath: backendDir)
                .appendingPathComponent("confluo_setup.py").path
            if fm.fileExists(atPath: candidate) {
                return candidate
            }
        }

        let roots: [URL] = [
            URL(fileURLWithPath: fm.currentDirectoryPath),
            Bundle.main.bundleURL.deletingLastPathComponent(),
        ]
        for root in roots {
            var dir = root
            for _ in 0..<8 {
                let candidate = dir.appendingPathComponent("backend/confluo_setup.py").path
                if fm.fileExists(atPath: candidate) {
                    return candidate
                }
                let parent = dir.deletingLastPathComponent()
                if parent.path == dir.path { break }
                dir = parent
            }
        }

        let homeCandidate = fm.homeDirectoryForCurrentUser
            .appendingPathComponent("confluo/backend/confluo_setup.py").path
        if fm.fileExists(atPath: homeCandidate) {
            return homeCandidate
        }

        if let resURL = Bundle.main.resourceURL {
            let bundledDir = resURL.appendingPathComponent("backend", isDirectory: true)
            let bundledScript = bundledDir.appendingPathComponent("confluo_setup.py")
            if fm.fileExists(atPath: bundledScript.path) {
                if let writableDir = userBackendDirectory(fileManager: fm),
                   let materialized = try? materializeBundledBackend(from: bundledDir, to: writableDir, fileManager: fm),
                   fm.fileExists(atPath: materialized.path) {
                    return materialized.path
                }
                return bundledScript.path
            }
        }

        if let writableDir = userBackendDirectory(fileManager: fm) {
            let existing = writableDir.appendingPathComponent("confluo_setup.py").path
            if fm.fileExists(atPath: existing) {
                return existing
            }
        }

        return nil
    }

    public static func isLocalBackendConfigured(scriptPath: String) -> Bool {
        let fm = FileManager.default
        let dir = URL(fileURLWithPath: scriptPath).deletingLastPathComponent()
        let envPath = dir.appendingPathComponent(".env").path
        let hsPath = dir.appendingPathComponent("data/synapse/homeserver.yaml").path
        return fm.fileExists(atPath: envPath) && fm.fileExists(atPath: hsPath)
    }

    public static func addProfile(
        target: BackendSetupTarget,
        profile: String,
        telegramApiId: String = "",
        telegramApiHash: String = "",
        onEvent: @escaping @MainActor (BackendSetupEvent) -> Void
    ) async throws {
        let cmd = buildAddProfileCommand(
            target: target,
            profile: profile,
            telegramApiId: telegramApiId,
            telegramApiHash: telegramApiHash
        )
        try await runProcess(
            cmd: cmd,
            stdinPayload: nil,
            failurePrefix: "Attivazione sorgente terminata con codice",
            onEvent: onEvent
        )
    }

    @discardableResult
    public static func resetPassword(
        target: BackendSetupTarget,
        username: String,
        newPassword: String,
        onEvent: @escaping @MainActor (BackendSetupEvent) -> Void
    ) async throws -> BackendSetupEvent? {
        let cmd = buildResetPasswordCommand(target: target, username: username)
        return try await runProcess(
            cmd: cmd,
            stdinPayload: "\(newPassword)\n",
            failurePrefix: "Reset password terminato con codice",
            onEvent: onEvent
        )
    }

    @discardableResult
    private static func runProcess(
        cmd: (executable: String, arguments: [String]),
        stdinPayload: String?,
        failurePrefix: String,
        onEvent: @escaping @MainActor (BackendSetupEvent) -> Void
    ) async throws -> BackendSetupEvent? {
        try await Task.detached(priority: .userInitiated) {
            let process = Process()
            process.executableURL = URL(fileURLWithPath: cmd.executable)
            process.arguments = cmd.arguments
            let stdoutPipe = Pipe()
            let stderrPipe = Pipe()
            process.standardOutput = stdoutPipe
            process.standardError = stderrPipe
            var stdinPipe: Pipe?
            if stdinPayload != nil {
                let pipe = Pipe()
                process.standardInput = pipe
                stdinPipe = pipe
            }
            try process.run()

            if let payload = stdinPayload, let pipe = stdinPipe {
                if let data = payload.data(using: .utf8) {
                    try? pipe.fileHandleForWriting.write(contentsOf: data)
                }
                try? pipe.fileHandleForWriting.close()
            }

            // Drain stderr concurrently to avoid pipe buffer deadlock during docker pull/build.
            let stderrTask = Task.detached(priority: .utility) {
                stderrPipe.fileHandleForReading.readDataToEndOfFile()
            }

            let stdoutHandle = stdoutPipe.fileHandleForReading
            var buffer = Data()
            var readyEvent: BackendSetupEvent?
            while true {
                let chunk = stdoutHandle.availableData
                if chunk.isEmpty { break }
                buffer.append(chunk)
                while let nl = buffer.firstIndex(of: 0x0A) {
                    let lineData = buffer.subdata(in: buffer.startIndex..<nl)
                    buffer.removeSubrange(buffer.startIndex...nl)
                    if let line = String(data: lineData, encoding: .utf8),
                       let ev = parseEventLine(line) {
                        if ev.event == "ready" {
                            readyEvent = ev
                        }
                        await MainActor.run { onEvent(ev) }
                    }
                }
            }
            if !buffer.isEmpty,
               let line = String(data: buffer, encoding: .utf8),
               let ev = parseEventLine(line) {
                if ev.event == "ready" {
                    readyEvent = ev
                }
                await MainActor.run { onEvent(ev) }
            }

            process.waitUntilExit()
            let finalErrData = await stderrTask.value
            if process.terminationStatus != 0 {
                let errText = String(data: finalErrData, encoding: .utf8)?
                    .trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
                let msg = errText.isEmpty
                    ? "\(failurePrefix) \(process.terminationStatus)."
                    : errText
                throw NSError(
                    domain: "Confluo.BackendSetup",
                    code: Int(process.terminationStatus),
                    userInfo: [NSLocalizedDescriptionKey: msg]
                )
            }
            return readyEvent
        }.value
    }
    #endif

    public static func parseEventLine(_ line: String) -> BackendSetupEvent? {
        let trimmed = line.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed.hasPrefix("{"), let data = trimmed.data(using: .utf8) else { return nil }
        return try? JSONDecoder().decode(BackendSetupEvent.self, from: data)
    }

    private static func shellQuote(_ value: String) -> String {
        "'" + value.replacingOccurrences(of: "'", with: "'\"'\"'") + "'"
    }
}
