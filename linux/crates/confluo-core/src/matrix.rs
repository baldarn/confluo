use std::collections::{HashMap, HashSet};
use std::time::Duration;

use async_trait::async_trait;
use reqwest::Client;
use serde_json::{json, Value};
use thiserror::Error;
use url::Url;
use uuid::Uuid;

use crate::detector::BridgeNetworkDetector;
use crate::models::{
    ChatMessage, ChatRoomSummary, MessageKind, ReactionCount, SendStatus, SessionCredentials,
    UserSearchHit,
};

#[derive(Debug, Error)]
pub enum MatrixError {
    #[error("URL homeserver non valido: {0}")]
    InvalidHomeserverUrl(String),
    #[error("Sessione non autenticata")]
    NotAuthenticated,
    #[error("Errore di rete: {0}")]
    Network(#[from] reqwest::Error),
    #[error("Errore Matrix ({status}): {message}")]
    Api { status: u16, message: String },
    #[error("Troppe richieste (429, riprova tra {retry_after_ms}ms): {message}")]
    RateLimited { retry_after_ms: u64, message: String },
    #[error("Risposta JSON non valida: {0}")]
    Parse(String),
}

/// Parsed delta from a Matrix `/sync` call.
#[derive(Debug, Clone, Default)]
pub struct SyncBatch {
    pub next_batch: String,
    pub rooms: Vec<ChatRoomSummary>,
    pub timelines: HashMap<String, Vec<ChatMessage>>,
    pub prev_batches: HashMap<String, String>,
    pub typing_users: HashMap<String, Vec<String>>,
    pub invited_room_ids: Vec<String>,
    pub left_room_ids: Vec<String>,
}

/// Normalize a user-supplied homeserver input into a clean `http://` or `https://` base URL.
/// Rejects any non-http/https scheme (e.g., `javascript:`, `file:`, `ftp:`).
pub fn normalize_homeserver_url(raw: &str) -> Result<String, MatrixError> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Err(MatrixError::InvalidHomeserverUrl(
            "Homeserver vuoto".to_string(),
        ));
    }

    let candidate = if trimmed.contains("://") {
        trimmed.to_string()
    } else if let Some((scheme, _)) = trimmed.split_once(':') {
        // Distinguish "host:8448" from "javascript:alert(1)" or "file:/etc/passwd"
        let looks_like_host_port = trimmed
            .split_once(':')
            .and_then(|(_, rest)| rest.split('/').next())
            .is_some_and(|port| !port.is_empty() && port.chars().all(|c| c.is_ascii_digit()));
        if looks_like_host_port {
            format!("https://{trimmed}")
        } else {
            return Err(MatrixError::InvalidHomeserverUrl(format!(
                "Schema non supportato: {scheme}"
            )));
        }
    } else {
        format!("https://{trimmed}")
    };

    let parsed = Url::parse(&candidate)
        .map_err(|e| MatrixError::InvalidHomeserverUrl(e.to_string()))?;

    let scheme = parsed.scheme();
    if scheme != "https" && scheme != "http" {
        return Err(MatrixError::InvalidHomeserverUrl(format!(
            "Schema non consentito: {scheme}"
        )));
    }
    if parsed.host_str().is_none() {
        return Err(MatrixError::InvalidHomeserverUrl(
            "Host mancante".to_string(),
        ));
    }

    Ok(parsed.as_str().trim_end_matches('/').to_string())
}

#[async_trait]
pub trait MatrixSession: Send + Sync {
    async fn discover_homeserver(&self, input: &str) -> Result<String, MatrixError>;
    async fn login_password(
        &self,
        homeserver: &str,
        username: &str,
        password: &str,
    ) -> Result<SessionCredentials, MatrixError>;
    async fn login_token(
        &self,
        homeserver: &str,
        token: &str,
    ) -> Result<SessionCredentials, MatrixError>;
    async fn request_login_token(
        &self,
        creds: &SessionCredentials,
    ) -> Result<(String, u64), MatrixError>;
    async fn logout(&self, creds: &SessionCredentials) -> Result<(), MatrixError>;
    async fn sync(
        &self,
        creds: &SessionCredentials,
        since: Option<&str>,
        timeout_ms: u64,
    ) -> Result<SyncBatch, MatrixError>;
    async fn paginate_messages(
        &self,
        creds: &SessionCredentials,
        room_id: &str,
        from: &str,
        limit: u32,
    ) -> Result<(Vec<ChatMessage>, Option<String>), MatrixError>;
    async fn send_text(
        &self,
        creds: &SessionCredentials,
        room_id: &str,
        body: &str,
    ) -> Result<String, MatrixError>;
    async fn send_reply(
        &self,
        creds: &SessionCredentials,
        room_id: &str,
        reply_to_event_id: &str,
        body: &str,
    ) -> Result<String, MatrixError>;
    async fn edit_message(
        &self,
        creds: &SessionCredentials,
        room_id: &str,
        original_event_id: &str,
        new_body: &str,
    ) -> Result<String, MatrixError>;
    async fn redact_event(
        &self,
        creds: &SessionCredentials,
        room_id: &str,
        event_id: &str,
        reason: Option<&str>,
    ) -> Result<(), MatrixError>;
    async fn send_reaction(
        &self,
        creds: &SessionCredentials,
        room_id: &str,
        target_event_id: &str,
        emoji: &str,
    ) -> Result<String, MatrixError>;
    async fn upload_media(
        &self,
        creds: &SessionCredentials,
        filename: &str,
        mime_type: &str,
        bytes: Vec<u8>,
    ) -> Result<String, MatrixError>;
    async fn send_media_message(
        &self,
        creds: &SessionCredentials,
        room_id: &str,
        mxc_uri: &str,
        filename: &str,
        mime_type: &str,
        size: usize,
    ) -> Result<String, MatrixError>;
    async fn download_media(
        &self,
        creds: &SessionCredentials,
        mxc_uri: &str,
    ) -> Result<Vec<u8>, MatrixError>;
    async fn send_read_receipt(
        &self,
        creds: &SessionCredentials,
        room_id: &str,
        event_id: &str,
    ) -> Result<(), MatrixError>;
    async fn send_typing(
        &self,
        creds: &SessionCredentials,
        room_id: &str,
        typing: bool,
        timeout_ms: u64,
    ) -> Result<(), MatrixError>;
    async fn set_room_tag(
        &self,
        creds: &SessionCredentials,
        room_id: &str,
        tag: &str,
        enabled: bool,
    ) -> Result<(), MatrixError>;
    async fn search_users(
        &self,
        creds: &SessionCredentials,
        query: &str,
        limit: u32,
    ) -> Result<Vec<UserSearchHit>, MatrixError>;
    async fn create_direct_room(
        &self,
        creds: &SessionCredentials,
        invite_user_id: &str,
    ) -> Result<String, MatrixError>;
    async fn join_room(
        &self,
        creds: &SessionCredentials,
        room_id_or_alias: &str,
    ) -> Result<String, MatrixError>;
    async fn leave_room(
        &self,
        creds: &SessionCredentials,
        room_id: &str,
    ) -> Result<(), MatrixError>;
    async fn forget_room(
        &self,
        creds: &SessionCredentials,
        room_id: &str,
    ) -> Result<(), MatrixError>;
    async fn user_exists(&self, _creds: &SessionCredentials, _user_id: &str) -> Option<bool> {
        None
    }
}

