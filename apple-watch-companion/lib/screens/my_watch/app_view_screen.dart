import 'dart:async';
import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../models/native_watch_settings.dart';
import '../../models/watch_app_catalog.dart';
import '../../models/watch_app_preferences.dart';
import '../../models/watch_features.dart';
import '../../providers/watch_provider.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/apple_watch_case_frame.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_nav_bar.dart';
import '../../widgets/liquid_glass/liquid_glass_tab_bar.dart';
import '../../widgets/watch_settings_controls.dart';
import 'app_view_preview_card.dart';
import 'watch_app_ui_helpers.dart';

typedef _AppViewSlice = ({
  NativeWatchSettings settings,
  bool hasPair,
  bool connected,
  WatchFeatures features,
  WatchAppPreferencesSnapshot? appPrefs,
  bool appPrefsLoading,
  WatchAppCatalog? appCatalog,
});

/// Native Apple Watch App View selection screen (`APP_VIEW_MODE`: 1=Grid, 2=List).
class AppViewScreen extends StatefulWidget {
  const AppViewScreen({super.key});

  @override
  State<AppViewScreen> createState() => _AppViewScreenState();
}

class _AppViewScreenState extends State<AppViewScreen>
    with WatchSettingsScreenControllerMixin<AppViewScreen> {
  static const int _gridViewMode = 1;
  static const int _listViewMode = 2;
  static const int _switcherFavorites = 0;
  static const int _switcherRecents = 1;

  WatchProvider? _provider;
  StreamSubscription<Map<String, dynamic>>? _opSub;
  bool _layoutSubmitting = false;
  String? _pendingLayoutRequestId;
  ({String pair, String epoch})? _submittedLayoutSession;
  String? _layoutStatusMessage;
  bool _layoutStatusIsError = false;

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
        if (provider.features.appManagement &&
            provider.watchAppCatalog == null) {
          unawaited(provider.getWatchApps());
        }
      }
    });
  }

  bool _isActiveLayoutSession(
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
    if ((_layoutSubmitting || _pendingLayoutRequestId != null) &&
        !_isActiveLayoutSession(provider, _submittedLayoutSession)) {
      setState(() {
        _layoutSubmitting = false;
        _pendingLayoutRequestId = null;
        _submittedLayoutSession = null;
        _layoutStatusMessage = null;
        _layoutStatusIsError = false;
      });
    }
  }

  void _handleOperationStatus(Map<String, dynamic> event) {
    if (!mounted || _pendingLayoutRequestId == null) return;
    if (event['requestId'] != _pendingLayoutRequestId) return;
    final status = event['status'];
    if (status is! String) return;
    final s = Strings.of(context);
    switch (status) {
      case 'HAL_ACCEPTED':
      case 'IDS_QUEUED':
        setState(() {
          _layoutStatusMessage = s.appPrefsStatusQueued;
          _layoutStatusIsError = false;
        });
      case 'APP_ACK_RECEIVED':
      case 'APP_RESPONSE_RECEIVED':
        setState(() {
          _pendingLayoutRequestId = null;
          _layoutSubmitting = false;
          _submittedLayoutSession = null;
          _layoutStatusMessage = s.appPrefsStatusConfirmed;
          _layoutStatusIsError = false;
        });
        unawaited(
          context.read<WatchProvider>().getWatchAppPreferences(force: true),
        );
      case 'REJECTED':
        setState(() {
          _pendingLayoutRequestId = null;
          _layoutSubmitting = false;
          _submittedLayoutSession = null;
          _layoutStatusMessage = s.appPrefsStatusRejected;
          _layoutStatusIsError = true;
        });
      case 'FAILED':
      case 'EXPIRED':
      case 'UNKNOWN':
        setState(() {
          _pendingLayoutRequestId = null;
          _layoutSubmitting = false;
          _submittedLayoutSession = null;
          _layoutStatusMessage = s.appPrefsStatusFailed;
          _layoutStatusIsError = true;
        });
    }
  }

  Future<void> _submitLayoutDelta(String? payloadJson) async {
    if (_layoutSubmitting || payloadJson == null) return;
    final s = Strings.of(context);
    final provider = context.read<WatchProvider>();
    final snap = provider.watchAppPrefsSnapshot;
    final submittedSession = provider.activeWatchAppPrefsSession;
    if (snap == null ||
        !snap.live ||
        !snap.canEdit ||
        submittedSession == null ||
        !_isActiveLayoutSession(provider, submittedSession)) {
      return;
    }
    setState(() {
      _layoutSubmitting = true;
      _pendingLayoutRequestId = null;
      _submittedLayoutSession = submittedSession;
      _layoutStatusMessage = null;
      _layoutStatusIsError = false;
    });
    final receipt = await provider.updateWatchAppPreferences(payloadJson);
    if (!mounted) return;
    if (!_isActiveLayoutSession(provider, submittedSession)) {
      setState(() {
        _layoutSubmitting = false;
        _pendingLayoutRequestId = null;
        _submittedLayoutSession = null;
        _layoutStatusMessage = null;
        _layoutStatusIsError = false;
      });
      return;
    }
    if (receipt.status == 'QUEUED' && receipt.requestId != null) {
      setState(() {
        _pendingLayoutRequestId = receipt.requestId;
        _layoutStatusMessage = s.appPrefsStatusQueued;
        _layoutStatusIsError = false;
      });
      return;
    }
    setState(() {
      _layoutSubmitting = false;
      _pendingLayoutRequestId = null;
      _submittedLayoutSession = null;
      _layoutStatusIsError = true;
      _layoutStatusMessage = receipt.status == 'REJECTED'
          ? s.appPrefsStatusRejected
          : s.appPrefsStatusUnavailable;
    });
  }

  String _appDisplayName(
    String bundleId,
    WatchAppCatalog? catalog,
    Locale locale,
  ) {
    final app = catalog?.findInstalled(bundleId);
    if (app != null) return app.resolvedName(locale);
    return bundleId;
  }

  Future<void> _pickFavoriteToAdd(
    WatchAppPreferencesSnapshot prefs,
    WatchAppCatalog? catalog,
    Locale locale,
  ) async {
    final s = Strings.of(context);
    final current = prefs.favorites.bundleIds;
    final candidateIds = <String>[];
    final seen = <String>{...current};
    if (catalog != null) {
      for (final app in catalog.installed) {
        if (seen.add(app.bundleId)) candidateIds.add(app.bundleId);
      }
    }
    for (final node in prefs.iconPositions.nodes) {
      if (seen.add(node.bundleId)) candidateIds.add(node.bundleId);
    }
    if (candidateIds.isEmpty) return;
    candidateIds.sort(
      (a, b) => _appDisplayName(a, catalog, locale).toLowerCase().compareTo(
        _appDisplayName(b, catalog, locale).toLowerCase(),
      ),
    );
    final chosen = await showCupertinoModalPopup<String>(
      context: context,
      builder: (sheetCtx) => CupertinoActionSheet(
        title: Text(s.appLayoutAddFavorite),
        actions: [
          for (final bid in candidateIds.take(40))
            CupertinoActionSheetAction(
              onPressed: () => Navigator.of(sheetCtx).pop(bid),
              child: Text(_appDisplayName(bid, catalog, locale)),
            ),
        ],
        cancelButton: CupertinoActionSheetAction(
          onPressed: () => Navigator.of(sheetCtx).pop(),
          child: Text(s.cancel),
        ),
      ),
    );
    if (chosen == null || !mounted) return;
    final provider = context.read<WatchProvider>();
    final latest = provider.watchAppPrefsSnapshot;
    if (!provider.device.isConnected ||
        latest == null ||
        !latest.live ||
        !latest.canEdit) {
      return;
    }
    final latestIds = latest.favorites.bundleIds;
    if (latestIds.contains(chosen) ||
        latestIds.length >= latest.favorites.maxFavorites) {
      return;
    }
    final next = <String>[...latestIds, chosen];
    await _submitLayoutDelta(
      WatchAppPreferencesSnapshot.encodeFavoritesDelta(next),
    );
  }

  @override
  void dispose() {
    _provider?.removeListener(_handleSessionChanged);
    unawaited(_opSub?.cancel());
    super.dispose();
  }

  Widget _buildPreviewSection(
    AppLocalizations s,
    _AppViewSlice slice,
    WatchProvider provider, {
    required bool interactive,
    required AppleWatchFinish finish,
  }) {
    return ListenableBuilder(
      listenable: watchSettingsController,
      builder: (context, _) {
        final effectiveMode = watchSettingsController.effectiveInt(
          NativeWatchSetting.appViewMode,
          slice.settings,
        );
        return IosListSection(
          children: [
            Padding(
              padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 18),
              child: LayoutBuilder(
                builder: (context, constraints) {
                  final cardWidth = ((constraints.maxWidth - 12) / 2).clamp(
                    100.0,
                    220.0,
                  );
                  final screenWidth =
                      AppleWatchCaseFrame.screenWidthForOuterWidth(
                        (cardWidth * 0.72).clamp(64.0, 108.0),
                      );
                  return Row(
                    children: [
                      Expanded(
                        child: AppViewPreviewCard(
                          key: const ValueKey('app_view_card_grid'),
                          label: s.appViewGrid,
                          selected: effectiveMode == _gridViewMode,
                          enabled: interactive,
                          finish: finish,
                          screenWidth: screenWidth,
                          onTap: interactive
                              ? () => unawaited(
                                  watchSettingsController.setValue(
                                    provider,
                                    NativeWatchSetting.appViewMode,
                                    _gridViewMode,
                                  ),
                                )
                              : null,
                          screen: const GridViewWatchArt(),
                        ),
                      ),
                      const SizedBox(width: 12),
                      Expanded(
                        child: AppViewPreviewCard(
                          key: const ValueKey('app_view_card_list'),
                          label: s.appViewList,
                          selected: effectiveMode == _listViewMode,
                          enabled: interactive,
                          finish: finish,
                          screenWidth: screenWidth,
                          onTap: interactive
                              ? () => unawaited(
                                  watchSettingsController.setValue(
                                    provider,
                                    NativeWatchSetting.appViewMode,
                                    _listViewMode,
                                  ),
                                )
                              : null,
                          screen: const ListViewWatchArt(),
                        ),
                      ),
                    ],
                  );
                },
              ),
            ),
          ],
        );
      },
    );
  }

  Widget _buildFavoritesSection(
    AppLocalizations s,
    Locale locale,
    WatchAppPreferencesSnapshot? prefs,
    WatchAppCatalog? catalog,
    WatchFavoriteAppsPreferences favorites, {
    required bool canEditLayout,
  }) {
    return IosListSection(
      header: s.appLayoutFavoritesHeader,
      footer: s.appLayoutFavoritesFooter(favorites.maxFavorites),
      children: [
        if (favorites.bundleIds.isEmpty)
          IosListTile(title: s.appLayoutFavoritesEmpty, showChevron: false)
        else
          for (var i = 0; i < favorites.bundleIds.length; i++)
            IosListTile(
              key: ValueKey('favorite_row_${favorites.bundleIds[i]}'),
              title: _appDisplayName(favorites.bundleIds[i], catalog, locale),
              subtitle: catalog?.findInstalled(favorites.bundleIds[i]) != null
                  ? favorites.bundleIds[i]
                  : null,
              showChevron: false,
              trailing: Row(
                mainAxisSize: MainAxisSize.min,
                children: [
                  CupertinoButton(
                    key: ValueKey('favorite_up_${favorites.bundleIds[i]}'),
                    padding: const EdgeInsets.symmetric(horizontal: 4),
                    minimumSize: const Size(28, 28),
                    onPressed: canEditLayout && i > 0
                        ? () {
                            final next = List<String>.of(favorites.bundleIds);
                            final item = next.removeAt(i);
                            next.insert(i - 1, item);
                            unawaited(
                              _submitLayoutDelta(
                                WatchAppPreferencesSnapshot
                                    .encodeFavoritesDelta(next),
                              ),
                            );
                          }
                        : null,
                    child: Icon(
                      CupertinoIcons.chevron_up,
                      size: 16,
                      semanticLabel: s.appLayoutMoveUp,
                    ),
                  ),
                  CupertinoButton(
                    key: ValueKey('favorite_down_${favorites.bundleIds[i]}'),
                    padding: const EdgeInsets.symmetric(horizontal: 4),
                    minimumSize: const Size(28, 28),
                    onPressed:
                        canEditLayout && i + 1 < favorites.bundleIds.length
                        ? () {
                            final next = List<String>.of(favorites.bundleIds);
                            final item = next.removeAt(i);
                            next.insert(i + 1, item);
                            unawaited(
                              _submitLayoutDelta(
                                WatchAppPreferencesSnapshot
                                    .encodeFavoritesDelta(next),
                              ),
                            );
                          }
                        : null,
                    child: Icon(
                      CupertinoIcons.chevron_down,
                      size: 16,
                      semanticLabel: s.appLayoutMoveDown,
                    ),
                  ),
                  CupertinoButton(
                    key: ValueKey('favorite_remove_${favorites.bundleIds[i]}'),
                    padding: const EdgeInsets.symmetric(horizontal: 4),
                    minimumSize: const Size(28, 28),
                    onPressed: canEditLayout
                        ? () {
                            final next = List<String>.of(favorites.bundleIds)
                              ..removeAt(i);
                            unawaited(
                              _submitLayoutDelta(
                                WatchAppPreferencesSnapshot
                                    .encodeFavoritesDelta(next),
                              ),
                            );
                          }
                        : null,
                    child: Icon(
                      CupertinoIcons.minus_circle_fill,
                      size: 18,
                      color: canEditLayout
                          ? IosColors.systemRed
                          : IosColors.systemGray2,
                      semanticLabel: s.appLayoutRemove,
                    ),
                  ),
                ],
              ),
            ),
        if (canEditLayout &&
            prefs != null &&
            favorites.bundleIds.length < favorites.maxFavorites)
          IosListTile(
            key: const ValueKey('favorite_add_row'),
            title: s.appLayoutAddFavorite,
            icon: CupertinoIcons.plus_circle_fill,
            iconBackgroundColor: IosColors.systemGreen,
            onTap: () => unawaited(_pickFavoriteToAdd(prefs, catalog, locale)),
          ),
      ],
    );
  }

  Widget _buildArrangementSection(
    AppLocalizations s,
    Locale locale,
    WatchAppCatalog? catalog,
    List<WatchIconPositionNode> iconNodes, {
    required bool appPrefsLoading,
    required bool canEditLayout,
  }) {
    return IosListSection(
      header: s.appLayoutArrangementHeader,
      footer: s.appLayoutArrangementFooter,
      children: [
        if (iconNodes.isEmpty)
          IosListTile(
            title: s.appLayoutArrangementEmpty,
            showChevron: false,
            trailing: appPrefsLoading
                ? const CupertinoActivityIndicator(radius: 8)
                : null,
          )
        else
          for (var i = 0; i < iconNodes.length; i++)
            IosListTile(
              key: ValueKey('icon_row_${iconNodes[i].bundleId}'),
              title: _appDisplayName(iconNodes[i].bundleId, catalog, locale),
              subtitle: catalog?.findInstalled(iconNodes[i].bundleId) != null
                  ? iconNodes[i].bundleId
                  : null,
              showChevron: false,
              trailing: Row(
                mainAxisSize: MainAxisSize.min,
                children: [
                  CupertinoButton(
                    key: ValueKey('icon_move_up_${iconNodes[i].bundleId}'),
                    padding: const EdgeInsets.symmetric(horizontal: 4),
                    minimumSize: const Size(28, 28),
                    onPressed: canEditLayout && i > 0
                        ? () => unawaited(
                            _submitLayoutDelta(
                              WatchAppPreferencesSnapshot.encodeIconMoveDelta(
                                moveBundleId: iconNodes[i].bundleId,
                                toIndex: i - 1,
                              ),
                            ),
                          )
                        : null,
                    child: Icon(
                      CupertinoIcons.chevron_up,
                      size: 16,
                      semanticLabel: s.appLayoutMoveUp,
                    ),
                  ),
                  CupertinoButton(
                    key: ValueKey('icon_move_down_${iconNodes[i].bundleId}'),
                    padding: const EdgeInsets.symmetric(horizontal: 4),
                    minimumSize: const Size(28, 28),
                    onPressed: canEditLayout && i + 1 < iconNodes.length
                        ? () => unawaited(
                            _submitLayoutDelta(
                              WatchAppPreferencesSnapshot.encodeIconMoveDelta(
                                moveBundleId: iconNodes[i].bundleId,
                                toIndex: i + 1,
                              ),
                            ),
                          )
                        : null,
                    child: Icon(
                      CupertinoIcons.chevron_down,
                      size: 16,
                      semanticLabel: s.appLayoutMoveDown,
                    ),
                  ),
                ],
              ),
            ),
      ],
    );
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final locale = Localizations.localeOf(context);
    final slice = context.select<WatchProvider, _AppViewSlice>(
      (p) => (
        settings: p.nativeSettings,
        hasPair: p.hasPair,
        connected: p.device.isConnected,
        features: p.features,
        appPrefs: p.watchAppPrefsSnapshot,
        appPrefsLoading: p.watchAppPrefsLoading,
        appCatalog: p.watchAppCatalog,
      ),
    );
    final provider = context.read<WatchProvider>();
    final supported = slice.features.watchSettings || !slice.features.known;
    final interactive = canEditWatchSettings(provider);
    final finish = AppleWatchFinish.maybeOf(context);
    final bottomClearance = LiquidGlassChromeScope.bottomClearanceOf(context);
    final prefs = slice.appPrefs;
    final canEditLayout =
        slice.features.appLayout &&
        slice.connected &&
        prefs != null &&
        prefs.live &&
        prefs.canEdit &&
        !_layoutSubmitting;
    final favorites =
        prefs?.favorites ?? const WatchFavoriteAppsPreferences();
    final iconNodes = prefs?.iconPositions.nodes ?? const [];

    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(
        title: s.appViewTitle,
        previousPageTitle: s.myWatch,
      ),
      child: ListView(
        padding: EdgeInsets.only(
          top: MediaQuery.paddingOf(context).top + 66,
          bottom: bottomClearance,
        ),
        children: [
          WatchSettingStatusBanner(
            controller: watchSettingsController,
            hasPair: slice.hasPair,
            supported: supported,
          ),
          _buildPreviewSection(
            s,
            slice,
            provider,
            interactive: interactive,
            finish: finish,
          ),
          WatchSettingRadioSection<int>(
            setting: NativeWatchSetting.appViewMode,
            controller: watchSettingsController,
            settings: slice.settings,
            provider: provider,
            footer: s.appViewFooter,
            options: [
              WatchSettingOption(value: _gridViewMode, title: s.appViewGrid),
              WatchSettingOption(value: _listViewMode, title: s.appViewList),
            ],
          ),
          WatchSettingRadioSection<int>(
            header: s.appSwitcherHeader,
            footer: s.appSwitcherFooter,
            setting: NativeWatchSetting.appSwitcherMode,
            controller: watchSettingsController,
            settings: slice.settings,
            provider: provider,
            options: [
              WatchSettingOption(
                value: _switcherFavorites,
                title: s.appSwitcherFavorites,
              ),
              WatchSettingOption(
                value: _switcherRecents,
                title: s.appSwitcherRecents,
              ),
            ],
          ),
          if (slice.features.appLayout) ...[
            if (_layoutStatusMessage != null)
              WatchStatusBanner(
                icon: _layoutStatusIsError
                    ? CupertinoIcons.exclamationmark_triangle_fill
                    : CupertinoIcons.checkmark_circle_fill,
                tint: _layoutStatusIsError
                    ? IosColors.systemRed
                    : IosColors.systemGreen,
                text: _layoutStatusMessage!,
                leading: _pendingLayoutRequestId != null
                    ? const CupertinoActivityIndicator(radius: 8)
                    : null,
              ),
            if (!slice.connected && prefs != null)
              WatchStatusBanner(
                icon: CupertinoIcons.wifi_slash,
                tint: IosColors.systemOrange,
                text: s.appPrefsOfflineBanner,
              ),
            _buildFavoritesSection(
              s,
              locale,
              prefs,
              slice.appCatalog,
              favorites,
              canEditLayout: canEditLayout,
            ),
            _buildArrangementSection(
              s,
              locale,
              slice.appCatalog,
              iconNodes,
              appPrefsLoading: slice.appPrefsLoading,
              canEditLayout: canEditLayout,
            ),
          ],
        ],
      ),
    );
  }
}
