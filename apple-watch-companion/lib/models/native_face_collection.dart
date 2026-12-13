import 'dart:convert';
import 'package:flutter/foundation.dart';
import '../services/native_configured_previews.dart';
import '../services/native_watch_face_archive.dart';

/// Committed observations from the paired Watch, distinct from local designs.
class NativeWatchFace {
  static final Map<String, Map<String, dynamic>> _parsedConfigCache = {};
  static final Map<String, String?> _configKeyCache = {};

  final String id;
  final String bundle;
  final int configurationBytes;
  final String? configurationJson;
  final bool archiveAvailable;
  const NativeWatchFace(
    this.id,
    this.bundle,
    this.configurationBytes, {
    this.configurationJson,
    this.archiveAvailable = false,
  });

  /// A fresh copy preserves opaque native fields without exposing mutable observation state.
  Map<String, dynamic>? get configuration => configurationJson == null
      ? null
      : jsonDecode(configurationJson!) as Map<String, dynamic>;

  /// Read-only deeply frozen configuration reused by preview widgets to avoid
  /// re-running `jsonDecode` on every frame or telemetry tick.
  Map<String, dynamic>? get cachedConfiguration {
    final raw = configurationJson;
    if (raw == null) return null;
    final hit = _parsedConfigCache.remove(raw);
    if (hit != null) {
      _parsedConfigCache[raw] = hit;
      return hit;
    }
    final decoded = _freeze(jsonDecode(raw)) as Map<String, dynamic>;
    if (_parsedConfigCache.length >= 64) {
      _parsedConfigCache.remove(_parsedConfigCache.keys.first);
    }
    _parsedConfigCache[raw] = decoded;
    return decoded;
  }

  /// Cached preview lookup key for [cachedConfiguration], avoiding repeated
  /// canonical JSON + SHA-256 hashing across My Faces rebuilds.
  String? get cachedConfigurationKey {
    final raw = configurationJson;
    if (raw == null) return null;
    if (_configKeyCache.containsKey(raw)) {
      final hit = _configKeyCache.remove(raw);
      _configKeyCache[raw] = hit;
      return hit;
    }
    final config = cachedConfiguration;
    final family = config == null
        ? null
        : NativeWatchFaceArchive.familyIdentity(config);
    final key = family == null
        ? null
        : NativeConfiguredPreviews.keyFor(family, config);
    if (_configKeyCache.length >= 64) {
      _configKeyCache.remove(_configKeyCache.keys.first);
    }
    _configKeyCache[raw] = key;
    return key;
  }

  static Object? _freeze(Object? value) => switch (value) {
    Map<String, dynamic> map => Map<String, dynamic>.unmodifiable(
      map.map((key, v) => MapEntry(key, _freeze(v))),
    ),
    List list => List<Object?>.unmodifiable(list.map(_freeze)),
    _ => value,
  };

  bool get canCopyConfiguration => archiveAvailable;

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is NativeWatchFace &&
          id == other.id &&
          bundle == other.bundle &&
          configurationBytes == other.configurationBytes &&
          configurationJson == other.configurationJson &&
          archiveAvailable == other.archiveAvailable;

  @override
  int get hashCode => Object.hash(
    id,
    bundle,
    configurationBytes,
    configurationJson,
    archiveAvailable,
  );
}

class NativeFaceCollection {
  static final Map<String, Map<String, dynamic>> _parsedCatalogCache = {};
  static final Expando<List<String>> _displayOrderCache = Expando<List<String>>(
    'NativeFaceCollection.displayOrder',
  );
  static const int _maxCacheJsonChars = 512 * 1024;

  final bool connected;
  final String? pair;
  final String? epoch;
  final int? observedAt;
  final bool complete;
  final bool orderKnown;
  final bool selectionKnown;
  final String? selected;
  final List<String> ordered;
  final List<NativeWatchFace> faces;
  final String? complicationCatalogJson;
  final bool complicationCatalogComplete;
  const NativeFaceCollection({
    this.connected = false,
    this.pair,
    this.epoch,
    this.observedAt,
    this.complete = false,
    this.orderKnown = false,
    this.selectionKnown = false,
    this.selected,
    this.ordered = const [],
    this.faces = const [],
    this.complicationCatalogJson,
    this.complicationCatalogComplete = false,
  });

