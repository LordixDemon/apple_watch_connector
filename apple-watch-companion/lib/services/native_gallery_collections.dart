import 'dart:convert';
import 'package:flutter/services.dart';
import 'native_configured_previews.dart';
import 'native_face_gallery.dart';
import 'native_preview_worker_pool.dart';
import 'native_watch_face_archive.dart';

typedef NativeGalleryFamilyMeta = ({
  Map<String, dynamic> defaultConfig,
  bool requiresPhotos,
});

typedef DecodedNativeGalleryVariant = ({
  String family,
  String json,
  Map<String, dynamic> config,
  String? key,
});

typedef DecodedNativeGallerySection = ({
  Map<String, String> titles,
  List<DecodedNativeGalleryVariant> variants,
});

/// Native factory order and appearance presets. No simulator intents or identity.
abstract final class NativeGalleryCollections {
  static Future<List<NativeGallerySection>>? _loading;
  static Future<List<NativeGallerySection>> load() =>
      _loading ??= _load().catchError((Object e, StackTrace st) {
        _loading = null;
        Error.throwWithStackTrace(e, st);
      });
  static Future<List<NativeGallerySection>> _load() async {
    Future<ByteData> loadBytes(String path) async =>
        await rootBundle.load(path);

    final loaded = await Future.wait<Object>([
      NativeFaceGallery.load(),
      loadBytes('assets/native_faces/gallery_collections_26_2.json'),
    ]);
    final profiles = loaded[0] as List<NativeFaceTemplate>;
    final rawBytes = Uint8List.sublistView(loaded[1] as ByteData);
    if (rawBytes.length > 256 * 1024) {
      throw const FormatException('Gallery metadata exceeds limit.');
    }
    final familyMeta = <String, NativeGalleryFamilyMeta>{
      for (final p in profiles)
        p.family: (
          defaultConfig: p.defaultConfiguration,
          requiresPhotos: p.requiresPhotos,
        ),
    };
    final decoded = await NativePreviewWorkerPool.shared
        .decodeGalleryCollections(bytes: rawBytes, families: familyMeta);
    final sections = <NativeGallerySection>[
      for (final section in decoded)
        NativeGallerySection(section.titles, [
          for (final v in section.variants)
            NativeGalleryVariant._preparsed(
              NativeFaceGallery.profile(v.family)!,
              v.json,
              v.config,
              configurationKey: v.key,
            ),
        ]),
    ];
    final represented = sections
        .expand((s) => s.variants)
        .map((v) => v.template.family)
        .toSet();
    // Photos requires its live resource editor, never a simulator resource directory.
    for (final profile in profiles.where(
      (p) => p.requiresPhotos && !represented.contains(p.family),
    )) {
      sections.add(
        NativeGallerySection(profile.titles, [
          NativeGalleryVariant._preparsed(
            profile,
            profile.configurationJson,
            profile.defaultConfiguration,
            configurationKey: profile.defaultConfigurationKey,
          ),
        ]),
      );
    }
    return List.unmodifiable(sections);
  }

  /// Pure worker decoder: validates UTF-8 size, parses sections, freezes every
  /// variant configuration, and precomputes all 230 SHA-256 configuration keys
  /// off the UI thread.
  static List<DecodedNativeGallerySection> decodeRawSectionsFromBytes(
    Uint8List bytes,
    Map<String, NativeGalleryFamilyMeta> families,
  ) {
    if (bytes.length > 256 * 1024) {
      throw const FormatException('Gallery metadata exceeds limit.');
    }
    return _decodeRawSections(utf8.decode(bytes), (family) => families[family]);
  }

  static List<NativeGallerySection> decode(String raw) {
    final decoded = _decodeRawSections(raw, (family) {
      final profile = NativeFaceGallery.profile(family);
      if (profile == null) return null;
      return (
        defaultConfig: profile.defaultConfiguration,
        requiresPhotos: profile.requiresPhotos,
      );
    });
    return [
      for (final section in decoded)
        NativeGallerySection(section.titles, [
          for (final v in section.variants)
            NativeGalleryVariant._preparsed(
              NativeFaceGallery.profile(v.family)!,
              v.json,
              v.config,
              configurationKey: v.key,
            ),
        ]),
    ];
  }

