#!/usr/bin/env python3
"""
Confluo White-Glove Backend Setup (Linux, macOS, Windows).

Configura in modo guidato e idempotente lo stack Docker di Confluo
(Synapse + PostgreSQL + Sliding Sync nativo + bridge + Tailscale / Relay).
Usa solo la standard library di Python 3.
"""

from __future__ import annotations

import argparse
import getpass
import hashlib
import json
import os
import re
import secrets
import shutil
import stat
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from dataclasses import dataclass, field
from pathlib import Path

BACKEND_DIR = Path(__file__).resolve().parent
DEFAULT_RELAY_URL = "https://relay.getconfluo.it"
PAIRING_TTL_SECONDS = 300

MAUTRIX_BRIDGES = {
    "whatsapp": "mautrix-whatsapp",
    "telegram": "mautrix-telegram",
    "signal": "mautrix-signal",
    "meta": "mautrix-meta",
    "instagram": "mautrix-instagram",
    "discord": "mautrix-discord",
    "linkedin": "mautrix-linkedin",
    "gmessages": "mautrix-gmessages",
    "slack": "mautrix-slack",
}

DEFAULT_PROFILES = [
    "whatsapp",
    "telegram",
    "signal",
    "meta",
    "instagram",
    "discord",
    "linkedin",
    "gmessages",
    "slack",
    "custom",
]

ALL_PROFILES = [
    "whatsapp",
    "telegram",
    "signal",
    "meta",
    "instagram",
    "discord",
    "linkedin",
    "gmessages",
    "slack",
    "ai",
    "custom",
    "subito",
    "stt",
    "relay",
]

# UID/GID con cui girano i container ai-bot, custom-bridge e confluo-stt (vedi i rispettivi Dockerfile).
CONTAINER_UID = 1000
CONTAINER_GID = 1000

AI_BOTS = [
    ("claudebot", "CLAUDE_BOT_PASSWORD", "ANTHROPIC_API_KEY"),
    ("chatgptbot", "CHATGPT_BOT_PASSWORD", "OPENAI_API_KEY"),
    ("grokbot", "GROK_BOT_PASSWORD", "XAI_API_KEY"),
    ("musebot", "MUSE_BOT_PASSWORD", "MUSE_BASE_URL"),
]


@dataclass
class SetupConfig:
    domain: str
    admin_user: str
    admin_password: str
    profiles: list[str] = field(default_factory=list)
    telegram_api_id: str = ""
    telegram_api_hash: str = ""
    stt_url: str = ""
    stt_api_key: str = ""
    configure_tailscale: bool = True
    access_mode: str = "tailscale"  # "relay" | "tailscale" | "domain"
    relay_url: str = DEFAULT_RELAY_URL
    relay_token: str = ""
    relay_trial_expires: str = ""
    json_events: bool = False


def emit_event(json_events: bool, event_type: str, **payload: object) -> None:
    """Emette un evento JSON strutturato su stdout se `--json-events` è attivo."""
    if json_events:
        record = {"event": event_type, **payload}
        print(json.dumps(record, ensure_ascii=False), flush=True)


def build_pairing_uri(
    homeserver_url: str,
    username: str,
    *,
    login_token: str = "",
    push_url: str = "",
    recovery_key: str = "",
    ttl_seconds: int = PAIRING_TTL_SECONDS,
    now_ts: int | None = None,
) -> str:
    """Genera un URI `confluo://pair?...` compatibile con tutti i client nativi Confluo.

    Non include mai la password in chiaro: supporta `t` (login token monouso) e `exp`
    per la scadenza breve (default 5 minuti).
    """
    hs = homeserver_url.strip().rstrip("/")
    user = username.strip()
    if not hs or not user:
        raise ValueError("homeserver_url e username sono obbligatori per il pairing URI")
    parsed = urllib.parse.urlparse(hs)
    is_local_http = parsed.scheme == "http" and parsed.hostname in ("127.0.0.1", "localhost")
    if not (parsed.scheme == "https" and bool(parsed.hostname)) and not is_local_http:
        raise ValueError("homeserver_url deve usare https://")

    params: list[tuple[str, str]] = [("v", "1"), ("hs", hs), ("u", user)]
    if login_token:
        params.append(("t", login_token.strip()))
    if push_url:
        params.append(("p", push_url.strip().rstrip("/")))
    if recovery_key:
        params.append(("rk", recovery_key.strip()))
    if ttl_seconds > 0:
        base_ts = int(time.time()) if now_ts is None else int(now_ts)
        params.append(("exp", str(base_ts + ttl_seconds)))
    return "confluo://pair?" + urllib.parse.urlencode(params)


def parse_pairing_uri(uri: str, *, now_ts: int | None = None) -> dict[str, str]:
    """Valida e decodifica un URI `confluo://pair?...`."""
    parsed = urllib.parse.urlparse(uri.strip())
    if parsed.scheme != "confluo" or parsed.netloc != "pair":
        raise ValueError("URI di pairing non valido (atteso confluo://pair?...)")
    query = dict(urllib.parse.parse_qsl(parsed.query, keep_blank_values=False))
    if query.get("v", "1") != "1":
        raise ValueError(f"Versione pairing non supportata: {query.get('v')}")
    hs = query.get("hs", "").strip().rstrip("/")
    user = query.get("u", "").strip()
    if not hs or not user:
        raise ValueError("URI di pairing incompleto: mancano hs o u")
    hs_parsed = urllib.parse.urlparse(hs)
    is_local_http = hs_parsed.scheme == "http" and hs_parsed.hostname in ("127.0.0.1", "localhost")
    if not (hs_parsed.scheme == "https" and bool(hs_parsed.hostname)) and not is_local_http:
        raise ValueError("Homeserver non sicuro nel pairing URI")
    if "exp" in query:
        try:
            exp_ts = int(query["exp"])
        except ValueError as err:
            raise ValueError("Timestamp exp non valido") from err
        current = int(time.time()) if now_ts is None else int(now_ts)
        if current > exp_ts:
            raise ValueError("QR di pairing scaduto: generane uno nuovo dal client desktop")
    return {
        "homeserver": hs,
        "username": user,
        "login_token": query.get("t", ""),
        "push_url": query.get("p", ""),
        "recovery_key": query.get("rk", ""),
        "expires_at": query.get("exp", ""),
    }


def solve_relay_pow(challenge: str, difficulty: int) -> str:
    """Risolve la challenge Proof-of-Work SHA-256 richiesta dal server Confluo Relay."""
    if difficulty <= 0:
        return "0"
    if difficulty > 26:
        raise ValueError(f"Difficoltà PoW non supportata: {difficulty}")
    prefix = f"{challenge}:".encode("utf-8")
    full_bytes, rem_bits = divmod(difficulty, 8)
    zero_prefix = b"\x00" * full_bytes
    mask = (0xFF << (8 - rem_bits)) & 0xFF if rem_bits else 0
    nonce = 0
    while True:
        digest = hashlib.sha256(prefix + str(nonce).encode("ascii")).digest()
        if digest.startswith(zero_prefix) and (rem_bits == 0 or (digest[full_bytes] & mask) == 0):
            return str(nonce)
        nonce += 1


