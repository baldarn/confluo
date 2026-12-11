use std::cell::RefCell;
use std::rc::Rc;

use confluo_core::models::filter_and_sort_rooms;
use confluo_core::{
    resolve_stt_base_url, BridgeNetwork, ChatMessage, ChatRoomSummary, InboxTab, MatrixSession,
    MessageKind, SessionCredentials, SyncStatus, UserSearchHit,
};
use gtk4::gdk;
use gtk4::gio;
use gtk4::prelude::*;
use libadwaita as adw;
use libadwaita::prelude::*;

use crate::secret_store::SecretStore;
use crate::state::{AppContext, ComposerMode, PendingAttachment, UiEvent};
use crate::ui::bridges::BridgesView;
use crate::ui::login::LoginView;
use crate::ui::settings::SettingsView;
use crate::ui::{
    build_avatar_with_network, build_logo_image, build_network_pill, format_timestamp_ms,
};

const QUICK_BOT_COMMANDS: &[&str] = &["help", "login", "login-qr", "list-logins", "ping"];

pub struct MainWindow {
    pub window: adw::ApplicationWindow,
    toast_overlay: adw::ToastOverlay,
    root_stack: gtk4::Stack,
    login_view: LoginView,
    bridges_view: BridgesView,
    settings_view: SettingsView,
    section_stack: gtk4::Stack,
    rail_inbox_btn: gtk4::Button,
    rail_bridges_btn: gtk4::Button,
    rail_settings_btn: gtk4::Button,
    inbox_pane: gtk4::Box,
    sync_dot: gtk4::Box,
    room_list: gtk4::ListBox,
    chat_room_title: gtk4::Label,
    chat_room_subtitle: gtk4::Label,
    chat_e2ee_badge: gtk4::Label,
    chat_net_pill_box: gtk4::Box,
    chat_avatar_box: gtk4::Box,
    messages_box: gtk4::Box,
    messages_scroll: gtk4::ScrolledWindow,
    chat_stack: gtk4::Stack,
    bot_commands_bar: gtk4::Box,
    context_banner: gtk4::Box,
    context_banner_label: gtk4::Label,
    attachment_banner: gtk4::Box,
    attachment_preview_box: gtk4::Box,
    attachment_title_label: gtk4::Label,
    attachment_meta_label: gtk4::Label,
    pending_attachment: Rc<RefCell<Option<PendingAttachment>>>,
    composer_view: gtk4::TextView,
    search_results_list: Rc<RefCell<Option<gtk4::ListBox>>>,
    ctx: AppContext,
}

