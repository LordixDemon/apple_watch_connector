import 'dart:async';
import 'dart:collection';
import 'dart:convert';
import 'package:crypto/crypto.dart';
import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';
import 'native_configured_previews.dart';
import 'native_face_pigment.dart';
import 'native_preview_decode_queue.dart';
import 'native_preview_worker_pool.dart';

const nativeComponentShardedManifestAsset =
    'assets/native_faces/component_previews_sharded.json';
const _maxShardDocumentBytes = 2 * 1024 * 1024;
final _hex64 = RegExp(r'^[a-f0-9]{64}$');
final _hex2 = RegExp(r'^[a-f0-9]{2}$');
final _nfcLeaf = RegExp(r'^[a-f0-9]{64}\.nfc$');
final _percentPattern = RegExp(r'^(0|[1-9][0-9]?|100)$');
final _customRolePattern = RegExp(r'^g_[a-f0-9]{16}$');
final _shardAssetPattern = RegExp(
  r'^assets/native_faces/component_preview_indexes/([a-f0-9]{64})\.json$',
);

final class _PendingComponentShardFlight {
  final Completer<Map<String, NativeComponentPreviewDefinition>> completer =
      Completer<Map<String, NativeComponentPreviewDefinition>>();
  final List<bool Function()?> waiters = [];
  bool started = false;

  bool get isStillNeeded => waiters.any((fn) => fn == null || fn());
}

/// Only explicitly validated native style/base pairs can use a component program.
/// Unknown fields, colors, styles and noncanonical fractions never match it.
abstract final class NativeComponentPreviews {
  static Future<void>? _loading;
  static bool _loaded = false;
  static Map<String, NativeComponentPreviewDefinition> _entries = {};
  static Set<String> _fields = {};

  // Optional lazy 256-shard catalog (v2) for multi-family NFCP v1 previews.
  static NativeComponentShardIndex? _shardIndex;
  static final Map<String, Map<String, NativeComponentPreviewDefinition>>
  _shardCache = {};
  // Bounded LRU memo remembering both hits and misses across shard evictions
  // so scrolling past the 85% non-component faces never reloads evicted shards.
  static final Map<String, NativeComponentPreviewDefinition?> _memo = {};
  static final Map<String, _PendingComponentShardFlight> _flights = {};
  static final Queue<String> _pending = Queue<String>();
  static int _active = 0;
  static int _cacheBytes = 0;
  static const int _maxCachedShards = 128;
  static const int _maxCachedBytes = 8 * 1024 * 1024;
  static const int _maxMemoEntries = 1024;

  static bool get isLoaded => _loaded;

  @visibleForTesting
  static void resetForTesting() {
    _loading = null;
    _loaded = false;
    _entries = {};
    _fields = {};
    _shardIndex = null;
    _shardCache.clear();
    _memo.clear();
    _flights.clear();
    _pending.clear();
    _active = 0;
    _cacheBytes = 0;
  }

  static Future<void> load() =>
      _loading ??= _load().catchError((Object e, StackTrace st) {
        _loading = null;
        Error.throwWithStackTrace(e, st);
      });

  static Future<void> _load() async {
    final text = await rootBundle.loadString(
      'assets/native_faces/component_previews/catalog.json',
    );
    final entries = decodeManifest(text);
    final fields = entries.values.map((entry) => entry.field).toSet();
    NativeComponentShardIndex? shardIndex;
    try {
      final raw = Uint8List.sublistView(
        await rootBundle.load(nativeComponentShardedManifestAsset),
      );
      shardIndex = await NativePreviewWorkerPool.shared
          .decodeComponentShardIndex(raw);
      fields.addAll(shardIndex.fields);
    } catch (_) {
      // Sharded component index is optional; v1 catalog remains operational.
      shardIndex = null;
    }
    _entries = entries;
    _shardIndex = shardIndex;
    _fields = Set.unmodifiable(fields);
    _loaded = true;
  }