#[derive(Clone)]
pub struct MatrixHttpClient {
    client: Client,
}

impl Default for MatrixHttpClient {
    fn default() -> Self {
        Self::new()
    }
}

impl MatrixHttpClient {
    pub fn new() -> Self {
        let client = Client::builder()
            .user_agent("Confluo-Linux/0.1.0")
            .connect_timeout(Duration::from_secs(15))
            .build()
            .expect("failed to build reqwest client");
        Self { client }
    }

    fn auth_header(creds: &SessionCredentials) -> String {
        format!("Bearer {}", creds.access_token)
    }

    async fn parse_json_response(resp: reqwest::Response) -> Result<Value, MatrixError> {
        let status = resp.status();
        let text = resp.text().await?;
        if !status.is_success() {
            return Err(parse_error_response(status.as_u16(), &text));
        }
        serde_json::from_str(&text).map_err(|e| MatrixError::Parse(e.to_string()))
    }

    async fn send_json_with_rate_limit_retry(
        &self,
        method: reqwest::Method,
        url: &str,
        creds: &SessionCredentials,
        payload: &Value,
    ) -> Result<Value, MatrixError> {
        const MAX_RETRIES: usize = 3;
        const MAX_RETRY_DELAY_MS: u64 = 15_000;

        for attempt in 0..=MAX_RETRIES {
            let resp = self
                .client
                .request(method.clone(), url)
                .header("Authorization", Self::auth_header(creds))
                .json(payload)
                .send()
                .await?;
            match Self::parse_json_response(resp).await {
                Ok(data) => return Ok(data),
                Err(MatrixError::RateLimited { retry_after_ms, .. }) if attempt < MAX_RETRIES => {
                    let wait_ms = retry_after_ms.saturating_add(150).min(MAX_RETRY_DELAY_MS);
                    tracing::debug!(
                        "Matrix HTTP 429 on {url}, retrying in {wait_ms}ms (attempt {}/{MAX_RETRIES})",
                        attempt + 1
                    );
                    tokio::time::sleep(Duration::from_millis(wait_ms)).await;
                }
                Err(err) => return Err(err),
            }
        }
        unreachable!()
    }
}

fn parse_error_response(status: u16, text: &str) -> MatrixError {
    let parsed = serde_json::from_str::<Value>(text).ok();
    let message = parsed
        .as_ref()
        .and_then(|v| v.get("error").and_then(|e| e.as_str()).map(String::from))
        .unwrap_or_else(|| text.to_string());
    if status == 429 {
        let retry_after_ms = parsed
            .as_ref()
            .and_then(|v| v.get("retry_after_ms").and_then(|n| n.as_u64()))
            .unwrap_or(2_000);
        return MatrixError::RateLimited {
            retry_after_ms,
            message,
        };
    }
    MatrixError::Api { status, message }
}

fn encode_segment(s: &str) -> String {
    url::form_urlencoded::byte_serialize(s.as_bytes()).collect()
}

fn build_text_content(body: &str) -> Value {
    if body.contains("**") || body.contains('`') || body.contains('*') {
        let html = simple_markdown_to_html(body);
        json!({
            "msgtype": "m.text",
            "body": body,
            "format": "org.matrix.custom.html",
            "formatted_body": html,
        })
    } else {
        json!({
            "msgtype": "m.text",
            "body": body,
        })
    }
}

fn simple_markdown_to_html(input: &str) -> String {
    let escaped = input
        .replace('&', "&amp;")
        .replace('<', "&lt;")
        .replace('>', "&gt;");
    let mut out = String::new();
    let mut chars = escaped.chars().peekable();
    let mut in_code = false;
    while let Some(c) = chars.next() {
        if c == '`' {
            if in_code {
                out.push_str("</code>");
            } else {
                out.push_str("<code>");
            }
            in_code = !in_code;
        } else if c == '\n' {
            out.push_str("<br/>");
        } else {
            out.push(c);
        }
    }
    if in_code {
        out.push_str("</code>");
    }
    out
}

#[async_trait]
impl MatrixSession for MatrixHttpClient {
    async fn discover_homeserver(&self, input: &str) -> Result<String, MatrixError> {
        let base = normalize_homeserver_url(input)?;
        let well_known_url = format!("{base}/.well-known/matrix/client");
        if let Ok(resp) = self
            .client
            .get(&well_known_url)
            .timeout(Duration::from_secs(6))
            .send()
            .await
        {
            if resp.status().is_success() {
                if let Ok(json) = resp.json::<Value>().await {
                    if let Some(discovered) = json
                        .get("m.homeserver")
                        .and_then(|hs| hs.get("base_url"))
                        .and_then(|u| u.as_str())
                    {
                        if let Ok(clean) = normalize_homeserver_url(discovered) {
                            return Ok(clean);
                        }
                    }
                }
            }
        }
        Ok(base)
    }

    async fn login_password(
        &self,
        homeserver: &str,
        username: &str,
        password: &str,
    ) -> Result<SessionCredentials, MatrixError> {
        let base = self.discover_homeserver(homeserver).await?;
        let url = format!("{base}/_matrix/client/v3/login");
        let payload = json!({
            "type": "m.login.password",
            "identifier": {
                "type": "m.id.user",
                "user": username.trim(),
            },
            "password": password,
            "initial_device_display_name": "Confluo Linux",
        });
        let resp = self.client.post(&url).json(&payload).send().await?;
        let data = Self::parse_json_response(resp).await?;

        let user_id = data
            .get("user_id")
            .and_then(|v| v.as_str())
            .ok_or_else(|| MatrixError::Parse("user_id mancante".into()))?
            .to_string();
        let access_token = data
            .get("access_token")
            .and_then(|v| v.as_str())
            .ok_or_else(|| MatrixError::Parse("access_token mancante".into()))?
            .to_string();
        let device_id = data
            .get("device_id")
            .and_then(|v| v.as_str())
            .unwrap_or("CONFLUO_LINUX")
            .to_string();

        Ok(SessionCredentials {
            homeserver: base,
            user_id,
            access_token,
            device_id,
        })
    }

