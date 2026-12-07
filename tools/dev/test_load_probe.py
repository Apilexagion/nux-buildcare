import hashlib
import http.server
import json
import threading
import unittest
from load_probe import percentile, run_probe, validate


class Handler(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    def do_GET(self):
        status, body = (200, b"real-loopback-fixture") if self.headers.get("Cookie", "").startswith("fixture=") else (403, b"forbidden")
        self.send_response(status); self.send_header("Content-Length", str(len(body))); self.end_headers(); self.wfile.write(body)
    def log_message(self, *_):
        pass


class ProbeTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        cls.thread = threading.Thread(target=cls.server.serve_forever, daemon=True); cls.thread.start()
    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown(); cls.server.server_close(); cls.thread.join(timeout=2)
    def plan(self):
        return {"origin": "http://127.0.0.1:"+str(self.server.server_port), "sessions": [{"cookie": "fixture="+str(n), "path": "/api/v1/todos", "bytes": 21, "sha256": hashlib.sha256(b"real-loopback-fixture").hexdigest()} for n in range(3)], "iterations": 3, "warmup": 1}
    def test_nearest_rank_percentiles_keep_tail_and_reject_empty(self):
        self.assertEqual(95, percentile(list(range(1, 101)), .95)); self.assertEqual(1, percentile([1], .5))
        with self.assertRaises(ValueError): percentile([], .95)
    def test_concurrent_gets_hash_every_body_and_never_report_credentials(self):
        plan = self.plan(); report = run_probe(plan)
        self.assertTrue(report["passed"]); self.assertEqual(9, report["samples"]); self.assertEqual(0, report["errors"]); self.assertNotIn("fixture=", json.dumps(report)); self.assertNotIn("/api/v1/todos", json.dumps(report))
    def test_wrong_hash_and_forbidden_are_errors_not_silent_success(self):
        plan = self.plan(); plan["sessions"][0]["sha256"] = "0"*64; plan["sessions"][1]["cookie"] = "bad=fixture"; report = run_probe(plan)
        self.assertFalse(report["passed"]); self.assertEqual(6, report["errors"]); self.assertEqual(2, report["warmupErrors"])
    def test_nonloopback_redirect_paths_and_duplicate_sessions_rejected(self):
        for origin in ("http://example.com:80", "http://localhost:80", "https://127.0.0.1:443", "http://127.0.0.1:80/private"):
            plan = self.plan(); plan["origin"] = origin
            with self.assertRaises(ValueError): validate(plan)
        for path in ("http://127.0.0.1:80/api/v1/todos", "/api/v1/todos?token=private", "/api/v1/todos\r\nX:bad", "/api/v1/../me"):
            plan = self.plan(); plan["sessions"][0]["path"] = path
            with self.assertRaises(ValueError): validate(plan)
        plan = self.plan(); plan["sessions"][1]["cookie"] = plan["sessions"][0]["cookie"]
        with self.assertRaises(ValueError): validate(plan)
    def test_bounded_plan_and_explicit_expected_403(self):
        plan = self.plan(); plan["iterations"] = 51
        with self.assertRaises(ValueError): validate(plan)
        plan = self.plan(); plan["sessions"] = [{"cookie": "not-a-member=fixture", "path": "/api/v1/todos", "expectedStatus": 403, "bytes": 9}]
        report = run_probe(plan); self.assertTrue(report["passed"]); self.assertTrue(all(sample["status"] == 403 for sample in report["measurements"]))


if __name__ == "__main__": unittest.main()
