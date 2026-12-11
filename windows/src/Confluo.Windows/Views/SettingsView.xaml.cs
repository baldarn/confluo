using System.ComponentModel;
using System.Runtime.InteropServices.WindowsRuntime;
using Confluo.Core.Models;
using Confluo.Core.Pairing;
using Confluo.Core.Security;
using Confluo.Core.ViewModels;
using Confluo.Windows.Services;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;
using Windows.ApplicationModel.DataTransfer;
using Windows.Storage.Streams;

namespace Confluo.Windows.Views;

public sealed partial class SettingsView : UserControl
{
    private readonly WindowsSettingsStore _settingsStore = new();
    private ConfluoViewModel? _viewModel;
    private bool _isUpdatingToggles;

    public SettingsView()
    {
        InitializeComponent();
    }

    public void Bind(ConfluoViewModel viewModel)
    {
        if (_viewModel is not null)
        {
            _viewModel.PropertyChanged -= ViewModel_PropertyChanged;
        }

        _viewModel = viewModel;
        _viewModel.PropertyChanged += ViewModel_PropertyChanged;

        var saved = _settingsStore.Load();
        _viewModel.NotificationsEnabled = saved.NotificationsEnabled;
        _viewModel.StartWithWindows = saved.StartWithWindows || WindowsStartupService.IsEnabled();
        _viewModel.ThemeMode = saved.ThemeMode;
        _viewModel.AutoTranscribeAudio = saved.AutoTranscribeAudio;
        _viewModel.SttBaseUrl = saved.SttBaseUrl ?? string.Empty;
        _viewModel.IncognitoGlobal = saved.IncognitoGlobal;
        _viewModel.SetIncognitoRoomIds(saved.IncognitoRoomIds);

        RefreshState();
    }

    private void ViewModel_PropertyChanged(object? sender, PropertyChangedEventArgs e)
    {
        if (e.PropertyName is nameof(ConfluoViewModel.IncognitoRoomIds))
        {
            SaveCurrentSettings();
        }

        if (e.PropertyName is nameof(ConfluoViewModel.CurrentUserId)
            or nameof(ConfluoViewModel.HomeserverUrl)
            or nameof(ConfluoViewModel.DeviceId)
            or nameof(ConfluoViewModel.SyncStatus)
            or nameof(ConfluoViewModel.SyncStatusLabel)
            or nameof(ConfluoViewModel.NotificationsEnabled)
            or nameof(ConfluoViewModel.StartWithWindows)
            or nameof(ConfluoViewModel.ThemeMode)
            or nameof(ConfluoViewModel.AutoTranscribeAudio)
            or nameof(ConfluoViewModel.SttBaseUrl)
            or nameof(ConfluoViewModel.IncognitoGlobal)
            or nameof(ConfluoViewModel.IncognitoRoomIds))
        {
            RefreshState();
        }
    }

    private void RefreshState()
    {
        if (_viewModel is null)
        {
            return;
        }

        UserIdText.Text = string.IsNullOrWhiteSpace(_viewModel.CurrentUserId) ? "—" : _viewModel.CurrentUserId;
        HomeserverText.Text = string.IsNullOrWhiteSpace(_viewModel.HomeserverUrl) ? "—" : _viewModel.HomeserverUrl;
        DeviceIdText.Text = string.IsNullOrWhiteSpace(_viewModel.DeviceId) ? "—" : _viewModel.DeviceId;
        SyncLabelText.Text = _viewModel.SyncStatusLabel;

        SyncDot.Fill = _viewModel.SyncStatus switch
        {
            SyncStatus.Running => (Brush)Application.Current.Resources["ConfluoSuccessBrush"],
            SyncStatus.Connecting => (Brush)Application.Current.Resources["ConfluoWarningBrush"],
            SyncStatus.Offline or SyncStatus.Error => (Brush)Application.Current.Resources["ConfluoErrorBrush"],
            _ => (Brush)Application.Current.Resources["ConfluoTextSecondaryBrush"],
        };

        _isUpdatingToggles = true;
        NotificationsToggle.IsOn = _viewModel.NotificationsEnabled;
        StartupToggle.IsOn = _viewModel.StartWithWindows;
        IncognitoToggle.IsOn = _viewModel.IncognitoGlobal;
        SttAutoTranscribeToggle.IsOn = _viewModel.AutoTranscribeAudio;
        SttBaseUrlBox.Text = _viewModel.SttBaseUrl;
        ThemeModeCombo.SelectedIndex = _viewModel.ThemeMode switch
        {
            ThemeMode.Light => 1,
            ThemeMode.Dark => 2,
            _ => 0,
        };
        _isUpdatingToggles = false;
    }

