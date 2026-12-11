using System.Collections.Specialized;
using System.Runtime.InteropServices.WindowsRuntime;
using Confluo.Core.Models;
using Confluo.Core.Setup;
using Confluo.Core.ViewModels;
using Confluo.Windows.Converters;
using Confluo.Windows.Services;
using Microsoft.UI;
using Microsoft.UI.Text;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;
using Windows.ApplicationModel.DataTransfer;
using Windows.Storage.Streams;
using Windows.System;
using Windows.UI;

namespace Confluo.Windows.Views;

public sealed partial class BridgesView : UserControl
{
    private static readonly BridgeCategory[] DisplayCategories =
    {
        BridgeCategory.Messaging,
        BridgeCategory.Social,
        BridgeCategory.Marketplace,
        BridgeCategory.Ai,
    };

    private ConfluoViewModel? _viewModel;
    private BridgeCategory? _selectedCategory;
    private string _searchQuery = string.Empty;
    private int _currentColumns = 3;

    private ContentDialog? _wizardDialog;
    private StackPanel? _wizardBody;
    private bool _confirmDisconnect;
    private bool _syncSent;
    private bool _webViewOpen;
    private bool _activatingBackend;

    public BridgesView()
    {
        InitializeComponent();
        BuildCategoryFilters();
        SizeChanged += BridgesView_SizeChanged;
    }

    private void BridgesView_SizeChanged(object sender, SizeChangedEventArgs e)
    {
        var desired = ComputeColumns(e.NewSize.Width);
        if (desired != _currentColumns)
        {
            _currentColumns = desired;
            RebuildSections();
        }
    }

    private static int ComputeColumns(double width) =>
        width > 0 && width < 580 ? 1 : (width > 0 && width < 900 ? 2 : 3);

    public void Bind(ConfluoViewModel viewModel)
    {
        if (_viewModel is not null)
        {
            _viewModel.Bridges.CollectionChanged -= Bridges_CollectionChanged;
            _viewModel.SourceWizardChanged -= ViewModel_SourceWizardChanged;
        }

        _viewModel = viewModel;
        _viewModel.Bridges.CollectionChanged += Bridges_CollectionChanged;
        _viewModel.SourceWizardChanged += ViewModel_SourceWizardChanged;
        RebuildSections();
    }

    private void Bridges_CollectionChanged(object? sender, NotifyCollectionChangedEventArgs e)
    {
        RebuildSections();
    }

    private void SearchBox_TextChanged(object sender, TextChangedEventArgs e)
    {
        _searchQuery = SearchBox.Text?.Trim() ?? string.Empty;
        RebuildSections();
    }

    private void BuildCategoryFilters()
    {
        CategoryFilterBar.Children.Clear();
        CategoryFilterBar.Children.Add(CreateFilterChip("Tutti", null));
        foreach (var cat in DisplayCategories)
        {
            CategoryFilterBar.Children.Add(CreateFilterChip(cat.GetLabel(), cat));
        }
    }

    private Button CreateFilterChip(string label, BridgeCategory? category)
    {
        var isSelected = _selectedCategory == category;
        var button = new Button
        {
            Content = label,
            CornerRadius = new CornerRadius(14),
            Padding = new Thickness(14, 6, 14, 6),
            FontSize = 12,
            FontWeight = isSelected ? FontWeights.SemiBold : FontWeights.Normal,
            Background = isSelected
                ? (Brush)Application.Current.Resources["ConfluoPrimaryContainerBrush"]
                : (Brush)Application.Current.Resources["ConfluoSurfaceElevatedBrush"],
            Foreground = isSelected
                ? (Brush)Application.Current.Resources["ConfluoTextPrimaryBrush"]
                : (Brush)Application.Current.Resources["ConfluoTextSecondaryBrush"],
            BorderBrush = isSelected
                ? (Brush)Application.Current.Resources["ConfluoPrimaryBrush"]
                : (Brush)Application.Current.Resources["ConfluoBorderBrush"],
            BorderThickness = new Thickness(1),
        };

        button.Click += (_, _) =>
        {
            _selectedCategory = category;
            BuildCategoryFilters();
            RebuildSections();
        };

        return button;
    }

    private void RebuildSections()
    {
        CategoriesHost.Children.Clear();
        if (_viewModel is null)
        {
            return;
        }

        var connectedTotal = _viewModel.Bridges.Count(b => b.IsConnected);
        ConnectedCounterText.Text = $"{connectedTotal} collegate";

        var categoriesToShow = _selectedCategory.HasValue
            ? new[] { _selectedCategory.Value }
            : DisplayCategories;

        foreach (var category in categoriesToShow)
        {
            var items = _viewModel.Bridges
                .Where(b => b.Category == category)
                .Where(b => string.IsNullOrEmpty(_searchQuery) ||
                            b.DisplayName.Contains(_searchQuery, StringComparison.OrdinalIgnoreCase) ||
                            category.GetLabel().Contains(_searchQuery, StringComparison.OrdinalIgnoreCase))
                .OrderByDescending(b => b.IsConnected)
                .ThenBy(b => b.DisplayName, StringComparer.OrdinalIgnoreCase)
                .ToList();

            if (items.Count == 0)
            {
                continue;
            }

            var sectionPanel = new StackPanel { Spacing = 12 };
            sectionPanel.Children.Add(new TextBlock
            {
                Text = category.GetLabel(),
                FontSize = 16,
                FontWeight = FontWeights.SemiBold,
                Foreground = (Brush)Application.Current.Resources["ConfluoTextPrimaryBrush"],
            });

            var grid = new Grid { ColumnSpacing = 14, RowSpacing = 14 };
            var columns = Math.Max(1, _currentColumns);
            for (var c = 0; c < columns; c++)
            {
                grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            }

            var rows = (int)Math.Ceiling(items.Count / (double)columns);
            for (var r = 0; r < rows; r++)
            {
                grid.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
            }

            for (var i = 0; i < items.Count; i++)
            {
                var card = BuildSourceCard(items[i]);
                Grid.SetRow(card, i / columns);
                Grid.SetColumn(card, i % columns);
                grid.Children.Add(card);
            }

            sectionPanel.Children.Add(grid);
            CategoriesHost.Children.Add(sectionPanel);
        }
    }