  static Map<String, NativeComponentPreviewDefinition> decodeManifest(
    String text,
  ) {
    if (text.length > 128 * 1024) {
      throw const FormatException('Native component catalog exceeded.');
    }
    final data = jsonDecode(text);
    if (data is! Map ||
        data['version'] != 1 ||
        data['entries'] is! Map ||
        data['entries'].length > 128) {
      throw const FormatException('Invalid native component catalog.');
    }
    final entries = <String, NativeComponentPreviewDefinition>{};
    for (final entry in (data['entries'] as Map).entries) {
      if (entry.key is! String || !_hex64.hasMatch(entry.key as String)) {
        throw const FormatException('Invalid native component style identity.');
      }
      entries[entry.key as String] = NativeComponentPreviewDefinition.fromJson(
        entry.value,
      );
    }
    return Map.unmodifiable(entries);
  }

  static Map<String, NativeComponentPreviewDefinition> decodeShard(
    Uint8List bytes, {
    required String expectedPrefix,
    required String expectedSha256,
    required int expectedCount,
    required int expectedBytes,
  }) {
    if (bytes.length != expectedBytes ||
        bytes.length > _maxShardDocumentBytes ||
        sha256.convert(bytes).toString() != expectedSha256) {
      throw const FormatException('Native component shard identity mismatch.');
    }
    final data = jsonDecode(utf8.decode(bytes));
    if (data is! Map ||
        data['version'] != 2 ||
        data['prefix'] != expectedPrefix ||
        data['assets'] is! List ||
        data['entries'] is! Map) {
      throw const FormatException('Invalid native component shard.');
    }
    final rawAssets = data['assets'] as List;
    if (rawAssets.length > 4096) {
      throw const FormatException(
        'Native component shard asset table exceeded.',
      );
    }
    final assets = <String>[];
    for (final leaf in rawAssets) {
      if (leaf is! String || !_nfcLeaf.hasMatch(leaf)) {
        throw const FormatException('Invalid native component shard asset.');
      }
      assets.add(leaf);
    }
    final rawEntries = data['entries'] as Map;
    if (rawEntries.length != expectedCount || rawEntries.length > 10000) {
      throw const FormatException('Native component shard count mismatch.');
    }
    final entries = <String, NativeComponentPreviewDefinition>{};
    for (final entry in rawEntries.entries) {
      final key = entry.key;
      if (key is! String ||
          !_hex64.hasMatch(key) ||
          !key.startsWith(expectedPrefix)) {
        throw const FormatException(
          'Native component shard membership mismatch.',
        );
      }
      entries[key] = NativeComponentPreviewDefinition.fromShardJson(
        entry.value,
        assets,
      );
    }
    return Map.unmodifiable(entries);
  }

  static List<({String field, String base, String token, String identity})>
  _candidates(
    String family,
    Map<String, dynamic>? configuration,
    Iterable<String> fields, {
    String? configurationKey,
  }) {
    final custom = configuration?['customization'];
    if (custom is! Map<String, dynamic>) return const [];
    final result =
        <({String field, String base, String token, String identity})>[];
    for (final field in fields) {
      final token = custom[field];
      if (token is! String) continue;
      final colon = token.indexOf(':');
      final base = colon < 0 ? token : token.substring(0, colon);
      // When the token has no shade fraction, replacing field with base is a
      // no-op, so identity equals configurationKey with zero SHA-256 overhead.
      final identity = colon < 0 && configurationKey != null
          ? configurationKey
          : NativeConfiguredPreviews.configurationKey(family, {
              ...custom,
              field: base,
            });
      result.add((field: field, base: base, token: token, identity: identity));
    }
    return result;
  }

  static void _remember(
    String identity,
    NativeComponentPreviewDefinition? def,
  ) {
    _memo.remove(identity);
    _memo[identity] = def;
    while (_memo.length > _maxMemoEntries) {
      _memo.remove(_memo.keys.first);
    }
  }

  static NativeComponentPreviewRequest? _evaluate(
    NativeComponentPreviewDefinition definition,
    String field,
    String base,
    String token,
  ) {
    if (definition.field != field || definition.base != base) return null;
    if (definition.fixedColors != null) {
      // Fixed-color entries never accept shade fractions.
      if (token != base) return null;
      return NativeComponentPreviewRequest(
        definition.asset,
        definition.fixedColors!,
      );
    }
    final percent = definition.palettes.first.percentFor(token);
    if (percent == null) return null;
    final colors = <double>[];
    for (final palette in definition.palettes) {
      final color = palette.colorAt(percent);
      colors.addAll([color.r, color.g, color.b]);
    }
    return NativeComponentPreviewRequest(
      definition.asset,
      definition.percentColors[percent] ?? colors,
    );
  }

