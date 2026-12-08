import 'dart:convert';
import 'package:flutter/cupertino.dart';
import '../../../l10n/strings.dart';
import '../../../theme/ios_colors.dart';

/// Shared confirmation and feedback dialogs for WatchConnectionScreen.
Future<bool?> showOpticalRecognitionDialog(
  BuildContext context, {
  required String advertisedName,
  required bool replaceExistingPair,
}) {
  final s = Strings.of(context);
  return showCupertinoDialog<bool>(
    context: context,
    builder: (ctx) => CupertinoAlertDialog(
      title: Text(s.opticalRecognizedTitle),
      content: Text(
        replaceExistingPair
            ? s.opticalReplaceDetail(advertisedName)
            : s.opticalRecognizedDetail(advertisedName),
      ),
      actions: [
        CupertinoDialogAction(
          onPressed: () => Navigator.pop(ctx, false),
          child: Text(s.cancel),
        ),
        CupertinoDialogAction(
          isDefaultAction: true,
          onPressed: () => Navigator.pop(ctx, true),
          child: Text(
            replaceExistingPair ? s.opticalReplacePair : s.opticalStartPairing,
          ),
        ),
      ],
    ),
  );
}

Future<bool?> showConfirmWatchFaceDialog(
  BuildContext context, {
  required bool setupRunning,
}) {
  final s = Strings.of(context);
  return showCupertinoDialog<bool>(
    context: context,
    builder: (ctx) => CupertinoAlertDialog(
      title: Text(s.confirmWatchFaceQuestion),
      content: Text(
        setupRunning
            ? s.confirmWatchFaceActiveDetail
            : s.confirmWatchFaceDetail,
      ),
      actions: [
        CupertinoDialogAction(
          onPressed: () => Navigator.pop(ctx, false),
          child: Text(s.cancel),
        ),
        CupertinoDialogAction(
          onPressed: () => Navigator.pop(ctx, true),
          child: Text(s.confirmWatchFace),
        ),
      ],
    ),
  );
}

Future<bool?> showResumeWatchSyncDialog(BuildContext context) {
  final s = Strings.of(context);
  return showCupertinoDialog<bool>(
    context: context,
    builder: (ctx) => CupertinoAlertDialog(
      title: Text(s.resumeWatchSync),
      content: Text(s.resumeWatchSyncHint),
      actions: [
        CupertinoDialogAction(
          onPressed: () => Navigator.pop(ctx, false),
          child: Text(s.cancel),
        ),
        CupertinoDialogAction(
          onPressed: () => Navigator.pop(ctx, true),
          child: Text(s.resumeWatchSync),
        ),
      ],
    ),
  );
}

Future<bool?> showForgetSavedWatchDialog(BuildContext context) {
  final s = Strings.of(context);
  return showCupertinoDialog<bool>(
    context: context,
    builder: (ctx) => CupertinoAlertDialog(
      title: Text(s.forgetSavedWatch),
      content: Text(s.forgetSavedWatchDetail),
      actions: [
        CupertinoDialogAction(
          onPressed: () => Navigator.pop(ctx, false),
          child: Text(s.cancel),
        ),
        CupertinoDialogAction(
          isDestructiveAction: true,
          onPressed: () => Navigator.pop(ctx, true),
          child: Text(s.forgetSavedWatchAction),
        ),
      ],
    ),
  );
}

sealed class WifiCredentialsDialogResult {
  const WifiCredentialsDialogResult();
}

final class WifiCredentialsSaveAndSend extends WifiCredentialsDialogResult {
  final String ssid;
  final String password;
  const WifiCredentialsSaveAndSend({required this.ssid, required this.password});
}

final class WifiCredentialsSendExisting extends WifiCredentialsDialogResult {
  const WifiCredentialsSendExisting();
}

final class WifiCredentialsClear extends WifiCredentialsDialogResult {
  const WifiCredentialsClear();
}

Future<WifiCredentialsDialogResult?> showWifiCredentialsDialog(
  BuildContext context, {
  required String initialSsid,
  required bool canSendNow,
  required bool hasSaved,
}) {
  return showCupertinoDialog<WifiCredentialsDialogResult>(
    context: context,
    builder: (_) => _WifiCredentialsDialog(
      initialSsid: initialSsid,
      canSendNow: canSendNow,
      hasSaved: hasSaved,
    ),
  );
}

class _WifiCredentialsDialog extends StatefulWidget {
  final String initialSsid;
  final bool canSendNow;
  final bool hasSaved;

