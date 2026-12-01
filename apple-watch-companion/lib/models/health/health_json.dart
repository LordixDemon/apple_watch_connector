/// Shared safe JSON parsing utilities for HealthKit bridge models.
abstract final class HealthJson {
  static int? nonNegativeInt(Object? value) {
    if (value is int && value >= 0) return value;
    if (value is num && value.isFinite && value >= 0 && value == value.toInt()) {
      return value.toInt();
    }
    return null;
  }

  static int? positiveInt(Object? value) {
    final v = nonNegativeInt(value);
    return v != null && v > 0 ? v : null;
  }

  static double? finiteDouble(Object? value) {
    if (value is num && value.isFinite) return value.toDouble();
    return null;
  }

  static double? nonNegativeDouble(Object? value) {
    final v = finiteDouble(value);
    return v != null && v >= 0.0 ? v : null;
  }

  static double? positiveDouble(Object? value) {
    final v = finiteDouble(value);
    return v != null && v > 0.0 ? v : null;
  }

  static String? optionalString(Object? value) =>
      value is String ? value : null;

  static String? trimmedNonEmptyString(Object? value) {
    if (value is! String) return null;
    final trimmed = value.trim();
    return trimmed.isEmpty ? null : trimmed;
  }

  static List<T> boundedList<T>(
    Object? raw,
    int maxCount,
    T? Function(Object? item) decode,
  ) {
    if (raw is! List) return const [];
    final out = <T>[];
    for (final item in raw.take(maxCount)) {
      final decoded = decode(item);
      if (decoded != null) out.add(decoded);
    }
    return List.unmodifiable(out);
  }
}
