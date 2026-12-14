import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';
import 'package:archive/archive.dart';
import 'package:apple_watch_companion/services/native_complication_choices.dart';

const kTestPair = '11111111-2222-3333-4444-555555555555';
const kTestEpoch = 'aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee';
const kTestFace1 = '11111111-1111-1111-1111-111111111111';
const kTestFace2 = '22222222-2222-2222-2222-222222222222';
const kTestFace3 = '33333333-3333-3333-3333-333333333333';
const kTestFaceConfig =
    '{"bundle id":"com.apple.NativeFace","customization":{"color":"opaque-token"},"complications":{"bottom":{"descriptor":{"intent":"opaque"}}}}';

/// Builds a canonical bridge `connection` payload describing a watch face
/// collection snapshot.
Map<String, dynamic> nativeFaceReport(
  int time, {
  String pair = kTestPair,
  String epoch = kTestEpoch,
  List<String> order = const [kTestFace1, kTestFace2],
  String selected = kTestFace1,
  String json = kTestFaceConfig,
  String bundle = 'com.apple.NativeFace',
  bool archiveAvailable = true,
  Map<String, dynamic>? extra,
}) => {
  'connected': true,
  'faceCollectionKnown': true,
  'faceCollectionPair': pair,
  'faceCollectionEpoch': epoch,
  'faceCollectionObservedAt': time,
  'faceCollectionComplete': true,
  'faceCollectionOrderKnown': true,
  'faceCollectionSelectionKnown': true,
  'activeFaceId': selected,
  'faceCollectionOrder': order,
  'faceCollectionFaces': [
    for (final id in order)
      {
        'id': id,
        'bundle': bundle,
        'configurationBytes': utf8.encode(json).length,
        'configuration': Uint8List.fromList(utf8.encode(json)),
        'archiveAvailable': archiveAvailable,
      },
  ],
  ...?extra,
};

/// Encodes a minimal `.watchface` ZIP archive with `face.json` and one
/// resource entry.
Uint8List nativeFaceArchiveZip(
  String json, {
  String resource = 'Resources/photo.jpg',
  List<int> resourceBytes = const [0, 1, 2, 3],
}) {
  final content = utf8.encode(json);
  final value = Archive()
    ..addFile(ArchiveFile('face.json', content.length, content))
    ..addFile(ArchiveFile(resource, resourceBytes.length, resourceBytes));
  return Uint8List.fromList(ZipEncoder().encode(value)!);
}

/// Yields to the event loop [count] times so async stream deliveries settle.
Future<void> flushMicrotasks([int count = 1]) async {
  for (var i = 0; i < count; i++) {
    await Future<void>.delayed(Duration.zero);
  }
}

/// Reads a base64-encoded AppIntent bplist fixture from
/// `test/fixtures/native_app_intent/<name>.bplist`.
String intentFixture(String name) => base64Encode(
  File('test/fixtures/native_app_intent/$name.bplist').readAsBytesSync(),
);

/// Builds a widget complication payload backed by an AppIntent fixture.
Map<String, dynamic> intentComplicationValue(
  String name, {
  String provider = 'fixture.provider',
}) => {
  'type': 56,
  'app': provider,
  'opaqueSlot': {
    'keep': [1, 2],
  },
  'descriptor': {
    'containerBundleIdentifier': provider,
    'extensionBundleIdentifier': '$provider.extension',
    'kind': 'FixtureWidget',
    'intent': intentFixture(name),
    'opaqueDescriptor': 'keep',
  },
};

/// Returns the 2x2 period × category native AppIntent choice grid.
List<NativeComplicationChoice> intentChoiceGrid() => [
  for (final period in ['week', 'month'])
    for (final category in ['walk', 'run'])
      (
        title:
            '${period == 'week' ? 'Weekly' : 'Monthly'} ${category == 'walk' ? 'Walking' : 'Running'} Distance',
        value: intentComplicationValue('$period-$category'),
      ),
];

/// Builds a canonical nested `watchSettings` observation entry for bridge payloads.
Map<String, dynamic> watchSettingObs(
  Object? value,
  String valueType, {
  int ms = 1750000001000,
  String origin = 'watch',
  int? phoneWriteMs,
  double? sourceTimestamp,
}) => {
  'value': ?value,
  'valueType': valueType,
  'origin': origin,
  'observedAtMs': ms,
  'phoneWriteMs': ?phoneWriteMs,
  'sourceTimestamp': ?sourceTimestamp,
};