def provision_relay_trial(relay_api_url: str = DEFAULT_RELAY_URL, timeout_sec: int = 15) -> dict[str, str]:
    """Richiede una prova gratuita di 30 giorni (senza carta) al servizio Confluo Relay."""
    base = relay_api_url.strip().rstrip("/")
    challenge_url = base + "/api/v1/trials/challenge"
    endpoint = base + "/api/v1/trials"

    try:
        ch_req = urllib.request.Request(
            challenge_url,
            headers={"Accept": "application/json"},
            method="GET",
        )
        with urllib.request.urlopen(ch_req, timeout=timeout_sec) as ch_resp:
            ch_payload = json.loads(ch_resp.read().decode("utf-8"))
        challenge = str(ch_payload.get("challenge", "")).strip()
        signature = str(ch_payload.get("signature", "")).strip()
        difficulty = int(ch_payload.get("difficulty", 0))
        expires_at = int(ch_payload.get("expires_at", 0))
        if not challenge or not signature:
            raise ValueError("challenge o signature mancanti")
        nonce = solve_relay_pow(challenge, difficulty)
    except (urllib.error.URLError, TimeoutError, OSError, json.JSONDecodeError, ValueError, TypeError) as err:
        raise SystemExit(f"Impossibile ottenere la challenge Confluo Relay su {challenge_url}: {err}") from err

    body = json.dumps(
        {
            "challenge": challenge,
            "difficulty": difficulty,
            "expires_at": expires_at,
            "signature": signature,
            "nonce": nonce,
        }
    ).encode("utf-8")
    req = urllib.request.Request(
        endpoint,
        data=body,
        headers={"Content-Type": "application/json", "Accept": "application/json"},
        method="POST",
    )
    try:
        with urllib.request.urlopen(req, timeout=timeout_sec) as resp:
            payload = json.loads(resp.read().decode("utf-8"))
    except (urllib.error.URLError, TimeoutError, OSError, json.JSONDecodeError) as err:
        raise SystemExit(f"Impossibile attivare la prova Confluo Relay su {endpoint}: {err}") from err

    domain = str(payload.get("domain", "")).strip()
    token = str(payload.get("token", "")).strip()
    if not domain or not token:
        raise SystemExit("Risposta non valida dal server Confluo Relay (domain/token mancanti).")
    return {
        "slug": str(payload.get("slug", "")),
        "domain": domain,
        "homeserver_url": str(payload.get("homeserver_url", f"https://{domain}")),
        "token": token,
        "trial_expires_at": str(payload.get("trial_expires_at", "")),
        "checkout_url": str(payload.get("checkout_url", "")),
    }


def parse_env_file(path: Path) -> dict[str, str]:
    """Legge un file .env preservando solo le coppie chiave=valore attive."""
    values: dict[str, str] = {}
    if not path.exists():
        return values
    for raw_line in path.read_text(encoding="utf-8").splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, val = line.split("=", 1)
        values[key.strip()] = val.strip().strip('"').strip("'")
    return values


def write_env_file(path: Path, updates: dict[str, str], template_path: Path | None = None) -> None:
    """Aggiorna o crea .env preservando eventuali chiavi già personalizzate."""
    existing = parse_env_file(path)
    merged = dict(existing)
    for k, v in updates.items():
        if k not in merged or not merged[k] or merged[k].startswith("change_me"):
            merged[k] = v

    lines: list[str] = []
    written_keys: set[str] = set()
    source_lines = (
        template_path.read_text(encoding="utf-8").splitlines()
        if template_path and template_path.exists()
        else []
    )
    for raw_line in source_lines:
        stripped = raw_line.strip()
        if stripped and not stripped.startswith("#") and "=" in stripped:
            key = stripped.split("=", 1)[0].strip()
            if key in merged:
                lines.append(f"{key}={merged[key]}")
                written_keys.add(key)
                continue
        lines.append(raw_line)

    for key, val in merged.items():
        if key not in written_keys:
            lines.append(f"{key}={val}")

    path.write_text("\n".join(lines) + "\n", encoding="utf-8")
    if os.name == "posix":
        os.chmod(path, stat.S_IRUSR | stat.S_IWUSR)


def linux_host_user_ids() -> tuple[int, int] | None:
    """Restituisce (uid, gid) su Linux se eseguito da utente non-root, altrimenti None."""
    if os.name == "posix" and sys.platform.startswith("linux") and os.geteuid() != 0:
        return os.geteuid(), os.getegid()
    return None


def prepare_container_dir(path: Path, uid: int = CONTAINER_UID, gid: int = CONTAINER_GID) -> None:
    """Crea una cartella dati scrivibile dal container che gira come `uid` (bind mount).

    Da root la cartella viene assegnata a `uid:gid`; da utente normale funziona solo se
    l'utente è proprio `uid`, altrimenti viene stampato il comando da lanciare.
    """
    path.mkdir(parents=True, exist_ok=True)
    if os.name != "posix" or not sys.platform.startswith("linux"):
        # Docker Desktop (macOS/Windows) traduce i permessi dei bind mount da solo.
        return
    st = path.stat()
    try:
        if os.geteuid() == 0 and (st.st_uid, st.st_gid) != (uid, gid):
            os.chown(path, uid, gid)
            st = path.stat()
        if st.st_uid == uid:
            os.chmod(path, 0o700)
            return
    except PermissionError:
        pass
    print(
        f"  Avviso: {path} non è scrivibile dai container (utente {uid}). "
        f"Esegui: sudo chown {uid}:{gid} {path}"
    )


def restrict_secret_file(path: Path, reader_ref: Path | None = None) -> None:
    """Toglie la lettura a 'altri' da un file con segreti, lasciandolo leggibile al container.

    `reader_ref` è un file o una cartella che appartiene all'utente del container che legge
    il file (es. data/synapse, creata da Synapse con il suo UID): il file viene assegnato a
    quell'utente (se si è root) con modo 0600, oppure al suo gruppo con modo 0640.
    """
    if os.name != "posix" or not path.exists():
        return
    try:
        st = path.stat()
        if reader_ref is None or not reader_ref.exists():
            os.chmod(path, 0o600)
            return
        ref = reader_ref.stat()
        if st.st_uid != ref.st_uid and os.geteuid() == 0:
            os.chown(path, ref.st_uid, ref.st_gid)
            st = path.stat()
        if st.st_uid == ref.st_uid:
            os.chmod(path, 0o600)
            return
        if st.st_gid != ref.st_gid:
            os.chown(path, -1, ref.st_gid)
        os.chmod(path, 0o640)
    except PermissionError:
        print(
            f"  Avviso: impossibile restringere i permessi di {path} senza rendere il file "
            "illeggibile al container: rilancia il setup con sudo."
        )