  bool get known => observedAt != null;
  Map<String, dynamic> get complicationCatalog =>
      complicationCatalogJson == null
      ? {}
      : jsonDecode(complicationCatalogJson!) as Map<String, dynamic>;

  /// Read-only cached complication catalog reused across all My Faces preview
  /// cards on the home tab without re-parsing JSON per card.
  Map<String, dynamic> get cachedComplicationCatalog {
    final raw = complicationCatalogJson;
    if (raw == null) return const {};
    final hit = _parsedCatalogCache.remove(raw);
    if (hit != null) {
      _parsedCatalogCache[raw] = hit;
      return hit;
    }
    final decoded = Map<String, dynamic>.unmodifiable(
      jsonDecode(raw) as Map<String, dynamic>,
    );
    if (_parsedCatalogCache.length >= 8) {
      _parsedCatalogCache.remove(_parsedCatalogCache.keys.first);
    }
    _parsedCatalogCache[raw] = decoded;
    return decoded;
  }

  /// Serializes a committed complete collection for instant display on cold
  /// start or reconnect before the Watch bridge republishes live state.
  /// Restored snapshots always carry `connected = false` and `epoch = null`
  /// so mutations remain gated on a live Watch session.
  String? toCacheJson() {
    if (!complete || pair == null || observedAt == null) return null;
    final payload = <String, dynamic>{
      'version': 1,
      'pair': pair,
      'observedAt': observedAt,
      'selected': selected,
      'ordered': ordered,
      'faces': [
        for (final f in faces)
          {
            'id': f.id,
            'bundle': f.bundle,
            'configurationBytes': f.configurationBytes,
            if (f.configurationJson != null)
              'configurationJson': f.configurationJson,
            'archiveAvailable': f.archiveAvailable,
          },
      ],
      if (complicationCatalogJson != null)
        'complicationCatalogJson': complicationCatalogJson,
      'complicationCatalogComplete': complicationCatalogComplete,
    };
    final encoded = jsonEncode(payload);
    if (encoded.length > _maxCacheJsonChars) {
      // Drop the optional complication catalog if the combined payload is huge.
      payload.remove('complicationCatalogJson');
      payload['complicationCatalogComplete'] = false;
      final slim = jsonEncode(payload);
      return slim.length <= _maxCacheJsonChars ? slim : null;
    }
    return encoded;
  }