  static NativeComponentPreviewRequest? resolve(
    String family,
    Map<String, dynamic>? configuration, {
    Map<String, NativeComponentPreviewDefinition>? entries,
    String? configurationKey,
  }) {
    final fields = entries == null
        ? _fields
        : entries.values.map((entry) => entry.field).toSet();
    final candidates = _candidates(
      family,
      configuration,
      fields,
      configurationKey: configurationKey,
    );
    if (candidates.isEmpty) return null;
    final catalog = entries ?? _entries;
    for (final c in candidates) {
      final direct = catalog[c.identity];
      if (direct != null) {
        final matched = _evaluate(direct, c.field, c.base, c.token);
        if (matched != null) return matched;
      }
      if (entries == null && _shardIndex != null) {
        if (_memo.containsKey(c.identity)) {
          final memoDef = _memo.remove(c.identity);
          _memo[c.identity] = memoDef;
          if (memoDef != null) {
            final matched = _evaluate(memoDef, c.field, c.base, c.token);
            if (matched != null) return matched;
          }
          continue;
        }
        final prefix = c.identity.substring(0, 2);
        final cached = _shardCache.remove(prefix);
        if (cached != null) {
          _shardCache[prefix] = cached;
          final def = cached[c.identity];
          _remember(c.identity, def);
          if (def != null) {
            final matched = _evaluate(def, c.field, c.base, c.token);
            if (matched != null) return matched;
          }
        }
      }
    }
    return null;
  }

  static bool isResolved(
    String family,
    Map<String, dynamic>? configuration, {
    String? configurationKey,
  }) {
    if (!_loaded) return false;
    final index = _shardIndex;
    if (index == null) return true;
    final candidates = _candidates(
      family,
      configuration,
      _fields,
      configurationKey: configurationKey,
    );
    if (candidates.isEmpty) return true;
    for (final c in candidates) {
      if (_entries.containsKey(c.identity) || _memo.containsKey(c.identity)) {
        continue;
      }
      final prefix = c.identity.substring(0, 2);
      if (index.shards.containsKey(prefix) &&
          !_shardCache.containsKey(prefix)) {
        return false;
      }
    }
    return true;
  }

  static Future<NativeComponentPreviewRequest?> resolveAsync(
    String family,
    Map<String, dynamic>? configuration, {
    String? configurationKey,
    bool Function()? shouldRun,
    bool prioritize = false,
  }) async {
    if (shouldRun != null && !shouldRun()) {
      throw const NativePreviewCancelledException();
    }
    await load();
    if (shouldRun != null && !shouldRun()) {
      throw const NativePreviewCancelledException();
    }
    final sync = resolve(
      family,
      configuration,
      configurationKey: configurationKey,
    );
    if (sync != null) return sync;
    final index = _shardIndex;
    if (index == null) return null;
    for (final c in _candidates(
      family,
      configuration,
      _fields,
      configurationKey: configurationKey,
    )) {
      if (shouldRun != null && !shouldRun()) {
        throw const NativePreviewCancelledException();
      }
      if (_memo.containsKey(c.identity)) {
        final memoDef = _memo[c.identity];
        if (memoDef != null) {
          final matched = _evaluate(memoDef, c.field, c.base, c.token);
          if (matched != null) return matched;
        }
        continue;
      }
      final prefix = c.identity.substring(0, 2);
      if (!index.shards.containsKey(prefix)) {
        _remember(c.identity, null);
        continue;
      }
      final shard = await _loadShard(
        prefix,
        shouldRun: shouldRun,
        prioritize: prioritize,
      );
      final def = shard[c.identity];
      _remember(c.identity, def);
      if (shouldRun != null && !shouldRun()) {
        throw const NativePreviewCancelledException();
      }
      if (def != null) {
        final matched = _evaluate(def, c.field, c.base, c.token);
        if (matched != null) return matched;
      }
    }
    return null;
  }