    private Button BuildSourceCard(BridgeStatus bridge)
    {
        var brandColor = ColorParser.ParseHex(bridge.BadgeColorHex, Color.FromArgb(255, 0x7B, 0x61, 0xFF));
        var statusBrush = bridge.IsConnected
            ? (Brush)Application.Current.Resources["ConfluoSuccessBrush"]
            : (Brush)Application.Current.Resources["ConfluoTextSecondaryBrush"];

        var root = new StackPanel { Spacing = 12 };

        var header = new Grid { ColumnSpacing = 12 };
        header.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        header.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        header.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

        var badge = new Border
        {
            Width = 40,
            Height = 40,
            CornerRadius = new CornerRadius(12),
            Background = new SolidColorBrush(brandColor),
            Child = new TextBlock
            {
                Text = bridge.ShortLabel,
                Foreground = new SolidColorBrush(Colors.White),
                FontWeight = FontWeights.Bold,
                FontSize = 13,
                HorizontalAlignment = HorizontalAlignment.Center,
                VerticalAlignment = VerticalAlignment.Center,
            },
        };
        Grid.SetColumn(badge, 0);
        header.Children.Add(badge);

        var titleStack = new StackPanel { VerticalAlignment = VerticalAlignment.Center, Spacing = 2 };
        titleStack.Children.Add(new TextBlock
        {
            Text = bridge.DisplayName,
            FontSize = 14,
            FontWeight = FontWeights.SemiBold,
            Foreground = (Brush)Application.Current.Resources["ConfluoTextPrimaryBrush"],
            TextTrimming = TextTrimming.CharacterEllipsis,
        });
        titleStack.Children.Add(new TextBlock
        {
            Text = bridge.Summary,
            FontSize = 11,
            Foreground = (Brush)Application.Current.Resources["ConfluoTextSecondaryBrush"],
            TextTrimming = TextTrimming.CharacterEllipsis,
        });
        Grid.SetColumn(titleStack, 1);
        header.Children.Add(titleStack);

        var statusPill = new Border
        {
            CornerRadius = new CornerRadius(10),
            Padding = new Thickness(8, 3, 8, 3),
            Background = (Brush)Application.Current.Resources["ConfluoSurfaceBrush"],
            BorderBrush = statusBrush,
            BorderThickness = new Thickness(1),
            VerticalAlignment = VerticalAlignment.Top,
            Child = new TextBlock
            {
                Text = bridge.IsConnected ? "Collegata" : "Disponibile",
                FontSize = 11,
                FontWeight = FontWeights.SemiBold,
                Foreground = statusBrush,
            },
        };
        Grid.SetColumn(statusPill, 2);
        header.Children.Add(statusPill);

        root.Children.Add(header);

        var actionLabel = bridge.Category == BridgeCategory.Ai
            ? (bridge.IsConnected ? "Apri chat" : "Attiva")
            : (bridge.IsConnected ? "Gestisci" : "Collega");

        var actionBar = new Border
        {
            CornerRadius = new CornerRadius(10),
            Padding = new Thickness(12, 7, 12, 7),
            Background = bridge.IsConnected
                ? (Brush)Application.Current.Resources["ConfluoSurfaceBrush"]
                : (Brush)Application.Current.Resources["ConfluoPrimaryBrush"],
            BorderBrush = (Brush)Application.Current.Resources["ConfluoBorderBrush"],
            BorderThickness = new Thickness(bridge.IsConnected ? 1 : 0),
            Child = new TextBlock
            {
                Text = actionLabel,
                FontSize = 12,
                FontWeight = FontWeights.SemiBold,
                HorizontalAlignment = HorizontalAlignment.Center,
                Foreground = bridge.IsConnected
                    ? (Brush)Application.Current.Resources["ConfluoTextPrimaryBrush"]
                    : new SolidColorBrush(Colors.White),
            },
        };
        root.Children.Add(actionBar);

        var cardButton = new Button
        {
            Content = root,
            HorizontalAlignment = HorizontalAlignment.Stretch,
            HorizontalContentAlignment = HorizontalAlignment.Stretch,
            Background = (Brush)Application.Current.Resources["ConfluoSurfaceElevatedBrush"],
            BorderBrush = bridge.IsConnected
                ? new SolidColorBrush(brandColor) { Opacity = 0.45 }
                : (Brush)Application.Current.Resources["ConfluoBorderBrush"],
            BorderThickness = new Thickness(1),
            CornerRadius = new CornerRadius(14),
            Padding = new Thickness(16),
            MinWidth = 280,
        };

        cardButton.Click += async (_, _) => await HandleSourceClickAsync(bridge);
        return cardButton;
    }

