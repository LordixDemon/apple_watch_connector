import 'dart:async';
import 'package:flutter/cupertino.dart';
import 'package:flutter/foundation.dart';
import '../l10n/strings.dart';
import '../models/notification_relay_state.dart';
import '../theme/ios_colors.dart';
import 'ios_list_section.dart';
import 'ios_list_tile.dart';

const Set<String> _terminalTestStages = {
  'APP_ACK_RECEIVED',
  'EXPIRED',
  'FAILED',
  'REJECTED',
  'UNKNOWN',
  'TIMEOUT',
};

/// Never lets a trailing intermediate stage (e.g. `QUEUED`) overwrite a terminal ACK/failure.
String mergeTestOperationStage(String current, String incoming) {
  if (_terminalTestStages.contains(current)) return current;
  return incoming;
}

/// Live test-notification confirmation dialog backed by a pre-subscribed stage listenable.
class LiveTestStatusDialog extends StatefulWidget {
  final ValueListenable<String> stageListenable;
  final Duration timeout;

  const LiveTestStatusDialog({
    super.key,
    required this.stageListenable,
    this.timeout = const Duration(seconds: 15),
  });

  @override
  State<LiveTestStatusDialog> createState() => _LiveTestStatusDialogState();
}

class _LiveTestStatusDialogState extends State<LiveTestStatusDialog> {
  Timer? _timeoutTimer;
  late String _stage;

  bool get _isTerminal => _terminalTestStages.contains(_stage);

  @override
  void initState() {
    super.initState();
    _stage = widget.stageListenable.value;
    widget.stageListenable.addListener(_onStageChanged);
    if (!_isTerminal) {
      _timeoutTimer = Timer(widget.timeout, () {
        if (!mounted || _isTerminal) return;
        setState(() => _stage = 'TIMEOUT');
      });
    }
  }

  void _onStageChanged() {
    final next = mergeTestOperationStage(_stage, widget.stageListenable.value);
    if (next == _stage) return;
    if (_terminalTestStages.contains(next)) {
      _timeoutTimer?.cancel();
      _timeoutTimer = null;
    }
    if (mounted) {
      setState(() => _stage = next);
    }
  }

  @override
  void dispose() {
    _timeoutTimer?.cancel();
    widget.stageListenable.removeListener(_onStageChanged);
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final inFlight = !_isTerminal;
    final (title, body) = switch (_stage) {
      'APP_ACK_RECEIVED' => (
        s.notificationTestDeliveredTitle,
        s.notificationTestAcknowledged,
      ),
      'TIMEOUT' => (
        s.notificationTestTimedOutTitle,
        s.notificationTestTimedOutDetails,
      ),
      'EXPIRED' || 'FAILED' || 'REJECTED' || 'UNKNOWN' => (
        s.notificationTestFailed,
        s.notificationTestDeliveryFailed,
      ),
      _ => (s.notificationQueued, s.notificationTestWaiting),
    };
    return CupertinoAlertDialog(
      title: Text(title),
      content: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          if (inFlight) ...[
            const SizedBox(height: 12),
            const CupertinoActivityIndicator(),
            const SizedBox(height: 10),
          ] else
            const SizedBox(height: 6),
          Text(body),
        ],
      ),
      actions: [
        CupertinoDialogAction(
          onPressed: () => Navigator.pop(context),
          child: Text(s.ok),
        ),
      ],
    );
  }
}

/// iOS-style modal bottom sheet for per-app Alert Level, Grouping, and Sound customization.
class NotificationAppConfigSheet extends StatefulWidget {
  final NotificationAppPolicy app;
  final Widget leadingIcon;
  final Future<String> Function({
    required String packageName,
    int? alertLevel,
    int? grouping,
    bool? soundEnabled,
  })
  onSave;

  const NotificationAppConfigSheet({
    super.key,
    required this.app,
    required this.leadingIcon,
    required this.onSave,
  });

  @override
  State<NotificationAppConfigSheet> createState() =>
      _NotificationAppConfigSheetState();
}

