import 'dart:async';
import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../models/watch_app_catalog.dart';
import '../../models/watch_connection_state.dart';
import '../../providers/watch_connection_provider.dart';
import '../../providers/watch_provider.dart';
import '../../theme/companion_spacing.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_nav_bar.dart';
import '../../widgets/liquid_glass/liquid_glass_tab_bar.dart';
import 'provisioning_profiles_screen.dart';
import 'watch_app_detail_screen.dart';
import 'watch_app_installer_screen.dart';
import 'watch_app_ui_helpers.dart';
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
            WatchAppDetailScreen(bundleId: app.bundleId, initialApp: app),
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

  Widget _buildSearchField(AppLocalizations s) {
    return Padding(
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
          prefixInsets: const EdgeInsetsDirectional.fromSTEB(14, 0, 6, 0),
          suffixInsets: const EdgeInsetsDirectional.fromSTEB(0, 0, 12, 0),
          itemColor: IosColors.secondaryLabel,
          itemSize: 18,
        ),
      ),
    );
  }

  List<Widget> _buildStatusBanners(
    AppLocalizations s, {
    required bool connected,
    required WatchAppCatalog? catalog,
    required bool isHydrating,
  }) {
    return [
      if (_statusMessage != null)
        WatchStatusBanner(
          icon: _statusIsError
              ? CupertinoIcons.exclamationmark_triangle_fill
              : CupertinoIcons.checkmark_circle_fill,
          tint: _statusIsError ? IosColors.systemRed : IosColors.systemGreen,
          text: _statusMessage!,
          leading: _hasVisiblePendingRequest
              ? const CupertinoActivityIndicator(radius: 8)
              : null,
        ),
      if (!connected && catalog != null)
        WatchStatusBanner(
          icon: CupertinoIcons.wifi_slash,
          tint: IosColors.systemOrange,
          text: s.watchAppsOfflineBanner,
        ),
      if (isHydrating)
        WatchStatusBanner(
          icon: CupertinoIcons.arrow_2_circlepath,
          tint: IosColors.systemBlue,
          text: s.watchAppsHydratingBanner,
          leading: const CupertinoActivityIndicator(radius: 8),
        ),
      if (catalog?.lastError != null && _statusMessage == null)
        WatchStatusBanner(
          icon: CupertinoIcons.exclamationmark_triangle_fill,
          tint: IosColors.systemRed,
          text: s.watchAppsStatusFailedCode('${catalog!.lastError!.code}'),
        ),
    ];
  }

  List<Widget> _buildEcosystemShortcuts(
    BuildContext context,
    AppLocalizations s,
    WatchConnectionState connection,
  ) {
    return [
      if (connection.features.appInstaller)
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
      if (connection.features.watchConnectivity)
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
    ];
  }

  List<Widget> _buildAppSections(
    BuildContext context,
    AppLocalizations s,
    Locale locale, {
    required bool connected,
    required bool canRefresh,
    required bool isHydrating,
    required bool hasAnyApps,
    required WatchAppCatalog? catalog,
    required List<WatchAppInfo> userApps,
    required List<WatchAppInfo> builtInApps,
    required List<WatchAppInfo> availableSystemApps,
  }) {
    if (!connected && catalog == null) {
      return [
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
        ),
      ];
    }
    if (catalog != null && !hasAnyApps && !isHydrating) {
      return [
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
        ),
      ];
    }
    if (hasAnyApps &&
        userApps.isEmpty &&
        builtInApps.isEmpty &&
        availableSystemApps.isEmpty) {
      return [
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
        ),
      ];
    }
    return [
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
                trailing: _buildInstallTrailing(context, s, catalog!, app),
              ),
          ],
        ),
    ];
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
          if (hasAnyApps) _buildSearchField(s),
          ..._buildStatusBanners(
            s,
            connected: connected,
            catalog: catalog,
            isHydrating: isHydrating,
          ),
          if (normalizedQuery.isEmpty)
            ..._buildEcosystemShortcuts(context, s, connection),
          ..._buildAppSections(
            context,
            s,
            locale,
            connected: connected,
            canRefresh: canRefresh,
            isHydrating: isHydrating,
            hasAnyApps: hasAnyApps,
            catalog: catalog,
            userApps: userApps,
            builtInApps: builtInApps,
            availableSystemApps: availableSystemApps,
          ),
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
