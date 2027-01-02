import 'dart:async';
import 'dart:math' as math;
import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../models/software_update_state.dart';
import '../../models/watch_telemetry.dart';
import '../../providers/watch_provider.dart';
import '../../theme/companion_spacing.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/apple_watch_case_frame.dart';
import '../../widgets/ios_filled_button.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_nav_bar.dart';
import '../../widgets/liquid_glass/liquid_glass_tab_bar.dart';

class SoftwareUpdateScreen extends StatefulWidget {
  final String? previousPageTitle;
  const SoftwareUpdateScreen({super.key, this.previousPageTitle});
  @override
  State<SoftwareUpdateScreen> createState() => _SoftwareUpdateScreenState();
}

class _SoftwareUpdateScreenState extends State<SoftwareUpdateScreen> {
  Timer? _poll;
  VoidCallback? _cancelTermsRefresh;
  bool _sending = false;
  String? _receipt;
  String? _termsError;
  String? _lastRestartPair;
  String? _lastRestartVersion;
  String? _lastRestartBuild;
  static const _activePhases = {
    'CHECKING',
    'DOWNLOADING_PREPARING',
    'WAITING_PREPARATION',
    'WAITING_INSTALLATION',
    'INSTALLING',
    'VERIFYING_RESTART',
  };
  static const _unconfirmedResetPhases = {
    'PREPARED',
    'IDLE',
    'AVAILABLE',
    'FAILED',
  };

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted) _refresh();
    });
    _poll = Timer.periodic(const Duration(seconds: 15), (_) {
      if (!mounted || _sending) return;
      final state = context.read<WatchProvider>().softwareUpdate;
      final now = DateTime.now().millisecondsSinceEpoch;
      final actionableStale =
          (state.phase == 'AVAILABLE' || state.phase == 'PREPARED') &&
          !state.fresh(now);
      if (!state.known ||
          _activePhases.contains(state.phase) ||
          actionableStale) {
        _refresh();
        if (actionableStale) setState(() {});
      }
    });
  }

  void _refresh() {
    if (!mounted) return;
    final provider = context.read<WatchProvider>();
    if (provider.softwareUpdate.canQuery) {
      unawaited(
        provider.updateSoftware('querySoftwareUpdate', provider.softwareUpdate),
      );
    }
  }

  @override
  void dispose() {
    _cancelTermsRefresh?.call();
    _poll?.cancel();
    super.dispose();
  }

  void _updateRestartTracking(
    SoftwareUpdateState state, {
    required bool hasPair,
    required String deviceId,
  }) {
    if (!state.available ||
        !hasPair ||
        (state.pair != null && state.pair != _lastRestartPair) ||
        (deviceId.isNotEmpty && deviceId != _lastRestartPair) ||
        (state.connected &&
            !const {
              'VERIFYING_RESTART',
              'INSTALLING',
              'UNKNOWN',
            }.contains(state.phase))) {
      _lastRestartPair = null;
      _lastRestartVersion = null;
      _lastRestartBuild = null;
    }
    if (state.available &&
        hasPair &&
        state.connected &&
        (state.phase == 'VERIFYING_RESTART' || state.phase == 'INSTALLING')) {
      final pair = state.pair ?? (deviceId.isNotEmpty ? deviceId : null);
      if (pair != null && state.targetVersion != null) {
        _lastRestartPair = pair;
        _lastRestartVersion = state.targetVersion;
        _lastRestartBuild = state.targetBuild;
      }
    }
  }

  Future<SoftwareUpdateState?> _awaitFreshAvailableTermsState(
    WatchProvider provider,
    SoftwareUpdateState baseline,
  ) async {
    bool matchesFresh(SoftwareUpdateState s) {
      final now = DateTime.now().millisecondsSinceEpoch;
      return s.canQuery &&
          s.fresh(now) &&
          s.phase == 'AVAILABLE' &&
          s.pair == baseline.pair &&
          s.epoch == baseline.epoch &&
          s.targetBuild != null &&
          s.targetBuild == baseline.targetBuild;
    }

    final current = provider.softwareUpdate;
    if (matchesFresh(current)) return current;
    if (!current.canQuery ||
        current.pair != baseline.pair ||
        current.epoch != baseline.epoch) {
      return null;
    }

    _cancelTermsRefresh?.call();
    final completer = Completer<SoftwareUpdateState?>();
    Timer? timer;
    var cleanedUp = false;
    var listenerAdded = false;
    late final void Function() onProviderChanged;
    late final VoidCallback cancelRefresh;
    cancelRefresh = () {
      if (identical(_cancelTermsRefresh, cancelRefresh)) {
        _cancelTermsRefresh = null;
      }
      if (cleanedUp) return;
      cleanedUp = true;
      timer?.cancel();
      if (listenerAdded) {
        provider.removeListener(onProviderChanged);
      }
      if (!completer.isCompleted) {
        completer.complete(null);
      }
    };
    onProviderChanged = () {
      if (completer.isCompleted) return;
      if (!mounted) {
        cancelRefresh();
        return;
      }
      final next = provider.softwareUpdate;
      if (matchesFresh(next)) {
        completer.complete(next);
      } else if (!next.canQuery ||
          next.pair != baseline.pair ||
          next.epoch != baseline.epoch ||
          (next.fresh(DateTime.now().millisecondsSinceEpoch) &&
              (next.phase != 'AVAILABLE' ||
                  next.targetBuild != baseline.targetBuild))) {
        completer.complete(null);
      }
    };

    _cancelTermsRefresh = cancelRefresh;
    try {
      provider.addListener(onProviderChanged);
      listenerAdded = true;
      timer = Timer(const Duration(seconds: 5), cancelRefresh);
      setState(() {
        _sending = true;
        _receipt = null;
        _termsError = null;
      });
      final queryReceipt = await provider
          .updateSoftware('querySoftwareUpdate', current)
          .timeout(const Duration(seconds: 5), onTimeout: () => 'UNKNOWN');
      if (!mounted) return null;
      onProviderChanged();
      if (queryReceipt != 'QUEUED' && !completer.isCompleted) {
        return null;
      }
      return await completer.future;
    } finally {
      cancelRefresh();
      if (mounted) {
        setState(() => _sending = false);
      }
    }
  }

  Future<void> _send(String method, SoftwareUpdateState baseline) async {
    if (_sending) return;
    final s = Strings.of(context);
    if (method == 'installSoftwareUpdate') {
      final accepted = await showCupertinoDialog<bool>(
        context: context,
        builder: (context) => CupertinoAlertDialog(
          title: Text(s.updateInstall),
          content: Text(
            s.updateConfirm(
              baseline.targetVersion ?? '—',
              baseline.targetBuild ?? '—',
            ),
          ),
          actions: [
            CupertinoDialogAction(
              onPressed: () => Navigator.pop(context, false),
              child: Text(s.cancel),
            ),
            CupertinoDialogAction(
              onPressed: () => Navigator.pop(context, true),
              child: Text(s.updateInstall),
            ),
          ],
        ),
      );
      if (accepted != true || !mounted) return;
    } else if (method == 'resetSoftwareUpdateCheckpoint') {
      final confirmed = await showCupertinoDialog<bool>(
        context: context,
        builder: (context) => CupertinoAlertDialog(
          title: Text(s.updateResetCheckpointTitle),
          content: Text(s.updateResetCheckpointConfirm),
          actions: [
            CupertinoDialogAction(
              onPressed: () => Navigator.pop(context, false),
              child: Text(s.cancel),
            ),
            CupertinoDialogAction(
              isDestructiveAction: true,
              onPressed: () => Navigator.pop(context, true),
              child: Text(s.updateResetCheckpoint),
            ),
          ],
        ),
      );
      if (confirmed != true || !mounted) return;
    }
    setState(() {
      _sending = true;
      _receipt = null;
      _termsError = null;
    });
    String receipt;
    try {
      receipt = await context
          .read<WatchProvider>()
          .updateSoftware(method, baseline)
          .timeout(const Duration(seconds: 20));
    } on TimeoutException {
      receipt = 'UNKNOWN';
    }
    if (!mounted) return;
    setState(() {
      _sending = false;
      _receipt = receipt;
    });
  }

  Future<void> _readTerms(SoftwareUpdateState baseline) async {
    if (_sending) return;
    final s = Strings.of(context);
    setState(() {
      _sending = true;
      _receipt = null;
      _termsError = null;
    });
    String? text;
    try {
      text = await context
          .read<WatchProvider>()
          .readSoftwareUpdateTerms(baseline)
          .timeout(const Duration(seconds: 20));
    } on TimeoutException {
      text = null;
    }
    if (!mounted) return;
    if (text == null || text.isEmpty) {
      setState(() {
        _sending = false;
        _termsError = s.updateTermsLoadFailed;
      });
      return;
    }
    setState(() => _sending = false);
    final agreed = await Navigator.of(context).push<bool>(
      CupertinoPageRoute(
        builder: (routeContext) {
          final rs = Strings.of(routeContext);
          final bottomClearance = LiquidGlassChromeScope.bottomClearanceOf(
            routeContext,
          );
          return CupertinoPageScaffold(
            backgroundColor: IosColors.systemBackground,
            navigationBar: iosNavigationBar(
              title: rs.updateTermsTitle,
              previousPageTitle: rs.softwareUpdate,
            ),
            child: SafeArea(
              bottom: false,
              child: Column(
                children: [
                  Expanded(
                    child: SingleChildScrollView(
                      padding: const EdgeInsets.all(16),
                      child: Text(
                        text!,
                        style: const TextStyle(
                          color: IosColors.label,
                          fontSize: 14,
                          height: 1.45,
                        ),
                      ),
                    ),
                  ),
                  Padding(
                    // Keep the action row above the floating Liquid Glass tab
                    // bar, which otherwise covers and intercepts Cancel/Agree.
                    padding: EdgeInsets.fromLTRB(
                      16,
                      8,
                      16,
                      12 + bottomClearance,
                    ),
                    child: Row(
                      mainAxisAlignment: MainAxisAlignment.spaceEvenly,
                      children: [
                        CupertinoButton(
                          onPressed: () => Navigator.pop(routeContext, false),
                          child: Text(rs.cancel),
                        ),
                        IosFilledButton(
                          onPressed: () => Navigator.pop(routeContext, true),
                          child: Text(rs.updateTermsAgree),
                        ),
                      ],
                    ),
                  ),
                ],
              ),
            ),
          );
        },
      ),
    );
    if (agreed != true || !mounted) return;
    // Reading takes longer than a status stays fresh, so auto-refresh if stale.
    final provider = context.read<WatchProvider>();
    final latest = provider.softwareUpdate;
    final now = DateTime.now().millisecondsSinceEpoch;
    SoftwareUpdateState? acceptTarget = latest;
    if (!latest.fresh(now)) {
      acceptTarget = await _awaitFreshAvailableTermsState(provider, baseline);
      if (!mounted) return;
      if (acceptTarget == null) {
        setState(() => _receipt = 'REJECTED');
        return;
      }
    } else if (latest.phase != 'AVAILABLE' ||
        latest.pair != baseline.pair ||
        latest.targetBuild != baseline.targetBuild) {
      setState(() => _receipt = 'REJECTED');
      return;
    }
    await _send('acceptSoftwareUpdateTerms', acceptTarget);
    if (!mounted) return;
    _refresh();
  }

  String _status(AppLocalizations s, SoftwareUpdateState state) {
    if (!state.available) return s.updateUnavailable;
    if (!state.connected) {
      if (_lastRestartVersion != null) {
        return s.updateRebootingStatus(_lastRestartVersion!);
      }
      return s.updateConnect;
    }
    if (!state.known) return s.updateUnknown;
    return switch (state.phase) {
      'IDLE' =>
        state.scanCompleted ? s.yourAppleWatchSoftwareIsUpToDate : s.updateIdle,
      'CHECKING' => s.checkingForUpdates,
      'AVAILABLE' => s.updateAvailable,
      'DOWNLOADING_PREPARING' => s.updatePreparing,
      'WAITING_PREPARATION' => s.updateWaitingPreparation,
      'PREPARED' => s.updatePrepared,
      'WAITING_INSTALLATION' => s.updateWaitingInstallation,
      'INSTALLING' => s.updateInstalling,
      'VERIFYING_RESTART' => s.updateRestart,
      'COMPLETE' => s.updateComplete,
      'FAILED' => s.updateFailed,
      _ => s.updateUnknown,
    };
  }

  String? _errorHeadline(AppLocalizations s, SoftwareUpdateState state) {
    final domain = state.errorDomain;
    final code = state.errorCode;
    if (domain != null && code != null) {
      return s.updateErrorWithDomain(domain, '$code');
    }
    if (code != null) {
      return s.updateErrorCode('$code');
    }
    return domain;
  }

  String? _errorGuidance(AppLocalizations s, SoftwareUpdateState state) {
    final domain = state.errorDomain;
    final code = state.errorCode;
    if (code == null) return null;
    final isSubError = domain == 'SUBError' || domain == 'SUBErrorDomain';
    if (isSubError && code == 3) {
      return s.updateErrorHintCatalogDownload;
    }
    if (isSubError && code == 34) {
      return s.updateErrorHintCompanionVersion;
    }
    final isMobileAssetError =
        domain != null &&
        (domain == 'MobileAssetError' ||
            domain.startsWith('MobileAssetError.') ||
            domain == 'com.apple.MobileAssetError' ||
            domain.startsWith('com.apple.MobileAssetError.'));
    if (isMobileAssetError && (code == 47 || code == 53 || code == 65)) {
      return s.updateErrorHintMobileAssetNetwork;
    }
    return null;
  }

  String _size(int value) => WatchTelemetry.formatBytes(value);

  String _formatVersion(String version, String? build) =>
      build != null && build.isNotEmpty
      ? 'watchOS $version ($build)'
      : 'watchOS $version';

  Widget _buildWatchEmblem(
    SoftwareUpdateState state,
    bool active,
    double? safeProgress, {
    required bool isRebooting,
  }) {
    if (isRebooting) {
      return const DecoratedBox(
        decoration: BoxDecoration(
          gradient: LinearGradient(
            begin: Alignment.topCenter,
            end: Alignment.bottomCenter,
            colors: [Color(0xFF1A1A1E), IosColors.systemBackground],
          ),
        ),
        child: Center(
          child: Icon(
            CupertinoIcons.arrow_2_circlepath,
            size: 22,
            color: IosColors.systemOrange,
          ),
        ),
      );
    }
    if (active && state.connected) {
      if (safeProgress != null) {
        final icon =
            state.phase == 'DOWNLOADING_PREPARING' ||
                state.phase == 'WAITING_PREPARATION'
            ? CupertinoIcons.arrow_down
            : CupertinoIcons.gear_alt_fill;
        // Determinate progress ring repaints only when progress changes (0 FPS
        // idle), avoiding continuous 60 FPS GPU recompositing behind desktop
        // BackdropFilter chrome during multi-hour watchOS downloads.
        return DecoratedBox(
          decoration: const BoxDecoration(
            gradient: LinearGradient(
              begin: Alignment.topCenter,
              end: Alignment.bottomCenter,
              colors: [Color(0xFF1A1A1E), IosColors.systemBackground],
            ),
          ),
          child: Center(
            child: RepaintBoundary(
              child: SizedBox(
                width: 34,
                height: 34,
                child: CustomPaint(
                  painter: _WatchUpdateProgressRingPainter(
                    progress: safeProgress,
                  ),
                  child: Center(
                    child: Icon(icon, size: 15, color: IosColors.systemOrange),
                  ),
                ),
              ),
            ),
          ),
        );
      }
      return const ColoredBox(
        color: CupertinoColors.black,
        child: Center(
          child: RepaintBoundary(child: CupertinoActivityIndicator(radius: 11)),
        ),
      );
    }
    final (icon, color) = switch (state.phase) {
      'AVAILABLE' || 'PREPARED' => (
        CupertinoIcons.arrow_down_circle_fill,
        IosColors.systemOrange,
      ),
      'COMPLETE' => (
        CupertinoIcons.checkmark_circle_fill,
        IosColors.systemGreen,
      ),
      'IDLE' when state.scanCompleted && state.connected => (
        CupertinoIcons.checkmark_circle_fill,
        IosColors.systemGreen,
      ),
      'FAILED' => (
        CupertinoIcons.exclamationmark_triangle_fill,
        IosColors.systemRed,
      ),
      _ => (CupertinoIcons.gear_alt_fill, IosColors.secondaryLabel),
    };
    return DecoratedBox(
      decoration: const BoxDecoration(
        gradient: LinearGradient(
          begin: Alignment.topCenter,
          end: Alignment.bottomCenter,
          colors: [Color(0xFF1A1A1E), IosColors.systemBackground],
        ),
      ),
      child: Center(child: Icon(icon, size: 22, color: color)),
    );
  }

  @override
  Widget build(BuildContext context) {
    final (:state, :hasPair, :deviceId) = context.select<
      WatchProvider,
      ({SoftwareUpdateState state, bool hasPair, String deviceId})
    >(
      (p) => (
        state: p.softwareUpdate,
        hasPair: p.hasPair,
        deviceId: p.device.id,
      ),
    );
    _updateRestartTracking(state, hasPair: hasPair, deviceId: deviceId);
    final isRebooting = !state.connected && _lastRestartVersion != null;
    final finish = AppleWatchFinish.maybeOf(context);
    final s = Strings.of(context);
    final now = DateTime.now().millisecondsSinceEpoch;
    final active = _activePhases.contains(state.phase);
    final rawProgress = state.progress;
    final safeProgress = rawProgress != null && rawProgress.isFinite
        ? rawProgress.clamp(0.0, 1.0)
        : null;
    final errorHeadline = _errorHeadline(s, state);
    final errorGuidance = _errorGuidance(s, state);
    final hasUnconfirmedCheckpoint =
        state.installAttempted && _unconfirmedResetPhases.contains(state.phase);
    final canResetCheckpoint = state.canQuery && hasUnconfirmedCheckpoint;
    final hasUpdateDetails =
        state.targetVersion != null ||
        safeProgress != null ||
        state.downloadBytes != null ||
        state.requiredSpaceBytes != null ||
        state.stalled ||
        errorHeadline != null ||
        state.errorDiagnostic != null ||
        hasUnconfirmedCheckpoint ||
        (state.targetBuild != null &&
            !state.termsAccepted &&
            state.phase == 'AVAILABLE');

    final bottomClearance = LiquidGlassChromeScope.bottomClearanceOf(context);
    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(
        title: s.softwareUpdate,
        previousPageTitle: widget.previousPageTitle ?? s.general,
      ),
      child: RepaintBoundary(
        child: ListView(
          padding: EdgeInsets.only(
            top: MediaQuery.paddingOf(context).top + 70,
            bottom: bottomClearance,
          ),
          children: [
            Center(
              child: AppleWatchCaseFrame(
                screenWidth: 52,
                finish: finish,
                showBands: true,
                child: _buildWatchEmblem(
                  state,
                  active,
                  safeProgress,
                  isRebooting: isRebooting,
                ),
              ),
            ),
            const SizedBox(height: 18),
            Padding(
              padding: const EdgeInsets.symmetric(horizontal: 24),
              child: Text(
                _status(s, state),
                textAlign: TextAlign.center,
                style: const TextStyle(
                  color: IosColors.label,
                  fontSize: 20,
                  fontWeight: FontWeight.w700,
                  letterSpacing: -0.45,
                ),
              ),
            ),
            if (state.installedVersion != null)
              Padding(
                padding: const EdgeInsets.fromLTRB(24, 6, 24, 0),
                child: Text(
                  _formatVersion(state.installedVersion!, state.installedBuild),
                  textAlign: TextAlign.center,
                  style: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 15,
                  ),
                ),
              )
            else if (isRebooting)
              Padding(
                padding: const EdgeInsets.fromLTRB(24, 6, 24, 0),
                child: Text(
                  _formatVersion(_lastRestartVersion!, _lastRestartBuild),
                  textAlign: TextAlign.center,
                  style: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 15,
                  ),
                ),
              ),
            if (hasUpdateDetails)
              Padding(
                padding: const EdgeInsets.fromLTRB(
                  CompanionSpacing.pageInset,
                  20,
                  CompanionSpacing.pageInset,
                  0,
                ),
                child: Container(
                  padding: const EdgeInsets.all(16),
                  decoration: BoxDecoration(
                    color: IosColors.secondaryGroupedBackground,
                    borderRadius: BorderRadius.circular(
                      CompanionSpacing.cardRadius,
                    ),
                    border: Border.all(
                      color: IosColors.cardSpecularBorder,
                      width: 0.5,
                    ),
                  ),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.stretch,
                    children: [
                      if (state.targetVersion != null)
                        Text(
                          _formatVersion(
                            state.targetVersion!,
                            state.targetBuild,
                          ),
                          textAlign: TextAlign.center,
                          style: const TextStyle(
                            color: IosColors.label,
                            fontSize: 17,
                            fontWeight: FontWeight.w600,
                            letterSpacing: -0.41,
                          ),
                        ),
                      if (safeProgress != null) ...[
                        const SizedBox(height: 12),
                        ClipRRect(
                          borderRadius: BorderRadius.circular(4),
                          child: SizedBox(
                            height: 6,
                            child: Stack(
                              fit: StackFit.expand,
                              children: [
                                const ColoredBox(
                                  color: IosColors.tertiarySystemBackground,
                                ),
                                FractionallySizedBox(
                                  alignment: Alignment.centerLeft,
                                  widthFactor: safeProgress,
                                  child: const ColoredBox(
                                    color: IosColors.systemOrange,
                                  ),
                                ),
                              ],
                            ),
                          ),
                        ),
                        const SizedBox(height: 8),
                        Text(
                          s.updateStageProgress(
                            (safeProgress * 100).toStringAsFixed(0),
                          ),
                          textAlign: TextAlign.center,
                          style: const TextStyle(
                            color: IosColors.secondaryLabel,
                            fontSize: 13,
                            fontFeatures: [FontFeature.tabularFigures()],
                          ),
                        ),
                      ],
                      if (state.downloadBytes != null)
                        Padding(
                          padding: const EdgeInsets.only(top: 10),
                          child: Text(
                            s.updateDownloadSize(_size(state.downloadBytes!)),
                            style: const TextStyle(
                              color: IosColors.secondaryLabel,
                              fontSize: 14,
                            ),
                          ),
                        ),
                      if (state.requiredSpaceBytes != null)
                        Padding(
                          padding: const EdgeInsets.only(top: 6),
                          child: Text(
                            s.updateRequiredSpace(
                              _size(state.requiredSpaceBytes!),
                            ),
                            style: const TextStyle(
                              color: IosColors.secondaryLabel,
                              fontSize: 14,
                            ),
                          ),
                        ),
                      if (state.stalled)
                        Padding(
                          padding: const EdgeInsets.only(top: 10),
                          child: Text(
                            s.updateStalled,
                            textAlign: TextAlign.center,
                            style: const TextStyle(
                              color: IosColors.systemOrange,
                              fontSize: 13,
                            ),
                          ),
                        ),
                      if (errorHeadline != null)
                        Padding(
                          padding: const EdgeInsets.only(top: 8),
                          child: Text(
                            errorHeadline,
                            textAlign: TextAlign.center,
                            style: const TextStyle(
                              color: IosColors.systemRed,
                              fontSize: 13,
                              fontWeight: FontWeight.w600,
                            ),
                          ),
                        ),
                      if (state.errorDiagnostic != null)
                        Padding(
                          padding: const EdgeInsets.only(top: 4),
                          child: Text(
                            state.errorDiagnostic!,
                            textAlign: TextAlign.center,
                            style: const TextStyle(
                              color: IosColors.secondaryLabel,
                              fontSize: 12,
                              height: 1.35,
                            ),
                          ),
                        ),
                      if (errorGuidance != null)
                        Padding(
                          padding: const EdgeInsets.only(top: 8),
                          child: Text(
                            errorGuidance,
                            textAlign: TextAlign.center,
                            style: const TextStyle(
                              color: IosColors.systemOrange,
                              fontSize: 13,
                              height: 1.35,
                            ),
                          ),
                        ),
                      if (hasUnconfirmedCheckpoint)
                        Padding(
                          padding: const EdgeInsets.only(top: 10),
                          child: Text(
                            s.updateInstallUnconfirmed,
                            style: const TextStyle(
                              color: IosColors.systemOrange,
                              fontSize: 13,
                              height: 1.35,
                            ),
                          ),
                        ),
                      if (canResetCheckpoint)
                        Padding(
                          padding: const EdgeInsets.only(top: 12),
                          child: CupertinoButton(
                            color: IosColors.tertiarySystemBackground,
                            borderRadius: BorderRadius.circular(12),
                            padding: const EdgeInsets.symmetric(
                              vertical: 12,
                              horizontal: 16,
                            ),
                            onPressed: !_sending
                                ? () => _send(
                                    'resetSoftwareUpdateCheckpoint',
                                    state,
                                  )
                                : null,
                            child: Text(
                              s.updateResetCheckpoint,
                              style: const TextStyle(
                                color: IosColors.systemOrange,
                                fontSize: 15,
                                fontWeight: FontWeight.w600,
                              ),
                            ),
                          ),
                        ),
                      if (state.targetBuild != null &&
                          !state.termsAccepted &&
                          state.phase == 'AVAILABLE')
                        Padding(
                          padding: const EdgeInsets.only(top: 12),
                          child: Text(
                            state.termsAvailable
                                ? s.updateTermsReady
                                : (state.supportsOnWatchSoftwareUpdate
                                      ? s.updateTerms
                                      : s.updateTermsLegacyUnavailable),
                            style: const TextStyle(
                              color: IosColors.secondaryLabel,
                              fontSize: 13,
                              height: 1.38,
                            ),
                          ),
                        ),
                    ],
                  ),
                ),
              ),
            if (state.phase == 'AVAILABLE' &&
                !state.termsAccepted &&
                state.termsAvailable &&
                state.targetBuild != null)
              Padding(
                padding: const EdgeInsets.fromLTRB(16, 18, 16, 0),
                child: IosFilledButton(
                  borderRadius: BorderRadius.circular(14),
                  padding: const EdgeInsets.symmetric(
                    vertical: 15,
                    horizontal: 20,
                  ),
                  onPressed: !_sending ? () => _readTerms(state) : null,
                  child: Text(
                    s.updateReadTerms,
                    style: const TextStyle(
                      fontSize: 17,
                      fontWeight: FontWeight.w600,
                      letterSpacing: -0.41,
                    ),
                  ),
                ),
              ),
            if (state.phase == 'AVAILABLE')
              Padding(
                padding: const EdgeInsets.fromLTRB(16, 18, 16, 0),
                child: IosFilledButton(
                  borderRadius: BorderRadius.circular(14),
                  padding: const EdgeInsets.symmetric(
                    vertical: 15,
                    horizontal: 20,
                  ),
                  onPressed: !_sending && state.canDownload(now)
                      ? () => _send('downloadSoftwareUpdate', state)
                      : null,
                  child: Text(
                    s.updateDownload,
                    style: const TextStyle(
                      fontSize: 17,
                      fontWeight: FontWeight.w600,
                      letterSpacing: -0.41,
                    ),
                  ),
                ),
              ),
            if (state.phase == 'PREPARED')
              Padding(
                padding: const EdgeInsets.fromLTRB(16, 18, 16, 0),
                child: IosFilledButton(
                  borderRadius: BorderRadius.circular(14),
                  padding: const EdgeInsets.symmetric(
                    vertical: 15,
                    horizontal: 20,
                  ),
                  onPressed: !_sending && state.canInstall(now)
                      ? () => _send('installSoftwareUpdate', state)
                      : null,
                  child: Text(
                    s.updateInstall,
                    style: const TextStyle(
                      fontSize: 17,
                      fontWeight: FontWeight.w600,
                      letterSpacing: -0.41,
                    ),
                  ),
                ),
              ),
            if (state.phase == 'AVAILABLE' || state.phase == 'PREPARED')
              Padding(
                padding: const EdgeInsets.fromLTRB(
                  CompanionSpacing.pageInset,
                  14,
                  CompanionSpacing.pageInset,
                  0,
                ),
                child: Container(
                  padding: const EdgeInsets.all(12),
                  decoration: BoxDecoration(
                    color: IosColors.secondaryGroupedBackground,
                    borderRadius: BorderRadius.circular(12),
                    border: Border.all(
                      color: IosColors.cardSpecularBorder,
                      width: 0.5,
                    ),
                  ),
                  child: Text(
                    s.updateChecklist,
                    style: const TextStyle(
                      color: IosColors.secondaryLabel,
                      fontSize: 13,
                      height: 1.38,
                    ),
                  ),
                ),
              ),
            IosListSection(
              footer: state.available ? s.updateRequirements : null,
              children: [
                IosListTile(
                  icon: CupertinoIcons.arrow_clockwise,
                  iconBackgroundColor: IosColors.systemOrange,
                  title: s.updateRefresh,
                  showChevron: false,
                  enabled: !_sending && state.canQuery,
                  onTap: !_sending && state.canQuery
                      ? () => _send('querySoftwareUpdate', state)
                      : null,
                ),
                IosListTile(
                  icon: CupertinoIcons.search,
                  iconBackgroundColor: IosColors.systemBlue,
                  title: s.checkAgain,
                  showChevron: false,
                  enabled: !_sending && state.canQuery && !active,
                  onTap: !_sending && state.canQuery && !active
                      ? () => _send('checkSoftwareUpdate', state)
                      : null,
                ),
              ],
            ),
            if (_sending)
              const Padding(
                padding: EdgeInsets.only(top: 12),
                child: RepaintBoundary(child: CupertinoActivityIndicator()),
              ),
            if (_termsError != null)
              Padding(
                padding: const EdgeInsets.fromLTRB(20, 12, 20, 0),
                child: Text(
                  _termsError!,
                  textAlign: TextAlign.center,
                  style: const TextStyle(
                    fontSize: 13,
                    fontWeight: FontWeight.w600,
                    color: IosColors.systemRed,
                  ),
                ),
              ),
            if (_receipt != null)
              Padding(
                padding: const EdgeInsets.fromLTRB(20, 12, 20, 0),
                child: Text(
                  _receipt == 'QUEUED'
                      ? s.updateQueued
                      : _receipt == 'UNKNOWN'
                      ? s.updateUnconfirmed
                      : s.updateNotQueued,
                  textAlign: TextAlign.center,
                  style: TextStyle(
                    fontSize: 13,
                    fontWeight: FontWeight.w600,
                    color: _receipt == 'QUEUED'
                        ? IosColors.systemGreen
                        : _receipt == 'UNKNOWN'
                        ? IosColors.systemOrange
                        : IosColors.systemRed,
                  ),
                ),
              ),
          ],
        ),
      ),
    );
  }
}