impl MainWindow {
    pub fn build(app: &adw::Application, ctx: AppContext) -> Rc<Self> {
        let window = adw::ApplicationWindow::builder()
            .application(app)
            .title("Confluo")
            .default_width(1220)
            .default_height(800)
            .width_request(520)
            .height_request(480)
            .build();

        {
            let ctx_close = ctx.clone();
            window.connect_close_request(move |win| {
                if ctx_close.data.lock().unwrap().settings.minimize_to_tray {
                    win.set_visible(false);
                    gtk4::glib::Propagation::Stop
                } else {
                    gtk4::glib::Propagation::Proceed
                }
            });
        }

        let toast_overlay = adw::ToastOverlay::new();
        let root_stack = gtk4::Stack::new();
        root_stack.set_transition_type(gtk4::StackTransitionType::Crossfade);
        root_stack.add_css_class("confluo-root");

        // 1. Login page
        let login_view = LoginView::new(ctx.clone());
        root_stack.add_named(&login_view.root, Some("login"));

        // 2. Main workspace (Navigation Rail + Section Stack)
        let workspace_row = gtk4::Box::new(gtk4::Orientation::Horizontal, 0);
        workspace_row.set_hexpand(true);
        workspace_row.set_vexpand(true);

        // --- Navigation Rail ---
        let rail = gtk4::Box::new(gtk4::Orientation::Vertical, 10);
        rail.add_css_class("confluo-rail");
        rail.set_width_request(66);

        let rail_logo = build_logo_image(34);
        rail_logo.set_margin_bottom(10);
        rail.append(&rail_logo);

        let rail_inbox_btn = make_rail_button("mail-unread-symbolic", "Inbox", true);
        let rail_bridges_btn = make_rail_button("network-workgroup-symbolic", "Bridge e Reti", false);
        let rail_settings_btn = make_rail_button("emblem-system-symbolic", "Impostazioni", false);

        rail.append(&rail_inbox_btn);
        rail.append(&rail_bridges_btn);
        rail.append(&rail_settings_btn);

        let rail_spacer = gtk4::Box::new(gtk4::Orientation::Vertical, 0);
        rail_spacer.set_vexpand(true);
        rail.append(&rail_spacer);

        let sync_dot = gtk4::Box::new(gtk4::Orientation::Horizontal, 0);
        sync_dot.add_css_class("confluo-sync-dot");
        sync_dot.add_css_class("offline");
        sync_dot.set_halign(gtk4::Align::Center);
        sync_dot.set_margin_bottom(8);
        sync_dot.set_tooltip_text(Some("Disconnesso"));
        rail.append(&sync_dot);

        workspace_row.append(&rail);

        // --- Section Stack (Inbox+Chat | Bridges | Settings) ---
        let section_stack = gtk4::Stack::new();
        section_stack.set_transition_type(gtk4::StackTransitionType::Crossfade);
        section_stack.set_hexpand(true);
        section_stack.set_vexpand(true);

        // --- Inbox + Chat Split View (resizable & collapsible) ---
        let split_paned = gtk4::Paned::new(gtk4::Orientation::Horizontal);
        split_paned.set_hexpand(true);
        split_paned.set_vexpand(true);
        split_paned.set_wide_handle(false);
        split_paned.set_resize_start_child(false);
        split_paned.set_shrink_start_child(true);
        split_paned.set_resize_end_child(true);
        split_paned.set_shrink_end_child(true);
        split_paned.set_position(280);

        // Inbox Pane
        let inbox_pane = gtk4::Box::new(gtk4::Orientation::Vertical, 10);
        inbox_pane.add_css_class("confluo-inbox-pane");
        inbox_pane.set_width_request(190);
        inbox_pane.set_vexpand(true);

        // Inbox Top Header
        let inbox_top = gtk4::Box::new(gtk4::Orientation::Horizontal, 8);
        inbox_top.set_margin_top(14);
        inbox_top.set_margin_start(14);
        inbox_top.set_margin_end(14);

        let inbox_title = gtk4::Label::new(Some("Inbox"));
        inbox_title.add_css_class("title-2");
        inbox_title.set_hexpand(true);
        inbox_title.set_halign(gtk4::Align::Start);

        let new_chat_btn = gtk4::Button::from_icon_name("list-add-symbolic");
        new_chat_btn.set_tooltip_text(Some("Nuova chat"));
        new_chat_btn.add_css_class("circular");
        new_chat_btn.add_css_class("suggested-action");

        inbox_top.append(&inbox_title);
        inbox_top.append(&new_chat_btn);
        inbox_pane.append(&inbox_top);

        // Search entry (Ctrl+K)
        let search_entry = gtk4::SearchEntry::new();
        search_entry.set_placeholder_text(Some("Cerca… (Ctrl+K)"));
        search_entry.set_width_chars(10);
        search_entry.add_css_class("confluo-search-entry");
        search_entry.set_margin_start(12);
        search_entry.set_margin_end(12);
        inbox_pane.append(&search_entry);

        // Segmented Tabs (Inbox | Non lette | Archivio)
        let seg_box = gtk4::Box::new(gtk4::Orientation::Horizontal, 4);
        seg_box.add_css_class("confluo-seg-box");
        seg_box.set_homogeneous(true);
        seg_box.set_margin_start(12);
        seg_box.set_margin_end(12);

        let tab_inbox_btn = make_seg_button(InboxTab::Inbox.label(), true);
        let tab_unread_btn = make_seg_button(InboxTab::Unread.label(), false);
        let tab_archive_btn = make_seg_button(InboxTab::Archive.label(), false);
        seg_box.append(&tab_inbox_btn);
        seg_box.append(&tab_unread_btn);
        seg_box.append(&tab_archive_btn);
        inbox_pane.append(&seg_box);

        // Horizontal scrollable network filter chips (no ugly overlay scrollbar)
        let chips_scroll = gtk4::ScrolledWindow::builder()
            .hscrollbar_policy(gtk4::PolicyType::External)
            .vscrollbar_policy(gtk4::PolicyType::Never)
            .propagate_natural_height(true)
            .build();
        chips_scroll.set_margin_start(12);
        chips_scroll.set_margin_end(12);
        {
            let scroll_ctrl =
                gtk4::EventControllerScroll::new(gtk4::EventControllerScrollFlags::VERTICAL);
            let hadj = chips_scroll.hadjustment();
            scroll_ctrl.connect_scroll(move |_ctrl, _dx, dy| {
                let step = dy * 48.0;
                let max = (hadj.upper() - hadj.page_size()).max(0.0);
                let next = (hadj.value() + step).clamp(0.0, max);
                hadj.set_value(next);
                gtk4::glib::Propagation::Stop
            });
            chips_scroll.add_controller(scroll_ctrl);
        }

        let chips_box = gtk4::Box::new(gtk4::Orientation::Horizontal, 6);
        chips_box.set_margin_top(2);
        chips_box.set_margin_bottom(2);
        let mut chip_buttons: Vec<(Option<BridgeNetwork>, gtk4::Button)> = Vec::new();

        let all_chip = make_filter_chip(None, true);
        chips_box.append(&all_chip);
        chip_buttons.push((None, all_chip));

        let featured_networks = [
            BridgeNetwork::WhatsApp,
            BridgeNetwork::Telegram,
            BridgeNetwork::Signal,
            BridgeNetwork::Instagram,
            BridgeNetwork::Messenger,
            BridgeNetwork::Discord,
            BridgeNetwork::Slack,
            BridgeNetwork::LinkedIn,
            BridgeNetwork::Subito,
            BridgeNetwork::Vinted,
            BridgeNetwork::Ebay,
            BridgeNetwork::Airbnb,
            BridgeNetwork::Wallapop,
            BridgeNetwork::Claude,
            BridgeNetwork::ChatGpt,
            BridgeNetwork::Matrix,
        ];
        for net in featured_networks {
            let btn = make_filter_chip(Some(net), false);
            chips_box.append(&btn);
            chip_buttons.push((Some(net), btn));
        }
        chips_scroll.set_child(Some(&chips_box));
        inbox_pane.append(&chips_scroll);

        // Conversation List
        let room_list = gtk4::ListBox::new();
        room_list.add_css_class("confluo-room-list");
        room_list.set_selection_mode(gtk4::SelectionMode::Single);

        let rooms_scroll = gtk4::ScrolledWindow::builder()
            .hscrollbar_policy(gtk4::PolicyType::Never)
            .vexpand(true)
            .build();
        rooms_scroll.set_child(Some(&room_list));
        inbox_pane.append(&rooms_scroll);

        split_paned.set_start_child(Some(&inbox_pane));

        // --- Chat Pane ---
        let chat_stack = gtk4::Stack::new();
        chat_stack.add_css_class("confluo-chat-pane");
        chat_stack.set_width_request(280);
        chat_stack.set_hexpand(true);
        chat_stack.set_vexpand(true);

        let empty_chat_page = adw::StatusPage::builder()
            .title("Seleziona una conversazione")
            .description("Scegli una chat dall'inbox oppure avvia una nuova conversazione.")
            .icon_name("mail-read-symbolic")
            .build();
        chat_stack.add_named(&empty_chat_page, Some("empty"));

        let chat_content_box = gtk4::Box::new(gtk4::Orientation::Vertical, 0);
        chat_content_box.set_hexpand(true);
        chat_content_box.set_vexpand(true);

        // Chat HeaderBar
        let chat_header = adw::HeaderBar::new();
        chat_header.add_css_class("confluo-chat-header");
        chat_header.set_show_end_title_buttons(false);
        chat_header.set_show_start_title_buttons(false);

        let toggle_inbox_btn = gtk4::Button::from_icon_name("sidebar-show-symbolic");
        toggle_inbox_btn.set_tooltip_text(Some("Mostra/Nascondi inbox (Ctrl+B)"));
        toggle_inbox_btn.add_css_class("flat");
        chat_header.pack_start(&toggle_inbox_btn);

        let chat_header_box = gtk4::Box::new(gtk4::Orientation::Horizontal, 10);
        chat_header_box.set_valign(gtk4::Align::Center);
        let chat_avatar_box = gtk4::Box::new(gtk4::Orientation::Horizontal, 0);
        let chat_title_col = gtk4::Box::new(gtk4::Orientation::Vertical, 1);

        let title_top_row = gtk4::Box::new(gtk4::Orientation::Horizontal, 8);
        let chat_room_title = gtk4::Label::new(Some(""));
        chat_room_title.add_css_class("heading");
        chat_room_title.set_ellipsize(gtk4::pango::EllipsizeMode::End);
        let chat_net_pill_box = gtk4::Box::new(gtk4::Orientation::Horizontal, 0);
        title_top_row.append(&chat_room_title);
        title_top_row.append(&chat_net_pill_box);

        let chat_room_subtitle = gtk4::Label::new(Some(""));
        chat_room_subtitle.add_css_class("confluo-caption");
        chat_room_subtitle.set_ellipsize(gtk4::pango::EllipsizeMode::End);
        chat_room_subtitle.set_halign(gtk4::Align::Start);

        chat_title_col.append(&title_top_row);
        chat_title_col.append(&chat_room_subtitle);

        chat_header_box.append(&chat_avatar_box);
        chat_header_box.append(&chat_title_col);
        chat_header.pack_start(&chat_header_box);

        let chat_e2ee_badge = gtk4::Label::new(Some("🔒 E2EE"));
        chat_e2ee_badge.add_css_class("confluo-e2ee-badge");
        chat_e2ee_badge.set_visible(false);
        chat_header.pack_end(&chat_e2ee_badge);

        let load_more_btn = gtk4::Button::from_icon_name("go-up-symbolic");
        load_more_btn.set_tooltip_text(Some("Carica messaggi precedenti"));
        load_more_btn.add_css_class("flat");
        chat_header.pack_end(&load_more_btn);

        chat_content_box.append(&chat_header);

        // Messages list
        let messages_scroll = gtk4::ScrolledWindow::builder()
            .hscrollbar_policy(gtk4::PolicyType::Never)
            .vexpand(true)
            .hexpand(true)
            .build();
        let messages_box = gtk4::Box::new(gtk4::Orientation::Vertical, 8);
        messages_box.set_margin_top(16);
        messages_box.set_margin_bottom(16);
        messages_box.set_margin_start(18);
        messages_box.set_margin_end(18);
        messages_scroll.set_child(Some(&messages_box));
        chat_content_box.append(&messages_scroll);

        // Quick-command chips for bridge bot rooms
        let bot_commands_bar = gtk4::Box::new(gtk4::Orientation::Horizontal, 6);
        bot_commands_bar.set_margin_start(16);
        bot_commands_bar.set_margin_end(16);
        bot_commands_bar.set_margin_bottom(6);
        bot_commands_bar.set_visible(false);
        chat_content_box.append(&bot_commands_bar);

        // Reply / Edit context banner
        let context_banner = gtk4::Box::new(gtk4::Orientation::Horizontal, 8);
        context_banner.add_css_class("confluo-context-banner");
        context_banner.set_visible(false);
        let context_banner_label = gtk4::Label::new(None);
        context_banner_label.set_hexpand(true);
        context_banner_label.set_halign(gtk4::Align::Start);
        context_banner_label.set_ellipsize(gtk4::pango::EllipsizeMode::End);
        let cancel_context_btn = gtk4::Button::from_icon_name("window-close-symbolic");
        cancel_context_btn.add_css_class("flat");
        context_banner.append(&context_banner_label);
        context_banner.append(&cancel_context_btn);
        chat_content_box.append(&context_banner);

        // Pending attachment preview banner (Ctrl+V / drag & drop / file picker)
        let attachment_banner = gtk4::Box::new(gtk4::Orientation::Horizontal, 10);
        attachment_banner.add_css_class("confluo-context-banner");
        attachment_banner.set_margin_top(6);
        attachment_banner.set_visible(false);
        let attachment_preview_box = gtk4::Box::new(gtk4::Orientation::Horizontal, 0);
        attachment_preview_box.set_valign(gtk4::Align::Center);
        let attachment_info_box = gtk4::Box::new(gtk4::Orientation::Vertical, 2);
        attachment_info_box.set_hexpand(true);
        attachment_info_box.set_valign(gtk4::Align::Center);
        let attachment_title_label = gtk4::Label::new(None);
        attachment_title_label.set_halign(gtk4::Align::Start);
        attachment_title_label.set_ellipsize(gtk4::pango::EllipsizeMode::Middle);
        attachment_title_label.add_css_class("heading");
        let attachment_meta_label = gtk4::Label::new(None);
        attachment_meta_label.set_halign(gtk4::Align::Start);
        attachment_meta_label.set_ellipsize(gtk4::pango::EllipsizeMode::End);
        attachment_meta_label.add_css_class("confluo-caption");
        attachment_info_box.append(&attachment_title_label);
        attachment_info_box.append(&attachment_meta_label);
        let cancel_attachment_btn = gtk4::Button::from_icon_name("window-close-symbolic");
        cancel_attachment_btn.set_tooltip_text(Some("Rimuovi allegato (Esc)"));
        cancel_attachment_btn.add_css_class("flat");
        cancel_attachment_btn.set_valign(gtk4::Align::Center);
        attachment_banner.append(&attachment_preview_box);
        attachment_banner.append(&attachment_info_box);
        attachment_banner.append(&cancel_attachment_btn);
        chat_content_box.append(&attachment_banner);

        // Floating composer shell
        let composer_shell = gtk4::Box::new(gtk4::Orientation::Horizontal, 8);
        composer_shell.add_css_class("confluo-composer-shell");
        composer_shell.set_valign(gtk4::Align::End);

        let attach_btn = gtk4::Button::from_icon_name("mail-attachment-symbolic");
        attach_btn.set_tooltip_text(Some("Allega file"));
        attach_btn.add_css_class("flat");
        attach_btn.set_valign(gtk4::Align::End);

        let composer_view = gtk4::TextView::new();
        composer_view.add_css_class("confluo-composer-text");
        composer_view.set_wrap_mode(gtk4::WrapMode::WordChar);
        composer_view.set_hexpand(true);
        composer_view.set_top_margin(6);
        composer_view.set_bottom_margin(6);
        composer_view.set_left_margin(4);
        composer_view.set_right_margin(4);

        let composer_scroll = gtk4::ScrolledWindow::builder()
            .hscrollbar_policy(gtk4::PolicyType::Never)
            .vscrollbar_policy(gtk4::PolicyType::Automatic)
            .max_content_height(120)
            .propagate_natural_height(true)
            .hexpand(true)
            .build();
        composer_scroll.set_child(Some(&composer_view));

        let send_btn = gtk4::Button::from_icon_name("paper-plane-symbolic");
        send_btn.set_tooltip_text(Some("Invia (Invio)"));
        send_btn.add_css_class("confluo-send-btn");
        send_btn.set_valign(gtk4::Align::End);

        composer_shell.append(&attach_btn);
        composer_shell.append(&composer_scroll);
        composer_shell.append(&send_btn);
        chat_content_box.append(&composer_shell);

        chat_stack.add_named(&chat_content_box, Some("chat"));
        chat_stack.set_visible_child_name("empty");

        split_paned.set_end_child(Some(&chat_stack));
        section_stack.add_named(&split_paned, Some("inbox"));

        // --- Bridges View ---
        let bridges_view = BridgesView::new(ctx.clone());
        section_stack.add_named(&bridges_view.root, Some("bridges"));

        // --- Settings View ---
        let settings_view = SettingsView::new(ctx.clone());
        section_stack.add_named(&settings_view.root, Some("settings"));

        workspace_row.append(&section_stack);
        root_stack.add_named(&workspace_row, Some("main"));
        root_stack.set_visible_child_name("login");

        toast_overlay.set_child(Some(&root_stack));
        window.set_content(Some(&toast_overlay));

        let mw = Rc::new(Self {
            window: window.clone(),
            toast_overlay,
            root_stack,
            login_view,
            bridges_view,
            settings_view,
            section_stack,
            rail_inbox_btn: rail_inbox_btn.clone(),
            rail_bridges_btn: rail_bridges_btn.clone(),
            rail_settings_btn: rail_settings_btn.clone(),
            inbox_pane: inbox_pane.clone(),
            sync_dot,
            room_list: room_list.clone(),
            chat_room_title,
            chat_room_subtitle,
            chat_e2ee_badge,
            chat_net_pill_box,
            chat_avatar_box,
            messages_box,
            messages_scroll,
            chat_stack,
            bot_commands_bar: bot_commands_bar.clone(),
            context_banner: context_banner.clone(),
            context_banner_label,
            attachment_banner: attachment_banner.clone(),
            attachment_preview_box,
            attachment_title_label,
            attachment_meta_label,
            pending_attachment: Rc::new(RefCell::new(None)),
            composer_view: composer_view.clone(),
            search_results_list: Rc::new(RefCell::new(None)),
            ctx: ctx.clone(),
        });

        // Populate quick bot command chips
        for &cmd in QUICK_BOT_COMMANDS {
            let chip = gtk4::Button::with_label(cmd);
            chip.add_css_class("confluo-cmd-chip");
            let mw_ref = mw.clone();
            let cmd_str = cmd.to_string();
            chip.connect_clicked(move |_| {
                mw_ref.send_plain_text(&cmd_str);
            });
            bot_commands_bar.append(&chip);
        }

        // Rail navigation signals
        {
            let mw_ref = mw.clone();
            rail_inbox_btn.connect_clicked(move |_| {
                if mw_ref.section_stack.visible_child_name().as_deref() == Some("inbox") {
                    mw_ref.toggle_inbox_pane();
                } else {
                    mw_ref.switch_section("inbox");
                    mw_ref.inbox_pane.set_visible(true);
                }
            });
        }
        {
            let mw_ref = mw.clone();
            toggle_inbox_btn.connect_clicked(move |_| mw_ref.toggle_inbox_pane());
        }
        {
            let mw_ref = mw.clone();
            rail_bridges_btn.connect_clicked(move |_| {
                mw_ref.bridges_view.refresh();
                mw_ref.switch_section("bridges");
            });
        }
        {
            let mw_ref = mw.clone();
            rail_settings_btn.connect_clicked(move |_| {
                mw_ref.settings_view.refresh(&mw_ref.ctx);
                mw_ref.switch_section("settings");
            });
        }

        // Global shortcuts: Ctrl+K (search), Ctrl+B (toggle inbox sidebar)
        {
            let key_ctrl = gtk4::EventControllerKey::new();
            let search_ref = search_entry.clone();
            let mw_ref = mw.clone();
            key_ctrl.connect_key_pressed(move |_ctrl, key, _code, state| {
                if state.contains(gdk::ModifierType::CONTROL_MASK) {
                    if key == gdk::Key::k || key == gdk::Key::K {
                        mw_ref.switch_section("inbox");
                        mw_ref.inbox_pane.set_visible(true);
                        search_ref.grab_focus();
                        return gtk4::glib::Propagation::Stop;
                    }
                    if key == gdk::Key::b || key == gdk::Key::B {
                        mw_ref.switch_section("inbox");
                        mw_ref.toggle_inbox_pane();
                        return gtk4::glib::Propagation::Stop;
                    }
                }
                gtk4::glib::Propagation::Proceed
            });
            window.add_controller(key_ctrl);
        }

        // Search entry live filter
        {
            let mw_ref = mw.clone();
            search_entry.connect_search_changed(move |entry| {
                mw_ref.ctx.data.lock().unwrap().search_query = entry.text().to_string();
                mw_ref.render_room_list();
            });
        }

        // Segmented tabs
        let seg_btns = vec![
            (InboxTab::Inbox, tab_inbox_btn),
            (InboxTab::Unread, tab_unread_btn),
            (InboxTab::Archive, tab_archive_btn),
        ];
        for (tab, btn) in &seg_btns {
            let tab = *tab;
            let all_btns = seg_btns.clone();
            let mw_ref = mw.clone();
            btn.connect_clicked(move |_| {
                for (t, b) in &all_btns {
                    if *t == tab {
                        b.add_css_class("active");
                    } else {
                        b.remove_css_class("active");
                    }
                }
                mw_ref.ctx.data.lock().unwrap().active_tab = tab;
                mw_ref.render_room_list();
            });
        }

        // Network filter chips
        for (net_opt, btn) in &chip_buttons {
            let net_opt = *net_opt;
            let all_chips = chip_buttons.clone();
            let mw_ref = mw.clone();
            btn.connect_clicked(move |_| {
                for (n, b) in &all_chips {
                    if *n == net_opt {
                        b.add_css_class("active");
                    } else {
                        b.remove_css_class("active");
                    }
                }
                mw_ref.ctx.data.lock().unwrap().active_network_filter = net_opt;
                mw_ref.render_room_list();
            });
        }

        // New Chat dialog
        {
            let mw_ref = mw.clone();
            new_chat_btn.connect_clicked(move |_| {
                mw_ref.open_new_chat_dialog();
            });
        }

        // Cancel reply/edit banner
        {
            let mw_ref = mw.clone();
            cancel_context_btn.connect_clicked(move |_| {
                mw_ref.set_composer_mode(ComposerMode::Normal);
            });
        }

        {
            let mw_ref = mw.clone();
            cancel_attachment_btn.connect_clicked(move |_| mw_ref.clear_pending_attachment());
        }

        // Send button & Enter / Shift+Enter / Esc / Ctrl+V media paste in composer
        {
            let mw_ref = mw.clone();
            send_btn.connect_clicked(move |_| mw_ref.submit_composer());
        }
        {
            let key_ctrl = gtk4::EventControllerKey::new();
            let mw_ref = mw.clone();
            key_ctrl.connect_key_pressed(move |_ctrl, key, _code, state| {
                if (key == gdk::Key::Return || key == gdk::Key::KP_Enter)
                    && !state.contains(gdk::ModifierType::SHIFT_MASK)
                {
                    mw_ref.submit_composer();
                    return gtk4::glib::Propagation::Stop;
                }
                if key == gdk::Key::Escape {
                    if mw_ref.pending_attachment.borrow().is_some() {
                        mw_ref.clear_pending_attachment();
                        return gtk4::glib::Propagation::Stop;
                    }
                    let in_special_mode = !matches!(
                        mw_ref.ctx.data.lock().unwrap().composer_mode,
                        ComposerMode::Normal
                    );
                    if in_special_mode {
                        mw_ref.set_composer_mode(ComposerMode::Normal);
                        return gtk4::glib::Propagation::Stop;
                    }
                }
                if state.contains(gdk::ModifierType::CONTROL_MASK)
                    && (key == gdk::Key::v || key == gdk::Key::V)
                    && mw_ref.try_paste_clipboard_media()
                {
                    return gtk4::glib::Propagation::Stop;
                }
                gtk4::glib::Propagation::Proceed
            });
            composer_view.add_controller(key_ctrl);
        }
        {
            let mw_ref = mw.clone();
            composer_view.connect_paste_clipboard(move |tv| {
                if mw_ref.try_paste_clipboard_media() {
                    tv.stop_signal_emission_by_name("paste-clipboard");
                }
            });
        }
        {
            let drop_target = gtk4::DropTarget::new(gdk::FileList::static_type(), gdk::DragAction::COPY);
            let mw_ref = mw.clone();
            drop_target.connect_drop(move |_target, value, _x, _y| {
                if let Ok(file_list) = value.get::<gdk::FileList>() {
                    let paths: Vec<std::path::PathBuf> = file_list
                        .files()
                        .into_iter()
                        .filter_map(|f| f.path())
                        .collect();
                    if paths.len() == 1 {
                        mw_ref.stage_file_path(paths[0].clone());
                        return true;
                    }
                    let mut sent_any = false;
                    for path in paths {
                        mw_ref.send_file_path(path);
                        sent_any = true;
                    }
                    return sent_any;
                }
                false
            });
            chat_content_box.add_controller(drop_target);
        }

        // Attachment file chooser
        {
            let mw_ref = mw.clone();
            attach_btn.connect_clicked(move |_| mw_ref.open_file_attachment_dialog());
        }

        // Load older messages pagination
        {
            let mw_ref = mw.clone();
            load_more_btn.connect_clicked(move |_| mw_ref.paginate_current_room());
        }

        // Try restoring saved session from Secret Service on startup
        {
            let ctx_boot = ctx.clone();
            ctx.runtime.spawn(async move {
                let creds = SecretStore::load_session().await;
                ctx_boot.emit(UiEvent::SessionRestored(creds));
            });
        }

        mw
    }

