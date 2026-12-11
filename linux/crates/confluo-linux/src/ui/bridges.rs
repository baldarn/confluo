use std::cell::RefCell;
use std::collections::{HashMap, HashSet};
use std::rc::Rc;

use confluo_core::{
    bridge_command_prefix, classify_bot_message, compose_phone_number,
    desktop_immediate_start_command, docker_profile_for, is_local_backend_configured,
    locate_local_setup_script, run_add_profile_with_telegram, supports_qr_and_phone,
    validate_telegram_credentials, BridgeCategory, BridgeNetwork, LogoutLoginEntry, MatrixSession,
    SetupEvent, SetupTarget, WizardPrompt, WizardReplyAction, COMMON_DIAL_CODES,
};
use gtk4::prelude::*;
use libadwaita as adw;
use libadwaita::prelude::*;

use crate::state::{AppContext, UiEvent};
use crate::ui::bridge_webview::open_bridge_login_webview;
use crate::ui::network_bg_class;

#[derive(Debug, Clone)]
enum WizardStep {
    ManageConnected { confirm_disconnect: bool, sync_sent: bool },
    SelectLogoutLogin { logins: Vec<LogoutLoginEntry> },
    ChoosingMethod,
    Connecting,
    WaitingReply,
    ShowingQr { bytes: Vec<u8> },
    Prompt(WizardPrompt),
    Success { account_label: Option<String> },
    DisconnectSuccess,
    Error { message: String },
}

struct ActiveWizard {
    network: BridgeNetwork,
    room_id: Option<String>,
    step: WizardStep,
    started_ms: i64,
    last_command: Option<String>,
    pending_after_mgmt: Option<String>,
    pending_after_cancel: Option<String>,
    retried_mgmt: bool,
    retried_cancel: bool,
    ignored_msg_ids: HashSet<String>,
    window: adw::Window,
    body_box: gtk4::Box,
}

pub struct BridgesView {
    pub root: gtk4::ScrolledWindow,
    content_box: gtk4::Box,
    ctx: AppContext,
    search_query: Rc<RefCell<String>>,
    selected_category: Rc<RefCell<Option<BridgeCategory>>>,
    wizard: Rc<RefCell<Option<ActiveWizard>>>,
}

impl BridgesView {
    pub fn new(ctx: AppContext) -> Self {
        let scrolled = gtk4::ScrolledWindow::builder()
            .hscrollbar_policy(gtk4::PolicyType::Automatic)
            .propagate_natural_width(false)
            .vexpand(true)
            .hexpand(true)
            .build();

        let clamp = adw::Clamp::new();
        clamp.set_maximum_size(1020);
        clamp.set_tightening_threshold(320);
        clamp.set_margin_top(16);
        clamp.set_margin_bottom(28);
        clamp.set_margin_start(14);
        clamp.set_margin_end(14);

        let content_box = gtk4::Box::new(gtk4::Orientation::Vertical, 18);
        clamp.set_child(Some(&content_box));
        scrolled.set_child(Some(&clamp));

        let view = Self {
            root: scrolled,
            content_box,
            ctx,
            search_query: Rc::new(RefCell::new(String::new())),
            selected_category: Rc::new(RefCell::new(None)),
            wizard: Rc::new(RefCell::new(None)),
        };
        view.refresh();
        view
    }

    pub fn refresh(&self) {
        self.rebuild_list();
    }

    fn rebuild_list(&self) {
        while let Some(child) = self.content_box.first_child() {
            self.content_box.remove(&child);
        }

        let (connected_nets, bot_room_by_net) = self.snapshot_source_state();
        let connected_count = BridgeNetwork::ALL
            .iter()
            .filter(|&&n| n != BridgeNetwork::Matrix && connected_nets.contains(&n))
            .count();

        // Header
        let header = gtk4::Box::new(gtk4::Orientation::Vertical, 4);
        let title_row = gtk4::Box::new(gtk4::Orientation::Horizontal, 10);
        let title = gtk4::Label::new(Some("Sorgenti"));
        title.add_css_class("title-1");
        title.set_halign(gtk4::Align::Start);
        title.set_wrap(true);
        title.set_xalign(0.0);
        title_row.append(&title);

        let counter = gtk4::Label::new(Some(&format!("{connected_count} collegate")));
        counter.add_css_class("confluo-status-pill");
        counter.add_css_class("connected");
        counter.set_valign(gtk4::Align::Center);
        title_row.append(&counter);

        let subtitle = gtk4::Label::new(Some(
            "Collega le tue app di messaggistica, social, marketplace e assistenti AI.",
        ));
        subtitle.add_css_class("confluo-muted");
        subtitle.set_halign(gtk4::Align::Start);
        subtitle.set_wrap(true);
        subtitle.set_xalign(0.0);
        header.append(&title_row);
        header.append(&subtitle);
        self.content_box.append(&header);

        // Search + category filter bar
        let controls = gtk4::Box::new(gtk4::Orientation::Vertical, 10);
        let search_entry = gtk4::SearchEntry::new();
        search_entry.set_placeholder_text(Some("Cerca un'app o un assistente AI..."));
        search_entry.set_text(&self.search_query.borrow());
        {
            let query_ref = self.search_query.clone();
            let this_content = self.content_box.clone();
            let ctx = self.ctx.clone();
            let cat_ref = self.selected_category.clone();
            let wiz_ref = self.wizard.clone();
            let root_ref = self.root.clone();
            search_entry.connect_search_changed(move |entry| {
                let text = entry.text().to_string();
                if *query_ref.borrow() != text {
                    *query_ref.borrow_mut() = text;
                    let view_handle = BridgesView {
                        root: root_ref.clone(),
                        content_box: this_content.clone(),
                        ctx: ctx.clone(),
                        search_query: query_ref.clone(),
                        selected_category: cat_ref.clone(),
                        wizard: wiz_ref.clone(),
                    };
                    view_handle.rebuild_sections_only();
                }
            });
        }
        controls.append(&search_entry);

        let filter_row = gtk4::Box::new(gtk4::Orientation::Horizontal, 8);
        let current_cat = *self.selected_category.borrow();
        filter_row.append(&self.make_category_chip("Tutti", None, current_cat.is_none()));
        for &cat in BridgeCategory::BRIDGE_CATEGORIES {
            filter_row.append(&self.make_category_chip(
                cat.label(),
                Some(cat),
                current_cat == Some(cat),
            ));
        }
        controls.append(&filter_row);
        self.content_box.append(&controls);

        let sections_box = gtk4::Box::new(gtk4::Orientation::Vertical, 20);
        sections_box.set_widget_name("confluo-sources-sections");
        self.populate_sections(&sections_box, &connected_nets, &bot_room_by_net);
        self.content_box.append(&sections_box);
    }

    fn rebuild_sections_only(&self) {
        let (connected_nets, bot_room_by_net) = self.snapshot_source_state();
        let mut child = self.content_box.first_child();
        while let Some(widget) = child {
            if widget.widget_name() == "confluo-sources-sections" {
                if let Ok(sections_box) = widget.downcast::<gtk4::Box>() {
                    while let Some(s) = sections_box.first_child() {
                        sections_box.remove(&s);
                    }
                    self.populate_sections(&sections_box, &connected_nets, &bot_room_by_net);
                }
                return;
            }
            child = widget.next_sibling();
        }
    }

    fn make_category_chip(
        &self,
        label: &str,
        category: Option<BridgeCategory>,
        active: bool,
    ) -> gtk4::Button {
        let btn = gtk4::Button::with_label(label);
        btn.add_css_class("pill");
        if active {
            btn.add_css_class("suggested-action");
        }
        let cat_ref = self.selected_category.clone();
        let view_clone = self.clone_handle();
        btn.connect_clicked(move |_| {
            *cat_ref.borrow_mut() = category;
            view_clone.rebuild_list();
        });
        btn
    }

