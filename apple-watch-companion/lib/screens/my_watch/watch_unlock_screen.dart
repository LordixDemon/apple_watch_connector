import 'dart:async';
import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../providers/watch_provider.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_form_controls.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_subpage_scaffold.dart';
import '../../widgets/watch_status_banner.dart';

enum _WatchUnlockError { insecureDevice, notConnected }

enum _PhoneUnlockError { bridgeUnavailable }

class WatchUnlockScreen extends StatefulWidget {
  const WatchUnlockScreen({super.key});

  @override
  State<WatchUnlockScreen> createState() => _WatchUnlockScreenState();
}

class _WatchUnlockScreenState extends State<WatchUnlockScreen>
    with WidgetsBindingObserver {
  static const Duration _setupPollInterval = Duration(seconds: 1);
  static const Duration _setupPollTimeout = Duration(seconds: 120);
  static const Set<String> _validPromptResults = {
    '',
    'ok',
    'credential',
    'connect',
    'failed',
  };

  bool _loaded = false;
  bool _available = false;
  Map<String, dynamic> _status = const {};
  bool _polling = false;
  bool _actionBusy = false;
  bool _refreshQueued = false;
  bool _preservePhoneErrorOnQueuedRefresh = false;
  int _statusGeneration = 0;

  Timer? _setupPollTimer;
  Timer? _setupTimeoutTimer;
  bool _watchSetupPendingLocal = false;
  bool _watchSetupFailed = false;
  _WatchUnlockError? _watchErrorKind;
  String _promptResult = '';
  _PhoneUnlockError? _phoneUnlockError;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    unawaited(_refresh());
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _stopSetupPoll();
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed && mounted) {
      unawaited(_refresh(force: true));
    }
  }

  bool _flag(String key, {bool defaultValue = false}) {
    final value = _status[key];
    return value is bool ? value : defaultValue;
  }

  void _startSetupPoll() {
    if (_setupPollTimer != null) return;
    _setupPollTimer = Timer.periodic(_setupPollInterval, (_) {
      if (!mounted) return;
      unawaited(_refresh());
    });
    _setupTimeoutTimer = Timer(_setupPollTimeout, () {
      if (!mounted) return;
      _statusGeneration++;
      _stopSetupPoll();
      setState(() {
        _watchSetupPendingLocal = false;
        _watchSetupFailed = true;
        _status = {..._status, 'unlockWatchSetupPending': false};
      });
    });
  }

  void _stopSetupPoll() {
    _setupPollTimer?.cancel();
    _setupPollTimer = null;
    _setupTimeoutTimer?.cancel();
    _setupTimeoutTimer = null;
  }

  void _finishAction() {
    if (!mounted) return;
    setState(() => _actionBusy = false);
    if (_refreshQueued && !_polling) {
      _refreshQueued = false;
      unawaited(_refresh(force: true));
    }
  }

  void _applyStatus(
    Map<String, dynamic> result, {
    required bool clearPhoneError,
  }) {
    _loaded = true;
    if (result['status'] != 'OK') {
      _available = false;
      _status = const {};
      _stopSetupPoll();
      _watchSetupPendingLocal = false;
      _watchSetupFailed = false;
      _watchErrorKind = null;
      _promptResult = '';
      _phoneUnlockError = null;
      _preservePhoneErrorOnQueuedRefresh = false;
      return;
    }

    _available = true;
    _status = Map<String, dynamic>.from(result);
    if (clearPhoneError) {
      _phoneUnlockError = null;
    }
    if ((_watchErrorKind == _WatchUnlockError.notConnected &&
            _flag('watchConnected')) ||
        (_watchErrorKind == _WatchUnlockError.insecureDevice &&
            _flag('phoneDeviceSecure'))) {
      _watchErrorKind = null;
    }

    final rawPrompt = result['lastPromptResult'];
    _promptResult =
        rawPrompt is String && _validPromptResults.contains(rawPrompt)
        ? rawPrompt
        : '';

    final watchEnabled = _flag('unlockWatchEnabled');
    final setupPending = _flag('unlockWatchSetupPending');
    final wasPending = _watchSetupPendingLocal || _setupPollTimer != null;

    if (watchEnabled) {
      _stopSetupPoll();
      _watchSetupPendingLocal = false;
      _watchSetupFailed = false;
      _watchErrorKind = null;
    } else if (setupPending) {
      _watchSetupPendingLocal = true;
      _watchSetupFailed = false;
      _watchErrorKind = null;
      _startSetupPoll();
    } else if (wasPending) {
      _stopSetupPoll();
      _watchSetupPendingLocal = false;
      _watchSetupFailed = true;
    } else {
      _stopSetupPoll();
      _watchSetupPendingLocal = false;
    }
  }

  Future<void> _refresh({bool force = false, bool fromAction = false}) async {
    if (!mounted) return;
    if (_actionBusy && !fromAction) {
      if (force) {
        _refreshQueued = true;
      }
      return;
    }
    if (_polling) {
      if (force) {
        _refreshQueued = true;
        _statusGeneration++;
      }
      return;
    }

    _polling = true;
    _refreshQueued = false;
    final preservePhoneError = force && _preservePhoneErrorOnQueuedRefresh;
    if (force) {
      _preservePhoneErrorOnQueuedRefresh = false;
    }
    final generation = ++_statusGeneration;
    Map<String, dynamic> result;
    try {
      result = await context.read<WatchProvider>().getWatchUnlockStatus();
    } catch (_) {
      result = const {'status': 'UNAVAILABLE'};
    } finally {
      _polling = false;
    }

    if (!mounted) return;
    if (generation == _statusGeneration) {
      setState(
        () => _applyStatus(
          result,
          clearPhoneError: force && !fromAction && !preservePhoneError,
        ),
      );
    }

    if (_refreshQueued && !_actionBusy && mounted) {
      _refreshQueued = false;
      unawaited(_refresh(force: true));
    }
  }

  Future<void> _setUnlockWatchWithPhone(bool enable) async {
    if (_actionBusy || !_available) return;
    final provider = context.read<WatchProvider>();
    _statusGeneration++;
    setState(() {
      _actionBusy = true;
      _watchErrorKind = null;
      _watchSetupFailed = false;
    });

    try {
      if (enable) {
        final status = await provider.startUnlockWatchWithPhone();
        if (!mounted) return;
        _statusGeneration++;
        switch (status) {
          case 'STARTED':
            setState(() {
              _watchSetupPendingLocal = true;
              _watchSetupFailed = false;
              _watchErrorKind = null;
            });
            _startSetupPoll();
          case 'INSECURE_DEVICE':
            _stopSetupPoll();
            setState(() {
              _watchSetupPendingLocal = false;
              _watchErrorKind = _WatchUnlockError.insecureDevice;
            });
          case 'NOT_CONNECTED':
            _stopSetupPoll();
            setState(() {
              _watchSetupPendingLocal = false;
              _watchErrorKind = _WatchUnlockError.notConnected;
            });
          default:
            _stopSetupPoll();
            setState(() {
              _watchSetupPendingLocal = false;
              _watchSetupFailed = true;
            });
        }
      } else {
        final stopped = await provider.stopUnlockWatchWithPhone();
        if (!mounted) return;
        if (stopped) {
          _statusGeneration++;
          _stopSetupPoll();
          setState(() {
            _watchSetupPendingLocal = false;
            _watchSetupFailed = false;
            _watchErrorKind = null;
            _status = {
              ..._status,
              'unlockWatchEnabled': false,
              'unlockWatchSetupPending': false,
            };
          });
          await _refresh(force: true, fromAction: true);
        } else {
          _statusGeneration++;
          setState(() => _watchSetupFailed = true);
        }
      }
    } catch (_) {
      if (mounted) {
        _statusGeneration++;
        if (enable) {
          _stopSetupPoll();
          setState(() {
            _watchSetupPendingLocal = false;
            _watchSetupFailed = true;
          });
        } else {
          setState(() => _watchSetupFailed = true);
        }
      }
    } finally {
      _finishAction();
    }
  }

  Future<void> _setUnlockWatchWhenWorn(bool value) async {
    if (_actionBusy || !_available || !_flag('unlockWatchEnabled')) return;
    final provider = context.read<WatchProvider>();
    _statusGeneration++;
    setState(() => _actionBusy = true);
    try {
      final stored = await provider.setUnlockWatchWhenWorn(value);
      if (!mounted) return;
      if (stored) {
        await _refresh(force: true, fromAction: true);
      }
    } catch (_) {
      // Retain observed Bridge state until next refresh.
    } finally {
      _finishAction();
    }
  }

  void _setPhoneUnlockBridgeUnavailable() {
    _statusGeneration++;
    if (_refreshQueued) {
      _preservePhoneErrorOnQueuedRefresh = true;
    }
    setState(() => _phoneUnlockError = _PhoneUnlockError.bridgeUnavailable);
  }

  Future<void> _setUnlockPhoneWithWatch(bool enable) async {
    if (_actionBusy || !_available) return;
    final provider = context.read<WatchProvider>();
    _statusGeneration++;
    _preservePhoneErrorOnQueuedRefresh = false;
    setState(() {
      _actionBusy = true;
      _promptResult = '';
      _phoneUnlockError = null;
    });

    try {
      if (enable) {
        final opened = await provider.openWatchUnlockPrompt('enable');
        if (!mounted) return;
        if (!opened) {
          _setPhoneUnlockBridgeUnavailable();
        }
      } else {
        final disabled = await provider.disableWatchUnlock();
        if (!mounted) return;
        if (disabled) {
          await _refresh(force: true, fromAction: true);
        } else {
          _setPhoneUnlockBridgeUnavailable();
        }
      }
    } catch (_) {
      if (mounted) {
        _setPhoneUnlockBridgeUnavailable();
      }
    } finally {
      _finishAction();
    }
  }

  Future<void> _confirmAndResetPhoneUnlock() async {
    if (_actionBusy || !_available) return;
    final s = Strings.of(context);
    final confirmed = await showIosConfirmDialog(
      context,
      title: s.unlockPhoneWithWatchReset,
      message: s.unlockPhoneWithWatchResetConfirm,
      confirmLabel: s.reset,
      cancelLabel: s.cancel,
      isDestructive: true,
      confirmKey: const ValueKey('watch_unlock_reset_confirm_button'),
      cancelKey: const ValueKey('watch_unlock_reset_cancel_button'),
    );
    if (!confirmed || !mounted || _actionBusy || !_available) return;

    final provider = context.read<WatchProvider>();
    _statusGeneration++;
    _preservePhoneErrorOnQueuedRefresh = false;
    setState(() {
      _actionBusy = true;
      _promptResult = '';
      _phoneUnlockError = null;
    });

    try {
      final opened = await provider.openWatchUnlockPrompt('reset');
      if (!mounted) return;
      if (!opened) {
        _setPhoneUnlockBridgeUnavailable();
      }
    } catch (_) {
      if (mounted) {
        _setPhoneUnlockBridgeUnavailable();
      }
    } finally {
      _finishAction();
    }
  }

  Widget? _buildPhoneUnlocksWatchBanner(
    AppLocalizations s, {
    required bool setupPending,
    required bool phoneDeviceSecure,
  }) {
    if (_watchErrorKind == _WatchUnlockError.insecureDevice ||
        (_available && !phoneDeviceSecure)) {
      return WatchStatusBanner.feedback(
        key: const ValueKey('watch_unlock_phone_unlocks_watch_banner'),
        text: s.unlockWatchSecurePhoneRequired,
        isError: true,
      );
    }
    if (_watchErrorKind == _WatchUnlockError.notConnected) {
      return WatchStatusBanner.feedback(
        key: const ValueKey('watch_unlock_phone_unlocks_watch_banner'),
        text: s.unlockStatusConnectWatch,
        isError: true,
      );
    }
    if (_watchSetupFailed) {
      return WatchStatusBanner.feedback(
        key: const ValueKey('watch_unlock_phone_unlocks_watch_banner'),
        text: s.unlockWatchWithPhoneSetupFailed,
        isError: true,
      );
    }
    if (setupPending) {
      return WatchStatusBanner.feedback(
        key: const ValueKey('watch_unlock_phone_unlocks_watch_banner'),
        text: s.unlockWatchWithPhoneSetupPrompt,
        isError: false,
        pending: true,
      );
    }
    return null;
  }

  Widget? _buildPhoneUnlockBanner(
    AppLocalizations s, {
    required bool watchUnlockEnabled,
    required bool phoneCredentialRequired,
  }) {
    if (_phoneUnlockError == _PhoneUnlockError.bridgeUnavailable) {
      return WatchStatusBanner.feedback(
        key: const ValueKey('watch_unlock_phone_banner'),
        text: s.bridgeUnavailableHint,
        isError: true,
      );
    }
    if (_promptResult == 'credential') {
      return WatchStatusBanner.feedback(
        key: const ValueKey('watch_unlock_phone_banner'),
        text: s.unlockStatusCredentialCancelled,
        isError: true,
      );
    }
    if (_promptResult == 'connect') {
      return WatchStatusBanner.feedback(
        key: const ValueKey('watch_unlock_phone_banner'),
        text: s.unlockStatusConnectWatch,
        isError: true,
      );
    }
    if (_promptResult == 'failed') {
      return WatchStatusBanner.feedback(
        key: const ValueKey('watch_unlock_phone_banner'),
        text: s.unlockStatusFailed,
        isError: true,
      );
    }
    if (_available && watchUnlockEnabled && phoneCredentialRequired) {
      return WatchStatusBanner.feedback(
        key: const ValueKey('watch_unlock_phone_banner'),
        text: s.unlockStatusPhoneCredentialRequired,
        isError: false,
      );
    }
    return null;
  }

  String? _phoneUnlockSubtitle(
    AppLocalizations s, {
    required bool watchUnlockSupported,
    required bool androidUnlockPrivilege,
    required bool watchUnlockEnabled,
    required bool canEnableWatchUnlock,
    required bool androidTrustAgentActive,
    required bool androidUnlockEligibilityArmed,
    required bool phoneCredentialRequired,
    required bool watchConnected,
    required bool connectBannerVisible,
  }) {
    if (!_available) return null;
    if (!watchUnlockSupported) return s.unlockStatusUnsupportedAndroid;
    if (!androidUnlockPrivilege) return s.unlockStatusNeedsPrivilege;
    if (watchUnlockEnabled) {
      if (phoneCredentialRequired) return null;
      if (androidTrustAgentActive && androidUnlockEligibilityArmed) {
        return s.unlockStatusActive;
      }
      if (!watchConnected) {
        return connectBannerVisible ? null : s.unlockStatusConnectWatch;
      }
      return s.unlockStatusActive;
    }
    if (!canEnableWatchUnlock && !watchConnected && !connectBannerVisible) {
      return s.unlockStatusConnectWatch;
    }
    return null;
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);

    final watchUnlockSupported = _flag('watchUnlockSupported');
    final androidUnlockPrivilege = _flag('androidUnlockPrivilege');
    final watchUnlockEnrolled = _flag('watchUnlockEnrolled');
    final watchUnlockEnabled = _flag('watchUnlockEnabled');
    final canEnableWatchUnlock = _flag('canEnableWatchUnlock');
    final androidTrustAgentActive = _flag('androidTrustAgentActive');
    final androidUnlockEligibilityArmed = _flag(
      'androidUnlockEligibilityArmed',
    );
    final phoneCredentialRequired = _flag('phoneCredentialRequired');
    final watchConnected = _flag('watchConnected');
    final unlockWatchReady = _flag('unlockWatchReady');
    final unlockWatchEnabled = _flag('unlockWatchEnabled');
    final unlockWatchSetupPending =
        _flag('unlockWatchSetupPending') || _watchSetupPendingLocal;
    final unlockWatchWhenWorn = _flag('unlockWatchWhenWorn');
    final phoneDeviceSecure = _flag('phoneDeviceSecure', defaultValue: true);

    final watchBanner = _buildPhoneUnlocksWatchBanner(
      s,
      setupPending: unlockWatchSetupPending,
      phoneDeviceSecure: phoneDeviceSecure,
    );
    final phoneBanner = _buildPhoneUnlockBanner(
      s,
      watchUnlockEnabled: watchUnlockEnabled,
      phoneCredentialRequired: phoneCredentialRequired,
    );
    final connectBannerVisible =
        _watchErrorKind == _WatchUnlockError.notConnected ||
        _promptResult == 'connect';

    final phoneSubtitle = _phoneUnlockSubtitle(
      s,
      watchUnlockSupported: watchUnlockSupported,
      androidUnlockPrivilege: androidUnlockPrivilege,
      watchUnlockEnabled: watchUnlockEnabled,
      canEnableWatchUnlock: canEnableWatchUnlock,
      androidTrustAgentActive: androidTrustAgentActive,
      androidUnlockEligibilityArmed: androidUnlockEligibilityArmed,
      phoneCredentialRequired: phoneCredentialRequired,
      watchConnected: watchConnected,
      connectBannerVisible: connectBannerVisible,
    );
    final phoneSubtitleActive = phoneSubtitle == s.unlockStatusActive;

    final watchSubtitle = !_available
        ? null
        : unlockWatchSetupPending
        ? s.unlockStatusSetupPending
        : (unlockWatchEnabled && unlockWatchReady
              ? s.unlockStatusActive
              : null);
    final watchSubtitleActive = watchSubtitle == s.unlockStatusActive;

    final canTogglePhoneUnlock =
        _available &&
        !_actionBusy &&
        (watchUnlockEnabled ||
            (watchUnlockSupported &&
                androidUnlockPrivilege &&
                canEnableWatchUnlock));
    final showResetRow =
        _available &&
        watchUnlockSupported &&
        androidUnlockPrivilege &&
        (watchUnlockEnrolled || watchUnlockEnabled);

    return IosSubpageScaffold(
      title: s.androidWatchUnlock,
      previousPageTitle: s.myWatch,
      children: [
        if (_loaded && !_available)
          WatchStatusBanner.feedback(
            key: const ValueKey('watch_unlock_unavailable_banner'),
            text: s.bridgeUnavailableHint,
            isError: true,
          ),
        ?watchBanner,
        IosListSection(
          footer: s.unlockWatchWithPhoneSubtitle,
          children: [
            IosListTile(
              title: s.unlockWatchWithPhoneTitle,
              subtitle: watchSubtitle,
              subtitleColor: watchSubtitleActive ? IosColors.systemGreen : null,
              showChevron: false,
              trailing: CupertinoSwitch(
                key: const ValueKey('watch_unlock_phone_unlocks_watch_switch'),
                value: unlockWatchEnabled || unlockWatchSetupPending,
                activeTrackColor: IosColors.systemGreen,
                onChanged: _available && !_actionBusy
                    ? _setUnlockWatchWithPhone
                    : null,
              ),
            ),
            IosListTile(
              title: s.unlockWatchWhenWornTitle,
              subtitle: s.unlockWatchWhenWornSubtitle,
              enabled: _available && unlockWatchEnabled,
              showChevron: false,
              trailing: CupertinoSwitch(
                key: const ValueKey('watch_unlock_when_worn_switch'),
                value: unlockWatchWhenWorn,
                activeTrackColor: IosColors.systemGreen,
                onChanged: _available && !_actionBusy && unlockWatchEnabled
                    ? _setUnlockWatchWhenWorn
                    : null,
              ),
            ),
          ],
        ),
        ?phoneBanner,
        IosListSection(
          footer: s.androidWatchUnlockDetails,
          children: [
            IosListTile(
              title: s.unlockPhoneWithWatchTitle,
              subtitle: phoneSubtitle,
              subtitleColor: phoneSubtitleActive ? IosColors.systemGreen : null,
              showChevron: false,
              trailing: CupertinoSwitch(
                key: const ValueKey('watch_unlock_phone_switch'),
                value: watchUnlockEnabled,
                activeTrackColor: IosColors.systemGreen,
                onChanged: canTogglePhoneUnlock
                    ? _setUnlockPhoneWithWatch
                    : null,
              ),
            ),
            if (showResetRow)
              IosListTile(
                key: const ValueKey('watch_unlock_reset_tile'),
                title: s.unlockPhoneWithWatchReset,
                isDestructive: true,
                showChevron: false,
                enabled: !_actionBusy,
                onTap: !_actionBusy ? _confirmAndResetPhoneUnlock : null,
              ),
          ],
        ),
      ],
    );
  }
}