    pub fn handle_event(self: &Rc<Self>, event: UiEvent, app: &adw::Application) {
        match event {
            UiEvent::SessionRestored(Some(creds)) | UiEvent::LoginSucceeded(creds) => {
                self.login_view.reset_loading();
                {
                    let mut data = self.ctx.data.lock().unwrap();
                    data.credentials = Some(creds.clone());
                    data.sync_status = SyncStatus::Connecting;
                }
                self.root_stack.set_visible_child_name("main");
                self.update_sync_indicator(SyncStatus::Connecting);
                self.settings_view.refresh(&self.ctx);
                self.start_sync_loop(creds);
            }
            UiEvent::SessionRestored(None) => {
                self.root_stack.set_visible_child_name("login");
            }
            UiEvent::LoginFailed(msg) => {
                self.login_view.set_error(&msg);
            }
            UiEvent::SyncStatusChanged(status) => {
                self.ctx.data.lock().unwrap().sync_status = status;
                self.update_sync_indicator(status);
                self.settings_view.refresh(&self.ctx);
            }
            UiEvent::SyncBatchReceived(batch) => {
                let (notifications, notify_enabled) = {
                    let mut data = self.ctx.data.lock().unwrap();
                    let notifs = data.apply_sync_batch(batch);
                    (notifs, data.settings.notifications_enabled)
                };
                self.render_room_list();
                self.render_active_chat();
                if notify_enabled {
                    for (room_id, title, body) in notifications {
                        let notif = gio::Notification::new(&title);
                        notif.set_body(Some(&body));
                        app.send_notification(Some(&room_id), &notif);
                    }
                }
            }
            UiEvent::OlderMessagesLoaded {
                room_id,
                mut messages,
                prev_batch,
            } => {
                {
                    let mut data = self.ctx.data.lock().unwrap();
                    if let Some(pb) = prev_batch {
                        data.prev_batches.insert(room_id.clone(), pb);
                    }
                    {
                        let entry = data.timelines.entry(room_id.clone()).or_default();
                        for msg in messages.drain(..) {
                            if !entry
                                .iter()
                                .any(|e| e.event_id.is_some() && e.event_id == msg.event_id)
                            {
                                entry.push(msg);
                            }
                        }
                        entry.sort_by_key(|m| m.timestamp_ms);
                    }
                    data.refresh_own_bridge_ghosts();
                }
                self.render_active_chat_with_scroll(false);
            }
            UiEvent::UserSearchResults(hits) => {
                if let Some(ref list) = *self.search_results_list.borrow() {
                    self.populate_user_search_results(list, hits);
                }
            }
            UiEvent::RoomOpened(room_id) => {
                self.switch_section("inbox");
                self.select_room(&room_id);
            }
            UiEvent::ErrorToast(msg) | UiEvent::InfoToast(msg) => {
                let toast = adw::Toast::new(&msg);
                self.toast_overlay.add_toast(toast);
            }
            UiEvent::StageAttachment(att) => {
                self.stage_pending_attachment(att);
            }
            UiEvent::TranscriptionReady { event_id, text } => {
                {
                    let mut data = self.ctx.data.lock().unwrap();
                    data.transcribing_events.remove(&event_id);
                    data.transcription_errors.remove(&event_id);
                    data.transcriptions.insert(event_id, text);
                }
                self.render_active_chat_with_scroll(false);
            }
            UiEvent::TranscriptionFailed { event_id, error } => {
                {
                    let mut data = self.ctx.data.lock().unwrap();
                    data.transcribing_events.remove(&event_id);
                    data.transcription_errors.insert(event_id, error);
                }
                self.render_active_chat_with_scroll(false);
            }
            UiEvent::LoggedOut => {
                {
                    let mut data = self.ctx.data.lock().unwrap();
                    data.credentials = None;
                    data.rooms.clear();
                    data.timelines.clear();
                    data.prev_batches.clear();
                    data.typing_users.clear();
                    data.optimistic_reads.clear_all();
                    data.transcriptions.clear();
                    data.transcribing_events.clear();
                    data.transcription_errors.clear();
                    data.own_bridge_ghost_ids.clear();
                    data.confirmed_own_custom_ghosts.clear();
                    data.selected_room_id = None;
                    data.composer_mode = ComposerMode::Normal;
                    data.sync_status = SyncStatus::Disconnected;
                }
                self.context_banner.set_visible(false);
                self.clear_pending_attachment();
                self.login_view.reset_loading();
                self.render_room_list();
                self.chat_stack.set_visible_child_name("empty");
                self.update_sync_indicator(SyncStatus::Disconnected);
                self.root_stack.set_visible_child_name("login");
            }
        }
    }

    fn toggle_inbox_pane(&self) {
        let next = !self.inbox_pane.is_visible();
        self.inbox_pane.set_visible(next);
    }

    fn switch_section(&self, name: &str) {
        self.section_stack.set_visible_child_name(name);
        for (id, btn) in [
            ("inbox", &self.rail_inbox_btn),
            ("bridges", &self.rail_bridges_btn),
            ("settings", &self.rail_settings_btn),
        ] {
            if id == name {
                btn.add_css_class("active");
            } else {
                btn.remove_css_class("active");
            }
        }
    }

    fn update_sync_indicator(&self, status: SyncStatus) {
        for cls in ["running", "connecting", "error", "offline"] {
            self.sync_dot.remove_css_class(cls);
        }
        let cls = match status {
            SyncStatus::Running => "running",
            SyncStatus::Connecting => "connecting",
            SyncStatus::Error => "error",
            SyncStatus::Offline | SyncStatus::Disconnected => "offline",
        };
        self.sync_dot.add_css_class(cls);
        self.sync_dot.set_tooltip_text(Some(status.label()));
    }

    fn start_sync_loop(&self, creds: SessionCredentials) {
        let gen = {
            let mut data = self.ctx.data.lock().unwrap();
            data.sync_generation += 1;
            data.sync_generation
        };
        let ctx = self.ctx.clone();
        self.ctx.runtime.spawn(async move {
            let mut since: Option<String> = None;
            loop {
                if ctx.data.lock().unwrap().sync_generation != gen {
                    break;
                }
                let timeout = if since.is_some() { 25_000 } else { 0 };
                match ctx.matrix.sync(&creds, since.as_deref(), timeout).await {
                    Ok(batch) => {
                        if ctx.data.lock().unwrap().sync_generation != gen {
                            break;
                        }
                        since = Some(batch.next_batch.clone());
                        // Auto-join invited rooms silently
                        for invited in &batch.invited_room_ids {
                            let _ = ctx.matrix.join_room(&creds, invited).await;
                        }
                        ctx.emit(UiEvent::SyncStatusChanged(SyncStatus::Running));
                        ctx.emit(UiEvent::SyncBatchReceived(batch));
                    }
                    Err(err) => {
                        if ctx.data.lock().unwrap().sync_generation != gen {
                            break;
                        }
                        tracing::warn!("Sync error: {err}");
                        ctx.emit(UiEvent::SyncStatusChanged(SyncStatus::Error));
                        tokio::time::sleep(std::time::Duration::from_secs(4)).await;
                    }
                }
            }
        });
    }

