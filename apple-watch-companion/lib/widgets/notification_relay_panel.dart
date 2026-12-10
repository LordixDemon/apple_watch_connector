import 'dart:async';
import 'package:flutter/cupertino.dart';
import '../l10n/strings.dart';
import '../models/notification_relay_state.dart';
import '../theme/ios_colors.dart';
import 'ios_list_section.dart';
import 'ios_list_tile.dart';

class NotificationRelayPanel extends StatefulWidget {
  final NotificationRelayState state;
  final Future<bool> Function() requestAccess;
  final Future<String> Function(bool enabled, {String? packageName}) setPolicy;
  final Future<({String status, String? requestId})> Function() sendTest;
  final Future<String> Function(bool enabled)? setOnlyWhenScreenOff;
  final Future<String> Function(String mode, bool enabled)? setFeature;
  final Future<String> Function()? retryPending;
  final Stream<Map<String, dynamic>>? operationStream;

  /// When true, renders as a [CustomScrollView] with a lazy [SliverList.builder]
  /// for the mirrored app list (smooth even with 300–1 024 installed apps).
  final bool lazyScrollView;

  const NotificationRelayPanel({
    super.key,
    required this.state,
    required this.requestAccess,
    required this.setPolicy,
    required this.sendTest,
    this.setOnlyWhenScreenOff,
    this.setFeature,
    this.retryPending,
    this.operationStream,
    this.lazyScrollView = false,
  });

  @override
  State<NotificationRelayPanel> createState() => _NotificationRelayPanelState();
}

