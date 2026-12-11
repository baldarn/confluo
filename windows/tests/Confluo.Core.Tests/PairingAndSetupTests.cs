using Confluo.Core.Models;
using Confluo.Core.Pairing;
using Confluo.Core.Setup;
using Xunit;

namespace Confluo.Core.Tests;

public class PairingAndSetupTests
{
    [Fact]
    public void PairingUri_RoundtripAndExpiry()
    {
        var uri = PairingUri.Build(
            "https://u-123.relay.confluo.app/",
            "lorenzo",
            loginToken: "tok_abc",
            pushUrl: "https://u-123.relay.confluo.app/_confluo/push/",
            ttlSeconds: 300,
            nowEpochSec: 1_700_000_000);

        Assert.StartsWith("confluo://pair?", uri);

        var parsed = PairingUri.Parse(uri, nowEpochSec: 1_700_000_100);
        Assert.Equal("https://u-123.relay.confluo.app", parsed.Homeserver);
        Assert.Equal("lorenzo", parsed.Username);
        Assert.Equal("tok_abc", parsed.LoginToken);
        Assert.Equal("https://u-123.relay.confluo.app/_confluo/push", parsed.PushUrl);

        Assert.Throws<FormatException>(() => PairingUri.Parse(uri, nowEpochSec: 1_700_000_500));

        var png = PairingUri.RenderQrPng(uri);
        Assert.True(png.Length > 100);
        Assert.Equal(0x89, png[0]);
        Assert.Equal(0x50, png[1]);
        Assert.Equal(0x4E, png[2]);
        Assert.Equal(0x47, png[3]);
    }

    [Fact]
    public void PairingUri_RejectsInsecureHomeserver()
    {
        Assert.Throws<ArgumentException>(() =>
            PairingUri.Build("http://evil.example.com", "lorenzo"));
    }

    [Fact]
    public void BackendSetupRunner_BuildsRelayAndSshCommands()
    {
        var req = new BackendSetupRequest(
            IsSshRemote: true,
            ScriptOrRemoteTarget: "user@nas",
            AccessMode: BackendAccessMode.Relay,
            AdminUser: "lorenzo",
            Profiles: new[] { "whatsapp", "signal" });

        var (file, args) = BackendSetupRunner.BuildCommand(req);
        Assert.Equal("ssh", file);
        Assert.Contains("user@nas", args);
        Assert.Contains("'--access-mode' 'relay'", args[^1]);
    }

    [Fact]
    public void BackendSetupRunner_MapsDockerProfilesAndBuildsAddProfileCommand()
    {
        Assert.Equal("whatsapp", BackendSetupRunner.DockerProfileFor(BridgeNetwork.WhatsApp));
        Assert.Equal("meta", BackendSetupRunner.DockerProfileFor(BridgeNetwork.Messenger));
        Assert.Equal("custom", BackendSetupRunner.DockerProfileFor(BridgeNetwork.Subito));
        Assert.Equal("ai", BackendSetupRunner.DockerProfileFor(BridgeNetwork.Claude));
        Assert.Null(BackendSetupRunner.DockerProfileFor(BridgeNetwork.Matrix));

        var (localBin, localArgs) = BackendSetupRunner.BuildAddProfileCommand(false, "backend/confluo_setup.py", "signal");
        Assert.Equal("python", localBin);
        Assert.Contains("--add-profile", localArgs);
        Assert.Contains("signal", localArgs);
        Assert.Contains("--json-events", localArgs);

        var (sshBin, sshArgs) = BackendSetupRunner.BuildAddProfileCommand(true, "user@nas", "instagram");
        Assert.Equal("ssh", sshBin);
        Assert.Contains("user@nas", sshArgs);
        Assert.Contains("'--add-profile' 'instagram'", sshArgs[^1]);

        var (_, tgArgs) = BackendSetupRunner.BuildAddProfileCommand(
            false,
            "backend/confluo_setup.py",
            "telegram",
            telegramApiId: "123456",
            telegramApiHash: "abcdef1234");
        Assert.Contains("--telegram-api-id", tgArgs);
        Assert.Contains("123456", tgArgs);
        Assert.Contains("--telegram-api-hash", tgArgs);
        Assert.Contains("abcdef1234", tgArgs);
    }

    [Fact]
    public void BackendSetupRunner_ValidatesTelegramCredentials()
    {
        Assert.NotNull(BackendSetupRunner.ValidateTelegramCredentials("", "abc"));
        Assert.NotNull(BackendSetupRunner.ValidateTelegramCredentials("12a4", "abc"));
        Assert.NotNull(BackendSetupRunner.ValidateTelegramCredentials("12345", ""));
        Assert.NotNull(BackendSetupRunner.ValidateTelegramCredentials("12345", "ab cd"));
        Assert.Null(BackendSetupRunner.ValidateTelegramCredentials(" 12345 ", " deadbeef "));
    }

