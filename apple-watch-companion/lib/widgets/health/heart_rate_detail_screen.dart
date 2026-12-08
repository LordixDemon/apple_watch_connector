import 'dart:async';
import 'dart:math' as math;
import 'package:flutter/cupertino.dart';
import 'package:flutter/services.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../models/health_dashboard.dart';
import '../../providers/watch_provider.dart';
import '../../theme/companion_spacing.dart';
import '../../theme/health_colors.dart';
import '../../theme/ios_colors.dart';
import '../ios_nav_bar.dart';
import '../liquid_glass/ios26_controls.dart';
import '../liquid_glass/liquid_glass_surface.dart';
import '../liquid_glass/liquid_glass_tab_bar.dart';
import 'health_primitives.dart';

typedef _HeartRateScreenSlice = ({
  bool connected,
  HealthDashboard? dashboard,
  LiveHeartRateState liveHeartRate,
  bool isCached,
});

enum _HeartbeatWaveMode { liveBeat, listening, idle }

/// Flagship real-time Apple Watch Heart Rate monitor & 24h inspector.
///
/// Streams live optical PPG heart rate updates arriving over Apple Watch
/// NanoSync (`Message ID 7` Speculative Changes & urgent 3-second `Message ID 2`
/// deltas), supports triggering Watch sensor wakeup (`Message ID 8`), renders a
/// real-BPM-locked lub-dub beating heart + scrolling cardiac waveform when
/// readings are genuinely live, and provides a touch-scrubbable intraday chart.
class HeartRateDetailScreen extends StatefulWidget {
  final bool autoStartLive;

  const HeartRateDetailScreen({super.key, this.autoStartLive = false});

  @override
  State<HeartRateDetailScreen> createState() => _HeartRateDetailScreenState();
}

