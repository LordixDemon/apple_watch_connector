#!/usr/bin/env python3
"""Compile verified watchOS 26.2 face layouts into sharded NFCP v1 + exact lossless fallback.

Architecture:
- Every pixel is verified directly against genuine watchOS 26.2 Simulator PNG renders.
- Layouts with <= 4 unique PNGs (exact SHA-256 duplicates) emit lossless WebP to configured_previews.
- Larger layouts are alpha-grouped and iteratively decomposed into compact NFCP v1 programs
  (1..4 roles, uint16 index plane, zlib table) verified with the exact Dart integer rounding
  formula (maxPremultipliedDelta <= 2, alphaDelta == 0, fixedPixelDelta == 0).
- Shade-capable pigments are additionally verified at 0%, 25%, 50%, 75%, 100% genuine renders;
  passing pigments emit 3-stop continuous shade definitions for live slider previews.
- Any nonlinear/outlier colors (maxDelta > 2) automatically fall back to exact lossless
  NFPT/NFPM or WebP (0/255 error) in configured_previews.
- Publishes sharded component_previews_sharded.json + component_preview_indexes/<sha>.json
  without modifying existing v1 component_previews/catalog.json or existing configured_previews.
"""
import argparse
import copy
import hashlib
import itertools
import json
import re
import shutil
import struct
import subprocess
import sys
import time
import zlib
from concurrent.futures import ThreadPoolExecutor, as_completed
from pathlib import Path

import numpy as np
from PIL import Image

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / 'apple-watch-companion/assets/native_faces'
sys.path.insert(0, str(ROOT / 'tools'))

from build_native_face_previews import key as preview_key
from factor_native_face_previews import decode as decode_nfpt, pack_pixels
from native_preview_catalog import read_catalog, write_catalog

NFCP_MAX_BYTES = 1024 * 1024
NFCP_MAX_CLASSES = 65536
NFCP_MAX_DELTA = 2
CONFIGURED_PREFIX = 'assets/native_faces/configured_previews/'
COMPONENT_INDEX_PREFIX = 'assets/native_faces/component_preview_indexes/'


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def premultiply_rgba(arr: np.ndarray) -> np.ndarray:
    a = arr.astype(np.float64)
    a[..., :3] = np.rint(a[..., :3] * a[..., 3:4] / 255.0)
    return a.astype(np.uint8)


def pack_nfcp_rows(rows: np.ndarray, roles_n: int) -> tuple[bytes, int]:
    """Pack premultiplied (H, W, 4 + 3*R) uint8 rows into verified NFCP v1 bytes."""
    height, width, stride = rows.shape
    if stride != 4 + 3 * roles_n or not (1 <= roles_n <= 4):
        raise ValueError('Invalid NFCP row stride')
    alpha = rows[..., 3:4].astype(np.int16)
    max_rgb = rows[..., :3].astype(np.int16)
    for k in range(roles_n):
        max_rgb = max_rgb + rows[..., 4 + k * 3:7 + k * 3].astype(np.int16)
    if np.any(max_rgb > alpha):
        raise ValueError('NFCP premultiplied alpha invariant violated')
    table, indices = np.unique(rows.reshape(-1, stride), axis=0, return_inverse=True)
    if not (1 <= len(table) <= NFCP_MAX_CLASSES):
        raise ValueError(f'NFCP class count out of bounds: {len(table)}')
    plane = zlib.compress(indices.astype('<u2').tobytes(), 9)
    colors = zlib.compress(table.tobytes(), 9)
    header = struct.pack(
        '<4sBBHHHIII', b'NFCP', 1, roles_n, 0, width, height,
        len(table), len(plane), len(colors),
    )
    encoded = header + plane + colors
    if len(encoded) > NFCP_MAX_BYTES:
        raise ValueError(f'NFCP encoded size exceeded: {len(encoded)}')
    return encoded, len(table)


class NfcpDecoder:
    """Strict independent verifier mirroring Dart NativeComponentPreviewCodec.decode()."""

    def __init__(self, data: bytes, expected_digest: str):
        if len(data) <= 24 or len(data) > NFCP_MAX_BYTES or sha256_bytes(data) != expected_digest:
            raise ValueError('NFCP digest/length mismatch')
        magic, ver, roles, reserved, width, height, classes, plane_len, table_len = struct.unpack(
            '<4sBBHHHIII', data[:24]
        )
        if (magic != b'NFCP' or ver != 1 or not (1 <= roles <= 4) or reserved != 0
                or not (1 <= width <= 1024 and 1 <= height <= 1024 and width * height <= 512 * 1024)
                or not (1 <= classes <= NFCP_MAX_CLASSES)
                or 24 + plane_len + table_len != len(data)):
            raise ValueError('Invalid NFCP header')
        plane = zlib.decompress(data[24:24 + plane_len])
        table = zlib.decompress(data[24 + plane_len:])
        stride = 4 + roles * 3
        if len(plane) != width * height * 2 or len(table) != classes * stride:
            raise ValueError('NFCP decompressed size mismatch')
        t_arr = np.frombuffer(table, dtype=np.uint8).reshape(classes, stride)
        t_alpha = t_arr[:, 3:4].astype(np.int16)
        t_max = t_arr[:, :3].astype(np.int16)
        for k in range(roles):
            t_max = t_max + t_arr[:, 4 + k * 3:7 + k * 3].astype(np.int16)
        if np.any(t_max > t_alpha):
            raise ValueError('NFCP table exceeds premultiplied alpha')
        idx = np.frombuffer(plane, dtype='<u2')
        if idx.max() >= classes:
            raise ValueError('NFCP index out of bounds')
        self.roles = roles
        self.width = width
        self.height = height
        self.t_arr = t_arr
        self.idx = idx

    def decode(self, colors_flat: list[float]) -> np.ndarray:
        if (len(colors_flat) != self.roles * 3
                or any((not np.isfinite(v)) or v < 0.0 or v > 1.0 for v in colors_flat)):
            raise ValueError('Invalid NFCP colors')
        pal = np.zeros((len(self.t_arr), 4), dtype=np.uint8)
        pal[:, 3] = self.t_arr[:, 3]
        val = self.t_arr[:, :3].astype(np.float64)
        for k in range(self.roles):
            c = np.array(colors_flat[k * 3:(k + 1) * 3], dtype=np.float64)
            val += self.t_arr[:, 4 + k * 3:7 + k * 3] * c
        lower = np.floor(val)
        rounded = lower + (val - lower >= 0.5)
        pal[:, :3] = np.minimum(rounded, self.t_arr[:, 3:4]).astype(np.uint8)
        return pal[self.idx].reshape(self.height, self.width, 4)