def patch_homeserver_yaml(
    content: str,
    postgres_user: str,
    postgres_password: str,
    postgres_db: str,
    appservice_files: list[str],
) -> str:
    """Applica in modo idempotente DB Postgres, Sliding Sync MSC4186, sicurezza e appservices."""
    text = content

    # 1. Sostituisce il blocco database SQLite generato di default con PostgreSQL.
    pg_block = (
        "database:\n"
        "  name: psycopg2\n"
        "  args:\n"
        f"    user: {postgres_user}\n"
        f"    password: \"{postgres_password}\"\n"
        f"    dbname: {postgres_db}\n"
        "    host: postgres\n"
        "    cp_min: 5\n"
        "    cp_max: 10"
    )
    db_pattern = re.compile(
        r"^database:\s*\n(?:[ \t]+.*\n)*",
        re.MULTILINE,
    )
    if db_pattern.search(text):
        text = db_pattern.sub(pg_block + "\n", text, count=1)
    else:
        text += f"\n{pg_block}\n"

    # 2. Chiude registrazioni pubbliche e federazione (istanza privata di casa/ufficio).
    if re.search(r"^enable_registration:\s*.*$", text, re.MULTILINE):
        text = re.sub(r"^enable_registration:\s*.*$", "enable_registration: false", text, flags=re.MULTILINE)
    else:
        text += "\nenable_registration: false\n"

    if re.search(r"^federation_domain_whitelist:\s*.*$", text, re.MULTILINE):
        text = re.sub(
            r"^federation_domain_whitelist:\s*.*$",
            "federation_domain_whitelist: []",
            text,
            flags=re.MULTILINE,
        )
    else:
        text += "federation_domain_whitelist: []\n"

    if re.search(r"^#?\s*max_upload_size:\s*.*$", text, re.MULTILINE):
        text = re.sub(
            r"^#?\s*max_upload_size:\s*.*$",
            "max_upload_size: 100M",
            text,
            count=1,
            flags=re.MULTILINE,
        )
    else:
        text += "max_upload_size: 100M\n"

    # 3. Abilita Sliding Sync nativo (MSC4186).
    if "msc4186_enabled" not in text:
        if re.search(r"^experimental_features:\s*$", text, re.MULTILINE):
            text = re.sub(
                r"^experimental_features:\s*$",
                "experimental_features:\n  msc4186_enabled: true",
                text,
                count=1,
                flags=re.MULTILINE,
            )
        else:
            text += "\nexperimental_features:\n  msc4186_enabled: true\n"

    # 3b. Abilita login con token monouso da sessione esistente (QR pairing senza password, MSC3882).
    if not re.search(r"^login_via_existing_session:\s*", text, re.MULTILINE):
        text += (
            "\nlogin_via_existing_session:\n"
            "  enabled: true\n"
            "  require_ui_auth: false\n"
            "  token_timeout: 5m\n"
        )

    # 3c. Alza i rate limit per le operazioni autenticate (homeserver personale single-user),
    # lasciando invariati i default di sicurezza su rc_login e rc_registration.
    for key, block in (
        (
            "rc_message",
            "rc_message:\n  per_second: 50\n  burst_count: 500\n",
        ),
        (
            "rc_joins",
            "rc_joins:\n  local:\n    per_second: 50\n    burst_count: 500\n"
            "  remote:\n    per_second: 5\n    burst_count: 50\n",
        ),
        (
            "rc_room_creation",
            "rc_room_creation:\n  per_second: 50\n  burst_count: 500\n",
        ),
        (
            "rc_presence",
            "rc_presence:\n  per_user:\n    per_second: 50\n    burst_count: 500\n",
        ),
    ):
        if not re.search(rf"^{key}:\s*", text, re.MULTILINE):
            text += "\n" + block

    # 4. Registra gli appservice senza duplicati.
    if appservice_files:
        existing_paths: list[str] = []
        as_block_pattern = re.compile(r"^app_service_config_files:\s*\n((?:[ \t]+-\s*.*\n)*)", re.MULTILINE)
        match = as_block_pattern.search(text)
        if match:
            for item in match.group(1).splitlines():
                cleaned = item.strip().lstrip("-").strip().strip('"').strip("'")
                if cleaned:
                    existing_paths.append(cleaned)
        combined = list(dict.fromkeys([*existing_paths, *appservice_files]))
        rendered_block = "app_service_config_files:\n" + "".join(f"  - {p}\n" for p in combined)
        if match:
            text = as_block_pattern.sub(rendered_block, text, count=1)
        elif re.search(r"^#?\s*app_service_config_files:\s*\[\s*\]\s*$", text, re.MULTILINE):
            text = re.sub(
                r"^#?\s*app_service_config_files:\s*\[\s*\]\s*$",
                rendered_block.rstrip(),
                text,
                count=1,
                flags=re.MULTILINE,
            )
        else:
            text += "\n" + rendered_block

    return text


def render_custom_bridge_registration(
    template_text: str,
    as_token: str | None = None,
    hs_token: str | None = None,
) -> str:
    """Genera registration.yaml per custom-bridge con token casuali."""
    as_tok = as_token or secrets.token_hex(32)
    hs_tok = hs_token or secrets.token_hex(32)
    out = template_text.replace("REPLACE_WITH_RANDOM_AS_TOKEN", as_tok)
    out = out.replace("REPLACE_WITH_RANDOM_HS_TOKEN", hs_tok)
    return out


def ensure_double_puppet_appservice(appservices_dir: Path, domain: str) -> tuple[str, str]:
    """Crea (se mancante) doublepuppet.yaml in appservices_dir e restituisce (path_in_container, as_token)."""
    dp_path = appservices_dir / "doublepuppet.yaml"
    if dp_path.exists():
        content = dp_path.read_text(encoding="utf-8")
        match = re.search(r"^as_token:\s*(\S+)", content, re.MULTILINE)
        if match:
            return "/data/appservices/doublepuppet.yaml", match.group(1)

    as_tok = secrets.token_hex(32)
    hs_tok = secrets.token_hex(32)
    escaped_domain = re.escape(domain)
    dp_content = (
        "id: doublepuppet\n"
        "url: null\n"
        f"as_token: {as_tok}\n"
        f"hs_token: {hs_tok}\n"
        "sender_localpart: doublepuppet\n"
        "rate_limited: false\n"
        "namespaces:\n"
        "  users:\n"
        f"    - regex: '@.*:{escaped_domain}'\n"
        "      exclusive: false\n"
    )
    dp_path.write_text(dp_content, encoding="utf-8")
    restrict_secret_file(dp_path, appservices_dir.parent)
    return "/data/appservices/doublepuppet.yaml", as_tok


def _patch_cleanup_on_logout(text: str) -> str:
    """Abilita cleanup_on_logout.manual (delete/kick) nei bridge mautrix v2 senza toccare bad_credentials."""
    lines = text.splitlines(keepends=True)
    in_cleanup = False
    cleanup_indent = 0
    in_manual = False
    manual_indent = 0
    manual_actions = {
        "private": "delete",
        "relayed": "delete",
        "shared_no_users": "delete",
        "shared_has_users": "kick",
    }
    out: list[str] = []
    for line in lines:
        stripped = line.lstrip(" \t")
        indent = len(line) - len(stripped)
        if not in_cleanup:
            if stripped.startswith("cleanup_on_logout:"):
                in_cleanup = True
                cleanup_indent = indent
                in_manual = False
            out.append(line)
            continue

        # Fine sezione cleanup_on_logout se troviamo una chiave allo stesso livello o meno indentata
        if stripped and not stripped.startswith("#") and indent <= cleanup_indent:
            in_cleanup = False
            in_manual = False
            out.append(line)
            continue

        if stripped and not stripped.startswith("#"):
            if in_manual and indent <= manual_indent:
                in_manual = False
            if stripped.startswith("enabled:"):
                line = re.sub(r"(enabled:\s*)false\b", r"\1true", line, count=1)
            elif stripped.startswith("manual:"):
                in_manual = True
                manual_indent = indent
            elif in_manual:
                for key, target_val in manual_actions.items():
                    if stripped.startswith(f"{key}:"):
                        line = re.sub(rf"({key}:\s*)nothing\b", rf"\1{target_val}", line, count=1)
                        break
        out.append(line)
    return "".join(out)


