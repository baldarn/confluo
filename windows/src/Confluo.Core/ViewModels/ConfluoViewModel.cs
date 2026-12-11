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

    private CancellationTokenSource? _syncCts;
    private Task? _syncTask;
    private string? _nextBatchToken;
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

                var result = await _matrixClient.SyncAsync(_nextBatchToken, 25000, ct);
                backoffMs = 1500;
                RunOnUi(() =>
                {
                    ApplySyncResult(result);
                    SyncStatus = SyncStatus.Running;
                });

                if (_matrixClient.CurrentSession is { } session && !string.IsNullOrEmpty(result.NextBatch))
                {
                    await _credentialStore.SaveAsync(session with { SyncToken = result.NextBatch }, ct);
                }
            }
            catch (OperationCanceledException)
            {
                break;
            }
            catch (HttpRequestException ex)
            {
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
        _nextBatchToken = result.NextBatch;
        var notificationsToRaise = new List<(ChatRoomSummary Room, ChatMessage Message)>();

        foreach (var leftId in result.LeftRoomIds)
        {
            _roomsById.Remove(leftId);
            _messagesByRoom.Remove(leftId);
            _prevBatchByRoom.Remove(leftId);
            _typingByRoom.Remove(leftId);
        }

        foreach (var update in result.JoinedRooms)
        {
            var incoming = update.Summary;
            if (_roomsById.TryGetValue(incoming.Id, out var existing))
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

                var mergedNetwork = incoming.Network != BridgeNetwork.Matrix
                    ? incoming.Network
                    : existing.Network;

                incoming = incoming with
                {
                    DisplayName = mergedDisplayName,
                    LastMessage = mergedLastMsg,
                    LastTimestampMs = mergedTs,
                    AvatarUrl = incoming.AvatarUrl ?? existing.AvatarUrl,
                    IsEncrypted = incoming.IsEncrypted || existing.IsEncrypted,
                    Network = mergedNetwork,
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

        RunOnUi(() =>
        {
            RebuildFilteredRooms();
            RebuildBridges();
            OnPropertyChanged(nameof(TotalUnreadCount));
            OnPropertyChanged(nameof(ActiveNetworks));

            if (ActiveRoom is not null && _roomsById.TryGetValue(ActiveRoom.Id, out var updatedActive))
            {
                ActiveRoom = updatedActive;
                SyncActiveMessagesCollection(updatedActive.Id);
                UpdateTypingText(updatedActive.Id);
            }
        });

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
                if (room.JoinedMembersCount is < 2 or > 4)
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

                if (nonBot.Count is < 1 or > 2)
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

        RunOnUi(() =>
        {
            SyncActiveMessagesCollection(room.Id);
            UpdateTypingText(room.Id);
        });

        if (!_messagesByRoom.TryGetValue(room.Id, out var cached) || cached.Count < 15)
        {
            await LoadOlderMessagesAsync(cancellationToken);
        }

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
        if (ActiveRoom is null)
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

            var botRoom = _roomsById.Values.FirstOrDefault(r => r.IsBridgeBotRoom && r.Network == info.Network);
            var hasNetworkChats = _roomsById.Values.Any(r => r.IsConversation && r.Network == info.Network);
            var isConnected = hasNetworkChats ||
                              (botRoom?.LastMessage.Contains("logged in", StringComparison.OrdinalIgnoreCase) ?? false);

            var summary = hasNetworkChats
                ? $"{_roomsById.Values.Count(r => r.IsConversation && r.Network == info.Network)} chat attive"
                : botRoom is not null
                    ? "Stanza bot pronta — invia `login` per collegare"
                    : "Clicca per avviare la configurazione del bridge";

            Bridges.Add(new BridgeStatus(
                Network: info.Network,
                BotUserId: botUserId,
                RoomId: botRoom?.Id,
                IsConnected: isConnected,
                IsWorkInProgress: !isConnected && botRoom is not null,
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

    public void Dispose()
    {
        StopSyncLoop();
        _sttClient.Dispose();
        _sttConcurrency.Dispose();
        _matrixClient.Dispose();
    }
}
