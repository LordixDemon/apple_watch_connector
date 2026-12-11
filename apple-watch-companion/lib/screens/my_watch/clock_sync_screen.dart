import 'dart:async';

import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';

import '../../l10n/strings.dart';
import '../../providers/watch_provider.dart';
import '../../theme/companion_spacing.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_nav_bar.dart';

enum _ClockTab { alarms, timers, cities }

class ClockSyncScreen extends StatefulWidget {
  const ClockSyncScreen({super.key});

  @override
  State<ClockSyncScreen> createState() => _ClockSyncScreenState();
}

class _ClockSyncScreenState extends State<ClockSyncScreen> {
  _ClockTab _tab = _ClockTab.alarms;
  Map<Object?, Object?> _data = const {};
  late final Timer _statusTimer;
  bool _loading = false;
  bool _busy = false;
  bool _failed = false;

  @override
  void initState() {
    super.initState();
    // The Bridge reads cached state here and grants a short viewing window only
    // for the selected tab. Watch read cadence is owned by the Bridge.
    _statusTimer = Timer.periodic(
      const Duration(seconds: 3),
      (_) => _refresh(),
    );
    WidgetsBinding.instance.addPostFrameCallback((_) => _refresh());
  }

  @override
  void dispose() {
    _statusTimer.cancel();
    super.dispose();
  }

  Future<void> _refresh() async {
    if (!mounted ||
        _loading ||
        _busy ||
        AppLifecycleState.resumed != WidgetsBinding.instance.lifecycleState ||
        ModalRoute.isCurrentOf(context) == false) {
      return;
    }
    _loading = true;
    try {
      final data = await context.read<WatchProvider>().clockCommand(
        'getClockSync',
        {'mode': _tab.name},
      );
      if (mounted) setState(() => _data = data);
    } catch (_) {
      if (mounted) setState(() => _data = const {});
    } finally {
      _loading = false;
    }
  }

  Future<void> _run(String method, Map<String, Object?> arguments) async {
    if (_busy) return;
    setState(() {
      _busy = true;
      _failed = false;
    });
    try {
      final result = await context.read<WatchProvider>().clockCommand(
        method,
        arguments,
      );
      _failed = !const {'QUEUED', 'SAVED'}.contains(result['status']);
    } catch (_) {
      _failed = true;
    } finally {
      if (mounted) {
        setState(() => _busy = false);
        await _refresh();
      }
    }
  }

  void _timerAction(
    String action, {
    String? id,
    double? seconds,
    String? label,
  }) {
    unawaited(
      _run('clockTimerAction', {
        'action': action,
        'pairId': _data['pairId'],
        'epoch': _data['epoch'],
        'timerId': id,
        'seconds': seconds,
        'label': label,
      }),
    );
  }

  Future<void> _createTimer() async {
    final input = await showCupertinoDialog<({double seconds, String label})>(
      context: context,
      builder: (_) => const _NewTimerDialog(),
    );
    if (mounted && input != null) {
      _timerAction('create', seconds: input.seconds, label: input.label);
    }
  }

  String? _status(AppLocalizations s, Map<Object?, Object?> section) {
    if (_failed) return s.clockRequestFailed;
    if (_data.isEmpty) return s.clockBridgeUnavailable;
    if (_data['clockAppAvailable'] == false) return s.clockAppUnavailable;
    if (_data['epoch'] is String && _data['clockRootAvailable'] == false) {
      return s.clockRootRequired;
    }
    return switch (section['status']) {
      'ALARM_CLOCK_UNSUPPORTED' => s.clockAlarmAppUnsupported,
      'WAITING_FOR_WATCH' => s.clockWatchUnavailable,
      'READING' || 'UPDATING' || 'SYNCING' => s.clockSyncing,
      'CONFIRMING' => s.clockConfirming,
      'RETRY_NEEDED' || 'SOURCE_UNAVAILABLE' => s.clockRequestFailed,
      'SHORT_PAUSED' => s.clockShortPaused,
      'NO_CITIES' => s.clockNoCities,
      'SYNCED' => s.clockSynced,
      'TRANSFERRED' => s.clockCitiesSent(
        section['worldClocksCount'] as int? ?? 0,
      ),
      _ => null,
    };
  }

