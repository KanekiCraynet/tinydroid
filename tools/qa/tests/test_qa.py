# Copyright Dzakri Phalosa Nugroho. AGPL-3.0-only (fork modification; see LICENSING.md).
import json, sys, tempfile, unittest
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import checks, runner

XML = """<hierarchy>
<node text="Home" content-desc="" resource-id="com.example:id/home" bounds="[0,0][200,200]" clickable="true" enabled="true" class="android.widget.Button"/>
<node text="" content-desc="" resource-id="" bounds="[0,300][50,350]" clickable="true" enabled="true" class="android.widget.ImageButton"/>
<node text="Welcome back" content-desc="Greeting" resource-id="" bounds="[0,400][400,500]" clickable="false" enabled="true" class="android.widget.TextView"/>
</hierarchy>"""

class Selectors(unittest.TestCase):
    def test_text_desc_id_contains_regex(self):
        self.assertEqual(runner.find(XML, text="Home")[:2], (100, 100))
        self.assertIsNotNone(runner.find(XML, desc="Greeting"))
        self.assertIsNotNone(runner.find(XML, resource_id="com.example:id/home"))
        self.assertIsNotNone(runner.find(XML, text="Welcome", contains=True))
        self.assertIsNotNone(runner.find(XML, text=r"Wel.*back", regex=True))
        self.assertIsNone(runner.find(XML, text="Nope"))

class Checks(unittest.TestCase):
    def test_a11y_unlabeled_and_small(self):
        r = checks.a11y(XML)
        types = {i["type"] for i in r["issues"]}
        self.assertIn("clickable_no_label", types)
        self.assertIn("small_touch_target", types)
    def test_visual_diff_and_mask(self):
        with tempfile.TemporaryDirectory() as d:
            a, b, diff = Path(d)/"a.png", Path(d)/"b.png", Path(d)/"diff.png"
            checks.png_write(a, 4, 4, 3, bytes([10,20,30]*16))
            px = bytearray([10,20,30]*16); px[0:3] = b"\xff\xff\xff"
            checks.png_write(b, 4, 4, 3, bytes(px))
            r = checks.visual_diff(a, b, diff_out=diff)
            self.assertEqual(r["changed_px"], 1); self.assertTrue(diff.exists())
            self.assertEqual(checks.visual_diff(a, b, masks=[[0,0,1,1]])["changed_px"], 0)
    def test_redact_scan_counts_only(self):
        with tempfile.TemporaryDirectory() as d:
            Path(d, "log.txt").write_text("token=supersecretvalue123\n")
            hits = checks.redact_scan(d)
            self.assertTrue(hits)
            self.assertNotIn("supersecretvalue123", json.dumps(hits))
    def test_allowlist_refusal_logic(self):
        allow = {"packages": ["com.example.app"], "allow_release": False}
        orig = checks.apk_package
        try:
            checks.apk_package = lambda apk, aapt2: {"package": "com.other", "version": "1", "debuggable": True}
            self.assertFalse(checks.allowlist_check("x.apk", "aapt2", allow)["allowed"])
            checks.apk_package = lambda apk, aapt2: {"package": "com.example.app", "version": "1", "debuggable": False}
            self.assertFalse(checks.allowlist_check("x.apk", "aapt2", allow)["allowed"])
            checks.apk_package = lambda apk, aapt2: {"package": "com.example.app", "version": "1", "debuggable": True}
            self.assertTrue(checks.allowlist_check("x.apk", "aapt2", allow)["allowed"])
        finally:
            checks.apk_package = orig
    def test_examples_have_no_sleep_and_offline_marked(self):
        root = Path(__file__).resolve().parents[1] / "examples"
        for f in root.rglob("*.json"):
            self.assertNotIn('"sleep"', f.read_text(), f.name)
        offline = json.loads((root / "literate" / "10-offline-state.json").read_text())
        self.assertTrue(offline["offline"])
        self.assertEqual(offline["steps"][0]["action"], "assert_offline")
        # Midnight Library redesign, no age gate: the adult-rated
        # spotlight title is visible on Beranda, and scenario 09 must
        # assert it, never its absence.
        scroll = json.loads((root / "literate" / "09-scroll-beranda.json").read_text())
        absent = [s.get("text", "") for s in scroll["steps"] if s["action"] == "assert_absent"]
        self.assertFalse(any("Mushoku" in t for t in absent))
        waited = [" ".join(str(s.get(k, "")) for k in ("text", "desc", "resource_id"))
                  for s in scroll["steps"] if s["action"] in ("wait_for", "assert_text", "tap")]
        # Exact pre-swipe visibility assertion, not a tap/wait mention.
        actions_all = [(s["action"], s.get("text", "")) for s in scroll["steps"]]
        self.assertIn(("assert_text", "Mushoku Tensei (WN)"),
                      actions_all[:actions_all.index(("swipe_up", ""))])
        # Populer Minggu Ini is composed below the fold before any
        # swipe, so scroll proof is the hero button disappearing
        # after it. Koleksi Novel only exists with saved
        # progress/bookshelf state, so a fresh guest run must not
        # anchor on it.
        actions = [(s["action"], s.get("text", "")) for s in scroll["steps"]]
        swipe_at = actions.index(("swipe_up", ""))
        self.assertLess(actions.index(("wait_for", "Baca Sekarang \u2192")), swipe_at)
        self.assertLess(swipe_at, actions.index(("wait_for", "Populer Minggu Ini")))
        self.assertIn("Baca Sekarang \u2192", absent)
        self.assertLess(swipe_at, actions.index(("assert_absent", "Baca Sekarang \u2192")))
        self.assertFalse(any("Koleksi Novel" in t for t in waited))
        # Pre-redesign copy must not creep back into either Literate set.
        for folder in ("literate", "literate-guest"):
            for f in (root / folder).glob("*.json"):
                text = f.read_text()
                for stale in ('"LITERATE"', "Welcome back", "Continue with Google",
                              "Log in", "Novel Pilihan", "Mulai Baca"):
                    self.assertNotIn(stale, text, f"{folder}/{f.name}: {stale}")
        # Guest set: four offline scenarios, no real credentials.
        guest = sorted((root / "literate-guest").glob("*.json"))
        self.assertEqual(len(guest), 4)
        for f in guest:
            self.assertTrue(json.loads(f.read_text())["offline"], f.name)

