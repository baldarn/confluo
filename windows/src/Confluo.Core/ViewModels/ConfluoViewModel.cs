using System.Collections.ObjectModel;
using CommunityToolkit.Mvvm.ComponentModel;
using Confluo.Core.Matrix;
using Confluo.Core.Models;
using Confluo.Core.Security;
using Confluo.Core.STT;

namespace Confluo.Core.ViewModels;

public enum AppSection
{
    Inbox,
    Bridges,
    Settings,
}

public sealed class ConfluoViewModel : ObservableObject, IDisposable
{
    private readonly IMatrixClient _matrixClient;
    private readonly ICredentialStore _credentialStore;
    private readonly SttClient _sttClient = new();
    private readonly object _sttLock = new();
    private readonly SemaphoreSlim _sttConcurrency = new(3, 3);
    private readonly Dictionary<string, string> _transcriptionsByEventId = new(StringComparer.Ordinal);
    private readonly HashSet<string> _transcribingEventIds = new(StringComparer.Ordinal);
    private readonly Dictionary<string, string> _transcriptionErrorsByEventId = new(StringComparer.Ordinal);
    private readonly Dictionary<string, ChatRoomSummary> _roomsById = new(StringComparer.Ordinal);
    private readonly Dictionary<string, List<ChatMessage>> _messagesByRoom = new(StringComparer.Ordinal);
    private readonly Dictionary<string, string?> _prevBatchByRoom = new(StringComparer.Ordinal);
    private readonly Dictionary<string, IReadOnlyList<string>> _typingByRoom = new(StringComparer.Ordinal);
    private readonly HashSet<string> _localMarkedUnread = new(StringComparer.Ordinal);
    private readonly OptimisticReadTracker _optimisticReadTracker = new();
    private readonly object _ownGhostLock = new();
    private HashSet<string> _ownBridgeGhostIds = new(StringComparer.Ordinal);
    private readonly HashSet<string> _confirmedOwnCustomGhosts = new(StringComparer.Ordinal);
    private readonly HashSet<BridgeNetwork> _disconnectedNetworks = new();
    private readonly Dictionary<BridgeNetwork, HashSet<string>> _hiddenLeavingRoomIdsByNetwork = new();
    private readonly Dictionary<BridgeNetwork, CancellationTokenSource> _cleanupCtsByNetwork = new();

    private CancellationTokenSource? _syncCts;
    private Task? _syncTask;
    private volatile string? _nextBatchToken;
    private bool _hasCompletedInitialSync;

    private bool _isAuthenticated;
    private bool _isBusy;
    private string _currentUserId = string.Empty;
    private string _homeserverUrl = string.Empty;
    private string _deviceId = string.Empty;
    private SyncStatus _syncStatus = SyncStatus.Disconnected;
    private string? _errorMessage;
    private AppSection _selectedSection = AppSection.Inbox;
    private InboxTab _selectedTab = InboxTab.Inbox;
    private BridgeNetwork? _selectedNetworkFilter;
    private string _searchQuery = string.Empty;
    private ChatRoomSummary? _activeRoom;
    private string _composerText = string.Empty;
    private ChatMessage? _replyToMessage;
    private ChatMessage? _editingMessage;
    private string _typingUsersText = string.Empty;
    private bool _notificationsEnabled = true;
    private bool _startWithWindows;
    private ThemeMode _themeMode = ThemeMode.System;
    private bool _autoTranscribeAudio;
    private string _sttBaseUrl = string.Empty;
    private bool _incognitoGlobal;
    private readonly HashSet<string> _incognitoRoomIds = new(StringComparer.Ordinal);
    private string _recoveryKeyInput = string.Empty;
    private bool _isLoadingOlderMessages;

    public ConfluoViewModel(IMatrixClient matrixClient, ICredentialStore credentialStore)
    {
        _matrixClient = matrixClient;
        _credentialStore = credentialStore;
    }

    /// <summary>
    /// Optional UI thread dispatcher hook (set by the WinUI 3 app via DispatcherQueue.TryEnqueue).
    /// </summary>
    public Action<Action>? UiDispatcher { get; set; }

    /// <summary>
    /// Raised when a new incoming message arrives after initial sync (used for desktop notifications).
    /// </summary>
    public event Action<ChatRoomSummary, ChatMessage>? NewIncomingMessage;
    public event Action<string>? RoomRead;
    public event Action<SourceWizardState?>? SourceWizardChanged;

    private SourceWizardState? _activeSourceWizard;
    private string? _wizardPendingAfterMgmt;
    private string? _wizardPendingAfterCancel;
    private bool _wizardRetriedMgmt;
    private bool _wizardRetriedCancel;
    private readonly HashSet<string> _wizardIgnoredMsgIds = new(StringComparer.Ordinal);

    public SourceWizardState? ActiveSourceWizard
    {
        get => _activeSourceWizard;
        private set
        {
            _activeSourceWizard = value;
            OnPropertyChanged();
            SourceWizardChanged?.Invoke(value);
        }
    }

    public ObservableCollection<ChatRoomSummary> FilteredRooms { get; } = new();

    public ObservableCollection<ChatMessage> ActiveMessages { get; } = new();

    public ObservableCollection<BridgeStatus> Bridges { get; } = new();

    public bool IsAuthenticated
    {
        get => _isAuthenticated;
        private set => SetProperty(ref _isAuthenticated, value);
    }

    public bool IsBusy
    {
        get => _isBusy;
        private set => SetProperty(ref _isBusy, value);
    }

    public string CurrentUserId
    {
        get => _currentUserId;
        private set => SetProperty(ref _currentUserId, value);
    }

    public string HomeserverUrl
    {
        get => _homeserverUrl;
        private set => SetProperty(ref _homeserverUrl, value);
    }

    public string DeviceId
    {
        get => _deviceId;
        private set => SetProperty(ref _deviceId, value);
    }

    public SyncStatus SyncStatus
    {
        get => _syncStatus;
        private set
        {
            if (SetProperty(ref _syncStatus, value))
            {
                OnPropertyChanged(nameof(SyncStatusLabel));
            }
        }
    }

    public string SyncStatusLabel => SyncStatus switch
    {
        SyncStatus.Running => "Connesso",
        SyncStatus.Connecting => "Connessione...",
        SyncStatus.Offline => "Offline",
        SyncStatus.Error => "Errore sync",
        _ => "Disconnesso",
    };

    public string? ErrorMessage
    {
        get => _errorMessage;
        set
        {
            if (SetProperty(ref _errorMessage, value))
            {
                OnPropertyChanged(nameof(HasError));
            }
        }
    }

    public bool HasError => !string.IsNullOrWhiteSpace(ErrorMessage);

    public AppSection SelectedSection
    {
        get => _selectedSection;
        set => SetProperty(ref _selectedSection, value);
    }

    public InboxTab SelectedTab
    {
        get => _selectedTab;
        set
        {
            if (SetProperty(ref _selectedTab, value))
            {
                RebuildFilteredRooms();
            }
        }
    }

    public BridgeNetwork? SelectedNetworkFilter
    {
        get => _selectedNetworkFilter;
        set
        {
            if (SetProperty(ref _selectedNetworkFilter, value))
            {
                RebuildFilteredRooms();
            }
        }
    }

    public string SearchQuery
    {
        get => _searchQuery;
        set
        {
            if (SetProperty(ref _searchQuery, value))
            {
                RebuildFilteredRooms();
            }
        }
    }

    public ChatRoomSummary? ActiveRoom
    {
        get => _activeRoom;
        private set
        {
            if (SetProperty(ref _activeRoom, value))
            {
                OnPropertyChanged(nameof(HasActiveRoom));
            }
        }
    }

    public bool HasActiveRoom => ActiveRoom is not null;

    public string ComposerText
    {
        get => _composerText;
        set => SetProperty(ref _composerText, value);
    }

    public ChatMessage? ReplyToMessage
    {
        get => _replyToMessage;
        set
        {
            if (SetProperty(ref _replyToMessage, value))
            {
                OnPropertyChanged(nameof(HasReplyDraft));
            }
        }
    }

    public bool HasReplyDraft => ReplyToMessage is not null;

    public ChatMessage? EditingMessage
    {
        get => _editingMessage;
        set
        {
            if (SetProperty(ref _editingMessage, value))
            {
                OnPropertyChanged(nameof(HasEditDraft));
            }
        }
    }

    public bool HasEditDraft => EditingMessage is not null;

    public string TypingUsersText
    {
        get => _typingUsersText;
        private set
        {
            if (SetProperty(ref _typingUsersText, value))
            {
                OnPropertyChanged(nameof(HasTypingUsers));
            }
        }
    }

    public bool HasTypingUsers => !string.IsNullOrWhiteSpace(TypingUsersText);

    public bool NotificationsEnabled
    {
        get => _notificationsEnabled;
        set => SetProperty(ref _notificationsEnabled, value);
    }

    public bool IncognitoGlobal
    {
        get => _incognitoGlobal;
        set
        {
            if (SetProperty(ref _incognitoGlobal, value))
            {
                OnPropertyChanged(nameof(IsActiveRoomIncognito));
            }
        }
    }

    public IReadOnlyCollection<string> IncognitoRoomIds => _incognitoRoomIds;

    public bool IsActiveRoomIncognito => ActiveRoom is not null && IsRoomIncognito(ActiveRoom.Id);

    public bool IsRoomIncognito(string roomId) =>
        _incognitoGlobal || _incognitoRoomIds.Contains(roomId);

