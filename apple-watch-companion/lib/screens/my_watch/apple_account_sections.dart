import 'package:flutter/cupertino.dart';
import '../../l10n/strings.dart';
import '../../models/watch_apple_account.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_filled_button.dart';
import '../../widgets/ios_form_controls.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import 'watch_app_ui_helpers.dart';

String _formatAccountTypeLabel(String? accountType, AppLocalizations s) {
  return switch (accountType) {
    kAppleAccountTypeItunesStore => s.appleAccountMediaPurchasesRow,
    kAppleAccountTypeAppleAccount => s.appleAccountICloudRow,
    _ => s.appleAccountTitle,
  };
}

/// Builds a direct [IosListTile] showing Ready/Missing status with icon so
/// [IosListSection] computes divider insets directly from the tile.
IosListTile buildAppleAccountTokenReadinessRow({
  Key? key,
  required String title,
  required bool ready,
  required String readyLabel,
  required String missingLabel,
  IconData? icon,
  Color? iconBackgroundColor,
}) {
  return IosListTile(
    key: key,
    icon: icon,
    iconBackgroundColor: iconBackgroundColor,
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

/// Stateless Apple Account sign-in form; controllers remain owned, cleared, and
/// disposed by `_AppleAccountScreenState`.
class AppleAccountSignInFormSection extends StatelessWidget {
  final AppLocalizations strings;
  final String anisetteMode;
  final bool connected;
  final bool busy;
  final bool obscurePassword;
  final String? urlValidationError;
  final String? emailValidationError;
  final String? passwordValidationError;
  final TextEditingController emailController;
  final TextEditingController passwordController;
  final TextEditingController anisetteUrlController;
  final ValueChanged<String> onAnisetteModeChanged;
  final VoidCallback onAnisetteUrlChanged;
  final VoidCallback onEmailChanged;
  final VoidCallback onPasswordChanged;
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
    this.emailValidationError,
    this.passwordValidationError,
    required this.emailController,
    required this.passwordController,
    required this.anisetteUrlController,
    required this.onAnisetteModeChanged,
    required this.onAnisetteUrlChanged,
    required this.onEmailChanged,
    required this.onPasswordChanged,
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
              IgnorePointer(
                ignoring: busy,
                child: AnimatedOpacity(
                  duration: const Duration(milliseconds: 150),
                  opacity: busy ? 0.5 : 1.0,
                  child: CupertinoSlidingSegmentedControl<String>(
                    key: const ValueKey('apple_account_anisette_mode_control'),
                    groupValue: anisetteMode,
                    children: {
                      kAnisetteModeWatchDirect: Padding(
                        padding: const EdgeInsets.symmetric(horizontal: 4),
                        child: Text(
                          s.appleAccountAnisetteWatchHardware,
                          maxLines: 1,
                          softWrap: false,
                          overflow: TextOverflow.ellipsis,
                          style: const TextStyle(fontSize: 13),
                        ),
                      ),
                      kAnisetteModeCompanionProxied: Padding(
                        padding: const EdgeInsets.symmetric(horizontal: 4),
                        child: Text(
                          s.appleAccountAnisetteCompanionProxied,
                          maxLines: 1,
                          softWrap: false,
                          overflow: TextOverflow.ellipsis,
                          style: const TextStyle(fontSize: 13),
                        ),
                      ),
                    },
                    onValueChanged: (value) {
                      if (!busy && value != null) onAnisetteModeChanged(value);
                    },
                  ),
                ),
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
                Opacity(
                  opacity: busy ? 0.6 : 1.0,
                  child: CupertinoTextField(
                    key: const ValueKey('apple_account_anisette_url_field'),
                    controller: anisetteUrlController,
                    enabled: !busy,
                    keyboardType: TextInputType.url,
                    textInputAction: TextInputAction.next,
                    autocorrect: false,
                    enableSuggestions: false,
                    autofillHints: null,
                    placeholder: s.appleAccountAnisetteUrlPlaceholder,
                    placeholderStyle: iosTextFieldPlaceholderStyle.copyWith(
                      fontSize: 15,
                    ),
                    style: const TextStyle(
                      color: IosColors.label,
                      fontSize: 15,
                    ),
                    decoration: iosTextFieldDecoration(
                      hasError: urlValidationError != null,
                    ),
                    padding: const EdgeInsets.symmetric(
                      horizontal: 12,
                      vertical: 10,
                    ),
                    onChanged: (_) => onAnisetteUrlChanged(),
                  ),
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
              Opacity(
                opacity: busy ? 0.6 : 1.0,
                child: CupertinoTextField(
                  key: const ValueKey('apple_account_email_field'),
                  controller: emailController,
                  enabled: !busy,
                  keyboardType: TextInputType.emailAddress,
                  textInputAction: TextInputAction.next,
                  autocorrect: false,
                  enableSuggestions: false,
                  autofillHints: null,
                  placeholder: s.appleAccountEmailPlaceholder,
                  placeholderStyle: iosTextFieldPlaceholderStyle.copyWith(
                    fontSize: 15,
                  ),
                  style: const TextStyle(color: IosColors.label, fontSize: 15),
                  decoration: iosTextFieldDecoration(
                    hasError: emailValidationError != null,
                  ),
                  padding: const EdgeInsets.symmetric(
                    horizontal: 12,
                    vertical: 10,
                  ),
                  onChanged: (_) => onEmailChanged(),
                ),
              ),
              if (emailValidationError != null) ...[
                const SizedBox(height: 6),
                Text(
                  emailValidationError!,
                  key: const ValueKey('apple_account_email_error'),
                  style: const TextStyle(
                    color: IosColors.systemRed,
                    fontSize: 12.5,
                  ),
                ),
              ],
              const SizedBox(height: 12),
              Text(
                s.appleAccountPasswordLabel,
                style: const TextStyle(
                  color: IosColors.secondaryLabel,
                  fontSize: 13,
                ),
              ),
              const SizedBox(height: 6),
              Opacity(
                opacity: busy ? 0.6 : 1.0,
                child: CupertinoTextField(
                  key: const ValueKey('apple_account_password_field'),
                  controller: passwordController,
                  enabled: !busy,
                  obscureText: obscurePassword,
                  textInputAction: TextInputAction.done,
                  autocorrect: false,
                  enableSuggestions: false,
                  autofillHints: null,
                  placeholder: s.appleAccountPasswordPlaceholder,
                  placeholderStyle: iosTextFieldPlaceholderStyle.copyWith(
                    fontSize: 15,
                  ),
                  style: const TextStyle(color: IosColors.label, fontSize: 15),
                  decoration: iosTextFieldDecoration(
                    hasError: passwordValidationError != null,
                  ),
                  padding: const EdgeInsets.symmetric(
                    horizontal: 12,
                    vertical: 10,
                  ),
                  suffix: CupertinoButton(
                    key: const ValueKey(
                      'apple_account_password_visibility_toggle',
                    ),
                    padding: const EdgeInsets.symmetric(horizontal: 10),
                    minimumSize: const Size.square(44),
                    onPressed: onTogglePasswordVisibility,
                    child: Semantics(
                      label: s.appleAccountPasswordLabel,
                      toggled: !obscurePassword,
                      button: true,
                      child: Icon(
                        obscurePassword
                            ? CupertinoIcons.eye
                            : CupertinoIcons.eye_slash,
                        size: 18,
                        color: IosColors.secondaryLabel,
                      ),
                    ),
                  ),
                  onChanged: (_) => onPasswordChanged(),
                  onSubmitted: (busy || watchDirectUnavailable)
                      ? null
                      : (_) => onSubmit(),
                ),
              ),
              if (passwordValidationError != null) ...[
                const SizedBox(height: 6),
                Text(
                  passwordValidationError!,
                  key: const ValueKey('apple_account_password_error'),
                  style: const TextStyle(
                    color: IosColors.systemRed,
                    fontSize: 12.5,
                  ),
                ),
              ],
              const SizedBox(height: 14),
              IosFilledButton(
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
                      minimumSize: const Size.square(44),
                      color: IosColors.tertiarySystemBackground,
                      disabledColor: IosColors.tertiarySystemBackground,
                      onPressed: disabled
                          ? null
                          : () => onCancelPrompt(promptIdn),
                      child: Text(
                        s.cancel,
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                        style: TextStyle(
                          color: disabled
                              ? IosColors.systemGray2
                              : IosColors.label,
                          fontSize: 15,
                        ),
                      ),
                    ),
                  ),
                  const SizedBox(width: 10),
                  Expanded(
                    child: IosFilledButton(
                      key: const ValueKey(
                        'apple_account_prompt_respond_button',
                      ),
                      padding: const EdgeInsets.symmetric(vertical: 8),
                      minHeight: 44,
                      onPressed: disabled
                          ? null
                          : () => onRespondPrompt(promptIdn),
                      child: Text(
                        s.appleAccountPromptRespondButton,
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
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

const Set<String> _anisetteFailureErrorCodes = {
  'ANISETTE_FAILED',
  'ANISETTE_TIMEOUT',
  'ANISETTE_MALFORMED',
};

/// Live Apple Watch accounts (`NSSAccountsInfo`) & `accountssync` controls card.
class AppleAccountWatchSection extends StatelessWidget {
  final AppLocalizations strings;
  final bool connected;
  final bool signedIn;
  final bool authBusy;
  final bool watchLocked;
  final AppleAccountCompanionStatus? status;
  final WatchAccountsInfoSnapshot? watchAccounts;
  final WatchAccountSyncState? syncState;
  final VoidCallback onSyncMedia;
  final ValueChanged<AppleAccountCompanionStatus> onSyncICloud;
  final VoidCallback onRefreshWatchAccounts;
  final VoidCallback? onRefreshWatchAnisette;
  final ValueChanged<WatchAccountsInfoSnapshot?> onRemoveFromWatch;
  final ValueChanged<String> onCancelPrompt;
  final ValueChanged<String> onRespondPrompt;

  const AppleAccountWatchSection({
    super.key,
    required this.strings,
    required this.connected,
    required this.signedIn,
    required this.authBusy,
    this.watchLocked = false,
    required this.status,
    required this.watchAccounts,
    required this.syncState,
    required this.onSyncMedia,
    required this.onSyncICloud,
    required this.onRefreshWatchAccounts,
    this.onRefreshWatchAnisette,
    required this.onRemoveFromWatch,
    required this.onCancelPrompt,
    required this.onRespondPrompt,
  });

  @override
  Widget build(BuildContext context) {
    final s = strings;
    if (!connected) {
      return WatchStatusBanner.offline(
        key: const ValueKey('apple_account_watch_offline_banner'),
        text: s.appleAccountWatchConnectHint,
      );
    }
    final isSyncing = syncState?.isSyncing == true;
    final (
      String anisetteLabel,
      IconData anisetteIcon,
      Color anisetteIconColor,
    ) = watchAccounts?.anisettePresent == true
        ? (
            s.appleAccountTokenReady,
            CupertinoIcons.check_mark,
            IosColors.systemGreen,
          )
        : watchLocked
        ? (
            s.appleAccountWatchAnisetteUnlockWatch,
            CupertinoIcons.lock_fill,
            IosColors.systemOrange,
          )
        : _anisetteFailureErrorCodes.contains(watchAccounts?.lastErrorCode)
        ? (
            s.appleAccountTokenMissing,
            CupertinoIcons.minus,
            IosColors.secondaryLabel,
          )
        : (
            s.appleAccountWatchAnisetteOnDemand,
            CupertinoIcons.bolt_fill,
            IosColors.systemBlue,
          );
    final syncFailureText =
        localizeWatchAccountOrWalletError(syncState?.lastErrorReason, s) ??
        s.appleAccountSyncStateFailed(
          syncState?.lastErrorReason ?? syncState?.lastErrorDomain ?? 'FAILED',
        );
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
          WatchStatusBanner.feedback(
            key: const ValueKey('apple_account_syncing_banner'),
            text: s.appleAccountSyncStateSyncing,
            isError: false,
            pending: true,
          ),
        if (syncState != null &&
            syncState!.state == WatchAccountSyncPhase.synced)
          WatchStatusBanner.feedback(
            key: const ValueKey('apple_account_synced_banner'),
            text: s.appleAccountSyncStateSynced,
            isError: false,
          ),
        if (syncState != null &&
            syncState!.state == WatchAccountSyncPhase.failed)
          WatchStatusBanner.feedback(
            key: const ValueKey('apple_account_sync_failed_banner'),
            text: syncFailureText,
            isError: true,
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
            buildAppleAccountTokenReadinessRow(
              key: const ValueKey('apple_account_watch_akdevice_row'),
              title: s.appleAccountWatchAkDeviceRow,
              ready: watchAccounts?.watchDevicePresent == true,
              readyLabel: s.appleAccountTokenReady,
              missingLabel: s.appleAccountTokenMissing,
            ),
            IosListTile(
              key: const ValueKey('apple_account_watch_anisette_row'),
              title: s.appleAccountWatchHardwareAnisetteRow,
              showChevron: false,
              trailingText: anisetteLabel,
              trailing: Icon(anisetteIcon, size: 16, color: anisetteIconColor),
              onTap: (!authBusy && !isSyncing && !watchLocked)
                  ? onRefreshWatchAnisette
                  : null,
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
