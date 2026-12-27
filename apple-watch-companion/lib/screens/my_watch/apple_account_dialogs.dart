import 'dart:async';
import 'package:flutter/cupertino.dart';
import 'package:flutter/services.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../models/watch_apple_account.dart';
import '../../providers/watch_provider.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_form_controls.dart';
import 'watch_app_ui_helpers.dart';

/// Interactive HSA2 2FA modal supporting Trusted Device push codes, `-21669`
/// inline retry, SMS trusted-phone picker, and immediate cancellation.
Future<void> showAppleAccountTwoFactorDialog(BuildContext context) {
  return showCupertinoDialog<void>(
    context: context,
    barrierDismissible: false,
    builder: (_) => const _AppleAccountTwoFactorDialog(),
  );
}

class _AppleAccountTwoFactorDialog extends StatefulWidget {
  const _AppleAccountTwoFactorDialog();

  @override
  State<_AppleAccountTwoFactorDialog> createState() =>
      _AppleAccountTwoFactorDialogState();
}

class _AppleAccountTwoFactorDialogState
    extends State<_AppleAccountTwoFactorDialog> {
  final TextEditingController _codeController = TextEditingController();
  TrustedPhoneSummary? _selectedSmsPhone;
  String? _localValidationError;
  bool _submitting = false;
  int _lastErrorRevision = -1;
  bool _closed = false;

  @override
  void dispose() {
    _codeController.clear();
    _codeController.dispose();
    super.dispose();
  }

  void _closeOnce() {
    if (_closed || !mounted) return;
    final route = ModalRoute.of(context);
    if (route == null || !route.isActive) return;
    final navigator = Navigator.of(context);
    if (!route.isCurrent) {
      navigator.popUntil((r) => r == route);
    }
    if (!mounted || !route.isActive || !route.isCurrent) return;
    _closed = true;
    _codeController.clear();
    navigator.pop();
  }

  Future<void> _submit() async {
    if (_submitting) return;
    final s = Strings.of(context);
    final code = _codeController.text.trim();
    if (!isValidSixDigitCode(code)) {
      setState(() {
        _localValidationError = s.appleAccountTwoFactorCodeMustBeSixDigits;
      });
      return;
    }
    _codeController.clear();
    setState(() {
      _submitting = true;
      _localValidationError = null;
    });
    final provider = context.read<WatchProvider>();
    final smsPhone = _selectedSmsPhone;
    final receipt = smsPhone != null
        ? await provider.appleAccountSubmitSmsCode(
            phoneId: smsPhone.id,
            code: code,
          )
        : await provider.appleAccountSubmitTwoFactorCode(code);
    if (!mounted) return;
    setState(() {
      _submitting = false;
      if (!receipt.accepted) {
        _localValidationError = receipt.errorCode == 'INVALID_TWO_FACTOR_CODE'
            ? s.appleAccountTwoFactorCodeMustBeSixDigits
            : (localizeWatchAccountOrWalletError(receipt.errorCode, s) ??
                  s.appleAccountCommandRejected(
                    receipt.errorCode ?? receipt.status,
                  ));
      }
    });
  }

  Future<void> _resendTrustedDevice() async {
    if (_submitting) return;
    setState(() {
      _submitting = true;
      _localValidationError = null;
    });
    await context.read<WatchProvider>().appleAccountTriggerTwoFactor();
    if (!mounted) return;
    setState(() => _submitting = false);
  }

  Future<void> _pickSmsPhone(List<TrustedPhoneSummary> phones) async {
    if (_submitting || phones.isEmpty) return;
    final s = Strings.of(context);
    final chosen = await showCupertinoModalPopup<TrustedPhoneSummary>(
      context: context,
      builder: (sheetContext) => CupertinoActionSheet(
        title: Text(s.appleAccountTwoFactorSelectPhoneTitle),
        actions: [
          for (final phone in phones)
            CupertinoActionSheetAction(
              key: ValueKey('apple_account_sms_phone_${phone.id}'),
              onPressed: () => Navigator.of(sheetContext).pop(phone),
              child: Text(phone.obfuscatedNumber),
            ),
        ],
        cancelButton: CupertinoActionSheetAction(
          isDefaultAction: true,
          onPressed: () => Navigator.of(sheetContext).pop(),
          child: Text(s.cancel),
        ),
      ),
    );
    if (chosen == null || !mounted) return;
    _codeController.clear();
    setState(() {
      _submitting = true;
      _localValidationError = null;
    });
    final receipt = await context
        .read<WatchProvider>()
        .appleAccountRequestSmsCode(chosen.id);
    if (!mounted) return;
    setState(() {
      _submitting = false;
      if (receipt.accepted) {
        _selectedSmsPhone = chosen;
      } else {
        _localValidationError =
            localizeWatchAccountOrWalletError(receipt.errorCode, s) ??
            s.appleAccountCommandRejected(receipt.errorCode ?? receipt.status);
      }
    });
  }

  Future<void> _cancel() async {
    _codeController.clear();
    unawaited(context.read<WatchProvider>().appleAccountCancelSignIn());
    _closeOnce();
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final status = context.select<WatchProvider, AppleAccountCompanionStatus?>(
      (p) => p.appleAccountStatus,
    );

    if (status != null &&
        status.phase != AppleAccountAuthPhase.awaitingTwoFactor &&
        status.phase != AppleAccountAuthPhase.verifyingTwoFactor) {
      WidgetsBinding.instance.addPostFrameCallback((_) => _closeOnce());
    }

    if (status != null &&
        status.isInvalidTwoFactorCode &&
        status.revision != _lastErrorRevision) {
      _lastErrorRevision = status.revision;
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (mounted) _codeController.clear();
      });
    }

    final verifying =
        _submitting ||
        status?.phase == AppleAccountAuthPhase.verifyingTwoFactor;
    final phones = status?.trustedPhones ?? const <TrustedPhoneSummary>[];
    final errorMessage =
        _localValidationError ??
        (status != null && status.isInvalidTwoFactorCode
            ? s.appleAccountTwoFactorInvalidCode
            : (status?.errorCode != null
                  ? (localizeWatchAccountOrWalletError(status!.errorCode, s) ??
                        s.appleAccountErrorBanner(status.errorCode!))
                  : null));

    final promptText = _selectedSmsPhone != null
        ? s.appleAccountTwoFactorSmsMessage(_selectedSmsPhone!.obfuscatedNumber)
        : s.appleAccountTwoFactorTrustedDeviceMessage;

    return CupertinoAlertDialog(
      title: Text(s.appleAccountTwoFactorTitle),
      content: Padding(
        padding: const EdgeInsets.only(top: 10),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Text(promptText, style: const TextStyle(fontSize: 13)),
            const SizedBox(height: 12),
            Opacity(
              opacity: verifying ? 0.6 : 1.0,
              child: CupertinoTextField(
                key: const ValueKey('apple_account_2fa_code_field'),
                controller: _codeController,
                autofocus: true,
                enabled: !verifying,
                keyboardType: TextInputType.number,
                textInputAction: TextInputAction.done,
                textAlign: TextAlign.center,
                autocorrect: false,
                enableSuggestions: false,
                autofillHints: null,
                maxLength: 6,
                inputFormatters: [
                  FilteringTextInputFormatter.digitsOnly,
                  LengthLimitingTextInputFormatter(6),
                ],
                placeholder: s.appleAccountTwoFactorCodePlaceholder,
                placeholderStyle: iosTextFieldPlaceholderStyle.copyWith(
                  fontSize: 16,
                ),
                style: const TextStyle(
                  color: IosColors.label,
                  fontSize: 20,
                  letterSpacing: 6,
                  fontWeight: FontWeight.w600,
                ),
                decoration: iosTextFieldDecoration(
                  hasError: errorMessage != null,
                ),
                padding: const EdgeInsets.symmetric(
                  horizontal: 12,
                  vertical: 10,
                ),
                onSubmitted: (_) => unawaited(_submit()),
              ),
            ),
            if (verifying) ...[
              const SizedBox(height: 10),
              const Center(child: CupertinoActivityIndicator()),
            ],
            if (errorMessage != null) ...[
              const SizedBox(height: 8),
              Text(
                errorMessage,
                key: const ValueKey('apple_account_2fa_error_text'),
                style: const TextStyle(
                  color: IosColors.systemRed,
                  fontSize: 12.5,
                ),
              ),
            ],
            if (phones.isNotEmpty) ...[
              const SizedBox(height: 4),
              CupertinoButton(
                key: const ValueKey('apple_account_2fa_sms_button'),
                padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 4),
                minimumSize: const Size(44, 44),
                onPressed: verifying ? null : () => _pickSmsPhone(phones),
                child: Text(
                  s.appleAccountTwoFactorUseSms,
                  style: TextStyle(
                    fontSize: 13.5,
                    color: verifying
                        ? IosColors.systemGray2
                        : IosColors.systemBlue,
                  ),
                ),
              ),
            ],
            if (_selectedSmsPhone == null)
              CupertinoButton(
                key: const ValueKey('apple_account_2fa_resend_button'),
                padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 4),
                minimumSize: const Size(44, 44),
                onPressed: verifying ? null : _resendTrustedDevice,
                child: Text(
                  s.appleAccountTwoFactorResendPush,
                  style: TextStyle(
                    fontSize: 13,
                    color: verifying
                        ? IosColors.systemGray2
                        : IosColors.secondaryLabel,
                  ),
                ),
              ),
          ],
        ),
      ),
      actions: [
        CupertinoDialogAction(
          key: const ValueKey('apple_account_2fa_cancel_button'),
          isDestructiveAction: true,
          onPressed: _cancel,
          child: Text(s.cancel),
        ),
        CupertinoDialogAction(
          key: const ValueKey('apple_account_2fa_verify_button'),
          isDefaultAction: true,
          onPressed: verifying ? null : _submit,
          child: Text(s.appleAccountTwoFactorVerifyButton),
        ),
      ],
    );
  }
}

