using System.Collections.Specialized;
using System.ComponentModel;
using Confluo.Core.Models;
using Confluo.Core.ViewModels;
using Confluo.Windows.Converters;
using Microsoft.UI;
using Microsoft.UI.Input;
using Microsoft.UI.Text;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;
using Windows.ApplicationModel.DataTransfer;
using Windows.Graphics.Imaging;
using Windows.Media.Core;
using Windows.Storage;
using Windows.Storage.Pickers;
using Windows.Storage.Streams;
using Windows.System;
using Windows.UI;
using Windows.UI.Core;

namespace Confluo.Windows.Views;

public sealed partial class MainWindow : Window
{
    private readonly ConfluoViewModel _viewModel;
    private bool _isUpdatingSelection;
    private bool _isInboxCollapsed;

    public MainWindow(ConfluoViewModel viewModel)
    {
        _viewModel = viewModel;
        InitializeComponent();

        ExtendsContentIntoTitleBar = true;
        SetTitleBar(AppTitleBar);

        _viewModel.UiDispatcher = action => DispatcherQueue.TryEnqueue(() => action());
        _viewModel.PropertyChanged += ViewModel_PropertyChanged;
        _viewModel.ActiveMessages.CollectionChanged += ActiveMessages_CollectionChanged;

        LoginScreen.Bind(_viewModel);
        BridgesPane.Bind(_viewModel);
        SettingsPane.Bind(_viewModel);

        RoomsListView.ItemsSource = _viewModel.FilteredRooms;
        MessagesListView.ItemsSource = _viewModel.ActiveMessages;

        UpdateShellVisibility();
        UpdateSectionVisibility();
        UpdateTabStyles();
        UpdateSyncIndicators();
        ApplyThemeMode();

        SizeChanged += (_, _) => UpdateInboxColumnLayout();

        _ = _viewModel.TryRestoreSessionAsync();
    }

    private void ApplyThemeMode()
    {
        if (Content is FrameworkElement root)
        {
            root.RequestedTheme = _viewModel.ThemeMode switch
            {
                ThemeMode.Light => ElementTheme.Light,
                ThemeMode.Dark => ElementTheme.Dark,
                _ => ElementTheme.Default,
            };
        }
    }

    private void ViewModel_PropertyChanged(object? sender, PropertyChangedEventArgs e)
    {
        switch (e.PropertyName)
        {
            case nameof(ConfluoViewModel.IsAuthenticated):
                UpdateShellVisibility();
                break;
            case nameof(ConfluoViewModel.SelectedSection):
                UpdateSectionVisibility();
                break;
            case nameof(ConfluoViewModel.SelectedTab):
                UpdateTabStyles();
                break;
            case nameof(ConfluoViewModel.SelectedNetworkFilter):
            case nameof(ConfluoViewModel.ActiveNetworks):
                RebuildNetworkFilters();
                break;
            case nameof(ConfluoViewModel.ActiveRoom):
                UpdateActiveRoomHeader();
                break;
            case nameof(ConfluoViewModel.TotalUnreadCount):
                UpdateUnreadBadge();
                break;
            case nameof(ConfluoViewModel.SyncStatus):
            case nameof(ConfluoViewModel.SyncStatusLabel):
                UpdateSyncIndicators();
                break;
            case nameof(ConfluoViewModel.ThemeMode):
                ApplyThemeMode();
                break;
            case nameof(ConfluoViewModel.ErrorMessage):
            case nameof(ConfluoViewModel.HasError):
                GlobalErrorBar.Message = _viewModel.ErrorMessage ?? string.Empty;
                GlobalErrorBar.IsOpen = _viewModel.HasError;
                break;
            case nameof(ConfluoViewModel.ReplyToMessage):
            case nameof(ConfluoViewModel.EditingMessage):
                UpdateDraftBanner();
                break;
            case nameof(ConfluoViewModel.TypingUsersText):
                TypingText.Text = _viewModel.TypingUsersText;
                TypingText.Visibility = _viewModel.HasTypingUsers ? Visibility.Visible : Visibility.Collapsed;
                break;
            case nameof(ConfluoViewModel.ComposerText):
                if (ComposerBox.Text != _viewModel.ComposerText)
                {
                    ComposerBox.Text = _viewModel.ComposerText;
                }
                break;
        }
    }

