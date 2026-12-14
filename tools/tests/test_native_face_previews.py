"""Consolidated unit tests for native face preview factoring, manifests, catalogs, staging, replacement, and APK checks."""

from __future__ import annotations

import copy
import hashlib
import json
import tempfile
import unittest
import zipfile
import zlib
from pathlib import Path
from unittest.mock import patch

try:
    from ._support import ensure_tools_on_path
except ImportError:
    from _support import ensure_tools_on_path

ensure_tools_on_path()

from build_native_face_previews import (
    customization,
    key,
    merge_entries,
    read_entries,
    read_requests,
    write_requests,
)
from factor_native_face_previews import decode, header, pack_pixels, partition_pixels
from native_preview_catalog import IMAGE_PREFIX, read_catalog, write_catalog
from native_preview_replacement import FAMILY, POLICY, merge_replacement, validate_replacement
import stage_native_face_previews as staging
from stage_native_face_previews import grouped, inputs
from verify_native_preview_apk import PACKAGED, verify as verify_preview_apk


class NativeFactoringTest(unittest.TestCase):
    def test_partition_refines_aliases_and_preserves_transparent_native_rgb(self):
        import numpy as np
        first = np.array([[[1, 2, 3, 0], [1, 2, 3, 0]],
                          [[9, 8, 7, 255], [1, 2, 3, 0]]], dtype=np.uint8)
        second = first.copy()
        second[0, 1] = [4, 5, 6, 0]
        ids, representatives = partition_pixels([first, second])
        self.assertEqual(len(representatives), 3)
        self.assertEqual(ids[0], ids[3])
        self.assertNotEqual(ids[0], ids[1])
        for original in [first, second]:
            palette = original.reshape(-1, 4)[representatives]
            self.assertEqual(palette[ids].tobytes(), original.tobytes())
        self.assertIsNone(partition_pixels([first, second], max_classes=2))

    def fixture(self):
        pixels = bytes([10, 20, 30, 255, 200, 50, 80, 128, 99, 98, 97, 0, 10, 20, 30, 255])
        plane = header(b'NFPM', 2, 2, 3) + zlib.compress(bytes([0, 0, 1, 0, 2, 0, 0, 0]))
        frame = (header(b'NFPT', 2, 2, 3) + hashlib.sha256(plane).digest()
                 + hashlib.sha256(pixels).digest() + zlib.compress(pixels[:12]))
        return frame, plane, pixels

    def test_reference_format_retains_exact_transparent_native_pixels(self):
        frame, plane, pixels = self.fixture()
        self.assertEqual(decode(frame, plane), (2, 2, pixels))
        with self.assertRaises(ValueError):
            decode(frame[:-1], plane)

    def test_invalid_identity_and_pixel_reference_are_refused(self):
        frame, plane, _ = self.fixture()
        bad = bytearray(frame)
        bad[48] ^= 1
        with self.assertRaises(ValueError):
            decode(bytes(bad), plane)
        with self.assertRaises(ValueError):
            decode(frame, header(b'NFPM', 2, 2, 3) + zlib.compress(b'bad'))

    def test_manifest_merge_requires_index_plane_and_version_two(self):
        frame, plane, _ = self.fixture()
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            files = root / 'configured_previews'
            files.mkdir()
            name = hashlib.sha256(frame).hexdigest() + '.nfp'
            (files / name).write_bytes(frame)
            manifest = {'version': 2, 'locale': 'en_US', 'blankComplications': True,
                        'entries': {'a' * 64: 'assets/native_faces/configured_previews/' + name}}
            source = root / 'configured_previews.json'
            source.write_text(json.dumps(manifest))
            with self.assertRaises(ValueError):
                read_entries(root)
            (files / (hashlib.sha256(plane).hexdigest() + '.nfpm')).write_bytes(plane)
            self.assertEqual(read_entries(root), manifest['entries'])
            manifest['version'] = 1
            source.write_text(json.dumps(manifest))
            with self.assertRaises(ValueError):
                read_entries(root)


