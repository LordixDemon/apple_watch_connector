import 'dart:async';
import '../l10n/strings.dart';
import 'package:flutter/cupertino.dart';
import '../models/native_watch_settings.dart';
import '../theme/ios_colors.dart';
import 'ios_list_section.dart';
import 'ios_list_tile.dart';

class NativeWatchSettingsPanel extends StatefulWidget {
  final NativeWatchSettings settings;
  final Future<String> Function(NativeWatchSetting, bool) onChange;
  const NativeWatchSettingsPanel({
    super.key,
    required this.settings,
    required this.onChange,
  });
  @override
  State<NativeWatchSettingsPanel> createState() =>
      _NativeWatchSettingsPanelState();
}

class _NativeWatchSettingsPanelState extends State<NativeWatchSettingsPanel> {
  bool _busy = false;
  String? _receipt;
  NativeWatchSetting? _pendingSetting;
  DateTime? _pendingBaselineObservedAt;
  Timer? _pendingTimeout;

  @override
  void dispose() {
    _pendingTimeout?.cancel();
    super.dispose();
  }

  void _clearPending({bool clearReceipt = true}) {
    _pendingTimeout?.cancel();
    _pendingTimeout = null;
    _pendingSetting = null;
    _pendingBaselineObservedAt = null;
    if (clearReceipt) _receipt = null;
  }

  @override
  void didUpdateWidget(NativeWatchSettingsPanel oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (!widget.settings.connected) {
      _clearPending();
      return;
    }
    final pending = _pendingSetting;
    if (pending != null) {
      final currentObs = widget.settings.values[pending];
      final confirmed =
          currentObs != null &&
          (_pendingBaselineObservedAt == null ||
              currentObs.observedAt.isAfter(_pendingBaselineObservedAt!));
      if (confirmed) {
        _clearPending();
      }
    }
  }

  Future<void> _send(NativeWatchSetting setting, bool value) async {
    if (!mounted || _busy || !widget.settings.connected) return;
    final baseline = widget.settings.values[setting]?.observedAt;
    _pendingTimeout?.cancel();
    setState(() {
      _busy = true;
      _receipt = null;
      _pendingSetting = setting;
      _pendingBaselineObservedAt = baseline;
    });
    String status;
    try {
      status = await widget.onChange(setting, value);
    } catch (_) {
      status = 'UNAVAILABLE';
    }
    if (!mounted) return;
    final s = Strings.of(context);
    setState(() {
      _busy = false;
      if (status == 'QUEUED' || status == 'STORED') {
        _receipt = s.commandSentWaitingForTheWatchResult;
        _pendingTimeout = Timer(const Duration(seconds: 30), () {
          if (mounted && _pendingSetting == setting) {
            setState(() => _clearPending());
          }
        });
      } else {
        _clearPending(clearReceipt: false);
        _receipt = s.commandNotSentCheckTheConnection;
      }
    });
  }

  Future<void> _choose(NativeWatchSetting setting) async {
    final s = Strings.of(context);
    final value = await showCupertinoModalPopup<bool>(
      context: context,
      builder: (context) => CupertinoActionSheet(
        title: Text(setting.localizedTitle(s)),
        actions: [
          for (final enabled in [true, false])
            CupertinoActionSheetAction(
              onPressed: () => Navigator.pop(context, enabled),
              child: Text(enabled ? s.enable : s.disable),
            ),
        ],
        cancelButton: CupertinoActionSheetAction(
          onPressed: () => Navigator.pop(context),
          child: Text(s.cancel),
        ),
      ),
    );
    if (!mounted || value == null || !widget.settings.connected) return;
    await _send(setting, value);
  }

  static const List<NativeWatchSetting> _legacySettings = [
    NativeWatchSetting.rightWrist,
    NativeWatchSetting.invertScreen,
    NativeWatchSetting.time24Hour,
  ];

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    return IosListSection(
      header: s.watchSettings,
      footer:
          _receipt ??
          (widget.settings.connected
              ? s.valuesComeFromWatchMessagesNotReceivedMeansThe
              : s.connectYourWatchToChangeSettings),
      children: [
        for (final setting in _legacySettings)
          Builder(
            builder: (context) {
              final obs = widget.settings.values[setting];
              final boolValue = obs?.boolValue;
              final isRowBusy = _busy && _pendingSetting == setting;
              if (boolValue != null) {
                return IosListTile(
                  title: setting.localizedTitle(s),
                  trailing: isRowBusy
                      ? const CupertinoActivityIndicator(
                          color: IosColors.systemOrange,
                        )
                      : CupertinoSwitch(
                          value: boolValue,
                          activeTrackColor: IosColors.systemGreen,
                          onChanged: widget.settings.connected && !_busy
                              ? (next) => _send(setting, next)
                              : null,
                        ),
                  showChevron: false,
                );
              }
              return IosListTile(
                title: setting.localizedTitle(s),
                trailing: isRowBusy
                    ? const CupertinoActivityIndicator(
                        color: IosColors.systemOrange,
                      )
                    : null,
                trailingText: isRowBusy ? null : s.notReceived,
                onTap: widget.settings.connected && !_busy
                    ? () => _choose(setting)
                    : null,
              );
            },
          ),
      ],
    );
  }
}
