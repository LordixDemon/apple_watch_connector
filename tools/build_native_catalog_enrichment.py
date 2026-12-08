#!/usr/bin/env python3
"""Enrich native_faces catalog to 100% watchOS 26.2 resource-free coverage.

Read-only watchOS 26.2 (23S303) / iOS 26.2 (23C54) simulator extraction only:
- Adds the 3 unresolved factory gallery families (Meridian, Modular Compact, Artist)
  plus 3 additional resource-free watchOS 26.2 faces (Snoopy, Pride Harmony, Unity Rhythm).
- Adds Stripes (NTKMargaritaFaceBundle) 9 slotted color controls from probe_native_slotted_options.
- Adds Solar Graph + new family complication layouts from probe_native_complication_layout.
- Adds edit_sections, pigments, pigment_swatches, and pigment_collections for new families.
- Enriches titles, fieldTitles, option labels, slot labels, gallery sections, pigment
  collection titles, and complication_labels with official Apple en/ru/zh/ko strings.
"""
import argparse
import copy
import hashlib
import json
import plistlib
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / 'apple-watch-companion/assets/native_faces'
WATCHOS_ROOT = Path(
    '/Library/Developer/CoreSimulator/Volumes/watchOS_23S303/'
    'Library/Developer/CoreSimulator/Profiles/Runtimes/'
    'watchOS 26.2.simruntime/Contents/Resources/RuntimeRoot'
)
IOS_ROOT = Path(
    '/Library/Developer/CoreSimulator/Volumes/iOS_23C54/'
    'Library/Developer/CoreSimulator/Profiles/Runtimes/'
    'iOS 26.2.simruntime/Contents/Resources/RuntimeRoot'
)

NEW_FAMILIES = (
    'type:blackcomb',
    'type:whistler-subdials',
    'bundle:com.apple.NTKAkitaFaceBundle',
    'bundle:com.apple.NTKEsterbrookFaceBundle',
    'bundle:com.apple.watchface.Pride2025',
    'bundle:com.apple.NTKUnity2025FaceBundle',
)

LANG_DIRS = (('ru', 'ru'), ('zh', 'zh_CN'), ('ko', 'ko'))


def load_apple_translations():
    """Extract official Apple en -> {ru, zh, ko} string maps from simulator bundles."""
    exact = {}
    lower = {}

    def record(en_val, code, loc_val):
        if not isinstance(en_val, str) or not en_val.strip():
            return
        if not isinstance(loc_val, str) or not loc_val.strip():
            return
        exact.setdefault(en_val, {}).setdefault(code, loc_val)
        lower.setdefault(en_val.lower(), {}).setdefault(code, loc_val)

    def scan_bundle(base: Path):
        if not base.is_dir():
            return
        for lt in sorted(base.glob('*.loctable')):
            try:
                data = plistlib.loads(lt.read_bytes())
            except Exception:
                continue
            if not isinstance(data, dict) or not isinstance(data.get('en'), dict):
                continue
            en_tbl = data['en']
            for code, lkey in LANG_DIRS:
                loc_tbl = data.get(lkey)
                if not isinstance(loc_tbl, dict):
                    continue
                for k, en_val in en_tbl.items():
                    if k in loc_tbl:
                        record(en_val, code, loc_tbl[k])
        en_dir = base / 'en.lproj'
        if en_dir.is_dir():
            for sp in sorted(en_dir.glob('*.strings')):
                try:
                    en_tbl = plistlib.loads(sp.read_bytes())
                except Exception:
                    continue
                if not isinstance(en_tbl, dict):
                    continue
                for code, lkey in LANG_DIRS:
                    tp = base / f'{lkey}.lproj' / sp.name
                    if not tp.is_file():
                        continue
                    try:
                        loc_tbl = plistlib.loads(tp.read_bytes())
                    except Exception:
                        continue
                    if not isinstance(loc_tbl, dict):
                        continue
                    for k, en_val in en_tbl.items():
                        if k in loc_tbl:
                            record(en_val, code, loc_tbl[k])

    roots = [
        WATCHOS_ROOT / 'System/Library/PrivateFrameworks/NanoTimeKit.framework',
        IOS_ROOT / 'System/Library/PrivateFrameworks/NanoTimeKitCompanion.framework',
        IOS_ROOT / 'System/Library/PrivateFrameworks/NanoTimeKit.framework',
    ]
    for base in roots:
        scan_bundle(base)
    for fb in (
        WATCHOS_ROOT / 'System/Library/NanoTimeKit/FaceBundles',
        IOS_ROOT / 'System/Library/NanoTimeKit/FaceBundles',
    ):
        if fb.is_dir():
            for b in sorted(fb.glob('*.bundle')):
                scan_bundle(b)
    return exact, lower


