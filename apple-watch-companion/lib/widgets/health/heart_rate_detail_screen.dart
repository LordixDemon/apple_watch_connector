import 'dart:async';
import 'dart:math' as math;
import 'package:flutter/cupertino.dart';
import 'package:flutter/services.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../models/health_dashboard.dart';
import '../../providers/watch_provider.dart';
import '../../theme/ios_colors.dart';
import '../ios_nav_bar.dart';
import '../liquid_glass/ios26_controls.dart';
import '../liquid_glass/liquid_glass_surface.dart';
import '../liquid_glass/liquid_glass_tab_bar.dart';
import 'health_primitives.dart';
import 'heart_rate/heart_rate_summary_sections.dart';
import 'heart_rate/interactive_heart_rate_chart.dart';
import 'heart_rate/live_heart_monitor_hero.dart';
import 'heart_rate/live_heartbeat_wave_painter.dart';

typedef _HeartRateScreenSlice = ({
  bool connected,
  HealthDashboard? dashboard,
  LiveHeartRateState liveHeartRate,
  bool isCached,
});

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
  HeartbeatWaveMode _activeWaveMode = HeartbeatWaveMode.idle;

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
    required HeartbeatWaveMode mode,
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

    if (mode == HeartbeatWaveMode.liveBeat && bpm != null && bpm >= 20) {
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
    } else if (mode == HeartbeatWaveMode.listening) {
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
        (_nowMs - live.receivedAtMs!) <=
            const Duration(seconds: 90).inMilliseconds;
    final isFresh =
        slice.connected &&
        latest != null &&
        ((age != null && age <= const Duration(minutes: 2)) ||
            (live.monitorActive && live.hasReading && receivedRecently));

    final waveMode = isFresh
        ? HeartbeatWaveMode.liveBeat
        : (slice.connected && live.monitorActive
              ? HeartbeatWaveMode.listening
              : HeartbeatWaveMode.idle);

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
                    LiveHeartMonitorHero(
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
                      InteractiveHeartRateChartCard(
                        points: series,
                        vitals: vitals,
                        latestIsLive: isFresh,
                      ),
                      const SizedBox(height: 14),
                    ],
                    if (vitals != null) HeartMetricsSummaryCard(vitals: vitals),
                    if (series.isNotEmpty) ...[
                      const SizedBox(height: 14),
                      RecentHeartReadingsCard(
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
