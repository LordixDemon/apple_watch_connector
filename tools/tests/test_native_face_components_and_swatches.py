"""Consolidated unit tests for native face component programs, sharding, gallery collections, and swatches."""

from __future__ import annotations

import copy
import hashlib
import io
import json
import tempfile
import unittest
from copy import deepcopy
from pathlib import Path

import numpy as np
from PIL import Image

try:
    from ._support import ROOT
except ImportError:
    from _support import ROOT

from build_native_component_program import evaluate, pack
import build_native_component_sharded as bncs
from build_native_face_previews import key as preview_key
from build_native_gallery_collections import (
    build as build_gallery_collections,
    customization as gallery_customization,
)
from build_native_option_swatches import interpolate, tint_colors
from prepare_native_gallery_previews import prepare as prepare_gallery_previews
from prepare_native_swatch_bindings import infer, rgba


class NativeComponentProgramTest(unittest.TestCase):
    def test_half_byte_rounding_does_not_promote_the_adjacent_lower_double(self):
        rows = np.array([[[0, 0, 0, 255, 1, 1, 1]]], dtype=np.uint8)
        colors = {'role': [np.nextafter(.5, 0), .5, np.nextafter(.5, 1), 1]}
        self.assertEqual(evaluate(rows, ['role'], colors).tolist(), [[[0, 1, 1, 255]]])

    def test_basis_rejects_alpha_and_nonlinear_occlusion(self):
        black = np.array([[[10, 20, 30, 128]]], dtype=np.uint8)
        for white in (np.array([[[9, 20, 30, 128]]], dtype=np.uint8),
                      np.array([[[10, 20, 30, 127]]], dtype=np.uint8)):
            with self.assertRaises(ValueError):
                pack({'black': black, 'role': white}, ['role'])