class _HeartRateDetailScreenState extends State<HeartRateDetailScreen>
    with TickerProviderStateMixin {
  late final AnimationController _beatController;
  late final AnimationController _waveController;
  Timer? _ageTimer;
  WatchProvider? _provider;
  bool _startedMonitorLocally = false;
  bool _togglingLive = false;
  bool _wakingWatch = false;
  int _nowMs = DateTime.now().millisecondsSinceEpoch;
  int? _lastLiveSampleTs;
  double? _lastBeatBpm;
  _HeartbeatWaveMode _activeWaveMode = _HeartbeatWaveMode.idle;

  @override
  void initState() {
    super.initState();
    _beatController = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 850),
    );
    _waveController = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 4000),
    );
    _ageTimer = Timer.periodic(const Duration(seconds: 1), (_) {
      if (mounted) {
        setState(() => _nowMs = DateTime.now().millisecondsSinceEpoch);
      }
    });
    if (widget.autoStartLive) {
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (!mounted) return;
        final provider = context.read<WatchProvider>();
        if (provider.device.isConnected) {
          unawaited(_startLiveMonitoring(provider, wakeWatch: true));
        }
      });
    }
  }

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    _provider = context.read<WatchProvider>();
  }

  @override
  void dispose() {
    _ageTimer?.cancel();
    _beatController.dispose();
    _waveController.dispose();
    if (_startedMonitorLocally) {
      final p = _provider;
      if (p != null) {
        unawaited(p.stopLiveHeartRate());
      }
    }
    super.dispose();
  }

  Future<void> _startLiveMonitoring(
    WatchProvider provider, {
    bool wakeWatch = true,
  }) async {
    if (_togglingLive) return;
    setState(() => _togglingLive = true);
    unawaited(HapticFeedback.lightImpact());
    try {
      final status = await provider.startLiveHeartRate();
      if (status == 'STARTED' || status == 'OK' || status == 'ACTIVE') {
        _startedMonitorLocally = true;
      }
      if (wakeWatch) {
        await provider.triggerHeartRateMeasurement();
      }
    } finally {
      if (mounted) setState(() => _togglingLive = false);
    }
  }

  Future<void> _stopLiveMonitoring(WatchProvider provider) async {
    if (_togglingLive) return;
    setState(() => _togglingLive = true);
    try {
      await provider.stopLiveHeartRate();
      _startedMonitorLocally = false;
    } finally {
      if (mounted) setState(() => _togglingLive = false);
    }
  }

  Future<void> _triggerWatchSensor(WatchProvider provider) async {
    if (_wakingWatch) return;
    setState(() => _wakingWatch = true);
    unawaited(HapticFeedback.lightImpact());
    try {
      if (!provider.liveHeartRate.monitorActive) {
        final s = await provider.startLiveHeartRate();
        if (s == 'STARTED' || s == 'OK' || s == 'ACTIVE') {
          _startedMonitorLocally = true;
        }
      }
      await provider.triggerHeartRateMeasurement();
    } finally {
      if (mounted) setState(() => _wakingWatch = false);
    }
  }

  /// Syncs animation controllers strictly to honest live telemetry state.
  void _syncAnimations({
    required _HeartbeatWaveMode mode,
    required double? bpm,
    required int? latestTs,
  }) {
    if (latestTs != null &&
        _lastLiveSampleTs != null &&
        latestTs > _lastLiveSampleTs!) {
      unawaited(HapticFeedback.selectionClick());
    }
    if (latestTs != null) {
      _lastLiveSampleTs = latestTs;
    }

    if (mode == _HeartbeatWaveMode.liveBeat && bpm != null && bpm >= 20) {
      final beatMs = (60000.0 / bpm).round().clamp(300, 1600);
      final targetDuration = Duration(milliseconds: beatMs);
      if (_lastBeatBpm == null ||
          (_lastBeatBpm! - bpm).abs() >= 1.0 ||
          _activeWaveMode != mode) {
        _lastBeatBpm = bpm;
        final currentVal = _beatController.value;
        _beatController.duration = targetDuration;
        if (_beatController.isAnimating) {
          _beatController.repeat(min: 0.0, max: 1.0, period: targetDuration);
          _beatController.value = currentVal;
        } else {
          _beatController.repeat();
        }
      }
      if (!_waveController.isAnimating) {
        _waveController.repeat();
      }
    } else if (mode == _HeartbeatWaveMode.listening) {
      if (_activeWaveMode != mode) {
        _lastBeatBpm = null;
        _beatController.duration = const Duration(milliseconds: 1400);
        _beatController.repeat();
      }
      if (!_waveController.isAnimating) {
        _waveController.repeat();
      }
    } else {
      if (_beatController.isAnimating) {
        _beatController.stop();
        _beatController.value = 0.0;
      }
      if (_waveController.isAnimating) {
        _waveController.stop();
        _waveController.value = 0.0;
      }
      _lastBeatBpm = null;
    }
    _activeWaveMode = mode;
  }

  TimedMetricPoint? _resolveLatestReading(
    VitalsDashboard? vitals,
    LiveHeartRateState live,
  ) {
    final hist = vitals?.heartRate;
    if (live.hasReading &&
        live.sampleTimestampMs != null &&
        live.sampleTimestampMs! > 0) {
      final livePoint = TimedMetricPoint(
        timestampMs: live.sampleTimestampMs!,
        value: live.bpm!,
      );
      if (hist == null || livePoint.timestampMs >= hist.timestampMs) {
        return livePoint;
      }
    }
    return hist;
  }

  List<TimedMetricPoint> _mergeSeries(
    VitalsDashboard? vitals,
    TimedMetricPoint? latest,
  ) {
    final base = vitals?.heartRateSeries ?? const <TimedMetricPoint>[];
    if (latest == null) return base;
    if (base.isEmpty) return [latest];
    if (latest.timestampMs > base.last.timestampMs) {
      return [...base, latest];
    }
    return base;
  }

  @override
  Widget build(BuildContext context) {
    final slice = context.select<WatchProvider, _HeartRateScreenSlice>(
      (p) => (
        connected: p.device.isConnected,
        dashboard: p.healthDashboard,
        liveHeartRate: p.liveHeartRate,
        isCached: p.isHealthCached,
      ),
    );
    final s = Strings.of(context);
    final u = HealthUnits.of(s.localeName);
    final vitals = slice.dashboard?.vitals;
    final live = slice.liveHeartRate;
    final latest = _resolveLatestReading(vitals, live);
    final series = _mergeSeries(vitals, latest);

    final age = latest != null && latest.timestampMs > 0
        ? Duration(milliseconds: math.max(0, _nowMs - latest.timestampMs))
        : null;
    final receivedRecently =
        live.receivedAtMs != null &&
        live.receivedAtMs! > 0 &&
        (_nowMs - live.receivedAtMs!) <= const Duration(seconds: 90).inMilliseconds;
    final isFresh =
        slice.connected &&
        latest != null &&
        ((age != null && age <= const Duration(minutes: 2)) ||
            (live.monitorActive && live.hasReading && receivedRecently));

    final waveMode = isFresh
        ? _HeartbeatWaveMode.liveBeat
        : (slice.connected && live.monitorActive
              ? _HeartbeatWaveMode.listening
              : _HeartbeatWaveMode.idle);

    _syncAnimations(
      mode: waveMode,
      bpm: latest?.value,
      latestTs: latest?.timestampMs,
    );

    final bottomClearance = LiquidGlassChromeScope.bottomClearanceOf(context);
    final provider = context.read<WatchProvider>();

    final trailingActions = slice.connected
        ? LiquidGlassActionPill(
            height: 36,
            actions: [
              CupertinoButton(
                padding: const EdgeInsets.symmetric(horizontal: 6),
                minimumSize: const Size(34, 34),
                onPressed: () => unawaited(provider.pullHealth()),
                child: const Icon(
                  CupertinoIcons.arrow_2_circlepath,
                  size: 18,
                  color: IosColors.systemPink,
                ),
              ),
            ],
          )
        : null;

    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(
        title: s.heartRate,
        backTintBorderColor: IosColors.systemPink.withValues(alpha: 0.55),
        trailing: trailingActions,
      ),
      child: AmbientTopGlow(
        glowColor: IosColors.healthHeartGlow,
        height: 300,
        child: Align(
          alignment: Alignment.topCenter,
          child: ConstrainedBox(
            constraints: const BoxConstraints(maxWidth: 880),
            child: CustomScrollView(
              physics: const BouncingScrollPhysics(
                parent: AlwaysScrollableScrollPhysics(),
              ),
              slivers: [
                SliverToBoxAdapter(
                  child: SizedBox(
                    height: MediaQuery.paddingOf(context).top + 56,
                  ),
                ),
                if (slice.connected)
                  CupertinoSliverRefreshControl(
                    onRefresh: () async {
                      await provider.pullHealth();
                    },
                  ),
                SliverList(
                  delegate: SliverChildListDelegate([
                    _LiveHeartMonitorHero(
                      connected: slice.connected,
                      latest: latest,
                      age: age,
                      live: live,
                      waveMode: waveMode,
                      beatAnimation: _beatController,
                      waveAnimation: _waveController,
                      togglingLive: _togglingLive,
                      wakingWatch: _wakingWatch,
                      onToggleLive: () => live.monitorActive
                          ? _stopLiveMonitoring(provider)
                          : _startLiveMonitoring(provider),
                      onWakeWatch: () => _triggerWatchSensor(provider),
                    ),
                    const SizedBox(height: 14),
                    if (series.isNotEmpty) ...[
                      _InteractiveHeartRateChartCard(
                        points: series,
                        vitals: vitals,
                        latestIsLive: isFresh,
                      ),
                      const SizedBox(height: 14),
                    ],
                    if (vitals != null) _HeartMetricsSummaryCard(vitals: vitals),
                    if (series.isNotEmpty) ...[
                      const SizedBox(height: 14),
                      _RecentHeartReadingsCard(
                        points: series,
                        latestIsLive: isFresh,
                      ),
                    ] else if (latest == null) ...[
                      const SizedBox(height: 8),
                      HealthSectionCard(
                        child: Text(
                          u.noReadingsYet,
                          style: const TextStyle(
                            color: IosColors.secondaryLabel,
                            fontSize: 13.5,
                            height: 1.35,
                          ),
                        ),
                      ),
                    ],
                    SizedBox(height: bottomClearance),
                  ]),
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }
}

/// Evaluates a realistic dual-peak cardiac lub-dub systolic scale pulse.
double _lubDubScale(double t) {
  if (t < 0.14) {
    final p = t / 0.14;
    return 1.0 + 0.22 * math.sin(p * math.pi * 0.5);
  }
  if (t < 0.25) {
    final p = (t - 0.14) / 0.11;
    return 1.22 - 0.17 * p;
  }
  if (t < 0.36) {
    final p = (t - 0.25) / 0.11;
    return 1.05 + 0.09 * math.sin(p * math.pi);
  }
  if (t < 0.52) {
    final p = (t - 0.36) / 0.16;
    return 1.05 - 0.05 * p;
  }
  return 1.0;
}

class _LiveHeartMonitorHero extends StatelessWidget {
  final bool connected;
  final TimedMetricPoint? latest;
  final Duration? age;
  final LiveHeartRateState live;
  final _HeartbeatWaveMode waveMode;
  final Animation<double> beatAnimation;
  final Animation<double> waveAnimation;
  final bool togglingLive;
  final bool wakingWatch;
  final VoidCallback onToggleLive;
  final VoidCallback onWakeWatch;

  const _LiveHeartMonitorHero({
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
      _HeartbeatWaveMode.liveBeat => IosColors.systemGreen,
      _HeartbeatWaveMode.listening => IosColors.systemOrange,
      _HeartbeatWaveMode.idle => IosColors.secondaryLabel,
    };
    final badgeText = switch (waveMode) {
      _HeartbeatWaveMode.liveBeat => u.liveMonitoringBadge,
      _HeartbeatWaveMode.listening => u.waitingForWatchSensor,
      _HeartbeatWaveMode.idle => u.latestReadingBadge,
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
            color: waveMode == _HeartbeatWaveMode.liveBeat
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
                    final dotAlpha = waveMode == _HeartbeatWaveMode.idle
                        ? 0.9
                        : 0.45 + 0.55 * (1.0 - beatAnimation.value).clamp(0.0, 1.0);
                    return Container(
                      width: 8,
                      height: 8,
                      decoration: BoxDecoration(
                        color: badgeColor.withValues(alpha: dotAlpha),
                        shape: BoxShape.circle,
                        boxShadow: waveMode == _HeartbeatWaveMode.liveBeat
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
                        _HeartbeatWaveMode.liveBeat => _lubDubScale(
                          beatAnimation.value,
                        ),
                        _HeartbeatWaveMode.listening =>
                          1.0 +
                              0.08 *
                                  math.sin(beatAnimation.value * math.pi * 2),
                        _HeartbeatWaveMode.idle => 1.0,
                      };
                      final glowAlpha = switch (waveMode) {
                        _HeartbeatWaveMode.liveBeat =>
                          0.16 + ((scale - 1.0) / 0.22).clamp(0.0, 1.0) * 0.34,
                        _HeartbeatWaveMode.listening => 0.16,
                        _HeartbeatWaveMode.idle => 0.08,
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
                              color: waveMode == _HeartbeatWaveMode.idle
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
                              waveMode == _HeartbeatWaveMode.liveBeat)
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
                child: AnimatedBuilder(
                  animation: waveAnimation,
                  builder: (_, _) => CustomPaint(
                    painter: _LiveHeartbeatWavePainter(
                      mode: waveMode,
                      bpm: bpm ?? 72.0,
                      phase: waveAnimation.value,
                    ),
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

/// Real-time scrolling cardiac monitor trace locked mathematically to live BPM.
class _LiveHeartbeatWavePainter extends CustomPainter {
  final _HeartbeatWaveMode mode;
  final double bpm;
  final double phase; // 0.0 -> 1.0 over 4.0 seconds

  const _LiveHeartbeatWavePainter({
    required this.mode,
    required this.bpm,
    required this.phase,
  });

  static double _cardiacSample(double cycleT) {
    // Realistic Lead-I P-QRS-T complex normalized to [-0.35, +1.0].
    double v = 0.0;
    // P wave
    final dp = (cycleT - 0.14) / 0.045;
    v += 0.14 * math.exp(-dp * dp);
    // Q dip
    final dq = (cycleT - 0.235) / 0.014;
    v -= 0.16 * math.exp(-dq * dq);
    // R spike
    final dr = (cycleT - 0.26) / 0.015;
    v += 1.00 * math.exp(-dr * dr);
    // S dip
    final ds = (cycleT - 0.295) / 0.017;
    v -= 0.28 * math.exp(-ds * ds);
    // T wave
    final dt = (cycleT - 0.47) / 0.068;
    v += 0.24 * math.exp(-dt * dt);
    return v;
  }

  @override
  void paint(Canvas canvas, Size size) {
    if (size.width <= 4 || size.height <= 4) return;

    final fineGrid = Paint()
      ..color = HealthColors.ecgGridFine
      ..strokeWidth = 0.55;
    final majorGrid = Paint()
      ..color = HealthColors.ecgGridMajor
      ..strokeWidth = 0.85;

    const minorStep = 8.0;
    var col = 0;
    for (double x = 0; x <= size.width; x += minorStep, col++) {
      canvas.drawLine(
        Offset(x, 0),
        Offset(x, size.height),
        col % 5 == 0 ? majorGrid : fineGrid,
      );
    }
    var row = 0;
    for (double y = 0; y <= size.height; y += minorStep, row++) {
      canvas.drawLine(
        Offset(0, y),
        Offset(size.width, y),
        row % 5 == 0 ? majorGrid : fineGrid,
      );
    }

    final midY = size.height * 0.62;
    if (mode == _HeartbeatWaveMode.idle) {
      final baseline = Paint()
        ..color = IosColors.systemPink.withValues(alpha: 0.34)
        ..strokeWidth = 1.4;
      canvas.drawLine(Offset(0, midY), Offset(size.width, midY), baseline);
      return;
    }

    const windowSec = 4.0;
    final headX = phase * size.width;
    final gapW = math.max(12.0, size.width * 0.045);
    final beatPeriodSec = (60.0 / bpm.clamp(30.0, 220.0));
    final amp = size.height * 0.48;

    final segments = <Path>[];
    Path? current;
    final step = math.max(1.5, size.width / 220.0);

    for (double x = 0; x <= size.width; x += step) {
      final distAhead = (x - headX + size.width) % size.width;
      if (distAhead < gapW) {
        if (current != null) {
          segments.add(current);
          current = null;
        }
        continue;
      }
      final tSec = (x / size.width) * windowSec;
      final double y;
      if (mode == _HeartbeatWaveMode.liveBeat) {
        final cycleT = (tSec % beatPeriodSec) / beatPeriodSec;
        y = midY - _cardiacSample(cycleT) * amp;
      } else {
        // Gentle low-amplitude searching ripple while waiting for Watch sensor.
        y =
            midY -
            math.sin((tSec * 2.4 + phase * 6.283) * math.pi) * 3.0 *
                math.exp(-((x - headX).abs() / (size.width * 0.25)));
      }
      if (current == null) {
        current = Path()..moveTo(x, y);
      } else {
        current.lineTo(x, y);
      }
    }
    if (current != null) segments.add(current);

    final traceColor = mode == _HeartbeatWaveMode.liveBeat
        ? IosColors.systemPink
        : IosColors.systemOrange;
    final glowPaint = Paint()
      ..color = traceColor.withValues(alpha: 0.32)
      ..style = PaintingStyle.stroke
      ..strokeWidth = 4.2
      ..strokeCap = StrokeCap.round
      ..strokeJoin = StrokeJoin.round;
    final strokePaint = Paint()
      ..color = traceColor
      ..style = PaintingStyle.stroke
      ..strokeWidth = 1.9
      ..strokeCap = StrokeCap.round
      ..strokeJoin = StrokeJoin.round;

    for (final path in segments) {
      canvas.drawPath(path, glowPaint);
      canvas.drawPath(path, strokePaint);
    }

    // Phosphor leading cursor dot at scan head.
    final headTSec = (headX / size.width) * windowSec;
    final headY = mode == _HeartbeatWaveMode.liveBeat
        ? midY - _cardiacSample((headTSec % beatPeriodSec) / beatPeriodSec) * amp
        : midY;
    canvas.drawCircle(
      Offset(headX, headY),
      5.5,
      Paint()..color = traceColor.withValues(alpha: 0.35),
    );
    canvas.drawCircle(
      Offset(headX, headY),
      2.6,
      Paint()..color = IosColors.label,
    );
  }

  @override
  bool shouldRepaint(covariant _LiveHeartbeatWavePainter oldDelegate) =>
      oldDelegate.mode != mode ||
      oldDelegate.bpm != bpm ||
      oldDelegate.phase != phase;
}

class _InteractiveHeartRateChartCard extends StatefulWidget {
  final List<TimedMetricPoint> points;
  final VitalsDashboard? vitals;
  final bool latestIsLive;

  const _InteractiveHeartRateChartCard({
    required this.points,
    required this.vitals,
    required this.latestIsLive,
  });

  @override
  State<_InteractiveHeartRateChartCard> createState() =>
      _InteractiveHeartRateChartCardState();
}

class _InteractiveHeartRateChartCardState
    extends State<_InteractiveHeartRateChartCard> {
  int? _selectedIndex;

  void _selectForDx(double dx, double width) {
    final pts = widget.points;
    if (pts.isEmpty) return;
    final plotW = math.max(1.0, width - 34.0);
    final norm = (dx / plotW).clamp(0.0, 1.0);
    final minTs = pts.first.timestampMs;
    final maxTs = pts.last.timestampMs;
    final span = maxTs - minTs;
    int best = 0;
    if (pts.length == 1 || span <= 0) {
      best = 0;
    } else {
      final targetTs = minTs + norm * span;
      double bestDist = double.infinity;
      for (var i = 0; i < pts.length; i++) {
        final d = (pts[i].timestampMs - targetTs).abs();
        if (d < bestDist) {
          bestDist = d;
          best = i;
        }
      }
    }
    if (best != _selectedIndex) {
      unawaited(HapticFeedback.selectionClick());
      setState(() => _selectedIndex = best);
    }
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final u = HealthUnits.of(s.localeName);
    final pts = widget.points;
    final selected =
        _selectedIndex != null && _selectedIndex! < pts.length
        ? pts[_selectedIndex!]
        : null;

    double minV = double.infinity;
    double maxV = double.negativeInfinity;
    double sum = 0;
    for (final p in pts) {
      if (p.value < minV) minV = p.value;
      if (p.value > maxV) maxV = p.value;
      sum += p.value;
    }
    final displayMin = widget.vitals?.heartRateTodayMin ?? minV;
    final displayMax = widget.vitals?.heartRateTodayMax ?? maxV;
    final displayAvg =
        widget.vitals?.heartRateTodayAvg ?? (pts.isNotEmpty ? sum / pts.length : 0.0);

    return HealthSectionCard(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Expanded(child: HealthSectionTitle(u.intradayChartTitle)),
              if (selected != null)
                Container(
                  padding: const EdgeInsets.symmetric(
                    horizontal: 10,
                    vertical: 4,
                  ),
                  decoration: BoxDecoration(
                    color: IosColors.systemPink.withValues(alpha: 0.18),
                    borderRadius: BorderRadius.circular(999),
                  ),
                  child: Text(
                    '${selected.value.round()} ${s.bpm} · ${HealthFormat.clock(selected.timestampMs)}',
                    style: const TextStyle(
                      color: IosColors.label,
                      fontSize: 12,
                      fontWeight: FontWeight.w700,
                      fontFeatures: [FontFeature.tabularFigures()],
                    ),
                  ),
                )
              else
                Text(
                  u.scrubChartHint,
                  style: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 11,
                  ),
                ),
            ],
          ),
          const SizedBox(height: 14),
          LayoutBuilder(
            builder: (context, constraints) => GestureDetector(
              behavior: HitTestBehavior.opaque,
              onTapDown: (d) => _selectForDx(d.localPosition.dx, constraints.maxWidth),
              onHorizontalDragStart: (d) =>
                  _selectForDx(d.localPosition.dx, constraints.maxWidth),
              onHorizontalDragUpdate: (d) =>
                  _selectForDx(d.localPosition.dx, constraints.maxWidth),
              onHorizontalDragEnd: (_) => setState(() => _selectedIndex = null),
              child: SizedBox(
                height: 168,
                width: double.infinity,
                child: CustomPaint(
                  painter: _ScrubbableHeartRatePainter(
                    points: pts,
                    selectedIndex: _selectedIndex,
                    highlightLastAsLive: widget.latestIsLive,
                  ),
                ),
              ),
            ),
          ),
          const SizedBox(height: 6),
          Row(
            mainAxisAlignment: MainAxisAlignment.spaceBetween,
            children: [
              Text(
                HealthFormat.clock(pts.first.timestampMs),
                style: const TextStyle(
                  color: IosColors.secondaryLabel,
                  fontSize: 10.5,
                  fontFeatures: [FontFeature.tabularFigures()],
                ),
              ),
              if (pts.length > 2)
                Text(
                  HealthFormat.clock(pts[pts.length ~/ 2].timestampMs),
                  style: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 10.5,
                    fontFeatures: [FontFeature.tabularFigures()],
                  ),
                ),
              if (pts.length > 1)
                Text(
                  HealthFormat.clock(pts.last.timestampMs),
                  style: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 10.5,
                    fontFeatures: [FontFeature.tabularFigures()],
                  ),
                ),
            ],
          ),
          const SizedBox(height: 14),
          Row(
            children: [
              Expanded(
                child: _RangeStatPill(
                  label: u.minLabel,
                  value: displayMin.isFinite ? '${displayMin.round()}' : '—',
                  unit: s.bpm,
                  color: IosColors.systemTeal,
                ),
              ),
              const SizedBox(width: 8),
              Expanded(
                child: _RangeStatPill(
                  label: u.avgLabel,
                  value: displayAvg > 0 ? '${displayAvg.round()}' : '—',
                  unit: s.bpm,
                  color: IosColors.systemPink,
                ),
              ),
              const SizedBox(width: 8),
              Expanded(
                child: _RangeStatPill(
                  label: u.maxLabel,
                  value: displayMax.isFinite ? '${displayMax.round()}' : '—',
                  unit: s.bpm,
                  color: IosColors.systemOrange,
                ),
              ),
            ],
          ),
        ],
      ),
    );
  }
}

class _RangeStatPill extends StatelessWidget {
  final String label;
  final String value;
  final String unit;
  final Color color;

  const _RangeStatPill({
    required this.label,
    required this.value,
    required this.unit,
    required this.color,
  });

  @override
  Widget build(BuildContext context) {
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 10),
      decoration: BoxDecoration(
        color: HealthColors.metricTileBackground,
        borderRadius: BorderRadius.circular(14),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(
            label,
            style: const TextStyle(
              color: IosColors.secondaryLabel,
              fontSize: 11,
              fontWeight: FontWeight.w600,
            ),
          ),
          const SizedBox(height: 4),
          Row(
            crossAxisAlignment: CrossAxisAlignment.baseline,
            textBaseline: TextBaseline.alphabetic,
            children: [
              Text(
                value,
                style: const TextStyle(
                  color: IosColors.label,
                  fontSize: 20,
                  fontWeight: FontWeight.w800,
                  fontFeatures: [FontFeature.tabularFigures()],
                ),
              ),
              const SizedBox(width: 3),
              Flexible(
                child: Text(
                  unit,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: TextStyle(
                    color: color,
                    fontSize: 10.5,
                    fontWeight: FontWeight.w700,
                  ),
                ),
              ),
            ],
          ),
        ],
      ),
    );
  }
}

class _ScrubbableHeartRatePainter extends CustomPainter {
  final List<TimedMetricPoint> points;
  final int? selectedIndex;
  final bool highlightLastAsLive;

  const _ScrubbableHeartRatePainter({
    required this.points,
    required this.selectedIndex,
    required this.highlightLastAsLive,
  });

  @override
  void paint(Canvas canvas, Size size) {
    if (points.isEmpty || size.width <= 10 || size.height <= 10) return;

    double minV = double.infinity;
    double maxV = double.negativeInfinity;
    for (final p in points) {
      if (p.value < minV) minV = p.value;
      if (p.value > maxV) maxV = p.value;
    }
    final pad = math.max(6.0, (maxV - minV) * 0.16);
    final yMin = math.max(30.0, (minV - pad).floorToDouble());
    final yMax = math.max(yMin + 12.0, (maxV + pad).ceilToDouble());

    final minTs = points.first.timestampMs;
    final maxTs = points.last.timestampMs;
    final tsSpan = math.max(1, maxTs - minTs);

    const topPad = 10.0;
    const bottomPad = 10.0;
    final plotH = size.height - topPad - bottomPad;
    final plotW = size.width - 34.0;
    if (plotW <= 4 || plotH <= 4) return;

    final gridPaint = Paint()
      ..color = IosColors.separator.withValues(alpha: 0.42)
      ..strokeWidth = 0.8;

    for (final frac in const [0.0, 0.5, 1.0]) {
      final y = topPad + plotH * frac;
      canvas.drawLine(Offset(0, y), Offset(plotW, y), gridPaint);
      final labelVal = (yMax - (yMax - yMin) * frac).round().toString();
      final tp = TextPainter(
        text: TextSpan(
          text: labelVal,
          style: const TextStyle(
            color: IosColors.secondaryLabel,
            fontSize: 10,
            fontFeatures: [FontFeature.tabularFigures()],
          ),
        ),
        textDirection: TextDirection.ltr,
      )..layout();
      tp.paint(canvas, Offset(plotW + 6, y - tp.height / 2));
      tp.dispose();
    }

    Offset ptToOffset(TimedMetricPoint p) {
      final x = points.length == 1
          ? plotW / 2
          : ((p.timestampMs - minTs) / tsSpan).clamp(0.0, 1.0) * plotW;
      final normY = ((p.value - yMin) / (yMax - yMin)).clamp(0.0, 1.0);
      final y = topPad + plotH * (1.0 - normY);
      return Offset(x, y);
    }

    final offsets = points.map(ptToOffset).toList(growable: false);

    if (offsets.length >= 2) {
      final fillPath = Path()..moveTo(offsets.first.dx, topPad + plotH);
      for (final o in offsets) {
        fillPath.lineTo(o.dx, o.dy);
      }
      fillPath.lineTo(offsets.last.dx, topPad + plotH);
      fillPath.close();

      final fillPaint = Paint()
        ..shader = LinearGradient(
          begin: Alignment.topCenter,
          end: Alignment.bottomCenter,
          colors: [
            IosColors.systemPink.withValues(alpha: 0.30),
            IosColors.systemPink.withValues(alpha: 0.0),
          ],
        ).createShader(Rect.fromLTWH(0, topPad, plotW, plotH));
      canvas.drawPath(fillPath, fillPaint);

      final linePath = Path()..moveTo(offsets.first.dx, offsets.first.dy);
      for (var i = 1; i < offsets.length; i++) {
        linePath.lineTo(offsets[i].dx, offsets[i].dy);
      }
      final linePaint = Paint()
        ..color = IosColors.systemPink
        ..style = PaintingStyle.stroke
        ..strokeWidth = 2.2
        ..strokeCap = StrokeCap.round
        ..strokeJoin = StrokeJoin.round;
      canvas.drawPath(linePath, linePaint);
    }

    final dotPaint = Paint()..color = IosColors.systemPink;
    final dotRadius = offsets.length > 48 ? 2.1 : 3.2;
    for (final o in offsets) {
      canvas.drawCircle(o, dotRadius, dotPaint);
    }

    if (highlightLastAsLive && offsets.isNotEmpty) {
      final last = offsets.last;
      canvas.drawCircle(
        last,
        7.0,
        Paint()..color = IosColors.systemGreen.withValues(alpha: 0.28),
      );
      canvas.drawCircle(last, 3.8, Paint()..color = IosColors.systemGreen);
    }

    if (selectedIndex != null &&
        selectedIndex! >= 0 &&
        selectedIndex! < offsets.length) {
      final sel = offsets[selectedIndex!];
      canvas.drawLine(
        Offset(sel.dx, topPad),
        Offset(sel.dx, topPad + plotH),
        Paint()
          ..color = IosColors.label.withValues(alpha: 0.55)
          ..strokeWidth = 1.2,
      );
      canvas.drawCircle(
        sel,
        8.5,
        Paint()..color = IosColors.systemPink.withValues(alpha: 0.35),
      );
      canvas.drawCircle(sel, 4.5, Paint()..color = IosColors.label);
    }
  }

  @override
  bool shouldRepaint(covariant _ScrubbableHeartRatePainter oldDelegate) =>
      oldDelegate.points != points ||
      oldDelegate.selectedIndex != selectedIndex ||
      oldDelegate.highlightLastAsLive != highlightLastAsLive;
}

class _HeartMetricsSummaryCard extends StatelessWidget {
  final VitalsDashboard vitals;

  const _HeartMetricsSummaryCard({required this.vitals});

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final u = HealthUnits.of(s.localeName);
    final tiles = <Widget>[
      if (vitals.restingHeartRateBpm case final rhr?)
        HealthMetricTile(
          icon: CupertinoIcons.heart,
          color: IosColors.systemPink,
          label: s.healthRestingHr,
          value: rhr.value.round().toString(),
          unit: s.bpm,
          detail: HealthFormat.clock(rhr.timestampMs),
        ),
      if (vitals.walkingHeartRateAvgBpm case final whr?)
        HealthMetricTile(
          icon: CupertinoIcons.person_fill,
          color: IosColors.systemRed,
          label: s.healthWalkingHr,
          value: whr.value.round().toString(),
          unit: s.bpm,
          detail: HealthFormat.clock(whr.timestampMs),
        ),
      if (vitals.heartRateRecoveryBpm case final rec?)
        HealthMetricTile(
          icon: CupertinoIcons.arrow_down_circle_fill,
          color: IosColors.systemGreen,
          label: s.healthHrRecovery,
          value: rec.value.round().toString(),
          unit: s.bpm,
          detail: HealthFormat.clock(rec.timestampMs),
        ),
      if (vitals.hrvSdnnMs case final hrv?)
        HealthMetricTile(
          icon: CupertinoIcons.waveform_path_ecg,
          color: IosColors.systemTeal,
          label: s.healthHrv,
          value: hrv.value.round().toString(),
          unit: u.ms,
          detail: HealthFormat.clock(hrv.timestampMs),
        ),
      if (vitals.vo2Max case final vo2?)
        HealthMetricTile(
          icon: CupertinoIcons.gauge,
          color: IosColors.activityGreen,
          label: s.healthVo2Max,
          value: HealthFormat.compactNumber(vo2.value),
          unit: 'VO2',
          detail: HealthFormat.clock(vo2.timestampMs),
        ),
    ];

    if (tiles.isEmpty && !vitals.hasAlerts) return const SizedBox.shrink();

    return HealthSectionCard(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          HealthSectionTitle(s.heartCategory.toUpperCase()),
          if (tiles.isNotEmpty) ...[
            const SizedBox(height: 12),
            HealthMetricGrid(minTileWidth: 110, children: tiles),
          ],
          if (vitals.hasAlerts) ...[
            const SizedBox(height: 12),
            _HeartAlertsCompactBanner(vitals: vitals),
          ],
        ],
      ),
    );
  }
}

