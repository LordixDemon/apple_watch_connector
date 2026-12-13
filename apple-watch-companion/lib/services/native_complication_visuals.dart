import 'dart:convert';
import 'dart:isolate';
import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';

/// Exact normalized complication slot bounds extracted from watchOS 26.2 NTKFaceView
/// (in 422x514 display space, with any CALayer contentTransform already resolved).
final class NativeSlotRect {
  final double nx;
  final double ny;
  final double nw;
  final double nh;
  final int hAlign;
  final int vAlign;
  final bool clips;

  const NativeSlotRect({
    required this.nx,
    required this.ny,
    required this.nw,
    required this.nh,
    this.hAlign = 1,
    this.vAlign = 1,
    this.clips = false,
  });

  factory NativeSlotRect.fromJson(Map<String, dynamic> json) => NativeSlotRect(
    nx: (json['nx'] as num).toDouble(),
    ny: (json['ny'] as num).toDouble(),
    nw: (json['nw'] as num).toDouble(),
    nh: (json['nh'] as num).toDouble(),
    hAlign: (json['hAlign'] as num?)?.toInt() ?? 1,
    vAlign: (json['vAlign'] as num?)?.toInt() ?? 1,
    clips: json['clips'] == true,
  );
}

/// Verified watchOS 26.2 built-in, bundle, Ultra, or WidgetKit complication entry
/// with genuine rendered watchOS artwork and localized App / Complication names.
final class NativeBuiltinComplication {
  static const _artworkPrefix = 'assets/native_faces/complication_artwork/';

  final String id;
  final String section;
  final Map<String, String> sectionTitles;
  final Map<String, String> labels;
  final List<int> supportedFamilies;
  final bool pickerEnabled;
  final Map<String, dynamic>? wire;
  final List<String> bundleIds;
  final List<String> apps;
  final List<String> widgetContainers;
  final List<String> widgetKinds;
  final Map<String, String> artwork;

  const NativeBuiltinComplication({
    required this.id,
    required this.section,
    required this.sectionTitles,
    required this.labels,
    required this.supportedFamilies,
    required this.pickerEnabled,
    required this.wire,
    required this.bundleIds,
    required this.apps,
    required this.widgetContainers,
    required this.widgetKinds,
    required this.artwork,
  });

  factory NativeBuiltinComplication.fromJson(Map<String, dynamic> json) {
    final matchers = json['matchers'] is Map
        ? Map<String, dynamic>.from(json['matchers'] as Map)
        : const <String, dynamic>{};
    List<String> strList(Object? v) => v is List
        ? List<String>.unmodifiable(v.whereType<String>())
        : const <String>[];
    return NativeBuiltinComplication(
      id: json['id'] as String,
      section: json['section'] as String,
      sectionTitles: Map<String, String>.unmodifiable(
        Map<String, String>.from(json['sectionTitles'] as Map),
      ),
      labels: Map<String, String>.unmodifiable(
        Map<String, String>.from(json['labels'] as Map),
      ),
      supportedFamilies: List<int>.unmodifiable(
        (json['supportedFamilies'] as List).map((v) => (v as num).toInt()),
      ),
      pickerEnabled: json['pickerEnabled'] == true,
      wire: json['wire'] is Map
          ? Map<String, dynamic>.unmodifiable(
              Map<String, dynamic>.from(json['wire'] as Map),
            )
          : null,
      bundleIds: strList(matchers['bundleIds']),
      apps: strList(matchers['apps']),
      widgetContainers: strList(matchers['widgetContainers']),
      widgetKinds: strList(matchers['widgetKinds']),
      artwork: json['artwork'] is Map
          ? Map<String, String>.unmodifiable(
              Map<String, String>.from(json['artwork'] as Map),
            )
          : const <String, String>{},
    );
  }

  static String _lang(String locale) =>
      locale.replaceAll('_', '-').split('-').first.toLowerCase();

  String title(String locale) =>
      labels[locale] ?? labels[_lang(locale)] ?? labels['en'] ?? id;

  String sectionTitle(String locale) =>
      sectionTitles[locale] ??
      sectionTitles[_lang(locale)] ??
      sectionTitles['en'] ??
      section;

