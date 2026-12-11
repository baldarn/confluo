using System.ComponentModel;
using System.Diagnostics;
using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;
using Confluo.Core.Models;

namespace Confluo.Core.Setup;

public enum BackendAccessMode
{
    Relay,
    Tailscale,
    Domain,
}

public enum DockerStatus
{
    Ready,
    DaemonStopped,
    NotInstalled,
}

public sealed record BackendSetupRequest(
    bool IsSshRemote,
    string ScriptOrRemoteTarget,
    BackendAccessMode AccessMode = BackendAccessMode.Relay,
    string Domain = "",
    string AdminUser = "lorenzo",
    string AdminPassword = "",
    IReadOnlyList<string>? Profiles = null,
    string RelayUrl = "https://relay.getconfluo.it");

public sealed record BackendSetupEvent(
    [property: JsonPropertyName("event")] string Event,
    [property: JsonPropertyName("step")] int? Step = null,
    [property: JsonPropertyName("total")] int? Total = null,
    [property: JsonPropertyName("id")] string? Id = null,
    [property: JsonPropertyName("message")] string? Message = null,
    [property: JsonPropertyName("homeserver")] string? Homeserver = null,
    [property: JsonPropertyName("username")] string? Username = null,
    [property: JsonPropertyName("admin_password")] string? AdminPassword = null,
    [property: JsonPropertyName("pairing_uri")] string? PairingUri = null,
    [property: JsonPropertyName("relay_trial_expires")] string? RelayTrialExpires = null);

public static class BackendSetupRunner
{
    public static (string FileName, IReadOnlyList<string> Arguments) BuildCommand(BackendSetupRequest req)
    {
        var mode = req.AccessMode switch
        {
            BackendAccessMode.Relay => "relay",
            BackendAccessMode.Tailscale => "tailscale",
            _ => "domain",
        };
        var pyArgs = new List<string>
        {
            "--non-interactive",
            "--json-events",
            "--access-mode", mode,
            "--admin-user", string.IsNullOrWhiteSpace(req.AdminUser) ? "lorenzo" : req.AdminUser.Trim(),
        };
        if (!string.IsNullOrWhiteSpace(req.Domain))
        {
            pyArgs.Add("--domain");
            pyArgs.Add(req.Domain.Trim());
        }
        if (!string.IsNullOrEmpty(req.AdminPassword))
        {
            pyArgs.Add("--admin-password-stdin");
        }
        if (req.Profiles is { Count: > 0 })
        {
            pyArgs.Add("--profiles");
            pyArgs.Add(string.Join(",", req.Profiles));
        }
        if (req.AccessMode == BackendAccessMode.Relay && !string.IsNullOrWhiteSpace(req.RelayUrl))
        {
            pyArgs.Add("--relay-url");
            pyArgs.Add(req.RelayUrl.Trim());
        }

        if (!req.IsSshRemote)
        {
            var args = new List<string> { req.ScriptOrRemoteTarget };
            args.AddRange(pyArgs);
            return ("python", args);
        }

        var remoteCmd = "python3 \"$HOME/confluo/backend/confluo_setup.py\" " +
            string.Join(" ", pyArgs.Select(ShellQuote));
        return ("ssh", new[] { "-o", "BatchMode=yes", "--", req.ScriptOrRemoteTarget.Trim(), remoteCmd });
    }

    public static string? DockerProfileFor(BridgeNetwork network) => network switch
    {
        BridgeNetwork.WhatsApp => "whatsapp",
        BridgeNetwork.Telegram => "telegram",
        BridgeNetwork.Signal => "signal",
        BridgeNetwork.Messenger => "meta",
        BridgeNetwork.Instagram => "instagram",
        BridgeNetwork.Discord => "discord",
        BridgeNetwork.LinkedIn => "linkedin",
        BridgeNetwork.GoogleMessages => "gmessages",
        BridgeNetwork.Slack => "slack",
        BridgeNetwork.Subito or BridgeNetwork.Vinted or BridgeNetwork.Ebay
            or BridgeNetwork.Wallapop or BridgeNetwork.Airbnb => "custom",
        BridgeNetwork.Claude or BridgeNetwork.ChatGpt
            or BridgeNetwork.Grok or BridgeNetwork.Muse => "ai",
        _ => null,
    };