    async fn login_token(
        &self,
        homeserver: &str,
        token: &str,
    ) -> Result<SessionCredentials, MatrixError> {
        let base = self.discover_homeserver(homeserver).await?;
        let url = format!("{base}/_matrix/client/v3/login");
        let payload = json!({
            "type": "m.login.token",
            "token": token.trim(),
            "initial_device_display_name": "Confluo Linux",
        });
        let resp = self.client.post(&url).json(&payload).send().await?;
        let data = Self::parse_json_response(resp).await?;

        let user_id = data
            .get("user_id")
            .and_then(|v| v.as_str())
            .ok_or_else(|| MatrixError::Parse("user_id mancante".into()))?
            .to_string();
        let access_token = data
            .get("access_token")
            .and_then(|v| v.as_str())
            .ok_or_else(|| MatrixError::Parse("access_token mancante".into()))?
            .to_string();
        let device_id = data
            .get("device_id")
            .and_then(|v| v.as_str())
            .unwrap_or("CONFLUO_LINUX")
            .to_string();

        Ok(SessionCredentials {
            homeserver: base,
            user_id,
            access_token,
            device_id,
        })
    }

    async fn request_login_token(
        &self,
        creds: &SessionCredentials,
    ) -> Result<(String, u64), MatrixError> {
        let base = normalize_homeserver_url(&creds.homeserver)?;
        let url = format!("{base}/_matrix/client/v1/login/get_token");
        let resp = self
            .client
            .post(&url)
            .bearer_auth(&creds.access_token)
            .json(&json!({}))
            .timeout(Duration::from_secs(10))
            .send()
            .await?;
        let data = Self::parse_json_response(resp).await?;
        let token = data
            .get("login_token")
            .and_then(|v| v.as_str())
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .ok_or_else(|| MatrixError::Parse("login_token mancante".into()))?
            .to_string();
        let expires_in_ms = data
            .get("expires_in_ms")
            .and_then(|v| v.as_u64())
            .unwrap_or(300_000);
        Ok((token, expires_in_ms))
    }

    async fn logout(&self, creds: &SessionCredentials) -> Result<(), MatrixError> {
        let base = normalize_homeserver_url(&creds.homeserver)?;
        let url = format!("{base}/_matrix/client/v3/logout");
        let resp = self
            .client
            .post(&url)
            .header("Authorization", Self::auth_header(creds))
            .json(&json!({}))
            .send()
            .await?;
        let _ = Self::parse_json_response(resp).await?;
        Ok(())
    }

    async fn sync(
        &self,
        creds: &SessionCredentials,
        since: Option<&str>,
        timeout_ms: u64,
    ) -> Result<SyncBatch, MatrixError> {
        let base = normalize_homeserver_url(&creds.homeserver)?;
        let mut url = format!("{base}/_matrix/client/v3/sync?timeout={timeout_ms}");
        if let Some(token) = since {
            url.push_str("&since=");
            url.push_str(&encode_segment(token));
        } else {
            let filter = json!({
                "room": {
                    "timeline": { "limit": 30 },
                    "state": { "lazy_load_members": true }
                }
            })
            .to_string();
            url.push_str("&filter=");
            url.push_str(&encode_segment(&filter));
        }

        let resp = self
            .client
            .get(&url)
            .header("Authorization", Self::auth_header(creds))
            .timeout(Duration::from_millis(timeout_ms + 20_000))
            .send()
            .await?;
        let data = Self::parse_json_response(resp).await?;
        parse_sync_response(&data, &creds.user_id)
    }

    async fn paginate_messages(
        &self,
        creds: &SessionCredentials,
        room_id: &str,
        from: &str,
        limit: u32,
    ) -> Result<(Vec<ChatMessage>, Option<String>), MatrixError> {
        let base = normalize_homeserver_url(&creds.homeserver)?;
        let url = format!(
            "{base}/_matrix/client/v3/rooms/{}/messages?from={}&dir=b&limit={limit}",
            encode_segment(room_id),
            encode_segment(from),
        );
        let resp = self
            .client
            .get(&url)
            .header("Authorization", Self::auth_header(creds))
            .send()
            .await?;
        let data = Self::parse_json_response(resp).await?;
        let end = data.get("end").and_then(|v| v.as_str()).map(String::from);
        let chunk = data
            .get("chunk")
            .and_then(|v| v.as_array())
            .cloned()
            .unwrap_or_default();

        let mut msgs = parse_timeline_events(room_id, &chunk, &creds.user_id, &HashMap::new());
        msgs.reverse();
        Ok((msgs, end))
    }

    async fn send_text(
        &self,
        creds: &SessionCredentials,
        room_id: &str,
        body: &str,
    ) -> Result<String, MatrixError> {
        let base = normalize_homeserver_url(&creds.homeserver)?;
        let txn_id = Uuid::new_v4().to_string();
        let url = format!(
            "{base}/_matrix/client/v3/rooms/{}/send/m.room.message/{txn_id}",
            encode_segment(room_id)
        );
        let payload = build_text_content(body);
        let data = self
            .send_json_with_rate_limit_retry(reqwest::Method::PUT, &url, creds, &payload)
            .await?;
        Ok(data
            .get("event_id")
            .and_then(|v| v.as_str())
            .unwrap_or_default()
            .to_string())
    }

    async fn send_reply(
        &self,
        creds: &SessionCredentials,
        room_id: &str,
        reply_to_event_id: &str,
        body: &str,
    ) -> Result<String, MatrixError> {
        let base = normalize_homeserver_url(&creds.homeserver)?;
        let txn_id = Uuid::new_v4().to_string();
        let url = format!(
            "{base}/_matrix/client/v3/rooms/{}/send/m.room.message/{txn_id}",
            encode_segment(room_id)
        );
        let mut content = build_text_content(body);
        if let Some(obj) = content.as_object_mut() {
            obj.insert(
                "m.relates_to".to_string(),
                json!({
                    "m.in_reply_to": { "event_id": reply_to_event_id }
                }),
            );
        }
        let data = self
            .send_json_with_rate_limit_retry(reqwest::Method::PUT, &url, creds, &content)
            .await?;
        Ok(data
            .get("event_id")
            .and_then(|v| v.as_str())
            .unwrap_or_default()
            .to_string())
    }

    async fn edit_message(
        &self,
        creds: &SessionCredentials,
        room_id: &str,
        original_event_id: &str,
        new_body: &str,
    ) -> Result<String, MatrixError> {
        let base = normalize_homeserver_url(&creds.homeserver)?;
        let txn_id = Uuid::new_v4().to_string();
        let url = format!(
            "{base}/_matrix/client/v3/rooms/{}/send/m.room.message/{txn_id}",
            encode_segment(room_id)
        );
        let payload = json!({
            "msgtype": "m.text",
            "body": format!("* {new_body}"),
            "m.new_content": build_text_content(new_body),
            "m.relates_to": {
                "rel_type": "m.replace",
                "event_id": original_event_id,
            }
        });
        let resp = self
            .client
            .put(&url)
            .header("Authorization", Self::auth_header(creds))
            .json(&payload)
            .send()
            .await?;
        let data = Self::parse_json_response(resp).await?;
        Ok(data
            .get("event_id")
            .and_then(|v| v.as_str())
            .unwrap_or_default()
            .to_string())
    }