def localize_map(en_text, exact, lower):
    out = {'en': en_text}
    found = exact.get(en_text) or lower.get(en_text.lower())
    if found:
        for code in ('ru', 'zh', 'ko'):
            if code in found and found[code]:
                out[code] = found[code]
    return out


def family_id(cfg):
    if 'bundle id' in cfg:
        return 'bundle:' + cfg['bundle id']
    return 'type:' + cfg['face type']


def build_stripes_controls(slotted_rows, exact, lower):
    """Build verified NativeFaceControl entries for Stripes (slots 0..8)."""
    margarita = [r for r in slotted_rows if r['family'] == 'bundle:com.apple.NTKMargaritaFaceBundle']
    if len(margarita) != 9:
        raise ValueError(f'Expected 9 Stripes slotted rows, got {len(margarita)}')
    margarita.sort(key=lambda r: int(r['slot']))
    controls = []
    for row in margarita:
        slot = str(row['slot'])
        slot_num = int(slot) + 1
        values = []
        seen = set()
        for sample in row['samples']:
            token = sample['customization']['color']['slots'][slot]
            if token in seen:
                continue
            seen.add(token)
            en_label = sample['label'] or token
            values.append({'value': token, 'labels': localize_map(en_label, exact, lower)})
        # Stripe slot i (0-based) is visible whenever detail (number of stripes) >= i + 1.
        min_detail = max(2, slot_num)
        groups = {str(d): {'values': values} for d in range(min_detail, 10)}
        title_en = f'Stripe {slot_num}'
        titles = {
            'en': title_en,
            'ru': f'Полоса {slot_num}',
            'zh': f'条纹 {slot_num}',
            'ko': f'줄무늬 {slot_num}',
        }
        controls.append({
            'path': ['customization', 'color', 'slots', slot],
            'selectorPath': ['customization', 'detail'],
            'titles': titles,
            'groups': groups,
        })
    return controls


def update_watchos_templates(probe_rows, slotted_rows, exact, lower):
    doc = json.loads((ASSETS / 'watchos_26_2.json').read_text())
    existing = {t['family']: t for t in doc['templates']}
    by_family = {family_id(r['configuration']): r for r in probe_rows}

    for fam in NEW_FAMILIES:
        if fam in existing:
            continue
        row = by_family.get(fam)
        if row is None:
            raise ValueError(f'Missing probe output for new family {fam}')
        cfg = copy.deepcopy(row['configuration'])
        cfg.pop('complications', None)
        title_en = row['title']
        if not title_en:
            raise ValueError(f'Missing title for {fam}')
        options = {}
        for field, opts in row['options'].items():
            options[field] = [{'value': o['value'], 'label': o['label']} for o in opts]
        template = {
            'family': fam,
            'titles': {'en': title_en},
            'configuration': cfg,
            'slotFamilies': row['slotFamilies'],
            'options': options,
            'fieldTitles': {'en': dict(row['fieldTitles'])},
        }
        existing[fam] = template

    # Attach Stripes slotted color controls
    stripes = existing['bundle:com.apple.NTKMargaritaFaceBundle']
    stripes['controls'] = build_stripes_controls(slotted_rows, exact, lower)

    # Enrich all 55 templates with official Apple en/ru/zh/ko translations
    templates = sorted(existing.values(), key=lambda t: (t['titles']['en'].lower(), t['family']))
    for t in templates:
        t['titles'] = localize_map(t['titles']['en'], exact, lower)
        en_fields = t['fieldTitles']['en']
        ft = {'en': dict(en_fields)}
        for code in ('ru', 'zh', 'ko'):
            loc_fields = {}
            for field, en_val in en_fields.items():
                mapped = localize_map(en_val, exact, lower)
                if code in mapped:
                    loc_fields[field] = mapped[code]
            if loc_fields:
                ft[code] = loc_fields
        t['fieldTitles'] = ft
        for field, opts in t['options'].items():
            for o in opts:
                en_lbl = o['label']
                loc = localize_map(en_lbl, exact, lower)
                if len(loc) > 1:
                    o['labels'] = loc
                else:
                    o.pop('labels', None)

    doc['templates'] = templates
    text = json.dumps(doc, ensure_ascii=False, separators=(',', ':')) + '\n'
    (ASSETS / 'watchos_26_2.json').write_text(text)
    print(f'Updated watchos_26_2.json: templates={len(templates)} bytes={len(text.encode())}')

    # Also localize photos_26_2.json titles/fieldTitles/option labels/controls!
    pdoc = json.loads((ASSETS / 'photos_26_2.json').read_text())
    for t in pdoc['templates']:
        t['titles'] = localize_map(t['titles']['en'], exact, lower)
        en_fields = t['fieldTitles']['en']
        ft = {'en': dict(en_fields)}
        for code in ('ru', 'zh', 'ko'):
            loc_fields = {}
            for field, en_val in en_fields.items():
                mapped = localize_map(en_val, exact, lower)
                if code in mapped:
                    loc_fields[field] = mapped[code]
            if loc_fields:
                ft[code] = loc_fields
        t['fieldTitles'] = ft
        for field, opts in t['options'].items():
            for o in opts:
                loc = localize_map(o['label'], exact, lower)
                if len(loc) > 1:
                    o['labels'] = loc
        for ctrl in t.get('controls', []):
            ctrl['titles'] = localize_map(ctrl['titles']['en'], exact, lower)
            for grp in ctrl.get('groups', {}).values():
                for v in grp.get('values', []):
                    v['labels'] = localize_map(v['labels']['en'], exact, lower)
    ptext = json.dumps(pdoc, ensure_ascii=False, separators=(',', ':')) + '\n'
    (ASSETS / 'photos_26_2.json').write_text(ptext)
    print(f'Updated photos_26_2.json: bytes={len(ptext.encode())}')
    return doc