    private async Task HandleSourceClickAsync(BridgeStatus bridge)
    {
        if (_viewModel is null || _activatingBackend)
        {
            return;
        }

        if (!bridge.IsConnected)
        {
            _activatingBackend = true;
            bool ensured;
            try
            {
                ensured = await EnsureBridgeBackendInstalledAsync(bridge);
            }
            finally
            {
                _activatingBackend = false;
            }
            if (!ensured)
            {
                return;
            }
        }

        if (bridge.Category == BridgeCategory.Ai)
        {
            if (!string.IsNullOrEmpty(bridge.RoomId))
            {
                var room = _viewModel.FilteredRooms.FirstOrDefault(r => r.Id == bridge.RoomId);
                if (room is not null)
                {
                    await _viewModel.SelectRoomAsync(room);
                    _viewModel.SelectedSection = AppSection.Inbox;
                    return;
                }
            }

            var created = await _viewModel.OpenOrCreateDirectRoomAsync(bridge.BotUserId);
            if (created is not null)
            {
                _viewModel.SelectedSection = AppSection.Inbox;
            }
            return;
        }

        _confirmDisconnect = false;
        _syncSent = false;
        await _viewModel.StartSourceWizardAsync(bridge);
    }

    private async Task<bool> EnsureBridgeBackendInstalledAsync(BridgeStatus bridge)
    {
        var profile = BackendSetupRunner.DockerProfileFor(bridge.Network);
        if (string.IsNullOrEmpty(profile))
        {
            return true;
        }

        var settings = new WindowsSettingsStore().Load();
        bool isSsh;
        string target;
        if (settings.BackendIsSsh && !string.IsNullOrWhiteSpace(settings.BackendSshHost))
        {
            isSsh = true;
            target = settings.BackendSshHost.Trim();
        }
        else
        {
            var script = await Task.Run(BackendSetupRunner.LocateLocalSetupScript);
            if (script is null || !BackendSetupRunner.IsLocalBackendConfigured(script))
            {
                if (IsLocalHomeserver(_viewModel?.HomeserverUrl))
                {
                    var missingDialog = new ContentDialog
                    {
                        XamlRoot = XamlRoot,
                        Title = $"Impossibile attivare {bridge.Network.GetInfo().DisplayName}",
                        Content = new TextBlock
                        {
                            Text = "Backend locale Confluo non trovato (mancano .env o data/synapse/homeserver.yaml). Verifica che Docker Desktop sia avviato o imposta CONFLUO_BACKEND_DIR.",
                            TextWrapping = TextWrapping.Wrap,
                        },
                        CloseButtonText = "Chiudi",
                    };
                    await missingDialog.ShowAsync();
                    return false;
                }
                if (string.IsNullOrEmpty(bridge.RoomId) && _viewModel is not null)
                {
                    var provisioned = await _viewModel.IsBridgeProvisionedAsync(bridge.Network);
                    if (provisioned == false)
                    {
                        var notProvisionedDialog = new ContentDialog
                        {
                            XamlRoot = XamlRoot,
                            Title = $"{bridge.Network.GetInfo().DisplayName} non attivo sul server",
                            Content = new TextBlock
                            {
                                Text = $"Il container per {bridge.Network.GetInfo().DisplayName} non risulta ancora attivo sul tuo server. Attivalo dal server o da Home Assistant, poi riprova.",
                                TextWrapping = TextWrapping.Wrap,
                            },
                            CloseButtonText = "Chiudi",
                        };
                        await notProvisionedDialog.ShowAsync();
                        return false;
                    }
                }
                return true;
            }
            isSsh = false;
            target = script;
        }

        string? telegramApiId = null;
        string? telegramApiHash = null;
        if (bridge.Network == BridgeNetwork.Telegram)
        {
            var creds = await PromptTelegramApiCredentialsAsync();
            if (creds is null)
            {
                return false;
            }
            telegramApiId = creds.Value.ApiId;
            telegramApiHash = creds.Value.ApiHash;
        }

        var displayName = bridge.Network.GetInfo().DisplayName;
        var statusText = new TextBlock
        {
            Text = $"Preparazione container {displayName} in corso…",
            TextWrapping = TextWrapping.Wrap,
        };
        var progressPanel = new StackPanel
        {
            Orientation = Orientation.Horizontal,
            Spacing = 12,
        };
        progressPanel.Children.Add(new ProgressRing { IsActive = true, Width = 22, Height = 22 });
        progressPanel.Children.Add(statusText);

        var progressDialog = new ContentDialog
        {
            XamlRoot = XamlRoot,
            Title = $"Attivazione {displayName}",
            Content = progressPanel,
        };
        var showTask = progressDialog.ShowAsync().AsTask();

        try
        {
            if (!isSsh)
            {
                var dockerStatus = await BackendSetupRunner.CheckDockerStatusAsync();
                if (dockerStatus != DockerStatus.Ready)
                {
                    await BackendSetupRunner.InstallAndStartDockerAsync(msg =>
                        DispatcherQueue.TryEnqueue(() => statusText.Text = msg));
                }
            }

            await BackendSetupRunner.AddProfileAsync(isSsh, target, profile, ev =>
            {
                if (ev.Event == "step" && !string.IsNullOrWhiteSpace(ev.Message))
                {
                    var label = ev.Step.HasValue && ev.Total.HasValue
                        ? $"({ev.Step}/{ev.Total}) {ev.Message}"
                        : ev.Message;
                    DispatcherQueue.TryEnqueue(() => statusText.Text = label);
                }
            }, telegramApiId: telegramApiId, telegramApiHash: telegramApiHash);
            progressDialog.Hide();
            try { await showTask; } catch { }
            return true;
        }
        catch (Exception ex)
        {
            progressDialog.Hide();
            try { await showTask; } catch { }
            var errorDialog = new ContentDialog
            {
                XamlRoot = XamlRoot,
                Title = $"Impossibile attivare {displayName}",
                Content = new TextBlock
                {
                    Text = ex.Message,
                    TextWrapping = TextWrapping.Wrap,
                },
                CloseButtonText = "Chiudi",
            };
            await errorDialog.ShowAsync();
            return false;
        }
    }