    async fn redact_event(
        &self,
        creds: &SessionCredentials,
        room_id: &str,
        event_id: &str,
        reason: Option<&str>,
    ) -> Result<(), MatrixError> {
        let base = normalize_homeserver_url(&creds.homeserver)?;
        let txn_id = Uuid::new_v4().to_string();
        let url = format!(
            "{base}/_matrix/client/v3/rooms/{}/redact/{}/{txn_id}",
            encode_segment(room_id),
            encode_segment(event_id),
        );
        let payload = match reason {
            Some(r) => json!({ "reason": r }),
            None => json!({}),
        };
        let resp = self
            .client
            .put(&url)
            .header("Authorization", Self::auth_header(creds))
            .json(&payload)
            .send()
            .await?;
        let _ = Self::parse_json_response(resp).await?;
        Ok(())
    }

    async fn send_reaction(
        &self,
        creds: &SessionCredentials,
        room_id: &str,
        target_event_id: &str,
        emoji: &str,
    ) -> Result<String, MatrixError> {
        let base = normalize_homeserver_url(&creds.homeserver)?;
        let txn_id = Uuid::new_v4().to_string();
        let url = format!(
            "{base}/_matrix/client/v3/rooms/{}/send/m.reaction/{txn_id}",
            encode_segment(room_id)
        );
        let payload = json!({
            "m.relates_to": {
                "rel_type": "m.annotation",
                "event_id": target_event_id,
                "key": emoji,
            }
        });
        let resp = self
            .client
            .put(&url)
            .header("Authorization", Self::auth_header(creds))
            .json(&payload)
            .send()
            .await?;
        let data = Self::parse_json_response(resp).await?;
        Ok(data
            .get("event_id")
            .and_then(|v| v.as_str())
            .unwrap_or_default()
            .to_string())
    }

    async fn upload_media(
        &self,
        creds: &SessionCredentials,
        filename: &str,
        mime_type: &str,
        bytes: Vec<u8>,
    ) -> Result<String, MatrixError> {
        let base = normalize_homeserver_url(&creds.homeserver)?;
        let url = format!(
            "{base}/_matrix/media/v3/upload?filename={}",
            encode_segment(filename)
        );
        let resp = self
            .client
            .post(&url)
            .header("Authorization", Self::auth_header(creds))
            .header("Content-Type", mime_type)
            .body(bytes)
            .send()
            .await?;
        let data = Self::parse_json_response(resp).await?;
        data.get("content_uri")
            .and_then(|v| v.as_str())
            .map(String::from)
            .ok_or_else(|| MatrixError::Parse("content_uri mancante".into()))
    }

    async fn send_media_message(
        &self,
        creds: &SessionCredentials,
        room_id: &str,
        mxc_uri: &str,
        filename: &str,
        mime_type: &str,
        size: usize,
    ) -> Result<String, MatrixError> {
        let base = normalize_homeserver_url(&creds.homeserver)?;
        let txn_id = Uuid::new_v4().to_string();
        let url = format!(
            "{base}/_matrix/client/v3/rooms/{}/send/m.room.message/{txn_id}",
            encode_segment(room_id)
        );
        let msgtype = if mime_type.starts_with("image/") {
            "m.image"
        } else if mime_type.starts_with("audio/") {
            "m.audio"
        } else if mime_type.starts_with("video/") {
            "m.video"
        } else {
            "m.file"
        };
        let payload = json!({
            "msgtype": msgtype,
            "body": filename,
            "filename": filename,
            "url": mxc_uri,
            "info": {
                "mimetype": mime_type,
                "size": size,
            }
        });
        let resp = self
            .client
            .put(&url)
            .header("Authorization", Self::auth_header(creds))
            .json(&payload)
            .send()
            .await?;
        let data = Self::parse_json_response(resp).await?;
        Ok(data
            .get("event_id")
            .and_then(|v| v.as_str())
            .unwrap_or_default()
            .to_string())
    }

    /// Checks whether a Matrix user (e.g. a bridge bot) is registered on the homeserver.
    /// Returns `Some(true)` on 2xx, `Some(false)` on 404, and `None` on transient/network errors.
    async fn user_exists(&self, creds: &SessionCredentials, user_id: &str) -> Option<bool> {
        let base = normalize_homeserver_url(&creds.homeserver).ok()?;
        let url = format!(
            "{base}/_matrix/client/v3/profile/{}",
            encode_segment(user_id)
        );
        let resp = self
            .client
            .get(&url)
            .header("Authorization", Self::auth_header(creds))
            .timeout(std::time::Duration::from_secs(5))
            .send()
            .await
            .ok()?;
        let status = resp.status();
        if status.is_success() {
            Some(true)
        } else if status == reqwest::StatusCode::NOT_FOUND {
            Some(false)
        } else {
            None
        }
    }

    async fn download_media(
        &self,
        creds: &SessionCredentials,
        mxc_uri: &str,
    ) -> Result<Vec<u8>, MatrixError> {
        let stripped = mxc_uri
            .strip_prefix("mxc://")
            .ok_or_else(|| MatrixError::Parse("URI mxc:// non valido".into()))?;
        let (server, media_id) = stripped
            .split_once('/')
            .ok_or_else(|| MatrixError::Parse("URI mxc:// incompleto".into()))?;
        let base = normalize_homeserver_url(&creds.homeserver)?;

        let auth_url = format!(
            "{base}/_matrix/client/v1/media/download/{}/{}",
            encode_segment(server),
            encode_segment(media_id),
        );
        let resp = self
            .client
            .get(&auth_url)
            .header("Authorization", Self::auth_header(creds))
            .send()
            .await?;
        if resp.status().is_success() {
            return Ok(resp.bytes().await?.to_vec());
        }

        let legacy_url = format!(
            "{base}/_matrix/media/v3/download/{}/{}",
            encode_segment(server),
            encode_segment(media_id),
        );
        let resp = self
            .client
            .get(&legacy_url)
            .header("Authorization", Self::auth_header(creds))
            .send()
            .await?;
        if !resp.status().is_success() {
            return Err(MatrixError::Api {
                status: resp.status().as_u16(),
                message: "Download media fallito".into(),
            });
        }
        Ok(resp.bytes().await?.to_vec())
    }

    async fn send_read_receipt(
        &self,
        creds: &SessionCredentials,
        room_id: &str,
        event_id: &str,
    ) -> Result<(), MatrixError> {
        let base = normalize_homeserver_url(&creds.homeserver)?;
        let url = format!(
            "{base}/_matrix/client/v3/rooms/{}/receipt/m.read/{}",
            encode_segment(room_id),
            encode_segment(event_id),
        );
        let resp = self
            .client
            .post(&url)
            .header("Authorization", Self::auth_header(creds))
            .json(&json!({}))
            .send()
            .await?;
        let _ = Self::parse_json_response(resp).await?;
        Ok(())
    }