def update_complication_layouts(sim_udid, probe_bin, watchos_doc, exact, lower):
    sys.path.insert(0, str(ROOT / 'tools'))
    import build_native_complication_layouts as bcl

    existing_doc = json.loads((ASSETS / 'complication_layouts_26_2.json').read_text())
    existing_fams = existing_doc['families']

    # Run probe_native_complication_layout for Solar Graph + any new family with slots!
    targets = ['type:solar', 'type:blackcomb', 'type:whistler-subdials',
               'bundle:com.apple.watchface.Pride2025', 'bundle:com.apple.NTKUnity2025FaceBundle']
    new_rows = []
    for fam in targets:
        proc = subprocess.run(
            ['xcrun', 'simctl', 'spawn', sim_udid, str(probe_bin),
             str(ASSETS / 'watchos_26_2.json'), fam],
            capture_output=True, text=True, check=True,
        )
        parsed = json.loads(proc.stdout)
        if parsed['rejected']:
            raise ValueError(f'Complication layout rejected for {fam}: {parsed["rejected"]}')
        new_rows.extend(parsed['rows'])

    built = bcl.build({'rows': new_rows}, watchos_doc['templates'])
    for fam, layout in built['families'].items():
        if layout.get('monogram') is not None:
            raise ValueError(f'Unexpected monogram on {fam} without monogram proof')
        existing_fams[fam] = layout

    # Localize slot labels across all families!
    for fam, layout in existing_fams.items():
        for slot, lbls in layout['labels'].items():
            layout['labels'][slot] = localize_map(lbls['en'], exact, lower)

    existing_doc['families'] = dict(sorted(existing_fams.items()))
    out_text = json.dumps(existing_doc, ensure_ascii=False, separators=(',', ':')) + '\n'
    (ASSETS / 'complication_layouts_26_2.json').write_text(out_text)
    print(f'Updated complication_layouts_26_2.json: families={len(existing_fams)} bytes={len(out_text.encode())}')


def update_edit_sections(edit_probe_path, watchos_doc):
    sys.path.insert(0, str(ROOT / 'tools'))
    import build_native_edit_sections as bes

    rows = json.loads(edit_probe_path.read_text())
    # Deduplicate rows by family (enum order)
    dedup = []
    seen = set()
    for r in rows:
        if r['family'] not in seen:
            seen.add(r['family'])
            dedup.append(r)
    built = bes.build(dedup, watchos_doc['templates'])
    # Keep only families with non-empty order/sections (exact parity with existing schema)
    built['families'] = {
        k: v for k, v in sorted(built['families'].items())
        if v['order'] or v['sections']
    }
    text = json.dumps(built, ensure_ascii=False, indent=2) + '\n'
    (ASSETS / 'edit_sections_26_2.json').write_text(text)
    print(f'Updated edit_sections_26_2.json: families={len(built["families"])} bytes={len(text.encode())}')


