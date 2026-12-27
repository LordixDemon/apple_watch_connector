import 'dart:async';
import 'dart:io';
import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../models/watch_apple_account.dart';
import '../../models/watch_features.dart';
import '../../models/watch_wallet.dart';
import '../../providers/watch_provider.dart';
import '../../services/watch_face_files.dart';
import '../../theme/companion_spacing.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_nav_bar.dart';
import '../../widgets/liquid_glass/liquid_glass_tab_bar.dart';
import 'apple_account_screen.dart';
import 'watch_app_ui_helpers.dart';

typedef _WalletScreenSlice = ({
  WatchWalletSnapshot? wallet,
  bool walletLoading,
  WatchWalletLocalUploadState localUpload,
  WatchReadinessSnapshot? readiness,
  bool readinessLoading,
  AppleAccountCompanionStatus? appleAccount,
  bool connected,
  WatchFeatures features,
});

/// Apple Wallet (`.pkpass`) sync and autonomous on-Watch Apple Pay readiness screen.
class WalletAndApplePayScreen extends StatefulWidget {
  final String? previousPageTitle;
  final Future<PickedWalletPassFile?> Function()? pickPassFile;

  const WalletAndApplePayScreen({
    super.key,
    this.previousPageTitle,
    this.pickPassFile,
  });

  @override
  State<WalletAndApplePayScreen> createState() =>
      _WalletAndApplePayScreenState();
}

