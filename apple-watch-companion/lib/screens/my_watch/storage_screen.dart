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
            _WatchAppStorageDetailScreen(bundleId: app.bundleId, initialApp: app),
      ),
    );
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
        children: [
          if (!appStorageEnabled || snapshot == null) ...[
            if (appStorageEnabled && _statusMessage != null)
              _buildBanner(
                icon: _statusIsError
                    ? CupertinoIcons.exclamationmark_triangle_fill
                    : CupertinoIcons.checkmark_circle_fill,
                tint: _statusIsError
                    ? IosColors.systemRed
                    : IosColors.systemGreen,
                text: _statusMessage!,
                leading: _hasVisiblePendingRefresh
                    ? const CupertinoActivityIndicator(radius: 8)
                    : null,
              ),
            if (isCalculating)
              _buildBanner(
                icon: CupertinoIcons.arrow_2_circlepath,
                tint: IosColors.systemBlue,
                text: s.watchStorageCalculatingBanner,
                leading: const CupertinoActivityIndicator(radius: 8),
              )
            else if (appStorageEnabled && !connected)
              _buildBanner(
                icon: CupertinoIcons.wifi_slash,
                tint: IosColors.systemOrange,
                text: s.watchStorageConnectToLoad,
              ),
            ..._buildTelemetryFallback(
              s: s,
              watch: watch,
              refreshDeviceInfo: refreshDeviceInfo,
            ),
          ] else ...[
            if (_statusMessage != null)
              _buildBanner(
                icon: _statusIsError
                    ? CupertinoIcons.exclamationmark_triangle_fill
                    : CupertinoIcons.checkmark_circle_fill,
                tint: _statusIsError
                    ? IosColors.systemRed
                    : IosColors.systemGreen,
                text: _statusMessage!,
                leading: _hasVisiblePendingRefresh
                    ? const CupertinoActivityIndicator(radius: 8)
                    : null,
              ),
            if (!connected || (!snapshot.live && !isCalculating))
              _buildBanner(
                icon: CupertinoIcons.wifi_slash,
                tint: IosColors.systemOrange,
                text: s.watchStorageOfflineBanner,
              ),
            if (isCalculating)
              _buildBanner(
                icon: CupertinoIcons.arrow_2_circlepath,
                tint: IosColors.systemBlue,
                text: s.watchStorageCalculatingBanner,
                leading: const CupertinoActivityIndicator(radius: 8),
              ),
            if (snapshot.lastPurgeError != null && _statusMessage == null)
              _buildBanner(
                icon: CupertinoIcons.exclamationmark_triangle_fill,
                tint: IosColors.systemRed,
                text: s.watchStoragePurgeErrorBanner(
                  _resolveBundleLabel(
                    snapshot.lastPurgeError!.bundleId,
                    snapshot,
                    slice.appCatalog,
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
              child: _StorageBreakdownCard(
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
                      title: _resolveAppDisplayName(
                        app,
                        slice.appCatalog,
                        locale,
                      ),
                      subtitle: _appSubtitle(app),
                      trailingText: WatchTelemetry.formatBytes(app.totalBytes),
                      onTap: () => _openAppDetail(app),
                    ),
                ],
              )
            else
              Padding(
                padding: const EdgeInsets.symmetric(
                  horizontal: 28,
                  vertical: 28,
                ),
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
                    trailingText:
                        watch.telemetry.numberOfApps?.toString() ?? '—',
                    showChevron: false,
                  ),
                  IosListTile(
                    title: s.songs,
                    trailingText:
                        watch.telemetry.numberOfSongs?.toString() ?? '—',
                    showChevron: false,
                  ),
                  IosListTile(
                    title: s.photos,
                    trailingText:
                        watch.telemetry.numberOfPhotos?.toString() ?? '—',
                    showChevron: false,
                  ),
                ],
              ),
          ],
        ],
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

class _StorageBreakdownCard extends StatelessWidget {
  final WatchStorageSnapshot snapshot;
  final String watchName;

  const _StorageBreakdownCard({
    required this.snapshot,
    required this.watchName,
  });

