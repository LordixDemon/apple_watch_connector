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
import '../../widgets/ios_form_controls.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_subpage_scaffold.dart';
import '../../widgets/watch_operation_tracker.dart';
import 'watch_app_ui_helpers.dart';

typedef _StorageDetailSlice = ({
  bool connected,
  bool appStorageFeature,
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
  late final WatchOperationTracker _purgeTracker;
  WatchProvider? _watchProvider;
  WatchOperationPhase _lastPurgePhase = WatchOperationPhase.idle;

  @override
  void initState() {
    super.initState();
    final provider = context.read<WatchProvider>();
    _watchProvider = provider;
    _purgeTracker = WatchOperationTracker(
      stream: provider.operationStatusStream,
      completeOnAppAck: false,
      handleUnknownAsFailure: false,
      onConfirmed: () {
        if (mounted) {
          unawaited(context.read<WatchProvider>().getWatchStorage(force: true));
        }
      },
    )..addListener(_onPurgeTrackerChanged);
    provider.addListener(_handleSessionChanged);
  }

  void _onPurgeTrackerChanged() {
    final prev = _lastPurgePhase;
    final next = _purgeTracker.phase;
    _lastPurgePhase = next;
    if (prev != WatchOperationPhase.failed &&
        next == WatchOperationPhase.failed &&
        mounted) {
      unawaited(context.read<WatchProvider>().getWatchStorage(force: true));
    }
    if (mounted) setState(() {});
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
    if (!live && _purgeTracker.isBusy) {
      _purgeTracker.reset(clearStatus: true);
    }
  }

  Future<void> _confirmAndPurge(
    WatchStorageAppEntry app,
    String appName,
  ) async {
    if (_purgeTracker.isBusy) return;
    final s = Strings.of(context);
    final confirmed = await showIosConfirmDialog(
      context,
      title: s.watchStoragePurgeConfirmTitle(appName),
      message: s.watchStoragePurgeConfirmMessage(appName),
      confirmLabel: s.watchStoragePurgeConfirmAction,
      cancelLabel: s.cancel,
    );
    if (!confirmed || !mounted) return;
    final provider = _watchProvider;
    if (provider == null) return;
    _purgeTracker.beginSubmit();
    final receipt = await provider.purgeWatchStorageCache(app.bundleId);
    if (!mounted) return;
    final liveSnapshot = provider.watchStorageSnapshot;
    if (!provider.device.isConnected ||
        !provider.features.appStorage ||
        liveSnapshot == null ||
        !liveSnapshot.live) {
      _purgeTracker.reset(clearStatus: true);
      return;
    }
    _purgeTracker.attachReceipt((
      status: receipt.status,
      requestId: receipt.requestId,
    ));
  }

  @override
  void dispose() {
    _watchProvider?.removeListener(_handleSessionChanged);
    _purgeTracker.removeListener(_onPurgeTrackerChanged);
    _purgeTracker.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final locale = Localizations.localeOf(context);
    final slice = context.select<WatchProvider, _StorageDetailSlice>(
      (p) => (
        connected: p.device.isConnected,
        appStorageFeature: p.features.appStorage,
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
    final isLive =
        slice.connected &&
        slice.appStorageFeature &&
        snapshot != null &&
        snapshot.live;
    final canPurge =
        isLive &&
        liveApp != null &&
        liveApp.canPurge &&
        liveApp.supportsManualPurge;
    final messages = WatchOperationMessages(
      queued: s.watchStorageStatusQueued,
      confirmed: s.watchStorageStatusPurgeConfirmed,
      rejected: s.watchStorageStatusRejected,
      failed: s.watchStorageStatusFailed,
      unavailable: s.watchStorageStatusUnavailable,
    );
    final statusMessage = _purgeTracker.showBanner
        ? messages.textFor(_purgeTracker.phase)
        : null;
    final purgeError = snapshot?.lastPurgeError?.bundleId == widget.bundleId
        ? snapshot!.lastPurgeError
        : null;
    final preferPurgeErrorBanner =
        purgeError != null &&
        !_purgeTracker.isBusy &&
        (statusMessage == null || _purgeTracker.isError);

    return IosSubpageScaffold(
      title: displayName,
      previousPageTitle: s.storage,
      children: [
        if (preferPurgeErrorBanner)
          WatchStatusBanner.feedback(
            text: s.watchStoragePurgeErrorBanner(
              displayName,
              '${purgeError.code}',
            ),
            isError: true,
          )
        else if (statusMessage != null)
          WatchStatusBanner.feedback(
            text: statusMessage,
            isError: _purgeTracker.isError,
            pending: _purgeTracker.isPending,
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
              onPressed: _purgeTracker.isBusy
                  ? null
                  : () => _confirmAndPurge(app, displayName),
              child: _purgeTracker.isBusy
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
    );
  }
}