  /// Best icon thumbnail for the grouped iOS complication picker list row.
  String? get thumbnailAsset {
    for (final key in const ['10', '12', '9', '11', '8_0', '3', '6', '106']) {
      final file = artwork[key];
      if (file != null) return '$_artworkPrefix$file';
    }
    if (artwork.isEmpty) return null;
    return '$_artworkPrefix${artwork.values.first}';
  }

  /// Resolves the exact watchOS 26.2 sprite asset for [slot] and its ranked [slotFamilies].
  /// For GraphicCorner (family 8), selects the exact bezel curvature matching the slot corner.
  String? artworkAssetForSlot(String slot, List<int>? slotFamilies) {
    if (artwork.isEmpty) return null;
    final cornerKey = _cornerKeyForSlot(slot);
    final candidates = <String>[];

    void addFamily(int family) {
      switch (family) {
        case 8:
          candidates.addAll([cornerKey, '8_0', '10', '12']);
        case 12:
          candidates.addAll(['12', '10', '9']);
        case 10:
          candidates.addAll(['10', '12', '9']);
        case 9:
          candidates.addAll(['9', '10', '12']);
        case 11:
          candidates.addAll(['11', '3', '10', '6']);
        case 100:
          candidates.addAll(['106', '6', '3', '10']);
        case 104:
          candidates.addAll(['3', '6', '11', '106']);
        case 106:
          candidates.addAll(['106', '10', '6', '3']);
        case 6:
          candidates.addAll(['6', '3', '106', '10']);
        case 3:
          candidates.addAll(['3', '6', '11', '106']);
        default:
          candidates.addAll(['$family', '10', '12', '3', '6']);
      }
    }

    if (slotFamilies != null && slotFamilies.isNotEmpty) {
      for (final f in slotFamilies) {
        addFamily(f);
      }
    } else {
      // Infer sensible default from slot name if template families are unknown.
      if (slot == 'top left' ||
          slot == 'top right' ||
          slot == 'bottom left' ||
          slot == 'bottom right') {
        addFamily(8);
      } else if (slot == 'center') {
        addFamily(11);
        addFamily(12);
      } else if (slot == 'bezel') {
        addFamily(9);
      } else if (slot == 'date') {
        addFamily(100);
      } else if (slot == 'subdial top') {
        addFamily(106);
      } else {
        addFamily(10);
      }
    }
    candidates.addAll(const ['10', '12', '11', '8_0', '3', '6', '106', '9']);

    for (final key in candidates) {
      final file = artwork[key];
      if (file != null) return '$_artworkPrefix$file';
    }
    return null;
  }

  static String _cornerKeyForSlot(String slot) {
    final s = slot.toLowerCase();
    if (s.contains('top') && s.contains('right')) return '8_1';
    if (s.contains('bottom') && s.contains('left')) return '8_2';
    if (s.contains('bottom') && s.contains('right')) return '8_3';
    return '8_0';
  }
}

final class _FamilySlotFrames {
  final Map<String, NativeSlotRect> defaults;
  final Map<String, Map<String, Map<String, NativeSlotRect>>> variants;

  const _FamilySlotFrames(this.defaults, this.variants);

  Map<String, NativeSlotRect> resolve(Object? customization) {
    if (variants.isEmpty || customization is! Map) return defaults;
    Map<String, NativeSlotRect>? merged;
    for (final entry in variants.entries) {
      final active = customization[entry.key];
      if (active is! String) continue;
      final override = entry.value[active];
      if (override == null || override.isEmpty) continue;
      merged ??= Map<String, NativeSlotRect>.from(defaults);
      merged.addAll(override);
    }
    return merged ?? defaults;
  }
}

/// Optional visual metadata for watchOS 26.2 complication rendering, grouped
/// picker sections, and localized official Apple watch face descriptions.
abstract final class NativeComplicationVisuals {
  static Future<void>? _loading;
  static bool _loaded = false;
  static Map<String, _FamilySlotFrames> _slotFrames = const {};
  static List<NativeBuiltinComplication> _builtins = const [];
  static Map<String, Map<String, String>> _descriptions = const {};
  static Map<String, NativeBuiltinComplication> _byBundleId = const {};
  static Map<String, NativeBuiltinComplication> _byApp = const {};
  static Map<String, NativeBuiltinComplication> _byWidgetKindExact = const {};
  static Map<String, NativeBuiltinComplication> _byWidgetContainer = const {};
  static Map<String, NativeBuiltinComplication> _byCanonicalWire = const {};

