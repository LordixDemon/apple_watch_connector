import 'dart:async';
import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../models/watch_app_preferences.dart';
import '../../models/watch_apple_account.dart';
import '../../models/watch_features.dart';
import '../../models/watch_wallet.dart';
import '../../providers/watch_provider.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_nav_bar.dart';
import '../../widgets/liquid_glass/liquid_glass_tab_bar.dart';
import 'apple_account_screen.dart';
import 'watch_app_ui_helpers.dart';

typedef _AppStoreSlice = ({
  WatchAppPreferencesSnapshot? snapshot,
  bool loading,
  WatchReadinessSnapshot? readiness,
  bool readinessLoading,
  WatchAccountsInfoSnapshot? watchAccounts,
  AppleAccountCompanionStatus? appleAccount,
  bool connected,
  bool hasPair,
  WatchFeatures features,
});

/// Native Apple Watch App Store settings (`com.apple.appstored` / `AutoSettingsData`).
class AppStoreScreen extends StatefulWidget {
  final String? previousPageTitle;

  const AppStoreScreen({super.key, this.previousPageTitle});

  @override
  State<AppStoreScreen> createState() => _AppStoreScreenState();
}

class _AppStoreScreenState extends State<AppStoreScreen> {
  WatchProvider? _provider;
  StreamSubscription<Map<String, dynamic>>? _opSub;
  bool _submitting = false;
  bool _probingReadiness = false;
  String? _pendingRequestId;
  ({String pair, String epoch})? _submittedSession;
  String? _statusMessage;
  bool _statusIsError = false;

