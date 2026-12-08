#!/usr/bin/env python3
"""Comprehensive 100% coverage and cryptographic integrity audit for native Watch faces."""

from __future__ import annotations

import hashlib
import itertools
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / 'apple-watch-companion/assets/native_faces'
sys.path.insert(0, str(ROOT / 'tools'))

from build_native_face_previews import key as preview_key  # noqa: E402
from native_preview_catalog import read_catalog as read_configured_catalog  # noqa: E402
from build_native_component_sharded import read_sharded_component_entries  # noqa: E402


def sha256_file(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def load_v1_component_keys(assets: Path) -> set[str]:
    cat_path = assets / 'component_previews/catalog.json'
    if not cat_path.is_file():
        return set()
    data = json.loads(cat_path.read_text())
    return set(data.get('entries', {}).keys())


def audit(assets: Path = ASSETS) -> dict:
    watchos = json.loads((assets / 'watchos_26_2.json').read_text())
    photos = json.loads((assets / 'photos_26_2.json').read_text())
    layouts = json.loads((assets / 'complication_layouts_26_2.json').read_text())
    edits = json.loads((assets / 'edit_sections_26_2.json').read_text())
    pigments = json.loads((assets / 'pigments_26_2.json').read_text())
    pigment_cols = json.loads((assets / 'pigment_collections_26_2.json').read_text())
    gallery = json.loads((assets / 'gallery_collections_26_2.json').read_text())
    labels = json.loads((assets / 'complication_labels.json').read_text())
    slot_frames = json.loads((assets / 'complication_slot_frames_26_2.json').read_text())
    builtins = json.loads((assets / 'builtin_complications_26_2.json').read_text())
    descriptions = json.loads((assets / 'face_descriptions_26_2.json').read_text())

    templates = watchos['templates']
    all_templates = templates + photos['templates']

    _, configured = read_configured_catalog(assets)
    comp_v1_doc = json.loads((assets / 'component_previews/catalog.json').read_text()) if (assets / 'component_previews/catalog.json').is_file() else {}
    comp_v1 = set(comp_v1_doc.get('entries', {}).keys())
    comp_v1_assets = {e['asset'] for e in comp_v1_doc.get('entries', {}).values()}
    comp_v2 = read_sharded_component_entries(assets)

    errors: list[str] = []

    # 1. Verify all default preview PNGs exist (including Photos!)
    for tmpl in all_templates:
        fam = tmpl['family']
        leaf = ''.join(ch if ch.isalnum() else '_' for ch in fam) + '.png'
        if not (assets / 'previews' / leaf).is_file():
            errors.append(f'Missing default preview PNG for {fam}: previews/{leaf}')
        for loc in ('en', 'ru', 'zh', 'ko'):
            if not tmpl['titles'].get(loc):
                errors.append(f'Missing {loc} title for {fam}')
            if not descriptions.get('descriptions', {}).get(fam, {}).get(loc):
                errors.append(f'Missing {loc} face description for {fam}')

    # 2. Verify metadata completeness across all 56 templates
    slot_bearing = [t['family'] for t in templates if t['slotFamilies']]
    missing_layouts = [f for f in slot_bearing if f not in layouts['families']]
    if missing_layouts:
        errors.append(f'Missing complication layouts: {missing_layouts}')
    for t in all_templates:
        if not t.get('slotFamilies'):
            continue
        fam = t['family']
        sf_def = slot_frames.get('families', {}).get(fam, {}).get('default', {})
        miss_sf = sorted(set(t['slotFamilies']) - set(sf_def))
        if miss_sf:
            errors.append(f'Missing slot frames for {fam}: {miss_sf}')

    referenced_art = set()
    for comp in builtins.get('complications', []):
        for art_leaf in comp.get('artwork', {}).values():
            referenced_art.add(art_leaf)
            if not (assets / 'complication_artwork' / art_leaf).is_file():
                errors.append(f"Missing complication artwork sprite: {art_leaf} ({comp['id']})")
    actual_art = {p.name for p in (assets / 'complication_artwork').glob('*.webp')} if (assets / 'complication_artwork').is_dir() else set()
    orphan_art = actual_art - referenced_art
    if orphan_art:
        errors.append(f'Orphan complication artwork sprites ({len(orphan_art)}): {sorted(orphan_art)[:5]}')

    editable = [t['family'] for t in templates if t['options']]
    missing_edits = [f for f in editable if f not in edits['families']]
    if missing_edits:
        errors.append(f'Missing edit sections: {missing_edits}')

    if set(pigments['families']) != set(pigment_cols['families']):
        errors.append('Mismatch between pigments_26_2.json and pigment_collections_26_2.json families')

    for p in pigments['pigments']:
        if p.get('image') and not (assets / 'pigment_swatches' / p['image']).is_file():
            errors.append(f"Missing pigment swatch PNG: {p['image']}")

    if gallery.get('unresolvedFamilies'):
        errors.append(f"Gallery has unresolvedFamilies: {gallery['unresolvedFamilies']}")

    # 3. Verify 100% combination coverage across all 55 resource-free templates
    total_combos = 0
    covered_configured = 0
    covered_comp_v1 = 0
    covered_comp_v2 = 0
    covered_shade_entries = 0
    missing_by_family: dict[str, int] = {}

    for tmpl in templates:
        fam = tmpl['family']
        cfg = tmpl['configuration']
        base_cust = dict(cfg.get('customization', {}))
        options = tmpl['options']
        fields = list(options.keys())
        if not fields:
            combos = [base_cust]
        else:
            value_lists = [[o['value'] for o in options[f]] for f in fields]
            combos = []
            for vals in itertools.product(*value_lists):
                cust = dict(base_cust)
                for f, v in zip(fields, vals):
                    cust[f] = v
                combos.append(cust)
        fam_missing = 0
        for cust in combos:
            total_combos += 1
            k = preview_key(fam, cust)
            if k in comp_v2:
                covered_comp_v2 += 1
                if 's' in comp_v2[k]:
                    covered_shade_entries += 1
            elif k in comp_v1:
                covered_comp_v1 += 1
                covered_shade_entries += 1
            elif k in configured:
                covered_configured += 1
            else:
                fam_missing += 1
        if fam_missing:
            missing_by_family[fam] = fam_missing
            errors.append(f'Family {fam} ({tmpl["titles"]["en"]}) missing {fam_missing}/{len(combos)} previews')

    # 4. Verify 100% gallery variant coverage
    gallery_variants = 0
    for sec in gallery['sections']:
        for loc in ('en', 'ru', 'zh', 'ko'):
            if not sec['titles'].get(loc):
                errors.append(f"Gallery section missing {loc} title: {sec['titles']}")
        for var in sec['variants']:
            gallery_variants += 1
            k = preview_key(var['family'], var['customization'])
            if k not in configured and k not in comp_v1 and k not in comp_v2:
                errors.append(f"Gallery variant missing preview: {var['family']} {var['customization']}")

    # 5. Verify all referenced configured & component binary assets exist and match SHA-256
    cfg_prefix = 'assets/native_faces/configured_previews/'
    referenced_cfg_leaves = set()
    for asset_rel in set(configured.values()):
        leaf = asset_rel[len(cfg_prefix):] if asset_rel.startswith(cfg_prefix) else asset_rel
        referenced_cfg_leaves.add(leaf)
        path = assets / 'configured_previews' / leaf
        if not path.is_file():
            errors.append(f'Missing configured preview asset: {leaf}')
        elif leaf.endswith('.nfp'):
            plane_leaf = path.read_bytes()[16:48].hex() + '.nfpm'
            referenced_cfg_leaves.add(plane_leaf)
            if not (assets / 'configured_previews' / plane_leaf).is_file():
                errors.append(f'Missing NFPM plane {plane_leaf} referenced by {leaf}')
    referenced_nfc = {entry['a'] for entry in comp_v2.values()}
    for leaf in referenced_nfc | comp_v1_assets:
        path = assets / 'component_previews' / leaf
        if not path.is_file():
            errors.append(f'Missing NFCP binary: {leaf}')
        elif sha256_file(path) != leaf.removesuffix('.nfc'):
            errors.append(f'SHA-256 mismatch for NFCP binary: {leaf}')
    actual_nfc = {p.name for p in (assets / 'component_previews').glob('*.nfc')}
    orphan_nfc = actual_nfc - (referenced_nfc | comp_v1_assets)
    if orphan_nfc:
        errors.append(f'Orphan NFCP binaries ({len(orphan_nfc)}): {sorted(orphan_nfc)[:5]}')
    actual_cfg = {p.name for p in (assets / 'configured_previews').iterdir() if p.is_file()}
    unreferenced_cfg = sorted(actual_cfg - referenced_cfg_leaves)

    # 6. Compute disk footprint breakdown
    sizes = {}
    for sub in ('previews', 'pigment_swatches', 'configured_previews', 'configured_preview_indexes',
                'component_previews', 'component_preview_indexes', 'complication_artwork'):
        d = assets / sub
        if d.is_dir():
            sizes[sub] = sum(f.stat().st_size for f in d.rglob('*') if f.is_file())
        else:
            sizes[sub] = 0
    sizes['root_json'] = sum(f.stat().st_size for f in assets.glob('*.json'))
    sizes['total'] = sum(sizes.values())

    report = {
        'templates_watchos': len(templates),
        'templates_photos': len(photos['templates']),
        'complication_layouts': len(layouts['families']),
        'complication_slot_frame_families': len(slot_frames['families']),
        'builtin_complications': len(builtins['complications']),
        'complication_artwork_sprites': len(referenced_art),
        'face_descriptions': len(descriptions['descriptions']),
        'edit_section_families': len(edits['families']),
        'pigment_families': len(pigments['families']),
        'gallery_sections': len(gallery['sections']),
        'gallery_variants': gallery_variants,
        'complication_widget_labels': len(labels.get('labels', [])),
        'complication_bundle_labels': len(labels.get('bundleLabels', [])),
        'total_combinations': total_combos,
        'covered_configured': covered_configured,
        'covered_comp_v1': covered_comp_v1,
        'covered_comp_v2': covered_comp_v2,
        'covered_shade_entries': covered_shade_entries,
        'missing_total': sum(missing_by_family.values()),
        'missing_by_family': missing_by_family,
        'nfcp_v2_programs': len(referenced_nfc),
        'unreferenced_cfg_files': len(unreferenced_cfg),
        'sizes_mb': {k: round(v / (1024 * 1024), 2) for k, v in sizes.items()},
        'errors': errors,
    }
    return report


if __name__ == '__main__':
    res = audit()
    print(json.dumps(res, indent=2, ensure_ascii=False))
    if res['errors']:
        sys.exit(1)