    public void SetIncognitoRoomIds(IEnumerable<string>? roomIds)
    {
        _incognitoRoomIds.Clear();
        if (roomIds is not null)
        {
            foreach (var id in roomIds)
            {
                if (!string.IsNullOrWhiteSpace(id))
                {
                    _incognitoRoomIds.Add(id);
                }
            }
        }

        OnPropertyChanged(nameof(IncognitoRoomIds));
        OnPropertyChanged(nameof(IsActiveRoomIncognito));
    }

    public bool ToggleRoomIncognito(string roomId)
    {
        bool enabled;
        if (_incognitoRoomIds.Remove(roomId))
        {
            enabled = false;
        }
        else
        {
            _incognitoRoomIds.Add(roomId);
            enabled = true;
        }

        OnPropertyChanged(nameof(IncognitoRoomIds));
        OnPropertyChanged(nameof(IsActiveRoomIncognito));
        return enabled;
    }

    public bool StartWithWindows
    {
        get => _startWithWindows;
        set => SetProperty(ref _startWithWindows, value);
    }

    public ThemeMode ThemeMode
    {
        get => _themeMode;
        set => SetProperty(ref _themeMode, value);
    }

    public bool AutoTranscribeAudio
    {
        get => _autoTranscribeAudio;
        set => SetProperty(ref _autoTranscribeAudio, value);
    }

    public string SttBaseUrl
    {
        get => _sttBaseUrl;
        set => SetProperty(ref _sttBaseUrl, value);
    }

    public string RecoveryKeyInput
    {
        get => _recoveryKeyInput;
        set => SetProperty(ref _recoveryKeyInput, value);
    }

    public bool IsLoadingOlderMessages
    {
        get => _isLoadingOlderMessages;
        private set => SetProperty(ref _isLoadingOlderMessages, value);
    }

    public int TotalUnreadCount => _roomsById.Values
        .Where(r => r.IsConversation && !r.IsLowPriority)
        .Sum(r => r.UnreadCount > 0 ? r.UnreadCount : (r.IsMarkedUnread ? 1 : 0));

    public IReadOnlyList<BridgeNetwork> ActiveNetworks => _roomsById.Values
        .Where(r => r.IsConversation)
        .Select(r => r.Network)
        .Distinct()
        .OrderBy(n => (int)n)
        .ToList();

    public async Task<bool> TryRestoreSessionAsync(CancellationToken cancellationToken = default)
    {
        var saved = await _credentialStore.LoadAsync(cancellationToken);
        if (saved is null || string.IsNullOrWhiteSpace(saved.AccessToken))
        {
            return false;
        }

        _matrixClient.RestoreSession(saved);
        _nextBatchToken = saved.SyncToken;
        RunOnUi(() =>
        {
            CurrentUserId = saved.UserId;
            HomeserverUrl = saved.HomeserverUrl;
            DeviceId = saved.DeviceId;
            IsAuthenticated = true;
            RebuildBridges();
        });

        StartSyncLoop();
        return true;
    }

    public async Task<(string Token, long ExpiresInMs)?> RequestLoginTokenAsync(
        CancellationToken cancellationToken = default)
    {
        try
        {
            return await _matrixClient.RequestLoginTokenAsync(cancellationToken);
        }
        catch
        {
            return null;
        }
    }

    public async Task<bool> LoginAsync(
        string homeserverInput,
        string username,
        string password,
        CancellationToken cancellationToken = default)
    {
        if (string.IsNullOrWhiteSpace(homeserverInput) ||
            string.IsNullOrWhiteSpace(username) ||
            string.IsNullOrWhiteSpace(password))
        {
            ErrorMessage = "Inserisci homeserver, nome utente e password.";
            return false;
        }

        RunOnUi(() =>
        {
            IsBusy = true;
            ErrorMessage = null;
            SyncStatus = SyncStatus.Connecting;
        });

        try
        {
            var creds = await _matrixClient.LoginAsync(homeserverInput, username, password, "Confluo Windows", cancellationToken);
            await _credentialStore.SaveAsync(creds, cancellationToken);

            _nextBatchToken = null;
            _hasCompletedInitialSync = false;

            RunOnUi(() =>
            {
                CurrentUserId = creds.UserId;
                HomeserverUrl = creds.HomeserverUrl;
                DeviceId = creds.DeviceId;
                IsAuthenticated = true;
                RebuildBridges();
            });

            StartSyncLoop();
            return true;
        }
        catch (Exception ex)
        {
            RunOnUi(() =>
            {
                SyncStatus = SyncStatus.Error;
                ErrorMessage = $"Accesso non riuscito: {ex.Message}";
            });
            return false;
        }
        finally
        {
            RunOnUi(() => IsBusy = false);
        }
    }

    public async Task LogoutAsync(CancellationToken cancellationToken = default)
    {
        StopSyncLoop();
        try
        {
            await _matrixClient.LogoutAsync(cancellationToken);
        }
        catch
        {
            // Continue clearing local session even if server logout fails.
        }

        await _credentialStore.ClearAsync(cancellationToken);

        _roomsById.Clear();
        _messagesByRoom.Clear();
        lock (_sttLock)
        {
            _transcriptionsByEventId.Clear();
            _transcribingEventIds.Clear();
            _transcriptionErrorsByEventId.Clear();
        }
        _prevBatchByRoom.Clear();
        _typingByRoom.Clear();
        _localMarkedUnread.Clear();
        CancelAllBridgeCleanups();
        _disconnectedNetworks.Clear();
        _hiddenLeavingRoomIdsByNetwork.Clear();
        _optimisticReadTracker.ClearAll();
        lock (_ownGhostLock)
        {
            _ownBridgeGhostIds = new HashSet<string>(StringComparer.Ordinal);
            _confirmedOwnCustomGhosts.Clear();
        }
        _nextBatchToken = null;
        _hasCompletedInitialSync = false;

        RunOnUi(() =>
        {
            IsAuthenticated = false;
            CurrentUserId = string.Empty;
            HomeserverUrl = string.Empty;
            DeviceId = string.Empty;
            SyncStatus = SyncStatus.Disconnected;
            ActiveRoom = null;
            FilteredRooms.Clear();
            ActiveMessages.Clear();
            Bridges.Clear();
            ComposerText = string.Empty;
            ReplyToMessage = null;
            EditingMessage = null;
            ErrorMessage = null;
        });
    }

    public void StartSyncLoop()
    {
        StopSyncLoop();
        _syncCts = new CancellationTokenSource();
        var ct = _syncCts.Token;
        _syncTask = Task.Run(() => SyncLoopAsync(ct), ct);
    }

    public void StopSyncLoop()
    {
        if (_syncCts is not null)
        {
            _syncCts.Cancel();
            _syncCts.Dispose();
            _syncCts = null;
        }

        _syncTask = null;
    }

    private async Task SyncLoopAsync(CancellationToken ct)
    {
        var backoffMs = 1500;
        var hadSyncError = false;
        while (!ct.IsCancellationRequested)
        {
            try
            {
                RunOnUi(() =>
                {
                    if (SyncStatus != SyncStatus.Running)
                    {
                        SyncStatus = SyncStatus.Connecting;
                    }
                });

                var sinceToken = _nextBatchToken;
                var syncStartedMs = Environment.TickCount64;
                var result = await _matrixClient.SyncAsync(sinceToken, 25000, ct).ConfigureAwait(false);
                var syncElapsedMs = Environment.TickCount64 - syncStartedMs;
                var tokenStalled = !string.IsNullOrEmpty(sinceToken) &&
                    syncElapsedMs < 2000 &&
                    (string.IsNullOrEmpty(result.NextBatch) ||
                     string.Equals(result.NextBatch, sinceToken, StringComparison.Ordinal));

                if (!string.IsNullOrEmpty(result.NextBatch))
                {
                    _nextBatchToken = result.NextBatch;
                }

                await RunOnUiAsync(() =>
                {
                    ApplySyncResult(result);
                    SyncStatus = SyncStatus.Running;
                    if (hadSyncError &&
                        (ErrorMessage?.StartsWith("Connessione persa:", StringComparison.Ordinal) == true ||
                         ErrorMessage?.StartsWith("Errore di sincronizzazione:", StringComparison.Ordinal) == true))
                    {
                        ErrorMessage = null;
                    }
                }, ct).ConfigureAwait(false);
                hadSyncError = false;

                if (_matrixClient.CurrentSession is { } session && !string.IsNullOrEmpty(result.NextBatch))
                {
                    await _credentialStore.SaveAsync(session with { SyncToken = result.NextBatch }, ct).ConfigureAwait(false);
                }

                if (tokenStalled)
                {
                    await Task.Delay(backoffMs, ct).ConfigureAwait(false);
                    backoffMs = Math.Min(backoffMs * 2, 15000);
                }
                else
                {
                    backoffMs = 1500;
                }
            }
            catch (OperationCanceledException)
            {
                break;
            }
            catch (HttpRequestException ex)
            {
                hadSyncError = true;
                RunOnUi(() =>
                {
                    SyncStatus = SyncStatus.Offline;
                    ErrorMessage = $"Connessione persa: {ex.Message}";
                });
                await Task.Delay(backoffMs, ct).ConfigureAwait(false);
                backoffMs = Math.Min(backoffMs * 2, 15000);
            }
            catch (Exception ex)
            {
                hadSyncError = true;
                RunOnUi(() =>
                {
                    SyncStatus = SyncStatus.Error;
                    ErrorMessage = $"Errore di sincronizzazione: {ex.Message}";
                });
                await Task.Delay(backoffMs, ct).ConfigureAwait(false);
                backoffMs = Math.Min(backoffMs * 2, 15000);
            }
        }
    }