    fn render_room_list(self: &Rc<Self>) {
        while let Some(child) = self.room_list.first_child() {
            self.room_list.remove(&child);
        }

        let (rooms, selected_id) = {
            let data = self.ctx.data.lock().unwrap();
            let all: Vec<ChatRoomSummary> = data.rooms.values().cloned().collect();
            let filtered = filter_and_sort_rooms(
                &all,
                data.active_tab,
                data.active_network_filter,
                &data.search_query,
                true,
            );
            (filtered, data.selected_room_id.clone())
        };

        for room in rooms {
            let row = self.build_room_row(&room);
            let is_selected = selected_id.as_deref() == Some(room.id.as_str());
            self.room_list.append(&row);
            if is_selected {
                self.room_list.select_row(Some(&row));
            }
        }
    }

    fn build_room_row(self: &Rc<Self>, room: &ChatRoomSummary) -> gtk4::ListBoxRow {
        let row = gtk4::ListBoxRow::new();
        let hbox = gtk4::Box::new(gtk4::Orientation::Horizontal, 10);
        hbox.set_margin_top(8);
        hbox.set_margin_bottom(8);
        hbox.set_margin_start(10);
        hbox.set_margin_end(10);

        let avatar = build_avatar_with_network(&room.display_name, room.network, false);
        hbox.append(&avatar);

        let text_col = gtk4::Box::new(gtk4::Orientation::Vertical, 3);
        text_col.set_hexpand(true);

        let top_line = gtk4::Box::new(gtk4::Orientation::Horizontal, 6);
        let name_lbl = gtk4::Label::new(Some(&room.display_name));
        name_lbl.add_css_class("heading");
        name_lbl.set_hexpand(true);
        name_lbl.set_halign(gtk4::Align::Start);
        name_lbl.set_ellipsize(gtk4::pango::EllipsizeMode::End);
        top_line.append(&name_lbl);

        if room.is_pinned {
            let pin_icon = gtk4::Image::from_icon_name("view-pin-symbolic");
            pin_icon.set_pixel_size(13);
            pin_icon.add_css_class("confluo-muted");
            top_line.append(&pin_icon);
        }

        let ts_lbl = gtk4::Label::new(Some(&format_timestamp_ms(room.last_timestamp_ms)));
        ts_lbl.add_css_class("confluo-caption");
        top_line.append(&ts_lbl);
        text_col.append(&top_line);

        let bottom_line = gtk4::Box::new(gtk4::Orientation::Horizontal, 6);
        let preview_text = if room.last_message.is_empty() {
            room.network.display_name().to_string()
        } else {
            room.last_message.replace('\n', " ")
        };
        let preview_lbl = gtk4::Label::new(Some(&preview_text));
        preview_lbl.add_css_class("confluo-caption");
        preview_lbl.set_hexpand(true);
        preview_lbl.set_halign(gtk4::Align::Start);
        preview_lbl.set_ellipsize(gtk4::pango::EllipsizeMode::End);
        bottom_line.append(&preview_lbl);

        if room.has_unread() {
            let count_txt = if room.unread_count > 0 {
                room.unread_count.to_string()
            } else {
                "•".to_string()
            };
            let pill = gtk4::Label::new(Some(&count_txt));
            pill.add_css_class("confluo-unread-pill");
            bottom_line.append(&pill);
        }
        text_col.append(&bottom_line);
        hbox.append(&text_col);
        row.set_child(Some(&hbox));

        // Left-click selects room
        let click_left = gtk4::GestureClick::builder().button(1).build();
        let mw_click = self.clone();
        let room_id_click = room.id.clone();
        click_left.connect_released(move |_, _, _, _| {
            mw_click.select_room(&room_id_click);
        });
        row.add_controller(click_left);

        // Right-click context popover (Pin / Archive / Mark Unread)
        let click_right = gtk4::GestureClick::builder().button(3).build();
        let mw_ctx = self.clone();
        let room_clone = room.clone();
        let row_ref = row.clone();
        click_right.connect_pressed(move |_, _, x, y| {
            mw_ctx.show_room_context_popover(&row_ref, &room_clone, x as i32, y as i32);
        });
        row.add_controller(click_right);

        row
    }

    fn show_room_context_popover(
        self: &Rc<Self>,
        anchor: &gtk4::ListBoxRow,
        room: &ChatRoomSummary,
        x: i32,
        y: i32,
    ) {
        let popover = gtk4::Popover::new();
        popover.set_parent(anchor);
        popover.set_pointing_to(Some(&gdk::Rectangle::new(x, y, 1, 1)));

        let menu_box = gtk4::Box::new(gtk4::Orientation::Vertical, 4);
        menu_box.set_margin_top(6);
        menu_box.set_margin_bottom(6);
        menu_box.set_margin_start(6);
        menu_box.set_margin_end(6);

        let pin_btn = gtk4::Button::with_label(if room.is_pinned {
            "Rimuovi dai fissati"
        } else {
            "Fissa in alto"
        });
        pin_btn.add_css_class("flat");
        {
            let mw = self.clone();
            let rid = room.id.clone();
            let next = !room.is_pinned;
            let pop = popover.clone();
            pin_btn.connect_clicked(move |_| {
                pop.popdown();
                mw.toggle_room_tag(&rid, "m.favourite", next);
            });
        }

        let arch_btn = gtk4::Button::with_label(if room.is_low_priority {
            "Ripristina in Inbox"
        } else {
            "Archivia"
        });
        arch_btn.add_css_class("flat");
        {
            let mw = self.clone();
            let rid = room.id.clone();
            let next = !room.is_low_priority;
            let pop = popover.clone();
            arch_btn.connect_clicked(move |_| {
                pop.popdown();
                mw.toggle_room_tag(&rid, "m.lowpriority", next);
            });
        }

        let unread_btn = gtk4::Button::with_label(
            if room.unread_count > 0 || room.is_marked_unread {
                "Segna come letta"
            } else {
                "Segna come non letta"
            },
        );
        unread_btn.add_css_class("flat");
        {
            let mw = self.clone();
            let rid = room.id.clone();
            let pop = popover.clone();
            unread_btn.connect_clicked(move |_| {
                pop.popdown();
                let (marked_read, last_ev, creds) = {
                    let mut data = mw.ctx.data.lock().unwrap();
                    let was_unread = data
                        .rooms
                        .get(&rid)
                        .map(|r| r.unread_count > 0 || r.is_marked_unread)
                        .unwrap_or(false);
                    if was_unread {
                        data.mark_room_read_optimistically(&rid);
                        let last_ev = data
                            .timelines
                            .get(&rid)
                            .and_then(|msgs| msgs.last())
                            .and_then(|m| m.event_id.clone());
                        (true, last_ev, data.credentials.clone())
                    } else {
                        data.optimistic_reads.clear(&rid);
                        if let Some(r) = data.rooms.get_mut(&rid) {
                            r.is_marked_unread = true;
                        }
                        (false, None, None)
                    }
                };
                if marked_read {
                    if let Some(app) = mw.window.application() {
                        app.withdraw_notification(&rid);
                    }
                    if let (Some(creds), Some(ev_id)) = (creds, last_ev) {
                        let ctx = mw.ctx.clone();
                        let rid_bg = rid.clone();
                        ctx.runtime.spawn(async move {
                            let _ = ctx.matrix.send_read_receipt(&creds, &rid_bg, &ev_id).await;
                        });
                    }
                }
                mw.render_room_list();
            });
        }

        menu_box.append(&pin_btn);
        menu_box.append(&arch_btn);
        menu_box.append(&unread_btn);
        popover.set_child(Some(&menu_box));
        popover.connect_closed(|p| p.unparent());
        popover.popup();
    }

    fn toggle_room_tag(self: &Rc<Self>, room_id: &str, tag: &str, enabled: bool) {
        let creds = {
            let mut data = self.ctx.data.lock().unwrap();
            if let Some(r) = data.rooms.get_mut(room_id) {
                if tag == "m.favourite" {
                    r.is_pinned = enabled;
                } else if tag == "m.lowpriority" {
                    r.is_low_priority = enabled;
                }
            }
            data.credentials.clone()
        };
        self.render_room_list();
        if let Some(creds) = creds {
            let ctx_bg = self.ctx.clone();
            let rid = room_id.to_string();
            let tag = tag.to_string();
            self.ctx.runtime.spawn(async move {
                if let Err(err) = ctx_bg.matrix.set_room_tag(&creds, &rid, &tag, enabled).await {
                    ctx_bg.emit(UiEvent::ErrorToast(format!("Errore tag stanza: {err}")));
                }
            });
        }
    }

    fn select_room(self: &Rc<Self>, room_id: &str) {
        let (last_event_id, creds) = {
            let mut data = self.ctx.data.lock().unwrap();
            data.selected_room_id = Some(room_id.to_string());
            data.composer_mode = ComposerMode::Normal;
            data.mark_room_read_optimistically(room_id);
            let last_ev = data
                .timelines
                .get(room_id)
                .and_then(|msgs| msgs.last())
                .and_then(|m| m.event_id.clone());
            (last_ev, data.credentials.clone())
        };
        self.clear_pending_attachment();

        if let Some(app) = self.window.application() {
            app.withdraw_notification(room_id);
        }
        self.context_banner.set_visible(false);
        self.render_room_list();
        self.render_active_chat();

        if let (Some(creds), Some(ev_id)) = (creds, last_event_id) {
            let ctx = self.ctx.clone();
            let rid = room_id.to_string();
            ctx.runtime.spawn(async move {
                let _ = ctx.matrix.send_read_receipt(&creds, &rid, &ev_id).await;
            });
        }
    }

    fn render_active_chat(self: &Rc<Self>) {
        self.render_active_chat_with_scroll(true);
    }

    fn render_active_chat_with_scroll(self: &Rc<Self>, scroll_to_bottom: bool) {
        let (room_opt, messages, typing) = {
            let data = self.ctx.data.lock().unwrap();
            let Some(ref rid) = data.selected_room_id else {
                self.chat_stack.set_visible_child_name("empty");
                return;
            };
            let room = data.rooms.get(rid).cloned();
            let msgs = data.timelines.get(rid).cloned().unwrap_or_default();
            let typing = data.typing_users.get(rid).cloned().unwrap_or_default();
            (room, msgs, typing)
        };

        let Some(room) = room_opt else {
            self.chat_stack.set_visible_child_name("empty");
            return;
        };

        self.chat_stack.set_visible_child_name("chat");
        self.chat_room_title.set_text(&room.display_name);
        self.chat_e2ee_badge.set_visible(room.is_encrypted);
        self.bot_commands_bar.set_visible(room.is_bridge_bot_room);

        let sub_text = if !typing.is_empty() {
            if typing.len() == 1 {
                format!("{} sta scrivendo…", typing[0])
            } else {
                format!("{} stanno scrivendo…", typing.join(", "))
            }
        } else if room.is_bridge_bot_room {
            format!("Bot di gestione {}", room.network.display_name())
        } else if room.joined_members_count == 1 {
            format!("{} • 1 partecipante", room.network.display_name())
        } else {
            format!("{} • {} partecipanti", room.network.display_name(), room.joined_members_count)
        };
        self.chat_room_subtitle.set_text(&sub_text);

        while let Some(c) = self.chat_avatar_box.first_child() {
            self.chat_avatar_box.remove(&c);
        }
        self.chat_avatar_box
            .append(&build_avatar_with_network(&room.display_name, room.network, true));

        while let Some(c) = self.chat_net_pill_box.first_child() {
            self.chat_net_pill_box.remove(&c);
        }
        self.chat_net_pill_box.append(&build_network_pill(room.network));

        while let Some(c) = self.messages_box.first_child() {
            self.messages_box.remove(&c);
        }

        for msg in &messages {
            let bubble_row = self.build_message_widget(msg);
            self.messages_box.append(&bubble_row);
        }

        if scroll_to_bottom {
            let scroll = self.messages_scroll.clone();
            gtk4::glib::idle_add_local_once(move || {
                let adj = scroll.vadjustment();
                adj.set_value(adj.upper() - adj.page_size());
            });
        }
    }