    public static string? LocateLocalSetupScript()
    {
        return LocateLocalSetupScript(
            additionalRoots: null,
            envSetupScript: Environment.GetEnvironmentVariable("CONFLUO_SETUP_SCRIPT"),
            envBackendDir: Environment.GetEnvironmentVariable("CONFLUO_BACKEND_DIR"),
            queryDocker: true);
    }

    internal static string? LocateLocalSetupScript(
        IEnumerable<string>? additionalRoots,
        string? envSetupScript,
        string? envBackendDir,
        bool queryDocker)
    {
        if (!string.IsNullOrWhiteSpace(envSetupScript))
        {
            var explicitPath = envSetupScript.Trim();
            if (File.Exists(explicitPath))
            {
                return explicitPath;
            }
        }
        if (!string.IsNullOrWhiteSpace(envBackendDir))
        {
            var envCandidate = Path.Combine(envBackendDir.Trim(), "confluo_setup.py");
            if (File.Exists(envCandidate))
            {
                return envCandidate;
            }
        }

        var candidates = new List<string>();
        var seen = new HashSet<string>(
            OperatingSystem.IsWindows() ? StringComparer.OrdinalIgnoreCase : StringComparer.Ordinal);

        void AddCandidate(string? path)
        {
            if (string.IsNullOrWhiteSpace(path))
            {
                return;
            }
            string full;
            try
            {
                full = Path.GetFullPath(path);
            }
            catch
            {
                return;
            }
            if (File.Exists(full) && seen.Add(full))
            {
                candidates.Add(full);
            }
        }

        var roots = new List<string>();
        if (additionalRoots is not null)
        {
            roots.AddRange(additionalRoots);
        }
        else
        {
            roots.Add(AppContext.BaseDirectory);
            roots.Add(Directory.GetCurrentDirectory());
        }

        foreach (var root in roots)
        {
            if (string.IsNullOrWhiteSpace(root))
            {
                continue;
            }
            var dir = new DirectoryInfo(root);
            for (var depth = 0; depth < 8 && dir is not null; depth++, dir = dir.Parent)
            {
                AddCandidate(Path.Combine(dir.FullName, "confluo_setup.py"));
                AddCandidate(Path.Combine(dir.FullName, "backend", "confluo_setup.py"));
            }
        }

        if (queryDocker)
        {
            foreach (var dockerDir in QueryDockerSynapseWorkingDirs())
            {
                AddCandidate(Path.Combine(dockerDir, "confluo_setup.py"));
            }
        }

        if (additionalRoots is null)
        {
            var userProfile = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
            if (!string.IsNullOrWhiteSpace(userProfile))
            {
                AddCandidate(Path.Combine(userProfile, "confluo", "backend", "confluo_setup.py"));
            }
            var localAppData = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
            if (!string.IsNullOrWhiteSpace(localAppData))
            {
                AddCandidate(Path.Combine(localAppData, "Programs", "Confluo", "backend", "confluo_setup.py"));
                AddCandidate(Path.Combine(localAppData, "Confluo", "backend", "confluo_setup.py"));
            }
        }

        // Prefer a script whose backend directory is already configured (.env + homeserver.yaml)
        // so that an unconfigured bundled copy does not shadow an existing local Docker stack.
        var configured = candidates.FirstOrDefault(IsLocalBackendConfigured);
        return configured ?? candidates.FirstOrDefault();
    }

    private static IReadOnlyList<string> QueryDockerSynapseWorkingDirs()
    {
        var dirs = new List<string>();
        try
        {
            using var proc = StartProcess(
                "docker",
                new[]
                {
                    "ps", "-a",
                    "--filter", "label=com.docker.compose.service=synapse",
                    "--format", "{{.Label \"com.docker.compose.project.working_dir\"}}",
                },
                redirectStandardInput: true);
            proc.StandardInput.Close();
            var stdoutTask = proc.StandardOutput.ReadToEndAsync();
            var stderrTask = proc.StandardError.ReadToEndAsync();
            if (!proc.WaitForExit(5000))
            {
                try { proc.Kill(entireProcessTree: true); } catch { }
                return dirs;
            }
            var stdout = stdoutTask.GetAwaiter().GetResult();
            _ = stderrTask.GetAwaiter().GetResult();
            if (proc.ExitCode != 0 || string.IsNullOrWhiteSpace(stdout))
            {
                return dirs;
            }
            foreach (var rawLine in stdout.Split(new[] { '\r', '\n' }, StringSplitOptions.RemoveEmptyEntries))
            {
                var line = rawLine.Trim();
                if (!string.IsNullOrEmpty(line))
                {
                    dirs.Add(line);
                }
            }
        }
        catch
        {
            // Docker may not be installed or running yet.
        }
        return dirs;
    }

