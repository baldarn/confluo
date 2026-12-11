using System.Runtime.InteropServices.WindowsRuntime;
using Confluo.Core.Pairing;
using Confluo.Core.Setup;
using Confluo.Core.ViewModels;
using Confluo.Windows.Services;
using Microsoft.UI;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;
using Windows.ApplicationModel.DataTransfer;
using Windows.Storage.Streams;
using Windows.System;

namespace Confluo.Windows.Views;

public sealed partial class LoginView : UserControl
{
    private ConfluoViewModel? _viewModel;

    public LoginView()
    {
        InitializeComponent();
    }

    public void Bind(ConfluoViewModel viewModel)
    {
        _viewModel = viewModel;
    }

    private async void LoginButton_Click(object sender, RoutedEventArgs e)
    {
        await SubmitLoginAsync();
    }

    private async void SetupWizardButton_Click(object sender, RoutedEventArgs e)
    {
        var accessCombo = new ComboBox
        {
            Header = "Accesso remoto",
            HorizontalAlignment = HorizontalAlignment.Stretch,
            ItemsSource = new[]
            {
                "Confluo Relay (30 gg gratis, poi €2,99/mese o €29/anno)",
                "Tailscale (gratis, richiede app Tailscale)",
                "Dominio proprio (HTTPS/Caddy)",
            },
            SelectedIndex = 0,
        };
        var targetCombo = new ComboBox
        {
            Header = "Destinazione",
            HorizontalAlignment = HorizontalAlignment.Stretch,
            ItemsSource = new[] { "Questo PC (Docker Desktop)", "Server remoto (SSH)" },
            SelectedIndex = 0,
        };
        var sshBox = new TextBox
        {
            Header = "Host SSH",
            PlaceholderText = "es. user@192.168.1.10",
            Visibility = Visibility.Collapsed,
        };
        var domainBox = new TextBox
        {
            Header = "Dominio / Hostname",
            PlaceholderText = "es. pc-casa.tail1234.ts.net",
            Visibility = Visibility.Collapsed,
        };
        var userBox = new TextBox
        {
            Header = "Username admin",
            Text = "lorenzo",
        };
        var adminPassBox = new PasswordBox
        {
            Header = "Password admin (min. 8 caratteri)",
            PlaceholderText = "Scegli una password",
        };
        var adminConfirmBox = new PasswordBox
        {
            Header = "Conferma password admin",
            PlaceholderText = "Ripeti la password",
        };
        var validationText = new TextBlock
        {
            Foreground = new SolidColorBrush(Colors.Crimson),
            TextWrapping = TextWrapping.Wrap,
            Visibility = Visibility.Collapsed,
        };
        var statusText = new TextBlock
        {
            TextWrapping = TextWrapping.Wrap,
            Text = "Avvia il server base (Synapse + PostgreSQL). I singoli bridge (WhatsApp, Telegram, Signal, ecc.) vengono scaricati automaticamente quando li colleghi dalla schermata Sorgenti.",
        };

        targetCombo.SelectionChanged += (_, _) =>
        {
            sshBox.Visibility = targetCombo.SelectedIndex == 1
                ? Visibility.Visible
                : Visibility.Collapsed;
        };

        accessCombo.SelectionChanged += (_, _) =>
        {
            switch (accessCombo.SelectedIndex)
            {
                case 0:
                    domainBox.Visibility = Visibility.Collapsed;
                    break;
                case 1:
                    domainBox.Header = "Hostname Tailscale";
                    domainBox.PlaceholderText = "es. pc-casa.tail1234.ts.net";
                    domainBox.Visibility = Visibility.Visible;
                    break;
                default:
                    domainBox.Header = "Dominio HTTPS";
                    domainBox.PlaceholderText = "es. matrix.tuodominio.it";
                    domainBox.Visibility = Visibility.Visible;
                    break;
            }
        };

        var panel = new StackPanel { Spacing = 10 };
        panel.Children.Add(targetCombo);
        panel.Children.Add(sshBox);
        panel.Children.Add(accessCombo);
        panel.Children.Add(domainBox);
        panel.Children.Add(userBox);
        panel.Children.Add(adminPassBox);
        panel.Children.Add(adminConfirmBox);
        panel.Children.Add(validationText);
        panel.Children.Add(statusText);

        var dialog = new ContentDialog
        {
            Title = "Configura server Confluo",
            Content = new ScrollViewer
            {
                Content = panel,
                VerticalScrollBarVisibility = ScrollBarVisibility.Auto,
                MaxHeight = 520,
            },
            PrimaryButtonText = "Avvia installazione",
            CloseButtonText = "Annulla",
            DefaultButton = ContentDialogButton.Primary,
            XamlRoot = XamlRoot,
        };

        dialog.PrimaryButtonClick += (_, args) =>
        {
            var err = ValidateSetupInputs(
                isSsh: targetCombo.SelectedIndex == 1,
                sshHost: sshBox.Text,
                adminUser: userBox.Text,
                password: adminPassBox.Password,
                confirmPassword: adminConfirmBox.Password);
            if (err is not null)
            {
                validationText.Text = err;
                validationText.Visibility = Visibility.Visible;
                args.Cancel = true;
            }
            else
            {
                validationText.Visibility = Visibility.Collapsed;
            }
        };

        if (await dialog.ShowAsync() != ContentDialogResult.Primary)
        {
            return;
        }

        var isSsh = targetCombo.SelectedIndex == 1;
        var mode = accessCombo.SelectedIndex switch
        {
            0 => BackendAccessMode.Relay,
            1 => BackendAccessMode.Tailscale,
            _ => BackendAccessMode.Domain,
        };
        string targetValue;
        if (isSsh)
        {
            targetValue = sshBox.Text.Trim();
            if (string.IsNullOrWhiteSpace(targetValue))
            {
                ShowInfoBar(InfoBarSeverity.Error, "Configurazione non valida", "Inserisci l'host SSH (es. user@192.168.1.10).");
                return;
            }
        }
        else
        {
            var located = await Task.Run(BackendSetupRunner.LocateLocalSetupScript);
            if (located is null)
            {
                ShowInfoBar(InfoBarSeverity.Error, "Script backend non trovato", "Impossibile trovare backend/confluo_setup.py accanto all'app o nel repository.");
                return;
            }
            targetValue = located;
        }

        var chosenPassword = adminPassBox.Password;
        var req = new BackendSetupRequest(
            IsSshRemote: isSsh,
            ScriptOrRemoteTarget: targetValue,
            AccessMode: mode,
            Domain: mode == BackendAccessMode.Relay ? string.Empty : domainBox.Text.Trim(),
            AdminUser: userBox.Text.Trim(),
            AdminPassword: chosenPassword,
            Profiles: null);

        ErrorInfoBar.IsOpen = false;
        SetBusy(true, "Configurazione server in corso...");
        BackendSetupEvent? readyEvent = null;
        try
        {
            if (!isSsh)
            {
                LoginButtonText.Text = "Verifica Docker Desktop…";
                var dockerStatus = await BackendSetupRunner.CheckDockerStatusAsync();
                if (dockerStatus != DockerStatus.Ready)
                {
                    var isMissing = dockerStatus == DockerStatus.NotInstalled;
                    var dockerDialog = new ContentDialog
                    {
                        Title = isMissing ? "Docker Desktop non installato" : "Docker Desktop non avviato",
                        Content = new TextBlock
                        {
                            Text = isMissing
                                ? "Per eseguire il server Confluo su questo PC serve Docker Desktop. Vuoi installarlo e avviarlo automaticamente adesso?"
                                : "Docker Desktop è installato ma il demone non è ancora avviato. Vuoi avviarlo automaticamente adesso?",
                            TextWrapping = TextWrapping.Wrap,
                        },
                        PrimaryButtonText = isMissing ? "Installa e avvia Docker" : "Avvia Docker",
                        CloseButtonText = "Annulla",
                        DefaultButton = ContentDialogButton.Primary,
                        XamlRoot = XamlRoot,
                    };
                    if (await dockerDialog.ShowAsync() != ContentDialogResult.Primary)
                    {
                        return;
                    }

                    await BackendSetupRunner.InstallAndStartDockerAsync(msg =>
                        DispatcherQueue.TryEnqueue(() => LoginButtonText.Text = msg));
                }
            }

            await BackendSetupRunner.RunAsync(req, ev =>
            {
                if (ev.Event == "step" && !string.IsNullOrWhiteSpace(ev.Message))
                {
                    var label = ev.Step.HasValue && ev.Total.HasValue
                        ? $"Setup {ev.Step}/{ev.Total}: {ev.Message}"
                        : ev.Message;
                    DispatcherQueue.TryEnqueue(() => LoginButtonText.Text = label);
                }
                else if (ev.Event == "ready" && !string.IsNullOrWhiteSpace(ev.Homeserver))
                {
                    readyEvent = ev;
                    DispatcherQueue.TryEnqueue(() =>
                    {
                        HomeserverBox.Text = ev.Homeserver;
                        if (!string.IsNullOrWhiteSpace(ev.Username))
                        {
                            UsernameBox.Text = ev.Username;
                        }
                        if (!string.IsNullOrWhiteSpace(ev.AdminPassword))
                        {
                            PasswordBox.Password = ev.AdminPassword;
                        }
                        else if (!string.IsNullOrEmpty(chosenPassword))
                        {
                            PasswordBox.Password = chosenPassword;
                        }
                    });
                }
            });

            if (readyEvent is not null)
            {
                var settingsStore = new WindowsSettingsStore();
                var currentSettings = settingsStore.Load();
                settingsStore.Save(currentSettings with
                {
                    BackendIsSsh = isSsh,
                    BackendSshHost = isSsh ? targetValue : string.Empty,
                });
                await ShowSetupReadyDialogAsync(readyEvent);
            }
        }
        catch (Exception ex)
        {
            ShowInfoBar(InfoBarSeverity.Error, "Setup non riuscito", ex.Message);
        }
        finally
        {
            SetBusy(false);
        }
    }

