import 'dart:async';
import 'dart:typed_data';
import 'package:flutter/cupertino.dart';
import '../l10n/strings.dart';
import '../models/notification_relay_state.dart';
import '../theme/companion_spacing.dart';
import '../theme/ios_colors.dart';
import 'ios_list_section.dart';
import 'ios_list_tile.dart';
import 'notification_relay_sheets.dart';

enum _AppFilter { all, active, quietOrOff }

class NotificationRelayPanel extends StatefulWidget {
  final NotificationRelayState state;
  final Future<bool> Function() requestAccess;
  final Future<String> Function(bool enabled, {String? packageName}) setPolicy;
  final Future<({String status, String? requestId})> Function()? sendTest;
  final Future<({String status, String? requestId})> Function({
    String? title,
    String? message,
  })?
  sendCustomTest;
  final Future<String> Function(bool enabled)? setOnlyWhenScreenOff;
  final Future<String> Function(NotificationScreenOnMode mode)? setScreenOnMode;
  final Future<String> Function(bool enabled)? setMirrorDnd;
  final Future<String> Function(String setting, bool enabled)?
  setWatchNotificationSetting;
  final Future<String> Function({
    required String packageName,
    int? alertLevel,
    int? grouping,
    bool? soundEnabled,
  })?
  setAppConfig;
  final Future<String> Function({
    required bool enabled,
    List<String>? packages,
  })?
  setBulkApps;
  final Future<String> Function(String mode, bool enabled)? setFeature;
  final Future<String> Function()? retryPending;
  final Future<NotificationDiagnosticsSnapshot?> Function()? loadDiagnostics;
  final Map<String, Uint8List> appIcons;
  final Future<Map<String, Uint8List>> Function(List<String> packages)?
  loadAppIcons;
  final bool catalogLoading;
  final Stream<Map<String, dynamic>>? operationStream;
  final Duration testAckTimeout;

  /// When true, renders as a [CustomScrollView] with a lazy [SliverList.builder]
  /// for the mirrored app list (smooth even with 300–1 024 installed apps).
  final bool lazyScrollView;

  /// Android phone notification forwarding controls; hidden on desktop Watch-only backends.
  final bool showForwardingSection;

  /// Allows Watch-native notification settings even when Android phone relay is absent.
  final bool watchSettingsAvailable;

  /// Allows content-free Watch delivery diagnostics when Android phone relay is absent.
  final bool watchDiagnosticsAvailable;

  const NotificationRelayPanel({
    super.key,
    required this.state,
    required this.requestAccess,
    required this.setPolicy,
    this.sendTest,
    this.sendCustomTest,
    this.setOnlyWhenScreenOff,
    this.setScreenOnMode,
    this.setMirrorDnd,
    this.setWatchNotificationSetting,
    this.setAppConfig,
    this.setBulkApps,
    this.setFeature,
    this.retryPending,
    this.loadDiagnostics,
    this.appIcons = const {},
    this.loadAppIcons,
    this.catalogLoading = false,
    this.operationStream,
    this.testAckTimeout = const Duration(seconds: 15),
    this.lazyScrollView = false,
    this.showForwardingSection = true,
    this.watchSettingsAvailable = false,
    this.watchDiagnosticsAvailable = false,
  }) : assert(sendTest != null || sendCustomTest != null);

  @override
  State<NotificationRelayPanel> createState() => _NotificationRelayPanelState();
}

class _NotificationRelayPanelState extends State<NotificationRelayPanel> {
  final Set<String> _busyKeys = {};
  final TextEditingController _searchController = TextEditingController();
  final TextEditingController _testTitleController = TextEditingController();
  final TextEditingController _testMessageController = TextEditingController();
  final Set<String> _requestedIcons = {};
  final List<String> _pendingIconBatch = [];
  bool _iconBatchScheduled = false;
  String _searchQuery = '';
  _AppFilter _filter = _AppFilter.all;
  bool _showCustomTestInputs = false;
  String? _error;

  static const _badgePalette = [
    IosColors.systemBlue,
    IosColors.systemIndigo,
    IosColors.systemPurple,
    IosColors.systemPink,
    IosColors.systemOrange,
    IosColors.systemTeal,
    IosColors.systemGreen,
    IosColors.systemRed,
  ];

