using System.Net.Http.Headers;
using System.Text;
using System.Text.Json;
using Confluo.Core.Models;

namespace Confluo.Core.Matrix;

/// <summary>
/// Matrix Client-Server API v3 implementation over HttpClient.
/// </summary>
public sealed class MatrixHttpClient : IMatrixClient
{
    private static readonly JsonSerializerOptions JsonOptions = new()
    {
        PropertyNameCaseInsensitive = true,
    };

    private readonly HttpClient _http;
    private readonly bool _ownsHttpClient;
    private SessionCredentials? _session;

    public MatrixHttpClient(HttpClient? httpClient = null)
    {
        if (httpClient is null)
        {
            _http = new HttpClient { Timeout = TimeSpan.FromSeconds(60) };
            _ownsHttpClient = true;
        }
        else
        {
            _http = httpClient;
            _ownsHttpClient = false;
        }
    }

    public SessionCredentials? CurrentSession => _session;

    /// <summary>
    /// Normalizes a user-supplied homeserver string (bare domain, host:port, or full URL) into an HTTPS base URL.
    /// </summary>
    public static string NormalizeHomeserverInput(string input)
    {
        var trimmed = (input ?? string.Empty).Trim().TrimEnd('/');
        if (trimmed.Length == 0)
        {
            throw new ArgumentException("Homeserver URL cannot be empty.", nameof(input));
        }

        if (!trimmed.Contains("://", StringComparison.Ordinal))
        {
            trimmed = $"https://{trimmed}";
        }

        if (!Uri.TryCreate(trimmed, UriKind.Absolute, out var uri) ||
            (uri.Scheme != Uri.UriSchemeHttp && uri.Scheme != Uri.UriSchemeHttps))
        {
            throw new ArgumentException($"Invalid homeserver URL: {input}", nameof(input));
        }

        return trimmed;
    }

    public async Task<string> ResolveHomeserverUrlAsync(string input, CancellationToken cancellationToken = default)
    {
        var normalized = NormalizeHomeserverInput(input);
        var wellKnownUrl = $"{normalized}/.well-known/matrix/client";
        try
        {
            using var response = await _http.GetAsync(wellKnownUrl, cancellationToken);
            if (response.IsSuccessStatusCode)
            {
                var body = await response.Content.ReadAsStringAsync(cancellationToken);
                using var doc = JsonDocument.Parse(body);
                if (doc.RootElement.TryGetProperty("m.homeserver", out var hs) &&
                    hs.TryGetProperty("base_url", out var baseUrlEl) &&
                    baseUrlEl.GetString() is { Length: > 0 } baseUrl)
                {
                    return NormalizeHomeserverInput(baseUrl);
                }
            }
        }
        catch
        {
            // Fall back to the normalized direct URL when .well-known is unavailable.
        }

        return normalized;
    }

    public async Task<SessionCredentials> LoginAsync(
        string homeserverInput,
        string username,
        string password,
        string deviceDisplayName = "Confluo Windows",
        CancellationToken cancellationToken = default)
    {
        var baseUrl = await ResolveHomeserverUrlAsync(homeserverInput, cancellationToken);

        var payload = new Dictionary<string, object?>
        {
            ["type"] = "m.login.password",
            ["identifier"] = new Dictionary<string, object?>
            {
                ["type"] = "m.id.user",
                ["user"] = username.Trim(),
            },
            ["password"] = password,
            ["initial_device_display_name"] = deviceDisplayName,
        };

        using var request = new HttpRequestMessage(HttpMethod.Post, $"{baseUrl}/_matrix/client/v3/login")
        {
            Content = CreateJsonContent(payload),
        };

        using var response = await _http.SendAsync(request, cancellationToken);
        var raw = await response.Content.ReadAsStringAsync(cancellationToken);
        EnsureMatrixSuccess(response, raw);

        using var doc = JsonDocument.Parse(raw);
        var root = doc.RootElement;
        var userId = root.GetProperty("user_id").GetString() ?? throw new InvalidOperationException("Missing user_id");
        var accessToken = root.GetProperty("access_token").GetString() ?? throw new InvalidOperationException("Missing access_token");
        var deviceId = root.TryGetProperty("device_id", out var devEl) ? devEl.GetString() ?? string.Empty : string.Empty;

        _session = new SessionCredentials(baseUrl, userId, accessToken, deviceId);
        return _session;
    }

    public async Task<SessionCredentials> LoginWithTokenAsync(
        string homeserverInput,
        string loginToken,
        string deviceDisplayName = "Confluo Windows",
        CancellationToken cancellationToken = default)
    {
        var baseUrl = await ResolveHomeserverUrlAsync(homeserverInput, cancellationToken);
        var trimmedToken = loginToken.Trim();
        if (string.IsNullOrEmpty(trimmedToken))
        {
            throw new ArgumentException("Token di accesso mancante.", nameof(loginToken));
        }

        var payload = new Dictionary<string, object?>
        {
            ["type"] = "m.login.token",
            ["token"] = trimmedToken,
            ["initial_device_display_name"] = deviceDisplayName,
        };

        using var request = new HttpRequestMessage(HttpMethod.Post, $"{baseUrl}/_matrix/client/v3/login")
        {
            Content = CreateJsonContent(payload),
        };

        using var response = await _http.SendAsync(request, cancellationToken);
        var raw = await response.Content.ReadAsStringAsync(cancellationToken);
        EnsureMatrixSuccess(response, raw);

        using var doc = JsonDocument.Parse(raw);
        var root = doc.RootElement;
        var userId = root.GetProperty("user_id").GetString() ?? throw new InvalidOperationException("Missing user_id");
        var accessToken = root.GetProperty("access_token").GetString() ?? throw new InvalidOperationException("Missing access_token");
        var deviceId = root.TryGetProperty("device_id", out var devEl) ? devEl.GetString() ?? string.Empty : string.Empty;

        _session = new SessionCredentials(baseUrl, userId, accessToken, deviceId);
        return _session;
    }

    public async Task<(string Token, long ExpiresInMs)> RequestLoginTokenAsync(
        CancellationToken cancellationToken = default)
    {
        _ = RequireSession();
        using var request = CreateAuthedRequest(HttpMethod.Post, "/_matrix/client/v1/login/get_token", new { });
        using var response = await _http.SendAsync(request, cancellationToken);
        var raw = await response.Content.ReadAsStringAsync(cancellationToken);
        EnsureMatrixSuccess(response, raw);

        using var doc = JsonDocument.Parse(raw);
        var root = doc.RootElement;
        var token = root.TryGetProperty("login_token", out var tokEl) ? tokEl.GetString()?.Trim() : null;
        if (string.IsNullOrEmpty(token))
        {
            throw new InvalidOperationException("login_token mancante nella risposta del server.");
        }
        var expiresInMs = root.TryGetProperty("expires_in_ms", out var expEl) && expEl.TryGetInt64(out var parsed)
            ? parsed
            : 300_000L;
        return (token, expiresInMs);
    }