    async fn send_typing(
        &self,
        creds: &SessionCredentials,
        room_id: &str,
        typing: bool,
        timeout_ms: u64,
    ) -> Result<(), MatrixError> {
        let base = normalize_homeserver_url(&creds.homeserver)?;
        let url = format!(
            "{base}/_matrix/client/v3/rooms/{}/typing/{}",
            encode_segment(room_id),
            encode_segment(&creds.user_id),
        );
        let payload = if typing {
            json!({ "typing": true, "timeout": timeout_ms })
        } else {
            json!({ "typing": false })
        };
        let resp = self
            .client
            .put(&url)
            .header("Authorization", Self::auth_header(creds))
            .json(&payload)
            .send()
            .await?;
        let _ = Self::parse_json_response(resp).await?;
        Ok(())
    }

    async fn set_room_tag(
        &self,
        creds: &SessionCredentials,
        room_id: &str,
        tag: &str,
        enabled: bool,
    ) -> Result<(), MatrixError> {
        let base = normalize_homeserver_url(&creds.homeserver)?;
        let url = format!(
            "{base}/_matrix/client/v3/user/{}/rooms/{}/tags/{}",
            encode_segment(&creds.user_id),
            encode_segment(room_id),
            encode_segment(tag),
        );
        let req = if enabled {
            self.client
                .put(&url)
                .header("Authorization", Self::auth_header(creds))
                .json(&json!({ "order": 0.5 }))
        } else {
            self.client
                .delete(&url)
                .header("Authorization", Self::auth_header(creds))
        };
        let resp = req.send().await?;
        let _ = Self::parse_json_response(resp).await?;
        Ok(())
    }

    async fn search_users(
        &self,
        creds: &SessionCredentials,
        query: &str,
        limit: u32,
    ) -> Result<Vec<UserSearchHit>, MatrixError> {
        let base = normalize_homeserver_url(&creds.homeserver)?;
        let url = format!("{base}/_matrix/client/v3/user_directory/search");
        let resp = self
            .client
            .post(&url)
            .header("Authorization", Self::auth_header(creds))
            .json(&json!({ "search_term": query, "limit": limit }))
            .send()
            .await?;
        let data = Self::parse_json_response(resp).await?;
        let results = data
            .get("results")
            .and_then(|v| v.as_array())
            .cloned()
            .unwrap_or_default();

        Ok(results
            .into_iter()
            .filter_map(|item| {
                let user_id = item.get("user_id")?.as_str()?.to_string();
                let display_name = item
                    .get("display_name")
                    .and_then(|v| v.as_str())
                    .map(String::from);
                let avatar_url = item
                    .get("avatar_url")
                    .and_then(|v| v.as_str())
                    .map(String::from);
                Some(UserSearchHit {
                    user_id,
                    display_name,
                    avatar_url,
                })
            })
            .collect())
    }

    async fn create_direct_room(
        &self,
        creds: &SessionCredentials,
        invite_user_id: &str,
    ) -> Result<String, MatrixError> {
        let base = normalize_homeserver_url(&creds.homeserver)?;
        let url = format!("{base}/_matrix/client/v3/createRoom");
        let payload = json!({
            "is_direct": true,
            "invite": [invite_user_id],
            "preset": "trusted_private_chat",
        });
        let data = self
            .send_json_with_rate_limit_retry(reqwest::Method::POST, &url, creds, &payload)
            .await?;
        data.get("room_id")
            .and_then(|v| v.as_str())
            .map(String::from)
            .ok_or_else(|| MatrixError::Parse("room_id mancante".into()))
    }

    async fn join_room(
        &self,
        creds: &SessionCredentials,
        room_id_or_alias: &str,
    ) -> Result<String, MatrixError> {
        let base = normalize_homeserver_url(&creds.homeserver)?;
        let url = format!(
            "{base}/_matrix/client/v3/join/{}",
            encode_segment(room_id_or_alias)
        );
        let resp = self
            .client
            .post(&url)
            .header("Authorization", Self::auth_header(creds))
            .json(&json!({}))
            .send()
            .await?;
        let data = Self::parse_json_response(resp).await?;
        Ok(data
            .get("room_id")
            .and_then(|v| v.as_str())
            .unwrap_or(room_id_or_alias)
            .to_string())
    }

    async fn leave_room(
        &self,
        creds: &SessionCredentials,
        room_id: &str,
    ) -> Result<(), MatrixError> {
        let base = normalize_homeserver_url(&creds.homeserver)?;
        let url = format!(
            "{base}/_matrix/client/v3/rooms/{}/leave",
            encode_segment(room_id)
        );
        self.send_json_with_rate_limit_retry(reqwest::Method::POST, &url, creds, &json!({}))
            .await?;
        Ok(())
    }

    async fn forget_room(
        &self,
        creds: &SessionCredentials,
        room_id: &str,
    ) -> Result<(), MatrixError> {
        let base = normalize_homeserver_url(&creds.homeserver)?;
        let url = format!(
            "{base}/_matrix/client/v3/rooms/{}/forget",
            encode_segment(room_id)
        );
        self.send_json_with_rate_limit_retry(reqwest::Method::POST, &url, creds, &json!({}))
            .await?;
        Ok(())
    }
}