class NativePreviewManifestTest(unittest.TestCase):
    def test_paged_requests_cover_more_than_one_native_renderer_batch(self):
        rows = []
        for i in range(10001):
            config = {'face type': 'fixture', 'customization': {'color': str(i)}}
            rows.append({'key': key('type:fixture', customization(config)),
                         'family': 'type:fixture', 'configuration': config})
        with tempfile.TemporaryDirectory() as temporary:
            folder = Path(temporary)
            with self.assertRaises(ValueError):
                write_requests(folder, rows)
            write_requests(folder, rows, 4096)
            self.assertEqual(list(read_requests(folder)), rows)
            manifest = json.loads((folder / 'requests-pages.json').read_text())
            self.assertEqual([r['count'] for r in manifest['pages']], [4096, 4096, 1809])
            write_requests(folder, rows, 4096)
            self.assertEqual(json.loads((folder / 'requests-pages.json').read_text()), manifest)
            # Legacy generation can supersede a prior paged generation safely.
            write_requests(folder, rows[:2])
            self.assertFalse((folder / 'requests-pages.json').exists())
            self.assertEqual(list(read_requests(folder)), rows[:2])

    def test_request_pages_reject_tampering_paths_counts_and_repeated_keys(self):
        config = {'face type': 'fixture'}
        row = {'key': key('type:fixture', {}), 'family': 'type:fixture', 'configuration': config}
        with tempfile.TemporaryDirectory() as temporary:
            folder = Path(temporary)
            write_requests(folder, [row], 1)
            path = folder / 'requests-pages.json'
            original = json.loads(path.read_text())
            for change in ['file', 'count', 'bytes', 'sha256']:
                manifest = json.loads(json.dumps(original))
                manifest['pages'][0][change] = '../outside.json' if change == 'file' else 0
                path.write_text(json.dumps(manifest))
                with self.assertRaises(ValueError):
                    list(read_requests(folder))
            path.write_text(json.dumps({**original, 'count': 2}))
            with self.assertRaises(ValueError):
                list(read_requests(folder))
            path.write_text(json.dumps(original))
            page = folder / original['pages'][0]['file']
            page.write_bytes(page.read_bytes() + b' ')
            with self.assertRaises(ValueError):
                list(read_requests(folder))
            page.unlink()
            write_requests(folder, [row, row], 1)
            with self.assertRaises(ValueError):
                list(read_requests(folder))

    def test_absent_native_customization_has_empty_key_but_malformed_stays_invalid(self):
        config = {'face type': 'solar'}
        self.assertEqual(key('type:solar', customization(config)),
                         key('type:solar', {}))
        self.assertNotIn('customization', config)
        for value in [None, [], 'unknown']:
            with self.assertRaises(ValueError):
                customization({**config, 'customization': value})

    def test_merge_preserves_existing_styles_and_refuses_replacement(self):
        first, second = 'a' * 64, 'b' * 64
        original = {first: 'old.webp'}
        self.assertEqual(merge_entries(original, {second: 'new.webp'}),
                         {first: 'old.webp', second: 'new.webp'})
        self.assertEqual(original, {first: 'old.webp'})
        with self.assertRaises(ValueError):
            merge_entries(original, {first: 'substituted.webp'})
        values = {f'{i:064x}': 'x' for i in range(10000)}
        with self.assertRaises(ValueError):
            merge_entries(values, {f'{10000:064x}': 'x'})
        # More than ten thousand total styles are valid across bounded shards.
        self.assertEqual(len(merge_entries(values, {'ff' + 'a' * 62: 'x'})), 10001)

    def test_manifest_requires_compatible_locale_paths_and_existing_files(self):
        with tempfile.TemporaryDirectory() as temporary:
            assets = Path(temporary)
            folder = assets / 'configured_previews'
            folder.mkdir()
            image = folder / ('b' * 64 + '.webp')
            image.write_bytes(b'fixture file existence only; image pixels checked at promotion')
            manifest = {'version': 1, 'locale': 'en_US', 'blankComplications': True,
                        'entries': {'a' * 64: 'assets/native_faces/configured_previews/' + image.name}}
            source = assets / 'configured_previews.json'
            source.write_text(json.dumps(manifest))
            self.assertEqual(read_entries(assets), manifest['entries'])
            manifest['locale'] = 'ru_UA'
            source.write_text(json.dumps(manifest))
            with self.assertRaises(ValueError):
                read_entries(assets)
            manifest['locale'] = 'en_US'
            manifest['entries']['a' * 64] = '../outside.webp'
            source.write_text(json.dumps(manifest))
            with self.assertRaises(ValueError):
                read_entries(assets)
            manifest['entries']['a' * 64] = 'assets/native_faces/configured_previews/' + image.name
            source.write_text(json.dumps(manifest))
            image.unlink()
            with self.assertRaises(ValueError):
                read_entries(assets)


