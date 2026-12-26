import 'dart:async';
import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../models/watch_app_catalog.dart';
import '../../models/watch_device.dart';
import '../../models/watch_features.dart';
import '../../models/watch_storage.dart';
import '../../models/watch_telemetry.dart';
import '../../providers/watch_provider.dart';
import '../../theme/companion_spacing.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_nav_bar.dart';
import '../../widgets/liquid_glass/liquid_glass_tab_bar.dart';
import '../../widgets/watch_telemetry_panel.dart';
import 'storage_breakdown_card.dart';
import 'watch_app_storage_detail_screen.dart';
import 'watch_app_ui_helpers.dart';

typedef _StorageScreenSlice = ({
  WatchDevice device,
  WatchFeatures features,
  WatchStorageSnapshot? snapshot,
  WatchStorageMetadata metadata,
  bool loading,
  WatchAppCatalog? appCatalog,
});

class StorageScreen extends StatefulWidget {
  final String? previousPageTitle;

  const StorageScreen({super.key, this.previousPageTitle});

  @override
  State<StorageScreen> createState() => _StorageScreenState();
}

class _StorageScreenState extends State<StorageScreen> {
  StreamSubscription<Map<String, dynamic>>? _opSub;
  WatchProvider? _watchProvider;
  bool _wasConnected = false;
  bool _initialLoadTriggered = false;
  bool _initialLoadInFlight = false;
  bool _refreshing = false;
  String? _refreshRequestId;
  bool _refreshSilentReceipt = false;
  String? _statusMessage;
  bool _statusIsError = false;

  bool get _hasVisiblePendingRefresh =>
      (_refreshRequestId != null || _refreshing) && !_refreshSilentReceipt;