/// Pure `/sync` JSON parser (unit-testable without network I/O).
pub fn parse_sync_response(data: &Value, self_user_id: &str) -> Result<SyncBatch, MatrixError> {
    let next_batch = data
        .get("next_batch")
        .and_then(|v| v.as_str())
        .ok_or_else(|| MatrixError::Parse("next_batch mancante".into()))?
        .to_string();

    // Collect m.direct room IDs from global account_data
    let mut direct_rooms: HashSet<String> = HashSet::new();
    if let Some(events) = data
        .get("account_data")
        .and_then(|ad| ad.get("events"))
        .and_then(|e| e.as_array())
    {
        for ev in events {
            if ev.get("type").and_then(|t| t.as_str()) == Some("m.direct") {
                if let Some(map) = ev.get("content").and_then(|c| c.as_object()) {
                    for room_list in map.values() {
                        if let Some(arr) = room_list.as_array() {
                            for rid in arr.iter().filter_map(|v| v.as_str()) {
                                direct_rooms.insert(rid.to_string());
                            }
                        }
                    }
                }
            }
        }
    }

    let mut batch = SyncBatch {
        next_batch,
        ..Default::default()
    };

    if let Some(invites) = data
        .get("rooms")
        .and_then(|r| r.get("invite"))
        .and_then(|i| i.as_object())
    {
        batch.invited_room_ids = invites
            .iter()
            .filter(|(_, invite_val)| {
                let events = invite_val
                    .get("invite_state")
                    .and_then(|s| s.get("events"))
                    .and_then(|e| e.as_array());
                let is_space = events.into_iter().flatten().any(|ev| {
                    ev.get("type").and_then(|t| t.as_str()) == Some("m.room.create")
                        && ev
                            .get("content")
                            .and_then(|c| c.get("type"))
                            .and_then(|t| t.as_str())
                            == Some("m.space")
                });
                !is_space
            })
            .map(|(rid, _)| rid.clone())
            .collect();
    }

    if let Some(leaves) = data
        .get("rooms")
        .and_then(|r| r.get("leave"))
        .and_then(|l| l.as_object())
    {
        batch.left_room_ids = leaves.keys().cloned().collect();
    }

    let Some(joined) = data
        .get("rooms")
        .and_then(|r| r.get("join"))
        .and_then(|j| j.as_object())
    else {
        return Ok(batch);
    };

    for (room_id, room_val) in joined {
        let mut room_name: Option<String> = None;
        let mut topic: Option<String> = None;
        let mut canonical_alias: Option<String> = None;
        let mut avatar_url: Option<String> = None;
        let mut is_encrypted = false;
        let mut is_space = false;
        let mut member_names: HashMap<String, String> = HashMap::new();
        let mut member_ids: Vec<String> = Vec::new();

        let state_events = room_val
            .get("state")
            .and_then(|s| s.get("events"))
            .and_then(|e| e.as_array());
        let timeline_events = room_val
            .get("timeline")
            .and_then(|t| t.get("events"))
            .and_then(|e| e.as_array());

        for ev in state_events
            .into_iter()
            .flatten()
            .chain(timeline_events.into_iter().flatten())
        {
            let ev_type = ev.get("type").and_then(|v| v.as_str()).unwrap_or("");
            let content = ev.get("content").unwrap_or(&Value::Null);
            match ev_type {
                "m.room.create" => {
                    if content.get("type").and_then(|v| v.as_str()) == Some("m.space") {
                        is_space = true;
                    }
                }
                "m.space.child" => {
                    is_space = true;
                }
                "m.room.name" => {
                    if let Some(n) = content.get("name").and_then(|v| v.as_str()) {
                        if !n.trim().is_empty() {
                            room_name = Some(n.to_string());
                        }
                    }
                }
                "m.room.topic" => {
                    if let Some(t) = content.get("topic").and_then(|v| v.as_str()) {
                        topic = Some(t.to_string());
                    }
                }
                "m.room.canonical_alias" => {
                    if let Some(a) = content.get("alias").and_then(|v| v.as_str()) {
                        canonical_alias = Some(a.to_string());
                    }
                }
                "m.room.avatar" => {
                    if let Some(u) = content.get("url").and_then(|v| v.as_str()) {
                        avatar_url = Some(u.to_string());
                    }
                }
                "m.room.encryption" => {
                    is_encrypted = true;
                }
                "m.room.member" => {
                    if let Some(uid) = ev.get("state_key").and_then(|v| v.as_str()) {
                        let membership = content
                            .get("membership")
                            .and_then(|v| v.as_str())
                            .unwrap_or("");
                        if membership == "join" || membership == "invite" {
                            if !member_ids.iter().any(|m| m == uid) {
                                member_ids.push(uid.to_string());
                            }
                            if let Some(dn) = content.get("displayname").and_then(|v| v.as_str()) {
                                member_names.insert(uid.to_string(), dn.to_string());
                            }
                        }
                    }
                }
                _ => {}
            }
        }

        if is_space {
            continue;
        }

        // Room account_data tags (m.favourite, m.lowpriority)
        let mut is_pinned = false;
        let mut is_low_priority = false;
        if let Some(ad_events) = room_val
            .get("account_data")
            .and_then(|ad| ad.get("events"))
            .and_then(|e| e.as_array())
        {
            for ev in ad_events {
                if ev.get("type").and_then(|v| v.as_str()) == Some("m.tag") {
                    if let Some(tags) = ev
                        .get("content")
                        .and_then(|c| c.get("tags"))
                        .and_then(|t| t.as_object())
                    {
                        is_pinned = tags.contains_key("m.favourite");
                        is_low_priority = tags.contains_key("m.lowpriority");
                    }
                }
            }
        }

        // Typing ephemeral events
        if let Some(eph_events) = room_val
            .get("ephemeral")
            .and_then(|ep| ep.get("events"))
            .and_then(|e| e.as_array())
        {
            for ev in eph_events {
                if ev.get("type").and_then(|v| v.as_str()) == Some("m.typing") {
                    let users: Vec<String> = ev
                        .get("content")
                        .and_then(|c| c.get("user_ids"))
                        .and_then(|u| u.as_array())
                        .into_iter()
                        .flatten()
                        .filter_map(|v| v.as_str())
                        .filter(|uid| *uid != self_user_id)
                        .map(String::from)
                        .collect();
                    batch.typing_users.insert(room_id.clone(), users);
                }
            }
        }

        // Summary counts & heroes
        let summary = room_val.get("summary");
        let joined_count = summary
            .and_then(|s| s.get("m.joined_member_count"))
            .and_then(|v| v.as_u64())
            .map(|n| n as u32)
            .unwrap_or_else(|| member_ids.len().max(1) as u32);

        if let Some(heroes) = summary
            .and_then(|s| s.get("m.heroes"))
            .and_then(|h| h.as_array())
        {
            for hero in heroes.iter().filter_map(|v| v.as_str()) {
                if !member_ids.iter().any(|m| m == hero) {
                    member_ids.push(hero.to_string());
                }
            }
        }

        let display_name = room_name.clone().unwrap_or_else(|| {
            member_ids
                .iter()
                .find(|uid| uid.as_str() != self_user_id)
                .map(|uid| {
                    member_names
                        .get(uid)
                        .cloned()
                        .unwrap_or_else(|| uid.trim_start_matches('@').split(':').next().unwrap_or(uid).to_string())
                })
                .unwrap_or_else(|| room_id.clone())
        });

        let unread_count = room_val
            .get("unread_notifications")
            .and_then(|u| u.get("notification_count"))
            .and_then(|v| v.as_u64())
            .unwrap_or(0) as u32;

        if let Some(prev) = room_val
            .get("timeline")
            .and_then(|t| t.get("prev_batch"))
            .and_then(|v| v.as_str())
        {
            batch.prev_batches.insert(room_id.clone(), prev.to_string());
        }

        let messages = timeline_events
            .map(|evs| parse_timeline_events(room_id, evs, self_user_id, &member_names))
            .unwrap_or_default();

        let (last_message, last_timestamp_ms) = messages
            .last()
            .map(|m| (m.body.clone(), m.timestamp_ms))
            .unwrap_or_else(|| (String::new(), 0));

        let is_direct = direct_rooms.contains(room_id) || joined_count <= 2;
        let network = BridgeNetworkDetector::detect_network(
            Some(&display_name),
            topic.as_deref(),
            canonical_alias.as_deref(),
            &member_ids,
        );
        let is_whatsapp_status = BridgeNetworkDetector::is_whatsapp_status_room(
            room_name.as_deref().or(Some(&display_name)),
            topic.as_deref(),
            canonical_alias.as_deref(),
        );
        let is_bridge_bot_room = BridgeNetworkDetector::is_bridge_bot_room(
            Some(&display_name),
            &member_ids,
            if last_message.is_empty() {
                None
            } else {
                Some(&last_message)
            },
            is_direct,
            Some(joined_count),
        );

        if !messages.is_empty() {
            batch.timelines.insert(room_id.clone(), messages);
        }

        batch.rooms.push(ChatRoomSummary {
            id: room_id.clone(),
            display_name,
            last_message,
            last_timestamp_ms,
            unread_count,
            is_marked_unread: false,
            is_encrypted,
            is_direct,
            is_pinned,
            is_low_priority,
            network,
            avatar_url,
            is_bridge_bot_room,
            member_user_ids: member_ids,
            joined_members_count: joined_count,
            is_whatsapp_status,
        });
    }

    Ok(batch)
}

