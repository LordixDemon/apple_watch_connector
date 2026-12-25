import 'package:flutter/foundation.dart';
import '../l10n/strings.dart';

/// Wire value type for a native watchOS `NanoPreferencesSync` setting,
/// matching `WatchSettingsCodec.ValueType` in the Android Bridge and Rust core.
enum NativeWatchSettingValueType {
  boolean('BOOLEAN'),
  integer('INTEGER'),
  float('FLOAT'),
  doubleValue('DOUBLE'),
  string('STRING');

  final String wireName;
  const NativeWatchSettingValueType(this.wireName);

  static NativeWatchSettingValueType? fromWireName(Object? raw) =>
      switch (raw) {
        'BOOLEAN' => boolean,
        'INTEGER' => integer,
        'FLOAT' => float,
        'DOUBLE' => doubleValue,
        'STRING' => string,
        _ => null,
      };
}

/// Provenance origin of a stored Watch setting value or deletion tombstone.
enum NativeWatchSettingOrigin {
  phone('phone'),
  watch('watch');

  final String wireName;
  const NativeWatchSettingOrigin(this.wireName);

  static NativeWatchSettingOrigin? fromWireName(Object? raw) => switch (raw) {
    'phone' => phone,
    'watch' => watch,
    _ => null,
  };
}

const List<String> _textSizeValues = [
  'UICTContentSizeCategoryXS',
  'UICTContentSizeCategoryS',
  'UICTContentSizeCategoryL',
  'UICTContentSizeCategoryXL',
  'UICTContentSizeCategoryXXL',
  'UICTContentSizeCategoryXXXL',
  'UICTContentSizeCategoryAccessibilityM',
  'UICTContentSizeCategoryAccessibilityL',
  'UICTContentSizeCategoryAccessibilityXL',
];

const List<String> _temperatureUnitValues = ['Celsius', 'Fahrenheit'];
const List<String> _measurementSystemValues = ['Metric', 'US', 'UK'];

/// Complete 72-entry catalog of binary-verified watchOS 23S303 `NanoPreferencesSync`
/// Tier 1 settings, matching `WatchSettingsCodec.Setting` 1-to-1.
enum NativeWatchSetting {
  // Existing 7 settings
  rightWrist('RIGHT_WRIST', NativeWatchSettingValueType.boolean),
  invertScreen('INVERT_SCREEN', NativeWatchSettingValueType.boolean),
  time24Hour('TIME_24_HOUR', NativeWatchSettingValueType.boolean, twoWay: false),
  notificationIndicator(
    'NOTIFICATION_INDICATOR',
    NativeWatchSettingValueType.boolean,
  ),
  notificationShowPreviews(
    'NOTIFICATION_SHOW_PREVIEWS',
    NativeWatchSettingValueType.boolean,
  ),
  notificationPrivacy(
    'NOTIFICATION_PRIVACY',
    NativeWatchSettingValueType.boolean,
  ),
  coverToMute('COVER_TO_MUTE', NativeWatchSettingValueType.boolean),

  // Display & Brightness (8)
  brightnessLevel(
    'BRIGHTNESS_LEVEL',
    NativeWatchSettingValueType.integer,
    allowedInts: [0, 1, 2],
  ),
  alwaysOnDisplay('ALWAYS_ON_DISPLAY', NativeWatchSettingValueType.boolean),
  alwaysOnHideComplications(
    'ALWAYS_ON_HIDE_COMPLICATIONS',
    NativeWatchSettingValueType.boolean,
  ),
  wakeOnWristRaise('WAKE_ON_WRIST_RAISE', NativeWatchSettingValueType.boolean),
  wakeOnCrownUp('WAKE_ON_CROWN_UP', NativeWatchSettingValueType.boolean),
  wakeDuration(
    'WAKE_DURATION',
    NativeWatchSettingValueType.integer,
    allowedInts: [15, 70],
  ),
  textSize(
    'TEXT_SIZE',
    NativeWatchSettingValueType.string,
    allowedStrings: _textSizeValues,
  ),
  boldText('BOLD_TEXT', NativeWatchSettingValueType.boolean),

  // App View (2)
  appViewMode(
    'APP_VIEW_MODE',
    NativeWatchSettingValueType.integer,
    allowedInts: [1, 2],
  ),
  appSwitcherMode(
    'APP_SWITCHER_MODE',
    NativeWatchSettingValueType.integer,
    allowedInts: [0, 1],
  ),