    private async Task<(string ApiId, string ApiHash)?> PromptTelegramApiCredentialsAsync()
    {
        var idBox = new TextBox
        {
            Header = "App api_id",
            PlaceholderText = "es. 12345678",
        };
        var hashBox = new PasswordBox
        {
            Header = "App api_hash",
            PlaceholderText = "stringa esadecimale",
        };
        var errorText = new TextBlock
        {
            Foreground = new SolidColorBrush(Colors.IndianRed),
            TextWrapping = TextWrapping.Wrap,
            Visibility = Visibility.Collapsed,
        };

        var panel = new StackPanel { Spacing = 10 };
        panel.Children.Add(new TextBlock
        {
            Text = "Telegram richiede che ogni server self-hosted usi una propria app gratuita (si crea una sola volta in 1 minuto):",
            TextWrapping = TextWrapping.Wrap,
        });
        panel.Children.Add(new TextBlock
        {
            Text = "1. Apri my.telegram.org/apps nel browser.\n" +
                   "2. Accedi col tuo numero Telegram (con prefisso, es. +39...) e inserisci il codice ricevuto nell'app Telegram.\n" +
                   "3. Clicca su \"API development tools\".\n" +
                   "4. Compila App title (es. Confluo), Short name (es. confluo), lascia URL vuoto, scegli Platform: Desktop e premi \"Create application\".\n" +
                   "5. Copia App api_id e App api_hash nei campi qui sotto.\n" +
                   "(Se Telegram risponde \"ERROR\", disattiva temporaneamente eventuali VPN/ad-blocker e riprova.)",
            FontSize = 12,
            TextWrapping = TextWrapping.Wrap,
            Foreground = (Brush)Application.Current.Resources["ConfluoTextSecondaryBrush"],
        });
        panel.Children.Add(new HyperlinkButton
        {
            Content = "Apri my.telegram.org/apps nel browser",
            NavigateUri = new Uri("https://my.telegram.org/apps"),
            Padding = new Thickness(0),
        });
        panel.Children.Add(idBox);
        panel.Children.Add(hashBox);
        panel.Children.Add(errorText);

        var dialog = new ContentDialog
        {
            XamlRoot = XamlRoot,
            Title = "Credenziali API Telegram",
            Content = new ScrollViewer
            {
                Content = panel,
                VerticalScrollBarVisibility = ScrollBarVisibility.Auto,
                MaxHeight = 460,
            },
            PrimaryButtonText = "Attiva bridge Telegram",
            CloseButtonText = "Annulla",
            DefaultButton = ContentDialogButton.Primary,
        };
        dialog.PrimaryButtonClick += (_, args) =>
        {
            var err = BackendSetupRunner.ValidateTelegramCredentials(idBox.Text, hashBox.Password);
            if (err is not null)
            {
                errorText.Text = err;
                errorText.Visibility = Visibility.Visible;
                args.Cancel = true;
            }
        };

        var result = await dialog.ShowAsync();
        if (result != ContentDialogResult.Primary)
        {
            return null;
        }
        return (idBox.Text.Trim(), hashBox.Password.Trim());
    }

    private void ViewModel_SourceWizardChanged(SourceWizardState? state)
    {
        if (state is null)
        {
            _wizardDialog?.Hide();
            _wizardDialog = null;
            _wizardBody = null;
            return;
        }

        if (_wizardDialog is null)
        {
            _wizardBody = new StackPanel { Spacing = 14, MinWidth = 380 };
            _wizardDialog = new ContentDialog
            {
                XamlRoot = XamlRoot,
                Title = GetWizardTitle(state),
                Content = _wizardBody,
                CloseButtonText = "Chiudi",
            };
            _wizardDialog.Closed += (_, _) =>
            {
                if (_wizardDialog is not null && !_webViewOpen)
                {
                    _wizardDialog = null;
                    _wizardBody = null;
                    _viewModel?.CloseSourceWizard();
                }
            };

            RenderWizardBody(state);
            _ = _wizardDialog.ShowAsync();
        }
        else
        {
            _wizardDialog.Title = GetWizardTitle(state);
            RenderWizardBody(state);
        }
    }