    private void NotificationsToggle_Toggled(object sender, RoutedEventArgs e)
    {
        if (_isUpdatingToggles || _viewModel is null)
        {
            return;
        }

        _viewModel.NotificationsEnabled = NotificationsToggle.IsOn;
        SaveCurrentSettings();
    }

    private void StartupToggle_Toggled(object sender, RoutedEventArgs e)
    {
        if (_isUpdatingToggles || _viewModel is null)
        {
            return;
        }

        var desired = StartupToggle.IsOn;
        var ok = WindowsStartupService.SetEnabled(desired);
        _viewModel.StartWithWindows = ok ? desired : WindowsStartupService.IsEnabled();
        SaveCurrentSettings();
    }

    private void SttAutoTranscribeToggle_Toggled(object sender, RoutedEventArgs e)
    {
        if (_isUpdatingToggles || _viewModel is null)
        {
            return;
        }

        _viewModel.AutoTranscribeAudio = SttAutoTranscribeToggle.IsOn;
        SaveCurrentSettings();
    }

    private void SaveSttUrl_Click(object sender, RoutedEventArgs e)
    {
        if (_viewModel is null)
        {
            return;
        }

        _viewModel.SttBaseUrl = SttBaseUrlBox.Text.Trim();
        SaveCurrentSettings();
    }

    private void IncognitoToggle_Toggled(object sender, RoutedEventArgs e)
    {
        if (_isUpdatingToggles || _viewModel is null)
        {
            return;
        }

        _viewModel.IncognitoGlobal = IncognitoToggle.IsOn;
        SaveCurrentSettings();
    }

    private void SaveCurrentSettings()
    {
        if (_viewModel is null)
        {
            return;
        }

        var current = _settingsStore.Load();
        _settingsStore.Save(current with
        {
            NotificationsEnabled = _viewModel.NotificationsEnabled,
            StartWithWindows = _viewModel.StartWithWindows,
            ThemeMode = _viewModel.ThemeMode,
            AutoTranscribeAudio = _viewModel.AutoTranscribeAudio,
            SttBaseUrl = _viewModel.SttBaseUrl,
            IncognitoGlobal = _viewModel.IncognitoGlobal,
            IncognitoRoomIds = _viewModel.IncognitoRoomIds.ToList(),
        });
    }