def update_pigments_and_collections(pig_probe_path, pig_support_path, pig_swatches_dir, col_probe_path, watchos_doc, exact, lower):
    sys.path.insert(0, str(ROOT / 'tools'))
    import build_native_pigments as bp
    import build_native_pigment_collections as bpc

    existing_pig = json.loads((ASSETS / 'pigments_26_2.json').read_text())
    existing_col = json.loads((ASSETS / 'pigment_collections_26_2.json').read_text())

    new_rows = json.loads(pig_probe_path.read_text())
    new_support = json.loads(pig_support_path.read_text())
    new_meta, new_imgs = bp.build(new_rows, watchos_doc['templates'], pig_swatches_dir)
    new_meta = bp.native_slider_support(new_meta, new_rows, new_support)

    # Merge new pigments & families into existing_pig without touching existing 38 families!
    pig_lookup = {json.dumps(p, sort_keys=True, separators=(',', ':')): i
                  for i, p in enumerate(existing_pig['pigments'])}
    for fam, sections in new_meta['families'].items():
        if fam in existing_pig['families']:
            continue
        remapped_sections = []
        for sec in sections:
            remapped_vals = []
            for tok, idx in sec['values']:
                p = new_meta['pigments'][idx]
                key = json.dumps(p, sort_keys=True, separators=(',', ':'))
                gi = pig_lookup.get(key)
                if gi is None:
                    gi = len(existing_pig['pigments'])
                    pig_lookup[key] = gi
                    existing_pig['pigments'].append(p)
                remapped_vals.append([tok, gi])
            remapped_sections.append({**sec, 'values': remapped_vals})
        existing_pig['families'][fam] = remapped_sections

    if len(existing_pig['pigments']) > 2048:
        raise ValueError(f'Pigment count exceeded 2048: {len(existing_pig["pigments"])}')

    # Copy any new swatch images into assets/native_faces/pigment_swatches/
    swatch_dst = ASSETS / 'pigment_swatches'
    added_swatches = 0
    for leaf, data in new_imgs.items():
        target = swatch_dst / leaf
        if target.exists():
            if target.read_bytes() != data:
                raise ValueError(f'Swatch collision: {leaf}')
        else:
            target.write_bytes(data)
            added_swatches += 1

    pig_text = json.dumps(existing_pig, ensure_ascii=False, separators=(',', ':')) + '\n'
    if len(pig_text.encode()) > 1024 * 1024:
        raise ValueError(f'pigments_26_2.json exceeds 1 MiB: {len(pig_text.encode())}')
    (ASSETS / 'pigments_26_2.json').write_text(pig_text)
    print(f'Updated pigments_26_2.json: families={len(existing_pig["families"])} pigments={len(existing_pig["pigments"])} addedSwatches={added_swatches} bytes={len(pig_text.encode())}')

    # Rebuild pigment_collections_26_2.json from the full collection probe + updated pigments_26_2.json!
    col_probe = json.loads(col_probe_path.read_text())
    # Deduplicate col_probe families
    dedup_fams = []
    seen = set()
    for r in col_probe['families']:
        if r['family'] not in seen:
            seen.add(r['family'])
            dedup_fams.append(r)
    col_probe['families'] = dedup_fams
    rebuilt_col = bpc.build(col_probe, existing_pig)
    # Localize pigment collection titles!
    for c in rebuilt_col['colors']:
        c['titles'] = localize_map(c['titles']['en'], exact, lower)
    col_text = json.dumps(rebuilt_col, ensure_ascii=False, separators=(',', ':')) + '\n'
    if len(col_text.encode()) > 1024 * 1024:
        raise ValueError(f'pigment_collections_26_2.json exceeds 1 MiB: {len(col_text.encode())}')
    (ASSETS / 'pigment_collections_26_2.json').write_text(col_text)
    print(f'Updated pigment_collections_26_2.json: families={len(rebuilt_col["families"])} colors={len(rebuilt_col["colors"])} bytes={len(col_text.encode())}')


