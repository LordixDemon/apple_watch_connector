import 'dart:async';
import 'package:flutter/cupertino.dart';
import 'package:flutter/services.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../models/watch_connection_state.dart';
import '../../models/watch_connectivity.dart';
import '../../providers/watch_connection_provider.dart';
import '../../providers/watch_provider.dart';
import '../../theme/companion_spacing.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_nav_bar.dart';
import '../../widgets/liquid_glass/liquid_glass_tab_bar.dart';

typedef _WcSlice = ({
  WatchConnectivityState? state,
  bool loading,
  WatchConnectivityMetadata metadata,
});

class WatchConnectivityScreen extends StatefulWidget {
  final String? previousPageTitle;

  const WatchConnectivityScreen({super.key, this.previousPageTitle});

  @override
  State<WatchConnectivityScreen> createState() =>
      _WatchConnectivityScreenState();
}

class _WatchConnectivityScreenState extends State<WatchConnectivityScreen> {
  bool _submitting = false;
  String? _statusMessage;
  bool _statusIsError = false;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!mounted) return;
      unawaited(
        context.read<WatchProvider>().getWatchConnectivityState(force: true),
      );
    });
  }

  Future<void> _copyText(String value) async {
    final s = Strings.of(context);
    await Clipboard.setData(ClipboardData(text: value));
    if (!mounted) return;
    setState(() {
      _statusMessage = s.watchConnectivityCopiedNotice;
      _statusIsError = false;
    });
  }

  Future<void> _showOneTimeTokenDialog({
    required String token,
    String? endpoint,
  }) async {
    String? transientToken = token;
    final transientEndpoint = endpoint;
    try {
      await showCupertinoDialog<void>(
        context: context,
        barrierDismissible: false,
        builder: (dialogContext) {
          final s = Strings.of(dialogContext);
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
                      transientToken ?? '',
                      key: const ValueKey('wc_one_time_token_text'),
                      style: const TextStyle(
                        fontFamily: 'monospace',
                        fontSize: 11.5,
                      ),
                    ),
                  ),
                  if (transientEndpoint != null &&
                      transientEndpoint.isNotEmpty) ...[
                    const SizedBox(height: 8),
                    Text(
                      transientEndpoint,
                      key: const ValueKey('wc_one_time_endpoint_text'),
                      style: const TextStyle(
                        fontFamily: 'monospace',
                        fontSize: 11,
                        color: IosColors.secondaryLabel,
                      ),
                    ),
                  ],
                ],
              ),
            ),
            actions: [
              CupertinoDialogAction(
                key: const ValueKey('wc_copy_token_button'),
                onPressed: () {
                  final t = transientToken;
                  if (t != null) {
                    unawaited(Clipboard.setData(ClipboardData(text: t)));
                  }
                },
                child: Text(s.watchConnectivityCopyToken),
              ),
              if (transientEndpoint != null && transientEndpoint.isNotEmpty)
                CupertinoDialogAction(
                  key: const ValueKey('wc_copy_endpoint_dialog_button'),
                  onPressed: () {
                    unawaited(
                      Clipboard.setData(ClipboardData(text: transientEndpoint)),
                    );
                  },
                  child: Text(s.watchConnectivityCopyEndpoint),
                ),
              CupertinoDialogAction(
                key: const ValueKey('wc_token_dialog_done'),
                isDefaultAction: true,
                onPressed: () => Navigator.of(dialogContext).pop(),
                child: Text(s.ok),
              ),
            ],
          );
        },
      );
    } finally {
      // Clear local reference immediately when dialog closes.
      transientToken = null;
    }
  }

  Future<void> _openApproveDialog({
    required bool isDesktop,
    String? initialWatchBundleId,
    String? initialAndroidPackage,
    String? initialCertSha256,
    String? initialName,
  }) async {
    if (_submitting) return;
    final bundleCtrl = TextEditingController(text: initialWatchBundleId ?? '');
    final nameCtrl = TextEditingController(text: initialName ?? '');
    final pkgCtrl = TextEditingController(text: initialAndroidPackage ?? '');
    final certCtrl = TextEditingController(text: initialCertSha256 ?? '');
    String? validationError;

    try {
      final submitted = await showCupertinoDialog<
        ({
          String watchBundleId,
          String? name,
          String? androidPackage,
          String? certSha256,
        })
      >(
        context: context,
        builder: (dialogContext) {
          final s = Strings.of(dialogContext);
          return StatefulBuilder(
            builder: (ctx, setDialogState) {
              String? validate() {
                final bundle = bundleCtrl.text.trim();
                final lowerBundle = bundle.toLowerCase();
                if (lowerBundle == 'com.apple' ||
                    lowerBundle.startsWith('com.apple.')) {
                  return s.watchConnectivityValidationAppleReserved;
                }
                if (!WatchConnectivityState.isValidBundleId(bundle)) {
                  return s.watchConnectivityValidationInvalidBundle;
                }
                if (isDesktop) {
                  final (nameOk, cleanName) =
                      WatchConnectivityState.parseOptionalText(
                        nameCtrl.text,
                        80,
                      );
                  if (!nameOk || cleanName == null) {
                    return s.watchConnectivityValidationInvalidName;
                  }
                } else {
                  final pkg = pkgCtrl.text.trim();
                  final lowerPkg = pkg.toLowerCase();
                  final cert = certCtrl.text.trim().toLowerCase();
                  if (lowerPkg == 'com.apple' ||
                      lowerPkg.startsWith('com.apple.')) {
                    return s.watchConnectivityValidationAppleReserved;
                  }
                  if (!WatchConnectivityState.isValidAndroidPackage(pkg)) {
                    return s.watchConnectivityValidationInvalidPackage;
                  }
                  if (!WatchConnectivityState.isValidSha256Hex(cert)) {
                    return s.watchConnectivityValidationInvalidCert;
                  }
                  final (dispOk, _) = WatchConnectivityState.parseOptionalText(
                    nameCtrl.text,
                    120,
                  );
                  if (!dispOk) {
                    return s.watchConnectivityValidationInvalidDisplayName;
                  }
                }
                return null;
              }

              return CupertinoAlertDialog(
                title: Text(s.watchConnectivityDialogTitle),
                content: Padding(
                  padding: const EdgeInsets.only(top: 12),
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                    crossAxisAlignment: CrossAxisAlignment.stretch,
                    children: [
                      if (isDesktop) ...[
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
                        CupertinoTextField(
                          key: const ValueKey('wc_field_plugin_name'),
                          controller: nameCtrl,
                          placeholder: s.watchConnectivityPluginNamePlaceholder,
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
                        CupertinoTextField(
                          key: const ValueKey('wc_field_android_package'),
                          controller: pkgCtrl,
                          placeholder:
                              s.watchConnectivityAndroidPackagePlaceholder,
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
                        CupertinoTextField(
                          key: const ValueKey('wc_field_cert_sha256'),
                          controller: certCtrl,
                          placeholder: s.watchConnectivityCertSha256Placeholder,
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
                        CupertinoTextField(
                          key: const ValueKey('wc_field_display_name'),
                          controller: nameCtrl,
                          placeholder: s.watchConnectivityPluginNamePlaceholder,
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
                      CupertinoTextField(
                        key: const ValueKey('wc_field_watch_bundle'),
                        controller: bundleCtrl,
                        placeholder: s.watchConnectivityWatchBundlePlaceholder,
                      ),
                      if (validationError != null) ...[
                        const SizedBox(height: 8),
                        Text(
                          validationError!,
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
                    onPressed: () => Navigator.of(dialogContext).pop(),
                    child: Text(s.cancel),
                  ),
                  CupertinoDialogAction(
                    key: const ValueKey('wc_dialog_submit_approve'),
                    isDefaultAction: true,
                    onPressed: () {
                      final err = validate();
                      if (err != null) {
                        setDialogState(() => validationError = err);
                        return;
                      }
                      final trimmedName = nameCtrl.text.trim();
                      Navigator.of(dialogContext).pop((
                        watchBundleId: bundleCtrl.text.trim(),
                        name: trimmedName.isEmpty ? null : trimmedName,
                        androidPackage: isDesktop ? null : pkgCtrl.text.trim(),
                        certSha256: isDesktop
                            ? null
                            : certCtrl.text.trim().toLowerCase(),
                      ));
                    },
                    child: Text(s.watchConnectivityApproveAction),
                  ),
                ],
              );
            },
          );
        },
      );
      if (submitted == null || !mounted) return;
      await _submitApprove(
        isDesktop: isDesktop,
        watchBundleId: submitted.watchBundleId,
        name: submitted.name,
        androidPackage: submitted.androidPackage,
        certSha256: submitted.certSha256,
      );
    } finally {
      bundleCtrl.dispose();
      nameCtrl.dispose();
      pkgCtrl.dispose();
      certCtrl.dispose();
    }
  }

  Future<void> _submitApprove({
    required bool isDesktop,
    required String watchBundleId,
    String? name,
    String? androidPackage,
    String? certSha256,
  }) async {
    if (_submitting) return;
    final provider = context.read<WatchProvider>();
    final s = Strings.of(context);
    setState(() {
      _submitting = true;
      _statusMessage = null;
      _statusIsError = false;
    });
    final res = await provider.approveWatchConnectivityPlugin(
      watchAppBundleId: watchBundleId,
      pluginName: isDesktop ? name : null,
      displayName: isDesktop ? null : name,
      androidPackage: androidPackage,
      certSha256: certSha256,
    );
    if (!mounted) return;
    setState(() {
      _submitting = false;
      if (res.status == 'APPROVED') {
        _statusMessage = s.watchConnectivityStatusApproved;
        _statusIsError = false;
      } else {
        _statusIsError = true;
        _statusMessage = res.status == 'REJECTED'
            ? s.watchConnectivityStatusRejected
            : s.watchConnectivityStatusUnavailable;
      }
    });
    if (res.status == 'APPROVED' &&
        res.clientToken != null &&
        res.clientToken!.isNotEmpty) {
      await _showOneTimeTokenDialog(
        token: res.clientToken!,
        endpoint: res.endpoint ?? provider.watchConnectivityState?.endpoint,
      );
    }
  }

  Future<void> _confirmRevoke(WatchConnectivityBinding binding) async {
    if (_submitting) return;
    final s = Strings.of(context);
    final confirmed = await showCupertinoDialog<bool>(
      context: context,
      builder: (dialogContext) => CupertinoAlertDialog(
        title: Text(s.watchConnectivityRevokeTitle),
        content: Text(
          s.watchConnectivityRevokeMessage(
            binding.effectiveTitle,
            binding.watchAppBundleId,
          ),
        ),
        actions: [
          CupertinoDialogAction(
            onPressed: () => Navigator.of(dialogContext).pop(false),
            child: Text(s.cancel),
          ),
          CupertinoDialogAction(
            key: const ValueKey('wc_confirm_revoke_button'),
            isDestructiveAction: true,
            onPressed: () => Navigator.of(dialogContext).pop(true),
            child: Text(s.watchConnectivityRevokeButton),
          ),
        ],
      ),
    );
    if (confirmed != true || !mounted) return;
    setState(() {
      _submitting = true;
      _statusMessage = null;
      _statusIsError = false;
    });
    final res = await context
        .read<WatchProvider>()
        .revokeWatchConnectivityPlugin(binding.bindingId);
    if (!mounted) return;
    setState(() {
      _submitting = false;
      if (res.status == 'REVOKED') {
        _statusMessage = s.watchConnectivityStatusRevoked;
        _statusIsError = false;
      } else {
        _statusIsError = true;
        _statusMessage = res.status == 'REJECTED'
            ? s.watchConnectivityStatusRejected
            : s.watchConnectivityStatusUnavailable;
      }
    });
  }

  Future<void> _rotateToken(WatchConnectivityBinding binding) async {
    if (_submitting) return;
    final provider = context.read<WatchProvider>();
    final s = Strings.of(context);
    setState(() {
      _submitting = true;
      _statusMessage = null;
      _statusIsError = false;
    });
    final res = await provider.rotateWatchConnectivityToken(binding.bindingId);
    if (!mounted) return;
    setState(() {
      _submitting = false;
      if (res.status == 'ROTATED') {
        _statusMessage = s.watchConnectivityStatusRotated;
        _statusIsError = false;
      } else {
        _statusIsError = true;
        _statusMessage = res.status == 'REJECTED'
            ? s.watchConnectivityStatusRejected
            : s.watchConnectivityStatusUnavailable;
      }
    });
    if (res.status == 'ROTATED' &&
        res.clientToken != null &&
        res.clientToken!.isNotEmpty) {
      await _showOneTimeTokenDialog(
        token: res.clientToken!,
        endpoint: provider.watchConnectivityState?.endpoint,
      );
    }
  }

  Widget _buildBanner({
    required IconData icon,
    required Color tint,
    required String text,
  }) {
    return Padding(
      padding: const EdgeInsets.fromLTRB(
        CompanionSpacing.pageInset,
        8,
        CompanionSpacing.pageInset,
        8,
      ),
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 12),
        decoration: BoxDecoration(
          color: IosColors.secondaryGroupedBackground,
          borderRadius: BorderRadius.circular(18),
          border: Border.all(color: IosColors.cardSpecularBorder, width: 0.5),
        ),
        child: Row(
          children: [
            Icon(icon, size: 18, color: tint),
            const SizedBox(width: 10),
            Expanded(
              child: Text(
                text,
                style: const TextStyle(
                  color: IosColors.secondaryLabel,
                  fontSize: 13.5,
                  height: 1.35,
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }

  String _shortSha256(String sha) =>
      sha.length >= 16 ? '${sha.substring(0, 8)}…${sha.substring(sha.length - 8)}' : sha;

  String _formatBytes(int bytes) {
    if (bytes >= 1024 * 1024) {
      return '${(bytes / (1024 * 1024)).toStringAsFixed(1)} MiB';
    }
    if (bytes >= 1024) {
      return '${(bytes / 1024).toStringAsFixed(1)} KiB';
    }
    return '$bytes B';
  }

  String _transferKindLabel(AppLocalizations s, String kind) => switch (kind) {
    'file' => s.watchConnectivityTransferKindFile,
    'userInfo' => s.watchConnectivityTransferKindUserInfo,
    _ => s.watchConnectivityTransferKindFile,
  };

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final connProvider = context.read<WatchConnectionProvider>();
    final isDesktop = !connProvider.platform.androidDiagnostics;
    final connection = context
        .select<WatchConnectionProvider, WatchConnectionState>((c) => c.state);
    final slice = context.select<WatchProvider, _WcSlice>(
      (p) => (
        state: p.watchConnectivityState,
        loading: p.watchConnectivityLoading,
        metadata: p.watchConnectivityMetadata,
      ),
    );

    final wc = slice.state;
    final connected = connection.connected;
    final hasPair = connection.hasPair || connected;
    final endpoint = wc?.endpoint ?? slice.metadata.endpoint;
    final bottomClearance = LiquidGlassChromeScope.bottomClearanceOf(context);

    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(
        title: s.watchConnectivityTitle,
        previousPageTitle: widget.previousPageTitle ?? s.installedAppsTitle,
        trailing: slice.loading || _submitting
            ? const CupertinoActivityIndicator()
            : CupertinoButton(
                padding: EdgeInsets.zero,
                onPressed: hasPair
                    ? () => unawaited(
                        context.read<WatchProvider>().getWatchConnectivityState(
                          force: true,
                        ),
                      )
                    : null,
                child: Icon(
                  CupertinoIcons.refresh,
                  color: hasPair
                      ? IosColors.systemOrange
                      : IosColors.systemGray2,
                ),
              ),
      ),
      child: ListView(
        padding: EdgeInsets.only(
          top: MediaQuery.paddingOf(context).top + 66,
          bottom: bottomClearance,
        ),
        children: [
          if (_statusMessage != null)
            _buildBanner(
              icon: _statusIsError
                  ? CupertinoIcons.exclamationmark_triangle_fill
                  : CupertinoIcons.checkmark_circle_fill,
              tint: _statusIsError
                  ? IosColors.systemRed
                  : IosColors.systemGreen,
              text: _statusMessage!,
            ),
          if (!hasPair)
            Padding(
              padding: const EdgeInsets.symmetric(horizontal: 28, vertical: 48),
              child: Text(
                s.watchConnectivityPairRequired,
                textAlign: TextAlign.center,
                style: const TextStyle(
                  color: IosColors.secondaryLabel,
                  fontSize: 15,
                ),
              ),
            )
          else ...[
            if (!connected)
              _buildBanner(
                icon: CupertinoIcons.wifi_slash,
                tint: IosColors.systemOrange,
                text: s.watchConnectivityOfflineBanner,
              ),
            IosListSection(
              header: s.watchConnectivityStatusHeader,
              children: [
                IosListTile(
                  icon: CupertinoIcons.antenna_radiowaves_left_right,
                  iconBackgroundColor: (wc?.daemonReady ?? false)
                      ? IosColors.systemGreen
                      : IosColors.systemGray,
                  title: s.watchConnectivityDaemonReadyLabel,
                  showChevron: false,
                  trailingText: (wc?.daemonReady ?? false)
                      ? s.watchConnectivityDaemonReadyYes
                      : s.watchConnectivityDaemonReadyNo,
                ),
                IosListTile(
                  icon: CupertinoIcons.lock_open_fill,
                  iconBackgroundColor: (wc?.firstUnlocked ?? false)
                      ? IosColors.systemBlue
                      : IosColors.systemGray,
                  title: s.watchConnectivityFirstUnlockLabel,
                  showChevron: false,
                  trailingText: (wc?.firstUnlocked ?? false)
                      ? s.watchConnectivityFirstUnlockYes
                      : s.watchConnectivityFirstUnlockNo,
                ),
                if (endpoint != null && endpoint.isNotEmpty)
                  IosListTile(
                    key: const ValueKey('wc_endpoint_tile'),
                    icon: CupertinoIcons.desktopcomputer,
                    iconBackgroundColor: IosColors.systemIndigo,
                    title: s.watchConnectivityEndpointLabel,
                    subtitle: endpoint,
                    showChevron: false,
                    trailing: CupertinoButton(
                      key: const ValueKey('wc_copy_endpoint_button'),
                      padding: const EdgeInsets.symmetric(
                        horizontal: 10,
                        vertical: 4,
                      ),
                      minimumSize: const Size(44, 28),
                      onPressed: () => _copyText(endpoint),
                      child: const Icon(
                        CupertinoIcons.doc_on_clipboard,
                        size: 18,
                        color: IosColors.systemOrange,
                      ),
                    ),
                  ),
              ],
            ),
            if (wc != null && wc.activeTransfers.isNotEmpty)
              IosListSection(
                header: s.watchConnectivityTransfersHeader,
                children: [
                  for (final transfer in wc.activeTransfers)
                    IosListTile(
                      icon: transfer.isOutgoing
                          ? CupertinoIcons.arrow_up_circle_fill
                          : CupertinoIcons.arrow_down_circle_fill,
                      iconBackgroundColor: IosColors.systemBlue,
                      title: transfer.communicationId,
                      subtitle:
                          '${transfer.isOutgoing ? s.watchConnectivityTransferOutgoing : s.watchConnectivityTransferIncoming} • ${_transferKindLabel(s, transfer.kind)} • ${_formatBytes(transfer.bytesTransferred)} / ${_formatBytes(transfer.totalBytes)}',
                      showChevron: false,
                      trailingText: '${(transfer.progress * 100).round()}%',
                    ),
                ],
              ),
            if (wc != null && wc.reachableApps.isNotEmpty)
              IosListSection(
                header: s.watchConnectivityReachableHeader,
                children: [
                  for (final bundleId in wc.reachableApps)
                    IosListTile(
                      icon: CupertinoIcons.dot_radiowaves_left_right,
                      iconBackgroundColor: IosColors.systemGreen,
                      title: bundleId,
                      showChevron: false,
                      trailingText: s.watchConnectivityReachableBadge,
                    ),
                ],
              ),
            if (wc != null && wc.discoveredApps.isNotEmpty)
              IosListSection(
                header: s.watchConnectivityDiscoveredHeader,
                footer: s.watchConnectivityDiscoveredFooter,
                children: [
                  for (final bundleId in wc.discoveredApps)
                    IosListTile(
                      icon: CupertinoIcons.sparkles,
                      iconBackgroundColor: IosColors.systemOrange,
                      title: bundleId,
                      showChevron: false,
                      trailing: CupertinoButton(
                        padding: const EdgeInsets.symmetric(
                          horizontal: 12,
                          vertical: 5,
                        ),
                        minimumSize: const Size(60, 28),
                        color: IosColors.systemOrange.withValues(alpha: 0.16),
                        borderRadius: BorderRadius.circular(14),
                        onPressed: _submitting
                            ? null
                            : () => _openApproveDialog(
                                isDesktop: isDesktop,
                                initialWatchBundleId: bundleId,
                              ),
                        child: Text(
                          s.watchConnectivityApproveAction,
                          style: const TextStyle(
                            color: IosColors.systemOrange,
                            fontSize: 13,
                            fontWeight: FontWeight.w600,
                          ),
                        ),
                      ),
                    ),
                ],
              ),
            if (!isDesktop && wc != null && wc.pendingCallers.isNotEmpty)
              IosListSection(
                header: s.watchConnectivityPendingHeader,
                footer: s.watchConnectivityPendingFooter,
                children: [
                  for (final caller in wc.pendingCallers)
                    IosListTile(
                      key: ValueKey('wc_pending_${caller.androidPackage}'),
                      icon: CupertinoIcons.shield_lefthalf_fill,
                      iconBackgroundColor: IosColors.systemYellow,
                      title: caller.androidPackage,
                      subtitle:
                          '${_shortSha256(caller.certSha256)}${caller.requestedWatchAppBundleId != null ? ' • ${caller.requestedWatchAppBundleId}' : ''}',
                      showChevron: false,
                      trailing: CupertinoButton(
                        key: ValueKey(
                          'wc_approve_pending_${caller.androidPackage}',
                        ),
                        padding: const EdgeInsets.symmetric(
                          horizontal: 12,
                          vertical: 5,
                        ),
                        minimumSize: const Size(60, 28),
                        color: IosColors.systemGreen.withValues(alpha: 0.16),
                        borderRadius: BorderRadius.circular(14),
                        onPressed: _submitting
                            ? null
                            : () => _openApproveDialog(
                                isDesktop: false,
                                initialAndroidPackage: caller.androidPackage,
                                initialCertSha256: caller.certSha256,
                                initialWatchBundleId:
                                    caller.requestedWatchAppBundleId,
                              ),
                        child: Text(
                          s.watchConnectivityApproveAction,
                          style: const TextStyle(
                            color: IosColors.systemGreen,
                            fontSize: 13,
                            fontWeight: FontWeight.w600,
                          ),
                        ),
                      ),
                    ),
                ],
              ),
            IosListSection(
              header: s.watchConnectivityBindingsHeader,
              footer: s.watchConnectivityBindingsFooter,
              children: [
                if (wc == null || wc.bindings.isEmpty)
                  IosListTile(
                    title: s.watchConnectivityBindingsEmpty,
                    showChevron: false,
                  )
                else
                  for (final binding in wc.bindings)
                    IosListTile(
                      key: ValueKey('wc_binding_${binding.bindingId}'),
                      icon: CupertinoIcons.link_circle_fill,
                      iconBackgroundColor: IosColors.systemTeal,
                      title: binding.effectiveTitle,
                      subtitle: [
                        binding.watchAppBundleId,
                        if (binding.androidPackage != null)
                          binding.androidPackage!,
                        if (binding.certSha256 != null)
                          _shortSha256(binding.certSha256!),
                        if (binding.connectedClients > 0)
                          s.watchConnectivityClientsConnected(
                            binding.connectedClients,
                          ),
                      ].join(' • '),
                      showChevron: false,
                      trailing: Row(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          if (isDesktop)
                            CupertinoButton(
                              key: ValueKey('wc_rotate_${binding.bindingId}'),
                              padding: const EdgeInsets.symmetric(
                                horizontal: 8,
                                vertical: 4,
                              ),
                              minimumSize: const Size(36, 28),
                              onPressed: _submitting
                                  ? null
                                  : () => _rotateToken(binding),
                              child: Text(
                                s.watchConnectivityRotateButton,
                                style: const TextStyle(
                                  color: IosColors.systemBlue,
                                  fontSize: 13,
                                  fontWeight: FontWeight.w600,
                                ),
                              ),
                            ),
                          CupertinoButton(
                            key: ValueKey('wc_revoke_${binding.bindingId}'),
                            padding: const EdgeInsets.symmetric(
                              horizontal: 8,
                              vertical: 4,
                            ),
                            minimumSize: const Size(36, 28),
                            onPressed: _submitting
                                ? null
                                : () => _confirmRevoke(binding),
                            child: Text(
                              s.watchConnectivityRevokeButton,
                              style: const TextStyle(
                                color: IosColors.systemRed,
                                fontSize: 13,
                                fontWeight: FontWeight.w600,
                              ),
                            ),
                          ),
                        ],
                      ),
                    ),
                IosListTile(
                  key: const ValueKey('wc_authorize_plugin_button'),
                  icon: CupertinoIcons.plus_circle_fill,
                  iconBackgroundColor: IosColors.systemOrange,
                  title: s.watchConnectivityApproveButton,
                  showChevron: false,
                  onTap: _submitting
                      ? null
                      : () => _openApproveDialog(isDesktop: isDesktop),
                ),
              ],
            ),
          ],
        ],
      ),
    );
  }
}
