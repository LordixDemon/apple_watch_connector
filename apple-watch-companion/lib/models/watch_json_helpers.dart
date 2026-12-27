import 'dart:convert';

const int kWatchMaxSafeInt = 9007199254740992;
const int kWatchMaxEpochMs = 8640000000000000;

final RegExp kWatchUuidPattern = RegExp(
  r'^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$',
);
final RegExp kWatchLowerUuidPattern = RegExp(
  r'^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$',
);
final RegExp kWatchSha256Pattern = RegExp(r'^[0-9a-f]{64}$');
final RegExp kWatchControlCharsPattern = RegExp(r'[\x00-\x1f\x7f-\x9f]');
final RegExp kWatchUpperErrorCodePattern = RegExp(r'^[A-Z0-9_]{1,64}$');
final RegExp _watchBundleIdPattern = RegExp(r'^[A-Za-z0-9._-]{1,255}$');
final RegExp _watchAsciiAlnumPattern = RegExp(r'[A-Za-z0-9]');

bool isValidWatchUuid(String value) => kWatchUuidPattern.hasMatch(value);

String? parseWatchOptionalUuid(Object? raw) =>
    raw is String && isValidWatchUuid(raw) ? raw : null;

bool isValidWatchSha256Hex(String value) => kWatchSha256Pattern.hasMatch(value);

bool isValidWatchBundleId(String value) =>
    _watchBundleIdPattern.hasMatch(value) &&
    !value.contains('..') &&
    _watchAsciiAlnumPattern.hasMatch(value);

bool hasOnlyAllowedWatchKeys(
  Map<Object?, Object?> map,
  Set<String> allowedKeys,
) {
  for (final key in map.keys) {
    if (key is! String || !allowedKeys.contains(key)) return false;
  }
  return true;
}

String? cleanWatchText(Object? raw, int maxChars) {
  if (raw == null) return null;
  if (raw is! String || kWatchControlCharsPattern.hasMatch(raw)) return null;
  final trimmed = raw.trim();
  if (trimmed.isEmpty || trimmed.length > maxChars) return null;
  return trimmed;
}

(bool valid, String? value) parseWatchOptionalText(Object? raw, int maxChars) {
  if (raw == null) return (true, null);
  if (raw is! String || kWatchControlCharsPattern.hasMatch(raw)) {
    return (false, null);
  }
  final trimmed = raw.trim();
  if (trimmed.isEmpty) return (true, null);
  if (trimmed.length > maxChars) return (false, null);
  return (true, trimmed);
}

(bool valid, String? value) parseWatchOptionalPattern(
  Object? raw,
  RegExp pattern,
) {
  if (raw == null) return (true, null);
  if (raw is! String || !pattern.hasMatch(raw)) return (false, null);
  return (true, raw);
}

(bool valid, bool? value) parseWatchOptionalBool(Object? raw) {
  if (raw == null) return (true, null);
  if (raw is bool) return (true, raw);
  return (false, null);
}

int? parseWatchSeq(Object? raw) => raw is int && raw >= 0 ? raw : null;

int? parseWatchSafeInt(Object? raw) =>
    raw is int && raw >= 0 && raw <= kWatchMaxSafeInt ? raw : null;

int? parseWatchSignedSafeInt(Object? raw) =>
    raw is int && raw >= -kWatchMaxSafeInt && raw <= kWatchMaxSafeInt
    ? raw
    : null;

int? parseWatchEpochMs(Object? raw) =>
    raw is int && raw >= 0 && raw <= kWatchMaxEpochMs ? raw : null;

T? parseWatchEnumWire<T extends Enum>(
  Object? raw,
  List<T> values,
  String Function(T value) wireNameOf,
) {
  if (raw is! String) return null;
  for (final value in values) {
    if (wireNameOf(value) == raw) return value;
  }
  return null;
}

Map<Object?, Object?>? decodeBoundedWatchJsonMap(
  String raw,
  int maxBytes, {
  bool rejectControlChars = false,
}) {
  if (raw.isEmpty ||
      (rejectControlChars && kWatchControlCharsPattern.hasMatch(raw))) {
    return null;
  }
  if (utf8.encode(raw).length > maxBytes) return null;
  try {
    final decoded = jsonDecode(raw);
    return decoded is Map<Object?, Object?> ? decoded : null;
  } on FormatException {
    return null;
  }
}

T? unpackWatchBridgeResponse<T>(
  Object? response, {
  required String liveKey,
  required String jsonKey,
  required String mapKey,
  required T? Function(String raw, {required bool live}) fromJsonString,
  required T? Function(Map<Object?, Object?> map, {required bool live})
  fromJsonMap,
}) {
  if (response is! Map || response['status'] != 'OK') return null;
  final live = response[liveKey] == true;
  final rawJson = response[jsonKey];
  if (rawJson is String) {
    return fromJsonString(rawJson, live: live);
  }
  final rawMap = response[mapKey];
  if (rawMap is Map<Object?, Object?>) {
    return fromJsonMap(rawMap, live: live);
  }
  return null;
}