def decode_nfcp_bytes(data: bytes, expected_digest: str, colors_flat: list[float]) -> np.ndarray:
    return NfcpDecoder(data, expected_digest).decode(colors_flat)


def round_vec(vec: np.ndarray) -> list[float]:
    return [float(np.clip(round(float(x), 5), 0.0, 1.0)) for x in vec.reshape(-1)]


def project_capped_simplex(V: np.ndarray, A: np.ndarray) -> np.ndarray:
    """Exact Euclidean projection of each column of V (K, M) onto {w >= 0, sum(w) <= A}."""
    W = np.maximum(V, 0.0)
    zero_a = A <= 0
    if np.any(zero_a):
        W[:, zero_a] = 0.0
    s = W.sum(axis=0)
    over = (s > A) & (~zero_a)
    if not np.any(over):
        return W
    # Duchi et al. (2008) exact projection onto {w >= 0, sum(w) = A} for active columns
    Vo = V[:, over]
    Ao = A[over]
    K = Vo.shape[0]
    U = np.sort(Vo, axis=0)[::-1]
    cssv = np.cumsum(U, axis=0) - Ao[None, :]
    ind = np.arange(1, K + 1, dtype=np.float64)[:, None]
    cond = (U - cssv / ind) > 0.0
    rho = np.maximum(np.sum(cond, axis=0) - 1, 0)
    theta = cssv[rho, np.arange(Vo.shape[1])] / (rho + 1.0)
    W[:, over] = np.maximum(Vo - theta[None, :], 0.0)
    return W


def solve_weights_simplex(X: np.ndarray, Y_ch: np.ndarray, A: np.ndarray, iters: int = 40) -> np.ndarray:
    """Exact vectorized Simplex-FISTA NNLS: min ||X W - Y||^2 s.t. W >= 0, sum_k W <= A."""
    K = X.shape[1]
    M = Y_ch.shape[1]
    XtX = X.T @ X
    XtY = X.T @ Y_ch
    L = float(np.linalg.eigvalsh(XtX)[-1])
    if L < 1e-12:
        return np.zeros((K, M), dtype=np.float64)
    step = 1.0 / L
    try:
        W0 = np.linalg.lstsq(X, Y_ch, rcond=None)[0]
        W = project_capped_simplex(W0, A)
    except np.linalg.LinAlgError:
        W = np.zeros((K, M), dtype=np.float64)
    Z = W.copy()
    t = 1.0
    for _ in range(iters):
        grad = XtX @ Z - XtY
        W_next = project_capped_simplex(Z - step * grad, A)
        t_next = 0.5 * (1.0 + np.sqrt(1.0 + 4.0 * t * t))
        Z = W_next + ((t - 1.0) / t_next) * (W_next - W)
        W = W_next
        t = t_next
    return W


def solve_colors_batch(Bq: np.ndarray, Wq: np.ndarray, Y: np.ndarray, iters: int = 25) -> np.ndarray:
    """Solve C in [0,1]^(N, R, 3) for ALL N images simultaneously against fixed Bq (M,3), Wq (R,M,3)."""
    N = Y.shape[0]
    R = Wq.shape[0]
    C = np.zeros((N, R, 3), dtype=np.float64)
    for ch in range(3):
        A_mat = Wq[:, :, ch].T  # (M, R)
        rhs = (Y[:, :, ch] - Bq[None, :, ch]).T  # (M, N)
        AtA = A_mat.T @ A_mat  # (R, R)
        AtB = A_mat.T @ rhs  # (R, N)
        Cch = np.zeros((R, N), dtype=np.float64)
        for _ in range(iters):
            for k in range(R):
                den = AtA[k, k]
                if den < 1e-12:
                    Cch[k] = 0.0
                    continue
                r = AtB[k] - AtA[k] @ Cch + den * Cch[k]
                Cch[k] = np.clip(r / den, 0.0, 1.0)
        C[:, :, ch] = Cch.T
    return np.clip(np.rint(C * 1e5) / 1e5, 0.0, 1.0)


def eval_batch_errors(Bq: np.ndarray, Wq: np.ndarray, A: np.ndarray, Y: np.ndarray, C: np.ndarray) -> np.ndarray:
    """Vectorized Dart-exact max error across all N images on changing pixels only."""
    # Bq: (M, 3), Wq: (R, M, 3), A: (M,), Y: (N, M, 3), C: (N, R, 3)
    N = Y.shape[0]
    errs = np.zeros(N, dtype=np.int16)
    for i in range(N):
        out = Bq.astype(np.float64).copy()
        for k in range(Wq.shape[0]):
            out += Wq[k] * C[i, k]
        lower = np.floor(out)
        rounded = lower + (out - lower >= 0.5)
        pred = np.minimum(rounded, A[:, None]).astype(np.int16)
        errs[i] = int(np.abs(Y[i].astype(np.int16) - pred).max())
    return errs