  // General & Units (11)
  returnToClock(
    'RETURN_TO_CLOCK',
    NativeWatchSettingValueType.integer,
    allowedInts: [-1, 5, 120, 3600],
  ),
  autoLaunchAudioApps(
    'AUTO_LAUNCH_AUDIO_APPS',
    NativeWatchSettingValueType.boolean,
  ),
  autoLaunchPhone('AUTO_LAUNCH_PHONE', NativeWatchSettingValueType.boolean),
  nightstandMode('NIGHTSTAND_MODE', NativeWatchSettingValueType.boolean),
  enableScreenshots('ENABLE_SCREENSHOTS', NativeWatchSettingValueType.boolean),
  backgroundAppRefresh(
    'BACKGROUND_APP_REFRESH',
    NativeWatchSettingValueType.boolean,
  ),
  handoffEnabled('HANDOFF_ENABLED', NativeWatchSettingValueType.boolean),
  mirrorDnd('MIRROR_DND', NativeWatchSettingValueType.boolean),
  workoutDnd('WORKOUT_DND', NativeWatchSettingValueType.boolean),
  temperatureUnit(
    'TEMPERATURE_UNIT',
    NativeWatchSettingValueType.string,
    allowedStrings: _temperatureUnitValues,
    twoWay: false,
  ),
  measurementSystem(
    'MEASUREMENT_SYSTEM',
    NativeWatchSettingValueType.string,
    allowedStrings: _measurementSystemValues,
    twoWay: false,
  ),

  // Clock, Speak Time, Chimes & Taptic Time (9)
  tapToSpeakTime('TAP_TO_SPEAK_TIME', NativeWatchSettingValueType.boolean),
  tapToSpeakTimeAvailability(
    'TAP_TO_SPEAK_TIME_AVAILABILITY',
    NativeWatchSettingValueType.integer,
    allowedInts: [1, 2],
  ),
  speakTimeCharacterVoice(
    'SPEAK_TIME_CHARACTER_VOICE',
    NativeWatchSettingValueType.boolean,
  ),
  chimesEnabled('CHIMES_ENABLED', NativeWatchSettingValueType.boolean),
  chimesSchedule(
    'CHIMES_SCHEDULE',
    NativeWatchSettingValueType.integer,
    allowedInts: [1, 2, 3],
  ),
  chimesSound(
    'CHIMES_SOUND',
    NativeWatchSettingValueType.integer,
    allowedInts: [1, 2],
  ),
  tapticTimeEnabled(
    'TAPTIC_TIME_ENABLED',
    NativeWatchSettingValueType.boolean,
  ),
  tapticTimeStyle(
    'TAPTIC_TIME_STYLE',
    NativeWatchSettingValueType.integer,
    allowedInts: [1, 2, 3],
  ),
  tapticTimeSpeed(
    'TAPTIC_TIME_SPEED',
    NativeWatchSettingValueType.float,
    minDouble: 0.5,
    maxDouble: 2.0,
  ),

  // Sounds & Haptics — NPS verified (2)
  crownHaptics('CROWN_HAPTICS', NativeWatchSettingValueType.boolean),
  prominentHaptic('PROMINENT_HAPTIC', NativeWatchSettingValueType.boolean),

