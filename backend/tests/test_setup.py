import io
import os
import stat
import sys
import tempfile
import unittest
from unittest import mock
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import confluo_setup as setup  # noqa: E402


SAMPLE_HOMESERVER_YAML = """
server_name: "pc.tail.ts.net"
pid_file: /data/homeserver.pid
listeners:
  - port: 8008
    tls: false
    type: http
database:
  name: sqlite3
  args:
    database: /data/homeserver.db
enable_registration: true
# app_service_config_files: []
""".lstrip()


class TestConfluoSetup(unittest.TestCase):
    def test_write_env_file_preserves_custom_password_and_sets_permissions(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_dir = Path(tmp)
            template = tmp_dir / ".env.example"
            template.write_text(
                "MATRIX_DOMAIN=example.com\nPOSTGRES_PASSWORD=change_me_strong_password\n",
                encoding="utf-8",
            )
            env_file = tmp_dir / ".env"

            setup.write_env_file(
                env_file,
                updates={"MATRIX_DOMAIN": "pc.tail1.ts.net", "POSTGRES_PASSWORD": "secret-123"},
                template_path=template,
            )
            parsed = setup.parse_env_file(env_file)
            self.assertEqual(parsed["MATRIX_DOMAIN"], "pc.tail1.ts.net")
            self.assertEqual(parsed["POSTGRES_PASSWORD"], "secret-123")

            # Rilancio: non deve sovrascrivere la password già impostata.
            setup.write_env_file(
                env_file,
                updates={"POSTGRES_PASSWORD": "new-should-not-overwrite"},
                template_path=template,
            )
            self.assertEqual(setup.parse_env_file(env_file)["POSTGRES_PASSWORD"], "secret-123")

            if os.name == "posix":
                mode = stat.S_IMODE(env_file.stat().st_mode)
                self.assertEqual(mode, 0o600)

    def test_patch_homeserver_yaml_is_idempotent(self) -> None:
        first = setup.patch_homeserver_yaml(
            SAMPLE_HOMESERVER_YAML,
            postgres_user="synapse",
            postgres_password="pw",
            postgres_db="synapse",
            appservice_files=["/data/appservices/whatsapp-registration.yaml"],
        )
        self.assertIn("name: psycopg2", first)
        self.assertNotIn("sqlite3", first)
        self.assertIn("enable_registration: false", first)
        self.assertIn("federation_domain_whitelist: []", first)
        self.assertIn("msc4186_enabled: true", first)
        self.assertIn("login_via_existing_session:", first)
        self.assertIn("require_ui_auth: false", first)
        self.assertIn("  - /data/appservices/whatsapp-registration.yaml", first)

        second = setup.patch_homeserver_yaml(
            first,
            postgres_user="synapse",
            postgres_password="pw",
            postgres_db="synapse",
            appservice_files=[
                "/data/appservices/whatsapp-registration.yaml",
                "/data/appservices/custom-bridge-registration.yaml",
            ],
        )
        self.assertEqual(second.count("/data/appservices/whatsapp-registration.yaml"), 1)
        self.assertEqual(second.count("/data/appservices/custom-bridge-registration.yaml"), 1)
        self.assertEqual(second.count("msc4186_enabled: true"), 1)
        self.assertEqual(second.count("login_via_existing_session:"), 1)
        self.assertEqual(second.count("max_upload_size: 100M"), 1)

    def test_render_custom_bridge_registration(self) -> None:
        tpl = "as_token: REPLACE_WITH_RANDOM_AS_TOKEN\nhs_token: REPLACE_WITH_RANDOM_HS_TOKEN\n"
        out = setup.render_custom_bridge_registration(tpl)
        self.assertNotIn("REPLACE_WITH_RANDOM", out)
        lines = dict(line.split(": ", 1) for line in out.strip().splitlines())
        self.assertEqual(len(lines["as_token"]), 64)
        self.assertEqual(len(lines["hs_token"]), 64)
        self.assertNotEqual(lines["as_token"], lines["hs_token"])

    def test_patch_mautrix_config_restricts_permissions(self) -> None:
        sample = (
            "homeserver:\n"
            "  address: https://example.com\n"
            "  domain: example.com\n"
            "network:\n"
            "  thread_backfill:\n"
            "    batch_count: 0\n"
            "bridge:\n"
            "  permissions:\n"
            "    \"*\": admin\n"
            "double_puppet:\n"
            "  secrets:\n"
            "telegram:\n"
            "  api_id: 12345\n"
            "  api_hash: placeholder\n"
        )
        patched = setup.patch_mautrix_config(
            sample,
            domain="pc.tail1.ts.net",
            admin_mxid="@lorenzo:pc.tail1.ts.net",
            telegram_api_id="998877",
            telegram_api_hash="hashabc",
            double_puppet_token="dp_secret_123",
        )
        self.assertIn("address: http://synapse:8008", patched)
        self.assertIn("domain: pc.tail1.ts.net", patched)
        self.assertIn("batch_count: -1", patched)
        self.assertIn('"@lorenzo:pc.tail1.ts.net": admin', patched)
        self.assertNotIn('"*"', patched)
        self.assertIn("pc.tail1.ts.net: as_token:dp_secret_123", patched)
        self.assertIn("api_id: 998877", patched)
        self.assertIn("api_hash: hashabc", patched)

    def test_patch_mautrix_go_megabridge_config(self) -> None:
        sample = (
            "network:\n"
            "    max_member_sync: -1\n"
            "bridge:\n"
            "    permissions:\n"
            "        \"*\": relay\n"
            "        \"example.com\": user\n"
            "        \"@admin:example.com\": admin\n"
            "database:\n"
            "    type: postgres\n"
            "    uri: postgres://user:password@host/database?sslmode=disable\n"
            "homeserver:\n"
            "    address: http://example.localhost:8008\n"
            "    domain: example.com\n"
            "appservice:\n"
            "    address: http://localhost:29318\n"
            "    hostname: 127.0.0.1\n"
            "    port: 29318\n"
            "backfill:\n"
            "    # Whether to do backfilling at all.\n"
            "    enabled: false\n"
            "    max_initial_messages: 50\n"
            "    queue:\n"
            "        enabled: false\n"
            "double_puppet:\n"
            "    secrets: {}\n"
        )
        patched = setup.patch_mautrix_config(
            sample,
            domain="win-test.local",
            admin_mxid="@testadmin:win-test.local",
            double_puppet_token="dp_tok_xyz",
            service_name="mautrix-whatsapp",
        )
        self.assertIn("type: sqlite3-fk-wal", patched)
        self.assertIn("uri: file:/data/bridge.db?_txlock=immediate", patched)
        self.assertIn("address: http://synapse:8008", patched)
        self.assertIn("domain: win-test.local", patched)
        self.assertIn("address: http://mautrix-whatsapp:29318", patched)
        self.assertIn("hostname: 0.0.0.0", patched)
        self.assertNotIn('"*"', patched)
        self.assertIn('"win-test.local": user', patched)
        self.assertIn('"@testadmin:win-test.local": admin', patched)
        self.assertIn("win-test.local: as_token:dp_tok_xyz", patched)
        self.assertIn("backfill:\n    # Whether to do backfilling at all.\n    enabled: true", patched)
        self.assertIn("queue:\n        enabled: false", patched)
        self.assertIn("max_member_sync: 25", patched)
        # Idempotenza
        patched_again = setup.patch_mautrix_config(
            patched,
            domain="win-test.local",
            admin_mxid="@testadmin:win-test.local",
            double_puppet_token="dp_tok_xyz",
            service_name="mautrix-whatsapp",
        )
        self.assertEqual(patched_again, patched)

    def test_ensure_double_puppet_appservice_is_idempotent(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            appservices = Path(tmp)
            reg_path, tok1 = setup.ensure_double_puppet_appservice(appservices, "pc.tail1.ts.net")
            self.assertEqual(reg_path, "/data/appservices/doublepuppet.yaml")
            self.assertEqual(len(tok1), 64)
            dp_text = (appservices / "doublepuppet.yaml").read_text(encoding="utf-8")
            self.assertIn("regex: '@.*:pc\\.tail1\\.ts\\.net'", dp_text)

            reg_path2, tok2 = setup.ensure_double_puppet_appservice(appservices, "pc.tail1.ts.net")
            self.assertEqual(reg_path2, reg_path)
            self.assertEqual(tok2, tok1)

    @unittest.skipUnless(os.name == "posix", "POSIX permissions")
    def test_secret_files_are_not_world_readable(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            synapse_dir = Path(tmp) / "synapse"
            appservices = synapse_dir / "appservices"
            appservices.mkdir(parents=True)
            setup.ensure_double_puppet_appservice(appservices, "pc.tail1.ts.net")
            mode = stat.S_IMODE((appservices / "doublepuppet.yaml").stat().st_mode)
            self.assertEqual(mode, 0o600)

            hs = synapse_dir / "homeserver.yaml"
            hs.write_text("x: 1\n", encoding="utf-8")
            os.chmod(hs, 0o644)
            setup.restrict_secret_file(hs, synapse_dir)
            self.assertEqual(stat.S_IMODE(hs.stat().st_mode), 0o600)

    @unittest.skipUnless(sys.platform.startswith("linux"), "Linux bind mount ownership")
    def test_prepare_container_dir(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            target = Path(tmp) / "data" / "ai-bot"
            setup.prepare_container_dir(target, uid=os.getuid(), gid=os.getgid())
            self.assertTrue(target.is_dir())
            self.assertEqual(stat.S_IMODE(target.stat().st_mode), 0o700)

            if os.geteuid() != 0:
                other = Path(tmp) / "other"
                with mock.patch("builtins.print") as fake_print:
                    setup.prepare_container_dir(other, uid=os.getuid() + 1, gid=os.getgid())
                self.assertIn("sudo chown", fake_print.call_args.args[0])

    def test_subito_is_a_valid_profile(self) -> None:
        self.assertIn("subito", setup.ALL_PROFILES)
        compose = (Path(setup.__file__).parent / "docker-compose.yml").read_text(encoding="utf-8")
        self.assertIn('profiles: ["subito", "custom"]', compose)

    def test_ai_bot_starts_after_its_users_are_registered(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            backend = Path(tmp)
            (backend / "data" / "synapse").mkdir(parents=True)
            (backend / "data" / "synapse" / "homeserver.yaml").write_text(
                SAMPLE_HOMESERVER_YAML, encoding="utf-8"
            )
            (backend / ".env").write_text("CLAUDE_BOT_PASSWORD=pw\n", encoding="utf-8")
            events: list[str] = []
            cfg = setup.SetupConfig(
                domain="pc.tail1.ts.net",
                admin_user="admin",
                admin_password="pw",
                profiles=["ai"],
                configure_tailscale=False,
            )

            def fake_run(args, **_kwargs):
                if "up" in args:
                    events.append("up:" + ",".join(a for a in args if a not in ("docker", "compose")))
                return mock.Mock(returncode=0, stdout="", stderr="")

            with mock.patch.object(setup, "BACKEND_DIR", backend), \
                    mock.patch.object(setup, "run_cmd", side_effect=fake_run), \
                    mock.patch.object(setup, "wait_for_synapse", return_value=True), \
                    mock.patch.object(setup, "prepare_container_dir"), \
                    mock.patch.object(
                        setup, "ensure_matrix_user",
                        side_effect=lambda user, *_a, **_k: events.append(f"user:{user}"),
                    ), \
                    mock.patch("builtins.print"):
                setup.execute_setup(cfg)

            first_up = events.index(next(e for e in events if e.startswith("up:")))
            self.assertNotIn("ai", events[first_up].split(","))
            self.assertLess(events.index("user:claudebot"), len(events) - 1)
            self.assertTrue(events[-1].startswith("up:") and events[-1].endswith("ai-bot"))

    def test_patch_homeserver_yaml_raises_authenticated_rate_limits_idempotently(self) -> None:
        base = "server_name: test.local\ndatabase:\n  name: sqlite3\n"
        patched = setup.patch_homeserver_yaml(
            base,
            postgres_user="synapse",
            postgres_password="secret",
            postgres_db="synapse",
            appservice_files=[],
        )
        self.assertIn("rc_message:\n  per_second: 50\n  burst_count: 500", patched)
        self.assertIn("rc_joins:\n  local:\n    per_second: 50\n    burst_count: 500", patched)
        self.assertIn("rc_room_creation:\n  per_second: 50\n  burst_count: 500", patched)
        self.assertIn("rc_presence:\n  per_user:\n    per_second: 50\n    burst_count: 500", patched)
        self.assertNotIn("rc_login:", patched)
        self.assertNotIn("rc_registration:", patched)
        patched_twice = setup.patch_homeserver_yaml(
            patched,
            postgres_user="synapse",
            postgres_password="secret",
            postgres_db="synapse",
            appservice_files=[],
        )
        self.assertEqual(patched_twice.count("rc_message:"), 1)

    def test_verify_sliding_sync_payload(self) -> None:
        self.assertTrue(
            setup.verify_sliding_sync_payload('{"unstable_features":{"org.matrix.simplified_msc3575":true}}')
        )
        self.assertFalse(setup.verify_sliding_sync_payload('{"unstable_features":{}}'))
        self.assertFalse(setup.verify_sliding_sync_payload("not-json"))

    def test_setup_mautrix_bridge_passes_host_user_on_linux(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            backend = Path(tmp)
            appservices = backend / "data" / "synapse" / "appservices"
            appservices.mkdir(parents=True)
            calls: list[list[str]] = []

            def fake_run(args, **_kwargs):
                calls.append(args)
                return mock.Mock(returncode=0, stdout="", stderr="")

            with mock.patch.object(setup, "BACKEND_DIR", backend), \
                    mock.patch.object(setup, "linux_host_user_ids", return_value=(1000, 1001)), \
                    mock.patch.object(setup, "run_cmd", side_effect=fake_run):
                setup.setup_mautrix_bridge(
                    profile="whatsapp",
                    domain="test.local",
                    admin_mxid="@admin:test.local",
                    appservices_dir=appservices,
                )

            self.assertEqual(len(calls), 1)
            self.assertIn("-T", calls[0])
            self.assertIn("--user", calls[0])
            self.assertIn("1000:1001", calls[0])

    def test_setup_mautrix_bridge_uses_no_tty_and_reports_docker_error_on_failure(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            backend = Path(tmp)
            appservices = backend / "data" / "synapse" / "appservices"
            appservices.mkdir(parents=True)
            calls: list[tuple[list[str], dict]] = []

            def fake_run(args, **kwargs):
                calls.append((list(args), kwargs))
                return mock.Mock(returncode=1, stdout="", stderr="pull access denied")

            stderr_buf = io.StringIO()
            with mock.patch.object(setup, "BACKEND_DIR", backend), \
                    mock.patch.object(setup, "linux_host_user_ids", return_value=None), \
                    mock.patch.object(setup, "run_cmd", side_effect=fake_run), \
                    mock.patch("sys.stderr", stderr_buf):
                reg = setup.setup_mautrix_bridge(
                    profile="whatsapp",
                    domain="test.local",
                    admin_mxid="@admin:test.local",
                    appservices_dir=appservices,
                )

            self.assertIsNone(reg)
            self.assertEqual(len(calls), 1)
            self.assertIn("-T", calls[0][0])
            self.assertTrue(calls[0][1].get("capture"))
            self.assertIn("pull access denied", stderr_buf.getvalue())

    def test_pairing_uri_roundtrip_and_expiry(self) -> None:
        uri = setup.build_pairing_uri(
            "https://u-abc.relay.confluo.app/",
            "lorenzo",
            login_token="tok_123",
            push_url="https://push.getconfluo.it/_matrix/push/v1/notify/",
            ttl_seconds=300,
            now_ts=1_700_000_000,
        )
        self.assertTrue(uri.startswith("confluo://pair?"))
        parsed = setup.parse_pairing_uri(uri, now_ts=1_700_000_100)
        self.assertEqual(parsed["homeserver"], "https://u-abc.relay.confluo.app")
        self.assertEqual(parsed["username"], "lorenzo")
        self.assertEqual(parsed["login_token"], "tok_123")
        self.assertEqual(parsed["push_url"], "https://push.getconfluo.it/_matrix/push/v1/notify")

        with self.assertRaises(ValueError):
            setup.parse_pairing_uri(uri, now_ts=1_700_000_500)

        with self.assertRaises(ValueError):
            setup.build_pairing_uri("http://evil.example.com", "lorenzo")

    def test_relay_mode_enables_relay_profile_and_json_events(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            backend = Path(tmp)
            (backend / "data" / "synapse").mkdir(parents=True)
            (backend / "data" / "synapse" / "homeserver.yaml").write_text(
                SAMPLE_HOMESERVER_YAML, encoding="utf-8"
            )
            emitted: list[str] = []
            cfg = setup.SetupConfig(
                domain="u-abc123.relay.confluo.app",
                admin_user="lorenzo",
                admin_password="pw",
                profiles=[],
                configure_tailscale=False,
                access_mode="relay",
                relay_url="https://relay.confluo.app",
                relay_token="cfr_secret",
                relay_trial_expires="2027-01-10T00:00:00Z",
                json_events=True,
            )

            with mock.patch.object(setup, "BACKEND_DIR", backend), \
                    mock.patch.object(setup, "run_cmd", return_value=mock.Mock(returncode=0, stdout="", stderr="")), \
                    mock.patch.object(setup, "wait_for_synapse", return_value=True), \
                    mock.patch.object(setup, "ensure_matrix_user"), \
                    mock.patch("builtins.print", side_effect=lambda s, **_k: emitted.append(str(s))):
                setup.execute_setup(cfg)

            env_data = setup.parse_env_file(backend / ".env")
            self.assertEqual(env_data["CONFLUO_RELAY_TOKEN"], "cfr_secret")
            self.assertNotIn("NTFY_BASE_URL", env_data)
            self.assertTrue(any('"event": "ready"' in line for line in emitted))
            self.assertTrue(any('"pairing_uri": "confluo://pair?' in line for line in emitted))

    def test_relay_profile_present_in_compose(self) -> None:
        self.assertIn("relay", setup.ALL_PROFILES)
        compose = (Path(setup.__file__).parent / "docker-compose.yml").read_text(encoding="utf-8")
        self.assertIn('profiles: ["relay"]', compose)

    def test_stt_profile_present_in_compose_and_caddyfile(self) -> None:
        self.assertIn("stt", setup.ALL_PROFILES)
        backend_dir = Path(setup.__file__).parent
        compose = (backend_dir / "docker-compose.yml").read_text(encoding="utf-8")
        self.assertIn('profiles: ["stt"]', compose)
        caddyfile = (backend_dir / "Caddyfile.example").read_text(encoding="utf-8")
        self.assertIn("reverse_proxy /_confluo/stt/* 127.0.0.1:8092", caddyfile)

    def test_stt_profile_prepares_dir_builds_sets_env_and_tailscale_serve(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            backend = Path(tmp)
            (backend / "data" / "synapse").mkdir(parents=True)
            (backend / "data" / "synapse" / "homeserver.yaml").write_text(
                SAMPLE_HOMESERVER_YAML, encoding="utf-8"
            )
            calls: list[list[str]] = []
            prepared: list[Path] = []
            emitted: list[str] = []
            cfg = setup.SetupConfig(
                domain="pc.tail1.ts.net",
                admin_user="lorenzo",
                admin_password="pw",
                profiles=["stt"],
                stt_url="http://192.0.2.10:8080/inference",
                stt_api_key="stt-secret",
                configure_tailscale=True,
                access_mode="tailscale",
                json_events=True,
            )

            def fake_run(args, **_kwargs):
                calls.append(list(args))
                return mock.Mock(returncode=0, stdout="", stderr="")

            with mock.patch.object(setup, "BACKEND_DIR", backend), \
                    mock.patch.object(setup, "run_cmd", side_effect=fake_run), \
                    mock.patch.object(setup, "wait_for_synapse", return_value=True), \
                    mock.patch.object(setup, "ensure_matrix_user"), \
                    mock.patch.object(setup, "prepare_container_dir", side_effect=prepared.append), \
                    mock.patch.object(setup.shutil, "which", return_value="/usr/bin/tailscale"), \
                    mock.patch("builtins.print", side_effect=lambda s, **_k: emitted.append(str(s))):
                setup.execute_setup(cfg)

            self.assertIn(backend / "data" / "stt", prepared)
            env_data = setup.parse_env_file(backend / ".env")
            self.assertEqual(env_data["STT_URL"], "http://192.0.2.10:8080/inference")
            self.assertEqual(env_data["STT_API_KEY"], "stt-secret")
            up_calls = [c for c in calls if "up" in c]
            self.assertTrue(up_calls)
            self.assertIn("--profile", up_calls[0])
            self.assertIn("stt", up_calls[0])
            self.assertIn("--build", up_calls[0])
            self.assertIn(
                ["/usr/bin/tailscale", "serve", "--bg", "--set-path=/_confluo/stt", "8092"],
                calls,
            )
            self.assertTrue(
                any('"stt_url": "https://pc.tail1.ts.net/_confluo/stt"' in line for line in emitted)
            )

    def test_enable_profiles_adds_bridge_incrementally_and_restarts_synapse(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            backend = Path(tmp)
            synapse_dir = backend / "data" / "synapse"
            appservices_dir = synapse_dir / "appservices"
            appservices_dir.mkdir(parents=True)
            (synapse_dir / "homeserver.yaml").write_text(SAMPLE_HOMESERVER_YAML, encoding="utf-8")
            (backend / ".env").write_text(
                "MATRIX_DOMAIN=u-1.relay.getconfluo.it\n"
                "POSTGRES_USER=synapse\n"
                "POSTGRES_PASSWORD=secret\n"
                "POSTGRES_DB=synapse\n"
                "ALLOWED_USERS=@lorenzo:u-1.relay.getconfluo.it\n",
                encoding="utf-8",
            )
            calls: list[list[str]] = []
            emitted: list[str] = []

            def fake_run(args, **_kwargs):
                calls.append(list(args))
                return mock.Mock(returncode=0, stdout="", stderr="")

            with mock.patch.object(setup, "BACKEND_DIR", backend), \
                    mock.patch.object(setup, "run_cmd", side_effect=fake_run), \
                    mock.patch.object(setup, "wait_for_synapse", return_value=True), \
                    mock.patch.object(
                        setup,
                        "setup_mautrix_bridge",
                        return_value="/data/appservices/signal-registration.yaml",
                    ), \
                    mock.patch("builtins.print", side_effect=lambda s, **_k: emitted.append(str(s))):
                rc = setup.enable_profiles(["signal"], json_events=True)

            self.assertEqual(rc, 0)
            hs_text = (synapse_dir / "homeserver.yaml").read_text(encoding="utf-8")
            self.assertIn("/data/appservices/doublepuppet.yaml", hs_text)
            self.assertIn("/data/appservices/signal-registration.yaml", hs_text)
            self.assertIn(["docker", "compose", "restart", "synapse"], calls)
            self.assertIn(["docker", "compose", "--profile", "signal", "up", "-d"], calls)
            self.assertLess(
                calls.index(["docker", "compose", "restart", "synapse"]),
                calls.index(["docker", "compose", "--profile", "signal", "up", "-d"]),
            )
            self.assertTrue(any('"event": "ready"' in line and '"signal"' in line for line in emitted))

    def test_enable_profiles_fails_when_bridge_registration_missing(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            backend = Path(tmp)
            synapse_dir = backend / "data" / "synapse"
            (synapse_dir / "appservices").mkdir(parents=True)
            (synapse_dir / "homeserver.yaml").write_text(SAMPLE_HOMESERVER_YAML, encoding="utf-8")
            (backend / ".env").write_text(
                "MATRIX_DOMAIN=u-1.relay.getconfluo.it\n"
                "POSTGRES_USER=synapse\n"
                "POSTGRES_PASSWORD=secret\n"
                "POSTGRES_DB=synapse\n"
                "ALLOWED_USERS=@lorenzo:u-1.relay.getconfluo.it\n",
                encoding="utf-8",
            )
            with mock.patch.object(setup, "BACKEND_DIR", backend), \
                    mock.patch.object(setup, "setup_mautrix_bridge", return_value=None):
                with self.assertRaises(SystemExit):
                    setup.enable_profiles(["signal"], json_events=True)

    def test_enable_profiles_rejects_unknown_profile(self) -> None:
        with self.assertRaises(SystemExit):
            setup.enable_profiles(["nonexistent"], json_events=True)

    def test_main_non_interactive_defaults_to_core_only_profiles(self) -> None:
        captured: list[setup.SetupConfig] = []
        with mock.patch.object(setup, "check_prerequisites"), \
                mock.patch.object(setup, "detect_tailscale_domain", return_value=None), \
                mock.patch.object(setup, "execute_setup", side_effect=captured.append):
            rc = setup.main(["--non-interactive", "--access-mode", "domain", "--domain", "matrix.example.it"])

        self.assertEqual(rc, 0)
        self.assertEqual(len(captured), 1)
        self.assertEqual(captured[0].profiles, [])

    def test_normalize_matrix_localpart(self) -> None:
        self.assertEqual(setup.normalize_matrix_localpart("lorenzo"), "lorenzo")
        self.assertEqual(setup.normalize_matrix_localpart("@Alice_1:example.org"), "alice_1")
        with self.assertRaises(ValueError):
            setup.normalize_matrix_localpart("bad user!")

    def test_reset_matrix_password_updates_user_and_emits_ready(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            backend = Path(tmp)
            (backend / ".env").write_text(
                "MATRIX_DOMAIN=u-1.relay.getconfluo.it\n"
                "POSTGRES_USER=synapse\n"
                "POSTGRES_DB=synapse\n",
                encoding="utf-8",
            )
            calls: list[tuple[list[str], str | None]] = []
            emitted: list[str] = []

            def fake_run(cmd: list[str], **kwargs: object) -> mock.MagicMock:
                calls.append((cmd, kwargs.get("input_text")))  # type: ignore[arg-type]
                res = mock.MagicMock()
                res.returncode = 0
                res.stderr = ""
                if "hash_password" in cmd:
                    res.stdout = "$2b$12$fakehashvalue\n"
                else:
                    res.stdout = "UPDATE 1\n"
                return res

            with mock.patch.object(setup, "BACKEND_DIR", backend), \
                    mock.patch.object(setup, "run_cmd", side_effect=fake_run), \
                    mock.patch("builtins.print", side_effect=lambda *a, **k: emitted.append(" ".join(map(str, a)))):
                rc = setup.reset_matrix_password("@Lorenzo:u-1.relay.getconfluo.it", "-StrongPass123", json_events=True)

            self.assertEqual(rc, 0)
            self.assertEqual(len(calls), 2)
            self.assertIn("hash_password", calls[0][0])
            self.assertIn("-p=-StrongPass123", calls[0][0])
            self.assertIn("psql", calls[1][0])
            self.assertNotIn("-c", calls[1][0])
            self.assertIn("target_user=@lorenzo:u-1.relay.getconfluo.it", calls[1][0])
            self.assertIn("pw_hash=$2b$12$fakehashvalue", calls[1][0])
            self.assertIn(":'pw_hash'", calls[1][1] or "")
            self.assertTrue(any('"event": "ready"' in line and "-StrongPass123" not in line for line in emitted))

    def test_reset_matrix_password_rejects_short_password_and_missing_user(self) -> None:
        with self.assertRaises(ValueError):
            setup.reset_matrix_password("lorenzo", "short")

        with tempfile.TemporaryDirectory() as tmp:
            backend = Path(tmp)
            (backend / ".env").write_text("MATRIX_DOMAIN=u-1.relay.getconfluo.it\n", encoding="utf-8")

            def fake_run(cmd: list[str], **_kwargs: object) -> mock.MagicMock:
                res = mock.MagicMock()
                res.returncode = 0
                res.stderr = ""
                res.stdout = "$2b$12$fakehash\n" if "hash_password" in cmd else "UPDATE 0\n"
                return res

            with mock.patch.object(setup, "BACKEND_DIR", backend), \
                    mock.patch.object(setup, "run_cmd", side_effect=fake_run):
                with self.assertRaises(SystemExit):
                    setup.reset_matrix_password("ghost", "StrongPass123")

    def test_solve_relay_pow_and_provision_trial(self) -> None:
        import hashlib
        import io
        import json

        nonce = setup.solve_relay_pow("testchallenge", 10)
        digest = hashlib.sha256(f"testchallenge:{nonce}".encode("utf-8")).digest()
        self.assertEqual(digest[0], 0)
        self.assertEqual(digest[1] & 0xC0, 0)

        with self.assertRaises(ValueError):
            setup.solve_relay_pow("testchallenge", 30)

        posted: list[dict[str, object]] = []

        class FakeResp:
            def __init__(self, body: dict[str, object]) -> None:
                self._buf = io.BytesIO(json.dumps(body).encode("utf-8"))

            def read(self) -> bytes:
                return self._buf.read()

            def __enter__(self) -> "FakeResp":
                return self

            def __exit__(self, *_args: object) -> None:
                return None

        def fake_urlopen(req: object, timeout: int = 15) -> FakeResp:
            url = req.full_url  # type: ignore[attr-defined]
            if url.endswith("/api/v1/trials/challenge"):
                return FakeResp(
                    {
                        "challenge": "abc123",
                        "difficulty": 8,
                        "expires_at": 2000000000,
                        "signature": "sig-hex",
                    }
                )
            if url.endswith("/api/v1/trials"):
                body = json.loads(req.data.decode("utf-8"))  # type: ignore[attr-defined]
                posted.append(body)
                d = hashlib.sha256(f"{body['challenge']}:{body['nonce']}".encode("utf-8")).digest()
                self.assertEqual(d[0], 0)
                return FakeResp(
                    {
                        "slug": "u-deadbeef01",
                        "domain": "u-deadbeef01.relay.getconfluo.it",
                        "homeserver_url": "https://u-deadbeef01.relay.getconfluo.it",
                        "token": "cfr_testtoken",
                        "trial_expires_at": "2027-01-10T00:00:00Z",
                        "checkout_url": "https://getconfluo.it/relay/checkout?slug=u-deadbeef01",
                    }
                )
            raise AssertionError(f"unexpected URL {url}")

        with mock.patch.object(setup.urllib.request, "urlopen", side_effect=fake_urlopen):
            res = setup.provision_relay_trial("https://relay.getconfluo.it")

        self.assertEqual(res["slug"], "u-deadbeef01")
        self.assertEqual(res["token"], "cfr_testtoken")
        self.assertEqual(len(posted), 1)
        self.assertEqual(posted[0]["signature"], "sig-hex")

    def test_patch_mautrix_config_enables_cleanup_on_logout_manual_only(self) -> None:
        sample = """homeserver:
    address: http://localhost:8008
    domain: example.com
bridge:
    cleanup_on_logout:
        enabled: false
        manual:
            private: nothing
            relayed: nothing
            shared_no_users: nothing
            shared_has_users: nothing
        bad_credentials:
            private: nothing
            relayed: nothing
            shared_no_users: nothing
            shared_has_users: nothing
    relay:
        enabled: false
"""
        patched = setup.patch_mautrix_config(
            sample,
            domain="confluo.local",
            admin_mxid="@admin:confluo.local",
        )
        self.assertIn("    cleanup_on_logout:\n        enabled: true\n", patched)
        self.assertIn("            private: delete\n", patched)
        self.assertIn("            relayed: delete\n", patched)
        self.assertIn("            shared_no_users: delete\n", patched)
        self.assertIn("            shared_has_users: kick\n", patched)
        # bad_credentials deve restare nothing e relay.enabled deve restare false
        self.assertIn(
            "        bad_credentials:\n"
            "            private: nothing\n"
            "            relayed: nothing\n"
            "            shared_no_users: nothing\n"
            "            shared_has_users: nothing\n",
            patched,
        )
        self.assertIn("    relay:\n        enabled: false\n", patched)


if __name__ == "__main__":
    unittest.main()