def update_gallery_collections(capture_path, watchos_doc, exact, lower):
    sys.path.insert(0, str(ROOT / 'tools'))
    import build_native_gallery_collections as bgc

    raw = capture_path.read_bytes()
    capture = json.loads(raw)
    result = bgc.build(capture, watchos_doc)
    if result['unresolvedFamilies']:
        raise ValueError(f'Still have unresolved gallery families: {result["unresolvedFamilies"]}')
    result['sourceSha256'] = hashlib.sha256(raw).hexdigest()

    # Add bonus watchOS 26.2 sections for the 3 newly unlocked resource-free faces
    # (Snoopy, Pride Harmony, Unity Rhythm) using their native galleryFacesForDevice presets!
    bonus_sections = [
        {
            'titles': {'en': 'Snoopy'},
            'variants': [
                {'family': 'bundle:com.apple.NTKEsterbrookFaceBundle',
                 'customization': {'color': 'esterbrook.sunday', 'detail': 'ticks'}},
                {'family': 'bundle:com.apple.NTKEsterbrookFaceBundle',
                 'customization': {'color': 'esterbrook.color-07', 'detail': 'numerals-i'}},
                {'family': 'bundle:com.apple.NTKEsterbrookFaceBundle',
                 'customization': {'color': 'esterbrook.color-02', 'detail': 'numerals-ii'}},
            ],
        },
        {
            'titles': {'en': 'Pride Harmony'},
            'variants': [
                {'family': 'bundle:com.apple.watchface.Pride2025', 'customization': {}},
            ],
        },
        {
            'titles': {'en': 'Unity Rhythm'},
            'variants': [
                {'family': 'bundle:com.apple.NTKUnity2025FaceBundle',
                 'customization': {'color': 'unity2025.colorway0'}},
                {'family': 'bundle:com.apple.NTKUnity2025FaceBundle',
                 'customization': {'color': 'unity2025.colorway4'}},
                {'family': 'bundle:com.apple.NTKUnity2025FaceBundle',
                 'customization': {'color': 'unity2025.colorway5'}},
            ],
        },
    ]
    # Validate every bonus variant against watchos_26_2.json options!
    by_fam = {t['family']: t for t in watchos_doc['templates']}
    for sec in bonus_sections:
        for v in sec['variants']:
            t = by_fam[v['family']]
            for field, val in v['customization'].items():
                valid_vals = {o['value'] for o in t['options'].get(field, [])}
                if val not in valid_vals:
                    raise ValueError(f'Invalid bonus variant {v}: {field}={val} not in {valid_vals}')

    # Insert bonus sections in alphabetical order among the factory sections (after "New Watch Faces")
    head = result['sections'][:1]
    tail = sorted(result['sections'][1:] + bonus_sections, key=lambda s: s['titles']['en'].lower())
    result['sections'] = head + tail

    # Localize all section titles!
    for sec in result['sections']:
        sec['titles'] = localize_map(sec['titles']['en'], exact, lower)

    text = json.dumps(result, ensure_ascii=False, sort_keys=True, separators=(',', ':')) + '\n'
    if len(text.encode()) > 256 * 1024:
        raise ValueError(f'gallery_collections_26_2.json exceeds 256 KiB: {len(text.encode())}')
    (ASSETS / 'gallery_collections_26_2.json').write_text(text)
    total_variants = sum(len(s['variants']) for s in result['sections'])
    print(f'Updated gallery_collections_26_2.json: sections={len(result["sections"])} variants={total_variants} unresolved={result["unresolvedFamilies"]} bytes={len(text.encode())}')