class _NotificationRelayPanelState extends State<NotificationRelayPanel> {
  final Set<String> _busyKeys = {};
  final TextEditingController _searchController = TextEditingController();
  String _searchQuery = '';
  bool _onlyObserved = false;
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
  void dispose() {
    _searchController.dispose();
    super.dispose();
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

  Future<void> _test() async {
    setState(() {
      _busyKeys.add('_test');
      _error = null;
    });
    final receipt = await widget.sendTest();
    if (!mounted) return;
    final s = Strings.of(context);
    setState(() => _busyKeys.remove('_test'));
    final queued = receipt.status == 'QUEUED';
    if (!queued || receipt.requestId == null || widget.operationStream == null) {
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
    await showCupertinoDialog<void>(
      context: context,
      builder: (context) => _LiveTestStatusDialog(
        requestId: receipt.requestId!,
        operations: widget.operationStream!,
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

  Widget _appLeadingBadge(NotificationApp app) {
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
    return Container(
      width: 29,
      height: 29,
      alignment: Alignment.center,
      decoration: BoxDecoration(
        gradient: LinearGradient(
          begin: Alignment.topCenter,
          end: Alignment.bottomCenter,
          colors: [top, bottom],
        ),
        borderRadius: BorderRadius.circular(7),
      ),
      child: Text(
        initial,
        style: const TextStyle(
          color: CupertinoColors.white,
          fontSize: 14,
          fontWeight: FontWeight.w700,
        ),
      ),
    );
  }

  Widget _buildAppTile(NotificationApp app) => IosListTile(
    title: app.name,
    subtitle: app.name == app.packageName ? null : app.packageName,
    leading: _appLeadingBadge(app),
    trailing: CupertinoSwitch(
      value: app.enabled,
      activeTrackColor: IosColors.systemGreen,
      onChanged: !_busyKeys.contains(app.packageName)
          ? (value) => _save(value, packageName: app.packageName)
          : null,
    ),
    showChevron: false,
  );

  Widget _buildGlobalSection(AppLocalizations s, NotificationRelayState state) {
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        IosListSection(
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
            if (state.nowPlayingEnabled != null && widget.setFeature != null)
              _featureSwitch(
                'nowPlayingEnabled',
                s.nowPlayingEnabled,
                state.nowPlayingEnabled!,
              ),
            if (state.notificationImages != null && widget.setFeature != null)
              _featureSwitch(
                'notificationImages',
                s.notificationImages,
                state.notificationImages!,
              ),
            if (state.weatherMapsCompass != null && widget.setFeature != null)
              _featureSwitch(
                'weatherMapsCompass',
                s.weatherMapsCompass,
                state.weatherMapsCompass!,
              ),
            if (state.available && widget.setOnlyWhenScreenOff != null)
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

  Widget _buildAppsHeader(
    AppLocalizations s,
    NotificationRelayState state,
    bool hasObservedMix,
  ) {
    return Padding(
      padding: const EdgeInsets.fromLTRB(16, 8, 16, 8),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: 16),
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
          ],
          if (hasObservedMix) ...[
            const SizedBox(height: 8),
            SizedBox(
              width: double.infinity,
              child: CupertinoSlidingSegmentedControl<bool>(
                backgroundColor: IosColors.secondarySystemBackground,
                thumbColor: IosColors.tertiarySystemBackground,
                groupValue: _onlyObserved,
                onValueChanged: (value) {
                  if (value != null) {
                    setState(() => _onlyObserved = value);
                  }
                },
                children: {
                  false: Text(s.notificationFilterAll),
                  true: Text(s.notificationFilterActive),
                },
              ),
            ),
          ],
        ],
      ),
    );
  }

  Widget _buildTestSection(AppLocalizations s, bool canSendTest) {
    return IosListSection(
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
      ],
    );
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final state = widget.state;
    final hasObservedMix =
        state.apps.any((app) => app.observed) &&
        state.apps.any((app) => !app.observed);
    final query = _searchQuery.trim().toLowerCase();
    final visibleApps = state.apps.where((app) {
      if (_onlyObserved && !app.observed) return false;
      if (query.isEmpty) return true;
      return app.name.toLowerCase().contains(query) ||
          app.packageName.toLowerCase().contains(query);
    }).toList();
    final canSendTest =
        (state.connected || state.ready) && !_busyKeys.contains('_test');

    if (widget.lazyScrollView) {
      return CustomScrollView(
        slivers: [
          const SliverToBoxAdapter(child: SizedBox(height: 8)),
          SliverToBoxAdapter(child: _buildGlobalSection(s, state)),
          if (state.available) ...[
            SliverToBoxAdapter(
              child: _buildAppsHeader(s, state, hasObservedMix),
            ),
            if (visibleApps.isEmpty)
              SliverToBoxAdapter(
                child: IosListSection(
                  margin: const EdgeInsets.fromLTRB(16, 0, 16, 4),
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
                padding: const EdgeInsets.symmetric(horizontal: 16),
                sliver: SliverList.builder(
                  itemCount: visibleApps.length,
                  itemBuilder: (context, index) {
                    final isFirst = index == 0;
                    final isLast = index == visibleApps.length - 1;
                    return ClipRRect(
                      borderRadius: BorderRadius.vertical(
                        top: isFirst ? const Radius.circular(12) : Radius.zero,
                        bottom: isLast
                            ? const Radius.circular(12)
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
                        child: _buildAppTile(visibleApps[index]),
                      ),
                    );
                  },
                ),
              ),
            SliverToBoxAdapter(
              child: Padding(
                padding: const EdgeInsets.fromLTRB(32, 8, 32, 12),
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
          SliverToBoxAdapter(child: _buildTestSection(s, canSendTest)),
          const SliverToBoxAdapter(child: SizedBox(height: 24)),
        ],
      );
    }

    return Column(
      children: [
        _buildGlobalSection(s, state),
        if (state.available) ...[
          _buildAppsHeader(s, state, hasObservedMix),
          IosListSection(
            margin: const EdgeInsets.fromLTRB(16, 0, 16, 12),
            footer: s.notificationAppDiscovery,
            children: [
              if (visibleApps.isEmpty)
                IosListTile(
                  title: state.apps.isEmpty
                      ? s.notificationNoApps
                      : s.noMatchingApps,
                  showChevron: false,
                ),
              for (final app in visibleApps) _buildAppTile(app),
            ],
          ),
        ],
        _buildTestSection(s, canSendTest),
      ],
    );
  }
}

class _LiveTestStatusDialog extends StatefulWidget {
  final String requestId;
  final Stream<Map<String, dynamic>> operations;
  const _LiveTestStatusDialog({
    required this.requestId,
    required this.operations,
  });

  @override
  State<_LiveTestStatusDialog> createState() => _LiveTestStatusDialogState();
}

class _LiveTestStatusDialogState extends State<_LiveTestStatusDialog> {
  StreamSubscription<Map<String, dynamic>>? _sub;
  String _stage = 'QUEUED';

  @override
  void initState() {
    super.initState();
    _sub = widget.operations.listen((event) {
      if (event['requestId'] != widget.requestId) return;
      final status = event['status'];
      if (status is String && mounted) {
        setState(() => _stage = status);
      }
    });
  }

  @override
  void dispose() {
    unawaited(_sub?.cancel());
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final (title, body) = switch (_stage) {
      'APP_ACK_RECEIVED' => (
        s.notificationQueued,
        s.notificationTestAcknowledged,
      ),
      'EXPIRED' || 'FAILED' || 'REJECTED' || 'UNKNOWN' => (
        s.notificationTestFailed,
        s.notificationTestDeliveryFailed,
      ),
      _ => (s.notificationQueued, s.notificationQueuedDetails),
    };
    return CupertinoAlertDialog(
      title: Text(title),
      content: Text(body),
      actions: [
        CupertinoDialogAction(
          onPressed: () => Navigator.pop(context),
          child: Text(s.ok),
        ),
      ],
    );
  }
}