    private async void ResetPasswordButton_Click(object sender, RoutedEventArgs e)
    {
        var settingsStore = new WindowsSettingsStore();
        var savedSettings = settingsStore.Load();

        var introText = new TextBlock
        {
            TextWrapping = TextWrapping.Wrap,
            Text = "Reimposta la password del tuo account Matrix direttamente sul server Confluo (Docker Desktop locale o via SSH).",
        };
        var targetCombo = new ComboBox
        {
            Header = "Server Confluo",
            HorizontalAlignment = HorizontalAlignment.Stretch,
            ItemsSource = new[] { "Questo PC (Docker Desktop)", "Server remoto (SSH)" },
            SelectedIndex = savedSettings.BackendIsSsh ? 1 : 0,
        };
        var sshBox = new TextBox
        {
            Header = "Host SSH",
            PlaceholderText = "es. user@192.168.1.10",
            Text = savedSettings.BackendSshHost ?? string.Empty,
            Visibility = savedSettings.BackendIsSsh ? Visibility.Visible : Visibility.Collapsed,
        };
        var prefilledUser = UsernameBox.Text.Trim();
        var userBox = new TextBox
        {
            Header = "Username o Matrix ID",
            Text = string.IsNullOrEmpty(prefilledUser) ? "lorenzo" : prefilledUser,
        };
        var newPassBox = new PasswordBox
        {
            Header = "Nuova password (min. 8 caratteri)",
            PlaceholderText = "Scegli una nuova password",
        };
        var confirmPassBox = new PasswordBox
        {
            Header = "Conferma nuova password",
            PlaceholderText = "Ripeti la nuova password",
        };
        var validationText = new TextBlock
        {
            Foreground = new SolidColorBrush(Colors.Crimson),
            TextWrapping = TextWrapping.Wrap,
            Visibility = Visibility.Collapsed,
        };

        targetCombo.SelectionChanged += (_, _) =>
        {
            sshBox.Visibility = targetCombo.SelectedIndex == 1
                ? Visibility.Visible
                : Visibility.Collapsed;
        };

        var panel = new StackPanel { Spacing = 10 };
        panel.Children.Add(introText);
        panel.Children.Add(targetCombo);
        panel.Children.Add(sshBox);
        panel.Children.Add(userBox);
        panel.Children.Add(newPassBox);
        panel.Children.Add(confirmPassBox);
        panel.Children.Add(validationText);

        var dialog = new ContentDialog
        {
            Title = "Reimposta password sul server",
            Content = new ScrollViewer
            {
                Content = panel,
                VerticalScrollBarVisibility = ScrollBarVisibility.Auto,
                MaxHeight = 520,
            },
            PrimaryButtonText = "Reimposta password",
            CloseButtonText = "Annulla",
            DefaultButton = ContentDialogButton.Primary,
            XamlRoot = XamlRoot,
        };

        dialog.PrimaryButtonClick += (_, args) =>
        {
            var err = ValidateSetupInputs(
                isSsh: targetCombo.SelectedIndex == 1,
                sshHost: sshBox.Text,
                adminUser: userBox.Text,
                password: newPassBox.Password,
                confirmPassword: confirmPassBox.Password);
            if (err is not null)
            {
                validationText.Text = err;
                validationText.Visibility = Visibility.Visible;
                args.Cancel = true;
            }
            else
            {
                validationText.Visibility = Visibility.Collapsed;
            }
        };

        if (await dialog.ShowAsync() != ContentDialogResult.Primary)
        {
            return;
        }

        var isSsh = targetCombo.SelectedIndex == 1;
        string targetValue;
        if (isSsh)
        {
            targetValue = sshBox.Text.Trim();
        }
        else
        {
            var located = await Task.Run(BackendSetupRunner.LocateLocalSetupScript);
            if (located is null)
            {
                ShowInfoBar(
                    InfoBarSeverity.Error,
                    "Script backend non trovato",
                    "Impossibile trovare backend/confluo_setup.py accanto all'app o nel repository.");
                return;
            }
            targetValue = located;
        }

        var username = userBox.Text.Trim();
        var newPassword = newPassBox.Password;

        ErrorInfoBar.IsOpen = false;
        SetBusy(true, "Aggiornamento password sul server…");
        BackendSetupEvent? readyEvent = null;
        try
        {
            if (!isSsh)
            {
                var dockerStatus = await BackendSetupRunner.CheckDockerStatusAsync();
                if (dockerStatus != DockerStatus.Ready)
                {
                    throw new InvalidOperationException(
                        dockerStatus == DockerStatus.NotInstalled
                            ? "Docker Desktop non è installato su questo PC."
                            : "Docker Desktop non è avviato. Avvialo e riprova.");
                }
            }

            await BackendSetupRunner.ResetPasswordAsync(
                isSsh,
                targetValue,
                username,
                newPassword,
                ev =>
                {
                    if (ev.Event == "step" && !string.IsNullOrWhiteSpace(ev.Message))
                    {
                        var label = ev.Step.HasValue && ev.Total.HasValue
                            ? $"Reset {ev.Step}/{ev.Total}: {ev.Message}"
                            : ev.Message;
                        DispatcherQueue.TryEnqueue(() => LoginButtonText.Text = label);
                    }
                    else if (ev.Event == "ready")
                    {
                        readyEvent = ev;
                        DispatcherQueue.TryEnqueue(() =>
                        {
                            if (!string.IsNullOrWhiteSpace(ev.Homeserver))
                            {
                                HomeserverBox.Text = ev.Homeserver;
                            }
                            if (!string.IsNullOrWhiteSpace(ev.Username))
                            {
                                UsernameBox.Text = ev.Username;
                            }
                            PasswordBox.Password = newPassword;
                        });
                    }
                });

            if (readyEvent is not null)
            {
                settingsStore.Save(savedSettings with
                {
                    BackendIsSsh = isSsh,
                    BackendSshHost = isSsh ? targetValue : string.Empty,
                });
                ShowInfoBar(
                    InfoBarSeverity.Success,
                    "Password aggiornata",
                    "La nuova password è stata impostata sul server e compilata qui sotto. Premi \"Accedi a Confluo\" per entrare.");
            }
        }
        catch (Exception ex)
        {
            ShowInfoBar(InfoBarSeverity.Error, "Reset password non riuscito", ex.Message);
        }
        finally
        {
            SetBusy(false);
        }
    }