    fn build_message_widget(self: &Rc<Self>, msg: &ChatMessage) -> gtk4::Box {
        let outer = gtk4::Box::new(gtk4::Orientation::Vertical, 3);
        outer.set_halign(if msg.is_own {
            gtk4::Align::End
        } else {
            gtk4::Align::Start
        });

        if !msg.is_own {
            let sender = gtk4::Label::new(Some(&msg.sender_name));
            sender.add_css_class("confluo-caption");
            sender.set_halign(gtk4::Align::Start);
            sender.set_margin_start(6);
            outer.append(&sender);
        }

        let bubble = gtk4::Box::new(gtk4::Orientation::Vertical, 4);
        if msg.kind == MessageKind::Redacted {
            bubble.add_css_class("confluo-bubble-redacted");
        } else if msg.is_own {
            bubble.add_css_class("confluo-bubble-own");
        } else {
            bubble.add_css_class("confluo-bubble-in");
        }

        if let Some(ref reply_body) = msg.reply_to_body {
            let quote = gtk4::Box::new(gtk4::Orientation::Vertical, 1);
            quote.add_css_class("confluo-reply-quote");
            if let Some(ref rs) = msg.reply_to_sender {
                let r_sender = gtk4::Label::new(Some(rs));
                r_sender.add_css_class("confluo-caption");
                r_sender.set_halign(gtk4::Align::Start);
                quote.append(&r_sender);
            }
            let r_txt = gtk4::Label::new(Some(reply_body));
            r_txt.set_halign(gtk4::Align::Start);
            r_txt.set_ellipsize(gtk4::pango::EllipsizeMode::End);
            r_txt.set_max_width_chars(44);
            quote.append(&r_txt);
            bubble.append(&quote);
        }

        if let Some(ref mxc_url) = msg.media_url {
            match msg.kind {
                MessageKind::Image => {
                    let media_box = gtk4::Box::new(gtk4::Orientation::Vertical, 4);
                    let loading_lbl = gtk4::Label::new(Some(&format!("🖼️ Caricamento {}…", msg.body)));
                    loading_lbl.add_css_class("confluo-caption");
                    loading_lbl.set_halign(gtk4::Align::Start);
                    media_box.append(&loading_lbl);
                    bubble.append(&media_box);

                    let ctx_dl = self.ctx.clone();
                    let mxc = mxc_url.clone();
                    let fname = msg.filename.clone().or_else(|| Some(msg.body.clone()));
                    let mime = msg.mime_type.clone();
                    let box_ref = media_box.clone();
                    let (tx, mut rx) = tokio::sync::mpsc::unbounded_channel::<Result<std::path::PathBuf, String>>();
                    self.ctx.runtime.spawn(async move {
                        let res = fetch_or_cached_media(ctx_dl, mxc, fname, mime).await;
                        let _ = tx.send(res);
                    });
                    gtk4::glib::spawn_future_local(async move {
                        if let Some(res) = rx.recv().await {
                            while let Some(c) = box_ref.first_child() {
                                box_ref.remove(&c);
                            }
                            match res {
                                Ok(path) => {
                                    let pic = gtk4::Picture::for_filename(&path);
                                    pic.set_size_request(260, 180);
                                    pic.set_can_shrink(true);
                                    pic.set_content_fit(gtk4::ContentFit::Contain);
                                    let click = gtk4::GestureClick::builder().button(1).build();
                                    let open_path = path.clone();
                                    click.connect_pressed(move |_, _, _, _| {
                                        open_file_externally(&open_path);
                                    });
                                    pic.add_controller(click);
                                    pic.set_tooltip_text(Some("Clicca per aprire l'immagine"));
                                    box_ref.append(&pic);
                                }
                                Err(err) => {
                                    let err_lbl = gtk4::Label::new(Some(&format!("🖼️ Immagine non disponibile: {err}")));
                                    err_lbl.add_css_class("confluo-caption");
                                    err_lbl.set_wrap(true);
                                    box_ref.append(&err_lbl);
                                }
                            }
                        }
                    });
                }
                MessageKind::Video => {
                    let media_box = gtk4::Box::new(gtk4::Orientation::Vertical, 6);
                    let controls_row = gtk4::Box::new(gtk4::Orientation::Horizontal, 8);
                    let play_btn = gtk4::Button::with_label("▶ Riproduci video");
                    play_btn.add_css_class("confluo-cmd-chip");
                    let ext_btn = gtk4::Button::from_icon_name("external-link-symbolic");
                    ext_btn.add_css_class("flat");
                    ext_btn.set_tooltip_text(Some("Apri nel player di sistema"));
                    let name_lbl = gtk4::Label::new(Some(
                        msg.filename.as_deref().unwrap_or(&msg.body),
                    ));
                    name_lbl.set_ellipsize(gtk4::pango::EllipsizeMode::Middle);
                    name_lbl.set_max_width_chars(32);
                    name_lbl.set_halign(gtk4::Align::Start);
                    controls_row.append(&play_btn);
                    controls_row.append(&ext_btn);
                    media_box.append(&name_lbl);
                    media_box.append(&controls_row);
                    bubble.append(&media_box);

                    {
                        let ctx_bg = self.ctx.clone();
                        let mxc = mxc_url.clone();
                        let fname = msg.filename.clone().or_else(|| Some(msg.body.clone()));
                        let mime = msg.mime_type.clone();
                        let box_ref = media_box.clone();
                        let btn_ref = play_btn.clone();
                        play_btn.connect_clicked(move |_| {
                            btn_ref.set_sensitive(false);
                            btn_ref.set_label("Download…");
                            let ctx_dl = ctx_bg.clone();
                            let ctx_err = ctx_bg.clone();
                            let mxc_dl = mxc.clone();
                            let fname_dl = fname.clone();
                            let mime_dl = mime.clone();
                            let box_ui = box_ref.clone();
                            let btn_ui = btn_ref.clone();
                            let (tx, mut rx) = tokio::sync::mpsc::unbounded_channel::<Result<std::path::PathBuf, String>>();
                            ctx_bg.runtime.spawn(async move {
                                let res = fetch_or_cached_media(ctx_dl, mxc_dl, fname_dl, mime_dl).await;
                                let _ = tx.send(res);
                            });
                            gtk4::glib::spawn_future_local(async move {
                                if let Some(res) = rx.recv().await {
                                    match res {
                                        Ok(path) => {
                                            while let Some(c) = box_ui.first_child() {
                                                box_ui.remove(&c);
                                            }
                                            let video = gtk4::Video::for_filename(Some(&path));
                                            video.set_size_request(320, 210);
                                            video.set_autoplay(true);
                                            box_ui.append(&video);

                                            let open_ext = gtk4::Button::with_label("Apri nel player di sistema");
                                            open_ext.add_css_class("flat");
                                            open_ext.set_halign(gtk4::Align::Start);
                                            let p = path.clone();
                                            open_ext.connect_clicked(move |_| open_file_externally(&p));
                                            box_ui.append(&open_ext);
                                        }
                                        Err(err) => {
                                            btn_ui.set_sensitive(true);
                                            btn_ui.set_label("▶ Riproduci video");
                                            ctx_err.emit(UiEvent::ErrorToast(format!("Errore video: {err}")));
                                        }
                                    }
                                }
                            });
                        });
                    }
                    {
                        let ctx_bg = self.ctx.clone();
                        let mxc = mxc_url.clone();
                        let fname = msg.filename.clone().or_else(|| Some(msg.body.clone()));
                        let mime = msg.mime_type.clone();
                        ext_btn.connect_clicked(move |_| {
                            let ctx_dl = ctx_bg.clone();
                            let mxc_dl = mxc.clone();
                            let fname_dl = fname.clone();
                            let mime_dl = mime.clone();
                            let (tx, mut rx) = tokio::sync::mpsc::unbounded_channel::<Result<std::path::PathBuf, String>>();
                            ctx_bg.runtime.spawn(async move {
                                let res = fetch_or_cached_media(ctx_dl, mxc_dl, fname_dl, mime_dl).await;
                                let _ = tx.send(res);
                            });
                            let ctx_err = ctx_bg.clone();
                            gtk4::glib::spawn_future_local(async move {
                                if let Some(res) = rx.recv().await {
                                    match res {
                                        Ok(path) => open_file_externally(&path),
                                        Err(err) => ctx_err.emit(UiEvent::ErrorToast(format!("Errore video: {err}"))),
                                    }
                                }
                            });
                        });
                    }
                }
                MessageKind::Audio => {
                    let media_box = gtk4::Box::new(gtk4::Orientation::Vertical, 4);
                    let row = gtk4::Box::new(gtk4::Orientation::Horizontal, 8);
                    let play_btn = gtk4::Button::with_label("▶ Ascolta audio");
                    play_btn.add_css_class("confluo-cmd-chip");
                    let ext_btn = gtk4::Button::from_icon_name("external-link-symbolic");
                    ext_btn.add_css_class("flat");
                    ext_btn.set_tooltip_text(Some("Apri nel player di sistema"));
                    let name_lbl = gtk4::Label::new(Some(
                        msg.filename.as_deref().unwrap_or(&msg.body),
                    ));
                    name_lbl.set_ellipsize(gtk4::pango::EllipsizeMode::Middle);
                    name_lbl.set_max_width_chars(30);
                    name_lbl.set_halign(gtk4::Align::Start);
                    row.append(&play_btn);
                    row.append(&ext_btn);
                    media_box.append(&name_lbl);
                    media_box.append(&row);
                    bubble.append(&media_box);

                    {
                        let ctx_bg = self.ctx.clone();
                        let mxc = mxc_url.clone();
                        let fname = msg.filename.clone().or_else(|| Some(msg.body.clone()));
                        let mime = msg.mime_type.clone();
                        let box_ref = media_box.clone();
                        let btn_ref = play_btn.clone();
                        play_btn.connect_clicked(move |_| {
                            btn_ref.set_sensitive(false);
                            btn_ref.set_label("Download…");
                            let ctx_dl = ctx_bg.clone();
                            let ctx_err = ctx_bg.clone();
                            let mxc_dl = mxc.clone();
                            let fname_dl = fname.clone();
                            let mime_dl = mime.clone();
                            let box_ui = box_ref.clone();
                            let btn_ui = btn_ref.clone();
                            let (tx, mut rx) = tokio::sync::mpsc::unbounded_channel::<Result<std::path::PathBuf, String>>();
                            ctx_bg.runtime.spawn(async move {
                                let res = fetch_or_cached_media(ctx_dl, mxc_dl, fname_dl, mime_dl).await;
                                let _ = tx.send(res);
                            });
                            gtk4::glib::spawn_future_local(async move {
                                if let Some(res) = rx.recv().await {
                                    match res {
                                        Ok(path) => {
                                            while let Some(c) = box_ui.first_child() {
                                                box_ui.remove(&c);
                                            }
                                            let media = gtk4::MediaFile::for_filename(&path);
                                            media.play();
                                            let controls = gtk4::MediaControls::new(Some(&media));
                                            controls.set_size_request(260, -1);
                                            box_ui.append(&controls);

                                            let open_ext = gtk4::Button::with_label("Apri nel player di sistema");
                                            open_ext.add_css_class("flat");
                                            open_ext.set_halign(gtk4::Align::Start);
                                            let p = path.clone();
                                            open_ext.connect_clicked(move |_| open_file_externally(&p));
                                            box_ui.append(&open_ext);
                                        }
                                        Err(err) => {
                                            btn_ui.set_sensitive(true);
                                            btn_ui.set_label("▶ Ascolta audio");
                                            ctx_err.emit(UiEvent::ErrorToast(format!("Errore audio: {err}")));
                                        }
                                    }
                                }
                            });
                        });
                    }
                    {
                        let ctx_bg = self.ctx.clone();
                        let mxc = mxc_url.clone();
                        let fname = msg.filename.clone().or_else(|| Some(msg.body.clone()));
                        let mime = msg.mime_type.clone();
                        ext_btn.connect_clicked(move |_| {
                            let ctx_dl = ctx_bg.clone();
                            let mxc_dl = mxc.clone();
                            let fname_dl = fname.clone();
                            let mime_dl = mime.clone();
                            let (tx, mut rx) = tokio::sync::mpsc::unbounded_channel::<Result<std::path::PathBuf, String>>();
                            ctx_bg.runtime.spawn(async move {
                                let res = fetch_or_cached_media(ctx_dl, mxc_dl, fname_dl, mime_dl).await;
                                let _ = tx.send(res);
                            });
                            let ctx_err = ctx_bg.clone();
                            gtk4::glib::spawn_future_local(async move {
                                if let Some(res) = rx.recv().await {
                                    match res {
                                        Ok(path) => open_file_externally(&path),
                                        Err(err) => ctx_err.emit(UiEvent::ErrorToast(format!("Errore audio: {err}"))),
                                    }
                                }
                            });
                        });
                    }
                }
                MessageKind::File => {
                    let row = gtk4::Box::new(gtk4::Orientation::Horizontal, 8);
                    let open_btn = gtk4::Button::with_label(&format!(
                        "📎 {}",
                        msg.filename.as_deref().unwrap_or(&msg.body)
                    ));
                    open_btn.add_css_class("confluo-cmd-chip");
                    row.append(&open_btn);
                    bubble.append(&row);

                    let ctx_bg = self.ctx.clone();
                    let mxc = mxc_url.clone();
                    let fname = msg.filename.clone().or_else(|| Some(msg.body.clone()));
                    let mime = msg.mime_type.clone();
                    open_btn.connect_clicked(move |_| {
                        let ctx_dl = ctx_bg.clone();
                        let mxc_dl = mxc.clone();
                        let fname_dl = fname.clone();
                        let mime_dl = mime.clone();
                        let (tx, mut rx) = tokio::sync::mpsc::unbounded_channel::<Result<std::path::PathBuf, String>>();
                        ctx_bg.runtime.spawn(async move {
                            let res = fetch_or_cached_media(ctx_dl, mxc_dl, fname_dl, mime_dl).await;
                            let _ = tx.send(res);
                        });
                        let ctx_err = ctx_bg.clone();
                        gtk4::glib::spawn_future_local(async move {
                            if let Some(res) = rx.recv().await {
                                match res {
                                    Ok(path) => open_file_externally(&path),
                                    Err(err) => ctx_err.emit(UiEvent::ErrorToast(format!("Errore file: {err}"))),
                                }
                            }
                        });
                    });
                }
                _ => {
                    let body_lbl = gtk4::Label::new(Some(&msg.body));
                    body_lbl.set_wrap(true);
                    body_lbl.set_wrap_mode(gtk4::pango::WrapMode::WordChar);
                    body_lbl.set_max_width_chars(58);
                    body_lbl.set_xalign(0.0);
                    body_lbl.set_selectable(true);
                    bubble.append(&body_lbl);
                }
            }
        } else {
            let display_body = match msg.kind {
                MessageKind::Image => format!("🖼️ {}", msg.body),
                MessageKind::Video => format!("🎬 {}", msg.body),
                MessageKind::Audio => format!("🎵 {}", msg.body),
                MessageKind::File => format!("📎 {}", msg.body),
                _ => msg.body.clone(),
            };
            let body_lbl = gtk4::Label::new(Some(&display_body));
            body_lbl.set_wrap(true);
            body_lbl.set_wrap_mode(gtk4::pango::WrapMode::WordChar);
            body_lbl.set_max_width_chars(58);
            body_lbl.set_xalign(0.0);
            body_lbl.set_selectable(true);
            bubble.append(&body_lbl);
        }

        if msg.kind == MessageKind::Audio {
            if let (Some(event_id), Some(media_url)) =
                (msg.event_id.clone(), msg.media_url.clone())
            {
                let (transcription, is_transcribing, tx_error, auto_tx) = {
                    let data = self.ctx.data.lock().unwrap();
                    (
                        data.transcriptions.get(&event_id).cloned(),
                        data.transcribing_events.contains(&event_id),
                        data.transcription_errors.get(&event_id).cloned(),
                        data.settings.auto_transcribe_audio,
                    )
                };

                if let Some(text) = transcription {
                    let tx_box = gtk4::Box::new(gtk4::Orientation::Vertical, 2);
                    tx_box.add_css_class("confluo-reply-quote");
                    tx_box.set_margin_top(4);
                    let tx_lbl = gtk4::Label::new(Some(&text));
                    tx_lbl.set_wrap(true);
                    tx_lbl.set_wrap_mode(gtk4::pango::WrapMode::WordChar);
                    tx_lbl.set_max_width_chars(56);
                    tx_lbl.set_xalign(0.0);
                    tx_lbl.set_selectable(true);
                    tx_box.append(&tx_lbl);
                    bubble.append(&tx_box);
                } else if is_transcribing {
                    let status_lbl = gtk4::Label::new(Some("Trascrizione in corso..."));
                    status_lbl.add_css_class("confluo-caption");
                    status_lbl.set_halign(gtk4::Align::Start);
                    bubble.append(&status_lbl);
                } else {
                    if auto_tx && tx_error.is_none() {
                        self.request_transcription(
                            event_id.clone(),
                            media_url.clone(),
                            msg.body.clone(),
                            msg.mime_type.clone(),
                        );
                    }
                    let row_box = gtk4::Box::new(gtk4::Orientation::Horizontal, 8);
                    row_box.set_margin_top(4);
                    let btn_label = if tx_error.is_some() {
                        "Riprova trascrizione"
                    } else {
                        "Trascrivi"
                    };
                    let tx_btn = gtk4::Button::with_label(btn_label);
                    tx_btn.add_css_class("flat");
                    let mw_tx = self.clone();
                    let ev_clone = event_id.clone();
                    let url_clone = media_url.clone();
                    let fname = msg.body.clone();
                    let mime = msg.mime_type.clone();
                    tx_btn.connect_clicked(move |_| {
                        mw_tx.request_transcription(
                            ev_clone.clone(),
                            url_clone.clone(),
                            fname.clone(),
                            mime.clone(),
                        );
                    });
                    row_box.append(&tx_btn);
                    if let Some(err) = tx_error {
                        let err_lbl = gtk4::Label::new(Some(&err));
                        err_lbl.add_css_class("confluo-caption");
                        err_lbl.set_ellipsize(gtk4::pango::EllipsizeMode::End);
                        err_lbl.set_max_width_chars(36);
                        row_box.append(&err_lbl);
                    }
                    bubble.append(&row_box);
                }
            }
        }

        let meta_row = gtk4::Box::new(gtk4::Orientation::Horizontal, 6);
        meta_row.set_halign(gtk4::Align::End);
        let mut meta_txt = format_timestamp_ms(msg.timestamp_ms);
        if msg.is_edited {
            meta_txt.push_str(" • modificato");
        }
        let meta_lbl = gtk4::Label::new(Some(&meta_txt));
        meta_lbl.add_css_class("confluo-caption");
        meta_row.append(&meta_lbl);
        bubble.append(&meta_row);

        // Right-click menu on bubble
        if msg.event_id.is_some() && msg.kind != MessageKind::Redacted {
            let click_right = gtk4::GestureClick::builder().button(3).build();
            let mw_ctx = self.clone();
            let msg_clone = msg.clone();
            let bubble_ref = bubble.clone();
            click_right.connect_pressed(move |_, _, x, y| {
                mw_ctx.show_message_context_popover(&bubble_ref, &msg_clone, x as i32, y as i32);
            });
            bubble.add_controller(click_right);
        }

        outer.append(&bubble);

        // Reactions row
        if !msg.reactions.is_empty() {
            let react_row = gtk4::Box::new(gtk4::Orientation::Horizontal, 4);
            react_row.set_halign(if msg.is_own {
                gtk4::Align::End
            } else {
                gtk4::Align::Start
            });
            for r in &msg.reactions {
                let pill = gtk4::Label::new(Some(&format!("{} {}", r.emoji, r.count)));
                pill.add_css_class("confluo-reaction-pill");
                if r.reacted_by_me {
                    pill.add_css_class("mine");
                }
                react_row.append(&pill);
            }
            outer.append(&react_row);
        }

        outer
    }