  // Gestures & Accessibility (19)
  allHandGestures(
    'ALL_HAND_GESTURES',
    NativeWatchSettingValueType.integer,
    allowedInts: [0, 1],
  ),
  doubleTapEnabled(
    'DOUBLE_TAP_ENABLED',
    NativeWatchSettingValueType.integer,
    allowedInts: [0, 1],
  ),
  doubleTapPlaybackAction(
    'DOUBLE_TAP_PLAYBACK_ACTION',
    NativeWatchSettingValueType.integer,
    allowedInts: [0, 1],
  ),
  doubleTapSmartStackAction(
    'DOUBLE_TAP_SMART_STACK_ACTION',
    NativeWatchSettingValueType.integer,
    allowedInts: [1, 2],
  ),
  ignoreGesturesVisionPro(
    'IGNORE_GESTURES_VISION_PRO',
    NativeWatchSettingValueType.boolean,
  ),
  wristFlickEnabled(
    'WRIST_FLICK_ENABLED',
    NativeWatchSettingValueType.integer,
    allowedInts: [0, 1],
  ),
  assistiveTouch('ASSISTIVE_TOUCH', NativeWatchSettingValueType.boolean),
  quickActions(
    'QUICK_ACTIONS',
    NativeWatchSettingValueType.integer,
    allowedInts: [0, 1, 2],
  ),
  reduceMotion('REDUCE_MOTION', NativeWatchSettingValueType.boolean),
  autoplayMessageEffects(
    'AUTOPLAY_MESSAGE_EFFECTS',
    NativeWatchSettingValueType.boolean,
  ),
  reduceTransparency(
    'REDUCE_TRANSPARENCY',
    NativeWatchSettingValueType.boolean,
  ),
  increaseContrast('INCREASE_CONTRAST', NativeWatchSettingValueType.boolean),
  onOffLabels('ON_OFF_LABELS', NativeWatchSettingValueType.boolean),
  buttonShapes('BUTTON_SHAPES', NativeWatchSettingValueType.boolean),
  grayscaleDisplay('GRAYSCALE_DISPLAY', NativeWatchSettingValueType.boolean),
  monoAudio('MONO_AUDIO', NativeWatchSettingValueType.boolean),
  audioBalance(
    'AUDIO_BALANCE',
    NativeWatchSettingValueType.float,
    minDouble: 0.0,
    maxDouble: 1.0,
  ),
  zoomEnabled('ZOOM_ENABLED', NativeWatchSettingValueType.boolean),
  minimumBrightness(
    'MINIMUM_BRIGHTNESS',
    NativeWatchSettingValueType.boolean,
  ),

  // Privacy & Health Sensors (14)
  heartRateSensor('HEART_RATE_SENSOR', NativeWatchSettingValueType.boolean),
  fitnessTracking('FITNESS_TRACKING', NativeWatchSettingValueType.boolean),
  respiratoryRate('RESPIRATORY_RATE', NativeWatchSettingValueType.boolean),
  timeInDaylight('TIME_IN_DAYLIGHT', NativeWatchSettingValueType.boolean),
  highHrAlertEnabled(
    'HIGH_HR_ALERT_ENABLED',
    NativeWatchSettingValueType.boolean,
  ),
  highHrAlertBpm(
    'HIGH_HR_ALERT_BPM',
    NativeWatchSettingValueType.integer,
    allowedInts: [100, 110, 120, 130, 140, 150],
  ),
  lowHrAlertEnabled(
    'LOW_HR_ALERT_ENABLED',
    NativeWatchSettingValueType.boolean,
  ),
  lowHrAlertBpm(
    'LOW_HR_ALERT_BPM',
    NativeWatchSettingValueType.integer,
    allowedInts: [40, 45, 50],
  ),
  irregularRhythmNotifications(
    'IRREGULAR_RHYTHM_NOTIFICATIONS',
    NativeWatchSettingValueType.boolean,
  ),
  cardioFitnessNotifications(
    'CARDIO_FITNESS_NOTIFICATIONS',
    NativeWatchSettingValueType.boolean,
  ),
  bloodOxygenEnabled(
    'BLOOD_OXYGEN_ENABLED',
    NativeWatchSettingValueType.boolean,
  ),
  bloodOxygenInSleep(
    'BLOOD_OXYGEN_IN_SLEEP',
    NativeWatchSettingValueType.boolean,
  ),
  bloodOxygenInTheater(
    'BLOOD_OXYGEN_IN_THEATER',
    NativeWatchSettingValueType.boolean,
  ),
  showComplicationsWhenLocked(
    'SHOW_COMPLICATIONS_WHEN_LOCKED',
    NativeWatchSettingValueType.boolean,
  );

  final String wireName;
  final NativeWatchSettingValueType valueType;
  final List<int>? allowedInts;
  final double? minDouble;
  final double? maxDouble;
  final List<String>? allowedStrings;
  final bool twoWay;

  const NativeWatchSetting(
    this.wireName,
    this.valueType, {
    this.allowedInts,
    this.minDouble,
    this.maxDouble,
    this.allowedStrings,
    this.twoWay = true,
  });

  static final Map<String, NativeWatchSetting> _byWireName = Map.unmodifiable({
    for (final setting in NativeWatchSetting.values) setting.wireName: setting,
  });