    private static string? ValidateSetupInputs(
        bool isSsh,
        string? sshHost,
        string? adminUser,
        string? password,
        string? confirmPassword)
    {
        if (isSsh && string.IsNullOrWhiteSpace(sshHost))
        {
            return "Inserisci l'host SSH (es. user@192.168.1.10).";
        }
        if (string.IsNullOrWhiteSpace(adminUser))
        {
            return "Inserisci lo username dell'account.";
        }
        return BackendSetupRunner.ValidateAdminPassword(password, confirmPassword);
    }

    private void ShowInfoBar(InfoBarSeverity severity, string title, string message)
    {
        ErrorInfoBar.Severity = severity;
        ErrorInfoBar.Title = title;
        ErrorInfoBar.Message = message;
        ErrorInfoBar.IsOpen = true;
    }

    private void SetBusy(bool busy, string? buttonText = null)
    {
        LoginButton.IsEnabled = !busy;
        SetupWizardButton.IsEnabled = !busy;
        ResetPasswordButton.IsEnabled = !busy;
        LoginProgress.IsActive = busy;
        LoginProgress.Visibility = busy ? Visibility.Visible : Visibility.Collapsed;
        LoginButtonText.Text = busy ? (buttonText ?? "Attendere...") : "Accedi a Confluo";
    }