  /// Decodes a locally cached My Faces snapshot saved by [toCacheJson].
  /// Returns `null` on missing, corrupt, or oversized data.
  static NativeFaceCollection? fromCacheJson(String? raw) {
    if (raw == null || raw.isEmpty || raw.length > _maxCacheJsonChars) {
      return null;
    }
    try {
      final data = jsonDecode(raw);
      if (data is! Map || data['version'] != 1) return null;
      final pair = data['pair'];
      final stamp = data['observedAt'];
      final orderRaw = data['ordered'];
      final facesRaw = data['faces'];
      if (!_isUuid(pair) ||
          stamp is! int ||
          stamp <= 0 ||
          stamp > 8640000000000000 ||
          orderRaw is! List ||
          orderRaw.length > 256 ||
          facesRaw is! List ||
          facesRaw.length > 256) {
        return null;
      }
      final ids = <String>{};
      final faces = <NativeWatchFace>[];
      for (final row in facesRaw) {
        if (row is! Map ||
            !_isUuid(row['id']) ||
            !ids.add(row['id'] as String) ||
            row['bundle'] is! String ||
            (row['bundle'] as String).length > 255 ||
            (row['bundle'] as String).contains('\u0000') ||
            row['configurationBytes'] is! int ||
            (row['configurationBytes'] as int) < 1 ||
            (row['configurationBytes'] as int) > 131072) {
          return null;
        }
        final cfgJson = row['configurationJson'];
        if (cfgJson != null) {
          if (cfgJson is! String || cfgJson.length > 131072) return null;
          final decoded = jsonDecode(cfgJson);
          if (decoded is! Map ||
              (decoded['bundle id'] ?? '') != row['bundle']) {
            return null;
          }
        }
        faces.add(
          NativeWatchFace(
            row['id'] as String,
            row['bundle'] as String,
            row['configurationBytes'] as int,
            configurationJson: cfgJson as String?,
            archiveAvailable: row['archiveAvailable'] == true,
          ),
        );
      }
      if (orderRaw.any((id) => !_isUuid(id)) ||
          orderRaw.toSet().length != orderRaw.length) {
        return null;
      }
      final ordered = List<String>.unmodifiable(orderRaw.cast<String>());
      if (ordered.any((id) => !ids.contains(id))) return null;
      final selRaw = data['selected'];
      if (selRaw != null && (!_isUuid(selRaw) || !ordered.contains(selRaw))) {
        return null;
      }
      if (ordered.isNotEmpty && selRaw == null) return null;
      String? catalogJson;
      final rawCat = data['complicationCatalogJson'];
      if (rawCat is String && rawCat.length <= 256 * 1024) {
        final decoded = jsonDecode(rawCat);
        if (decoded is Map<String, dynamic> && decoded.length <= 1024) {
          catalogJson = rawCat;
        }
      }
      return NativeFaceCollection(
        connected: false,
        pair: pair as String,
        epoch: null,
        observedAt: stamp,
        complete: true,
        orderKnown: true,
        selectionKnown: selRaw != null,
        selected: selRaw as String?,
        ordered: ordered,
        faces: List.unmodifiable(faces),
        complicationCatalogJson: catalogJson,
        complicationCatalogComplete:
            catalogJson != null && data['complicationCatalogComplete'] == true,
      );
    } catch (_) {
      return null;
    }
  }

  static final _uuid = RegExp(
    r'^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$',
  );
  static bool _isUuid(dynamic value) =>
      value is String && _uuid.hasMatch(value);