    public void RestoreSession(SessionCredentials credentials)
    {
        _session = credentials;
    }

    public async Task LogoutAsync(CancellationToken cancellationToken = default)
    {
        if (_session is null)
        {
            return;
        }

        try
        {
            using var request = CreateAuthedRequest(HttpMethod.Post, "/_matrix/client/v3/logout", new { });
            using var response = await _http.SendAsync(request, cancellationToken);
            _ = response.StatusCode;
        }
        finally
        {
            _session = null;
        }
    }

    public async Task<SyncResult> SyncAsync(
        string? sinceToken,
        int timeoutMs = 25000,
        CancellationToken cancellationToken = default)
    {
        var session = RequireSession();
        var query = new StringBuilder("/_matrix/client/v3/sync?full_state=false");
        if (!string.IsNullOrEmpty(sinceToken))
        {
            query.Append("&since=").Append(Uri.EscapeDataString(sinceToken));
            query.Append("&timeout=").Append(timeoutMs);
        }
        else
        {
            query.Append("&timeout=0");
        }

        using var request = CreateAuthedRequest(HttpMethod.Get, query.ToString());
        using var response = await _http.SendAsync(request, cancellationToken);
        var raw = await response.Content.ReadAsStringAsync(cancellationToken);
        EnsureMatrixSuccess(response, raw);

        return ParseSyncResponse(
            raw,
            session.UserId,
            session.HomeserverDomain,
            mxc => ResolveMxcHttpUrl(mxc));
    }

    public async Task<RoomTimelinePage> GetRoomMessagesAsync(
        string roomId,
        string? fromToken = null,
        int limit = 50,
        CancellationToken cancellationToken = default)
    {
        var session = RequireSession();
        var escapedRoom = Uri.EscapeDataString(roomId);
        var url = $"/_matrix/client/v3/rooms/{escapedRoom}/messages?dir=b&limit={limit}";
        if (!string.IsNullOrEmpty(fromToken))
        {
            url += $"&from={Uri.EscapeDataString(fromToken)}";
        }

        using var request = CreateAuthedRequest(HttpMethod.Get, url);
        using var response = await _http.SendAsync(request, cancellationToken);
        var raw = await response.Content.ReadAsStringAsync(cancellationToken);
        EnsureMatrixSuccess(response, raw);

        using var doc = JsonDocument.Parse(raw);
        var root = doc.RootElement;
        var endToken = root.TryGetProperty("end", out var endEl) ? endEl.GetString() : null;
        var messages = new List<ChatMessage>();

        if (root.TryGetProperty("chunk", out var chunk) && chunk.ValueKind == JsonValueKind.Array)
        {
            var memberNames = new Dictionary<string, string>(StringComparer.Ordinal);
            var memberAvatars = new Dictionary<string, string?>(StringComparer.Ordinal);
            var rawEvents = chunk.EnumerateArray().ToList();
            rawEvents.Reverse(); // API returns newest-first for dir=b; reverse to chronological order.

            messages.AddRange(ParseTimelineEvents(
                roomId,
                rawEvents,
                session.UserId,
                memberNames,
                memberAvatars,
                mxc => ResolveMxcHttpUrl(mxc)));
        }

        return new RoomTimelinePage(roomId, messages, endToken);
    }

    public async Task<string> SendTextMessageAsync(
        string roomId,
        string body,
        string? replyToEventId = null,
        string? replyToSender = null,
        string? replyToBody = null,
        CancellationToken cancellationToken = default)
    {
        var txnId = GenerateTransactionId();
        var escapedRoom = Uri.EscapeDataString(roomId);
        var content = new Dictionary<string, object?>
        {
            ["msgtype"] = "m.text",
            ["body"] = body,
        };

        if (!string.IsNullOrEmpty(replyToEventId))
        {
            content["m.relates_to"] = new Dictionary<string, object?>
            {
                ["m.in_reply_to"] = new Dictionary<string, object?>
                {
                    ["event_id"] = replyToEventId,
                },
            };

            if (!string.IsNullOrEmpty(replyToBody))
            {
                var safeSender = string.IsNullOrWhiteSpace(replyToSender) ? "" : $"<{replyToSender}> ";
                content["body"] = $"> {safeSender}{replyToBody}\n\n{body}";
            }
        }

        using var request = CreateAuthedRequest(
            HttpMethod.Put,
            $"/_matrix/client/v3/rooms/{escapedRoom}/send/m.room.message/{txnId}",
            content);

        using var response = await _http.SendAsync(request, cancellationToken);
        var raw = await response.Content.ReadAsStringAsync(cancellationToken);
        EnsureMatrixSuccess(response, raw);

        using var doc = JsonDocument.Parse(raw);
        return doc.RootElement.TryGetProperty("event_id", out var idEl) ? idEl.GetString() ?? txnId : txnId;
    }

    public async Task<string> EditMessageAsync(
        string roomId,
        string originalEventId,
        string newBody,
        CancellationToken cancellationToken = default)
    {
        var txnId = GenerateTransactionId();
        var escapedRoom = Uri.EscapeDataString(roomId);
        var content = new Dictionary<string, object?>
        {
            ["msgtype"] = "m.text",
            ["body"] = $"* {newBody}",
            ["m.new_content"] = new Dictionary<string, object?>
            {
                ["msgtype"] = "m.text",
                ["body"] = newBody,
            },
            ["m.relates_to"] = new Dictionary<string, object?>
            {
                ["rel_type"] = "m.replace",
                ["event_id"] = originalEventId,
            },
        };

        using var request = CreateAuthedRequest(
            HttpMethod.Put,
            $"/_matrix/client/v3/rooms/{escapedRoom}/send/m.room.message/{txnId}",
            content);

        using var response = await _http.SendAsync(request, cancellationToken);
        var raw = await response.Content.ReadAsStringAsync(cancellationToken);
        EnsureMatrixSuccess(response, raw);

        using var doc = JsonDocument.Parse(raw);
        return doc.RootElement.TryGetProperty("event_id", out var idEl) ? idEl.GetString() ?? txnId : txnId;
    }

