import '../l10n/strings.dart';
import 'dart:async';
import 'package:flutter/cupertino.dart';
import '../models/watch_telemetry.dart';
import '../theme/ios_colors.dart';

class WatchTelemetryPanel extends StatefulWidget {
  final WatchTelemetry telemetry;
  final bool connected;
  final Future<String> Function() refresh;
  final DateTime Function()? clock;
  const WatchTelemetryPanel({
    super.key,
    required this.telemetry,
    required this.connected,
    required this.refresh,
    this.clock,
  });
  @override
  State<WatchTelemetryPanel> createState() => _WatchTelemetryPanelState();
}

class _WatchTelemetryPanelState extends State<WatchTelemetryPanel> {
  Timer? _timer;
  int? _pendingSince;
  String? _result;
  bool _sending = false;
  DateTime get _now => widget.clock?.call() ?? DateTime.now();

  void _syncTimer() {
    final needsTicker =
        widget.connected &&
        (_pendingSince != null || widget.telemetry.isFreshAt(_now));
    if (needsTicker) {
      _timer ??= Timer.periodic(const Duration(seconds: 15), (_) {
        if (!mounted) return;
        setState(() {
          if (_pendingSince != null &&
              _now.millisecondsSinceEpoch - _pendingSince! >= 60000) {
            _pendingSince = null;
            _result = Strings.of(
              context,
            ).theWatchHasNotRepliedYetRefreshAgain;
          }
        });
        _syncTimer();
      });
    } else {
      _timer?.cancel();
      _timer = null;
    }
  }

  @override
  void initState() {
    super.initState();
    _syncTimer();
  }

  @override
  void didUpdateWidget(WatchTelemetryPanel oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (!widget.connected) {
      _pendingSince = null;
      _result = null;
    } else if (_pendingSince != null &&
        (widget.telemetry.observedAt ?? 0) >= _pendingSince! &&
        (widget.telemetry.observedAt ?? 0) >
            (oldWidget.telemetry.observedAt ?? 0)) {
      _pendingSince = null;
      _result = Strings.of(context).dataUpdated;
    }
    _syncTimer();
  }

  Future<void> _refresh() async {
    if (_sending || _pendingSince != null || !widget.connected) return;
    setState(() {
      _sending = true;
      _pendingSince = _now.millisecondsSinceEpoch;
      _result = null;
    });
    _syncTimer();
    String status;
    try {
      status = await widget.refresh();
    } catch (_) {
      status = 'UNAVAILABLE';
    }
    if (!mounted) return;
    setState(() {
      _sending = false;
      if (status != 'QUEUED') {
        _pendingSince = null;
        _result = Strings.of(context).couldNotSendRequest;
      }
    });
    _syncTimer();
  }

  @override
  void dispose() {
    _timer?.cancel();
    super.dispose();
  }

  (IconData, Color) _batteryVisual(WatchTelemetry telemetry, bool fresh) {
    final level = telemetry.batteryLevel;
    if (level == null) {
      return (CupertinoIcons.battery_empty, IosColors.systemGray);
    }
    if (telemetry.isCharging == true) {
      return (CupertinoIcons.battery_charging, IosColors.systemGreen);
    }
    final color = !fresh
        ? IosColors.systemGray
        : level <= 20
        ? IosColors.systemRed
        : level <= 40
        ? IosColors.systemYellow
        : IosColors.systemGreen;
    final icon = level >= 85
        ? CupertinoIcons.battery_100
        : level >= 45
        ? CupertinoIcons.battery_75_percent
        : CupertinoIcons.battery_25_percent;
    return (icon, color);
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final telemetry = widget.telemetry;
    final fresh = telemetry.isFreshAt(_now);
    final stamp = telemetry.observedAt;
    final local = stamp == null
        ? null
        : DateTime.fromMillisecondsSinceEpoch(stamp).toLocal();
    String two(int number) => number.toString().padLeft(2, '0');
    final updated = local == null
        ? s.noWatchDataYet
        : s.telemetryStatusTime(
            (fresh ? s.updated : s.dataIsStale).toString(),
            (two(local.hour)).toString(),
            (two(local.minute)).toString(),
            (two(local.second)).toString(),
          );
    final charging = telemetry.isCharging == null
        ? s.chargingUnknown
        : telemetry.isCharging!
        ? s.charging
        : s.notCharging;
    final (batteryIcon, batteryColor) = _batteryVisual(telemetry, fresh);
    final waiting = _pendingSince != null;

    return Container(
      padding: const EdgeInsets.fromLTRB(16, 14, 16, 6),
      decoration: BoxDecoration(
        color: IosColors.secondaryGroupedBackground,
        borderRadius: BorderRadius.circular(14),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        mainAxisSize: MainAxisSize.min,
        children: [
        Row(
          children: [
            Container(
              width: 34,
              height: 34,
              decoration: BoxDecoration(
                color: batteryColor.withValues(alpha: 0.16),
                borderRadius: BorderRadius.circular(9),
              ),
              child: Icon(batteryIcon, size: 19, color: batteryColor),
            ),
            const SizedBox(width: 12),
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(
                    telemetry.batteryLevel == null
                        ? s.battery2
                        : s.batteryReading(
                            (fresh ? s.battery3 : s.lastBattery).toString(),
                            (telemetry.batteryLevel).toString(),
                            (charging).toString(),
                          ),
                    style: TextStyle(
                      color: fresh ? IosColors.label : IosColors.secondaryLabel,
                      fontSize: 15,
                      fontWeight: FontWeight.w500,
                      letterSpacing: -0.24,
                      fontFeatures: const [FontFeature.tabularFigures()],
                    ),
                  ),
                  const SizedBox(height: 2),
                  Text(
                    widget.connected ? updated : s.noConnectionToWatch,
                    style: const TextStyle(
                      color: IosColors.secondaryLabel,
                      fontSize: 12,
                      letterSpacing: -0.05,
                    ),
                  ),
                ],
              ),
            ),
          ],
        ),
        if (_result != null)
          Padding(
            padding: const EdgeInsets.only(top: 6),
            child: Text(
              _result!,
              style: const TextStyle(
                color: IosColors.secondaryLabel,
                fontSize: 12,
              ),
            ),
          ),
        Align(
          alignment: AlignmentDirectional.centerStart,
          child: CupertinoButton(
            padding: const EdgeInsets.symmetric(vertical: 6),
            minimumSize: const Size(44, 44),
            onPressed: widget.connected && !_sending && !waiting
                ? _refresh
                : null,
            child: Row(
              mainAxisSize: MainAxisSize.min,
              children: [
                if (waiting) ...[
                  const CupertinoActivityIndicator(radius: 7),
                  const SizedBox(width: 8),
                ] else ...[
                  Icon(
                    CupertinoIcons.arrow_clockwise,
                    size: 14,
                    color: widget.connected && !_sending
                        ? IosColors.systemOrange
                        : IosColors.tertiaryLabel,
                  ),
                  const SizedBox(width: 5),
                ],
                Text(
                  waiting ? s.waitingForWatchReply : s.refreshData,
                  style: const TextStyle(
                    fontSize: 14,
                    fontWeight: FontWeight.w500,
                  ),
                ),
              ],
            ),
          ),
        ),
      ],
      ),
    );
  }
}
