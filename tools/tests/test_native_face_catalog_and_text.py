"""Consolidated unit tests for native face complication layouts, edit sections, foundation text, monogram rules, and rich complications."""

from __future__ import annotations

import base64
import gzip
import hashlib
import json
import re
import struct
import unittest
from copy import deepcopy

try:
    from ._support import ROOT
except ImportError:
    from _support import ROOT

from build_native_complication_layouts import build as build_complication_layouts
from build_native_edit_sections import build as build_edit_sections
from build_native_foundation_text import generate as generate_foundation_text
from build_native_monogram_rules import (
    generate as generate_monogram_rules,
    ranges as monogram_ranges,
)

ASSETS = ROOT / "apple-watch-companion/assets/native_faces"


class NativeComplicationLayoutsTest(unittest.TestCase):
    def setUp(self):
        self.profile = {'family': 'fixture', 'slotFamilies': {'top left': [8], 'bottom': [8]},
                        'configuration': {'customization': {'style': 'a'}},
                        'options': {'style': [{'value': 'a'}, {'value': 'b'}]}}
        self.row = {'family': 'fixture', 'order': ['top-left', 'bottom'],
                    'wireKeys': {'top-left': 'top left', 'bottom': 'bottom'},
                    'fixed': [], 'monogram': None, 'constant': [],
                    'labels': {'top-left': 'Top Left', 'bottom': 'RESOURCE_KEY'},
                    'domains': {'style': ['a', 'b']},
                    'rules': {'style': {'a': ['bottom'], 'b': []}},
                    'checked': 2, 'normalized': 0}

    def test_preserves_proven_order_keys_rules_and_localizable_labels(self):
        result = build_complication_layouts({'rows': [self.row]}, [self.profile])['families']['fixture']
        self.assertEqual(result['order'], ['top left', 'bottom'])
        self.assertEqual(result['rules'], {'style': {'a': ['bottom'], 'b': []}})
        self.assertEqual(result['labels'], {'top left': {'en': 'Top Left'}})
        self.row['fixed'] = ['top-left']
        self.row['monogram'] = 'bottom'
        self.assertEqual(build_complication_layouts({'rows': [self.row]}, [self.profile])['families']['fixture']['excluded'], ['top left', 'bottom'])

    def test_unverified_aliases_options_and_duplicate_rows_cannot_ship(self):
        for key, value in [('wireKeys', {'top-left': 'top left', 'bottom': 'top left'}),
                           ('rules', {'style': {'a': [], 'invented': []}}),
                           ('domains', {'style': ['a', 'invented']}),
                           ('constant', ['unknown']), ('checked', 0), ('normalized', 1)]:
            row = {**deepcopy(self.row), key: value}
            with self.subTest(key=key), self.assertRaises(ValueError):
                build_complication_layouts({'rows': [row]}, [self.profile])
        with self.assertRaises(ValueError):
            build_complication_layouts({'rows': [self.row, self.row]}, [self.profile])

    def test_empty_rules_are_compressed_but_the_domain_remains(self):
        self.row['rules'] = {'style': {'a': [], 'b': []}}
        result = build_complication_layouts({'rows': [self.row]}, [self.profile])['families']['fixture']
        self.assertEqual(result['rules'], {})
        self.assertEqual(result['domains'], {'style': ['a', 'b']})

    def test_monogram_requires_native_slot_and_serialization_proof(self):
        self.row['monogram'] = 'bottom'
        evidence = {'faces': [{'family': 'fixture', 'slot': 'bottom',
                              'enabled': {'app': 'monogram'}, 'disabled': None,
                              'configuration': {},
                              'enabledConfiguration': {'complications': {
                                  'top left': {'app': 'date'}, 'bottom': {'app': 'monogram'}}},
                              'disabledConfiguration': {'complications': {
                                  'top left': {'app': 'date'}}}}]}
        result = build_complication_layouts({'rows': [self.row]}, [self.profile], evidence)['families']['fixture']
        self.assertEqual(result['monogram'], {'slot': 'bottom', 'enabled': {'app': 'monogram'}})
        for edit in ('slot', 'disabled', 'enabledConfiguration', 'disabledConfiguration'):
            bad = deepcopy(evidence)
            bad['faces'][0][edit] = ({'complications': {}} if 'Configuration' in edit
                                    else 'invented')
            with self.subTest(edit=edit), self.assertRaises(ValueError):
                build_complication_layouts({'rows': [self.row]}, [self.profile], bad)
        with self.assertRaises(ValueError):
            build_complication_layouts({'rows': [self.row]}, [self.profile], {'faces': []})


