import contextlib
import copy
import http.server
import io
import json
import os
from pathlib import Path
import ssl
import tempfile
import threading
import time
import unittest
from unittest import mock

import health_monitor as monitor


class HealthMonitorTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.state = Path(self.directory.name) / "state.json"
        self.config = {"project": "nux-buildcare", "allowed_hosts": ["127.0.0.1"], "failure_threshold": 3, "timeout_seconds": 2,
                       "targets": [{"id": "api_ready", "kind": "readiness", "url": "http://127.0.0.1:18180/api/v1/health", "expect": "json_up"}]}
        self.healthy = True
        self.events = []
        self.delivery = "SENT"

    def transport(self, *_):
        return {"status": 200 if self.healthy else 503, "body": b'{"status":"UP"}' if self.healthy else b'{"status":"DOWN"}', "error": None}

    def sink(self, event):
        self.events.append(event.copy())
        return self.delivery

    def run_monitor(self):
        return monitor.run_once(self.config, self.state, transport=self.transport, sink=self.sink)["targets"][0]

    def trigger_alert(self):
        self.healthy = False
        for _ in range(3):
            result = self.run_monitor()
        return result

    def test_threshold_persistence_dedup_and_single_recovery(self):
        self.healthy = False
        self.assertEqual("FAILING", self.run_monitor()["health"])
        self.assertEqual("FAILING", self.run_monitor()["health"])
        self.assertEqual([], self.events)
        self.assertEqual("SENT", self.run_monitor()["notification"]["delivery"])
        self.assertEqual("UNHEALTHY", self.run_monitor()["health"])
        self.assertEqual(1, len(self.events))
        self.healthy = True
        self.assertEqual("RECOVERY", self.run_monitor()["notification"]["event"])
        self.assertEqual("NOT_REQUIRED", self.run_monitor()["notification"]["delivery"])
        self.assertEqual(["ALERT", "RECOVERY"], [e["event"] for e in self.events])
        self.trigger_alert()
        self.assertNotEqual(self.events[0]["eventId"], self.events[-1]["eventId"])

    def test_unacknowledged_alert_retries_identical_id_and_orders_recovery(self):
        self.delivery = "UNKNOWN"
        self.trigger_alert()
        self.healthy = True
        self.assertEqual("HEALTHY", self.run_monitor()["health"])
        self.assertEqual(self.events[0], self.events[1])
        self.delivery = "SENT"
        self.assertEqual("ALERT", self.run_monitor()["notification"]["event"])
        self.assertEqual("RECOVERY", self.run_monitor()["notification"]["event"])
        self.assertEqual("NOT_REQUIRED", self.run_monitor()["notification"]["delivery"])

    def test_unconfirmed_recovery_then_failure_settles_before_new_incident(self):
        self.trigger_alert()
        first_id = self.events[0]["eventId"]
        self.healthy = True
        self.delivery = "UNKNOWN"
        self.run_monitor()
        recovery = self.events[-1]
        self.healthy = False
        self.delivery = "SENT"
        self.assertEqual("RECOVERY", self.run_monitor()["notification"]["event"])
        self.assertEqual(recovery, self.events[-1])
        self.run_monitor()
        self.run_monitor()
        self.assertEqual("ALERT", self.events[-1]["event"])
        self.assertNotEqual(first_id, self.events[-1]["eventId"])

    def test_never_configured_incident_does_not_send_spurious_recovery(self):
        self.delivery = "NOT_CONFIGURED"
        self.assertEqual("NOT_CONFIGURED", self.trigger_alert()["notification"]["delivery"])
        self.healthy = True
        self.assertEqual("NOT_REQUIRED", self.run_monitor()["notification"]["delivery"])
        self.assertEqual(1, len(self.events))
        self.assertFalse(json.loads(self.state.read_text())["targets"]["api_ready"]["alert_delivered"])

    def test_changed_config_and_corrupt_state_fail_closed_without_overwrite(self):
        self.run_monitor()
        original = self.state.read_bytes()
        self.config["failure_threshold"] = 4
        with self.assertRaisesRegex(monitor.MonitorError, "STATE_INVALID_OR_CONFIG_CHANGED"):
            self.run_monitor()
        self.assertEqual(original, self.state.read_bytes())
        self.config["failure_threshold"] = 3
        self.state.write_text('{"unrelated":"secret-value"}')
        with self.assertRaisesRegex(monitor.MonitorError, "STATE_INVALID_OR_CONFIG_CHANGED"):
            self.run_monitor()

    def test_exclusive_lock_rejects_overlapping_invocation(self):
        with monitor._locked(self.state):
            with self.assertRaisesRegex(monitor.MonitorError, "MONITOR_ALREADY_RUNNING"):
                self.run_monitor()

    def test_state_path_rejects_windows_reparse_points(self):
        original = Path.lstat
        def lstat(path, *args, **kwargs):
            value = original(path, *args, **kwargs)
            if path == Path(self.directory.name):
                return mock.Mock(st_mode=value.st_mode, st_file_attributes=0x400)
            return value
        with mock.patch.object(Path, "lstat", lstat):
            with self.assertRaisesRegex(monitor.MonitorError, "STATE_LINK_FORBIDDEN"):
                monitor._safe_path(self.state)

    def test_state_is_journaled_before_transport_and_survives_sink_crash(self):
        self.config["failure_threshold"] = 1
        self.healthy = False
        def crash(event):
            persisted = json.loads(self.state.read_text())["targets"]["api_ready"]["pending"]
            self.assertEqual(event["eventId"], persisted["eventId"])
            self.assertTrue(persisted["attempted"])
            raise RuntimeError("fixture-secret")
        with self.assertRaises(RuntimeError):
            monitor.run_once(self.config, self.state, transport=self.transport, sink=crash)
        before = json.loads(self.state.read_text())["targets"]["api_ready"]["pending"]["eventId"]
        self.healthy = True
        self.assertEqual("ALERT", self.run_monitor()["notification"]["event"])
        self.assertEqual(before, self.events[0]["eventId"])

    def test_rejects_credentials_query_fragments_arbitrary_paths_and_hosts(self):
        for url in ("http://user:password@127.0.0.1/api/v1/health", "http://127.0.0.1/api/v1/health?token=secret", "http://127.0.0.1/api/v1/health#fragment", "http://127.0.0.1/api/v1/projects", "http://example.com/api/v1/health", "http://169.254.169.254/api/v1/health", "http://127.0.0.1\\@evil/api/v1/health", "http://127.0.0.1/api/v1/health\r\nX:foo"):
            with self.subTest(url=url):
                config = copy.deepcopy(self.config)
                config["targets"][0]["url"] = url
                with self.assertRaises(monitor.MonitorError):
                    monitor.validate_config(config)

    def test_https_required_for_public_targets_and_api_is_readiness(self):
        config = copy.deepcopy(self.config)
        config["allowed_hosts"] = ["gczg.mmjai.cn"]
        config["targets"][0]["url"] = "http://gczg.mmjai.cn/api/v1/health"
        with self.assertRaisesRegex(monitor.MonitorError, "CONFIG_HTTPS_REQUIRED"):
            monitor.validate_config(config)
        config["targets"][0]["url"] = "https://gczg.mmjai.cn/api/v1/health"
        monitor.validate_config(config)
        config["targets"][0]["kind"] = "liveness"
        with self.assertRaisesRegex(monitor.MonitorError, "CONFIG_READINESS_REQUIRED"):
            monitor.validate_config(config)

    def test_rejects_unbounded_target_and_timeout_parameters(self):
        for key, value in (("failure_threshold", True), ("failure_threshold", 61), ("timeout_seconds", 0), ("timeout_seconds", 31), ("targets", [])):
            config = copy.deepcopy(self.config); config[key] = value
            with self.assertRaises(monitor.MonitorError):
                monitor.validate_config(config)

    def test_json_up_does_not_accept_html_down_redirect_or_oversized_body(self):
        for status, body, error in ((200, b"maintenance page", None), (200, b'{"status":"DOWN"}', None), (200, b'[]', None), (302, b'{"status":"UP"}', None), (503, b'{"status":"UP"}', None), (200, b"", "RESPONSE_TOO_LARGE")):
            result = monitor.probe(self.config["targets"][0], 1, lambda *_: {"status": status, "body": body, "error": error})
            self.assertFalse(result["healthy"])

    def test_webhook_requires_explicit_enable_host_and_exact_ack(self):
        event = {"eventId": "fixture-id", "project": "nux-buildcare", "event": "ALERT"}
        env = {"BUILDCARE_MONITOR_WEBHOOK_URL": "https://alerts.example.invalid/ingress?key=fixture-secret", "BUILDCARE_MONITOR_WEBHOOK_HOST": "alerts.example.invalid"}
        calls = []
        def transport(*args):
            calls.append(args)
            return {"status": 200, "body": b'{"accepted":true,"eventId":"fixture-id"}', "error": None}
        self.assertEqual("NOT_CONFIGURED", monitor.deliver(event, 1, env={}, transport=transport))
        self.assertEqual("DISABLED", monitor.deliver(event, 1, env=env, transport=transport))
        self.assertEqual([], calls)
        env["BUILDCARE_MONITOR_SEND_ENABLED"] = "true"
        self.assertEqual("SENT", monitor.deliver(event, 1, env=env, transport=transport))
        self.assertEqual("POST", calls[0][0])
        for status, body, error, expected in ((200, b'{}', None, "FAILED"), (200, b'{"accepted":true,"eventId":"wrong"}', None, "FAILED"), (302, b'', None, "FAILED"), (None, b'', "TIMEOUT", "UNKNOWN")):
            self.assertEqual(expected, monitor.deliver(event, 1, env=env, transport=lambda *_: {"status": status, "body": body, "error": error}))
        env["BUILDCARE_MONITOR_WEBHOOK_HOST"] = "other.invalid"
        self.assertEqual("FAILED", monitor.deliver(event, 1, env=env, transport=transport))

    def test_output_state_and_cli_error_do_not_leak_urls_body_or_webhook_secret(self):
        self.trigger_alert()
        content = self.state.read_text() + json.dumps(self.run_monitor()) + json.dumps(self.events)
        for forbidden in ("127.0.0.1", "/api/v1/health", "WEBHOOK", "fixture-secret"):
            self.assertNotIn(forbidden, content)
        config_path = Path(self.directory.name) / "config.json"
        config_path.write_text(json.dumps(self.config))
        output = io.StringIO()
        with contextlib.redirect_stdout(output), mock.patch.object(monitor, "run_once", side_effect=RuntimeError("https://secret.example/?key=fixture-secret")):
            self.assertEqual(2, monitor.main(["--config", str(config_path), "--state", str(self.state)]))
        self.assertNotIn("fixture-secret", output.getvalue())
        self.assertEqual("MONITOR_UNAVAILABLE", json.loads(output.getvalue())["error"])

    def test_cli_health_and_delivery_exit_codes_are_independent(self):
        config_path = Path(self.directory.name) / "config.json"
        config_path.write_text(json.dumps(self.config))
        for healthy, delivery, expected in ((True, "NOT_REQUIRED", 0), (False, "SENT", 1), (False, "NOT_CONFIGURED", 3), (True, "UNKNOWN", 3)):
            report = {"all_healthy": healthy, "targets": [{"notification": {"delivery": delivery}}]}
            with contextlib.redirect_stdout(io.StringIO()), mock.patch.object(monitor, "run_once", return_value=report):
                self.assertEqual(expected, monitor.main(["--config", str(config_path), "--state", str(self.state)]))

    def test_tls_context_keeps_certificate_and_hostname_verification(self):
        connection = mock.MagicMock()
        connection.getresponse.return_value.status = 200
        connection.getresponse.return_value.read.return_value = b'{"status":"UP"}'
        with mock.patch.object(monitor.http.client, "HTTPSConnection", return_value=connection) as constructor:
            result = monitor._http_request("GET", "https://gczg.mmjai.cn/api/v1/health", 1)
        self.assertIsNone(result["error"])
        context = constructor.call_args.kwargs["context"]
        self.assertTrue(context.check_hostname)
        self.assertEqual(ssl.CERT_REQUIRED, context.verify_mode)


class LoopbackHttpTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.calls = []
        class Handler(http.server.BaseHTTPRequestHandler):
            def do_GET(self):
                cls.calls.append(self.path)
                if self.path == "/slow":
                    time.sleep(1.4)
                body = b"x" * 8193 if self.path == "/large" else b'{"status":"UP"}'
                self.send_response(302 if self.path == "/redirect" else 200)
                self.send_header("Location", "/never-follow")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                try:
                    self.wfile.write(body)
                except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
                    pass
            def log_message(self, *_):
                pass
        cls.server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        cls.server.daemon_threads = True
        cls.thread = threading.Thread(target=cls.server.serve_forever, daemon=True)
        cls.thread.start()
        cls.origin = "http://127.0.0.1:" + str(cls.server.server_port)

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown(); cls.server.server_close(); cls.thread.join(timeout=2)

    def test_direct_transport_ignores_proxy_env_and_never_follows_redirect(self):
        with mock.patch.dict(os.environ, {"HTTP_PROXY": "http://127.0.0.1:1", "HTTPS_PROXY": "http://127.0.0.1:1"}):
            result = monitor._http_request("GET", self.origin + "/redirect", 1)
        self.assertEqual(302, result["status"])
        self.assertNotIn("/never-follow", self.calls)

    def test_actual_network_body_limit(self):
        result = monitor._http_request("GET", self.origin + "/large", 1)
        self.assertEqual("RESPONSE_TOO_LARGE", result["error"])
        self.assertEqual(b"", result["body"])

    def test_actual_network_total_timeout(self):
        started = time.monotonic()
        result = monitor._http_request("GET", self.origin + "/slow", 1)
        self.assertEqual("TIMEOUT", result["error"])
        self.assertLess(time.monotonic() - started, 1.35)


if __name__ == "__main__":
    unittest.main()