    public async Task RedactMessageAsync(
        string roomId,
        string eventId,
        string? reason = null,
        CancellationToken cancellationToken = default)
    {
        var txnId = GenerateTransactionId();
        var escapedRoom = Uri.EscapeDataString(roomId);
        var escapedEvent = Uri.EscapeDataString(eventId);
        var payload = string.IsNullOrWhiteSpace(reason)
            ? new Dictionary<string, object?>()
            : new Dictionary<string, object?> { ["reason"] = reason };

        using var request = CreateAuthedRequest(
            HttpMethod.Put,
            $"/_matrix/client/v3/rooms/{escapedRoom}/redact/{escapedEvent}/{txnId}",
            payload);

        using var response = await _http.SendAsync(request, cancellationToken);
        var raw = await response.Content.ReadAsStringAsync(cancellationToken);
        EnsureMatrixSuccess(response, raw);
    }

    public async Task<string> SendReactionAsync(
        string roomId,
        string targetEventId,
        string emoji,
        CancellationToken cancellationToken = default)
    {
        var txnId = GenerateTransactionId();
        var escapedRoom = Uri.EscapeDataString(roomId);
        var content = new Dictionary<string, object?>
        {
            ["m.relates_to"] = new Dictionary<string, object?>
            {
                ["rel_type"] = "m.annotation",
                ["event_id"] = targetEventId,
                ["key"] = emoji,
            },
        };

        using var request = CreateAuthedRequest(
            HttpMethod.Put,
            $"/_matrix/client/v3/rooms/{escapedRoom}/send/m.reaction/{txnId}",
            content);

        using var response = await _http.SendAsync(request, cancellationToken);
        var raw = await response.Content.ReadAsStringAsync(cancellationToken);
        EnsureMatrixSuccess(response, raw);

        using var doc = JsonDocument.Parse(raw);
        return doc.RootElement.TryGetProperty("event_id", out var idEl) ? idEl.GetString() ?? txnId : txnId;
    }

    public async Task<MediaUploadResult> UploadMediaAsync(
        Stream content,
        string contentType,
        string fileName,
        CancellationToken cancellationToken = default)
    {
        var session = RequireSession();
        var escapedName = Uri.EscapeDataString(fileName);
        using var request = new HttpRequestMessage(
            HttpMethod.Post,
            $"{session.HomeserverUrl}/_matrix/media/v3/upload?filename={escapedName}");
        request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", session.AccessToken);

        var streamContent = new StreamContent(content);
        streamContent.Headers.ContentType = new MediaTypeHeaderValue(
            string.IsNullOrWhiteSpace(contentType) ? "application/octet-stream" : contentType);
        request.Content = streamContent;

        using var response = await _http.SendAsync(request, cancellationToken);
        var raw = await response.Content.ReadAsStringAsync(cancellationToken);
        EnsureMatrixSuccess(response, raw);

        using var doc = JsonDocument.Parse(raw);
        var mxcUri = doc.RootElement.GetProperty("content_uri").GetString()
                     ?? throw new InvalidOperationException("Missing content_uri in upload response.");
        return new MediaUploadResult(mxcUri, ResolveMxcHttpUrl(mxcUri));
    }

    public async Task<string> SendMediaMessageAsync(
        string roomId,
        string mxcUri,
        string fileName,
        string contentType,
        long sizeBytes,
        MessageKind kind,
        CancellationToken cancellationToken = default)
    {
        var txnId = GenerateTransactionId();
        var escapedRoom = Uri.EscapeDataString(roomId);
        var msgType = kind switch
        {
            MessageKind.Image => "m.image",
            MessageKind.Video => "m.video",
            MessageKind.Audio => "m.audio",
            _ => "m.file",
        };

        var content = new Dictionary<string, object?>
        {
            ["msgtype"] = msgType,
            ["body"] = fileName,
            ["filename"] = fileName,
            ["url"] = mxcUri,
            ["info"] = new Dictionary<string, object?>
            {
                ["mimetype"] = contentType,
                ["size"] = sizeBytes,
            },
        };

        using var request = CreateAuthedRequest(
            HttpMethod.Put,
            $"/_matrix/client/v3/rooms/{escapedRoom}/send/m.room.message/{txnId}",
            content);

        using var response = await _http.SendAsync(request, cancellationToken);
        var raw = await response.Content.ReadAsStringAsync(cancellationToken);
        EnsureMatrixSuccess(response, raw);

        using var doc = JsonDocument.Parse(raw);
        return doc.RootElement.TryGetProperty("event_id", out var idEl) ? idEl.GetString() ?? txnId : txnId;
    }

    public async Task<byte[]?> DownloadMediaAsync(string mxcUri, CancellationToken cancellationToken = default)
    {
        var session = RequireSession();
        var (server, mediaId) = ParseMxcUri(mxcUri);
        if (server is null || mediaId is null)
        {
            return null;
        }

        // Try authenticated media endpoint (Matrix v1.11+) first, then legacy v3 endpoint.
        var endpoints = new[]
        {
            $"/_matrix/client/v1/media/download/{Uri.EscapeDataString(server)}/{Uri.EscapeDataString(mediaId)}",
            $"/_matrix/media/v3/download/{Uri.EscapeDataString(server)}/{Uri.EscapeDataString(mediaId)}",
        };

        foreach (var path in endpoints)
        {
            using var request = CreateAuthedRequest(HttpMethod.Get, path);
            using var response = await _http.SendAsync(request, cancellationToken);
            if (response.IsSuccessStatusCode)
            {
                return await response.Content.ReadAsByteArrayAsync(cancellationToken);
            }
        }

        return null;
    }

    public string? ResolveMxcHttpUrl(string? mxcUri, int? width = null, int? height = null)
    {
        if (_session is null || string.IsNullOrWhiteSpace(mxcUri))
        {
            return null;
        }

        return ResolveMxcHttpUrl(_session.HomeserverUrl, mxcUri, width, height);
    }

    public static string? ResolveMxcHttpUrl(string homeserverUrl, string? mxcUri, int? width = null, int? height = null)
    {
        var (server, mediaId) = ParseMxcUri(mxcUri);
        if (server is null || mediaId is null)
        {
            return null;
        }

        var baseUrl = homeserverUrl.TrimEnd('/');
        if (width is > 0 && height is > 0)
        {
            return $"{baseUrl}/_matrix/media/v3/thumbnail/{Uri.EscapeDataString(server)}/{Uri.EscapeDataString(mediaId)}?width={width}&height={height}&method=crop";
        }

        return $"{baseUrl}/_matrix/media/v3/download/{Uri.EscapeDataString(server)}/{Uri.EscapeDataString(mediaId)}";
    }