    private void ActiveMessages_CollectionChanged(object? sender, NotifyCollectionChangedEventArgs e)
    {
        if (e.Action == NotifyCollectionChangedAction.Add && _viewModel.ActiveMessages.Count > 0)
        {
            MessagesListView.ScrollIntoView(_viewModel.ActiveMessages[^1]);
        }
    }

    private void UpdateShellVisibility()
    {
        LoginScreen.Visibility = _viewModel.IsAuthenticated ? Visibility.Collapsed : Visibility.Visible;
        MainShell.Visibility = _viewModel.IsAuthenticated ? Visibility.Visible : Visibility.Collapsed;
        TitleSyncPill.Visibility = _viewModel.IsAuthenticated ? Visibility.Visible : Visibility.Collapsed;
        if (_viewModel.IsAuthenticated)
        {
            RebuildNetworkFilters();
            UpdateUnreadBadge();
        }
    }

    private void UpdateSectionVisibility()
    {
        var isInbox = _viewModel.SelectedSection == AppSection.Inbox;
        var isBridges = _viewModel.SelectedSection == AppSection.Bridges;
        var isSettings = _viewModel.SelectedSection == AppSection.Settings;

        UpdateInboxColumnLayout();

        ChatPane.Visibility = isInbox ? Visibility.Visible : Visibility.Collapsed;
        BridgesPane.Visibility = isBridges ? Visibility.Visible : Visibility.Collapsed;
        SettingsPane.Visibility = isSettings ? Visibility.Visible : Visibility.Collapsed;

        ApplyRailButtonStyle(NavInboxButton, isInbox);
        ApplyRailButtonStyle(NavBridgesButton, isBridges);
        ApplyRailButtonStyle(NavSettingsButton, isSettings);
    }

    private void UpdateInboxColumnLayout()
    {
        var showInbox = _viewModel.SelectedSection == AppSection.Inbox && !_isInboxCollapsed;
        InboxPane.Visibility = showInbox ? Visibility.Visible : Visibility.Collapsed;
        if (!showInbox)
        {
            InboxColumn.Width = new GridLength(0);
            return;
        }

        var width = Bounds.Width > 0 && Bounds.Width < 900 ? 230 : 290;
        InboxColumn.Width = new GridLength(width);
    }

    private static void ApplyRailButtonStyle(Button button, bool isActive)
    {
        button.Background = isActive
            ? (Brush)Application.Current.Resources["ConfluoPrimaryContainerBrush"]
            : new SolidColorBrush(Colors.Transparent);
        button.Foreground = isActive
            ? (Brush)Application.Current.Resources["ConfluoPrimaryBrush"]
            : (Brush)Application.Current.Resources["ConfluoTextSecondaryBrush"];
    }

    private void UpdateTabStyles()
    {
        ApplyTabStyle(TabInboxButton, _viewModel.SelectedTab == InboxTab.Inbox);
        ApplyTabStyle(TabUnreadButton, _viewModel.SelectedTab == InboxTab.Unread);
        ApplyTabStyle(TabArchiveButton, _viewModel.SelectedTab == InboxTab.Archive);
    }

    private static void ApplyTabStyle(Button button, bool isActive)
    {
        button.Background = isActive
            ? (Brush)Application.Current.Resources["ConfluoPrimaryContainerBrush"]
            : (Brush)Application.Current.Resources["ConfluoSurfaceElevatedBrush"];
        button.Foreground = isActive
            ? (Brush)Application.Current.Resources["ConfluoTextPrimaryBrush"]
            : (Brush)Application.Current.Resources["ConfluoTextSecondaryBrush"];
        button.BorderBrush = isActive
            ? (Brush)Application.Current.Resources["ConfluoPrimaryBrush"]
            : (Brush)Application.Current.Resources["ConfluoBorderBrush"];
        button.BorderThickness = new Thickness(1);
    }