  Iterable<Map<Object?, Object?>> _rows(Map<Object?, Object?> section) =>
      (section[_tab.name] as List? ?? const [])
          .whereType<Map<Object?, Object?>>();

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final section = _data[_tab.name] as Map<Object?, Object?>? ?? const {};
    final enabled =
        section[switch (_tab) {
          _ClockTab.alarms => 'alarmsEnabled',
          _ClockTab.timers => 'timersEnabled',
          _ClockTab.cities => 'worldClocksEnabled',
        }] ==
        true;
    final available =
        _data['clockAppAvailable'] == true &&
        (_data['epoch'] == null || _data['clockRootAvailable'] != false);
    final supported = section['status'] != 'ALARM_CLOCK_UNSUPPORTED';
    final connected = _data['epoch'] is String;
    final pending =
        _busy ||
        const {
          'READING',
          'UPDATING',
          'CONFIRMING',
          'SYNCING',
        }.contains(section['status']);

    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(
        title: s.clockSyncTitle,
        previousPageTitle: s.myWatch,
      ),
      child: SafeArea(
        child: ListView(
          children: [
            Padding(
              padding: const EdgeInsets.fromLTRB(
                CompanionSpacing.pageInset,
                12,
                CompanionSpacing.pageInset,
                16,
              ),
              child: CupertinoSlidingSegmentedControl<_ClockTab>(
                groupValue: _tab,
                children: {
                  _ClockTab.alarms: Text(s.clockAlarms),
                  _ClockTab.timers: Text(s.clockTimers),
                  _ClockTab.cities: Text(s.clockCities),
                },
                onValueChanged: (tab) {
                  if (tab == null || tab == _tab) return;
                  setState(() {
                    _tab = tab;
                    _failed = false;
                  });
                  unawaited(_refresh());
                },
              ),
            ),
            IosListSection(
              footer: _status(s, section),
              children: [
                IosListTile(
                  title: _tab == _ClockTab.cities
                      ? s.clockSendCities
                      : s.clockShareWithAndroid,
                  showChevron: false,
                  trailing: CupertinoSwitch(
                    value: enabled,
                    onChanged: _busy || (!enabled && (!available || !supported))
                        ? null
                        : (value) => _run('setClockSync', {
                            'mode': _tab.name,
                            'value': value,
                          }),
                  ),
                ),
                IosListTile(
                  title: _tab == _ClockTab.cities
                      ? s.clockSendNow
                      : s.refreshFromWatch,
                  showChevron: false,
                  onTap:
                      connected &&
                          !pending &&
                          (_tab != _ClockTab.cities || enabled && available)
                      ? () => _run('refreshClockSync', {'mode': _tab.name})
                      : null,
                ),
                if (_tab == _ClockTab.timers)
                  IosListTile(
                    title: s.clockNewTimer,
                    showChevron: false,
                    onTap: connected && !pending ? _createTimer : null,
                  ),
              ],
            ),
            if (_tab == _ClockTab.alarms && _rows(section).isNotEmpty)
              IosListSection(
                children: [
                  for (final alarm in _rows(section))
                    IosListTile(
                      title: _alarmTime(alarm),
                      subtitle: alarm['label'] as String?,
                      trailingText: alarm['enabled'] == true
                          ? s.clockOn
                          : s.clockOff,
                      showChevron: false,
                    ),
                ],
              ),
            if (_tab == _ClockTab.timers && _rows(section).isNotEmpty)
              IosListSection(
                children: [
                  for (final timer in _rows(section))
                    IosListTile(
                      title: (timer['label'] as String?)?.isNotEmpty == true
                          ? timer['label'] as String
                          : s.clockTimers,
                      subtitle: _remaining(timer, section),
                      showChevron: false,
                      onTap: connected && !pending
                          ? () => _showTimerActions(timer)
                          : null,
                    ),
                ],
              ),
          ],
        ),
      ),
    );
  }

  String _alarmTime(Map<Object?, Object?> alarm) {
    final hour = (alarm['hour'] as int? ?? 0).toString().padLeft(2, '0');
    final minute = (alarm['minute'] as int? ?? 0).toString().padLeft(2, '0');
    return '$hour:$minute';
  }

  String _remaining(
    Map<Object?, Object?> timer,
    Map<Object?, Object?> section,
  ) {
    final sample = (timer['remainingMillis'] as int?) ?? 0;
    final observed = section['timersObservedAt'] as int?;
    final age = timer['state'] == 'running' && observed != null
        ? (DateTime.now().millisecondsSinceEpoch - observed).clamp(0, sample)
        : 0;
    final seconds = ((sample - age) / 1000).ceil();
    return '${seconds ~/ 60}:${(seconds % 60).toString().padLeft(2, '0')}';
  }

  Future<void> _showTimerActions(Map<Object?, Object?> timer) async {
    final id = timer['timerId'];
    if (id is! String) return;
    final s = Strings.of(context);
    final action = await showCupertinoModalPopup<String>(
      context: context,
      builder: (context) => CupertinoActionSheet(
        actions: [
          if (timer['state'] == 'running')
            CupertinoActionSheetAction(
              onPressed: () => Navigator.pop(context, 'pause'),
              child: Text(s.clockPause),
            ),
          if (timer['state'] == 'paused')
            CupertinoActionSheetAction(
              onPressed: () => Navigator.pop(context, 'resume'),
              child: Text(s.clockResume),
            ),
          CupertinoActionSheetAction(
            isDestructiveAction: true,
            onPressed: () => Navigator.pop(context, 'stop'),
            child: Text(s.clockStop),
          ),
        ],
        cancelButton: CupertinoActionSheetAction(
          onPressed: () => Navigator.pop(context),
          child: Text(s.cancel),
        ),
      ),
    );
    if (mounted && action != null) _timerAction(action, id: id);
  }
}

class _NewTimerDialog extends StatefulWidget {
  const _NewTimerDialog();

  @override
  State<_NewTimerDialog> createState() => _NewTimerDialogState();
}

class _NewTimerDialogState extends State<_NewTimerDialog> {
  final _seconds = TextEditingController();
  final _label = TextEditingController();

  @override
  void dispose() {
    _seconds.dispose();
    _label.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final seconds = double.tryParse(_seconds.text);
    final valid =
        seconds != null &&
        seconds.isFinite &&
        seconds > 0 &&
        seconds <= 366 * 86400;
    return CupertinoAlertDialog(
      title: Text(s.clockNewTimer),
      content: Column(
        children: [
          CupertinoTextField(
            controller: _seconds,
            placeholder: s.seconds,
            keyboardType: TextInputType.number,
            onChanged: (_) => setState(() {}),
          ),
          CupertinoTextField(
            controller: _label,
            placeholder: s.clockTimerLabel,
            maxLength: 256,
          ),
        ],
      ),
      actions: [
        CupertinoDialogAction(
          onPressed: () => Navigator.pop(context),
          child: Text(s.cancel),
        ),
        CupertinoDialogAction(
          onPressed: valid
              ? () => Navigator.pop(context, (
                  seconds: seconds,
                  label: _label.text.trim(),
                ))
              : null,
          child: Text(s.clockStart),
        ),
      ],
    );
  }
}