class _HeartAlertsCompactBanner extends StatelessWidget {
  final VitalsDashboard vitals;

  const _HeartAlertsCompactBanner({required this.vitals});

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final parts = <String>[
      if (vitals.highHeartRateEvents7d > 0)
        s.healthAlertHighHr(vitals.highHeartRateEvents7d),
      if (vitals.lowHeartRateEvents7d > 0)
        s.healthAlertLowHr(vitals.lowHeartRateEvents7d),
      if (vitals.irregularRhythmEvents7d > 0)
        s.healthAlertIrregularRhythm(vitals.irregularRhythmEvents7d),
    ];
    if (parts.isEmpty) return const SizedBox.shrink();
    return Container(
      padding: const EdgeInsets.all(12),
      decoration: BoxDecoration(
        color: IosColors.systemOrange.withValues(alpha: 0.14),
        borderRadius: BorderRadius.circular(12),
        border: Border.all(
          color: IosColors.systemOrange.withValues(alpha: 0.45),
        ),
      ),
      child: Row(
        children: [
          const Icon(
            CupertinoIcons.exclamationmark_triangle_fill,
            color: IosColors.systemOrange,
            size: 18,
          ),
          const SizedBox(width: 10),
          Expanded(
            child: Text(
              parts.join(' · '),
              style: const TextStyle(color: IosColors.label, fontSize: 12.5),
            ),
          ),
        ],
      ),
    );
  }
}

