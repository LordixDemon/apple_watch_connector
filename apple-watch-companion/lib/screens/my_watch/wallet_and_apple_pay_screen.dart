import 'dart:async';
import 'package:flutter/cupertino.dart';
import 'package:intl/intl.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../models/watch_apple_account.dart';
import '../../models/watch_features.dart';
import '../../models/watch_wallet.dart';
import '../../providers/watch_provider.dart';
import '../../services/watch_face_files.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_form_controls.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_subpage_scaffold.dart';
import 'apple_account_screen.dart';
import 'watch_app_ui_helpers.dart';
import 'watch_readiness_ui_helpers.dart';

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

enum _WalletBannerSource { none, walletCommand, walletPicker, readinessCommand }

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
  WatchProvider? _provider;
  bool _initialLoadTriggered = false;
  bool _submitting = false;
  bool _probing = false;
  String? _bannerMessage;
  bool _bannerIsError = false;
  _WalletBannerSource _bannerSource = _WalletBannerSource.none;
  bool _hadWalletSnapshot = false;
  int? _lastWalletRevision;
  int? _lastWalletUpdatedAtMs;
  bool _hadReadinessSnapshot = false;
  int? _lastReadinessRevision;
  int? _lastReadinessLastProbeAtMs;

  void _syncSnapshotMarkers(WatchProvider provider) {
    final wallet = provider.watchWalletSnapshot;
    _hadWalletSnapshot = wallet != null;
    _lastWalletRevision = wallet?.revision;
    _lastWalletUpdatedAtMs = wallet?.updatedAtMs;
    final readiness = provider.watchReadinessSnapshot;
    _hadReadinessSnapshot = readiness != null;
    _lastReadinessRevision = readiness?.revision;
    _lastReadinessLastProbeAtMs = readiness?.lastProbeAtMs;
  }

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    final nextProvider = context.read<WatchProvider>();
    if (!identical(_provider, nextProvider)) {
      _provider?.removeListener(_onProviderChanged);
      _provider = nextProvider;
      _syncSnapshotMarkers(nextProvider);
      nextProvider.addListener(_onProviderChanged);
    }
    if (!_initialLoadTriggered) {
      _initialLoadTriggered = true;
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (!mounted) return;
        final provider = _provider ?? context.read<WatchProvider>();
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
  }

  void _onProviderChanged() {
    if (!mounted) return;
    final wallet = _provider?.watchWalletSnapshot;
    final readiness = _provider?.watchReadinessSnapshot;

    final walletAdvanced =
        _hadWalletSnapshot &&
        wallet != null &&
        (wallet.revision != _lastWalletRevision ||
            wallet.updatedAtMs != _lastWalletUpdatedAtMs);
    _hadWalletSnapshot = wallet != null;
    _lastWalletRevision = wallet?.revision;
    _lastWalletUpdatedAtMs = wallet?.updatedAtMs;

    final readinessAdvanced =
        _hadReadinessSnapshot &&
        readiness != null &&
        (readiness.revision != _lastReadinessRevision ||
            readiness.lastProbeAtMs != _lastReadinessLastProbeAtMs);
    _hadReadinessSnapshot = readiness != null;
    _lastReadinessRevision = readiness?.revision;
    _lastReadinessLastProbeAtMs = readiness?.lastProbeAtMs;

    if (_bannerMessage == null || _bannerIsError) return;

    final shouldClear =
        (_bannerSource == _WalletBannerSource.walletCommand &&
            walletAdvanced) ||
        (_bannerSource == _WalletBannerSource.readinessCommand &&
            readinessAdvanced);
    if (shouldClear) {
      setState(() {
        _bannerMessage = null;
        _bannerIsError = false;
        _bannerSource = _WalletBannerSource.none;
      });
    }
  }

  @override
  void dispose() {
    _provider?.removeListener(_onProviderChanged);
    _provider = null;
    super.dispose();
  }

  void _reportWalletReceipt(
    WatchWalletCommandReceipt receipt,
    AppLocalizations s,
  ) {
    if (!mounted) return;
    final banner = formatWalletCommandReceiptBanner(receipt, s);
    setState(() {
      _bannerMessage = banner.message;
      _bannerIsError = banner.isError;
      _bannerSource = _WalletBannerSource.walletCommand;
    });
  }

  void _reportReadinessReceipt(
    WatchWalletCommandReceipt receipt,
    AppLocalizations s,
  ) {
    if (!mounted) return;
    final banner = formatWatchReadinessReceiptBanner(receipt, s);
    setState(() {
      _bannerMessage = banner.message;
      _bannerIsError = banner.isError;
      _bannerSource = _WalletBannerSource.readinessCommand;
    });
  }

  String _localizedPickerFormatError(FormatException e, AppLocalizations s) {
    final msg = e.message.toUpperCase();
    if (msg.contains('OVERSIZED') ||
        msg.contains('EXCEEDS 8 MIB') ||
        msg.contains('TOO LARGE')) {
      return s.walletPassFileTooLarge;
    }
    if (msg.contains('EMPTY_FILE') || msg.contains('EMPTY')) {
      return s.walletPassFileEmpty;
    }
    return s.walletPassFileInvalid;
  }

  Future<void> _handleImportPass() async {
    if (_submitting) return;
    final s = Strings.of(context);
    final provider = context.read<WatchProvider>();
    if (!provider.device.isConnected || !provider.features.watchWallet) {
      setState(() {
        _bannerMessage = s.walletCommandUnavailable;
        _bannerIsError = true;
        _bannerSource = _WalletBannerSource.walletCommand;
      });
      return;
    }
    setState(() {
      _submitting = true;
      _bannerMessage = null;
      _bannerIsError = false;
      _bannerSource = _WalletBannerSource.none;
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
          _bannerSource = _WalletBannerSource.walletPicker;
        });
        return;
      } catch (_) {
        if (!mounted) return;
        setState(() {
          _bannerMessage = s.walletCommandUnavailable;
          _bannerIsError = true;
          _bannerSource = _WalletBannerSource.walletPicker;
        });
        return;
      }
      if (picked == null) return;
      if (!mounted) {
        await WatchFaceFiles.deleteTemporaryFile(
          picked.path,
          isTemporaryFile: picked.isTemporaryFile,
        );
        return;
      }
      final receipt = await provider.importWalletPass(picked);
      if (!mounted) return;
      _reportWalletReceipt(receipt, s);
    } catch (_) {
      if (!mounted) return;
      setState(() {
        _bannerMessage = s.walletCommandUnavailable;
        _bannerIsError = true;
        _bannerSource = _WalletBannerSource.walletCommand;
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
      _bannerSource = _WalletBannerSource.none;
    });
    try {
      final receipt = await context.read<WatchProvider>().refreshWatchWallet();
      if (!mounted) return;
      _reportWalletReceipt(receipt, s);
    } catch (_) {
      if (!mounted) return;
      setState(() {
        _bannerMessage = s.walletCommandUnavailable;
        _bannerIsError = true;
        _bannerSource = _WalletBannerSource.walletCommand;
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
    final confirmed = await showIosConfirmDialog(
      context,
      title: s.walletPassRemoveDialogTitle,
      message: s.walletPassRemoveDialogMessage(displayName),
      confirmLabel: s.walletPassRemoveButton,
      cancelLabel: s.cancel,
    );
    if (!confirmed || !mounted || _submitting) return;
    setState(() {
      _submitting = true;
      _bannerMessage = null;
      _bannerIsError = false;
      _bannerSource = _WalletBannerSource.none;
    });
    try {
      final receipt = await context.read<WatchProvider>().removeWatchWalletPass(
        pass.uniqueId,
      );
      if (!mounted) return;
      _reportWalletReceipt(receipt, s);
    } catch (_) {
      if (!mounted) return;
      setState(() {
        _bannerMessage = s.walletCommandUnavailable;
        _bannerIsError = true;
        _bannerSource = _WalletBannerSource.walletCommand;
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
      _bannerSource = _WalletBannerSource.none;
    });
    try {
      final receipt = await context
          .read<WatchProvider>()
          .refreshWatchReadiness();
      if (!mounted) return;
      _reportReadinessReceipt(receipt, s);
    } catch (_) {
      if (!mounted) return;
      setState(() {
        _bannerMessage = s.watchReadinessCommandUnavailable;
        _bannerIsError = true;
        _bannerSource = _WalletBannerSource.readinessCommand;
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

  String _formatPassExpiration(String raw, Locale locale) {
    final parsed = DateTime.tryParse(raw.trim());
    if (parsed == null) return raw;
    try {
      return DateFormat.yMMMd(locale.toLanguageTag()).format(parsed);
    } catch (_) {
      try {
        return DateFormat.yMMMd().format(parsed);
      } catch (_) {
        return raw;
      }
    }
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
    final fileName = localUpload.fileName;
    final String label = isLocal
        ? (fileName != null && fileName.isNotEmpty
              ? s.walletUploadingPass(fileName, pct)
              : s.walletTransferProgress(pct))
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
    final locale = Localizations.localeOf(context);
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

    final walletLastErrorText = wallet?.lastErrorCode != null
        ? (localizeWatchAccountOrWalletError(wallet!.lastErrorCode, s) ??
              s.walletCommandRejected(wallet.lastErrorCode!))
        : null;
    final suppressLocalBanner =
        walletLastErrorText != null && _bannerMessage == walletLastErrorText;

    // Readiness row computations:
    final bool accountReady =
        appleAccount != null &&
        appleAccount.signedIn &&
        appleAccount.hasPassbookAuth;
    final String accountTrailing =
        appleAccount == null || !appleAccount.signedIn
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

    return IosSubpageScaffold(
      title: s.walletAndApplePayTitle,
      previousPageTitle: widget.previousPageTitle ?? s.myWatch,
      trailing: slice.walletLoading || slice.readinessLoading || _probing
          ? const CupertinoActivityIndicator()
          : null,
      children: [
        if (_bannerMessage != null && !suppressLocalBanner)
          WatchStatusBanner.feedback(
            text: _bannerMessage!,
            isError: _bannerIsError,
          ),
        if (walletLastErrorText != null)
          WatchStatusBanner.feedback(text: walletLastErrorText, isError: true),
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
                  _WalletPassCard(
                    key: ValueKey('wallet_pass_row_${pass.uniqueId}'),
                    pass: pass,
                    styleLabel: _passStyleLabel(pass.passStyle, s),
                    formattedExpiration:
                        pass.expirationDate != null &&
                            pass.expirationDate!.isNotEmpty
                        ? _formatPassExpiration(pass.expirationDate!, locale)
                        : null,
                    showRemove: slice.connected && pass.canRemoveFromCompanion,
                    removeEnabled: !busy,
                    strings: s,
                    onRemove: () => unawaited(_handleRemovePass(pass)),
                  ),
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
              trailing: WatchReadinessStatusIcon(
                ok: accountReady,
                neutral: appleAccount == null,
              ),
              showChevron: slice.features.appleAccount,
              showChevronWithTrailing: slice.features.appleAccount,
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
              trailing: WatchReadinessStatusIcon(ok: passcodeOk),
            ),
            buildWatchReadinessRelayTile(
              connected: slice.connected,
              readiness: readiness,
              strings: s,
            ),
            buildWatchReadinessEndpointsTile(
              title: s.walletReadinessApplePayEndpointsRow,
              readiness: readiness,
              primaryReachable: readiness?.applePayEndpointReachable == true,
              secondaryReachable: readiness?.apnsEndpointReachable == true,
              strings: s,
            ),
            buildWatchReadinessCheckTile(
              key: const ValueKey('wallet_check_readiness_row'),
              probing: _probing,
              onTap: _handleCheckReadiness,
              strings: s,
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
    );
  }
}

class _WalletPassCard extends StatelessWidget implements IosLeadingAlignedRow {
  final WatchWalletPassItem pass;
  final String styleLabel;
  final String? formattedExpiration;
  final bool showRemove;
  final bool removeEnabled;
  final AppLocalizations strings;
  final VoidCallback onRemove;

  const _WalletPassCard({
    super.key,
    required this.pass,
    required this.styleLabel,
    required this.formattedExpiration,
    required this.showRemove,
    required this.removeEnabled,
    required this.strings,
    required this.onRemove,
  });

  @override
  Widget build(BuildContext context) {
    final s = strings;
    final title = pass.organizationName;
    final detailParts = <String>[];
    if (pass.description.isNotEmpty) {
      detailParts.add(pass.description);
    } else if (pass.logoText != null && pass.logoText!.isNotEmpty) {
      detailParts.add(pass.logoText!);
    }
    if (formattedExpiration != null) {
      detailParts.add(s.walletPassExpires(formattedExpiration!));
    }
    if (pass.fileSizeBytes > 0) {
      detailParts.add(formatBinaryBytes(pass.fileSizeBytes));
    }

    return Padding(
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
                    IosStatusChip(
                      label: styleLabel,
                      tint: IosColors.systemBlue,
                    ),
                    if (pass.hasNfc)
                      IosStatusChip(
                        label: s.walletBadgeNfc,
                        tint: IosColors.systemGreen,
                      ),
                    if (pass.hasBarcode)
                      IosStatusChip(
                        label: s.walletBadgeBarcode,
                        tint: IosColors.systemIndigo,
                      ),
                  ],
                ),
              ],
            ),
          ),
          if (showRemove) ...[
            const SizedBox(width: 8),
            CupertinoButton(
              key: ValueKey('wallet_pass_remove_${pass.uniqueId}'),
              padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 4),
              minimumSize: const Size(44, 44),
              onPressed: removeEnabled ? onRemove : null,
              child: Text(
                s.walletPassRemoveButton,
                style: TextStyle(
                  color: removeEnabled
                      ? IosColors.systemRed
                      : IosColors.systemGray2,
                  fontSize: 14,
                  fontWeight: FontWeight.w500,
                ),
              ),
            ),
          ],
        ],
      ),
    );
  }
}