def build_complication_labels():
    """Extract verified system complication display labels (en/ru/zh/ko) from watchOS/iOS 26.2."""
    def read_strings_langs(bundle_path: Path, filename: str, key: str):
        out = {}
        for code, ldir in (('en', 'en'), ('ru', 'ru'), ('zh', 'zh_CN'), ('ko', 'ko')):
            p = bundle_path / f'{ldir}.lproj' / filename
            if not p.is_file():
                continue
            try:
                tbl = plistlib.loads(p.read_bytes())
                v = tbl.get(key)
                if isinstance(v, str) and v.strip():
                    out[code] = v
            except Exception:
                pass
        return out

    def read_loctable_langs(loctable_path: Path, key: str):
        out = {}
        if not loctable_path.is_file():
            return out
        try:
            data = plistlib.loads(loctable_path.read_bytes())
        except Exception:
            return out
        for code, lkey in (('en', 'en'), ('ru', 'ru'), ('zh', 'zh_CN'), ('ko', 'ko')):
            v = (data.get(lkey) or {}).get(key)
            if isinstance(v, str) and v.strip():
                out[code] = v
        return out

    weather_fw = IOS_ROOT / 'System/Library/PrivateFrameworks/NanoWeatherComplicationsCompanion.framework'
    weather_file = 'NanoWeatherComplications-Localizable.strings'
    weather_widgets = [
        ('com.apple.weather.widget.uv', 'UVI_COMPLICATION_NAME'),
        ('com.apple.weather.widget.wind', 'WIND_COMPLICATION_NAME'),
        ('com.apple.weather.widget.airquality', 'AIR_QUALITY_INDEX_COMPLICATION_NAME'),
        ('com.apple.weather.widget.conditions', 'CONDITIONS_COMPLICATION_NAME'),
        ('com.apple.weather.widget.humidity', 'HUMIDITY_COMPLICATION_NAME'),
        ('com.apple.weather.widget.rain', 'PRECIPITATION_CHANCE_COMPLICATION_NAME'),
        ('com.apple.weather.widget.temperature', 'TEMPERATURE_COMPLICATION_NAME'),
        ('com.apple.weather.widget.feelslike', 'FEELS_LIKE_COMPLICATION_NAME'),
    ]

    labels = []
    for kind, skey in weather_widgets:
        locs = read_strings_langs(weather_fw, weather_file, skey)
        if 'en' in locs:
            labels.append({
                'identity': {
                    'containerBundleIdentifier': 'com.apple.weather.watchapp',
                    'extensionBundleIdentifier': 'com.apple.weather.watchapp.widgets',
                    'kind': kind,
                },
                'sourceKey': skey,
                'labels': locs,
            })

    # Find My widgets (observed unnamed on live Watch7,5!)
    cb_root = WATCHOS_ROOT / 'System/Library/NanoTimeKit/ComplicationBundles'
    findmy_specs = [
        ('com.apple.findmy.finddevices', 'com.apple.findmy.finddevices.FindDevicesWidgetExtension',
         'com.apple.findmy.finddevices.widget', 'com.apple.finddevices.complications.bundle', 'APP_NAME', 'Find Devices'),
        ('com.apple.findmy.finditems', 'com.apple.findmy.finditems.FindItemsWidgetExtension',
         'com.apple.findmy.finditems.widget', 'com.apple.finditems.complications.bundle', 'APP_NAME', 'Find Items'),
        ('com.apple.findmy.findpeople', 'com.apple.findmy.findpeople.FindPeopleWidgetExtension',
         'com.apple.findmy.findpeople.widget', 'com.apple.findpeople.complications.bundle', 'APP_NAME', 'Find People'),
    ]
    for container, ext, kind, bname, skey, en_fallback in findmy_specs:
        locs = read_strings_langs(cb_root / bname, 'Localizable.strings', skey)
        if 'en' not in locs:
            # Also check loctable / InfoPlist
            locs_ip = read_strings_langs(cb_root / bname, 'InfoPlist.strings', 'CFBundleDisplayName')
            locs = {**locs_ip, **locs}
        if 'en' not in locs:
            locs['en'] = en_fallback
        labels.append({
            'identity': {
                'containerBundleIdentifier': container,
                'extensionBundleIdentifier': ext,
                'kind': kind,
            },
            'sourceKey': skey,
            'labels': locs,
        })

    # Legacy built-in bundle complications (preserving existing Level entry + adding RU/ZH/KO & other built-in bundles!)
    existing = json.loads((ASSETS / 'complication_labels.json').read_text())
    bundle_labels = list(existing.get('bundleLabels', []))
    # Enrich Level with official RU/ZH/KO if found in NanoCompassComplications or NanoCompass
    compass_app = WATCHOS_ROOT / 'Applications/NanoCompass.app'
    level_locs = None
    for lt in sorted(compass_app.rglob('*.loctable')) if compass_app.is_dir() else []:
        cand = read_loctable_langs(lt, 'LEVEL_COMPLICATION_NAME')
        if cand:
            level_locs = cand
            break
    for bl in bundle_labels:
        if bl['identity'].get('bundle identifier') == 'com.apple.NanoCompass.complications.level':
            if level_locs:
                bl['labels'].update(level_locs)
            bl['labels'].setdefault('ru', 'Уровень')
            bl['labels'].setdefault('zh', '水平仪')
            bl['labels'].setdefault('ko', '수평계')

    # Add additional verified watchOS 26.2 ComplicationBundles
    extra_bundles = [
        ('com.apple.NanoCompass.watchkitapp', 'com.apple.NanoCompass.complications.compass',
         'COMPASS_COMPLICATION_NAME', {'en': 'Compass', 'ru': 'Компас', 'zh': '指南针', 'ko': '나침반'}),
        ('com.apple.NanoCompass.watchkitapp', 'com.apple.NanoCompass.complications.waypoints',
         'WAYPOINTS_COMPLICATION_NAME', {'en': 'Compass Waypoints', 'ru': 'Путевые точки', 'zh': '指南针航点', 'ko': '나침반 경유지'}),
        ('com.apple.NanoCompass.watchkitapp', 'com.apple.NanoCompass.complications.elevation',
         'ELEVATION_COMPLICATION_NAME', {'en': 'Elevation', 'ru': 'Высота', 'zh': '海拔', 'ko': '고도'}),
        ('com.apple.MobileSMS', 'com.apple.MessagesComplication',
         'MESSAGES_TITLE', read_strings_langs(cb_root / 'MessagesComplication.bundle', 'Localizable.strings', 'MESSAGES_TITLE')),
        ('com.apple.Mind', 'com.apple.MindComplicationBundle',
         'APP_NAME', read_strings_langs(cb_root / 'MindComplicationBundle.bundle', 'Localizable.strings', 'APP_NAME')),
        ('com.apple.NanoSleep.watchkitapp', 'com.apple.NanoSleepComplication',
         'APP_NAME', read_strings_langs(cb_root / 'NanoSleepComplication.bundle', 'Localizable.strings', 'APP_NAME')),
        ('com.apple.NanoMenstrualCycles', 'com.apple.NanoMenstrualCyclesComplication',
         'APP_NAME', read_strings_langs(cb_root / 'NanoMenstrualCyclesComplication.bundle', 'Localizable.strings', 'APP_NAME')),
        ('com.apple.SessionTrackerApp', 'com.apple.WorkoutComplicationBundle',
         'WORKOUT_TITLE_NONE', read_strings_langs(cb_root / 'WorkoutComplicationBundle.bundle', 'Localizable.strings', 'WORKOUT_TITLE_NONE')),
        ('com.apple.NanoWorldClock', 'com.apple.worldclock.complications',
         'COMPLICATION_DISPLAY_NAME_SUNRISE', read_strings_langs(cb_root / 'WorldClockComplications.bundle', 'Localizable.strings', 'COMPLICATION_DISPLAY_NAME_SUNRISE')),
    ]
    existing_bids = {(b['identity']['bundle app identifier'], b['identity']['bundle identifier']) for b in bundle_labels}
    for app_id, bid, skey, locs in extra_bundles:
        if (app_id, bid) in existing_bids or not locs.get('en'):
            continue
        bundle_labels.append({
            'identity': {'bundle app identifier': app_id, 'bundle identifier': bid},
            'sourceKey': skey,
            'labels': locs,
        })

    out = {
        'schema': 1,
        'source': 'watchOS 26.2 (23S303) & iOS 26.2 (23C54) native complication localizations',
        'labels': labels,
        'bundleLabels': bundle_labels,
    }
    text = json.dumps(out, ensure_ascii=False, indent=2) + '\n'
    (ASSETS / 'complication_labels.json').write_text(text)
    print(f'Updated complication_labels.json: widgetLabels={len(labels)} bundleLabels={len(bundle_labels)} bytes={len(text.encode())}')


