import 'package:flutter/cupertino.dart';
import '../../l10n/strings.dart';
import '../../models/watch_apple_account.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import 'watch_app_ui_helpers.dart';

BoxDecoration _appleAccountTextFieldDecoration({bool hasError = false}) =>
    BoxDecoration(
      color: IosColors.searchFieldBackground,
      borderRadius: BorderRadius.circular(10),
      border: Border.all(
        color: hasError ? IosColors.systemRed : IosColors.separator,
        width: 0.5,
      ),
    );

String _formatAccountTypeLabel(String? accountType, AppLocalizations s) {
  return switch (accountType) {
    kAppleAccountTypeItunesStore => s.appleAccountMediaPurchasesRow,
    kAppleAccountTypeAppleAccount => s.appleAccountICloudRow,
    _ => s.appleAccountTitle,
  };
}

/// Compact token/hardware readiness tile showing Ready/Missing status with icon.
class AppleAccountTokenReadinessRow extends StatelessWidget {
  final String title;
  final bool ready;
  final String readyLabel;
  final String missingLabel;

  const AppleAccountTokenReadinessRow({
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

/// Stateless Apple Account sign-in form; controllers remain owned, cleared, and
/// disposed by `_AppleAccountScreenState`.
class AppleAccountSignInFormSection extends StatelessWidget {
  final AppLocalizations strings;
  final String anisetteMode;
  final bool connected;
  final bool busy;
  final bool obscurePassword;
  final String? urlValidationError;
  final TextEditingController emailController;
  final TextEditingController passwordController;
  final TextEditingController anisetteUrlController;
  final ValueChanged<String> onAnisetteModeChanged;
  final VoidCallback onAnisetteUrlChanged;
  final VoidCallback onTogglePasswordVisibility;
  final VoidCallback onSubmit;

  const AppleAccountSignInFormSection({
    super.key,
    required this.strings,
    required this.anisetteMode,
    required this.connected,
    required this.busy,
    required this.obscurePassword,
    required this.urlValidationError,
    required this.emailController,
    required this.passwordController,
    required this.anisetteUrlController,
    required this.onAnisetteModeChanged,
    required this.onAnisetteUrlChanged,
    required this.onTogglePasswordVisibility,
    required this.onSubmit,
  });

  @override
  Widget build(BuildContext context) {
    final s = strings;
    final watchDirectUnavailable =
        anisetteMode == kAnisetteModeWatchDirect && !connected;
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
                groupValue: anisetteMode,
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
                        if (value != null) onAnisetteModeChanged(value);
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
              if (anisetteMode == kAnisetteModeCompanionProxied) ...[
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
                  controller: anisetteUrlController,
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
                  decoration: _appleAccountTextFieldDecoration(
                    hasError: urlValidationError != null,
                  ),
                  padding: const EdgeInsets.symmetric(
                    horizontal: 12,
                    vertical: 10,
                  ),
                  onChanged: (_) => onAnisetteUrlChanged(),
                ),
                if (urlValidationError != null) ...[
                  const SizedBox(height: 6),
                  Text(
                    urlValidationError!,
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
                controller: emailController,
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
                decoration: _appleAccountTextFieldDecoration(),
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
                controller: passwordController,
                enabled: !busy,
                obscureText: obscurePassword,
                autocorrect: false,
                enableSuggestions: false,
                autofillHints: null,
                placeholder: s.appleAccountPasswordPlaceholder,
                placeholderStyle: const TextStyle(
                  color: IosColors.secondaryLabel,
                  fontSize: 15,
                ),
                style: const TextStyle(color: IosColors.label, fontSize: 15),
                decoration: _appleAccountTextFieldDecoration(),
                padding: const EdgeInsets.symmetric(
                  horizontal: 12,
                  vertical: 10,
                ),
                suffix: CupertinoButton(
                  key: const ValueKey('apple_account_password_visibility_toggle'),
                  padding: const EdgeInsets.symmetric(horizontal: 10),
                  minimumSize: const Size(36, 36),
                  onPressed: onTogglePasswordVisibility,
                  child: Icon(
                    obscurePassword
                        ? CupertinoIcons.eye
                        : CupertinoIcons.eye_slash,
                    size: 18,
                    color: IosColors.secondaryLabel,
                  ),
                ),
                onSubmitted: (busy || watchDirectUnavailable)
                    ? null
                    : (_) => onSubmit(),
              ),
              const SizedBox(height: 14),
              CupertinoButton.filled(
                key: const ValueKey('apple_account_sign_in_button'),
                onPressed: (busy || watchDirectUnavailable) ? null : onSubmit,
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
}

/// Active Watch `accountssync` credential prompt banner and action buttons.
class AppleAccountWatchPromptSection extends StatelessWidget {
  final AppLocalizations strings;
  final WatchAccountSyncState syncState;
  final bool disabled;
  final ValueChanged<String> onCancelPrompt;
  final ValueChanged<String> onRespondPrompt;

  const AppleAccountWatchPromptSection({
    super.key,
    required this.strings,
    required this.syncState,
    required this.disabled,
    required this.onCancelPrompt,
    required this.onRespondPrompt,
  });

  @override
  Widget build(BuildContext context) {
    final s = strings;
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
                          : () => onCancelPrompt(promptIdn),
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
                          : () => onRespondPrompt(promptIdn),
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

/// Live Apple Watch accounts (`NSSAccountsInfo`) & `accountssync` controls card.
class AppleAccountWatchSection extends StatelessWidget {
  final AppLocalizations strings;
  final bool connected;
  final bool signedIn;
  final bool authBusy;
  final AppleAccountCompanionStatus? status;
  final WatchAccountsInfoSnapshot? watchAccounts;
  final WatchAccountSyncState? syncState;
  final VoidCallback onSyncMedia;
  final ValueChanged<AppleAccountCompanionStatus> onSyncICloud;
  final VoidCallback onRefreshWatchAccounts;
  final ValueChanged<WatchAccountsInfoSnapshot?> onRemoveFromWatch;
  final ValueChanged<String> onCancelPrompt;
  final ValueChanged<String> onRespondPrompt;

  const AppleAccountWatchSection({
    super.key,
    required this.strings,
    required this.connected,
    required this.signedIn,
    required this.authBusy,
    required this.status,
    required this.watchAccounts,
    required this.syncState,
    required this.onSyncMedia,
    required this.onSyncICloud,
    required this.onRefreshWatchAccounts,
    required this.onRemoveFromWatch,
    required this.onCancelPrompt,
    required this.onRespondPrompt,
  });

  @override
  Widget build(BuildContext context) {
    final s = strings;
    if (!connected) {
      return WatchStatusBanner(
        key: const ValueKey('apple_account_watch_offline_banner'),
        icon: CupertinoIcons.wifi_slash,
        tint: IosColors.systemOrange,
        text: s.appleAccountWatchConnectHint,
      );
    }
    final isSyncing = syncState?.isSyncing == true;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        if (syncState != null && syncState!.hasPendingPrompt)
          AppleAccountWatchPromptSection(
            strings: s,
            syncState: syncState!,
            disabled: authBusy,
            onCancelPrompt: onCancelPrompt,
            onRespondPrompt: onRespondPrompt,
          ),
        if (syncState != null &&
            syncState!.state == WatchAccountSyncPhase.syncing)
          WatchStatusBanner(
            key: const ValueKey('apple_account_syncing_banner'),
            icon: CupertinoIcons.arrow_2_circlepath,
            tint: IosColors.systemBlue,
            leading: const CupertinoActivityIndicator(radius: 8),
            text: s.appleAccountSyncStateSyncing,
          ),
        if (syncState != null &&
            syncState!.state == WatchAccountSyncPhase.synced)
          WatchStatusBanner(
            key: const ValueKey('apple_account_synced_banner'),
            icon: CupertinoIcons.checkmark_circle_fill,
            tint: IosColors.systemGreen,
            text: s.appleAccountSyncStateSynced,
          ),
        if (syncState != null &&
            syncState!.state == WatchAccountSyncPhase.failed)
          WatchStatusBanner(
            key: const ValueKey('apple_account_sync_failed_banner'),
            icon: CupertinoIcons.exclamationmark_triangle_fill,
            tint: IosColors.systemRed,
            text: s.appleAccountSyncStateFailed(
              syncState!.lastErrorReason ??
                  syncState!.lastErrorDomain ??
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
              trailingText: watchAccounts?.iCloudAccount != null
                  ? s.appleAccountWatchPresent
                  : s.appleAccountWatchNotSignedIn,
            ),
            IosListTile(
              key: const ValueKey('apple_account_watch_media_row'),
              icon: CupertinoIcons.bag_fill,
              iconBackgroundColor: IosColors.systemBlue,
              title: s.appleAccountMediaPurchasesRow,
              showChevron: false,
              trailingText: watchAccounts?.mediaAccount != null
                  ? s.appleAccountWatchPresent
                  : s.appleAccountWatchNotSignedIn,
            ),
          ],
        ),
        IosListSection(
          header: s.appleAccountWatchHardwareSection,
          children: [
            AppleAccountTokenReadinessRow(
              key: const ValueKey('apple_account_watch_akdevice_row'),
              title: s.appleAccountWatchAkDeviceRow,
              ready: watchAccounts?.watchDevicePresent == true,
              readyLabel: s.appleAccountTokenReady,
              missingLabel: s.appleAccountTokenMissing,
            ),
            AppleAccountTokenReadinessRow(
              key: const ValueKey('apple_account_watch_anisette_row'),
              title: s.appleAccountWatchHardwareAnisetteRow,
              ready: watchAccounts?.anisettePresent == true,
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
              onTap: onSyncMedia,
            ),
            IosListTile(
              key: const ValueKey('apple_account_sync_icloud_button'),
              icon: CupertinoIcons.cloud_upload_fill,
              iconBackgroundColor: IosColors.systemBlue,
              title: s.appleAccountSyncICloudButton,
              isAccentAction: true,
              showChevron: false,
              enabled: !authBusy && !isSyncing && signedIn,
              onTap: status == null ? null : () => onSyncICloud(status!),
            ),
            IosListTile(
              key: const ValueKey('apple_account_refresh_watch_button'),
              icon: CupertinoIcons.refresh,
              iconBackgroundColor: IosColors.systemGray,
              title: s.appleAccountRefreshWatchAccounts,
              showChevron: false,
              enabled: !authBusy && !isSyncing,
              onTap: onRefreshWatchAccounts,
            ),
            IosListTile(
              key: const ValueKey('apple_account_remove_watch_button'),
              icon: CupertinoIcons.trash_fill,
              iconBackgroundColor: IosColors.systemRed,
              title: s.appleAccountRemoveFromWatchButton,
              isDestructive: true,
              showChevron: false,
              enabled: !authBusy && !isSyncing,
              onTap: () => onRemoveFromWatch(watchAccounts),
            ),
          ],
        ),
      ],
    );
  }
}
