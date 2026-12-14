import 'dart:async';
import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../providers/watch_connection_provider.dart';
import '../../providers/watch_provider.dart';
import '../../services/native_face_options.dart';
import '../../services/optical/optical_reader.dart';
import '../../theme/companion_spacing.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/bluetooth_adapter_section.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_nav_bar.dart';
import '../../widgets/liquid_glass/ios26_controls.dart';
import '../../widgets/watch_connection_card.dart';
import '../../widgets/watch_setup_panel.dart';
import '../face_gallery/native_face_preview.dart';
import '../my_watch/about_device_screen.dart';
import 'optical_pairing_lab_screen.dart';
import 'watch_diagnostics_screen.dart';
import 'widgets/connection_action_section.dart';
import 'widgets/connection_dialogs.dart';
import 'widgets/saved_watch_section.dart';

class WatchConnectionScreen extends StatelessWidget {
  const WatchConnectionScreen({super.key});

  Future<void> _scan(BuildContext context) async {
    if (!context.read<WatchConnectionProvider>().platform.opticalPairing) {
      return;
    }
    final candidate = await Navigator.of(context, rootNavigator: true)
        .push<OpticalCandidate>(
          CupertinoPageRoute(
            builder: (_) => const OpticalPairingCameraScreen(recognize: true),
          ),
        );
    if (candidate == null) return;
    if (!context.mounted) {
      try {
        await OpticalReader.discard(candidate.token);
      } catch (_) {}
      return;
    }
    final connection = context.read<WatchConnectionProvider>();
    final previousPair = connection.state.hasPair
        ? connection.state.pairId
        : null;
    final replace = connection.state.hasPair;
    try {
      final accepted = await showOpticalRecognitionDialog(
        context,
        advertisedName: candidate.advertisedName,
        replaceExistingPair: replace,
      );
      if (accepted != true || !context.mounted) return;
      await connection.pairOptically(
        candidate.token,
        previousPair: previousPair,
      );
    } finally {
      try {
        await OpticalReader.discard(candidate.token);
      } catch (_) {}
    }
  }

  Future<void> _confirm(
    BuildContext context,
    WatchConnectionProvider connection,
  ) async {
    final pairId = connection.state.pairId;
    final confirmed = await showConfirmWatchFaceDialog(
      context,
      setupRunning: connection.state.setupRunning,
    );
    if (confirmed == true) await connection.confirmSetup(pairId);
  }

  Future<void> _resumeSync(
    BuildContext context,
    WatchConnectionProvider connection,
  ) async {
    final pairId = connection.state.pairId;
    final resume = await showResumeWatchSyncDialog(context);
    if (resume == true) await connection.resumeSetup(pairId);
  }

  Future<void> _confirmUnpair(
    BuildContext context,
    WatchConnectionProvider connection,
  ) async {
    final confirmed = await showForgetSavedWatchDialog(context);
    if (confirmed != true || !context.mounted) return;
    final status = await connection.unpair();
    if (status == 'APPLIED' && context.mounted) {
      try {
        await context.read<WatchProvider>().clearLocalPairing();
      } on ProviderNotFoundException {
        // Standalone connection-screen tests may omit WatchProvider.
      }
    }
  }

  Future<void> _syncWifi(
    BuildContext context,
    WatchConnectionProvider connection,
  ) async {
    final state = connection.state;
    final canSendNow = state.connected && state.operationalEligible;
    final choice = await showWifiCredentialsDialog(
      context,
      initialSsid: state.savedWifiSsid,
      initialSecurity: state.wifiSavedSecurity,
      initialHidden: state.wifiSavedHidden,
      canSendNow: canSendNow,
      hasSaved: state.savedWifiSsid.isNotEmpty,
    );
    if (choice == null || !context.mounted) return;
    final status = switch (choice) {
      WifiCredentialsSaveAndSend(
        :final ssid,
        :final password,
        :final security,
        :final hidden,
      ) =>
        canSendNow
            ? await connection.syncWifi(
                ssid: ssid,
                password: password,
                security: security,
                hidden: hidden,
              )
            : await connection.saveWifiCredentials(
                ssid: ssid,
                password: password,
                security: security,
                hidden: hidden,
              ),
      WifiCredentialsSendExisting() => await connection.syncWifi(),
      WifiCredentialsClear() => await connection.clearWifiCredentials(),
    };
    if (context.mounted) {
      await showWifiSyncReceiptDialog(context, status: status);
    }
  }

  Future<String> _pingWatch(
    BuildContext context,
    WatchConnectionProvider connection,
  ) async {
    try {
      return await context.read<WatchProvider>().pingWatch();
    } on ProviderNotFoundException {
      return connection.pingWatch();
    }
  }