    private void UpdateSyncIndicators()
    {
        var brush = _viewModel.SyncStatus switch
        {
            SyncStatus.Running => (Brush)Application.Current.Resources["ConfluoSuccessBrush"],
            SyncStatus.Connecting => (Brush)Application.Current.Resources["ConfluoWarningBrush"],
            SyncStatus.Offline or SyncStatus.Error => (Brush)Application.Current.Resources["ConfluoErrorBrush"],
            _ => (Brush)Application.Current.Resources["ConfluoTextSecondaryBrush"],
        };

        TitleSyncDot.Fill = brush;
        RailSyncDot.Fill = brush;
        TitleSyncText.Text = _viewModel.SyncStatusLabel;
    }

    private void UpdateUnreadBadge()
    {
        var count = _viewModel.TotalUnreadCount;
        RailUnreadBadge.Visibility = count > 0 ? Visibility.Visible : Visibility.Collapsed;
        RailUnreadText.Text = count > 99 ? "99+" : count.ToString();
    }

    private void UpdateActiveRoomHeader()
    {
        var room = _viewModel.ActiveRoom;
        if (room is null)
        {
            EmptyChatState.Visibility = Visibility.Visible;
            ActiveChatContainer.Visibility = Visibility.Collapsed;
            return;
        }

        EmptyChatState.Visibility = Visibility.Collapsed;
        ActiveChatContainer.Visibility = Visibility.Visible;

        ChatHeaderInitials.Text = room.Initials;
        ChatHeaderName.Text = room.DisplayName;
        ChatHeaderNetworkText.Text = room.NetworkDisplayName;
        ChatHeaderNetworkPill.Background = new SolidColorBrush(
            ColorParser.ParseHex(room.NetworkColorHex, Color.FromArgb(255, 0x7B, 0x61, 0xFF)));
        ChatHeaderE2eeText.Visibility = room.IsEncrypted ? Visibility.Visible : Visibility.Collapsed;
        ChatHeaderMembersText.Text = room.JoinedMembersCount > 2
            ? $"{room.JoinedMembersCount} partecipanti"
            : "Chat diretta";

        if (!_isUpdatingSelection && RoomsListView.SelectedItem != room)
        {
            _isUpdatingSelection = true;
            RoomsListView.SelectedItem = _viewModel.FilteredRooms.FirstOrDefault(r => r.Id == room.Id);
            _isUpdatingSelection = false;
        }
    }

    private void UpdateDraftBanner()
    {
        if (_viewModel.EditingMessage is { } editMsg)
        {
            DraftContextTitle.Text = "Modifica messaggio";
            DraftContextBody.Text = editMsg.Body;
            DraftContextBanner.Visibility = Visibility.Visible;
        }
        else if (_viewModel.ReplyToMessage is { } replyMsg)
        {
            DraftContextTitle.Text = $"Rispondi a {replyMsg.SenderName}";
            DraftContextBody.Text = replyMsg.Body;
            DraftContextBanner.Visibility = Visibility.Visible;
        }
        else
        {
            DraftContextBanner.Visibility = Visibility.Collapsed;
        }
    }

    private void RebuildNetworkFilters()
    {
        NetworkFilterChips.Children.Clear();
        RailNetworkDots.Children.Clear();

        NetworkFilterChips.Children.Add(CreateNetworkChip("Tutte", null, "#7B61FF"));

        foreach (var network in _viewModel.ActiveNetworks)
        {
            var info = network.GetInfo();
            NetworkFilterChips.Children.Add(CreateNetworkChip(info.DisplayName, network, info.BadgeColorHex));
            RailNetworkDots.Children.Add(CreateRailNetworkDot(info));
        }
    }

    private Button CreateNetworkChip(string label, BridgeNetwork? network, string hexColor)
    {
        var selected = _viewModel.SelectedNetworkFilter == network;
        var accent = new SolidColorBrush(ColorParser.ParseHex(hexColor, Color.FromArgb(255, 0x7B, 0x61, 0xFF)));

        var content = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 6 };
        if (network.HasValue)
        {
            content.Children.Add(new Border
            {
                Width = 8,
                Height = 8,
                CornerRadius = new CornerRadius(4),
                Background = accent,
                VerticalAlignment = VerticalAlignment.Center,
            });
        }

        content.Children.Add(new TextBlock
        {
            Text = label,
            FontSize = 11.5,
            FontWeight = selected ? FontWeights.SemiBold : FontWeights.Normal,
            Foreground = selected
                ? (Brush)Application.Current.Resources["ConfluoTextPrimaryBrush"]
                : (Brush)Application.Current.Resources["ConfluoTextSecondaryBrush"],
        });