    fn populate_sections(
        &self,
        sections_box: &gtk4::Box,
        connected_nets: &HashSet<BridgeNetwork>,
        bot_room_by_net: &HashMap<BridgeNetwork, String>,
    ) {
        let query = self.search_query.borrow().trim().to_lowercase();
        let selected_cat = *self.selected_category.borrow();

        for &category in BridgeCategory::BRIDGE_CATEGORIES {
            if let Some(cat) = selected_cat {
                if cat != category {
                    continue;
                }
            }
            let mut nets: Vec<BridgeNetwork> = BridgeNetwork::ALL
                .iter()
                .copied()
                .filter(|&n| n.category() == category)
                .filter(|&n| {
                    query.is_empty()
                        || n.display_name().to_lowercase().contains(&query)
                        || category.label().to_lowercase().contains(&query)
                })
                .collect();

            if nets.is_empty() {
                continue;
            }

            // Show connected sources first
            nets.sort_by_key(|n| !connected_nets.contains(n));

            let section = gtk4::Box::new(gtk4::Orientation::Vertical, 10);
            let cat_label = gtk4::Label::new(Some(category.label()));
            cat_label.add_css_class("title-3");
            cat_label.set_halign(gtk4::Align::Start);
            section.append(&cat_label);

            let flow = gtk4::FlowBox::new();
            flow.set_selection_mode(gtk4::SelectionMode::None);
            flow.set_column_spacing(12);
            flow.set_row_spacing(12);
            flow.set_min_children_per_line(1);
            flow.set_max_children_per_line(3);
            flow.set_homogeneous(true);

            for net in nets {
                let is_connected = connected_nets.contains(&net);
                let bot_room_id = bot_room_by_net.get(&net).cloned();
                let card = self.build_source_card(net, is_connected, bot_room_id);
                flow.insert(&card, -1);
            }

            section.append(&flow);
            sections_box.append(&section);
        }
    }

    fn build_source_card(
        &self,
        network: BridgeNetwork,
        is_connected: bool,
        bot_room_id: Option<String>,
    ) -> gtk4::Box {
        let card = gtk4::Box::new(gtk4::Orientation::Vertical, 12);
        card.add_css_class("confluo-bridge-card");

        // Top row: badge + name + status pill
        let top = gtk4::Box::new(gtk4::Orientation::Horizontal, 10);
        let badge = gtk4::Label::new(Some(network.short_label()));
        badge.add_css_class("confluo-net-badge");
        badge.add_css_class(&network_bg_class(network));
        badge.set_width_request(36);
        badge.set_height_request(26);

        let name = gtk4::Label::new(Some(network.display_name()));
        name.add_css_class("heading");
        name.set_hexpand(true);
        name.set_halign(gtk4::Align::Start);
        name.set_ellipsize(gtk4::pango::EllipsizeMode::End);

        let (is_syncing, chat_count) = {
            let data = self.ctx.data.lock().unwrap();
            (
                network.category() != BridgeCategory::Ai && data.is_network_syncing(network),
                data.network_chat_count(network),
            )
        };

        let status_text = if is_syncing {
            "Sincronizzazione…"
        } else if is_connected {
            "Collegata"
        } else {
            "Disponibile"
        };
        let status = gtk4::Label::new(Some(status_text));
        status.add_css_class("confluo-status-pill");
        status.add_css_class(if is_connected || is_syncing {
            "connected"
        } else {
            "disconnected"
        });

        top.append(&badge);
        top.append(&name);
        if is_syncing {
            let spinner = gtk4::Spinner::new();
            spinner.set_spinning(true);
            top.append(&spinner);
        }
        top.append(&status);
        card.append(&top);

        let summary_text = if network.category() == BridgeCategory::Ai {
            if is_connected {
                "Assistente attivo e pronto alla chat".to_string()
            } else {
                "Attiva l'assistente AI nella tua Inbox".to_string()
            }
        } else if is_syncing {
            if chat_count == 0 {
                "Sincronizzazione chat in corso…".to_string()
            } else {
                format!("Sincronizzazione in corso… ({chat_count} chat importate)")
            }
        } else if is_connected {
            if chat_count > 0 {
                format!("Account collegato • {chat_count} chat sincronizzate")
            } else {
                "Account collegato • chat sincronizzate".to_string()
            }
        } else {
            "Tocca per collegare il tuo account".to_string()
        };
        let sub = gtk4::Label::new(Some(&summary_text));
        sub.add_css_class("confluo-caption");
        sub.set_halign(gtk4::Align::Start);
        sub.set_ellipsize(gtk4::pango::EllipsizeMode::End);
        card.append(&sub);

        let action_btn = gtk4::Button::with_label(if network.category() == BridgeCategory::Ai {
            if is_connected {
                "Apri chat"
            } else {
                "Attiva"
            }
        } else if is_connected {
            "Gestisci"
        } else {
            "Collega"
        });
        if !is_connected {
            action_btn.add_css_class("suggested-action");
        }
        action_btn.set_hexpand(true);

        let view_clone = self.clone_handle();
        let bot_room_for_btn = bot_room_id.clone();
        action_btn.connect_clicked(move |_| {
            view_clone.handle_source_click(network, is_connected, bot_room_for_btn.clone());
        });
        card.append(&action_btn);

        // Allow clicking anywhere on the card
        let click = gtk4::GestureClick::new();
        let view_card = self.clone_handle();
        click.connect_released(move |_, _, _, _| {
            view_card.handle_source_click(network, is_connected, bot_room_id.clone());
        });
        card.add_controller(click);

        card
    }

    fn handle_source_click(
        &self,
        network: BridgeNetwork,
        is_connected: bool,
        bot_room_id: Option<String>,
    ) {
        if !is_connected {
            if let Some(profile) = docker_profile_for(network) {
                if let Some(target) = self.resolve_manageable_backend_target() {
                    if network == BridgeNetwork::Telegram {
                        self.prompt_telegram_credentials_then_install(
                            target,
                            is_connected,
                            bot_room_id,
                        );
                    } else {
                        self.install_profile_then_open(
                            network,
                            profile,
                            target,
                            is_connected,
                            bot_room_id,
                            None,
                        );
                    }
                    return;
                }
            }
            if bot_room_id.is_none() {
                self.check_remote_bridge_then_open(network, is_connected, bot_room_id);
                return;
            }
        }
        self.proceed_source_click(network, is_connected, bot_room_id);
    }

    fn check_remote_bridge_then_open(
        &self,
        network: BridgeNetwork,
        is_connected: bool,
        bot_room_id: Option<String>,
    ) {
        let creds = {
            let data = self.ctx.data.lock().unwrap();
            data.credentials.clone()
        };
        let Some(creds) = creds else {
            self.proceed_source_click(network, is_connected, bot_room_id);
            return;
        };
        let domain = creds.homeserver_domain().to_string();
        if domain.is_empty() {
            self.proceed_source_click(network, is_connected, bot_room_id);
            return;
        }
        let prefixes: Vec<String> = network
            .bot_localpart_prefixes()
            .iter()
            .map(|s| (*s).to_string())
            .collect();
        if prefixes.is_empty() {
            self.proceed_source_click(network, is_connected, bot_room_id);
            return;
        }

        let matrix = self.ctx.matrix.clone();
        let (tx, rx) = tokio::sync::oneshot::channel::<Option<bool>>();
        self.ctx.runtime.spawn(async move {
            let mut saw_unknown = false;
            for prefix in prefixes {
                let user_id = format!("@{prefix}:{domain}");
                match matrix.user_exists(&creds, &user_id).await {
                    Some(true) => {
                        let _ = tx.send(Some(true));
                        return;
                    }
                    Some(false) => {}
                    None => saw_unknown = true,
                }
            }
            let _ = tx.send(if saw_unknown { None } else { Some(false) });
        });

        let view_clone = self.clone_handle();
        gtk4::glib::spawn_future_local(async move {
            match rx.await {
                Ok(Some(false)) => {
                    let alert = adw::AlertDialog::new(
                        Some(&format!("{} non attivo sul server", network.display_name())),
                        Some(&format!(
                            "Il container per {} non risulta ancora attivo sul tuo server. Attivalo dal server o da Home Assistant, poi riprova.",
                            network.display_name()
                        )),
                    );
                    alert.add_response("close", "Chiudi");
                    alert.set_default_response(Some("close"));
                    alert.present(Some(&view_clone.root));
                }
                _ => {
                    view_clone.proceed_source_click(network, is_connected, bot_room_id);
                }
            }
        });
    }

