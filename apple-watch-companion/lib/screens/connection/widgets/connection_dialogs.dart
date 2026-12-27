import 'dart:convert';
import 'package:flutter/cupertino.dart';
import '../../../l10n/strings.dart';
import '../../../models/watch_connection_state.dart';
import '../../../theme/ios_colors.dart';
import '../../../widgets/ios_form_controls.dart';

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
  final String security;
  final bool hidden;
  const WifiCredentialsSaveAndSend({
    required this.ssid,
    required this.password,
    this.security = 'WPA2_PSK',
    this.hidden = false,
  });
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
  String initialSecurity = 'WPA2_PSK',
  bool initialHidden = false,
}) {
  return showCupertinoDialog<WifiCredentialsDialogResult>(
    context: context,
    builder: (_) => _WifiCredentialsDialog(
      initialSsid: initialSsid,
      canSendNow: canSendNow,
      hasSaved: hasSaved,
      initialSecurity: initialSecurity,
      initialHidden: initialHidden,
    ),
  );
}

class _WifiCredentialsDialog extends StatefulWidget {
  final String initialSsid;
  final bool canSendNow;
  final bool hasSaved;
  final String initialSecurity;
  final bool initialHidden;

  const _WifiCredentialsDialog({
    required this.initialSsid,
    required this.canSendNow,
    required this.hasSaved,
    required this.initialSecurity,
    required this.initialHidden,
  });

  @override
  State<_WifiCredentialsDialog> createState() => _WifiCredentialsDialogState();
}

class _WifiCredentialsDialogState extends State<_WifiCredentialsDialog> {
  late final TextEditingController _ssidController;
  final TextEditingController _passwordController = TextEditingController();
  bool _obscurePassword = true;
  late String _security;
  late bool _hidden;
  String? _error;

  @override
  void initState() {
    super.initState();
    _ssidController = TextEditingController(text: widget.initialSsid);
    _security =
        WatchConnectionState.validWifiSecurityModes.contains(
          widget.initialSecurity,
        )
        ? widget.initialSecurity
        : 'WPA2_PSK';
    _hidden = widget.initialHidden;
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
      WifiCredentialsSaveAndSend(
        ssid: ssid,
        password: password,
        security: _security,
        hidden: _hidden,
      ),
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
            placeholderStyle: iosTextFieldPlaceholderStyle.copyWith(
              fontSize: 15,
            ),
            style: const TextStyle(color: IosColors.label, fontSize: 15),
            decoration: iosTextFieldDecoration(),
            padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 8),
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
            placeholderStyle: iosTextFieldPlaceholderStyle.copyWith(
              fontSize: 15,
            ),
            style: const TextStyle(color: IosColors.label, fontSize: 15),
            decoration: iosTextFieldDecoration(),
            padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 8),
            obscureText: _obscurePassword,
            autocorrect: false,
            enableSuggestions: false,
            textInputAction: TextInputAction.done,
            onSubmitted: (_) => _submit(),
            onChanged: (_) => _clearError(),
            suffix: CupertinoButton(
              padding: const EdgeInsets.symmetric(horizontal: 8),
              minimumSize: const Size.square(44),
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
          const SizedBox(height: 10),
          Align(
            alignment: AlignmentDirectional.centerStart,
            child: Text(
              s.wifiSecurityLabel,
              style: const TextStyle(
                color: IosColors.secondaryLabel,
                fontSize: 12,
                fontWeight: FontWeight.w500,
              ),
            ),
          ),
          const SizedBox(height: 4),
          SizedBox(
            width: double.infinity,
            child: CupertinoSlidingSegmentedControl<String>(
              key: const ValueKey('wifi-security-selector'),
              groupValue: _security,
              children: {
                'WPA2_PSK': Text(
                  s.wifiSecurityWpa2,
                  style: const TextStyle(fontSize: 12),
                ),
                'WPA2_WPA3_TRANSITION': Text(
                  s.wifiSecurityWpa2Wpa3,
                  style: const TextStyle(fontSize: 12),
                ),
                'WPA3_SAE': Text(
                  s.wifiSecurityWpa3,
                  style: const TextStyle(fontSize: 12),
                ),
              },
              onValueChanged: (value) {
                if (value == null) return;
                setState(() => _security = value);
              },
            ),
          ),
          const SizedBox(height: 8),
          Row(
            children: [
              Expanded(
                child: Text(
                  s.wifiHiddenNetwork,
                  textAlign: TextAlign.start,
                  style: const TextStyle(color: IosColors.label, fontSize: 13),
                ),
              ),
              CupertinoSwitch(
                key: const ValueKey('wifi-hidden-switch'),
                value: _hidden,
                activeTrackColor: IosColors.systemGreen,
                onChanged: (value) => setState(() => _hidden = value),
              ),
            ],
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
          child: Text(
            widget.canSendNow ? s.wifiSendToWatch : s.wifiSaveForSetup,
          ),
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
