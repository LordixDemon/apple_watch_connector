import 'package:flutter/cupertino.dart';
import '../../../l10n/strings.dart';
import '../../../models/watch_connection_state.dart';
import '../../../providers/watch_connection_provider.dart';
import '../../../theme/ios_colors.dart';
import '../../../widgets/ios_filled_button.dart';

/// Status hints, backend error text, and Bluetooth permission call-to-action.
class ConnectionStatusNotices extends StatelessWidget {
  final WatchConnectionProvider connection;
  final bool enabled;

  const ConnectionStatusNotices({
    super.key,
    required this.connection,
    required this.enabled,
  });

  @override
  Widget build(BuildContext context) {
    final state = connection.state;
    final s = Strings.of(context);
    final statusHint = !state.bridgeAvailable
        ? (connection.platform.codeOnlyPairing
              ? s.desktopCoreUnavailable
              : s.bridgeUnavailableHint)
        : !state.identityKnown
        ? s.identityReadError
        : !state.hasPair
        ? s.noPairedWatchHint
        : state.needsWatchConfirmation
        ? s.watchActivatedHint
        : !state.operationalEligible
        ? s.pendingWatchSetup
        : s.oneWatchBackend;

    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Padding(
          padding: const EdgeInsets.symmetric(horizontal: 20),
          child: Text(
            statusHint,
            style: const TextStyle(
              fontSize: 13,
              color: IosColors.secondaryLabel,
              height: 1.4,
              letterSpacing: -0.08,
            ),
          ),
        ),
        if (connection.platform.codeOnlyPairing && state.pairingAvailable)
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 10),
            child: Text(
              s.pairingCodeOnlyHint,
              style: const TextStyle(
                fontSize: 13,
                color: IosColors.secondaryLabel,
                height: 1.38,
              ),
            ),
          ),
        if (state.backendError.isNotEmpty)
          Padding(
            padding: const EdgeInsets.fromLTRB(16, 10, 16, 4),
            child: Container(
              padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 11),
              decoration: BoxDecoration(
                color: IosColors.systemRed.withValues(alpha: 0.14),
                borderRadius: BorderRadius.circular(12),
                border: Border.all(
                  color: IosColors.systemRed.withValues(alpha: 0.3),
                  width: 0.5,
                ),
              ),
              child: Text(
                state.backendError,
                style: const TextStyle(
                  fontSize: 13,
                  color: IosColors.systemRed,
                  height: 1.35,
                ),
              ),
            ),
          ),
        if (state.bridgeAvailable &&
            !state.pairingAvailable &&
            state.backendError.isEmpty)
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 10),
            child: Text(
              s.watchPairingUnavailable,
              style: const TextStyle(
                fontSize: 13,
                color: IosColors.secondaryLabel,
                height: 1.38,
              ),
            ),
          ),
        if (state.bridgeAvailable &&
            !state.bluetoothPermission &&
            !connection.platform.codeOnlyPairing)
          Padding(
            padding: const EdgeInsets.fromLTRB(16, 12, 16, 4),
            child: IosFilledButton(
              borderRadius: BorderRadius.circular(14),
              padding: const EdgeInsets.symmetric(vertical: 15, horizontal: 20),
              onPressed: enabled
                  ? () => connection.command('requestConnectionPermissions')
                  : null,
              child: Text(
                s.connectionPermissions,
                style: const TextStyle(
                  fontSize: 17,
                  fontWeight: FontWeight.w600,
                  letterSpacing: -0.41,
                ),
              ),
            ),
          ),
      ],
    );
  }
}

/// Primary Watch pairing / connection / setup confirmation CTA plus receipt feedback.
class ConnectionPrimaryActionSection extends StatelessWidget {
  final WatchConnectionProvider connection;
  final bool enabled;
  final VoidCallback onConfirmSetup;
  final VoidCallback onResumeSync;

  const ConnectionPrimaryActionSection({
    super.key,
    required this.connection,
    required this.enabled,
    required this.onConfirmSetup,
    required this.onResumeSync,
  });