class _RecentHeartReadingsCard extends StatelessWidget {
  final List<TimedMetricPoint> points;
  final bool latestIsLive;

  const _RecentHeartReadingsCard({
    required this.points,
    required this.latestIsLive,
  });

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final u = HealthUnits.of(s.localeName);
    final recent = points.reversed.take(12).toList(growable: false);

    return HealthSectionCard(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          HealthSectionTitle(u.recentReadingsTitle),
          const SizedBox(height: 10),
          for (var i = 0; i < recent.length; i++) ...[
            if (i > 0)
              Container(
                height: 0.5,
                margin: const EdgeInsets.symmetric(vertical: 8),
                color: IosColors.separator.withValues(alpha: 0.5),
              ),
            _RecentReadingRow(
              point: recent[i],
              isLiveTop: i == 0 && latestIsLive,
            ),
          ],
        ],
      ),
    );
  }
}

class _RecentReadingRow extends StatelessWidget {
  final TimedMetricPoint point;
  final bool isLiveTop;

  const _RecentReadingRow({required this.point, required this.isLiveTop});

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final u = HealthUnits.of(s.localeName);
    final zone = u.heartRateZone(point.value);

    return Row(
      children: [
        Container(
          width: 8,
          height: 8,
          decoration: BoxDecoration(
            color: isLiveTop ? IosColors.systemGreen : zone.color,
            shape: BoxShape.circle,
          ),
        ),
        const SizedBox(width: 10),
        Text(
          '${point.value.round()}',
          style: const TextStyle(
            color: IosColors.label,
            fontSize: 17,
            fontWeight: FontWeight.w800,
            fontFeatures: [FontFeature.tabularFigures()],
          ),
        ),
        const SizedBox(width: 4),
        Text(
          s.bpm,
          style: const TextStyle(
            color: IosColors.systemPink,
            fontSize: 12,
            fontWeight: FontWeight.w700,
          ),
        ),
        const SizedBox(width: 10),
        Expanded(
          child: Text(
            zone.label,
            maxLines: 1,
            overflow: TextOverflow.ellipsis,
            style: TextStyle(
              color: zone.color,
              fontSize: 12,
              fontWeight: FontWeight.w600,
            ),
          ),
        ),
        Text(
          HealthFormat.clock(point.timestampMs),
          style: const TextStyle(
            color: IosColors.secondaryLabel,
            fontSize: 12.5,
            fontFeatures: [FontFeature.tabularFigures()],
          ),
        ),
      ],
    );
  }
}