class Subflows(unittest.TestCase):
    def test_cycle_and_depth(self):
        with tempfile.TemporaryDirectory() as d:
            f = Path(d)/"a.json"; f.write_text('{"name":"a","steps":[]}')
            with self.assertRaises(ValueError):
                runner.load_flow(f, [str(f.resolve())])
            with self.assertRaises(ValueError):
                runner.load_flow(f, ["x", "y", "z"])

class ReviewGuards(unittest.TestCase):
    def test_selector_all_fields_must_match(self):
        self.assertIsNone(runner.find(XML, text="Home", desc="Greeting"))
        self.assertIsNotNone(runner.find(XML, text="Welcome back", desc="Greeting"))
    def test_safe_name(self):
        self.assertEqual(runner.safe_name("01-launch"), "01-launch")
        for bad in ("../x", "a/b", "..", ""):
            with self.assertRaises(ValueError):
                runner.safe_name(bad)
    def test_full_mask_and_alpha(self):
        with tempfile.TemporaryDirectory() as d:
            a, b = Path(d)/"a.png", Path(d)/"b.png"
            checks.png_write(a, 2, 2, 4, bytes([0,0,0,0]*4))
            checks.png_write(b, 2, 2, 4, bytes([0,0,0,255]*4))
            self.assertEqual(checks.visual_diff(a, b)["changed_px"], 4)
            self.assertEqual(checks.visual_diff(a, b, masks=[[0,0,2,2]])["changed_pct"], 100.0)

if __name__ == "__main__":
    unittest.main()