fn parse_timeline_events(
    room_id: &str,
    events: &[Value],
    self_user_id: &str,
    member_names: &HashMap<String, String>,
) -> Vec<ChatMessage> {
    let mut messages: Vec<ChatMessage> = Vec::new();
    let mut reactions_by_event: HashMap<String, Vec<(String, String)>> = HashMap::new();
    let mut edits_by_event: HashMap<String, String> = HashMap::new();
    let mut redacted_events: HashSet<String> = HashSet::new();

    for ev in events {
        let ev_type = ev.get("type").and_then(|v| v.as_str()).unwrap_or("");
        let sender = ev.get("sender").and_then(|v| v.as_str()).unwrap_or("");
        let content = ev.get("content").unwrap_or(&Value::Null);

        if ev_type == "m.reaction" {
            if let Some(rel) = content.get("m.relates_to") {
                if rel.get("rel_type").and_then(|v| v.as_str()) == Some("m.annotation") {
                    if let (Some(target), Some(key)) = (
                        rel.get("event_id").and_then(|v| v.as_str()),
                        rel.get("key").and_then(|v| v.as_str()),
                    ) {
                        reactions_by_event
                            .entry(target.to_string())
                            .or_default()
                            .push((key.to_string(), sender.to_string()));
                    }
                }
            }
            continue;
        }

        if ev_type == "m.room.redaction" {
            if let Some(redacts) = ev.get("redacts").and_then(|v| v.as_str()) {
                redacted_events.insert(redacts.to_string());
            }
            continue;
        }

        if ev_type != "m.room.message" && ev_type != "m.room.encrypted" {
            continue;
        }

        // Handle m.replace edits
        if let Some(rel) = content.get("m.relates_to") {
            if rel.get("rel_type").and_then(|v| v.as_str()) == Some("m.replace") {
                if let (Some(target), Some(new_body)) = (
                    rel.get("event_id").and_then(|v| v.as_str()),
                    content
                        .get("m.new_content")
                        .and_then(|nc| nc.get("body"))
                        .and_then(|v| v.as_str()),
                ) {
                    edits_by_event.insert(target.to_string(), new_body.to_string());
                }
                continue;
            }
        }

        let event_id = ev
            .get("event_id")
            .and_then(|v| v.as_str())
            .unwrap_or("")
            .to_string();
        let timestamp_ms = ev
            .get("origin_server_ts")
            .and_then(|v| v.as_i64())
            .unwrap_or(0);

        let sender_name = member_names.get(sender).cloned().unwrap_or_else(|| {
            sender
                .trim_start_matches('@')
                .split(':')
                .next()
                .unwrap_or(sender)
                .to_string()
        });

        let (kind, body) = if ev_type == "m.room.encrypted" {
            (
                MessageKind::Notice,
                "🔒 Messaggio cifrato (richiede Recovery Key)".to_string(),
            )
        } else if content.as_object().is_some_and(|o| o.is_empty()) {
            (MessageKind::Redacted, "Messaggio eliminato".to_string())
        } else {
            let msgtype = content.get("msgtype").and_then(|v| v.as_str()).unwrap_or("");
            let raw_body = content
                .get("body")
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .to_string();
            let k = match msgtype {
                "m.text" | "m.emote" => MessageKind::Text,
                "m.image" => MessageKind::Image,
                "m.audio" => MessageKind::Audio,
                "m.video" => MessageKind::Video,
                "m.file" => MessageKind::File,
                "m.notice" => MessageKind::Notice,
                _ => MessageKind::Other,
            };
            (k, raw_body)
        };

        let reply_to_event_id = content
            .get("m.relates_to")
            .and_then(|r| r.get("m.in_reply_to"))
            .and_then(|r| r.get("event_id"))
            .and_then(|v| v.as_str())
            .map(String::from);

        let media_url = content.get("url").and_then(|v| v.as_str()).map(String::from);
        let mime_type = content
            .get("info")
            .and_then(|i| i.get("mimetype"))
            .and_then(|v| v.as_str())
            .map(String::from);
        let filename = content
            .get("filename")
            .and_then(|v| v.as_str())
            .map(String::from);

        messages.push(ChatMessage {
            id: if event_id.is_empty() {
                Uuid::new_v4().to_string()
            } else {
                event_id.clone()
            },
            event_id: if event_id.is_empty() {
                None
            } else {
                Some(event_id)
            },
            sender_id: sender.to_string(),
            sender_name,
            sender_avatar_url: None,
            is_own: sender == self_user_id,
            timestamp_ms,
            body,
            kind,
            media_url,
            mime_type,
            filename,
            reply_to_event_id,
            reply_to_body: None,
            reply_to_sender: None,
            reactions: Vec::new(),
            send_status: SendStatus::Sent,
            is_edited: false,
            room_id: room_id.to_string(),
            network: None,
        });
    }

    // Apply edits, redactions, reactions, and resolve reply previews within the batch
    let lookup: HashMap<String, (String, String)> = messages
        .iter()
        .filter_map(|m| {
            m.event_id
                .as_ref()
                .map(|id| (id.clone(), (m.sender_name.clone(), m.body.clone())))
        })
        .collect();

    for msg in &mut messages {
        if let Some(ref eid) = msg.event_id {
            if redacted_events.contains(eid) {
                msg.kind = MessageKind::Redacted;
                msg.body = "Messaggio eliminato".to_string();
            }
            if let Some(new_body) = edits_by_event.get(eid) {
                msg.body = new_body.clone();
                msg.is_edited = true;
            }
            if let Some(list) = reactions_by_event.get(eid) {
                let mut counts: HashMap<String, (u32, bool)> = HashMap::new();
                for (emoji, who) in list {
                    let entry = counts.entry(emoji.clone()).or_insert((0, false));
                    entry.0 += 1;
                    if who == self_user_id {
                        entry.1 = true;
                    }
                }
                msg.reactions = counts
                    .into_iter()
                    .map(|(emoji, (count, reacted_by_me))| ReactionCount {
                        emoji,
                        count,
                        reacted_by_me,
                    })
                    .collect();
                msg.reactions.sort_by(|a, b| a.emoji.cmp(&b.emoji));
            }
        }
        if let Some(ref reply_id) = msg.reply_to_event_id {
            if let Some((sender, body)) = lookup.get(reply_id) {
                msg.reply_to_sender = Some(sender.clone());
                msg.reply_to_body = Some(body.clone());
            }
        }
    }

    messages
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::models::BridgeNetwork;

    #[test]
    fn normalizes_valid_homeservers_and_rejects_bad_schemes() {
        assert_eq!(
            normalize_homeserver_url("matrix.example.org").unwrap(),
            "https://matrix.example.org"
        );
        assert_eq!(
            normalize_homeserver_url("https://matrix.example.org/").unwrap(),
            "https://matrix.example.org"
        );
        assert_eq!(
            normalize_homeserver_url("http://localhost:8008/").unwrap(),
            "http://localhost:8008"
        );
        assert_eq!(
            normalize_homeserver_url("matrix.example.org:8448").unwrap(),
            "https://matrix.example.org:8448"
        );
        assert!(normalize_homeserver_url("javascript:alert(1)").is_err());
        assert!(normalize_homeserver_url("file:///etc/passwd").is_err());
        assert!(normalize_homeserver_url("ftp://example.org").is_err());
        assert!(normalize_homeserver_url("   ").is_err());
    }

    #[test]
    fn parses_sync_response_rooms_messages_edits_and_reactions() {
        let payload = json!({
            "next_batch": "s123_456",
            "account_data": {
                "events": [
                    {
                        "type": "m.direct",
                        "content": {
                            "@whatsapp_39333:example.org": ["!room1:example.org"]
                        }
                    }
                ]
            },
            "rooms": {
                "join": {
                    "!room1:example.org": {
                        "summary": { "m.joined_member_count": 2 },
                        "unread_notifications": { "notification_count": 2 },
                        "account_data": {
                            "events": [
                                { "type": "m.tag", "content": { "tags": { "m.favourite": { "order": 0.5 } } } }
                            ]
                        },
                        "state": {
                            "events": [
                                { "type": "m.room.name", "content": { "name": "Giulia" } },
                                { "type": "m.room.encryption", "content": { "algorithm": "m.megolm.v1.aes-sha2" } },
                                { "type": "m.room.member", "state_key": "@whatsapp_39333:example.org", "content": { "membership": "join", "displayname": "Giulia" } }
                            ]
                        },
                        "timeline": {
                            "prev_batch": "t_prev_1",
                            "events": [
                                {
                                    "event_id": "$ev1",
                                    "type": "m.room.message",
                                    "sender": "@whatsapp_39333:example.org",
                                    "origin_server_ts": 1700000000000_i64,
                                    "content": { "msgtype": "m.text", "body": "Ciao!" }
                                },
                                {
                                    "event_id": "$ev2",
                                    "type": "m.room.message",
                                    "sender": "@whatsapp_39333:example.org",
                                    "origin_server_ts": 1700000001000_i64,
                                    "content": {
                                        "msgtype": "m.text",
                                        "body": "* Ciao a tutti!",
                                        "m.new_content": { "msgtype": "m.text", "body": "Ciao a tutti!" },
                                        "m.relates_to": { "rel_type": "m.replace", "event_id": "$ev1" }
                                    }
                                },
                                {
                                    "event_id": "$ev3",
                                    "type": "m.reaction",
                                    "sender": "@me:example.org",
                                    "origin_server_ts": 1700000002000_i64,
                                    "content": {
                                        "m.relates_to": { "rel_type": "m.annotation", "event_id": "$ev1", "key": "❤️" }
                                    }
                                }
                            ]
                        }
                    }
                }
            }
        });

        let batch = parse_sync_response(&payload, "@me:example.org").unwrap();
        assert_eq!(batch.next_batch, "s123_456");
        assert_eq!(batch.rooms.len(), 1);
        let room = &batch.rooms[0];
        assert_eq!(room.display_name, "Giulia");
        assert_eq!(room.network, BridgeNetwork::WhatsApp);
        assert!(room.is_pinned);
        assert!(room.is_encrypted);
        assert_eq!(room.unread_count, 2);

        let msgs = batch.timelines.get("!room1:example.org").unwrap();
        assert_eq!(msgs.len(), 1);
        assert_eq!(msgs[0].body, "Ciao a tutti!");
        assert!(msgs[0].is_edited);
        assert_eq!(msgs[0].reactions.len(), 1);
        assert_eq!(msgs[0].reactions[0].emoji, "❤️");
        assert!(msgs[0].reactions[0].reacted_by_me);
    }

    #[test]
    fn parses_rate_limited_429_with_retry_after() {
        let err = parse_error_response(
            429,
            r#"{"errcode":"M_LIMIT_EXCEEDED","error":"Too Many Requests","retry_after_ms":3450}"#,
        );
        assert!(matches!(
            err,
            MatrixError::RateLimited {
                retry_after_ms: 3450,
                ref message,
            } if message == "Too Many Requests"
        ));

        let fallback = parse_error_response(429, "Too Many Requests");
        assert!(matches!(
            fallback,
            MatrixError::RateLimited {
                retry_after_ms: 2000,
                ..
            }
        ));
    }

    #[test]
    fn ignores_matrix_spaces_in_join_and_invite() {
        let payload = json!({
            "next_batch": "s2",
            "rooms": {
                "invite": {
                    "!space_inv:example.org": {
                        "invite_state": {
                            "events": [
                                { "type": "m.room.create", "content": { "type": "m.space" } },
                                { "type": "m.room.name", "content": { "name": "WhatsApp" } }
                            ]
                        }
                    },
                    "!chat_inv:example.org": {
                        "invite_state": {
                            "events": [
                                { "type": "m.room.create", "content": {} }
                            ]
                        }
                    }
                },
                "join": {
                    "!space_wa:example.org": {
                        "state": {
                            "events": [
                                { "type": "m.room.create", "content": { "type": "m.space" } },
                                { "type": "m.room.name", "content": { "name": "WhatsApp" } },
                                { "type": "m.room.member", "state_key": "@whatsappbot:example.org", "content": { "membership": "join" } }
                            ]
                        }
                    },
                    "!bot_wa:example.org": {
                        "state": {
                            "events": [
                                { "type": "m.room.create", "content": {} },
                                { "type": "m.room.name", "content": { "name": "WhatsApp bridge bot" } },
                                { "type": "m.room.member", "state_key": "@whatsappbot:example.org", "content": { "membership": "join" } }
                            ]
                        }
                    }
                }
            }
        });

        let batch = parse_sync_response(&payload, "@me:example.org").unwrap();
        assert_eq!(batch.invited_room_ids, vec!["!chat_inv:example.org"]);
        assert_eq!(batch.rooms.len(), 1);
        assert_eq!(batch.rooms[0].id, "!bot_wa:example.org");
        assert!(batch.rooms[0].is_bridge_bot_room);
    }
}