/// Builds a canonical bridge `connection` payload for Watch settings screen tests.
Map<String, dynamic> watchSettingsConnectionPayload({
  bool connected = true,
  bool hasPair = true,
  bool bridgeAvailable = true,
  Map<String, dynamic> watchSettings = const {},
  Map<String, bool> features = const {
    'watchSettings': true,
    'watchNotifications': true,
    'telemetry': true,
    'softwareUpdates': true,
  },
  bool notificationsAvailable = false,
  String pairId = '11111111-1111-4111-8111-111111111111',
}) => {
  'bridgeAvailable': bridgeAvailable,
  'connected': connected,
  'hasPair': hasPair,
  'pairId': hasPair ? pairId : '',
  'features': features,
  'watchSettings': watchSettings,
  if (notificationsAvailable) ...{
    'notificationRelayAvailable': true,
    'notificationAccessGranted': true,
    'notificationRelayEnabled': true,
    'watchNotificationIndicator': true,
    'watchNotificationShowSummaryWhenLocked': true,
    'watchNotificationTapToShowFullNotification': false,
    'watchNotificationCoverToMute': true,
  },
};

/// Canonical schema-v2 Health dashboard wire payload covering activity,
/// performance, ECG, vitals, sleep, and workouts with GPS route points.
Map<String, dynamic> sampleHealthDashboardPayload() => {
  'schemaVersion': 2,
  'generatedAtMs': 1796137200000,
  'timeZone': 'UTC',
  'peerBuild': '23S620',
  'counts': {
    'quantity': 42,
    'category': 18,
    'workouts': 2,
    'retired': 1,
    'tombstones': 1,
    'unrecognized': 0,
  },
  'activity': {
    'dateIso': '2026-12-01',
    'activeEnergyKcal': 485.0,
    'basalEnergyKcal': 1420.0,
    'exerciseMinutes': 34.0,
    'standHours': 9,
    'stoodHourIndices': [8, 9, 10, 11, 13, 14, 15, 16, 17],
    'steps': 8420.0,
    'distanceWalkingRunningMeters': 6250.0,
    'flightsClimbed': 12.0,
    'timeInDaylightMinutes': 45.0,
    'mindfulMinutes': 10.0,
    'activeEnergyGoalKcal': 600.0,
    'ringsPaused': true,
    'sevenDayTrend': [
      {
        'dateIso': '2026-11-25',
        'activeEnergyKcal': 520,
        'exerciseMinutes': 30,
        'standHours': 11,
        'steps': 7800,
        'distanceMeters': 5600,
      },
      {
        'dateIso': '2026-11-26',
        'activeEnergyKcal': 610,
        'exerciseMinutes': 45,
        'standHours': 12,
        'steps': 9400,
        'distanceMeters': 6900,
      },
      {
        'dateIso': '2026-11-27',
        'activeEnergyKcal': 440,
        'exerciseMinutes': 22,
        'standHours': 9,
        'steps': 6100,
        'distanceMeters': 4200,
      },
      {
        'dateIso': '2026-11-28',
        'activeEnergyKcal': 710,
        'exerciseMinutes': 55,
        'standHours': 13,
        'steps': 11200,
        'distanceMeters': 8400,
      },
      {
        'dateIso': '2026-11-29',
        'activeEnergyKcal': 390,
        'exerciseMinutes': 18,
        'standHours': 8,
        'steps': 5300,
        'distanceMeters': 3800,
      },
      {
        'dateIso': '2026-11-30',
        'activeEnergyKcal': 580,
        'exerciseMinutes': 40,
        'standHours': 12,
        'steps': 8900,
        'distanceMeters': 6500,
      },
      {
        'dateIso': '2026-12-01',
        'activeEnergyKcal': 485,
        'exerciseMinutes': 34,
        'standHours': 9,
        'steps': 8420,
        'distanceMeters': 6250,
      },
    ],
    'thirtyDayTrend': List.generate(
      14,
      (i) => {
        'dateIso': '2026-11-${(18 + i).toString().padLeft(2, '0')}',
        'activeEnergyKcal': 400 + i * 25,
        'exerciseMinutes': 25 + i,
        'standHours': 10,
        'steps': 7000 + i * 200,
        'distanceMeters': 5000 + i * 150,
      },
    ),
  },
  'performance': {
    'runningPowerW': {'tsMs': 1796130000000, 'v': 295},
    'runningSpeedMps': {'tsMs': 1796130000000, 'v': 3.5},
    'underwaterDepthM': {'tsMs': 1796100000000, 'v': 14.5},
    'waterTemperatureC': {'tsMs': 1796100000000, 'v': 21.8},
    'walkingSteadinessPct': {'tsMs': 1796100000000, 'v': 94},
    'workoutEffortScore': {'tsMs': 1796124100000, 'v': 7},
  },
  'ecg': [
    {
      'classificationCode': 3,
      'classificationLabel': 'Sinus Rhythm',
      'startMs': 1796131000000,
      'endMs': 1796131030000,
      'averageHeartRateBpm': 66.0,
      'symptomsStatus': 1,
      'samplingFrequencyHz': 512.0,
      'totalVoltageSamples': 15360,
      'waveformUv': [12.0, -40.0, 280.0, -110.0, 35.0, 15.0, 310.0, -90.0],
    },
  ],
  'vitals': {
    'heartRate': {'tsMs': 1796137100000, 'v': 74},
    'heartRateTodayMin': 54,
    'heartRateTodayMax': 148,
    'heartRateTodayAvg': 78,
    'heartRateSeries': [
      {'tsMs': 1796100000000, 'v': 58},
      {'tsMs': 1796112000000, 'v': 72},
      {'tsMs': 1796124000000, 'v': 142},
      {'tsMs': 1796137100000, 'v': 74},
    ],
    'restingHeartRateBpm': {'tsMs': 1796100000000, 'v': 55},
    'walkingHeartRateAvgBpm': {'tsMs': 1796120000000, 'v': 96},
    'heartRateRecoveryBpm': {'tsMs': 1796125000000, 'v': 34},
    'hrvSdnnMs': {'tsMs': 1796105000000, 'v': 62},
    'oxygenSaturationPct': {'tsMs': 1796108000000, 'v': 98},
    'oxygenSaturationTodayMin': 96,
    'oxygenSaturationTodayMax': 99,
    'respiratoryRateBpm': {'tsMs': 1796102000000, 'v': 14.5},
    'wristTemperatureC': {'tsMs': 1796100000000, 'v': 36.4},
    'vo2Max': {'tsMs': 1796000000000, 'v': 49.2},
    'bloodPressureSystolicMmHg': {'tsMs': 1796110000000, 'v': 118},
    'bloodPressureDiastolicMmHg': {'tsMs': 1796110000000, 'v': 76},
    'environmentalAudioDb': {'tsMs': 1796130000000, 'v': 61},
    'bodyMassKg': {'tsMs': 1796090000000, 'v': 78.5},
    'highHeartRateEvents7d': 1,
    'lowHeartRateEvents7d': 0,
    'irregularRhythmEvents7d': 0,
    'sleepApneaEvents7d': 0,
  },
  'sleep': {
    'present': true,
    'inBedPresent': true,
    'overflow': false,
    'sessionStartMs': 1796083200000,
    'sessionEndMs': 1796110200000,
    'asleepMinutes': 420,
    'awakeMinutes': 20,
    'coreMinutes': 230,
    'deepMinutes': 95,
    'remMinutes': 95,
    'asleepUnspecifiedMinutes': 0,
    'inBedMinutes': 450,
    'windowMinutes': 450,
    'maskedUnionMinutes': 440,
    'uncoveredMinutes': 10,
    'overlapMinutes': 0,
    'sleepDayBoundaryHour': 18,
    'wakeDateIso': '2026-12-01',
    'boundaryStartDateIso': '2026-11-30',
    'segments': [
      {'stage': 3, 'startMs': 1796083200000, 'endMs': 1796090400000},
      {'stage': 4, 'startMs': 1796090400000, 'endMs': 1796096100000},
      {'stage': 2, 'startMs': 1796096100000, 'endMs': 1796097300000},
      {'stage': 5, 'startMs': 1796097300000, 'endMs': 1796103000000},
      {'stage': 3, 'startMs': 1796103000000, 'endMs': 1796110200000},
    ],
  },
  'workouts': [
    {
      'activityType': 52,
      'activityLabel': 'Indoor Walk',
      'startMs': 1796122000000,
      'endMs': 1796124100000,
      'durationSeconds': 2100.0,
      'totalEnergyBurnedKcal': 225.0,
      'totalDistanceMeters': 3100.0,
      'avgHeartRateBpm': 135.0,
      'maxHeartRateBpm': 150.0,
    },
    {
      'activityType': 37,
      'activityLabel': 'Running',
      'startMs': 1796040000000,
      'endMs': 1796042400000,
      'durationSeconds': 2400.0,
      'totalEnergyBurnedKcal': 410.0,
      'totalDistanceMeters': 6500.0,
      'avgHeartRateBpm': 154.0,
      'maxHeartRateBpm': 174.0,
      'route': {
        'totalPoints': 3,
        'elevationGainMeters': 68.0,
        'minAltitudeMeters': 25.0,
        'maxAltitudeMeters': 93.0,
        'points': [
          [1796040010000, 37.331800, -122.031200, 25.0],
          [1796041200000, 37.334000, -122.029000, 93.0],
          [1796042390000, 37.336500, -122.026500, 62.0],
        ],
      },
    },
  ],
};
