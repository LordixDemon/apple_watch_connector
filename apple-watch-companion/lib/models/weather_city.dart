import 'dart:convert';
import 'watch_json_helpers.dart';

/// Immutable saved city pushed to the Apple Watch Weather app.
///
/// Mirrors the strict validation contract enforced by `:core`
/// `WeatherCitiesJson` and Desktop Rust `setWeatherCities`.
class WeatherCity {
  static const int maxCities = 50;
  static const int maxNameLength = 128;
  static const int maxTimeZoneLength = 64;
  static const int maxJsonBytes = 32 * 1024;

  static const Set<String> _allowedJsonKeys = {
    'name',
    'latitude',
    'longitude',
    'timeZone',
  };

  static final RegExp timeZonePattern = RegExp(
    r'^[A-Za-z0-9_+\-]+(?:/[A-Za-z0-9_+\-]+)*$',
  );

  final String name;
  final double latitude;
  final double longitude;
  final String timeZone;

  /// Optional display-only regional context populated from the offline GeoNames
  /// catalog. Never serialized onto the Watch wire payload.
  final String? admin1;
  final String? country;

  const WeatherCity._({
    required this.name,
    required this.latitude,
    required this.longitude,
    required this.timeZone,
    this.admin1,
    this.country,
  });

  factory WeatherCity({
    required String name,
    required double latitude,
    required double longitude,
    required String timeZone,
    String? admin1,
    String? country,
  }) {
    final city = tryCreate(
      name: name,
      latitude: latitude,
      longitude: longitude,
      timeZone: timeZone,
      admin1: admin1,
      country: country,
    );
    if (city == null) {
      throw ArgumentError('Invalid WeatherCity fields');
    }
    return city;
  }

  static double normalizeCoordinate(double value) => value == 0.0 ? 0.0 : value;

  static bool isValidName(String value) {
    if (kWatchControlCharsPattern.hasMatch(value)) return false;
    final trimmed = value.trim();
    return trimmed.isNotEmpty && trimmed.length <= maxNameLength;
  }

  static bool isValidTimeZone(String value) {
    if (kWatchControlCharsPattern.hasMatch(value)) return false;
    final trimmed = value.trim();
    if (trimmed.isEmpty || trimmed.length > maxTimeZoneLength) return false;
    return trimmed == 'UTC' || timeZonePattern.hasMatch(trimmed);
  }

  static bool isValidLatitude(double value) =>
      value.isFinite && value >= -90.0 && value <= 90.0;

  static bool isValidLongitude(double value) =>
      value.isFinite && value >= -180.0 && value <= 180.0;

  static String? _cleanOptionalMeta(String? raw) {
    if (raw == null || kWatchControlCharsPattern.hasMatch(raw)) return null;
    final trimmed = raw.trim();
    return trimmed.isEmpty ? null : trimmed;
  }

  static WeatherCity? tryCreate({
    required String name,
    required double latitude,
    required double longitude,
    required String timeZone,
    String? admin1,
    String? country,
  }) {
    if (!isValidName(name) ||
        !isValidTimeZone(timeZone) ||
        !isValidLatitude(latitude) ||
        !isValidLongitude(longitude)) {
      return null;
    }
    return WeatherCity._(
      name: name.trim(),
      latitude: normalizeCoordinate(latitude),
      longitude: normalizeCoordinate(longitude),
      timeZone: timeZone.trim(),
      admin1: _cleanOptionalMeta(admin1),
      country: _cleanOptionalMeta(country),
    );
  }

  bool sameCoordinates(WeatherCity other) =>
      normalizeCoordinate(latitude) == normalizeCoordinate(other.latitude) &&
      normalizeCoordinate(longitude) == normalizeCoordinate(other.longitude);

  String? get regionLabel {
    final parts = <String>[];
    if (admin1 != null &&
        admin1!.isNotEmpty &&
        admin1!.toLowerCase() != name.toLowerCase()) {
      parts.add(admin1!);
    }
    if (country != null && country!.isNotEmpty) {
      parts.add(country!);
    }
    return parts.isEmpty ? null : parts.join(', ');
  }

