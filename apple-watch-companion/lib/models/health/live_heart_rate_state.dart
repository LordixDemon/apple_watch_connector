import 'health_json.dart';

/// Low-latency live Heart Rate observation & monitoring status bridged from
/// Apple Watch NanoSync (`Message ID 7` Speculative Changes, urgent `Message ID 2`
/// incremental pulls, and `Message ID 8` `StartWorkoutApp` PPG wakeup).
final class LiveHeartRateState {
  final bool monitorActive;
  final double? bpm;
  final int? sampleTimestampMs;
  final int? receivedAtMs;
  final bool speculative;
  final String workoutTriggerStatus;
  final int? healthSyncCompletedAtMs;

  const LiveHeartRateState({
    this.monitorActive = false,
    this.bpm,
    this.sampleTimestampMs,
    this.receivedAtMs,
    this.speculative = false,
    this.workoutTriggerStatus = 'IDLE',
    this.healthSyncCompletedAtMs,
  });

  bool get hasReading =>
      bpm != null && bpm!.isFinite && bpm! >= 20 && bpm! <= 250;

  Duration? ageAt(int nowMs) {
    final ts = sampleTimestampMs;
    if (ts == null || ts <= 0) return null;
    final diff = nowMs - ts;
    return Duration(milliseconds: diff < 0 ? 0 : diff);
  }

  bool isFreshAt(int nowMs, {Duration maxAge = const Duration(minutes: 2)}) {
    if (!hasReading) return false;
    final age = ageAt(nowMs);
    return age != null && age <= maxAge;
  }

  static LiveHeartRateState fromBridge(Map data) {
    if (data['connected'] != true) {
      return const LiveHeartRateState();
    }
    final rawBpm = data['liveHeartRateBpm'];
    final bpm = rawBpm is num && rawBpm.toDouble().isFinite
        ? rawBpm.toDouble()
        : null;
    return LiveHeartRateState(
      monitorActive: data['liveHeartRateActive'] == true,
      bpm: bpm != null && bpm >= 20 && bpm <= 250 ? bpm : null,
      sampleTimestampMs: HealthJson.nonNegativeInt(
        data['liveHeartRateTimestampMs'],
      ),
      receivedAtMs: HealthJson.nonNegativeInt(
        data['liveHeartRateReceivedAtMs'],
      ),
      speculative: data['liveHeartRateSpeculative'] == true,
      workoutTriggerStatus:
          HealthJson.optionalString(data['watchWorkoutTriggerStatus']) ??
          'IDLE',
      healthSyncCompletedAtMs: HealthJson.nonNegativeInt(
        data['healthSyncCompletedAtMs'],
      ),
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is LiveHeartRateState &&
          other.monitorActive == monitorActive &&
          other.bpm == bpm &&
          other.sampleTimestampMs == sampleTimestampMs &&
          other.receivedAtMs == receivedAtMs &&
          other.speculative == speculative &&
          other.workoutTriggerStatus == workoutTriggerStatus &&
          other.healthSyncCompletedAtMs == healthSyncCompletedAtMs;

  @override
  int get hashCode => Object.hash(
    monitorActive,
    bpm,
    sampleTimestampMs,
    receivedAtMs,
    speculative,
    workoutTriggerStatus,
    healthSyncCompletedAtMs,
  );
}