def quantize_simplex(B: np.ndarray, W: np.ndarray, A: np.ndarray) -> tuple[np.ndarray, np.ndarray]:
    """Quantize B (M,3) and W (R,M,3) to uint8 while strictly preserving Bq + sum Wq <= A."""
    R = W.shape[0]
    Bq = np.floor(B + 0.5)
    Wq = np.floor(W + 0.5)
    for ch in range(3):
        tot = Bq[:, ch] + Wq[:, :, ch].sum(0)
        for pi in np.where(tot > A)[0]:
            ex = int(tot[pi] - A[pi])
            vals = [Bq[pi, ch]] + [Wq[k, pi, ch] for k in range(R)]
            while ex > 0:
                j = int(np.argmax(vals))
                d = min(ex, int(vals[j]))
                vals[j] -= d
                ex -= d
            Bq[pi, ch] = vals[0]
            for k in range(R):
                Wq[k, pi, ch] = vals[k + 1]
    return Bq.astype(np.uint8), Wq.astype(np.uint8)


def fit_basis_cluster(pm_stack: np.ndarray, roles_target: int):
    """Fast subsampled-C + full-pixel-W NFCP v1 basis solver."""
    N, H, W_img, _ = pm_stack.shape
    alpha0 = pm_stack[0, ..., 3]
    changed = (pm_stack.max(0) != pm_stack.min(0)).any(2)
    M = int(changed.sum())
    if M == 0:
        return None
    Y = pm_stack[:, changed, :3].astype(np.float64)  # (N, M, 3)
    A = alpha0[changed].astype(np.float64)

    # Subsample up to 2,500 diverse changing pixels to learn C super fast (50x speedup!)
    if M > 2500:
        step = max(1, M // 2500)
        sub_idx = np.arange(0, M, step)[:2500]
    else:
        sub_idx = np.arange(M)
    Ys = Y[:, sub_idx, :]
    As = A[sub_idx]

    # Normalized-SPA pixel selection on range-shifted trajectories (on subsample)
    Y0 = Ys - Ys.min(0)[None]
    F0 = Y0.transpose(0, 2, 1).reshape(N * 3, len(sub_idx))
    norms = np.linalg.norm(F0, axis=0)
    max_norm = float(norms.max())
    if max_norm < 1e-6:
        return None
    valid = norms > (0.12 * max_norm)
    Fn = np.zeros_like(F0)
    Fn[:, valid] = F0[:, valid] / norms[valid]
    Residual = Fn.copy()
    chosen = []
    for _ in range(roles_target):
        rn = np.linalg.norm(Residual, axis=0)
        idx = int(np.argmax(rn))
        if rn[idx] < 1e-3:
            break
        chosen.append(idx)
        v = Residual[:, idx]
        v = v / (np.linalg.norm(v) + 1e-12)
        Residual = Residual - np.outer(v, v @ Residual)
    R_eff = len(chosen)
    if R_eff == 0:
        return None

    C = np.zeros((N, R_eff, 3), dtype=np.float64)
    for k, p_idx in enumerate(chosen):
        for ch in range(3):
            col = Ys[:, p_idx, ch]
            lo, hi = col.min(), col.max()
            C[:, k, ch] = (col - lo) / (hi - lo) if (hi - lo) > 1e-3 else 0.0

    # Stage 1: Alternating coordinate-descent NNLS on the 2,500-pixel subsample (takes ~5ms!)
    for _it in range(6):
        Bs = np.zeros((len(sub_idx), 3), dtype=np.float64)
        Ws = np.zeros((R_eff, len(sub_idx), 3), dtype=np.float64)
        for ch in range(3):
            X = np.ones((N, 1 + R_eff), dtype=np.float64)
            X[:, 1:] = C[:, :, ch]
            Wm = solve_weights_simplex(X, Ys[:, :, ch], As, iters=35)
            Bs[:, ch] = Wm[0]
            Ws[:, :, ch] = Wm[1:]
        C = solve_colors_batch(Bs, Ws, Ys, iters=25)

    # Stage 2: One single full-resolution NNLS pass to solve B, W on ALL M pixels!
    B = np.zeros((M, 3), dtype=np.float64)
    W = np.zeros((R_eff, M, 3), dtype=np.float64)
    for ch in range(3):
        X = np.ones((N, 1 + R_eff), dtype=np.float64)
        X[:, 1:] = C[:, :, ch]
        Wm = solve_weights_simplex(X, Y[:, :, ch], A, iters=40)
        B[:, ch] = Wm[0]
        W[:, :, ch] = Wm[1:]

    Bq, Wq = quantize_simplex(B, W, A)
    # Re-solve exact C vectors on ALL M quantized pixels!
    C = solve_colors_batch(Bq.astype(np.float64), Wq.astype(np.float64), Y, iters=25)
    errs = eval_batch_errors(Bq, Wq, A, Y, C)

    rows = np.zeros((H, W_img, 4 + 3 * R_eff), dtype=np.uint8)
    rows[..., :4] = pm_stack[0]
    rows[changed, :3] = Bq
    for k in range(R_eff):
        rows[changed, 4 + k * 3:7 + k * 3] = Wq[k]
    return R_eff, rows, changed, Bq, Wq, C, [int(e) for e in errs]


def fit_best_nfcp_cluster(pm_images: list[np.ndarray], min_accept: int = 8):
    """Find best single NFCP v1 program covering the largest verified subset of pm_images."""
    N = len(pm_images)
    if N < min_accept:
        return None
    stack = np.stack(pm_images, axis=0)
    alpha0 = stack[0, ..., 3]
    best = None

    for R in (1, 2, 3, 4):
        res = fit_basis_cluster(stack, R)
        if res is None:
            continue
        R_eff, rows, changed, Bq, Wq, C, errs = res
        accepted_idxs = [i for i, e in enumerate(errs) if e <= NFCP_MAX_DELTA]
        # Outlier trim & inlier refit once if outliers polluted the basis
        if len(accepted_idxs) < N and N >= min_accept + 2:
            med = float(np.median(errs))
            thresh = max(med * 2.0, 12.0)
            keep = [i for i, e in enumerate(errs) if e <= thresh]
            if min_accept <= len(keep) < N:
                res2 = fit_basis_cluster(stack[keep], R)
                if res2 is not None:
                    R2, rows2, changed2, Bq2, Wq2, _, _ = res2
                    # Re-evaluate ALL N images against cleaner inlier basis!
                    # Check fixed pixels (outside changed2) too!
                    Y_all2 = stack[:, changed2, :3].astype(np.float64)
                    A2 = alpha0[changed2].astype(np.float64)
                    C2 = solve_colors_batch(Bq2.astype(np.float64), Wq2.astype(np.float64), Y_all2, iters=25)
                    errs2 = eval_batch_errors(Bq2, Wq2, A2, Y_all2, C2)
                    fixed2 = ~changed2
                    if np.any(fixed2):
                        base_fixed = rows2[fixed2, :4]
                        for i in range(N):
                            if errs2[i] <= NFCP_MAX_DELTA and not np.array_equal(stack[i][fixed2, :4], base_fixed):
                                errs2[i] = 255
                    acc2 = [i for i, e in enumerate(errs2) if e <= NFCP_MAX_DELTA]
                    if len(acc2) > len(accepted_idxs):
                        R_eff, rows, changed, Bq, Wq, C, errs = R2, rows2, changed2, Bq2, Wq2, C2, [int(e) for e in errs2]
                        accepted_idxs = acc2

        if len(accepted_idxs) < min_accept:
            continue
        try:
            encoded, classes = pack_nfcp_rows(rows, R_eff)
        except ValueError:
            continue
        if len(encoded) > len(accepted_idxs) * 16 * 1024:
            continue
        score = (len(accepted_idxs), -len(encoded))
        if best is None or score > best[0]:
            best = (score, {
                'roles': R_eff,
                'rows': rows,
                'changed': changed,
                'Bq': Bq,
                'Wq': Wq,
                'encoded': encoded,
                'digest': sha256_bytes(encoded),
                'classes': classes,
                'accepted_idxs': accepted_idxs,
                'colors': {i: round_vec(C[i]) for i in accepted_idxs},
                'max_err': max(errs[i] for i in accepted_idxs),
            })
        if len(accepted_idxs) >= max(N - 2, int(N * 0.96)):
            break
    return best[1] if best is not None else None


def encode_lossless_webp(png_path: Path, out_path: Path, expected_rgba: bytes):
    if not out_path.exists():
        subprocess.run(
            ['cwebp', '-quiet', '-lossless', '-exact', '-m', '4', str(png_path), '-o', str(out_path)],
            check=True,
        )
    with Image.open(out_path) as im:
        if im.size != (422, 514) or im.convert('RGBA').tobytes() != expected_rgba:
            raise ValueError('Lossless WebP verification failed')


def compile_layout(
    layout_rows: list[dict],
    png_dir: Path,
    work_dir: Path,
    shade_map: dict[str, list[dict]] | None = None,
    shade_png_dir: Path | None = None,
    max_clusters: int = 3,
) -> dict:
    work_dir.mkdir(parents=True, exist_ok=True)
    unique_pngs: dict[str, Path] = {}
    unique_raw: dict[str, np.ndarray] = {}
    unique_pm: dict[str, np.ndarray] = {}
    sha_to_rows: dict[str, list[dict]] = {}

    for row in layout_rows:
        k = row['key']
        p = png_dir / f'{k}.png'
        if not p.is_file():
            raise ValueError(f'Missing rendered PNG for key {k}')
        sha = sha256_bytes(p.read_bytes())
        sha_to_rows.setdefault(sha, []).append(row)
        if sha not in unique_pngs:
            with Image.open(p) as im:
                if im.size != (422, 514):
                    raise ValueError(f'Unexpected PNG dimensions {im.size}')
                arr = np.array(im.convert('RGBA'))
            unique_pngs[sha] = p
            unique_raw[sha] = arr
            unique_pm[sha] = premultiply_rgba(arr)

    nfcp_programs: dict[str, str] = {}
    component_entries: dict[str, dict] = {}
    configured_files: dict[str, str] = {}
    configured_entries: dict[str, str] = {}
    assigned_shas: set[str] = set()

    if len(unique_pngs) > 4:
        alpha_groups: dict[str, list[str]] = {}
        for sha, pm in unique_pm.items():
            ah = sha256_bytes(pm[..., 3].tobytes())
            alpha_groups.setdefault(ah, []).append(sha)

        for _ah, shas in alpha_groups.items():
            remaining = list(shas)
            for _cluster_idx in range(max_clusters):
                if len(remaining) < 8:
                    break
                pm_list = [unique_pm[s] for s in remaining]
                fit = fit_best_nfcp_cluster(pm_list, min_accept=8)
                if fit is None:
                    break
                digest = fit['digest']
                leaf = f'{digest}.nfc'
                nfc_path = work_dir / leaf
                if not nfc_path.exists():
                    nfc_path.write_bytes(fit['encoded'])
                nfcp_programs[leaf] = str(nfc_path)
                decoder = NfcpDecoder(fit['encoded'], digest)
                changed = fit['changed']
                fixed_mask = ~changed
                base_fixed = fit['rows'][fixed_mask, :4] if np.any(fixed_mask) else None
                Bq_f = fit['Bq'].astype(np.float64)
                Wq_f = fit['Wq'].astype(np.float64)
                A_ch = fit['rows'][changed, 3].astype(np.float64)

                next_remaining = []
                accepted_set = set(fit['accepted_idxs'])
                for idx, sha in enumerate(remaining):
                    if idx not in accepted_set:
                        next_remaining.append(sha)
                        continue
                    c_flat = fit['colors'][idx]
                    decoded = decoder.decode(c_flat)
                    diff = np.abs(unique_pm[sha].astype(np.int16) - decoded.astype(np.int16))
                    if int(diff.max()) > NFCP_MAX_DELTA or int(diff[..., 3].max()) != 0:
                        raise ValueError(f'Independent NFCP verification failed for {sha}')
                    if base_fixed is not None and int(diff[fixed_mask].max()) != 0:
                        raise ValueError(f'Independent NFCP fixed-pixel check failed for {sha}')
                    assigned_shas.add(sha)

                    for row in sha_to_rows[sha]:
                        custom = row['configuration'].get('customization', {})
                        token = custom.get('color')
                        if not isinstance(token, str) or not token:
                            continue
                        base = token.split(':')[0]
                        ident = preview_key(row['family'], {**custom, 'color': base})
                        entry = {
                            'f': 'color',
                            'b': base,
                            'a': leaf,
                            'r': fit['roles'],
                            'c': c_flat,
                        }
                        if shade_map and shade_png_dir and ident in shade_map:
                            shade_rows = shade_map[ident]
                            spms = []
                            pcts = []
                            ok_shade = True
                            for srow in shade_rows:
                                spath = shade_png_dir / f'{srow["key"]}.png'
                                if not spath.is_file():
                                    ok_shade = False
                                    break
                                with Image.open(spath) as sim:
                                    spm = premultiply_rgba(np.array(sim.convert('RGBA')))
                                if not np.array_equal(spm[..., 3], fit['rows'][..., 3]):
                                    ok_shade = False
                                    break
                                if base_fixed is not None and not np.array_equal(spm[fixed_mask, :4], base_fixed):
                                    ok_shade = False
                                    break
                                spms.append(spm)
                                pcts.append(srow['percent'])
                            if ok_shade and {0, 25, 50, 75, 100} <= set(pcts):
                                sstack = np.stack(spms, axis=0)
                                sY = sstack[:, changed, :3].astype(np.float64)
                                sC = solve_colors_batch(Bq_f, Wq_f, sY, iters=25)
                                sErrs = eval_batch_errors(fit['Bq'], fit['Wq'], A_ch, sY, sC)
                                if int(sErrs.max()) <= NFCP_MAX_DELTA:
                                    by_pct = {p: (sC[j], spms[j]) for j, p in enumerate(pcts)}
                                    s0 = by_pct[0][0]
                                    s50 = by_pct[50][0]
                                    s100 = by_pct[100][0]
                                    stops_ok = True
                                    overrides = {}
                                    for pct, (sc_exact, spm) in by_pct.items():
                                        if pct <= 50:
                                            t = pct / 50.0
                                            interp = s0 + (s50 - s0) * t
                                        else:
                                            t = (pct - 50) / 50.0
                                            interp = s50 + (s100 - s50) * t
                                        ic = round_vec(interp)
                                        dec_i = decoder.decode(ic)
                                        d_i = np.abs(spm.astype(np.int16) - dec_i.astype(np.int16))
                                        if int(d_i.max()) <= NFCP_MAX_DELTA and int(d_i[..., 3].max()) == 0:
                                            continue
                                        if pct in (0, 100):
                                            overrides[str(pct)] = round_vec(sc_exact)
                                        else:
                                            stops_ok = False
                                            break
                                    if stops_ok:
                                        entry = {
                                            'f': 'color',
                                            'b': base,
                                            'a': leaf,
                                            'r': fit['roles'],
                                            's': [
                                                [
                                                    [float(s0[k, c]) for c in range(3)],
                                                    [float(s50[k, c]) for c in range(3)],
                                                    [float(s100[k, c]) for c in range(3)],
                                                ]
                                                for k in range(fit['roles'])
                                            ],
                                        }
                                        if overrides:
                                            entry['p'] = overrides
                        component_entries[ident] = entry
                remaining = next_remaining

    residual_shas = sorted(s for s in unique_pngs if s not in assigned_shas)
    if residual_shas:
        webps = {}
        arrays = []
        for sha in residual_shas:
            arr = unique_raw[sha]
            arrays.append(arr)
            existing_webp = ASSETS / 'configured_previews' / f'{sha}.webp'
            wp = existing_webp if existing_webp.exists() else work_dir / f'{sha}.webp'
            encode_lossless_webp(unique_pngs[sha], wp, arr.tobytes())
            webps[sha] = wp
        webp_total = sum(p.stat().st_size for p in webps.values())
        packed = pack_pixels(arrays) if len(residual_shas) >= 8 else None
        indexed_total = (len(packed[0]) + sum(len(f) for f in packed[1])) if packed else None
        use_nfpt = packed is not None and indexed_total < webp_total * 0.85
        if use_nfpt:
            plane, frames, _ = packed
            plane_leaf = sha256_bytes(plane) + '.nfpm'
            plane_path = work_dir / plane_leaf
            plane_path.write_bytes(plane)
            configured_files[plane_leaf] = str(plane_path)
            for sha, frame in zip(residual_shas, frames):
                w_d, h_d, raw_d = decode_nfpt(frame, plane)
                if (w_d, h_d) != (422, 514) or raw_d != unique_raw[sha].tobytes():
                    raise ValueError('Exact NFPT roundtrip verification failed')
                f_leaf = sha256_bytes(frame) + '.nfp'
                f_path = work_dir / f_leaf
                f_path.write_bytes(frame)
                configured_files[f_leaf] = str(f_path)
                for row in sha_to_rows[sha]:
                    configured_entries[row['key']] = CONFIGURED_PREFIX + f_leaf
        else:
            for sha, wp in webps.items():
                leaf = wp.name
                configured_files[leaf] = str(wp)
                for row in sha_to_rows[sha]:
                    configured_entries[row['key']] = CONFIGURED_PREFIX + leaf

    nfcp_bytes = sum(Path(p).stat().st_size for p in nfcp_programs.values())
    cfg_bytes = sum(Path(p).stat().st_size for p in configured_files.values())
    shade_count = sum(1 for e in component_entries.values() if 's' in e)
    return {
        'nfcp_programs': nfcp_programs,
        'component_entries': component_entries,
        'configured_files': configured_files,
        'configured_entries': configured_entries,
        'stats': {
            'total_keys': len(layout_rows),
            'unique_pngs': len(unique_pngs),
            'nfcp_keys': len(component_entries),
            'nfcp_shade_keys': shade_count,
            'nfcp_programs': len(nfcp_programs),
            'nfcp_bytes': nfcp_bytes,
            'configured_keys': len(configured_entries),
            'configured_files': len(configured_files),
            'configured_bytes': cfg_bytes,
        },
    }


def read_sharded_component_entries(assets: Path) -> dict[str, dict]:
    index_path = assets / 'component_previews_sharded.json'
    if not index_path.is_file():
        return {}
    index = json.loads(index_path.read_text())
    out = {}
    for prefix, ref in index.get('shards', {}).items():
        shard_path = assets / 'component_preview_indexes' / Path(ref['asset']).name
        raw = shard_path.read_bytes()
        if len(raw) != ref['bytes'] or sha256_bytes(raw) != Path(ref['asset']).stem:
            raise ValueError(f'Corrupt existing component shard {prefix}')
        doc = json.loads(raw)
        asset_list = doc['assets']
        for k, entry in doc['entries'].items():
            e = dict(entry)
            e['a'] = asset_list[e['a']]
            out[k] = e
    return out


def write_sharded_component_catalog(assets: Path, entries: dict[str, dict]):
    idx_dir = assets / 'component_preview_indexes'
    idx_dir.mkdir(parents=True, exist_ok=True)
    grouped: dict[str, dict[str, dict]] = {}
    fields = set()
    for k, entry in sorted(entries.items()):
        if not re.fullmatch(r'[a-f0-9]{64}', k):
            raise ValueError(f'Invalid component identity key: {k}')
        fields.add(entry['f'])
        grouped.setdefault(k[:2], {})[k] = entry

    shards = {}
    keep_files = set()
    for prefix, bucket in sorted(grouped.items()):
        asset_list = sorted({e['a'] for e in bucket.values()})
        asset_idx = {a: i for i, a in enumerate(asset_list)}
        compact = {}
        for k, e in sorted(bucket.items()):
            compact[k] = {**e, 'a': asset_idx[e['a']]}
        doc = {'version': 2, 'prefix': prefix, 'assets': asset_list, 'entries': compact}
        raw = (json.dumps(doc, ensure_ascii=False, sort_keys=True, separators=(',', ':')) + '\n').encode()
        if len(raw) > 2 * 1024 * 1024:
            raise ValueError(f'Component shard {prefix} exceeds 2 MiB budget')
        leaf = sha256_bytes(raw) + '.json'
        keep_files.add(leaf)
        target = idx_dir / leaf
        if target.exists():
            if target.read_bytes() != raw:
                raise ValueError(f'Component shard collision: {leaf}')
        else:
            target.write_bytes(raw)
        shards[prefix] = {
            'asset': COMPONENT_INDEX_PREFIX + leaf,
            'count': len(compact),
            'bytes': len(raw),
        }

    for stale in idx_dir.iterdir():
        if stale.suffix == '.json' and stale.name not in keep_files:
            stale.unlink()

    manifest = {
        'version': 2,
        'count': len(entries),
        'fields': sorted(fields),
        'shards': shards,
    }
    raw_manifest = (json.dumps(manifest, ensure_ascii=False, sort_keys=True, separators=(',', ':')) + '\n').encode()
    if len(raw_manifest) > 128 * 1024:
        raise ValueError('Component shard root index exceeds 128 KiB')
    staged = assets / 'component_previews_sharded.staged.json'
    staged.write_bytes(raw_manifest)
    staged.replace(assets / 'component_previews_sharded.json')


def render_batch_parallel(rows: list[dict], render_bin: Path, sim_udid: str, out_dir: Path, workers: int, device_masks: bool = False):
    out_dir.mkdir(parents=True, exist_ok=True)
    png_dir = out_dir / 'png'
    png_dir.mkdir(exist_ok=True)
    pending = [r for r in rows if not (png_dir / f'{r["key"]}.png').is_file()]
    if not pending:
        return
    n_chunks = max(workers, (len(pending) + 4999) // 5000)
    chunks = [pending[i::n_chunks] for i in range(n_chunks) if pending[i::n_chunks]]
    mode_flag = '--local-device-masks' if device_masks else '--local'

    def run_chunk(idx_chunk):
        idx, chunk = idx_chunk
        req_file = out_dir / f'chunk-{idx:03d}.json'
        req_file.write_text(json.dumps(chunk, separators=(',', ':')))
        proc = subprocess.run(
            ['xcrun', 'simctl', 'spawn', sim_udid, str(render_bin), str(req_file), str(png_dir), mode_flag],
            capture_output=True, text=True,
        )
        if proc.returncode != 0:
            raise RuntimeError(f'Renderer chunk {idx} failed (rc={proc.returncode}): {proc.stderr[-400:]}')
        return len(chunk)

    with ThreadPoolExecutor(max_workers=workers) as pool:
        futs = [pool.submit(run_chunk, (i, ch)) for i, ch in enumerate(chunks)]
        for f in as_completed(futs):
            f.result()


def process_family(
    profile: dict,
    pigments_doc: dict,
    existing_configured: dict[str, str],
    existing_v1_comp: dict[str, dict],
    existing_sharded_comp: dict[str, dict],
    work_root: Path,
    render_bin: Path,
    sim_udid: str,
    render_workers: int,
    encode_workers: int,
) -> dict:
    fam = profile['family']
    title = profile['titles']['en']
    slug = re.sub(r'[^A-Za-z0-9]+', '_', title).strip('_').lower()
    fam_dir = work_root / slug
    receipt_path = fam_dir / 'family_result.json'
    if receipt_path.is_file():
        print(f'[{title}] Reusing verified checkpoint {receipt_path}', flush=True)
        return json.loads(receipt_path.read_text())

    t0 = time.monotonic()
    opts = profile.get('options', {})
    base = profile['configuration']
    fields = list(opts)
    vals = [[o['value'] for o in opts[f]] for f in fields]

    shade_tokens: set[str] = set()
    pig_list = pigments_doc['pigments']
    for sec in pigments_doc['families'].get(fam, []):
        if sec.get('field') == 'color':
            for tok, pidx in sec['values']:
                if pig_list[pidx].get('base') is not None:
                    shade_tokens.add(tok)

    layouts: dict[str, list[dict]] = {}
    for comb in itertools.product(*vals):
        cfg = copy.deepcopy(base)
        if fields:
            cfg.setdefault('customization', {}).update(zip(fields, comb))
        cust = cfg.get('customization', {})
        k = preview_key(fam, cust)
        non_color = {f: v for f, v in cust.items() if f != 'color'}
        lkey = json.dumps(non_color, sort_keys=True, separators=(',', ':'))
        layouts.setdefault(lkey, []).append({'key': k, 'family': fam, 'configuration': cfg})

    needed_layouts = {}
    for lkey, lrows in layouts.items():
        missing = 0
        for r in lrows:
            k = r['key']
            c = r['configuration'].get('customization', {})
            col = c.get('color')
            ident = preview_key(fam, {**c, 'color': col.split(':')[0]}) if isinstance(col, str) else k
            if k not in existing_configured and ident not in existing_v1_comp and ident not in existing_sharded_comp:
                missing += 1
        if missing > 0:
            needed_layouts[lkey] = lrows

    if not needed_layouts:
        print(f'[{title}] Already 100% covered!', flush=True)
        return {'family': fam, 'title': title, 'nfcp_programs': {}, 'component_entries': {},
                'configured_files': {}, 'configured_entries': {}, 'stats': {}}

    all_render_rows = [r for lrows in needed_layouts.values() for r in lrows]
    shade_map: dict[str, list[dict]] = {}
    shade_render_rows: dict[str, dict] = {}
    if shade_tokens:
        for lrows in needed_layouts.values():
            for r in lrows:
                cust = r['configuration'].get('customization', {})
                col = cust.get('color')
                if not isinstance(col, str) or col not in shade_tokens:
                    continue
                base_col = col.split(':')[0]
                ident = preview_key(fam, {**cust, 'color': base_col})
                slist = []
                for pct in (0, 25, 50, 75, 100):
                    tok = base_col if pct == 50 else f'{base_col}:{pct / 100:.2f}'
                    scfg = copy.deepcopy(r['configuration'])
                    scfg['customization']['color'] = tok
                    sk = preview_key(fam, scfg['customization'])
                    srow = {'key': sk, 'family': fam, 'configuration': scfg, 'percent': pct}
                    slist.append(srow)
                    shade_render_rows[sk] = {'key': sk, 'family': fam, 'configuration': scfg}
                shade_map[ident] = slist

    device_masks = (fam == 'bundle:com.apple.NTKCollieFaceBundle')
    render_dir = fam_dir / 'render'
    print(f'[{title}] Rendering {len(all_render_rows)} base + {len(shade_render_rows)} shade PNGs across {len(needed_layouts)} layouts (masks={device_masks})...', flush=True)
    combined_render = {r['key']: r for r in all_render_rows}
    combined_render.update(shade_render_rows)
    render_batch_parallel(list(combined_render.values()), render_bin, sim_udid, render_dir, render_workers, device_masks=device_masks)
    t_ren = time.monotonic() - t0
    print(f'[{title}] Rendered {len(combined_render)} PNGs in {t_ren:.1f}s. Compiling NFCP v1 + lossless fallback...', flush=True)

    nfcp_programs = {}
    component_entries = {}
    configured_files = {}
    configured_entries = {}
    totals = {'total_keys': 0, 'nfcp_keys': 0, 'nfcp_shade_keys': 0, 'nfcp_programs': 0,
              'nfcp_bytes': 0, 'configured_keys': 0, 'configured_files': 0, 'configured_bytes': 0}

    def run_layout(item):
        idx, (_lkey, lrows) = item
        ldir = fam_dir / 'layouts' / f'L{idx:03d}'
        return compile_layout(lrows, render_dir / 'png', ldir, shade_map=shade_map, shade_png_dir=render_dir / 'png')

    with ThreadPoolExecutor(max_workers=encode_workers) as pool:
        futs = [pool.submit(run_layout, item) for item in enumerate(sorted(needed_layouts.items()))]
        for f in as_completed(futs):
            res = f.result()
            nfcp_programs.update(res['nfcp_programs'])
            component_entries.update(res['component_entries'])
            configured_files.update(res['configured_files'])
            configured_entries.update(res['configured_entries'])
            for k in totals:
                totals[k] += res['stats'].get(k, 0)

    shutil.rmtree(render_dir, ignore_errors=True)

    result = {
        'family': fam,
        'title': title,
        'nfcp_programs': nfcp_programs,
        'component_entries': component_entries,
        'configured_files': configured_files,
        'configured_entries': configured_entries,
        'stats': totals,
    }
    receipt_path.write_text(json.dumps(result, separators=(',', ':')))
    elapsed = time.monotonic() - t0
    print(
        f'[{title}] DONE in {elapsed:.1f}s | keys={totals["total_keys"]} '
        f'| NFCP={totals["nfcp_keys"]} ({totals["nfcp_shade_keys"]} shade, {totals["nfcp_programs"]} progs, {totals["nfcp_bytes"]/1024/1024:.2f}MB) '
        f'| Lossless={totals["configured_keys"]} ({totals["configured_bytes"]/1024/1024:.2f}MB)',
        flush=True,
    )
    return result


def publish_results(results: list[dict], assets: Path):
    _, existing_cfg = read_catalog(assets)
    existing_comp = read_sharded_component_entries(assets)

    comp_dst = assets / 'component_previews'
    cfg_dst = assets / 'configured_previews'
    comp_dst.mkdir(exist_ok=True)
    cfg_dst.mkdir(exist_ok=True)

    new_cfg_entries = dict(existing_cfg)
    new_comp_entries = dict(existing_comp)
    all_nfc_sources: dict[str, Path] = {}
    all_cfg_sources: dict[str, Path] = {}

    for res in results:
        for leaf, src_str in res['nfcp_programs'].items():
            all_nfc_sources[leaf] = Path(src_str)
        for k, entry in res['component_entries'].items():
            if k in new_comp_entries and new_comp_entries[k] != entry:
                if 's' in entry and 's' not in new_comp_entries[k]:
                    new_comp_entries[k] = entry
            else:
                new_comp_entries[k] = entry
        for leaf, src_str in res['configured_files'].items():
            all_cfg_sources[leaf] = Path(src_str)
        for k, asset_path in res['configured_entries'].items():
            if k in existing_cfg:
                continue
            new_cfg_entries[k] = asset_path

    # Copy ONLY referenced NFCP binaries and referenced configured files (+ their .nfpm planes).
    needed_nfc_leaves = {e['a'] for e in new_comp_entries.values()}
    needed_cfg_leaves: set[str] = set()
    cfg_prefix = 'assets/native_faces/configured_previews/'
    for asset_path in new_cfg_entries.values():
        leaf = asset_path[len(cfg_prefix):] if asset_path.startswith(cfg_prefix) else asset_path
        needed_cfg_leaves.add(leaf)
        if leaf.endswith('.nfp'):
            src = all_cfg_sources.get(leaf)
            if src is None and (cfg_dst / leaf).is_file():
                src = cfg_dst / leaf
            if src is not None:
                needed_cfg_leaves.add(src.read_bytes()[16:48].hex() + '.nfpm')

    copied_nfc = 0
    for leaf in sorted(needed_nfc_leaves):
        src = all_nfc_sources.get(leaf)
        if src is None:
            continue
        dst = comp_dst / leaf
        data = src.read_bytes()
        if sha256_bytes(data) != Path(leaf).stem:
            raise ValueError(f'Corrupt staged NFCP file {leaf}')
        if dst.exists():
            if dst.read_bytes() != data:
                raise ValueError(f'NFCP collision: {leaf}')
        else:
            dst.write_bytes(data)
            copied_nfc += 1

    copied_cfg = 0
    for leaf in sorted(needed_cfg_leaves):
        src = all_cfg_sources.get(leaf)
        if src is None:
            continue
        dst = cfg_dst / leaf
        if dst.exists():
            if src.resolve() != dst.resolve() and dst.read_bytes() != src.read_bytes():
                raise ValueError(f'Configured asset collision: {leaf}')
        else:
            shutil.copyfile(src, dst)
            copied_cfg += 1

    if new_comp_entries:
        write_sharded_component_catalog(assets, new_comp_entries)
    if new_cfg_entries != existing_cfg:
        write_catalog(assets, new_cfg_entries)

    print(
        f'PUBLISHED: copied_nfc={copied_nfc}, copied_cfg={copied_cfg}, '
        f'sharded_component_entries={len(new_comp_entries)}, configured_entries={len(new_cfg_entries)}',
        flush=True,
    )


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--work-dir', type=Path, default=Path('/tmp/wf_step3'))
    parser.add_argument('--render-bin', type=Path, default=Path('/tmp/wf_step1/bin/render_native_face_previews'))
    parser.add_argument('--sim-udid', default='7242B00D-3BCB-493E-BD36-8B43F7127436')
    parser.add_argument('--family', action='append', default=[], help='English title(s) of family to compile')
    parser.add_argument('--all-incomplete', action='store_true', help='Compile every incomplete family')
    parser.add_argument('--render-workers', type=int, default=6)
    parser.add_argument('--encode-workers', type=int, default=6)
    parser.add_argument('--publish', action='store_true', help='Publish verified outputs into assets/native_faces/')
    args = parser.parse_args()

    work = args.work_dir.resolve()
    if not str(work).startswith(('/tmp/', '/private/tmp/')):
        parser.error('Use a temporary /tmp working directory.')
    work.mkdir(parents=True, exist_ok=True)

    watchos = json.loads((ASSETS / 'watchos_26_2.json').read_text())['templates']
    pigments_doc = json.loads((ASSETS / 'pigments_26_2.json').read_text())
    _, existing_cfg = read_catalog(ASSETS)
    existing_v1 = json.loads((ASSETS / 'component_previews/catalog.json').read_text())['entries']
    existing_sharded = read_sharded_component_entries(ASSETS)

    by_title = {t['titles']['en']: t for t in watchos}
    if args.family:
        targets = [by_title[name] for name in args.family]
    elif args.all_incomplete:
        targets = list(watchos)
    else:
        parser.error('Specify --family <name> or --all-incomplete')

    results = []
    for profile in targets:
        res = process_family(
            profile, pigments_doc, existing_cfg, existing_v1, existing_sharded,
            work, args.render_bin, args.sim_udid, args.render_workers, args.encode_workers,
        )
        results.append(res)
    if args.publish:
        publish_results(results, ASSETS)


if __name__ == '__main__':
    main()