def patch_mautrix_config(
    content: str,
    domain: str,
    admin_mxid: str,
    telegram_api_id: str = "",
    telegram_api_hash: str = "",
    double_puppet_token: str = "",
    service_name: str = "",
) -> str:
    """Configura homeserver interno Docker, database, appservice, permessi, backfill Meta/IG e double puppeting."""
    text = content
    text = re.sub(
        r"(address:\s*)https?://[^\s]+",
        r"\1http://synapse:8008",
        text,
        count=1,
    )
    text = re.sub(
        r"(domain:\s*)[^\s#]+",
        lambda m: f"{m.group(1)}{domain}",
        text,
        count=1,
    )
    # Bridge Go Mautrix recenti generano un database Postgres placeholder: passa a SQLite locale in /data.
    if re.search(r"^[ \t]*uri:\s*postgres://user:password@host/database", text, re.MULTILINE):
        text = re.sub(
            r"^([ \t]*type:\s*)postgres\b",
            r"\1sqlite3-fk-wal",
            text,
            count=1,
            flags=re.MULTILINE,
        )
        text = re.sub(
            r"^([ \t]*uri:\s*)postgres://user:password@host/database[^\n]*",
            r"\1file:/data/bridge.db?_txlock=immediate",
            text,
            count=1,
            flags=re.MULTILINE,
        )
    # In Docker, appservice deve ascoltare su 0.0.0.0 ed essere raggiungibile tramite nome servizio.
    if service_name:
        text = re.sub(
            r"^([ \t]*address:\s*)https?://(?:localhost|127\.0\.0\.1)(:\d+)",
            rf"\1http://{service_name}\2",
            text,
            count=1,
            flags=re.MULTILINE,
        )
    text = re.sub(
        r"^([ \t]*hostname:\s*)(?:127\.0\.0\.1|localhost)\b",
        r"\g<1>0.0.0.0",
        text,
        count=1,
        flags=re.MULTILINE,
    )
    # Rimuove wildcard "*" relay/user e sostituisce placeholder di esempio con dominio e utente admin.
    text = re.sub(
        r'^[ \t]*["\']?\*["\']?\s*:\s*relay[ \t]*\r?\n',
        "",
        text,
        flags=re.MULTILINE,
    )
    text = re.sub(
        r'(["\']?\*["\']?\s*:\s*admin)',
        f'"{admin_mxid}": admin',
        text,
    )
    text = re.sub(
        r'(["\']?@admin:example\.com["\']?\s*:\s*admin)',
        f'"{admin_mxid}": admin',
        text,
    )
    text = re.sub(
        r'(["\']?example\.com["\']?\s*:\s*user)',
        f'"{domain}": user',
        text,
    )
    # Su mautrix-meta e mautrix-instagram il default batch_count=0 scarica solo la prima pagina di chat.
    text = re.sub(
        r"^([ \t]*batch_count:\s*)0\b",
        r"\1-1",
        text,
        flags=re.MULTILINE,
    )
    # Su mautrix-whatsapp evita di sincronizzare eagerly centinaia di membri nei gruppi grandi.
    text = re.sub(
        r"^([ \t]*max_member_sync:\s*)-1\b",
        r"\g<1>25",
        text,
        count=1,
        flags=re.MULTILINE,
    )
    # Abilita il backfill iniziale dei messaggi nei bridge Go Mautrix (senza toccare backfill.queue, solo per Beeper).
    text = re.sub(
        r"(^backfill:\r?\n(?:[ \t]+#[^\n]*\r?\n)*[ \t]+enabled:\s*)false\b",
        r"\1true",
        text,
        count=1,
        flags=re.MULTILINE,
    )
    # Su logout manuale, rimuove i portali di quel login lato server (lasciando bad_credentials intatto).
    text = _patch_cleanup_on_logout(text)
    if double_puppet_token and "double_puppet:" in text:
        dp_entry = f"        {domain}: as_token:{double_puppet_token}"
        if re.search(rf"^[ \t]*{re.escape(domain)}:\s*as_token:.*$", text, re.MULTILINE):
            text = re.sub(
                rf"^([ \t]*{re.escape(domain)}:\s*as_token:).*$",
                rf"\g<1>{double_puppet_token}",
                text,
                count=1,
                flags=re.MULTILINE,
            )
        elif re.search(r"^[ \t]*secrets:\s*\{\s*\}\s*$", text, re.MULTILINE):
            text = re.sub(
                r"^([ \t]*secrets:\s*)\{\s*\}\s*$",
                rf"\1\n{dp_entry}",
                text,
                count=1,
                flags=re.MULTILINE,
            )
        elif re.search(r"^[ \t]*secrets:\s*$", text, re.MULTILINE):
            text = re.sub(
                r"^([ \t]*secrets:\s*)$",
                rf"\1\n{dp_entry}",
                text,
                count=1,
                flags=re.MULTILINE,
            )
    if telegram_api_id and "api_id:" in text:
        text = re.sub(r"(api_id:\s*)[^\s#]+", lambda m: f"{m.group(1)}{telegram_api_id}", text, count=1)
    if telegram_api_hash and "api_hash:" in text:
        text = re.sub(r"(api_hash:\s*)[^\s#]+", lambda m: f"{m.group(1)}{telegram_api_hash}", text, count=1)
    return text


def detect_tailscale_domain() -> str | None:
    """Rileva l'hostname MagicDNS del nodo Tailscale locale, se connesso."""
    ts_bin = shutil.which("tailscale")
    if not ts_bin:
        return None
    try:
        proc = subprocess.run(
            [ts_bin, "status", "--json"],
            capture_output=True,
            text=True,
            timeout=5,
            check=False,
        )
        if proc.returncode != 0 or not proc.stdout.strip():
            return None
        data = json.loads(proc.stdout)
        dns_name = (data.get("Self") or {}).get("DNSName", "").strip().rstrip(".")
        return dns_name or None
    except (OSError, json.JSONDecodeError, subprocess.TimeoutExpired):
        return None


def verify_sliding_sync_payload(raw_json: str) -> bool:
    """Verifica che /_matrix/client/versions annunci Sliding Sync nativo."""
    try:
        payload = json.loads(raw_json)
    except json.JSONDecodeError:
        return False
    unstable = payload.get("unstable_features") or {}
    return bool(unstable.get("org.matrix.simplified_msc3575"))


def run_cmd(
    args: list[str],
    cwd: Path = BACKEND_DIR,
    check: bool = True,
    capture: bool = False,
    input_text: str | None = None,
) -> subprocess.CompletedProcess[str]:
    """Esegue un comando stampando errori chiari in caso di fallimento."""
    return subprocess.run(
        args,
        cwd=str(cwd),
        text=True,
        encoding="utf-8",
        errors="replace",
        input=input_text,
        capture_output=capture,
        check=check,
    )


def compose_base_cmd(profiles: list[str]) -> list[str]:
    cmd = ["docker", "compose"]
    for p in profiles:
        cmd.extend(["--profile", p])
    return cmd


def check_prerequisites() -> None:
    """Verifica che Docker e Docker Compose v2 siano installati e attivi."""
    if not shutil.which("docker"):
        raise SystemExit(
            "Docker non trovato. Installa Docker Desktop (Windows/Mac) o Docker Engine (Linux) e riprova."
        )
    res = run_cmd(["docker", "compose", "version"], check=False, capture=True)
    if res.returncode != 0:
        raise SystemExit("Docker Compose v2 non disponibile. Aggiorna Docker e riprova.")
    info = run_cmd(["docker", "info"], check=False, capture=True)
    if info.returncode != 0:
        raise SystemExit(
            "Il demone Docker non è avviato. Apri Docker Desktop (o avvia il servizio docker) e riprova."
        )


def prompt_interactive(detected_ts_domain: str | None) -> SetupConfig:
    """Raccolta interattiva essenziale per setup PC di casa/ufficio."""
    print("\n=== Confluo — Setup Guidato Backend (Docker + Tailscale) ===\n")

    default_domain = detected_ts_domain or ""
    prompt_label = (
        f"Hostname Tailscale (es. pc-casa.tail1234.ts.net) [{default_domain}]: "
        if default_domain
        else "Hostname Tailscale o dominio del server (es. pc-casa.tail1234.ts.net): "
    )
    domain = ""
    while not domain:
        entered = input(prompt_label).strip().rstrip(".")
        domain = entered or default_domain
        if not domain:
            print("  Inserisci un hostname valido.")

    admin_user = input("Username admin Matrix [lorenzo]: ").strip() or "lorenzo"
    while True:
        admin_password = getpass.getpass("Password admin (min. 8 caratteri): ")
        if len(admin_password) < 8:
            print("  La password deve avere almeno 8 caratteri.")
            continue
        confirm_password = getpass.getpass("Conferma password admin: ")
        if admin_password != confirm_password:
            print("  Le password non coincidono. Riprova.")
            continue
        break

    print("\nProfili disponibili:")
    print("  Messaggistica: whatsapp, telegram, signal, meta, instagram, discord, linkedin, gmessages, slack")
    print("  Extra:         ai (bot AI), custom (Subito/Vinted/eBay/Email), stt (trascrizione vocali)")
    default_csv = ",".join(DEFAULT_PROFILES)
    raw_profiles = input(f"Quali profili vuoi attivare? [{default_csv}]: ").strip()
    if not raw_profiles:
        profiles = list(DEFAULT_PROFILES)
    else:
        profiles = [p.strip().lower() for p in raw_profiles.split(",") if p.strip().lower() in ALL_PROFILES]

    tg_id = ""
    tg_hash = ""
    if "telegram" in profiles:
        print("\nPer Telegram servono api_id e api_hash personali (gratuiti, 1 minuto):")
        print("  1. Apri https://my.telegram.org/apps nel browser.")
        print("  2. Inserisci il tuo numero Telegram con prefisso internazionale (es. +39...) e conferma col codice ricevuto nell'app Telegram.")
        print("  3. Clicca su 'API development tools'.")
        print("  4. Compila 'App title' (es. Confluo) e 'Short name' (es. confluo, solo lettere/numeri), scegli Platform 'Desktop' e premi 'Create application'.")
        print("     (Se Telegram risponde 'ERROR', disattiva temporaneamente eventuali VPN/ad-blocker e riprova.)")
        print("  5. Copia 'App api_id' (numero) e 'App api_hash' (stringa esadecimale) qui sotto (opzionale ora):")
        tg_id = input("  Telegram api_id (invio per saltare): ").strip()
        if tg_id:
            tg_hash = input("  Telegram api_hash: ").strip()

    stt_url = ""
    stt_api_key = ""
    if "stt" in profiles:
        print("\nConfigurazione trascrizione vocali (whisper.cpp /inference o OpenAI-compatible, opzionale ora):")
        stt_url = input("  STT_URL [http://host.docker.internal:8080/inference]: ").strip()
        stt_api_key = getpass.getpass("  STT_API_KEY (invio per saltare): ").strip()

    configure_ts = False
    if detected_ts_domain:
        ans = input("\nConfigurare automaticamente `tailscale serve` in HTTPS (porte 443 e 8443)? [S/n]: ").strip().lower()
        configure_ts = ans in ("", "s", "si", "sì", "y", "yes")

    return SetupConfig(
        domain=domain,
        admin_user=admin_user,
        admin_password=admin_password,
        profiles=profiles,
        telegram_api_id=tg_id,
        telegram_api_hash=tg_hash,
        stt_url=stt_url,
        stt_api_key=stt_api_key,
        configure_tailscale=configure_ts,
    )