    fn request_transcription(
        self: &Rc<Self>,
        event_id: String,
        mxc_url: String,
        filename: String,
        mime_type: Option<String>,
    ) {
        let (creds, stt_override) = {
            let mut data = self.ctx.data.lock().unwrap();
            if data.transcriptions.contains_key(&event_id)
                || data.transcribing_events.contains(&event_id)
            {
                return;
            }
            data.transcribing_events.insert(event_id.clone());
            data.transcription_errors.remove(&event_id);
            (data.credentials.clone(), data.settings.stt_base_url.clone())
        };
        let Some(creds) = creds else {
            self.ctx.emit(UiEvent::TranscriptionFailed {
                event_id,
                error: "Sessione non attiva".into(),
            });
            return;
        };
        let ctx_bg = self.ctx.clone();
        let base_url = resolve_stt_base_url(&creds.homeserver, &stt_override);
        self.ctx.runtime.spawn(async move {
            if let Some(cached) = ctx_bg
                .stt
                .get_cached(&base_url, &creds.access_token, &event_id)
                .await
            {
                ctx_bg.emit(UiEvent::TranscriptionReady {
                    event_id,
                    text: cached,
                });
                return;
            }
            let bytes = match ctx_bg.matrix.download_media(&creds, &mxc_url).await {
                Ok(b) => b,
                Err(err) => {
                    ctx_bg.emit(UiEvent::TranscriptionFailed {
                        event_id,
                        error: format!("Download audio fallito: {err}"),
                    });
                    return;
                }
            };
            match ctx_bg
                .stt
                .transcribe(
                    &base_url,
                    &creds.access_token,
                    bytes,
                    &filename,
                    mime_type.as_deref(),
                    Some(&event_id),
                )
                .await
            {
                Ok(text) => ctx_bg.emit(UiEvent::TranscriptionReady { event_id, text }),
                Err(err) => ctx_bg.emit(UiEvent::TranscriptionFailed {
                    event_id,
                    error: err.to_string(),
                }),
            }
        });
    }

    fn show_message_context_popover(
        self: &Rc<Self>,
        anchor: &gtk4::Box,
        msg: &ChatMessage,
        x: i32,
        y: i32,
    ) {
        let Some(event_id) = msg.event_id.clone() else {
            return;
        };
        let popover = gtk4::Popover::new();
        popover.set_parent(anchor);
        popover.set_pointing_to(Some(&gdk::Rectangle::new(x, y, 1, 1)));

        let menu = gtk4::Box::new(gtk4::Orientation::Vertical, 4);
        menu.set_margin_top(6);
        menu.set_margin_bottom(6);
        menu.set_margin_start(6);
        menu.set_margin_end(6);

        // Quick reactions bar
        let emoji_row = gtk4::Box::new(gtk4::Orientation::Horizontal, 4);
        for emoji in ["❤️", "👍", "😂", "🔥"] {
            let btn = gtk4::Button::with_label(emoji);
            btn.add_css_class("flat");
            let mw = self.clone();
            let rid = msg.room_id.clone();
            let eid = event_id.clone();
            let em = emoji.to_string();
            let pop = popover.clone();
            btn.connect_clicked(move |_| {
                pop.popdown();
                let creds = mw.ctx.data.lock().unwrap().credentials.clone();
                if let Some(creds) = creds {
                    let ctx = mw.ctx.clone();
                    let rid = rid.clone();
                    let eid = eid.clone();
                    let em = em.clone();
                    ctx.runtime.spawn(async move {
                        let _ = ctx.matrix.send_reaction(&creds, &rid, &eid, &em).await;
                    });
                }
            });
            emoji_row.append(&btn);
        }
        menu.append(&emoji_row);

        let copy_btn = gtk4::Button::with_label("Copia");
        copy_btn.add_css_class("flat");
        {
            let mw = self.clone();
            let body = msg.body.clone();
            let pop = popover.clone();
            copy_btn.connect_clicked(move |_| {
                pop.popdown();
                if let Some(display) = gdk::Display::default() {
                    display.clipboard().set_text(&body);
                    mw.ctx.emit(UiEvent::InfoToast("Messaggio copiato negli appunti".into()));
                }
            });
        }
        menu.append(&copy_btn);

        let reply_btn = gtk4::Button::with_label("Rispondi");
        reply_btn.add_css_class("flat");
        {
            let mw = self.clone();
            let eid = event_id.clone();
            let sender = msg.sender_name.clone();
            let preview = msg.body.clone();
            let pop = popover.clone();
            reply_btn.connect_clicked(move |_| {
                pop.popdown();
                mw.set_composer_mode(ComposerMode::Reply {
                    event_id: eid.clone(),
                    sender: sender.clone(),
                    preview: preview.clone(),
                });
                mw.composer_view.grab_focus();
            });
        }
        menu.append(&reply_btn);

        if msg.is_own {
            let edit_btn = gtk4::Button::with_label("Modifica");
            edit_btn.add_css_class("flat");
            let mw = self.clone();
            let eid = event_id.clone();
            let orig = msg.body.clone();
            let pop = popover.clone();
            edit_btn.connect_clicked(move |_| {
                pop.popdown();
                mw.set_composer_mode(ComposerMode::Edit {
                    event_id: eid.clone(),
                    original_body: orig.clone(),
                });
                mw.composer_view.buffer().set_text(&orig);
                mw.composer_view.grab_focus();
            });
            menu.append(&edit_btn);

            let del_btn = gtk4::Button::with_label("Elimina");
            del_btn.add_css_class("flat");
            del_btn.add_css_class("destructive-action");
            let mw = self.clone();
            let rid = msg.room_id.clone();
            let eid = event_id;
            let pop = popover.clone();
            del_btn.connect_clicked(move |_| {
                pop.popdown();
                let creds = mw.ctx.data.lock().unwrap().credentials.clone();
                if let Some(creds) = creds {
                    let ctx_bg = mw.ctx.clone();
                    let rid = rid.clone();
                    let eid = eid.clone();
                    mw.ctx.runtime.spawn(async move {
                        if let Err(err) = ctx_bg.matrix.redact_event(&creds, &rid, &eid, None).await {
                            ctx_bg.emit(UiEvent::ErrorToast(format!("Eliminazione fallita: {err}")));
                        }
                    });
                }
            });
            menu.append(&del_btn);
        }

        popover.set_child(Some(&menu));
        popover.connect_closed(|p| p.unparent());
        popover.popup();
    }