  static bool get isLoaded => _loaded;

  static Future<void> load() =>
      _loading ??= _load().catchError((Object e, StackTrace st) {
        _loading = null;
        Error.throwWithStackTrace(e, st);
      });

  static Future<void> _load() async {
    Future<ByteData> loadBytes(String path) async =>
        await rootBundle.load(path);

    final rawBuffers = await Future.wait<ByteData>([
      loadBytes('assets/native_faces/complication_slot_frames_26_2.json'),
      loadBytes('assets/native_faces/builtin_complications_26_2.json'),
      loadBytes('assets/native_faces/face_descriptions_26_2.json'),
    ]);

    final parsed = await compute(_parseComplicationVisuals, [
      for (final bd in rawBuffers)
        TransferableTypedData.fromList([Uint8List.sublistView(bd)]),
    ], debugLabel: 'NativeComplicationVisuals parse');
    _slotFrames = parsed.slotFrames;
    _builtins = parsed.builtins;
    _byBundleId = parsed.byBundleId;
    _byApp = parsed.byApp;
    _byWidgetKindExact = parsed.byWidgetKindExact;
    _byWidgetContainer = parsed.byWidgetContainer;
    _byCanonicalWire = parsed.byCanonicalWire;
    _descriptions = parsed.descriptions;
    _loaded = true;
  }

  static List<NativeBuiltinComplication> get builtinComplications => _builtins;

  static NativeBuiltinComplication? builtinForCanonicalWire(
    String canonicalWire,
  ) => _byCanonicalWire[canonicalWire];

  static String canonicalJson(Object? value) {
    Object? ordered(Object? item) {
      if (item is Map) {
        final keys = item.keys.whereType<String>().toList()..sort();
        return {for (final key in keys) key: ordered(item[key])};
      }
      if (item is List) return item.map(ordered).toList();
      return item;
    }

    return jsonEncode(ordered(value));
  }

  static String? faceDescription(String family, String locale) {
    final map = _descriptions[family];
    if (map == null) return null;
    final lang = locale.replaceAll('_', '-').split('-').first.toLowerCase();
    return map[locale] ?? map[lang] ?? map['en'];
  }

  static Map<String, NativeSlotRect> slotFrames(
    String family,
    Object? customization,
  ) {
    final base = _slotFrames[family]?.resolve(customization);
    if (base == null || base.isEmpty) return const {};
    // NTKLeghornFaceView (Waypoint) hides the corner occluded by the large
    // center complication (or hides center when position == 'none').
    if (family == 'bundle:com.apple.NTKLeghornFaceBundle' &&
        customization is Map) {
      final pos = customization['position']?.toString();
      final hidden = switch (pos) {
        'right' => 'bottom right',
        'left' => 'bottom left',
        'none' => 'center',
        _ => null,
      };
      if (hidden != null && base.containsKey(hidden)) {
        return Map<String, NativeSlotRect>.unmodifiable({
          for (final e in base.entries)
            if (e.key != hidden) e.key: e.value,
        });
      }
    }
    return base;
  }

  static bool hasPickableForFamilies(List<int> slotFamilies) {
    if (slotFamilies.isEmpty || _builtins.isEmpty) return false;
    for (final c in _builtins) {
      if (c.pickerEnabled &&
          c.wire != null &&
          slotFamilies.any(c.supportedFamilies.contains)) {
        return true;
      }
    }
    return false;
  }

  static List<NativeBuiltinComplication> pickableForFamilies(
    List<int> slotFamilies,
  ) {
    if (slotFamilies.isEmpty || _builtins.isEmpty) return const [];
    return [
      for (final c in _builtins)
        if (c.pickerEnabled &&
            c.wire != null &&
            slotFamilies.any(c.supportedFamilies.contains))
          c,
    ];
  }

  static bool isMonogramConfiguration(String slot, Object? value) {
    if (slot == 'monogram') return true;
    return value is Map &&
        value['app'] is String &&
        (value['app'] as String).toLowerCase() == 'monogram';
  }

