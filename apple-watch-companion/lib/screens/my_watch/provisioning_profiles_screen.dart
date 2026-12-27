import 'dart:async';
import 'package:flutter/cupertino.dart';
import 'package:intl/intl.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../models/watch_app_install.dart';
import '../../providers/watch_connection_provider.dart';
import '../../providers/watch_provider.dart';
import '../../services/watch_face_files.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_form_controls.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_subpage_scaffold.dart';
import '../../widgets/watch_operation_tracker.dart';
import 'watch_app_ui_helpers.dart';

typedef _ProfilesSlice = ({
  WatchProfilesSnapshot? snapshot,
  bool loading,
  WatchProfilesMetadata metadata,
});

typedef _ProfilesConnectionSlice = ({bool connected, bool appInstaller});

enum _ProfileOpKind { none, refresh, install, remove }

class ProvisioningProfilesScreen extends StatefulWidget {
  final String? previousPageTitle;
  final WatchFaceFiles? files;

  const ProvisioningProfilesScreen({
    super.key,
    this.previousPageTitle,
    this.files,
  });

  @override
  State<ProvisioningProfilesScreen> createState() =>
      _ProvisioningProfilesScreenState();
}

class _ProvisioningProfilesScreenState
    extends State<ProvisioningProfilesScreen> {
  late final WatchFaceFiles _files;
  late final WatchOperationTracker _opTracker;
  WatchConnectionProvider? _connectionProvider;
  bool _wasConnected = false;
  String _sessionPairId = '';
  String? _sessionEpoch;
  int _opGeneration = 0;
  bool _picking = false;
  bool _confirmingRemoval = false;
  _ProfileOpKind _activeOp = _ProfileOpKind.none;
  String? _removingUuid;
  String? _localErrorMessage;

  bool get _isBusy => _opTracker.isBusy || _picking || _confirmingRemoval;

  bool get _refreshing =>
      _opTracker.isBusy && _activeOp == _ProfileOpKind.refresh;

  bool get _installing =>
      _opTracker.isBusy && _activeOp == _ProfileOpKind.install;

  @override
  void initState() {
    super.initState();
    _files = widget.files ?? WatchFaceFiles();
    final provider = context.read<WatchProvider>();
    _connectionProvider = context.read<WatchConnectionProvider>();
    _wasConnected = _connectionProvider!.state.connected;
    _sessionPairId = _connectionProvider!.state.pairId;
    _sessionEpoch =
        _connectionProvider!.state.watchProfiles.epoch ??
        _connectionProvider!.sessionEpoch;
    _opTracker = WatchOperationTracker(
      stream: provider.operationStatusStream,
      completeOnAppAck: false,
      handleUnknownAsFailure: true,
      onConfirmed: () {
        if (mounted) {
          unawaited(
            context.read<WatchProvider>().getWatchProfiles(force: true),
          );
        }
      },
    )..addListener(_onTrackerChanged);
    _connectionProvider!.addListener(_handleConnectionChanged);
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!mounted) return;
      unawaited(_initialLoad());
    });
  }

  void _onTrackerChanged() {
    if (!_opTracker.isBusy) {
      _activeOp = _ProfileOpKind.none;
      _removingUuid = null;
    }
    if (mounted) setState(() {});
  }

  void _handleConnectionChanged() {
    if (!mounted) return;
    final state = _connectionProvider?.state;
    final connected = state?.connected ?? false;
    final pairId = state?.pairId ?? '';
    final epoch =
        state?.watchProfiles.epoch ?? _connectionProvider?.sessionEpoch;
    final dropped = _wasConnected && !connected;
    final pairChanged = _sessionPairId.isNotEmpty && pairId != _sessionPairId;
    final epochChanged = _sessionEpoch != null && epoch != _sessionEpoch;
    _wasConnected = connected;
    _sessionPairId = pairId;
    _sessionEpoch = epoch;
    if (!connected || dropped || pairChanged || epochChanged) {
      _opGeneration++;
      final hadLocal =
          _activeOp != _ProfileOpKind.none ||
          _removingUuid != null ||
          _localErrorMessage != null;
      _opTracker.reset(clearStatus: true);
      if (hadLocal) {
        setState(() {
          _activeOp = _ProfileOpKind.none;
          _removingUuid = null;
          _localErrorMessage = null;
        });
      }
    }
  }

  Future<void> _initialLoad() async {
    final provider = context.read<WatchProvider>();
    await provider.getWatchProfiles(force: true);
    if (!mounted) return;
    final connected = context.read<WatchConnectionProvider>().state.connected;
    if (connected && !provider.watchProfilesMetadata.observed) {
      await _triggerRefresh(silent: true);
    }
  }

  Future<void> _triggerRefresh({bool silent = false}) async {
    if (_isBusy) return;
    final provider = context.read<WatchProvider>();
    final startPair = _sessionPairId;
    final startEpoch = _sessionEpoch;
    final opGen = ++_opGeneration;
    _activeOp = _ProfileOpKind.refresh;
    if (!silent) {
      _localErrorMessage = null;
    }
    _opTracker.beginSubmit(silent: silent);
    final receipt = await provider.refreshWatchProfiles();
    if (!mounted || opGen != _opGeneration) return;
    final connected = context.read<WatchConnectionProvider>().state.connected;
    if (!connected ||
        _sessionPairId != startPair ||
        _sessionEpoch != startEpoch) {
      _activeOp = _ProfileOpKind.none;
      _removingUuid = null;
      _opTracker.reset(clearStatus: true);
      setState(() {});
      return;
    }
    _opTracker.attachReceipt((
      status: receipt.status,
      requestId: receipt.requestId,
    ));
  }

  Future<void> _pickAndInstallProfile() async {
    if (_isBusy) return;
    final provider = context.read<WatchProvider>();
    final s = Strings.of(context);
    final startPair = _sessionPairId;
    final startEpoch = _sessionEpoch;
    setState(() {
      _picking = true;
    });
    PickedProvisioningProfile? picked;
    try {
      try {
        picked = await _files.pickProvisioningProfile();
      } on FormatException catch (e) {
        if (mounted) {
          _opTracker.reset(clearStatus: true);
          setState(() {
            _localErrorMessage = e.message.contains('128 KiB')
                ? s.watchProfilesFileTooLarge
                : s.watchProfilesStatusRejected;
          });
        }
        return;
      } catch (_) {
        if (mounted) {
          _opTracker.reset(clearStatus: true);
          setState(() {
            _localErrorMessage = s.watchProfilesStatusFailed;
          });
        }
        return;
      } finally {
        if (mounted) {
          setState(() => _picking = false);
        } else {
          _picking = false;
        }
      }
      if (!mounted || picked == null) return;
      final connected = context.read<WatchConnectionProvider>().state.connected;
      if (!connected ||
          _isBusy ||
          _sessionPairId != startPair ||
          _sessionEpoch != startEpoch) {
        return;
      }
      final opGen = ++_opGeneration;
      _activeOp = _ProfileOpKind.install;
      _localErrorMessage = null;
      _opTracker.beginSubmit();
      final receipt = await provider.installWatchProfile(
        picked.bytes,
        picked.sha256,
      );
      if (!mounted || opGen != _opGeneration) return;
      final stillConnected = context
          .read<WatchConnectionProvider>()
          .state
          .connected;
      if (!stillConnected ||
          _sessionPairId != startPair ||
          _sessionEpoch != startEpoch) {
        _activeOp = _ProfileOpKind.none;
        _removingUuid = null;
        _opTracker.reset(clearStatus: true);
        setState(() {});
        return;
      }
      _opTracker.attachReceipt((
        status: receipt.status,
        requestId: receipt.requestId,
      ));
    } finally {
      final bytes = picked?.bytes;
      if (bytes != null) {
        bytes.fillRange(0, bytes.length, 0);
      }
    }
  }

  Future<void> _confirmAndRemove(WatchProvisioningProfile profile) async {
    if (_isBusy) return;
    final s = Strings.of(context);
    final startPair = _sessionPairId;
    final startEpoch = _sessionEpoch;
    setState(() {
      _confirmingRemoval = true;
    });
    bool confirmed = false;
    try {
      confirmed = await showIosConfirmDialog(
        context,
        title: s.watchProfilesRemoveTitle,
        message: s.watchProfilesRemoveMessage(profile.name),
        confirmLabel: s.watchProfilesRemoveButton,
        cancelLabel: s.cancel,
      );
    } finally {
      if (mounted) {
        setState(() => _confirmingRemoval = false);
      } else {
        _confirmingRemoval = false;
      }
    }
    if (!mounted || !confirmed) return;
    final connected = context.read<WatchConnectionProvider>().state.connected;
    if (!connected ||
        _isBusy ||
        _sessionPairId != startPair ||
        _sessionEpoch != startEpoch) {
      return;
    }
    final provider = context.read<WatchProvider>();
    final opGen = ++_opGeneration;
    _activeOp = _ProfileOpKind.remove;
    _removingUuid = profile.uuid;
    _localErrorMessage = null;
    _opTracker.beginSubmit();
    final receipt = await provider.removeWatchProfile(profile.uuid);
    if (!mounted || opGen != _opGeneration) return;
    final stillConnected = context
        .read<WatchConnectionProvider>()
        .state
        .connected;
    if (!stillConnected ||
        _sessionPairId != startPair ||
        _sessionEpoch != startEpoch) {
      _activeOp = _ProfileOpKind.none;
      _removingUuid = null;
      _opTracker.reset(clearStatus: true);
      setState(() {});
      return;
    }
    _opTracker.attachReceipt((
      status: receipt.status,
      requestId: receipt.requestId,
    ));
  }

  @override
  void dispose() {
    _connectionProvider?.removeListener(_handleConnectionChanged);
    _opTracker.removeListener(_onTrackerChanged);
    _opTracker.dispose();
    super.dispose();
  }

  String? _formatExpiration(Locale locale, int? epochMs) {
    if (epochMs == null || epochMs <= 0) return null;
    final dt = DateTime.fromMillisecondsSinceEpoch(epochMs);
    return DateFormat.yMMMd(locale.toLanguageTag()).format(dt);
  }

  String _localizedErrorAction(AppLocalizations s, String action) =>
      switch (action) {
        'fetch' => s.watchProfilesActionFetch,
        'install' => s.watchProfilesActionInstall,
        'remove' => s.watchProfilesActionRemove,
        _ => action,
      };

  List<Widget> _buildStatusBanners(
    AppLocalizations s, {
    required bool connected,
    required WatchProfilesSnapshot? snapshot,
    required String? statusMessage,
    required bool statusIsError,
    required bool statusPending,
  }) {
    return [
      if (statusMessage != null)
        WatchStatusBanner.feedback(
          text: statusMessage,
          isError: statusIsError,
          pending: statusPending,
        ),
      if (!connected && snapshot != null)
        WatchStatusBanner.offline(text: s.watchProfilesOfflineBanner),
      if (snapshot?.lastError != null && statusMessage == null)
        WatchStatusBanner.feedback(
          text: s.watchProfilesErrorDetail(
            _localizedErrorAction(s, snapshot!.lastError!.action),
            snapshot.lastError!.misErrorCode != null
                ? s.watchProfilesErrorCodeWithMis(
                    snapshot.lastError!.code,
                    '${snapshot.lastError!.misErrorCode}',
                  )
                : snapshot.lastError!.code,
          ),
          isError: true,
        ),
    ];
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final locale = Localizations.localeOf(context);
    final conn = context
        .select<WatchConnectionProvider, _ProfilesConnectionSlice>(
          (c) => (
            connected: c.state.connected,
            appInstaller: c.state.features.appInstaller,
          ),
        );
    final slice = context.select<WatchProvider, _ProfilesSlice>(
      (p) => (
        snapshot: p.watchProfilesSnapshot,
        loading: p.watchProfilesLoading,
        metadata: p.watchProfilesMetadata,
      ),
    );

    final connected = conn.connected;
    final snapshot = slice.snapshot;
    final busy = _isBusy;
    final canManage =
        connected &&
        conn.appInstaller &&
        !busy &&
        (snapshot == null || snapshot.canManage);
    final canRefresh = connected && conn.appInstaller && !busy;

    final messages = WatchOperationMessages(
      submitting: _activeOp == _ProfileOpKind.refresh
          ? null
          : s.watchProfilesStatusQueued,
      queued: s.watchProfilesStatusQueued,
      confirmed: s.watchProfilesStatusConfirmed,
      rejected: s.watchProfilesStatusRejected,
      failed: s.watchProfilesStatusFailed,
      unavailable: s.watchProfilesStatusUnavailable,
    );
    final trackerText = _opTracker.showBanner
        ? messages.textFor(_opTracker.phase)
        : null;
    final statusMessage = _localErrorMessage ?? trackerText;
    final statusIsError = _localErrorMessage != null || _opTracker.isError;
    final statusPending = _localErrorMessage == null && _opTracker.isPending;

    return IosSubpageScaffold(
      title: s.watchProfilesTitle,
      previousPageTitle: widget.previousPageTitle ?? s.installedAppsTitle,
      trailing: _refreshing || slice.loading
          ? const CupertinoActivityIndicator()
          : CupertinoButton(
              key: const ValueKey('watch_profiles_refresh_button'),
              padding: EdgeInsets.zero,
              minimumSize: const Size.square(44),
              onPressed: canRefresh ? () => _triggerRefresh() : null,
              child: Icon(
                CupertinoIcons.refresh,
                color: canRefresh
                    ? IosColors.systemOrange
                    : IosColors.systemGray2,
              ),
            ),
      children: [
        ..._buildStatusBanners(
          s,
          connected: connected,
          snapshot: snapshot,
          statusMessage: statusMessage,
          statusIsError: statusIsError,
          statusPending: statusPending,
        ),
        IosListSection(
          footer: s.watchProfilesInstallFooter,
          children: [
            IosListTile(
              key: const ValueKey('watch_profiles_install_button'),
              icon: CupertinoIcons.plus_circle_fill,
              iconBackgroundColor: IosColors.systemGreen,
              title: s.watchProfilesInstallButton,
              showChevron: false,
              enabled: canManage,
              trailing: _picking || _installing
                  ? const CupertinoActivityIndicator(radius: 9)
                  : null,
              onTap: canManage ? _pickAndInstallProfile : null,
            ),
          ],
        ),
        if (!connected && snapshot == null)
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: 28, vertical: 40),
            child: Text(
              s.watchProfilesConnectRequired,
              textAlign: TextAlign.center,
              style: const TextStyle(
                color: IosColors.secondaryLabel,
                fontSize: 15,
              ),
            ),
          )
        else if (snapshot != null && snapshot.profiles.isEmpty)
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: 28, vertical: 40),
            child: Text(
              s.watchProfilesEmpty,
              textAlign: TextAlign.center,
              style: const TextStyle(
                color: IosColors.secondaryLabel,
                fontSize: 15,
              ),
            ),
          )
        else if (snapshot != null)
          IosListSection(
            header: s.watchProfilesCountLabel,
            children: [
              for (final profile in snapshot.profiles)
                _buildProfileTile(
                  context,
                  s,
                  locale,
                  profile,
                  canRemove: canManage && snapshot.live && snapshot.canManage,
                ),
            ],
          ),
      ],
    );
  }

  Widget _buildProfileTile(
    BuildContext context,
    AppLocalizations s,
    Locale locale,
    WatchProvisioningProfile profile, {
    required bool canRemove,
  }) {
    final expText = _formatExpiration(locale, profile.expirationEpochMs);
    final subtitleParts = <String>[
      if (profile.teamName != null)
        profile.teamId != null
            ? '${profile.teamName} (${profile.teamId})'
            : profile.teamName!
      else if (profile.teamId != null)
        '${s.watchProfilesTeamLabel}: ${profile.teamId}',
      if (profile.appId != null) profile.appId!,
      '${s.watchProfilesUuidLabel}: ${profile.uuid}',
      if (expText != null) '${s.watchProfilesExpiresLabel}: $expText',
      if (profile.expired) s.watchProfilesExpiredBadge,
      if (profile.provisionsAllDevices) s.watchProfilesEnterpriseBadge,
    ];
    final isRemovingThis = _removingUuid == profile.uuid;
    return IosListTile(
      key: ValueKey('watch_profile_${profile.uuid}'),
      icon: CupertinoIcons.doc_checkmark_fill,
      iconBackgroundColor: profile.expired
          ? IosColors.systemRed
          : profile.provisionsAllDevices
          ? IosColors.systemBlue
          : IosColors.systemIndigo,
      title: profile.name,
      subtitle: subtitleParts.join('\n'),
      showChevron: false,
      trailing: isRemovingThis
          ? const CupertinoActivityIndicator(radius: 9)
          : canRemove
          ? CupertinoButton(
              key: ValueKey('watch_profile_remove_${profile.uuid}'),
              padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
              minimumSize: const Size(56, 44),
              color: IosColors.systemRed.withValues(alpha: 0.16),
              borderRadius: BorderRadius.circular(14),
              onPressed: () => _confirmAndRemove(profile),
              child: Text(
                s.watchProfilesRemoveButton,
                style: const TextStyle(
                  color: IosColors.systemRed,
                  fontSize: 13.5,
                  fontWeight: FontWeight.w600,
                ),
              ),
            )
          : null,
    );
  }
}