  static String receiptMessage(String receipt, AppLocalizations s) =>
      switch (receipt) {
        'APPLIED' => s.bluetoothAdapterSaved,
        'QUEUED' => s.connectionRequestAccepted,
        'OPENED' || 'PERMISSION_REQUIRED' => s.connectionPermissionRequired,
        'BUSY' => s.connectionBusy,
        'WATCH_PROTOCOL_UNAVAILABLE' => s.watchPairingUnavailable,
        _ => s.connectionRequestRejected,
      };

  static const _primaryLabelStyle = TextStyle(
    fontSize: 17,
    fontWeight: FontWeight.w600,
    letterSpacing: -0.41,
  );

  bool _canStop(WatchConnectionState state) =>
      enabled && state.status != 'STOPPING' && state.setupPhase != 'STOPPING';

  Widget _filledCta({required VoidCallback? onPressed, required String label}) {
    return IosFilledButton(
      borderRadius: BorderRadius.circular(14),
      padding: const EdgeInsets.symmetric(vertical: 15, horizontal: 20),
      onPressed: onPressed,
      child: Text(label, style: _primaryLabelStyle),
    );
  }

  @override
  Widget build(BuildContext context) {
    final state = connection.state;
    final receipt = connection.receipt;
    final s = Strings.of(context);

    return Padding(
      padding: const EdgeInsets.symmetric(horizontal: 16),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          if (state.needsWatchConfirmation) ...[
            _filledCta(
              onPressed: enabled && state.canConfirmSetup
                  ? onConfirmSetup
                  : null,
              label: s.finishWatchSetup,
            ),
            const SizedBox(height: 8),
            Padding(
              padding: const EdgeInsets.symmetric(horizontal: 4),
              child: Text(
                s.confirmWatchFaceHint,
                style: const TextStyle(
                  color: IosColors.secondaryLabel,
                  fontSize: 13,
                  height: 1.35,
                ),
                textAlign: TextAlign.center,
              ),
            ),
            if (state.connected || state.busy || state.bluetoothLink)
              CupertinoButton(
                onPressed: _canStop(state) ? connection.disconnect : null,
                child: Text(s.stopSetup),
              )
            else
              CupertinoButton(
                onPressed: enabled && state.canResumeSetup
                    ? onResumeSync
                    : null,
                child: Text(s.watchStillSettingUp),
              ),
          ] else if (state.connected || state.busy || state.bluetoothLink)
            _filledCta(
              onPressed: _canStop(state) ? connection.disconnect : null,
              label: state.setupRunning && !state.operationalEligible
                  ? s.stopSetup
                  : s.disconnectWatch,
            )
          else if (state.hasPair && state.operationalEligible)
            _filledCta(
              onPressed: enabled && state.canConnect && state.bluetoothReady
                  ? connection.connect
                  : null,
              label: s.connectWatch,
            )
          else if (state.hasPair)
            _filledCta(
              onPressed: enabled && state.canResumeSetup
                  ? () => connection.resumeSetup(state.pairId)
                  : null,
              label: s.resumeWatchSetup,
            )
          else if (state.discoveryAvailable && !state.hasPair)
            _filledCta(
              onPressed:
                  enabled &&
                      state.canDiscover &&
                      (connection.platform.codeOnlyPairing ||
                          state.bluetoothReady)
                  ? connection.discover
                  : null,
              label: s.findNearbyWatch,
            )
          else
            _filledCta(
              onPressed: enabled && state.canPair && state.bluetoothReady
                  ? connection.pair
                  : null,
              label: s.pairAppleWatch,
            ),
          if (receipt != null)
            Padding(
              padding: const EdgeInsets.only(top: 10),
              child: Text(
                receiptMessage(receipt, s),
                style: const TextStyle(
                  fontSize: 13,
                  color: IosColors.secondaryLabel,
                ),
                textAlign: TextAlign.center,
              ),
            ),
        ],
      ),
    );
  }
}