    private void ThemeModeCombo_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_isUpdatingToggles || _viewModel is null)
        {
            return;
        }

        var selected = ThemeModeCombo.SelectedIndex switch
        {
            1 => ThemeMode.Light,
            2 => ThemeMode.Dark,
            _ => ThemeMode.System,
        };
        if (_viewModel.ThemeMode != selected)
        {
            _viewModel.ThemeMode = selected;
            SaveCurrentSettings();
        }
    }

    private async void GeneratePairingUri_Click(object sender, RoutedEventArgs e)
    {
        if (_viewModel is null || string.IsNullOrWhiteSpace(_viewModel.HomeserverUrl) || string.IsNullOrWhiteSpace(_viewModel.CurrentUserId))
        {
            PairingInfoBar.Severity = InfoBarSeverity.Warning;
            PairingInfoBar.Title = "Sessione non attiva";
            PairingInfoBar.Message = "Effettua prima l'accesso per generare il QR e il link di pairing.";
            PairingInfoBar.IsOpen = true;
            return;
        }

        try
        {
            var tokenResult = await _viewModel.RequestLoginTokenAsync();
            var ttlSeconds = tokenResult is { } tok
                ? Math.Clamp(tok.ExpiresInMs / 1000L, 60L, 600L)
                : PairingUri.DefaultTtlSeconds;
            var uri = PairingUri.Build(
                _viewModel.HomeserverUrl,
                _viewModel.CurrentUserId,
                loginToken: tokenResult?.Token,
                ttlSeconds: ttlSeconds);
            PairingUriBox.Text = tokenResult is not null
                ? "Accesso diretto senza password attivo (token monouso copiato negli appunti)"
                : uri;
            var pkg = new DataPackage();
            pkg.SetText(uri);
            Clipboard.SetContent(pkg);

            var pngBytes = PairingUri.RenderQrPng(uri);
            using var stream = new InMemoryRandomAccessStream();
            await stream.WriteAsync(pngBytes.AsBuffer());
            stream.Seek(0);
            var bmp = new BitmapImage();
            await bmp.SetSourceAsync(stream);
            PairingQrImage.Source = bmp;
            PairingQrBorder.Visibility = Visibility.Visible;

            PairingInfoBar.Severity = InfoBarSeverity.Success;
            PairingInfoBar.Title = tokenResult is not null
                ? "QR monouso generato (senza password)"
                : "QR generato e link copiato";
            PairingInfoBar.Message = tokenResult is not null
                ? $"Scansiona il QR da Confluo su Android/iOS per accedere senza password (valido {Math.Max(ttlSeconds / 60L, 1L)} min)."
                : "Scansiona il QR da Confluo su Android/iOS (richiederà la password).";
            PairingInfoBar.IsOpen = true;
        }
        catch (Exception ex)
        {
            PairingInfoBar.Severity = InfoBarSeverity.Error;
            PairingInfoBar.Title = "Errore pairing";
            PairingInfoBar.Message = ex.Message;
            PairingInfoBar.IsOpen = true;
        }
    }

    private void SaveRecoveryKey_Click(object sender, RoutedEventArgs e)
    {
        if (_viewModel is null)
        {
            return;
        }

        var normalized = RecoveryKeyValidator.NormalizeAndValidate(RecoveryKeyBox.Password);
        if (normalized is null)
        {
            RecoveryInfoBar.Severity = InfoBarSeverity.Warning;
            RecoveryInfoBar.Title = "Formato non valido";
            RecoveryInfoBar.Message = "Inserisci una Matrix Recovery Key valida (Base58, inizia con Es...).";
            RecoveryInfoBar.IsOpen = true;
            return;
        }

        try
        {
            _settingsStore.SaveRecoveryKey(normalized);
            _viewModel.RecoveryKeyInput = string.Empty;
            RecoveryKeyBox.Password = string.Empty;
            RecoveryInfoBar.Severity = InfoBarSeverity.Success;
            RecoveryInfoBar.Title = "Chiave salvata";
            RecoveryInfoBar.Message = "La Recovery Key è stata validata e cifrata con Windows DPAPI.";
            RecoveryInfoBar.IsOpen = true;
        }
        catch (Exception ex)
        {
            RecoveryInfoBar.Severity = InfoBarSeverity.Error;
            RecoveryInfoBar.Title = "Errore salvataggio";
            RecoveryInfoBar.Message = ex.Message;
            RecoveryInfoBar.IsOpen = true;
        }
    }

    private async void LogoutButton_Click(object sender, RoutedEventArgs e)
    {
        if (_viewModel is null)
        {
            return;
        }

        var dialog = new ContentDialog
        {
            Title = "Disconnetti da Confluo?",
            Content = "Dovrai inserire nuovamente le credenziali Matrix per accedere su questo PC.",
            PrimaryButtonText = "Disconnetti",
            CloseButtonText = "Annulla",
            DefaultButton = ContentDialogButton.Close,
            RequestedTheme = ActualTheme,
            XamlRoot = XamlRoot,
        };

        var result = await dialog.ShowAsync();
        if (result == ContentDialogResult.Primary)
        {
            _settingsStore.ClearRecoveryKey();
            await _viewModel.LogoutAsync();
        }
    }
}