    public static bool IsLocalBackendConfigured(string scriptPath)
    {
        var dir = Path.GetDirectoryName(scriptPath);
        if (string.IsNullOrEmpty(dir))
        {
            return false;
        }
        return File.Exists(Path.Combine(dir, ".env"))
            && File.Exists(Path.Combine(dir, "data", "synapse", "homeserver.yaml"));
    }

    public static string? ValidateAdminPassword(string? password, string? confirm)
    {
        var pw = password ?? string.Empty;
        var cf = confirm ?? string.Empty;
        if (pw.Length < 8)
        {
            return "La password admin deve avere almeno 8 caratteri.";
        }
        if (!string.Equals(pw, cf, StringComparison.Ordinal))
        {
            return "Le due password non coincidono.";
        }
        return null;
    }

    public static (string FileName, IReadOnlyList<string> Arguments) BuildResetPasswordCommand(
        bool isSshRemote,
        string scriptOrRemoteTarget,
        string username)
    {
        var pyArgs = new List<string>
        {
            "--reset-password",
            "--admin-user", string.IsNullOrWhiteSpace(username) ? "lorenzo" : username.Trim(),
            "--admin-password-stdin",
            "--json-events",
        };
        if (!isSshRemote)
        {
            var args = new List<string> { scriptOrRemoteTarget };
            args.AddRange(pyArgs);
            return ("python", args);
        }

        var remoteCmd = "python3 \"$HOME/confluo/backend/confluo_setup.py\" " +
            string.Join(" ", pyArgs.Select(ShellQuote));
        return ("ssh", new[] { "-o", "BatchMode=yes", "--", scriptOrRemoteTarget.Trim(), remoteCmd });
    }

    public static Task ResetPasswordAsync(
        bool isSshRemote,
        string scriptOrRemoteTarget,
        string username,
        string newPassword,
        Action<BackendSetupEvent> onEvent,
        CancellationToken ct = default)
    {
        var (fileName, arguments) = BuildResetPasswordCommand(isSshRemote, scriptOrRemoteTarget, username);
        return RunProcessAsync(isSshRemote, fileName, arguments, onEvent, ct, stdinPayload: $"{newPassword}\n");
    }

    public static string? ValidateTelegramCredentials(string? apiId, string? apiHash)
    {
        var id = (apiId ?? string.Empty).Trim();
        var hash = (apiHash ?? string.Empty).Trim();
        if (string.IsNullOrEmpty(id))
        {
            return "Inserisci l'App api_id ottenuto da my.telegram.org/apps.";
        }
        if (!id.All(char.IsAsciiDigit))
        {
            return "L'App api_id deve contenere solo cifre.";
        }
        if (string.IsNullOrEmpty(hash))
        {
            return "Inserisci l'App api_hash ottenuto da my.telegram.org/apps.";
        }
        if (hash.Any(char.IsWhiteSpace))
        {
            return "L'App api_hash non deve contenere spazi.";
        }
        return null;
    }

    public static (string FileName, IReadOnlyList<string> Arguments) BuildAddProfileCommand(
        bool isSshRemote,
        string scriptOrRemoteTarget,
        string profile,
        string? telegramApiId = null,
        string? telegramApiHash = null)
    {
        var pyArgs = new List<string> { "--add-profile", profile.Trim().ToLowerInvariant(), "--json-events" };
        var id = (telegramApiId ?? string.Empty).Trim();
        var hash = (telegramApiHash ?? string.Empty).Trim();
        if (!string.IsNullOrEmpty(id))
        {
            pyArgs.Add("--telegram-api-id");
            pyArgs.Add(id);
        }
        if (!string.IsNullOrEmpty(hash))
        {
            pyArgs.Add("--telegram-api-hash");
            pyArgs.Add(hash);
        }
        if (!isSshRemote)
        {
            var args = new List<string> { scriptOrRemoteTarget };
            args.AddRange(pyArgs);
            return ("python", args);
        }

        var remoteCmd = "python3 \"$HOME/confluo/backend/confluo_setup.py\" " +
            string.Join(" ", pyArgs.Select(ShellQuote));
        return ("ssh", new[] { "-o", "BatchMode=yes", "--", scriptOrRemoteTarget.Trim(), remoteCmd });
    }