  static NativeWatchSetting? fromWireName(String? wireName) =>
      wireName == null ? null : _byWireName[wireName];

  static double _canonicalFloat32(double value) {
    final buf = Float32List(1)..[0] = value;
    final rounded = buf[0];
    return rounded == 0.0 ? 0.0 : rounded;
  }

  /// Validates and canonicalizes [value] according to this setting's contract.
  /// Returns `null` when [value] has the wrong type or falls outside allowed bounds.
  Object? normalizeValue(Object? value) {
    if (value == null) return null;
    switch (valueType) {
      case NativeWatchSettingValueType.boolean:
        return value is bool ? value : null;
      case NativeWatchSettingValueType.integer:
        if (value is! int) return null;
        final allowed = allowedInts;
        if (allowed != null && !allowed.contains(value)) return null;
        return value;
      case NativeWatchSettingValueType.float:
        if (value is! num) return null;
        var d = value.toDouble();
        if (!d.isFinite) return null;
        if (d == 0.0) d = 0.0;
        if (minDouble != null && d < minDouble!) return null;
        if (maxDouble != null && d > maxDouble!) return null;
        final f = _canonicalFloat32(d);
        if (!f.isFinite) return null;
        return f;
      case NativeWatchSettingValueType.doubleValue:
        if (value is! num) return null;
        var d = value.toDouble();
        if (!d.isFinite) return null;
        if (d == 0.0) d = 0.0;
        if (minDouble != null && d < minDouble!) return null;
        if (maxDouble != null && d > maxDouble!) return null;
        return d;
      case NativeWatchSettingValueType.string:
        if (value is! String || value.isEmpty) return null;
        final allowed = allowedStrings;
        if (allowed != null && !allowed.contains(value)) return null;
        return value;
    }
  }

  bool isValidValue(Object? value) => normalizeValue(value) != null;

  String get title => localizedTitle(Strings.current);

  String localizedTitle(AppLocalizations s) => switch (this) {
    rightWrist => s.rightWrist,
    invertScreen => s.rotateScreen180,
    time24Hour => s.message24Hourtime,
    _ => wireName
        .split('_')
        .map(
          (part) => part.isEmpty
              ? ''
              : '${part[0]}${part.substring(1).toLowerCase()}',
        )
        .join(' '),
  };
}

class NativeSettingObservation {
  final Object? value;
  final DateTime observedAt;
  final NativeWatchSettingOrigin? origin;
  final int? observedAtMs;
  final double? sourceTimestamp;
  final int? phoneWriteMs;

  const NativeSettingObservation(
    this.value,
    this.observedAt, {
    this.origin,
    this.observedAtMs,
    this.sourceTimestamp,
    this.phoneWriteMs,
  });

  bool get hasValue => value != null;
  bool get isTombstone => value == null;
  bool? get boolValue => value is bool ? value as bool : null;
  int? get intValue => value is int ? value as int : null;
  double? get doubleValue => value is num ? (value as num).toDouble() : null;
  String? get stringValue => value is String ? value as String : null;

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is NativeSettingObservation &&
          value == other.value &&
          observedAt == other.observedAt &&
          origin == other.origin &&
          observedAtMs == other.observedAtMs &&
          sourceTimestamp == other.sourceTimestamp &&
          phoneWriteMs == other.phoneWriteMs;

  @override
  int get hashCode => Object.hash(
    value,
    observedAt,
    origin,
    observedAtMs,
    sourceTimestamp,
    phoneWriteMs,
  );
}

class NativeWatchSettings {
  static const int _maxEpochMs = 8640000000000000;

  final bool connected;
  final Map<NativeWatchSetting, NativeSettingObservation> values;

  const NativeWatchSettings({this.connected = false, this.values = const {}});

  NativeSettingObservation? observationOf(NativeWatchSetting setting) =>
      values[setting];

  bool? boolOf(NativeWatchSetting setting) => values[setting]?.boolValue;

  int? intOf(NativeWatchSetting setting) => values[setting]?.intValue;

  double? doubleOf(NativeWatchSetting setting) => values[setting]?.doubleValue;

  String? stringOf(NativeWatchSetting setting) => values[setting]?.stringValue;

  bool hasValue(NativeWatchSetting setting) =>
      values[setting]?.hasValue == true;

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is NativeWatchSettings &&
          connected == other.connected &&
          mapEquals(values, other.values);