    public async Task MarkRoomReadAsync(
        string roomId,
        string latestEventId,
        CancellationToken cancellationToken = default)
    {
        var escapedRoom = Uri.EscapeDataString(roomId);
        var escapedEvent = Uri.EscapeDataString(latestEventId);
        using var request = CreateAuthedRequest(
            HttpMethod.Post,
            $"/_matrix/client/v3/rooms/{escapedRoom}/receipt/m.read/{escapedEvent}",
            new { });
        using var response = await _http.SendAsync(request, cancellationToken);
        var raw = await response.Content.ReadAsStringAsync(cancellationToken);
        EnsureMatrixSuccess(response, raw);
    }

    public async Task SendTypingAsync(
        string roomId,
        bool isTyping,
        int timeoutMs = 15000,
        CancellationToken cancellationToken = default)
    {
        var session = RequireSession();
        var escapedRoom = Uri.EscapeDataString(roomId);
        var escapedUser = Uri.EscapeDataString(session.UserId);
        var payload = new Dictionary<string, object?>
        {
            ["typing"] = isTyping,
            ["timeout"] = timeoutMs,
        };

        using var request = CreateAuthedRequest(
            HttpMethod.Put,
            $"/_matrix/client/v3/rooms/{escapedRoom}/typing/{escapedUser}",
            payload);
        using var response = await _http.SendAsync(request, cancellationToken);
        _ = response.StatusCode;
    }

    public async Task SetRoomTagAsync(
        string roomId,
        string tag,
        double order = 0.5,
        CancellationToken cancellationToken = default)
    {
        var session = RequireSession();
        var escapedUser = Uri.EscapeDataString(session.UserId);
        var escapedRoom = Uri.EscapeDataString(roomId);
        var escapedTag = Uri.EscapeDataString(tag);

        using var request = CreateAuthedRequest(
            HttpMethod.Put,
            $"/_matrix/client/v3/user/{escapedUser}/rooms/{escapedRoom}/tags/{escapedTag}",
            new Dictionary<string, object?> { ["order"] = order });

        using var response = await _http.SendAsync(request, cancellationToken);
        var raw = await response.Content.ReadAsStringAsync(cancellationToken);
        EnsureMatrixSuccess(response, raw);
    }

    public async Task RemoveRoomTagAsync(
        string roomId,
        string tag,
        CancellationToken cancellationToken = default)
    {
        var session = RequireSession();
        var escapedUser = Uri.EscapeDataString(session.UserId);
        var escapedRoom = Uri.EscapeDataString(roomId);
        var escapedTag = Uri.EscapeDataString(tag);

        using var request = CreateAuthedRequest(
            HttpMethod.Delete,
            $"/_matrix/client/v3/user/{escapedUser}/rooms/{escapedRoom}/tags/{escapedTag}");

        using var response = await _http.SendAsync(request, cancellationToken);
        var raw = await response.Content.ReadAsStringAsync(cancellationToken);
        EnsureMatrixSuccess(response, raw);
    }

    public async Task<IReadOnlyList<UserSearchHit>> SearchUsersAsync(
        string query,
        int limit = 20,
        CancellationToken cancellationToken = default)
    {
        if (string.IsNullOrWhiteSpace(query))
        {
            return Array.Empty<UserSearchHit>();
        }

        using var request = CreateAuthedRequest(
            HttpMethod.Post,
            "/_matrix/client/v3/user_directory/search",
            new Dictionary<string, object?>
            {
                ["search_term"] = query.Trim(),
                ["limit"] = limit,
            });

        using var response = await _http.SendAsync(request, cancellationToken);
        var raw = await response.Content.ReadAsStringAsync(cancellationToken);
        EnsureMatrixSuccess(response, raw);

        var results = new List<UserSearchHit>();
        using var doc = JsonDocument.Parse(raw);
        if (doc.RootElement.TryGetProperty("results", out var arr) && arr.ValueKind == JsonValueKind.Array)
        {
            foreach (var item in arr.EnumerateArray())
            {
                var userId = item.TryGetProperty("user_id", out var uidEl) ? uidEl.GetString() : null;
                if (string.IsNullOrWhiteSpace(userId))
                {
                    continue;
                }

                var displayName = item.TryGetProperty("display_name", out var dnEl) ? dnEl.GetString() : null;
                var avatarMxc = item.TryGetProperty("avatar_url", out var avEl) ? avEl.GetString() : null;
                results.Add(new UserSearchHit(userId, displayName, ResolveMxcHttpUrl(avatarMxc, 64, 64)));
            }
        }

        return results;
    }

    public async Task<bool?> UserExistsAsync(
        string userId,
        CancellationToken cancellationToken = default)
    {
        if (string.IsNullOrWhiteSpace(userId))
        {
            return null;
        }

        try
        {
            using var cts = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
            cts.CancelAfter(TimeSpan.FromSeconds(5));
            using var request = CreateAuthedRequest(
                HttpMethod.Get,
                $"/_matrix/client/v3/profile/{Uri.EscapeDataString(userId.Trim())}");
            using var response = await _http.SendAsync(request, cts.Token);
            if (response.IsSuccessStatusCode)
            {
                return true;
            }
            if (response.StatusCode == System.Net.HttpStatusCode.NotFound)
            {
                return false;
            }
            return null;
        }
        catch
        {
            return null;
        }
    }

    public async Task<string> CreateDirectRoomAsync(
        string targetUserId,
        CancellationToken cancellationToken = default)
    {
        var payload = new Dictionary<string, object?>
        {
            ["is_direct"] = true,
            ["preset"] = "trusted_private_chat",
            ["invite"] = new[] { targetUserId.Trim() },
        };

        using var request = CreateAuthedRequest(HttpMethod.Post, "/_matrix/client/v3/createRoom", payload);
        using var response = await _http.SendAsync(request, cancellationToken);
        var raw = await response.Content.ReadAsStringAsync(cancellationToken);
        EnsureMatrixSuccess(response, raw);

        using var doc = JsonDocument.Parse(raw);
        return doc.RootElement.GetProperty("room_id").GetString()
               ?? throw new InvalidOperationException("Missing room_id in createRoom response.");
    }

    public async Task JoinRoomAsync(string roomIdOrAlias, CancellationToken cancellationToken = default)
    {
        var escaped = Uri.EscapeDataString(roomIdOrAlias);
        using var request = CreateAuthedRequest(HttpMethod.Post, $"/_matrix/client/v3/join/{escaped}", new { });
        using var response = await _http.SendAsync(request, cancellationToken);
        var raw = await response.Content.ReadAsStringAsync(cancellationToken);
        EnsureMatrixSuccess(response, raw);
    }

