import 'dart:async';
import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../models/watch_app_catalog.dart';
import '../../providers/watch_connection_provider.dart';
import '../../providers/watch_provider.dart';
import '../../theme/companion_spacing.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_filled_button.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_subpage_scaffold.dart';
import '../../widgets/watch_operation_tracker.dart';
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

typedef _InstalledAppsConnectionSlice = ({
  bool connected,
  bool appInstaller,
  bool watchConnectivity,
  int profilesCount,
  int wcPendingCount,
  int wcBindingCount,
});

class InstalledAppsScreen extends StatefulWidget {
  final String? previousPageTitle;

  const InstalledAppsScreen({super.key, this.previousPageTitle});

  @override
  State<InstalledAppsScreen> createState() => _InstalledAppsScreenState();
}

class _InstalledAppsScreenState extends State<InstalledAppsScreen> {
  final TextEditingController _searchController = TextEditingController();
  late final WatchOperationTracker _refreshTracker;
  late final WatchOperationTracker _installTracker;
  WatchConnectionProvider? _connectionProvider;
  String _query = '';
  String? _installingBundleId;
  bool _installBannerPrimary = false;

  @override
  void initState() {
    super.initState();
    final provider = context.read<WatchProvider>();
    _connectionProvider = context.read<WatchConnectionProvider>();
    _refreshTracker = WatchOperationTracker(
      stream: provider.operationStatusStream,
      completeOnAppAck: false,
      handleUnknownAsFailure: false,
      onConfirmed: () {
        if (mounted) {
          unawaited(context.read<WatchProvider>().getWatchApps(force: true));
        }
      },
    )..addListener(_onRefreshTrackerChanged);
    _installTracker = WatchOperationTracker(
      stream: provider.operationStatusStream,
      completeOnAppAck: false,
      handleUnknownAsFailure: false,
      onConfirmed: () {
        if (mounted) {
          unawaited(context.read<WatchProvider>().getWatchApps(force: true));
        }
      },
    )..addListener(_onInstallTrackerChanged);
    _connectionProvider!.addListener(_handleConnectionChanged);
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!mounted) return;
      unawaited(_initialLoad());
    });
  }

  void _onRefreshTrackerChanged() {
    if (mounted) setState(() {});
  }

  void _onInstallTrackerChanged() {
    if (!_installTracker.isBusy && _installingBundleId != null) {
      _installingBundleId = null;
    }
    if (mounted) setState(() {});
  }

  void _handleConnectionChanged() {
    if (!mounted) return;
    final connected = _connectionProvider?.state.connected ?? false;
    if (!connected) {
      _refreshTracker.reset(clearStatus: false);
      _installTracker.reset(clearStatus: false);
      if (_installingBundleId != null) {
        setState(() => _installingBundleId = null);
      }
    }
  }

  Future<void> _initialLoad() async {
    final provider = context.read<WatchProvider>();
    final wasConnected = context
        .read<WatchConnectionProvider>()
        .state
        .connected;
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

  Future<void> _triggerRefresh({bool silentReceipt = false}) async {
    if (_refreshTracker.isBusy) return;
    final provider = context.read<WatchProvider>();
    if (!silentReceipt) {
      _installBannerPrimary = false;
    }
    _refreshTracker.beginSubmit(silent: silentReceipt);
    final receipt = await provider.refreshWatchApps();
    if (!mounted) return;
    if (!context.read<WatchConnectionProvider>().state.connected) {
      _refreshTracker.reset(clearStatus: true);
      return;
    }
    _refreshTracker.attachReceipt((
      status: receipt.status,
      requestId: receipt.requestId,
    ));
    if (receipt.status == 'QUEUED' && receipt.requestId != null) {
      await provider.getWatchApps(force: true);
    }
  }

  Future<void> _installSystemApp(WatchAppInfo app) async {
    if (_installingBundleId != null || _installTracker.isBusy) return;
    final provider = context.read<WatchProvider>();
    setState(() {
      _installingBundleId = app.bundleId;
      _installBannerPrimary = true;
    });
    _installTracker.beginSubmit();
    final receipt = await provider.installSystemWatchApp(app.bundleId);
    if (!mounted) return;
    if (!context.read<WatchConnectionProvider>().state.connected) {
      _installingBundleId = null;
      _installTracker.reset(clearStatus: true);
      return;
    }
    _installTracker.attachReceipt((
      status: receipt.status,
      requestId: receipt.requestId,
    ));
    if (!_installTracker.isBusy && _installingBundleId != null) {
      setState(() => _installingBundleId = null);
    }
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
    _refreshTracker.removeListener(_onRefreshTrackerChanged);
    _installTracker.removeListener(_onInstallTrackerChanged);
    _refreshTracker.dispose();
    _installTracker.dispose();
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
    required WatchOperationTracker? activeBannerTracker,
    required String? statusMessage,
  }) {
    return [
      if (statusMessage != null && activeBannerTracker != null)
        WatchStatusBanner.feedback(
          text: statusMessage,
          isError: activeBannerTracker.isError,
          pending: activeBannerTracker.isPending,
        ),
      if (!connected && catalog != null)
        WatchStatusBanner.offline(text: s.watchAppsOfflineBanner),
      if (isHydrating)
        WatchStatusBanner.feedback(
          text: s.watchAppsHydratingBanner,
          isError: false,
          pending: true,
        ),
      if (catalog?.lastError != null && statusMessage == null)
        WatchStatusBanner.feedback(
          text: s.watchAppsStatusFailedCode('${catalog!.lastError!.code}'),
          isError: true,
        ),
    ];
  }

  List<Widget> _buildEcosystemShortcuts(
    BuildContext context,
    AppLocalizations s,
    _InstalledAppsConnectionSlice conn,
  ) {
    return [
      if (conn.appInstaller)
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
              trailingText: conn.profilesCount > 0
                  ? '${conn.profilesCount}'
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
      if (conn.watchConnectivity)
        IosListSection(
          header: s.watchConnectivitySectionHeader,
          children: [
            IosListTile(
              key: const ValueKey('installed_apps_open_watch_connectivity'),
              icon: CupertinoIcons.antenna_radiowaves_left_right,
              iconBackgroundColor: IosColors.systemTeal,
              title: s.watchConnectivityTitle,
              trailingText: conn.wcPendingCount > 0
                  ? '${conn.wcPendingCount}'
                  : (conn.wcBindingCount > 0 ? '${conn.wcBindingCount}' : null),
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
                IosFilledButton(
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
    final conn = context
        .select<WatchConnectionProvider, _InstalledAppsConnectionSlice>(
          (c) => (
            connected: c.state.connected,
            appInstaller: c.state.features.appInstaller,
            watchConnectivity: c.state.features.watchConnectivity,
            profilesCount: c.state.watchProfiles.count,
            wcPendingCount: c.state.watchConnectivity.pendingApprovalCount,
            wcBindingCount: c.state.watchConnectivity.bindingCount,
          ),
        );
    final slice = context.select<WatchProvider, _WatchAppsSlice>(
      (p) => (
        catalog: p.watchAppCatalog,
        loading: p.watchAppsLoading,
        metadata: p.watchAppsMetadata,
      ),
    );

    final catalog = slice.catalog;
    final connected = conn.connected;
    final refreshing = _refreshTracker.isBusy;
    final isHydrating =
        connected &&
        (slice.loading ||
            catalog == null ||
            !catalog.live ||
            !catalog.complete ||
            (refreshing && !catalog.removabilityObserved));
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

    final messages = WatchOperationMessages(
      queued: s.watchAppsStatusQueued,
      confirmed: s.watchAppsStatusConfirmed,
      rejected: s.watchAppsStatusRejected,
      failed: s.watchAppsStatusFailed,
      unavailable: s.watchAppsStatusUnavailable,
    );
    final primaryTracker = _installBannerPrimary
        ? (_installTracker.showBanner
              ? _installTracker
              : (_refreshTracker.showBanner ? _refreshTracker : null))
        : (_refreshTracker.showBanner
              ? _refreshTracker
              : (_installTracker.showBanner ? _installTracker : null));
    final statusMessage = primaryTracker != null
        ? messages.textFor(primaryTracker.phase)
        : null;

    final canRefresh = connected && !refreshing;

    return IosSubpageScaffold(
      title: s.installedAppsTitle,
      previousPageTitle: widget.previousPageTitle ?? s.myWatch,
      trailing: refreshing || slice.loading
          ? const CupertinoActivityIndicator()
          : CupertinoButton(
              padding: EdgeInsets.zero,
              minimumSize: const Size.square(44),
              onPressed: canRefresh ? () => _triggerRefresh() : null,
              child: Icon(
                CupertinoIcons.refresh,
                color: canRefresh
                    ? IosColors.systemOrange
                    : IosColors.systemGray2,
              ),
            ),
      children: [
        if (hasAnyApps) _buildSearchField(s),
        ..._buildStatusBanners(
          s,
          connected: connected,
          catalog: catalog,
          isHydrating: isHydrating,
          activeBannerTracker: primaryTracker,
          statusMessage: statusMessage,
        ),
        if (normalizedQuery.isEmpty)
          ..._buildEcosystemShortcuts(context, s, conn),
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
      padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 8),
      minimumSize: const Size(64, 44),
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