  factory NativeFaceCollection.fromBridge(Map<dynamic, dynamic> data) {
    final connected = data['connected'] == true;
    NativeFaceCollection unknown() => NativeFaceCollection(
      connected: connected,
      pair: connected && _isUuid(data['faceCollectionPair'])
          ? data['faceCollectionPair'] as String
          : null,
      epoch: connected && _isUuid(data['faceCollectionEpoch'])
          ? data['faceCollectionEpoch'] as String
          : null,
    );
    if (!connected || data['faceCollectionKnown'] != true) return unknown();
    final stamp = data['faceCollectionObservedAt'];
    final rows = data['faceCollectionFaces'];
    final order = data['faceCollectionOrder'];
    if (!_isUuid(data['faceCollectionPair']) ||
        !_isUuid(data['faceCollectionEpoch']) ||
        stamp is! int ||
        stamp <= 0 ||
        stamp > 8640000000000000 ||
        rows is! List ||
        rows.length > 256 ||
        order is! List ||
        order.length > 256 ||
        data['faceCollectionComplete'] is! bool ||
        data['faceCollectionOrderKnown'] is! bool ||
        data['faceCollectionSelectionKnown'] is! bool) {
      return unknown();
    }
    final faces = <NativeWatchFace>[];
    final ids = <String>{};
    for (final row in rows) {
      if (row is! Map ||
          !_isUuid(row['id']) ||
          !ids.add(row['id'] as String) ||
          row['bundle'] is! String ||
          (row['bundle'] as String).length > 255 ||
          (row['bundle'] as String).contains('\u0000') ||
          row['configurationBytes'] is! int ||
          (row['configurationBytes'] as int) < 1 ||
          (row['configurationBytes'] as int) > 131072) {
        return unknown();
      }
      String? configuration;
      final raw = row['configuration'];
      if (raw != null) {
        if (raw is! Uint8List || raw.length != row['configurationBytes']) {
          return unknown();
        }
        try {
          configuration = utf8.decode(raw);
          final decoded = jsonDecode(configuration);
          if (decoded is! Map ||
              (decoded['bundle id'] ?? '') != row['bundle']) {
            return unknown();
          }
        } on FormatException {
          return unknown();
        }
      }
      faces.add(
        NativeWatchFace(
          row['id'] as String,
          row['bundle'] as String,
          row['configurationBytes'] as int,
          configurationJson: configuration,
          archiveAvailable: row['archiveAvailable'] == true,
        ),
      );
    }
    if (order.any((id) => !_isUuid(id)) ||
        order.toSet().length != order.length) {
      return unknown();
    }
    final ordered = List<String>.from(order);
    final selectionKnown = data['faceCollectionSelectionKnown'] == true;
    final selected = selectionKnown ? data['activeFaceId'] : null;
    if (selectionKnown && selected != '' && !_isUuid(selected)) {
      return unknown();
    }
    final orderKnown = data['faceCollectionOrderKnown'] == true;
    final complete = data['faceCollectionComplete'] == true;
    if (complete &&
        (!orderKnown ||
            ordered.any((id) => !ids.contains(id)) ||
            ordered.isNotEmpty &&
                (!selectionKnown || !ordered.contains(selected)))) {
      return unknown();
    }
    String? catalog;
    final rawCatalog = data['faceComplicationCatalog'];
    if (rawCatalog is Uint8List && rawCatalog.length <= 256 * 1024) {
      try {
        final decoded = utf8.decode(rawCatalog);
        final value = jsonDecode(decoded);
        if (value is Map<String, dynamic> && value.length <= 1024) {
          catalog = decoded;
        }
      } on FormatException {
        /* Optional metadata never invalidates face facts. */
      }
    }
    return NativeFaceCollection(
      connected: connected,
      pair: data['faceCollectionPair'] as String,
      epoch: data['faceCollectionEpoch'] as String,
      observedAt: stamp,
      complete: complete,
      orderKnown: orderKnown,
      selectionKnown: selectionKnown,
      selected: selected is String && selected.isNotEmpty ? selected : null,
      ordered: List.unmodifiable(ordered),
      faces: List.unmodifiable(faces),
      complicationCatalogJson: catalog,
      complicationCatalogComplete:
          catalog != null && data['faceComplicationCatalogComplete'] == true,
    );
  }

  List<String> get displayOrder {
    if (ordered.isEmpty && faces.isEmpty) return const [];
    final cached = _displayOrderCache[this];
    if (cached != null) return cached;
    final seen = ordered.toSet();
    final computed = List<String>.unmodifiable([
      ...ordered,
      for (final face in faces)
        if (!seen.contains(face.id)) face.id,
    ]);
    _displayOrderCache[this] = computed;
    return computed;
  }

  NativeWatchFace? face(String id) {
    for (final face in faces) {
      if (face.id == id) return face;
    }
    return null;
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is NativeFaceCollection &&
          connected == other.connected &&
          pair == other.pair &&
          epoch == other.epoch &&
          observedAt == other.observedAt &&
          complete == other.complete &&
          orderKnown == other.orderKnown &&
          selectionKnown == other.selectionKnown &&
          selected == other.selected &&
          complicationCatalogJson == other.complicationCatalogJson &&
          complicationCatalogComplete == other.complicationCatalogComplete &&
          listEquals(ordered, other.ordered) &&
          listEquals(faces, other.faces);

  @override
  int get hashCode => Object.hash(
    connected,
    pair,
    epoch,
    observedAt,
    complete,
    orderKnown,
    selectionKnown,
    selected,
    complicationCatalogJson,
    complicationCatalogComplete,
    Object.hashAll(ordered),
    Object.hashAll(faces),
  );
}
