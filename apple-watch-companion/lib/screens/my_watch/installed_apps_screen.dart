import 'dart:async';
import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../models/watch_app_catalog.dart';
import '../../models/watch_app_preferences.dart';
import '../../models/watch_connection_state.dart';
import '../../models/watch_features.dart';
import '../../providers/watch_connection_provider.dart';
import '../../providers/watch_provider.dart';
import '../../theme/companion_spacing.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_nav_bar.dart';
import '../../widgets/liquid_glass/liquid_glass_tab_bar.dart';
import 'notifications_screen.dart';
import 'provisioning_profiles_screen.dart';
import 'watch_app_installer_screen.dart';
import 'watch_connectivity_screen.dart';

typedef _WatchAppsSlice = ({
  WatchAppCatalog? catalog,
  bool loading,
  WatchAppsMetadata metadata,
});

class InstalledAppsScreen extends StatefulWidget {
  final String? previousPageTitle;

  const InstalledAppsScreen({super.key, this.previousPageTitle});

  @override
  State<InstalledAppsScreen> createState() => _InstalledAppsScreenState();
}

class _InstalledAppsScreenState extends State<InstalledAppsScreen> {
  final TextEditingController _searchController = TextEditingController();
  StreamSubscription<Map<String, dynamic>>? _opSub;
  WatchConnectionProvider? _connectionProvider;
  bool _wasConnected = false;
  String _query = '';
  bool _refreshing = false;
  String? _refreshRequestId;
  bool _refreshSilentReceipt = false;
  String? _installingBundleId;
  String? _installRequestId;
  String? _statusMessage;
  bool _statusIsError = false;

  bool get _hasVisiblePendingRequest =>
      _installRequestId != null ||
      (_refreshRequestId != null && !_refreshSilentReceipt);

