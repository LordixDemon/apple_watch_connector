import 'dart:async';
import 'package:flutter/cupertino.dart';
import 'package:flutter/services.dart';
import '../../l10n/strings.dart';
import '../../models/watch_connectivity.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_form_controls.dart';

typedef WatchConnectivityApprovalInput = ({
  String watchBundleId,
  String? name,
  String? androidPackage,
  String? certSha256,
});

/// Shows the one-time WatchConnectivity client token dialog with inline
/// clipboard confirmation and immediate token scrubbing on dismiss.
Future<void> showWatchConnectivityOneTimeTokenDialog(
  BuildContext context, {
  required String token,
  String? endpoint,
}) {
  return showCupertinoDialog<void>(
    context: context,
    barrierDismissible: false,
    builder: (_) =>
        _WatchConnectivityOneTimeTokenDialog(token: token, endpoint: endpoint),
  );
}

class _WatchConnectivityOneTimeTokenDialog extends StatefulWidget {
  final String token;
  final String? endpoint;

  const _WatchConnectivityOneTimeTokenDialog({
    required this.token,
    this.endpoint,
  });

  @override
  State<_WatchConnectivityOneTimeTokenDialog> createState() =>
      _WatchConnectivityOneTimeTokenDialogState();
}

class _WatchConnectivityOneTimeTokenDialogState
    extends State<_WatchConnectivityOneTimeTokenDialog> {
  String? _transientToken;
  bool _copiedFeedback = false;
  Timer? _feedbackTimer;

  @override
  void initState() {
    super.initState();
    _transientToken = widget.token;
  }

  @override
  void dispose() {
    _transientToken = null;
    _feedbackTimer?.cancel();
    super.dispose();
  }

  void _copyValue(String value) {
    unawaited(Clipboard.setData(ClipboardData(text: value)));
    _feedbackTimer?.cancel();
    setState(() => _copiedFeedback = true);
    _feedbackTimer = Timer(const Duration(seconds: 2), () {
      if (mounted) setState(() => _copiedFeedback = false);
    });
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final endpoint = widget.endpoint;
    final hasEndpoint = endpoint != null && endpoint.isNotEmpty;
    return CupertinoAlertDialog(
      title: Text(s.watchConnectivityTokenDialogTitle),
      content: Padding(
        padding: const EdgeInsets.only(top: 10),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Text(
              s.watchConnectivityTokenDialogMessage,
              style: const TextStyle(fontSize: 13),
            ),
            const SizedBox(height: 10),
            Container(
              padding: const EdgeInsets.all(8),
              decoration: BoxDecoration(
                color: IosColors.searchFieldBackground,
                borderRadius: BorderRadius.circular(8),
              ),
              child: Text(
                _transientToken ?? '',
                key: const ValueKey('wc_one_time_token_text'),
                style: const TextStyle(fontFamily: 'monospace', fontSize: 11.5),
              ),
            ),
            if (hasEndpoint) ...[
              const SizedBox(height: 8),
              Text(
                endpoint,
                key: const ValueKey('wc_one_time_endpoint_text'),
                style: const TextStyle(
                  fontFamily: 'monospace',
                  fontSize: 11,
                  color: IosColors.secondaryLabel,
                ),
              ),
            ],
            if (_copiedFeedback) ...[
              const SizedBox(height: 8),
              Row(
                mainAxisAlignment: MainAxisAlignment.center,
                children: [
                  const Icon(
                    CupertinoIcons.checkmark_circle_fill,
                    size: 14,
                    color: IosColors.systemGreen,
                  ),
                  const SizedBox(width: 5),
                  Text(
                    s.copiedToClipboard,
                    key: const ValueKey('wc_token_copied_feedback'),
                    style: const TextStyle(
                      color: IosColors.systemGreen,
                      fontSize: 12.5,
                      fontWeight: FontWeight.w600,
                    ),
                  ),
                ],
              ),
            ],
          ],
        ),
      ),
      actions: [
        CupertinoDialogAction(
          key: const ValueKey('wc_copy_token_button'),
          onPressed: () {
            final t = _transientToken;
            if (t != null) _copyValue(t);
          },
          child: Text(s.watchConnectivityCopyToken),
        ),
        if (hasEndpoint)
          CupertinoDialogAction(
            key: const ValueKey('wc_copy_endpoint_dialog_button'),
            onPressed: () => _copyValue(endpoint),
            child: Text(s.watchConnectivityCopyEndpoint),
          ),
        CupertinoDialogAction(
          key: const ValueKey('wc_token_dialog_done'),
          isDefaultAction: true,
          onPressed: () {
            _transientToken = null;
            Navigator.of(context).pop();
          },
          child: Text(s.ok),
        ),
      ],
    );
  }
}