    public static Task AddProfileAsync(
        bool isSshRemote,
        string scriptOrRemoteTarget,
        string profile,
        Action<BackendSetupEvent> onEvent,
        CancellationToken ct = default,
        string? telegramApiId = null,
        string? telegramApiHash = null)
    {
        var (fileName, arguments) = BuildAddProfileCommand(
            isSshRemote,
            scriptOrRemoteTarget,
            profile,
            telegramApiId,
            telegramApiHash);
        return RunProcessAsync(isSshRemote, fileName, arguments, onEvent, ct);
    }

    public static BackendSetupEvent? ParseEventLine(string line)
    {
        var trimmed = (line ?? string.Empty).Trim();
        if (!trimmed.StartsWith('{'))
        {
            return null;
        }
        try
        {
            return JsonSerializer.Deserialize<BackendSetupEvent>(trimmed);
        }
        catch (JsonException)
        {
            return null;
        }
    }

    public static Task RunAsync(
        BackendSetupRequest req,
        Action<BackendSetupEvent> onEvent,
        CancellationToken ct = default)
    {
        var (fileName, arguments) = BuildCommand(req);
        var stdinPayload = string.IsNullOrEmpty(req.AdminPassword) ? null : $"{req.AdminPassword}\n";
        return RunProcessAsync(req.IsSshRemote, fileName, arguments, onEvent, ct, stdinPayload: stdinPayload);
    }

    private static async Task RunProcessAsync(
        bool isSshRemote,
        string fileName,
        IReadOnlyList<string> arguments,
        Action<BackendSetupEvent> onEvent,
        CancellationToken ct,
        string? stdinPayload = null)
    {
        using var proc = await Task.Run(
            () => StartProcessWithPythonFallback(
                isSshRemote,
                fileName,
                arguments,
                redirectStandardInput: true),
            ct).ConfigureAwait(false);

        if (stdinPayload is not null)
        {
            try
            {
                await proc.StandardInput.WriteAsync(stdinPayload.AsMemory(), ct).ConfigureAwait(false);
                await proc.StandardInput.FlushAsync(ct).ConfigureAwait(false);
            }
            catch (IOException)
            {
                // Process may have exited before reading stdin; let stderr/ExitCode surface the real error.
            }
            finally
            {
                proc.StandardInput.Close();
            }
        }
        else
        {
            proc.StandardInput.Close();
        }

        var stderrTask = proc.StandardError.ReadToEndAsync(ct);

        while (!proc.StandardOutput.EndOfStream)
        {
            ct.ThrowIfCancellationRequested();
            var line = await proc.StandardOutput.ReadLineAsync(ct).ConfigureAwait(false);
            if (line is null)
            {
                break;
            }
            var ev = ParseEventLine(line);
            if (ev is not null)
            {
                onEvent(ev);
            }
            else if (!string.IsNullOrWhiteSpace(line))
            {
                onEvent(new BackendSetupEvent("log", Message: line));
            }
        }

        var stderr = await stderrTask.ConfigureAwait(false);
        await proc.WaitForExitAsync(ct).ConfigureAwait(false);
        if (proc.ExitCode != 0)
        {
            throw new InvalidOperationException(
                string.IsNullOrWhiteSpace(stderr)
                    ? $"Setup terminato con codice {proc.ExitCode}."
                    : stderr.Trim());
        }
    }

    private static Process StartProcessWithPythonFallback(
        bool isSshRemote,
        string fileName,
        IReadOnlyList<string> arguments,
        bool redirectStandardInput = false)
    {
        if (!isSshRemote && string.Equals(fileName, "python", StringComparison.OrdinalIgnoreCase))
        {
            var resolved = ResolveLocalPythonExecutable();
            if (resolved is null)
            {
                throw new InvalidOperationException(
                    "Python 3 non trovato su questo PC. Installa Python 3 (python.org o `winget install Python.Python.3.12`) e riprova.");
            }
            var finalArgs = new List<string>(resolved.Value.PrefixArgs.Count + arguments.Count);
            finalArgs.AddRange(resolved.Value.PrefixArgs);
            finalArgs.AddRange(arguments);
            return StartProcess(resolved.Value.Executable, finalArgs, redirectStandardInput);
        }

        return StartProcess(fileName, arguments, redirectStandardInput);
    }