class _WatchUpdateProgressRingPainter extends CustomPainter {
  final double progress;

  const _WatchUpdateProgressRingPainter({required this.progress});

  @override
  void paint(Canvas canvas, Size size) {
    const strokeWidth = 2.5;
    final center = Offset(size.width / 2, size.height / 2);
    final radius = (math.min(size.width, size.height) - strokeWidth) / 2;
    final rect = Rect.fromCircle(center: center, radius: radius);

    final trackPaint = Paint()
      ..color = IosColors.tertiarySystemBackground
      ..style = PaintingStyle.stroke
      ..strokeWidth = strokeWidth;
    canvas.drawCircle(center, radius, trackPaint);

    if (progress > 0) {
      final arcPaint = Paint()
        ..color = IosColors.systemOrange
        ..style = PaintingStyle.stroke
        ..strokeWidth = strokeWidth
        ..strokeCap = StrokeCap.round;
      if (progress >= 1.0) {
        canvas.drawCircle(center, radius, arcPaint);
      } else {
        canvas.drawArc(
          rect,
          -math.pi / 2,
          2 * math.pi * progress,
          false,
          arcPaint,
        );
      }
    }
  }

  @override
  bool shouldRepaint(covariant _WatchUpdateProgressRingPainter oldDelegate) =>
      oldDelegate.progress != progress;
}