    [Fact]
    public void BackendSetupRunner_ValidatesAdminPasswordAndConfirm()
    {
        Assert.NotNull(BackendSetupRunner.ValidateAdminPassword("", ""));
        Assert.NotNull(BackendSetupRunner.ValidateAdminPassword("short77", "short77"));
        Assert.NotNull(BackendSetupRunner.ValidateAdminPassword("StrongPass1", ""));
        Assert.NotNull(BackendSetupRunner.ValidateAdminPassword("StrongPass1", "Different1"));
        Assert.Null(BackendSetupRunner.ValidateAdminPassword("StrongPass1", "StrongPass1"));
    }

    [Fact]
    public void BackendSetupRunner_UsesStdinForAdminPassword()
    {
        var localReq = new BackendSetupRequest(
            IsSshRemote: false,
            ScriptOrRemoteTarget: "backend/confluo_setup.py",
            AccessMode: BackendAccessMode.Relay,
            AdminUser: "lorenzo",
            AdminPassword: "SecretPassword123");
        var (localBin, localArgs) = BackendSetupRunner.BuildCommand(localReq);
        Assert.Equal("python", localBin);
        Assert.Contains("--admin-password-stdin", localArgs);
        Assert.DoesNotContain("--admin-password", localArgs);
        Assert.DoesNotContain("SecretPassword123", localArgs);

        var sshReq = localReq with { IsSshRemote = true, ScriptOrRemoteTarget = "user@nas" };
        var (sshBin, sshArgs) = BackendSetupRunner.BuildCommand(sshReq);
        Assert.Equal("ssh", sshBin);
        Assert.Contains("'--admin-password-stdin'", sshArgs[^1]);
        Assert.DoesNotContain("SecretPassword123", sshArgs[^1]);
    }

    [Fact]
    public void BackendSetupRunner_BuildsResetPasswordCommandForLocalAndSsh()
    {
        var (localBin, localArgs) = BackendSetupRunner.BuildResetPasswordCommand(
            isSshRemote: false,
            scriptOrRemoteTarget: "backend/confluo_setup.py",
            username: "lorenzo");
        Assert.Equal("python", localBin);
        Assert.Contains("--reset-password", localArgs);
        Assert.Contains("--admin-user", localArgs);
        Assert.Contains("lorenzo", localArgs);
        Assert.Contains("--admin-password-stdin", localArgs);
        Assert.Contains("--json-events", localArgs);

        var (sshBin, sshArgs) = BackendSetupRunner.BuildResetPasswordCommand(
            isSshRemote: true,
            scriptOrRemoteTarget: "user@nas",
            username: "@lorenzo:example.it");
        Assert.Equal("ssh", sshBin);
        Assert.Contains("user@nas", sshArgs);
        Assert.Contains("'--reset-password'", sshArgs[^1]);
        Assert.Contains("'--admin-password-stdin'", sshArgs[^1]);
        Assert.Contains("'@lorenzo:example.it'", sshArgs[^1]);
    }

    [Fact]
    public void BackendSetupRunner_LocateLocalSetupScript_PrefersConfiguredBackend()
    {
        var tempRoot = Path.Combine(Path.GetTempPath(), $"confluo-win-setup-{Guid.NewGuid():N}");
        try
        {
            var bundledDir = Path.Combine(tempRoot, "app", "backend");
            var configuredDir = Path.Combine(tempRoot, "configured", "backend");
            var synapseDir = Path.Combine(configuredDir, "data", "synapse");
            Directory.CreateDirectory(bundledDir);
            Directory.CreateDirectory(synapseDir);

            var bundledScript = Path.Combine(bundledDir, "confluo_setup.py");
            var configuredScript = Path.Combine(configuredDir, "confluo_setup.py");
            File.WriteAllText(bundledScript, "#!/usr/bin/env python3\n");
            File.WriteAllText(configuredScript, "#!/usr/bin/env python3\n");
            File.WriteAllText(Path.Combine(configuredDir, ".env"), "MATRIX_DOMAIN=example.it\n");
            File.WriteAllText(Path.Combine(synapseDir, "homeserver.yaml"), "server_name: example.it\n");

            var found = BackendSetupRunner.LocateLocalSetupScript(
                additionalRoots: new[] { Path.Combine(tempRoot, "app"), Path.Combine(tempRoot, "configured") },
                envSetupScript: null,
                envBackendDir: null,
                queryDocker: false);

            Assert.Equal(Path.GetFullPath(configuredScript), found);

            var envFound = BackendSetupRunner.LocateLocalSetupScript(
                additionalRoots: Array.Empty<string>(),
                envSetupScript: null,
                envBackendDir: bundledDir,
                queryDocker: false);

            Assert.Equal(Path.GetFullPath(bundledScript), envFound);
        }
        finally
        {
            if (Directory.Exists(tempRoot))
            {
                Directory.Delete(tempRoot, recursive: true);
            }
        }
    }
}