  @override
  void initState() {
    super.initState();
    final provider = context.read<WatchProvider>();
    _watchProvider = provider;
    _wasConnected = provider.device.isConnected;
    provider.addListener(_handleProviderChanged);
    _opSub = provider.operationStatusStream.listen(_handleOperationStatus);
    if (provider.features.appStorage) {
      _initialLoadTriggered = true;
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (!mounted) return;
        unawaited(_initialLoad());
      });
    }
  }

  void _handleProviderChanged() {
    if (!mounted) return;
    final provider = _watchProvider;
    if (provider == null) return;
    final connected = provider.device.isConnected;
    final dropped = _wasConnected && !connected;
    final reconnected = !_wasConnected && connected;
    _wasConnected = connected;

    if (!_initialLoadTriggered && provider.features.appStorage) {
      _initialLoadTriggered = true;
      scheduleMicrotask(() {
        if (!mounted) return;
        unawaited(_initialLoad());
      });
    } else if (reconnected &&
        provider.features.appStorage &&
        !_initialLoadInFlight &&
        !_refreshing &&
        !provider.watchStorageMetadata.observed &&
        provider.watchStorageSnapshot?.live != true) {
      scheduleMicrotask(() {
        if (!mounted) return;
        final current = _watchProvider;
        if (current == null ||
            !current.device.isConnected ||
            !current.features.appStorage ||
            _initialLoadInFlight ||
            _refreshing ||
            current.watchStorageMetadata.observed ||
            current.watchStorageSnapshot?.live == true) {
          return;
        }
        unawaited(_triggerRefresh(silentReceipt: true));
      });
    }

    if (!connected || !provider.features.appStorage) {
      final hadPending =
          _refreshing || _refreshRequestId != null || _refreshSilentReceipt;
      if (dropped || hadPending) {
        final hadVisiblePending = _hasVisiblePendingRefresh;
        if (hadPending) {
          setState(() {
            _refreshing = false;
            _refreshRequestId = null;
            _refreshSilentReceipt = false;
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
    final provider = _watchProvider;
    if (provider == null || !provider.features.appStorage) return;
    if (_initialLoadInFlight) return;
    _initialLoadInFlight = true;
    try {
      final wasConnected = provider.device.isConnected;
      await provider.getWatchStorage();
      if (!mounted || !provider.features.appStorage) return;
      final connected = provider.device.isConnected;
      if (connected &&
          !provider.watchStorageMetadata.observed &&
          provider.watchStorageSnapshot?.live != true) {
        await _triggerRefresh(silentReceipt: true);
      } else if (!wasConnected &&
          connected &&
          provider.watchStorageMetadata.observed &&
          provider.watchStorageSnapshot?.live != true) {
        await provider.getWatchStorage();
      }
    } finally {
      _initialLoadInFlight = false;
    }
  }

  void _handleOperationStatus(Map<String, dynamic> event) {
    if (!mounted || _refreshRequestId == null) return;
    if (event['requestId'] != _refreshRequestId) return;
    final status = event['status'];
    if (status is! String) return;
    final s = Strings.of(context);
    final silent = _refreshSilentReceipt;

    switch (status) {
      case 'HAL_ACCEPTED':
      case 'IDS_QUEUED':
      case 'APP_ACK_RECEIVED':
        if (!silent) {
          setState(() {
            _statusMessage = s.watchStorageStatusQueued;
            _statusIsError = false;
          });
        }
      case 'APP_RESPONSE_RECEIVED':
        setState(() {
          _refreshRequestId = null;
          _refreshing = false;
          _refreshSilentReceipt = false;
          if (!silent) {
            _statusMessage = s.watchStorageStatusConfirmed;
            _statusIsError = false;
          }
        });
        unawaited(context.read<WatchProvider>().getWatchStorage(force: true));
      case 'REJECTED':
        setState(() {
          _refreshRequestId = null;
          _refreshing = false;
          _refreshSilentReceipt = false;
          if (!silent) {
            _statusMessage = s.watchStorageStatusRejected;
            _statusIsError = true;
          }
        });
      case 'FAILED':
      case 'EXPIRED':
        setState(() {
          _refreshRequestId = null;
          _refreshing = false;
          _refreshSilentReceipt = false;
          if (!silent) {
            _statusMessage = s.watchStorageStatusFailed;
            _statusIsError = true;
          }
        });
    }
  }

  Future<void> _triggerRefresh({bool silentReceipt = false}) async {
    if (_refreshing) return;
    final provider = _watchProvider;
    if (provider == null || !provider.features.appStorage) return;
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
    if (!silentReceipt && provider.features.telemetry) {
      unawaited(provider.refreshDeviceInfo());
    }
    final receipt = await provider.refreshWatchStorage();
    if (!mounted) return;
    if (!provider.device.isConnected || !provider.features.appStorage) {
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
          _statusMessage = s.watchStorageStatusQueued;
          _statusIsError = false;
        }
      });
      return;
    }
    setState(() {
      _refreshing = false;
      _refreshRequestId = null;
      _refreshSilentReceipt = false;
      if (!silentReceipt) {
        _statusIsError = true;
        _statusMessage = receipt.status == 'REJECTED'
            ? s.watchStorageStatusRejected
            : s.watchStorageStatusUnavailable;
      }
    });
  }

  @override
  void dispose() {
    _watchProvider?.removeListener(_handleProviderChanged);
    unawaited(_opSub?.cancel());
    super.dispose();
  }

  String _resolveAppDisplayName(
    WatchStorageAppEntry app,
    WatchAppCatalog? catalog,
    Locale locale,
  ) {
    final installed = catalog?.findInstalled(app.bundleId);
    if (installed != null) {
      return installed.resolvedName(locale);
    }
    return app.name.isNotEmpty ? app.name : app.bundleId;
  }

  String _resolveBundleLabel(
    String bundleId,
    WatchStorageSnapshot snapshot,
    WatchAppCatalog? catalog,
    Locale locale,
  ) {
    final installed = catalog?.findInstalled(bundleId);
    if (installed != null) return installed.resolvedName(locale);
    final entry = snapshot.findApp(bundleId);
    if (entry != null && entry.name.isNotEmpty) return entry.name;
    return bundleId;
  }

  List<WatchStorageAppEntry> _sortedApps(WatchStorageSnapshot snapshot) {
    final sorted = snapshot.apps.toList(growable: false);
    sorted.sort((a, b) {
      final cmp = b.totalBytes.compareTo(a.totalBytes);
      return cmp != 0 ? cmp : a.bundleId.compareTo(b.bundleId);
    });
    return sorted;
  }

  void _openAppDetail(WatchStorageAppEntry app) {
    Navigator.of(context).push(
      CupertinoPageRoute<void>(
        builder: (_) =>
            WatchAppStorageDetailScreen(bundleId: app.bundleId, initialApp: app),
      ),
    );
  }

  List<Widget> _buildTelemetryFallback({
    required AppLocalizations s,
    required WatchDevice watch,
    required Future<String> Function() refreshDeviceInfo,
  }) {
    final data = watch.telemetry;
    return [
      Padding(
        padding: const EdgeInsets.fromLTRB(
          CompanionSpacing.pageInset,
          4,
          CompanionSpacing.pageInset,
          12,
        ),
        child: WatchTelemetryPanel(
          telemetry: data,
          connected: watch.isConnected,
          refresh: refreshDeviceInfo,
        ),
      ),
      IosListSection(
        header: s.watchStorage,
        children: [
          IosListTile(
            title: s.available,
            trailingText: WatchTelemetry.formatBytes(
              data.availableStorageBytes,
            ),
            showChevron: false,
          ),
          IosListTile(
            title: s.reclaimable,
            trailingText: WatchTelemetry.formatBytes(data.purgeableSpaceBytes),
            showChevron: false,
          ),
          IosListTile(
            title: s.purgeableData,
            trailingText: WatchTelemetry.formatBytes(
              data.userDeletableSpaceBytes,
            ),
            showChevron: false,
          ),
        ],
      ),
      IosListSection(
        header: s.watchContent,
        children: [
          IosListTile(
            title: s.userApps,
            trailingText: data.numberOfApps?.toString() ?? '—',
            showChevron: false,
          ),
          IosListTile(
            title: s.songs,
            trailingText: data.numberOfSongs?.toString() ?? '—',
            showChevron: false,
          ),
          IosListTile(
            title: s.photos,
            trailingText: data.numberOfPhotos?.toString() ?? '—',
            showChevron: false,
          ),
        ],
      ),
    ];
  }

  List<Widget> _buildFallbackSections({
    required AppLocalizations s,
    required WatchDevice watch,
    required bool appStorageEnabled,
    required bool connected,
    required bool isCalculating,
    required Future<String> Function() refreshDeviceInfo,
  }) {
    return [
      if (appStorageEnabled && _statusMessage != null)
        WatchStatusBanner(
          icon: _statusIsError
              ? CupertinoIcons.exclamationmark_triangle_fill
              : CupertinoIcons.checkmark_circle_fill,
          tint: _statusIsError ? IosColors.systemRed : IosColors.systemGreen,
          text: _statusMessage!,
          leading: _hasVisiblePendingRefresh
              ? const CupertinoActivityIndicator(radius: 8)
              : null,
        ),
      if (isCalculating)
        WatchStatusBanner(
          icon: CupertinoIcons.arrow_2_circlepath,
          tint: IosColors.systemBlue,
          text: s.watchStorageCalculatingBanner,
          leading: const CupertinoActivityIndicator(radius: 8),
        )
      else if (appStorageEnabled && !connected)
        WatchStatusBanner(
          icon: CupertinoIcons.wifi_slash,
          tint: IosColors.systemOrange,
          text: s.watchStorageConnectToLoad,
        ),
      ..._buildTelemetryFallback(
        s: s,
        watch: watch,
        refreshDeviceInfo: refreshDeviceInfo,
      ),
    ];
  }

  List<Widget> _buildSnapshotSections({
    required AppLocalizations s,
    required Locale locale,
    required WatchDevice watch,
    required WatchStorageSnapshot snapshot,
    required WatchAppCatalog? appCatalog,
    required bool connected,
    required bool isCalculating,
  }) {
    return [
      if (_statusMessage != null)
        WatchStatusBanner(
          icon: _statusIsError
              ? CupertinoIcons.exclamationmark_triangle_fill
              : CupertinoIcons.checkmark_circle_fill,
          tint: _statusIsError ? IosColors.systemRed : IosColors.systemGreen,
          text: _statusMessage!,
          leading: _hasVisiblePendingRefresh
              ? const CupertinoActivityIndicator(radius: 8)
              : null,
        ),
      if (!connected || (!snapshot.live && !isCalculating))
        WatchStatusBanner(
          icon: CupertinoIcons.wifi_slash,
          tint: IosColors.systemOrange,
          text: s.watchStorageOfflineBanner,
        ),
      if (isCalculating)
        WatchStatusBanner(
          icon: CupertinoIcons.arrow_2_circlepath,
          tint: IosColors.systemBlue,
          text: s.watchStorageCalculatingBanner,
          leading: const CupertinoActivityIndicator(radius: 8),
        ),
      if (snapshot.lastPurgeError != null && _statusMessage == null)
        WatchStatusBanner(
          icon: CupertinoIcons.exclamationmark_triangle_fill,
          tint: IosColors.systemRed,
          text: s.watchStoragePurgeErrorBanner(
            _resolveBundleLabel(
              snapshot.lastPurgeError!.bundleId,
              snapshot,
              appCatalog,
              locale,
            ),
            '${snapshot.lastPurgeError!.code}',
          ),
        ),
      Padding(
        padding: const EdgeInsets.fromLTRB(
          CompanionSpacing.pageInset,
          6,
          CompanionSpacing.pageInset,
          10,
        ),
        child: StorageBreakdownCard(
          snapshot: snapshot,
          watchName: watch.name.isNotEmpty && watch.name != '—'
              ? watch.name
              : s.storage,
        ),
      ),
      if (snapshot.apps.isNotEmpty)
        IosListSection(
          header: s.watchStorageAppsSection,
          children: [
            for (final app in _sortedApps(snapshot))
              IosListTile(
                icon: CupertinoIcons.app_fill,
                iconBackgroundColor: app.supportsManualPurge
                    ? IosColors.systemTeal
                    : IosColors.systemBlue,
                title: _resolveAppDisplayName(app, appCatalog, locale),
                subtitle: _appSubtitle(app),
                trailingText: WatchTelemetry.formatBytes(app.totalBytes),
                onTap: () => _openAppDetail(app),
              ),
          ],
        )
      else
        Padding(
          padding: const EdgeInsets.symmetric(horizontal: 28, vertical: 28),
          child: Text(
            s.watchStorageEmptyApps,
            textAlign: TextAlign.center,
            style: const TextStyle(
              color: IosColors.secondaryLabel,
              fontSize: 14.5,
            ),
          ),
        ),
      if (watch.telemetry.observedAt != null)
        IosListSection(
          header: s.watchContent,
          children: [
            IosListTile(
              title: s.userApps,
              trailingText: watch.telemetry.numberOfApps?.toString() ?? '—',
              showChevron: false,
            ),
            IosListTile(
              title: s.songs,
              trailingText: watch.telemetry.numberOfSongs?.toString() ?? '—',
              showChevron: false,
            ),
            IosListTile(
              title: s.photos,
              trailingText: watch.telemetry.numberOfPhotos?.toString() ?? '—',
              showChevron: false,
            ),
          ],
        ),
    ];
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final locale = Localizations.localeOf(context);
    final slice = context.select<WatchProvider, _StorageScreenSlice>(
      (p) => (
        device: p.device,
        features: p.features,
        snapshot: p.watchStorageSnapshot,
        metadata: p.watchStorageMetadata,
        loading: p.watchStorageLoading,
        appCatalog: p.watchAppCatalog,
      ),
    );
    final refreshDeviceInfo = context.read<WatchProvider>().refreshDeviceInfo;
    final watch = slice.device;
    final features = slice.features;
    final snapshot = slice.snapshot;
    final connected = watch.isConnected;
    final appStorageEnabled = features.appStorage;
    final canRefresh = appStorageEnabled && connected && !_refreshing;
    final bottomClearance = LiquidGlassChromeScope.bottomClearanceOf(context);

    final isCalculating =
        appStorageEnabled && connected && (_refreshing || slice.loading);

    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(
        title: s.storage,
        previousPageTitle: widget.previousPageTitle ?? s.general,
        trailing: appStorageEnabled
            ? (_refreshing || slice.loading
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
                    ))
            : null,
      ),
      child: ListView(
        padding: EdgeInsets.only(
          top: MediaQuery.paddingOf(context).top + 66,
          bottom: bottomClearance,
        ),
        children: !appStorageEnabled || snapshot == null
            ? _buildFallbackSections(
                s: s,
                watch: watch,
                appStorageEnabled: appStorageEnabled,
                connected: connected,
                isCalculating: isCalculating,
                refreshDeviceInfo: refreshDeviceInfo,
              )
            : _buildSnapshotSections(
                s: s,
                locale: locale,
                watch: watch,
                snapshot: snapshot,
                appCatalog: slice.appCatalog,
                connected: connected,
                isCalculating: isCalculating,
              ),
      ),
    );
  }

  String? _appSubtitle(WatchStorageAppEntry app) {
    final parts = <String>[
      if (app.bundleVersion != null && app.bundleVersion!.isNotEmpty)
        app.bundleVersion!,
      if (app.vendor != null && app.vendor!.isNotEmpty) app.vendor!,
    ];
    if (parts.isEmpty) return null;
    return parts.join(' • ');
  }
}
