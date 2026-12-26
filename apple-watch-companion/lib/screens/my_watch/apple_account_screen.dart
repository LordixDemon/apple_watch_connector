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
    final receipt = await provider.appleAccountBeginSignIn(
      appleId: appleId,
      password: password,
      anisetteMode: _anisetteMode,
      companionAnisetteUrl: companionUrl,
    );
    if (!mounted) return;
    setState(() => _submitting = false);
    _reportReceipt(receipt, s);
  }

  Future<void> _handleSignOut(bool watchConnected) async {
    if (_submitting) return;
    final choice = await showAppleAccountSignOutDialog(
      context,
      watchConnected: watchConnected,
    );
    if (choice == null || !choice.confirmed || !mounted) return;
    final s = Strings.of(context);
    setState(() => _submitting = true);
    final receipt = await context.read<WatchProvider>().appleAccountSignOut(
      removeFromWatch: choice.removeFromWatch,
    );
    if (!mounted) return;
    setState(() => _submitting = false);
    _reportReceipt(receipt, s);
  }

  Future<void> _handleSyncMedia() async {
    if (_submitting) return;
    final s = Strings.of(context);
    setState(() => _submitting = true);
    final receipt = await context.read<WatchProvider>().syncWatchAppleAccount(
      accountType: kAppleAccountTypeItunesStore,
    );
    if (!mounted) return;
    setState(() => _submitting = false);
    _reportReceipt(receipt, s);
  }

  Future<void> _handleSyncICloud(AppleAccountCompanionStatus status) async {
    if (_submitting) return;
    String? rawPassword;
    if (status.requiresRawPasswordForAppleAccount) {
      rawPassword = await showAppleAccountRawPasswordDialog(context);
      if (rawPassword == null || rawPassword.isEmpty || !mounted) return;
    }
    final s = Strings.of(context);
    setState(() => _submitting = true);
    final receipt = await context.read<WatchProvider>().syncWatchAppleAccount(
      accountType: kAppleAccountTypeAppleAccount,
      rawPassword: rawPassword,
    );
    if (!mounted) return;
    setState(() => _submitting = false);
    _reportReceipt(receipt, s);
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
    final s = Strings.of(context);
    setState(() => _submitting = true);
    final receipt = await context.read<WatchProvider>().deleteWatchAppleAccount(
      accountType: targetType,
    );
    if (!mounted) return;
    setState(() => _submitting = false);
    _reportReceipt(receipt, s);
  }

  Future<void> _handleRespondPrompt(String promptIdn) async {
    if (_submitting) return;
    final credential = await showWatchAccountPromptRespondDialog(context);
    if (credential == null || credential.isEmpty || !mounted) return;
    final s = Strings.of(context);
    setState(() => _submitting = true);
    final receipt = await context
        .read<WatchProvider>()
        .respondWatchAccountPrompt(
          promptIdn: promptIdn,
          credential: credential,
        );
    if (!mounted) return;
    setState(() => _submitting = false);
    _reportReceipt(receipt, s);
  }

  Future<void> _handleCancelPrompt(String promptIdn) async {
    if (_submitting) return;
    final s = Strings.of(context);
    setState(() => _submitting = true);
    final receipt = await context
        .read<WatchProvider>()
        .cancelWatchAccountPrompt(promptIdn: promptIdn);
    if (!mounted) return;
    setState(() => _submitting = false);
    _reportReceipt(receipt, s);
  }

  Future<void> _handleRefreshWatchAccounts() async {
    if (_submitting) return;
    final s = Strings.of(context);
    setState(() => _submitting = true);
    final provider = context.read<WatchProvider>();
    final receipt = await provider.refreshWatchAccounts();
    if (!mounted) return;
    setState(() => _submitting = false);
    _reportReceipt(receipt, s);
  }

  String _formatAccountTypeLabel(String? accountType, AppLocalizations s) {
    return switch (accountType) {
      kAppleAccountTypeItunesStore => s.appleAccountMediaPurchasesRow,
      kAppleAccountTypeAppleAccount => s.appleAccountICloudRow,
      _ => s.appleAccountTitle,
    };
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
                _TokenReadinessRow(
                  key: const ValueKey('apple_account_token_pet_row'),
                  title: s.appleAccountTokenMediaPurchases,
                  ready: status!.hasPet,
                  readyLabel: s.appleAccountTokenReady,
                  missingLabel: s.appleAccountTokenMissing,
                ),
                _TokenReadinessRow(
                  key: const ValueKey('apple_account_token_icloud_row'),
                  title: s.appleAccountTokenICloud,
                  ready: status.hasPlt && status.hasIdmsData,
                  readyLabel: s.appleAccountTokenReady,
                  missingLabel: s.appleAccountTokenMissing,
                ),
                _TokenReadinessRow(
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
            _buildSignInFormSection(s, connected: slice.connected, busy: authBusy),
          ],

          // -----------------------------------------------------------------
          // Card 2: Apple Watch Accounts (`NSSAccountsInfo` + `accountssync`)
          // -----------------------------------------------------------------
          if (!slice.connected)
            WatchStatusBanner(
              key: const ValueKey('apple_account_watch_offline_banner'),
              icon: CupertinoIcons.wifi_slash,
              tint: IosColors.systemOrange,
              text: s.appleAccountWatchConnectHint,
            )
          else ...[
            if (syncState != null && syncState.hasPendingPrompt)
              _buildActivePromptSection(s, syncState, disabled: authBusy),
            if (syncState != null &&
                syncState.state == WatchAccountSyncPhase.syncing)
              WatchStatusBanner(
                key: const ValueKey('apple_account_syncing_banner'),
                icon: CupertinoIcons.arrow_2_circlepath,
                tint: IosColors.systemBlue,
                leading: const CupertinoActivityIndicator(radius: 8),
                text: s.appleAccountSyncStateSyncing,
              ),
            if (syncState != null &&
                syncState.state == WatchAccountSyncPhase.synced)
              WatchStatusBanner(
                key: const ValueKey('apple_account_synced_banner'),
                icon: CupertinoIcons.checkmark_circle_fill,
                tint: IosColors.systemGreen,
                text: s.appleAccountSyncStateSynced,
              ),
            if (syncState != null &&
                syncState.state == WatchAccountSyncPhase.failed)
              WatchStatusBanner(
                key: const ValueKey('apple_account_sync_failed_banner'),
                icon: CupertinoIcons.exclamationmark_triangle_fill,
                tint: IosColors.systemRed,
                text: s.appleAccountSyncStateFailed(
                  syncState.lastErrorReason ??
                      syncState.lastErrorDomain ??
                      'FAILED',
                ),
              ),
            IosListSection(
              header: s.appleAccountWatchSection,
              children: [
                IosListTile(
                  key: const ValueKey('apple_account_watch_icloud_row'),
                  icon: CupertinoIcons.cloud_fill,
                  iconBackgroundColor: IosColors.systemBlue,
                  title: s.appleAccountICloudRow,
                  showChevron: false,
                  trailingText: slice.watchAccounts?.iCloudAccount != null
                      ? s.appleAccountWatchPresent
                      : s.appleAccountWatchNotSignedIn,
                ),
                IosListTile(
                  key: const ValueKey('apple_account_watch_media_row'),
                  icon: CupertinoIcons.bag_fill,
                  iconBackgroundColor: IosColors.systemBlue,
                  title: s.appleAccountMediaPurchasesRow,
                  showChevron: false,
                  trailingText: slice.watchAccounts?.mediaAccount != null
                      ? s.appleAccountWatchPresent
                      : s.appleAccountWatchNotSignedIn,
                ),
              ],
            ),
            IosListSection(
              header: s.appleAccountWatchHardwareSection,
              children: [
                _TokenReadinessRow(
                  key: const ValueKey('apple_account_watch_akdevice_row'),
                  title: s.appleAccountWatchAkDeviceRow,
                  ready: slice.watchAccounts?.watchDevicePresent == true,
                  readyLabel: s.appleAccountTokenReady,
                  missingLabel: s.appleAccountTokenMissing,
                ),
                _TokenReadinessRow(
                  key: const ValueKey('apple_account_watch_anisette_row'),
                  title: s.appleAccountWatchHardwareAnisetteRow,
                  ready: slice.watchAccounts?.anisettePresent == true,
                  readyLabel: s.appleAccountTokenReady,
                  missingLabel: s.appleAccountTokenMissing,
                ),
              ],
            ),
            IosListSection(
              children: [
                IosListTile(
                  key: const ValueKey('apple_account_sync_media_button'),
                  icon: CupertinoIcons.bag_fill,
                  iconBackgroundColor: IosColors.systemBlue,
                  title: s.appleAccountSyncMediaButton,
                  isAccentAction: true,
                  showChevron: false,
                  enabled:
                      !authBusy &&
                      !isSyncing &&
                      (status?.canSyncITunesStore == true),
                  onTap: () => unawaited(_handleSyncMedia()),
                ),
                IosListTile(
                  key: const ValueKey('apple_account_sync_icloud_button'),
                  icon: CupertinoIcons.cloud_upload_fill,
                  iconBackgroundColor: IosColors.systemBlue,
                  title: s.appleAccountSyncICloudButton,
                  isAccentAction: true,
                  showChevron: false,
                  enabled: !authBusy && !isSyncing && signedIn,
                  onTap: status == null
                      ? null
                      : () => unawaited(_handleSyncICloud(status)),
                ),
                IosListTile(
                  key: const ValueKey('apple_account_refresh_watch_button'),
                  icon: CupertinoIcons.refresh,
                  iconBackgroundColor: IosColors.systemGray,
                  title: s.appleAccountRefreshWatchAccounts,
                  showChevron: false,
                  enabled: !authBusy && !isSyncing,
                  onTap: () => unawaited(_handleRefreshWatchAccounts()),
                ),
                IosListTile(
                  key: const ValueKey('apple_account_remove_watch_button'),
                  icon: CupertinoIcons.trash_fill,
                  iconBackgroundColor: IosColors.systemRed,
                  title: s.appleAccountRemoveFromWatchButton,
                  isDestructive: true,
                  showChevron: false,
                  enabled: !authBusy && !isSyncing,
                  onTap: () =>
                      unawaited(_handleRemoveFromWatch(slice.watchAccounts)),
                ),
              ],
            ),
          ],
        ],
      ),
    );
  }

  Widget _buildSignInFormSection(
    AppLocalizations s, {
    required bool connected,
    required bool busy,
  }) {
    final watchDirectUnavailable =
        _anisetteMode == kAnisetteModeWatchDirect && !connected;
    return IosListSection(
      children: [
        Padding(
          padding: const EdgeInsets.fromLTRB(16, 12, 16, 8),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              Text(
                s.appleAccountAnisetteModeLabel,
                style: const TextStyle(
                  color: IosColors.secondaryLabel,
                  fontSize: 13,
                ),
              ),
              const SizedBox(height: 8),
              CupertinoSlidingSegmentedControl<String>(
                key: const ValueKey('apple_account_anisette_mode_control'),
                groupValue: _anisetteMode,
                children: {
                  kAnisetteModeWatchDirect: Padding(
                    padding: const EdgeInsets.symmetric(horizontal: 8),
                    child: Text(
                      s.appleAccountAnisetteWatchHardware,
                      overflow: TextOverflow.ellipsis,
                      style: const TextStyle(fontSize: 13),
                    ),
                  ),
                  kAnisetteModeCompanionProxied: Padding(
                    padding: const EdgeInsets.symmetric(horizontal: 8),
                    child: Text(
                      s.appleAccountAnisetteCompanionProxied,
                      overflow: TextOverflow.ellipsis,
                      style: const TextStyle(fontSize: 13),
                    ),
                  ),
                },
                onValueChanged: busy
                    ? (_) {}
                    : (value) {
                        if (value == null) return;
                        setState(() {
                          _anisetteMode = value;
                          _urlValidationError = null;
                        });
                      },
              ),
              if (watchDirectUnavailable) ...[
                const SizedBox(height: 8),
                Text(
                  s.appleAccountWatchRequiredForHardwareAnisette,
                  key: const ValueKey('apple_account_watch_direct_hint'),
                  style: const TextStyle(
                    color: IosColors.systemOrange,
                    fontSize: 12.5,
                  ),
                ),
              ],
              if (_anisetteMode == kAnisetteModeCompanionProxied) ...[
                const SizedBox(height: 12),
                Text(
                  s.appleAccountAnisetteUrlLabel,
                  style: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 13,
                  ),
                ),
                const SizedBox(height: 6),
                CupertinoTextField(
                  key: const ValueKey('apple_account_anisette_url_field'),
                  controller: _anisetteUrlController,
                  enabled: !busy,
                  keyboardType: TextInputType.url,
                  autocorrect: false,
                  enableSuggestions: false,
                  autofillHints: null,
                  placeholder: s.appleAccountAnisetteUrlPlaceholder,
                  placeholderStyle: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 15,
                  ),
                  style: const TextStyle(color: IosColors.label, fontSize: 15),
                  decoration: BoxDecoration(
                    color: IosColors.searchFieldBackground,
                    borderRadius: BorderRadius.circular(10),
                    border: Border.all(
                      color: _urlValidationError != null
                          ? IosColors.systemRed
                          : IosColors.separator,
                      width: 0.5,
                    ),
                  ),
                  padding: const EdgeInsets.symmetric(
                    horizontal: 12,
                    vertical: 10,
                  ),
                  onChanged: (_) {
                    if (_urlValidationError != null) {
                      setState(() => _urlValidationError = null);
                    }
                  },
                ),
                if (_urlValidationError != null) ...[
                  const SizedBox(height: 6),
                  Text(
                    _urlValidationError!,
                    key: const ValueKey('apple_account_anisette_url_error'),
                    style: const TextStyle(
                      color: IosColors.systemRed,
                      fontSize: 12.5,
                    ),
                  ),
                ],
              ],
              const SizedBox(height: 12),
              Text(
                s.appleAccountEmailLabel,
                style: const TextStyle(
                  color: IosColors.secondaryLabel,
                  fontSize: 13,
                ),
              ),
              const SizedBox(height: 6),
              CupertinoTextField(
                key: const ValueKey('apple_account_email_field'),
                controller: _emailController,
                enabled: !busy,
                keyboardType: TextInputType.emailAddress,
                autocorrect: false,
                enableSuggestions: false,
                autofillHints: null,
                placeholder: s.appleAccountEmailPlaceholder,
                placeholderStyle: const TextStyle(
                  color: IosColors.secondaryLabel,
                  fontSize: 15,
                ),
                style: const TextStyle(color: IosColors.label, fontSize: 15),
                decoration: BoxDecoration(
                  color: IosColors.searchFieldBackground,
                  borderRadius: BorderRadius.circular(10),
                  border: Border.all(color: IosColors.separator, width: 0.5),
                ),
                padding: const EdgeInsets.symmetric(
                  horizontal: 12,
                  vertical: 10,
                ),
              ),
              const SizedBox(height: 12),
              Text(
                s.appleAccountPasswordLabel,
                style: const TextStyle(
                  color: IosColors.secondaryLabel,
                  fontSize: 13,
                ),
              ),
              const SizedBox(height: 6),
              CupertinoTextField(
                key: const ValueKey('apple_account_password_field'),
                controller: _passwordController,
                enabled: !busy,
                obscureText: _obscurePassword,
                autocorrect: false,
                enableSuggestions: false,
                autofillHints: null,
                placeholder: s.appleAccountPasswordPlaceholder,
                placeholderStyle: const TextStyle(
                  color: IosColors.secondaryLabel,
                  fontSize: 15,
                ),
                style: const TextStyle(color: IosColors.label, fontSize: 15),
                decoration: BoxDecoration(
                  color: IosColors.searchFieldBackground,
                  borderRadius: BorderRadius.circular(10),
                  border: Border.all(color: IosColors.separator, width: 0.5),
                ),
                padding: const EdgeInsets.symmetric(
                  horizontal: 12,
                  vertical: 10,
                ),
                suffix: CupertinoButton(
                  key: const ValueKey('apple_account_password_visibility_toggle'),
                  padding: const EdgeInsets.symmetric(horizontal: 10),
                  minimumSize: const Size(36, 36),
                  onPressed: () =>
                      setState(() => _obscurePassword = !_obscurePassword),
                  child: Icon(
                    _obscurePassword
                        ? CupertinoIcons.eye
                        : CupertinoIcons.eye_slash,
                    size: 18,
                    color: IosColors.secondaryLabel,
                  ),
                ),
                onSubmitted: (busy || watchDirectUnavailable)
                    ? null
                    : (_) => unawaited(_submitSignIn()),
              ),
              const SizedBox(height: 14),
              CupertinoButton.filled(
                key: const ValueKey('apple_account_sign_in_button'),
                onPressed: (busy || watchDirectUnavailable)
                    ? null
                    : () => unawaited(_submitSignIn()),
                child: Text(
                  busy ? s.appleAccountSigningIn : s.appleAccountSignInButton,
                ),
              ),
            ],
          ),
        ),
      ],
    );
  }

  Widget _buildActivePromptSection(
    AppLocalizations s,
    WatchAccountSyncState syncState, {
    required bool disabled,
  }) {
    final promptIdn = syncState.pendingPromptIdn!;
    final accountLabel = _formatAccountTypeLabel(
      syncState.pendingPromptAccountType,
      s,
    );
    return IosListSection(
      children: [
        Padding(
          padding: const EdgeInsets.fromLTRB(16, 12, 16, 12),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              Row(
                children: [
                  const Icon(
                    CupertinoIcons.exclamationmark_circle_fill,
                    color: IosColors.systemOrange,
                    size: 18,
                  ),
                  const SizedBox(width: 8),
                  Expanded(
                    child: Text(
                      s.appleAccountPromptBanner(accountLabel),
                      key: const ValueKey('apple_account_prompt_banner_text'),
                      style: const TextStyle(
                        color: IosColors.label,
                        fontSize: 14,
                        fontWeight: FontWeight.w500,
                      ),
                    ),
                  ),
                ],
              ),
              const SizedBox(height: 12),
              Row(
                children: [
                  Expanded(
                    child: CupertinoButton(
                      key: const ValueKey('apple_account_prompt_cancel_button'),
                      padding: const EdgeInsets.symmetric(vertical: 8),
                      color: IosColors.tertiarySystemBackground,
                      onPressed: disabled
                          ? null
                          : () => unawaited(_handleCancelPrompt(promptIdn)),
                      child: Text(
                        s.cancel,
                        style: const TextStyle(
                          color: IosColors.label,
                          fontSize: 15,
                        ),
                      ),
                    ),
                  ),
                  const SizedBox(width: 10),
                  Expanded(
                    child: CupertinoButton.filled(
                      key: const ValueKey(
                        'apple_account_prompt_respond_button',
                      ),
                      padding: const EdgeInsets.symmetric(vertical: 8),
                      onPressed: disabled
                          ? null
                          : () => unawaited(_handleRespondPrompt(promptIdn)),
                      child: Text(
                        s.appleAccountPromptRespondButton,
                        style: const TextStyle(fontSize: 15),
                      ),
                    ),
                  ),
                ],
              ),
            ],
          ),
        ),
      ],
    );
  }
}

class _TokenReadinessRow extends StatelessWidget {
  final String title;
  final bool ready;
  final String readyLabel;
  final String missingLabel;

  const _TokenReadinessRow({
    super.key,
    required this.title,
    required this.ready,
    required this.readyLabel,
    required this.missingLabel,
  });

  @override
  Widget build(BuildContext context) {
    return IosListTile(
      title: title,
      showChevron: false,
      trailingText: ready ? readyLabel : missingLabel,
      trailing: Icon(
        ready ? CupertinoIcons.check_mark : CupertinoIcons.minus,
        size: 16,
        color: ready ? IosColors.systemGreen : IosColors.secondaryLabel,
      ),
    );
  }
}
