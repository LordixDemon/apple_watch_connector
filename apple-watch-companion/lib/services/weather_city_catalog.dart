import 'dart:convert';
import 'dart:isolate';
import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';
import '../models/watch_json_helpers.dart';
import '../models/weather_city.dart';

/// 100% offline city autocomplete and IANA time-zone catalog backed by the
/// bundled GeoNames `cities15000` dataset (CC BY 4.0).
///
/// Parsing and indexing run inside [Isolate.run] so loading ~34k cities never
/// janks the UI isolate. Callers bracket screen lifetimes with [acquire] and
/// [release] so the in-memory index is evicted when unused, with a monotonic
/// generation guard ensuring an in-flight isolate load cannot repopulate the
/// cache after [release] drops the refcount to zero.
class WeatherCityCatalog {
  static const String assetPath = 'assets/weather/cities.json';

  static final WeatherCityCatalog bundled = WeatherCityCatalog._(
    () => rootBundle.loadString(assetPath),
  );

  final Future<String> Function() _rawLoader;
  final bool _useIsolate;

  int _refCount = 0;
  int _generation = 0;
  _CatalogIndex? _cachedIndex;
  Future<_CatalogIndex>? _loadFuture;

  WeatherCityCatalog._(this._rawLoader, {bool useIsolate = true})
    : _useIsolate = useIsolate;

  /// Isolated catalog parsed from an inline JSON string (test seam).
  factory WeatherCityCatalog.fromJsonString(
    String json, {
    bool useIsolate = true,
  }) => WeatherCityCatalog._(() async => json, useIsolate: useIsolate);

  /// Isolated catalog with a custom async raw loader (test seam for retry and
  /// in-flight release race testing).
  @visibleForTesting
  factory WeatherCityCatalog.fromLoader(
    Future<String> Function() loader, {
    bool useIsolate = true,
  }) => WeatherCityCatalog._(loader, useIsolate: useIsolate);

  @visibleForTesting
  bool get hasCachedIndex => _cachedIndex != null;

  @visibleForTesting
  int get refCount => _refCount;

  /// Retains the parsed catalog in memory until paired with [release].
  void acquire() {
    _refCount++;
  }

  /// Releases a prior [acquire]. When the refcount reaches zero, the cached
  /// index is immediately evicted and any in-flight load is invalidated.
  void release() {
    if (_refCount <= 0) return;
    _refCount--;
    if (_refCount == 0) {
      _generation++;
      _cachedIndex = null;
      _loadFuture = null;
    }
  }

  Future<_CatalogIndex> _ensureLoaded() {
    final cached = _cachedIndex;
    if (cached != null) {
      return Future.value(cached);
    }
    final existing = _loadFuture;
    if (existing != null) {
      return existing;
    }

    final loadGeneration = _generation;
    late final Future<_CatalogIndex> future;
    future = _loadIndex(loadGeneration).whenComplete(() {
      if (identical(_loadFuture, future)) {
        _loadFuture = null;
      }
    });
    _loadFuture = future;
    return future;
  }

  Future<_CatalogIndex> _loadIndex(int loadGeneration) async {
    final raw = await _rawLoader();
    if (_generation != loadGeneration) {
      return const _CatalogIndex.empty();
    }
    final parsed = _useIsolate
        ? await Isolate.run(() => _parseCatalogIndex(raw))
        : _parseCatalogIndex(raw);
    if (_generation == loadGeneration && _refCount > 0) {
      _cachedIndex = parsed;
    }
    return parsed;
  }

  /// Searches the offline catalog for up to [limit] unique cities matching
  /// [query] across primary name, ASCII name, admin1 region, country, and
  /// multilingual alternate names.
  Future<List<WeatherCity>> search(String query, {int limit = 8}) async {
    final normalized = query.trim().toLowerCase();
    if (normalized.length < 2 ||
        normalized.length > WeatherCity.maxNameLength ||
        limit <= 0) {
      return const [];
    }
    final _CatalogIndex index;
    try {
      index = await _ensureLoaded();
    } catch (_) {
      return const [];
    }
    final entries = index.entries;
    if (entries.isEmpty) return const [];

    final ranked = <({int rank, int order, _CatalogEntry entry})>[];
    for (var i = 0; i < entries.length; i++) {
      final entry = entries[i];
      final rank = entry.matchRank(normalized);
      if (rank >= 0) {
        ranked.add((rank: rank, order: i, entry: entry));
      }
    }
    ranked.sort((a, b) {
      final byRank = a.rank.compareTo(b.rank);
      return byRank != 0 ? byRank : a.order.compareTo(b.order);
    });

    final results = <WeatherCity>[];
    final seenCoords = <(double, double)>{};
    for (final match in ranked) {
      final city = match.entry.toWeatherCity();
      if (city == null) continue;
      if (seenCoords.add((city.latitude, city.longitude))) {
        results.add(city);
        if (results.length >= limit) break;
      }
    }
    return List.unmodifiable(results);
  }

