namespace Confluo.Core.Models;

public enum BridgeCategory
{
    Messaging,
    Social,
    Marketplace,
    Ai,
    Matrix,
}

public static class BridgeCategoryExtensions
{
    public static string GetLabel(this BridgeCategory category) => category switch
    {
        BridgeCategory.Messaging => "Messaggistica",
        BridgeCategory.Social => "Social",
        BridgeCategory.Marketplace => "Marketplace",
        BridgeCategory.Ai => "Assistenti AI",
        BridgeCategory.Matrix => "Matrix",
        _ => category.ToString(),
    };
}

/// <summary>
/// Networks supported by Confluo (Mautrix bridges, social channels, marketplaces, and AI bots on Matrix).
/// </summary>
public enum BridgeNetwork
{
    WhatsApp,
    Instagram,
    Messenger,
    Telegram,
    Signal,
    GoogleMessages,
    GoogleChat,
    GoogleVoice,
    Discord,
    Slack,
    LinkedIn,
    X,
    Reddit,
    Tumblr,
    Line,
    Viber,
    Snapchat,
    WeChat,
    GroupMe,
    Subito,
    Vinted,
    Ebay,
    Airbnb,
    Wallapop,
    Claude,
    ChatGpt,
    Grok,
    Muse,
    Matrix,
}

public sealed record BridgeNetworkInfo(
    BridgeNetwork Network,
    string DisplayName,
    string ShortLabel,
    string BadgeColorHex,
    BridgeCategory Category,
    IReadOnlyList<string> BotLocalpartPrefixes,
    IReadOnlyList<string> UserIdMarkers,
    string? WebViewLoginUrl = null);