class NativeComponentShardedTest(unittest.TestCase):
    def test_synthetic_two_role_linear_layout_packs_verifies_and_routes_nonlinear_outlier(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            png_dir = root / 'png'
            png_dir.mkdir()
            # Build 12 exact 2-role linear images + 1 nonlinear rainbow outlier (422x514)
            H, W = 514, 422
            base = np.zeros((H, W, 4), dtype=np.uint8)
            base[..., 3] = 255
            # Fixed gray border
            base[:20, :, :3] = 40
            # Role 0: top half rectangle; Role 1: bottom half rectangle
            w0 = np.zeros((H, W, 3), dtype=np.uint8)
            w0[40:200, 40:380, :] = 220
            w1 = np.zeros((H, W, 3), dtype=np.uint8)
            w1[240:440, 40:380, :] = 200

            rows = []
            rng = np.random.default_rng(42)
            for i in range(12):
                c0 = rng.uniform(0.05, 0.95, size=3)
                c1 = rng.uniform(0.05, 0.95, size=3)
                img = base.copy().astype(np.float64)
                img[..., :3] += w0 * c0 + w1 * c1
                arr = np.clip(np.rint(img), 0, 255).astype(np.uint8)
                tok = f'test.color.{i}'
                cust = {'color': tok, 'style': 's1'}
                k = preview_key('type:test', cust)
                Image.fromarray(arr, 'RGBA').save(png_dir / f'{k}.png')
                rows.append({'key': k, 'family': 'type:test', 'configuration': {'face type': 'test', 'customization': cust}})

            # Nonlinear outlier with a distinct alpha mask cannot merge into the opaque NFCP basis!
            out_arr = base.copy()
            out_arr[40:200, 40:380, 3] = 128
            out_arr[40:200, 40:380, :3] = 90
            cust_out = {'color': 'test.rainbow', 'style': 's1'}
            k_out = preview_key('type:test', cust_out)
            Image.fromarray(out_arr, 'RGBA').save(png_dir / f'{k_out}.png')
            rows.append({'key': k_out, 'family': 'type:test', 'configuration': {'face type': 'test', 'customization': cust_out}})

            res = bncs.compile_layout(rows, png_dir, root / 'work')
            # All 12 linear images must pack into 1 NFCP program, and the rainbow outlier must fall back losslessly!
            self.assertEqual(len(res['component_entries']), 12)
            self.assertEqual(len(res['nfcp_programs']), 1)
            self.assertEqual(len(res['configured_entries']), 1)
            self.assertIn(k_out, res['configured_entries'])

            # Test sharded catalog write & strict read roundtrip
            assets = root / 'assets'
            assets.mkdir()
            bncs.write_sharded_component_catalog(assets, res['component_entries'])
            loaded = bncs.read_sharded_component_entries(assets)
            self.assertEqual(loaded, res['component_entries'])
            idx = json.loads((assets / 'component_previews_sharded.json').read_text())
            self.assertEqual(idx['version'], 2)
            self.assertEqual(idx['count'], 12)
            self.assertEqual(idx['fields'], ['color'])

    def test_exact_duplicate_layout_routes_to_single_lossless_webp(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            png_dir = root / 'png'
            png_dir.mkdir()
            arr = np.zeros((514, 422, 4), dtype=np.uint8)
            arr[..., 3] = 255
            arr[100:200, 100:200, :3] = 180
            rows = []
            for i in range(10):
                cust = {'color': f'dup.{i}'}
                k = preview_key('type:dup', cust)
                Image.fromarray(arr, 'RGBA').save(png_dir / f'{k}.png')
                rows.append({'key': k, 'family': 'type:dup', 'configuration': {'face type': 'dup', 'customization': cust}})
            res = bncs.compile_layout(rows, png_dir, root / 'work')
            self.assertEqual(len(res['component_entries']), 0)
            self.assertEqual(len(res['configured_entries']), 10)
            self.assertEqual(len(res['configured_files']), 1)

    def test_simplex_fista_avoids_boundary_deadlock_and_handles_zero_alpha(self):
        rng = np.random.default_rng(7)
        N = 20
        c = rng.uniform(0.0, 1.0, size=(N, 1))
        X = np.hstack([np.ones((N, 1)), c])
        # Pixel 0: bright base B=230 + subtle tint W=20 (A=255) -> previously deadlocked at B=0, W=255!
        # Pixel 1: full tint B=0 + W=255 (A=255)
        # Pixel 2: transparent A=0
        B_true = np.array([230.0, 0.0, 0.0])
        W_true = np.array([20.0, 255.0, 0.0])
        A = np.array([255.0, 255.0, 0.0])
        Y = B_true[None, :] + c * W_true[None, :]
        Wm = bncs.solve_weights_simplex(X, Y, A)
        self.assertAlmostEqual(float(Wm[0, 0]), 230.0, delta=0.5)
        self.assertAlmostEqual(float(Wm[1, 0]), 20.0, delta=0.5)
        self.assertAlmostEqual(float(Wm[0, 1]), 0.0, delta=0.5)
        self.assertAlmostEqual(float(Wm[1, 1]), 255.0, delta=0.5)
        self.assertEqual(float(Wm[0, 2]), 0.0)
        self.assertEqual(float(Wm[1, 2]), 0.0)


class NativeGalleryCollectionsTest(unittest.TestCase):
    def test_nested_native_values_are_preserved_but_paths_identities_and_recipes_are_not_values(self):
        self.assertEqual(gallery_customization({'color': {'slots': {'0': 'light-blue'}}, 'style': 'ghost'}),
                         {'color': {'slots': {'0': 'light-blue'}}, 'style': 'ghost'})
        for value in [None, 2, True, [], {False: 'wrong'}, {'': 'wrong'}, {'style': 'a' * 257}]:
            with self.subTest(value=value), self.assertRaises(ValueError):
                gallery_customization(value)

    def test_factory_projection_never_carries_complication_identity_or_other_source_fields(self):
        face = {'face type': 'bundle', 'bundle id': 'com.apple.Face',
                'customization': {'style': 'native'}, 'complications': {'slot': {'intent': 'SIMULATOR'}},
                'resource directory': '/simulator/photos', 'metrics': {'history': 'private'}}
        capture = {'schema': 1, 'runtime': 'watchOS26.2/23S303',
                   'collections': [{'title': f'Family {i}', 'faces': [deepcopy(face) for _ in range(4 if i else 15)]}
                                   for i in range(53)]}
        result = build_gallery_collections(capture, {'templates': [{'family': 'bundle:com.apple.Face'}]})
        self.assertEqual(sum(len(r['variants']) for r in result['sections']), 223)
        self.assertEqual(result['sections'][0]['variants'][0],
                         {'family': 'bundle:com.apple.Face', 'customization': {'style': 'native'}})
        self.assertNotIn('SIMULATOR', json.dumps(result))
        self.assertNotIn('/simulator', json.dumps(result))
        with self.assertRaises(ValueError):
            build_gallery_collections({**capture, 'collections': capture['collections'][:-1]}, {'templates': []})
        with self.assertRaises(ValueError):
            build_gallery_collections({**capture, 'runtime': 'unverified'}, {'templates': []})

    def test_shipped_capture_retains_factory_counts_and_explicit_unresolved_families(self):
        value = json.loads((ROOT / 'apple-watch-companion/assets/native_faces/gallery_collections_26_2.json').read_text())
        self.assertEqual(value['factoryVariants'], 223)
        self.assertEqual(value['factorySections'], 53)
        self.assertEqual(len(value['sections']), 56)
        self.assertEqual(sum(len(r['variants']) for r in value['sections']), 230)
        self.assertEqual(value['unresolvedFamilies'], {})
        for row in value['sections']:
            self.assertIn('en', row['titles'])
            self.assertIn('ru', row['titles'])
            for variant in row['variants']:
                self.assertEqual(set(variant), {'family', 'customization'})

    def test_snapshot_requests_project_only_native_appearance_and_skip_existing(self):
        variant = {'family': 'type:utility', 'customization': {'color': 'native-blue'}}
        metadata = {'sections': [{'variants': [variant, variant]}]}
        profiles = {'templates': [{'family': 'type:utility', 'requiresResources': False,
                    'configuration': {'face type': 'utility', 'version': 7,
                                      'complications': {'top': 'SIMULATOR'},
                                      'resource directory': '/simulator', 'history': 'private'}}]}
        rows = prepare_gallery_previews(metadata, profiles, {})
        self.assertEqual(len(rows), 1)
        self.assertEqual(rows[0]['configuration'], {'face type': 'utility', 'version': 7,
                                                   'customization': variant['customization']})
        self.assertEqual(prepare_gallery_previews(metadata, profiles, {preview_key('type:utility', variant['customization']): 'verified'}), [])
        with self.assertRaises(ValueError):
            prepare_gallery_previews({'sections': [{'variants': [{**variant, 'intent': 'SIMULATOR'}]}]}, profiles, {})
        profiles['templates'][0]['requiresResources'] = True
        with self.assertRaises(ValueError):
            prepare_gallery_previews(metadata, profiles, {})


class NativeOptionSwatchesTest(unittest.TestCase):
    def setUp(self):
        self.source = 'a' * 64 + '.png'
        self.row = dict(customization=dict(color='blue', style='simple'), mode=11,
                        label='Simple', optionClass='NativeOption', size=[1, 1], scale=1,
                        drawOperations=[dict(image=self.source, operation='rect',
                                             geometry=[0, 0, 1, 1], tint=[1.001, .5, .5, .13])])
        self.proof = dict(axis='color', sources={self.source: dict(role='foreground')})

    def test_preserves_native_extended_color_and_fixed_source_alpha(self):
        colors = tint_colors(self.row, self.proof, self.row)
        self.assertEqual(colors['foreground'].tolist(), [1.001, .5, .5, .13])
        for value in ([0, 0, 0, -1], [0, 0, 0, 1.01], [float('nan'), 0, 0, 1]):
            with self.assertRaises(ValueError):
                rgba(value)

    def test_rejects_changed_native_option_geometry_and_other_custom_fields(self):
        changed = copy.deepcopy(self.row)
        changed['drawOperations'][0]['geometry'][1] = 1
        with self.assertRaises(ValueError):
            tint_colors(changed, self.proof, self.row)
        changed = copy.deepcopy(self.row)
        changed['customization']['dial'] = 'circular'
        with self.assertRaises(ValueError):
            tint_colors(changed, self.proof, self.row)

    def test_native_interpolation_retains_half_byte_precision_and_source_gamut(self):
        stops = np.array([[1.1, 0, 0, 1], [1.001, .5, 0, 1], [.5, 1, 0, 1]])
        np.testing.assert_array_equal(interpolate(stops, 50), stops[1])
        self.assertGreater(interpolate(stops, 25)[0], 1)
        self.assertEqual(interpolate(stops, 75)[1], .75)


class NativeSwatchBindingsTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        output = io.BytesIO()
        Image.new('RGBA', (1, 1), (255, 255, 255, 128)).save(output, 'PNG')
        self.source = output.getvalue()
        self.leaf = hashlib.sha256(self.source).hexdigest() + '.png'
        self.directories = []
        self.captures = []
        for index, color in enumerate(('blue', 'white', 'red')):
            directory = self.root / str(index)
            directory.mkdir()
            (directory / self.leaf).write_bytes(self.source)
            custom = dict(color=color, style='simple')
            capture = dict(family='type:fixture', customization=custom, rows=[dict(
                mode=11, label='Simple', optionClass='NativeOption', size=[1, 1], scale=1,
                customization=custom.copy(), image='11-0.png', drawOperations=[dict(
                    image=self.leaf, operation='rect', geometry=[0, 0, 1, 1],
                    imageSize=[1, 1], imageScale=1, orientation=0,
                    tint=[[0, 0, 1, 1], [1, 1, 1, 1], [1, 0, 0, 1]][index])])])
            self.directories.append(directory)
            self.captures.append(capture)
        self.write()

    def write(self):
        for directory, capture in zip(self.directories, self.captures):
            (directory / 'capture.json').write_text(json.dumps(capture))

    def test_roles_require_independent_contexts_and_complete_option_identity(self):
        bases, proof = infer(self.directories)
        self.assertEqual(len(bases), 2)
        self.assertEqual(set(bases[0]['sources']), {self.leaf})
        self.assertEqual(proof['rows'][0]['customization']['style'], 'simple')
        with self.assertRaises(ValueError):
            infer(self.directories[:2])
        self.captures[2]['rows'][0]['customization']['style'] = 'different'
        self.write()
        with self.assertRaises(ValueError):
            infer(self.directories)

    def test_rejects_geometry_and_source_bytes_changes(self):
        original = copy.deepcopy(self.captures)
        self.captures[1]['rows'][0]['drawOperations'][0]['geometry'][0] = 1
        self.write()
        with self.assertRaises(ValueError):
            infer(self.directories)
        self.captures = original
        self.write()
        (self.directories[1] / self.leaf).write_bytes(b'different')
        with self.assertRaises(ValueError):
            infer(self.directories)

    def test_rejects_declared_scale_without_corresponding_source_pixels(self):
        for capture in self.captures:
            capture['rows'][0]['drawOperations'][0]['imageScale'] = 2
        self.write()
        with self.assertRaises(ValueError):
            infer(self.directories)

    def test_rejects_same_source_with_two_native_tints(self):
        for capture in self.captures:
            call = copy.deepcopy(capture['rows'][0]['drawOperations'][0])
            call['tint'] = [.5, .5, .5, 1]
            capture['rows'][0]['drawOperations'].append(call)
        self.write()
        with self.assertRaises(ValueError):
            infer(self.directories)


if __name__ == '__main__':
    unittest.main()