  static Future<Map<String, NativeComponentPreviewDefinition>> _loadShard(
    String prefix, {
    bool Function()? shouldRun,
    bool prioritize = false,
  }) {
    final cached = _shardCache.remove(prefix);
    if (cached != null) {
      _shardCache[prefix] = cached;
      return SynchronousFuture(cached);
    }
    if (shouldRun != null && !shouldRun()) {
      return Future.error(const NativePreviewCancelledException());
    }
    _pruneCancelled();
    var flight = _flights[prefix];
    if (flight == null) {
      flight = _PendingComponentShardFlight()..waiters.add(shouldRun);
      _flights[prefix] = flight;
      if (prioritize) {
        _pending.addFirst(prefix);
      } else {
        _pending.addLast(prefix);
      }
      _pump();
    } else {
      flight.waiters.add(shouldRun);
      if (prioritize && !flight.started && _pending.remove(prefix)) {
        _pending.addFirst(prefix);
      }
    }
    return flight.completer.future;
  }

  static void _pruneCancelled() {
    if (_pending.isEmpty) return;
    final survivors = <String>[];
    while (_pending.isNotEmpty) {
      final prefix = _pending.removeFirst();
      final flight = _flights[prefix];
      if (flight == null) continue;
      if (!flight.isStillNeeded) {
        _flights.remove(prefix);
        if (!flight.completer.isCompleted) {
          flight.completer.completeError(
            const NativePreviewCancelledException(),
          );
        }
      } else {
        survivors.add(prefix);
      }
    }
    for (final prefix in survivors) {
      _pending.addLast(prefix);
    }
  }

  static void _pump() {
    while (_active < 2 && _pending.isNotEmpty) {
      final prefix = _pending.removeFirst();
      final flight = _flights[prefix];
      if (flight == null) continue;
      if (!flight.isStillNeeded) {
        _flights.remove(prefix);
        if (!flight.completer.isCompleted) {
          flight.completer.completeError(
            const NativePreviewCancelledException(),
          );
        }
        continue;
      }
      flight.started = true;
      _active++;
      unawaited(_readShard(prefix, flight));
    }
  }

  static Future<void> _readShard(
    String prefix,
    _PendingComponentShardFlight flight,
  ) async {
    final ref = _shardIndex!.shards[prefix]!;
    try {
      final bytes = Uint8List.sublistView(await rootBundle.load(ref.asset));
      final decoded = await NativePreviewWorkerPool.shared.decodeComponentShard(
        bytes: bytes,
        expectedPrefix: ref.prefix,
        expectedSha256: ref.sha256,
        expectedCount: ref.count,
        expectedBytes: ref.bytes,
      );
      if (_shardCache.remove(prefix) == null) {
        _cacheBytes += ref.bytes;
      }
      _shardCache[prefix] = decoded;
      while (_shardCache.length > _maxCachedShards ||
          _cacheBytes > _maxCachedBytes) {
        final first = _shardCache.keys.first;
        _shardCache.remove(first);
        _cacheBytes -= _shardIndex!.shards[first]!.bytes;
      }
      flight.completer.complete(decoded);
    } catch (error, stack) {
      flight.completer.completeError(error, stack);
    } finally {
      _flights.remove(prefix);
      _active--;
      _pump();
    }
  }

