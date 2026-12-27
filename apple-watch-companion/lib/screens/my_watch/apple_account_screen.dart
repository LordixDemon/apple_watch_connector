import 'dart:async';
import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../models/watch_apple_account.dart';
import '../../providers/watch_provider.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_nav_bar.dart';
import '../../widgets/liquid_glass/liquid_glass_tab_bar.dart';
import 'apple_account_dialogs.dart';
import 'apple_account_sections.dart';
import 'watch_app_ui_helpers.dart';

typedef _AppleAccountSlice = ({
  AppleAccountCompanionStatus? status,
  bool statusLoading,
  WatchAccountsInfoSnapshot? watchAccounts,
  bool watchAccountsLoading,
  WatchAccountSyncState? syncState,
  bool syncLoading,
  bool connected,
  bool featureEnabled,
});

/// Companion Apple Account sign-in, HSA2 2FA, encrypted vault readiness, and
/// live Apple Watch (`NSSAccountsInfo` + `accountssync`) account orchestration.
class AppleAccountScreen extends StatefulWidget {
  final String? previousPageTitle;

  const AppleAccountScreen({super.key, this.previousPageTitle});

  @override
  State<AppleAccountScreen> createState() => _AppleAccountScreenState();
}

class _AppleAccountScreenState extends State<AppleAccountScreen> {
  final TextEditingController _emailController = TextEditingController();
  final TextEditingController _passwordController = TextEditingController();
  final TextEditingController _anisetteUrlController = TextEditingController();

  WatchProvider? _provider;
  String _anisetteMode = kAnisetteModeWatchDirect;
  bool _obscurePassword = true;
  bool _submitting = false;
  bool _twoFactorDialogOpen = false;
  bool _twoFactorAutoPresented = false;
  String? _urlValidationError;
  String? _bannerMessage;
  bool _bannerIsError = false;
  int? _lastAccountStatusRevision;
  int? _lastAccountStatusUpdatedAtMs;
  int? _lastWatchAccountSyncRevision;
  String? _lastWatchAccountSyncEpoch;