  const _WifiCredentialsDialog({
    required this.initialSsid,
    required this.canSendNow,
    required this.hasSaved,
  });

  @override
  State<_WifiCredentialsDialog> createState() => _WifiCredentialsDialogState();
}

class _WifiCredentialsDialogState extends State<_WifiCredentialsDialog> {
  late final TextEditingController _ssidController;
  final TextEditingController _passwordController = TextEditingController();
  bool _obscurePassword = true;
  String? _error;

  @override
  void initState() {
    super.initState();
    _ssidController = TextEditingController(text: widget.initialSsid);
  }

  @override
  void dispose() {
    _ssidController.dispose();
    _passwordController.clear();
    _passwordController.dispose();
    super.dispose();
  }

  void _clearError() {
    if (_error != null) setState(() => _error = null);
  }

  static bool _isValidWpa2(String ssid, String password) {
    if (ssid.isEmpty || ssid.contains('\u0000')) return false;
    final ssidBytes = utf8.encode(ssid);
    if (ssidBytes.isEmpty || ssidBytes.length > 32) return false;
    if (password.length < 8 || password.length > 63) return false;
    for (final unit in password.codeUnits) {
      if (unit < 32 || unit > 126) return false;
    }
    return true;
  }

  void _submit() {
    final ssid = _ssidController.text.trim();
    final password = _passwordController.text;
    if (!_isValidWpa2(ssid, password)) {
      setState(() => _error = Strings.of(context).wifiInvalidPasswordHint);
      return;
    }
    Navigator.pop(
      context,
      WifiCredentialsSaveAndSend(ssid: ssid, password: password),
    );
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    return CupertinoAlertDialog(
      title: Text(s.wifiCredentialsTitle),
      content: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          const SizedBox(height: 6),
          Text(s.wifiCredentialsHint),
          const SizedBox(height: 12),
          CupertinoTextField(
            key: const ValueKey('wifi-ssid-field'),
            controller: _ssidController,
            placeholder: s.wifiSsidPlaceholder,
            autocorrect: false,
            enableSuggestions: false,
            textInputAction: TextInputAction.next,
            onChanged: (_) => _clearError(),
          ),
          const SizedBox(height: 8),
          CupertinoTextField(
            key: const ValueKey('wifi-password-field'),
            controller: _passwordController,
            placeholder: s.wifiPasswordPlaceholder,
            obscureText: _obscurePassword,
            autocorrect: false,
            enableSuggestions: false,
            textInputAction: TextInputAction.done,
            onSubmitted: (_) => _submit(),
            onChanged: (_) => _clearError(),
            suffix: CupertinoButton(
              padding: const EdgeInsets.symmetric(horizontal: 8),
              minimumSize: const Size(28, 28),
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
          ),
          if (_error != null) ...[
            const SizedBox(height: 8),
            Text(
              _error!,
              style: const TextStyle(color: IosColors.systemRed, fontSize: 12),
            ),
          ],
        ],
      ),
      actions: [
        CupertinoDialogAction(
          isDefaultAction: true,
          onPressed: _submit,
          child: Text(widget.canSendNow ? s.wifiSendToWatch : s.wifiSaveForSetup),
        ),
        if (widget.canSendNow)
          CupertinoDialogAction(
            onPressed: () =>
                Navigator.pop(context, const WifiCredentialsSendExisting()),
            child: Text(s.wifiSendExisting),
          ),
        if (widget.hasSaved)
          CupertinoDialogAction(
            isDestructiveAction: true,
            onPressed: () =>
                Navigator.pop(context, const WifiCredentialsClear()),
            child: Text(s.wifiClearSaved),
          ),
        CupertinoDialogAction(
          onPressed: () => Navigator.pop(context),
          child: Text(s.cancel),
        ),
      ],
    );
  }
}

Future<void> showWifiSyncReceiptDialog(
  BuildContext context, {
  required String status,
}) {
  final s = Strings.of(context);
  final message = switch (status) {
    'QUEUED' => s.wifiReceiptHint,
    'STORED' => s.wifiSavedHint,
    'CLEARED' => s.wifiClearedHint,
    _ => s.connectionRequestRejected,
  };
  return showCupertinoDialog<void>(
    context: context,
    builder: (ctx) => CupertinoAlertDialog(
      title: Text(s.syncCurrentWifi),
      content: Text(message),
      actions: [
        CupertinoDialogAction(
          onPressed: () => Navigator.pop(ctx),
          child: Text(s.ok),
        ),
      ],
    ),
  );
}