public static class BridgeNetworkCatalog
{
    public static readonly IReadOnlyList<BridgeNetworkInfo> All = new BridgeNetworkInfo[]
    {
        new(
            BridgeNetwork.WhatsApp,
            "WhatsApp",
            "WA",
            "#25D366",
            BridgeCategory.Messaging,
            new[] { "whatsappbot" },
            new[] { "@whatsapp_", "whatsappbot", "whatsapp" }),
        new(
            BridgeNetwork.Instagram,
            "Instagram",
            "IG",
            "#E4405F",
            BridgeCategory.Social,
            new[] { "instagrambot" },
            new[] { "@instagram_", "@ig_", "instagrambot", "instagram" }),
        new(
            BridgeNetwork.Messenger,
            "Messenger",
            "FB",
            "#0084FF",
            BridgeCategory.Messaging,
            new[] { "facebookbot", "metabot", "messengerbot" },
            new[] { "@meta_", "@facebook_", "@fb_", "facebookbot", "metabot", "messenger" }),
        new(
            BridgeNetwork.Telegram,
            "Telegram",
            "TG",
            "#26A5E4",
            BridgeCategory.Messaging,
            new[] { "telegrambot" },
            new[] { "@telegram_", "telegrambot", "telegram" }),
        new(
            BridgeNetwork.Signal,
            "Signal",
            "SG",
            "#3A76F0",
            BridgeCategory.Messaging,
            new[] { "signalbot" },
            new[] { "@signal_", "signalbot", "signal" }),
        new(
            BridgeNetwork.GoogleMessages,
            "Google Messages",
            "SMS",
            "#1A73E8",
            BridgeCategory.Messaging,
            new[] { "gmessagesbot" },
            new[] { "@gmessages_", "gmessagesbot", "gmessages" }),
        new(
            BridgeNetwork.GoogleChat,
            "Google Chat",
            "GC",
            "#00AC47",
            BridgeCategory.Messaging,
            new[] { "googlechatbot", "gchatbot" },
            new[] { "@googlechat_", "@gchat_", "googlechatbot", "gchatbot" }),
        new(
            BridgeNetwork.GoogleVoice,
            "Google Voice",
            "GV",
            "#34A853",
            BridgeCategory.Messaging,
            new[] { "gvoicebot", "googlevoicebot" },
            new[] { "@gvoice_", "@googlevoice_", "gvoicebot", "googlevoice" }),
        new(
            BridgeNetwork.Discord,
            "Discord",
            "DC",
            "#5865F2",
            BridgeCategory.Messaging,
            new[] { "discordbot" },
            new[] { "@discord_", "discordbot", "discord" }),
        new(
            BridgeNetwork.Slack,
            "Slack",
            "SL",
            "#E01E5A",
            BridgeCategory.Messaging,
            new[] { "slackbot" },
            new[] { "@slack_", "slackbot", "slack" }),
        new(
            BridgeNetwork.LinkedIn,
            "LinkedIn",
            "IN",
            "#0A66C2",
            BridgeCategory.Social,
            new[] { "linkedinbot" },
            new[] { "@linkedin_", "linkedinbot", "linkedin" }),
        new(
            BridgeNetwork.X,
            "X",
            "X",
            "#1F2328",
            BridgeCategory.Social,
            new[] { "twitterbot", "xbot" },
            new[] { "@twitter_", "@x_", "twitterbot", "xbot" }),
        new(
            BridgeNetwork.Reddit,
            "Reddit",
            "RD",
            "#FF4500",
            BridgeCategory.Social,
            new[] { "redditbot" },
            new[] { "@reddit_", "redditbot", "reddit" }),
        new(
            BridgeNetwork.Tumblr,
            "Tumblr",
            "TB",
            "#001935",
            BridgeCategory.Social,
            new[] { "tumblrbot" },
            new[] { "@tumblr_", "tumblrbot", "tumblr" }),
        new(
            BridgeNetwork.Line,
            "LINE",
            "LN",
            "#06C755",
            BridgeCategory.Messaging,
            new[] { "linebot" },
            new[] { "@line_", "linebot" }),
        new(
            BridgeNetwork.Viber,
            "Viber",
            "VB",
            "#7360F2",
            BridgeCategory.Messaging,
            new[] { "viberbot" },
            new[] { "@viber_", "viberbot", "viber" }),
        new(
            BridgeNetwork.Snapchat,
            "Snapchat",
            "SC",
            "#E5C100",
            BridgeCategory.Social,
            new[] { "snapchatbot" },
            new[] { "@snapchat_", "snapchatbot", "snapchat" }),
        new(
            BridgeNetwork.WeChat,
            "WeChat",
            "WC",
            "#07C160",
            BridgeCategory.Messaging,
            new[] { "wechatbot" },
            new[] { "@wechat_", "wechatbot", "wechat" }),
        new(
            BridgeNetwork.GroupMe,
            "GroupMe",
            "GM",
            "#00AFF0",
            BridgeCategory.Messaging,
            new[] { "groupmebot" },
            new[] { "@groupme_", "groupmebot", "groupme" }),
        new(
            BridgeNetwork.Subito,
            "Subito.it",
            "SB",
            "#F9423A",
            BridgeCategory.Marketplace,
            new[] { "subitobot" },
            new[] { "@subito_", "subitobot", "subito" },
            "https://areariservata.subito.it/login_form"),
        new(
            BridgeNetwork.Vinted,
            "Vinted",
            "VT",
            "#007782",
            BridgeCategory.Marketplace,
            new[] { "vintedbot" },
            new[] { "@vinted_", "vintedbot", "vinted" },
            "https://www.vinted.it/member/login"),
        new(
            BridgeNetwork.Ebay,
            "eBay",
            "EB",
            "#E53238",
            BridgeCategory.Marketplace,
            new[] { "ebaybot" },
            new[] { "@ebay_", "ebaybot", "ebay" },
            "https://signin.ebay.it/ws/eBayISAPI.dll?SignIn"),
        new(
            BridgeNetwork.Airbnb,
            "Airbnb",
            "AB",
            "#FF5A5F",
            BridgeCategory.Marketplace,
            new[] { "airbnbbot" },
            new[] { "@airbnb_", "airbnbbot", "airbnb" },
            "https://www.airbnb.it/login"),
        new(
            BridgeNetwork.Wallapop,
            "Wallapop",
            "WP",
            "#13C1AC",
            BridgeCategory.Marketplace,
            new[] { "wallapopbot" },
            new[] { "@wallapop_", "wallapopbot", "wallapop" },
            "https://it.wallapop.com/login"),
        new(
            BridgeNetwork.Claude,
            "Claude Duet",
            "CL",
            "#D97757",
            BridgeCategory.Ai,
            new[] { "claudebot", "claude", "anthropicbot" },
            new[] { "@claude_", "@claudebot", "claudebot", "claude duet", "anthropic" }),
        new(
            BridgeNetwork.ChatGpt,
            "ChatGPT",
            "GP",
            "#10A37F",
            BridgeCategory.Ai,
            new[] { "chatgptbot", "openaibot", "gptbot" },
            new[] { "@chatgpt", "@openai", "chatgptbot", "chatgpt" }),
        new(
            BridgeNetwork.Grok,
            "Grok Bot",
            "GK",
            "#374151",
            BridgeCategory.Ai,
            new[] { "grokbot", "grok" },
            new[] { "@grok", "grokbot" }),
        new(
            BridgeNetwork.Muse,
            "Muse",
            "MS",
            "#2563EB",
            BridgeCategory.Ai,
            new[] { "musebot", "muse" },
            new[] { "@muse", "musebot" }),
        new(
            BridgeNetwork.Matrix,
            "Matrix",
            "MX",
            "#0DBD8B",
            BridgeCategory.Matrix,
            Array.Empty<string>(),
            Array.Empty<string>()),
    };