  /// Returns `true` when [tz] has valid IANA syntax and is either `'UTC'`,
  /// `'Etc/UTC'`, or one of the IANA time zones present in the bundled catalog.
  Future<bool> isKnownTimeZone(String tz) async {
    if (!WeatherCity.isValidTimeZone(tz)) return false;
    final trimmed = tz.trim();
    final _CatalogIndex index;
    try {
      index = await _ensureLoaded();
    } catch (_) {
      return false;
    }
    return trimmed == 'UTC' ||
        trimmed == 'Etc/UTC' ||
        index.knownTimeZones.contains(trimmed);
  }
}

class _CatalogIndex {
  final List<_CatalogEntry> entries;
  final Set<String> knownTimeZones;

  const _CatalogIndex({required this.entries, required this.knownTimeZones});

  const _CatalogIndex.empty()
    : entries = const [],
      knownTimeZones = const {};
}

class _CatalogEntry {
  final String name;
  final String admin1;
  final String country;
  final double latitude;
  final double longitude;
  final String timeZone;
  final String nameLower;
  final String asciiLower;
  final String admin1Lower;
  final String countryLower;
  final String altNamesDelimited;

  const _CatalogEntry({
    required this.name,
    required this.admin1,
    required this.country,
    required this.latitude,
    required this.longitude,
    required this.timeZone,
    required this.nameLower,
    required this.asciiLower,
    required this.admin1Lower,
    required this.countryLower,
    required this.altNamesDelimited,
  });

  int matchRank(String query) {
    if (nameLower == query || asciiLower == query) return 0;
    if (altNamesDelimited.contains('\n$query\n')) return 1;
    if (nameLower.startsWith(query) || asciiLower.startsWith(query)) return 2;
    if (altNamesDelimited.contains('\n$query')) return 3;
    if (nameLower.contains(query) ||
        asciiLower.contains(query) ||
        admin1Lower.startsWith(query) ||
        countryLower.startsWith(query)) {
      return 4;
    }
    if (altNamesDelimited.contains(query) ||
        admin1Lower.contains(query) ||
        countryLower.contains(query)) {
      return 5;
    }
    return -1;
  }

  WeatherCity? toWeatherCity() => WeatherCity.tryCreate(
    name: name,
    latitude: latitude,
    longitude: longitude,
    timeZone: timeZone,
    admin1: admin1,
    country: country,
  );
}

/// Top-level pure parser executed inside [Isolate.run].
_CatalogIndex _parseCatalogIndex(String raw) {
  final Object? decoded;
  try {
    decoded = jsonDecode(raw);
  } on FormatException {
    return const _CatalogIndex.empty();
  }
  if (decoded is! List) {
    return const _CatalogIndex.empty();
  }

  final entries = <_CatalogEntry>[];
  final knownTimeZones = <String>{};
  final seenCoords = <(double, double)>{};

  for (final row in decoded) {
    if (row is! List || row.length < 8) continue;
    final name = row[0];
    final asciiName = row[1];
    final admin1 = row[2];
    final country = row[3];
    final latitude = row[4];
    final longitude = row[5];
    final timeZone = row[6];
    final altNames = row[7];
    if (name is! String ||
        asciiName is! String ||
        admin1 is! String ||
        country is! String ||
        latitude is! num ||
        longitude is! num ||
        timeZone is! String ||
        altNames is! String) {
      continue;
    }
    if (kWatchControlCharsPattern.hasMatch(name) ||
        kWatchControlCharsPattern.hasMatch(asciiName) ||
        kWatchControlCharsPattern.hasMatch(admin1) ||
        kWatchControlCharsPattern.hasMatch(country) ||
        kWatchControlCharsPattern.hasMatch(timeZone)) {
      continue;
    }
    final cleanName = name.trim();
    final cleanZone = timeZone.trim();
    final lat = WeatherCity.normalizeCoordinate(latitude.toDouble());
    final lon = WeatherCity.normalizeCoordinate(longitude.toDouble());
    if (!WeatherCity.isValidName(cleanName) ||
        !WeatherCity.isValidTimeZone(cleanZone) ||
        !WeatherCity.isValidLatitude(lat) ||
        !WeatherCity.isValidLongitude(lon)) {
      continue;
    }
    knownTimeZones.add(cleanZone);
    if (!seenCoords.add((lat, lon))) continue;

    final cleanAscii = asciiName.trim().isEmpty ? cleanName : asciiName.trim();
    final cleanAdmin1 = admin1.trim();
    final cleanCountry = country.trim();
    final cleanAlt = altNames
        .replaceAll(kWatchControlCharsPattern, '')
        .trim()
        .toLowerCase();
    final altDelimited = cleanAlt.isEmpty
        ? ''
        : '\n${cleanAlt.replaceAll('|', '\n')}\n';

    entries.add(
      _CatalogEntry(
        name: cleanName,
        admin1: cleanAdmin1,
        country: cleanCountry,
        latitude: lat,
        longitude: lon,
        timeZone: cleanZone,
        nameLower: cleanName.toLowerCase(),
        asciiLower: cleanAscii.toLowerCase(),
        admin1Lower: cleanAdmin1.toLowerCase(),
        countryLower: cleanCountry.toLowerCase(),
        altNamesDelimited: altDelimited,
      ),
    );
  }

  return _CatalogIndex(
    entries: List.unmodifiable(entries),
    knownTimeZones: Set.unmodifiable(knownTimeZones),
  );
}