  Map<String, Object> toJson() => {
    'name': name,
    'latitude': normalizeCoordinate(latitude),
    'longitude': normalizeCoordinate(longitude),
    'timeZone': timeZone,
  };

  static WeatherCity? fromJson(Object? raw) {
    if (raw is! Map<Object?, Object?>) return null;
    if (raw.length != _allowedJsonKeys.length ||
        !hasOnlyAllowedWatchKeys(raw, _allowedJsonKeys)) {
      return null;
    }
    final name = raw['name'];
    final latitude = raw['latitude'];
    final longitude = raw['longitude'];
    final timeZone = raw['timeZone'];
    if (name is! String ||
        timeZone is! String ||
        latitude is! num ||
        longitude is! num) {
      return null;
    }
    return tryCreate(
      name: name,
      latitude: latitude.toDouble(),
      longitude: longitude.toDouble(),
      timeZone: timeZone,
    );
  }

  static List<WeatherCity> sanitizeList(Iterable<WeatherCity> cities) {
    final result = <WeatherCity>[];
    final seen = <(double, double)>{};
    for (final city in cities) {
      if (result.length >= maxCities) break;
      final normalized = WeatherCity._(
        name: city.name,
        latitude: normalizeCoordinate(city.latitude),
        longitude: normalizeCoordinate(city.longitude),
        timeZone: city.timeZone,
        admin1: city.admin1,
        country: city.country,
      );
      if (seen.add((normalized.latitude, normalized.longitude))) {
        result.add(normalized);
      }
    }
    return List.unmodifiable(result);
  }

  static String encodeList(List<WeatherCity> cities) {
    final sanitized = sanitizeList(cities);
    return jsonEncode([for (final city in sanitized) city.toJson()]);
  }

  /// Decodes persisted local storage tolerating corrupt entries while enforcing
  /// the 50-city cap, 32 KiB limit, and coordinate deduplication.
  static List<WeatherCity> decodeList(String? raw) {
    if (raw == null || raw.isEmpty) return const [];
    if (utf8.encode(raw).length > maxJsonBytes) return const [];
    final Object? decoded;
    try {
      decoded = jsonDecode(raw);
    } on FormatException {
      return const [];
    }
    if (decoded is! List) return const [];
    final parsed = <WeatherCity>[];
    final seen = <(double, double)>{};
    for (final item in decoded) {
      if (parsed.length >= maxCities) break;
      final city = fromJson(item);
      if (city == null) continue;
      if (seen.add((city.latitude, city.longitude))) {
        parsed.add(city);
      }
    }
    return List.unmodifiable(parsed);
  }

  /// Strict wire-boundary validator: rejects non-arrays, >32 KiB payloads,
  /// >50 cities, unknown/missing keys, invalid values, or duplicate coords.
  static List<WeatherCity>? decodeStrictList(String raw) {
    if (raw.trim().isEmpty || utf8.encode(raw).length > maxJsonBytes) {
      return null;
    }
    final Object? decoded;
    try {
      decoded = jsonDecode(raw);
    } on FormatException {
      return null;
    }
    if (decoded is! List || decoded.length > maxCities) return null;
    final parsed = <WeatherCity>[];
    final seen = <(double, double)>{};
    for (final item in decoded) {
      final city = fromJson(item);
      if (city == null) return null;
      if (!seen.add((city.latitude, city.longitude))) return null;
      parsed.add(city);
    }
    return List.unmodifiable(parsed);
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WeatherCity &&
          name == other.name &&
          normalizeCoordinate(latitude) ==
              normalizeCoordinate(other.latitude) &&
          normalizeCoordinate(longitude) ==
              normalizeCoordinate(other.longitude) &&
          timeZone == other.timeZone;

  @override
  int get hashCode => Object.hash(
    name,
    normalizeCoordinate(latitude),
    normalizeCoordinate(longitude),
    timeZone,
  );

  @override
  String toString() =>
      'WeatherCity(name: $name, lat: $latitude, lon: $longitude, timeZone: $timeZone)';
}