    private static readonly IReadOnlyDictionary<BridgeNetwork, BridgeNetworkInfo> ByNetwork =
        All.ToDictionary(info => info.Network);

    public static BridgeNetworkInfo GetInfo(this BridgeNetwork network) => ByNetwork[network];

    public static IReadOnlyList<BridgeNetwork> FilterableNetworks { get; } =
        All.Select(info => info.Network).ToArray();
}

public enum InboxTab
{
    Inbox,
    Unread,
    Archive,
}

public static class InboxTabExtensions
{
    public static string GetLabel(this InboxTab tab) => tab switch
    {
        InboxTab.Inbox => "Inbox",
        InboxTab.Unread => "Non lette",
        InboxTab.Archive => "Archivio",
        _ => tab.ToString(),
    };
}

public enum MessageKind
{
    Text,
    Image,
    Audio,
    Video,
    File,
    Notice,
    Redacted,
    Other,
}

public enum SendStatus
{
    Sent,
    Sending,
    Failed,
}

public enum SyncStatus
{
    Disconnected,
    Connecting,
    Running,
    Offline,
    Error,
}

public sealed record ReactionCount(
    string Emoji,
    int Count,
    bool ReactedByMe)
{
    public string DisplayLabel => $"{Emoji} {Count}";
}

public sealed record ChatRoomSummary(
    string Id,
    string DisplayName,
    string LastMessage,
    long LastTimestampMs,
    int UnreadCount,
    bool IsMarkedUnread,
    bool IsEncrypted,
    bool IsDirect,
    bool IsPinned,
    bool IsLowPriority,
    BridgeNetwork Network,
    string? AvatarUrl,
    bool IsBridgeBotRoom,
    IReadOnlyList<string> MemberUserIds,
    int JoinedMembersCount = 2,
    string? MergedGroupId = null,
    IReadOnlyList<ChatRoomSummary>? MergedRooms = null,
    bool IsWhatsAppStatus = false)
{
    public bool IsMerged => MergedGroupId is not null && MergedRooms is { Count: > 1 };

    /// <summary>
    /// True for regular user conversations (excludes bridge management rooms and WhatsApp status broadcasts).
    /// </summary>
    public bool IsConversation => !IsBridgeBotRoom && !IsWhatsAppStatus;

    public bool HasUnread => UnreadCount > 0 || IsMarkedUnread;

    public string UnreadBadgeText => UnreadCount > 99 ? "99+" : (UnreadCount > 0 ? UnreadCount.ToString() : "•");

    public BridgeNetworkInfo NetworkInfo => Network.GetInfo();

    public string NetworkShortLabel => NetworkInfo.ShortLabel;

    public string NetworkDisplayName => NetworkInfo.DisplayName;

    public string NetworkColorHex => NetworkInfo.BadgeColorHex;

    public string Initials
    {
        get
        {
            if (string.IsNullOrWhiteSpace(DisplayName))
            {
                return "?";
            }

            var parts = DisplayName.Trim().Split(' ', StringSplitOptions.RemoveEmptyEntries);
            return parts.Length switch
            {
                0 => "?",
                1 => parts[0][..Math.Min(2, parts[0].Length)].ToUpperInvariant(),
                _ => string.Concat(char.ToUpperInvariant(parts[0][0]), char.ToUpperInvariant(parts[1][0])),
            };
        }
    }

    public string FormattedTimestamp
    {
        get
        {
            if (LastTimestampMs <= 0)
            {
                return string.Empty;
            }

            var dt = DateTimeOffset.FromUnixTimeMilliseconds(LastTimestampMs).ToLocalTime();
            var now = DateTimeOffset.Now;
            if (dt.Date == now.Date)
            {
                return dt.ToString("HH:mm");
            }

            if (dt.Date == now.Date.AddDays(-1))
            {
                return "Ieri";
            }

            return dt.Year == now.Year ? dt.ToString("dd/MM") : dt.ToString("dd/MM/yy");
        }
    }
}