/// One-time obscured password dialog for syncing iCloud (`AppleAccount`) when
/// passwordless Yorktown tokens (`!hasPlt || !hasIdmsData`) are unavailable.
Future<String?> showAppleAccountRawPasswordDialog(BuildContext context) {
  return showCupertinoDialog<String>(
    context: context,
    barrierDismissible: false,
    builder: (_) => const _OneTimeSecretDialog(
      fieldKey: ValueKey('apple_account_raw_password_field'),
      submitKey: ValueKey('apple_account_raw_password_submit'),
      cancelKey: ValueKey('apple_account_raw_password_cancel'),
      isRawPasswordFallback: true,
    ),
  );
}

/// One-time obscured credential dialog for answering an active Watch `accountssync` `prompt`.
Future<String?> showWatchAccountPromptRespondDialog(BuildContext context) {
  return showCupertinoDialog<String>(
    context: context,
    barrierDismissible: false,
    builder: (_) => const _OneTimeSecretDialog(
      fieldKey: ValueKey('apple_account_prompt_credential_field'),
      submitKey: ValueKey('apple_account_prompt_credential_submit'),
      cancelKey: ValueKey('apple_account_prompt_credential_cancel'),
      isRawPasswordFallback: false,
    ),
  );
}

class _OneTimeSecretDialog extends StatefulWidget {
  final Key fieldKey;
  final Key submitKey;
  final Key cancelKey;
  final bool isRawPasswordFallback;