  static List<DecodedNativeGallerySection> _decodeRawSections(
    String raw,
    NativeGalleryFamilyMeta? Function(String family) lookupFamily,
  ) {
    if (raw.length > 256 * 1024) {
      throw const FormatException('Gallery metadata exceeds limit.');
    }
    final data = jsonDecode(raw);
    if (data is! Map ||
        data['version'] != 1 ||
        data['sections'] is! List ||
        (data['sections'] as List).length > 128) {
      throw const FormatException('Invalid native gallery metadata.');
    }
    var total = 0;
    final result = <DecodedNativeGallerySection>[];
    for (final row in data['sections'] as List) {
      if (row is! Map ||
          row['titles'] is! Map ||
          row['variants'] is! List ||
          (row['variants'] as List).isEmpty ||
          (row['variants'] as List).length > 128) {
        throw const FormatException('Invalid native gallery section.');
      }
      final titles = <String, String>{};
      for (final entry in (row['titles'] as Map).entries) {
        if (entry.key is! String ||
            (entry.key as String).length > 32 ||
            entry.value is! String ||
            (entry.value as String).isEmpty ||
            (entry.value as String).length > 128) {
          throw const FormatException('Invalid native gallery localization.');
        }
        titles[entry.key as String] = entry.value as String;
      }
      if (!titles.containsKey('en') || titles.length > 64) {
        throw const FormatException('Missing gallery title.');
      }
      final variants = <DecodedNativeGalleryVariant>[];
      for (final item in row['variants'] as List) {
        if (++total > 1024 ||
            item is! Map ||
            item.keys.any(
              (k) => !const {'family', 'customization'}.contains(k),
            ) ||
            item['family'] is! String ||
            item['customization'] is! Map) {
          throw const FormatException('Invalid gallery variant.');
        }
        final family = item['family'] as String;
        final meta = lookupFamily(family);
        if (meta == null || meta.requiresPhotos) {
          throw const FormatException('Unavailable gallery family.');
        }
        final values = _customization(item['customization'], 0);
        final config = Map<String, dynamic>.of(meta.defaultConfig);
        config['customization'] = values;
        final json = jsonEncode(config);
        // Validate the exact existing resource-free family/archive boundary
        // without re-decoding the entire JSON payload twice per variant.
        if (json.length > NativeWatchFaceArchive.maxConfigurationBytes ||
            (json.length > NativeWatchFaceArchive.maxConfigurationBytes ~/ 4 &&
                utf8.encode(json).length >
                    NativeWatchFaceArchive.maxConfigurationBytes) ||
            NativeWatchFaceArchive.familyIdentity(config) != family ||
            config.containsKey('resource directory') ||
            !NativeFaceTemplate.hasAllowedCustomData(family, config)) {
          throw const FormatException(
            'Gallery preset does not match its native family.',
          );
        }
        final frozen =
            NativeGalleryVariant._freeze(config) as Map<String, dynamic>;
        final key = NativeConfiguredPreviews.keyFor(family, frozen);
        variants.add((family: family, json: json, config: frozen, key: key));
      }
      result.add((
        titles: Map.unmodifiable(titles),
        variants: List.unmodifiable(variants),
      ));
    }
    return result;
  }

  static Object _customization(Object? value, int depth) {
    if (depth > 8) {
      throw const FormatException('Gallery customization exceeds limit.');
    }
    if (value is String && value.length <= 256) return value;
    if (value is Map && value.length <= 64) {
      final result = <String, dynamic>{};
      for (final entry in value.entries) {
        if (entry.key is! String ||
            (entry.key as String).isEmpty ||
            (entry.key as String).length > 128) {
          throw const FormatException('Invalid gallery customization field.');
        }
        result[entry.key as String] = _customization(entry.value, depth + 1);
      }
      return result;
    }
    throw const FormatException('Invalid gallery customization value.');
  }
}

final class NativeGallerySection {
  final Map<String, String> titles;
  final List<NativeGalleryVariant> variants;
  NativeGallerySection(
    Map<String, String> titles,
    List<NativeGalleryVariant> variants,
  ) : titles = Map.unmodifiable(titles),
      variants = List.unmodifiable(variants);

  static String _languageCode(String locale) {
    for (var i = 0; i < locale.length; i++) {
      final c = locale.codeUnitAt(i);
      if (c == 0x2D /* - */ || c == 0x5F /* _ */ ) {
        return locale.substring(0, i);
      }
    }
    return locale;
  }

  String title(String locale) =>
      titles[locale] ?? titles[_languageCode(locale)] ?? titles['en']!;
}

final class NativeGalleryVariant {
  final NativeFaceTemplate template;
  final String configurationJson;
  final Map<String, dynamic>? _preparsed;
  final String? _precomputedKey;
  late final Map<String, dynamic> configuration =
      _preparsed ??
      (_freeze(jsonDecode(configurationJson)) as Map<String, dynamic>);
  late final String? configurationKey =
      _precomputedKey ??
      NativeConfiguredPreviews.keyFor(template.family, configuration);
  NativeGalleryVariant(this.template, this.configurationJson)
    : _preparsed = null,
      _precomputedKey = null;
  NativeGalleryVariant._preparsed(
    this.template,
    this.configurationJson,
    Map<String, dynamic> preparsed, {
    String? configurationKey,
  }) : _preparsed = preparsed,
       _precomputedKey = configurationKey;

  // Reused by every gallery view. Editors receive configurationJson and make
  // their own draft; a preview must never change a catalog preset.
  static Object? _freeze(Object? value) => switch (value) {
    Map map => Map<String, dynamic>.unmodifiable({
      for (final entry in map.entries)
        entry.key.toString(): _freeze(entry.value),
    }),
    List list => List<Object?>.unmodifiable(list.map(_freeze)),
    _ => value,
  };
}