class _NotificationAppConfigSheetState
    extends State<NotificationAppConfigSheet> {
  late NotificationAlertLevel _alertLevel;
  late NotificationGrouping _grouping;
  late bool _soundEnabled;
  bool _busy = false;
  String? _error;

  @override
  void initState() {
    super.initState();
    _alertLevel = widget.app.alertLevel;
    _grouping = widget.app.grouping;
    _soundEnabled = widget.app.soundEnabled;
  }

  Future<void> _apply({
    NotificationAlertLevel? alertLevel,
    NotificationGrouping? grouping,
    bool? soundEnabled,
  }) async {
    if (_busy) return;
    final prevLevel = _alertLevel;
    final prevGrouping = _grouping;
    final prevSound = _soundEnabled;
    setState(() {
      _busy = true;
      _error = null;
      if (alertLevel != null) _alertLevel = alertLevel;
      if (grouping != null) _grouping = grouping;
      if (soundEnabled != null) _soundEnabled = soundEnabled;
    });
    final status = await widget.onSave(
      packageName: widget.app.packageName,
      alertLevel: alertLevel?.code,
      grouping: grouping?.code,
      soundEnabled: soundEnabled,
    );
    if (!mounted) return;
    if (status != 'STORED') {
      setState(() {
        _busy = false;
        _alertLevel = prevLevel;
        _grouping = prevGrouping;
        _soundEnabled = prevSound;
        _error = Strings.of(context).notificationSettingsFailed;
      });
      return;
    }
    setState(() => _busy = false);
  }

  Widget _choiceTile({
    required String title,
    required bool selected,
    required VoidCallback? onTap,
  }) => IosListTile(
    title: title,
    trailing: selected
        ? const Icon(
            CupertinoIcons.check_mark,
            color: IosColors.systemOrange,
            size: 18,
          )
        : const SizedBox.shrink(),
    showChevron: false,
    onTap: onTap,
  );

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final allowChecked =
        _alertLevel == NotificationAlertLevel.all ||
        _alertLevel == NotificationAlertLevel.nonCritical;
    final allowsAny = _alertLevel.allowsNotifications;
    final maxHeight = MediaQuery.sizeOf(context).height * 0.85;
    return Container(
      constraints: BoxConstraints(maxHeight: maxHeight),
      decoration: const BoxDecoration(
        color: IosColors.modalSheetBackground,
        borderRadius: BorderRadius.vertical(top: Radius.circular(24)),
      ),
      child: SafeArea(
        top: false,
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            const SizedBox(height: 8),
            Container(
              width: 36,
              height: 4,
              decoration: BoxDecoration(
                color: IosColors.systemGray3,
                borderRadius: BorderRadius.circular(2),
              ),
            ),
            Padding(
              padding: const EdgeInsets.fromLTRB(20, 12, 12, 8),
              child: Row(
                children: [
                  widget.leadingIcon,
                  const SizedBox(width: 12),
                  Expanded(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Text(
                          widget.app.name,
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: const TextStyle(
                            color: IosColors.label,
                            fontSize: 18,
                            fontWeight: FontWeight.w600,
                            letterSpacing: -0.35,
                          ),
                        ),
                        if (widget.app.name != widget.app.packageName)
                          Text(
                            widget.app.packageName,
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: const TextStyle(
                              color: IosColors.secondaryLabel,
                              fontSize: 12,
                            ),
                          ),
                      ],
                    ),
                  ),
                  if (_busy)
                    const Padding(
                      padding: EdgeInsets.symmetric(horizontal: 10),
                      child: CupertinoActivityIndicator(),
                    ),
                  CupertinoButton(
                    padding: const EdgeInsets.symmetric(
                      horizontal: 12,
                      vertical: 6,
                    ),
                    onPressed: () => Navigator.pop(context),
                    child: Text(
                      s.nativeFaceLibraryDone,
                      style: const TextStyle(
                        color: IosColors.systemOrange,
                        fontWeight: FontWeight.w600,
                      ),
                    ),
                  ),
                ],
              ),
            ),
            Flexible(
              child: SingleChildScrollView(
                padding: const EdgeInsets.only(bottom: 16),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.stretch,
                  children: [
                    if (_error != null)
                      Padding(
                        padding: const EdgeInsets.fromLTRB(24, 4, 24, 8),
                        child: Text(
                          _error!,
                          style: const TextStyle(
                            color: IosColors.systemRed,
                            fontSize: 13,
                          ),
                        ),
                      ),
                    IosListSection(
                      header: s.notificationAppAlertDelivery,
                      backgroundColor: IosColors.elevatedBackground,
                      children: [
                        _choiceTile(
                          title: s.notificationAppAllowNotifications,
                          selected: allowChecked,
                          onTap: _busy
                              ? null
                              : () => _apply(
                                  alertLevel: NotificationAlertLevel.all,
                                ),
                        ),
                        _choiceTile(
                          title: s.notificationAppDeliverQuietly,
                          selected:
                              _alertLevel ==
                              NotificationAlertLevel.notificationCenter,
                          onTap: _busy
                              ? null
                              : () => _apply(
                                  alertLevel:
                                      NotificationAlertLevel.notificationCenter,
                                ),
                        ),
                        _choiceTile(
                          title: s.notificationAppNotificationsOff,
                          selected: _alertLevel == NotificationAlertLevel.off,
                          onTap: _busy
                              ? null
                              : () => _apply(
                                  alertLevel: NotificationAlertLevel.off,
                                ),
                        ),
                      ],
                    ),
                    IosListSection(
                      header: s.notificationGroupingSection,
                      backgroundColor: IosColors.elevatedBackground,
                      children: [
                        _choiceTile(
                          title: s.notificationGroupingAuto,
                          selected: _grouping == NotificationGrouping.auto,
                          onTap: _busy
                              ? null
                              : () => _apply(
                                  grouping: NotificationGrouping.auto,
                                ),
                        ),
                        _choiceTile(
                          title: s.notificationGroupingByApp,
                          selected: _grouping == NotificationGrouping.byApp,
                          onTap: _busy
                              ? null
                              : () => _apply(
                                  grouping: NotificationGrouping.byApp,
                                ),
                        ),
                        _choiceTile(
                          title: s.notificationGroupingOff,
                          selected: _grouping == NotificationGrouping.off,
                          onTap: _busy
                              ? null
                              : () =>
                                    _apply(grouping: NotificationGrouping.off),
                        ),
                      ],
                    ),
                    IosListSection(
                      backgroundColor: IosColors.elevatedBackground,
                      children: [
                        IosListTile(
                          title: s.notificationSoundSection,
                          enabled: allowsAny,
                          trailing: CupertinoSwitch(
                            value: _soundEnabled,
                            activeTrackColor: IosColors.systemGreen,
                            onChanged: !_busy && allowsAny
                                ? (value) => _apply(soundEnabled: value)
                                : null,
                          ),
                          showChevron: false,
                        ),
                      ],
                    ),
                  ],
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }
}

/// Modal sheet displaying strictly content-free recent notification delivery telemetry.
class NotificationDiagnosticsSheet extends StatefulWidget {
  final Future<NotificationDiagnosticsSnapshot?> Function() loadDiagnostics;
  final Map<String, String> appLabels;
  final int initialLastLightsObservedMs;
  final bool? initialLastLightsPlayed;

  const NotificationDiagnosticsSheet({
    super.key,
    required this.loadDiagnostics,
    required this.appLabels,
    this.initialLastLightsObservedMs = 0,
    this.initialLastLightsPlayed,
  });

  @override
  State<NotificationDiagnosticsSheet> createState() =>
      _NotificationDiagnosticsSheetState();
}

class _NotificationDiagnosticsSheetState
    extends State<NotificationDiagnosticsSheet> {
  NotificationDiagnosticsSnapshot? _snapshot;
  bool _loading = true;

  @override
  void initState() {
    super.initState();
    unawaited(_refresh());
  }

  Future<void> _refresh() async {
    setState(() => _loading = true);
    final snap = await widget.loadDiagnostics();
    if (!mounted) return;
    setState(() {
      _snapshot = snap;
      _loading = false;
    });
  }

  static String _formatClock(int timestampMs) {
    if (timestampMs <= 0) return '—';
    final dt = DateTime.fromMillisecondsSinceEpoch(timestampMs).toLocal();
    final hh = dt.hour.toString().padLeft(2, '0');
    final mm = dt.minute.toString().padLeft(2, '0');
    final ss = dt.second.toString().padLeft(2, '0');
    return '$hh:$mm:$ss';
  }

  (String label, Color color, IconData icon) _describeKind(
    AppLocalizations s,
    String kind,
  ) => switch (kind) {
    'QUEUED' => (
      s.notificationDiagQueued,
      IosColors.systemBlue,
      CupertinoIcons.paperplane_fill,
    ),
    'APP_ACK' => (
      s.notificationDiagAppAck,
      IosColors.systemGreen,
      CupertinoIcons.checkmark_circle_fill,
    ),
    'LIGHTS_PLAYED' => (
      s.notificationDiagLightsPlayed,
      IosColors.systemGreen,
      CupertinoIcons.bell_fill,
    ),
    'LIGHTS_SUPPRESSED' => (
      s.notificationDiagLightsSuppressed,
      IosColors.systemOrange,
      CupertinoIcons.bell_slash_fill,
    ),
    'FAILED' => (
      s.notificationDiagFailed,
      IosColors.systemRed,
      CupertinoIcons.exclamationmark_circle_fill,
    ),
    'EXPIRED' => (
      s.notificationDiagExpired,
      IosColors.systemRed,
      CupertinoIcons.clock_fill,
    ),
    'REJECTED' => (
      s.notificationDiagRejected,
      IosColors.systemRed,
      CupertinoIcons.xmark_circle_fill,
    ),
    'DISMISSED_FROM_WATCH' => (
      s.notificationDiagDismissed,
      IosColors.systemIndigo,
      CupertinoIcons.clear_circled_solid,
    ),
    'REPLIED_FROM_WATCH' => (
      s.notificationDiagReplied,
      IosColors.systemPurple,
      CupertinoIcons.reply,
    ),
    'ACTION_FROM_WATCH' => (
      s.notificationDiagAction,
      IosColors.systemTeal,
      CupertinoIcons.hand_point_right_fill,
    ),
    'SNOOZED_FROM_WATCH' => (
      s.notificationDiagSnoozed,
      IosColors.systemOrange,
      CupertinoIcons.moon_zzz_fill,
    ),
    'IMAGE_ATTACHED' => (
      s.notificationDiagImageAttached,
      IosColors.systemGreen,
      CupertinoIcons.photo_fill,
    ),
    'IMAGE_DROPPED' => (
      s.notificationDiagImageDropped,
      IosColors.systemOrange,
      CupertinoIcons.photo,
    ),
    _ => (kind, IosColors.systemGray, CupertinoIcons.info_circle_fill),
  };

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final entries = (_snapshot?.entries ?? const <NotificationDiagnosticEntry>[])
        .reversed
        .toList(growable: false);
    final lightsMs = _snapshot != null && _snapshot!.lastLightsObservedMs > 0
        ? _snapshot!.lastLightsObservedMs
        : widget.initialLastLightsObservedMs;
    final lightsPlayed =
        _snapshot?.lastLightsPlayed ?? widget.initialLastLightsPlayed;
    final lightsSummary = lightsMs > 0 && lightsPlayed != null
        ? '${lightsPlayed ? s.notificationLastWatchAlertPlayed : s.notificationLastWatchAlertSuppressed} · ${_formatClock(lightsMs)}'
        : s.notificationLastWatchAlertNone;
    final maxHeight = MediaQuery.sizeOf(context).height * 0.82;
    return Container(
      constraints: BoxConstraints(maxHeight: maxHeight),
      decoration: const BoxDecoration(
        color: IosColors.modalSheetBackground,
        borderRadius: BorderRadius.vertical(top: Radius.circular(24)),
      ),
      child: SafeArea(
        top: false,
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            const SizedBox(height: 8),
            Container(
              width: 36,
              height: 4,
              decoration: BoxDecoration(
                color: IosColors.systemGray3,
                borderRadius: BorderRadius.circular(2),
              ),
            ),
            Padding(
              padding: const EdgeInsets.fromLTRB(20, 12, 12, 4),
              child: Row(
                children: [
                  Expanded(
                    child: Text(
                      s.notificationDeliveryDiagnostics,
                      style: const TextStyle(
                        color: IosColors.label,
                        fontSize: 18,
                        fontWeight: FontWeight.w600,
                        letterSpacing: -0.35,
                      ),
                    ),
                  ),
                  CupertinoButton(
                    padding: const EdgeInsets.symmetric(
                      horizontal: 8,
                      vertical: 6,
                    ),
                    onPressed: _loading ? null : _refresh,
                    child: _loading
                        ? const CupertinoActivityIndicator()
                        : const Icon(
                            CupertinoIcons.refresh,
                            color: IosColors.systemOrange,
                            size: 20,
                          ),
                  ),
                  CupertinoButton(
                    padding: const EdgeInsets.symmetric(
                      horizontal: 10,
                      vertical: 6,
                    ),
                    onPressed: () => Navigator.pop(context),
                    child: Text(
                      s.nativeFaceLibraryDone,
                      style: const TextStyle(
                        color: IosColors.systemOrange,
                        fontWeight: FontWeight.w600,
                      ),
                    ),
                  ),
                ],
              ),
            ),
            Padding(
              padding: const EdgeInsets.fromLTRB(20, 0, 20, 8),
              child: Align(
                alignment: Alignment.centerLeft,
                child: Text(
                  lightsSummary,
                  style: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 13,
                  ),
                ),
              ),
            ),
            Flexible(
              child: SingleChildScrollView(
                padding: const EdgeInsets.only(bottom: 16),
                child: IosListSection(
                  backgroundColor: IosColors.elevatedBackground,
                  footer: s.notificationDiagnosticsPrivacyNote,
                  children: [
                    if (_loading && entries.isEmpty)
                      const Padding(
                        padding: EdgeInsets.symmetric(vertical: 28),
                        child: Center(child: CupertinoActivityIndicator()),
                      )
                    else if (entries.isEmpty)
                      IosListTile(
                        title: s.notificationDiagnosticsEmpty,
                        showChevron: false,
                      )
                    else
                      for (final entry in entries)
                        Builder(
                          builder: (context) {
                            final (label, color, icon) = _describeKind(
                              s,
                              entry.kind,
                            );
                            final appName =
                                widget.appLabels[entry.sectionId] ??
                                entry.sectionId;
                            final detailSuffix =
                                entry.detailCode != 'none'
                                ? ' · ${entry.detailCode}'
                                : '';
                            return IosListTile(
                              title: label,
                              subtitle: '$appName$detailSuffix',
                              icon: icon,
                              iconBackgroundColor: color,
                              trailingText: _formatClock(entry.timestampMs),
                              showChevron: false,
                            );
                          },
                        ),
                  ],
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }
}