  /// Matches any live Watch complication configuration (WidgetKit type=56,
  /// NTKBundleComplication, or legacy NTKComplication) to its verified watchOS
  /// visual/localization profile.
  static NativeBuiltinComplication? matchConfiguration(Object? value) {
    if (value is! Map || value.isEmpty || _builtins.isEmpty) return null;

    // 1. Exact bundle identifier match (e.g. com.apple.NanoCompass.complications.level)
    final bundleId = value['bundle identifier'];
    if (bundleId is String && bundleId.isNotEmpty) {
      final hit = _byBundleId[bundleId.toLowerCase()];
      if (hit != null) return hit;
    }

    // 2. WidgetKit descriptor match (exact kind -> substring kind -> container)
    final descriptor = value['descriptor'];
    if (descriptor is Map) {
      final kind = descriptor['kind'];
      if (kind is String && kind.isNotEmpty) {
        final lowerKind = kind.toLowerCase();
        final exact = _byWidgetKindExact[lowerKind];
        if (exact != null) return exact;
        for (final c in _builtins) {
          for (final pattern in c.widgetKinds) {
            if (lowerKind.contains(pattern.toLowerCase())) {
              return c;
            }
          }
        }
      }
      final container = descriptor['containerBundleIdentifier'];
      if (container is String && container.isNotEmpty) {
        final hit = _byWidgetContainer[container.toLowerCase()];
        if (hit != null) return hit;
      }
    }

    // 3. Legacy `app` token (e.g. battery, heartrate, alarm, stopwatch, monogram)
    final app = value['app'];
    if (app is String && app.isNotEmpty) {
      final lowerApp = app.toLowerCase();
      final hit = _byApp[lowerApp];
      if (hit != null) return hit;
      final containerHit = _byWidgetContainer[lowerApp];
      if (containerHit != null) return containerHit;
    }

    // 4. Bundle app identifier fallback
    final bundleApp = value['bundle app identifier'];
    if (bundleApp is String && bundleApp.isNotEmpty) {
      final hit = _byWidgetContainer[bundleApp.toLowerCase()];
      if (hit != null) return hit;
    }

    return null;
  }

  /// Returns the localized iOS Watch.app section header (App Name) for any
  /// Watch complication configuration, including 3rd-party Watch apps.
  static String sectionTitleForConfiguration(Object? value, String locale) {
    final matched = matchConfiguration(value);
    if (matched != null) return matched.sectionTitle(locale);
    if (value is Map) {
      final descriptor = value['descriptor'];
      final rawId =
          (descriptor is Map
              ? descriptor['containerBundleIdentifier']
              : null) ??
          value['bundle app identifier'] ??
          value['app'] ??
          value['bundle identifier'];
      if (rawId is String && rawId.trim().isNotEmpty) {
        return _humanizeBundleId(rawId.trim());
      }
    }
    return _otherSectionLabel(locale);
  }

  static final _camelBoundary = RegExp(r'([a-z])([A-Z])');

  static String _humanizeBundleId(String id) {
    final parts = id
        .split('.')
        .where(
          (p) =>
              p.isNotEmpty &&
              !const {
                'com',
                'org',
                'net',
                'io',
                'app',
                'apple',
                'watchkitapp',
                'watchapp',
                'watch',
                'widgets',
                'widget',
                'extension',
                'complications',
                'complication',
              }.contains(p.toLowerCase()),
        )
        .toList();
    if (parts.isEmpty) return id;
    var name = parts.last;
    if (name.startsWith('Nano') && name.length > 4) {
      name = name.substring(4);
    }
    // Split camelCase nicely (e.g. "VoiceMemos" -> "Voice Memos")
    final spaced = name.replaceAllMapped(
      _camelBoundary,
      (m) => '${m[1]} ${m[2]}',
    );
    return spaced[0].toUpperCase() + spaced.substring(1);
  }

  static String _otherSectionLabel(String locale) =>
      switch (locale.replaceAll('_', '-').split('-').first.toLowerCase()) {
        'ru' => 'Другие',
        'zh' => '其他',
        'ko' => '기타',
        _ => 'Other',
      };
}

