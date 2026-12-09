import 'dart:math' as math;
import 'package:flutter/cupertino.dart';
import '../../../l10n/strings.dart';
import '../../../models/health_dashboard.dart';
import '../../../theme/companion_spacing.dart';
import '../../../theme/health_colors.dart';
import '../../../theme/ios_colors.dart';
import '../health_primitives.dart';
import 'live_heartbeat_wave_painter.dart';

/// Live Watch optical PPG heart rate monitor hero card with lub-dub animated
/// heart, real-time scrolling cardiac waveform, and sensor trigger controls.
class LiveHeartMonitorHero extends StatelessWidget {
  final bool connected;
  final TimedMetricPoint? latest;
  final Duration? age;
  final LiveHeartRateState live;
  final HeartbeatWaveMode waveMode;
  final Animation<double> beatAnimation;
  final Animation<double> waveAnimation;
  final bool togglingLive;
  final bool wakingWatch;
  final VoidCallback onToggleLive;
  final VoidCallback onWakeWatch;

  const LiveHeartMonitorHero({
    super.key,
    required this.connected,
    required this.latest,
    required this.age,
    required this.live,
    required this.waveMode,
    required this.beatAnimation,
    required this.waveAnimation,
    required this.togglingLive,
    required this.wakingWatch,
    required this.onToggleLive,
    required this.onWakeWatch,
  });

