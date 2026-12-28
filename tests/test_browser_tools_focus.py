"""The browser tools never take the focus: no window at launch, tabs in the background."""
from __future__ import annotations

import importlib
import sys
import unittest
from pathlib import Path
from unittest import mock

from tests.helpers import ROOT

TOOLS = {"jpr": "jsm-portal-requests", "bab": "bitbucket-access-bootstrap"}


class FakeContext:
    """Records the CDP call and refuses `new_page`, which would take the focus."""

    def __init__(self) -> None:
        self.browser = self
        self.sent: list = []
        self.detached = False
        self.value = "the new tab"

    def new_browser_cdp_session(self):
        return self

    def send(self, method, params):
        self.sent.append((method, params))

    def detach(self):
        self.detached = True

    def expect_page(self):
        return self

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        return False


class FakeChromium:
    """Refuses the default attach once, as a Chrome with no window does."""

    def __init__(self, message: str) -> None:
        self.chromium = self
        self.message, self.calls, self.context = message, [], FakeContext()

    def connect_over_cdp(self, url, **kwargs):
        self.calls.append(kwargs)
        if len(self.calls) == 1:
            raise RuntimeError(self.message)
        return self.context


class KeepFocusTest(unittest.TestCase):
    def chromes(self):
        for package, tool in TOOLS.items():
            sys.path.insert(0, str(ROOT / "tools" / tool))
            with self.subTest(tool=tool):
                yield importlib.import_module(f"{package}.chrome")

    def test_the_working_tab_opens_in_the_background(self) -> None:
        for chrome in self.chromes():
            ctx = FakeContext()
            self.assertEqual(chrome.background_page(ctx), "the new tab")
            self.assertEqual(ctx.sent, [("Target.createTarget", {"url": "about:blank", "background": True})])
            self.assertTrue(ctx.detached)

    def test_no_call_that_activates_chrome(self) -> None:
        for chrome in self.chromes():
            code = Path(chrome.__file__).read_text()
            self.assertNotIn(".bring_to_front()\n", code)
            self.assertNotIn("= context.new_page()", code)

    def test_only_automated_runs_start_without_a_window(self) -> None:
        for chrome in self.chromes():
            with mock.patch.object(chrome, "QUIET_FLAGS", ("--no-startup-window",)), \
                    mock.patch.object(chrome, "_launch") as launch:
                chrome.start(dry_run=True)
                chrome.open_for_login("https://example.com", dry_run=True)
            run, login = launch.call_args_list
            self.assertIn("--no-startup-window", run.args[0])
            self.assertEqual(login.args[0], [])

    def test_attaches_to_a_chrome_without_windows(self) -> None:
        for chrome in self.chromes():
            pw = FakeChromium("Browser context management is not supported.")
            with mock.patch.object(chrome.time, "sleep"):
                self.assertIs(chrome.connect(pw), pw.context)
            self.assertEqual(pw.calls, [{}, {"no_defaults": True}, {}])
            self.assertEqual(pw.context.sent[0][0], "Target.createTarget")
            with self.assertRaises(RuntimeError):
                chrome.connect(FakeChromium("connection refused"))


if __name__ == "__main__":
    unittest.main()