    fn resolve_manageable_backend_target(&self) -> Option<SetupTarget> {
        let (is_ssh, ssh_host) = {
            let data = self.ctx.data.lock().unwrap();
            (
                data.settings.backend_is_ssh,
                data.settings.backend_ssh_host.trim().to_string(),
            )
        };
        if is_ssh && !ssh_host.is_empty() {
            return Some(SetupTarget::SshRemote {
                destination: ssh_host,
                remote_script: "~/confluo/backend/confluo_setup.py".into(),
            });
        }
        let script = locate_local_setup_script()?;
        if is_local_backend_configured(&script) {
            return Some(SetupTarget::LocalDocker { script_path: script });
        }
        None
    }

    fn prompt_telegram_credentials_then_install(
        &self,
        target: SetupTarget,
        is_connected: bool,
        bot_room_id: Option<String>,
    ) {
        let dialog = adw::Dialog::builder()
            .title("Credenziali API Telegram")
            .content_width(460)
            .build();

        let body = gtk4::Box::new(gtk4::Orientation::Vertical, 12);
        body.set_margin_top(18);
        body.set_margin_bottom(18);
        body.set_margin_start(18);
        body.set_margin_end(18);

        let intro = gtk4::Label::new(Some(
            "Telegram richiede che ogni server self-hosted usi una propria app gratuita (si crea una sola volta in 1 minuto):",
        ));
        intro.set_wrap(true);
        intro.set_xalign(0.0);
        body.append(&intro);

        let steps = gtk4::Label::new(Some(
            "1. Apri my.telegram.org/apps nel browser.\n\
             2. Accedi col tuo numero Telegram (con prefisso, es. +39...) e inserisci il codice ricevuto nell'app Telegram.\n\
             3. Clicca su \"API development tools\".\n\
             4. Compila App title (es. Confluo), Short name (es. confluo), lascia URL vuoto, scegli Platform: Desktop e premi \"Create application\".\n\
             5. Copia App api_id e App api_hash nei campi qui sotto.\n\
             (Se Telegram risponde \"ERROR\", disattiva temporaneamente eventuali VPN/ad-blocker e riprova.)",
        ));
        steps.set_wrap(true);
        steps.set_xalign(0.0);
        steps.add_css_class("dim-label");
        body.append(&steps);

        let link_btn = gtk4::LinkButton::with_label(
            "https://my.telegram.org/apps",
            "Apri my.telegram.org/apps nel browser",
        );
        link_btn.set_halign(gtk4::Align::Start);
        body.append(&link_btn);

        let id_entry = gtk4::Entry::builder()
            .placeholder_text("App api_id (es. 12345678)")
            .build();
        let hash_entry = gtk4::PasswordEntry::builder()
            .placeholder_text("App api_hash (stringa esadecimale)")
            .show_peek_icon(true)
            .build();
        body.append(&id_entry);
        body.append(&hash_entry);

        let err_label = gtk4::Label::new(None);
        err_label.set_wrap(true);
        err_label.set_xalign(0.0);
        err_label.add_css_class("error");
        err_label.set_visible(false);
        body.append(&err_label);

        let actions = gtk4::Box::new(gtk4::Orientation::Horizontal, 8);
        actions.set_halign(gtk4::Align::End);
        let cancel_btn = gtk4::Button::with_label("Annulla");
        let submit_btn = gtk4::Button::with_label("Attiva bridge Telegram");
        submit_btn.add_css_class("suggested-action");
        actions.append(&cancel_btn);
        actions.append(&submit_btn);
        body.append(&actions);

        let dlg_cancel = dialog.clone();
        cancel_btn.connect_clicked(move |_| {
            dlg_cancel.close();
        });

        let view_clone = self.clone_handle();
        let dlg_submit = dialog.clone();
        let id_ref = id_entry.clone();
        let hash_ref = hash_entry.clone();
        let err_ref = err_label.clone();
        submit_btn.connect_clicked(move |_| {
            match validate_telegram_credentials(id_ref.text().as_str(), hash_ref.text().as_str()) {
                Ok((api_id, api_hash)) => {
                    err_ref.set_visible(false);
                    dlg_submit.close();
                    view_clone.install_profile_then_open(
                        BridgeNetwork::Telegram,
                        "telegram",
                        target.clone(),
                        is_connected,
                        bot_room_id.clone(),
                        Some((api_id, api_hash)),
                    );
                }
                Err(msg) => {
                    err_ref.set_text(msg);
                    err_ref.set_visible(true);
                }
            }
        });

        dialog.set_child(Some(&body));
        dialog.present(Some(&self.root));
    }

    fn install_profile_then_open(
        &self,
        network: BridgeNetwork,
        profile: &'static str,
        target: SetupTarget,
        is_connected: bool,
        bot_room_id: Option<String>,
        telegram_credentials: Option<(String, String)>,
    ) {
        let dialog = adw::Dialog::builder()
            .title(&format!("Attivazione {}", network.display_name()))
            .can_close(false)
            .content_width(360)
            .build();

        let body = gtk4::Box::new(gtk4::Orientation::Vertical, 12);
        body.set_margin_top(20);
        body.set_margin_bottom(20);
        body.set_margin_start(20);
        body.set_margin_end(20);

        let row = gtk4::Box::new(gtk4::Orientation::Horizontal, 12);
        let spinner = gtk4::Spinner::new();
        spinner.set_spinning(true);
        let status_label = gtk4::Label::new(Some(&format!(
            "Preparazione container {} in corso…",
            network.display_name()
        )));
        status_label.set_wrap(true);
        status_label.set_xalign(0.0);
        row.append(&spinner);
        row.append(&status_label);
        body.append(&row);
        dialog.set_child(Some(&body));
        dialog.present(Some(&self.root));

        let (tx, mut rx) = tokio::sync::mpsc::unbounded_channel::<Result<SetupEvent, String>>();
        self.ctx.runtime.spawn(async move {
            let tx_ev = tx.clone();
            let (tg_id, tg_hash) = match telegram_credentials.as_ref() {
                Some((id, hash)) => (Some(id.as_str()), Some(hash.as_str())),
                None => (None, None),
            };
            let res = run_add_profile_with_telegram(&target, profile, tg_id, tg_hash, move |ev| {
                let _ = tx_ev.send(Ok(ev));
            })
            .await;
            if let Err(err) = res {
                let _ = tx.send(Err(err));
            }
        });

        let view_clone = self.clone_handle();
        let dlg_ui = dialog.clone();
        let label_ui = status_label.clone();
        gtk4::glib::spawn_future_local(async move {
            let mut completed = false;
            while let Some(item) = rx.recv().await {
                match item {
                    Ok(SetupEvent::Step { step, total, message, .. }) => {
                        label_ui.set_text(&format!("({step}/{total}) {message}"));
                    }
                    Ok(SetupEvent::Log { .. }) => {}
                    Ok(SetupEvent::Ready { .. }) => {
                        completed = true;
                        dlg_ui.set_can_close(true);
                        dlg_ui.close();
                        view_clone.proceed_source_click(network, is_connected, bot_room_id);
                        break;
                    }
                    Ok(SetupEvent::Error { message }) | Err(message) => {
                        completed = true;
                        dlg_ui.set_can_close(true);
                        dlg_ui.close();
                        view_clone.ctx.emit(UiEvent::ErrorToast(format!(
                            "Impossibile attivare {}: {message}",
                            network.display_name()
                        )));
                        break;
                    }
                }
            }
            if !completed {
                dlg_ui.set_can_close(true);
                dlg_ui.close();
                view_clone.ctx.emit(UiEvent::ErrorToast(format!(
                    "Attivazione {} terminata senza conferma dal backend.",
                    network.display_name()
                )));
            }
        });
    }

    fn proceed_source_click(
        &self,
        network: BridgeNetwork,
        is_connected: bool,
        bot_room_id: Option<String>,
    ) {
        if network.category() == BridgeCategory::Ai {
            if let Some(room_id) = bot_room_id {
                self.ctx.emit(UiEvent::RoomOpened(room_id));
                return;
            }
            let (creds, domain) = {
                let data = self.ctx.data.lock().unwrap();
                let domain = data
                    .credentials
                    .as_ref()
                    .map(|c| c.homeserver_domain().to_string())
                    .unwrap_or_default();
                (data.credentials.clone(), domain)
            };
            let Some(creds) = creds else { return };
            let Some(bot_uid) = network.primary_bot_user_id(&domain) else {
                self.ctx
                    .emit(UiEvent::ErrorToast("Impossibile attivare l'assistente.".into()));
                return;
            };
            let ctx_bg = self.ctx.clone();
            self.ctx.runtime.spawn(async move {
                match ctx_bg.matrix.create_direct_room(&creds, &bot_uid).await {
                    Ok(room_id) => ctx_bg.emit(UiEvent::RoomOpened(room_id)),
                    Err(_) => ctx_bg.emit(UiEvent::ErrorToast(format!(
                        "Impossibile attivare {}. Riprova.",
                        network.display_name()
                    ))),
                }
            });
            return;
        }

        self.open_wizard(network, is_connected, bot_room_id);
    }

