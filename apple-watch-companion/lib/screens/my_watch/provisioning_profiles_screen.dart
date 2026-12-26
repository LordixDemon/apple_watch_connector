import 'dart:async';
import 'package:flutter/cupertino.dart';
import 'package:intl/intl.dart';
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

typedef _ProfilesSlice = ({
  WatchProfilesSnapshot? snapshot,
  bool loading,
  WatchProfilesMetadata metadata,
});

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
  StreamSubscription<Map<String, dynamic>>? _opSub;
  WatchConnectionProvider? _connectionProvider;
  bool _wasConnected = false;
  String _sessionPairId = '';
  String? _sessionEpoch;
  bool _refreshing = false;
  bool _picking = false;
  bool _installing = false;
  bool _confirmingRemoval = false;
  String? _removingUuid;
  String? _pendingRequestId;
  bool _pendingSilent = false;
  String? _statusMessage;
  bool _statusIsError = false;

  bool get _isBusy =>
      _refreshing ||
      _picking ||
      _installing ||
      _confirmingRemoval ||
      _removingUuid != null;

  bool get _hasVisiblePending =>
      _pendingRequestId != null && !_pendingSilent;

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
    _connectionProvider!.addListener(_handleConnectionChanged);
    _opSub = provider.operationStatusStream.listen(_handleOperationStatus);
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!mounted) return;
      unawaited(_initialLoad());
    });
  }

  void _handleConnectionChanged() {
    if (!mounted) return;
    final state = _connectionProvider?.state;
    final connected = state?.connected ?? false;
    final pairId = state?.pairId ?? '';
    final epoch = state?.watchProfiles.epoch ?? _connectionProvider?.sessionEpoch;
    final dropped = _wasConnected && !connected;
    final pairChanged =
        _sessionPairId.isNotEmpty && pairId != _sessionPairId;
    final epochChanged = _sessionEpoch != null && epoch != _sessionEpoch;
    _wasConnected = connected;
    _sessionPairId = pairId;
    _sessionEpoch = epoch;
    if (!connected || dropped || pairChanged || epochChanged) {
      final hadState =
          _refreshing ||
          _installing ||
          _removingUuid != null ||
          _pendingRequestId != null ||
          _statusMessage != null ||
          _statusIsError;
      if (hadState) {
        setState(() {
          _refreshing = false;
          _installing = false;
          _removingUuid = null;
          _pendingRequestId = null;
          _pendingSilent = false;
          _statusMessage = null;
          _statusIsError = false;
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

  void _handleOperationStatus(Map<String, dynamic> event) {
    if (!mounted) return;
    final reqId = event['requestId'];
    final status = event['status'];
    if (reqId is! String || status is! String) return;
    if (_pendingRequestId == null || reqId != _pendingRequestId) return;
    final s = Strings.of(context);
    final silent = _pendingSilent;

    switch (status) {
      case 'HAL_ACCEPTED':
      case 'IDS_QUEUED':
      case 'APP_ACK_RECEIVED':
        if (!silent) {
          setState(() {
            _statusMessage = s.watchProfilesStatusQueued;
            _statusIsError = false;
          });
        }
      case 'APP_RESPONSE_RECEIVED':
        setState(() {
          _pendingRequestId = null;
          _pendingSilent = false;
          _refreshing = false;
          _installing = false;
          _removingUuid = null;
          if (!silent) {
            _statusMessage = s.watchProfilesStatusConfirmed;
            _statusIsError = false;
          }
        });
        unawaited(context.read<WatchProvider>().getWatchProfiles(force: true));
      case 'REJECTED':
        setState(() {
          _pendingRequestId = null;
          _pendingSilent = false;
          _refreshing = false;
          _installing = false;
          _removingUuid = null;
          if (!silent) {
            _statusMessage = s.watchProfilesStatusRejected;
            _statusIsError = true;
          }
        });
      case 'FAILED':
      case 'EXPIRED':
      case 'UNKNOWN':
        setState(() {
          _pendingRequestId = null;
          _pendingSilent = false;
          _refreshing = false;
          _installing = false;
          _removingUuid = null;
          if (!silent) {
            _statusMessage = s.watchProfilesStatusFailed;
            _statusIsError = true;
          }
        });
    }
  }

  Future<void> _triggerRefresh({bool silent = false}) async {
    if (_isBusy) return;
    final provider = context.read<WatchProvider>();
    final s = Strings.of(context);
    setState(() {
      _refreshing = true;
      _pendingRequestId = null;
      _pendingSilent = silent;
      if (!silent) {
        _statusMessage = null;
        _statusIsError = false;
      }
    });
    final receipt = await provider.refreshWatchProfiles();
    if (!mounted) return;
    if (!context.read<WatchConnectionProvider>().state.connected) {
      setState(() {
        _refreshing = false;
        _pendingRequestId = null;
        _pendingSilent = false;
      });
      return;
    }
    if (receipt.status == 'QUEUED' && receipt.requestId != null) {
      setState(() {
        _pendingRequestId = receipt.requestId;
        if (!silent) {
          _statusMessage = s.watchProfilesStatusQueued;
          _statusIsError = false;
        }
      });
      return;
    }
    setState(() {
      _refreshing = false;
      _pendingRequestId = null;
      _pendingSilent = false;
      if (!silent) {
        _statusIsError = true;
        _statusMessage = receipt.status == 'REJECTED'
            ? s.watchProfilesStatusRejected
            : s.watchProfilesStatusUnavailable;
      }
    });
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
          setState(() {
            _statusIsError = true;
            _statusMessage = e.message.contains('128 KiB')
                ? s.watchProfilesFileTooLarge
                : s.watchProfilesStatusRejected;
          });
        }
        return;
      } catch (_) {
        if (mounted) {
          setState(() {
            _statusIsError = true;
            _statusMessage = s.watchProfilesStatusFailed;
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
      setState(() {
        _installing = true;
        _pendingRequestId = null;
        _pendingSilent = false;
        _statusMessage = s.watchProfilesStatusQueued;
        _statusIsError = false;
      });
      final receipt = await provider.installWatchProfile(
        picked.bytes,
        picked.sha256,
      );
      if (!mounted) return;
      if (!context.read<WatchConnectionProvider>().state.connected) {
        setState(() {
          _installing = false;
          _pendingRequestId = null;
        });
        return;
      }
      if (receipt.status == 'QUEUED' && receipt.requestId != null) {
        setState(() {
          _pendingRequestId = receipt.requestId;
          _statusMessage = s.watchProfilesStatusQueued;
          _statusIsError = false;
        });
        return;
      }
      setState(() {
        _installing = false;
        _pendingRequestId = null;
        _statusIsError = true;
        _statusMessage = receipt.status == 'REJECTED'
            ? s.watchProfilesStatusRejected
            : s.watchProfilesStatusUnavailable;
      });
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
    bool? confirmed;
    try {
      confirmed = await showCupertinoDialog<bool>(
        context: context,
        builder: (dialogContext) => CupertinoAlertDialog(
          title: Text(s.watchProfilesRemoveTitle),
          content: Text(s.watchProfilesRemoveMessage(profile.name)),
          actions: [
            CupertinoDialogAction(
              onPressed: () => Navigator.of(dialogContext).pop(false),
              child: Text(s.cancel),
            ),
            CupertinoDialogAction(
              isDestructiveAction: true,
              onPressed: () => Navigator.of(dialogContext).pop(true),
              child: Text(s.watchProfilesRemoveButton),
            ),
          ],
        ),
      );
    } finally {
      if (mounted) {
        setState(() => _confirmingRemoval = false);
      } else {
        _confirmingRemoval = false;
      }
    }
    if (!mounted || confirmed != true) return;
    final connected = context.read<WatchConnectionProvider>().state.connected;
    if (!connected ||
        _isBusy ||
        _sessionPairId != startPair ||
        _sessionEpoch != startEpoch) {
      return;
    }
    final provider = context.read<WatchProvider>();
    setState(() {
      _removingUuid = profile.uuid;
      _pendingRequestId = null;
      _pendingSilent = false;
      _statusMessage = s.watchProfilesStatusQueued;
      _statusIsError = false;
    });
    final receipt = await provider.removeWatchProfile(profile.uuid);
    if (!mounted) return;
    if (!context.read<WatchConnectionProvider>().state.connected) {
      setState(() {
        _removingUuid = null;
        _pendingRequestId = null;
      });
      return;
    }
    if (receipt.status == 'QUEUED' && receipt.requestId != null) {
      setState(() {
        _pendingRequestId = receipt.requestId;
        _statusMessage = s.watchProfilesStatusQueued;
        _statusIsError = false;
      });
      return;
    }
    setState(() {
      _removingUuid = null;
      _pendingRequestId = null;
      _statusIsError = true;
      _statusMessage = receipt.status == 'REJECTED'
          ? s.watchProfilesStatusRejected
          : s.watchProfilesStatusUnavailable;
    });
  }

  @override
  void dispose() {
    _connectionProvider?.removeListener(_handleConnectionChanged);
    unawaited(_opSub?.cancel());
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

  Widget _buildBanner({
    required IconData icon,
    required Color tint,
    required String text,
    Widget? leading,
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
            leading ?? Icon(icon, size: 18, color: tint),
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

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final locale = Localizations.localeOf(context);
    final connection = context
        .select<WatchConnectionProvider, WatchConnectionState>((c) => c.state);
    final slice = context.select<WatchProvider, _ProfilesSlice>(
      (p) => (
        snapshot: p.watchProfilesSnapshot,
        loading: p.watchProfilesLoading,
        metadata: p.watchProfilesMetadata,
      ),
    );

    final connected = connection.connected;
    final snapshot = slice.snapshot;
    final busy = _isBusy;
    final canManage =
        connected &&
        connection.features.appInstaller &&
        !busy &&
        (snapshot == null || snapshot.canManage);
    final canRefresh = connected && connection.features.appInstaller && !busy;
    final bottomClearance = LiquidGlassChromeScope.bottomClearanceOf(context);

    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(
        title: s.watchProfilesTitle,
        previousPageTitle: widget.previousPageTitle ?? s.installedAppsTitle,
        trailing: _refreshing || slice.loading
            ? const CupertinoActivityIndicator()
            : CupertinoButton(
                key: const ValueKey('watch_profiles_refresh_button'),
                padding: EdgeInsets.zero,
                onPressed: canRefresh ? () => _triggerRefresh() : null,
                child: Icon(
                  CupertinoIcons.refresh,
                  color: canRefresh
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
              leading: _hasVisiblePending
                  ? const CupertinoActivityIndicator(radius: 8)
                  : null,
            ),
          if (!connected && snapshot != null)
            _buildBanner(
              icon: CupertinoIcons.wifi_slash,
              tint: IosColors.systemOrange,
              text: s.watchProfilesOfflineBanner,
            ),
          if (snapshot?.lastError != null && _statusMessage == null)
            _buildBanner(
              icon: CupertinoIcons.exclamationmark_triangle_fill,
              tint: IosColors.systemRed,
              text: s.watchProfilesErrorDetail(
                _localizedErrorAction(s, snapshot!.lastError!.action),
                snapshot.lastError!.misErrorCode != null
                    ? s.watchProfilesErrorCodeWithMis(
                        snapshot.lastError!.code,
                        '${snapshot.lastError!.misErrorCode}',
                      )
                    : snapshot.lastError!.code,
              ),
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
      ),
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
              padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 6),
              minimumSize: const Size(56, 28),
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