  static const List<Color> _fallbackPalette = [
    IosColors.systemRed,
    IosColors.systemYellow,
    IosColors.systemPink,
    IosColors.systemGreen,
    IosColors.systemOrange,
    IosColors.systemBlue,
    IosColors.systemTeal,
    IosColors.systemIndigo,
  ];

  static Color _colorForCategory(String id, int index) => switch (id) {
    'CAT_APPS' => IosColors.systemRed,
    'CAT_PHOTOS' => IosColors.systemYellow,
    'CAT_MEDIA' => IosColors.systemPink,
    'CAT_MESSAGES' => IosColors.systemGreen,
    'CAT_BOOKS' => IosColors.systemOrange,
    'CAT_MAIL' => IosColors.systemBlue,
    'CAT_CLOUD' => IosColors.systemTeal,
    'CAT_SYSTEM' => IosColors.systemGray,
    'CAT_OTHER' => IosColors.systemIndigo,
    _ => _fallbackPalette[index % _fallbackPalette.length],
  };

  static String _labelForCategory(
    WatchStorageCategory category,
    AppLocalizations s,
  ) => switch (category.id) {
    'CAT_APPS' => s.watchStorageCategoryApps,
    'CAT_PHOTOS' => s.watchStorageCategoryPhotos,
    'CAT_MEDIA' => s.watchStorageCategoryMedia,
    'CAT_MESSAGES' => s.watchStorageCategoryMessages,
    'CAT_BOOKS' => s.watchStorageCategoryBooks,
    'CAT_MAIL' => s.watchStorageCategoryMail,
    'CAT_CLOUD' => s.watchStorageCategoryCloud,
    'CAT_SYSTEM' => s.watchStorageCategorySystem,
    'CAT_OTHER' => s.watchStorageCategoryOther,
    _ => category.name,
  };

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final segments = <({String label, int bytes, Color color})>[];
    final positiveCategories = snapshot.categories
        .where((c) => c.totalBytes > 0)
        .toList(growable: false);
    if (positiveCategories.isNotEmpty) {
      for (var i = 0; i < positiveCategories.length; i++) {
        final cat = positiveCategories[i];
        segments.add((
          label: _labelForCategory(cat, s),
          bytes: cat.totalBytes,
          color: _colorForCategory(cat.id, i),
        ));
      }
    } else if (snapshot.usedBytes > 0) {
      segments.add((
        label: s.watchStorageCategoryUsed,
        bytes: snapshot.usedBytes,
        color: IosColors.systemBlue,
      ));
    }

    final segmentSum = segments.fold<int>(0, (sum, seg) => sum + seg.bytes);
    final totalBasis = snapshot.capacityBytes > 0
        ? (snapshot.capacityBytes > segmentSum
              ? snapshot.capacityBytes
              : segmentSum)
        : (segmentSum + snapshot.availableBytes);
    final freeBytes = totalBasis > segmentSum ? totalBasis - segmentSum : 0;

    final barWeights = <({Color color, int flex})>[];
    var usedFlex = 0;
    if (totalBasis > 0) {
      for (final seg in segments) {
        final flex = ((seg.bytes / totalBasis) * 10000).round().clamp(1, 10000);
        barWeights.add((color: seg.color, flex: flex));
        usedFlex += flex;
      }
    }
    final freeFlex = totalBasis > 0 && freeBytes > 0
        ? ((freeBytes / totalBasis) * 10000).round().clamp(1, 10000)
        : (usedFlex == 0 ? 10000 : 0);