class NativeEditSectionsTest(unittest.TestCase):
    def test_native_order_and_tokens_are_preserved(self):
        profiles = [{'family': 'fixture', 'options': {
            'style': [{'value': 'first'}, {'value': 'second'}],
            'color': [{'value': 'red'}, {'value': 'blue'}],
        }}]
        def section(field, values, kind, mode):
            return {'slot': None, 'mode': mode, 'collectionType': kind,
                    'options': [{'customization': {field: value}} for value in values]}
        row = {'family': 'fixture', 'baseline': {}, 'sections': [
            section('color', ['blue', 'red'], 1, 10),
            section('style', ['second', 'first'], 0, 15),
        ]}
        result = build_edit_sections([row], profiles)['families']['fixture']
        self.assertEqual(result['order'], ['color', 'style'])
        self.assertEqual(result['sections'], [{'field': 'style', 'mode': 15,
                         'collectionType': 0, 'values': ['second', 'first']}])
        row['sections'][1]['options'][0]['customization']['style'] = 'invented'
        with self.assertRaises(ValueError):
            build_edit_sections([row], profiles)

    def test_duplicate_options_and_families_are_rejected(self):
        profile = {'family': 'fixture', 'options': {'style': [{'value': 'a'}]}}
        section = {'slot': None, 'mode': 15, 'collectionType': 0,
                   'options': [{'customization': {'style': 'a'}}]}
        row = {'family': 'fixture', 'baseline': {}, 'sections': [section]}
        with self.assertRaises(ValueError):
            build_edit_sections([row, row], [profile])
        section['options'] *= 2
        with self.assertRaises(ValueError):
            build_edit_sections([row], [profile])

    def test_slotted_and_multiple_fields_cannot_be_flattened(self):
        row = {'family': 'fixture', 'baseline': {}, 'sections': [
            {'slot': '0', 'mode': 10, 'collectionType': 1,
             'options': [{'customization': {'color': {'slots': {'0': 'red'}}}}]},
            {'slot': None, 'mode': 15, 'collectionType': 0,
             'options': [{'customization': {'style': 'a', 'detail': 'b'}}]},
        ]}
        self.assertEqual(build_edit_sections([row], [{'family': 'fixture'}])['families']['fixture'],
                         {'order': [], 'sections': []})


class FoundationDataTest(unittest.TestCase):
    def setUp(self):
        self.document = json.loads((ROOT / 'apple-watch-companion/test/fixtures/native_faces/foundation_text.json').read_text())

    def test_exact_generation_and_payload_round_trip(self):
        data, java = generate_foundation_text(self.document)
        expected = (ROOT / 'apple-watch-companion/android/app/src/main/java/dev/applewatchandroid/companion/apple_watch_companion/NativeFoundationTextPayload.java').read_text()
        self.assertEqual(expected, java)
        encoded = ''.join(re.findall(r'"([A-Za-z0-9+/=]+)"', java.split('BASE64_GZIP =', 1)[1]))
        self.assertEqual(data, gzip.decompress(base64.b64decode(encoded)))
        self.assertEqual(33855, len(data))
        self.assertIn(hashlib.sha256(data).hexdigest(), java)

    def test_incomplete_or_different_runtime_is_rejected(self):
        for key, value in [('schema', 1), ('checked', 1112063), ('uppercaseMatches', 1112063),
                           ('runtime', 'Version 26.6'), ('uppercase', []), ('letterRanges', [])]:
            with self.subTest(key=key), self.assertRaises(ValueError):
                generate_foundation_text({**self.document, key: value})

    def test_corrupt_tables_cannot_generate_binary(self):
        changes = [
            ('uppercase', [[0x61, 'a']]),
            ('uppercase', [[0x61, '\ud800']]),
            ('uppercase', [[True, 'B']]),
            ('uppercase', [[0x62, 'B'], [0x61, 'A']]),
            ('letterRanges', [[0xd7ff, 0xe000]]),
            ('nonBaseRanges', [[1, 3], [4, 6]]),
            ('combiningClasses', [[0x301, 0]]),
            ('combiningClasses', [[0x301, 256]]),
            ('greekDecomposition', [[0x1f84, [0x3b1, 0xd800]]]),
        ]
        for key, value in changes:
            with self.subTest(key=key, value=value), self.assertRaises(ValueError):
                generate_foundation_text({**self.document, key: value})


class NativeMonogramRulesTest(unittest.TestCase):
    def setUp(self):
        self.probe = {'version': 1, 'checked': 1112064, 'utf16Limit': 5,
                      'emojiRanges': [[169, 169], [174, 174], [0x1f600, 0x1f601]]}

    def test_native_ranges_generate_both_languages_without_ascii_restriction(self):
        java, dart = generate_monogram_rules(self.probe)
        self.assertIn('169, 169, 174, 174, 128512, 128513,', java)
        self.assertIn('169, 169, 174, 174, 128512, 128513,', dart)
        self.assertIn('text.length() > 5', java)
        self.assertIn('text.length > 5', dart)

    def test_unverified_counts_overlaps_surrogates_and_unbounded_sets_are_rejected(self):
        for key, value in [('version', 2), ('checked', 1112063), ('utf16Limit', 4),
                           ('emojiRanges', [[2, 3], [3, 4]]), ('emojiRanges', [[2, 3], [4, 5]]),
                           ('emojiRanges', [[True, 3]]), ('emojiRanges', [[0xd800, 0xdfff]]),
                           ('emojiRanges', [[0x110000, 0x110000]])]:
            with self.subTest(key=key, value=value), self.assertRaises(ValueError):
                monogram_ranges({**deepcopy(self.probe), key: value})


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