        var button = new Button
        {
            Content = content,
            CornerRadius = new CornerRadius(12),
            Padding = new Thickness(10, 4, 10, 4),
            Background = selected
                ? (Brush)Application.Current.Resources["ConfluoPrimaryContainerBrush"]
                : (Brush)Application.Current.Resources["ConfluoSurfaceElevatedBrush"],
            BorderBrush = selected
                ? accent
                : (Brush)Application.Current.Resources["ConfluoBorderBrush"],
            BorderThickness = new Thickness(1),
        };

        button.Click += (_, _) => _viewModel.SelectedNetworkFilter = network;
        return button;
    }

    private Button CreateRailNetworkDot(BridgeNetworkInfo info)
    {
        var selected = _viewModel.SelectedNetworkFilter == info.Network;
        var color = ColorParser.ParseHex(info.BadgeColorHex, Color.FromArgb(255, 0x7B, 0x61, 0xFF));

        var button = new Button
        {
            Width = 34,
            Height = 34,
            CornerRadius = new CornerRadius(17),
            Padding = new Thickness(0),
            Background = new SolidColorBrush(color),
            BorderBrush = selected ? new SolidColorBrush(Colors.White) : new SolidColorBrush(Colors.Transparent),
            BorderThickness = new Thickness(selected ? 2 : 0),
            Content = new TextBlock
            {
                Text = info.ShortLabel,
                FontSize = 10,
                FontWeight = FontWeights.Bold,
                Foreground = new SolidColorBrush(Colors.White),
            },
        };
        ToolTipService.SetToolTip(button, info.DisplayName);
        button.Click += (_, _) =>
        {
            _viewModel.SelectedSection = AppSection.Inbox;
            _viewModel.SelectedNetworkFilter = _viewModel.SelectedNetworkFilter == info.Network ? null : info.Network;
        };
        return button;
    }

    private void SearchAccelerator_Invoked(KeyboardAccelerator sender, KeyboardAcceleratorInvokedEventArgs args)
    {
        if (_viewModel.IsAuthenticated)
        {
            _viewModel.SelectedSection = AppSection.Inbox;
            _isInboxCollapsed = false;
            UpdateInboxColumnLayout();
            SearchBox.Focus(FocusState.Programmatic);
            args.Handled = true;
        }
    }

    private void ToggleInboxAccelerator_Invoked(KeyboardAccelerator sender, KeyboardAcceleratorInvokedEventArgs args)
    {
        if (_viewModel.IsAuthenticated)
        {
            _viewModel.SelectedSection = AppSection.Inbox;
            _isInboxCollapsed = !_isInboxCollapsed;
            UpdateInboxColumnLayout();
            args.Handled = true;
        }
    }

    private void ToggleInbox_Click(object sender, RoutedEventArgs e)
    {
        _isInboxCollapsed = !_isInboxCollapsed;
        UpdateInboxColumnLayout();
    }

    private void NavInbox_Click(object sender, RoutedEventArgs e)
    {
        if (_viewModel.SelectedSection == AppSection.Inbox)
        {
            _isInboxCollapsed = !_isInboxCollapsed;
            UpdateInboxColumnLayout();
        }
        else
        {
            _isInboxCollapsed = false;
            _viewModel.SelectedSection = AppSection.Inbox;
        }
    }

    private void NavBridges_Click(object sender, RoutedEventArgs e) => _viewModel.SelectedSection = AppSection.Bridges;

    private void NavSettings_Click(object sender, RoutedEventArgs e) => _viewModel.SelectedSection = AppSection.Settings;

    private void TabInbox_Click(object sender, RoutedEventArgs e) => _viewModel.SelectedTab = InboxTab.Inbox;

    private void TabUnread_Click(object sender, RoutedEventArgs e) => _viewModel.SelectedTab = InboxTab.Unread;

    private void TabArchive_Click(object sender, RoutedEventArgs e) => _viewModel.SelectedTab = InboxTab.Archive;

    private void SearchBox_TextChanged(object sender, TextChangedEventArgs e) => _viewModel.SearchQuery = SearchBox.Text;

    private async void RoomsListView_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_isUpdatingSelection)
        {
            return;
        }

        if (RoomsListView.SelectedItem is ChatRoomSummary room)
        {
            await _viewModel.SelectRoomAsync(room);
        }
    }

    private async void RoomPin_Click(object sender, RoutedEventArgs e)
    {
        if (sender is FrameworkElement { DataContext: ChatRoomSummary room })
        {
            await _viewModel.TogglePinRoomAsync(room);
        }
    }

    private async void RoomArchive_Click(object sender, RoutedEventArgs e)
    {
        if (sender is FrameworkElement { DataContext: ChatRoomSummary room })
        {
            await _viewModel.ToggleArchiveRoomAsync(room);
        }
    }

    private void RoomMarkUnread_Click(object sender, RoutedEventArgs e)
    {
        if (sender is FrameworkElement { DataContext: ChatRoomSummary room })
        {
            _viewModel.ToggleMarkUnread(room);
        }
    }

    private void MessageReply_Click(object sender, RoutedEventArgs e)
    {
        if (sender is FrameworkElement { DataContext: ChatMessage msg })
        {
            _viewModel.BeginReply(msg);
            ComposerBox.Focus(FocusState.Programmatic);
        }
    }

    private void MessageEdit_Click(object sender, RoutedEventArgs e)
    {
        if (sender is FrameworkElement { DataContext: ChatMessage msg } && msg.IsOwn)
        {
            _viewModel.BeginEdit(msg);
            ComposerBox.Focus(FocusState.Programmatic);
        }
    }

    private async void MessageDelete_Click(object sender, RoutedEventArgs e)
    {
        if (sender is FrameworkElement { DataContext: ChatMessage msg } && msg.IsOwn)
        {
            await _viewModel.DeleteMessageAsync(msg);
        }
    }

    private async void MessageReact_Click(object sender, RoutedEventArgs e)
    {
        if (sender is MenuFlyoutItem { DataContext: ChatMessage msg, Tag: string emoji })
        {
            await _viewModel.SendReactionAsync(msg, emoji);
        }
    }

    private void CancelDraftContext_Click(object sender, RoutedEventArgs e) => _viewModel.CancelDraftContext();

    private void MessageCopy_Click(object sender, RoutedEventArgs e)
    {
        if (sender is MenuFlyoutItem { DataContext: ChatMessage msg } && !string.IsNullOrEmpty(msg.Body))
        {
            var dataPackage = new DataPackage();
            dataPackage.SetText(msg.Body);
            Clipboard.SetContent(dataPackage);
        }
    }

    private async void MessageTranscribe_Click(object sender, RoutedEventArgs e)
    {
        if (sender is FrameworkElement { Tag: ChatMessage msg })
        {
            await _viewModel.TranscribeAudioAsync(msg);
        }
    }

    private async void MessageMediaOpen_Click(object sender, RoutedEventArgs e)
    {
        if (sender is not Button { DataContext: ChatMessage msg } button || !msg.HasMedia)
        {
            return;
        }

        var originalContent = button.Content;
        button.IsEnabled = false;
        button.Content = "Download in corso...";

        try
        {
            var localPath = await _viewModel.DownloadMediaToCacheAsync(msg);
            var storageFile = await StorageFile.GetFileFromPathAsync(localPath);

            if (msg.Kind is MessageKind.Video or MessageKind.Audio)
            {
                var playerElement = new MediaPlayerElement
                {
                    Source = MediaSource.CreateFromUri(new Uri(localPath)),
                    AreTransportControlsEnabled = true,
                    AutoPlay = true,
                    Width = 520,
                    Height = msg.Kind == MessageKind.Video ? 320 : 88,
                };

                var dialog = new ContentDialog
                {
                    Title = string.IsNullOrWhiteSpace(msg.FileName)
                        ? (msg.Kind == MessageKind.Video ? "Video" : "Audio")
                        : msg.FileName,
                    Content = playerElement,
                    PrimaryButtonText = "Chiudi",
                    SecondaryButtonText = "Apri nel player di sistema",
                    DefaultButton = ContentDialogButton.Primary,
                    XamlRoot = Content.XamlRoot,
                };

                var result = await dialog.ShowAsync();
                playerElement.MediaPlayer?.Pause();
                playerElement.Source = null;

                if (result == ContentDialogResult.Secondary)
                {
                    await Launcher.LaunchFileAsync(storageFile);
                }
            }
            else if (msg.Kind == MessageKind.Image)
            {
                var image = new Image
                {
                    Source = new BitmapImage(new Uri(localPath)),
                    Stretch = Stretch.Uniform,
                    MaxWidth = 640,
                    MaxHeight = 460,
                };

                var dialog = new ContentDialog
                {
                    Title = string.IsNullOrWhiteSpace(msg.FileName) ? "Immagine" : msg.FileName,
                    Content = image,
                    PrimaryButtonText = "Chiudi",
                    SecondaryButtonText = "Apri esterno",
                    DefaultButton = ContentDialogButton.Primary,
                    XamlRoot = Content.XamlRoot,
                };

                var result = await dialog.ShowAsync();
                if (result == ContentDialogResult.Secondary)
                {
                    await Launcher.LaunchFileAsync(storageFile);
                }
            }
            else
            {
                await Launcher.LaunchFileAsync(storageFile);
            }
        }
        catch (Exception ex)
        {
            _viewModel.ErrorMessage = $"Impossibile aprire il media: {ex.Message}";
        }
        finally
        {
            button.Content = originalContent;
            button.IsEnabled = true;
        }
    }

    private void GlobalErrorBar_Closed(InfoBar sender, InfoBarClosedEventArgs args) => _viewModel.ErrorMessage = null;

    private async void LoadOlder_Click(object sender, RoutedEventArgs e) => await _viewModel.LoadOlderMessagesAsync();

    private void ComposerBox_TextChanged(object sender, TextChangedEventArgs e)
    {
        _viewModel.ComposerText = ComposerBox.Text;
        _viewModel.NotifyTyping(!string.IsNullOrWhiteSpace(ComposerBox.Text));
    }

    private async void ComposerBox_PreviewKeyDown(object sender, KeyRoutedEventArgs e)
    {
        if (e.Key == VirtualKey.Enter)
        {
            var shiftState = InputKeyboardSource.GetKeyStateForCurrentThread(VirtualKey.Shift);
            if (!shiftState.HasFlag(CoreVirtualKeyStates.Down))
            {
                e.Handled = true;
                await _viewModel.SendCurrentMessageAsync();
            }
            return;
        }

        if (e.Key == VirtualKey.V)
        {
            var ctrlState = InputKeyboardSource.GetKeyStateForCurrentThread(VirtualKey.Control);
            if (ctrlState.HasFlag(CoreVirtualKeyStates.Down) && ClipboardHasMedia())
            {
                e.Handled = true;
                await TryPasteClipboardMediaAsync();
            }
        }
    }

    private async void ComposerBox_Paste(object sender, TextControlPasteEventArgs e)
    {
        if (ClipboardHasMedia())
        {
            e.Handled = true;
            await TryPasteClipboardMediaAsync();
        }
    }

    private bool ClipboardHasMedia()
    {
        if (_viewModel.ActiveRoom is null)
        {
            return false;
        }

        try
        {
            var package = Clipboard.GetContent();
            return package.Contains(StandardDataFormats.StorageItems)
                || package.Contains(StandardDataFormats.Bitmap);
        }
        catch
        {
            return false;
        }
    }

    private async Task<bool> TryPasteClipboardMediaAsync()
    {
        if (_viewModel.ActiveRoom is null)
        {
            return false;
        }

        try
        {
            var package = Clipboard.GetContent();
            if (package.Contains(StandardDataFormats.StorageItems))
            {
                var items = await package.GetStorageItemsAsync();
                var sentAny = false;
                foreach (var file in items.OfType<StorageFile>())
                {
                    await SendStorageFileAsync(file);
                    sentAny = true;
                }
                return sentAny;
            }

            if (package.Contains(StandardDataFormats.Bitmap))
            {
                var bitmapRef = await package.GetBitmapAsync();
                using var rawStream = await bitmapRef.OpenReadAsync();
                var decoder = await BitmapDecoder.CreateAsync(rawStream);
                using var softwareBitmap = await decoder.GetSoftwareBitmapAsync();
                using var pngStream = new InMemoryRandomAccessStream();
                var encoder = await BitmapEncoder.CreateAsync(BitmapEncoder.PngEncoderId, pngStream);
                encoder.SetSoftwareBitmap(softwareBitmap);
                await encoder.FlushAsync();
                pngStream.Seek(0);

                await using var netStream = pngStream.AsStreamForRead();
                var filename = $"immagine-{DateTime.Now:yyyyMMdd-HHmmss}.png";
                await _viewModel.SendAttachmentAsync(netStream, filename, "image/png", (long)pngStream.Size);
                return true;
            }
        }
        catch (Exception ex)
        {
            _viewModel.ErrorMessage = $"Impossibile incollare dagli appunti: {ex.Message}";
        }

        return false;
    }

    private async void SendButton_Click(object sender, RoutedEventArgs e) =>
        await _viewModel.SendCurrentMessageAsync();

    private async void AttachButton_Click(object sender, RoutedEventArgs e)
    {
        if (_viewModel.ActiveRoom is null)
        {
            return;
        }

        var picker = new FileOpenPicker();
        picker.FileTypeFilter.Add("*");
        var hWnd = WinRT.Interop.WindowNative.GetWindowHandle(this);
        WinRT.Interop.InitializeWithWindow.Initialize(picker, hWnd);

        var file = await picker.PickSingleFileAsync();
        if (file is not null)
        {
            await SendStorageFileAsync(file);
        }
    }

    private void MessagesArea_DragOver(object sender, DragEventArgs e)
    {
        if (e.DataView.Contains(StandardDataFormats.StorageItems))
        {
            e.AcceptedOperation = DataPackageOperation.Copy;
            e.DragUIOverride.Caption = "Invia allegato in questa chat";
        }
    }

    private async void MessagesArea_Drop(object sender, DragEventArgs e)
    {
        if (!e.DataView.Contains(StandardDataFormats.StorageItems))
        {
            return;
        }

        var items = await e.DataView.GetStorageItemsAsync();
        foreach (var item in items.OfType<StorageFile>())
        {
            await SendStorageFileAsync(item);
        }
    }

    private async Task SendStorageFileAsync(StorageFile file)
    {
        var props = await file.GetBasicPropertiesAsync();
        await using var stream = await file.OpenStreamForReadAsync();
        var contentType = string.IsNullOrWhiteSpace(file.ContentType) ? "application/octet-stream" : file.ContentType;
        await _viewModel.SendAttachmentAsync(stream, file.Name, contentType, (long)props.Size);
    }

    private async void NewChatButton_Click(object sender, RoutedEventArgs e)
    {
        var inputBox = new TextBox
        {
            Header = "Cerca utente o inserisci Matrix ID",
            PlaceholderText = "es. @utente:esempio.it",
        };

        var resultsList = new ListView
        {
            Height = 220,
            SelectionMode = ListViewSelectionMode.Single,
            DisplayMemberPath = nameof(UserSearchHit.BestDisplayName),
        };

        inputBox.TextChanged += async (_, _) =>
        {
            var q = inputBox.Text.Trim();
            if (q.Length < 2)
            {
                resultsList.ItemsSource = null;
                return;
            }

            try
            {
                var hits = await _viewModel.SearchUsersAsync(q);
                resultsList.ItemsSource = hits;
            }
            catch
            {
                // Ignore transient search errors while typing.
            }
        };

        var stack = new StackPanel { Spacing = 12, Width = 400 };
        stack.Children.Add(inputBox);
        stack.Children.Add(resultsList);

        var dialog = new ContentDialog
        {
            Title = "Nuova conversazione",
            Content = stack,
            PrimaryButtonText = "Apri chat",
            CloseButtonText = "Annulla",
            DefaultButton = ContentDialogButton.Primary,
            RequestedTheme = ElementTheme.Dark,
            XamlRoot = Content.XamlRoot,
        };

        var result = await dialog.ShowAsync();
        if (result == ContentDialogResult.Primary)
        {
            var targetUserId = (resultsList.SelectedItem as UserSearchHit)?.UserId ?? inputBox.Text.Trim();
            if (!string.IsNullOrWhiteSpace(targetUserId))
            {
                await _viewModel.OpenOrCreateDirectRoomAsync(targetUserId);
            }
        }
    }
}
