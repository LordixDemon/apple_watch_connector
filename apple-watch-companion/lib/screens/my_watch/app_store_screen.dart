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
import '../../widgets/ios_subpage_scaffold.dart';
import '../../widgets/watch_operation_tracker.dart';
import 'apple_account_screen.dart';
import 'watch_app_ui_helpers.dart';
import 'watch_readiness_ui_helpers.dart';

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
  late final WatchAppPrefsCommandController _prefsController;
  bool _probingReadiness = false;
  String? _readinessBannerMessage;
  bool _readinessBannerIsError = false;

  @override
  void initState() {
    super.initState();
    _prefsController = WatchAppPrefsCommandController(
      provider: context.read<WatchProvider>(),
    )..addListener(_onPrefsControllerChanged);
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

  void _onPrefsControllerChanged() {
    if (mounted) setState(() {});
  }

  Future<void> _handleCheckReadiness() async {
    if (_probingReadiness) return;
    final s = Strings.of(context);
    if (!_prefsController.isBusy) {
      _prefsController.reset(clearStatus: true);
    }
    setState(() {
      _probingReadiness = true;
      _readinessBannerMessage = null;
      _readinessBannerIsError = false;
    });
    try {
      final receipt = await context
          .read<WatchProvider>()
          .refreshWatchReadiness();
      if (!mounted) return;
      final banner = formatWatchReadinessReceiptBanner(receipt, s);
      setState(() {
        _readinessBannerMessage = banner.message;
        _readinessBannerIsError = banner.isError;
      });
    } catch (_) {
      if (!mounted) return;
      setState(() {
        _readinessBannerMessage = s.watchReadinessCommandUnavailable;
        _readinessBannerIsError = true;
      });
    } finally {
      if (mounted) {
        setState(() => _probingReadiness = false);
      }
    }
  }

  Future<void> _submitDelta(String? payloadJson) async {
    if (payloadJson == null || _prefsController.isBusy) return;
    if (_readinessBannerMessage != null) {
      setState(() {
        _readinessBannerMessage = null;
        _readinessBannerIsError = false;
      });
    }
    await _prefsController.submitDelta(payloadJson);
  }

  @override
  void dispose() {
    _prefsController.removeListener(_onPrefsControllerChanged);
    _prefsController.dispose();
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
        !_prefsController.isBusy;
    final showAccountNotice =
        slice.connected && (snapshot == null || !appStore.activeDsidPresent);
    final bool watchMediaAccountActive =
        appStore.activeDsidPresent ||
        (slice.watchAccounts?.accounts.any(
              (a) => a.type == kAppleAccountTypeItunesStore && a.authenticated,
            ) ??
            false);
    final bool vaultMediaAccountReady =
        !watchMediaAccountActive &&
        (slice.appleAccount?.canSyncITunesStore ?? false);
    final String mediaAccountSubtitle = watchMediaAccountActive
        ? s.appStoreReadinessAccountReady
        : (vaultMediaAccountReady
              ? s.appStoreReadinessVaultOnly
              : s.appStoreReadinessAccountMissing);

    final prefsMessages = WatchOperationMessages(
      queued: s.appPrefsStatusQueued,
      confirmed: s.appPrefsStatusConfirmed,
      rejected: s.appPrefsStatusRejected,
      failed: s.appPrefsStatusFailed,
      unavailable: s.appPrefsStatusUnavailable,
    );
    final prefsBannerText = _prefsController.showBanner
        ? prefsMessages.textFor(_prefsController.phase)
        : null;

    return IosSubpageScaffold(
      title: s.appStoreTitle,
      previousPageTitle: widget.previousPageTitle ?? s.myWatch,
      trailing:
          slice.loading ||
              slice.readinessLoading ||
              _prefsController.isBusy ||
              _probingReadiness
          ? const CupertinoActivityIndicator()
          : null,
      children: [
        if (prefsBannerText != null)
          WatchStatusBanner.feedback(
            text: prefsBannerText,
            isError: _prefsController.isError,
            pending: _prefsController.isPending,
          ),
        if (_readinessBannerMessage != null)
          WatchStatusBanner.feedback(
            text: _readinessBannerMessage!,
            isError: _readinessBannerIsError,
            pending: false,
          ),
        if (!slice.connected && snapshot != null)
          WatchStatusBanner.offline(text: s.appStoreOfflineBanner),
        if (showAccountNotice)
          WatchStatusBanner(
            key: const ValueKey('app_store_account_notice_banner'),
            icon: CupertinoIcons.exclamationmark_circle_fill,
            tint: IosColors.systemOrange,
            text: s.appStoreAccountNotReadyBanner,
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
                subtitle: mediaAccountSubtitle,
                trailing: WatchReadinessStatusIcon(ok: watchMediaAccountActive),
                showChevron: slice.features.appleAccount,
                showChevronWithTrailing: slice.features.appleAccount,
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
              buildWatchReadinessRelayTile(
                connected: slice.connected,
                readiness: readiness,
                strings: s,
              ),
              buildWatchReadinessEndpointsTile(
                title: s.walletReadinessAppStoreEndpointsRow,
                readiness: readiness,
                primaryReachable: readiness?.appStoreBagReachable == true,
                secondaryReachable: readiness?.appStoreCdnReachable == true,
                strings: s,
              ),
              buildWatchReadinessCheckTile(
                key: const ValueKey('app_store_check_readiness_row'),
                probing: _probingReadiness,
                onTap: _handleCheckReadiness,
                strings: s,
              ),
            ],
          ),
      ],
    );
  }
}
