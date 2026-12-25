import 'dart:async';
import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../models/watch_app_preferences.dart';
import '../../models/watch_features.dart';
import '../../providers/watch_provider.dart';
import '../../theme/companion_spacing.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_nav_bar.dart';
import '../../widgets/liquid_glass/liquid_glass_tab_bar.dart';

typedef _AppStoreSlice = ({
  WatchAppPreferencesSnapshot? snapshot,
  bool loading,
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
    });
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
    final slice = context.select<WatchProvider, _AppStoreSlice>(
      (p) => (
        snapshot: p.watchAppPrefsSnapshot,
        loading: p.watchAppPrefsLoading,
        connected: p.device.isConnected,
        hasPair: p.hasPair,
        features: p.features,
      ),
    );
    final snapshot = slice.snapshot;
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
    final bottomClearance = LiquidGlassChromeScope.bottomClearanceOf(context);

    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(
        title: s.appStoreTitle,
        previousPageTitle: widget.previousPageTitle ?? s.myWatch,
        trailing: slice.loading || _submitting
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
            _buildBanner(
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
            _buildBanner(
              icon: CupertinoIcons.wifi_slash,
              tint: IosColors.systemOrange,
              text: s.appStoreOfflineBanner,
            ),
          if (showAccountNotice)
            _buildBanner(
              icon: CupertinoIcons.exclamationmark_circle_fill,
              tint: IosColors.systemOrange,
              text: s.appStoreAccountNotReadyBanner,
            ),
          if (!slice.connected && snapshot == null)
            Padding(
              padding: const EdgeInsets.symmetric(horizontal: 28, vertical: 48),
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
        ],
      ),
    );
  }
}