def wait_for_synapse(timeout_sec: int = 90) -> bool:
    """Attende che Synapse risponda su http://127.0.0.1:8008/_matrix/client/versions."""
    deadline = time.time() + timeout_sec
    url = "http://127.0.0.1:8008/_matrix/client/versions"
    while time.time() < deadline:
        try:
            with urllib.request.urlopen(url, timeout=3) as resp:
                if resp.status == 200:
                    return verify_sliding_sync_payload(resp.read().decode("utf-8"))
        except (urllib.error.URLError, TimeoutError, OSError):
            time.sleep(2)
    return False


def ensure_matrix_user(username: str, password: str, admin: bool = True) -> None:
    """Crea un utente Matrix su Synapse (ignora se esiste già)."""
    cmd = [
        "docker", "compose", "exec", "-T", "synapse",
        "register_new_matrix_user", "-c", "/data/homeserver.yaml",
        "-u", username, "-p", password,
        "--admin" if admin else "--no-admin",
        "http://localhost:8008",
    ]
    res = run_cmd(cmd, check=False, capture=True)
    if res.returncode != 0 and "User ID already taken" not in (res.stderr + res.stdout):
        print(f"  Avviso creazione utente {username}: {(res.stderr or res.stdout).strip()}")


def setup_custom_bridge(appservices_dir: Path) -> str | None:
    """Prepara registration.yaml per custom-bridge e restituisce il path interno a Synapse."""
    example = BACKEND_DIR / "custom-bridge" / "registration.yaml.example"
    if not example.exists():
        return None
    bridge_dir = BACKEND_DIR / "data" / "bridges" / "custom"
    prepare_container_dir(bridge_dir)
    bridge_reg = bridge_dir / "registration.yaml"
    synapse_reg = appservices_dir / "custom-bridge-registration.yaml"

    if not bridge_reg.exists():
        rendered = render_custom_bridge_registration(example.read_text(encoding="utf-8"))
        bridge_reg.write_text(rendered, encoding="utf-8")
    restrict_secret_file(bridge_reg, bridge_dir)
    shutil.copyfile(bridge_reg, synapse_reg)
    restrict_secret_file(synapse_reg, appservices_dir.parent)
    return "/data/appservices/custom-bridge-registration.yaml"


def setup_mautrix_bridge(
    profile: str,
    domain: str,
    admin_mxid: str,
    appservices_dir: Path,
    telegram_api_id: str = "",
    telegram_api_hash: str = "",
    double_puppet_token: str = "",
) -> str | None:
    """Inizializza config.yaml e registration.yaml di un bridge Mautrix."""
    service = MAUTRIX_BRIDGES.get(profile)
    if not service:
        return None
    bridge_dir = BACKEND_DIR / "data" / "bridges" / profile
    bridge_dir.mkdir(parents=True, exist_ok=True)
    config_path = bridge_dir / "config.yaml"
    reg_path = bridge_dir / "registration.yaml"

    run_args = ["docker", "compose", "--profile", profile, "run", "-T", "--rm", "--no-deps"]
    host_ids = linux_host_user_ids()
    if host_ids is not None:
        run_args.extend(["--user", f"{host_ids[0]}:{host_ids[1]}"])
    run_args.append(service)

    last_detail = ""
    if not config_path.exists():
        res = run_cmd(run_args, check=False, capture=True)
        if not config_path.exists():
            last_detail = ((res.stderr or "") + "\n" + (res.stdout or "")).strip()

    if config_path.exists():
        patched = patch_mautrix_config(
            config_path.read_text(encoding="utf-8"),
            domain=domain,
            admin_mxid=admin_mxid,
            telegram_api_id=telegram_api_id,
            telegram_api_hash=telegram_api_hash,
            double_puppet_token=double_puppet_token,
            service_name=service,
        )
        config_path.write_text(patched, encoding="utf-8")
        if not reg_path.exists():
            res = run_cmd(run_args, check=False, capture=True)
            if not reg_path.exists():
                last_detail = ((res.stderr or "") + "\n" + (res.stdout or "")).strip()

    if reg_path.exists():
        # Alcuni bridge Go (es. mautrix-discord) generano registration.yaml senza aggiornare
        # i placeholder as_token/hs_token in config.yaml: li sincronizziamo se ancora placeholder.
        if config_path.exists():
            cfg_txt = config_path.read_text(encoding="utf-8")
            if "This value is generated when generating the registration" in cfg_txt:
                reg_txt = reg_path.read_text(encoding="utf-8")
                as_m = re.search(r"^as_token:\s*(\S+)", reg_txt, re.MULTILINE)
                hs_m = re.search(r"^hs_token:\s*(\S+)", reg_txt, re.MULTILINE)
                if as_m:
                    cfg_txt = re.sub(
                        r'^([ \t]*as_token:\s*)"?This value is generated when generating the registration"?',
                        rf"\g<1>{as_m.group(1)}",
                        cfg_txt,
                        count=1,
                        flags=re.MULTILINE,
                    )
                if hs_m:
                    cfg_txt = re.sub(
                        r'^([ \t]*hs_token:\s*)"?This value is generated when generating the registration"?',
                        rf"\g<1>{hs_m.group(1)}",
                        cfg_txt,
                        count=1,
                        flags=re.MULTILINE,
                    )
                config_path.write_text(cfg_txt, encoding="utf-8")
        target_reg = appservices_dir / f"{profile}-registration.yaml"
        shutil.copyfile(reg_path, target_reg)
        restrict_secret_file(target_reg, appservices_dir.parent)
        return f"/data/appservices/{profile}-registration.yaml"
    if last_detail:
        print(f"Errore Docker durante la preparazione di {service}:\n{last_detail}", file=sys.stderr)
    return None


def configure_tailscale_serve(has_stt: bool = False) -> bool:
    """Espone Synapse (443) e STT (/_confluo/stt) in HTTPS via Tailscale Serve."""
    ts_bin = shutil.which("tailscale")
    if not ts_bin:
        return False
    res1 = run_cmd([ts_bin, "serve", "--bg", "8008"], check=False, capture=True)
    ok = res1.returncode == 0
    if ok and has_stt:
        res3 = run_cmd([ts_bin, "serve", "--bg", "--set-path=/_confluo/stt", "8092"], check=False, capture=True)
        ok = ok and (res3.returncode == 0)
    return ok