    fn open_wizard(
        &self,
        network: BridgeNetwork,
        is_connected: bool,
        bot_room_id: Option<String>,
    ) {
        // Close any previous wizard window
        if let Some(prev) = self.wizard.borrow_mut().take() {
            prev.window.close();
        }

        let parent_win = self
            .root
            .root()
            .and_then(|r| r.downcast::<gtk4::Window>().ok());

        let mut builder = adw::Window::builder()
            .modal(true)
            .default_width(440)
            .default_height(360)
            .title(if is_connected {
                format!("Gestisci {}", network.display_name())
            } else {
                format!("Collega {}", network.display_name())
            });
        if let Some(ref parent) = parent_win {
            builder = builder.transient_for(parent);
        }
        let win = builder.build();

        let toolbar = adw::ToolbarView::new();
        let header = adw::HeaderBar::new();
        toolbar.add_top_bar(&header);

        let body_box = gtk4::Box::new(gtk4::Orientation::Vertical, 14);
        body_box.set_margin_top(18);
        body_box.set_margin_bottom(22);
        body_box.set_margin_start(22);
        body_box.set_margin_end(22);
        toolbar.set_content(Some(&body_box));
        win.set_content(Some(&toolbar));

        let wizard_ref = self.wizard.clone();
        win.connect_close_request(move |_| {
            *wizard_ref.borrow_mut() = None;
            gtk4::glib::Propagation::Proceed
        });

        let immediate_cmd = if is_connected {
            None
        } else {
            desktop_immediate_start_command(network)
        };
        let initial_step = if is_connected {
            WizardStep::ManageConnected {
                confirm_disconnect: false,
                sync_sent: false,
            }
        } else if immediate_cmd.is_some() {
            WizardStep::Connecting
        } else {
            WizardStep::ChoosingMethod
        };

        let now_ms = current_time_ms();
        *self.wizard.borrow_mut() = Some(ActiveWizard {
            network,
            room_id: bot_room_id,
            step: initial_step,
            started_ms: now_ms,
            last_command: None,
            pending_after_mgmt: None,
            pending_after_cancel: None,
            retried_mgmt: false,
            retried_cancel: false,
            ignored_msg_ids: HashSet::new(),
            window: win.clone(),
            body_box,
        });

        self.render_wizard();
        win.present();

        if let Some(cmd) = immediate_cmd {
            self.send_wizard_command(cmd);
        }
    }

    fn send_wizard_command(&self, command: &str) {
        let trimmed = command.trim().to_string();
        if trimmed.is_empty() {
            return;
        }
        let (network, existing_room) = {
            let mut guard = self.wizard.borrow_mut();
            let Some(ref mut w) = *guard else { return };
            w.started_ms = current_time_ms();
            w.last_command = Some(trimmed.clone());
            if trimmed.to_lowercase().starts_with("login") {
                w.retried_cancel = false;
                w.retried_mgmt = false;
            }
            w.step = if w.room_id.is_some() {
                WizardStep::WaitingReply
            } else {
                WizardStep::Connecting
            };
            (w.network, w.room_id.clone())
        };
        self.render_wizard();

        let (creds, domain) = {
            let data = self.ctx.data.lock().unwrap();
            let domain = data
                .credentials
                .as_ref()
                .map(|c| c.homeserver_domain().to_string())
                .unwrap_or_default();
            (data.credentials.clone(), domain)
        };
        let Some(creds) = creds else {
            self.on_wizard_error(network, "Sessione non attiva. Effettua nuovamente l'accesso.".into());
            return;
        };

        let ctx_bg = self.ctx.clone();
        self.ctx.runtime.spawn(async move {
            let room_id = match existing_room {
                Some(id) => id,
                None => {
                    let Some(bot_uid) = network.primary_bot_user_id(&domain) else {
                        ctx_bg.emit(UiEvent::SourceWizardError {
                            network,
                            message: format!(
                                "Impossibile avviare il collegamento con {}.",
                                network.display_name()
                            ),
                        });
                        return;
                    };
                    match ctx_bg.matrix.create_direct_room(&creds, &bot_uid).await {
                        Ok(id) => {
                            ctx_bg.emit(UiEvent::SourceWizardRoomReady {
                                network,
                                room_id: id.clone(),
                            });
                            tokio::time::sleep(std::time::Duration::from_millis(1200)).await;
                            id
                        }
                        Err(err) => {
                            tracing::warn!(
                                "Source wizard create_direct_room failed for {:?}: {err}",
                                network
                            );
                            ctx_bg.emit(UiEvent::SourceWizardError {
                                network,
                                message: format!(
                                    "Impossibile avviare il collegamento con {}. Controlla la connessione e riprova.",
                                    network.display_name()
                                ),
                            });
                            return;
                        }
                    }
                }
            };

            let is_logout = trimmed.to_lowercase().starts_with("logout");
            if let Err(err) = ctx_bg.matrix.send_text(&creds, &room_id, &trimmed).await {
                tracing::warn!(
                    "Source wizard send_text failed for {:?} (room {}): {err}",
                    network,
                    room_id
                );
                let message = if is_logout {
                    format!(
                        "Errore durante lo scollegamento da {}. Riprova.",
                        network.display_name()
                    )
                } else {
                    format!(
                        "Errore durante il collegamento con {}. Riprova.",
                        network.display_name()
                    )
                };
                ctx_bg.emit(UiEvent::SourceWizardError { network, message });
            }
        });
    }

    pub fn on_wizard_room_ready(&self, network: BridgeNetwork, room_id: String) {
        let mut guard = self.wizard.borrow_mut();
        if let Some(ref mut w) = *guard {
            if w.network == network {
                w.room_id = Some(room_id);
                w.step = WizardStep::WaitingReply;
            }
        }
        drop(guard);
        self.render_wizard();
    }

    pub fn on_wizard_qr_ready(&self, network: BridgeNetwork, bytes: Vec<u8>) {
        let mut guard = self.wizard.borrow_mut();
        if let Some(ref mut w) = *guard {
            if w.network == network {
                w.step = WizardStep::ShowingQr { bytes };
            }
        }
        drop(guard);
        self.render_wizard();
    }

    pub fn on_wizard_error(&self, network: BridgeNetwork, message: String) {
        let mut guard = self.wizard.borrow_mut();
        if let Some(ref mut w) = *guard {
            if w.network == network {
                w.step = WizardStep::Error { message };
            }
        }
        drop(guard);
        self.render_wizard();
    }