public sealed record ChatMessage(
    string Id,
    string? EventId,
    string SenderId,
    string SenderName,
    string? SenderAvatarUrl,
    bool IsOwn,
    long TimestampMs,
    string Body,
    MessageKind Kind,
    string? MediaMxcUri = null,
    string? MediaHttpUrl = null,
    string? MimeType = null,
    string? FileName = null,
    string? ReplyToEventId = null,
    string? ReplyToBody = null,
    string? ReplyToSender = null,
    IReadOnlyList<ReactionCount>? Reactions = null,
    SendStatus SendStatus = SendStatus.Sent,
    bool IsEdited = false,
    string RoomId = "",
    BridgeNetwork? Network = null,
    string? Transcription = null,
    bool IsTranscribing = false,
    string? TranscriptionError = null)
{
    public IReadOnlyList<ReactionCount> SafeReactions => Reactions ?? Array.Empty<ReactionCount>();

    public bool HasTranscription => !string.IsNullOrWhiteSpace(Transcription);

    public bool HasTranscriptionError => !string.IsNullOrWhiteSpace(TranscriptionError) && !HasTranscription;

    public bool CanTranscribe =>
        Kind == MessageKind.Audio
        && !string.IsNullOrWhiteSpace(EventId)
        && !string.IsNullOrWhiteSpace(MediaMxcUri)
        && !HasTranscription
        && !IsTranscribing;

    public string TranscribeButtonLabel => HasTranscriptionError ? "Riprova trascrizione" : "Trascrivi";

    public bool HasReply => !string.IsNullOrWhiteSpace(ReplyToBody);

    public bool HasReactions => Reactions is { Count: > 0 };

    public bool IsImage => Kind == MessageKind.Image && !string.IsNullOrWhiteSpace(MediaHttpUrl);

    public bool HasMedia =>
        !string.IsNullOrWhiteSpace(MediaMxcUri) &&
        Kind is MessageKind.Image or MessageKind.Video or MessageKind.Audio or MessageKind.File;

    public string MediaActionLabel => Kind switch
    {
        MessageKind.Image => "🖼 Visualizza immagine",
        MessageKind.Video => "▶ Riproduci video",
        MessageKind.Audio => "▶ Ascolta audio",
        MessageKind.File => string.IsNullOrWhiteSpace(FileName) ? "📎 Apri file" : $"📎 {FileName}",
        _ => "Apri allegato",
    };

    public string FormattedTime =>
        TimestampMs > 0
            ? DateTimeOffset.FromUnixTimeMilliseconds(TimestampMs).ToLocalTime().ToString("HH:mm")
            : string.Empty;

    public string SenderInitials
    {
        get
        {
            var source = string.IsNullOrWhiteSpace(SenderName) ? SenderId : SenderName;
            source = source.Trim().TrimStart('@');
            if (string.IsNullOrEmpty(source))
            {
                return "?";
            }

            var parts = source.Split(' ', StringSplitOptions.RemoveEmptyEntries);
            return parts.Length == 1
                ? parts[0][..Math.Min(2, parts[0].Length)].ToUpperInvariant()
                : string.Concat(char.ToUpperInvariant(parts[0][0]), char.ToUpperInvariant(parts[1][0]));
        }
    }
}