class NativePreviewApkTest(unittest.TestCase):
    def test_exact_generation_and_refusal_of_stale_content_missing_and_extra_files(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            assets = root / 'assets'
            assets.mkdir()
            for directory in [
                'configured_previews',
                'configured_preview_indexes',
                'component_previews',
                'component_preview_indexes',
                'pigment_swatches',
                'previews',
            ]:
                (assets / directory).mkdir()
            (assets / 'configured_previews.json').write_bytes(b'root')
            (assets / 'component_previews_sharded.json').write_bytes(b'sharded')
            (assets / 'watchos_26_2.json').write_bytes(b'profiles')
            (assets / 'photos_26_2.json').write_bytes(b'photos')
            (assets / 'complication_labels.json').write_bytes(b'labels')
            (assets / 'previews/default.png').write_bytes(b'native default')
            (assets / 'edit_sections_26_2.json').write_bytes(b'editor')
            (assets / 'pigments_26_2.json').write_bytes(b'pigments')
            (assets / 'pigment_swatches/a.png').write_bytes(b'swatch')
            (assets / 'configured_previews/a.nfp').write_bytes(b'frame')
            (assets / 'configured_preview_indexes/a.json').write_bytes(b'index')
            (assets / 'component_previews/a.nfc').write_bytes(b'nfcp')
            (assets / 'component_preview_indexes/a.json').write_bytes(b'cindex')
            base = {PACKAGED + str(path.relative_to(assets)): path.read_bytes()
                    for path in assets.rglob('*') if path.is_file()}
            base['lib/arm64-v8a/libapp.so'] = b'ordinary application'
            apk = root / 'app.apk'

            def write(entries):
                with zipfile.ZipFile(apk, 'w') as archive:
                    for name, data in entries.items():
                        archive.writestr(name, data)

            write(base)
            self.assertEqual(verify_preview_apk(apk, assets)['managedAssetCount'], 13)
            for entries in [
                {**base, PACKAGED + 'configured_previews/a.nfp': b'wrong'},
                {**base, PACKAGED + 'component_previews/a.nfc': b'wrong'},
                {**base, PACKAGED + 'component_previews_sharded.json': b'wrong'},
                {**base, PACKAGED + 'component_preview_indexes/a.json': b'wrong'},
                {**base, PACKAGED + 'edit_sections_26_2.json': b'wrong!'},
                {**base, PACKAGED + 'pigments_26_2.json': b'wrong!!!'},
                {**base, PACKAGED + 'pigment_swatches/a.png': b'wrong!'},
                {**base, PACKAGED + 'previews/default.png': b'wrong default'},
                {**base, PACKAGED + 'watchos_26_2.json': b'wrong profiles'},
                {**base, PACKAGED + 'photos_26_2.json': b'wrong photos'},
                {**base, PACKAGED + 'complication_labels.json': b'wrong labels'},
                {k: v for k, v in base.items() if not k.endswith('default.png')},
                {**base, PACKAGED + 'pigment_swatches/stale.png': b'stale'},
                {k: v for k, v in base.items() if not k.endswith('a.nfp')},
                {**base, PACKAGED + 'configured_previews/stale.webp': b'stale'},
                {**base, PACKAGED + 'component_preview_indexes/stale.json': b'stale'},
                {**base, 'assets/flutter_assets/test/fixtures/native.json': b'fixture'},
                {**base, 'lib/arm64-v8a/libapp.so': b'NATIVE_FACE_PROFILE_DONE'},
            ]:
                write(entries)
                with self.assertRaises(ValueError):
                    verify_preview_apk(apk, assets)
            write({**base, 'lib/arm64-v8a/libapp.so': b'NATIVE_FACE_PROFILE_DONE'})
            self.assertTrue(verify_preview_apk(apk, assets, allow_profile=True)['profileAllowed'])


class NativePreviewCatalogTest(unittest.TestCase):
    def test_sharded_roundtrip_more_than_ten_thousand_entries(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            entries = {f'{i:02x}{j:062x}': IMAGE_PREFIX + 'a' * 64 + '.nfp'
                       for i in range(16) for j in range(1000)}
            written = write_catalog(root, entries)
            self.assertEqual(len(written['shards']), 16)
            self.assertLess((root / 'configured_previews.json').stat().st_size, 4000)
            self.assertEqual(read_catalog(root)[1], entries)
            write_catalog(root, entries)
            self.assertEqual(read_catalog(root)[1], entries)
            self.assertEqual(len(list((root / 'configured_preview_indexes').iterdir())), 16)

    def test_corrupt_shard_and_false_count_are_rejected(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            entry = {'aa' + '0' * 62: IMAGE_PREFIX + 'a' * 64 + '.webp'}
            written = write_catalog(root, entry)
            reference = written['shards']['aa']
            target = root / 'configured_preview_indexes' / Path(reference['asset']).name
            target.write_bytes(target.read_bytes()[:-1])
            with self.assertRaises(ValueError):
                read_catalog(root)
            target.unlink()
            write_catalog(root, entry)
            written['shards']['aa']['count'] = 2
            (root / 'configured_previews.json').write_text(json.dumps(written))
            with self.assertRaises(ValueError):
                read_catalog(root)


class NativeMaskReplacementTest(unittest.TestCase):
    def setUp(self):
        config = {'face type': 'bundle', 'version': 4,
                  'bundle id': 'com.apple.NTKCollieFaceBundle',
                  'customization': {'style': 'unicorn', 'color': 'purple'}}
        self.row = {'key': key(FAMILY, config['customization']),
                    'family': FAMILY, 'configuration': config}
        self.other = key('type:unrelated', {})
        self.old = 'assets/native_faces/configured_previews/' + 'a' * 64 + '.webp'
        self.new = 'assets/native_faces/configured_previews/' + 'b' * 64 + '.webp'
        self.existing = {self.row['key']: self.old, self.other: self.old}
        self.manifest = {'version': 1, 'family': FAMILY, 'maskPolicy': POLICY,
                         'sourceRoot': 'c' * 64, 'entries': {self.row['key']: self.old}}

    def test_ordinary_merge_still_rejects_replacement(self):
        with self.assertRaises(ValueError):
            merge_entries(self.existing, {self.row['key']: self.new})
        expected = validate_replacement(self.manifest, self.existing, [self.row], 'c' * 64)
        changed = merge_replacement(self.existing, {self.row['key']: self.new}, expected)
        self.assertEqual(changed, {self.row['key']: self.new, self.other: self.old})

    def test_stale_reference_source_policy_and_incomplete_coverage_rejected(self):
        for field, value in [('sourceRoot', 'd' * 64), ('maskPolicy', 'unknown'),
                             ('entries', {self.row['key']: self.new}), ('version', True)]:
            manifest = dict(self.manifest, **{field: value})
            with self.subTest(field=field), self.assertRaises(ValueError):
                validate_replacement(manifest, self.existing, [self.row], 'c' * 64)
        for rows in [[], [self.row, self.row]]:
            with self.assertRaises(ValueError):
                validate_replacement(self.manifest, self.existing, rows, 'c' * 64)
        with self.assertRaises(ValueError):
            merge_replacement(self.existing, {self.other: self.new}, self.manifest['entries'])

    def test_wrong_native_family_resources_and_appearance_key_rejected(self):
        for field, value in [('bundle id', 'other'), ('customData', {}),
                             ('resource directory', ''), ('complications', {}),
                             ('customization', {'style': 'ghost'})]:
            row = copy.deepcopy(self.row)
            row['configuration'][field] = value
            with self.subTest(field=field), self.assertRaises(ValueError):
                validate_replacement(self.manifest, self.existing, [row], 'c' * 64)

    def test_real_staging_proves_pixels_preserves_unrelated_and_rejects_tampering(self):
        from PIL import Image
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            assets, requests, target = root / 'assets', root / 'requests', root / 'staged'
            (assets / 'configured_previews').mkdir(parents=True)
            image = Image.new('RGBA', (422, 514), (10, 20, 30, 128))
            image.save(assets / 'configured_previews' / Path(self.old).name, 'WEBP', lossless=True, exact=True)
            old_bytes = (assets / 'configured_previews' / Path(self.old).name).read_bytes()
            write_catalog(assets, self.existing)
            write_requests(requests, [self.row])
            (requests / 'png').mkdir()
            image.putpixel((210, 0), (100, 110, 120, 240))
            image.save(requests / 'png' / (self.row['key'] + '.png'))
            report_path = requests / 'png' / 'requests-report.json'
            report = {'requested': 1, 'rendered': 1, 'rejected': 0,
                      'rejections': [], 'maskPolicy': POLICY}
            report_path.write_text(json.dumps(report))
            manifest = dict(self.manifest, sourceRoot=hashlib.sha256(
                (assets / 'configured_previews.json').read_bytes()).hexdigest())
            path = root / 'replacement.json'
            path.write_text(json.dumps(manifest))
            with patch.object(staging, 'ASSETS', assets):
                staging.stage(requests, target, 1, 'color', path)
                changed = json.loads((target / 'manifest.json').read_text())
                changed['entries'][self.other] = self.new
                (target / 'manifest.json').write_text(json.dumps(changed))
                with self.assertRaises(ValueError):
                    staging.verify(target)
                changed['entries'][self.other] = self.old
                (target / 'manifest.json').write_text(json.dumps(changed))
                report_path.write_text(json.dumps(dict(report, maskPolicy='ordinary-simulator')))
                with self.assertRaises(ValueError):
                    staging.verify(target)
                report_path.write_text(json.dumps(report))
                staging.promote(target)
                _, result = read_catalog(assets)
                self.assertEqual(result[self.other], self.old)
                self.assertNotEqual(result[self.row['key']], self.old)
                self.assertEqual((assets / 'configured_previews' / Path(self.old).name).read_bytes(), old_bytes)


class NativePreviewStagingTest(unittest.TestCase):
    def test_exact_shared_plane_preserves_alpha_and_every_native_channel(self):
        import numpy as np
        first = np.array([[[255, 1, 2, 0], [3, 4, 5, 128]],
                          [[6, 7, 8, 255], [255, 1, 2, 0]]], dtype=np.uint8)
        second = first.copy()
        second[0, 1] = [10, 20, 30, 64]
        before = first.copy()
        plane, frames, classes = pack_pixels([first, second])
        self.assertEqual(classes, 3)
        self.assertEqual(decode(frames[0], plane), (2, 2, first.tobytes()))
        self.assertEqual(decode(frames[1], plane), (2, 2, second.tobytes()))
        self.assertTrue(np.array_equal(first, before))
        self.assertIsNone(pack_pixels([first, second], max_classes=2))

    def test_grouping_keeps_family_and_every_other_native_style_field(self):
        def row(family, color, style):
            return {'family': family, 'configuration': {
                'customization': {'color': color, 'style': style},
                'complications': {'opaque': 'not image grouping data'}}}
        rows = [row('type:a', 'red', 'one'), row('type:a', 'green', 'one'),
                row('type:b', 'red', 'one'), row('type:a', 'red', 'two')]
        groups = grouped(rows, 'color')
        self.assertEqual(sorted(len(v) for v in groups.values()), [1, 1, 2])
        self.assertTrue(all('complications' not in k for k in groups))

    def test_native_input_requires_terminal_report_and_all_accepted_pngs(self):
        config = {'face type': 'fixture'}
        row = {'key': key('type:fixture', {}), 'family': 'type:fixture', 'configuration': config}
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            write_requests(directory, [row], 1)
            page = json.loads((directory / 'requests-pages.json').read_text())['pages'][0]['file']
            png = directory / 'png'
            png.mkdir()
            with self.assertRaises(FileNotFoundError):
                inputs(directory)
            report = png / (Path(page).stem + '-report.json')
            report.write_text(json.dumps({'requested': 1, 'rendered': 1, 'rejected': 0, 'rejections': []}))
            with self.assertRaises(ValueError):
                inputs(directory)
            (png / (row['key'] + '.png')).write_bytes(b'existence only; native pixels verified separately')
            self.assertEqual(inputs(directory), ([row], 0))
            report.write_text(json.dumps({'requested': 1, 'rendered': 0, 'rejected': 1,
                'rejections': [{'key': row['key'], 'reason': 'native-normalization'}]}))
            self.assertEqual(inputs(directory), ([], 1))
            # Rejected leftovers must not be promoted, even if a PNG exists.
            report.write_text(json.dumps({'requested': 1, 'rendered': 0, 'rejected': 1,
                'rejections': [{'key': 'f' * 64, 'reason': 'native-normalization'}]}))
            with self.assertRaises(ValueError):
                inputs(directory)


if __name__ == '__main__':
    unittest.main()