({
  Map<String, _FamilySlotFrames> slotFrames,
  List<NativeBuiltinComplication> builtins,
  Map<String, NativeBuiltinComplication> byBundleId,
  Map<String, NativeBuiltinComplication> byApp,
  Map<String, NativeBuiltinComplication> byWidgetKindExact,
  Map<String, NativeBuiltinComplication> byWidgetContainer,
  Map<String, NativeBuiltinComplication> byCanonicalWire,
  Map<String, Map<String, String>> descriptions,
})
_parseComplicationVisuals(List<TransferableTypedData> results) {
  final sfDoc =
      jsonDecode(utf8.decode(results[0].materialize().asUint8List()))
          as Map<String, dynamic>;
  final sfRaw = sfDoc['families'] as Map<String, dynamic>;
  final frames = <String, _FamilySlotFrames>{};
  for (final entry in sfRaw.entries) {
    final fMap = entry.value as Map<String, dynamic>;
    final defRaw = fMap['default'] as Map<String, dynamic>? ?? const {};
    final defaults = Map<String, NativeSlotRect>.unmodifiable({
      for (final s in defRaw.entries)
        s.key: NativeSlotRect.fromJson(
          Map<String, dynamic>.from(s.value as Map),
        ),
    });
    final varRaw = fMap['variants'] as Map<String, dynamic>? ?? const {};
    final variants = <String, Map<String, Map<String, NativeSlotRect>>>{};
    for (final fieldEntry in varRaw.entries) {
      final optRaw = fieldEntry.value as Map<String, dynamic>;
      final optMap = <String, Map<String, NativeSlotRect>>{};
      for (final optEntry in optRaw.entries) {
        final rRaw = optEntry.value as Map<String, dynamic>;
        optMap[optEntry.key] = Map<String, NativeSlotRect>.unmodifiable({
          for (final s in rRaw.entries)
            s.key: NativeSlotRect.fromJson(
              Map<String, dynamic>.from(s.value as Map),
            ),
        });
      }
      variants[fieldEntry.key] = Map.unmodifiable(optMap);
    }
    frames[entry.key] = _FamilySlotFrames(defaults, Map.unmodifiable(variants));
  }

  final bcDoc =
      jsonDecode(utf8.decode(results[1].materialize().asUint8List()))
          as Map<String, dynamic>;
  final builtins = List<NativeBuiltinComplication>.unmodifiable([
    for (final row in bcDoc['complications'] as List)
      NativeBuiltinComplication.fromJson(Map<String, dynamic>.from(row as Map)),
  ]);
  final byBundleId = <String, NativeBuiltinComplication>{};
  final byApp = <String, NativeBuiltinComplication>{};
  final byWidgetKindExact = <String, NativeBuiltinComplication>{};
  final byWidgetContainer = <String, NativeBuiltinComplication>{};
  final byCanonicalWire = <String, NativeBuiltinComplication>{};
  for (final c in builtins) {
    final wire = c.wire;
    if (wire != null) {
      byCanonicalWire.putIfAbsent(
        NativeComplicationVisuals.canonicalJson(wire),
        () => c,
      );
    }
    for (final b in c.bundleIds) {
      byBundleId.putIfAbsent(b.toLowerCase(), () => c);
    }
    for (final a in c.apps) {
      byApp.putIfAbsent(a.toLowerCase(), () => c);
    }
    for (final k in c.widgetKinds) {
      byWidgetKindExact.putIfAbsent(k.toLowerCase(), () => c);
    }
    for (final ct in c.widgetContainers) {
      byWidgetContainer.putIfAbsent(ct.toLowerCase(), () => c);
    }
  }

  final descDoc =
      jsonDecode(utf8.decode(results[2].materialize().asUint8List()))
          as Map<String, dynamic>;
  final descRaw = descDoc['descriptions'] as Map<String, dynamic>;
  final descriptions = <String, Map<String, String>>{
    for (final e in descRaw.entries)
      e.key: Map<String, String>.unmodifiable(
        Map<String, String>.from(e.value as Map),
      ),
  };

  return (
    slotFrames: Map.unmodifiable(frames),
    builtins: builtins,
    byBundleId: Map.unmodifiable(byBundleId),
    byApp: Map.unmodifiable(byApp),
    byWidgetKindExact: Map.unmodifiable(byWidgetKindExact),
    byWidgetContainer: Map.unmodifiable(byWidgetContainer),
    byCanonicalWire: Map.unmodifiable(byCanonicalWire),
    descriptions: Map.unmodifiable(descriptions),
  );
}
