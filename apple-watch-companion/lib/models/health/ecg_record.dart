import 'package:flutter/foundation.dart';
import 'health_json.dart';

/// Decoded Apple Watch ECG (`HKElectrocardiogram`) recording with downsampled µV waveform preview.
final class EcgRecord {
  final int classificationCode;
  final String classificationLabel;
  final int startMs;
  final int endMs;
  final double? averageHeartRateBpm;
  final int symptomsStatus;
  final double samplingFrequencyHz;
  final int totalVoltageSamples;
  final List<double> waveformUv;

  const EcgRecord({
    required this.classificationCode,
    required this.classificationLabel,
    required this.startMs,
    required this.endMs,
    this.averageHeartRateBpm,
    this.symptomsStatus = 0,
    this.samplingFrequencyHz = 512.0,
    this.totalVoltageSamples = 0,
    this.waveformUv = const [],
  });

  static EcgRecord? fromMap(Object? raw) {
    if (raw is! Map) return null;
    final start = HealthJson.nonNegativeInt(raw['startMs']);
    final end = HealthJson.nonNegativeInt(raw['endMs']);
    if (start == null || end == null || end < start) return null;
    final label = HealthJson.trimmedNonEmptyString(raw['classificationLabel']);
    final wave = HealthJson.boundedList(
      raw['waveformUv'],
      300,
      HealthJson.finiteDouble,
    );
    return EcgRecord(
      classificationCode:
          HealthJson.nonNegativeInt(raw['classificationCode']) ?? 0,
      classificationLabel: label ?? 'Not Classified',
      startMs: start,
      endMs: end,
      averageHeartRateBpm: HealthJson.positiveDouble(
        raw['averageHeartRateBpm'],
      ),
      symptomsStatus: HealthJson.nonNegativeInt(raw['symptomsStatus']) ?? 0,
      samplingFrequencyHz:
          HealthJson.positiveDouble(raw['samplingFrequencyHz']) ?? 512.0,
      totalVoltageSamples:
          HealthJson.nonNegativeInt(raw['totalVoltageSamples']) ?? wave.length,
      waveformUv: wave,
    );
  }

  Map<String, dynamic> toJson() => {
    'classificationCode': classificationCode,
    'classificationLabel': classificationLabel,
    'startMs': startMs,
    'endMs': endMs,
    if (averageHeartRateBpm != null) 'averageHeartRateBpm': averageHeartRateBpm,
    'symptomsStatus': symptomsStatus,
    'samplingFrequencyHz': samplingFrequencyHz,
    'totalVoltageSamples': totalVoltageSamples,
    if (waveformUv.isNotEmpty) 'waveformUv': waveformUv,
  };

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is EcgRecord &&
          other.classificationCode == classificationCode &&
          other.classificationLabel == classificationLabel &&
          other.startMs == startMs &&
          other.endMs == endMs &&
          other.averageHeartRateBpm == averageHeartRateBpm &&
          other.symptomsStatus == symptomsStatus &&
          other.samplingFrequencyHz == samplingFrequencyHz &&
          other.totalVoltageSamples == totalVoltageSamples &&
          listEquals(other.waveformUv, waveformUv);

  @override
  int get hashCode => Object.hashAll([
    classificationCode,
    classificationLabel,
    startMs,
    endMs,
    averageHeartRateBpm,
    symptomsStatus,
    samplingFrequencyHz,
    totalVoltageSamples,
    Object.hashAll(waveformUv),
  ]);
}