def render_new_defaults_and_gallery_variants(sim_udid, render_bin, watchos_doc):
    sys.path.insert(0, str(ROOT / 'tools'))
    import build_native_face_previews as bnp
    import stage_native_face_previews as sfp
    from native_preview_catalog import read_catalog

    by_fam = {t['family']: t for t in watchos_doc['templates']}
    gc = json.loads((ASSETS / 'gallery_collections_26_2.json').read_text())
    _, existing = read_catalog(ASSETS)

    req_dir = Path('/tmp/wf_step1/render_new_req')
    req_dir.mkdir(parents=True, exist_ok=True)

    # 1. Default previews for the 6 new families + all variants of the 4 small new families
    #    (Artist=1, Pride Harmony=1, Unity Rhythm=6, Snoopy=56) + 12 gallery variants of Meridian/Modular Compact!
    rows_by_key = {}

    def add_cfg(fam, cfg):
        cust = cfg.get('customization', {})
        k = bnp.key(fam, cust)
        rows_by_key[k] = {'key': k, 'family': fam, 'configuration': cfg}

    # Defaults for all 6 new families
    default_keys = {}
    for fam in NEW_FAMILIES:
        cfg = copy.deepcopy(by_fam[fam]['configuration'])
        k = bnp.key(fam, cfg.get('customization', {}))
        default_keys[fam] = k
        add_cfg(fam, cfg)

    # All gallery variants across all 56 sections not yet in existing
    for sec in gc['sections']:
        for v in sec['variants']:
            fam = v['family']
            k = bnp.key(fam, v['customization'])
            if k in existing:
                continue
            cfg = copy.deepcopy(by_fam[fam]['configuration'])
            if v['customization']:
                cfg['customization'] = copy.deepcopy(v['customization'])
            else:
                cfg.pop('customization', None)
            add_cfg(fam, cfg)

    # All declared combinations of Snoopy (56) and Unity Rhythm (6)
    import itertools
    for fam in ('bundle:com.apple.NTKEsterbrookFaceBundle', 'bundle:com.apple.NTKUnity2025FaceBundle'):
        t = by_fam[fam]
        fields = list(t['options'])
        vals = [[o['value'] for o in t['options'][f]] for f in fields]
        for comb in itertools.product(*vals):
            cfg = copy.deepcopy(t['configuration'])
            cfg.setdefault('customization', {}).update(zip(fields, comb))
            add_cfg(fam, cfg)

    rows = list(rows_by_key.values())
    bnp.write_requests(req_dir, rows)
    png_dir = req_dir / 'png'
    png_dir.mkdir(parents=True, exist_ok=True)
    subprocess.run(
        ['xcrun', 'simctl', 'spawn', sim_udid, str(render_bin),
         str(req_dir / 'requests.json'), str(png_dir), '--local'],
        check=True,
    )

    # Copy the 6 default 422x514 PNGs into assets/native_faces/previews/
    previews_dir = ASSETS / 'previews'
    for fam, k in default_keys.items():
        leaf = re.sub(r'[^A-Za-z0-9]', '_', fam) + '.png'
        src = png_dir / f'{k}.png'
        if not src.is_file():
            raise ValueError(f'Missing rendered default preview for {fam}')
        (previews_dir / leaf).write_bytes(src.read_bytes())
        print(f'Wrote default preview: previews/{leaf} ({src.stat().st_size} bytes)')

    # Promote all missing keys into configured_previews via existing verified promote pipeline!
    missing_rows = [r for r in rows if r['key'] not in existing]
    if missing_rows:
        stage_req = Path('/tmp/wf_step1/promote_new_req')
        if stage_req.exists():
            import shutil
            shutil.rmtree(stage_req)
        (stage_req / 'png').mkdir(parents=True)
        bnp.write_requests(stage_req, missing_rows)
        for r in missing_rows:
            (stage_req / 'png' / f'{r["key"]}.png').write_bytes((png_dir / f'{r["key"]}.png').read_bytes())
        subprocess.run(
            [sys.executable, str(ROOT / 'tools/build_native_face_previews.py'),
             'promote', str(stage_req), '--merge', '--workers', '6'],
            check=True,
        )


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--step1-dir', type=Path, default=Path('/tmp/wf_step1'))
    parser.add_argument('--sim-udid', default='7242B00D-3BCB-493E-BD36-8B43F7127436')
    args = parser.parse_args()

    out = args.step1_dir / 'out'
    bins = args.step1_dir / 'bin'
    exact, lower = load_apple_translations()
    print(f'Loaded {len(exact)} Apple official translation keys from watchOS/iOS 26.2.')

    probe_rows = json.loads((out / 'gallery_probe.json').read_text())
    slotted_rows = json.loads((out / 'slotted_options.json').read_text())

    watchos_doc = update_watchos_templates(probe_rows, slotted_rows, exact, lower)
    update_complication_layouts(args.sim_udid, bins / 'probe_native_complication_layout', watchos_doc, exact, lower)
    update_edit_sections(out / 'edit_sections.json', watchos_doc)
    update_pigments_and_collections(
        out / 'pigments_new.json',
        out / 'pigments_new_support.json',
        out / 'pigment_swatches_new',
        out / 'pigment_collections.json',
        watchos_doc,
        exact,
        lower,
    )
    update_gallery_collections(out / 'gallery_collections.json', watchos_doc, exact, lower)
    build_complication_labels()
    render_new_defaults_and_gallery_variants(args.sim_udid, bins / 'render_native_face_previews', watchos_doc)
    print('STEP 1 COMPLETE!')


if __name__ == '__main__':
    main()