  @override
  void didUpdateWidget(NotificationRelayPanel oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.state.catalogRevision != oldWidget.state.catalogRevision ||
        widget.loadAppIcons != oldWidget.loadAppIcons) {
      _requestedIcons.clear();
    }
  }

  @override
  void dispose() {
    _searchController.dispose();
    _testTitleController.dispose();
    _testMessageController.dispose();
    super.dispose();
  }

  void _ensureIconRequested(String packageName) {
    if (widget.loadAppIcons == null ||
        widget.appIcons.containsKey(packageName) ||
        _requestedIcons.contains(packageName)) {
      return;
    }
    _requestedIcons.add(packageName);
    _pendingIconBatch.add(packageName);
    if (!_iconBatchScheduled) {
      _iconBatchScheduled = true;
      WidgetsBinding.instance.addPostFrameCallback((_) {
        _iconBatchScheduled = false;
        if (!mounted || _pendingIconBatch.isEmpty) return;
        final batch = List<String>.of(_pendingIconBatch);
        _pendingIconBatch.clear();
        unawaited(widget.loadAppIcons!(batch));
      });
    }
  }

  Future<void> _save(bool value, {String? packageName}) async {
    final key = packageName ?? '_global';
    setState(() {
      _busyKeys.add(key);
      _error = null;
    });
    final status = await widget.setPolicy(value, packageName: packageName);
    if (!mounted) return;
    setState(() {
      _busyKeys.remove(key);
      if (status != 'STORED') {
        _error = Strings.of(context).notificationSettingsFailed;
      }
    });
  }

  Future<void> _saveWatchSetting(String settingKey, bool enabled) async {
    final callback = widget.setWatchNotificationSetting;
    if (callback == null) return;
    final busyKey = '_watch_$settingKey';
    setState(() {
      _busyKeys.add(busyKey);
      _error = null;
    });
    final status = await callback(settingKey, enabled);
    if (!mounted) return;
    setState(() {
      _busyKeys.remove(busyKey);
      // Watch settings return QUEUED when connected and STORED when offline.
      if (status != 'STORED' && status != 'QUEUED') {
        _error = Strings.of(context).notificationSettingsFailed;
      }
    });
  }

  Future<void> _saveScreenOnMode(NotificationScreenOnMode mode) async {
    final callback = widget.setScreenOnMode;
    if (callback == null || mode == widget.state.screenOnMode) return;
    setState(() {
      _busyKeys.add('_screen_on_mode');
      _error = null;
    });
    final status = await callback(mode);
    if (!mounted) return;
    setState(() {
      _busyKeys.remove('_screen_on_mode');
      if (status != 'STORED') {
        _error = Strings.of(context).notificationSettingsFailed;
      }
    });
  }

  Future<void> _saveScreenOff(bool value) async {
    final callback = widget.setOnlyWhenScreenOff;
    if (callback == null) return;
    setState(() {
      _busyKeys.add('_screen_off');
      _error = null;
    });
    final status = await callback(value);
    if (!mounted) return;
    setState(() {
      _busyKeys.remove('_screen_off');
      if (status != 'STORED') {
        _error = Strings.of(context).notificationSettingsFailed;
      }
    });
  }

  Future<void> _saveMirrorDnd(bool value) async {
    final callback = widget.setMirrorDnd;
    if (callback == null) return;
    setState(() {
      _busyKeys.add('_mirror_dnd');
      _error = null;
    });
    final status = await callback(value);
    if (!mounted) return;
    setState(() {
      _busyKeys.remove('_mirror_dnd');
      if (status != 'STORED') {
        _error = Strings.of(context).notificationSettingsFailed;
      }
    });
  }

  Future<void> _saveBulkApps(
    bool enabled, {
    required List<NotificationAppPolicy> visibleApps,
    required bool isFiltered,
  }) async {
    final callback = widget.setBulkApps;
    if (callback == null) return;
    setState(() {
      _busyKeys.add('_bulk');
      _error = null;
    });
    final status = await callback(
      enabled: enabled,
      packages: isFiltered
          ? visibleApps.map((a) => a.packageName).toList(growable: false)
          : null,
    );
    if (!mounted) return;
    setState(() {
      _busyKeys.remove('_bulk');
      if (status != 'STORED') {
        _error = Strings.of(context).notificationSettingsFailed;
      }
    });
  }

  Widget _featureSwitch(String mode, String label, bool value) => IosListTile(
    title: label,
    trailing: CupertinoSwitch(
      value: value,
      activeTrackColor: IosColors.systemGreen,
      onChanged: _busyKeys.contains(mode)
          ? null
          : (enabled) async {
              setState(() {
                _busyKeys.add(mode);
                _error = null;
              });
              final status = await widget.setFeature!(mode, enabled);
              if (!mounted) return;
              setState(() {
                _busyKeys.remove(mode);
                if (status != 'STORED') {
                  _error = Strings.of(context).notificationSettingsFailed;
                }
              });
            },
    ),
    showChevron: false,
  );

  Future<void> _retry() async {
    final callback = widget.retryPending;
    if (callback == null) return;
    setState(() {
      _busyKeys.add('_retry');
      _error = null;
    });
    await callback();
    if (!mounted) return;
    setState(() => _busyKeys.remove('_retry'));
  }

  Future<void> _permission() async {
    setState(() {
      _busyKeys.add('_permission');
      _error = null;
    });
    final opened = await widget.requestAccess();
    if (!mounted) return;
    setState(() {
      _busyKeys.remove('_permission');
      if (!opened) _error = Strings.of(context).notificationAccessFailed;
    });
  }

  Future<({String status, String? requestId})> _dispatchSendTest({
    String? title,
    String? message,
  }) {
    final custom = widget.sendCustomTest;
    if (custom != null) {
      return custom(title: title, message: message);
    }
    return widget.sendTest!();
  }

  Future<void> _test() async {
    final customTitle = _testTitleController.text.trim();
    final customMessage = _testMessageController.text.trim();
    final earlyEvents = <Map<String, dynamic>>[];
    String? targetRequestId;
    final stageNotifier = ValueNotifier<String>('QUEUED');
    StreamSubscription<Map<String, dynamic>>? opSub;

    // Subscribe BEFORE dispatching sendTest so fast/synchronous APP_ACK_RECEIVED
    // or FAILED events on the broadcast operationStream are never missed.
    if (widget.operationStream != null) {
      opSub = widget.operationStream!.listen((event) {
        final id = event['requestId'];
        final status = event['status'];
        if (id is! String || status is! String) return;
        if (targetRequestId == null) {
          if (earlyEvents.length < 64) {
            earlyEvents.add(Map<String, dynamic>.from(event));
          }
          return;
        }
        if (id == targetRequestId) {
          stageNotifier.value = mergeTestOperationStage(
            stageNotifier.value,
            status,
          );
        }
      });
    }

    setState(() {
      _busyKeys.add('_test');
      _error = null;
    });
    try {
      final receipt = await _dispatchSendTest(
        title: customTitle.isEmpty ? null : customTitle,
        message: customMessage.isEmpty ? null : customMessage,
      );
      if (!mounted) return;
      final s = Strings.of(context);
      setState(() => _busyKeys.remove('_test'));
      final queued = receipt.status == 'QUEUED';
      if (!queued ||
          receipt.requestId == null ||
          widget.operationStream == null) {
        await showCupertinoDialog<void>(
          context: context,
          builder: (context) => CupertinoAlertDialog(
            title: Text(
              queued ? s.notificationQueued : s.notificationTestFailed,
            ),
            content: Text(
              queued
                  ? s.notificationQueuedDetails
                  : s.notificationTestFailedDetails,
            ),
            actions: [
              CupertinoDialogAction(
                onPressed: () => Navigator.pop(context),
                child: Text(s.ok),
              ),
            ],
          ),
        );
        return;
      }

      targetRequestId = receipt.requestId!;
      for (final event in earlyEvents) {
        if (event['requestId'] == targetRequestId) {
          final status = event['status'];
          if (status is String) {
            stageNotifier.value = mergeTestOperationStage(
              stageNotifier.value,
              status,
            );
          }
        }
      }
      earlyEvents.clear();

      await showCupertinoDialog<void>(
        context: context,
        builder: (context) => LiveTestStatusDialog(
          stageListenable: stageNotifier,
          timeout: widget.testAckTimeout,
        ),
      );
    } finally {
      if (mounted && _busyKeys.contains('_test')) {
        setState(() => _busyKeys.remove('_test'));
      }
      unawaited(opSub?.cancel());
      stageNotifier.dispose();
    }
  }

  Future<void> _openAppSheet(NotificationAppPolicy app) async {
    final callback = widget.setAppConfig;
    if (callback == null) return;
    await showCupertinoModalPopup<void>(
      context: context,
      builder: (context) => NotificationAppConfigSheet(
        app: app,
        leadingIcon: _appLeadingIcon(app, size: 38),
        onSave: callback,
      ),
    );
  }

  Future<void> _openDiagnosticsSheet() async {
    final loader = widget.loadDiagnostics;
    if (loader == null) return;
    final labels = {
      for (final app in widget.state.apps) app.packageName: app.name,
    };
    await showCupertinoModalPopup<void>(
      context: context,
      builder: (context) => NotificationDiagnosticsSheet(
        loadDiagnostics: loader,
        appLabels: labels,
        initialLastLightsObservedMs: widget.state.lastLightsObservedMs,
        initialLastLightsPlayed: widget.state.lastLightsPlayed,
      ),
    );
  }

  String _status(AppLocalizations s) {
    final state = widget.state;
    if (!state.available) return s.notificationBridgeUnavailable;
    if (!state.accessGranted) return s.notificationAccessRequired;
    if (!state.enabled) return s.notificationForwardingPaused;
    if (!state.listenerConnected) return s.notificationListenerWaiting;
    if (!state.ready) return s.notificationWatchWaiting;
    return s.notificationForwardingReady;
  }

  String _screenOnModeDescription(
    AppLocalizations s,
    NotificationScreenOnMode mode,
  ) => switch (mode) {
    NotificationScreenOnMode.always => s.notificationScreenOnAlwaysDescription,
    NotificationScreenOnMode.deliverQuietly =>
      s.notificationScreenOnQuietlyDescription,
    NotificationScreenOnMode.skip => s.notificationScreenOnSkipDescription,
  };

  Widget _appLeadingBadge(NotificationAppPolicy app, {double size = 29}) {
    var hash = 0;
    for (final unit in app.packageName.codeUnits) {
      hash = (hash * 31 + unit) & 0x7FFFFFFF;
    }
    final bg = _badgePalette[hash % _badgePalette.length];
    final top = Color.lerp(bg, CupertinoColors.white, 0.16)!;
    final bottom = Color.lerp(bg, CupertinoColors.black, 0.12)!;
    final trimmed = app.name.trim();
    final initial = trimmed.isNotEmpty
        ? trimmed.characters.first.toUpperCase()
        : '?';
    return ClipRSuperellipse(
      borderRadius: BorderRadius.circular(size * 0.25),
      child: Container(
        width: size,
        height: size,
        alignment: Alignment.center,
        decoration: BoxDecoration(
          gradient: LinearGradient(
            begin: Alignment.topCenter,
            end: Alignment.bottomCenter,
            colors: [top, bottom],
          ),
        ),
        child: Text(
          initial,
          style: TextStyle(
            color: CupertinoColors.white,
            fontSize: size * 0.48,
            fontWeight: FontWeight.w700,
          ),
        ),
      ),
    );
  }

  Widget _appLeadingIcon(NotificationAppPolicy app, {double size = 29}) {
    _ensureIconRequested(app.packageName);
    final pngBytes = widget.appIcons[app.packageName];
    if (pngBytes == null) {
      return _appLeadingBadge(app, size: size);
    }
    return ClipRSuperellipse(
      borderRadius: BorderRadius.circular(size * 0.25),
      child: Image.memory(
        pngBytes,
        width: size,
        height: size,
        fit: BoxFit.cover,
        gaplessPlayback: true,
        errorBuilder: (_, _, _) => _appLeadingBadge(app, size: size),
      ),
    );
  }

  String? _appSubtitle(AppLocalizations s, NotificationAppPolicy app) {
    final parts = <String>[];
    if (!app.enabled || app.alertLevel == NotificationAlertLevel.off) {
      parts.add(s.notificationAppStatusOff);
    } else if (app.deliversQuietly) {
      parts.add(s.notificationAppStatusQuiet);
    }
    if (app.grouping == NotificationGrouping.byApp) {
      parts.add(s.notificationGroupingByApp);
    } else if (app.grouping == NotificationGrouping.off) {
      parts.add('${s.notificationGroupingSection}: ${s.notificationGroupingOff}');
    }
    if (!app.soundEnabled) {
      parts.add(s.notificationSoundOff);
    }
    if (app.observed) {
      parts.add(s.notificationAppStatusRecent);
    }
    if (parts.isNotEmpty) {
      return parts.join(' · ');
    }
    return app.name == app.packageName ? null : app.packageName;
  }

  Widget _buildAppTile(AppLocalizations s, NotificationAppPolicy app) {
    final canConfigure = widget.setAppConfig != null;
    return IosListTile(
      title: app.name,
      subtitle: _appSubtitle(s, app),
      leading: _appLeadingIcon(app),
      onTap: canConfigure ? () => _openAppSheet(app) : null,
      trailing: Row(
        mainAxisSize: MainAxisSize.min,
        children: [
          CupertinoSwitch(
            value: app.enabled,
            activeTrackColor: IosColors.systemGreen,
            onChanged: !_busyKeys.contains(app.packageName)
                ? (value) => _save(value, packageName: app.packageName)
                : null,
          ),
          if (canConfigure) ...[
            const SizedBox(width: 6),
            const Icon(
              CupertinoIcons.chevron_forward,
              color: IosColors.systemGray2,
              size: 14,
            ),
          ],
        ],
      ),
      showChevron: false,
    );
  }

  Widget _buildWatchSettingsSection(
    AppLocalizations s,
    NotificationRelayState state,
  ) {
    final prefs = state.watchPreferences;
    Widget watchSwitch({
      required String settingKey,
      required String title,
      required String subtitle,
      required bool value,
    }) {
      final busyKey = '_watch_$settingKey';
      final canToggle =
          (state.available || state.connected) && !_busyKeys.contains(busyKey);
      return IosListTile(
        title: title,
        subtitle: subtitle,
        trailing: CupertinoSwitch(
          value: value,
          activeTrackColor: IosColors.systemGreen,
          onChanged: canToggle
              ? (next) => _saveWatchSetting(settingKey, next)
              : null,
        ),
        showChevron: false,
      );
    }

    return IosListSection(
      header: s.notificationWatchSettingsSection,
      footer: s.notificationWatchSettingsFooter,
      children: [
        watchSwitch(
          settingKey: WatchNotificationPreferences.indicatorKey,
          title: s.notificationIndicator,
          subtitle: s.notificationIndicatorDescription,
          value: prefs.indicator,
        ),
        watchSwitch(
          settingKey: WatchNotificationPreferences.showSummaryWhenLockedKey,
          title: s.notificationShowSummaryWhenLocked,
          subtitle: s.notificationShowSummaryWhenLockedDescription,
          value: prefs.showSummaryWhenLocked,
        ),
        watchSwitch(
          settingKey: WatchNotificationPreferences.tapToShowFullNotificationKey,
          title: s.notificationTapToShowFull,
          subtitle: s.notificationTapToShowFullDescription,
          value: prefs.tapToShowFullNotification,
        ),
        watchSwitch(
          settingKey: WatchNotificationPreferences.coverToMuteKey,
          title: s.coverToMute,
          subtitle: s.notificationCoverToMuteDescription,
          value: prefs.coverToMute,
        ),
      ],
    );
  }

  Widget _buildScreenOnModeTile(
    AppLocalizations s,
    NotificationRelayState state,
  ) {
    final busy = _busyKeys.contains('_screen_on_mode');
    return Padding(
      padding: const EdgeInsets.fromLTRB(16, 12, 16, 14),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Text(
            s.notificationWhenPhoneUnlocked,
            style: const TextStyle(
              color: IosColors.label,
              fontSize: 17,
              fontWeight: FontWeight.w400,
              letterSpacing: -0.41,
            ),
          ),
          const SizedBox(height: 3),
          Text(
            _screenOnModeDescription(s, state.screenOnMode),
            style: const TextStyle(
              color: IosColors.secondaryLabel,
              fontSize: 13,
              height: 1.3,
              letterSpacing: -0.08,
            ),
          ),
          const SizedBox(height: 10),
          IgnorePointer(
            ignoring: busy,
            child: Opacity(
              opacity: busy ? 0.55 : 1.0,
              child: CupertinoSlidingSegmentedControl<NotificationScreenOnMode>(
                backgroundColor: IosColors.systemBackground,
                thumbColor: IosColors.tertiarySystemBackground,
                groupValue: state.screenOnMode,
                onValueChanged: (value) {
                  if (value != null) {
                    unawaited(_saveScreenOnMode(value));
                  }
                },
                children: {
                  NotificationScreenOnMode.always: Padding(
                    padding: const EdgeInsets.symmetric(horizontal: 4),
                    child: Text(s.notificationScreenOnAlways),
                  ),
                  NotificationScreenOnMode.deliverQuietly: Padding(
                    padding: const EdgeInsets.symmetric(horizontal: 4),
                    child: Text(s.notificationScreenOnQuietly),
                  ),
                  NotificationScreenOnMode.skip: Padding(
                    padding: const EdgeInsets.symmetric(horizontal: 4),
                    child: Text(s.notificationScreenOnSkip),
                  ),
                },
              ),
            ),
          ),
        ],
      ),
    );
  }

  Widget _buildGlobalSection(AppLocalizations s, NotificationRelayState state) {
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        IosListSection(
          header: s.notificationForwardingSection,
          footer: _error == null
              ? (state.pending > 0
                    ? s.notificationPending(state.pending)
                    : s.notificationForwardingDescription)
              : null,
          children: [
            IosListTile(
              title: s.notificationForwarding,
              subtitle: _status(s),
              trailing: CupertinoSwitch(
                value: state.enabled,
                activeTrackColor: IosColors.systemGreen,
                onChanged: state.available && !_busyKeys.contains('_global')
                    ? (value) => _save(value)
                    : null,
              ),
              showChevron: false,
            ),
            if (state.available && widget.setScreenOnMode != null)
              _buildScreenOnModeTile(s, state)
            else if (state.available && widget.setOnlyWhenScreenOff != null)
              IosListTile(
                title: s.notificationOnlyWhenLocked,
                subtitle: s.notificationOnlyWhenLockedDescription,
                trailing: CupertinoSwitch(
                  value: state.onlyWhenScreenOff,
                  activeTrackColor: IosColors.systemGreen,
                  onChanged: !_busyKeys.contains('_screen_off')
                      ? _saveScreenOff
                      : null,
                ),
                showChevron: false,
              ),
            if (state.notificationImages != null && widget.setFeature != null)
              _featureSwitch(
                'notificationImages',
                s.notificationImages,
                state.notificationImages!,
              ),
            if (state.available && widget.setMirrorDnd != null)
              IosListTile(
                title: s.notificationMirrorDnd,
                subtitle: s.notificationMirrorDndDescription,
                trailing: CupertinoSwitch(
                  value: state.mirrorDnd,
                  activeTrackColor: IosColors.systemGreen,
                  onChanged: !_busyKeys.contains('_mirror_dnd')
                      ? _saveMirrorDnd
                      : null,
                ),
                showChevron: false,
              ),
            if (state.pending > 0 && state.ready && widget.retryPending != null)
              IosListTile(
                title: s.notificationRetryPending,
                trailing: _busyKeys.contains('_retry')
                    ? const CupertinoActivityIndicator()
                    : null,
                onTap: _busyKeys.contains('_retry') ? null : _retry,
              ),
            if (state.available)
              IosListTile(
                title: state.accessGranted
                    ? s.notificationManageAccess
                    : s.notificationAllowAccess,
                subtitle: s.notificationAccessDescription,
                onTap: _busyKeys.contains('_permission') ? null : _permission,
              ),
          ],
        ),
        if (_error != null)
          Padding(
            padding: const EdgeInsets.fromLTRB(32, 0, 32, 10),
            child: Text(
              _error!,
              style: const TextStyle(
                color: IosColors.systemRed,
                fontSize: 13,
                height: 1.35,
              ),
            ),
          ),
      ],
    );
  }

  Widget _buildBulkActionPill({
    required String label,
    required VoidCallback? onPressed,
    bool destructive = false,
  }) => Expanded(
    child: CupertinoButton(
      padding: const EdgeInsets.symmetric(vertical: 9, horizontal: 10),
      color: IosColors.secondaryGroupedBackground,
      borderRadius: BorderRadius.circular(12),
      onPressed: onPressed,
      child: Text(
        label,
        maxLines: 1,
        overflow: TextOverflow.ellipsis,
        style: TextStyle(
          color: onPressed == null
              ? IosColors.systemGray2
              : (destructive ? IosColors.systemRed : IosColors.systemOrange),
          fontSize: 14,
          fontWeight: FontWeight.w600,
        ),
      ),
    ),
  );

  Widget _buildAppsHeader(
    AppLocalizations s,
    NotificationRelayState state,
    List<NotificationAppPolicy> visibleApps,
    bool isFiltered,
  ) {
    final showCounts = state.blockedCount > 0 || state.quietCount > 0;
    final bulkBusy = _busyKeys.contains('_bulk');
    return Padding(
      padding: const EdgeInsets.fromLTRB(
        CompanionSpacing.pageInset,
        8,
        CompanionSpacing.pageInset,
        8,
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: 16),
            child: Row(
              children: [
                Expanded(
                  child: Text(
                    s.mirrorPhoneAlerts.toUpperCase(),
                    style: const TextStyle(
                      color: IosColors.secondaryLabel,
                      fontSize: 13,
                      fontWeight: FontWeight.w500,
                      letterSpacing: -0.08,
                    ),
                  ),
                ),
                if (showCounts)
                  Text(
                    s.notificationSummaryCounts(
                      state.blockedCount,
                      state.quietCount,
                    ),
                    style: const TextStyle(
                      color: IosColors.secondaryLabel,
                      fontSize: 12,
                    ),
                  ),
              ],
            ),
          ),
          if (state.apps.isNotEmpty) ...[
            const SizedBox(height: 8),
            CupertinoSearchTextField(
              controller: _searchController,
              placeholder: s.notificationSearchApps,
              backgroundColor: IosColors.secondarySystemBackground,
              style: const TextStyle(color: IosColors.label, fontSize: 16),
              placeholderStyle: const TextStyle(
                color: IosColors.secondaryLabel,
                fontSize: 16,
              ),
              itemColor: IosColors.secondaryLabel,
              borderRadius: BorderRadius.circular(10),
              onChanged: (value) => setState(() => _searchQuery = value),
            ),
            const SizedBox(height: 8),
            SizedBox(
              width: double.infinity,
              child: CupertinoSlidingSegmentedControl<_AppFilter>(
                backgroundColor: IosColors.secondarySystemBackground,
                thumbColor: IosColors.tertiarySystemBackground,
                groupValue: _filter,
                onValueChanged: (value) {
                  if (value != null) {
                    setState(() => _filter = value);
                  }
                },
                children: {
                  _AppFilter.all: Text(s.notificationFilterAll),
                  _AppFilter.active: Text(s.notificationFilterActive),
                  _AppFilter.quietOrOff: Text(s.notificationFilterQuietOff),
                },
              ),
            ),
          ],
          if (visibleApps.isNotEmpty && widget.setBulkApps != null) ...[
            const SizedBox(height: 8),
            Row(
              children: [
                _buildBulkActionPill(
                  label: s.notificationEnableAll,
                  onPressed: bulkBusy
                      ? null
                      : () => _saveBulkApps(
                          true,
                          visibleApps: visibleApps,
                          isFiltered: isFiltered,
                        ),
                ),
                const SizedBox(width: 8),
                _buildBulkActionPill(
                  label: s.notificationDisableAll,
                  destructive: true,
                  onPressed: bulkBusy
                      ? null
                      : () => _saveBulkApps(
                          false,
                          visibleApps: visibleApps,
                          isFiltered: isFiltered,
                        ),
                ),
              ],
            ),
          ],
        ],
      ),
    );
  }

  String _lastLightsSubtitle(
    AppLocalizations s,
    NotificationRelayState state,
  ) {
    if (state.lastLightsObservedMs <= 0 || state.lastLightsPlayed == null) {
      return s.notificationLastWatchAlertNone;
    }
    final dt = DateTime.fromMillisecondsSinceEpoch(
      state.lastLightsObservedMs,
    ).toLocal();
    final hh = dt.hour.toString().padLeft(2, '0');
    final mm = dt.minute.toString().padLeft(2, '0');
    final ss = dt.second.toString().padLeft(2, '0');
    final base = state.lastLightsPlayed!
        ? s.notificationLastWatchAlertPlayed
        : s.notificationLastWatchAlertSuppressed;
    return '$base · $hh:$mm:$ss';
  }

  Widget _buildTestSection(
    AppLocalizations s,
    NotificationRelayState state,
    bool canSendTest,
  ) {
    return IosListSection(
      header: s.notificationTestSection,
      footer: s.notificationTestDescription,
      children: [
        IosListTile(
          title: s.sendTestNotification,
          icon: CupertinoIcons.bell_fill,
          iconBackgroundColor: IosColors.systemOrange,
          trailing: _busyKeys.contains('_test')
              ? const CupertinoActivityIndicator()
              : null,
          onTap: canSendTest ? _test : null,
          enabled: canSendTest,
          showChevron: canSendTest,
        ),
        if (widget.sendCustomTest != null)
          IosListTile(
            title: s.notificationCustomizeTest,
            icon: CupertinoIcons.pencil,
            iconBackgroundColor: IosColors.systemBlue,
            trailing: Icon(
              _showCustomTestInputs
                  ? CupertinoIcons.chevron_up
                  : CupertinoIcons.chevron_down,
              color: IosColors.systemGray2,
              size: 14,
            ),
            onTap: () => setState(
              () => _showCustomTestInputs = !_showCustomTestInputs,
            ),
            showChevron: false,
          ),
        if (widget.sendCustomTest != null && _showCustomTestInputs)
          Padding(
            padding: const EdgeInsets.fromLTRB(16, 10, 16, 12),
            child: Column(
              children: [
                CupertinoTextField(
                  key: const ValueKey('test_notification_title_field'),
                  controller: _testTitleController,
                  placeholder: s.notificationTestTitlePlaceholder,
                  style: const TextStyle(color: IosColors.label, fontSize: 15),
                  placeholderStyle: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 15,
                  ),
                  decoration: BoxDecoration(
                    color: IosColors.systemBackground,
                    borderRadius: BorderRadius.circular(10),
                  ),
                  padding: const EdgeInsets.symmetric(
                    horizontal: 12,
                    vertical: 10,
                  ),
                ),
                const SizedBox(height: 8),
                CupertinoTextField(
                  key: const ValueKey('test_notification_message_field'),
                  controller: _testMessageController,
                  placeholder: s.notificationTestMessagePlaceholder,
                  style: const TextStyle(color: IosColors.label, fontSize: 15),
                  placeholderStyle: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 15,
                  ),
                  maxLines: 2,
                  decoration: BoxDecoration(
                    color: IosColors.systemBackground,
                    borderRadius: BorderRadius.circular(10),
                  ),
                  padding: const EdgeInsets.symmetric(
                    horizontal: 12,
                    vertical: 10,
                  ),
                ),
              ],
            ),
          ),
        if ((state.available || widget.watchDiagnosticsAvailable) &&
            widget.loadDiagnostics != null)
          IosListTile(
            title: s.notificationDeliveryDiagnostics,
            subtitle: _lastLightsSubtitle(s, state),
            icon: CupertinoIcons.waveform_path_ecg,
            iconBackgroundColor: IosColors.systemGreen,
            onTap: _openDiagnosticsSheet,
          ),
      ],
    );
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final state = widget.state;
    final query = _searchQuery.trim().toLowerCase();
    final isFiltered = query.isNotEmpty || _filter != _AppFilter.all;
    final visibleApps = state.apps.where((app) {
      final matchesFilter = switch (_filter) {
        _AppFilter.all => true,
        _AppFilter.active => app.enabled && !app.deliversQuietly,
        _AppFilter.quietOrOff => !app.enabled || app.deliversQuietly,
      };
      if (!matchesFilter) return false;
      if (query.isEmpty) return true;
      return app.name.toLowerCase().contains(query) ||
          app.packageName.toLowerCase().contains(query);
    }).toList();
    final canSendTest =
        (state.connected || state.ready) && !_busyKeys.contains('_test');
    final showWatchSettings =
        (state.available || widget.watchSettingsAvailable) &&
        widget.setWatchNotificationSetting != null;
    final showForwarding = state.available || widget.showForwardingSection;

    if (widget.lazyScrollView) {
      return CustomScrollView(
        slivers: [
          const SliverToBoxAdapter(child: SizedBox(height: 8)),
          if (showWatchSettings)
            SliverToBoxAdapter(child: _buildWatchSettingsSection(s, state)),
          if (showForwarding)
            SliverToBoxAdapter(child: _buildGlobalSection(s, state))
          else if (_error != null)
            SliverToBoxAdapter(
              child: Padding(
                padding: const EdgeInsets.fromLTRB(32, 0, 32, 10),
                child: Text(
                  _error!,
                  style: const TextStyle(
                    color: IosColors.systemRed,
                    fontSize: 13,
                    height: 1.35,
                  ),
                ),
              ),
            ),
          if (state.available) ...[
            SliverToBoxAdapter(
              child: _buildAppsHeader(s, state, visibleApps, isFiltered),
            ),
            if (widget.catalogLoading && state.apps.isEmpty)
              const SliverToBoxAdapter(
                child: Padding(
                  padding: EdgeInsets.symmetric(vertical: 20),
                  child: Center(child: CupertinoActivityIndicator()),
                ),
              )
            else if (visibleApps.isEmpty)
              SliverToBoxAdapter(
                child: IosListSection(
                  margin: const EdgeInsets.fromLTRB(
                    CompanionSpacing.pageInset,
                    0,
                    CompanionSpacing.pageInset,
                    4,
                  ),
                  children: [
                    IosListTile(
                      title: state.apps.isEmpty
                          ? s.notificationNoApps
                          : s.noMatchingApps,
                      showChevron: false,
                    ),
                  ],
                ),
              )
            else
              SliverPadding(
                padding: const EdgeInsets.symmetric(
                  horizontal: CompanionSpacing.pageInset,
                ),
                sliver: SliverList.builder(
                  itemCount: visibleApps.length,
                  itemBuilder: (context, index) {
                    final isFirst = index == 0;
                    final isLast = index == visibleApps.length - 1;
                    return ClipRRect(
                      borderRadius: BorderRadius.vertical(
                        top: isFirst
                            ? const Radius.circular(CompanionSpacing.cardRadius)
                            : Radius.zero,
                        bottom: isLast
                            ? const Radius.circular(CompanionSpacing.cardRadius)
                            : Radius.zero,
                      ),
                      child: Container(
                        decoration: BoxDecoration(
                          color: IosColors.secondaryGroupedBackground,
                          border: isLast
                              ? null
                              : const Border(
                                  bottom: BorderSide(
                                    color: IosColors.separator,
                                    width: 0.5,
                                  ),
                                ),
                        ),
                        child: _buildAppTile(s, visibleApps[index]),
                      ),
                    );
                  },
                ),
              ),
            SliverToBoxAdapter(
              child: Padding(
                padding: const EdgeInsets.fromLTRB(36, 8, 36, 12),
                child: Text(
                  s.notificationAppDiscovery,
                  style: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 13,
                    height: 1.35,
                  ),
                ),
              ),
            ),
          ],
          SliverToBoxAdapter(child: _buildTestSection(s, state, canSendTest)),
          const SliverToBoxAdapter(child: SizedBox(height: 24)),
        ],
      );
    }

    return Column(
      children: [
        if (showWatchSettings) _buildWatchSettingsSection(s, state),
        if (showForwarding)
          _buildGlobalSection(s, state)
        else if (_error != null)
          Padding(
            padding: const EdgeInsets.fromLTRB(32, 0, 32, 10),
            child: Text(
              _error!,
              style: const TextStyle(
                color: IosColors.systemRed,
                fontSize: 13,
                height: 1.35,
              ),
            ),
          ),
        if (state.available) ...[
          _buildAppsHeader(s, state, visibleApps, isFiltered),
          IosListSection(
            margin: const EdgeInsets.fromLTRB(
              CompanionSpacing.pageInset,
              0,
              CompanionSpacing.pageInset,
              12,
            ),
            footer: s.notificationAppDiscovery,
            children: [
              if (widget.catalogLoading && state.apps.isEmpty)
                const Padding(
                  padding: EdgeInsets.symmetric(vertical: 20),
                  child: Center(child: CupertinoActivityIndicator()),
                )
              else if (visibleApps.isEmpty)
                IosListTile(
                  title: state.apps.isEmpty
                      ? s.notificationNoApps
                      : s.noMatchingApps,
                  showChevron: false,
                )
              else
                for (final app in visibleApps) _buildAppTile(s, app),
            ],
          ),
        ],
        _buildTestSection(s, state, canSendTest),
      ],
    );
  }
}
