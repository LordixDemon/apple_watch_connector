import 'dart:async';
import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../models/watch_app_catalog.dart';
import '../../models/watch_storage.dart';
import '../../models/watch_telemetry.dart';
import '../../providers/watch_provider.dart';
import '../../theme/companion_spacing.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_subpage_scaffold.dart';
import '../../widgets/watch_operation_tracker.dart';
import '../../widgets/watch_telemetry_panel.dart';
import 'storage_breakdown_card.dart';
import 'watch_app_storage_detail_screen.dart';
import 'watch_app_ui_helpers.dart';

typedef _StorageScreenSlice = ({
  bool connected,
  String watchName,
  bool appStorageFeature,
  WatchTelemetry? fallbackTelemetry,
  bool hasTelemetryObserved,
  int? numberOfApps,
  int? numberOfSongs,
  int? numberOfPhotos,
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
  late final WatchOperationTracker _refreshTracker;
  WatchProvider? _watchProvider;
  bool _wasConnected = false;
  bool _initialLoadTriggered = false;
  bool _initialLoadInFlight = false;

  @override
  void initState() {
    super.initState();
    final provider = context.read<WatchProvider>();
    _watchProvider = provider;
    _wasConnected = provider.device.isConnected;
    _refreshTracker = WatchOperationTracker(
      stream: provider.operationStatusStream,
      completeOnAppAck: false,
      handleUnknownAsFailure: false,
      onConfirmed: () {
        if (mounted) {
          unawaited(context.read<WatchProvider>().getWatchStorage(force: true));
        }
      },
    )..addListener(_onTrackerChanged);
    provider.addListener(_handleProviderChanged);
    if (provider.features.appStorage) {
      _initialLoadTriggered = true;
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (!mounted) return;
        unawaited(_initialLoad());
      });
    }
  }

  void _onTrackerChanged() {
    if (mounted) setState(() {});
  }

  void _handleProviderChanged() {
    if (!mounted) return;
    final provider = _watchProvider;
    if (provider == null) return;
    final connected = provider.device.isConnected;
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
        !_refreshTracker.isBusy &&
        !provider.watchStorageMetadata.observed &&
        provider.watchStorageSnapshot?.live != true) {
      scheduleMicrotask(() {
        if (!mounted) return;
        final current = _watchProvider;
        if (current == null ||
            !current.device.isConnected ||
            !current.features.appStorage ||
            _initialLoadInFlight ||
            _refreshTracker.isBusy ||
            current.watchStorageMetadata.observed ||
            current.watchStorageSnapshot?.live == true) {
          return;
        }
        unawaited(_triggerRefresh(silentReceipt: true));
      });
    }

    if (!connected || !provider.features.appStorage) {
      _refreshTracker.reset(clearStatus: false);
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

  Future<void> _triggerRefresh({bool silentReceipt = false}) async {
    if (_refreshTracker.isBusy) return;
    final provider = _watchProvider;
    if (provider == null || !provider.features.appStorage) return;
    _refreshTracker.beginSubmit(silent: silentReceipt);
    if (!silentReceipt && provider.features.telemetry) {
      unawaited(provider.refreshDeviceInfo());
    }
    final receipt = await provider.refreshWatchStorage();
    if (!mounted) return;
    if (!provider.device.isConnected || !provider.features.appStorage) {
      _refreshTracker.reset(clearStatus: true);
      return;
    }
    _refreshTracker.attachReceipt((
      status: receipt.status,
      requestId: receipt.requestId,
    ));
  }

  @override
  void dispose() {
    _watchProvider?.removeListener(_handleProviderChanged);
    _refreshTracker.removeListener(_onTrackerChanged);
    _refreshTracker.dispose();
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
        builder: (_) => WatchAppStorageDetailScreen(
          bundleId: app.bundleId,
          initialApp: app,
        ),
      ),
    );
  }

  WatchOperationMessages _messages(AppLocalizations s) =>
      WatchOperationMessages(
        queued: s.watchStorageStatusQueued,
        confirmed: s.watchStorageStatusConfirmed,
        rejected: s.watchStorageStatusRejected,
        failed: s.watchStorageStatusFailed,
        unavailable: s.watchStorageStatusUnavailable,
      );

  List<Widget> _buildTelemetryFallback({
    required AppLocalizations s,
    required WatchTelemetry data,
    required bool connected,
    required Future<String> Function() refreshDeviceInfo,
  }) {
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
          connected: connected,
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
    required WatchTelemetry data,
    required bool appStorageEnabled,
    required bool connected,
    required bool isCalculating,
    required String? statusMessage,
    required Future<String> Function() refreshDeviceInfo,
  }) {
    return [
      if (appStorageEnabled && statusMessage != null)
        WatchStatusBanner.feedback(
          text: statusMessage,
          isError: _refreshTracker.isError,
          pending: _refreshTracker.isPending,
        ),
      if (isCalculating)
        WatchStatusBanner.feedback(
          text: s.watchStorageCalculatingBanner,
          isError: false,
          pending: true,
        )
      else if (appStorageEnabled && !connected)
        WatchStatusBanner.offline(text: s.watchStorageConnectToLoad),
      ..._buildTelemetryFallback(
        s: s,
        data: data,
        connected: connected,
        refreshDeviceInfo: refreshDeviceInfo,
      ),
    ];
  }

  List<Widget> _buildSnapshotSections({
    required AppLocalizations s,
    required Locale locale,
    required _StorageScreenSlice slice,
    required WatchStorageSnapshot snapshot,
    required bool isCalculating,
    required String? statusMessage,
  }) {
    return [
      if (statusMessage != null)
        WatchStatusBanner.feedback(
          text: statusMessage,
          isError: _refreshTracker.isError,
          pending: _refreshTracker.isPending,
        ),
      if (!slice.connected || (!snapshot.live && !isCalculating))
        WatchStatusBanner.offline(text: s.watchStorageOfflineBanner),
      if (isCalculating)
        WatchStatusBanner.feedback(
          text: s.watchStorageCalculatingBanner,
          isError: false,
          pending: true,
        ),
      if (snapshot.lastPurgeError != null && statusMessage == null)
        WatchStatusBanner.feedback(
          text: s.watchStoragePurgeErrorBanner(
            _resolveBundleLabel(
              snapshot.lastPurgeError!.bundleId,
              snapshot,
              slice.appCatalog,
              locale,
            ),
            '${snapshot.lastPurgeError!.code}',
          ),
          isError: true,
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
          watchName: slice.watchName.isNotEmpty && slice.watchName != '—'
              ? slice.watchName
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
                title: _resolveAppDisplayName(app, slice.appCatalog, locale),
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
      if (slice.hasTelemetryObserved)
        IosListSection(
          header: s.watchContent,
          children: [
            IosListTile(
              title: s.userApps,
              trailingText: slice.numberOfApps?.toString() ?? '—',
              showChevron: false,
            ),
            IosListTile(
              title: s.songs,
              trailingText: slice.numberOfSongs?.toString() ?? '—',
              showChevron: false,
            ),
            IosListTile(
              title: s.photos,
              trailingText: slice.numberOfPhotos?.toString() ?? '—',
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
    final slice = context.select<WatchProvider, _StorageScreenSlice>((p) {
      final hasLiveView =
          p.features.appStorage && p.watchStorageSnapshot != null;
      return (
        connected: p.device.isConnected,
        watchName: p.device.name,
        appStorageFeature: p.features.appStorage,
        fallbackTelemetry: hasLiveView ? null : p.device.telemetry,
        hasTelemetryObserved: p.device.telemetry.observedAt != null,
        numberOfApps: p.device.telemetry.numberOfApps,
        numberOfSongs: p.device.telemetry.numberOfSongs,
        numberOfPhotos: p.device.telemetry.numberOfPhotos,
        snapshot: p.watchStorageSnapshot,
        metadata: p.watchStorageMetadata,
        loading: p.watchStorageLoading,
        appCatalog: p.watchAppCatalog,
      );
    });
    final refreshDeviceInfo = context.read<WatchProvider>().refreshDeviceInfo;
    final snapshot = slice.snapshot;
    final connected = slice.connected;
    final appStorageEnabled = slice.appStorageFeature;
    final refreshing = _refreshTracker.isBusy;
    final canRefresh = appStorageEnabled && connected && !refreshing;
    final isCalculating =
        appStorageEnabled && connected && (refreshing || slice.loading);
    final statusMessage = _refreshTracker.showBanner
        ? _messages(s).textFor(_refreshTracker.phase)
        : null;

    return IosSubpageScaffold(
      title: s.storage,
      previousPageTitle: widget.previousPageTitle ?? s.general,
      trailing: appStorageEnabled
          ? (refreshing || slice.loading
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
                  ))
          : null,
      children: !appStorageEnabled || snapshot == null
          ? _buildFallbackSections(
              s: s,
              data: slice.fallbackTelemetry ?? const WatchTelemetry(),
              appStorageEnabled: appStorageEnabled,
              connected: connected,
              isCalculating: isCalculating,
              statusMessage: statusMessage,
              refreshDeviceInfo: refreshDeviceInfo,
            )
          : _buildSnapshotSections(
              s: s,
              locale: locale,
              slice: slice,
              snapshot: snapshot,
              isCalculating: isCalculating,
              statusMessage: statusMessage,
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
