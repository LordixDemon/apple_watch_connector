import 'dart:async';
import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../models/watch_app_catalog.dart';
import '../../models/watch_app_preferences.dart';
import '../../models/watch_features.dart';
import '../../providers/watch_connection_provider.dart';
import '../../providers/watch_provider.dart';
import '../../theme/companion_spacing.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_form_controls.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_subpage_scaffold.dart';
import '../../widgets/watch_operation_tracker.dart';
import 'notifications_screen.dart';
import 'watch_app_ui_helpers.dart';

typedef _WatchAppDetailSlice = ({
  WatchAppCatalog? catalog,
  WatchAppPreferencesSnapshot? appPrefs,
  WatchFeatures features,
  bool connected,
});

class WatchAppDetailScreen extends StatefulWidget {
  final String bundleId;
  final WatchAppInfo initialApp;

  const WatchAppDetailScreen({
    super.key,
    required this.bundleId,
    required this.initialApp,
  });

  @override
  State<WatchAppDetailScreen> createState() => _WatchAppDetailScreenState();
}

class _WatchAppDetailScreenState extends State<WatchAppDetailScreen> {
  late final WatchAppPrefsCommandController _prefsController;
  late final WatchOperationTracker _uninstallTracker;
  WatchConnectionProvider? _connectionProvider;
  WatchProvider? _watchProvider;

