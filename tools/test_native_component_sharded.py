import json
import tempfile
import unittest
from pathlib import Path
import numpy as np
from PIL import Image

import build_native_component_sharded as bncs
from build_native_face_previews import key as preview_key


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


if __name__ == '__main__':
    unittest.main()