    private async Task ShowSetupReadyDialogAsync(BackendSetupEvent ready)
    {
        var infoPanel = new StackPanel { Spacing = 8 };
        infoPanel.Children.Add(new TextBlock
        {
            Text = "Il server Confluo è pronto e i campi di accesso sono stati precompilati.",
            TextWrapping = TextWrapping.Wrap,
        });
        infoPanel.Children.Add(new TextBlock
        {
            Text = $"Homeserver: {ready.Homeserver}",
            IsTextSelectionEnabled = true,
            TextWrapping = TextWrapping.Wrap,
        });
        if (!string.IsNullOrWhiteSpace(ready.RelayTrialExpires))
        {
            infoPanel.Children.Add(new TextBlock
            {
                Text = $"Prova Confluo Relay attiva fino al: {ready.RelayTrialExpires}",
                TextWrapping = TextWrapping.Wrap,
            });
        }
        if (!string.IsNullOrWhiteSpace(ready.PairingUri))
        {
            try
            {
                var pngBytes = PairingUri.RenderQrPng(ready.PairingUri);
                using var stream = new InMemoryRandomAccessStream();
                await stream.WriteAsync(pngBytes.AsBuffer());
                stream.Seek(0);
                var bmp = new BitmapImage();
                await bmp.SetSourceAsync(stream);
                infoPanel.Children.Add(new Border
                {
                    HorizontalAlignment = HorizontalAlignment.Center,
                    Background = new SolidColorBrush(Colors.White),
                    CornerRadius = new CornerRadius(12),
                    Padding = new Thickness(10),
                    Child = new Image
                    {
                        Source = bmp,
                        Width = 180,
                        Height = 180,
                        Stretch = Stretch.Uniform,
                    },
                });
            }
            catch
            {
                // Fallback to text box below if QR rendering fails.
            }

            infoPanel.Children.Add(new TextBox
            {
                Header = "Link di pairing mobile (valido 5 minuti)",
                Text = ready.PairingUri,
                IsReadOnly = true,
            });
        }

        var summaryDialog = new ContentDialog
        {
            Title = "Server Confluo configurato",
            Content = infoPanel,
            PrimaryButtonText = !string.IsNullOrWhiteSpace(ready.PairingUri) ? "Copia link pairing" : "OK",
            CloseButtonText = !string.IsNullOrWhiteSpace(ready.PairingUri) ? "Chiudi" : string.Empty,
            DefaultButton = ContentDialogButton.Primary,
            XamlRoot = XamlRoot,
        };

        var result = await summaryDialog.ShowAsync();
        if (result == ContentDialogResult.Primary && !string.IsNullOrWhiteSpace(ready.PairingUri))
        {
            var pkg = new DataPackage();
            pkg.SetText(ready.PairingUri);
            Clipboard.SetContent(pkg);
        }
    }

    private async void Input_KeyDown(object sender, KeyRoutedEventArgs e)
    {
        if (e.Key == VirtualKey.Enter)
        {
            e.Handled = true;
            await SubmitLoginAsync();
        }
    }

    private async Task SubmitLoginAsync()
    {
        if (_viewModel is null)
        {
            return;
        }

        ErrorInfoBar.IsOpen = false;
        SetBusy(true, "Accesso in corso...");

        try
        {
            var ok = await _viewModel.LoginAsync(
                HomeserverBox.Text,
                UsernameBox.Text,
                PasswordBox.Password);

            if (!ok)
            {
                ShowInfoBar(
                    InfoBarSeverity.Error,
                    "Accesso non riuscito",
                    _viewModel.ErrorMessage ?? "Credenziali non valide o server irraggiungibile.");
            }
            else
            {
                PasswordBox.Password = string.Empty;
            }
        }
        finally
        {
            SetBusy(false);
        }
    }
}