  static NativeComponentShardIndex decodeShardIndex(Uint8List bytes) {
    if (bytes.length > 128 * 1024) {
      throw const FormatException('Native component shard index too large.');
    }
    final data = jsonDecode(utf8.decode(bytes));
    if (data is! Map ||
        data['version'] != 2 ||
        data['fields'] is! List ||
        data['shards'] is! Map ||
        (data['shards'] as Map).length > 256) {
      throw const FormatException('Invalid native component shard index.');
    }
    final fields = <String>{};
    for (final f in data['fields'] as List) {
      if (f is! String || f.isEmpty || f.length > 64) {
        throw const FormatException('Invalid native component index field.');
      }
      fields.add(f);
    }
    final shards = <String, NativeComponentShardRef>{};
    for (final entry in (data['shards'] as Map).entries) {
      final prefix = entry.key;
      final row = entry.value;
      if (prefix is! String ||
          !_hex2.hasMatch(prefix) ||
          row is! Map ||
          row['asset'] is! String ||
          row['count'] is! int ||
          row['count'] < 1 ||
          row['count'] > 10000 ||
          row['bytes'] is! int ||
          row['bytes'] < 1 ||
          row['bytes'] > _maxShardDocumentBytes) {
        throw const FormatException('Invalid native component shard entry.');
      }
      final match = _shardAssetPattern.firstMatch(row['asset'] as String);
      if (match == null) {
        throw const FormatException('Invalid native component shard path.');
      }
      shards[prefix] = NativeComponentShardRef(
        prefix,
        row['asset'] as String,
        match.group(1)!,
        row['count'] as int,
        row['bytes'] as int,
      );
    }
    return NativeComponentShardIndex(
      Set.unmodifiable(fields),
      Map.unmodifiable(shards),
    );
  }
}

final class NativeComponentShardRef {
  final String prefix, asset, sha256;
  final int count, bytes;
  const NativeComponentShardRef(
    this.prefix,
    this.asset,
    this.sha256,
    this.count,
    this.bytes,
  );
}

final class NativeComponentShardIndex {
  final Set<String> fields;
  final Map<String, NativeComponentShardRef> shards;
  const NativeComponentShardIndex(this.fields, this.shards);
}

final class NativeComponentPreviewRequest {
  NativeComponentPreviewRequest(this.asset, Iterable<double> colors)
    : colors = List.unmodifiable(colors);
  final String asset;
  final List<double> colors;
}

final class NativeComponentPreviewDefinition {
  const NativeComponentPreviewDefinition._(
    this.field,
    this.base,
    this.asset,
    this.palettes,
    this.percentColors,
    this.fixedColors,
  );
  final String field, base, asset;
  final List<NativeFacePigment> palettes;
  final Map<int, List<double>> percentColors;
  final List<double>? fixedColors;

  static List<double> _parseRgbList(Object? raw, int expectedRoles) {
    if (raw is! List || raw.length != expectedRoles * 3) {
      throw const FormatException('Invalid native component color vector.');
    }
    final out = <double>[];
    for (final v in raw) {
      if (v is! num || !v.isFinite || v < 0 || v > 1) {
        throw const FormatException('Invalid native component channel.');
      }
      out.add(v.toDouble());
    }
    return List.unmodifiable(out);
  }

  factory NativeComponentPreviewDefinition.fromShardJson(
    Object? value,
    List<String> assets,
  ) {
    if (value is! Map ||
        value['f'] is! String ||
        (value['f'] as String).isEmpty ||
        (value['f'] as String).length > 64 ||
        value['b'] is! String ||
        (value['b'] as String).isEmpty ||
        (value['b'] as String).length > 256 ||
        value['a'] is! int ||
        (value['a'] as int) < 0 ||
        (value['a'] as int) >= assets.length ||
        value['r'] is! int ||
        (value['r'] as int) < 1 ||
        (value['r'] as int) > 4) {
      throw const FormatException('Invalid native component shard record.');
    }
    final field = value['f'] as String;
    final base = value['b'] as String;
    final asset =
        'assets/native_faces/component_previews/${assets[value['a'] as int]}';
    final roles = value['r'] as int;
    final hasColor = value.containsKey('c');
    final hasStops = value.containsKey('s');
    if (hasColor == hasStops) {
      throw const FormatException(
        'Native component record must declare either fixed color or shade stops.',
      );
    }
    if (hasColor) {
      return NativeComponentPreviewDefinition._(
        field,
        base,
        asset,
        const [],
        const {},
        _parseRgbList(value['c'], roles),
      );
    }
    final rawStops = value['s'];
    if (rawStops is! List || rawStops.length != roles) {
      throw const FormatException('Invalid native component shade stops.');
    }
    final palettes = <NativeFacePigment>[];
    for (final roleStops in rawStops) {
      if (roleStops is! List || roleStops.length != 3) {
        throw const FormatException('Invalid native component stop count.');
      }
      final rgbaStops = <List<double>>[];
      for (final stop in roleStops) {
        final rgb = _parseRgbList(stop, 1);
        rgbaStops.add([rgb[0], rgb[1], rgb[2], 1.0]);
      }
      palettes.add(
        NativeFacePigment.fromJson({
          'rgba': rgbaStops[1],
          'stops': rgbaStops,
          'base': base,
          'percent': 50,
        }),
      );
    }
    final rawOverrides = value['p'] ?? const {};
    if (rawOverrides is! Map || rawOverrides.length > 101) {
      throw const FormatException('Invalid native component shade overrides.');
    }
    final overrides = <int, List<double>>{};
    for (final entry in rawOverrides.entries) {
      if (entry.key is! String ||
          !_percentPattern.hasMatch(entry.key as String)) {
        throw const FormatException('Invalid native component shade fraction.');
      }
      overrides[int.parse(entry.key as String)] = _parseRgbList(
        entry.value,
        roles,
      );
    }
    return NativeComponentPreviewDefinition._(
      field,
      base,
      asset,
      List.unmodifiable(palettes),
      Map.unmodifiable(overrides),
      null,
    );
  }