def execute_setup(cfg: SetupConfig) -> None:
    """Esegue l'intero provisioning idempotente dello stack backend."""
    env_path = BACKEND_DIR / ".env"
    env_example = BACKEND_DIR / ".env.example"
    existing_env = parse_env_file(env_path)

    pg_user = existing_env.get("POSTGRES_USER") or "synapse"
    pg_db = existing_env.get("POSTGRES_DB") or "synapse"
    pg_pass = existing_env.get("POSTGRES_PASSWORD")
    if not pg_pass or pg_pass.startswith("change_me"):
        pg_pass = secrets.token_hex(24)

    admin_mxid = f"@{cfg.admin_user}:{cfg.domain}"

    active_profiles = list(cfg.profiles)
    if cfg.access_mode == "relay" and "relay" not in active_profiles:
        active_profiles.append("relay")

    emit_event(cfg.json_events, "step", step=1, total=5, id="env", message="Scrittura configurazione .env")
    if not cfg.json_events:
        print("\n[1/5] Scrittura configurazione .env...")
    env_updates = {
        "MATRIX_DOMAIN": cfg.domain,
        "POSTGRES_USER": pg_user,
        "POSTGRES_PASSWORD": pg_pass,
        "POSTGRES_DB": pg_db,
        "ALLOWED_USERS": admin_mxid,
    }
    if cfg.stt_url:
        env_updates["STT_URL"] = cfg.stt_url
    if cfg.stt_api_key:
        env_updates["STT_API_KEY"] = cfg.stt_api_key
    if cfg.access_mode == "relay":
        env_updates["CONFLUO_RELAY_URL"] = cfg.relay_url
        if cfg.relay_token:
            env_updates["CONFLUO_RELAY_TOKEN"] = cfg.relay_token
        env_updates["CONFLUO_RELAY_DOMAIN"] = cfg.domain
        if cfg.relay_trial_expires:
            env_updates["CONFLUO_RELAY_TRIAL_EXPIRES"] = cfg.relay_trial_expires
    host_ids = linux_host_user_ids()
    if host_ids is not None:
        env_updates["HOST_UID"] = str(host_ids[0])
        env_updates["HOST_GID"] = str(host_ids[1])
    write_env_file(
        env_path,
        updates=env_updates,
        template_path=env_example,
    )

    synapse_dir = BACKEND_DIR / "data" / "synapse"
    appservices_dir = synapse_dir / "appservices"
    appservices_dir.mkdir(parents=True, exist_ok=True)
    homeserver_yaml = synapse_dir / "homeserver.yaml"

    emit_event(cfg.json_events, "step", step=2, total=5, id="synapse", message="Generazione e configurazione Synapse")
    if not cfg.json_events:
        print("[2/5] Generazione e configurazione Synapse (PostgreSQL + Sliding Sync)...")
    if not homeserver_yaml.exists():
        run_cmd(["docker", "compose", "run", "-T", "--rm", "--no-deps", "synapse", "generate"])

    appservice_paths: list[str] = []
    if "custom" in active_profiles or "subito" in active_profiles:
        custom_reg = setup_custom_bridge(appservices_dir)
        if custom_reg:
            appservice_paths.append(custom_reg)

    dp_token = ""
    if any(p in MAUTRIX_BRIDGES for p in active_profiles):
        dp_reg, dp_token = ensure_double_puppet_appservice(appservices_dir, cfg.domain)
        appservice_paths.append(dp_reg)

    for prof in active_profiles:
        if prof in MAUTRIX_BRIDGES:
            reg = setup_mautrix_bridge(
                profile=prof,
                domain=cfg.domain,
                admin_mxid=admin_mxid,
                appservices_dir=appservices_dir,
                telegram_api_id=cfg.telegram_api_id,
                telegram_api_hash=cfg.telegram_api_hash,
                double_puppet_token=dp_token,
            )
            if reg:
                appservice_paths.append(reg)

    orig_hs = homeserver_yaml.read_text(encoding="utf-8")
    patched_hs = patch_homeserver_yaml(
        orig_hs,
        postgres_user=pg_user,
        postgres_password=pg_pass,
        postgres_db=pg_db,
        appservice_files=appservice_paths,
    )
    hs_changed = patched_hs != orig_hs
    homeserver_yaml.write_text(patched_hs, encoding="utf-8")
    # Contiene la password di PostgreSQL e le chiavi di Synapse.
    restrict_secret_file(homeserver_yaml, synapse_dir)

    if "ai" in active_profiles:
        prepare_container_dir(BACKEND_DIR / "data" / "ai-bot")
    if "stt" in active_profiles:
        prepare_container_dir(BACKEND_DIR / "data" / "stt")

    emit_event(cfg.json_events, "step", step=3, total=5, id="docker", message="Avvio stack Docker")
    if not cfg.json_events:
        print("[3/5] Avvio stack Docker...")
    # ai-bot parte solo dopo la registrazione dei suoi utenti Matrix (passo 4).
    first_profiles = [p for p in active_profiles if p != "ai"]
    up_cmd = compose_base_cmd(first_profiles) + ["up", "-d"]
    if any(p in first_profiles for p in ("custom", "subito", "relay", "stt")):
        up_cmd.append("--build")
    run_cmd(up_cmd)
    if hs_changed:
        run_cmd(["docker", "compose", "restart", "synapse"])

    emit_event(cfg.json_events, "step", step=4, total=5, id="user", message="Attesa Synapse e creazione utente")
    if not cfg.json_events:
        print("[4/5] Attesa Synapse e creazione utente...")
    sliding_ok = wait_for_synapse(timeout_sec=90)
    ensure_matrix_user(cfg.admin_user, cfg.admin_password, admin=True)

    if "ai" in active_profiles:
        env_now = parse_env_file(env_path)
        for bot_user, pass_key, _ in AI_BOTS:
            bot_pass = env_now.get(pass_key, "")
            if bot_pass:
                ensure_matrix_user(bot_user, bot_pass, admin=False)
        run_cmd(compose_base_cmd(active_profiles) + ["up", "-d", "--build", "ai-bot"])

    ts_ok = False
    emit_event(cfg.json_events, "step", step=5, total=5, id="access", message=f"Configurazione accesso remoto ({cfg.access_mode})")
    if cfg.access_mode == "tailscale" and cfg.configure_tailscale:
        if not cfg.json_events:
            print("[5/5] Configurazione Tailscale Serve (HTTPS)...")
        ts_ok = configure_tailscale_serve(has_stt="stt" in active_profiles)

    homeserver_url = f"https://{cfg.domain}"
    stt_public_url = f"{homeserver_url}/_confluo/stt" if "stt" in active_profiles else ""
    pairing_uri = build_pairing_uri(
        homeserver_url,
        cfg.admin_user,
    )

    if cfg.json_events:
        emit_event(
            True,
            "ready",
            homeserver=homeserver_url,
            username=cfg.admin_user,
            admin_password=cfg.admin_password,
            access_mode=cfg.access_mode,
            sliding_sync=sliding_ok,
            stt_url=stt_public_url,
            pairing_uri=pairing_uri,
            relay_trial_expires=cfg.relay_trial_expires,
        )
        return

    print("\n=== Setup completato ===")
    print(f"Sliding Sync nativo (MSC4186): {'OK' if sliding_ok else 'IN ATTESA (verifica log Synapse)'}")
    print(f"\nDati per accedere dall'app Confluo:")
    print(f"  Server:   {homeserver_url}")
    print(f"  Username: {cfg.admin_user}")
    print(f"  Password: {cfg.admin_password}")
    if stt_public_url:
        print(f"  STT URL:  {stt_public_url}")
    if cfg.access_mode == "relay" and cfg.relay_trial_expires:
        print(f"  Relay:    prova gratuita 30 giorni attiva fino a {cfg.relay_trial_expires} (poi €2,99/mese o €29/anno)")
    print(f"\nLink di pairing mobile (valido 5 minuti):")
    print(f"  {pairing_uri}")
    if cfg.access_mode == "tailscale" and not ts_ok:
        print("\nPer esporre in HTTPS sulla tua rete Tailscale esegui:")
        print("  tailscale serve --bg 8008")
        if "stt" in active_profiles:
            print("  tailscale serve --bg --set-path=/_confluo/stt 8092")


def run_healthcheck() -> int:
    """Verifica lo stato locale di Synapse e Sliding Sync."""
    try:
        with urllib.request.urlopen("http://127.0.0.1:8008/_matrix/client/versions", timeout=5) as resp:
            ok = verify_sliding_sync_payload(resp.read().decode("utf-8"))
            print(f"Synapse: OK | Sliding Sync MSC4186: {'OK' if ok else 'MANCANTE'}")
            return 0 if ok else 1
    except (urllib.error.URLError, TimeoutError, OSError) as err:
        print(f"Synapse non raggiungibile su 127.0.0.1:8008 ({err})")
        return 1