  @override
  void initState() {
    super.initState();
    final provider = context.read<WatchProvider>();
    _connectionProvider = context.read<WatchConnectionProvider>();
    _wasConnected = _connectionProvider!.state.connected;
    _connectionProvider!.addListener(_handleConnectionChanged);
    _opSub = provider.operationStatusStream.listen(_handleOperationStatus);
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!mounted) return;
      unawaited(_initialLoad());
    });
  }

  void _handleConnectionChanged() {
    if (!mounted) return;
    final connected = _connectionProvider?.state.connected ?? false;
    final dropped = _wasConnected && !connected;
    _wasConnected = connected;
    if (!connected) {
      final hadPending =
          _refreshing ||
          _refreshRequestId != null ||
          _refreshSilentReceipt ||
          _installingBundleId != null ||
          _installRequestId != null;
      if (dropped || hadPending) {
        final hadVisiblePending =
            _hasVisiblePendingRequest ||
            _installingBundleId != null ||
            (_refreshing && !_refreshSilentReceipt);
        if (hadPending) {
          setState(() {
            _refreshing = false;
            _refreshRequestId = null;
            _refreshSilentReceipt = false;
            _installingBundleId = null;
            _installRequestId = null;
            if (hadVisiblePending) {
              _statusMessage = null;
              _statusIsError = false;
            }
          });
        }
      }
    }
  }

  Future<void> _initialLoad() async {
    final provider = context.read<WatchProvider>();
    final wasConnected = context.read<WatchConnectionProvider>().state.connected;
    await provider.getWatchApps(force: true);
    if (!mounted) return;
    final connected = context.read<WatchConnectionProvider>().state.connected;
    if (connected && !provider.watchAppsMetadata.observed) {
      await _triggerRefresh(silentReceipt: true);
    } else if (!wasConnected &&
        connected &&
        provider.watchAppsMetadata.observed &&
        provider.watchAppCatalog == null) {
      await provider.getWatchApps();
    }
  }

  void _handleOperationStatus(Map<String, dynamic> event) {
    if (!mounted) return;
    final requestId = event['requestId'];
    if (requestId is! String) return;
    final isRefresh =
        _refreshRequestId != null && requestId == _refreshRequestId;
    final isInstall =
        _installRequestId != null && requestId == _installRequestId;
    if (!isRefresh && !isInstall) return;
    final status = event['status'];
    if (status is! String) return;
    final s = Strings.of(context);
    final silent = isRefresh && _refreshSilentReceipt;

    switch (status) {
      case 'HAL_ACCEPTED':
      case 'IDS_QUEUED':
      case 'APP_ACK_RECEIVED':
        if (!silent) {
          setState(() {
            _statusMessage = s.watchAppsStatusQueued;
            _statusIsError = false;
          });
        }
      case 'APP_RESPONSE_RECEIVED':
        setState(() {
          if (isRefresh) {
            _refreshRequestId = null;
            _refreshing = false;
            _refreshSilentReceipt = false;
          }
          if (isInstall) {
            _installRequestId = null;
            _installingBundleId = null;
          }
          if (!silent) {
            _statusMessage = s.watchAppsStatusConfirmed;
            _statusIsError = false;
          }
        });
        unawaited(context.read<WatchProvider>().getWatchApps(force: true));
      case 'REJECTED':
        setState(() {
          if (isRefresh) {
            _refreshRequestId = null;
            _refreshing = false;
            _refreshSilentReceipt = false;
          }
          if (isInstall) {
            _installRequestId = null;
            _installingBundleId = null;
          }
          if (!silent) {
            _statusMessage = s.watchAppsStatusRejected;
            _statusIsError = true;
          }
        });
      case 'FAILED':
      case 'EXPIRED':
        setState(() {
          if (isRefresh) {
            _refreshRequestId = null;
            _refreshing = false;
            _refreshSilentReceipt = false;
          }
          if (isInstall) {
            _installRequestId = null;
            _installingBundleId = null;
          }
          if (!silent) {
            _statusMessage = s.watchAppsStatusFailed;
            _statusIsError = true;
          }
        });
    }
  }

  Future<void> _triggerRefresh({bool silentReceipt = false}) async {
    if (_refreshing) return;
    final provider = context.read<WatchProvider>();
    final s = Strings.of(context);
    setState(() {
      _refreshing = true;
      _refreshRequestId = null;
      _refreshSilentReceipt = silentReceipt;
      if (!silentReceipt) {
        _statusMessage = null;
        _statusIsError = false;
      }
    });
    final receipt = await provider.refreshWatchApps();
    if (!mounted) return;
    if (!context.read<WatchConnectionProvider>().state.connected) {
      setState(() {
        _refreshing = false;
        _refreshRequestId = null;
        _refreshSilentReceipt = false;
      });
      return;
    }
    if (receipt.status == 'QUEUED' && receipt.requestId != null) {
      setState(() {
        _refreshRequestId = receipt.requestId;
        if (!silentReceipt) {
          _statusMessage = s.watchAppsStatusQueued;
          _statusIsError = false;
        }
      });
      await provider.getWatchApps(force: true);
      if (mounted && _refreshRequestId == null) {
        setState(() {
          _refreshing = false;
          _refreshSilentReceipt = false;
        });
      }
      return;
    }
    setState(() {
      _refreshing = false;
      _refreshRequestId = null;
      _refreshSilentReceipt = false;
      if (!silentReceipt) {
        _statusIsError = true;
        _statusMessage = receipt.status == 'REJECTED'
            ? s.watchAppsStatusRejected
            : s.watchAppsStatusUnavailable;
      }
    });
  }

  Future<void> _installSystemApp(WatchAppInfo app) async {
    if (_installingBundleId != null) return;
    final provider = context.read<WatchProvider>();
    final s = Strings.of(context);
    setState(() {
      _installingBundleId = app.bundleId;
      _installRequestId = null;
      _statusMessage = null;
      _statusIsError = false;
    });
    final receipt = await provider.installSystemWatchApp(app.bundleId);
    if (!mounted) return;
    if (!context.read<WatchConnectionProvider>().state.connected) {
      setState(() {
        _installingBundleId = null;
        _installRequestId = null;
      });
      return;
    }
    if (receipt.status == 'QUEUED' && receipt.requestId != null) {
      setState(() {
        _installRequestId = receipt.requestId;
        _statusMessage = s.watchAppsStatusQueued;
        _statusIsError = false;
      });
      return;
    }
    setState(() {
      _installingBundleId = null;
      _installRequestId = null;
      _statusIsError = true;
      _statusMessage = receipt.status == 'REJECTED'
          ? s.watchAppsStatusRejected
          : s.watchAppsStatusUnavailable;
    });
  }

  void _openDetail(WatchAppInfo app) {
    Navigator.of(context).push(
      CupertinoPageRoute<void>(
        builder: (_) =>
            _WatchAppDetailScreen(bundleId: app.bundleId, initialApp: app),
      ),
    );
  }

  @override
  void dispose() {
    _connectionProvider?.removeListener(_handleConnectionChanged);
    unawaited(_opSub?.cancel());
    _searchController.dispose();
    super.dispose();
  }

  bool _matchesQuery(WatchAppInfo app, Locale locale, String normalizedQuery) {
    if (normalizedQuery.isEmpty) return true;
    final display = app.resolvedName(locale).toLowerCase();
    return display.contains(normalizedQuery) ||
        app.name.toLowerCase().contains(normalizedQuery) ||
        app.bundleId.toLowerCase().contains(normalizedQuery);
  }

  List<WatchAppInfo> _sortByName(Iterable<WatchAppInfo> apps, Locale locale) {
    final list = apps.toList(growable: false);
    list.sort(
      (a, b) => a
          .resolvedName(locale)
          .toLowerCase()
          .compareTo(b.resolvedName(locale).toLowerCase()),
    );
    return list;
  }

  Widget _buildBanner({
    required IconData icon,
    required Color tint,
    required String text,
    Widget? leading,
  }) {
    return Padding(
      padding: const EdgeInsets.fromLTRB(
        CompanionSpacing.pageInset,
        8,
        CompanionSpacing.pageInset,
        8,
      ),
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 12),
        decoration: BoxDecoration(
          color: IosColors.secondaryGroupedBackground,
          borderRadius: BorderRadius.circular(18),
          border: Border.all(color: IosColors.cardSpecularBorder, width: 0.5),
        ),
        child: Row(
          children: [
            leading ?? Icon(icon, size: 18, color: tint),
            const SizedBox(width: 10),
            Expanded(
              child: Text(
                text,
                style: const TextStyle(
                  color: IosColors.secondaryLabel,
                  fontSize: 13.5,
                  height: 1.35,
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final locale = Localizations.localeOf(context);
    final connection = context
        .select<WatchConnectionProvider, WatchConnectionState>((c) => c.state);
    final slice = context.select<WatchProvider, _WatchAppsSlice>(
      (p) => (
        catalog: p.watchAppCatalog,
        loading: p.watchAppsLoading,
        metadata: p.watchAppsMetadata,
      ),
    );

    final catalog = slice.catalog;
    final connected = connection.connected;
    final isHydrating =
        connected &&
        (slice.loading ||
            catalog == null ||
            !catalog.live ||
            !catalog.complete ||
            (_refreshing && !catalog.removabilityObserved));
    final normalizedQuery = _query.trim().toLowerCase();
    final hasAnyApps =
        catalog != null &&
        (catalog.installed.isNotEmpty || catalog.availableSystem.isNotEmpty);

    final userApps = catalog == null
        ? const <WatchAppInfo>[]
        : _sortByName(
            catalog.installed.where(
              (a) =>
                  a.appType == WatchAppType.user &&
                  _matchesQuery(a, locale, normalizedQuery),
            ),
            locale,
          );
    final builtInApps = catalog == null
        ? const <WatchAppInfo>[]
        : _sortByName(
            catalog.installed.where(
              (a) =>
                  a.appType != WatchAppType.user &&
                  _matchesQuery(a, locale, normalizedQuery),
            ),
            locale,
          );
    final availableSystemApps = catalog == null
        ? const <WatchAppInfo>[]
        : _sortByName(
            catalog.availableSystem.where(
              (a) => _matchesQuery(a, locale, normalizedQuery),
            ),
            locale,
          );

    final bottomClearance = LiquidGlassChromeScope.bottomClearanceOf(context);
    final canRefresh = connected && !_refreshing;

    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(
        title: s.installedAppsTitle,
        previousPageTitle: widget.previousPageTitle ?? s.myWatch,
        trailing: _refreshing || slice.loading
            ? const CupertinoActivityIndicator()
            : CupertinoButton(
                padding: EdgeInsets.zero,
                onPressed: canRefresh ? () => _triggerRefresh() : null,
                child: Icon(
                  CupertinoIcons.refresh,
                  color: canRefresh
                      ? IosColors.systemOrange
                      : IosColors.systemGray2,
                ),
              ),
      ),
      child: ListView(
        padding: EdgeInsets.only(
          top: MediaQuery.paddingOf(context).top + 66,
          bottom: bottomClearance,
        ),
        children: [
          if (hasAnyApps)
            Padding(
              padding: const EdgeInsets.fromLTRB(
                CompanionSpacing.pageInset,
                4,
                CompanionSpacing.pageInset,
                10,
              ),
              child: SizedBox(
                height: 44,
                child: CupertinoSearchTextField(
                  controller: _searchController,
                  onChanged: (value) => setState(() => _query = value),
                  placeholder: s.watchAppsSearchPlaceholder,
                  placeholderStyle: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 16,
                    letterSpacing: -0.32,
                  ),
                  style: const TextStyle(
                    color: IosColors.label,
                    fontSize: 16,
                    letterSpacing: -0.32,
                  ),
                  backgroundColor: IosColors.searchFieldBackground,
                  borderRadius: BorderRadius.circular(22),
                  prefixInsets: const EdgeInsetsDirectional.fromSTEB(
                    14,
                    0,
                    6,
                    0,
                  ),
                  suffixInsets: const EdgeInsetsDirectional.fromSTEB(
                    0,
                    0,
                    12,
                    0,
                  ),
                  itemColor: IosColors.secondaryLabel,
                  itemSize: 18,
                ),
              ),
            ),
          if (_statusMessage != null)
            _buildBanner(
              icon: _statusIsError
                  ? CupertinoIcons.exclamationmark_triangle_fill
                  : CupertinoIcons.checkmark_circle_fill,
              tint: _statusIsError
                  ? IosColors.systemRed
                  : IosColors.systemGreen,
              text: _statusMessage!,
              leading: _hasVisiblePendingRequest
                  ? const CupertinoActivityIndicator(radius: 8)
                  : null,
            ),
          if (!connected && catalog != null)
            _buildBanner(
              icon: CupertinoIcons.wifi_slash,
              tint: IosColors.systemOrange,
              text: s.watchAppsOfflineBanner,
            ),
          if (isHydrating)
            _buildBanner(
              icon: CupertinoIcons.arrow_2_circlepath,
              tint: IosColors.systemBlue,
              text: s.watchAppsHydratingBanner,
              leading: const CupertinoActivityIndicator(radius: 8),
            ),
          if (catalog?.lastError != null && _statusMessage == null)
            _buildBanner(
              icon: CupertinoIcons.exclamationmark_triangle_fill,
              tint: IosColors.systemRed,
              text: s.watchAppsStatusFailedCode('${catalog!.lastError!.code}'),
            ),
          if (connection.features.appInstaller && normalizedQuery.isEmpty)
            IosListSection(
              header: s.watchAppInstallerSectionHeader,
              children: [
                IosListTile(
                  key: const ValueKey('installed_apps_open_installer'),
                  icon: CupertinoIcons.arrow_down_doc_fill,
                  iconBackgroundColor: IosColors.systemOrange,
                  title: s.watchAppInstallerTitle,
                  onTap: () => Navigator.of(context).push(
                    CupertinoPageRoute<void>(
                      builder: (_) => WatchAppInstallerScreen(
                        previousPageTitle: s.installedAppsTitle,
                      ),
                    ),
                  ),
                ),
                IosListTile(
                  key: const ValueKey('installed_apps_open_profiles'),
                  icon: CupertinoIcons.doc_checkmark_fill,
                  iconBackgroundColor: IosColors.systemIndigo,
                  title: s.watchProfilesTitle,
                  trailingText: connection.watchProfiles.count > 0
                      ? '${connection.watchProfiles.count}'
                      : null,
                  onTap: () => Navigator.of(context).push(
                    CupertinoPageRoute<void>(
                      builder: (_) => ProvisioningProfilesScreen(
                        previousPageTitle: s.installedAppsTitle,
                      ),
                    ),
                  ),
                ),
              ],
            ),
          if (connection.features.watchConnectivity && normalizedQuery.isEmpty)
            IosListSection(
              header: s.watchConnectivitySectionHeader,
              children: [
                IosListTile(
                  key: const ValueKey('installed_apps_open_watch_connectivity'),
                  icon: CupertinoIcons.antenna_radiowaves_left_right,
                  iconBackgroundColor: IosColors.systemTeal,
                  title: s.watchConnectivityTitle,
                  trailingText:
                      connection.watchConnectivity.pendingApprovalCount > 0
                      ? '${connection.watchConnectivity.pendingApprovalCount}'
                      : (connection.watchConnectivity.bindingCount > 0
                            ? '${connection.watchConnectivity.bindingCount}'
                            : null),
                  onTap: () => Navigator.of(context).push(
                    CupertinoPageRoute<void>(
                      builder: (_) => WatchConnectivityScreen(
                        previousPageTitle: s.installedAppsTitle,
                      ),
                    ),
                  ),
                ),
              ],
            ),
          if (!connected && catalog == null)
            Padding(
              padding: const EdgeInsets.symmetric(horizontal: 28, vertical: 48),
              child: Text(
                s.watchAppsConnectToLoad,
                textAlign: TextAlign.center,
                style: const TextStyle(
                  color: IosColors.secondaryLabel,
                  fontSize: 15,
                ),
              ),
            )
          else if (catalog != null && !hasAnyApps && !isHydrating)
            Padding(
              padding: const EdgeInsets.symmetric(horizontal: 28, vertical: 48),
              child: Column(
                children: [
                  Text(
                    s.watchAppsEmptyList,
                    textAlign: TextAlign.center,
                    style: const TextStyle(
                      color: IosColors.secondaryLabel,
                      fontSize: 15,
                    ),
                  ),
                  if (connected) ...[
                    const SizedBox(height: 16),
                    CupertinoButton.filled(
                      onPressed: canRefresh ? () => _triggerRefresh() : null,
                      child: Text(s.watchAppsRefreshButton),
                    ),
                  ],
                ],
              ),
            )
          else if (hasAnyApps &&
              userApps.isEmpty &&
              builtInApps.isEmpty &&
              availableSystemApps.isEmpty)
            Padding(
              padding: const EdgeInsets.symmetric(horizontal: 28, vertical: 48),
              child: Text(
                s.watchAppsNoMatches,
                textAlign: TextAlign.center,
                style: const TextStyle(
                  color: IosColors.secondaryLabel,
                  fontSize: 15,
                ),
              ),
            )
          else ...[
            if (userApps.isNotEmpty)
              IosListSection(
                header: s.watchAppsUserSection,
                children: [
                  for (final app in userApps)
                    IosListTile(
                      icon: CupertinoIcons.app_fill,
                      iconBackgroundColor: app.placeholder
                          ? IosColors.systemOrange
                          : IosColors.systemBlue,
                      title: app.resolvedName(locale),
                      subtitle: app.placeholder
                          ? s.watchAppsInstallingPlaceholder
                          : (app.versionLabel ?? app.bundleId),
                      onTap: () => _openDetail(app),
                    ),
                ],
              ),
            if (builtInApps.isNotEmpty)
              IosListSection(
                header: s.watchAppsBuiltInSection,
                children: [
                  for (final app in builtInApps)
                    IosListTile(
                      icon: CupertinoIcons.cube_box_fill,
                      iconBackgroundColor: app.placeholder
                          ? IosColors.systemOrange
                          : IosColors.systemIndigo,
                      title: app.resolvedName(locale),
                      subtitle: app.placeholder
                          ? s.watchAppsInstallingPlaceholder
                          : app.versionLabel,
                      onTap: () => _openDetail(app),
                    ),
                ],
              ),
            if (availableSystemApps.isNotEmpty)
              IosListSection(
                header: s.watchAppsAvailableBuiltInSection,
                children: [
                  for (final app in availableSystemApps)
                    IosListTile(
                      icon: CupertinoIcons.cloud_download_fill,
                      iconBackgroundColor: IosColors.systemOrange,
                      title: app.resolvedName(locale),
                      subtitle: app.versionLabel,
                      showChevron: false,
                      trailing: _buildInstallTrailing(
                        context,
                        s,
                        catalog!,
                        app,
                      ),
                    ),
                ],
              ),
          ],
        ],
      ),
    );
  }

  Widget? _buildInstallTrailing(
    BuildContext context,
    AppLocalizations s,
    WatchAppCatalog catalog,
    WatchAppInfo app,
  ) {
    if (_installingBundleId == app.bundleId) {
      return const CupertinoActivityIndicator(radius: 9);
    }
    final canInstall =
        catalog.live &&
        catalog.reunionComplete &&
        catalog.availableSystemAppsObserved &&
        app.canReinstall &&
        _installingBundleId == null;
    if (!canInstall) return null;
    return CupertinoButton(
      padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 6),
      minimumSize: const Size(64, 30),
      color: IosColors.systemOrange.withValues(alpha: 0.18),
      borderRadius: BorderRadius.circular(15),
      onPressed: () => _installSystemApp(app),
      child: Text(
        s.watchAppsInstallButton,
        style: const TextStyle(
          color: IosColors.systemOrange,
          fontSize: 14,
          fontWeight: FontWeight.w600,
        ),
      ),
    );
  }
}

class _WatchAppDetailScreen extends StatefulWidget {
  final String bundleId;
  final WatchAppInfo initialApp;

  const _WatchAppDetailScreen({
    required this.bundleId,
    required this.initialApp,
  });

  @override
  State<_WatchAppDetailScreen> createState() => _WatchAppDetailScreenState();
}

typedef _WatchAppDetailSlice = ({
  WatchAppCatalog? catalog,
  WatchAppPreferencesSnapshot? appPrefs,
  WatchFeatures features,
  bool connected,
});

class _WatchAppDetailScreenState extends State<_WatchAppDetailScreen> {
  StreamSubscription<Map<String, dynamic>>? _opSub;
  WatchConnectionProvider? _connectionProvider;
  WatchProvider? _watchProvider;
  bool _submitting = false;
  String? _pendingRequestId;
  bool _prefSubmitting = false;
  String? _prefRequestId;
  ({String pair, String epoch})? _submittedPrefSession;
  String? _statusMessage;
  bool _statusIsError = false;

  @override
  void initState() {
    super.initState();
    _watchProvider = context.read<WatchProvider>();
    _connectionProvider = context.read<WatchConnectionProvider>();
    _connectionProvider!.addListener(_handleSessionStateChanged);
    _watchProvider!.addListener(_handleSessionStateChanged);
    _opSub = _watchProvider!.operationStatusStream.listen(
      _handleOperationStatus,
    );
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!mounted) return;
      final provider = context.read<WatchProvider>();
      if (provider.features.appLayout) {
        unawaited(provider.getWatchAppPreferences());
      }
    });
  }

  bool _isActivePrefSession(
    WatchProvider provider,
    ({String pair, String epoch})? expected,
  ) {
    if (!provider.device.isConnected) return false;
    final snap = provider.watchAppPrefsSnapshot;
    if (snap == null || !snap.live) return false;
    if (expected == null) return true;
    final current = provider.activeWatchAppPrefsSession;
    if (current != expected) return false;
    return snap.pair == expected.pair && snap.epoch == expected.epoch;
  }

  void _handleSessionStateChanged() {
    if (!mounted) return;
    final provider = _watchProvider;
    final connected =
        (_connectionProvider?.state.connected ?? false) &&
        (provider?.device.isConnected ?? false);
    final catalog = provider?.watchAppCatalog;
    final catalogLive = connected && catalog != null && catalog.live;
    final clearUninstall =
        !catalogLive && (_submitting || _pendingRequestId != null);
    final prefsValid =
        connected &&
        provider != null &&
        _isActivePrefSession(provider, _submittedPrefSession);
    final clearPrefs =
        !prefsValid && (_prefSubmitting || _prefRequestId != null);
    if (clearUninstall || clearPrefs) {
      setState(() {
        if (clearUninstall) {
          _submitting = false;
          _pendingRequestId = null;
        }
        if (clearPrefs) {
          _prefSubmitting = false;
          _prefRequestId = null;
          _submittedPrefSession = null;
        }
        _statusMessage = null;
        _statusIsError = false;
      });
    }
  }

  void _handleOperationStatus(Map<String, dynamic> event) {
    if (!mounted) return;
    final reqId = event['requestId'];
    final status = event['status'];
    if (reqId is! String || status is! String) return;
    final s = Strings.of(context);
    if (_prefRequestId != null && reqId == _prefRequestId) {
      switch (status) {
        case 'HAL_ACCEPTED':
        case 'IDS_QUEUED':
          setState(() {
            _statusMessage = s.appPrefsStatusQueued;
            _statusIsError = false;
          });
        case 'APP_ACK_RECEIVED':
        case 'APP_RESPONSE_RECEIVED':
          setState(() {
            _prefRequestId = null;
            _prefSubmitting = false;
            _submittedPrefSession = null;
            _statusMessage = s.appPrefsStatusConfirmed;
            _statusIsError = false;
          });
          unawaited(
            context.read<WatchProvider>().getWatchAppPreferences(force: true),
          );
        case 'REJECTED':
          setState(() {
            _prefRequestId = null;
            _prefSubmitting = false;
            _submittedPrefSession = null;
            _statusMessage = s.appPrefsStatusRejected;
            _statusIsError = true;
          });
        case 'FAILED':
        case 'EXPIRED':
        case 'UNKNOWN':
          setState(() {
            _prefRequestId = null;
            _prefSubmitting = false;
            _submittedPrefSession = null;
            _statusMessage = s.appPrefsStatusFailed;
            _statusIsError = true;
          });
      }
      return;
    }
    if (_pendingRequestId == null || reqId != _pendingRequestId) return;
    switch (status) {
      case 'HAL_ACCEPTED':
      case 'IDS_QUEUED':
      case 'APP_ACK_RECEIVED':
        setState(() {
          _statusMessage = s.watchAppsStatusQueued;
          _statusIsError = false;
        });
      case 'APP_RESPONSE_RECEIVED':
        setState(() {
          _pendingRequestId = null;
          _submitting = false;
          _statusMessage = s.watchAppsStatusConfirmed;
          _statusIsError = false;
        });
        unawaited(context.read<WatchProvider>().getWatchApps(force: true));
      case 'REJECTED':
        setState(() {
          _pendingRequestId = null;
          _submitting = false;
          _statusMessage = s.watchAppsStatusRejected;
          _statusIsError = true;
        });
      case 'FAILED':
      case 'EXPIRED':
        setState(() {
          _pendingRequestId = null;
          _submitting = false;
          _statusMessage = s.watchAppsStatusFailed;
          _statusIsError = true;
        });
    }
  }

  Future<void> _submitPrefDelta(String? payloadJson) async {
    if (_prefSubmitting || payloadJson == null) return;
    final s = Strings.of(context);
    final provider = context.read<WatchProvider>();
    final snap = provider.watchAppPrefsSnapshot;
    final submittedSession = provider.activeWatchAppPrefsSession;
    if ((_connectionProvider?.state.connected != true) ||
        snap == null ||
        !snap.live ||
        !snap.canEdit ||
        submittedSession == null ||
        !_isActivePrefSession(provider, submittedSession)) {
      return;
    }
    setState(() {
      _prefSubmitting = true;
      _prefRequestId = null;
      _submittedPrefSession = submittedSession;
      _statusMessage = null;
      _statusIsError = false;
    });
    final receipt = await provider.updateWatchAppPreferences(payloadJson);
    if (!mounted) return;
    if ((_connectionProvider?.state.connected != true) ||
        !_isActivePrefSession(provider, submittedSession)) {
      setState(() {
        _prefSubmitting = false;
        _prefRequestId = null;
        _submittedPrefSession = null;
        _statusMessage = null;
        _statusIsError = false;
      });
      return;
    }
    if (receipt.status == 'QUEUED' && receipt.requestId != null) {
      setState(() {
        _prefRequestId = receipt.requestId;
        _statusMessage = s.appPrefsStatusQueued;
        _statusIsError = false;
      });
      return;
    }
    setState(() {
      _prefSubmitting = false;
      _prefRequestId = null;
      _submittedPrefSession = null;
      _statusIsError = true;
      _statusMessage = receipt.status == 'REJECTED'
          ? s.appPrefsStatusRejected
          : s.appPrefsStatusUnavailable;
    });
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
    final sentinelDefault = -999;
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
    if (_submitting) return;
    final s = Strings.of(context);
    final confirmed = await showCupertinoDialog<bool>(
      context: context,
      builder: (dialogContext) => CupertinoAlertDialog(
        title: Text(s.watchAppsUninstallConfirmTitle(appName)),
        content: Text(s.watchAppsUninstallConfirmMessage(appName)),
        actions: [
          CupertinoDialogAction(
            onPressed: () => Navigator.of(dialogContext).pop(false),
            child: Text(s.cancel),
          ),
          CupertinoDialogAction(
            isDestructiveAction: true,
            onPressed: () => Navigator.of(dialogContext).pop(true),
            child: Text(s.watchAppsUninstallConfirmAction),
          ),
        ],
      ),
    );
    if (confirmed != true || !mounted) return;
    setState(() {
      _submitting = true;
      _statusMessage = null;
      _statusIsError = false;
    });
    final receipt = await context.read<WatchProvider>().uninstallWatchApp(
      app.bundleId,
    );
    if (!mounted) return;
    final connected = context.read<WatchConnectionProvider>().state.connected;
    final liveCatalog = context.read<WatchProvider>().watchAppCatalog;
    if (!connected || liveCatalog == null || !liveCatalog.live) {
      setState(() {
        _submitting = false;
        _pendingRequestId = null;
        _statusMessage = null;
        _statusIsError = false;
      });
      return;
    }
    if (receipt.status == 'QUEUED' && receipt.requestId != null) {
      setState(() {
        _pendingRequestId = receipt.requestId;
        _statusMessage = s.watchAppsStatusQueued;
        _statusIsError = false;
      });
      return;
    }
    setState(() {
      _submitting = false;
      _pendingRequestId = null;
      _statusIsError = true;
      _statusMessage = receipt.status == 'REJECTED'
          ? s.watchAppsStatusRejected
          : s.watchAppsStatusUnavailable;
    });
  }

  @override
  void dispose() {
    _connectionProvider?.removeListener(_handleSessionStateChanged);
    _watchProvider?.removeListener(_handleSessionStateChanged);
    unawaited(_opSub?.cancel());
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
        !_submitting;
    final canEditPrefs =
        detail.features.appLayout &&
        detail.connected &&
        appPrefs != null &&
        appPrefs.live &&
        appPrefs.canEdit &&
        !_prefSubmitting;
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
    final versionDisplay =
        app.shortVersion != null &&
            app.bundleVersion != null &&
            app.bundleVersion != app.shortVersion
        ? '${app.shortVersion} (${app.bundleVersion})'
        : (app.versionLabel ?? '—');
    final bottomClearance = LiquidGlassChromeScope.bottomClearanceOf(context);

    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(
        title: appName,
        previousPageTitle: s.installedAppsTitle,
      ),
      child: ListView(
        padding: EdgeInsets.only(
          top: MediaQuery.paddingOf(context).top + 66,
          bottom: bottomClearance,
        ),
        children: [
          if (_statusMessage != null)
            Padding(
              padding: const EdgeInsets.fromLTRB(
                CompanionSpacing.pageInset,
                8,
                CompanionSpacing.pageInset,
                8,
              ),
              child: Container(
                padding: const EdgeInsets.symmetric(
                  horizontal: 14,
                  vertical: 12,
                ),
                decoration: BoxDecoration(
                  color: IosColors.secondaryGroupedBackground,
                  borderRadius: BorderRadius.circular(18),
                  border: Border.all(
                    color: IosColors.cardSpecularBorder,
                    width: 0.5,
                  ),
                ),
                child: Row(
                  children: [
                    if (_pendingRequestId != null || _prefRequestId != null)
                      const CupertinoActivityIndicator(radius: 8)
                    else
                      Icon(
                        _statusIsError
                            ? CupertinoIcons.exclamationmark_triangle_fill
                            : CupertinoIcons.checkmark_circle_fill,
                        size: 18,
                        color: _statusIsError
                            ? IosColors.systemRed
                            : IosColors.systemGreen,
                      ),
                    const SizedBox(width: 10),
                    Expanded(
                      child: Text(
                        _statusMessage!,
                        style: const TextStyle(
                          color: IosColors.secondaryLabel,
                          fontSize: 13.5,
                        ),
                      ),
                    ),
                  ],
                ),
              ),
            ),
          IosListSection(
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
          ),
          if (detail.features.appLayout && stillInstalled) ...[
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
                          _pickReturnToClockOverride(
                            rtaEntry?.customTimeoutSeconds,
                          ),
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
                                WatchAppPreferencesSnapshot
                                    .encodeReturnToAppDelta(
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
                              WatchAppPreferencesSnapshot
                                  .encodeBacklightPrivacyAppDelta(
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
                              WatchAppPreferencesSnapshot
                                  .encodeBacklightPrivacyAppDelta(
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
                              WatchAppPreferencesSnapshot
                                  .encodeBacklightPrivacyAppDelta(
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
                              WatchAppPreferencesSnapshot
                                  .encodeBacklightPrivacyAppDelta(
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
                              WatchAppPreferencesSnapshot
                                  .encodeLiveActivitiesAppDelta(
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
                              WatchAppPreferencesSnapshot
                                  .encodeLiveActivitiesAppDelta(
                                    bundleId: widget.bundleId,
                                    resetToDefault: true,
                                  ),
                            ),
                          )
                        : null,
                  ),
              ],
            ),
          ],
          if (stillInstalled &&
              catalog != null &&
              catalog.live &&
              catalog.removabilityObserved &&
              app.canUninstall)
            IosListSection(
              children: [
                IosListTile(
                  title: s.watchAppsUninstallButton,
                  isDestructive: true,
                  showChevron: false,
                  enabled: canUninstall,
                  trailing: _submitting
                      ? const CupertinoActivityIndicator(radius: 9)
                      : null,
                  onTap: canUninstall
                      ? () => _confirmAndUninstall(app, appName)
                      : null,
                ),
              ],
            )
          else if (stillInstalled)
            Padding(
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
            ),
        ],
      ),
    );
  }
}
