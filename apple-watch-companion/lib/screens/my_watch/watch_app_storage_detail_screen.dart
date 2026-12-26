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
import 'watch_app_ui_helpers.dart';

typedef _StorageDetailSlice = ({
  WatchDevice device,
  WatchFeatures features,
  WatchStorageSnapshot? snapshot,
  WatchStorageMetadata metadata,
  bool loading,
  WatchAppCatalog? appCatalog,
});

class WatchAppStorageDetailScreen extends StatefulWidget {
  final String bundleId;
  final WatchStorageAppEntry initialApp;

  const WatchAppStorageDetailScreen({
    super.key,
    required this.bundleId,
    required this.initialApp,
  });

  @override
  State<WatchAppStorageDetailScreen> createState() =>
      _WatchAppStorageDetailScreenState();
}

class _WatchAppStorageDetailScreenState
    extends State<WatchAppStorageDetailScreen> {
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
    final slice = context.select<WatchProvider, _StorageDetailSlice>(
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
            WatchStatusBanner(
              icon: CupertinoIcons.exclamationmark_triangle_fill,
              tint: IosColors.systemRed,
              text: s.watchStoragePurgeErrorBanner(
                displayName,
                '${purgeError.code}',
              ),
            )
          else if (_statusMessage != null)
            WatchStatusBanner(
              icon: _statusIsError
                  ? CupertinoIcons.exclamationmark_triangle_fill
                  : CupertinoIcons.checkmark_circle_fill,
              tint: _statusIsError
                  ? IosColors.systemRed
                  : IosColors.systemGreen,
              text: _statusMessage!,
              leading: _purging || _purgeRequestId != null
                  ? const CupertinoActivityIndicator(radius: 8)
                  : null,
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
