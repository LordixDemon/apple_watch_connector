import 'dart:async';
import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../models/native_watch_settings.dart';
import '../../models/watch_app_preferences.dart';
import '../../models/watch_features.dart';
import '../../providers/watch_provider.dart';
import '../../theme/companion_spacing.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_nav_bar.dart';
import '../../widgets/liquid_glass/liquid_glass_tab_bar.dart';
import '../../widgets/watch_settings_controls.dart';

typedef _DisplaySlice = ({
  NativeWatchSettings settings,
  bool hasPair,
  bool connected,
  WatchFeatures features,
  WatchAppPreferencesSnapshot? appPrefs,
});

/// Native Apple Watch Display & Brightness settings screen (`NanoPreferencesSync`).
class DisplayBrightnessScreen extends StatefulWidget {
  const DisplayBrightnessScreen({super.key});

  @override
  State<DisplayBrightnessScreen> createState() =>
      _DisplayBrightnessScreenState();
}

class _DisplayBrightnessScreenState extends State<DisplayBrightnessScreen>
    with WatchSettingsScreenControllerMixin<DisplayBrightnessScreen> {
  WatchProvider? _provider;
  StreamSubscription<Map<String, dynamic>>? _opSub;
  bool _prefSubmitting = false;
  String? _prefRequestId;
  ({String pair, String epoch})? _submittedPrefSession;
  String? _prefStatusMessage;
  bool _prefStatusIsError = false;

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
        unawaited(provider.getWatchAppPreferences());
      }
    });
  }

  bool _isActivePrefSession(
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
    if ((_prefSubmitting || _prefRequestId != null) &&
        !_isActivePrefSession(provider, _submittedPrefSession)) {
      setState(() {
        _prefSubmitting = false;
        _prefRequestId = null;
        _submittedPrefSession = null;
        _prefStatusMessage = null;
        _prefStatusIsError = false;
      });
    }
  }

  void _handleOperationStatus(Map<String, dynamic> event) {
    if (!mounted || _prefRequestId == null) return;
    if (event['requestId'] != _prefRequestId) return;
    final status = event['status'];
    if (status is! String) return;
    final s = Strings.of(context);
    switch (status) {
      case 'HAL_ACCEPTED':
      case 'IDS_QUEUED':
        setState(() {
          _prefStatusMessage = s.appPrefsStatusQueued;
          _prefStatusIsError = false;
        });
      case 'APP_ACK_RECEIVED':
      case 'APP_RESPONSE_RECEIVED':
        setState(() {
          _prefRequestId = null;
          _prefSubmitting = false;
          _submittedPrefSession = null;
          _prefStatusMessage = s.appPrefsStatusConfirmed;
          _prefStatusIsError = false;
        });
        unawaited(
          context.read<WatchProvider>().getWatchAppPreferences(force: true),
        );
      case 'REJECTED':
        setState(() {
          _prefRequestId = null;
          _prefSubmitting = false;
          _submittedPrefSession = null;
          _prefStatusMessage = s.appPrefsStatusRejected;
          _prefStatusIsError = true;
        });
      case 'FAILED':
      case 'EXPIRED':
      case 'UNKNOWN':
        setState(() {
          _prefRequestId = null;
          _prefSubmitting = false;
          _submittedPrefSession = null;
          _prefStatusMessage = s.appPrefsStatusFailed;
          _prefStatusIsError = true;
        });
    }
  }

  Future<void> _submitPrefDelta(String? payloadJson) async {
    if (_prefSubmitting || payloadJson == null) return;
    final s = Strings.of(context);
    final provider = context.read<WatchProvider>();
    final snap = provider.watchAppPrefsSnapshot;
    final submittedSession = provider.activeWatchAppPrefsSession;
    if (snap == null ||
        !snap.live ||
        !snap.canEdit ||
        submittedSession == null ||
        !_isActivePrefSession(provider, submittedSession)) {
      return;
    }
    setState(() {
      _prefSubmitting = true;
      _prefRequestId = null;
      _submittedPrefSession = submittedSession;
      _prefStatusMessage = null;
      _prefStatusIsError = false;
    });
    final receipt = await provider.updateWatchAppPreferences(payloadJson);
    if (!mounted) return;
    if (!_isActivePrefSession(provider, submittedSession)) {
      setState(() {
        _prefSubmitting = false;
        _prefRequestId = null;
        _submittedPrefSession = null;
        _prefStatusMessage = null;
        _prefStatusIsError = false;
      });
      return;
    }
    if (receipt.status == 'QUEUED' && receipt.requestId != null) {
      setState(() {
        _prefRequestId = receipt.requestId;
        _prefStatusMessage = s.appPrefsStatusQueued;
        _prefStatusIsError = false;
      });
      return;
    }
    setState(() {
      _prefSubmitting = false;
      _prefRequestId = null;
      _submittedPrefSession = null;
      _prefStatusIsError = true;
      _prefStatusMessage = receipt.status == 'REJECTED'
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

  static const Map<String, ({String badge, double previewFontSize})>
  _textSizeStyles = {
    'UICTContentSizeCategoryXS': (badge: 'XS', previewFontSize: 12.0),
    'UICTContentSizeCategoryS': (badge: 'S', previewFontSize: 13.0),
    'UICTContentSizeCategoryL': (badge: 'L', previewFontSize: 14.5),
    'UICTContentSizeCategoryXL': (badge: 'XL', previewFontSize: 16.0),
    'UICTContentSizeCategoryXXL': (badge: 'XXL', previewFontSize: 17.5),
    'UICTContentSizeCategoryXXXL': (badge: 'XXXL', previewFontSize: 19.0),
    'UICTContentSizeCategoryAccessibilityM': (
      badge: 'AX M',
      previewFontSize: 20.5,
    ),
    'UICTContentSizeCategoryAccessibilityL': (
      badge: 'AX L',
      previewFontSize: 22.0,
    ),
    'UICTContentSizeCategoryAccessibilityXL': (
      badge: 'AX XL',
      previewFontSize: 24.0,
    ),
  };

  String _brightnessLabel(AppLocalizations s, Object value) => switch (value) {
    0 => s.displayBrightnessLow,
    1 => s.displayBrightnessMedium,
    2 => s.displayBrightnessHigh,
    _ => s.displayBrightnessMedium,
  };

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final slice = context.select<WatchProvider, _DisplaySlice>(
      (p) => (
        settings: p.nativeSettings,
        hasPair: p.hasPair,
        connected: p.device.isConnected,
        features: p.features,
        appPrefs: p.watchAppPrefsSnapshot,
      ),
    );
    final provider = context.read<WatchProvider>();
    final supported = slice.features.watchSettings || !slice.features.known;
    final bottomClearance = LiquidGlassChromeScope.bottomClearanceOf(context);
    final brightnessValues = NativeWatchSetting.brightnessLevel.allowedInts!;
    final textSizeValues = NativeWatchSetting.textSize.allowedStrings!;
    final prefs = slice.appPrefs;
    final canEditPrefs =
        slice.features.appLayout &&
        slice.connected &&
        prefs != null &&
        prefs.live &&
        prefs.canEdit &&
        !_prefSubmitting;
    final bp =
        prefs?.backlightPrivacy ?? const WatchBacklightPrivacyPreferences();
    final la =
        prefs?.liveActivities ?? const WatchLiveActivitiesPreferences();

    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(
        title: s.displayBrightnessTitle,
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
          IosListSection(
            header: s.displayBrightnessHeader,
            children: [
              WatchSettingSliderRow.discrete(
                key: const ValueKey('display_brightness_slider'),
                setting: NativeWatchSetting.brightnessLevel,
                controller: watchSettingsController,
                settings: slice.settings,
                provider: provider,
                discreteValues: brightnessValues,
                defaultIndex: 1,
                leading: const Icon(
                  CupertinoIcons.sun_min_fill,
                  color: IosColors.secondaryLabel,
                  size: 18,
                ),
                trailing: const Icon(
                  CupertinoIcons.sun_max_fill,
                  color: IosColors.label,
                  size: 22,
                ),
                valueLabelBuilder: (value) => _brightnessLabel(s, value),
              ),
            ],
          ),
          ListenableBuilder(
            listenable: watchSettingsController,
            builder: (context, _) {
              final alwaysOn = watchSettingsController.effectiveBool(
                NativeWatchSetting.alwaysOnDisplay,
                slice.settings,
              );
              return IosListSection(
                header: s.alwaysOnDisplay,
                footer: s.displayAlwaysOnFooter,
                children: [
                  WatchSettingSwitchRow(
                    setting: NativeWatchSetting.alwaysOnDisplay,
                    title: s.alwaysOnDisplay,
                    controller: watchSettingsController,
                    settings: slice.settings,
                    provider: provider,
                  ),
                  WatchSettingSwitchRow(
                    setting: NativeWatchSetting.alwaysOnHideComplications,
                    title: s.displayAlwaysOnHideComplications,
                    controller: watchSettingsController,
                    settings: slice.settings,
                    provider: provider,
                    enabled: alwaysOn != false,
                  ),
                ],
              );
            },
          ),
          IosListSection(
            header: s.displayTextSize,
            children: [
              WatchSettingSliderRow.discrete(
                key: const ValueKey('display_text_size_slider'),
                setting: NativeWatchSetting.textSize,
                controller: watchSettingsController,
                settings: slice.settings,
                provider: provider,
                discreteValues: textSizeValues,
                defaultIndex: 2,
                leading: const Text(
                  'A',
                  style: TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 13,
                    fontWeight: FontWeight.w500,
                  ),
                ),
                trailing: const Text(
                  'A',
                  style: TextStyle(
                    color: IosColors.label,
                    fontSize: 22,
                    fontWeight: FontWeight.w500,
                  ),
                ),
                valueLabelBuilder: (value) =>
                    _textSizeStyles[value]?.badge ?? value.toString(),
                previewBuilder: (context, value) {
                  final bold =
                      watchSettingsController.effectiveBool(
                        NativeWatchSetting.boldText,
                        slice.settings,
                      ) ==
                      true;
                  final previewSize =
                      _textSizeStyles[value]?.previewFontSize ?? 14.5;
                  return Text(
                    s.displayTextSizePreview,
                    style: TextStyle(
                      color: IosColors.secondaryLabel,
                      fontSize: previewSize,
                      fontWeight: bold ? FontWeight.w700 : FontWeight.w400,
                      height: 1.32,
                    ),
                  );
                },
              ),
              WatchSettingSwitchRow(
                setting: NativeWatchSetting.boldText,
                title: s.boldText,
                controller: watchSettingsController,
                settings: slice.settings,
                provider: provider,
              ),
            ],
          ),
          IosListSection(
            header: s.displayWakeSection,
            children: [
              WatchSettingSwitchRow(
                setting: NativeWatchSetting.wakeOnWristRaise,
                title: s.wakeOnWristRaise,
                controller: watchSettingsController,
                settings: slice.settings,
                provider: provider,
              ),
              WatchSettingSwitchRow(
                setting: NativeWatchSetting.wakeOnCrownUp,
                title: s.displayWakeOnCrownUp,
                controller: watchSettingsController,
                settings: slice.settings,
                provider: provider,
              ),
            ],
          ),
          WatchSettingRadioSection<int>(
            header: s.displayWakeDuration,
            footer: s.displayWakeDurationFooter,
            setting: NativeWatchSetting.wakeDuration,
            controller: watchSettingsController,
            settings: slice.settings,
            provider: provider,
            options: [
              WatchSettingOption(value: 15, title: s.displayWakeFor15Seconds),
              WatchSettingOption(value: 70, title: s.displayWakeFor70Seconds),
            ],
          ),
          if (slice.features.appLayout) ...[
            if (_prefStatusMessage != null)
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
                      if (_prefRequestId != null)
                        const CupertinoActivityIndicator(radius: 8)
                      else
                        Icon(
                          _prefStatusIsError
                              ? CupertinoIcons.exclamationmark_triangle_fill
                              : CupertinoIcons.checkmark_circle_fill,
                          size: 18,
                          color: _prefStatusIsError
                              ? IosColors.systemRed
                              : IosColors.systemGreen,
                        ),
                      const SizedBox(width: 10),
                      Expanded(
                        child: Text(
                          _prefStatusMessage!,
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
              header: s.displayAlwaysOnPrivacyHeader,
              footer: s.displayAlwaysOnPrivacyFooter,
              children: [
                IosListTile(
                  key: const ValueKey('display_global_privacy_app'),
                  title: s.appPrefsHideAppData,
                  showChevron: false,
                  trailing: CupertinoSwitch(
                    value: bp.globalPrivateForApp,
                    activeTrackColor: IosColors.systemGreen,
                    onChanged: canEditPrefs
                        ? (v) => unawaited(
                            _submitPrefDelta(
                              WatchAppPreferencesSnapshot
                                  .encodeBacklightPrivacyGlobalDelta(
                                    privateForApp: v,
                                    privateForNotification:
                                        bp.globalPrivateForNotification,
                                    privateForLiveActivities:
                                        bp.globalPrivateForLiveActivities,
                                  ),
                            ),
                          )
                        : null,
                  ),
                ),
                IosListTile(
                  key: const ValueKey('display_global_privacy_notif'),
                  title: s.appPrefsHideNotifications,
                  showChevron: false,
                  trailing: CupertinoSwitch(
                    value: bp.globalPrivateForNotification,
                    activeTrackColor: IosColors.systemGreen,
                    onChanged: canEditPrefs
                        ? (v) => unawaited(
                            _submitPrefDelta(
                              WatchAppPreferencesSnapshot
                                  .encodeBacklightPrivacyGlobalDelta(
                                    privateForApp: bp.globalPrivateForApp,
                                    privateForNotification: v,
                                    privateForLiveActivities:
                                        bp.globalPrivateForLiveActivities,
                                  ),
                            ),
                          )
                        : null,
                  ),
                ),
                IosListTile(
                  key: const ValueKey('display_global_privacy_la'),
                  title: s.appPrefsHideLiveActivities,
                  showChevron: false,
                  trailing: CupertinoSwitch(
                    value: bp.globalPrivateForLiveActivities,
                    activeTrackColor: IosColors.systemGreen,
                    onChanged: canEditPrefs
                        ? (v) => unawaited(
                            _submitPrefDelta(
                              WatchAppPreferencesSnapshot
                                  .encodeBacklightPrivacyGlobalDelta(
                                    privateForApp: bp.globalPrivateForApp,
                                    privateForNotification:
                                        bp.globalPrivateForNotification,
                                    privateForLiveActivities: v,
                                  ),
                            ),
                          )
                        : null,
                  ),
                ),
              ],
            ),
            IosListSection(
              header: s.displayLiveActivitiesHeader,
              children: [
                IosListTile(
                  key: const ValueKey('display_global_la_allow'),
                  title: s.appPrefsAllowLiveActivities,
                  showChevron: false,
                  trailing: CupertinoSwitch(
                    value: la.globalAllow,
                    activeTrackColor: IosColors.systemGreen,
                    onChanged: canEditPrefs
                        ? (v) => unawaited(
                            _submitPrefDelta(
                              WatchAppPreferencesSnapshot
                                  .encodeLiveActivitiesGlobalDelta(
                                    allow: v,
                                    autoLaunch: la.globalAutoLaunch,
                                  ),
                            ),
                          )
                        : null,
                  ),
                ),
                IosListTile(
                  key: const ValueKey('display_global_la_autolaunch'),
                  title: s.displayAutoLaunchLiveActivities,
                  showChevron: false,
                  trailing: CupertinoSwitch(
                    value: la.globalAutoLaunch,
                    activeTrackColor: IosColors.systemGreen,
                    onChanged: canEditPrefs
                        ? (v) => unawaited(
                            _submitPrefDelta(
                              WatchAppPreferencesSnapshot
                                  .encodeLiveActivitiesGlobalDelta(
                                    allow: la.globalAllow,
                                    autoLaunch: v,
                                  ),
                            ),
                          )
                        : null,
                  ),
                ),
              ],
            ),
          ],
        ],
      ),
    );
  }
}