  @override
  int get hashCode =>
      Object.hash(connected, Object.hashAllUnordered(values.entries));

  static int? _parseEpochMs(Object? raw) {
    if (raw is! int || raw <= 0 || raw > _maxEpochMs) return null;
    return raw;
  }

  static double? _parseSourceTimestamp(Object? raw) {
    if (raw is! num) return null;
    final d = raw.toDouble();
    if (!d.isFinite || d <= 0.0) return null;
    return d;
  }

  static DateTime _resolveTimestamp(
    NativeWatchSettingOrigin? origin,
    int? observedAtMs,
    int? phoneWriteMs,
  ) {
    final ms =
        origin == NativeWatchSettingOrigin.phone &&
            phoneWriteMs != null &&
            phoneWriteMs > 0
        ? phoneWriteMs
        : observedAtMs ?? phoneWriteMs ?? 0;
    return DateTime.fromMillisecondsSinceEpoch(ms);
  }

  factory NativeWatchSettings.fromBridge(Map<dynamic, dynamic> data) {
    final bridgeAvailable = data['bridgeAvailable'] == true;
    final connected = data['connected'] == true && bridgeAvailable;
    if (!bridgeAvailable || data['hasPair'] == false) {
      return NativeWatchSettings(connected: connected, values: const {});
    }

    final values = <NativeWatchSetting, NativeSettingObservation>{};
    final seenNested = <NativeWatchSetting>{};

    // 1) Parse unified nested `watchSettings` map first (Android & Desktop).
    final rawNested = data['watchSettings'];
    if (rawNested is Map) {
      for (final entry in rawNested.entries) {
        final rawKey = entry.key;
        final rawBody = entry.value;
        if (rawKey is! String || rawBody is! Map) continue;
        final setting = NativeWatchSetting.fromWireName(rawKey);
        if (setting == null) continue;

        final rawValueType = rawBody['valueType'];
        if (rawValueType != null &&
            NativeWatchSettingValueType.fromWireName(rawValueType) !=
                setting.valueType) {
          seenNested.add(setting);
          continue;
        }

        final origin = NativeWatchSettingOrigin.fromWireName(rawBody['origin']);
        final observedAtMs = _parseEpochMs(
          rawBody['observedAtMs'] ?? rawBody['observedAt'],
        );
        final phoneWriteMs = _parseEpochMs(rawBody['phoneWriteMs']);
        final sourceTimestamp = _parseSourceTimestamp(
          rawBody['sourceTimestamp'],
        );

        final hasRawValue =
            rawBody.containsKey('value') && rawBody['value'] != null;
        if (!hasRawValue) {
          // Watch deletion tombstone: preserve provenance without inventing a value.
          if (origin != null ||
              observedAtMs != null ||
              phoneWriteMs != null ||
              sourceTimestamp != null) {
            seenNested.add(setting);
            values[setting] = NativeSettingObservation(
              null,
              _resolveTimestamp(origin, observedAtMs, phoneWriteMs),
              origin: origin,
              observedAtMs: observedAtMs,
              sourceTimestamp: sourceTimestamp,
              phoneWriteMs: phoneWriteMs,
            );
          }
          continue;
        }

        final normalized = setting.normalizeValue(rawBody['value']);
        seenNested.add(setting);
        if (normalized == null) continue;

        values[setting] = NativeSettingObservation(
          normalized,
          _resolveTimestamp(origin, observedAtMs, phoneWriteMs),
          origin: origin,
          observedAtMs: observedAtMs,
          sourceTimestamp: sourceTimestamp,
          phoneWriteMs: phoneWriteMs,
        );
      }
    }

    // 2) Fallback to backward-compatible flat `watchSetting_<WIRE_NAME>` keys.
    for (final setting in NativeWatchSetting.values) {
      if (seenNested.contains(setting)) continue;
      final key = 'watchSetting_${setting.wireName}';
      if (!data.containsKey(key)) continue;
      final normalized = setting.normalizeValue(data[key]);
      final time = _parseEpochMs(data['${key}_observedAt']);
      if (normalized != null && time != null) {
        values[setting] = NativeSettingObservation(
          normalized,
          DateTime.fromMillisecondsSinceEpoch(time),
          observedAtMs: time,
        );
      }
    }

    return NativeWatchSettings(
      connected: connected,
      values: Map.unmodifiable(values),
    );
  }
}