    public async Task LeaveRoomAsync(string roomId, CancellationToken cancellationToken = default)
    {
        var escaped = Uri.EscapeDataString(roomId);
        using var request = CreateAuthedRequest(HttpMethod.Post, $"/_matrix/client/v3/rooms/{escaped}/leave", new { });
        using var response = await _http.SendAsync(request, cancellationToken);
        var raw = await response.Content.ReadAsStringAsync(cancellationToken);
        EnsureMatrixSuccess(response, raw);
    }

    public async Task ForgetRoomAsync(string roomId, CancellationToken cancellationToken = default)
    {
        var escaped = Uri.EscapeDataString(roomId);
        using var request = CreateAuthedRequest(HttpMethod.Post, $"/_matrix/client/v3/rooms/{escaped}/forget", new { });
        using var response = await _http.SendAsync(request, cancellationToken);
        var raw = await response.Content.ReadAsStringAsync(cancellationToken);
        EnsureMatrixSuccess(response, raw);
    }

    public static SyncResult ParseSyncResponse(
        string json,
        string currentUserId,
        string homeserverDomain,
        Func<string?, string?> mxcResolver)
    {
        using var doc = JsonDocument.Parse(json);
        var root = doc.RootElement;
        var nextBatch = root.TryGetProperty("next_batch", out var nbEl) ? nbEl.GetString() ?? string.Empty : string.Empty;

        var directRoomIds = new HashSet<string>(StringComparer.Ordinal);
        if (root.TryGetProperty("account_data", out var globalAccountData) &&
            globalAccountData.TryGetProperty("events", out var globalEvents) &&
            globalEvents.ValueKind == JsonValueKind.Array)
        {
            foreach (var ev in globalEvents.EnumerateArray())
            {
                if (ev.TryGetProperty("type", out var typeEl) &&
                    typeEl.GetString() == "m.direct" &&
                    ev.TryGetProperty("content", out var directContent) &&
                    directContent.ValueKind == JsonValueKind.Object)
                {
                    foreach (var userProp in directContent.EnumerateObject())
                    {
                        if (userProp.Value.ValueKind == JsonValueKind.Array)
                        {
                            foreach (var rid in userProp.Value.EnumerateArray())
                            {
                                if (rid.GetString() is { Length: > 0 } directRoomId)
                                {
                                    directRoomIds.Add(directRoomId);
                                }
                            }
                        }
                    }
                }
            }
        }

        var joinedRooms = new List<RoomSyncUpdate>();
        var invitedRoomIds = new List<string>();
        var leftRoomIds = new List<string>();

        if (root.TryGetProperty("rooms", out var roomsEl) && roomsEl.ValueKind == JsonValueKind.Object)
        {
            if (roomsEl.TryGetProperty("join", out var joinEl) && joinEl.ValueKind == JsonValueKind.Object)
            {
                foreach (var roomProp in joinEl.EnumerateObject())
                {
                    var roomUpdate = ParseJoinedRoom(
                        roomProp.Name,
                        roomProp.Value,
                        currentUserId,
                        directRoomIds.Contains(roomProp.Name),
                        mxcResolver);
                    if (roomUpdate is not null)
                    {
                        joinedRooms.Add(roomUpdate);
                    }
                }
            }

            if (roomsEl.TryGetProperty("invite", out var inviteEl) && inviteEl.ValueKind == JsonValueKind.Object)
            {
                foreach (var inviteProp in inviteEl.EnumerateObject())
                {
                    if (!IsSpaceInvite(inviteProp.Value))
                    {
                        invitedRoomIds.Add(inviteProp.Name);
                    }
                }
            }

            if (roomsEl.TryGetProperty("leave", out var leaveEl) && leaveEl.ValueKind == JsonValueKind.Object)
            {
                foreach (var leaveProp in leaveEl.EnumerateObject())
                {
                    leftRoomIds.Add(leaveProp.Name);
                }
            }
        }

        return new SyncResult(nextBatch, joinedRooms, invitedRoomIds, leftRoomIds);
    }

    private static bool IsSpaceInvite(JsonElement inviteEl)
    {
        if (inviteEl.TryGetProperty("invite_state", out var stateEl) &&
            stateEl.TryGetProperty("events", out var eventsEl) &&
            eventsEl.ValueKind == JsonValueKind.Array)
        {
            foreach (var ev in eventsEl.EnumerateArray())
            {
                if (ev.TryGetProperty("type", out var typeEl) &&
                    typeEl.GetString() == "m.room.create" &&
                    ev.TryGetProperty("content", out var content) &&
                    content.TryGetProperty("type", out var roomType) &&
                    roomType.GetString() == "m.space")
                {
                    return true;
                }
            }
        }
        return false;
    }

