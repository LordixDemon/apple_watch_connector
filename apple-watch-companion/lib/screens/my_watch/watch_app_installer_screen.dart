import 'dart:async';
import 'dart:io';
import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../models/watch_app_install.dart';
import '../../models/watch_connection_state.dart';
import '../../providers/watch_connection_provider.dart';
import '../../providers/watch_provider.dart';
import '../../services/watch_face_files.dart';
import '../../theme/companion_spacing.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_nav_bar.dart';
import '../../widgets/liquid_glass/liquid_glass_tab_bar.dart';
import 'provisioning_profiles_screen.dart';

typedef _InstallSlice = ({
  WatchAppInstallState? state,
  WatchAppLocalUploadState localUpload,
  bool loading,
  WatchAppInstallMetadata metadata,
});

class WatchAppInstallerScreen extends StatefulWidget {
  final String? previousPageTitle;
  final WatchFaceFiles? files;

  const WatchAppInstallerScreen({
    super.key,
    this.previousPageTitle,
    this.files,
  });

  @override
  State<WatchAppInstallerScreen> createState() =>
      _WatchAppInstallerScreenState();
}

class _WatchAppInstallerScreenState extends State<WatchAppInstallerScreen> {
  late final WatchFaceFiles _files;
  WatchConnectionProvider? _connectionProvider;
  bool _wasConnected = false;
  bool _picking = false;
  bool _cancelling = false;
  String? _pickerError;