    private static string GetWizardTitle(SourceWizardState state)
    {
        var name = state.Network.GetInfo().DisplayName;
        return state.Step switch
        {
            SourceWizardStepKind.ManageConnected or SourceWizardStepKind.SelectLogoutLogin => $"Gestisci {name}",
            SourceWizardStepKind.DisconnectSuccess => $"{name} scollegato",
            _ => $"Collega {name}",
        };
    }

    private void RenderWizardBody(SourceWizardState state)
    {
        if (_wizardBody is null || _viewModel is null)
        {
            return;
        }

        _wizardBody.Children.Clear();
        var displayName = state.Network.GetInfo().DisplayName;

        switch (state.Step)
        {
            case SourceWizardStepKind.ManageConnected:
                RenderManageConnected(state, displayName);
                break;

            case SourceWizardStepKind.SelectLogoutLogin:
                _wizardBody.Children.Add(MakeMutedText($"Seleziona l'account {displayName} da scollegare:"));
                if (state.LogoutLogins is not null)
                {
                    foreach (var entry in state.LogoutLogins)
                    {
                        var btn = MakePrimaryButton($"Scollega {entry.Label}");
                        var id = entry.Id;
                        btn.Click += async (_, _) => await _viewModel.SendSourceWizardCommandAsync($"logout {id}");
                        _wizardBody.Children.Add(btn);
                    }
                }
                break;

            case SourceWizardStepKind.ChoosingMethod:
                _wizardBody.Children.Add(MakeMutedText($"Scegli come collegare il tuo account {displayName}:"));
                if (SourceWizardParser.SupportsQrAndPhone(state.Network))
                {
                    var qrBtn = MakePrimaryButton("Inquadra codice QR (Consigliato)");
                    qrBtn.Click += async (_, _) => await _viewModel.SendSourceWizardCommandAsync("login qr");
                    _wizardBody.Children.Add(qrBtn);

                    var phoneBtn = MakeSecondaryButton("Collega con numero di telefono");
                    phoneBtn.Click += async (_, _) => await _viewModel.SendSourceWizardCommandAsync("login phone");
                    _wizardBody.Children.Add(phoneBtn);

                    if (state.Network == BridgeNetwork.Telegram)
                    {
                        var hintStack = new StackPanel { Spacing = 6 };
                        hintStack.Children.Add(new TextBlock
                        {
                            Text = "Se il bridge Telegram non risponde, crea la tua app gratuita una sola volta:\n" +
                                   "1. Apri my.telegram.org/apps nel browser.\n" +
                                   "2. Accedi col tuo numero Telegram (es. +39...) e conferma col codice ricevuto in Telegram.\n" +
                                   "3. Clicca \"API development tools\".\n" +
                                   "4. Compila App title (es. Confluo), Short name (es. confluo), Platform: Desktop e premi \"Create application\" (se compare ERROR disattiva VPN/ad-blocker).\n" +
                                   "5. Inserisci api_id e api_hash nel server (Docker o add-on Home Assistant) e riavvia il bridge.",
                            FontSize = 12,
                            TextWrapping = TextWrapping.Wrap,
                            Foreground = (Brush)Application.Current.Resources["ConfluoTextSecondaryBrush"],
                        });
                        hintStack.Children.Add(new HyperlinkButton
                        {
                            Content = "Apri my.telegram.org/apps",
                            NavigateUri = new Uri("https://my.telegram.org/apps"),
                            Padding = new Thickness(0),
                        });
                        _wizardBody.Children.Add(new Expander
                        {
                            Header = "Prerequisito sul server: api_id e api_hash Telegram",
                            Content = hintStack,
                            HorizontalAlignment = HorizontalAlignment.Stretch,
                            HorizontalContentAlignment = HorizontalAlignment.Stretch,
                        });
                    }
                }
                else if (state.Network == BridgeNetwork.Instagram)
                {
                    var credBtn = MakePrimaryButton("Accedi con email e password");
                    credBtn.Click += async (_, _) => await _viewModel.SendSourceWizardCommandAsync("login android");
                    _wizardBody.Children.Add(credBtn);

                    var altBtn = MakeSecondaryButton("Altri metodi di accesso");
                    altBtn.Click += async (_, _) => await _viewModel.SendSourceWizardCommandAsync("login");
                    _wizardBody.Children.Add(altBtn);
                }
                else
                {
                    var startBtn = MakePrimaryButton($"Collega {displayName}");
                    startBtn.Click += async (_, _) => await _viewModel.SendSourceWizardCommandAsync("login");
                    _wizardBody.Children.Add(startBtn);
                }
                break;

            case SourceWizardStepKind.Connecting:
            case SourceWizardStepKind.WaitingReply:
                _wizardBody.Children.Add(new ProgressRing
                {
                    IsActive = true,
                    Width = 36,
                    Height = 36,
                    HorizontalAlignment = HorizontalAlignment.Center,
                });
                _wizardBody.Children.Add(new TextBlock
                {
                    Text = state.Step == SourceWizardStepKind.Connecting
                        ? $"Preparazione collegamento con {displayName}..."
                        : $"Connessione con {displayName} in corso...",
                    FontSize = 13,
                    HorizontalAlignment = HorizontalAlignment.Center,
                    Foreground = (Brush)Application.Current.Resources["ConfluoTextSecondaryBrush"],
                });
                break;

            case SourceWizardStepKind.ShowingQr:
                RenderQrStep(state, displayName);
                break;

            case SourceWizardStepKind.Prompt when state.Prompt is not null:
                RenderPromptStep(state, state.Prompt, displayName);
                break;

            case SourceWizardStepKind.Success:
                _wizardBody.Children.Add(new TextBlock
                {
                    Text = $"{displayName} collegato!",
                    FontSize = 18,
                    FontWeight = FontWeights.Bold,
                    HorizontalAlignment = HorizontalAlignment.Center,
                    Foreground = (Brush)Application.Current.Resources["ConfluoSuccessBrush"],
                });
                if (!string.IsNullOrEmpty(state.AccountLabel))
                {
                    _wizardBody.Children.Add(new TextBlock
                    {
                        Text = $"Account: {state.AccountLabel}",
                        FontSize = 13,
                        HorizontalAlignment = HorizontalAlignment.Center,
                        Foreground = (Brush)Application.Current.Resources["ConfluoTextPrimaryBrush"],
                    });
                }
                _wizardBody.Children.Add(MakeMutedText("Le tue chat appariranno nella Inbox nei prossimi istanti."));
                break;

            case SourceWizardStepKind.DisconnectSuccess:
                _wizardBody.Children.Add(new TextBlock
                {
                    Text = $"{displayName} scollegato!",
                    FontSize = 18,
                    FontWeight = FontWeights.Bold,
                    HorizontalAlignment = HorizontalAlignment.Center,
                    Foreground = (Brush)Application.Current.Resources["ConfluoSuccessBrush"],
                });
                _wizardBody.Children.Add(MakeMutedText("Puoi ricollegare il tuo account in qualsiasi momento da questa schermata."));
                break;

            case SourceWizardStepKind.Error:
                _wizardBody.Children.Add(new TextBlock
                {
                    Text = state.ErrorMessage ?? $"Errore durante il collegamento con {displayName}. Riprova.",
                    FontSize = 13,
                    TextWrapping = TextWrapping.Wrap,
                    Foreground = (Brush)Application.Current.Resources["ConfluoErrorBrush"],
                });
                var retryBtn = MakePrimaryButton("Riprova");
                retryBtn.Click += async (_, _) => await _viewModel.RetrySourceWizardAsync();
                _wizardBody.Children.Add(retryBtn);
                break;
        }
    }