    /// <summary>
    /// Applies a single SyncResult payload to local room, timeline, typing, and bridge state.
    /// Exposed publicly so unit tests can drive deterministic sync states.
    /// </summary>
    public void ApplySyncResult(SyncResult result)
    {
        if (!string.IsNullOrEmpty(result.NextBatch))
        {
            _nextBatchToken = result.NextBatch;
        }
        var notificationsToRaise = new List<(ChatRoomSummary Room, ChatMessage Message)>();

        foreach (var leftId in result.LeftRoomIds)
        {
            _roomsById.Remove(leftId);
            _messagesByRoom.Remove(leftId);
            _prevBatchByRoom.Remove(leftId);
            _typingByRoom.Remove(leftId);
            foreach (var hiddenSet in _hiddenLeavingRoomIdsByNetwork.Values)
            {
                hiddenSet.Remove(leftId);
            }
            if (ActiveRoom?.Id == leftId)
            {
                ActiveRoom = null;
                ActiveMessages.Clear();
            }
        }

        foreach (var update in result.JoinedRooms)
        {
            var incoming = update.Summary;
            if (IsRoomHiddenLeaving(incoming.Id))
            {
                continue;
            }
            var hasExisting = _roomsById.TryGetValue(incoming.Id, out var existing);
            var isBotRoom = incoming.IsBridgeBotRoom || (hasExisting && existing!.IsBridgeBotRoom);
            var effectiveNetwork = incoming.Network != BridgeNetwork.Matrix
                ? incoming.Network
                : (hasExisting ? existing!.Network : BridgeNetwork.Matrix);
            if (isBotRoom && _hasCompletedInitialSync)
            {
                var hasNewLogin = update.TimelineMessages.Any(m =>
                    !m.IsOwn &&
                    (m.Body.Contains("successfully logged in", StringComparison.OrdinalIgnoreCase) ||
                     m.Body.Contains("logged in as", StringComparison.OrdinalIgnoreCase)));
                if (hasNewLogin)
                {
                    MarkNetworkReconnected(effectiveNetwork);
                }
            }
            if (!isBotRoom &&
                effectiveNetwork != BridgeNetwork.Matrix &&
                _disconnectedNetworks.Contains(effectiveNetwork))
            {
                continue;
            }
            if (hasExisting && existing is not null)
            {
                var mergedMembers = existing.MemberUserIds
                    .Concat(incoming.MemberUserIds)
                    .Distinct(StringComparer.Ordinal)
                    .ToList();

                var mergedDisplayName = !string.IsNullOrWhiteSpace(incoming.DisplayName) && incoming.DisplayName != incoming.Id
                    ? incoming.DisplayName
                    : existing.DisplayName;

                var mergedLastMsg = !string.IsNullOrWhiteSpace(incoming.LastMessage)
                    ? incoming.LastMessage
                    : existing.LastMessage;

                var mergedTs = incoming.LastTimestampMs > 0
                    ? Math.Max(incoming.LastTimestampMs, existing.LastTimestampMs)
                    : existing.LastTimestampMs;

                incoming = incoming with
                {
                    DisplayName = mergedDisplayName,
                    LastMessage = mergedLastMsg,
                    LastTimestampMs = mergedTs,
                    AvatarUrl = incoming.AvatarUrl ?? existing.AvatarUrl,
                    IsEncrypted = incoming.IsEncrypted || existing.IsEncrypted,
                    IsBridgeBotRoom = isBotRoom,
                    IsWhatsAppStatus = incoming.IsWhatsAppStatus || existing.IsWhatsAppStatus,
                    Network = effectiveNetwork,
                    MemberUserIds = mergedMembers,
                    JoinedMembersCount = Math.Max(incoming.JoinedMembersCount, existing.JoinedMembersCount),
                    IsMarkedUnread = incoming.IsMarkedUnread || _localMarkedUnread.Contains(incoming.Id),
                };
            }
            else if (_localMarkedUnread.Contains(incoming.Id))
            {
                incoming = incoming with { IsMarkedUnread = true };
            }

            if (_optimisticReadTracker.ShouldSuppressUnread(
                    incoming.Id,
                    incoming.UnreadCount,
                    incoming.IsMarkedUnread,
                    incoming.LastTimestampMs))
            {
                incoming = incoming with { UnreadCount = 0, IsMarkedUnread = false };
            }

            _roomsById[incoming.Id] = incoming;

            if (!string.IsNullOrEmpty(update.PrevBatchToken) && !_prevBatchByRoom.ContainsKey(incoming.Id))
            {
                _prevBatchByRoom[incoming.Id] = update.PrevBatchToken;
            }

            _typingByRoom[incoming.Id] = update.TypingUserIds;

            if (update.TimelineMessages.Count > 0)
            {
                if (!_messagesByRoom.TryGetValue(incoming.Id, out var list))
                {
                    list = new List<ChatMessage>();
                    _messagesByRoom[incoming.Id] = list;
                }

                var existingIds = list
                    .Where(m => !string.IsNullOrEmpty(m.EventId))
                    .Select(m => m.EventId!)
                    .ToHashSet(StringComparer.Ordinal);

                foreach (var msg in update.TimelineMessages)
                {
                    if (!string.IsNullOrEmpty(msg.EventId) && existingIds.Contains(msg.EventId))
                    {
                        var existingIdx = list.FindIndex(m => m.EventId == msg.EventId);
                        if (existingIdx >= 0)
                        {
                            list[existingIdx] = msg;
                        }
                        continue;
                    }

                    list.Add(msg);
                    if (!string.IsNullOrEmpty(msg.EventId))
                    {
                        existingIds.Add(msg.EventId);
                    }

                    if (_hasCompletedInitialSync && !msg.IsOwn && incoming.IsConversation && NotificationsEnabled)
                    {
                        notificationsToRaise.Add((incoming, msg));
                    }
                }

                list.Sort((a, b) => a.TimestampMs.CompareTo(b.TimestampMs));
            }
        }

        _hasCompletedInitialSync = true;
        RefreshOwnBridgeGhosts();

        foreach (var roomId in _roomsById.Keys.ToList())
        {
            if (_roomsById[roomId].UnreadCount > 0 &&
                _messagesByRoom.TryGetValue(roomId, out var msgs) &&
                msgs.Count > 0 &&
                msgs[^1].IsOwn)
            {
                _roomsById[roomId] = _roomsById[roomId] with { UnreadCount = 0 };
            }
        }

        foreach (var net in GetNetworksWithOrphanedLogoutChats())
        {
            _disconnectedNetworks.Add(net);
            ClearNetworkChats(net);
        }

        RebuildFilteredRooms();
        RebuildBridges();
        OnPropertyChanged(nameof(TotalUnreadCount));
        OnPropertyChanged(nameof(ActiveNetworks));
        ProcessSourceWizardSync();

        if (ActiveRoom is not null && _roomsById.TryGetValue(ActiveRoom.Id, out var updatedActive))
        {
            ActiveRoom = updatedActive;
            SyncActiveMessagesCollection(updatedActive.Id);
            UpdateTypingText(updatedActive.Id);
        }

        var domain = _matrixClient.CurrentSession?.HomeserverDomain ?? string.Empty;
        HashSet<string> ownGhostsSnapshot;
        lock (_ownGhostLock)
        {
            ownGhostsSnapshot = _ownBridgeGhostIds;
        }
        foreach (var (room, msg) in notificationsToRaise)
        {
            if (ownGhostsSnapshot.Contains(msg.SenderId) ||
                BridgeNetworkDetector.IsOwnCustomBridgeGhost(msg.SenderId, msg.SenderName, domain))
            {
                continue;
            }

            NewIncomingMessage?.Invoke(room, msg);
        }
    }

    private void RefreshOwnBridgeGhosts()
    {
        var domain = _matrixClient.CurrentSession?.HomeserverDomain ?? string.Empty;
        if (string.IsNullOrWhiteSpace(domain))
        {
            return;
        }

        var selfUserId = _matrixClient.CurrentSession?.UserId ?? CurrentUserId;

        lock (_ownGhostLock)
        {
            foreach (var msgs in _messagesByRoom.Values)
            {
                foreach (var msg in msgs)
                {
                    if (BridgeNetworkDetector.IsOwnCustomBridgeGhost(msg.SenderId, msg.SenderName, domain))
                    {
                        _confirmedOwnCustomGhosts.Add(msg.SenderId);
                    }
                }
            }

            var dmGhostsByNetwork = new Dictionary<BridgeNetwork, List<HashSet<string>>>();
            foreach (var (roomId, room) in _roomsById)
            {
                var maxJoined = room.IsDirect ? 5 : 4;
                var maxNonBot = room.IsDirect ? 3 : 2;
                if (room.JoinedMembersCount < 2 || room.JoinedMembersCount > maxJoined)
                {
                    continue;
                }

                var candidates = new HashSet<string>(room.MemberUserIds, StringComparer.Ordinal);
                if (_messagesByRoom.TryGetValue(roomId, out var roomMsgs))
                {
                    foreach (var msg in roomMsgs)
                    {
                        candidates.Add(msg.SenderId);
                    }
                }

                var nonBot = new List<string>();
                foreach (var uid in candidates)
                {
                    var withoutAt = uid.StartsWith('@') ? uid[1..] : uid;
                    var colonIdx = withoutAt.IndexOf(':');
                    var localpart = (colonIdx >= 0 ? withoutAt[..colonIdx] : withoutAt).ToLowerInvariant();
                    if (!string.Equals(uid, selfUserId, StringComparison.Ordinal) &&
                        !BridgeNetworkDetector.IsBridgeBotUserId(uid, domain) &&
                        localpart != "subito_subito")
                    {
                        nonBot.Add(uid);
                    }
                }

                if (nonBot.Count < 1 || nonBot.Count > maxNonBot)
                {
                    continue;
                }

                var ghostsByNet = new Dictionary<BridgeNetwork, HashSet<string>>();
                foreach (var uid in nonBot)
                {
                    var net = BridgeNetworkDetector.DetectBridgeGhostNetwork(uid, domain);
                    if (net is null)
                    {
                        continue;
                    }

                    if (!ghostsByNet.TryGetValue(net.Value, out var set))
                    {
                        set = new HashSet<string>(StringComparer.Ordinal);
                        ghostsByNet[net.Value] = set;
                    }

                    set.Add(uid);
                }

                foreach (var (net, ghosts) in ghostsByNet)
                {
                    if (!dmGhostsByNetwork.TryGetValue(net, out var list))
                    {
                        list = new List<HashSet<string>>();
                        dmGhostsByNetwork[net] = list;
                    }

                    list.Add(ghosts);
                }
            }

            var detected = BridgeNetworkDetector.FindOwnBridgeGhostIds(dmGhostsByNetwork);
            detected.UnionWith(_confirmedOwnCustomGhosts);
            _ownBridgeGhostIds = detected;

            foreach (var msgs in _messagesByRoom.Values)
            {
                for (var i = 0; i < msgs.Count; i++)
                {
                    var msg = msgs[i];
                    if (!msg.IsOwn && (
                            detected.Contains(msg.SenderId) ||
                            BridgeNetworkDetector.IsOwnCustomBridgeGhost(msg.SenderId, msg.SenderName, domain)))
                    {
                        msgs[i] = msg with { IsOwn = true };
                    }
                }
            }
        }
    }