  String? _workoutFeedback(HealthUnits u) {
    final status = live.workoutTriggerStatus;
    if (status == 'SENT') return u.watchSensorSent;
    if (status == 'STARTED') return u.watchSensorStarted;
    if (status.startsWith('FAILED') || status == 'UNAVAILABLE') {
      return u.watchSensorFailed;
    }
    return null;
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final u = HealthUnits.of(s.localeName);
    final bpm = latest?.value;
    final zone = bpm != null ? u.heartRateZone(bpm) : null;

    final badgeColor = switch (waveMode) {
      HeartbeatWaveMode.liveBeat => IosColors.systemGreen,
      HeartbeatWaveMode.listening => IosColors.systemOrange,
      HeartbeatWaveMode.idle => IosColors.secondaryLabel,
    };
    final badgeText = switch (waveMode) {
      HeartbeatWaveMode.liveBeat => u.liveMonitoringBadge,
      HeartbeatWaveMode.listening => u.waitingForWatchSensor,
      HeartbeatWaveMode.idle => u.latestReadingBadge,
    };
    final feedback = _workoutFeedback(u);

    return Padding(
      padding: const EdgeInsets.symmetric(
        horizontal: CompanionSpacing.pageInset,
      ),
      child: Container(
        padding: const EdgeInsets.all(18),
        decoration: BoxDecoration(
          gradient: const LinearGradient(
            begin: Alignment.topLeft,
            end: Alignment.bottomRight,
            colors: [Color(0xFF231117), Color(0xFF17171A)],
          ),
          borderRadius: BorderRadius.circular(CompanionSpacing.cardRadius),
          border: Border.all(
            color: waveMode == HeartbeatWaveMode.liveBeat
                ? IosColors.systemPink.withValues(alpha: 0.42)
                : IosColors.cardSpecularBorder,
            width: 0.8,
          ),
        ),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                AnimatedBuilder(
                  animation: beatAnimation,
                  builder: (_, _) {
                    final dotAlpha = waveMode == HeartbeatWaveMode.idle
                        ? 0.9
                        : 0.45 +
                              0.55 * (1.0 - beatAnimation.value).clamp(0.0, 1.0);
                    return Container(
                      width: 8,
                      height: 8,
                      decoration: BoxDecoration(
                        color: badgeColor.withValues(alpha: dotAlpha),
                        shape: BoxShape.circle,
                        boxShadow: waveMode == HeartbeatWaveMode.liveBeat
                            ? [
                                BoxShadow(
                                  color: badgeColor.withValues(alpha: 0.55),
                                  blurRadius: 6,
                                ),
                              ]
                            : null,
                      ),
                    );
                  },
                ),
                const SizedBox(width: 7),
                Expanded(
                  child: Text(
                    badgeText,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(
                      color: badgeColor,
                      fontSize: 11.5,
                      fontWeight: FontWeight.w800,
                      letterSpacing: 0.45,
                    ),
                  ),
                ),
                if (latest != null) ...[
                  const SizedBox(width: 8),
                  Text(
                    age != null
                        ? '${u.formatAge(age!)} · ${HealthFormat.clock(latest!.timestampMs)}'
                        : HealthFormat.clock(latest!.timestampMs),
                    style: const TextStyle(
                      color: IosColors.secondaryLabel,
                      fontSize: 11.5,
                      fontFeatures: [FontFeature.tabularFigures()],
                    ),
                  ),
                ],
              ],
            ),
            const SizedBox(height: 18),
            Row(
              crossAxisAlignment: CrossAxisAlignment.center,
              children: [
                SizedBox(
                  width: 82,
                  height: 82,
                  child: AnimatedBuilder(
                    animation: beatAnimation,
                    builder: (_, _) {
                      final scale = switch (waveMode) {
                        HeartbeatWaveMode.liveBeat => lubDubScale(
                          beatAnimation.value,
                        ),
                        HeartbeatWaveMode.listening =>
                          1.0 +
                              0.08 *
                                  math.sin(beatAnimation.value * math.pi * 2),
                        HeartbeatWaveMode.idle => 1.0,
                      };
                      final glowAlpha = switch (waveMode) {
                        HeartbeatWaveMode.liveBeat =>
                          0.16 + ((scale - 1.0) / 0.22).clamp(0.0, 1.0) * 0.34,
                        HeartbeatWaveMode.listening => 0.16,
                        HeartbeatWaveMode.idle => 0.08,
                      };
                      return Stack(
                        alignment: Alignment.center,
                        children: [
                          Container(
                            width: 74 * scale.clamp(0.95, 1.15),
                            height: 74 * scale.clamp(0.95, 1.15),
                            decoration: BoxDecoration(
                              shape: BoxShape.circle,
                              gradient: RadialGradient(
                                colors: [
                                  IosColors.systemPink.withValues(
                                    alpha: glowAlpha,
                                  ),
                                  IosColors.systemPink.withValues(alpha: 0.0),
                                ],
                              ),
                            ),
                          ),
                          Transform.scale(
                            scale: scale,
                            child: Icon(
                              CupertinoIcons.heart_fill,
                              size: 46,
                              color: waveMode == HeartbeatWaveMode.idle
                                  ? IosColors.systemRed.withValues(alpha: 0.72)
                                  : IosColors.systemPink,
                            ),
                          ),
                        ],
                      );
                    },
                  ),
                ),
                const SizedBox(width: 12),
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Row(
                        crossAxisAlignment: CrossAxisAlignment.baseline,
                        textBaseline: TextBaseline.alphabetic,
                        children: [
                          Text(
                            bpm != null ? bpm.round().toString() : '—',
                            style: const TextStyle(
                              color: IosColors.label,
                              fontSize: 56,
                              height: 1.0,
                              fontWeight: FontWeight.w800,
                              letterSpacing: -1.5,
                              fontFeatures: [FontFeature.tabularFigures()],
                            ),
                          ),
                          const SizedBox(width: 7),
                          Text(
                            s.bpm,
                            style: const TextStyle(
                              color: IosColors.systemPink,
                              fontSize: 17,
                              fontWeight: FontWeight.w700,
                            ),
                          ),
                        ],
                      ),
                      const SizedBox(height: 6),
                      Wrap(
                        spacing: 8,
                        runSpacing: 6,
                        crossAxisAlignment: WrapCrossAlignment.center,
                        children: [
                          if (zone != null)
                            Container(
                              padding: const EdgeInsets.symmetric(
                                horizontal: 9,
                                vertical: 3,
                              ),
                              decoration: BoxDecoration(
                                color: zone.color.withValues(alpha: 0.16),
                                borderRadius: BorderRadius.circular(999),
                                border: Border.all(
                                  color: zone.color.withValues(alpha: 0.4),
                                  width: 0.7,
                                ),
                              ),
                              child: Text(
                                zone.label,
                                style: TextStyle(
                                  color: zone.color,
                                  fontSize: 11.5,
                                  fontWeight: FontWeight.w700,
                                ),
                              ),
                            ),
                          if (live.speculative &&
                              waveMode == HeartbeatWaveMode.liveBeat)
                            Container(
                              padding: const EdgeInsets.symmetric(
                                horizontal: 8,
                                vertical: 3,
                              ),
                              decoration: BoxDecoration(
                                color: IosColors.systemPink.withValues(
                                  alpha: 0.14,
                                ),
                                borderRadius: BorderRadius.circular(999),
                              ),
                              child: const Text(
                                'Watch PPG',
                                style: TextStyle(
                                  color: IosColors.systemPink,
                                  fontSize: 11,
                                  fontWeight: FontWeight.w700,
                                ),
                              ),
                            ),
                        ],
                      ),
                    ],
                  ),
                ),
              ],
            ),
            const SizedBox(height: 16),
            ClipRRect(
              borderRadius: BorderRadius.circular(14),
              child: Container(
                height: 78,
                width: double.infinity,
                decoration: BoxDecoration(
                  color: HealthColors.ecgPaperBackground,
                  borderRadius: BorderRadius.circular(14),
                  border: Border.all(
                    color: IosColors.systemPink.withValues(alpha: 0.24),
                  ),
                ),
                child: CustomPaint(
                  painter: LiveHeartbeatWavePainter(
                    mode: waveMode,
                    bpm: bpm ?? 72.0,
                    waveAnimation: waveAnimation,
                  ),
                ),
              ),
            ),
            const SizedBox(height: 16),
            if (connected) ...[
              Row(
                children: [
                  Expanded(
                    child: CupertinoButton(
                      padding: const EdgeInsets.symmetric(
                        horizontal: 14,
                        vertical: 12,
                      ),
                      borderRadius: BorderRadius.circular(14),
                      color: live.monitorActive
                          ? IosColors.tertiarySystemBackground
                          : IosColors.systemPink,
                      onPressed: togglingLive ? null : onToggleLive,
                      child: Row(
                        mainAxisAlignment: MainAxisAlignment.center,
                        children: [
                          if (togglingLive)
                            const CupertinoActivityIndicator(radius: 8)
                          else
                            Icon(
                              live.monitorActive
                                  ? CupertinoIcons.stop_fill
                                  : CupertinoIcons.heart_fill,
                              size: 16,
                              color: IosColors.label,
                            ),
                          const SizedBox(width: 7),
                          Flexible(
                            child: Text(
                              live.monitorActive ? u.stopLive : u.measurePulse,
                              maxLines: 1,
                              overflow: TextOverflow.ellipsis,
                              style: const TextStyle(
                                color: IosColors.label,
                                fontSize: 14,
                                fontWeight: FontWeight.w700,
                              ),
                            ),
                          ),
                        ],
                      ),
                    ),
                  ),
                  const SizedBox(width: 10),
                  Flexible(
                    child: CupertinoButton(
                      padding: const EdgeInsets.symmetric(
                        horizontal: 12,
                        vertical: 12,
                      ),
                      borderRadius: BorderRadius.circular(14),
                      color: IosColors.systemPink.withValues(alpha: 0.16),
                      onPressed: wakingWatch ? null : onWakeWatch,
                      child: Row(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          if (wakingWatch)
                            const CupertinoActivityIndicator(radius: 8)
                          else
                            const Icon(
                              CupertinoIcons.radiowaves_right,
                              size: 16,
                              color: IosColors.systemPink,
                            ),
                          const SizedBox(width: 6),
                          Flexible(
                            child: Text(
                              u.wakeWatchSensor,
                              maxLines: 1,
                              overflow: TextOverflow.ellipsis,
                              style: const TextStyle(
                                color: IosColors.systemPink,
                                fontSize: 13,
                                fontWeight: FontWeight.w700,
                              ),
                            ),
                          ),
                        ],
                      ),
                    ),
                  ),
                ],
              ),
              if (feedback != null) ...[
                const SizedBox(height: 10),
                Text(
                  feedback,
                  style: TextStyle(
                    color: live.workoutTriggerStatus == 'STARTED'
                        ? IosColors.systemGreen
                        : IosColors.systemOrange,
                    fontSize: 12,
                    fontWeight: FontWeight.w600,
                  ),
                ),
              ],
              const SizedBox(height: 8),
              Text(
                u.watchPpgTip,
                style: const TextStyle(
                  color: IosColors.secondaryLabel,
                  fontSize: 11.5,
                  height: 1.35,
                ),
              ),
            ] else
              Text(
                u.watchDisconnectedHint,
                style: const TextStyle(
                  color: IosColors.systemOrange,
                  fontSize: 12.5,
                  fontWeight: FontWeight.w600,
                ),
              ),
          ],
        ),
      ),
    );
  }
}
