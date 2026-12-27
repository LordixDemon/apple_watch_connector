import 'dart:async';
import 'package:flutter/cupertino.dart';
import 'package:flutter/services.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../models/watch_connectivity.dart';
import '../../providers/watch_connection_provider.dart';
import '../../providers/watch_provider.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_form_controls.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_subpage_scaffold.dart';
import 'watch_app_ui_helpers.dart';
import 'watch_connectivity_dialogs.dart';

typedef _WcSlice = ({
  WatchConnectivityState? state,
  bool loading,
  WatchConnectivityMetadata metadata,
});

typedef _WcConnectionSlice = ({bool connected, bool hasPair});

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

  Future<void> _openApproveDialog({
    required bool isDesktop,
    String? initialWatchBundleId,
    String? initialAndroidPackage,
    String? initialCertSha256,
    String? initialName,
  }) async {
    if (_submitting) return;
    final submitted = await showWatchConnectivityApproveDialog(
      context,
      isDesktop: isDesktop,
      initialWatchBundleId: initialWatchBundleId,
      initialAndroidPackage: initialAndroidPackage,
      initialCertSha256: initialCertSha256,
      initialName: initialName,
    );
    if (submitted == null || !mounted) return;
    await _submitApprove(
      isDesktop: isDesktop,
      watchBundleId: submitted.watchBundleId,
      name: submitted.name,
      androidPackage: submitted.androidPackage,
      certSha256: submitted.certSha256,
    );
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
      await showWatchConnectivityOneTimeTokenDialog(
        context,
        token: res.clientToken!,
        endpoint: res.endpoint ?? provider.watchConnectivityState?.endpoint,
      );
    }
  }

  Future<void> _confirmRevoke(WatchConnectivityBinding binding) async {
    if (_submitting) return;
    final s = Strings.of(context);
    final confirmed = await showIosConfirmDialog(
      context,
      title: s.watchConnectivityRevokeTitle,
      message: s.watchConnectivityRevokeMessage(
        binding.effectiveTitle,
        binding.watchAppBundleId,
      ),
      confirmLabel: s.watchConnectivityRevokeButton,
      cancelLabel: s.cancel,
      confirmKey: const ValueKey('wc_confirm_revoke_button'),
    );
    if (!confirmed || !mounted) return;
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
      await showWatchConnectivityOneTimeTokenDialog(
        context,
        token: res.clientToken!,
        endpoint: provider.watchConnectivityState?.endpoint,
      );
    }
  }

  String _shortSha256(String sha) => sha.length >= 16
      ? '${sha.substring(0, 8)}…${sha.substring(sha.length - 8)}'
      : sha;

  String _transferKindLabel(AppLocalizations s, String kind) => switch (kind) {
    'file' => s.watchConnectivityTransferKindFile,
    'userInfo' => s.watchConnectivityTransferKindUserInfo,
    _ => s.watchConnectivityTransferKindFile,
  };

  Widget _buildStatusSection(
    AppLocalizations s,
    WatchConnectivityState? wc,
    String? endpoint,
  ) {
    return IosListSection(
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
              padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 4),
              minimumSize: const Size(44, 44),
              onPressed: () => _copyText(endpoint),
              child: const Icon(
                CupertinoIcons.doc_on_clipboard,
                size: 18,
                color: IosColors.systemOrange,
              ),
            ),
          ),
      ],
    );
  }

  Widget _buildTransfersSection(
    AppLocalizations s,
    List<WatchConnectivityTransfer> transfers,
  ) {
    return IosListSection(
      header: s.watchConnectivityTransfersHeader,
      children: [
        for (final transfer in transfers)
          IosListTile(
            icon: transfer.isOutgoing
                ? CupertinoIcons.arrow_up_circle_fill
                : CupertinoIcons.arrow_down_circle_fill,
            iconBackgroundColor: IosColors.systemBlue,
            title: transfer.communicationId,
            subtitle:
                '${transfer.isOutgoing ? s.watchConnectivityTransferOutgoing : s.watchConnectivityTransferIncoming} • ${_transferKindLabel(s, transfer.kind)} • ${formatBinaryBytes(transfer.bytesTransferred)} / ${formatBinaryBytes(transfer.totalBytes)}',
            showChevron: false,
            trailingText: '${(transfer.progress * 100).round()}%',
          ),
      ],
    );
  }

  Widget _buildDiscoveredSection(
    AppLocalizations s,
    List<String> discoveredApps, {
    required bool isDesktop,
  }) {
    return IosListSection(
      header: s.watchConnectivityDiscoveredHeader,
      footer: s.watchConnectivityDiscoveredFooter,
      children: [
        for (final bundleId in discoveredApps)
          IosListTile(
            icon: CupertinoIcons.sparkles,
            iconBackgroundColor: IosColors.systemOrange,
            title: bundleId,
            showChevron: false,
            trailing: CupertinoButton(
              padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
              minimumSize: const Size(60, 44),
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
                style: TextStyle(
                  color: _submitting
                      ? IosColors.systemGray2
                      : IosColors.systemOrange,
                  fontSize: 13,
                  fontWeight: FontWeight.w600,
                ),
              ),
            ),
          ),
      ],
    );
  }

  Widget _buildPendingCallersSection(
    AppLocalizations s,
    List<WatchConnectivityPendingCaller> pendingCallers,
  ) {
    return IosListSection(
      header: s.watchConnectivityPendingHeader,
      footer: s.watchConnectivityPendingFooter,
      children: [
        for (final caller in pendingCallers)
          IosListTile(
            key: ValueKey('wc_pending_${caller.androidPackage}'),
            icon: CupertinoIcons.shield_lefthalf_fill,
            iconBackgroundColor: IosColors.systemYellow,
            title: caller.androidPackage,
            subtitle:
                '${_shortSha256(caller.certSha256)}${caller.requestedWatchAppBundleId != null ? ' • ${caller.requestedWatchAppBundleId}' : ''}',
            showChevron: false,
            trailing: CupertinoButton(
              key: ValueKey('wc_approve_pending_${caller.androidPackage}'),
              padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
              minimumSize: const Size(60, 44),
              color: IosColors.systemGreen.withValues(alpha: 0.16),
              borderRadius: BorderRadius.circular(14),
              onPressed: _submitting
                  ? null
                  : () => _openApproveDialog(
                      isDesktop: false,
                      initialAndroidPackage: caller.androidPackage,
                      initialCertSha256: caller.certSha256,
                      initialWatchBundleId: caller.requestedWatchAppBundleId,
                    ),
              child: Text(
                s.watchConnectivityApproveAction,
                style: TextStyle(
                  color: _submitting
                      ? IosColors.systemGray2
                      : IosColors.systemGreen,
                  fontSize: 13,
                  fontWeight: FontWeight.w600,
                ),
              ),
            ),
          ),
      ],
    );
  }

  Widget _buildBindingsSection(
    AppLocalizations s,
    WatchConnectivityState? wc, {
    required bool isDesktop,
  }) {
    return IosListSection(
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
            _WatchConnectivityBindingRow(
              key: ValueKey('wc_binding_${binding.bindingId}'),
              binding: binding,
              subtitle: [
                binding.watchAppBundleId,
                if (binding.androidPackage != null) binding.androidPackage!,
                if (binding.certSha256 != null)
                  _shortSha256(binding.certSha256!),
                if (binding.connectedClients > 0)
                  s.watchConnectivityClientsConnected(binding.connectedClients),
              ].join(' • '),
              isDesktop: isDesktop,
              disabled: _submitting,
              rotateLabel: s.watchConnectivityRotateButton,
              revokeLabel: s.watchConnectivityRevokeButton,
              onRotate: () => _rotateToken(binding),
              onRevoke: () => _confirmRevoke(binding),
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
    );
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final connProvider = context.read<WatchConnectionProvider>();
    final isDesktop = !connProvider.platform.androidDiagnostics;
    final conn = context.select<WatchConnectionProvider, _WcConnectionSlice>(
      (c) => (connected: c.state.connected, hasPair: c.state.hasPair),
    );
    final slice = context.select<WatchProvider, _WcSlice>(
      (p) => (
        state: p.watchConnectivityState,
        loading: p.watchConnectivityLoading,
        metadata: p.watchConnectivityMetadata,
      ),
    );

    final wc = slice.state;
    final connected = conn.connected;
    final hasPair = conn.hasPair || connected;
    final endpoint = wc?.endpoint ?? slice.metadata.endpoint;

    return IosSubpageScaffold(
      title: s.watchConnectivityTitle,
      previousPageTitle: widget.previousPageTitle ?? s.installedAppsTitle,
      trailing: slice.loading || _submitting
          ? const CupertinoActivityIndicator()
          : CupertinoButton(
              padding: EdgeInsets.zero,
              minimumSize: const Size.square(44),
              onPressed: hasPair
                  ? () => unawaited(
                      context.read<WatchProvider>().getWatchConnectivityState(
                        force: true,
                      ),
                    )
                  : null,
              child: Icon(
                CupertinoIcons.refresh,
                color: hasPair ? IosColors.systemOrange : IosColors.systemGray2,
              ),
            ),
      children: [
        if (_statusMessage != null)
          WatchStatusBanner.feedback(
            text: _statusMessage!,
            isError: _statusIsError,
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
            WatchStatusBanner.offline(text: s.watchConnectivityOfflineBanner),
          _buildStatusSection(s, wc, endpoint),
          if (wc != null && wc.activeTransfers.isNotEmpty)
            _buildTransfersSection(s, wc.activeTransfers),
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
            _buildDiscoveredSection(s, wc.discoveredApps, isDesktop: isDesktop),
          if (!isDesktop && wc != null && wc.pendingCallers.isNotEmpty)
            _buildPendingCallersSection(s, wc.pendingCallers),
          _buildBindingsSection(s, wc, isDesktop: isDesktop),
        ],
      ],
    );
  }
}