    private static RoomSyncUpdate? ParseJoinedRoom(
        string roomId,
        JsonElement roomEl,
        string currentUserId,
        bool isDirectAccountData,
        Func<string?, string?> mxcResolver)
    {
        string? roomName = null;
        string? roomTopic = null;
        string? canonicalAlias = null;
        string? roomAvatarMxc = null;
        var isEncrypted = false;
        var isSpace = false;
        var isPinned = false;
        var isLowPriority = false;
        var isMarkedUnread = false;

        var memberIds = new HashSet<string>(StringComparer.Ordinal);
        var memberNames = new Dictionary<string, string>(StringComparer.Ordinal);
        var memberAvatars = new Dictionary<string, string?>(StringComparer.Ordinal);
        var typingUserIds = new List<string>();

        void InspectStateEvent(JsonElement ev)
        {
            if (!ev.TryGetProperty("type", out var typeEl) || !ev.TryGetProperty("content", out var content))
            {
                return;
            }

            var type = typeEl.GetString();
            switch (type)
            {
                case "m.room.create":
                    if (content.TryGetProperty("type", out var createTypeEl) && createTypeEl.GetString() == "m.space")
                    {
                        isSpace = true;
                    }
                    break;
                case "m.space.child":
                    isSpace = true;
                    break;
                case "m.room.name":
                    if (content.TryGetProperty("name", out var nameEl) && nameEl.GetString() is { Length: > 0 } n)
                    {
                        roomName = n;
                    }
                    break;
                case "m.room.topic":
                    if (content.TryGetProperty("topic", out var topicEl))
                    {
                        roomTopic = topicEl.GetString();
                    }
                    break;
                case "m.room.canonical_alias":
                    if (content.TryGetProperty("alias", out var aliasEl))
                    {
                        canonicalAlias = aliasEl.GetString();
                    }
                    break;
                case "m.room.avatar":
                    if (content.TryGetProperty("url", out var avEl))
                    {
                        roomAvatarMxc = avEl.GetString();
                    }
                    break;
                case "m.room.encryption":
                    isEncrypted = true;
                    break;
                case "m.room.member":
                    var stateKey = ev.TryGetProperty("state_key", out var skEl) ? skEl.GetString() : null;
                    if (!string.IsNullOrWhiteSpace(stateKey))
                    {
                        var membership = content.TryGetProperty("membership", out var mEl) ? mEl.GetString() : null;
                        if (membership is "join" or "invite")
                        {
                            memberIds.Add(stateKey);
                        }

                        if (content.TryGetProperty("displayname", out var dnEl) && dnEl.GetString() is { Length: > 0 } dn)
                        {
                            memberNames[stateKey] = dn;
                        }

                        if (content.TryGetProperty("avatar_url", out var uavEl) && uavEl.GetString() is { Length: > 0 } uav)
                        {
                            memberAvatars[stateKey] = mxcResolver(uav);
                        }
                    }
                    break;
            }
        }

        if (roomEl.TryGetProperty("state", out var stateEl) &&
            stateEl.TryGetProperty("events", out var stateEvents) &&
            stateEvents.ValueKind == JsonValueKind.Array)
        {
            foreach (var ev in stateEvents.EnumerateArray())
            {
                InspectStateEvent(ev);
            }
        }

        var rawTimelineEvents = new List<JsonElement>();
        string? prevBatch = null;
        if (roomEl.TryGetProperty("timeline", out var timelineEl) && timelineEl.ValueKind == JsonValueKind.Object)
        {
            if (timelineEl.TryGetProperty("prev_batch", out var pbEl))
            {
                prevBatch = pbEl.GetString();
            }

            if (timelineEl.TryGetProperty("events", out var tlEvents) && tlEvents.ValueKind == JsonValueKind.Array)
            {
                foreach (var ev in tlEvents.EnumerateArray())
                {
                    InspectStateEvent(ev);
                    rawTimelineEvents.Add(ev);
                }
            }
        }

        if (isSpace)
        {
            return null;
        }

        var joinedMembersCount = memberIds.Count;
        var heroes = new List<string>();
        if (roomEl.TryGetProperty("summary", out var summaryEl) && summaryEl.ValueKind == JsonValueKind.Object)
        {
            if (summaryEl.TryGetProperty("m.joined_member_count", out var jmcEl) && jmcEl.TryGetInt32(out var jmc))
            {
                joinedMembersCount = jmc;
            }

            if (summaryEl.TryGetProperty("m.heroes", out var heroesEl) && heroesEl.ValueKind == JsonValueKind.Array)
            {
                foreach (var hero in heroesEl.EnumerateArray())
                {
                    if (hero.GetString() is { Length: > 0 } heroId)
                    {
                        heroes.Add(heroId);
                        memberIds.Add(heroId);
                    }
                }
            }
        }

        var unreadCount = 0;
        if (roomEl.TryGetProperty("unread_notifications", out var unreadEl) &&
            unreadEl.TryGetProperty("notification_count", out var notifEl) &&
            notifEl.TryGetInt32(out var nc))
        {
            unreadCount = nc;
        }

        if (roomEl.TryGetProperty("account_data", out var roomAccountData) &&
            roomAccountData.TryGetProperty("events", out var adEvents) &&
            adEvents.ValueKind == JsonValueKind.Array)
        {
            foreach (var ev in adEvents.EnumerateArray())
            {
                var type = ev.TryGetProperty("type", out var tEl) ? tEl.GetString() : null;
                if (!ev.TryGetProperty("content", out var content) || content.ValueKind != JsonValueKind.Object)
                {
                    continue;
                }

                if (type == "m.tag" && content.TryGetProperty("tags", out var tags) && tags.ValueKind == JsonValueKind.Object)
                {
                    isPinned = tags.TryGetProperty("m.favourite", out _);
                    isLowPriority = tags.TryGetProperty("m.lowpriority", out _);
                }
                else if (type is "m.marked_unread" or "com.famedly.marked_unread")
                {
                    if (content.TryGetProperty("unread", out var uEl) && uEl.ValueKind is JsonValueKind.True or JsonValueKind.False)
                    {
                        isMarkedUnread = uEl.GetBoolean();
                    }
                }
            }
        }

        if (roomEl.TryGetProperty("ephemeral", out var ephEl) &&
            ephEl.TryGetProperty("events", out var ephEvents) &&
            ephEvents.ValueKind == JsonValueKind.Array)
        {
            foreach (var ev in ephEvents.EnumerateArray())
            {
                if (ev.TryGetProperty("type", out var tEl) && tEl.GetString() == "m.typing" &&
                    ev.TryGetProperty("content", out var content) &&
                    content.TryGetProperty("user_ids", out var uids) &&
                    uids.ValueKind == JsonValueKind.Array)
                {
                    foreach (var uid in uids.EnumerateArray())
                    {
                        if (uid.GetString() is { Length: > 0 } u && !string.Equals(u, currentUserId, StringComparison.Ordinal))
                        {
                            typingUserIds.Add(memberNames.TryGetValue(u, out var dn) ? dn : u);
                        }
                    }
                }
            }
        }

        var timelineMessages = ParseTimelineEvents(
            roomId,
            rawTimelineEvents,
            currentUserId,
            memberNames,
            memberAvatars,
            mxcResolver);

        var memberList = memberIds.ToList();
        var otherMember = heroes.FirstOrDefault(h => !string.Equals(h, currentUserId, StringComparison.Ordinal))
                          ?? memberList.FirstOrDefault(m => !string.Equals(m, currentUserId, StringComparison.Ordinal));

        var displayName = roomName;
        if (string.IsNullOrWhiteSpace(displayName))
        {
            if (otherMember is not null)
            {
                displayName = memberNames.TryGetValue(otherMember, out var otherName) ? otherName : otherMember;
            }
            else
            {
                displayName = canonicalAlias ?? roomId;
            }
        }

        var avatarUrl = mxcResolver(roomAvatarMxc);
        if (string.IsNullOrWhiteSpace(avatarUrl) && otherMember is not null &&
            memberAvatars.TryGetValue(otherMember, out var otherAvatar))
        {
            avatarUrl = otherAvatar;
        }

        var lastMsg = timelineMessages.LastOrDefault();
        var lastMessageText = lastMsg?.Body ?? string.Empty;
        var lastTimestampMs = lastMsg?.TimestampMs ?? 0;

        var isDirect = isDirectAccountData || joinedMembersCount <= 2;
        var network = BridgeNetworkDetector.DetectNetwork(displayName, roomTopic, canonicalAlias, memberList);
        var isWhatsAppStatus = BridgeNetworkDetector.IsWhatsAppStatusRoom(displayName, roomTopic, canonicalAlias);
        var isBridgeBotRoom = BridgeNetworkDetector.IsBridgeBotRoom(
            displayName,
            memberList,
            lastMessageText,
            isDirect,
            joinedMembersCount > 0 ? joinedMembersCount : null);

        var enrichedMessages = timelineMessages
            .Select(m => m with { Network = network })
            .ToList();

        var summary = new ChatRoomSummary(
            Id: roomId,
            DisplayName: displayName,
            LastMessage: lastMessageText,
            LastTimestampMs: lastTimestampMs,
            UnreadCount: unreadCount,
            IsMarkedUnread: isMarkedUnread,
            IsEncrypted: isEncrypted,
            IsDirect: isDirect,
            IsPinned: isPinned,
            IsLowPriority: isLowPriority,
            Network: network,
            AvatarUrl: avatarUrl,
            IsBridgeBotRoom: isBridgeBotRoom,
            MemberUserIds: memberList,
            JoinedMembersCount: Math.Max(joinedMembersCount, memberList.Count),
            IsWhatsAppStatus: isWhatsAppStatus);

        return new RoomSyncUpdate(summary, enrichedMessages, prevBatch, typingUserIds);
    }