  @override
  void initState() {
    super.initState();
    _watchProvider = context.read<WatchProvider>();
    _connectionProvider = context.read<WatchConnectionProvider>();
    _prefsController = WatchAppPrefsCommandController(provider: _watchProvider!)
      ..addListener(_onTrackerChanged);
    _uninstallTracker = WatchOperationTracker(
      stream: _watchProvider!.operationStatusStream,
      completeOnAppAck: false,
      handleUnknownAsFailure: false,
      onConfirmed: () {
        if (mounted) {
          unawaited(context.read<WatchProvider>().getWatchApps(force: true));
        }
      },
    )..addListener(_onTrackerChanged);
    _connectionProvider!.addListener(_handleSessionStateChanged);
    _watchProvider!.addListener(_handleSessionStateChanged);
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!mounted) return;
      final provider = context.read<WatchProvider>();
      if (provider.features.appLayout) {
        unawaited(provider.getWatchAppPreferences());
      }
    });
  }

  void _onTrackerChanged() {
    if (mounted) setState(() {});
  }

  void _handleSessionStateChanged() {
    if (!mounted) return;
    final provider = _watchProvider;
    final connected =
        (_connectionProvider?.state.connected ?? false) &&
        (provider?.device.isConnected ?? false);
    final catalog = provider?.watchAppCatalog;
    final catalogLive = connected && catalog != null && catalog.live;
    if (!catalogLive && _uninstallTracker.isBusy) {
      _uninstallTracker.reset(clearStatus: true);
    }
    if (!connected && _prefsController.isBusy) {
      _prefsController.reset(clearStatus: true);
    }
  }

  Future<void> _submitPrefDelta(String? payloadJson) async {
    if (_prefsController.isBusy || payloadJson == null) return;
    if (_connectionProvider?.state.connected != true) return;
    _uninstallTracker.reset(clearStatus: true);
    await _prefsController.submitDelta(payloadJson);
    if (!mounted) return;
    if (_connectionProvider?.state.connected != true) {
      _prefsController.reset(clearStatus: true);
    }
  }

  String _returnTimeoutLabel(AppLocalizations s, int? seconds) =>
      switch (seconds) {
        null => s.appPrefsReturnDefault,
        120 => s.returnToClockAfter2Minutes,
        3600 => s.returnToClockAfter1Hour,
        -1 => s.returnToClockPressCrown,
        _ => '${seconds}s',
      };

  String _liveActivityAutoLaunchLabel(AppLocalizations s, int behavior) =>
      switch (behavior) {
        0 => s.appPrefsAutoLaunchOff,
        1 => s.appPrefsAutoLaunchSmartStack,
        2 => s.appPrefsAutoLaunchApp,
        _ => s.appPrefsAutoLaunchSmartStack,
      };

  Future<void> _pickReturnToClockOverride(int? current) async {
    final s = Strings.of(context);
    const sentinelDefault = -999;
    final picked = await showCupertinoModalPopup<int>(
      context: context,
      builder: (sheetCtx) => CupertinoActionSheet(
        title: Text(s.appPrefsReturnToClock),
        actions: [
          for (final opt in [
            (value: sentinelDefault, label: s.appPrefsReturnDefault),
            (value: 120, label: s.returnToClockAfter2Minutes),
            (value: 3600, label: s.returnToClockAfter1Hour),
            (value: -1, label: s.returnToClockPressCrown),
          ])
            CupertinoActionSheetAction(
              onPressed: () => Navigator.of(sheetCtx).pop(opt.value),
              child: Text(opt.label),
            ),
        ],
        cancelButton: CupertinoActionSheetAction(
          onPressed: () => Navigator.of(sheetCtx).pop(),
          child: Text(s.cancel),
        ),
      ),
    );
    if (picked == null || !mounted) return;
    final nextTimeout = picked == sentinelDefault ? null : picked;
    if (nextTimeout == current) return;
    await _submitPrefDelta(
      WatchAppPreferencesSnapshot.encodeReturnToAppDelta(
        bundleId: widget.bundleId,
        includeCustomTimeout: true,
        customTimeoutSeconds: nextTimeout,
      ),
    );
  }

  Future<void> _pickLiveActivityAutoLaunch(int current) async {
    final s = Strings.of(context);
    final picked = await showCupertinoModalPopup<int>(
      context: context,
      builder: (sheetCtx) => CupertinoActionSheet(
        title: Text(s.appPrefsAutoLaunchBehavior),
        actions: [
          for (final opt in [
            (value: 0, label: s.appPrefsAutoLaunchOff),
            (value: 1, label: s.appPrefsAutoLaunchSmartStack),
            (value: 2, label: s.appPrefsAutoLaunchApp),
          ])
            CupertinoActionSheetAction(
              onPressed: () => Navigator.of(sheetCtx).pop(opt.value),
              child: Text(opt.label),
            ),
        ],
        cancelButton: CupertinoActionSheetAction(
          onPressed: () => Navigator.of(sheetCtx).pop(),
          child: Text(s.cancel),
        ),
      ),
    );
    if (picked == null || picked == current || !mounted) return;
    await _submitPrefDelta(
      WatchAppPreferencesSnapshot.encodeLiveActivitiesAppDelta(
        bundleId: widget.bundleId,
        autoLaunchBehavior: picked,
      ),
    );
  }

  Future<void> _confirmAndUninstall(WatchAppInfo app, String appName) async {
    if (_uninstallTracker.isBusy) return;
    final s = Strings.of(context);
    final confirmed = await showIosConfirmDialog(
      context,
      title: s.watchAppsUninstallConfirmTitle(appName),
      message: s.watchAppsUninstallConfirmMessage(appName),
      confirmLabel: s.watchAppsUninstallConfirmAction,
      cancelLabel: s.cancel,
    );
    if (!confirmed || !mounted) return;
    _prefsController.reset(clearStatus: true);
    _uninstallTracker.beginSubmit();
    final receipt = await context.read<WatchProvider>().uninstallWatchApp(
      app.bundleId,
    );
    if (!mounted) return;
    final connected = context.read<WatchConnectionProvider>().state.connected;
    final liveCatalog = context.read<WatchProvider>().watchAppCatalog;
    if (!connected || liveCatalog == null || !liveCatalog.live) {
      _uninstallTracker.reset(clearStatus: true);
      return;
    }
    _uninstallTracker.attachReceipt((
      status: receipt.status,
      requestId: receipt.requestId,
    ));
  }

  @override
  void dispose() {
    _connectionProvider?.removeListener(_handleSessionStateChanged);
    _watchProvider?.removeListener(_handleSessionStateChanged);
    _prefsController.removeListener(_onTrackerChanged);
    _uninstallTracker.removeListener(_onTrackerChanged);
    _prefsController.dispose();
    _uninstallTracker.dispose();
    super.dispose();
  }

  String _typeLabel(AppLocalizations s, WatchAppType type) => switch (type) {
    WatchAppType.user => s.watchAppsTypeUser,
    WatchAppType.system => s.watchAppsTypeSystem,
    WatchAppType.unknown => s.watchAppsTypeUnknown,
  };

  String _modeLabel(AppLocalizations s, WatchAppMode mode) => switch (mode) {
    WatchAppMode.watchOnly => s.watchAppsModeWatchOnly,
    WatchAppMode.independent => s.watchAppsModeIndependent,
    WatchAppMode.dependent => s.watchAppsModeDependent,
    WatchAppMode.unknown => s.watchAppsTypeUnknown,
  };

  String _removabilityLabel(
    AppLocalizations s,
    WatchAppCatalog? catalog,
    WatchAppInfo app,
  ) {
    if (catalog != null && !catalog.removabilityObserved) {
      return s.watchAppsTypeUnknown;
    }
    return switch (app.removability) {
      WatchAppRemovability.possibleAndAllowed => s.watchAppsRemovabilityAllowed,
      WatchAppRemovability.possibleButDisallowed =>
        s.watchAppsRemovabilityDisallowed,
      WatchAppRemovability.notPossible => s.watchAppsRemovabilityNotPossible,
      WatchAppRemovability.unknown => s.watchAppsTypeUnknown,
    };
  }

  String? _uninstallBlockedFooter(
    AppLocalizations s,
    WatchAppCatalog? catalog,
    WatchAppInfo app,
  ) {
    if (catalog == null || !catalog.live) {
      return s.watchAppsOfflineCannotModify;
    }
    if (!catalog.removabilityObserved) {
      return s.watchAppsRemovabilityChecking;
    }
    if (app.placeholder) {
      return s.watchAppsInstallingPlaceholder;
    }
    return switch (app.removability) {
      WatchAppRemovability.notPossible => s.watchAppsCannotBeRemoved,
      WatchAppRemovability.possibleButDisallowed =>
        s.watchAppsRemovalDisallowed,
      WatchAppRemovability.unknown => s.watchAppsRemovabilityChecking,
      WatchAppRemovability.possibleAndAllowed => null,
    };
  }

  Widget _buildInfoSection(
    AppLocalizations s,
    WatchAppCatalog? catalog,
    WatchAppInfo app,
  ) {
    final versionDisplay =
        app.shortVersion != null &&
            app.bundleVersion != null &&
            app.bundleVersion != app.shortVersion
        ? '${app.shortVersion} (${app.bundleVersion})'
        : (app.versionLabel ?? '—');
    return IosListSection(
      header: s.watchAppsDetailInfoSection,
      children: [
        IosListTile(
          title: s.watchAppsBundleIdLabel,
          trailingText: app.bundleId,
          showChevron: false,
        ),
        IosListTile(
          title: s.watchAppsVersionLabel,
          trailingText: versionDisplay,
          showChevron: false,
        ),
        IosListTile(
          title: s.watchAppsTypeLabel,
          trailingText: _typeLabel(s, app.appType),
          showChevron: false,
        ),
        IosListTile(
          title: s.watchAppsModeLabel,
          trailingText: _modeLabel(s, app.appMode),
          showChevron: false,
        ),
        if (app.companionBundleId != null)
          IosListTile(
            title: s.watchAppsCompanionIdLabel,
            trailingText: app.companionBundleId,
            showChevron: false,
          ),
        IosListTile(
          title: s.watchAppsRemovabilityLabel,
          trailingText: _removabilityLabel(s, catalog, app),
          showChevron: false,
        ),
        if (app.beta)
          IosListTile(title: s.watchAppsBetaTag, showChevron: false),
        if (app.profileValidated)
          IosListTile(
            title: s.watchAppsProfileValidatedTag,
            showChevron: false,
          ),
      ],
    );
  }

  List<Widget> _buildPreferencesSections(
    BuildContext context,
    AppLocalizations s,
    _WatchAppDetailSlice detail,
    bool canEditPrefs,
  ) {
    final appPrefs = detail.appPrefs;
    final rtaEntry = appPrefs?.returnToApp.findApp(widget.bundleId);
    final bpEntry = appPrefs?.backlightPrivacy.findApp(widget.bundleId);
    final bpGlobal =
        appPrefs?.backlightPrivacy ?? const WatchBacklightPrivacyPreferences();
    final bpHideApp = bpEntry?.privateForApp ?? bpGlobal.globalPrivateForApp;
    final bpHideNotif =
        bpEntry?.privateForNotification ??
        bpGlobal.globalPrivateForNotification;
    final bpHideLa =
        bpEntry?.privateForLiveActivities ??
        bpGlobal.globalPrivateForLiveActivities;
    final laEntry = appPrefs?.liveActivities.findApp(widget.bundleId);
    final laGlobal =
        appPrefs?.liveActivities ?? const WatchLiveActivitiesPreferences();
    final laAllow = laEntry?.allow ?? laGlobal.globalAllow;
    final laBehavior =
        laEntry?.autoLaunchBehavior ?? (laGlobal.globalAutoLaunch ? 1 : 0);

    return [
      IosListSection(
        header: s.appPrefsSectionHeader,
        children: [
          IosListTile(
            key: const ValueKey('app_detail_return_to_clock'),
            title: s.appPrefsReturnToClock,
            trailingText: _returnTimeoutLabel(
              s,
              rtaEntry?.customTimeoutSeconds,
            ),
            enabled: canEditPrefs,
            onTap: canEditPrefs
                ? () => unawaited(
                    _pickReturnToClockOverride(rtaEntry?.customTimeoutSeconds),
                  )
                : null,
          ),
          if (rtaEntry?.sessionCapable == true)
            IosListTile(
              key: const ValueKey('app_detail_return_in_session'),
              title: s.appPrefsReturnAlwaysInSession,
              showChevron: false,
              trailing: CupertinoSwitch(
                value: rtaEntry!.alwaysReturnInSession,
                activeTrackColor: IosColors.systemGreen,
                onChanged: canEditPrefs
                    ? (v) => unawaited(
                        _submitPrefDelta(
                          WatchAppPreferencesSnapshot.encodeReturnToAppDelta(
                            bundleId: widget.bundleId,
                            alwaysReturnInSession: v,
                          ),
                        ),
                      )
                    : null,
              ),
            ),
          if (detail.features.notifications ||
              detail.features.watchNotifications)
            IosListTile(
              key: const ValueKey('app_detail_notifications_link'),
              title: s.appPrefsNotificationsLink,
              onTap: () {
                Navigator.of(context).push(
                  CupertinoPageRoute<void>(
                    builder: (_) => const NotificationsScreen(),
                  ),
                );
              },
            ),
        ],
      ),
      IosListSection(
        header: s.appPrefsAlwaysOnHeader,
        children: [
          IosListTile(
            key: const ValueKey('app_detail_privacy_app'),
            title: s.appPrefsHideAppData,
            showChevron: false,
            trailing: CupertinoSwitch(
              value: bpHideApp,
              activeTrackColor: IosColors.systemGreen,
              onChanged: canEditPrefs
                  ? (v) => unawaited(
                      _submitPrefDelta(
                        WatchAppPreferencesSnapshot.encodeBacklightPrivacyAppDelta(
                          bundleId: widget.bundleId,
                          privateForApp: v,
                          privateForNotification: bpHideNotif,
                          privateForLiveActivities: bpHideLa,
                        ),
                      ),
                    )
                  : null,
            ),
          ),
          IosListTile(
            key: const ValueKey('app_detail_privacy_notif'),
            title: s.appPrefsHideNotifications,
            showChevron: false,
            trailing: CupertinoSwitch(
              value: bpHideNotif,
              activeTrackColor: IosColors.systemGreen,
              onChanged: canEditPrefs
                  ? (v) => unawaited(
                      _submitPrefDelta(
                        WatchAppPreferencesSnapshot.encodeBacklightPrivacyAppDelta(
                          bundleId: widget.bundleId,
                          privateForApp: bpHideApp,
                          privateForNotification: v,
                          privateForLiveActivities: bpHideLa,
                        ),
                      ),
                    )
                  : null,
            ),
          ),
          IosListTile(
            key: const ValueKey('app_detail_privacy_la'),
            title: s.appPrefsHideLiveActivities,
            showChevron: false,
            trailing: CupertinoSwitch(
              value: bpHideLa,
              activeTrackColor: IosColors.systemGreen,
              onChanged: canEditPrefs
                  ? (v) => unawaited(
                      _submitPrefDelta(
                        WatchAppPreferencesSnapshot.encodeBacklightPrivacyAppDelta(
                          bundleId: widget.bundleId,
                          privateForApp: bpHideApp,
                          privateForNotification: bpHideNotif,
                          privateForLiveActivities: v,
                        ),
                      ),
                    )
                  : null,
            ),
          ),
          if (bpEntry != null)
            IosListTile(
              key: const ValueKey('app_detail_privacy_reset'),
              title: s.appPrefsResetToDefault,
              showChevron: false,
              enabled: canEditPrefs,
              onTap: canEditPrefs
                  ? () => unawaited(
                      _submitPrefDelta(
                        WatchAppPreferencesSnapshot.encodeBacklightPrivacyAppDelta(
                          bundleId: widget.bundleId,
                          resetToDefault: true,
                        ),
                      ),
                    )
                  : null,
            ),
        ],
      ),
      IosListSection(
        header: s.appPrefsLiveActivitiesHeader,
        children: [
          IosListTile(
            key: const ValueKey('app_detail_la_allow'),
            title: s.appPrefsAllowLiveActivities,
            showChevron: false,
            trailing: CupertinoSwitch(
              value: laAllow,
              activeTrackColor: IosColors.systemGreen,
              onChanged: canEditPrefs
                  ? (v) => unawaited(
                      _submitPrefDelta(
                        WatchAppPreferencesSnapshot.encodeLiveActivitiesAppDelta(
                          bundleId: widget.bundleId,
                          allow: v,
                          autoLaunchBehavior: laBehavior,
                        ),
                      ),
                    )
                  : null,
            ),
          ),
          IosListTile(
            key: const ValueKey('app_detail_la_autolaunch'),
            title: s.appPrefsAutoLaunchBehavior,
            trailingText: _liveActivityAutoLaunchLabel(s, laBehavior),
            enabled: canEditPrefs && laAllow,
            onTap: canEditPrefs && laAllow
                ? () => unawaited(_pickLiveActivityAutoLaunch(laBehavior))
                : null,
          ),
          if (laEntry != null)
            IosListTile(
              key: const ValueKey('app_detail_la_reset'),
              title: s.appPrefsResetToDefault,
              showChevron: false,
              enabled: canEditPrefs,
              onTap: canEditPrefs
                  ? () => unawaited(
                      _submitPrefDelta(
                        WatchAppPreferencesSnapshot.encodeLiveActivitiesAppDelta(
                          bundleId: widget.bundleId,
                          resetToDefault: true,
                        ),
                      ),
                    )
                  : null,
            ),
        ],
      ),
    ];
  }

  Widget _buildUninstallSection(
    AppLocalizations s,
    WatchAppCatalog? catalog,
    WatchAppInfo app,
    String appName, {
    required bool canUninstall,
  }) {
    if (catalog != null &&
        catalog.live &&
        catalog.removabilityObserved &&
        app.canUninstall) {
      return IosListSection(
        children: [
          IosListTile(
            title: s.watchAppsUninstallButton,
            isDestructive: true,
            showChevron: false,
            enabled: canUninstall,
            trailing: _uninstallTracker.isBusy
                ? const CupertinoActivityIndicator(radius: 9)
                : null,
            onTap: canUninstall
                ? () => _confirmAndUninstall(app, appName)
                : null,
          ),
        ],
      );
    }
    return Padding(
      padding: const EdgeInsets.fromLTRB(
        CompanionSpacing.pageInset + 16,
        4,
        CompanionSpacing.pageInset + 16,
        12,
      ),
      child: Text(
        _uninstallBlockedFooter(s, catalog, app) ?? '',
        style: const TextStyle(
          color: IosColors.secondaryLabel,
          fontSize: 13,
          height: 1.38,
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final locale = Localizations.localeOf(context);
    final detail = context.select<WatchProvider, _WatchAppDetailSlice>(
      (p) => (
        catalog: p.watchAppCatalog,
        appPrefs: p.watchAppPrefsSnapshot,
        features: p.features,
        connected: p.device.isConnected,
      ),
    );
    final catalog = detail.catalog;
    final appPrefs = detail.appPrefs;
    final liveEntry = catalog?.findInstalled(widget.bundleId);
    final app = liveEntry ?? widget.initialApp;
    final stillInstalled = catalog == null || liveEntry != null;
    final appName = app.resolvedName(locale);
    final canUninstall =
        stillInstalled &&
        catalog != null &&
        catalog.live &&
        catalog.removabilityObserved &&
        app.canUninstall &&
        !_uninstallTracker.isBusy;
    final canEditPrefs =
        detail.features.appLayout &&
        detail.connected &&
        appPrefs != null &&
        appPrefs.live &&
        appPrefs.canEdit &&
        !_prefsController.isBusy;

    final prefMessages = WatchOperationMessages(
      queued: s.appPrefsStatusQueued,
      confirmed: s.appPrefsStatusConfirmed,
      rejected: s.appPrefsStatusRejected,
      failed: s.appPrefsStatusFailed,
      unavailable: s.appPrefsStatusUnavailable,
    );
    final uninstallMessages = WatchOperationMessages(
      queued: s.watchAppsStatusQueued,
      confirmed: s.watchAppsStatusConfirmed,
      rejected: s.watchAppsStatusRejected,
      failed: s.watchAppsStatusFailed,
      unavailable: s.watchAppsStatusUnavailable,
    );
    final prefBannerText = _prefsController.showBanner
        ? prefMessages.textFor(_prefsController.phase)
        : null;
    final uninstallBannerText = _uninstallTracker.showBanner
        ? uninstallMessages.textFor(_uninstallTracker.phase)
        : null;
    final statusMessage = prefBannerText ?? uninstallBannerText;
    final statusIsError = prefBannerText != null
        ? _prefsController.isError
        : _uninstallTracker.isError;
    final statusPending = prefBannerText != null
        ? _prefsController.isPending
        : _uninstallTracker.isPending;

    return IosSubpageScaffold(
      title: appName,
      previousPageTitle: s.installedAppsTitle,
      children: [
        if (statusMessage != null)
          WatchStatusBanner.feedback(
            text: statusMessage,
            isError: statusIsError,
            pending: statusPending,
          ),
        _buildInfoSection(s, catalog, app),
        if (detail.features.appLayout && stillInstalled)
          ..._buildPreferencesSections(context, s, detail, canEditPrefs),
        if (stillInstalled)
          _buildUninstallSection(
            s,
            catalog,
            app,
            appName,
            canUninstall: canUninstall,
          ),
      ],
    );
  }
}