  @override
  void initState() {
    super.initState();
    _files = widget.files ?? WatchFaceFiles();
    _connectionProvider = context.read<WatchConnectionProvider>();
    _wasConnected = _connectionProvider!.state.connected;
    _connectionProvider!.addListener(_handleConnectionChanged);
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!mounted) return;
      final provider = context.read<WatchProvider>();
      if (provider.features.appInstaller) {
        unawaited(provider.getWatchAppInstallState(force: true));
      }
    });
  }

  void _handleConnectionChanged() {
    if (!mounted) return;
    final connected = _connectionProvider?.state.connected ?? false;
    final dropped = _wasConnected && !connected;
    _wasConnected = connected;
    if (dropped && (_cancelling || _pickerError != null)) {
      setState(() {
        _cancelling = false;
        _pickerError = null;
      });
    }
  }

  @override
  void dispose() {
    _connectionProvider?.removeListener(_handleConnectionChanged);
    super.dispose();
  }

  Future<void> _pickAndInstall() async {
    if (_picking) return;
    final s = Strings.of(context);
    final provider = context.read<WatchProvider>();
    setState(() {
      _picking = true;
      _pickerError = null;
    });
    PickedWatchAppPackage? picked;
    try {
      picked = await _files.pickWatchAppPackage();
    } on FormatException catch (e) {
      if (mounted) {
        setState(() {
          _pickerError = e.message.contains('128 MiB')
              ? s.watchAppInstallerPackageTooLarge
              : s.watchAppInstallerPackageInvalid;
        });
      }
      return;
    } catch (_) {
      if (mounted) {
        setState(() {
          _pickerError = s.watchAppInstallerPackageInvalid;
        });
      }
      return;
    } finally {
      if (mounted) {
        setState(() => _picking = false);
      }
    }
    if (!mounted) {
      if (picked != null && picked.isTemporaryFile) {
        try {
          final f = File(picked.path);
          if (await f.exists()) {
            await f.delete();
          }
        } catch (_) {
          // Best-effort cleanup of Android picker temp file.
        }
      }
      return;
    }
    if (picked == null) return;
    await provider.installWatchAppPackage(picked);
  }

  Future<void> _cancelInstall() async {
    if (_cancelling) return;
    final provider = context.read<WatchProvider>();
    setState(() => _cancelling = true);
    try {
      await provider.cancelWatchAppInstall();
    } finally {
      if (mounted) {
        setState(() => _cancelling = false);
      }
    }
  }

  String _formatBytes(int bytes) {
    if (bytes < 1024) return '$bytes B';
    if (bytes < 1024 * 1024) {
      return '${(bytes / 1024).toStringAsFixed(1)} KiB';
    }
    return '${(bytes / (1024 * 1024)).toStringAsFixed(1)} MiB';
  }

  String _stageLabel(
    AppLocalizations s,
    WatchAppLocalUploadState local,
    WatchAppInstallState? live,
  ) {
    if (local.isBusy || local.stage == WatchAppLocalUploadStage.queued) {
      return switch (local.stage) {
        WatchAppLocalUploadStage.preparing => s.watchAppInstallerStagePreparing,
        WatchAppLocalUploadStage.uploading => s.watchAppInstallerStageUploading,
        WatchAppLocalUploadStage.finalizing =>
          s.watchAppInstallerStageFinalizing,
        WatchAppLocalUploadStage.queued => s.watchAppInstallerStageQueued,
        _ => s.watchAppInstallerStagePreparing,
      };
    }
    if (live != null) {
      return switch (live.phase) {
        WatchAppInstallPhase.openingChannel =>
          s.watchAppInstallerStageOpeningChannel,
        WatchAppInstallPhase.stage1Placeholder =>
          s.watchAppInstallerStagePlaceholder,
        WatchAppInstallPhase.stage2Transferring =>
          s.watchAppInstallerStageTransferring,
        WatchAppInstallPhase.stage2Installing =>
          s.watchAppInstallerStageInstalling,
        WatchAppInstallPhase.cancelling => s.watchAppInstallerStageCancelling,
        WatchAppInstallPhase.completed => s.watchAppInstallerStageCompleted,
        WatchAppInstallPhase.cancelled => s.watchAppInstallerStageCancelled,
        WatchAppInstallPhase.failed => s.watchAppInstallerStageFailed,
      };
    }
    return switch (local.stage) {
      WatchAppLocalUploadStage.queued => s.watchAppInstallerStageQueued,
      WatchAppLocalUploadStage.cancelled => s.watchAppInstallerStageCancelled,
      WatchAppLocalUploadStage.failed => s.watchAppInstallerStageFailed,
      _ => '',
    };
  }

  (String label, Color color) _udidBadge(
    AppLocalizations s,
    WatchAppProfileUdidStatus status,
  ) => switch (status) {
    WatchAppProfileUdidStatus.matched => (
      s.watchAppInstallerUdidMatched,
      IosColors.systemGreen,
    ),
    WatchAppProfileUdidStatus.mismatch => (
      s.watchAppInstallerUdidMismatch,
      IosColors.systemRed,
    ),
    WatchAppProfileUdidStatus.enterprise => (
      s.watchAppInstallerUdidEnterprise,
      IosColors.systemBlue,
    ),
    WatchAppProfileUdidStatus.unchecked => (
      s.watchAppInstallerUdidUnchecked,
      IosColors.systemOrange,
    ),
    WatchAppProfileUdidStatus.none => (
      s.watchAppInstallerUdidNone,
      IosColors.secondaryLabel,
    ),
  };

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final connection = context
        .select<WatchConnectionProvider, WatchConnectionState>((c) => c.state);
    final slice = context.select<WatchProvider, _InstallSlice>(
      (p) => (
        state: p.watchAppInstallState,
        localUpload: p.watchAppLocalUpload,
        loading: p.watchAppInstallLoading,
        metadata: p.watchAppInstallMetadata,
      ),
    );

    final connected = connection.connected;
    final live = slice.state;
    final local = slice.localUpload;
    final watchActive = live != null && live.live && live.phase.isActive;
    final localBusy = local.isBusy;
    final localQueued = local.stage == WatchAppLocalUploadStage.queued;
    final localActive = localBusy || localQueued;
    final canPick =
        connected &&
        connection.features.appInstaller &&
        !_picking &&
        !localActive &&
        !watchActive;
    final canCancel =
        !_cancelling &&
        (localBusy ||
            (localQueued && connected) ||
            (live != null && live.live && live.phase.canCancel));

    final showProgressCard =
        local.stage != WatchAppLocalUploadStage.idle || live != null;
    final stageText = _stageLabel(s, local, live);
    final double progressValue = localActive
        ? (local.stage == WatchAppLocalUploadStage.preparing || localQueued
              ? 0.0
              : local.progress)
        : (live != null ? live.progress : 1.0);
    final bool isIndeterminate =
        (localBusy && local.stage != WatchAppLocalUploadStage.uploading) ||
        localQueued ||
        (!localActive &&
            live != null &&
            (live.phase == WatchAppInstallPhase.openingChannel ||
                live.phase == WatchAppInstallPhase.cancelling));

    final summaryBundleId = localActive
        ? local.bundleId
        : (live?.bundleId ?? local.bundleId);
    final summaryDisplayName = localActive
        ? local.displayName
        : (live?.displayName ?? local.displayName);
    final summaryVersion = localActive
        ? local.shortVersion
        : (live?.shortVersion ?? local.shortVersion);
    final summaryUdid = localActive
        ? local.profileUdidStatus
        : (live?.profileUdidStatus ?? local.profileUdidStatus);
    final showSummary =
        summaryBundleId != null ||
        summaryDisplayName != null ||
        summaryVersion != null ||
        (summaryUdid != null && summaryUdid != WatchAppProfileUdidStatus.none);

    final isFailure =
        (!localActive && live?.phase == WatchAppInstallPhase.failed) ||
        (!localActive &&
            live == null &&
            local.stage == WatchAppLocalUploadStage.failed);
    final isSuccess =
        !localActive && live?.phase == WatchAppInstallPhase.completed;

    final int bytesSent = localActive ? local.bytesSent : (live?.bytesSent ?? 0);
    final int totalBytes = localActive
        ? local.totalBytes
        : (live?.totalBytes ?? local.totalBytes);

    final bottomClearance = LiquidGlassChromeScope.bottomClearanceOf(context);

    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(
        title: s.watchAppInstallerTitle,
        previousPageTitle: widget.previousPageTitle ?? s.installedAppsTitle,
      ),
      child: ListView(
        padding: EdgeInsets.only(
          top: MediaQuery.paddingOf(context).top + 66,
          bottom: bottomClearance,
        ),
        children: [
          if (!connected)
            Padding(
              padding: const EdgeInsets.fromLTRB(
                CompanionSpacing.pageInset,
                8,
                CompanionSpacing.pageInset,
                8,
              ),
              child: Container(
                padding: const EdgeInsets.symmetric(
                  horizontal: 14,
                  vertical: 12,
                ),
                decoration: BoxDecoration(
                  color: IosColors.secondaryGroupedBackground,
                  borderRadius: BorderRadius.circular(18),
                  border: Border.all(
                    color: IosColors.cardSpecularBorder,
                    width: 0.5,
                  ),
                ),
                child: Row(
                  children: [
                    const Icon(
                      CupertinoIcons.wifi_slash,
                      size: 18,
                      color: IosColors.systemOrange,
                    ),
                    const SizedBox(width: 10),
                    Expanded(
                      child: Text(
                        s.watchAppInstallerConnectRequired,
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
            ),
          if (_pickerError != null)
            Padding(
              padding: const EdgeInsets.fromLTRB(
                CompanionSpacing.pageInset,
                8,
                CompanionSpacing.pageInset,
                8,
              ),
              child: Container(
                padding: const EdgeInsets.symmetric(
                  horizontal: 14,
                  vertical: 12,
                ),
                decoration: BoxDecoration(
                  color: IosColors.secondaryGroupedBackground,
                  borderRadius: BorderRadius.circular(18),
                  border: Border.all(
                    color: IosColors.systemRed.withValues(alpha: 0.45),
                    width: 0.5,
                  ),
                ),
                child: Row(
                  children: [
                    const Icon(
                      CupertinoIcons.exclamationmark_triangle_fill,
                      size: 18,
                      color: IosColors.systemRed,
                    ),
                    const SizedBox(width: 10),
                    Expanded(
                      child: Text(
                        _pickerError!,
                        style: const TextStyle(
                          color: IosColors.systemRed,
                          fontSize: 13.5,
                          height: 1.35,
                        ),
                      ),
                    ),
                  ],
                ),
              ),
            ),
          IosListSection(
            footer: s.watchAppInstallerPickFooter,
            children: [
              IosListTile(
                key: const ValueKey('watch_app_installer_pick_button'),
                icon: CupertinoIcons.arrow_down_doc_fill,
                iconBackgroundColor: IosColors.systemOrange,
                title: s.watchAppInstallerPickButton,
                showChevron: false,
                enabled: canPick,
                trailing: _picking
                    ? const CupertinoActivityIndicator(radius: 9)
                    : null,
                onTap: canPick ? _pickAndInstall : null,
              ),
            ],
          ),
          if (showProgressCard)
            Padding(
              padding: const EdgeInsets.fromLTRB(
                CompanionSpacing.pageInset,
                8,
                CompanionSpacing.pageInset,
                12,
              ),
              child: Container(
                key: const ValueKey('watch_app_installer_progress_card'),
                padding: const EdgeInsets.all(16),
                decoration: BoxDecoration(
                  color: IosColors.secondaryGroupedBackground,
                  borderRadius: BorderRadius.circular(20),
                  border: Border.all(
                    color: isFailure
                        ? IosColors.systemRed.withValues(alpha: 0.45)
                        : isSuccess
                        ? IosColors.systemGreen.withValues(alpha: 0.45)
                        : IosColors.cardSpecularBorder,
                    width: 0.5,
                  ),
                ),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Row(
                      children: [
                        if (localActive || watchActive)
                          const CupertinoActivityIndicator(radius: 9)
                        else
                          Icon(
                            isSuccess
                                ? CupertinoIcons.checkmark_circle_fill
                                : isFailure
                                ? CupertinoIcons.exclamationmark_triangle_fill
                                : CupertinoIcons.xmark_circle_fill,
                            size: 19,
                            color: isSuccess
                                ? IosColors.systemGreen
                                : isFailure
                                ? IosColors.systemRed
                                : IosColors.systemOrange,
                          ),
                        const SizedBox(width: 10),
                        Expanded(
                          child: Text(
                            stageText,
                            style: const TextStyle(
                              color: IosColors.label,
                              fontSize: 15,
                              fontWeight: FontWeight.w600,
                            ),
                          ),
                        ),
                        if (!isIndeterminate &&
                            (localBusy ||
                                (live != null &&
                                    (live.phase ==
                                            WatchAppInstallPhase
                                                .stage1Placeholder ||
                                        live.phase ==
                                            WatchAppInstallPhase
                                                .stage2Transferring ||
                                        live.phase ==
                                            WatchAppInstallPhase
                                                .stage2Installing ||
                                        live.phase ==
                                            WatchAppInstallPhase.completed))))
                          Text(
                            '${(progressValue * 100).round()}%',
                            style: const TextStyle(
                              color: IosColors.secondaryLabel,
                              fontSize: 13.5,
                              fontWeight: FontWeight.w600,
                            ),
                          ),
                      ],
                    ),
                    const SizedBox(height: 12),
                    ClipRRect(
                      borderRadius: BorderRadius.circular(4),
                      child: Container(
                        height: 6,
                        color: IosColors.systemGray5,
                        child: Align(
                          alignment: Alignment.centerLeft,
                          child: FractionallySizedBox(
                            widthFactor: isIndeterminate
                                ? 0.35
                                : progressValue.clamp(0.0, 1.0),
                            child: Container(
                              color: isFailure
                                  ? IosColors.systemRed
                                  : isSuccess
                                  ? IosColors.systemGreen
                                  : IosColors.systemOrange,
                            ),
                          ),
                        ),
                      ),
                    ),
                    if (totalBytes > 0) ...[
                      const SizedBox(height: 8),
                      Text(
                        '${_formatBytes(bytesSent)} / ${_formatBytes(totalBytes)}',
                        style: const TextStyle(
                          color: IosColors.secondaryLabel,
                          fontSize: 12.5,
                        ),
                      ),
                    ],
                    if (isFailure) ...[
                      const SizedBox(height: 10),
                      if (live?.errorMessage != null)
                        Text(
                          live!.errorMessage!,
                          style: const TextStyle(
                            color: IosColors.systemRed,
                            fontSize: 13.5,
                            height: 1.35,
                          ),
                        )
                      else if (local.detail != null)
                        Text(
                          local.detail!,
                          style: const TextStyle(
                            color: IosColors.systemRed,
                            fontSize: 13.5,
                            height: 1.35,
                          ),
                        ),
                      if ((live?.errorCode ?? local.errorCode) != null) ...[
                        const SizedBox(height: 4),
                        Text(
                          s.watchAppInstallerErrorCode(
                            live?.errorCode ?? local.errorCode!,
                          ),
                          style: const TextStyle(
                            color: IosColors.secondaryLabel,
                            fontSize: 12.5,
                          ),
                        ),
                      ],
                      if (live?.misErrorCode != null) ...[
                        const SizedBox(height: 2),
                        Text(
                          s.watchAppInstallerMisErrorCode(
                            '${live!.misErrorCode}',
                          ),
                          style: const TextStyle(
                            color: IosColors.secondaryLabel,
                            fontSize: 12.5,
                          ),
                        ),
                      ],
                    ],
                    if (canCancel) ...[
                      const SizedBox(height: 14),
                      SizedBox(
                        width: double.infinity,
                        child: CupertinoButton(
                          key: const ValueKey(
                            'watch_app_installer_cancel_button',
                          ),
                          padding: const EdgeInsets.symmetric(vertical: 10),
                          color: IosColors.systemRed.withValues(alpha: 0.16),
                          borderRadius: BorderRadius.circular(12),
                          onPressed: _cancelInstall,
                          child: Text(
                            s.watchAppInstallerCancelButton,
                            style: const TextStyle(
                              color: IosColors.systemRed,
                              fontSize: 15,
                              fontWeight: FontWeight.w600,
                            ),
                          ),
                        ),
                      ),
                    ],
                  ],
                ),
              ),
            ),
          if (showSummary)
            IosListSection(
              header: s.watchAppInstallerSummaryHeader,
              children: [
                if (summaryDisplayName != null)
                  IosListTile(
                    title: summaryDisplayName,
                    subtitle: summaryBundleId,
                    showChevron: false,
                  )
                else if (summaryBundleId != null)
                  IosListTile(
                    title: s.watchAppInstallerBundleIdLabel,
                    trailingText: summaryBundleId,
                    showChevron: false,
                  ),
                if (summaryVersion != null)
                  IosListTile(
                    title: s.watchAppInstallerVersionLabel,
                    trailingText: summaryVersion,
                    showChevron: false,
                  ),
                if (summaryUdid != null)
                  Builder(
                    builder: (_) {
                      final (label, color) = _udidBadge(s, summaryUdid);
                      return IosListTile(
                        title: s.watchAppInstallerUdidStatusLabel,
                        showChevron: false,
                        trailing: Text(
                          label,
                          style: TextStyle(
                            color: color,
                            fontSize: 14,
                            fontWeight: FontWeight.w600,
                          ),
                        ),
                      );
                    },
                  ),
              ],
            ),
          IosListSection(
            children: [
              IosListTile(
                key: const ValueKey('watch_app_installer_profiles_link'),
                icon: CupertinoIcons.doc_checkmark_fill,
                iconBackgroundColor: IosColors.systemIndigo,
                title: s.watchProfilesTitle,
                onTap: () => Navigator.of(context).push(
                  CupertinoPageRoute<void>(
                    builder: (_) => ProvisioningProfilesScreen(
                      previousPageTitle: s.watchAppInstallerTitle,
                      files: _files,
                    ),
                  ),
                ),
              ),
            ],
          ),
        ],
      ),
    );
  }
}