  ({
    Widget? preview,
    int? batteryLevel,
    bool? isCharging,
    bool hasWatchProvider,
  })
  _optionalWatchVisuals(BuildContext context) {
    try {
      final slice = context
          .select<
            WatchProvider,
            ({
              int? batteryLevel,
              bool? isCharging,
              String? selectedId,
              Object? selectedFace,
            })
          >((p) {
            final selectedId = p.faceCollection.selected;
            return (
              batteryLevel: p.device.telemetry.batteryLevel,
              isCharging: p.device.telemetry.isCharging,
              selectedId: selectedId,
              selectedFace: selectedId == null
                  ? null
                  : p.faceCollection.face(selectedId),
            );
          });
      Widget? preview;
      if (slice.selectedId != null) {
        final selectedFace = context.read<WatchProvider>().faceCollection.face(
          slice.selectedId!,
        );
        final profile = selectedFace == null
            ? null
            : NativeFaceOptions.profile(selectedFace);
        if (selectedFace != null && profile != null) {
          preview = NativeFacePreview(
            template: profile,
            width: 40,
            configuration: selectedFace.configuration,
            fallbackToDefault: false,
          );
        }
      }
      return (
        preview: preview,
        batteryLevel: slice.batteryLevel,
        isCharging: slice.isCharging,
        hasWatchProvider: true,
      );
    } on ProviderNotFoundException {
      return (
        preview: null,
        batteryLevel: null,
        isCharging: null,
        hasWatchProvider: false,
      );
    }
  }

  @override
  Widget build(BuildContext context) {
    final connSlice = context
        .select<
          WatchConnectionProvider,
          ({
            Object state,
            bool sending,
            String? receipt,
            bool includeLegacyStrategies,
          })
        >(
          (c) => (
            state: c.state,
            sending: c.sending,
            receipt: c.receipt,
            includeLegacyStrategies: c.includeLegacyStrategies,
          ),
        );
    final connection = context.read<WatchConnectionProvider>();
    final state = connection.state;
    final s = Strings.of(context);
    final enabled = state.bridgeAvailable && !connSlice.sending;
    final visuals = _optionalWatchVisuals(context);

    final showSetupPanel =
        !state.operationalEligible &&
        (state.setupRunning ||
            state.pinRequired ||
            state.challengeId != null ||
            state.setupPhase == 'FAILED' ||
            state.setupPhase == 'STOPPED' ||
            state.bluetoothLink ||
            state.needsWatchConfirmation);

    final showLegacyToggle =
        state.bridgeAvailable &&
        !state.hasPair &&
        !state.connected &&
        !state.bluetoothLink &&
        !state.setupRunning &&
        !state.pinRequired &&
        state.challengeId == null &&
        (state.discoveryAvailable || state.pairingAvailable);

    final canOpticalPair =
        enabled && !state.busy && !state.connected && state.bluetoothPermission;
    final canSyncWifi = enabled && state.wifiAvailable;

    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(title: s.allWatches),
      child: SafeArea(
        bottom: false,
        child: CustomScrollView(
          physics: const BouncingScrollPhysics(
            parent: AlwaysScrollableScrollPhysics(),
          ),
          slivers: [
            SliverToBoxAdapter(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  const SizedBox(height: 12),
                  BluetoothAdapterSection(connection: connection),
                  Padding(
                    padding: const EdgeInsets.symmetric(
                      horizontal: CompanionSpacing.pageInset,
                    ),
                    child: WatchConnectionCard(
                      state: state,
                      showSelectedCheckmark: state.hasPair,
                      onInfoTap: state.hasPair && visuals.hasWatchProvider
                          ? () => Navigator.of(context).push(
                              CupertinoPageRoute(
                                builder: (_) => const AboutDeviceScreen(),
                              ),
                            )
                          : null,
                      activeFacePreview: visuals.preview,
                      batteryLevel: visuals.batteryLevel,
                      isCharging: visuals.isCharging,
                    ),
                  ),
                  const SizedBox(height: 10),
                  ConnectionStatusNotices(
                    connection: connection,
                    enabled: enabled,
                  ),
                  if (showSetupPanel) ...[
                    const SizedBox(height: 16),
                    Padding(
                      padding: const EdgeInsets.symmetric(
                        horizontal: CompanionSpacing.pageInset,
                      ),
                      child: WatchSetupPanel(connection: connection),
                    ),
                  ],
                  const SizedBox(height: 16),
                  ConnectionPrimaryActionSection(
                    connection: connection,
                    enabled: enabled,
                    onConfirmSetup: () => _confirm(context, connection),
                    onResumeSync: () => _resumeSync(context, connection),
                  ),
                  if (showLegacyToggle)
                    IosListSection(
                      children: [
                        IosListTile(
                          title: s.includeLegacyWatches,
                          subtitle: s.includeLegacyWatchesSubtitle,
                          showChevron: false,
                          trailing: Ios26Switch(
                            key: const ValueKey(
                              'include-legacy-strategies-switch',
                            ),
                            value: connection.includeLegacyStrategies,
                            onChanged: enabled
                                ? connection.setIncludeLegacyStrategies
                                : null,
                          ),
                        ),
                      ],
                    ),
                  IosListSection(
                    children: [
                      if (state.hasPair)
                        PingWatchListTile(
                          enabled: enabled,
                          connected: state.connected,
                          onPing: () => _pingWatch(context, connection),
                        ),
                      if (connection.platform.opticalPairing)
                        IosListTile(
                          icon: CupertinoIcons.camera_fill,
                          iconBackgroundColor: IosColors.systemOrange,
                          title: s.opticalPairWithCamera,
                          enabled: canOpticalPair,
                          onTap: canOpticalPair ? () => _scan(context) : null,
                        ),
                      if (state.wifiAvailable)
                        IosListTile(
                          icon: CupertinoIcons.wifi,
                          iconBackgroundColor: IosColors.systemBlue,
                          title: s.syncCurrentWifi,
                          subtitle: state.savedWifiSsid.isNotEmpty
                              ? s.wifiSavedSubtitle(state.savedWifiSsid)
                              : null,
                          enabled: canSyncWifi,
                          onTap: canSyncWifi
                              ? () => _syncWifi(context, connection)
                              : null,
                        ),
                      IosListTile(
                        icon: CupertinoIcons.waveform_path_ecg,
                        iconBackgroundColor: IosColors.systemGray,
                        title: s.watchDiagnostics,
                        onTap: () => Navigator.of(context).push(
                          CupertinoPageRoute(
                            builder: (_) => const WatchDiagnosticsScreen(),
                          ),
                        ),
                      ),
                    ],
                  ),
                  SavedWatchSection(
                    state: state,
                    enabled: enabled,
                    onForgetWatch: () => _confirmUnpair(context, connection),
                  ),
                ],
              ),
            ),
            const SliverSafeArea(
              top: false,
              sliver: SliverToBoxAdapter(child: SizedBox(height: 36)),
            ),
          ],
        ),
      ),
    );
  }
}