    private void RenderManageConnected(SourceWizardState state, string displayName)
    {
        if (_wizardBody is null || _viewModel is null) return;

        _wizardBody.Children.Add(MakeMutedText($"{displayName} è collegato e sincronizza le tue chat in Confluo."));

        if (!_confirmDisconnect)
        {
            var syncBtn = MakeSecondaryButton(_syncSent ? "Sincronizzazione avviata" : "Sincronizza chat");
            syncBtn.IsEnabled = !_syncSent;
            syncBtn.Click += async (_, _) =>
            {
                _syncSent = true;
                RenderWizardBody(state);
                await _viewModel.SendSourceBackgroundSyncAsync();
            };
            _wizardBody.Children.Add(syncBtn);

            var relinkBtn = MakeSecondaryButton("Aggiungi o ricollega account");
            relinkBtn.Click += async (_, _) => await _viewModel.SwitchSourceWizardToLinkAsync();
            _wizardBody.Children.Add(relinkBtn);

            var discBtn = new Button
            {
                Content = "Scollega account",
                HorizontalAlignment = HorizontalAlignment.Stretch,
                Background = (Brush)Application.Current.Resources["ConfluoErrorBrush"],
                Foreground = new SolidColorBrush(Colors.White),
                CornerRadius = new CornerRadius(10),
                Padding = new Thickness(12, 8, 12, 8),
            };
            discBtn.Click += (_, _) =>
            {
                _confirmDisconnect = true;
                RenderWizardBody(state);
            };
            _wizardBody.Children.Add(discBtn);
        }
        else
        {
            _wizardBody.Children.Add(MakeMutedText(
                $"Vuoi davvero scollegare {displayName}? Non riceverai più nuovi messaggi finché non lo ricolleghi."));

            var row = new Grid { ColumnSpacing = 10 };
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });

            var cancelBtn = MakeSecondaryButton("Annulla");
            cancelBtn.Click += (_, _) =>
            {
                _confirmDisconnect = false;
                RenderWizardBody(state);
            };
            Grid.SetColumn(cancelBtn, 0);
            row.Children.Add(cancelBtn);

            var confirmBtn = new Button
            {
                Content = "Conferma",
                HorizontalAlignment = HorizontalAlignment.Stretch,
                Background = (Brush)Application.Current.Resources["ConfluoErrorBrush"],
                Foreground = new SolidColorBrush(Colors.White),
                CornerRadius = new CornerRadius(10),
                Padding = new Thickness(12, 8, 12, 8),
            };
            confirmBtn.Click += async (_, _) => await _viewModel.SendSourceWizardCommandAsync("logout");
            Grid.SetColumn(confirmBtn, 1);
            row.Children.Add(confirmBtn);

