"""Checks for WeChatBridge's test selection, evidence and shared sample data."""
import json
from pathlib import Path
import runpy
import subprocess
import sys
import tempfile
import unittest

TOOLS = Path(__file__).resolve().parent
QA = runpy.run_path(str(TOOLS / "qa"))
CONFIG = json.loads((TOOLS / "wechatbridge.qa.json").read_text(encoding="utf8"))
ROOT = (TOOLS / CONFIG["root"]).resolve()


class ProjectQA(unittest.TestCase):
    def test_project_scope(self):
        self.assertEqual(ROOT, TOOLS.parent)
        cases = {
            "AGENTS.md": set(),
            "ios/App/Deliver/DeliverySheet.swift": {"ios"},
            "macos/Sources/WeChatBridgeCore/Inbox.swift": {"mac", "ios"},
            "ios/Tests/Fixtures/group-a.zip": {"ios", "android"},
            "windows/src/WeChatBridge.Windows/CollectionWindow.xaml": {"windows"},
            "android/app/src/main/AndroidManifest.xml": {"android"},
            "shared/Skills/demo/SKILL.md": set(CONFIG["checks"]),
            "unknown.component": set(CONFIG["checks"]),
        }
        for path, expected in cases.items():
            with self.subTest(path=path):
                self.assertEqual(set(QA["plan"](CONFIG, [path])[0]), expected)

    def test_full_run_even_with_clean_checkout(self):
        selected, _, _ = QA["plan"](CONFIG, [], full=True)
        self.assertEqual(set(selected), {"ios", "mac", "android", "windows"})

    def test_device_risk(self):
        self.assertFalse(QA["plan"](CONFIG, ["ios/Tests/DeliveryPlannerTests.swift"])[1])
        self.assertTrue(QA["plan"](CONFIG, ["ios/Config/Collect-Info.plist"])[1])

    def test_staged_moves_and_new_files(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            def git(*args):
                subprocess.run(["git", *args], cwd=root, check=True, stdout=subprocess.DEVNULL)
            git("init", "-q")
            (root / "ios").mkdir()
            (root / "ios/input").write_text("test")
            git("add", "ios/input")
            git("-c", "user.name=QA", "-c", "user.email=qa@example.invalid",
                "-c", "commit.gpgsign=false", "commit", "-qm", "fixture")
            (root / "android").mkdir()
            git("mv", "ios/input", "android/input")
            (root / "new file").write_text("untracked")
            self.assertEqual(QA["changes"](root, None)[2], ["android/input", "ios/input", "new file"])

    def test_missing_evidence_fails_even_with_zero_exit(self):
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp)
            check = {"commands": [[sys.executable, "-c", "pass"]], "images": ["panel.png"],
                     "image_env": {"PREVIEW_DIR": "."}}
            self.assertEqual(QA["execute"]("missing", check, ROOT, out), "缺图")
            check["commands"][0][-1] = ("import os, pathlib; "
                "pathlib.Path(os.environ['PREVIEW_DIR'], 'panel.png').write_bytes(b'fixture')")
            self.assertEqual(QA["execute"]("present", check, ROOT, out), "通过")

    def test_mobile_inputs_match(self):
        # Only the five common inputs. iOS also carries a negative test archive.
        ios = ROOT / "ios/Tests/Fixtures"
        android = ROOT / "android/app/src/debug/assets/fixtures"
        for name in ["group-a.zip", "group-a-later.zip", "files-only.zip", "interleave.zip", "text-note.zip"]:
            with self.subTest(sample=name):
                self.assertTrue((ios / name).stat().st_size)
                self.assertEqual((ios / name).read_bytes(), (android / name).read_bytes())