    private static (string Executable, IReadOnlyList<string> PrefixArgs)? ResolveLocalPythonExecutable()
    {
        var candidates = new List<(string Executable, IReadOnlyList<string> PrefixArgs)>();
        if (OperatingSystem.IsWindows())
        {
            // Prefer the official Windows Python Launcher ('py -3') first: unlike 'python',
            // it never triggers the Microsoft Store App Execution Alias stub in WindowsApps.
            candidates.Add(("py", new[] { "-3" }));
            candidates.Add(("python", Array.Empty<string>()));
            candidates.Add(("python3", Array.Empty<string>()));

            foreach (var exe in FindStandardWindowsPythonExecutables())
            {
                candidates.Add((exe, Array.Empty<string>()));
            }
        }
        else
        {
            candidates.Add(("python3", Array.Empty<string>()));
            candidates.Add(("python", Array.Empty<string>()));
        }

        foreach (var candidate in candidates)
        {
            if (IsWorkingPython3(candidate.Executable, candidate.PrefixArgs))
            {
                return candidate;
            }
        }
        return null;
    }

    private static IReadOnlyList<string> FindStandardWindowsPythonExecutables()
    {
        var results = new List<string>();
        var searchRoots = new[]
        {
            Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Programs", "Python"),
            Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles),
            @"C:\",
        };
        foreach (var root in searchRoots)
        {
            if (string.IsNullOrWhiteSpace(root) || !Directory.Exists(root))
            {
                continue;
            }
            try
            {
                foreach (var dir in Directory.GetDirectories(root, "Python3*")
                    .OrderByDescending(d => d, StringComparer.OrdinalIgnoreCase))
                {
                    var exe = Path.Combine(dir, "python.exe");
                    if (File.Exists(exe))
                    {
                        results.Add(exe);
                    }
                }
            }
            catch
            {
                // Ignore inaccessible directories.
            }
        }
        return results;
    }

    private static bool IsWorkingPython3(string executable, IReadOnlyList<string> prefixArgs)
    {
        try
        {
            var probeArgs = new List<string>(prefixArgs.Count + 1);
            probeArgs.AddRange(prefixArgs);
            probeArgs.Add("--version");
            using var proc = StartProcess(executable, probeArgs, redirectStandardInput: true);
            proc.StandardInput.Close();
            var stdoutTask = proc.StandardOutput.ReadToEndAsync();
            var stderrTask = proc.StandardError.ReadToEndAsync();
            if (!proc.WaitForExit(5000))
            {
                try { proc.Kill(entireProcessTree: true); } catch { }
                return false;
            }
            var stdout = stdoutTask.GetAwaiter().GetResult();
            var stderr = stderrTask.GetAwaiter().GetResult();
            if (proc.ExitCode != 0)
            {
                return false;
            }
            var combined = $"{stdout}\n{stderr}";
            return combined.Contains("Python 3.", StringComparison.OrdinalIgnoreCase);
        }
        catch
        {
            return false;
        }
    }

    public static string BuildRefreshedPath()
    {
        var parts = new List<string>();
        if (OperatingSystem.IsWindows())
        {
            var machinePath = Environment.GetEnvironmentVariable("Path", EnvironmentVariableTarget.Machine);
            var userPath = Environment.GetEnvironmentVariable("Path", EnvironmentVariableTarget.User);
            if (!string.IsNullOrWhiteSpace(machinePath))
            {
                parts.Add(machinePath);
            }
            if (!string.IsNullOrWhiteSpace(userPath))
            {
                parts.Add(userPath);
            }
            const string dockerBin = @"C:\Program Files\Docker\Docker\resources\bin";
            if (Directory.Exists(dockerBin))
            {
                parts.Add(dockerBin);
            }
        }
        var currentPath = Environment.GetEnvironmentVariable("PATH");
        if (!string.IsNullOrWhiteSpace(currentPath))
        {
            parts.Add(currentPath);
        }
        return string.Join(Path.PathSeparator, parts.Where(p => !string.IsNullOrWhiteSpace(p)));
    }

    public static async Task<DockerStatus> CheckDockerStatusAsync(CancellationToken ct = default)
    {
        try
        {
            using var proc = StartProcess("docker", new[] { "info", "--format", "{{.ServerVersion}}" });
            var _ = await proc.StandardOutput.ReadToEndAsync(ct).ConfigureAwait(false);
            var __ = await proc.StandardError.ReadToEndAsync(ct).ConfigureAwait(false);
            await proc.WaitForExitAsync(ct).ConfigureAwait(false);
            return proc.ExitCode == 0 ? DockerStatus.Ready : DockerStatus.DaemonStopped;
        }
        catch (Win32Exception)
        {
            if (OperatingSystem.IsWindows() && File.Exists(@"C:\Program Files\Docker\Docker\Docker Desktop.exe"))
            {
                return DockerStatus.DaemonStopped;
            }
            return DockerStatus.NotInstalled;
        }
    }

    public static async Task InstallAndStartDockerAsync(
        Action<string> onStatus,
        CancellationToken ct = default)
    {
        var status = await CheckDockerStatusAsync(ct).ConfigureAwait(false);
        if (status == DockerStatus.Ready)
        {
            return;
        }

        if (status == DockerStatus.NotInstalled)
        {
            if (!OperatingSystem.IsWindows())
            {
                throw new InvalidOperationException(
                    "Docker non trovato. Installa Docker Engine o Docker Desktop e riprova.");
            }
            onStatus("Installazione Docker Desktop via winget…");
            using var installProc = StartProcess(
                "winget",
                new[]
                {
                    "install", "-e", "--id", "Docker.DockerDesktop",
                    "--accept-package-agreements", "--accept-source-agreements", "--silent",
                });
            var stdoutTask = installProc.StandardOutput.ReadToEndAsync(ct);
            var stderrTask = installProc.StandardError.ReadToEndAsync(ct);
            await installProc.WaitForExitAsync(ct).ConfigureAwait(false);
            var stderr = await stderrTask.ConfigureAwait(false);
            var stdout = await stdoutTask.ConfigureAwait(false);
            if (installProc.ExitCode != 0 && !File.Exists(@"C:\Program Files\Docker\Docker\Docker Desktop.exe"))
            {
                var detail = string.IsNullOrWhiteSpace(stderr) ? stdout : stderr;
                throw new InvalidOperationException(
                    $"Installazione Docker Desktop non riuscita (codice {installProc.ExitCode}): {detail.Trim()}");
            }
        }

        if (OperatingSystem.IsWindows())
        {
            const string dockerDesktopExe = @"C:\Program Files\Docker\Docker\Docker Desktop.exe";
            if (File.Exists(dockerDesktopExe))
            {
                onStatus("Avvio Docker Desktop in corso…");
                Process.Start(new ProcessStartInfo
                {
                    FileName = dockerDesktopExe,
                    UseShellExecute = true,
                });
            }
        }

        onStatus("Attesa avvio del demone Docker…");
        var deadline = DateTimeOffset.UtcNow.AddSeconds(120);
        while (DateTimeOffset.UtcNow < deadline)
        {
            ct.ThrowIfCancellationRequested();
            if (await CheckDockerStatusAsync(ct).ConfigureAwait(false) == DockerStatus.Ready)
            {
                return;
            }
            await Task.Delay(3000, ct).ConfigureAwait(false);
        }

        throw new InvalidOperationException(
            "Docker Desktop non si è avviato entro 2 minuti. Apri Docker Desktop manualmente e riprova.");
    }

    private static Process StartProcess(
        string fileName,
        IReadOnlyList<string> arguments,
        bool redirectStandardInput = false)
    {
        var psi = new ProcessStartInfo
        {
            FileName = fileName,
            RedirectStandardInput = redirectStandardInput,
            RedirectStandardOutput = true,
            RedirectStandardError = true,
            StandardOutputEncoding = Encoding.UTF8,
            StandardErrorEncoding = Encoding.UTF8,
            UseShellExecute = false,
            CreateNoWindow = true,
        };
        if (redirectStandardInput)
        {
            psi.StandardInputEncoding = new UTF8Encoding(encoderShouldEmitUTF8Identifier: false);
        }
        psi.Environment["PYTHONUTF8"] = "1";
        psi.Environment["PYTHONIOENCODING"] = "utf-8";
        psi.Environment["PYTHONUNBUFFERED"] = "1";
        var refreshedPath = BuildRefreshedPath();
        if (!string.IsNullOrWhiteSpace(refreshedPath))
        {
            psi.Environment["PATH"] = refreshedPath;
            if (OperatingSystem.IsWindows())
            {
                psi.Environment["Path"] = refreshedPath;
            }
        }
        foreach (var arg in arguments)
        {
            psi.ArgumentList.Add(arg);
        }

        return Process.Start(psi)
            ?? throw new InvalidOperationException($"Impossibile avviare {fileName}.");
    }

    private static string ShellQuote(string value) =>
        "'" + value.Replace("'", "'\"'\"'") + "'";
}