  const _OneTimeSecretDialog({
    required this.fieldKey,
    required this.submitKey,
    required this.cancelKey,
    required this.isRawPasswordFallback,
  });

  @override
  State<_OneTimeSecretDialog> createState() => _OneTimeSecretDialogState();
}

class _OneTimeSecretDialogState extends State<_OneTimeSecretDialog> {
  final TextEditingController _controller = TextEditingController();

  @override
  void dispose() {
    _controller.clear();
    _controller.dispose();
    super.dispose();
  }

  void _submit() {
    final secret = _controller.text;
    if (secret.isEmpty) return;
    _controller.clear();
    Navigator.of(context).pop(secret);
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    return CupertinoAlertDialog(
      title: Text(
        widget.isRawPasswordFallback
            ? s.appleAccountRawPasswordDialogTitle
            : s.appleAccountPromptDialogTitle,
      ),
      content: Padding(
        padding: const EdgeInsets.only(top: 10),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Text(
              widget.isRawPasswordFallback
                  ? s.appleAccountRawPasswordDialogMessage
                  : s.appleAccountPromptDialogMessage,
              style: const TextStyle(fontSize: 13),
            ),
            const SizedBox(height: 12),
            CupertinoTextField(
              key: widget.fieldKey,
              controller: _controller,
              autofocus: true,
              textInputAction: TextInputAction.done,
              obscureText: true,
              autocorrect: false,
              enableSuggestions: false,
              autofillHints: null,
              placeholder: widget.isRawPasswordFallback
                  ? s.appleAccountPasswordPlaceholder
                  : s.appleAccountPromptCredentialPlaceholder,
              placeholderStyle: iosTextFieldPlaceholderStyle.copyWith(
                fontSize: 15,
              ),
              style: const TextStyle(color: IosColors.label, fontSize: 15),
              decoration: iosTextFieldDecoration(),
              padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 9),
              onChanged: (_) => setState(() {}),
              onSubmitted: (_) => _submit(),
            ),
          ],
        ),
      ),
      actions: [
        CupertinoDialogAction(
          key: widget.cancelKey,
          onPressed: () {
            _controller.clear();
            Navigator.of(context).pop();
          },
          child: Text(s.cancel),
        ),
        CupertinoDialogAction(
          key: widget.submitKey,
          isDefaultAction: true,
          onPressed: _controller.text.isEmpty ? null : _submit,
          child: Text(
            widget.isRawPasswordFallback
                ? s.appleAccountSyncAction
                : s.appleAccountPromptSubmitButton,
          ),
        ),
      ],
    );
  }
}