    fn set_composer_mode(&self, mode: ComposerMode) {
        match &mode {
            ComposerMode::Normal => {
                self.context_banner.set_visible(false);
            }
            ComposerMode::Reply { sender, preview, .. } => {
                self.context_banner_label
                    .set_text(&format!("Risposta a {sender}: {preview}"));
                self.context_banner.set_visible(true);
            }
            ComposerMode::Edit { original_body, .. } => {
                self.context_banner_label
                    .set_text(&format!("Modifica messaggio: {original_body}"));
                self.context_banner.set_visible(true);
            }
        }
        self.ctx.data.lock().unwrap().composer_mode = mode;
    }

    fn stage_pending_attachment(&self, att: PendingAttachment) {
        while let Some(child) = self.attachment_preview_box.first_child() {
            self.attachment_preview_box.remove(&child);
        }
        if att.mime.starts_with("image/") {
            let gbytes = gtk4::glib::Bytes::from(&att.bytes);
            if let Ok(texture) = gdk::Texture::from_bytes(&gbytes) {
                let pic = gtk4::Picture::for_paintable(&texture);
                pic.set_size_request(48, 48);
                pic.set_can_shrink(true);
                pic.set_content_fit(gtk4::ContentFit::Cover);
                self.attachment_preview_box.append(&pic);
            } else {
                let icon = gtk4::Image::from_icon_name("image-x-generic-symbolic");
                icon.set_pixel_size(32);
                self.attachment_preview_box.append(&icon);
            }
        } else {
            let icon_name = if att.mime.starts_with("video/") {
                "video-x-generic-symbolic"
            } else if att.mime.starts_with("audio/") {
                "audio-x-generic-symbolic"
            } else {
                "mail-attachment-symbolic"
            };
            let icon = gtk4::Image::from_icon_name(icon_name);
            icon.set_pixel_size(32);
            self.attachment_preview_box.append(&icon);
        }

        self.attachment_title_label.set_text(&att.filename);
        let size_label = format_file_size(att.bytes.len());
        self.attachment_meta_label.set_text(&format!(
            "{} • {} • Invio per spedire, Esc per annullare",
            att.mime, size_label
        ));
        *self.pending_attachment.borrow_mut() = Some(att);
        self.attachment_banner.set_visible(true);
        self.composer_view.grab_focus();
    }

    fn clear_pending_attachment(&self) {
        *self.pending_attachment.borrow_mut() = None;
        while let Some(child) = self.attachment_preview_box.first_child() {
            self.attachment_preview_box.remove(&child);
        }
        self.attachment_banner.set_visible(false);
    }

    fn submit_composer(&self) {
        let buffer = self.composer_view.buffer();
        let text = buffer
            .text(&buffer.start_iter(), &buffer.end_iter(), false)
            .to_string();
        let trimmed = text.trim().to_string();
        let pending = self.pending_attachment.borrow_mut().take();
        if pending.is_some() {
            while let Some(child) = self.attachment_preview_box.first_child() {
                self.attachment_preview_box.remove(&child);
            }
            self.attachment_banner.set_visible(false);
        }

        if let Some(att) = pending {
            Self::send_media_bytes_with_ctx(self.ctx.clone(), att.filename, att.mime, att.bytes);
            if trimmed.is_empty() {
                return;
            }
        }

        if trimmed.is_empty() {
            return;
        }
        buffer.set_text("");

        let (creds, room_id, mode) = {
            let mut data = self.ctx.data.lock().unwrap();
            let mode = std::mem::replace(&mut data.composer_mode, ComposerMode::Normal);
            (data.credentials.clone(), data.selected_room_id.clone(), mode)
        };
        self.context_banner.set_visible(false);

        let (Some(creds), Some(room_id)) = (creds, room_id) else {
            return;
        };
        let ctx_bg = self.ctx.clone();
        self.ctx.runtime.spawn(async move {
            let res = match mode {
                ComposerMode::Normal => ctx_bg.matrix.send_text(&creds, &room_id, &trimmed).await,
                ComposerMode::Reply { event_id, .. } => {
                    ctx_bg.matrix
                        .send_reply(&creds, &room_id, &event_id, &trimmed)
                        .await
                }
                ComposerMode::Edit { event_id, .. } => {
                    ctx_bg.matrix
                        .edit_message(&creds, &room_id, &event_id, &trimmed)
                        .await
                }
            };
            if let Err(err) = res {
                ctx_bg.emit(UiEvent::ErrorToast(format!("Invio fallito: {err}")));
            }
        });
    }

    fn send_plain_text(&self, text: &str) {
        let (creds, room_id) = {
            let data = self.ctx.data.lock().unwrap();
            (data.credentials.clone(), data.selected_room_id.clone())
        };
        let (Some(creds), Some(room_id)) = (creds, room_id) else {
            return;
        };
        let ctx_bg = self.ctx.clone();
        let body = text.to_string();
        self.ctx.runtime.spawn(async move {
            if let Err(err) = ctx_bg.matrix.send_text(&creds, &room_id, &body).await {
                ctx_bg.emit(UiEvent::ErrorToast(format!("Invio comando fallito: {err}")));
            }
        });
    }

    fn try_paste_clipboard_media(&self) -> bool {
        let has_active_room = self.ctx.data.lock().unwrap().selected_room_id.is_some();
        if !has_active_room {
            return false;
        }
        let Some(display) = gdk::Display::default() else {
            return false;
        };
        let clipboard = display.clipboard();
        let formats = clipboard.formats();

        if formats.contains_type(gdk::FileList::static_type()) {
            let ctx = self.ctx.clone();
            clipboard.read_value_async(
                gdk::FileList::static_type(),
                gtk4::glib::Priority::DEFAULT,
                gio::Cancellable::NONE,
                move |res| {
                    if let Ok(value) = res {
                        if let Ok(file_list) = value.get::<gdk::FileList>() {
                            let paths: Vec<std::path::PathBuf> = file_list
                                .files()
                                .into_iter()
                                .filter_map(|f| f.path())
                                .collect();
                            if paths.len() == 1 {
                                Self::stage_file_path_with_ctx(ctx.clone(), paths[0].clone());
                            } else {
                                for path in paths {
                                    Self::send_file_path_with_ctx(ctx.clone(), path);
                                }
                            }
                        }
                    }
                },
            );
            return true;
        }

        let has_image = formats.contains_type(gdk::Texture::static_type())
            || formats.contain_mime_type("image/png")
            || formats.contain_mime_type("image/jpeg")
            || formats.contain_mime_type("image/webp")
            || formats.contain_mime_type("image/bmp");
        if has_image {
            let ctx = self.ctx.clone();
            clipboard.read_texture_async(gio::Cancellable::NONE, move |res| {
                match res {
                    Ok(Some(texture)) => {
                        let png_bytes = texture.save_to_png_bytes();
                        let ts = chrono::Local::now().format("%Y%m%d-%H%M%S");
                        let filename = format!("immagine-{ts}.png");
                        ctx.emit(UiEvent::StageAttachment(PendingAttachment {
                            filename,
                            mime: "image/png".to_string(),
                            bytes: png_bytes.to_vec(),
                        }));
                    }
                    Ok(None) => {}
                    Err(err) => {
                        ctx.emit(UiEvent::ErrorToast(format!(
                            "Impossibile leggere immagine dagli appunti: {err}"
                        )));
                    }
                }
            });
            return true;
        }

        false
    }

    fn stage_file_path(&self, path: std::path::PathBuf) {
        Self::stage_file_path_with_ctx(self.ctx.clone(), path);
    }

    fn stage_file_path_with_ctx(ctx: AppContext, path: std::path::PathBuf) {
        let has_session = {
            let data = ctx.data.lock().unwrap();
            data.credentials.is_some() && data.selected_room_id.is_some()
        };
        if !has_session {
            return;
        }
        let ctx_bg = ctx.clone();
        ctx.runtime.spawn(async move {
            match tokio::fs::read(&path).await {
                Ok(bytes) => {
                    let filename = path
                        .file_name()
                        .and_then(|s| s.to_str())
                        .unwrap_or("allegato")
                        .to_string();
                    let mime = guess_mime(&filename).to_string();
                    ctx_bg.emit(UiEvent::StageAttachment(PendingAttachment {
                        filename,
                        mime,
                        bytes,
                    }));
                }
                Err(err) => ctx_bg.emit(UiEvent::ErrorToast(format!(
                    "Impossibile leggere il file: {err}"
                ))),
            }
        });
    }

    fn send_file_path(&self, path: std::path::PathBuf) {
        Self::send_file_path_with_ctx(self.ctx.clone(), path);
    }

    fn send_file_path_with_ctx(ctx: AppContext, path: std::path::PathBuf) {
        let (creds, room_id) = {
            let data = ctx.data.lock().unwrap();
            (data.credentials.clone(), data.selected_room_id.clone())
        };
        let (Some(_), Some(_)) = (creds, room_id) else {
            return;
        };
        let ctx_bg = ctx.clone();
        ctx.runtime.spawn(async move {
            match tokio::fs::read(&path).await {
                Ok(bytes) => {
                    let filename = path
                        .file_name()
                        .and_then(|s| s.to_str())
                        .unwrap_or("allegato")
                        .to_string();
                    let mime = guess_mime(&filename).to_string();
                    Self::send_media_bytes_with_ctx(ctx_bg, filename, mime, bytes);
                }
                Err(err) => ctx_bg.emit(UiEvent::ErrorToast(format!(
                    "Impossibile leggere il file: {err}"
                ))),
            }
        });
    }

    fn send_media_bytes_with_ctx(ctx: AppContext, filename: String, mime: String, bytes: Vec<u8>) {
        let (creds, room_id) = {
            let data = ctx.data.lock().unwrap();
            (data.credentials.clone(), data.selected_room_id.clone())
        };
        let (Some(creds), Some(room_id)) = (creds, room_id) else {
            return;
        };
        let ctx_bg = ctx.clone();
        ctx.runtime.spawn(async move {
            let size = bytes.len();
            match ctx_bg
                .matrix
                .upload_media(&creds, &filename, &mime, bytes)
                .await
            {
                Ok(mxc) => {
                    if let Err(err) = ctx_bg
                        .matrix
                        .send_media_message(&creds, &room_id, &mxc, &filename, &mime, size)
                        .await
                    {
                        ctx_bg.emit(UiEvent::ErrorToast(format!(
                            "Invio allegato fallito: {err}"
                        )));
                    } else {
                        ctx_bg.emit(UiEvent::InfoToast(format!("Allegato inviato: {filename}")));
                    }
                }
                Err(err) => ctx_bg.emit(UiEvent::ErrorToast(format!(
                    "Upload fallito: {err}"
                ))),
            }
        });
    }