  @override
  void initState() {
    super.initState();
    _provider = context.read<WatchProvider>();
    _provider!.addListener(_handleSessionChanged);
    _opSub = _provider!.operationStatusStream.listen(_handleOperationStatus);
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!mounted) return;
      final provider = context.read<WatchProvider>();
      if (provider.features.appLayout) {
        unawaited(provider.getWatchAppPreferences(force: true));
      }
      if (provider.features.watchWallet) {
        unawaited(provider.getWatchReadinessState(force: true));
      }
      if (provider.features.appleAccount) {
        unawaited(provider.getAppleAccountState(force: true));
        if (provider.device.isConnected) {
          unawaited(provider.getWatchAccounts(force: true));
        }
      }
    });
  }

  Future<void> _handleCheckReadiness() async {
    if (_probingReadiness) return;
    final s = Strings.of(context);
    setState(() {
      _probingReadiness = true;
    });
    try {
      final receipt = await context
          .read<WatchProvider>()
          .refreshWatchReadiness();
      if (!mounted) return;
      setState(() {
        if (receipt.accepted) {
          _statusMessage = s.walletCommandQueued;
          _statusIsError = false;
        } else if (receipt.errorCode == 'RATE_LIMITED') {
          _statusMessage = s.walletRateLimitedBanner;
          _statusIsError = true;
        } else if (receipt.status == 'UNAVAILABLE') {
          _statusMessage = s.walletCommandUnavailable;
          _statusIsError = true;
        } else {
          _statusMessage = s.walletCommandRejected(
            receipt.errorCode ?? receipt.status,
          );
          _statusIsError = true;
        }
      });
    } catch (_) {
      if (!mounted) return;
      setState(() {
        _statusMessage = s.walletCommandUnavailable;
        _statusIsError = true;
      });
    } finally {
      if (mounted) {
        setState(() => _probingReadiness = false);
      }
    }
  }

  Widget _readinessIcon(bool? ok) {
    if (ok == null) {
      return const Icon(
        CupertinoIcons.minus_circle_fill,
        size: 18,
        color: IosColors.secondaryLabel,
      );
    }
    return Icon(
      ok
          ? CupertinoIcons.checkmark_circle_fill
          : CupertinoIcons.exclamationmark_circle_fill,
      size: 18,
      color: ok ? IosColors.systemGreen : IosColors.systemOrange,
    );
  }

  bool _isActiveSession(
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

  void _handleSessionChanged() {
    if (!mounted) return;
    final provider = _provider;
    if (provider == null) return;
    if ((_submitting || _pendingRequestId != null) &&
        !_isActiveSession(provider, _submittedSession)) {
      setState(() {
        _submitting = false;
        _pendingRequestId = null;
        _submittedSession = null;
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
        setState(() {
          _statusMessage = s.appPrefsStatusQueued;
          _statusIsError = false;
        });
      case 'APP_ACK_RECEIVED':
      case 'APP_RESPONSE_RECEIVED':
        setState(() {
          _pendingRequestId = null;
          _submitting = false;
          _submittedSession = null;
          _statusMessage = s.appPrefsStatusConfirmed;
          _statusIsError = false;
        });
        unawaited(
          context.read<WatchProvider>().getWatchAppPreferences(force: true),
        );
      case 'REJECTED':
        setState(() {
          _pendingRequestId = null;
          _submitting = false;
          _submittedSession = null;
          _statusMessage = s.appPrefsStatusRejected;
          _statusIsError = true;
        });
      case 'FAILED':
      case 'EXPIRED':
      case 'UNKNOWN':
        setState(() {
          _pendingRequestId = null;
          _submitting = false;
          _submittedSession = null;
          _statusMessage = s.appPrefsStatusFailed;
          _statusIsError = true;
        });
    }
  }

  Future<void> _submitDelta(String? payloadJson) async {
    if (_submitting || payloadJson == null) return;
    final s = Strings.of(context);
    final provider = context.read<WatchProvider>();
    final snap = provider.watchAppPrefsSnapshot;
    final submittedSession = provider.activeWatchAppPrefsSession;
    if (snap == null ||
        !snap.live ||
        !snap.canEdit ||
        submittedSession == null ||
        !_isActiveSession(provider, submittedSession)) {
      return;
    }
    setState(() {
      _submitting = true;
      _pendingRequestId = null;
      _submittedSession = submittedSession;
      _statusMessage = null;
      _statusIsError = false;
    });
    final receipt = await provider.updateWatchAppPreferences(payloadJson);
    if (!mounted) return;
    if (!_isActiveSession(provider, submittedSession)) {
      setState(() {
        _submitting = false;
        _pendingRequestId = null;
        _submittedSession = null;
        _statusMessage = null;
        _statusIsError = false;
      });
      return;
    }
    if (receipt.status == 'QUEUED' && receipt.requestId != null) {
      setState(() {
        _pendingRequestId = receipt.requestId;
        _statusMessage = s.appPrefsStatusQueued;
        _statusIsError = false;
      });
      return;
    }
    setState(() {
      _submitting = false;
      _pendingRequestId = null;
      _submittedSession = null;
      _statusIsError = true;
      _statusMessage = receipt.status == 'REJECTED'
          ? s.appPrefsStatusRejected
          : s.appPrefsStatusUnavailable;
    });
  }

  @override
  void dispose() {
    _provider?.removeListener(_handleSessionChanged);
    unawaited(_opSub?.cancel());
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final slice = context.select<WatchProvider, _AppStoreSlice>(
      (p) => (
        snapshot: p.watchAppPrefsSnapshot,
        loading: p.watchAppPrefsLoading,
        readiness: p.watchReadinessSnapshot,
        readinessLoading: p.watchReadinessLoading,
        watchAccounts: p.watchAccountsSnapshot,
        appleAccount: p.appleAccountStatus,
        connected: p.device.isConnected,
        hasPair: p.hasPair,
        features: p.features,
      ),
    );
    final snapshot = slice.snapshot;
    final readiness = slice.readiness;
    final appStore = snapshot?.appStore ?? const WatchAppStorePreferences();
    final canEdit =
        slice.connected &&
        snapshot != null &&
        snapshot.live &&
        snapshot.canEdit &&
        appStore.activeDsidPresent &&
        !_submitting;
    final showAccountNotice =
        slice.connected && (snapshot == null || !appStore.activeDsidPresent);
    final bool hasMediaStoreAccount =
        appStore.activeDsidPresent ||
        (slice.watchAccounts?.accounts.any(
              (a) =>
                  a.type == kAppleAccountTypeItunesStore && a.authenticated,
            ) ??
            false) ||
        (slice.appleAccount?.canSyncITunesStore ?? false);
    final bool? relayOk;
    final String relayLabel;
    if (!slice.connected || readiness == null || !readiness.live) {
      relayOk = null;
      relayLabel = s.walletReadinessRelayOffline;
    } else if (readiness.internetRelayLegacyS3) {
      relayOk = false;
      relayLabel = s.walletReadinessRelayLegacyS3;
    } else if (readiness.proxyAnnouncementAcknowledged) {
      relayOk = true;
      relayLabel = s.walletReadinessRelayActive(readiness.activeRelayFlows);
    } else {
      relayOk = false;
      relayLabel = s.walletReadinessRelayStandby;
    }
    final bool? endpointsOk;
    final String endpointsLabel;
    if (readiness == null || !readiness.hasCompletedProbe) {
      endpointsOk = null;
      endpointsLabel = s.walletReadinessEndpointsNotChecked;
    } else {
      final bag = readiness.appStoreBagReachable == true;
      final cdn = readiness.appStoreCdnReachable == true;
      if (bag && cdn) {
        endpointsOk = true;
        endpointsLabel = s.walletReadinessEndpointsReachable;
      } else if (bag || cdn) {
        endpointsOk = false;
        endpointsLabel = s.walletReadinessEndpointsDegraded;
      } else {
        endpointsOk = false;
        endpointsLabel = s.walletReadinessEndpointsUnreachable;
      }
    }
    final bottomClearance = LiquidGlassChromeScope.bottomClearanceOf(context);

    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(
        title: s.appStoreTitle,
        previousPageTitle: widget.previousPageTitle ?? s.myWatch,
        trailing: slice.loading || slice.readinessLoading || _submitting || _probingReadiness
            ? const CupertinoActivityIndicator()
            : null,
      ),
      child: ListView(
        padding: EdgeInsets.only(
          top: MediaQuery.paddingOf(context).top + 66,
          bottom: bottomClearance,
        ),
        children: [
          if (_statusMessage != null)
            WatchStatusBanner(
              icon: _statusIsError
                  ? CupertinoIcons.exclamationmark_triangle_fill
                  : CupertinoIcons.checkmark_circle_fill,
              tint: _statusIsError
                  ? IosColors.systemRed
                  : IosColors.systemGreen,
              text: _statusMessage!,
              leading: _pendingRequestId != null
                  ? const CupertinoActivityIndicator(radius: 8)
                  : null,
            ),
          if (!slice.connected && snapshot != null)
            WatchStatusBanner(
              icon: CupertinoIcons.wifi_slash,
              tint: IosColors.systemOrange,
              text: s.appStoreOfflineBanner,
            ),
          if (showAccountNotice)
            WatchStatusBanner(
              key: const ValueKey('app_store_account_notice_banner'),
              icon: CupertinoIcons.exclamationmark_circle_fill,
              tint: IosColors.systemOrange,
              text: s.appStoreAccountNotReadyBanner,
              onTap: slice.features.appleAccount
                  ? () => Navigator.of(context).push(
                      CupertinoPageRoute<void>(
                        builder: (_) =>
                            AppleAccountScreen(previousPageTitle: s.appStoreTitle),
                      ),
                    )
                  : null,
            ),
          if (!slice.connected && snapshot == null)
            Padding(
              padding: const EdgeInsets.symmetric(horizontal: 28, vertical: 32),
              child: Text(
                s.appStoreConnectToLoad,
                textAlign: TextAlign.center,
                style: const TextStyle(
                  color: IosColors.secondaryLabel,
                  fontSize: 15,
                ),
              ),
            )
          else
            IosListSection(
              header: s.appStoreAutomaticDownloadsSection,
              footer: s.appStoreFooter,
              children: [
                IosListTile(
                  key: const ValueKey('app_store_auto_downloads_row'),
                  title: s.appStoreAutoDownloads,
                  showChevron: false,
                  trailing: CupertinoSwitch(
                    value: appStore.autoDownloadsEnabled,
                    activeTrackColor: IosColors.systemGreen,
                    onChanged: canEdit
                        ? (v) => unawaited(
                            _submitDelta(
                              WatchAppPreferencesSnapshot.encodeAppStoreDelta(
                                autoDownloadsEnabled: v,
                              ),
                            ),
                          )
                        : null,
                  ),
                ),
                IosListTile(
                  key: const ValueKey('app_store_auto_updates_row'),
                  title: s.appStoreAutoUpdates,
                  showChevron: false,
                  trailing: CupertinoSwitch(
                    value: appStore.autoUpdatesEnabled,
                    activeTrackColor: IosColors.systemGreen,
                    onChanged: canEdit
                        ? (v) => unawaited(
                            _submitDelta(
                              WatchAppPreferencesSnapshot.encodeAppStoreDelta(
                                autoUpdatesEnabled: v,
                              ),
                            ),
                          )
                        : null,
                  ),
                ),
              ],
            ),
          if (slice.features.watchWallet)
            IosListSection(
              key: const ValueKey('app_store_readiness_section'),
              header: s.appStoreReadinessSectionTitle,
              footer: s.appStoreReadinessSectionFooter,
              children: [
                IosListTile(
                  icon: CupertinoIcons.person_crop_circle_fill,
                  iconBackgroundColor: IosColors.systemBlue,
                  title: s.appStoreReadinessAccountRow,
                  subtitle: hasMediaStoreAccount
                      ? s.appStoreReadinessAccountReady
                      : s.appStoreReadinessAccountMissing,
                  trailing: _readinessIcon(hasMediaStoreAccount),
                  showChevron: slice.features.appleAccount,
                  onTap: slice.features.appleAccount
                      ? () => Navigator.of(context).push(
                          CupertinoPageRoute<void>(
                            builder: (_) => AppleAccountScreen(
                              previousPageTitle: s.appStoreTitle,
                            ),
                          ),
                        )
                      : null,
                ),
                IosListTile(
                  icon: CupertinoIcons.wifi,
                  iconBackgroundColor: IosColors.systemTeal,
                  title: s.walletReadinessRelayRow,
                  subtitle: readiness?.socksProxyConfigured == true
                      ? '$relayLabel · ${s.walletReadinessViaSocks}'
                      : relayLabel,
                  showChevron: false,
                  trailing: _readinessIcon(relayOk),
                ),
                IosListTile(
                  icon: CupertinoIcons.globe,
                  iconBackgroundColor: IosColors.systemGreen,
                  title: s.walletReadinessAppStoreEndpointsRow,
                  subtitle: readiness?.probeViaSocksProxy == true
                      ? '$endpointsLabel · ${s.walletReadinessViaSocks}'
                      : endpointsLabel,
                  showChevron: false,
                  trailing: _readinessIcon(endpointsOk),
                ),
                IosListTile(
                  key: const ValueKey('app_store_check_readiness_row'),
                  icon: CupertinoIcons.checkmark_shield_fill,
                  iconBackgroundColor: IosColors.systemBlue,
                  title: s.walletReadinessCheckButton,
                  isAccentAction: true,
                  showChevron: false,
                  enabled: !_probingReadiness,
                  trailing: _probingReadiness
                      ? const CupertinoActivityIndicator(radius: 8)
                      : null,
                  onTap: _probingReadiness ? null : _handleCheckReadiness,
                ),
              ],
            ),
        ],
      ),
    );
  }
}