def build_arg_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description="Confluo Backend Setup (Linux, Windows, macOS)")
    parser.add_argument("--domain", help="Hostname Tailscale o dominio (es. pc-casa.tail1234.ts.net)")
    parser.add_argument("--admin-user", default="lorenzo", help="Username admin Matrix")
    parser.add_argument("--admin-password", default="", help="Password admin Matrix (vuoto = generata)")
    parser.add_argument(
        "--admin-password-stdin",
        action="store_true",
        help="Legge la password admin da stdin (evita di esporla negli argomenti di processo)",
    )
    parser.add_argument("--profiles", default="", help="Profili separati da virgola (es. whatsapp,custom,stt; vuoto o 'none' = solo core)")
    parser.add_argument(
        "--add-profile",
        default="",
        help="Attiva e avvia uno o più profili su un backend già configurato (es. whatsapp)",
    )
    parser.add_argument("--telegram-api-id", default="", help="Telegram api_id")
    parser.add_argument("--telegram-api-hash", default="", help="Telegram api_hash")
    parser.add_argument("--stt-url", default="", help="URL upstream whisper.cpp (/inference) o OpenAI-compatible")
    parser.add_argument("--stt-api-key", default="", help="Chiave API opzionale per il servizio STT")
    parser.add_argument(
        "--access-mode",
        choices=("relay", "tailscale", "domain"),
        default="tailscale",
        help="Modalità di accesso remoto: relay (Confluo Relay 30gg gratis), tailscale, domain",
    )
    parser.add_argument("--relay-url", default=DEFAULT_RELAY_URL, help="URL base del server Confluo Relay")
    parser.add_argument("--relay-token", default="", help="Token Confluo Relay esistente (vuoto = avvia prova 30gg)")
    parser.add_argument("--no-tailscale", action="store_true", help="Non eseguire tailscale serve automaticamente")
    parser.add_argument("--non-interactive", action="store_true", help="Modalità senza prompt interattivi")
    parser.add_argument("--json-events", action="store_true", help="Emette eventi di stato NDJSON su stdout per i client desktop")
    parser.add_argument("--pair", action="store_true", help="Stampa un link confluo://pair per collegare il client mobile")
    parser.add_argument(
        "--reset-password",
        action="store_true",
        help="Reimposta la password di un utente Matrix esistente su Synapse",
    )
    parser.add_argument("--check", action="store_true", help="Esegue solo l'healthcheck locale")
    return parser


def normalize_matrix_localpart(raw_user: str) -> str:
    """Estrae e valida il localpart Matrix da uno username o @user:domain."""
    cleaned = raw_user.strip().lstrip("@")
    if ":" in cleaned:
        cleaned = cleaned.split(":", 1)[0]
    cleaned = cleaned.strip().lower()
    if not cleaned or not re.fullmatch(r"[a-z0-9._=\-/]+", cleaned):
        raise ValueError("Username Matrix non valido.")
    return cleaned


def reset_matrix_password(
    username: str,
    new_password: str,
    *,
    json_events: bool = False,
) -> int:
    """Reimposta la password di un utente Matrix esistente su Synapse."""
    localpart = normalize_matrix_localpart(username)
    if len(new_password) < 8:
        raise ValueError("La nuova password deve avere almeno 8 caratteri.")

    env_now = parse_env_file(BACKEND_DIR / ".env")
    domain = env_now.get("MATRIX_DOMAIN", "").strip()
    if not domain or domain == "example.com":
        raise SystemExit("Backend non ancora configurato (.env mancante o MATRIX_DOMAIN non impostato).")

    pg_user = env_now.get("POSTGRES_USER", "synapse").strip() or "synapse"
    pg_db = env_now.get("POSTGRES_DB", "synapse").strip() or "synapse"
    matrix_id = f"@{localpart}:{domain}"

    emit_event(json_events, "step", step=1, total=2, id="hash", message=f"Generazione hash password per {matrix_id}…")
    hash_res = run_cmd(
        [
            "docker", "compose", "exec", "-T", "synapse",
            "hash_password", "-c", "/data/homeserver.yaml", f"-p={new_password}",
        ],
        check=False,
        capture=True,
    )
    if hash_res.returncode != 0:
        detail = (hash_res.stderr or hash_res.stdout).strip()
        raise SystemExit(f"Impossibile generare l'hash della password su Synapse: {detail}")
    hash_lines = hash_res.stdout.strip().splitlines()
    pw_hash = hash_lines[-1].strip() if hash_lines else ""
    if not pw_hash:
        raise SystemExit("Hash password vuoto restituito da Synapse.")

    emit_event(json_events, "step", step=2, total=2, id="update", message=f"Aggiornamento password per {matrix_id}…")
    sql_res = run_cmd(
        [
            "docker", "compose", "exec", "-T", "postgres",
            "psql", "-U", pg_user, "-d", pg_db,
            "-v", "ON_ERROR_STOP=1",
            "-v", f"target_user={matrix_id}",
            "-v", f"pw_hash={pw_hash}",
        ],
        check=False,
        capture=True,
        input_text="UPDATE users SET password_hash = :'pw_hash' WHERE name = :'target_user';\n",
    )
    if sql_res.returncode != 0:
        detail = (sql_res.stderr or sql_res.stdout).strip()
        raise SystemExit(f"Impossibile aggiornare la password su PostgreSQL: {detail}")
    if "UPDATE 1" not in sql_res.stdout:
        raise SystemExit(f"Utente {matrix_id} non trovato su Synapse.")

    homeserver_url = f"https://{domain}"
    if json_events:
        emit_event(
            True,
            "ready",
            homeserver=homeserver_url,
            username=localpart,
        )
    else:
        print(f"Password aggiornata per {matrix_id}.")
    return 0


def run_pair_from_env(json_events: bool = False) -> int:
    """Genera un link di pairing mobile a partire dal file .env esistente."""
    env_now = parse_env_file(BACKEND_DIR / ".env")
    domain = env_now.get("MATRIX_DOMAIN", "").strip()
    if not domain or domain == "example.com":
        raise SystemExit("Backend non ancora configurato (.env mancante o MATRIX_DOMAIN non impostato).")
    allowed = env_now.get("ALLOWED_USERS", "").split(",")[0].strip()
    username = allowed.lstrip("@").split(":")[0] if allowed else "lorenzo"
    uri = build_pairing_uri(f"https://{domain}", username)
    if json_events:
        emit_event(True, "pairing", homeserver=f"https://{domain}", username=username, pairing_uri=uri)
    else:
        print(uri)
    return 0


