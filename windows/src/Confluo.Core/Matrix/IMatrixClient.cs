using Confluo.Core.Models;

namespace Confluo.Core.Matrix;

/// <summary>
/// Abstraction over Matrix Client-Server operations.
/// Allows swapping the HTTP client with native Rust SDK bindings without changing UI or ViewModels.
/// </summary>
public interface IMatrixClient : IDisposable
{
    SessionCredentials? CurrentSession { get; }

    Task<string> ResolveHomeserverUrlAsync(string input, CancellationToken cancellationToken = default);

    Task<SessionCredentials> LoginAsync(
        string homeserverInput,
        string username,
        string password,
        string deviceDisplayName = "Confluo Windows",
        CancellationToken cancellationToken = default);

    Task<SessionCredentials> LoginWithTokenAsync(
        string homeserverInput,
        string loginToken,
        string deviceDisplayName = "Confluo Windows",
        CancellationToken cancellationToken = default) =>
        Task.FromException<SessionCredentials>(new NotSupportedException("Login con token non supportato."));

    Task<(string Token, long ExpiresInMs)> RequestLoginTokenAsync(
        CancellationToken cancellationToken = default) =>
        Task.FromException<(string, long)>(new NotSupportedException("Generazione token QR non supportata."));

    void RestoreSession(SessionCredentials credentials);

    Task LogoutAsync(CancellationToken cancellationToken = default);

    Task<SyncResult> SyncAsync(
        string? sinceToken,
        int timeoutMs = 25000,
        CancellationToken cancellationToken = default);

    Task<RoomTimelinePage> GetRoomMessagesAsync(
        string roomId,
        string? fromToken = null,
        int limit = 50,
        CancellationToken cancellationToken = default);

    Task<string> SendTextMessageAsync(
        string roomId,
        string body,
        string? replyToEventId = null,
        string? replyToSender = null,
        string? replyToBody = null,
        CancellationToken cancellationToken = default);

    Task<string> EditMessageAsync(
        string roomId,
        string originalEventId,
        string newBody,
        CancellationToken cancellationToken = default);

    Task RedactMessageAsync(
        string roomId,
        string eventId,
        string? reason = null,
        CancellationToken cancellationToken = default);

    Task<string> SendReactionAsync(
        string roomId,
        string targetEventId,
        string emoji,
        CancellationToken cancellationToken = default);

    Task<MediaUploadResult> UploadMediaAsync(
        Stream content,
        string contentType,
        string fileName,
        CancellationToken cancellationToken = default);

    Task<string> SendMediaMessageAsync(
        string roomId,
        string mxcUri,
        string fileName,
        string contentType,
        long sizeBytes,
        MessageKind kind,
        CancellationToken cancellationToken = default);

    Task<byte[]?> DownloadMediaAsync(
        string mxcUri,
        CancellationToken cancellationToken = default);

    string? ResolveMxcHttpUrl(string? mxcUri, int? width = null, int? height = null);

    Task MarkRoomReadAsync(
        string roomId,
        string latestEventId,
        CancellationToken cancellationToken = default);

    Task SendTypingAsync(
        string roomId,
        bool isTyping,
        int timeoutMs = 15000,
        CancellationToken cancellationToken = default);

    Task SetRoomTagAsync(
        string roomId,
        string tag,
        double order = 0.5,
        CancellationToken cancellationToken = default);

    Task RemoveRoomTagAsync(
        string roomId,
        string tag,
        CancellationToken cancellationToken = default);

    Task<IReadOnlyList<UserSearchHit>> SearchUsersAsync(
        string query,
        int limit = 20,
        CancellationToken cancellationToken = default);

    Task<bool?> UserExistsAsync(
        string userId,
        CancellationToken cancellationToken = default) => Task.FromResult<bool?>(null);

    Task<string> CreateDirectRoomAsync(
        string targetUserId,
        CancellationToken cancellationToken = default);

    Task JoinRoomAsync(
        string roomIdOrAlias,
        CancellationToken cancellationToken = default);

    Task LeaveRoomAsync(
        string roomId,
        CancellationToken cancellationToken = default);

    Task ForgetRoomAsync(
        string roomId,
        CancellationToken cancellationToken = default);
}