    pub fn on_sync_updated(&self) {
        self.rebuild_sections_only();

        let is_success_step = self
            .wizard
            .borrow()
            .as_ref()
            .map(|w| {
                matches!(
                    w.step,
                    WizardStep::Success { .. } | WizardStep::DisconnectSuccess
                )
            })
            .unwrap_or(false);
        if is_success_step {
            self.render_wizard();
            return;
        }

        let (network, room_id, started_ms, last_cmd, awaiting_mgmt, awaiting_cancel, ignored) = {
            let guard = self.wizard.borrow();
            let Some(ref w) = *guard else { return };
            let Some(ref rid) = w.room_id else { return };
            (
                w.network,
                rid.clone(),
                w.started_ms,
                w.last_command.clone(),
                w.pending_after_mgmt.is_some(),
                w.pending_after_cancel.is_some(),
                w.ignored_msg_ids.clone(),
            )
        };

        let latest_msg = {
            let data = self.ctx.data.lock().unwrap();
            data.timelines
                .get(&room_id)
                .and_then(|msgs| {
                    msgs.iter()
                        .rev()
                        .find(|m| {
                            !m.is_own
                                && !ignored.contains(&m.id)
                                && m.timestamp_ms >= started_ms - 10_000
                        })
                        .cloned()
                })
        };
        let Some(msg) = latest_msg else { return };

        let action = classify_bot_message(
            network,
            &msg,
            last_cmd.as_deref(),
            awaiting_mgmt,
            awaiting_cancel,
        );

        match action {
            WizardReplyAction::Ignore => {}
            WizardReplyAction::ManagementRoomReady => {
                let retry = {
                    let mut guard = self.wizard.borrow_mut();
                    let Some(ref mut w) = *guard else { return };
                    w.ignored_msg_ids.insert(msg.id.clone());
                    w.pending_after_mgmt.take()
                };
                if let Some(cmd) = retry {
                    self.send_wizard_command(&cmd);
                }
            }
            WizardReplyAction::NeedsManagementRoom => {
                let maybe_retry = {
                    let mut guard = self.wizard.borrow_mut();
                    let Some(ref mut w) = *guard else { return };
                    w.ignored_msg_ids.insert(msg.id.clone());
                    if !w.retried_mgmt {
                        if let (Some(prefix), Some(pending)) =
                            (bridge_command_prefix(network), w.last_command.clone())
                        {
                            w.retried_mgmt = true;
                            w.pending_after_mgmt = Some(pending);
                            Some(format!("{prefix} set-management-room"))
                        } else {
                            None
                        }
                    } else {
                        None
                    }
                };
                if let Some(mgmt_cmd) = maybe_retry {
                    self.send_raw_background(&room_id, &mgmt_cmd);
                }
            }
            WizardReplyAction::CancelConfirmed => {
                let retry = {
                    let mut guard = self.wizard.borrow_mut();
                    let Some(ref mut w) = *guard else { return };
                    w.ignored_msg_ids.insert(msg.id.clone());
                    w.pending_after_cancel.take()
                };
                if let Some(cmd) = retry {
                    self.send_wizard_command(&cmd);
                }
            }
            WizardReplyAction::OngoingLogin { cancel_command } => {
                let should_cancel = {
                    let mut guard = self.wizard.borrow_mut();
                    let Some(ref mut w) = *guard else { return };
                    w.ignored_msg_ids.insert(msg.id.clone());
                    if !w.retried_cancel {
                        if let Some(pending) = w.last_command.clone() {
                            w.retried_cancel = true;
                            w.pending_after_cancel = Some(pending);
                            w.step = WizardStep::WaitingReply;
                            true
                        } else {
                            false
                        }
                    } else {
                        false
                    }
                };
                if should_cancel {
                    self.render_wizard();
                    self.send_raw_background(&room_id, &cancel_command);
                }
            }
            WizardReplyAction::LoginSuccess { account_label } => {
                {
                    let mut data = self.ctx.data.lock().unwrap();
                    data.mark_network_reconnected(network);
                    data.mark_bridge_syncing(network);
                }
                {
                    let mut guard = self.wizard.borrow_mut();
                    if let Some(ref mut w) = *guard {
                        w.ignored_msg_ids.insert(msg.id.clone());
                        w.step = WizardStep::Success { account_label };
                    }
                }
                self.render_wizard();
                self.rebuild_list();
            }
            WizardReplyAction::LogoutSuccess => {
                let (rooms_to_leave, cleanup_gen, creds, gen) = {
                    let mut data = self.ctx.data.lock().unwrap();
                    data.disconnected_networks.insert(network);
                    let (to_leave, cleanup_gen) = data.clear_network_chats(network);
                    (
                        to_leave,
                        cleanup_gen,
                        data.credentials.clone(),
                        data.sync_generation,
                    )
                };
                {
                    let mut guard = self.wizard.borrow_mut();
                    if let Some(ref mut w) = *guard {
                        w.ignored_msg_ids.insert(msg.id.clone());
                        w.step = WizardStep::DisconnectSuccess;
                    }
                }
                self.ctx.emit(UiEvent::NetworkChatsCleared);
                if let Some(creds) = creds {
                    if !rooms_to_leave.is_empty() {
                        let ctx_bg = self.ctx.clone();
                        self.ctx.runtime.spawn(async move {
                            for rid in rooms_to_leave {
                                {
                                    let data = ctx_bg.data.lock().unwrap();
                                    if data.sync_generation != gen
                                        || data.bridge_cleanup_generation.get(&network).copied()
                                            != Some(cleanup_gen)
                                    {
                                        break;
                                    }
                                }
                                match ctx_bg.matrix.leave_room(&creds, &rid).await {
                                    Ok(()) => {
                                        if let Err(err) =
                                            ctx_bg.matrix.forget_room(&creds, &rid).await
                                        {
                                            tracing::debug!(
                                                "forget_room failed for {rid}: {err}"
                                            );
                                        }
                                    }
                                    Err(err) => {
                                        tracing::debug!("leave_room failed for {rid}: {err}");
                                    }
                                }
                                tokio::time::sleep(std::time::Duration::from_millis(250)).await;
                            }
                        });
                    }
                }
                self.render_wizard();
                self.rebuild_list();
            }
            WizardReplyAction::SelectLogoutLogin { logins } => {
                {
                    let mut guard = self.wizard.borrow_mut();
                    if let Some(ref mut w) = *guard {
                        w.ignored_msg_ids.insert(msg.id.clone());
                        if logins.len() == 1 {
                            let id = logins[0].id.clone();
                            drop(guard);
                            self.send_wizard_command(&format!("logout {id}"));
                            return;
                        }
                        w.step = WizardStep::SelectLogoutLogin { logins };
                    }
                }
                self.render_wizard();
            }
            WizardReplyAction::ShowQr { mxc_url } => {
                {
                    let mut guard = self.wizard.borrow_mut();
                    if let Some(ref mut w) = *guard {
                        w.ignored_msg_ids.insert(msg.id.clone());
                    }
                }
                let creds = self.ctx.data.lock().unwrap().credentials.clone();
                if let Some(creds) = creds {
                    let ctx_bg = self.ctx.clone();
                    self.ctx.runtime.spawn(async move {
                        match ctx_bg.matrix.download_media(&creds, &mxc_url).await {
                            Ok(bytes) => {
                                ctx_bg.emit(UiEvent::SourceWizardQrReady { network, bytes });
                            }
                            Err(_) => {
                                ctx_bg.emit(UiEvent::SourceWizardError {
                                    network,
                                    message: "Impossibile caricare il codice QR. Riprova.".into(),
                                });
                            }
                        }
                    });
                }
            }
            WizardReplyAction::Prompt(prompt) => {
                {
                    let mut guard = self.wizard.borrow_mut();
                    if let Some(ref mut w) = *guard {
                        w.ignored_msg_ids.insert(msg.id.clone());
                        w.step = WizardStep::Prompt(prompt);
                    }
                }
                self.render_wizard();
            }
        }
    }

    fn send_raw_background(&self, room_id: &str, text: &str) {
        let creds = self.ctx.data.lock().unwrap().credentials.clone();
        let Some(creds) = creds else { return };
        let ctx_bg = self.ctx.clone();
        let rid = room_id.to_string();
        let body = text.to_string();
        self.ctx.runtime.spawn(async move {
            let _ = ctx_bg.matrix.send_text(&creds, &rid, &body).await;
        });
    }