    private static List<ChatMessage> ParseTimelineEvents(
        string roomId,
        IReadOnlyList<JsonElement> events,
        string currentUserId,
        IReadOnlyDictionary<string, string> memberNames,
        IReadOnlyDictionary<string, string?> memberAvatars,
        Func<string?, string?> mxcResolver)
    {
        var messages = new List<ChatMessage>();
        var byEventId = new Dictionary<string, int>(StringComparer.Ordinal);
        var reactionsByTarget = new Dictionary<string, List<(string Emoji, string Sender)>>(StringComparer.Ordinal);

        foreach (var ev in events)
        {
            var type = ev.TryGetProperty("type", out var tEl) ? tEl.GetString() : null;
            var eventId = ev.TryGetProperty("event_id", out var idEl) ? idEl.GetString() : null;
            var sender = ev.TryGetProperty("sender", out var sEl) ? sEl.GetString() ?? string.Empty : string.Empty;
            var ts = ev.TryGetProperty("origin_server_ts", out var tsEl) && tsEl.TryGetInt64(out var tsVal) ? tsVal : 0L;

            if (!ev.TryGetProperty("content", out var content) || content.ValueKind != JsonValueKind.Object)
            {
                continue;
            }

            if (type == "m.reaction")
            {
                if (content.TryGetProperty("m.relates_to", out var rel) &&
                    rel.TryGetProperty("event_id", out var targetIdEl) &&
                    rel.TryGetProperty("key", out var keyEl) &&
                    targetIdEl.GetString() is { Length: > 0 } targetId &&
                    keyEl.GetString() is { Length: > 0 } emoji)
                {
                    if (!reactionsByTarget.TryGetValue(targetId, out var list))
                    {
                        list = new List<(string, string)>();
                        reactionsByTarget[targetId] = list;
                    }

                    list.Add((emoji, sender));
                }

                continue;
            }

            if (type == "m.room.redaction")
            {
                var redacts = ev.TryGetProperty("redacts", out var rEl) ? rEl.GetString() : null;
                if (!string.IsNullOrEmpty(redacts) && byEventId.TryGetValue(redacts, out var idx))
                {
                    messages[idx] = messages[idx] with
                    {
                        Body = "Messaggio eliminato",
                        Kind = MessageKind.Redacted,
                    };
                }

                continue;
            }

            if (type == "m.room.encrypted")
            {
                var senderName = ResolveSenderName(sender, memberNames);
                memberAvatars.TryGetValue(sender, out var avatar);
                var encryptedMsg = new ChatMessage(
                    Id: eventId ?? Guid.NewGuid().ToString("N"),
                    EventId: eventId,
                    SenderId: sender,
                    SenderName: senderName,
                    SenderAvatarUrl: avatar,
                    IsOwn: string.Equals(sender, currentUserId, StringComparison.Ordinal),
                    TimestampMs: ts,
                    Body: "🔒 Messaggio cifrato (E2EE)",
                    Kind: MessageKind.Notice,
                    RoomId: roomId);
                if (!string.IsNullOrEmpty(eventId))
                {
                    byEventId[eventId] = messages.Count;
                }

                messages.Add(encryptedMsg);
                continue;
            }

            if (type != "m.room.message")
            {
                continue;
            }

            // Handle edits (m.replace).
            if (content.TryGetProperty("m.relates_to", out var relatesTo) &&
                relatesTo.TryGetProperty("rel_type", out var relTypeEl) &&
                relTypeEl.GetString() == "m.replace" &&
                relatesTo.TryGetProperty("event_id", out var editedIdEl) &&
                editedIdEl.GetString() is { Length: > 0 } editedId)
            {
                var newBody = content.TryGetProperty("m.new_content", out var newContent) &&
                              newContent.TryGetProperty("body", out var newBodyEl)
                    ? newBodyEl.GetString()
                    : content.TryGetProperty("body", out var fallbackBody)
                        ? fallbackBody.GetString()
                        : null;

                if (newBody is not null && byEventId.TryGetValue(editedId, out var editIdx))
                {
                    messages[editIdx] = messages[editIdx] with
                    {
                        Body = newBody,
                        IsEdited = true,
                    };
                }

                continue;
            }

            var msgType = content.TryGetProperty("msgtype", out var mtEl) ? mtEl.GetString() : "m.text";
            var rawBody = content.TryGetProperty("body", out var bodyEl) ? bodyEl.GetString() ?? string.Empty : string.Empty;
            var mxcUrl = content.TryGetProperty("url", out var urlEl) ? urlEl.GetString() : null;
            var fileName = content.TryGetProperty("filename", out var fnEl) ? fnEl.GetString() : null;
            string? mimeType = null;
            if (content.TryGetProperty("info", out var infoEl) && infoEl.ValueKind == JsonValueKind.Object &&
                infoEl.TryGetProperty("mimetype", out var mimeEl))
            {
                mimeType = mimeEl.GetString();
            }

            var kind = msgType switch
            {
                "m.text" or "m.emote" => MessageKind.Text,
                "m.image" => MessageKind.Image,
                "m.audio" => MessageKind.Audio,
                "m.video" => MessageKind.Video,
                "m.file" => MessageKind.File,
                "m.notice" => MessageKind.Notice,
                _ => MessageKind.Other,
            };

            string? replyToEventId = null;
            string? replyToSender = null;
            string? replyToBody = null;
            var cleanBody = rawBody;

            if (content.TryGetProperty("m.relates_to", out var replyRel) &&
                replyRel.TryGetProperty("m.in_reply_to", out var inReplyTo) &&
                inReplyTo.TryGetProperty("event_id", out var replyEvIdEl))
            {
                replyToEventId = replyEvIdEl.GetString();
                if (!string.IsNullOrEmpty(replyToEventId) && byEventId.TryGetValue(replyToEventId, out var targetIdx))
                {
                    replyToSender = messages[targetIdx].SenderName;
                    replyToBody = messages[targetIdx].Body;
                }

                (cleanBody, var fallbackSender, var fallbackReply) = StripMatrixReplyFallback(rawBody);
                replyToSender ??= fallbackSender;
                replyToBody ??= fallbackReply;
            }

            var displaySender = ResolveSenderName(sender, memberNames);
            memberAvatars.TryGetValue(sender, out var senderAvatar);

            var msg = new ChatMessage(
                Id: eventId ?? Guid.NewGuid().ToString("N"),
                EventId: eventId,
                SenderId: sender,
                SenderName: displaySender,
                SenderAvatarUrl: senderAvatar,
                IsOwn: string.Equals(sender, currentUserId, StringComparison.Ordinal),
                TimestampMs: ts,
                Body: cleanBody,
                Kind: kind,
                MediaMxcUri: mxcUrl,
                MediaHttpUrl: mxcResolver(mxcUrl),
                MimeType: mimeType,
                FileName: fileName ?? (kind != MessageKind.Text ? cleanBody : null),
                ReplyToEventId: replyToEventId,
                ReplyToBody: replyToBody,
                ReplyToSender: replyToSender,
                RoomId: roomId);

            if (!string.IsNullOrEmpty(eventId))
            {
                byEventId[eventId] = messages.Count;
            }

            messages.Add(msg);
        }

        // Attach aggregated reactions.
        foreach (var (targetId, entries) in reactionsByTarget)
        {
            if (!byEventId.TryGetValue(targetId, out var idx))
            {
                continue;
            }

            var grouped = entries
                .GroupBy(e => e.Emoji, StringComparer.Ordinal)
                .Select(g => new ReactionCount(
                    g.Key,
                    g.Count(),
                    g.Any(e => string.Equals(e.Sender, currentUserId, StringComparison.Ordinal))))
                .ToList();

            messages[idx] = messages[idx] with { Reactions = grouped };
        }

        return messages;
    }