/// Destructive sign-out confirmation dialog with optional Watch removal toggle.
Future<({bool confirmed, bool removeFromWatch})?> showAppleAccountSignOutDialog(
  BuildContext context, {
  required bool watchConnected,
}) {
  return showCupertinoDialog<({bool confirmed, bool removeFromWatch})>(
    context: context,
    builder: (_) => _AppleAccountSignOutDialog(watchConnected: watchConnected),
  );
}

class _AppleAccountSignOutDialog extends StatefulWidget {
  final bool watchConnected;

  const _AppleAccountSignOutDialog({required this.watchConnected});

  @override
  State<_AppleAccountSignOutDialog> createState() =>
      _AppleAccountSignOutDialogState();
}

class _AppleAccountSignOutDialogState
    extends State<_AppleAccountSignOutDialog> {
  bool _removeFromWatch = false;

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    return CupertinoAlertDialog(
      title: Text(s.appleAccountSignOutDialogTitle),
      content: Padding(
        padding: const EdgeInsets.only(top: 8),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            Text(
              s.appleAccountSignOutDialogMessage,
              style: const TextStyle(fontSize: 13),
            ),
            if (widget.watchConnected) ...[
              const SizedBox(height: 12),
              Row(
                children: [
                  Expanded(
                    child: Text(
                      s.appleAccountSignOutAlsoRemoveFromWatch,
                      textAlign: TextAlign.start,
                      style: const TextStyle(fontSize: 13),
                    ),
                  ),
                  const SizedBox(width: 8),
                  CupertinoSwitch(
                    key: const ValueKey(
                      'apple_account_signout_remove_watch_switch',
                    ),
                    value: _removeFromWatch,
                    activeTrackColor: IosColors.systemRed,
                    onChanged: (v) => setState(() => _removeFromWatch = v),
                  ),
                ],
              ),
            ],
          ],
        ),
      ),
      actions: [
        CupertinoDialogAction(
          onPressed: () => Navigator.of(context).pop(),
          child: Text(s.cancel),
        ),
        CupertinoDialogAction(
          key: const ValueKey('apple_account_signout_confirm_button'),
          isDestructiveAction: true,
          onPressed: () => Navigator.of(
            context,
          ).pop((confirmed: true, removeFromWatch: _removeFromWatch)),
          child: Text(s.appleAccountSignOutButton),
        ),
      ],
    );
  }
}

/// Action sheet to remove Media & Purchases or iCloud from Apple Watch.
Future<String?> showRemoveWatchAccountDialog(
  BuildContext context, {
  required bool hasMediaAccount,
  required bool hasICloudAccount,
}) {
  final showBoth = !hasMediaAccount && !hasICloudAccount;
  return showCupertinoModalPopup<String>(
    context: context,
    builder: (sheetContext) {
      final s = Strings.of(sheetContext);
      return CupertinoActionSheet(
        title: Text(s.appleAccountRemoveDialogTitle),
        actions: [
          if (showBoth || hasMediaAccount)
            CupertinoActionSheetAction(
              key: const ValueKey('apple_account_remove_media_action'),
              isDestructiveAction: true,
              onPressed: () =>
                  Navigator.of(sheetContext).pop(kAppleAccountTypeItunesStore),
              child: Text(s.appleAccountRemoveMediaAction),
            ),
          if (showBoth || hasICloudAccount)
            CupertinoActionSheetAction(
              key: const ValueKey('apple_account_remove_icloud_action'),
              isDestructiveAction: true,
              onPressed: () =>
                  Navigator.of(sheetContext).pop(kAppleAccountTypeAppleAccount),
              child: Text(s.appleAccountRemoveICloudAction),
            ),
        ],
        cancelButton: CupertinoActionSheetAction(
          isDefaultAction: true,
          onPressed: () => Navigator.of(sheetContext).pop(),
          child: Text(s.cancel),
        ),
      );
    },
  );
}