/// Shows the WatchConnectivity plugin approval dialog styled for dark OLED mode.
Future<WatchConnectivityApprovalInput?> showWatchConnectivityApproveDialog(
  BuildContext context, {
  required bool isDesktop,
  String? initialWatchBundleId,
  String? initialAndroidPackage,
  String? initialCertSha256,
  String? initialName,
}) {
  return showCupertinoDialog<WatchConnectivityApprovalInput>(
    context: context,
    builder: (_) => _WatchConnectivityApproveDialog(
      isDesktop: isDesktop,
      initialWatchBundleId: initialWatchBundleId,
      initialAndroidPackage: initialAndroidPackage,
      initialCertSha256: initialCertSha256,
      initialName: initialName,
    ),
  );
}

class _WatchConnectivityApproveDialog extends StatefulWidget {
  final bool isDesktop;
  final String? initialWatchBundleId;
  final String? initialAndroidPackage;
  final String? initialCertSha256;
  final String? initialName;

  const _WatchConnectivityApproveDialog({
    required this.isDesktop,
    this.initialWatchBundleId,
    this.initialAndroidPackage,
    this.initialCertSha256,
    this.initialName,
  });

  @override
  State<_WatchConnectivityApproveDialog> createState() =>
      _WatchConnectivityApproveDialogState();
}