    return Container(
      key: const ValueKey('watch-storage-bar-card'),
      padding: const EdgeInsets.all(16),
      decoration: BoxDecoration(
        color: IosColors.secondaryGroupedBackground,
        borderRadius: BorderRadius.circular(18),
        border: Border.all(color: IosColors.cardSpecularBorder, width: 0.5),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Row(
            children: [
              Expanded(
                child: Text(
                  watchName,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: const TextStyle(
                    color: IosColors.label,
                    fontSize: 16,
                    fontWeight: FontWeight.w600,
                    letterSpacing: -0.32,
                  ),
                ),
              ),
              const SizedBox(width: 8),
              Flexible(
                child: Text(
                  s.watchStorageUsedOfCapacity(
                    WatchTelemetry.formatBytes(snapshot.usedBytes),
                    WatchTelemetry.formatBytes(snapshot.capacityBytes),
                  ),
                  textAlign: TextAlign.end,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 13.5,
                  ),
                ),
              ),
            ],
          ),
          const SizedBox(height: 12),
          ClipRRect(
            borderRadius: BorderRadius.circular(6),
            child: SizedBox(
              height: 14,
              child: ColoredBox(
                color: IosColors.tertiarySystemBackground,
                child: Row(
                  children: [
                    for (var i = 0; i < barWeights.length; i++) ...[
                      if (i > 0)
                        const SizedBox(
                          width: 1,
                          child: ColoredBox(
                            color: IosColors.secondaryGroupedBackground,
                          ),
                        ),
                      Expanded(
                        flex: barWeights[i].flex,
                        child: ColoredBox(color: barWeights[i].color),
                      ),
                    ],
                    if (freeFlex > 0)
                      Expanded(
                        flex: freeFlex,
                        child: const ColoredBox(
                          color: IosColors.tertiarySystemBackground,
                        ),
                      ),
                  ],
                ),
              ),
            ),
          ),
          const SizedBox(height: 12),
          Wrap(
            spacing: 12,
            runSpacing: 6,
            children: [
              for (final seg in segments)
                _LegendPill(color: seg.color, label: seg.label),
              _LegendPill(
                color: IosColors.tertiarySystemBackground,
                label:
                    '${s.available}: ${WatchTelemetry.formatBytes(snapshot.availableBytes)}',
                outlined: true,
              ),
            ],
          ),
        ],
      ),
    );
  }
}

class _LegendPill extends StatelessWidget {
  final Color color;
  final String label;
  final bool outlined;

  const _LegendPill({
    required this.color,
    required this.label,
    this.outlined = false,
  });

  @override
  Widget build(BuildContext context) {
    return Row(
      mainAxisSize: MainAxisSize.min,
      children: [
        Container(
          width: 8,
          height: 8,
          decoration: BoxDecoration(
            color: color,
            shape: BoxShape.circle,
            border: outlined
                ? Border.all(color: IosColors.secondaryLabel, width: 0.8)
                : null,
          ),
        ),
        const SizedBox(width: 5),
        Text(
          label,
          style: const TextStyle(color: IosColors.secondaryLabel, fontSize: 12),
        ),
      ],
    );
  }
}

class _WatchAppStorageDetailScreen extends StatefulWidget {
  final String bundleId;
  final WatchStorageAppEntry initialApp;

  const _WatchAppStorageDetailScreen({
    required this.bundleId,
    required this.initialApp,
  });

  @override
  State<_WatchAppStorageDetailScreen> createState() =>
      _WatchAppStorageDetailScreenState();
}