    private static (string CleanBody, string? QuotedSender, string? QuotedBody) StripMatrixReplyFallback(string body)
    {
        if (!body.StartsWith("> ", StringComparison.Ordinal))
        {
            return (body, null, null);
        }

        var lines = body.Split('\n');
        var i = 0;
        var quoted = new List<string>();
        while (i < lines.Length && lines[i].StartsWith("> ", StringComparison.Ordinal))
        {
            quoted.Add(lines[i][2..]);
            i++;
        }

        if (i < lines.Length && string.IsNullOrWhiteSpace(lines[i]))
        {
            i++;
        }

        var clean = string.Join('\n', lines.Skip(i)).Trim();
        if (string.IsNullOrEmpty(clean))
        {
            clean = body;
        }

        string? quotedSender = null;
        string? quotedText = null;
        if (quoted.Count > 0)
        {
            var first = quoted[0];
            if (first.StartsWith('<') && first.IndexOf('>') is > 1 and var endIdx)
            {
                quotedSender = first[1..endIdx];
                quoted[0] = first[(endIdx + 1)..].TrimStart();
            }

            quotedText = string.Join(' ', quoted).Trim();
        }

        return (clean, quotedSender, quotedText);
    }

    private static string ResolveSenderName(string senderId, IReadOnlyDictionary<string, string> memberNames)
    {
        if (memberNames.TryGetValue(senderId, out var name) && !string.IsNullOrWhiteSpace(name))
        {
            return name;
        }

        var clean = senderId.TrimStart('@');
        var colon = clean.IndexOf(':');
        return colon > 0 ? clean[..colon] : senderId;
    }

    private static (string? Server, string? MediaId) ParseMxcUri(string? mxcUri)
    {
        if (string.IsNullOrWhiteSpace(mxcUri) || !mxcUri.StartsWith("mxc://", StringComparison.OrdinalIgnoreCase))
        {
            return (null, null);
        }

        var remainder = mxcUri["mxc://".Length..];
        var slash = remainder.IndexOf('/');
        if (slash <= 0 || slash + 1 >= remainder.Length)
        {
            return (null, null);
        }

        return (remainder[..slash], remainder[(slash + 1)..]);
    }

    private SessionCredentials RequireSession() =>
        _session ?? throw new InvalidOperationException("Matrix client is not authenticated.");

    private HttpRequestMessage CreateAuthedRequest(HttpMethod method, string relativeUrl, object? jsonBody = null)
    {
        var session = RequireSession();
        var request = new HttpRequestMessage(method, $"{session.HomeserverUrl.TrimEnd('/')}{relativeUrl}");
        request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", session.AccessToken);
        if (jsonBody is not null)
        {
            request.Content = CreateJsonContent(jsonBody);
        }

        return request;
    }

    private static StringContent CreateJsonContent(object payload) =>
        new(JsonSerializer.Serialize(payload, JsonOptions), Encoding.UTF8, "application/json");

    private static void EnsureMatrixSuccess(HttpResponseMessage response, string body)
    {
        if (response.IsSuccessStatusCode)
        {
            return;
        }

        string? matrixError = null;
        try
        {
            using var doc = JsonDocument.Parse(body);
            if (doc.RootElement.TryGetProperty("error", out var errEl))
            {
                matrixError = errEl.GetString();
            }
        }
        catch
        {
            // Ignore JSON parse errors on non-JSON error pages.
        }

        throw new HttpRequestException(
            matrixError ?? $"Matrix API error {(int)response.StatusCode} ({response.ReasonPhrase})",
            null,
            response.StatusCode);
    }

    private static string GenerateTransactionId() =>
        $"confluo_{DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()}_{Guid.NewGuid():N}";

    public void Dispose()
    {
        if (_ownsHttpClient)
        {
            _http.Dispose();
        }
    }
}