    public async Task SelectRoomAsync(ChatRoomSummary? room, CancellationToken cancellationToken = default)
    {
        RunOnUi(() =>
        {
            ActiveRoom = room;
            ReplyToMessage = null;
            EditingMessage = null;
            ActiveMessages.Clear();
            TypingUsersText = string.Empty;
        });

        if (room is null)
        {
            return;
        }

        var isIncognito = IsRoomIncognito(room.Id);
        if (!isIncognito)
        {
            _localMarkedUnread.Remove(room.Id);
            if (_roomsById.TryGetValue(room.Id, out var current))
            {
                _optimisticReadTracker.MarkRead(room.Id, current.LastTimestampMs, current.UnreadCount);
                _roomsById[room.Id] = current with { UnreadCount = 0, IsMarkedUnread = false };
                RunOnUi(() =>
                {
                    ActiveRoom = _roomsById[room.Id];
                    RebuildFilteredRooms();
                    OnPropertyChanged(nameof(TotalUnreadCount));
                });
            }
            else
            {
                _optimisticReadTracker.MarkRead(room.Id, room.LastTimestampMs, room.UnreadCount);
            }

            RoomRead?.Invoke(room.Id);
        }

        RunOnUi(() =>
        {
            OnPropertyChanged(nameof(IsActiveRoomIncognito));
            SyncActiveMessagesCollection(room.Id);
            UpdateTypingText(room.Id);
        });

        if (!_messagesByRoom.TryGetValue(room.Id, out var cached) || cached.Count < 15)
        {
            await LoadOlderMessagesAsync(cancellationToken);
        }

        if (!isIncognito)
        {
            var latestEventId = _messagesByRoom.TryGetValue(room.Id, out var msgs)
                ? msgs.LastOrDefault(m => !string.IsNullOrEmpty(m.EventId))?.EventId
                : null;
            if (!string.IsNullOrEmpty(latestEventId))
            {
                try
                {
                    await _matrixClient.MarkRoomReadAsync(room.Id, latestEventId, cancellationToken);
                }
                catch
                {
                    // Ignore read-receipt transient errors.
                }
            }
        }
    }

    public async Task LoadOlderMessagesAsync(CancellationToken cancellationToken = default)
    {
        var room = ActiveRoom;
        if (room is null || IsLoadingOlderMessages)
        {
            return;
        }

        RunOnUi(() => IsLoadingOlderMessages = true);
        try
        {
            _prevBatchByRoom.TryGetValue(room.Id, out var fromToken);
            var page = await _matrixClient.GetRoomMessagesAsync(room.Id, fromToken, 40, cancellationToken);
            _prevBatchByRoom[room.Id] = page.EndToken;

            if (!_messagesByRoom.TryGetValue(room.Id, out var list))
            {
                list = new List<ChatMessage>();
                _messagesByRoom[room.Id] = list;
            }

            var existingIds = list
                .Where(m => !string.IsNullOrEmpty(m.EventId))
                .Select(m => m.EventId!)
                .ToHashSet(StringComparer.Ordinal);

            foreach (var msg in page.Messages)
            {
                if (string.IsNullOrEmpty(msg.EventId) || existingIds.Add(msg.EventId))
                {
                    list.Add(msg with { Network = room.Network });
                }
            }

            list.Sort((a, b) => a.TimestampMs.CompareTo(b.TimestampMs));
            RefreshOwnBridgeGhosts();

            RunOnUi(() =>
            {
                if (ActiveRoom?.Id == room.Id)
                {
                    SyncActiveMessagesCollection(room.Id);
                }
            });
        }
        catch (Exception ex)
        {
            RunOnUi(() => ErrorMessage = $"Impossibile caricare la cronologia: {ex.Message}");
        }
        finally
        {
            RunOnUi(() => IsLoadingOlderMessages = false);
        }
    }

    public async Task SendCurrentMessageAsync(CancellationToken cancellationToken = default)
    {
        var room = ActiveRoom;
        var text = ComposerText.Trim();
        if (room is null || string.IsNullOrEmpty(text))
        {
            return;
        }

        var editTarget = EditingMessage;
        var replyTarget = ReplyToMessage;

        RunOnUi(() =>
        {
            ComposerText = string.Empty;
            EditingMessage = null;
            ReplyToMessage = null;
        });

        try
        {
            if (editTarget is not null && !string.IsNullOrEmpty(editTarget.EventId))
            {
                await _matrixClient.EditMessageAsync(room.Id, editTarget.EventId, text, cancellationToken);
                if (_messagesByRoom.TryGetValue(room.Id, out var list))
                {
                    var idx = list.FindIndex(m => m.EventId == editTarget.EventId);
                    if (idx >= 0)
                    {
                        list[idx] = list[idx] with { Body = text, IsEdited = true };
                        RunOnUi(() => SyncActiveMessagesCollection(room.Id));
                    }
                }
                return;
            }

            var optimisticId = $"local_{Guid.NewGuid():N}";
            var optimistic = new ChatMessage(
                Id: optimisticId,
                EventId: null,
                SenderId: CurrentUserId,
                SenderName: "Tu",
                SenderAvatarUrl: null,
                IsOwn: true,
                TimestampMs: DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(),
                Body: text,
                Kind: MessageKind.Text,
                ReplyToEventId: replyTarget?.EventId,
                ReplyToBody: replyTarget?.Body,
                ReplyToSender: replyTarget?.SenderName,
                SendStatus: SendStatus.Sending,
                RoomId: room.Id,
                Network: room.Network);

            if (!_messagesByRoom.TryGetValue(room.Id, out var roomMsgs))
            {
                roomMsgs = new List<ChatMessage>();
                _messagesByRoom[room.Id] = roomMsgs;
            }

            roomMsgs.Add(optimistic);
            RunOnUi(() => SyncActiveMessagesCollection(room.Id));

            var eventId = await _matrixClient.SendTextMessageAsync(
                room.Id,
                text,
                replyTarget?.EventId,
                replyTarget?.SenderName,
                replyTarget?.Body,
                cancellationToken);

            var sentIdx = roomMsgs.FindIndex(m => m.Id == optimisticId);
            if (sentIdx >= 0)
            {
                roomMsgs[sentIdx] = roomMsgs[sentIdx] with
                {
                    Id = eventId,
                    EventId = eventId,
                    SendStatus = SendStatus.Sent,
                };
            }

            if (_roomsById.TryGetValue(room.Id, out var summary))
            {
                _roomsById[room.Id] = summary with
                {
                    LastMessage = text,
                    LastTimestampMs = optimistic.TimestampMs,
                };
            }

            RunOnUi(() =>
            {
                SyncActiveMessagesCollection(room.Id);
                RebuildFilteredRooms();
            });
        }
        catch (Exception ex)
        {
            RunOnUi(() => ErrorMessage = $"Invio non riuscito: {ex.Message}");
        }
    }

    public async Task SendAttachmentAsync(
        Stream fileStream,
        string fileName,
        string contentType,
        long sizeBytes,
        CancellationToken cancellationToken = default)
    {
        var room = ActiveRoom;
        if (room is null)
        {
            return;
        }

        try
        {
            var upload = await _matrixClient.UploadMediaAsync(fileStream, contentType, fileName, cancellationToken);
            var kind = contentType.StartsWith("image/", StringComparison.OrdinalIgnoreCase)
                ? MessageKind.Image
                : contentType.StartsWith("video/", StringComparison.OrdinalIgnoreCase)
                    ? MessageKind.Video
                    : contentType.StartsWith("audio/", StringComparison.OrdinalIgnoreCase)
                        ? MessageKind.Audio
                        : MessageKind.File;

            await _matrixClient.SendMediaMessageAsync(
                room.Id,
                upload.ContentUri,
                fileName,
                contentType,
                sizeBytes,
                kind,
                cancellationToken);
        }
        catch (Exception ex)
        {
            RunOnUi(() => ErrorMessage = $"Caricamento allegato fallito: {ex.Message}");
        }
    }

    public async Task<string> DownloadMediaToCacheAsync(
        ChatMessage message,
        CancellationToken cancellationToken = default)
    {
        if (string.IsNullOrWhiteSpace(message.MediaMxcUri))
        {
            throw new InvalidOperationException("Allegato senza URI mxc://.");
        }

        var cacheDir = Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
            "Confluo",
            "MediaCache");
        Directory.CreateDirectory(cacheDir);