    fn render_wizard(&self) {
        let (network, step, is_logout_cmd, body_box, win) = {
            let guard = self.wizard.borrow();
            let Some(ref w) = *guard else { return };
            let is_logout_cmd = w
                .last_command
                .as_deref()
                .map(|c| c.trim().to_lowercase().starts_with("logout"))
                .unwrap_or(false);
            (
                w.network,
                w.step.clone(),
                is_logout_cmd,
                w.body_box.clone(),
                w.window.clone(),
            )
        };

        while let Some(child) = body_box.first_child() {
            body_box.remove(&child);
        }

        // Source header row
        let header_row = gtk4::Box::new(gtk4::Orientation::Horizontal, 10);
        header_row.set_halign(gtk4::Align::Center);
        let badge = gtk4::Label::new(Some(network.short_label()));
        badge.add_css_class("confluo-net-badge");
        badge.add_css_class(&network_bg_class(network));
        badge.set_width_request(36);
        badge.set_height_request(26);
        let title = gtk4::Label::new(Some(network.display_name()));
        title.add_css_class("title-2");
        header_row.append(&badge);
        header_row.append(&title);
        body_box.append(&header_row);

        match step {
            WizardStep::ManageConnected {
                confirm_disconnect,
                sync_sent,
            } => {
                let desc = gtk4::Label::new(Some(&format!(
                    "{} è collegato e sincronizza le tue chat in Confluo.",
                    network.display_name()
                )));
                desc.set_wrap(true);
                desc.add_css_class("confluo-muted");
                body_box.append(&desc);

                if !confirm_disconnect {
                    let sync_btn = gtk4::Button::with_label(if sync_sent {
                        "Sincronizzazione avviata"
                    } else {
                        "Sincronizza chat"
                    });
                    sync_btn.set_sensitive(!sync_sent);
                    let view_sync = self.clone_handle();
                    sync_btn.connect_clicked(move |_| {
                        let room_id = {
                            let mut guard = view_sync.wizard.borrow_mut();
                            if let Some(ref mut w) = *guard {
                                w.step = WizardStep::ManageConnected {
                                    confirm_disconnect: false,
                                    sync_sent: true,
                                };
                                w.room_id.clone()
                            } else {
                                None
                            }
                        };
                        view_sync.ctx.data.lock().unwrap().mark_bridge_syncing(network);
                        view_sync.render_wizard();
                        if let Some(rid) = room_id {
                            view_sync.send_raw_background(&rid, "sync");
                        }
                    });
                    body_box.append(&sync_btn);

                    let relink_btn = gtk4::Button::with_label("Aggiungi o ricollega account");
                    let view_relink = self.clone_handle();
                    relink_btn.connect_clicked(move |_| {
                        if let Some(cmd) = desktop_immediate_start_command(network) {
                            view_relink.send_wizard_command(cmd);
                        } else {
                            if let Some(ref mut w) = *view_relink.wizard.borrow_mut() {
                                w.step = WizardStep::ChoosingMethod;
                            }
                            view_relink.render_wizard();
                        }
                    });
                    body_box.append(&relink_btn);

                    let disc_btn = gtk4::Button::with_label("Scollega account");
                    disc_btn.add_css_class("destructive-action");
                    let view_disc = self.clone_handle();
                    disc_btn.connect_clicked(move |_| {
                        if let Some(ref mut w) = *view_disc.wizard.borrow_mut() {
                            w.step = WizardStep::ManageConnected {
                                confirm_disconnect: true,
                                sync_sent,
                            };
                        }
                        view_disc.render_wizard();
                    });
                    body_box.append(&disc_btn);
                } else {
                    let warn = gtk4::Label::new(Some(&format!(
                        "Vuoi davvero scollegare {}? Non riceverai più nuovi messaggi finché non lo ricolleghi.",
                        network.display_name()
                    )));
                    warn.set_wrap(true);
                    body_box.append(&warn);

                    let row = gtk4::Box::new(gtk4::Orientation::Horizontal, 10);
                    row.set_homogeneous(true);
                    let cancel_btn = gtk4::Button::with_label("Annulla");
                    let view_cancel = self.clone_handle();
                    cancel_btn.connect_clicked(move |_| {
                        if let Some(ref mut w) = *view_cancel.wizard.borrow_mut() {
                            w.step = WizardStep::ManageConnected {
                                confirm_disconnect: false,
                                sync_sent,
                            };
                        }
                        view_cancel.render_wizard();
                    });
                    let confirm_btn = gtk4::Button::with_label("Conferma scollegamento");
                    confirm_btn.add_css_class("destructive-action");
                    let view_confirm = self.clone_handle();
                    confirm_btn.connect_clicked(move |_| {
                        view_confirm.send_wizard_command("logout");
                    });
                    row.append(&cancel_btn);
                    row.append(&confirm_btn);
                    body_box.append(&row);
                }
            }

            WizardStep::SelectLogoutLogin { logins } => {
                let lbl = gtk4::Label::new(Some(&format!(
                    "Seleziona l'account {} da scollegare:",
                    network.display_name()
                )));
                lbl.set_wrap(true);
                body_box.append(&lbl);

                for entry in logins {
                    let btn = gtk4::Button::with_label(&format!("Scollega {}", entry.label));
                    btn.add_css_class("destructive-action");
                    let view_c = self.clone_handle();
                    let id = entry.id.clone();
                    btn.connect_clicked(move |_| {
                        view_c.send_wizard_command(&format!("logout {id}"));
                    });
                    body_box.append(&btn);
                }
            }

            WizardStep::ChoosingMethod => {
                let lbl = gtk4::Label::new(Some(&format!(
                    "Scegli come collegare il tuo account {}:",
                    network.display_name()
                )));
                lbl.set_wrap(true);
                lbl.add_css_class("confluo-muted");
                body_box.append(&lbl);

                if supports_qr_and_phone(network) {
                    let qr_btn = gtk4::Button::with_label("Inquadra codice QR (Consigliato)");
                    qr_btn.add_css_class("suggested-action");
                    let v1 = self.clone_handle();
                    qr_btn.connect_clicked(move |_| v1.send_wizard_command("login qr"));
                    body_box.append(&qr_btn);

                    let phone_btn = gtk4::Button::with_label("Collega con numero di telefono");
                    let v2 = self.clone_handle();
                    phone_btn.connect_clicked(move |_| v2.send_wizard_command("login phone"));
                    body_box.append(&phone_btn);

                    if network == BridgeNetwork::Telegram {
                        let expander = gtk4::Expander::new(Some(
                            "Prerequisito sul server: api_id e api_hash Telegram",
                        ));
                        let hint_box = gtk4::Box::new(gtk4::Orientation::Vertical, 6);
                        hint_box.set_margin_top(6);
                        let hint_lbl = gtk4::Label::new(Some(
                            "Se il bridge Telegram non risponde, crea la tua app gratuita una sola volta:\n\
                             1. Apri my.telegram.org/apps nel browser.\n\
                             2. Accedi col tuo numero Telegram (es. +39...) e conferma col codice ricevuto in Telegram.\n\
                             3. Clicca \"API development tools\".\n\
                             4. Compila App title (es. Confluo), Short name (es. confluo), Platform: Desktop e premi \"Create application\" (se compare ERROR disattiva VPN/ad-blocker).\n\
                             5. Inserisci api_id e api_hash nel server (Docker o add-on Home Assistant) e riavvia il bridge.",
                        ));
                        hint_lbl.set_wrap(true);
                        hint_lbl.set_xalign(0.0);
                        hint_lbl.add_css_class("dim-label");
                        let link = gtk4::LinkButton::with_label(
                            "https://my.telegram.org/apps",
                            "Apri my.telegram.org/apps",
                        );
                        link.set_halign(gtk4::Align::Start);
                        hint_box.append(&hint_lbl);
                        hint_box.append(&link);
                        expander.set_child(Some(&hint_box));
                        body_box.append(&expander);
                    }
                } else if network == BridgeNetwork::Instagram {
                    let cred_btn = gtk4::Button::with_label("Accedi con email e password");
                    cred_btn.add_css_class("suggested-action");
                    let v1 = self.clone_handle();
                    cred_btn.connect_clicked(move |_| v1.send_wizard_command("login android"));
                    body_box.append(&cred_btn);

                    let alt_btn = gtk4::Button::with_label("Altri metodi di accesso");
                    let v2 = self.clone_handle();
                    alt_btn.connect_clicked(move |_| v2.send_wizard_command("login"));
                    body_box.append(&alt_btn);
                } else {
                    let start_btn = gtk4::Button::with_label(&format!(
                        "Collega {}",
                        network.display_name()
                    ));
                    start_btn.add_css_class("suggested-action");
                    let v1 = self.clone_handle();
                    start_btn.connect_clicked(move |_| v1.send_wizard_command("login"));
                    body_box.append(&start_btn);
                }
            }

            WizardStep::Connecting | WizardStep::WaitingReply => {
                let spinner = gtk4::Spinner::new();
                spinner.set_size_request(36, 36);
                spinner.start();
                spinner.set_halign(gtk4::Align::Center);
                body_box.append(&spinner);

                let msg = if is_logout_cmd {
                    format!("Scollegamento da {} in corso...", network.display_name())
                } else if matches!(step, WizardStep::Connecting) {
                    format!("Preparazione collegamento con {}...", network.display_name())
                } else {
                    format!("Connessione con {} in corso...", network.display_name())
                };
                let lbl = gtk4::Label::new(Some(&msg));
                lbl.add_css_class("confluo-muted");
                lbl.set_wrap(true);
                lbl.set_halign(gtk4::Align::Center);
                body_box.append(&lbl);
            }

            WizardStep::ShowingQr { bytes } => {
                let gbytes = gtk4::glib::Bytes::from(&bytes);
                if let Ok(texture) = gtk4::gdk::Texture::from_bytes(&gbytes) {
                    let pic = gtk4::Picture::for_paintable(&texture);
                    pic.set_size_request(240, 240);
                    pic.set_halign(gtk4::Align::Center);
                    body_box.append(&pic);
                }

                let lbl = gtk4::Label::new(Some(&format!(
                    "Apri {} sul telefono e inquadra questo codice QR.",
                    network.display_name()
                )));
                lbl.set_wrap(true);
                lbl.set_halign(gtk4::Align::Center);
                lbl.add_css_class("confluo-muted");
                body_box.append(&lbl);

                let btn_row = gtk4::Box::new(gtk4::Orientation::Horizontal, 8);
                btn_row.set_halign(gtk4::Align::Center);

                let regen = gtk4::Button::with_label("Nuovo QR");
                let v1 = self.clone_handle();
                regen.connect_clicked(move |_| v1.send_wizard_command("login qr"));
                btn_row.append(&regen);

                if supports_qr_and_phone(network) {
                    let phone_switch = gtk4::Button::with_label("Usa numero di telefono");
                    phone_switch.add_css_class("flat");
                    let v2 = self.clone_handle();
                    phone_switch.connect_clicked(move |_| v2.send_wizard_command("login phone"));
                    btn_row.append(&phone_switch);
                }
                body_box.append(&btn_row);
            }

            WizardStep::Prompt(prompt) => match prompt {
                WizardPrompt::PairingCode { code, instruction } => {
                    let code_lbl = gtk4::Label::new(Some(&code));
                    code_lbl.add_css_class("title-1");
                    code_lbl.set_selectable(true);
                    code_lbl.set_halign(gtk4::Align::Center);
                    body_box.append(&code_lbl);

                    let copy_btn = gtk4::Button::with_label("Copia codice");
                    copy_btn.add_css_class("suggested-action");
                    copy_btn.set_halign(gtk4::Align::Center);
                    let code_owned = code.clone();
                    copy_btn.connect_clicked(move |btn| {
                        if let Some(display) = gtk4::gdk::Display::default() {
                            display.clipboard().set_text(&code_owned);
                            btn.set_label("Codice copiato");
                        }
                    });
                    body_box.append(&copy_btn);

                    let instr = gtk4::Label::new(Some(&instruction));
                    instr.set_wrap(true);
                    instr.add_css_class("confluo-muted");
                    body_box.append(&instr);

                    let waiting_row = gtk4::Box::new(gtk4::Orientation::Horizontal, 8);
                    waiting_row.set_halign(gtk4::Align::Center);
                    let spin = gtk4::Spinner::new();
                    spin.start();
                    let wlbl = gtk4::Label::new(Some(&format!(
                        "In attesa di conferma da {}...",
                        network.display_name()
                    )));
                    wlbl.add_css_class("confluo-caption");
                    waiting_row.append(&spin);
                    waiting_row.append(&wlbl);
                    body_box.append(&waiting_row);
                }

                WizardPrompt::PhoneInput { instruction } => {
                    let instr = gtk4::Label::new(Some(&instruction));
                    instr.set_wrap(true);
                    instr.add_css_class("confluo-muted");
                    body_box.append(&instr);

                    let row = gtk4::Box::new(gtk4::Orientation::Horizontal, 8);
                    let labels: Vec<String> = COMMON_DIAL_CODES
                        .iter()
                        .map(|(iso, _, code)| format!("{iso} {code}"))
                        .collect();
                    let str_refs: Vec<&str> = labels.iter().map(|s| s.as_str()).collect();
                    let dropdown = gtk4::DropDown::from_strings(&str_refs);
                    dropdown.set_selected(0);

                    let entry = gtk4::Entry::new();
                    entry.set_placeholder_text(Some("Numero di telefono"));
                    entry.set_hexpand(true);

                    row.append(&dropdown);
                    row.append(&entry);
                    body_box.append(&row);

                    let submit_btn = gtk4::Button::with_label("Continua");
                    submit_btn.add_css_class("suggested-action");

                    let submit_fn = {
                        let view_c = self.clone_handle();
                        let entry_c = entry.clone();
                        let dd_c = dropdown.clone();
                        Rc::new(move || {
                            let idx = dd_c.selected() as usize;
                            let dial = COMMON_DIAL_CODES
                                .get(idx)
                                .map(|(_, _, c)| *c)
                                .unwrap_or("+39");
                            let composed = compose_phone_number(dial, &entry_c.text());
                            if !composed.is_empty() {
                                view_c.send_wizard_command(&composed);
                            }
                        })
                    };
                    let f1 = submit_fn.clone();
                    submit_btn.connect_clicked(move |_| f1());
                    let f2 = submit_fn.clone();
                    entry.connect_activate(move |_| f2());
                    body_box.append(&submit_btn);
                    entry.grab_focus();
                }

                WizardPrompt::EmailOrUsername { instruction } => {
                    self.render_single_input_step(&body_box, &instruction, "Email o nome utente", "Continua", false);
                }

                WizardPrompt::Password {
                    instruction,
                    is_two_factor,
                } => {
                    let label = if is_two_factor {
                        "Password 2FA"
                    } else {
                        "Password"
                    };
                    self.render_single_input_step(&body_box, &instruction, label, "Accedi", true);
                }

                WizardPrompt::VerificationCode {
                    instruction,
                    field_label,
                } => {
                    self.render_single_input_step(&body_box, &instruction, &field_label, "Verifica", false);
                }

                WizardPrompt::BrowserFallbackChoice => {
                    let lbl = gtk4::Label::new(Some(&format!(
                        "Scegli come continuare l'accesso a {}:",
                        network.display_name()
                    )));
                    lbl.set_wrap(true);
                    body_box.append(&lbl);

                    let b1 = gtk4::Button::with_label("Continua nel browser");
                    b1.add_css_class("suggested-action");
                    let v1 = self.clone_handle();
                    b1.connect_clicked(move |_| v1.send_wizard_command("Continue in browser"));
                    body_box.append(&b1);

                    let b2 = gtk4::Button::with_label("Riprova con email e password");
                    let v2 = self.clone_handle();
                    b2.connect_clicked(move |_| v2.send_wizard_command("Try email and password again"));
                    body_box.append(&b2);
                }

                WizardPrompt::MessengerFlowChoice { options } => {
                    let lbl = gtk4::Label::new(Some("Scegli il tipo di account con cui accedere:"));
                    lbl.set_wrap(true);
                    body_box.append(&lbl);

                    for flow in options {
                        let label = if flow.eq_ignore_ascii_case("facebook") {
                            "Continua con Facebook"
                        } else {
                            "Continua con Messenger"
                        };
                        let btn = gtk4::Button::with_label(label);
                        btn.add_css_class("suggested-action");
                        let v = self.clone_handle();
                        let flow_owned = flow.clone();
                        btn.connect_clicked(move |_| v.send_wizard_command(&format!("login {flow_owned}")));
                        body_box.append(&btn);
                    }
                }

                WizardPrompt::WebLogin {
                    authorize_url,
                    prefer_messenger_domain,
                } => {
                    let lbl = gtk4::Label::new(Some(&format!(
                        "Accedi al tuo account {} nella finestra protetta. Il collegamento si completerà automaticamente.",
                        network.display_name()
                    )));
                    lbl.set_wrap(true);
                    lbl.add_css_class("confluo-muted");
                    body_box.append(&lbl);

                    let custom_url = authorize_url.or_else(|| {
                        if network == BridgeNetwork::Messenger && prefer_messenger_domain {
                            Some("https://www.messenger.com/login".to_string())
                        } else {
                            None
                        }
                    });

                    let open_btn = gtk4::Button::with_label(&format!("Accedi a {}", network.display_name()));
                    open_btn.add_css_class("suggested-action");
                    let win_ref = win.clone();
                    let view_cb = self.clone_handle();
                    let url_for_btn = custom_url.clone();
                    open_btn.connect_clicked(move |_| {
                        let v = view_cb.clone_handle();
                        open_bridge_login_webview(
                            &win_ref,
                            network,
                            url_for_btn.as_deref(),
                            Some(Rc::new(move |payload| {
                                v.send_wizard_command(&payload);
                            })),
                        );
                    });
                    body_box.append(&open_btn);

                    // Auto-open web login immediately for 1-click ergonomics
                    let win_auto = win.clone();
                    let view_auto = self.clone_handle();
                    gtk4::glib::idle_add_local_once(move || {
                        let v = view_auto.clone_handle();
                        open_bridge_login_webview(
                            &win_auto,
                            network,
                            custom_url.as_deref(),
                            Some(Rc::new(move |payload| {
                                v.send_wizard_command(&payload);
                            })),
                        );
                    });
                }

                WizardPrompt::GenericInput {
                    instruction,
                    field_label,
                } => {
                    self.render_single_input_step(&body_box, &instruction, &field_label, "Continua", false);
                }
            },

            WizardStep::Success { account_label } => {
                let icon = gtk4::Image::from_icon_name("emblem-ok-symbolic");
                icon.set_pixel_size(48);
                body_box.append(&icon);

                let heading = gtk4::Label::new(Some(&format!(
                    "{} collegato!",
                    network.display_name()
                )));
                heading.add_css_class("title-2");
                body_box.append(&heading);

                if let Some(acc) = account_label {
                    let acc_lbl = gtk4::Label::new(Some(&format!("Account: {acc}")));
                    acc_lbl.add_css_class("heading");
                    body_box.append(&acc_lbl);
                }

                let (is_syncing, chat_count) = {
                    let data = self.ctx.data.lock().unwrap();
                    (data.is_network_syncing(network), data.network_chat_count(network))
                };
                let sync_row = gtk4::Box::new(gtk4::Orientation::Horizontal, 8);
                sync_row.set_halign(gtk4::Align::Center);
                if is_syncing {
                    let spinner = gtk4::Spinner::new();
                    spinner.set_spinning(true);
                    sync_row.append(&spinner);
                }
                let note_text = if is_syncing {
                    if chat_count == 0 {
                        "Sincronizzazione delle chat in corso in background…".to_string()
                    } else {
                        format!(
                            "Sincronizzazione in corso… ({chat_count} chat già importate nella Inbox)"
                        )
                    }
                } else if chat_count > 0 {
                    format!("{chat_count} chat sincronizzate nella tua Inbox.")
                } else {
                    "Le tue chat appariranno nella Inbox nei prossimi istanti.".to_string()
                };
                let note = gtk4::Label::new(Some(&note_text));
                note.set_wrap(true);
                note.add_css_class("confluo-muted");
                note.set_halign(gtk4::Align::Center);
                sync_row.append(&note);
                body_box.append(&sync_row);

                let done_btn = gtk4::Button::with_label("Fatto");
                done_btn.add_css_class("suggested-action");
                let win_c = win.clone();
                done_btn.connect_clicked(move |_| win_c.close());
                body_box.append(&done_btn);
            }

            WizardStep::DisconnectSuccess => {
                let icon = gtk4::Image::from_icon_name("emblem-ok-symbolic");
                icon.set_pixel_size(48);
                body_box.append(&icon);

                let heading = gtk4::Label::new(Some(&format!(
                    "{} scollegato!",
                    network.display_name()
                )));
                heading.add_css_class("title-2");
                body_box.append(&heading);

                let done_btn = gtk4::Button::with_label("Fatto");
                done_btn.add_css_class("suggested-action");
                let win_c = win.clone();
                done_btn.connect_clicked(move |_| win_c.close());
                body_box.append(&done_btn);
            }

            WizardStep::Error { message } => {
                let err_lbl = gtk4::Label::new(Some(&message));
                err_lbl.set_wrap(true);
                err_lbl.add_css_class("error");
                body_box.append(&err_lbl);

                let row = gtk4::Box::new(gtk4::Orientation::Horizontal, 10);
                row.set_homogeneous(true);

                let close_btn = gtk4::Button::with_label("Chiudi");
                let win_c = win.clone();
                close_btn.connect_clicked(move |_| win_c.close());

                let retry_btn = gtk4::Button::with_label("Riprova");
                retry_btn.add_css_class("suggested-action");
                let view_r = self.clone_handle();
                retry_btn.connect_clicked(move |_| {
                    let cmd = {
                        let guard = view_r.wizard.borrow();
                        guard
                            .as_ref()
                            .and_then(|w| w.last_command.clone())
                            .or_else(|| desktop_immediate_start_command(network).map(String::from))
                    };
                    if let Some(c) = cmd {
                        view_r.send_wizard_command(&c);
                    } else {
                        if let Some(ref mut w) = *view_r.wizard.borrow_mut() {
                            w.step = WizardStep::ChoosingMethod;
                        }
                        view_r.render_wizard();
                    }
                });

                row.append(&close_btn);
                row.append(&retry_btn);
                body_box.append(&row);
            }
        }
    }