public sealed record BridgeStatus(
    BridgeNetwork Network,
    string BotUserId,
    string? RoomId,
    bool IsConnected,
    bool IsWorkInProgress = false,
    bool IsSyncing = false,
    string Summary = "")
{
    public BridgeNetworkInfo NetworkInfo => Network.GetInfo();

    public string DisplayName => NetworkInfo.DisplayName;

    public string ShortLabel => NetworkInfo.ShortLabel;

    public string BadgeColorHex => NetworkInfo.BadgeColorHex;

    public BridgeCategory Category => NetworkInfo.Category;

    public string CategoryLabel => NetworkInfo.Category.GetLabel();

    public string StatusLabel => IsSyncing
        ? "Sincronizzazione..."
        : IsConnected
            ? "Connesso"
            : IsWorkInProgress
                ? "In corso"
                : "Non configurato";

    public bool SupportsWebViewLogin => !string.IsNullOrWhiteSpace(NetworkInfo.WebViewLoginUrl);

    public string? WebViewLoginUrl => NetworkInfo.WebViewLoginUrl;
}

public sealed record UserSearchHit(
    string UserId,
    string? DisplayName,
    string? AvatarUrl)
{
    public string BestDisplayName => string.IsNullOrWhiteSpace(DisplayName) ? UserId : DisplayName;
}

public sealed record SessionCredentials(
    string HomeserverUrl,
    string UserId,
    string AccessToken,
    string DeviceId,
    string? SyncToken = null)
{
    public string HomeserverDomain
    {
        get
        {
            var colonIdx = UserId.IndexOf(':');
            if (colonIdx > 0 && colonIdx + 1 < UserId.Length)
            {
                return UserId[(colonIdx + 1)..];
            }

            return Uri.TryCreate(HomeserverUrl, UriKind.Absolute, out var uri) ? uri.Host : string.Empty;
        }
    }
}

public sealed record MediaUploadResult(
    string ContentUri,
    string? HttpUrl);

public sealed record RoomTimelinePage(
    string RoomId,
    IReadOnlyList<ChatMessage> Messages,
    string? EndToken);

public sealed record RoomSyncUpdate(
    ChatRoomSummary Summary,
    IReadOnlyList<ChatMessage> TimelineMessages,
    string? PrevBatchToken,
    IReadOnlyList<string> TypingUserIds);

public sealed record SyncResult(
    string NextBatch,
    IReadOnlyList<RoomSyncUpdate> JoinedRooms,
    IReadOnlyList<string> InvitedRoomIds,
    IReadOnlyList<string> LeftRoomIds);
