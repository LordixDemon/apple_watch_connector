import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../providers/watch_provider.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_nav_bar.dart';
import '../../widgets/liquid_glass/ios26_controls.dart';
import '../../widgets/liquid_glass/liquid_glass_tab_bar.dart';

class HealthSharingScreen extends StatefulWidget {
  const HealthSharingScreen({super.key});

  @override
  State<HealthSharingScreen> createState() => _HealthSharingScreenState();
}

class _HealthSharingScreenState extends State<HealthSharingScreen> {
  bool _busy = false;
  String? _message;

  Future<void> _perform(Future<bool> Function(WatchProvider) command) async {
    if (_busy) return;
    final provider = context.read<WatchProvider>();
    final error = Strings.of(context).healthSharingUnavailable;
    setState(() {
      _busy = true;
      _message = null;
    });
    final success = await command(provider);
    if (!mounted) return;
    setState(() {
      _busy = false;
      if (!success) _message = error;
    });
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final state = context.select((WatchProvider p) => p.healthSharing);
    final connected = context.select((WatchProvider p) => p.device.isConnected);
    final exportStatus = switch (state.connectStatus) {
      'PERMISSION_REQUIRED' => s.healthConnectPermissionRequired,
      'SYNCING' => s.healthConnectSharing,
      'RETRY_NEEDED' => s.healthConnectRetry,
      'UP_TO_DATE' => s.healthConnectUpToDate,
      _ => null,
    };
    final hasPermissionCounts = state.totalPermissions > 0;
    final permissionProgress = hasPermissionCounts
        ? '${state.grantedPermissions} / ${state.totalPermissions}'
        : null;
    final historyStatus = switch (state.historyStatus) {
      'PENDING' => s.healthHistoryPending,
      'COMPLETE' => s.healthHistoryComplete,
      _ => null,
    };

    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(
        title: s.healthSharingSettings,
        previousPageTitle: s.activityHealth,
      ),
      child: ListView(
        padding: EdgeInsets.only(
          top: MediaQuery.paddingOf(context).top + 66,
          bottom: LiquidGlassChromeScope.bottomClearanceOf(context),
        ),
        children: [
          if (state.connectAvailable)
            IosListSection(
              footer: s.healthConnectDescription,
              children: [
                IosListTile(
                  title: s.healthConnectTitle,
                  subtitle: exportStatus,
                  trailing: Ios26Switch(
                    value: state.connectEnabled,
                    onChanged: _busy
                        ? null
                        : (value) => _perform((provider) async {
                            if (!await provider.setHealthConnectExport(value)) {
                              return false;
                            }
                            if (value && state.needsPermissions) {
                              return provider.requestHealthConnectPermissions();
                            }
                            return true;
                          }),
                  ),
                  showChevron: false,
                ),
                if (state.connectEnabled &&
                    (state.needsPermissions || hasPermissionCounts))
                  IosListTile(
                    title: s.healthConnectPermissions,
                    subtitle:
                        state.needsPermissions && state.grantedPermissions > 0
                        ? s.healthConnectNewPermissionsHint
                        : null,
                    trailingText: permissionProgress,
                    onTap: _busy
                        ? null
                        : () => _perform(
                            (provider) =>
                                provider.requestHealthConnectPermissions(),
                          ),
                  ),
                if (state.connectStatus == 'RETRY_NEEDED')
                  IosListTile(
                    title: s.healthConnectRetryAction,
                    onTap: _busy
                        ? null
                        : () => _perform(
                            (provider) async =>
                                await provider.retryHealthConnectExport() ==
                                'QUEUED',
                          ),
                  ),
              ],
            ),
          if (state.historyStatus != null)
            IosListSection(
              footer: s.healthHistoryDescription,
              children: [
                IosListTile(
                  title: s.healthHistoryBackfill,
                  subtitle: historyStatus,
                  enabled: connected,
                  onTap: _busy || !connected
                      ? null
                      : () => _perform(
                          (provider) async =>
                              await provider.backfillHealthHistory() ==
                              'QUEUED',
                        ),
                ),
              ],
            ),
          if (_message != null)
            Padding(
              padding: const EdgeInsets.symmetric(horizontal: 36, vertical: 8),
              child: Text(
                _message!,
                style: const TextStyle(color: IosColors.systemRed),
              ),
            ),
        ],
      ),
    );
  }
}
