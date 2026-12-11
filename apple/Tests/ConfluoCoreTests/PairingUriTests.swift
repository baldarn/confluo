@testable import ConfluoCore
import XCTest

final class PairingUriTests: XCTestCase {
    func testRoundtripAndExpiry() throws {
        let uri = try PairingUri.build(
            homeserver: "https://u-123.relay.confluo.app/",
            username: "lorenzo",
            loginToken: "tok_abc",
            pushUrl: "https://u-123.relay.confluo.app/_confluo/push/",
            ttlSeconds: 300,
            nowEpochSec: 1_700_000_000
        )
        XCTAssertTrue(uri.hasPrefix("confluo://pair?"))

        let parsed = try PairingUri.parse(uri, nowEpochSec: 1_700_000_120)
        XCTAssertEqual(parsed.homeserver, "https://u-123.relay.confluo.app")
        XCTAssertEqual(parsed.username, "lorenzo")
        XCTAssertEqual(parsed.loginToken, "tok_abc")
        XCTAssertEqual(parsed.pushUrl, "https://u-123.relay.confluo.app/_confluo/push")

        XCTAssertThrowsError(try PairingUri.parse(uri, nowEpochSec: 1_700_000_500)) { err in
            XCTAssertEqual(err as? PairingError, .expired)
        }
    }

    func testRejectsInsecureHomeserver() {
        XCTAssertThrowsError(
            try PairingUri.build(homeserver: "http://evil.example.com", username: "lorenzo")
        ) { err in
            XCTAssertEqual(err as? PairingError, .insecureHomeserver)
        }
    }

    func testSetupCommandBuildsRelayAndSSH() {
        let req = BackendSetupRequest(
            target: .sshRemote(destination: "user@nas", remoteScript: "~/confluo/backend/confluo_setup.py"),
            accessMode: .relay,
            adminUser: "lorenzo",
            profiles: ["whatsapp", "signal"]
        )
        let cmd = BackendSetupRunner.buildCommand(for: req)
        XCTAssertEqual(cmd.executable, "/usr/bin/ssh")
        XCTAssertTrue(cmd.arguments.last?.contains("'--access-mode' 'relay'") == true)
    }

    func testDockerProfileMappingAndAddProfileCommand() {
        XCTAssertEqual(BackendSetupRunner.dockerProfile(for: .whatsapp), "whatsapp")
        XCTAssertEqual(BackendSetupRunner.dockerProfile(for: .messenger), "meta")
        XCTAssertEqual(BackendSetupRunner.dockerProfile(for: .subito), "custom")
        XCTAssertEqual(BackendSetupRunner.dockerProfile(for: .claude), "ai")
        XCTAssertNil(BackendSetupRunner.dockerProfile(for: .matrix))

        let local = BackendSetupRunner.buildAddProfileCommand(
            target: .localDocker(scriptPath: "backend/confluo_setup.py"),
            profile: "signal"
        )
        XCTAssertEqual(local.executable, "/usr/bin/env")
        XCTAssertTrue(local.arguments.contains("--add-profile"))
        XCTAssertTrue(local.arguments.contains("signal"))

        let ssh = BackendSetupRunner.buildAddProfileCommand(
            target: .sshRemote(destination: "user@nas", remoteScript: "~/confluo/backend/confluo_setup.py"),
            profile: "instagram"
        )
        XCTAssertEqual(ssh.executable, "/usr/bin/ssh")
        XCTAssertTrue(ssh.arguments.last?.contains("'--add-profile' 'instagram'") == true)

        let tg = BackendSetupRunner.buildAddProfileCommand(
            target: .localDocker(scriptPath: "backend/confluo_setup.py"),
            profile: "telegram",
            telegramApiId: "123456",
            telegramApiHash: "abcdef1234"
        )
        XCTAssertTrue(tg.arguments.contains("--telegram-api-id"))
        XCTAssertTrue(tg.arguments.contains("123456"))
        XCTAssertTrue(tg.arguments.contains("--telegram-api-hash"))
        XCTAssertTrue(tg.arguments.contains("abcdef1234"))
    }

    func testValidatesTelegramApiCredentials() {
        XCTAssertNotNil(BackendSetupRunner.validateTelegramCredentials(apiId: "", apiHash: "abc"))
        XCTAssertNotNil(BackendSetupRunner.validateTelegramCredentials(apiId: "12a4", apiHash: "abc"))
        XCTAssertNotNil(BackendSetupRunner.validateTelegramCredentials(apiId: "12345", apiHash: ""))
        XCTAssertNotNil(BackendSetupRunner.validateTelegramCredentials(apiId: "12345", apiHash: "ab cd"))
        XCTAssertNil(BackendSetupRunner.validateTelegramCredentials(apiId: " 12345 ", apiHash: " deadbeef "))
    }

    func testValidatesAdminPasswordAndConfirm() {
        XCTAssertNotNil(BackendSetupRunner.validateAdminPassword(password: "", confirm: ""))
        XCTAssertNotNil(BackendSetupRunner.validateAdminPassword(password: "short77", confirm: "short77"))
        XCTAssertNotNil(BackendSetupRunner.validateAdminPassword(password: "StrongPass1", confirm: ""))
        XCTAssertNotNil(BackendSetupRunner.validateAdminPassword(password: "StrongPass1", confirm: "Different1"))
        XCTAssertNil(BackendSetupRunner.validateAdminPassword(password: "StrongPass1", confirm: "StrongPass1"))
    }