  factory NativeComponentPreviewDefinition.fromJson(Object? value) {
    const knownRoles = {
      'primaryColor',
      'secondaryColor',
      'primaryShiftedColor',
      'secondaryShiftedColor',
    };
    if (value is! Map ||
        value['field'] is! String ||
        (value['field'] as String).isEmpty ||
        (value['field'] as String).length > 64 ||
        value['base'] is! String ||
        value['asset'] is! String ||
        !_nfcLeaf.hasMatch(value['asset'] as String) ||
        value['roles'] is! List ||
        (value['roles'] as List).isEmpty ||
        (value['roles'] as List).length > 4 ||
        (value['roles'] as List).any(
          (r) =>
              !knownRoles.contains(r) &&
              (r is! String || !_customRolePattern.hasMatch(r)),
        ) ||
        (value['roles'] as List).toSet().length !=
            (value['roles'] as List).length ||
        value['stops'] is! List ||
        (value['stops'] as List).length != (value['roles'] as List).length) {
      throw const FormatException('Invalid native component definition.');
    }
    final palettes = <NativeFacePigment>[];
    for (final stops in value['stops'] as List) {
      if (stops is! List ||
          stops.length != 3 ||
          stops.any(
            (v) =>
                v is! List ||
                v.length != 4 ||
                v.any((n) => n is! num || !n.isFinite || n < 0 || n > 1) ||
                v[3] != 1,
          )) {
        throw const FormatException('Unsupported native component palette.');
      }
      palettes.add(
        NativeFacePigment.fromJson({
          'rgba': stops[1],
          'stops': stops,
          'base': value['base'],
          'percent': 50,
        }),
      );
    }
    final rawOverrides = value['percentColors'] ?? const {};
    if (rawOverrides is! Map || rawOverrides.length > 101) {
      throw const FormatException('Invalid native component color branches.');
    }
    final overrides = <int, List<double>>{};
    for (final entry in rawOverrides.entries) {
      if (entry.key is! String ||
          !_percentPattern.hasMatch(entry.key as String) ||
          entry.value is! List ||
          (entry.value as List).length != palettes.length) {
        throw const FormatException(
          'Invalid native component branch fraction.',
        );
      }
      final colors = <double>[];
      for (final rgba in entry.value as List) {
        if (rgba is! List ||
            rgba.length != 4 ||
            rgba.any((n) => n is! num || !n.isFinite || n < 0 || n > 1) ||
            rgba[3] != 1) {
          throw const FormatException('Invalid native component branch color.');
        }
        colors.addAll(rgba.take(3).map<double>((n) => (n as num).toDouble()));
      }
      overrides[int.parse(entry.key as String)] = List.unmodifiable(colors);
    }
    return NativeComponentPreviewDefinition._(
      value['field'] as String,
      value['base'] as String,
      'assets/native_faces/component_previews/${value['asset']}',
      List.unmodifiable(palettes),
      Map.unmodifiable(overrides),
      null,
    );
  }
}