def enable_profiles(
    profiles: list[str],
    *,
    telegram_api_id: str = "",
    telegram_api_hash: str = "",
    json_events: bool = False,
) -> int:
    """Attiva e avvia in modo incrementale uno o più profili su un backend già configurato."""
    valid_profiles = list(dict.fromkeys(p.strip().lower() for p in profiles if p.strip().lower() in ALL_PROFILES))
    if not valid_profiles:
        raise SystemExit(
            f"Nessun profilo valido specificato. Profili supportati: {', '.join(ALL_PROFILES)}"
        )

    env_path = BACKEND_DIR / ".env"
    existing_env = parse_env_file(env_path)
    domain = existing_env.get("MATRIX_DOMAIN", "").strip()
    if not domain or domain == "example.com":
        raise SystemExit("Backend non ancora configurato (.env mancante o MATRIX_DOMAIN non impostato).")

    synapse_dir = BACKEND_DIR / "data" / "synapse"
    appservices_dir = synapse_dir / "appservices"
    homeserver_yaml = synapse_dir / "homeserver.yaml"
    if not homeserver_yaml.exists():
        raise SystemExit("Backend non ancora configurato (data/synapse/homeserver.yaml mancante).")
    appservices_dir.mkdir(parents=True, exist_ok=True)

    pg_user = existing_env.get("POSTGRES_USER") or "synapse"
    pg_db = existing_env.get("POSTGRES_DB") or "synapse"
    pg_pass = existing_env.get("POSTGRES_PASSWORD") or ""
    allowed = existing_env.get("ALLOWED_USERS", "").split(",")[0].strip()
    admin_mxid = allowed if allowed.startswith("@") and ":" in allowed else f"@lorenzo:{domain}"
    admin_user = admin_mxid.lstrip("@").split(":")[0]

    label = ", ".join(valid_profiles)
    emit_event(json_events, "step", step=1, total=4, id="config", message=f"Configurazione sorgente ({label})")
    if not json_events:
        print(f"[1/4] Configurazione profili ({label})...")

    appservice_paths: list[str] = []
    if "custom" in valid_profiles or "subito" in valid_profiles:
        custom_reg = setup_custom_bridge(appservices_dir)
        if not custom_reg:
            raise SystemExit("Impossibile generare registration.yaml per custom-bridge.")
        appservice_paths.append(custom_reg)

    dp_token = ""
    if any(p in MAUTRIX_BRIDGES for p in valid_profiles):
        dp_reg, dp_token = ensure_double_puppet_appservice(appservices_dir, domain)
        appservice_paths.append(dp_reg)

    for prof in valid_profiles:
        if prof in MAUTRIX_BRIDGES:
            reg = setup_mautrix_bridge(
                profile=prof,
                domain=domain,
                admin_mxid=admin_mxid,
                appservices_dir=appservices_dir,
                telegram_api_id=telegram_api_id,
                telegram_api_hash=telegram_api_hash,
                double_puppet_token=dp_token,
            )
            if not reg:
                raise SystemExit(
                    f"Configurazione del bridge '{prof}' non riuscita (registration.yaml non generato)."
                )
            appservice_paths.append(reg)

    if "ai" in valid_profiles:
        prepare_container_dir(BACKEND_DIR / "data" / "ai-bot")
    if "stt" in valid_profiles:
        prepare_container_dir(BACKEND_DIR / "data" / "stt")

    emit_event(json_events, "step", step=2, total=4, id="synapse", message="Registrazione sorgente in Synapse")
    if not json_events:
        print("[2/4] Aggiornamento configurazione Synapse...")
    hs_changed = False
    if appservice_paths:
        orig_hs = homeserver_yaml.read_text(encoding="utf-8")
        patched_hs = patch_homeserver_yaml(
            orig_hs,
            postgres_user=pg_user,
            postgres_password=pg_pass,
            postgres_db=pg_db,
            appservice_files=appservice_paths,
        )
        hs_changed = patched_hs != orig_hs
        if hs_changed:
            homeserver_yaml.write_text(patched_hs, encoding="utf-8")
            restrict_secret_file(homeserver_yaml, synapse_dir)

    emit_event(json_events, "step", step=3, total=4, id="wait", message="Riavvio e attesa Synapse")
    if not json_events:
        print("[3/4] Riavvio e attesa Synapse...")
    if hs_changed:
        run_cmd(["docker", "compose", "restart", "synapse"])
    sliding_ok = wait_for_synapse(timeout_sec=90)

    emit_event(json_events, "step", step=4, total=4, id="docker", message=f"Download e avvio container ({label})")
    if not json_events:
        print(f"[4/4] Avvio container ({label})...")
    first_profiles = [p for p in valid_profiles if p != "ai"]
    if first_profiles:
        up_cmd = compose_base_cmd(first_profiles) + ["up", "-d"]
        if any(p in first_profiles for p in ("custom", "subito", "relay", "stt")):
            up_cmd.append("--build")
        run_cmd(up_cmd)

    if "ai" in valid_profiles:
        env_now = parse_env_file(env_path)
        for bot_user, pass_key, _ in AI_BOTS:
            bot_pass = env_now.get(pass_key, "")
            if bot_pass:
                ensure_matrix_user(bot_user, bot_pass, admin=False)
        run_cmd(compose_base_cmd(valid_profiles) + ["up", "-d", "--build", "ai-bot"])

    homeserver_url = f"https://{domain}"
    if json_events:
        emit_event(
            True,
            "ready",
            homeserver=homeserver_url,
            username=admin_user,
            sliding_sync=sliding_ok,
            profiles=valid_profiles,
        )
    else:
        print(f"Profili attivati: {label}")
    return 0


def main(argv: list[str] | None = None) -> int:
    for stream in (sys.stdout, sys.stderr):
        reconfigure = getattr(stream, "reconfigure", None)
        if callable(reconfigure):
            try:
                reconfigure(encoding="utf-8", errors="replace")
            except (OSError, ValueError):
                pass
    args = build_arg_parser().parse_args(argv)
    if args.check:
        return run_healthcheck()
    if args.pair:
        return run_pair_from_env(json_events=args.json_events)
    if args.admin_password_stdin:
        args.admin_password = sys.stdin.readline().rstrip("\r\n")
    if args.reset_password:
        check_prerequisites()
        new_password = args.admin_password
        if not new_password:
            if args.non_interactive or args.json_events:
                raise SystemExit("Specifica --admin-password o --admin-password-stdin (almeno 8 caratteri) con --reset-password.")
            while True:
                new_password = getpass.getpass("Nuova password admin (min. 8 caratteri): ")
                if len(new_password) < 8:
                    print("  La password deve avere almeno 8 caratteri.")
                    continue
                confirm_password = getpass.getpass("Conferma nuova password admin: ")
                if new_password != confirm_password:
                    print("  Le password non coincidono. Riprova.")
                    continue
                break
        try:
            return reset_matrix_password(
                args.admin_user,
                new_password,
                json_events=args.json_events,
            )
        except ValueError as err:
            raise SystemExit(str(err)) from err
    if args.add_profile:
        check_prerequisites()
        requested = [p.strip() for p in args.add_profile.split(",") if p.strip()]
        return enable_profiles(
            requested,
            telegram_api_id=args.telegram_api_id,
            telegram_api_hash=args.telegram_api_hash,
            json_events=args.json_events,
        )

    check_prerequisites()
    detected_ts = detect_tailscale_domain()

    if args.non_interactive or args.domain or args.access_mode == "relay":
        relay_token = args.relay_token
        relay_expires = ""
        domain = (args.domain or "").strip().rstrip(".")
        if args.access_mode == "relay":
            existing_env = parse_env_file(BACKEND_DIR / ".env")
            if not relay_token:
                relay_token = existing_env.get("CONFLUO_RELAY_TOKEN", "")
            if not domain:
                domain = existing_env.get("CONFLUO_RELAY_DOMAIN", "")
            relay_expires = existing_env.get("CONFLUO_RELAY_TRIAL_EXPIRES", "")
            if not relay_token or not domain:
                trial = provision_relay_trial(args.relay_url)
                domain = trial["domain"]
                relay_token = trial["token"]
                relay_expires = trial["trial_expires_at"]
        else:
            domain = domain or (detected_ts or "").strip().rstrip(".")
        if not domain:
            raise SystemExit("Specifica --domain, collega Tailscale oppure usa --access-mode relay.")
        raw_profiles = args.profiles.strip()
        if not raw_profiles or raw_profiles.lower() == "none":
            profiles = []
        else:
            profiles = [p.strip().lower() for p in raw_profiles.split(",") if p.strip().lower() in ALL_PROFILES]
        password = args.admin_password or secrets.token_urlsafe(16)
        cfg = SetupConfig(
            domain=domain,
            admin_user=args.admin_user,
            admin_password=password,
            profiles=profiles,
            telegram_api_id=args.telegram_api_id,
            telegram_api_hash=args.telegram_api_hash,
            stt_url=args.stt_url,
            stt_api_key=args.stt_api_key,
            configure_tailscale=(args.access_mode == "tailscale" and not args.no_tailscale),
            access_mode=args.access_mode,
            relay_url=args.relay_url,
            relay_token=relay_token,
            relay_trial_expires=relay_expires,
            json_events=args.json_events,
        )
    else:
        cfg = prompt_interactive(detected_ts)

    execute_setup(cfg)
    return 0


if __name__ == "__main__":
    sys.exit(main())