    fn render_single_input_step(
        &self,
        body_box: &gtk4::Box,
        instruction: &str,
        placeholder: &str,
        button_label: &str,
        is_password: bool,
    ) {
        let instr = gtk4::Label::new(Some(instruction));
        instr.set_wrap(true);
        instr.add_css_class("confluo-muted");
        body_box.append(&instr);

        let entry = gtk4::Entry::new();
        entry.set_placeholder_text(Some(placeholder));
        if is_password {
            entry.set_visibility(false);
            entry.set_input_purpose(gtk4::InputPurpose::Password);
        }
        body_box.append(&entry);

        let btn = gtk4::Button::with_label(button_label);
        btn.add_css_class("suggested-action");

        let submit_fn = {
            let view_c = self.clone_handle();
            let entry_c = entry.clone();
            Rc::new(move || {
                let text = entry_c.text().trim().to_string();
                if !text.is_empty() {
                    view_c.send_wizard_command(&text);
                }
            })
        };
        let f1 = submit_fn.clone();
        btn.connect_clicked(move |_| f1());
        let f2 = submit_fn.clone();
        entry.connect_activate(move |_| f2());
        body_box.append(&btn);
        entry.grab_focus();
    }

    fn snapshot_source_state(&self) -> (HashSet<BridgeNetwork>, HashMap<BridgeNetwork, String>) {
        let data = self.ctx.data.lock().unwrap();
        let mut connected = HashSet::new();
        let mut explicitly_disconnected: HashSet<BridgeNetwork> =
            data.disconnected_networks.clone();
        // Track best bot room per network: prefer rooms with actual bot messages and latest timestamp.
        let mut bot_rooms_ranked: HashMap<BridgeNetwork, (bool, i64, String)> = HashMap::new();
        for room in data.rooms.values() {
            if room.is_bridge_bot_room {
                let candidate = (
                    !room.last_message.trim().is_empty(),
                    room.last_timestamp_ms,
                    room.id.clone(),
                );
                let replace = match bot_rooms_ranked.get(&room.network) {
                    None => true,
                    Some(prev) => (candidate.0, candidate.1) > (prev.0, prev.1),
                };
                if replace {
                    bot_rooms_ranked.insert(room.network, candidate);
                }
                let msg_lower = room.last_message.to_lowercase();
                if crate::state::AppData::is_bot_logout_message(&room.last_message) {
                    explicitly_disconnected.insert(room.network);
                } else if room.network.category() == BridgeCategory::Ai
                    || msg_lower.contains("successfully logged in")
                    || msg_lower.contains("logged in as")
                {
                    connected.insert(room.network);
                }
            } else if room.network != BridgeNetwork::Matrix {
                connected.insert(room.network);
            }
        }
        for net in &explicitly_disconnected {
            connected.remove(net);
        }
        let bot_rooms = bot_rooms_ranked
            .into_iter()
            .map(|(net, (_, _, id))| (net, id))
            .collect();
        (connected, bot_rooms)
    }

    fn clone_handle(&self) -> Self {
        Self {
            root: self.root.clone(),
            content_box: self.content_box.clone(),
            ctx: self.ctx.clone(),
            search_query: self.search_query.clone(),
            selected_category: self.selected_category.clone(),
            wizard: self.wizard.clone(),
        }
    }
}

fn current_time_ms() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}