        var safeKey = new string(message.MediaMxcUri
            .TrimStart('m', 'x', 'c', ':', '/')
            .Select(ch => char.IsLetterOrDigit(ch) || ch is '-' or '_' ? ch : '_')
            .ToArray());
        var ext = ResolveMediaExtension(message.FileName, message.MimeType, message.Kind);
        var targetPath = Path.Combine(cacheDir, $"{safeKey}.{ext}");

        if (File.Exists(targetPath) && new FileInfo(targetPath).Length > 0)
        {
            return targetPath;
        }

        var bytes = await _matrixClient.DownloadMediaAsync(message.MediaMxcUri, cancellationToken);
        if (bytes is null || bytes.Length == 0)
        {
            throw new InvalidOperationException("Download media vuoto o non autorizzato.");
        }

        var tempPath = $"{targetPath}.{Guid.NewGuid():N}.tmp";
        await File.WriteAllBytesAsync(tempPath, bytes, cancellationToken);
        File.Move(tempPath, targetPath, overwrite: true);
        return targetPath;
    }

    private static string ResolveMediaExtension(string? fileName, string? mimeType, MessageKind kind)
    {
        if (!string.IsNullOrWhiteSpace(fileName))
        {
            var ext = Path.GetExtension(fileName).TrimStart('.');
            if (ext.Length is > 0 and <= 10 && ext.All(char.IsLetterOrDigit))
            {
                return ext.ToLowerInvariant();
            }
        }

        return mimeType?.ToLowerInvariant() switch
        {
            "image/jpeg" or "image/jpg" => "jpg",
            "image/png" => "png",
            "image/gif" => "gif",
            "image/webp" => "webp",
            "video/mp4" => "mp4",
            "video/webm" => "webm",
            "video/quicktime" => "mov",
            "video/x-matroska" => "mkv",
            "audio/ogg" or "audio/opus" => "ogg",
            "audio/mpeg" => "mp3",
            "audio/mp4" or "audio/aac" or "audio/m4a" => "m4a",
            "audio/wav" or "audio/x-wav" => "wav",
            "application/pdf" => "pdf",
            _ => kind switch
            {
                MessageKind.Image => "png",
                MessageKind.Video => "mp4",
                MessageKind.Audio => "ogg",
                _ => "bin",
            },
        };
    }

    public async Task SendReactionAsync(ChatMessage target, string emoji, CancellationToken cancellationToken = default)
    {
        if (ActiveRoom is null || string.IsNullOrEmpty(target.EventId))
        {
            return;
        }

        try
        {
            await _matrixClient.SendReactionAsync(ActiveRoom.Id, target.EventId, emoji, cancellationToken);
        }
        catch (Exception ex)
        {
            RunOnUi(() => ErrorMessage = $"Impossibile inviare reazione: {ex.Message}");
        }
    }

    public async Task DeleteMessageAsync(ChatMessage target, CancellationToken cancellationToken = default)
    {
        if (ActiveRoom is null || string.IsNullOrEmpty(target.EventId))
        {
            return;
        }

        try
        {
            await _matrixClient.RedactMessageAsync(ActiveRoom.Id, target.EventId, null, cancellationToken);
            if (_messagesByRoom.TryGetValue(ActiveRoom.Id, out var list))
            {
                var idx = list.FindIndex(m => m.EventId == target.EventId);
                if (idx >= 0)
                {
                    list[idx] = list[idx] with { Body = "Messaggio eliminato", Kind = MessageKind.Redacted };
                    RunOnUi(() => SyncActiveMessagesCollection(ActiveRoom.Id));
                }
            }
        }
        catch (Exception ex)
        {
            RunOnUi(() => ErrorMessage = $"Eliminazione non riuscita: {ex.Message}");
        }
    }

    public async Task TogglePinRoomAsync(ChatRoomSummary room, CancellationToken cancellationToken = default)
    {
        var newState = !room.IsPinned;
        try
        {
            if (newState)
            {
                await _matrixClient.SetRoomTagAsync(room.Id, "m.favourite", 0.5, cancellationToken);
            }
            else
            {
                await _matrixClient.RemoveRoomTagAsync(room.Id, "m.favourite", cancellationToken);
            }

            _roomsById[room.Id] = room with { IsPinned = newState };
            RunOnUi(RebuildFilteredRooms);
        }
        catch (Exception ex)
        {
            RunOnUi(() => ErrorMessage = $"Impossibile aggiornare stato fissato: {ex.Message}");
        }
    }

    public async Task ToggleArchiveRoomAsync(ChatRoomSummary room, CancellationToken cancellationToken = default)
    {
        var newState = !room.IsLowPriority;
        try
        {
            if (newState)
            {
                await _matrixClient.SetRoomTagAsync(room.Id, "m.lowpriority", 0.5, cancellationToken);
            }
            else
            {
                await _matrixClient.RemoveRoomTagAsync(room.Id, "m.lowpriority", cancellationToken);
            }

            _roomsById[room.Id] = room with { IsLowPriority = newState };
            RunOnUi(RebuildFilteredRooms);
        }
        catch (Exception ex)
        {
            RunOnUi(() => ErrorMessage = $"Impossibile archiviare la chat: {ex.Message}");
        }
    }

    public void ToggleMarkUnread(ChatRoomSummary room)
    {
        var currentlyUnread = room.UnreadCount > 0 || room.IsMarkedUnread;
        var next = !currentlyUnread;
        if (next)
        {
            _optimisticReadTracker.Clear(room.Id);
            _localMarkedUnread.Add(room.Id);
            _roomsById[room.Id] = room with { IsMarkedUnread = true };
        }
        else
        {
            _localMarkedUnread.Remove(room.Id);
            _optimisticReadTracker.MarkRead(room.Id, room.LastTimestampMs, room.UnreadCount);
            _roomsById[room.Id] = room with { UnreadCount = 0, IsMarkedUnread = false };
            RoomRead?.Invoke(room.Id);

            var latestEventId = _messagesByRoom.TryGetValue(room.Id, out var msgs)
                ? msgs.LastOrDefault(m => !string.IsNullOrEmpty(m.EventId))?.EventId
                : null;
            if (!string.IsNullOrEmpty(latestEventId))
            {
                _ = MarkRoomReadSilentlyAsync(room.Id, latestEventId);
            }
        }

        RunOnUi(() =>
        {
            RebuildFilteredRooms();
            OnPropertyChanged(nameof(TotalUnreadCount));
        });
    }

    private async Task MarkRoomReadSilentlyAsync(string roomId, string eventId)
    {
        try
        {
            await _matrixClient.MarkRoomReadAsync(roomId, eventId);
        }
        catch
        {
            // Ignore read-receipt transient errors.
        }
    }

    public Task<IReadOnlyList<UserSearchHit>> SearchUsersAsync(string query, CancellationToken cancellationToken = default) =>
        _matrixClient.SearchUsersAsync(query, 20, cancellationToken);

    public async Task<bool?> IsBridgeProvisionedAsync(BridgeNetwork network, CancellationToken cancellationToken = default)
    {
        var domain = _matrixClient.CurrentSession?.HomeserverDomain ?? string.Empty;
        if (string.IsNullOrWhiteSpace(domain))
        {
            return null;
        }

        var info = network.GetInfo();
        var prefixes = info.BotLocalpartPrefixes.Count > 0
            ? info.BotLocalpartPrefixes
            : new[] { $"{network.ToString().ToLowerInvariant()}bot" };

        var sawUnknown = false;
        foreach (var prefix in prefixes)
        {
            var exists = await _matrixClient.UserExistsAsync($"@{prefix}:{domain}", cancellationToken);
            if (exists == true)
            {
                return true;
            }
            if (exists is null)
            {
                sawUnknown = true;
            }
        }

        return sawUnknown ? null : false;
    }

    public async Task<ChatRoomSummary?> OpenOrCreateDirectRoomAsync(
        string targetUserId,
        CancellationToken cancellationToken = default)
    {
        var existing = _roomsById.Values.FirstOrDefault(r =>
            r.IsDirect && r.MemberUserIds.Any(m => string.Equals(m, targetUserId, StringComparison.OrdinalIgnoreCase)));
        if (existing is not null)
        {
            await SelectRoomAsync(existing, cancellationToken);
            return existing;
        }

        try
        {
            var roomId = await _matrixClient.CreateDirectRoomAsync(targetUserId, cancellationToken);
            var network = BridgeNetworkDetector.DetectBridgeNetworkFromUserId(
                targetUserId,
                _matrixClient.CurrentSession?.HomeserverDomain ?? string.Empty) ?? BridgeNetwork.Matrix;

            var summary = new ChatRoomSummary(
                Id: roomId,
                DisplayName: targetUserId,
                LastMessage: string.Empty,
                LastTimestampMs: DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(),
                UnreadCount: 0,
                IsMarkedUnread: false,
                IsEncrypted: false,
                IsDirect: true,
                IsPinned: false,
                IsLowPriority: false,
                Network: network,
                AvatarUrl: null,
                IsBridgeBotRoom: BridgeNetworkDetector.IsBridgeBotUserId(
                    targetUserId,
                    _matrixClient.CurrentSession?.HomeserverDomain ?? string.Empty),
                MemberUserIds: new[] { CurrentUserId, targetUserId });

            _roomsById[roomId] = summary;
            RunOnUi(() =>
            {
                RebuildFilteredRooms();
                RebuildBridges();
            });
            await SelectRoomAsync(summary, cancellationToken);
            return summary;
        }
        catch (Exception ex)
        {
            RunOnUi(() => ErrorMessage = $"Impossibile creare la chat: {ex.Message}");
            return null;
        }
    }

    private void SetActiveSourceWizard(SourceWizardState? value)
    {
        _activeSourceWizard = value;
        RunOnUi(() =>
        {
            OnPropertyChanged(nameof(ActiveSourceWizard));
            SourceWizardChanged?.Invoke(value);
        });
    }

    public async Task StartSourceWizardAsync(BridgeStatus bridge, CancellationToken cancellationToken = default)
    {
        _wizardPendingAfterMgmt = null;
        _wizardPendingAfterCancel = null;
        _wizardRetriedMgmt = false;
        _wizardRetriedCancel = false;
        _wizardIgnoredMsgIds.Clear();

        var nowMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        if (bridge.IsConnected)
        {
            SetActiveSourceWizard(new SourceWizardState(
                Network: bridge.Network,
                RoomId: bridge.RoomId,
                Step: SourceWizardStepKind.ManageConnected,
                StartedMs: nowMs));
            return;
        }

        var immediateCmd = SourceWizardParser.GetDesktopImmediateStartCommand(bridge.Network);
        SetActiveSourceWizard(new SourceWizardState(
            Network: bridge.Network,
            RoomId: bridge.RoomId,
            Step: immediateCmd is not null ? SourceWizardStepKind.Connecting : SourceWizardStepKind.ChoosingMethod,
            StartedMs: nowMs));

        if (immediateCmd is not null)
        {
            await SendSourceWizardCommandAsync(immediateCmd, cancellationToken);
        }
    }

    public async Task SendSourceBackgroundSyncAsync(CancellationToken cancellationToken = default)
    {
        var roomId = _activeSourceWizard?.RoomId;
        if (string.IsNullOrEmpty(roomId))
        {
            return;
        }

        try
        {
            await _matrixClient.SendTextMessageAsync(roomId, "sync", cancellationToken: cancellationToken);
        }
        catch
        {
            // Background sync errors should not disrupt the management modal.
        }
    }

    public async Task SwitchSourceWizardToLinkAsync(CancellationToken cancellationToken = default)
    {
        var current = ActiveSourceWizard;
        if (current is null)
        {
            return;
        }

        var immediateCmd = SourceWizardParser.GetDesktopImmediateStartCommand(current.Network);
        if (immediateCmd is not null)
        {
            await SendSourceWizardCommandAsync(immediateCmd, cancellationToken);
        }
        else
        {
            RunOnUi(() => ActiveSourceWizard = current with
            {
                Step = SourceWizardStepKind.ChoosingMethod,
                ErrorMessage = null,
            });
        }
    }

    public async Task RetrySourceWizardAsync(CancellationToken cancellationToken = default)
    {
        var current = ActiveSourceWizard;
        if (current is null)
        {
            return;
        }

        var cmd = current.LastCommand ?? SourceWizardParser.GetDesktopImmediateStartCommand(current.Network);
        if (cmd is not null)
        {
            await SendSourceWizardCommandAsync(cmd, cancellationToken);
        }
        else
        {
            RunOnUi(() => ActiveSourceWizard = current with
            {
                Step = SourceWizardStepKind.ChoosingMethod,
                ErrorMessage = null,
            });
        }
    }

    public void CloseSourceWizard()
    {
        _wizardPendingAfterMgmt = null;
        _wizardPendingAfterCancel = null;
        _wizardRetriedMgmt = false;
        _wizardRetriedCancel = false;
        _wizardIgnoredMsgIds.Clear();
        RunOnUi(() => ActiveSourceWizard = null);
    }

    public async Task SendSourceWizardCommandAsync(string rawCommand, CancellationToken cancellationToken = default)
    {
        var trimmed = rawCommand.Trim();
        var current = ActiveSourceWizard;
        if (string.IsNullOrEmpty(trimmed) || current is null)
        {
            return;
        }

        var nowMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        if (trimmed.StartsWith("login", StringComparison.OrdinalIgnoreCase))
        {
            _wizardRetriedCancel = false;
            _wizardRetriedMgmt = false;
        }

        var updated = current with
        {
            StartedMs = nowMs,
            LastCommand = trimmed,
            Step = string.IsNullOrEmpty(current.RoomId) ? SourceWizardStepKind.Connecting : SourceWizardStepKind.WaitingReply,
            QrImageBytes = null,
            ErrorMessage = null,
        };
        RunOnUi(() => ActiveSourceWizard = updated);

        var roomId = updated.RoomId;
        if (string.IsNullOrEmpty(roomId))
        {
            var domain = _matrixClient.CurrentSession?.HomeserverDomain ?? string.Empty;
            var info = updated.Network.GetInfo();
            var botPrefix = info.BotLocalpartPrefixes.FirstOrDefault() ?? $"{updated.Network.ToString().ToLowerInvariant()}bot";
            var botUserId = string.IsNullOrEmpty(domain) ? null : $"@{botPrefix}:{domain}";
            if (string.IsNullOrEmpty(botUserId))
            {
                RunOnUi(() => ActiveSourceWizard = updated with
                {
                    Step = SourceWizardStepKind.Error,
                    ErrorMessage = $"Impossibile avviare il collegamento con {info.DisplayName}.",
                });
                return;
            }

            try
            {
                var createdId = await _matrixClient.CreateDirectRoomAsync(botUserId, cancellationToken);
                roomId = createdId;
                updated = updated with { RoomId = createdId, Step = SourceWizardStepKind.WaitingReply };
                RunOnUi(() => ActiveSourceWizard = updated);
                await Task.Delay(1200, cancellationToken);
            }
            catch
            {
                RunOnUi(() => ActiveSourceWizard = updated with
                {
                    Step = SourceWizardStepKind.Error,
                    ErrorMessage = $"Impossibile avviare il collegamento con {info.DisplayName}. Controlla la connessione e riprova.",
                });
                return;
            }
        }

        try
        {
            await _matrixClient.SendTextMessageAsync(roomId, trimmed, cancellationToken: cancellationToken);
        }
        catch
        {
            var displayName = updated.Network.GetInfo().DisplayName;
            RunOnUi(() => ActiveSourceWizard = updated with
            {
                Step = SourceWizardStepKind.Error,
                ErrorMessage = $"Errore durante il collegamento con {displayName}. Riprova.",
            });
        }
    }

    private void ProcessSourceWizardSync()
    {
        var current = ActiveSourceWizard;
        if (current is null || string.IsNullOrEmpty(current.RoomId))
        {
            return;
        }

        if (!_messagesByRoom.TryGetValue(current.RoomId, out var msgs) || msgs.Count == 0)
        {
            return;
        }

        ChatMessage? latest = null;
        for (var i = msgs.Count - 1; i >= 0; i--)
        {
            var m = msgs[i];
            if (!m.IsOwn && !_wizardIgnoredMsgIds.Contains(m.Id) && m.TimestampMs >= current.StartedMs - 10_000)
            {
                latest = m;
                break;
            }
        }

        if (latest is null)
        {
            return;
        }

        var action = SourceWizardParser.ClassifyBotMessage(
            current.Network,
            latest,
            current.LastCommand,
            awaitingManagementRoom: _wizardPendingAfterMgmt is not null,
            awaitingCancel: _wizardPendingAfterCancel is not null);

        switch (action.Kind)
        {
            case SourceWizardReplyKind.Ignore:
                break;

            case SourceWizardReplyKind.ManagementRoomReady:
                _wizardIgnoredMsgIds.Add(latest.Id);
                if (_wizardPendingAfterMgmt is { } retryMgmt)
                {
                    _wizardPendingAfterMgmt = null;
                    _ = SendSourceWizardCommandAsync(retryMgmt);
                }
                break;

            case SourceWizardReplyKind.NeedsManagementRoom:
                _wizardIgnoredMsgIds.Add(latest.Id);
                if (!_wizardRetriedMgmt &&
                    SourceWizardParser.GetBridgeCommandPrefix(current.Network) is { } prefix &&
                    current.LastCommand is { } pendingMgmt)
                {
                    _wizardRetriedMgmt = true;
                    _wizardPendingAfterMgmt = pendingMgmt;
                    _ = _matrixClient.SendTextMessageAsync(current.RoomId, $"{prefix} set-management-room");
                }
                break;

            case SourceWizardReplyKind.CancelConfirmed:
                _wizardIgnoredMsgIds.Add(latest.Id);
                if (_wizardPendingAfterCancel is { } retryCancel)
                {
                    _wizardPendingAfterCancel = null;
                    _ = SendSourceWizardCommandAsync(retryCancel);
                }
                break;

            case SourceWizardReplyKind.OngoingLogin:
                _wizardIgnoredMsgIds.Add(latest.Id);
                if (!_wizardRetriedCancel && current.LastCommand is { } pendingCancel)
                {
                    _wizardRetriedCancel = true;
                    _wizardPendingAfterCancel = pendingCancel;
                    ActiveSourceWizard = current with { Step = SourceWizardStepKind.WaitingReply };
                    _ = _matrixClient.SendTextMessageAsync(current.RoomId, action.CancelCommand ?? "cancel");
                }
                break;

            case SourceWizardReplyKind.LoginSuccess:
                _wizardIgnoredMsgIds.Add(latest.Id);
                MarkNetworkReconnected(current.Network);
                ActiveSourceWizard = current with
                {
                    Step = SourceWizardStepKind.Success,
                    AccountLabel = action.AccountLabel,
                };
                RebuildBridges();
                break;

            case SourceWizardReplyKind.LogoutSuccess:
                _wizardIgnoredMsgIds.Add(latest.Id);
                _disconnectedNetworks.Add(current.Network);
                ClearNetworkChats(current.Network);
                ActiveSourceWizard = current with { Step = SourceWizardStepKind.DisconnectSuccess };
                RebuildBridges();
                break;

            case SourceWizardReplyKind.SelectLogoutLogin:
                _wizardIgnoredMsgIds.Add(latest.Id);
                if (action.LogoutLogins is { Count: 1 } single)
                {
                    _ = SendSourceWizardCommandAsync($"logout {single[0].Id}");
                }
                else
                {
                    ActiveSourceWizard = current with
                    {
                        Step = SourceWizardStepKind.SelectLogoutLogin,
                        LogoutLogins = action.LogoutLogins,
                    };
                }
                break;

            case SourceWizardReplyKind.ShowQr when !string.IsNullOrEmpty(action.MxcUrl):
                _wizardIgnoredMsgIds.Add(latest.Id);
                var expectedNet = current.Network;
                var mxcUrl = action.MxcUrl;
                _ = Task.Run(async () =>
                {
                    try
                    {
                        var bytes = await _matrixClient.DownloadMediaAsync(mxcUrl);
                        if (bytes is null || bytes.Length == 0)
                        {
                            throw new InvalidOperationException("Empty QR image payload");
                        }

                        RunOnUi(() =>
                        {
                            if (ActiveSourceWizard is { } cur && cur.Network == expectedNet)
                            {
                                ActiveSourceWizard = cur with
                                {
                                    Step = SourceWizardStepKind.ShowingQr,
                                    QrImageBytes = bytes,
                                };
                            }
                        });
                    }
                    catch
                    {
                        RunOnUi(() =>
                        {
                            if (ActiveSourceWizard is { } cur && cur.Network == expectedNet)
                            {
                                ActiveSourceWizard = cur with
                                {
                                    Step = SourceWizardStepKind.Error,
                                    ErrorMessage = "Impossibile caricare il codice QR. Riprova.",
                                };
                            }
                        });
                    }
                });
                break;

            case SourceWizardReplyKind.Prompt when action.Prompt is not null:
                _wizardIgnoredMsgIds.Add(latest.Id);
                ActiveSourceWizard = current with
                {
                    Step = SourceWizardStepKind.Prompt,
                    Prompt = action.Prompt,
                };
                break;
        }
    }

    public async Task SendBridgeCommandAsync(
        BridgeStatus bridge,
        string command,
        CancellationToken cancellationToken = default)
    {
        var roomId = bridge.RoomId;
        if (string.IsNullOrEmpty(roomId))
        {
            var created = await OpenOrCreateDirectRoomAsync(bridge.BotUserId, cancellationToken);
            roomId = created?.Id;
        }
        else if (_roomsById.TryGetValue(roomId, out var botRoom))
        {
            await SelectRoomAsync(botRoom, cancellationToken);
        }

        if (string.IsNullOrEmpty(roomId))
        {
            return;
        }

        try
        {
            await _matrixClient.SendTextMessageAsync(roomId, command, cancellationToken: cancellationToken);
            RunOnUi(() => SelectedSection = AppSection.Inbox);
        }
        catch (Exception ex)
        {
            RunOnUi(() => ErrorMessage = $"Comando bridge fallito: {ex.Message}");
        }
    }

    public void BeginReply(ChatMessage message)
    {
        EditingMessage = null;
        ReplyToMessage = message;
    }

    public void BeginEdit(ChatMessage message)
    {
        ReplyToMessage = null;
        EditingMessage = message;
        ComposerText = message.Body;
    }

    public void CancelDraftContext()
    {
        ReplyToMessage = null;
        EditingMessage = null;
    }

    public void NotifyTyping(bool isTyping)
    {
        if (ActiveRoom is null || IsRoomIncognito(ActiveRoom.Id))
        {
            return;
        }

        _ = _matrixClient.SendTypingAsync(ActiveRoom.Id, isTyping);
    }

    public void RebuildFilteredRooms()
    {
        var query = SearchQuery.Trim();
        IEnumerable<ChatRoomSummary> items = _roomsById.Values.Where(r => r.IsConversation);

        items = SelectedTab switch
        {
            InboxTab.Unread => items.Where(r => !r.IsLowPriority && r.HasUnread),
            InboxTab.Archive => items.Where(r => r.IsLowPriority),
            _ => items.Where(r => !r.IsLowPriority),
        };

        if (SelectedNetworkFilter is { } filter)
        {
            items = items.Where(r => r.Network == filter);
        }

        if (query.Length > 0)
        {
            items = items.Where(r =>
                r.DisplayName.Contains(query, StringComparison.OrdinalIgnoreCase) ||
                r.LastMessage.Contains(query, StringComparison.OrdinalIgnoreCase) ||
                r.NetworkDisplayName.Contains(query, StringComparison.OrdinalIgnoreCase));
        }

        var ordered = items
            .OrderByDescending(r => r.IsPinned)
            .ThenByDescending(r => r.LastTimestampMs)
            .ThenBy(r => r.DisplayName, StringComparer.OrdinalIgnoreCase)
            .ToList();

        FilteredRooms.Clear();
        foreach (var room in ordered)
        {
            FilteredRooms.Add(room);
        }
    }

    private static bool IsBotLogoutMessage(string? message)
    {
        var raw = message ?? string.Empty;
        var lower = raw.Trim().ToLowerInvariant();
        return lower.Contains("successfully logged out", StringComparison.Ordinal) ||
            lower.Contains("you have been logged out", StringComparison.Ordinal) ||
            lower.Contains("logout successful", StringComparison.Ordinal) ||
            lower == "logged out" ||
            lower.StartsWith("logged out ", StringComparison.Ordinal) ||
            lower.Contains("deleted login", StringComparison.Ordinal) ||
            lower.Contains("removed login", StringComparison.Ordinal) ||
            lower.Contains("not logged in", StringComparison.Ordinal) ||
            lower.Contains("no logins", StringComparison.Ordinal) ||
            lower.Contains("no usable logins", StringComparison.Ordinal) ||
            lower.Contains("no active logins", StringComparison.Ordinal) ||
            lower.Contains("don't have any logins", StringComparison.Ordinal) ||
            lower.Contains("have no logins", StringComparison.Ordinal) ||
            ((lower.Contains("your logins:", StringComparison.Ordinal) ||
              lower.Contains("logout <login id>", StringComparison.Ordinal)) &&
             SourceWizardParser.ParseBridgeLogins(raw).Count == 0);
    }

    private List<BridgeNetwork> GetNetworksWithOrphanedLogoutChats()
    {
        var loggedOutNets = new HashSet<BridgeNetwork>();
        foreach (var room in _roomsById.Values)
        {
            if (room.IsBridgeBotRoom &&
                room.Network != BridgeNetwork.Matrix &&
                room.Network.GetInfo().Category != BridgeCategory.Ai &&
                IsBotLogoutMessage(room.LastMessage))
            {
                loggedOutNets.Add(room.Network);
            }
        }
        if (loggedOutNets.Count == 0)
        {
            return new List<BridgeNetwork>();
        }
        return loggedOutNets
            .Where(net => _roomsById.Values.Any(r => r.Network == net && !r.IsBridgeBotRoom))
            .ToList();
    }

    private bool IsRoomHiddenLeaving(string roomId) =>
        _hiddenLeavingRoomIdsByNetwork.Values.Any(set => set.Contains(roomId));

    private void CancelBridgeCleanup(BridgeNetwork network)
    {
        if (_cleanupCtsByNetwork.Remove(network, out var cts))
        {
            try { cts.Cancel(); } catch { /* ignore */ }
            cts.Dispose();
        }
    }

    private void CancelAllBridgeCleanups()
    {
        foreach (var cts in _cleanupCtsByNetwork.Values)
        {
            try { cts.Cancel(); } catch { /* ignore */ }
            cts.Dispose();
        }
        _cleanupCtsByNetwork.Clear();
    }

    private void MarkNetworkReconnected(BridgeNetwork network)
    {
        _disconnectedNetworks.Remove(network);
        _hiddenLeavingRoomIdsByNetwork.Remove(network);
        CancelBridgeCleanup(network);
    }

    /// <summary>
    /// Immediately hides all chats of a disconnected bridge (keeping the management bot room
    /// for non-AI bridges) and leaves + forgets them on the homeserver in the background.
    /// </summary>
    public void ClearNetworkChats(BridgeNetwork network)
    {
        RunOnUi(() =>
        {
            CancelBridgeCleanup(network);

            var info = network.GetInfo();
            var toRemove = _roomsById.Values
                .Where(r => r.Network == network && (info.Category == BridgeCategory.Ai || !r.IsBridgeBotRoom))
                .Select(r => r.Id)
                .ToList();

            if (!_hiddenLeavingRoomIdsByNetwork.TryGetValue(network, out var hiddenSet))
            {
                hiddenSet = new HashSet<string>(StringComparer.Ordinal);
                _hiddenLeavingRoomIdsByNetwork[network] = hiddenSet;
            }

            foreach (var rid in toRemove)
            {
                _roomsById.Remove(rid);
                _messagesByRoom.Remove(rid);
                _prevBatchByRoom.Remove(rid);
                _typingByRoom.Remove(rid);
                _localMarkedUnread.Remove(rid);
                _optimisticReadTracker.Clear(rid);
                hiddenSet.Add(rid);
            }

            if (ActiveRoom is not null && toRemove.Contains(ActiveRoom.Id))
            {
                ActiveRoom = null;
                ActiveMessages.Clear();
            }

            if (SelectedNetworkFilter == network)
            {
                SelectedNetworkFilter = null;
            }

            RebuildFilteredRooms();
            OnPropertyChanged(nameof(ActiveNetworks));
            OnPropertyChanged(nameof(TotalUnreadCount));

            if (toRemove.Count > 0)
            {
                var cts = new CancellationTokenSource();
                _cleanupCtsByNetwork[network] = cts;
                var ct = cts.Token;
                _ = Task.Run(async () =>
                {
                    foreach (var rid in toRemove)
                    {
                        if (ct.IsCancellationRequested)
                        {
                            break;
                        }

                        var leftOk = false;
                        for (var attempt = 0; attempt < 2 && !ct.IsCancellationRequested; attempt++)
                        {
                            try
                            {
                                await _matrixClient.LeaveRoomAsync(rid, ct);
                                leftOk = true;
                                break;
                            }
                            catch (OperationCanceledException)
                            {
                                return;
                            }
                            catch (Exception ex) when (attempt == 0 && ex.Message.Contains("429", StringComparison.Ordinal))
                            {
                                try { await Task.Delay(2500, ct); } catch (OperationCanceledException) { return; }
                            }
                            catch
                            {
                                break;
                            }
                        }

                        if (ct.IsCancellationRequested)
                        {
                            break;
                        }

                        if (leftOk)
                        {
                            try { await _matrixClient.ForgetRoomAsync(rid, ct); }
                            catch (OperationCanceledException) { return; }
                            catch { /* best effort */ }
                        }

                        try { await Task.Delay(350, ct); } catch (OperationCanceledException) { return; }
                    }
                }, ct);
            }
        });
    }

    private void RebuildBridges()
    {
        var domain = _matrixClient.CurrentSession?.HomeserverDomain ?? string.Empty;
        Bridges.Clear();

        foreach (var info in BridgeNetworkCatalog.All)
        {
            if (info.Network == BridgeNetwork.Matrix)
            {
                continue;
            }

            var primaryPrefix = info.BotLocalpartPrefixes.FirstOrDefault() ?? $"{info.Network.ToString().ToLowerInvariant()}bot";
            var botUserId = string.IsNullOrEmpty(domain) ? $"@{primaryPrefix}" : $"@{primaryPrefix}:{domain}";

            var botRoom = _roomsById.Values
                .Where(r => r.IsBridgeBotRoom && r.Network == info.Network)
                .OrderByDescending(r => !string.IsNullOrWhiteSpace(r.LastMessage))
                .ThenByDescending(r => r.LastTimestampMs)
                .FirstOrDefault();
            var botMsg = botRoom?.LastMessage ?? string.Empty;
            var hasConfirmedLogout = IsBotLogoutMessage(botMsg);
            var isExplicitlyDisconnected = hasConfirmedLogout || _disconnectedNetworks.Contains(info.Network);
            var hasNetworkChats = !isExplicitlyDisconnected &&
                _roomsById.Values.Any(r => r.IsConversation && r.Network == info.Network);
            var hasConfirmedLogin = !isExplicitlyDisconnected &&
                (botMsg.Contains("successfully logged in", StringComparison.OrdinalIgnoreCase) ||
                 botMsg.Contains("logged in as", StringComparison.OrdinalIgnoreCase));
            var isConnected = info.Category == BridgeCategory.Ai
                ? (botRoom is not null || hasNetworkChats)
                : (hasNetworkChats || hasConfirmedLogin);

            var summary = info.Category == BridgeCategory.Ai
                ? (isConnected ? "Assistente attivo e pronto alla chat" : "Attiva l'assistente AI nella tua Inbox")
                : hasNetworkChats
                    ? $"{_roomsById.Values.Count(r => r.IsConversation && r.Network == info.Network)} chat attive"
                    : hasConfirmedLogin
                        ? "Collegato • sincronizzazione chat..."
                        : "Clicca per collegare il tuo account";

            Bridges.Add(new BridgeStatus(
                Network: info.Network,
                BotUserId: botUserId,
                RoomId: botRoom?.Id,
                IsConnected: isConnected,
                IsWorkInProgress: false,
                IsSyncing: false,
                Summary: summary));
        }
    }

    private void SyncActiveMessagesCollection(string roomId)
    {
        ActiveMessages.Clear();
        List<ChatMessage>? autoTargets = null;
        if (_messagesByRoom.TryGetValue(roomId, out var list))
        {
            foreach (var raw in list)
            {
                var msg = ApplyTranscriptionState(raw);
                ActiveMessages.Add(msg);
                if (AutoTranscribeAudio
                    && msg.CanTranscribe
                    && string.IsNullOrWhiteSpace(msg.TranscriptionError))
                {
                    autoTargets ??= new List<ChatMessage>();
                    autoTargets.Add(msg);
                }
            }
        }

        if (autoTargets is not null)
        {
            foreach (var target in autoTargets)
            {
                _ = TranscribeAudioAsync(target);
            }
        }
    }

    private ChatMessage ApplyTranscriptionState(ChatMessage msg)
    {
        if (msg.Kind != MessageKind.Audio || string.IsNullOrWhiteSpace(msg.EventId))
        {
            return msg;
        }

        string? text;
        bool busy;
        string? err;
        lock (_sttLock)
        {
            _transcriptionsByEventId.TryGetValue(msg.EventId, out text);
            busy = _transcribingEventIds.Contains(msg.EventId);
            _transcriptionErrorsByEventId.TryGetValue(msg.EventId, out err);
        }

        if (msg.Transcription == text && msg.IsTranscribing == busy && msg.TranscriptionError == err)
        {
            return msg;
        }

        return msg with
        {
            Transcription = text,
            IsTranscribing = busy,
            TranscriptionError = err,
        };
    }

    private void UpdateActiveMessageInPlace(string eventId)
    {
        for (var i = 0; i < ActiveMessages.Count; i++)
        {
            if (string.Equals(ActiveMessages[i].EventId, eventId, StringComparison.Ordinal))
            {
                ActiveMessages[i] = ApplyTranscriptionState(ActiveMessages[i]);
                break;
            }
        }
    }

    public async Task TranscribeAudioAsync(ChatMessage message, CancellationToken cancellationToken = default)
    {
        if (message.Kind != MessageKind.Audio
            || string.IsNullOrWhiteSpace(message.EventId)
            || string.IsNullOrWhiteSpace(message.MediaMxcUri))
        {
            return;
        }

        var eventId = message.EventId;
        lock (_sttLock)
        {
            if (_transcriptionsByEventId.ContainsKey(eventId) || !_transcribingEventIds.Add(eventId))
            {
                return;
            }

            _transcriptionErrorsByEventId.Remove(eventId);
        }

        RunOnUi(() => UpdateActiveMessageInPlace(eventId));

        var acquired = false;
        try
        {
            await _sttConcurrency.WaitAsync(cancellationToken).ConfigureAwait(false);
            acquired = true;

            var session = _matrixClient.CurrentSession;
            if (session is null || string.IsNullOrWhiteSpace(session.AccessToken))
            {
                lock (_sttLock)
                {
                    _transcriptionErrorsByEventId[eventId] = "Sessione non attiva";
                }
                return;
            }

            var baseUrl = SttClient.ResolveBaseUrl(session.HomeserverUrl, SttBaseUrl);
            var cached = await _sttClient.GetCachedAsync(baseUrl, session.AccessToken, eventId, cancellationToken).ConfigureAwait(false);
            if (!string.IsNullOrEmpty(cached))
            {
                lock (_sttLock)
                {
                    _transcriptionsByEventId[eventId] = cached;
                }
                return;
            }

            var audioBytes = await _matrixClient.DownloadMediaAsync(message.MediaMxcUri, cancellationToken).ConfigureAwait(false);
            if (audioBytes is null || audioBytes.Length == 0)
            {
                lock (_sttLock)
                {
                    _transcriptionErrorsByEventId[eventId] = "Audio non disponibile";
                }
                return;
            }

            var text = await _sttClient.TranscribeAsync(
                baseUrl,
                session.AccessToken,
                audioBytes,
                message.FileName ?? message.Body,
                message.MimeType,
                eventId,
                cancellationToken).ConfigureAwait(false);
            lock (_sttLock)
            {
                _transcriptionsByEventId[eventId] = text;
            }
        }
        catch (Exception ex)
        {
            lock (_sttLock)
            {
                _transcriptionErrorsByEventId[eventId] = ex.Message;
            }
        }
        finally
        {
            if (acquired)
            {
                _sttConcurrency.Release();
            }

            lock (_sttLock)
            {
                _transcribingEventIds.Remove(eventId);
            }

            RunOnUi(() => UpdateActiveMessageInPlace(eventId));
        }
    }

    private void UpdateTypingText(string roomId)
    {
        if (_typingByRoom.TryGetValue(roomId, out var users) && users.Count > 0)
        {
            TypingUsersText = users.Count == 1
                ? $"{users[0]} sta scrivendo..."
                : $"{string.Join(", ", users.Take(2))} stanno scrivendo...";
        }
        else
        {
            TypingUsersText = string.Empty;
        }
    }

    private void RunOnUi(Action action)
    {
        if (UiDispatcher is not null)
        {
            UiDispatcher(action);
        }
        else
        {
            action();
        }
    }

    private async Task RunOnUiAsync(Action action, CancellationToken ct)
    {
        if (UiDispatcher is null)
        {
            action();
            return;
        }

        var tcs = new TaskCompletionSource<object?>(TaskCreationOptions.RunContinuationsAsynchronously);
        using var reg = ct.Register(() => tcs.TrySetCanceled(ct));
        UiDispatcher(() =>
        {
            if (ct.IsCancellationRequested)
            {
                tcs.TrySetCanceled(ct);
                return;
            }

            try
            {
                action();
                tcs.TrySetResult(null);
            }
            catch (Exception ex)
            {
                tcs.TrySetException(ex);
            }
        });
        await tcs.Task.ConfigureAwait(false);
    }

    public void Dispose()
    {
        StopSyncLoop();
        CancelAllBridgeCleanups();
        _sttClient.Dispose();
        _sttConcurrency.Dispose();
        _matrixClient.Dispose();
    }
}