class _WatchAppStorageDetailScreenState
    extends State<_WatchAppStorageDetailScreen> {
  StreamSubscription<Map<String, dynamic>>? _opSub;
  WatchProvider? _watchProvider;
  bool _purging = false;
  String? _purgeRequestId;
  String? _statusMessage;
  bool _statusIsError = false;

  @override
  void initState() {
    super.initState();
    final provider = context.read<WatchProvider>();
    _watchProvider = provider;
    provider.addListener(_handleSessionChanged);
    _opSub = provider.operationStatusStream.listen(_handleOperationStatus);
  }

  void _handleSessionChanged() {
    if (!mounted) return;
    final provider = _watchProvider;
    if (provider == null) return;
    final connected = provider.device.isConnected;
    final snapshot = provider.watchStorageSnapshot;
    final live =
        connected &&
        provider.features.appStorage &&
        snapshot != null &&
        snapshot.live;
    if (!live && (_purging || _purgeRequestId != null)) {
      setState(() {
        _purging = false;
        _purgeRequestId = null;
        _statusMessage = null;
        _statusIsError = false;
      });
    }
  }

  void _handleOperationStatus(Map<String, dynamic> event) {
    if (!mounted || _purgeRequestId == null) return;
    if (event['requestId'] != _purgeRequestId) return;
    final status = event['status'];
    if (status is! String) return;
    final s = Strings.of(context);
    switch (status) {
      case 'HAL_ACCEPTED':
      case 'IDS_QUEUED':
      case 'APP_ACK_RECEIVED':
        setState(() {
          _statusMessage = s.watchStorageStatusQueued;
          _statusIsError = false;
        });
      case 'APP_RESPONSE_RECEIVED':
        setState(() {
          _purgeRequestId = null;
          _purging = false;
          _statusMessage = s.watchStorageStatusPurgeConfirmed;
          _statusIsError = false;
        });
        unawaited(context.read<WatchProvider>().getWatchStorage(force: true));
      case 'REJECTED':
        setState(() {
          _purgeRequestId = null;
          _purging = false;
          _statusMessage = s.watchStorageStatusRejected;
          _statusIsError = true;
        });
      case 'FAILED':
      case 'EXPIRED':
        setState(() {
          _purgeRequestId = null;
          _purging = false;
          _statusMessage = s.watchStorageStatusFailed;
          _statusIsError = true;
        });
        unawaited(context.read<WatchProvider>().getWatchStorage(force: true));
    }
  }

  Future<void> _confirmAndPurge(
    WatchStorageAppEntry app,
    String appName,
  ) async {
    if (_purging) return;
    final s = Strings.of(context);
    final confirmed = await showCupertinoDialog<bool>(
      context: context,
      builder: (dialogContext) => CupertinoAlertDialog(
        title: Text(s.watchStoragePurgeConfirmTitle(appName)),
        content: Text(s.watchStoragePurgeConfirmMessage(appName)),
        actions: [
          CupertinoDialogAction(
            onPressed: () => Navigator.of(dialogContext).pop(false),
            child: Text(s.cancel),
          ),
          CupertinoDialogAction(
            isDestructiveAction: true,
            onPressed: () => Navigator.of(dialogContext).pop(true),
            child: Text(s.watchStoragePurgeConfirmAction),
          ),
        ],
      ),
    );
    if (confirmed != true || !mounted) return;
    final provider = _watchProvider;
    if (provider == null) return;
    setState(() {
      _purging = true;
      _purgeRequestId = null;
      _statusMessage = null;
      _statusIsError = false;
    });
    final receipt = await provider.purgeWatchStorageCache(app.bundleId);
    if (!mounted) return;
    final liveSnapshot = provider.watchStorageSnapshot;
    if (!provider.device.isConnected ||
        !provider.features.appStorage ||
        liveSnapshot == null ||
        !liveSnapshot.live) {
      setState(() {
        _purging = false;
        _purgeRequestId = null;
        _statusMessage = null;
        _statusIsError = false;
      });
      return;
    }
    if (receipt.status == 'QUEUED' && receipt.requestId != null) {
      setState(() {
        _purgeRequestId = receipt.requestId;
        _statusMessage = s.watchStorageStatusQueued;
        _statusIsError = false;
      });
      return;
    }
    setState(() {
      _purging = false;
      _purgeRequestId = null;
      _statusIsError = true;
      _statusMessage = receipt.status == 'REJECTED'
          ? s.watchStorageStatusRejected
          : s.watchStorageStatusUnavailable;
    });
  }

  @override
  void dispose() {
    _watchProvider?.removeListener(_handleSessionChanged);
    unawaited(_opSub?.cancel());
    super.dispose();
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

    final snapshot = slice.snapshot;
    final liveApp = snapshot?.findApp(widget.bundleId);
    final app = liveApp ?? widget.initialApp;
    final displayName =
        slice.appCatalog?.findInstalled(app.bundleId)?.resolvedName(locale) ??
        (app.name.isNotEmpty ? app.name : app.bundleId);
    final connected = slice.device.isConnected;
    final isLive =
        connected &&
        slice.features.appStorage &&
        snapshot != null &&
        snapshot.live;
    final canPurge =
        isLive &&
        liveApp != null &&
        liveApp.canPurge &&
        liveApp.supportsManualPurge;
    final purgeError = snapshot?.lastPurgeError?.bundleId == widget.bundleId
        ? snapshot!.lastPurgeError
        : null;
    final preferPurgeErrorBanner =
        purgeError != null &&
        !_purging &&
        _purgeRequestId == null &&
        (_statusMessage == null || _statusIsError);
    final bottomClearance = LiquidGlassChromeScope.bottomClearanceOf(context);

    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(
        title: displayName,
        previousPageTitle: s.storage,
      ),
      child: ListView(
        padding: EdgeInsets.only(
          top: MediaQuery.paddingOf(context).top + 66,
          bottom: bottomClearance,
        ),
        children: [
          if (preferPurgeErrorBanner)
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
                    const Icon(
                      CupertinoIcons.exclamationmark_triangle_fill,
                      size: 18,
                      color: IosColors.systemRed,
                    ),
                    const SizedBox(width: 10),
                    Expanded(
                      child: Text(
                        s.watchStoragePurgeErrorBanner(
                          displayName,
                          '${purgeError.code}',
                        ),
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
            )
          else if (_statusMessage != null)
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
                    if (_purging || _purgeRequestId != null)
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
                          height: 1.35,
                        ),
                      ),
                    ),
                  ],
                ),
              ),
            ),
          IosListSection(
            header: s.watchStorageAppBreakdownSection,
            children: [
              IosListTile(
                title: s.watchStorageAppSize,
                trailingText: WatchTelemetry.formatBytes(app.fixedBytes),
                showChevron: false,
              ),
              IosListTile(
                title: s.watchStorageDocsAndData,
                trailingText: WatchTelemetry.formatBytes(app.docsAndDataBytes),
                showChevron: false,
              ),
              IosListTile(
                title: s.watchStoragePurgeableCache,
                trailingText: WatchTelemetry.formatBytes(app.purgeableBytes),
                showChevron: false,
              ),
            ],
          ),
          IosListSection(
            header: s.watchAppsDetailInfoSection,
            children: [
              IosListTile(
                title: s.watchAppsBundleIdLabel,
                trailingText: app.bundleId,
                showChevron: false,
              ),
              if (app.bundleVersion != null && app.bundleVersion!.isNotEmpty)
                IosListTile(
                  title: s.watchAppsVersionLabel,
                  trailingText: app.bundleVersion!,
                  showChevron: false,
                ),
              if (app.vendor != null && app.vendor!.isNotEmpty)
                IosListTile(
                  title: s.watchStorageVendorLabel,
                  trailingText: app.vendor!,
                  showChevron: false,
                ),
            ],
          ),
          if (canPurge)
            Padding(
              padding: const EdgeInsets.fromLTRB(
                CompanionSpacing.pageInset,
                14,
                CompanionSpacing.pageInset,
                8,
              ),
              child: CupertinoButton(
                key: const ValueKey('watch-storage-purge-button'),
                color: IosColors.systemRed.withValues(alpha: 0.16),
                borderRadius: BorderRadius.circular(14),
                onPressed: _purging || _purgeRequestId != null
                    ? null
                    : () => _confirmAndPurge(app, displayName),
                child: _purging || _purgeRequestId != null
                    ? const CupertinoActivityIndicator()
                    : Text(
                        s.watchStoragePurgeButton,
                        style: const TextStyle(
                          color: IosColors.systemRed,
                          fontSize: 16,
                          fontWeight: FontWeight.w600,
                        ),
                      ),
              ),
            )
          else
            Padding(
              padding: const EdgeInsets.fromLTRB(28, 12, 28, 8),
              child: Text(
                app.supportsManualPurge && !isLive
                    ? s.watchStorageOfflineCannotPurge
                    : s.watchStoragePurgeNotSupported,
                textAlign: TextAlign.center,
                style: const TextStyle(
                  color: IosColors.secondaryLabel,
                  fontSize: 13.5,
                  height: 1.35,
                ),
              ),
            ),
        ],
      ),
    );
  }
}