class _WatchConnectivityBindingRow extends StatelessWidget
    implements IosLeadingAlignedRow {
  final WatchConnectivityBinding binding;
  final String subtitle;
  final bool isDesktop;
  final bool disabled;
  final String rotateLabel;
  final String revokeLabel;
  final VoidCallback onRotate;
  final VoidCallback onRevoke;

  const _WatchConnectivityBindingRow({
    super.key,
    required this.binding,
    required this.subtitle,
    required this.isDesktop,
    required this.disabled,
    required this.rotateLabel,
    required this.revokeLabel,
    required this.onRotate,
    required this.onRevoke,
  });

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: const EdgeInsets.fromLTRB(16, 12, 16, 8),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Container(
                width: 29,
                height: 29,
                decoration: const BoxDecoration(
                  color: IosColors.systemTeal,
                  shape: BoxShape.circle,
                ),
                child: const Icon(
                  CupertinoIcons.link_circle_fill,
                  size: 16,
                  color: CupertinoColors.white,
                ),
              ),
              const SizedBox(width: 15),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      binding.effectiveTitle,
                      style: const TextStyle(
                        color: IosColors.label,
                        fontSize: 17,
                        fontWeight: FontWeight.w400,
                        letterSpacing: -0.41,
                        height: 1.24,
                      ),
                    ),
                    const SizedBox(height: 2),
                    Text(
                      subtitle,
                      style: const TextStyle(
                        color: IosColors.secondaryLabel,
                        fontSize: 13,
                        letterSpacing: -0.08,
                        height: 1.3,
                      ),
                    ),
                  ],
                ),
              ),
            ],
          ),
          const SizedBox(height: 4),
          Padding(
            padding: const EdgeInsets.only(left: 44),
            child: Wrap(
              spacing: 8,
              runSpacing: 4,
              children: [
                if (isDesktop)
                  CupertinoButton(
                    key: ValueKey('wc_rotate_${binding.bindingId}'),
                    padding: const EdgeInsets.symmetric(
                      horizontal: 10,
                      vertical: 6,
                    ),
                    minimumSize: const Size(44, 44),
                    onPressed: disabled ? null : onRotate,
                    child: Text(
                      rotateLabel,
                      style: TextStyle(
                        color: disabled
                            ? IosColors.systemGray2
                            : IosColors.systemBlue,
                        fontSize: 13.5,
                        fontWeight: FontWeight.w600,
                      ),
                    ),
                  ),
                CupertinoButton(
                  key: ValueKey('wc_revoke_${binding.bindingId}'),
                  padding: const EdgeInsets.symmetric(
                    horizontal: 10,
                    vertical: 6,
                  ),
                  minimumSize: const Size(44, 44),
                  onPressed: disabled ? null : onRevoke,
                  child: Text(
                    revokeLabel,
                    style: TextStyle(
                      color: disabled
                          ? IosColors.systemGray2
                          : IosColors.systemRed,
                      fontSize: 13.5,
                      fontWeight: FontWeight.w600,
                    ),
                  ),
                ),
              ],
            ),
          ),
        ],
      ),
    );
  }
}