/// Action tile that rings the connected Apple Watch with a 3-second local
/// cooldown after a `QUEUED` receipt and clears inline status on disconnect.
class PingWatchListTile extends StatefulWidget {
  final bool enabled;
  final bool connected;
  final Future<String> Function() onPing;

  const PingWatchListTile({
    super.key,
    required this.enabled,
    required this.connected,
    required this.onPing,
  });

  @override
  State<PingWatchListTile> createState() => _PingWatchListTileState();
}

class _PingWatchListTileState extends State<PingWatchListTile> {
  Timer? _cooldownTimer;
  bool _sending = false;
  bool _cooldownActive = false;
  String? _receipt;
  bool _receiptSuccess = false;

  @override
  void didUpdateWidget(covariant PingWatchListTile oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (!widget.connected && oldWidget.connected) {
      _cooldownTimer?.cancel();
      _cooldownTimer = null;
      _cooldownActive = false;
      _receipt = null;
      _receiptSuccess = false;
    }
  }

  @override
  void dispose() {
    _cooldownTimer?.cancel();
    super.dispose();
  }

  Future<void> _handleTap() async {
    if (_sending || _cooldownActive || !widget.enabled || !widget.connected) {
      return;
    }
    setState(() {
      _sending = true;
      _receipt = null;
      _receiptSuccess = false;
    });
    String status;
    try {
      status = await widget.onPing();
    } catch (_) {
      status = 'UNAVAILABLE';
    }
    if (!mounted) return;
    if (!widget.connected) {
      setState(() {
        _sending = false;
        _cooldownActive = false;
        _receipt = null;
        _receiptSuccess = false;
      });
      return;
    }
    final queued = status == 'QUEUED';
    _cooldownTimer?.cancel();
    if (queued) {
      _cooldownTimer = Timer(const Duration(seconds: 3), () {
        if (!mounted) return;
        setState(() => _cooldownActive = false);
      });
    }
    setState(() {
      _sending = false;
      _cooldownActive = queued;
      _receiptSuccess = queued;
      _receipt = queued
          ? Strings.of(context).pingWatchQueued
          : Strings.of(context).pingWatchFailed;
    });
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final canTap =
        widget.enabled && widget.connected && !_sending && !_cooldownActive;
    return IosListTile(
      key: const ValueKey('ping-watch-tile'),
      icon: CupertinoIcons.bell_fill,
      iconBackgroundColor: IosColors.systemGreen,
      title: s.pingWatchTitle,
      subtitle: _receipt,
      subtitleColor: _receipt == null
          ? null
          : (_receiptSuccess ? IosColors.systemGreen : IosColors.systemRed),
      trailing: _sending ? const CupertinoActivityIndicator() : null,
      showChevron: false,
      enabled: canTap,
      onTap: canTap ? _handleTap : null,
    );
  }
}