    fn open_file_attachment_dialog(&self) {
        let dialog = gtk4::FileDialog::builder()
            .title("Seleziona file da inviare")
            .build();
        let ctx = self.ctx.clone();
        dialog.open(Some(&self.window), gio::Cancellable::NONE, move |res| {
            let Ok(file) = res else {
                return;
            };
            let Some(path) = file.path() else {
                return;
            };
            Self::stage_file_path_with_ctx(ctx, path);
        });
    }

    fn paginate_current_room(&self) {
        let (creds, room_id, prev_batch) = {
            let data = self.ctx.data.lock().unwrap();
            let rid = data.selected_room_id.clone();
            let pb = rid.as_ref().and_then(|id| data.prev_batches.get(id).cloned());
            (data.credentials.clone(), rid, pb)
        };
        let (Some(creds), Some(room_id), Some(from)) = (creds, room_id, prev_batch) else {
            return;
        };
        let ctx_bg = self.ctx.clone();
        self.ctx.runtime.spawn(async move {
            match ctx_bg.matrix.paginate_messages(&creds, &room_id, &from, 30).await {
                Ok((messages, prev_batch)) => {
                    ctx_bg.emit(UiEvent::OlderMessagesLoaded {
                        room_id,
                        messages,
                        prev_batch,
                    });
                }
                Err(err) => {
                    ctx_bg.emit(UiEvent::ErrorToast(format!(
                        "Caricamento cronologia fallito: {err}"
                    )));
                }
            }
        });
    }

    fn open_new_chat_dialog(self: &Rc<Self>) {
        let dlg = adw::Window::builder()
            .transient_for(&self.window)
            .modal(true)
            .title("Nuova chat")
            .default_width(440)
            .default_height(460)
            .build();

        let toolbar = adw::ToolbarView::new();
        let header = adw::HeaderBar::new();
        header.set_title_widget(Some(&adw::WindowTitle::new("Nuova chat", "Cerca utenti Matrix")));
        toolbar.add_top_bar(&header);

        let body = gtk4::Box::new(gtk4::Orientation::Vertical, 12);
        body.set_margin_top(14);
        body.set_margin_bottom(14);
        body.set_margin_start(14);
        body.set_margin_end(14);

        let entry = gtk4::SearchEntry::new();
        entry.set_placeholder_text(Some("Nome o @utente:server.tld"));
        entry.add_css_class("confluo-search-entry");
        body.append(&entry);

        let results = gtk4::ListBox::new();
        results.add_css_class("boxed-list");
        let scroll = gtk4::ScrolledWindow::builder()
            .vexpand(true)
            .hscrollbar_policy(gtk4::PolicyType::Never)
            .build();
        scroll.set_child(Some(&results));
        body.append(&scroll);

        *self.search_results_list.borrow_mut() = Some(results.clone());

        let ctx_search = self.ctx.clone();
        entry.connect_search_changed(move |e| {
            let q = e.text().to_string();
            if q.trim().len() < 2 {
                return;
            }
            let creds = ctx_search.data.lock().unwrap().credentials.clone();
            if let Some(creds) = creds {
                let ctx_bg = ctx_search.clone();
                ctx_search.runtime.spawn(async move {
                    if let Ok(hits) = ctx_bg.matrix.search_users(&creds, &q, 15).await {
                        ctx_bg.emit(UiEvent::UserSearchResults(hits));
                    }
                });
            }
        });

        let dlg_close = dlg.clone();
        let ctx_dm = self.ctx.clone();
        entry.connect_activate(move |e| {
            let uid = e.text().trim().to_string();
            if uid.starts_with('@') && uid.contains(':') {
                let creds = ctx_dm.data.lock().unwrap().credentials.clone();
                if let Some(creds) = creds {
                    let ctx_bg = ctx_dm.clone();
                    ctx_dm.runtime.spawn(async move {
                        match ctx_bg.matrix.create_direct_room(&creds, &uid).await {
                            Ok(rid) => ctx_bg.emit(UiEvent::RoomOpened(rid)),
                            Err(err) => ctx_bg.emit(UiEvent::ErrorToast(err.to_string())),
                        }
                    });
                    dlg_close.close();
                }
            }
        });

        let list_slot = self.search_results_list.clone();
        dlg.connect_close_request(move |_| {
            *list_slot.borrow_mut() = None;
            gtk4::glib::Propagation::Proceed
        });

        toolbar.set_content(Some(&body));
        dlg.set_content(Some(&toolbar));
        dlg.present();
    }

    fn populate_user_search_results(&self, list: &gtk4::ListBox, hits: Vec<UserSearchHit>) {
        while let Some(c) = list.first_child() {
            list.remove(&c);
        }
        for hit in hits {
            let title = hit.display_name.as_deref().unwrap_or(&hit.user_id);
            let row = adw::ActionRow::builder()
                .title(title)
                .subtitle(&hit.user_id)
                .activatable(true)
                .build();
            let ctx = self.ctx.clone();
            let uid = hit.user_id.clone();
            let list_ref = list.clone();
            row.connect_activated(move |_| {
                let creds = ctx.data.lock().unwrap().credentials.clone();
                if let Some(creds) = creds {
                    let ctx_bg = ctx.clone();
                    let uid = uid.clone();
                    ctx.runtime.spawn(async move {
                        match ctx_bg.matrix.create_direct_room(&creds, &uid).await {
                            Ok(rid) => ctx_bg.emit(UiEvent::RoomOpened(rid)),
                            Err(err) => ctx_bg.emit(UiEvent::ErrorToast(err.to_string())),
                        }
                    });
                }
                if let Some(root) = list_ref.root() {
                    if let Ok(win) = root.downcast::<gtk4::Window>() {
                        win.close();
                    }
                }
            });
            list.append(&row);
        }
    }
}

fn make_rail_button(icon_name: &str, tooltip: &str, active: bool) -> gtk4::Button {
    let btn = gtk4::Button::from_icon_name(icon_name);
    btn.set_tooltip_text(Some(tooltip));
    btn.add_css_class("confluo-rail-btn");
    if active {
        btn.add_css_class("active");
    }
    btn
}

fn make_seg_button(label: &str, active: bool) -> gtk4::Button {
    let btn = gtk4::Button::with_label(label);
    btn.add_css_class("confluo-seg-btn");
    if active {
        btn.add_css_class("active");
    }
    btn
}

fn make_filter_chip(net: Option<BridgeNetwork>, active: bool) -> gtk4::Button {
    let btn = gtk4::Button::new();
    btn.add_css_class("confluo-filter-chip");
    if active {
        btn.add_css_class("active");
    }
    let hbox = gtk4::Box::new(gtk4::Orientation::Horizontal, 6);
    if let Some(network) = net {
        let dot = gtk4::Box::new(gtk4::Orientation::Horizontal, 0);
        dot.add_css_class(&format!("net-dot-{}", network.short_label().to_lowercase()));
        dot.set_valign(gtk4::Align::Center);
        hbox.append(&dot);
        hbox.append(&gtk4::Label::new(Some(network.display_name())));
    } else {
        hbox.append(&gtk4::Label::new(Some("Tutte")));
    }
    btn.set_child(Some(&hbox));
    btn
}

fn extension_for_media(filename: Option<&str>, mime_type: Option<&str>) -> &'static str {
    if let Some(name) = filename {
        let lower = name.to_lowercase();
        for ext in [
            "png", "jpg", "jpeg", "webp", "gif", "bmp", "mp4", "mov", "webm", "mkv", "avi",
            "mp3", "ogg", "opus", "wav", "m4a", "flac", "pdf", "zip", "txt",
        ] {
            if lower.ends_with(&format!(".{ext}")) {
                return ext;
            }
        }
    }
    match mime_type.unwrap_or("").to_lowercase().as_str() {
        "image/png" => "png",
        "image/jpeg" => "jpg",
        "image/webp" => "webp",
        "image/gif" => "gif",
        "video/mp4" => "mp4",
        "video/quicktime" => "mov",
        "video/webm" => "webm",
        "audio/mpeg" => "mp3",
        "audio/ogg" | "audio/opus" => "ogg",
        "audio/wav" => "wav",
        "audio/mp4" => "m4a",
        "application/pdf" => "pdf",
        _ => "bin",
    }
}

fn media_cache_path(
    mxc_url: &str,
    filename: Option<&str>,
    mime_type: Option<&str>,
) -> std::path::PathBuf {
    let dir = gtk4::glib::user_cache_dir().join("confluo").join("media");
    let safe_key: String = mxc_url
        .trim_start_matches("mxc://")
        .chars()
        .map(|c| if c.is_ascii_alphanumeric() { c } else { '_' })
        .collect();
    let ext = extension_for_media(filename, mime_type);
    dir.join(format!("{safe_key}.{ext}"))
}

async fn fetch_or_cached_media(
    ctx: AppContext,
    mxc_url: String,
    filename: Option<String>,
    mime_type: Option<String>,
) -> Result<std::path::PathBuf, String> {
    let path = media_cache_path(&mxc_url, filename.as_deref(), mime_type.as_deref());
    if tokio::fs::try_exists(&path).await.unwrap_or(false) {
        return Ok(path);
    }
    let creds = ctx
        .data
        .lock()
        .unwrap()
        .credentials
        .clone()
        .ok_or_else(|| "Sessione non autenticata".to_string())?;
    let bytes = ctx
        .matrix
        .download_media(&creds, &mxc_url)
        .await
        .map_err(|e| e.to_string())?;
    if let Some(parent) = path.parent() {
        let _ = tokio::fs::create_dir_all(parent).await;
    }
    tokio::fs::write(&path, &bytes)
        .await
        .map_err(|e| e.to_string())?;
    Ok(path)
}

fn open_file_externally(path: &std::path::Path) {
    let uri = gio::File::for_path(path).uri();
    let _ = gio::AppInfo::launch_default_for_uri(&uri, gio::AppLaunchContext::NONE);
}

fn format_file_size(bytes: usize) -> String {
    if bytes < 1024 {
        format!("{bytes} B")
    } else if bytes < 1024 * 1024 {
        format!("{:.1} KB", bytes as f64 / 1024.0)
    } else {
        format!("{:.1} MB", bytes as f64 / (1024.0 * 1024.0))
    }
}

fn guess_mime(filename: &str) -> &'static str {
    let lower = filename.to_lowercase();
    if lower.ends_with(".png") {
        "image/png"
    } else if lower.ends_with(".jpg") || lower.ends_with(".jpeg") {
        "image/jpeg"
    } else if lower.ends_with(".webp") {
        "image/webp"
    } else if lower.ends_with(".gif") {
        "image/gif"
    } else if lower.ends_with(".bmp") {
        "image/bmp"
    } else if lower.ends_with(".heic") || lower.ends_with(".heif") {
        "image/heic"
    } else if lower.ends_with(".svg") {
        "image/svg+xml"
    } else if lower.ends_with(".mp4") || lower.ends_with(".m4v") {
        "video/mp4"
    } else if lower.ends_with(".mov") {
        "video/quicktime"
    } else if lower.ends_with(".webm") {
        "video/webm"
    } else if lower.ends_with(".mkv") {
        "video/x-matroska"
    } else if lower.ends_with(".avi") {
        "video/x-msvideo"
    } else if lower.ends_with(".mp3") {
        "audio/mpeg"
    } else if lower.ends_with(".ogg") || lower.ends_with(".opus") {
        "audio/ogg"
    } else if lower.ends_with(".wav") {
        "audio/wav"
    } else if lower.ends_with(".m4a") {
        "audio/mp4"
    } else if lower.ends_with(".flac") {
        "audio/flac"
    } else if lower.ends_with(".pdf") {
        "application/pdf"
    } else if lower.ends_with(".zip") {
        "application/zip"
    } else if lower.ends_with(".txt") {
        "text/plain"
    } else {
        "application/octet-stream"
    }
}
