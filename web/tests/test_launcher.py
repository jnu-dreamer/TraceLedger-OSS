"""校验入口与转发边界。无 SSH、无进程启停。"""
import sys
from pathlib import Path
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "backend" / "deploy"))
from trace_panel import tunnel_args, same_process


class LauncherTest(unittest.TestCase):
    def test_binds_only_pc_loopback_to_ledger_api(self):
        cmd = tunnel_args("192.0.2.10", "key")
        self.assertEqual(cmd[cmd.index("-L")+1], "127.0.0.1:18660:127.0.0.1:18741")
        self.assertIn("StrictHostKeyChecking=yes", cmd)
        self.assertIn("ExitOnForwardFailure=yes", cmd)
        self.assertIn("IdentitiesOnly=yes", cmd)
        self.assertIn("-N", cmd)
        for bad in ("host.example", "-X", "127.0.0.1; foo"):
            with self.assertRaises(ValueError):
                tunnel_args(bad, "key")

    def test_public_url_only_accepts_dns_and_fragment_ticket(self):
        from trace_panel import build_public_url
        token = "x" * 43
        self.assertEqual(build_public_url("ledger.example.org", token),
                         "https://ledger.example.org/#ticket=" + token)
        for bad in ("localhost", "127.0.0.1", "ledger.example.org@evil.org",
                    "host.org:443", "bad.org/", "x-.org", "a..org", "b.org\n"):
            with self.assertRaises(ValueError):
                build_public_url(bad, token)
        with self.assertRaises(ValueError):
            build_public_url("ledger.example.org", token + "&redirect=bad")

    def test_native_homepage_does_not_require_english_branding(self):
        import trace_panel
        html = '<title>智溯记账 · 控制台</title><div id="app"></div><script src="/assets/index-demo.js"></script>'
        self.assertTrue(trace_panel.is_panel(html.encode()))
        self.assertFalse(trace_panel.is_panel(b"<html>TraceLedger</html>"))

    def test_unrelated_or_reused_process_must_not_be_closed(self):
        cmd = tunnel_args("192.0.2.10", "key")
        self.assertTrue(same_process(1, cmd, 1, cmd))
        self.assertFalse(same_process(1, cmd, 2, cmd))
        self.assertFalse(same_process(1, cmd, 1, cmd+["other"]))