class _WalletAndApplePayScreenState extends State<WalletAndApplePayScreen> {
  final WatchFaceFiles _files = WatchFaceFiles();
  bool _submitting = false;
  bool _probing = false;
  String? _bannerMessage;
  bool _bannerIsError = false;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!mounted) return;
      final provider = context.read<WatchProvider>();
      if (provider.features.watchWallet) {
        unawaited(provider.getWatchReadinessState(force: true));
        if (provider.device.isConnected) {
          unawaited(provider.getWatchWalletState(force: true));
        }
      }
      if (provider.features.appleAccount) {
        unawaited(provider.getAppleAccountState(force: true));
      }
    });
  }

  void _reportReceipt(WatchWalletCommandReceipt receipt, AppLocalizations s) {
    if (!mounted) return;
    setState(() {
      if (receipt.accepted) {
        _bannerMessage = s.walletCommandQueued;
        _bannerIsError = false;
      } else if (receipt.errorCode == 'RATE_LIMITED') {
        _bannerMessage = s.walletRateLimitedBanner;
        _bannerIsError = true;
      } else if (receipt.status == 'UNAVAILABLE') {
        _bannerMessage = s.walletCommandUnavailable;
        _bannerIsError = true;
      } else {
        _bannerMessage = s.walletCommandRejected(
          receipt.errorCode ?? receipt.status,
        );
        _bannerIsError = true;
      }
    });
  }

  String _localizedPickerFormatError(FormatException e, AppLocalizations s) {
    final msg = e.message.toUpperCase();
    if (msg.contains('OVERSIZED') ||
        msg.contains('EXCEEDS 8 MIB') ||
        msg.contains('TOO LARGE')) {
      return s.walletCommandRejected('OVERSIZED');
    }
    if (msg.contains('EMPTY_FILE') || msg.contains('EMPTY')) {
      return s.walletCommandRejected('EMPTY_FILE');
    }
    return s.walletCommandRejected('INVALID_PKPASS');
  }

  Future<void> _handleImportPass() async {
    if (_submitting) return;
    final s = Strings.of(context);
    final provider = context.read<WatchProvider>();
    if (!provider.device.isConnected || !provider.features.watchWallet) {
      setState(() {
        _bannerMessage = s.walletCommandUnavailable;
        _bannerIsError = true;
      });
      return;
    }
    setState(() {
      _submitting = true;
      _bannerMessage = null;
      _bannerIsError = false;
    });
    PickedWalletPassFile? picked;
    try {
      try {
        final picker = widget.pickPassFile ?? _files.pickWalletPassFile;
        picked = await picker();
      } on FormatException catch (e) {
        if (!mounted) return;
        setState(() {
          _bannerMessage = _localizedPickerFormatError(e, s);
          _bannerIsError = true;
        });
        return;
      } catch (_) {
        if (!mounted) return;
        setState(() {
          _bannerMessage = s.walletCommandUnavailable;
          _bannerIsError = true;
        });
        return;
      }
      if (picked == null) return;
      if (!mounted) {
        if (picked.isTemporaryFile) {
          try {
            await File(picked.path).delete();
          } catch (_) {
            // Best-effort cleanup of Android picker temp file on unmount.
          }
        }
        return;
      }
      final receipt = await provider.importWalletPass(picked);
      if (!mounted) return;
      _reportReceipt(receipt, s);
    } catch (_) {
      if (!mounted) return;
      setState(() {
        _bannerMessage = s.walletCommandUnavailable;
        _bannerIsError = true;
      });
    } finally {
      if (mounted) {
        setState(() => _submitting = false);
      }
    }
  }

  Future<void> _handleRefreshWallet() async {
    if (_submitting) return;
    final s = Strings.of(context);
    setState(() {
      _submitting = true;
      _bannerMessage = null;
      _bannerIsError = false;
    });
    try {
      final receipt = await context.read<WatchProvider>().refreshWatchWallet();
      if (!mounted) return;
      _reportReceipt(receipt, s);
    } catch (_) {
      if (!mounted) return;
      setState(() {
        _bannerMessage = s.walletCommandUnavailable;
        _bannerIsError = true;
      });
    } finally {
      if (mounted) {
        setState(() => _submitting = false);
      }
    }
  }

  Future<void> _handleRemovePass(WatchWalletPassItem pass) async {
    if (_submitting) return;
    final s = Strings.of(context);
    final displayName = pass.description.isNotEmpty
        ? pass.description
        : pass.organizationName;
    final confirmed = await showCupertinoDialog<bool>(
      context: context,
      builder: (dialogContext) => CupertinoAlertDialog(
        title: Text(s.walletPassRemoveDialogTitle),
        content: Text(s.walletPassRemoveDialogMessage(displayName)),
        actions: [
          CupertinoDialogAction(
            onPressed: () => Navigator.of(dialogContext).pop(false),
            child: Text(s.cancel),
          ),
          CupertinoDialogAction(
            isDestructiveAction: true,
            onPressed: () => Navigator.of(dialogContext).pop(true),
            child: Text(s.walletPassRemoveButton),
          ),
        ],
      ),
    );
    if (confirmed != true || !mounted || _submitting) return;
    setState(() {
      _submitting = true;
      _bannerMessage = null;
      _bannerIsError = false;
    });
    try {
      final receipt = await context
          .read<WatchProvider>()
          .removeWatchWalletPass(pass.uniqueId);
      if (!mounted) return;
      _reportReceipt(receipt, s);
    } catch (_) {
      if (!mounted) return;
      setState(() {
        _bannerMessage = s.walletCommandUnavailable;
        _bannerIsError = true;
      });
    } finally {
      if (mounted) {
        setState(() => _submitting = false);
      }
    }
  }

  Future<void> _handleCheckReadiness() async {
    if (_probing) return;
    final s = Strings.of(context);
    setState(() {
      _probing = true;
      _bannerMessage = null;
      _bannerIsError = false;
    });
    try {
      final receipt = await context
          .read<WatchProvider>()
          .refreshWatchReadiness();
      if (!mounted) return;
      _reportReceipt(receipt, s);
    } catch (_) {
      if (!mounted) return;
      setState(() {
        _bannerMessage = s.walletCommandUnavailable;
        _bannerIsError = true;
      });
    } finally {
      if (mounted) {
        setState(() => _probing = false);
      }
    }
  }

  String _syncPhaseLabel(WatchWalletSyncPhase phase, AppLocalizations s) =>
      switch (phase) {
        WatchWalletSyncPhase.idle => s.walletSyncPhaseIdle,
        WatchWalletSyncPhase.reconciling => s.walletSyncPhaseReconciling,
        WatchWalletSyncPhase.pushing => s.walletSyncPhasePushing,
        WatchWalletSyncPhase.removing => s.walletSyncPhaseRemoving,
        WatchWalletSyncPhase.synced => s.walletSyncPhaseSynced,
        WatchWalletSyncPhase.error => s.walletSyncPhaseError,
      };

  String _passStyleLabel(WatchWalletPassStyle style, AppLocalizations s) =>
      switch (style) {
        WatchWalletPassStyle.boardingPass => s.walletPassStyleBoardingPass,
        WatchWalletPassStyle.coupon => s.walletPassStyleCoupon,
        WatchWalletPassStyle.eventTicket => s.walletPassStyleEventTicket,
        WatchWalletPassStyle.storeCard => s.walletPassStyleStoreCard,
        WatchWalletPassStyle.generic => s.walletPassStyleGeneric,
      };

  Widget _statusIcon(bool? ok, {bool neutral = false}) {
    if (neutral || ok == null) {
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

  Widget _buildPassCard(
    WatchWalletPassItem pass,
    bool canRemove,
    AppLocalizations s,
  ) {
    final title = pass.organizationName;
    final detailParts = <String>[];
    if (pass.description.isNotEmpty) {
      detailParts.add(pass.description);
    } else if (pass.logoText != null && pass.logoText!.isNotEmpty) {
      detailParts.add(pass.logoText!);
    }
    if (pass.expirationDate != null && pass.expirationDate!.isNotEmpty) {
      detailParts.add(s.walletPassExpires(pass.expirationDate!));
    }
    if (pass.fileSizeBytes > 0) {
      detailParts.add(formatBinaryBytes(pass.fileSizeBytes));
    }

    return Padding(
      key: ValueKey('wallet_pass_row_${pass.uniqueId}'),
      padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 12),
      child: Row(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Container(
            width: 32,
            height: 32,
            decoration: BoxDecoration(
              color: IosColors.systemBlue.withValues(alpha: 0.16),
              borderRadius: BorderRadius.circular(10),
            ),
            child: const Icon(
              CupertinoIcons.ticket_fill,
              size: 18,
              color: IosColors.systemBlue,
            ),
          ),
          const SizedBox(width: 12),
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  title,
                  style: const TextStyle(
                    color: IosColors.label,
                    fontSize: 16,
                    fontWeight: FontWeight.w600,
                    letterSpacing: -0.24,
                  ),
                ),
                if (detailParts.isNotEmpty) ...[
                  const SizedBox(height: 2),
                  Text(
                    detailParts.join(' · '),
                    style: const TextStyle(
                      color: IosColors.secondaryLabel,
                      fontSize: 13.5,
                      height: 1.3,
                    ),
                  ),
                ],
                const SizedBox(height: 6),
                Wrap(
                  spacing: 6,
                  runSpacing: 4,
                  children: [
                    _WalletChip(
                      label: _passStyleLabel(pass.passStyle, s),
                      tint: IosColors.systemBlue,
                    ),
                    if (pass.hasNfc)
                      _WalletChip(
                        label: s.walletBadgeNfc,
                        tint: IosColors.systemGreen,
                      ),
                    if (pass.hasBarcode)
                      _WalletChip(
                        label: s.walletBadgeBarcode,
                        tint: IosColors.systemIndigo,
                      ),
                  ],
                ),
              ],
            ),
          ),
          if (canRemove && pass.canRemoveFromCompanion)
            CupertinoButton(
              key: ValueKey('wallet_pass_remove_${pass.uniqueId}'),
              padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 4),
              minimumSize: const Size.square(CompanionSpacing.minimumTapExtent),
              onPressed: _submitting ? null : () => _handleRemovePass(pass),
              child: Text(
                s.walletPassRemoveButton,
                style: const TextStyle(
                  color: IosColors.systemRed,
                  fontSize: 14,
                  fontWeight: FontWeight.w500,
                ),
              ),
            ),
        ],
      ),
    );
  }

  Widget _buildTransferProgress(
    WatchWalletLocalUploadState localUpload,
    WatchWalletSnapshot? wallet,
    AppLocalizations s,
  ) {
    final bool isLocal = localUpload.isBusy;
    final double progress = isLocal
        ? localUpload.progress
        : ((wallet?.activeTransferProgressPct ?? 0) / 100.0).clamp(0.0, 1.0);
    final int pct = (progress * 100).round();
    final String label = isLocal
        ? s.walletUploadingPass(localUpload.fileName ?? 'pass.pkpass', pct)
        : s.walletTransferProgress(pct);

    return Padding(
      padding: const EdgeInsets.fromLTRB(16, 10, 16, 12),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              const CupertinoActivityIndicator(radius: 8),
              const SizedBox(width: 8),
              Expanded(
                child: Text(
                  label,
                  style: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 13.5,
                  ),
                ),
              ),
            ],
          ),
          const SizedBox(height: 8),
          ClipRRect(
            borderRadius: BorderRadius.circular(4),
            child: SizedBox(
              height: 5,
              child: Stack(
                fit: StackFit.expand,
                children: [
                  const ColoredBox(color: IosColors.systemGray5),
                  FractionallySizedBox(
                    alignment: Alignment.centerLeft,
                    widthFactor: progress > 0 ? progress : 0.15,
                    child: const ColoredBox(color: IosColors.systemBlue),
                  ),
                ],
              ),
            ),
          ),
        ],
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final slice = context.select<WatchProvider, _WalletScreenSlice>(
      (p) => (
        wallet: p.watchWalletSnapshot,
        walletLoading: p.watchWalletLoading,
        localUpload: p.watchWalletLocalUpload,
        readiness: p.watchReadinessSnapshot,
        readinessLoading: p.watchReadinessLoading,
        appleAccount: p.appleAccountStatus,
        connected: p.device.isConnected,
        features: p.features,
      ),
    );

    final wallet = slice.wallet;
    final readiness = slice.readiness;
    final appleAccount = slice.appleAccount;
    final busy =
        _submitting ||
        slice.localUpload.isBusy ||
        (wallet?.live == true && wallet!.syncPhase.isActive);
    final showProgress =
        slice.localUpload.isBusy ||
        (wallet?.live == true && wallet!.syncPhase.isActive);

    // Readiness row computations:
    final bool accountReady =
        appleAccount != null &&
        appleAccount.signedIn &&
        appleAccount.hasPassbookAuth;
    final String accountTrailing = appleAccount == null || !appleAccount.signedIn
        ? s.walletReadinessAppleAccountNotSignedIn
        : appleAccount.hasPassbookAuth
        ? s.walletReadinessAppleAccountReady
        : s.walletReadinessAppleAccountSignedInNoAuth;

    final bool? passcodeOk;
    final String passcodeTrailing;
    if (!slice.connected || readiness == null || !readiness.passcodeKnown) {
      passcodeOk = null;
      passcodeTrailing = s.walletReadinessPasscodeUnknown;
    } else if (readiness.hasPasscodeSet == true) {
      passcodeOk = readiness.isPasscodeLocked != true;
      passcodeTrailing = readiness.isPasscodeLocked == true
          ? s.walletReadinessPasscodeSetLocked
          : s.walletReadinessPasscodeSetUnlocked;
    } else {
      passcodeOk = false;
      passcodeTrailing = s.walletReadinessPasscodeNotSet;
    }

    final bool? relayOk;
    final String relayTrailing;
    if (!slice.connected || readiness == null || !readiness.live) {
      relayOk = null;
      relayTrailing = s.walletReadinessRelayOffline;
    } else if (readiness.internetRelayLegacyS3) {
      relayOk = false;
      relayTrailing = s.walletReadinessRelayLegacyS3;
    } else if (readiness.proxyAnnouncementAcknowledged) {
      relayOk = true;
      relayTrailing = s.walletReadinessRelayActive(readiness.activeRelayFlows);
    } else {
      relayOk = false;
      relayTrailing = s.walletReadinessRelayStandby;
    }

    final bool? endpointsOk;
    final String endpointsTrailing;
    if (readiness == null || !readiness.hasCompletedProbe) {
      endpointsOk = null;
      endpointsTrailing = s.walletReadinessEndpointsNotChecked;
    } else {
      final ap = readiness.applePayEndpointReachable == true;
      final apns = readiness.apnsEndpointReachable == true;
      if (ap && apns) {
        endpointsOk = true;
        endpointsTrailing = s.walletReadinessEndpointsReachable;
      } else if (ap || apns) {
        endpointsOk = false;
        endpointsTrailing = s.walletReadinessEndpointsDegraded;
      } else {
        endpointsOk = false;
        endpointsTrailing = s.walletReadinessEndpointsUnreachable;
      }
    }

    final bottomClearance = LiquidGlassChromeScope.bottomClearanceOf(context);

    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(
        title: s.walletAndApplePayTitle,
        previousPageTitle: widget.previousPageTitle ?? s.myWatch,
        trailing: slice.walletLoading || slice.readinessLoading || _probing
            ? const CupertinoActivityIndicator()
            : null,
      ),
      child: ListView(
        padding: EdgeInsets.only(
          top: MediaQuery.paddingOf(context).top + 66,
          bottom: bottomClearance,
        ),
        children: [
          if (_bannerMessage != null)
            WatchStatusBanner(
              icon: _bannerIsError
                  ? CupertinoIcons.exclamationmark_triangle_fill
                  : CupertinoIcons.checkmark_circle_fill,
              tint: _bannerIsError
                  ? IosColors.systemRed
                  : IosColors.systemGreen,
              text: _bannerMessage!,
            ),
          if (wallet?.lastErrorCode != null)
            WatchStatusBanner(
              icon: CupertinoIcons.exclamationmark_triangle_fill,
              tint: IosColors.systemRed,
              text: s.walletCommandRejected(wallet!.lastErrorCode!),
            ),
          // Section 1: Wallet Passes (.pkpass)
          IosListSection(
            header: s.walletPassesSectionTitle,
            footer: s.walletPassesSectionFooter,
            children: [
              if (!slice.connected)
                Padding(
                  padding: const EdgeInsets.symmetric(
                    horizontal: 16,
                    vertical: 14,
                  ),
                  child: Text(
                    s.walletConnectToSyncHint,
                    style: const TextStyle(
                      color: IosColors.secondaryLabel,
                      fontSize: 14.5,
                    ),
                  ),
                )
              else ...[
                IosListTile(
                  icon: CupertinoIcons.arrow_2_circlepath_circle_fill,
                  iconBackgroundColor: wallet?.reconciled == true
                      ? IosColors.systemGreen
                      : IosColors.systemOrange,
                  title: _syncPhaseLabel(
                    wallet?.syncPhase ?? WatchWalletSyncPhase.idle,
                    s,
                  ),
                  subtitle: wallet?.reconciled == true
                      ? s.walletBaselineReconciled
                      : s.walletBaselineNotReconciled,
                  showChevron: false,
                  trailingText: '${wallet?.passCount ?? 0}',
                ),
                if (showProgress)
                  _buildTransferProgress(slice.localUpload, wallet, s),
                IosListTile(
                  key: const ValueKey('wallet_import_pass_row'),
                  icon: CupertinoIcons.add_circled_solid,
                  iconBackgroundColor: IosColors.systemBlue,
                  title: s.walletImportPassButton,
                  isAccentAction: true,
                  showChevron: false,
                  enabled: !busy,
                  onTap: busy ? null : _handleImportPass,
                ),
                IosListTile(
                  key: const ValueKey('wallet_refresh_row'),
                  icon: CupertinoIcons.refresh,
                  iconBackgroundColor: IosColors.systemTeal,
                  title: s.walletRefreshButton,
                  isAccentAction: true,
                  showChevron: false,
                  enabled: !busy,
                  onTap: busy ? null : _handleRefreshWallet,
                ),
                if (wallet == null || wallet.passes.isEmpty)
                  Padding(
                    padding: const EdgeInsets.symmetric(
                      horizontal: 16,
                      vertical: 14,
                    ),
                    child: Text(
                      s.walletNoPassesSynced,
                      style: const TextStyle(
                        color: IosColors.secondaryLabel,
                        fontSize: 14,
                      ),
                    ),
                  )
                else
                  for (final pass in wallet.passes)
                    _buildPassCard(pass, slice.connected && !busy, s),
              ],
            ],
          ),
          // Section 2: Autonomous Apple Pay Readiness on Watch (online & offline!)
          IosListSection(
            key: const ValueKey('wallet_readiness_section'),
            header: s.walletReadinessSectionTitle,
            footer: s.walletReadinessSectionFooter,
            children: [
              IosListTile(
                icon: CupertinoIcons.person_crop_circle_fill,
                iconBackgroundColor: IosColors.systemBlue,
                title: s.walletReadinessAppleAccountRow,
                subtitle: accountTrailing,
                trailing: _statusIcon(
                  accountReady,
                  neutral: appleAccount == null,
                ),
                showChevron: slice.features.appleAccount,
                onTap: slice.features.appleAccount
                    ? () => Navigator.of(context).push(
                        CupertinoPageRoute<void>(
                          builder: (_) => AppleAccountScreen(
                            previousPageTitle: s.walletAndApplePayTitle,
                          ),
                        ),
                      )
                    : null,
              ),
              IosListTile(
                icon: CupertinoIcons.lock_shield_fill,
                iconBackgroundColor: IosColors.systemIndigo,
                title: s.walletReadinessPasscodeRow,
                subtitle: passcodeTrailing,
                showChevron: false,
                trailing: _statusIcon(passcodeOk),
              ),
              IosListTile(
                icon: CupertinoIcons.wifi,
                iconBackgroundColor: IosColors.systemTeal,
                title: s.walletReadinessRelayRow,
                subtitle: readiness?.socksProxyConfigured == true
                    ? '$relayTrailing · ${s.walletReadinessViaSocks}'
                    : relayTrailing,
                showChevron: false,
                trailing: _statusIcon(relayOk),
              ),
              IosListTile(
                icon: CupertinoIcons.globe,
                iconBackgroundColor: IosColors.systemGreen,
                title: s.walletReadinessApplePayEndpointsRow,
                subtitle: readiness?.probeViaSocksProxy == true
                    ? '$endpointsTrailing · ${s.walletReadinessViaSocks}'
                    : endpointsTrailing,
                showChevron: false,
                trailing: _statusIcon(endpointsOk),
              ),
              IosListTile(
                key: const ValueKey('wallet_check_readiness_row'),
                icon: CupertinoIcons.checkmark_shield_fill,
                iconBackgroundColor: IosColors.systemBlue,
                title: s.walletReadinessCheckButton,
                isAccentAction: true,
                showChevron: false,
                enabled: !_probing,
                trailing: _probing
                    ? const CupertinoActivityIndicator(radius: 8)
                    : null,
                onTap: _probing ? null : _handleCheckReadiness,
              ),
            ],
          ),
          // Section 3: On-Watch Add Card Guide
          IosListSection(
            header: s.walletAddCardGuideTitle,
            children: [
              Padding(
                padding: const EdgeInsets.all(16),
                child: Text(
                  s.walletAddCardGuideSteps,
                  style: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 14,
                    height: 1.45,
                  ),
                ),
              ),
            ],
          ),
        ],
      ),
    );
  }
}

class _WalletChip extends StatelessWidget {
  final String label;
  final Color tint;

  const _WalletChip({required this.label, required this.tint});

  @override
  Widget build(BuildContext context) {
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 3),
      decoration: BoxDecoration(
        color: tint.withValues(alpha: 0.14),
        borderRadius: BorderRadius.circular(8),
      ),
      child: Text(
        label,
        style: TextStyle(
          color: tint,
          fontSize: 11.5,
          fontWeight: FontWeight.w600,
        ),
      ),
    );
  }
}
