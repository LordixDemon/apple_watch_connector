#!/usr/bin/env python3
"""Unit tests for Phase 2 watchOS 26.2 rich complication visuals, slot frames, and face descriptions."""

from __future__ import annotations

import json
import struct
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "apple-watch-companion/assets/native_faces"


class TestNativeRichComplications(unittest.TestCase):
    def test_slot_frames_cover_all_46_families_and_waypoint_transform(self) -> None:
        watchos = json.loads((ASSETS / "watchos_26_2.json").read_text())
        photos = json.loads((ASSETS / "photos_26_2.json").read_text())
        sf = json.loads((ASSETS / "complication_slot_frames_26_2.json").read_text())

        self.assertEqual(sf["schema"], 1)
        self.assertEqual(sf["width"], 422)
        self.assertEqual(sf["height"], 514)

        families = sf["families"]
        slot_bearing = [
            t for t in watchos["templates"] + photos["templates"] if t.get("slotFamilies")
        ]
        self.assertEqual(len(slot_bearing), 46)
        for tmpl in slot_bearing:
            fam = tmpl["family"]
            self.assertIn(fam, families, f"Missing slot frames for {fam}")
            entry = families[fam]
            defaults = entry["default"]
            for slot in tmpl["slotFamilies"]:
                self.assertIn(slot, defaults, f"Missing default slot {slot} in {fam}")
                r = defaults[slot]
                self.assertGreater(r["nw"], 0)
                self.assertGreater(r["nh"], 0)
            for field, opts in entry.get("variants", {}).items():
                self.assertTrue(opts, f"Empty variant field {field} in {fam}")
                for opt_val, rects in opts.items():
                    self.assertTrue(rects, f"Empty variant rects for {fam}.{field}={opt_val}")

        # Verify Waypoint center resolved transform matches watchOS 26.2 ground truth (219.55, 329.42, 157.40x157.40)
        wp = families["bundle:com.apple.NTKLeghornFaceBundle"]
        center = wp["default"]["center"]
        self.assertAlmostEqual(center["nx"] * 422, 219.55, delta=0.5)
        self.assertAlmostEqual(center["ny"] * 514, 329.42, delta=0.5)
        self.assertAlmostEqual(center["nw"] * 422, 157.40, delta=0.5)
        self.assertAlmostEqual(center["nh"] * 514, 157.40, delta=0.5)
        self.assertIn("position", wp.get("variants", {}))
        self.assertIn("left", wp["variants"]["position"])

        # Verify Color monogram slot frame
        color = families["type:color rich"]
        self.assertIn("monogram", color["default"])

    def test_builtin_complications_and_webp_artwork_integrity(self) -> None:
        doc = json.loads((ASSETS / "builtin_complications_26_2.json").read_text())
        self.assertEqual(doc["schema"], 1)
        comps = {c["id"]: c for c in doc["complications"]}

        # Compass suite must all be present, pickable, localized, and have corner + circular + XL sprites
        for cid, bid in [
            ("compass.level", "com.apple.NanoCompass.complications.level"),
            ("compass.compass", "com.apple.NanoCompass.complications.compass"),
            ("compass.waypoints", "com.apple.NanoCompass.complications.waypoints"),
            ("compass.elevation", "com.apple.NanoCompass.complications.elevation"),
        ]:
            self.assertIn(cid, comps)
            c = comps[cid]
            self.assertTrue(c["pickerEnabled"])
            self.assertEqual(c["wire"]["bundle identifier"], bid)
            self.assertEqual(
                c["wire"]["bundle app identifier"], "com.apple.NanoCompass.watchkitapp"
            )
            for fk in ("8_0", "8_1", "8_2", "8_3", "10", "11", "12"):
                self.assertIn(fk, c["artwork"], f"{cid} missing artwork key {fk}")

        art_dir = ASSETS / "complication_artwork"
        referenced: set[str] = set()
        for c in doc["complications"]:
            for loc in ("en", "ru", "zh", "ko"):
                self.assertTrue(c["labels"].get(loc), f"{c['id']} missing {loc} label")
                self.assertTrue(
                    c["sectionTitles"].get(loc), f"{c['id']} missing {loc} sectionTitle"
                )
            for leaf in c["artwork"].values():
                referenced.add(leaf)
                p = art_dir / leaf
                self.assertTrue(p.is_file(), f"Missing artwork sprite {leaf}")
                hdr = p.read_bytes()[:12]
                self.assertEqual(hdr[:4], b"RIFF")
                self.assertEqual(hdr[8:12], b"WEBP")

        actual = {p.name for p in art_dir.glob("*.webp")}
        self.assertEqual(actual, referenced, "Orphan or missing complication artwork sprites")

    def test_face_descriptions_cover_all_56_families_in_4_locales(self) -> None:
        watchos = json.loads((ASSETS / "watchos_26_2.json").read_text())
        photos = json.loads((ASSETS / "photos_26_2.json").read_text())
        desc_doc = json.loads((ASSETS / "face_descriptions_26_2.json").read_text())
        self.assertEqual(desc_doc["schema"], 1)
        descs = desc_doc["descriptions"]
        all_fams = [t["family"] for t in watchos["templates"] + photos["templates"]]
        self.assertEqual(len(all_fams), 56)
        for fam in all_fams:
            self.assertIn(fam, descs, f"Missing description for {fam}")
            for loc in ("en", "ru", "zh", "ko"):
                text = descs[fam].get(loc, "")
                self.assertGreater(len(text), 10, f"Empty/short {loc} description for {fam}")
                self.assertNotIn("FACE_GALLERY_", text)
                self.assertNotIn("FACE_STYLE_", text)

    def test_photos_default_preview_png_exists_and_dimensions(self) -> None:
        png = ASSETS / "previews/bundle_com_apple_NTKParmesanFaceBundle.png"
        self.assertTrue(png.is_file(), "Missing Photos default preview PNG")
        data = png.read_bytes()
        self.assertEqual(data[:8], b"\x89PNG\r\n\x1a\n")
        w, h = struct.unpack(">II", data[16:24])
        self.assertEqual((w, h), (422, 514))


if __name__ == "__main__":
    unittest.main()