  @override
  void initState() {
    super.initState();
    _provider = context.read<WatchProvider>();
    if (!_provider!.device.isConnected) {
      _anisetteMode = kAnisetteModeCompanionProxied;
    }
    final initialStatus = _provider!.appleAccountStatus;
    _lastAccountStatusRevision = initialStatus?.revision;
    _lastAccountStatusUpdatedAtMs = initialStatus?.updatedAtMs;
    final initialSync = _provider!.watchAccountSyncState;
    _lastWatchAccountSyncRevision = initialSync?.revision;
    _lastWatchAccountSyncEpoch = initialSync?.epoch;
    _provider!.addListener(_onProviderChanged);
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!mounted) return;
      final provider = context.read<WatchProvider>();
      if (provider.features.appleAccount) {
        unawaited(provider.getAppleAccountState(force: true));
        if (provider.device.isConnected) {
          unawaited(provider.getWatchAccounts(force: true));
          unawaited(provider.getWatchAccountSync(force: true));
        }
      }
      _maybeAutoOpenTwoFactor(provider.appleAccountStatus);
    });
  }

  void _onProviderChanged() {
    if (!mounted) return;
    final status = _provider?.appleAccountStatus;
    final syncState = _provider?.watchAccountSyncState;

    final statusChanged =
        status != null &&
        (status.revision != _lastAccountStatusRevision ||
            status.updatedAtMs != _lastAccountStatusUpdatedAtMs);
    _lastAccountStatusRevision = status?.revision;
    _lastAccountStatusUpdatedAtMs = status?.updatedAtMs;

    final syncChanged =
        syncState != null &&
        (syncState.revision != _lastWatchAccountSyncRevision ||
            syncState.epoch != _lastWatchAccountSyncEpoch);
    _lastWatchAccountSyncRevision = syncState?.revision;
    _lastWatchAccountSyncEpoch = syncState?.epoch;

    if ((statusChanged || syncChanged) && _bannerMessage != null) {
      setState(() {
        _bannerMessage = null;
        _bannerIsError = false;
      });
    }
    _maybeAutoOpenTwoFactor(status);
  }

  void _maybeAutoOpenTwoFactor(AppleAccountCompanionStatus? status) {
    if (status == null) return;
    if (status.phase == AppleAccountAuthPhase.awaitingTwoFactor) {
      if (!_twoFactorDialogOpen && !_twoFactorAutoPresented) {
        _twoFactorAutoPresented = true;
        WidgetsBinding.instance.addPostFrameCallback((_) {
          if (!mounted) return;
          if (_provider?.appleAccountStatus?.phase !=
              AppleAccountAuthPhase.awaitingTwoFactor) {
            _twoFactorAutoPresented = false;
            return;
          }
          unawaited(_openTwoFactorDialog());
        });
      }
    } else if (status.phase != AppleAccountAuthPhase.verifyingTwoFactor) {
      _twoFactorAutoPresented = false;
    }
  }

  Future<void> _openTwoFactorDialog() async {
    if (_twoFactorDialogOpen || !mounted) return;
    _twoFactorDialogOpen = true;
    try {
      await showAppleAccountTwoFactorDialog(context);
    } finally {
      _twoFactorDialogOpen = false;
    }
  }

  @override
  void dispose() {
    _provider?.removeListener(_onProviderChanged);
    _emailController.clear();
    _passwordController.clear();
    _anisetteUrlController.clear();
    _emailController.dispose();
    _passwordController.dispose();
    _anisetteUrlController.dispose();
    super.dispose();
  }

  void _reportReceipt(AppleAccountCommandReceipt receipt, AppLocalizations s) {
    if (!mounted) return;
    setState(() {
      if (receipt.accepted) {
        _bannerMessage = s.appleAccountCommandQueued;
        _bannerIsError = false;
      } else if (receipt.status == 'UNAVAILABLE') {
        _bannerMessage = s.appleAccountCommandUnavailable;
        _bannerIsError = true;
      } else {
        _bannerMessage = s.appleAccountCommandRejected(
          receipt.errorCode ?? receipt.status,
        );
        _bannerIsError = true;
      }
    });
  }

  Future<void> _runAccountCommand(
    Future<AppleAccountCommandReceipt> Function() command,
  ) async {
    final s = Strings.of(context);
    setState(() => _submitting = true);
    AppleAccountCommandReceipt receipt;
    try {
      receipt = await command();
    } finally {
      if (mounted) {
        setState(() => _submitting = false);
      }
    }
    if (!mounted) return;
    _reportReceipt(receipt, s);
  }

  Future<void> _submitSignIn() async {
    final provider = context.read<WatchProvider>();
    final watchDirectUnavailable =
        _anisetteMode == kAnisetteModeWatchDirect &&
        !provider.device.isConnected;
    final busy = _submitting || (provider.appleAccountStatus?.isBusy ?? false);
    if (watchDirectUnavailable || busy) return;
    final s = Strings.of(context);
    final appleId = _emailController.text.trim();
    final password = _passwordController.text;
    final companionUrl = _anisetteMode == kAnisetteModeCompanionProxied
        ? _anisetteUrlController.text.trim()
        : null;

    if (_anisetteMode == kAnisetteModeCompanionProxied &&
        (companionUrl == null || !isValidCompanionAnisetteUrl(companionUrl))) {
      setState(() {
        _urlValidationError = s.appleAccountAnisetteUrlInvalid;
      });
      return;
    }
    if (appleId.isEmpty || password.isEmpty) {
      setState(() {
        _bannerMessage = s.appleAccountCommandRejected('INVALID_ARGUMENT');
        _bannerIsError = true;
      });
      return;
    }

    // Clear sensitive controllers immediately before awaiting native IPC.
    _emailController.clear();
    _passwordController.clear();
    setState(() {
      _submitting = true;
      _urlValidationError = null;
      _bannerMessage = null;
      _bannerIsError = false;
    });
    AppleAccountCommandReceipt receipt;
    try {
      receipt = await provider.appleAccountBeginSignIn(
        appleId: appleId,
        password: password,
        anisetteMode: _anisetteMode,
        companionAnisetteUrl: companionUrl,
      );
    } finally {
      if (mounted) {
        setState(() => _submitting = false);
      }
    }
    if (!mounted) return;
    _reportReceipt(receipt, s);
  }

  Future<void> _handleSignOut(bool watchConnected) async {
    if (_submitting) return;
    final choice = await showAppleAccountSignOutDialog(
      context,
      watchConnected: watchConnected,
    );
    if (choice == null || !choice.confirmed || !mounted) return;
    await _runAccountCommand(
      () => context.read<WatchProvider>().appleAccountSignOut(
        removeFromWatch: choice.removeFromWatch,
      ),
    );
  }

  Future<void> _handleSyncMedia() async {
    if (_submitting) return;
    await _runAccountCommand(
      () => context.read<WatchProvider>().syncWatchAppleAccount(
        accountType: kAppleAccountTypeItunesStore,
      ),
    );
  }

  Future<void> _handleSyncICloud(AppleAccountCompanionStatus status) async {
    if (_submitting) return;
    String? rawPassword;
    if (status.requiresRawPasswordForAppleAccount) {
      rawPassword = await showAppleAccountRawPasswordDialog(context);
      if (rawPassword == null || rawPassword.isEmpty || !mounted) return;
    }
    await _runAccountCommand(
      () => context.read<WatchProvider>().syncWatchAppleAccount(
        accountType: kAppleAccountTypeAppleAccount,
        rawPassword: rawPassword,
      ),
    );
  }

  Future<void> _handleRemoveFromWatch(
    WatchAccountsInfoSnapshot? watchAccounts,
  ) async {
    if (_submitting) return;
    final targetType = await showRemoveWatchAccountDialog(
      context,
      hasMediaAccount: watchAccounts?.mediaAccount != null,
      hasICloudAccount: watchAccounts?.iCloudAccount != null,
    );
    if (targetType == null || !mounted) return;
    await _runAccountCommand(
      () => context.read<WatchProvider>().deleteWatchAppleAccount(
        accountType: targetType,
      ),
    );
  }

  Future<void> _handleRespondPrompt(String promptIdn) async {
    if (_submitting) return;
    final credential = await showWatchAccountPromptRespondDialog(context);
    if (credential == null || credential.isEmpty || !mounted) return;
    await _runAccountCommand(
      () => context.read<WatchProvider>().respondWatchAccountPrompt(
        promptIdn: promptIdn,
        credential: credential,
      ),
    );
  }

  Future<void> _handleCancelPrompt(String promptIdn) async {
    if (_submitting) return;
    await _runAccountCommand(
      () => context.read<WatchProvider>().cancelWatchAccountPrompt(
        promptIdn: promptIdn,
      ),
    );
  }

  Future<void> _handleRefreshWatchAccounts() async {
    if (_submitting) return;
    await _runAccountCommand(
      () => context.read<WatchProvider>().refreshWatchAccounts(),
    );
  }

  String _formatAuthTypeLabel(String? authType) {
    final normalized = authType?.trim().toLowerCase();
    return switch (normalized) {
      'hsa2' || 'hsa1' || 'sa' || 'managed' => normalized!.toUpperCase(),
      _ => '—',
    };
  }

  String _formatAnisetteModeLabel(String? mode, AppLocalizations s) {
    return switch (mode) {
      kAnisetteModeWatchDirect => s.appleAccountAnisetteWatchHardware,
      kAnisetteModeCompanionProxied => s.appleAccountAnisetteCompanionProxied,
      _ => '—',
    };
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final slice = context.select<WatchProvider, _AppleAccountSlice>(
      (p) => (
        status: p.appleAccountStatus,
        statusLoading: p.appleAccountLoading,
        watchAccounts: p.watchAccountsSnapshot,
        watchAccountsLoading: p.watchAccountsLoading,
        syncState: p.watchAccountSyncState,
        syncLoading: p.watchAccountSyncLoading,
        connected: p.device.isConnected,
        featureEnabled: p.features.appleAccount,
      ),
    );

    final status = slice.status;
    final signedIn = status?.signedIn == true;
    final authBusy = _submitting || (status?.isBusy ?? false);
    final syncState = slice.syncState;
    final isSyncing = syncState?.isSyncing == true;
    final bottomClearance = LiquidGlassChromeScope.bottomClearanceOf(context);
    final navLoading =
        slice.statusLoading ||
        slice.watchAccountsLoading ||
        slice.syncLoading ||
        authBusy ||
        isSyncing;

    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(
        title: s.appleAccountTitle,
        previousPageTitle: widget.previousPageTitle ?? s.myWatch,
        trailing: navLoading ? const CupertinoActivityIndicator() : null,
      ),
      child: ListView(
        padding: EdgeInsets.only(
          top: MediaQuery.paddingOf(context).top + 66,
          bottom: bottomClearance,
        ),
        children: [
          if (_bannerMessage != null)
            WatchStatusBanner(
              key: const ValueKey('apple_account_command_banner'),
              icon: _bannerIsError
                  ? CupertinoIcons.exclamationmark_triangle_fill
                  : CupertinoIcons.checkmark_circle_fill,
              tint: _bannerIsError
                  ? IosColors.systemRed
                  : IosColors.systemGreen,
              text: _bannerMessage!,
            ),
          if (status?.phase == AppleAccountAuthPhase.error &&
              status?.errorCode != null)
            WatchStatusBanner(
              key: const ValueKey('apple_account_auth_error_banner'),
              icon: CupertinoIcons.exclamationmark_triangle_fill,
              tint: IosColors.systemRed,
              text: s.appleAccountErrorBanner(status!.errorCode!),
            ),
          if (status?.phase == AppleAccountAuthPhase.signingIn)
            WatchStatusBanner(
              icon: CupertinoIcons.person_crop_circle_fill,
              tint: IosColors.systemBlue,
              leading: const CupertinoActivityIndicator(radius: 8),
              text: s.appleAccountSigningIn,
            ),
          if (status?.phase == AppleAccountAuthPhase.verifyingTwoFactor)
            WatchStatusBanner(
              icon: CupertinoIcons.lock_shield_fill,
              tint: IosColors.systemBlue,
              leading: const CupertinoActivityIndicator(radius: 8),
              text: s.appleAccountVerifyingTwoFactor,
            ),

          // -----------------------------------------------------------------
          // Card 1: Companion Apple Account (Vault & Sign In)
          // -----------------------------------------------------------------
          IosListSection(
            header: s.appleAccountCompanionSection,
            footer: s.appleAccountCompanionFooter,
            children: [
              IosListTile(
                key: const ValueKey('apple_account_companion_status_row'),
                icon: CupertinoIcons.person_crop_circle_fill,
                iconBackgroundColor: signedIn
                    ? IosColors.systemGreen
                    : IosColors.systemBlue,
                title: s.appleAccountStatusRow,
                showChevron: false,
                trailingText: signedIn
                    ? s.appleAccountSignedInBadge
                    : (status?.isAwaitingTwoFactor == true
                          ? s.appleAccountActionRequiredBadge
                          : s.appleAccountSignedOutBadge),
              ),
              if (signedIn) ...[
                IosListTile(
                  key: const ValueKey('apple_account_auth_type_row'),
                  title: s.appleAccountAuthTypeRow,
                  showChevron: false,
                  trailingText: _formatAuthTypeLabel(status?.authType),
                ),
                IosListTile(
                  title: s.appleAccountAnisetteModeLabel,
                  showChevron: false,
                  trailingText: _formatAnisetteModeLabel(
                    status?.anisetteMode,
                    s,
                  ),
                ),
              ],
            ],
          ),

          if (signedIn) ...[
            IosListSection(
              header: s.appleAccountTokenReadinessSection,
              children: [
                AppleAccountTokenReadinessRow(
                  key: const ValueKey('apple_account_token_pet_row'),
                  title: s.appleAccountTokenMediaPurchases,
                  ready: status!.hasPet,
                  readyLabel: s.appleAccountTokenReady,
                  missingLabel: s.appleAccountTokenMissing,
                ),
                AppleAccountTokenReadinessRow(
                  key: const ValueKey('apple_account_token_icloud_row'),
                  title: s.appleAccountTokenICloud,
                  ready: status.hasPlt && status.hasIdmsData,
                  readyLabel: s.appleAccountTokenReady,
                  missingLabel: s.appleAccountTokenMissing,
                ),
                AppleAccountTokenReadinessRow(
                  key: const ValueKey('apple_account_token_passbook_row'),
                  title: s.appleAccountTokenPassbook,
                  ready: status.hasPassbookAuth,
                  readyLabel: s.appleAccountTokenReady,
                  missingLabel: s.appleAccountTokenMissing,
                ),
              ],
            ),
            IosListSection(
              children: [
                IosListTile(
                  key: const ValueKey('apple_account_sign_out_button'),
                  title: s.appleAccountSignOutButton,
                  isDestructive: true,
                  showChevron: false,
                  enabled: !authBusy,
                  onTap: () => unawaited(_handleSignOut(slice.connected)),
                ),
              ],
            ),
          ] else ...[
            if (status?.isAwaitingTwoFactor == true)
              IosListSection(
                children: [
                  IosListTile(
                    key: const ValueKey('apple_account_open_2fa_button'),
                    icon: CupertinoIcons.lock_shield_fill,
                    iconBackgroundColor: IosColors.systemOrange,
                    title: s.appleAccountEnterTwoFactorCode,
                    isAccentAction: true,
                    onTap: () => unawaited(_openTwoFactorDialog()),
                  ),
                  IosListTile(
                    key: const ValueKey('apple_account_cancel_signin_button'),
                    title: s.cancel,
                    isDestructive: true,
                    showChevron: false,
                    onTap: () => unawaited(
                      context.read<WatchProvider>().appleAccountCancelSignIn(),
                    ),
                  ),
                ],
              ),
            AppleAccountSignInFormSection(
              strings: s,
              anisetteMode: _anisetteMode,
              connected: slice.connected,
              busy: authBusy,
              obscurePassword: _obscurePassword,
              urlValidationError: _urlValidationError,
              emailController: _emailController,
              passwordController: _passwordController,
              anisetteUrlController: _anisetteUrlController,
              onAnisetteModeChanged: (value) {
                setState(() {
                  _anisetteMode = value;
                  _urlValidationError = null;
                });
              },
              onAnisetteUrlChanged: () {
                if (_urlValidationError != null) {
                  setState(() => _urlValidationError = null);
                }
              },
              onTogglePasswordVisibility: () {
                setState(() => _obscurePassword = !_obscurePassword);
              },
              onSubmit: () => unawaited(_submitSignIn()),
            ),
          ],

          // -----------------------------------------------------------------
          // Card 2: Apple Watch Accounts (`NSSAccountsInfo` + `accountssync`)
          // -----------------------------------------------------------------
          AppleAccountWatchSection(
            strings: s,
            connected: slice.connected,
            signedIn: signedIn,
            authBusy: authBusy,
            status: status,
            watchAccounts: slice.watchAccounts,
            syncState: syncState,
            onSyncMedia: () => unawaited(_handleSyncMedia()),
            onSyncICloud: (st) => unawaited(_handleSyncICloud(st)),
            onRefreshWatchAccounts: () =>
                unawaited(_handleRefreshWatchAccounts()),
            onRemoveFromWatch: (accts) =>
                unawaited(_handleRemoveFromWatch(accts)),
            onCancelPrompt: (idn) => unawaited(_handleCancelPrompt(idn)),
            onRespondPrompt: (idn) => unawaited(_handleRespondPrompt(idn)),
          ),
        ],
      ),
    );
  }
}