            _wizardBody.Children.Add(row);
        }
    }

    private void RenderQrStep(SourceWizardState state, string displayName)
    {
        if (_wizardBody is null || _viewModel is null) return;

        if (state.QrImageBytes is { Length: > 0 } qrBytes)
        {
            var image = new Image { Width = 220, Height = 220 };
            var frame = new Border
            {
                Background = new SolidColorBrush(Colors.White),
                CornerRadius = new CornerRadius(14),
                Padding = new Thickness(12),
                HorizontalAlignment = HorizontalAlignment.Center,
                Child = image,
            };
            _wizardBody.Children.Add(frame);
            _ = LoadImageBytesAsync(image, qrBytes);
        }

        _wizardBody.Children.Add(MakeMutedText($"Apri {displayName} sul telefono e inquadra questo codice QR."));

        var row = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 10, HorizontalAlignment = HorizontalAlignment.Center };
        var regenBtn = MakeSecondaryButton("Nuovo QR");
        regenBtn.HorizontalAlignment = HorizontalAlignment.Center;
        regenBtn.Click += async (_, _) => await _viewModel.SendSourceWizardCommandAsync("login qr");
        row.Children.Add(regenBtn);

        if (SourceWizardParser.SupportsQrAndPhone(state.Network))
        {
            var phoneBtn = MakeSecondaryButton("Usa numero di telefono");
            phoneBtn.HorizontalAlignment = HorizontalAlignment.Center;
            phoneBtn.Click += async (_, _) => await _viewModel.SendSourceWizardCommandAsync("login phone");
            row.Children.Add(phoneBtn);
        }

        _wizardBody.Children.Add(row);
    }

    private void RenderPromptStep(SourceWizardState state, SourceWizardPrompt prompt, string displayName)
    {
        if (_wizardBody is null || _viewModel is null) return;

        switch (prompt.Kind)
        {
            case SourceWizardPromptKind.PairingCode when !string.IsNullOrEmpty(prompt.Code):
                var codeText = new TextBlock
                {
                    Text = prompt.Code,
                    FontSize = 24,
                    FontWeight = FontWeights.Bold,
                    HorizontalAlignment = HorizontalAlignment.Center,
                    IsTextSelectionEnabled = true,
                    Foreground = (Brush)Application.Current.Resources["ConfluoTextPrimaryBrush"],
                };
                _wizardBody.Children.Add(codeText);

                var copyBtn = MakePrimaryButton("Copia codice");
                copyBtn.Click += (_, _) =>
                {
                    var pkg = new DataPackage();
                    pkg.SetText(prompt.Code);
                    Clipboard.SetContent(pkg);
                    copyBtn.Content = "Codice copiato";
                };
                _wizardBody.Children.Add(copyBtn);
                _wizardBody.Children.Add(MakeMutedText(prompt.Instruction));
                _wizardBody.Children.Add(MakeMutedText($"In attesa di conferma da {displayName}..."));
                break;

            case SourceWizardPromptKind.PhoneInput:
                _wizardBody.Children.Add(MakeMutedText(prompt.Instruction));
                var phoneRow = new Grid { ColumnSpacing = 8 };
                phoneRow.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
                phoneRow.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });

                var combo = new ComboBox
                {
                    ItemsSource = CountryDialPrefix.Common.Select(c => $"{c.Iso} {c.DialCode}").ToList(),
                    SelectedIndex = 0,
                    Width = 110,
                };
                Grid.SetColumn(combo, 0);
                phoneRow.Children.Add(combo);

                var phoneBox = new TextBox { PlaceholderText = "Numero di telefono" };
                Grid.SetColumn(phoneBox, 1);
                phoneRow.Children.Add(phoneBox);
                _wizardBody.Children.Add(phoneRow);

                async Task SubmitPhone()
                {
                    var idx = Math.Clamp(combo.SelectedIndex, 0, CountryDialPrefix.Common.Count - 1);
                    var composed = SourceWizardParser.ComposePhoneNumber(CountryDialPrefix.Common[idx].DialCode, phoneBox.Text ?? string.Empty);
                    if (!string.IsNullOrEmpty(composed))
                    {
                        await _viewModel.SendSourceWizardCommandAsync(composed);
                    }
                }

                phoneBox.KeyDown += async (_, e) =>
                {
                    if (e.Key == VirtualKey.Enter) await SubmitPhone();
                };

                var phoneSubmit = MakePrimaryButton("Continua");
                phoneSubmit.Click += async (_, _) => await SubmitPhone();
                _wizardBody.Children.Add(phoneSubmit);
                break;

            case SourceWizardPromptKind.Password:
                _wizardBody.Children.Add(MakeMutedText(prompt.Instruction));
                var pwdBox = new PasswordBox { PlaceholderText = prompt.FieldLabel };
                _wizardBody.Children.Add(pwdBox);

                async Task SubmitPwd()
                {
                    var val = pwdBox.Password?.Trim() ?? string.Empty;
                    if (!string.IsNullOrEmpty(val))
                    {
                        await _viewModel.SendSourceWizardCommandAsync(val);
                    }
                }

                pwdBox.KeyDown += async (_, e) =>
                {
                    if (e.Key == VirtualKey.Enter) await SubmitPwd();
                };
                var pwdBtn = MakePrimaryButton("Accedi");
                pwdBtn.Click += async (_, _) => await SubmitPwd();
                _wizardBody.Children.Add(pwdBtn);
                break;

            case SourceWizardPromptKind.BrowserFallbackChoice:
                _wizardBody.Children.Add(MakeMutedText($"Scegli come continuare l'accesso a {displayName}:"));
                var b1 = MakePrimaryButton("Continua nel browser");
                b1.Click += async (_, _) => await _viewModel.SendSourceWizardCommandAsync("Continue in browser");
                _wizardBody.Children.Add(b1);

                var b2 = MakeSecondaryButton("Riprova con email e password");
                b2.Click += async (_, _) => await _viewModel.SendSourceWizardCommandAsync("Try email and password again");
                _wizardBody.Children.Add(b2);
                break;

            case SourceWizardPromptKind.MessengerFlowChoice when prompt.Options is not null:
                _wizardBody.Children.Add(MakeMutedText("Scegli il tipo di account con cui accedere:"));
                foreach (var flow in prompt.Options)
                {
                    var label = flow.Equals("facebook", StringComparison.OrdinalIgnoreCase) ? "Facebook" : "Messenger";
                    var fBtn = MakePrimaryButton($"Continua con {label}");
                    var flowOwned = flow;
                    fBtn.Click += async (_, _) => await _viewModel.SendSourceWizardCommandAsync($"login {flowOwned}");
                    _wizardBody.Children.Add(fBtn);
                }
                break;

            case SourceWizardPromptKind.WebLogin:
                _wizardBody.Children.Add(MakeMutedText(
                    $"Accedi al tuo account {displayName} nella finestra protetta. Il collegamento si completerà automaticamente."));
                var loginUrl = prompt.AuthorizeUrl
                    ?? (state.Network == BridgeNetwork.Messenger && prompt.PreferMessengerDomain
                        ? "https://www.messenger.com/login"
                        : state.Network.GetInfo().WebViewLoginUrl);

                if (!string.IsNullOrEmpty(loginUrl))
                {
                    var webBtn = MakePrimaryButton($"Accedi a {displayName}");
                    webBtn.Click += async (_, _) => await OpenWebLoginAsync(state.Network, loginUrl);
                    _wizardBody.Children.Add(webBtn);
                }
                break;

            default:
                _wizardBody.Children.Add(MakeMutedText(prompt.Instruction));
                var textBox = new TextBox { PlaceholderText = prompt.FieldLabel };
                _wizardBody.Children.Add(textBox);

                async Task SubmitText()
                {
                    var val = textBox.Text?.Trim() ?? string.Empty;
                    if (!string.IsNullOrEmpty(val))
                    {
                        await _viewModel.SendSourceWizardCommandAsync(val);
                    }
                }

                textBox.KeyDown += async (_, e) =>
                {
                    if (e.Key == VirtualKey.Enter) await SubmitText();
                };
                var btnLabel = prompt.Kind == SourceWizardPromptKind.VerificationCode ? "Verifica" : "Continua";
                var submitBtn = MakePrimaryButton(btnLabel);
                submitBtn.Click += async (_, _) => await SubmitText();
                _wizardBody.Children.Add(submitBtn);
                break;
        }
    }

    private async Task OpenWebLoginAsync(BridgeNetwork network, string url)
    {
        if (_viewModel is null || _webViewOpen)
        {
            return;
        }

        _webViewOpen = true;
        _wizardDialog?.Hide();
        try
        {
            var webDialog = new BridgeWebViewDialog(network, url)
            {
                XamlRoot = XamlRoot,
            };
            await webDialog.ShowAsync();
            if (!string.IsNullOrEmpty(webDialog.CapturedPayload))
            {
                await _viewModel.SendSourceWizardCommandAsync(webDialog.CapturedPayload);
            }
        }
        finally
        {
            _webViewOpen = false;
            if (_viewModel.ActiveSourceWizard is { } active)
            {
                _wizardDialog = null;
                _wizardBody = null;
                ViewModel_SourceWizardChanged(active);
            }
        }
    }

    private static async Task LoadImageBytesAsync(Image image, byte[] bytes)
    {
        using var stream = new InMemoryRandomAccessStream();
        await stream.WriteAsync(bytes.AsBuffer());
        stream.Seek(0);
        var bmp = new BitmapImage();
        await bmp.SetSourceAsync(stream);
        image.Source = bmp;
    }

    private static TextBlock MakeMutedText(string text) => new()
    {
        Text = text,
        FontSize = 13,
        TextWrapping = TextWrapping.Wrap,
        Foreground = (Brush)Application.Current.Resources["ConfluoTextSecondaryBrush"],
    };

    private static Button MakePrimaryButton(string label) => new()
    {
        Content = label,
        Style = (Style)Application.Current.Resources["ConfluoPrimaryButtonStyle"],
        HorizontalAlignment = HorizontalAlignment.Stretch,
        Padding = new Thickness(12, 8, 12, 8),
    };

    private static bool IsLocalHomeserver(string? homeserverUrl)
    {
        if (string.IsNullOrWhiteSpace(homeserverUrl) || !Uri.TryCreate(homeserverUrl.Trim(), UriKind.Absolute, out var uri))
        {
            return false;
        }
        return uri.IsLoopback
            || string.Equals(uri.Host, "localhost", StringComparison.OrdinalIgnoreCase);
    }

    private static Button MakeSecondaryButton(string label) => new()
    {
        Content = label,
        HorizontalAlignment = HorizontalAlignment.Stretch,
        CornerRadius = new CornerRadius(10),
        Padding = new Thickness(12, 8, 12, 8),
    };
}