    func testSetupCommandUsesStdinForAdminPassword() {
        let localReq = BackendSetupRequest(
            target: .localDocker(scriptPath: "backend/confluo_setup.py"),
            accessMode: .relay,
            adminUser: "lorenzo",
            adminPassword: "SecretPassword123"
        )
        let localCmd = BackendSetupRunner.buildCommand(for: localReq)
        XCTAssertEqual(localCmd.executable, "/usr/bin/env")
        XCTAssertTrue(localCmd.arguments.contains("--admin-password-stdin"))
        XCTAssertFalse(localCmd.arguments.contains("--admin-password"))
        XCTAssertFalse(localCmd.arguments.contains("SecretPassword123"))

        let sshReq = BackendSetupRequest(
            target: .sshRemote(destination: "user@nas", remoteScript: "~/confluo/backend/confluo_setup.py"),
            accessMode: .relay,
            adminUser: "lorenzo",
            adminPassword: "SecretPassword123"
        )
        let sshCmd = BackendSetupRunner.buildCommand(for: sshReq)
        XCTAssertEqual(sshCmd.executable, "/usr/bin/ssh")
        XCTAssertTrue(sshCmd.arguments.last?.contains("'--admin-password-stdin'") == true)
        XCTAssertFalse(sshCmd.arguments.last?.contains("SecretPassword123") == true)
    }

    func testResetPasswordCommandsForLocalAndSSH() {
        let local = BackendSetupRunner.buildResetPasswordCommand(
            target: .localDocker(scriptPath: "backend/confluo_setup.py"),
            username: "lorenzo"
        )
        XCTAssertEqual(local.executable, "/usr/bin/env")
        XCTAssertTrue(local.arguments.contains("--reset-password"))
        XCTAssertTrue(local.arguments.contains("--admin-user"))
        XCTAssertTrue(local.arguments.contains("lorenzo"))
        XCTAssertTrue(local.arguments.contains("--admin-password-stdin"))
        XCTAssertTrue(local.arguments.contains("--json-events"))

        let ssh = BackendSetupRunner.buildResetPasswordCommand(
            target: .sshRemote(destination: "user@nas", remoteScript: "~/confluo/backend/confluo_setup.py"),
            username: "@lorenzo:example.it"
        )
        XCTAssertEqual(ssh.executable, "/usr/bin/ssh")
        XCTAssertTrue(ssh.arguments.last?.contains("'--reset-password'") == true)
        XCTAssertTrue(ssh.arguments.last?.contains("'--admin-password-stdin'") == true)
        XCTAssertTrue(ssh.arguments.last?.contains("'@lorenzo:example.it'") == true)

        XCTAssertEqual(
            BackendSetupRunner.resetPasswordManualCommand(username: "lorenzo"),
            "python3 backend/confluo_setup.py --reset-password --admin-user lorenzo"
        )
        XCTAssertEqual(
            BackendSetupRunner.resetPasswordManualCommand(username: ""),
            "python3 backend/confluo_setup.py --reset-password --admin-user lorenzo"
        )
    }

    #if os(macOS)
    func testMaterializeBundledBackendPreservesUserState() throws {
        let fm = FileManager.default
        let base = fm.temporaryDirectory.appendingPathComponent("confluo-macos-backend-\(UUID().uuidString)")
        let source = base.appendingPathComponent("bundle", isDirectory: true)
        let target = base.appendingPathComponent("writable", isDirectory: true)
        defer { try? fm.removeItem(at: base) }

        try fm.createDirectory(at: source.appendingPathComponent("relay", isDirectory: true), withIntermediateDirectories: true)
        try "#!/usr/bin/env python3\n# v2\n".write(
            to: source.appendingPathComponent("confluo_setup.py"),
            atomically: true,
            encoding: .utf8
        )
        try "FROM golang:1.22\n".write(
            to: source.appendingPathComponent("relay/Dockerfile"),
            atomically: true,
            encoding: .utf8
        )

        try fm.createDirectory(at: target.appendingPathComponent("data/synapse", isDirectory: true), withIntermediateDirectories: true)
        try "ADMIN_USER=lorenzo\n".write(
            to: target.appendingPathComponent(".env"),
            atomically: true,
            encoding: .utf8
        )
        try "server_name: test\n".write(
            to: target.appendingPathComponent("data/synapse/homeserver.yaml"),
            atomically: true,
            encoding: .utf8
        )

        let scriptURL = try BackendSetupRunner.materializeBundledBackend(from: source, to: target)
        XCTAssertTrue(fm.fileExists(atPath: scriptURL.path))
        XCTAssertTrue(fm.fileExists(atPath: target.appendingPathComponent("relay/Dockerfile").path))
        XCTAssertEqual(
            try String(contentsOf: target.appendingPathComponent(".env"), encoding: .utf8),
            "ADMIN_USER=lorenzo\n"
        )
        XCTAssertEqual(
            try String(contentsOf: target.appendingPathComponent("data/synapse/homeserver.yaml"), encoding: .utf8),
            "server_name: test\n"
        )
    }
    #endif
}