class _WatchConnectivityApproveDialogState
    extends State<_WatchConnectivityApproveDialog> {
  late final TextEditingController _bundleCtrl;
  late final TextEditingController _nameCtrl;
  late final TextEditingController _pkgCtrl;
  late final TextEditingController _certCtrl;
  String? _validationError;

  @override
  void initState() {
    super.initState();
    _bundleCtrl = TextEditingController(
      text: widget.initialWatchBundleId ?? '',
    );
    _nameCtrl = TextEditingController(text: widget.initialName ?? '');
    _pkgCtrl = TextEditingController(text: widget.initialAndroidPackage ?? '');
    _certCtrl = TextEditingController(text: widget.initialCertSha256 ?? '');
  }

  @override
  void dispose() {
    _bundleCtrl.dispose();
    _nameCtrl.dispose();
    _pkgCtrl.dispose();
    _certCtrl.dispose();
    super.dispose();
  }

  String? _validate(AppLocalizations s) {
    final bundle = _bundleCtrl.text.trim();
    final lowerBundle = bundle.toLowerCase();
    if (lowerBundle == 'com.apple' || lowerBundle.startsWith('com.apple.')) {
      return s.watchConnectivityValidationAppleReserved;
    }
    if (!WatchConnectivityState.isValidBundleId(bundle)) {
      return s.watchConnectivityValidationInvalidBundle;
    }
    if (widget.isDesktop) {
      final (nameOk, cleanName) = WatchConnectivityState.parseOptionalText(
        _nameCtrl.text,
        80,
      );
      if (!nameOk || cleanName == null) {
        return s.watchConnectivityValidationInvalidName;
      }
    } else {
      final pkg = _pkgCtrl.text.trim();
      final lowerPkg = pkg.toLowerCase();
      final cert = _certCtrl.text.trim().toLowerCase();
      if (lowerPkg == 'com.apple' || lowerPkg.startsWith('com.apple.')) {
        return s.watchConnectivityValidationAppleReserved;
      }
      if (!WatchConnectivityState.isValidAndroidPackage(pkg)) {
        return s.watchConnectivityValidationInvalidPackage;
      }
      if (!WatchConnectivityState.isValidSha256Hex(cert)) {
        return s.watchConnectivityValidationInvalidCert;
      }
      final (dispOk, _) = WatchConnectivityState.parseOptionalText(
        _nameCtrl.text,
        120,
      );
      if (!dispOk) {
        return s.watchConnectivityValidationInvalidDisplayName;
      }
    }
    return null;
  }

  void _submit() {
    final s = Strings.of(context);
    final err = _validate(s);
    if (err != null) {
      setState(() => _validationError = err);
      return;
    }
    final trimmedName = _nameCtrl.text.trim();
    Navigator.of(context).pop((
      watchBundleId: _bundleCtrl.text.trim(),
      name: trimmedName.isEmpty ? null : trimmedName,
      androidPackage: widget.isDesktop ? null : _pkgCtrl.text.trim(),
      certSha256: widget.isDesktop ? null : _certCtrl.text.trim().toLowerCase(),
    ));
  }

  Widget _field({
    required Key key,
    required TextEditingController controller,
    required String placeholder,
    required TextInputAction action,
    ValueChanged<String>? onSubmitted,
  }) {
    return CupertinoTextField(
      key: key,
      controller: controller,
      placeholder: placeholder,
      placeholderStyle: iosTextFieldPlaceholderStyle.copyWith(fontSize: 14),
      style: const TextStyle(color: IosColors.label, fontSize: 14),
      decoration: iosTextFieldDecoration(),
      padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 8),
      autocorrect: false,
      enableSuggestions: false,
      textInputAction: action,
      onSubmitted: onSubmitted,
    );
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    return CupertinoAlertDialog(
      title: Text(s.watchConnectivityDialogTitle),
      content: Padding(
        padding: const EdgeInsets.only(top: 12),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            if (widget.isDesktop) ...[
              Align(
                alignment: Alignment.centerLeft,
                child: Text(
                  s.watchConnectivityPluginNameLabel,
                  style: const TextStyle(
                    fontSize: 12,
                    color: IosColors.secondaryLabel,
                  ),
                ),
              ),
              const SizedBox(height: 4),
              _field(
                key: const ValueKey('wc_field_plugin_name'),
                controller: _nameCtrl,
                placeholder: s.watchConnectivityPluginNamePlaceholder,
                action: TextInputAction.next,
              ),
            ] else ...[
              Align(
                alignment: Alignment.centerLeft,
                child: Text(
                  s.watchConnectivityAndroidPackageLabel,
                  style: const TextStyle(
                    fontSize: 12,
                    color: IosColors.secondaryLabel,
                  ),
                ),
              ),
              const SizedBox(height: 4),
              _field(
                key: const ValueKey('wc_field_android_package'),
                controller: _pkgCtrl,
                placeholder: s.watchConnectivityAndroidPackagePlaceholder,
                action: TextInputAction.next,
              ),
              const SizedBox(height: 8),
              Align(
                alignment: Alignment.centerLeft,
                child: Text(
                  s.watchConnectivityCertSha256Label,
                  style: const TextStyle(
                    fontSize: 12,
                    color: IosColors.secondaryLabel,
                  ),
                ),
              ),
              const SizedBox(height: 4),
              _field(
                key: const ValueKey('wc_field_cert_sha256'),
                controller: _certCtrl,
                placeholder: s.watchConnectivityCertSha256Placeholder,
                action: TextInputAction.next,
              ),
              const SizedBox(height: 8),
              Align(
                alignment: Alignment.centerLeft,
                child: Text(
                  s.watchConnectivityDisplayNameLabel,
                  style: const TextStyle(
                    fontSize: 12,
                    color: IosColors.secondaryLabel,
                  ),
                ),
              ),
              const SizedBox(height: 4),
              _field(
                key: const ValueKey('wc_field_display_name'),
                controller: _nameCtrl,
                placeholder: s.watchConnectivityPluginNamePlaceholder,
                action: TextInputAction.next,
              ),
            ],
            const SizedBox(height: 8),
            Align(
              alignment: Alignment.centerLeft,
              child: Text(
                s.watchConnectivityWatchBundleLabel,
                style: const TextStyle(
                  fontSize: 12,
                  color: IosColors.secondaryLabel,
                ),
              ),
            ),
            const SizedBox(height: 4),
            _field(
              key: const ValueKey('wc_field_watch_bundle'),
              controller: _bundleCtrl,
              placeholder: s.watchConnectivityWatchBundlePlaceholder,
              action: TextInputAction.done,
              onSubmitted: (_) => _submit(),
            ),
            if (_validationError != null) ...[
              const SizedBox(height: 8),
              Text(
                _validationError!,
                key: const ValueKey('wc_validation_error'),
                style: const TextStyle(
                  color: IosColors.systemRed,
                  fontSize: 12,
                ),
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
          key: const ValueKey('wc_dialog_submit_approve'),
          isDefaultAction: true,
          onPressed: _submit,
          child: Text(s.watchConnectivityApproveAction),
        ),
      ],
    );
  }
}
