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

class _WatchAppDetailScreenState extends State<_WatchAppDetailScreen> {
  StreamSubscription<Map<String, dynamic>>? _opSub;
  WatchConnectionProvider? _connectionProvider;
  WatchProvider? _watchProvider;
  bool _submitting = false;
  String? _pendingRequestId;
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
  }

  void _handleSessionStateChanged() {
    if (!mounted) return;
    final connected = _connectionProvider?.state.connected ?? false;
    final catalog = _watchProvider?.watchAppCatalog;
    final live = connected && catalog != null && catalog.live;
    if (!live && (_submitting || _pendingRequestId != null)) {
      setState(() {
        _submitting = false;
        _pendingRequestId = null;
        _statusMessage = null;
        _statusIsError = false;
      });
    }
  }

  void _handleOperationStatus(Map<String, dynamic> event) {
    if (!mounted || _pendingRequestId == null) return;
    if (event['requestId'] != _pendingRequestId) return;
    final status = event['status'];
    if (status is! String) return;
    final s = Strings.of(context);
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
    final catalog = context.select<WatchProvider, WatchAppCatalog?>(
      (p) => p.watchAppCatalog,
    );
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
                    if (_pendingRequestId != null)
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
