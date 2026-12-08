import 'package:flutter/cupertino.dart';
import '../l10n/strings.dart';
import '../models/pairing_strategy.dart';
import '../models/watch_connection_state.dart';
import '../models/watch_model_catalog.dart';
import '../theme/companion_spacing.dart';
import '../theme/ios_colors.dart';
import 'apple_watch_case_frame.dart';
import 'setup_progress_label.dart';

/// Authentic iOS 26.2 Watch summary card (`26 pt` corner radius, specular rim,
/// miniature metallic Apple Watch hardware frame with live active face, model
/// hierarchy, live connection status, optional orange `✓` and `(i)` button).
class WatchConnectionCard extends StatefulWidget {
  final WatchConnectionState state;
  final bool showChevron;
  final bool showSelectedCheckmark;
  final VoidCallback? onInfoTap;
  final Widget? activeFacePreview;
  final int? batteryLevel;
  final bool? isCharging;
  final VoidCallback? onTap;

  const WatchConnectionCard({
    super.key,
    required this.state,
    this.showChevron = false,
    this.showSelectedCheckmark = false,
    this.onInfoTap,
    this.activeFacePreview,
    this.batteryLevel,
    this.isCharging,
    this.onTap,
  });

  static String statusText(
    WatchConnectionState state, [
    AppLocalizations? l10n,
  ]) {
    final s = l10n ?? Strings.current;
    if (!state.bridgeAvailable) return s.bridgeUnavailable;
    if (state.setupRunning && !state.operationalEligible) {
      return setupProgressLabel(state);
    }
    if (state.status == 'STOPPING') return s.connectionStopping;
    if (state.connected) return s.connected;
    if (state.bluetoothLink) return s.bluetoothLinkConnected;
    if (state.status == 'CONNECTING') return s.connectionConnecting;
    if (!state.identityKnown) return s.identityLoading;
    return state.hasPair ? s.disconnected : s.readyToConnect;
  }

  @override
  State<WatchConnectionCard> createState() => _WatchConnectionCardState();
}

class _WatchConnectionCardState extends State<WatchConnectionCard> {
  bool _pressed = false;

  void _setPressed(bool value) {
    if (_pressed == value) return;
    if (mounted) setState(() => _pressed = value);
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final state = widget.state;
    final rawProduct = state.productType.isNotEmpty
        ? state.productType
        : state.discoveredProductType;
    final finish = AppleWatchFinish.forProductType(rawProduct);
    final caseSize = WatchModelCatalog.caseSizeForProduct(rawProduct);
    final hardwareSubtitle = caseSize != '—'
        ? caseSize
        : (state.productType.isNotEmpty &&
                  !WatchModelCatalog.isKnownProduct(state.productType)
              ? state.productType
              : '');
    final showLegacyPill =
        state.pairingStrategy != null &&
        state.pairingStrategy! < 4 &&
        (state.hasPair ||
            state.setupRunning ||
            state.bluetoothLink ||
            state.connected);
    final validBattery =
        widget.batteryLevel != null &&
        widget.batteryLevel! >= 0 &&
        widget.batteryLevel! <= 100;

    final card = AnimatedContainer(
      duration: const Duration(milliseconds: 80),
      curve: Curves.easeOut,
      padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 16),
      decoration: BoxDecoration(
        color: widget.onTap != null && _pressed
            ? IosColors.cellHighlight
            : IosColors.secondaryGroupedBackground,
        borderRadius: BorderRadius.circular(CompanionSpacing.cardRadius),
        border: Border.all(color: IosColors.cardSpecularBorder, width: 0.5),
      ),
      child: Row(
        children: [
          if (widget.showSelectedCheckmark && state.hasPair) ...[
            const Icon(
              CupertinoIcons.check_mark,
              color: IosColors.systemOrange,
              size: 18,
            ),
            const SizedBox(width: 12),
          ],
          AppleWatchCaseFrame(
            screenWidth: 40,
            finish: finish,
            showBands: true,
            child:
                widget.activeFacePreview ??
                _PlaceholderWatchDial(
                  connected: state.connected,
                  ultra: finish == AppleWatchFinish.titaniumUltra,
                ),
          ),
          const SizedBox(width: 16),
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  state.hasPair || state.discoveredProductType.isNotEmpty
                      ? state.modelName
                      : s.noPairedWatch,
                  style: const TextStyle(
                    fontSize: 19,
                    fontWeight: FontWeight.w600,
                    letterSpacing: -0.42,
                    color: IosColors.label,
                  ),
                ),
                if (hardwareSubtitle.isNotEmpty)
                  Padding(
                    padding: const EdgeInsets.only(top: 2),
                    child: Text(
                      hardwareSubtitle,
                      style: const TextStyle(
                        color: IosColors.secondaryLabel,
                        fontSize: 13,
                        letterSpacing: -0.08,
                      ),
                    ),
                  ),
                if (showLegacyPill)
                  Padding(
                    padding: const EdgeInsets.only(top: 6),
                    child: Container(
                      padding: const EdgeInsets.symmetric(
                        horizontal: 8,
                        vertical: 2,
                      ),
                      decoration: BoxDecoration(
                        color: IosColors.systemOrange.withValues(alpha: 0.16),
                        borderRadius: BorderRadius.circular(10),
                      ),
                      child: Text(
                        s.legacyStrategyBadge(
                          PairingStrategyInfo.badgeFor(state.pairingStrategy!),
                        ),
                        style: const TextStyle(
                          fontSize: 11,
                          fontWeight: FontWeight.w600,
                          color: IosColors.systemOrange,
                        ),
                      ),
                    ),
                  ),
                const SizedBox(height: 6),
                Row(
                  children: [
                    if (state.setupWorking || !state.setupRunning && state.busy)
                      const CupertinoActivityIndicator(radius: 6)
                    else
                      Icon(
                        CupertinoIcons.circle_fill,
                        size: 8,
                        color: state.connected
                            ? IosColors.systemGreen
                            : IosColors.systemGray,
                      ),
                    const SizedBox(width: 6),
                    Expanded(
                      child: Text(
                        WatchConnectionCard.statusText(state, s),
                        style: TextStyle(
                          fontSize: 13,
                          fontWeight: FontWeight.w500,
                          letterSpacing: -0.08,
                          color: state.connected
                              ? IosColors.systemGreen
                              : IosColors.secondaryLabel,
                        ),
                      ),
                    ),
                    if (state.connected && validBattery) ...[
                      const SizedBox(width: 8),
                      _InlineBatteryPill(
                        level: widget.batteryLevel!,
                        charging: widget.isCharging == true,
                      ),
                    ],
                  ],
                ),
              ],
            ),
          ),
          if (widget.onInfoTap != null) ...[
            const SizedBox(width: 8),
            CupertinoButton(
              padding: EdgeInsets.zero,
              minimumSize: const Size(36, 36),
              onPressed: widget.onInfoTap,
              child: const Icon(
                CupertinoIcons.info_circle,
                color: IosColors.systemOrange,
                size: 24,
              ),
            ),
          ] else if (widget.showChevron) ...[
            const SizedBox(width: 8),
            const Icon(
              CupertinoIcons.chevron_forward,
              color: IosColors.systemGray2,
              size: 14,
            ),
          ],
        ],
      ),
    );

    if (widget.onTap == null) return card;

    return Semantics(
      button: true,
      child: GestureDetector(
        behavior: HitTestBehavior.opaque,
        onTapDown: (_) => _setPressed(true),
        onTapUp: (_) => _setPressed(false),
        onTapCancel: () => _setPressed(false),
        onTap: widget.onTap,
        child: card,
      ),
    );
  }
}

class _InlineBatteryPill extends StatelessWidget {
  final int level;
  final bool charging;

  const _InlineBatteryPill({required this.level, required this.charging});

  @override
  Widget build(BuildContext context) {
    final color = charging
        ? IosColors.systemGreen
        : level <= 20
        ? IosColors.systemRed
        : IosColors.systemGreen;
    final icon = charging
        ? CupertinoIcons.battery_charging
        : level >= 85
        ? CupertinoIcons.battery_100
        : level >= 45
        ? CupertinoIcons.battery_75_percent
        : CupertinoIcons.battery_25_percent;
    return Row(
      mainAxisSize: MainAxisSize.min,
      children: [
        Icon(icon, size: 15, color: color),
        const SizedBox(width: 3),
        Text(
          '$level%',
          style: const TextStyle(
            fontSize: 12,
            fontWeight: FontWeight.w500,
            color: IosColors.secondaryLabel,
            fontFeatures: [FontFeature.tabularFigures()],
          ),
        ),
      ],
    );
  }
}

class _PlaceholderWatchDial extends StatelessWidget {
  final bool connected;
  final bool ultra;

  const _PlaceholderWatchDial({required this.connected, required this.ultra});

  @override
  Widget build(BuildContext context) {
    return DecoratedBox(
      decoration: const BoxDecoration(
        gradient: LinearGradient(
          begin: Alignment.topCenter,
          end: Alignment.bottomCenter,
          colors: [Color(0xFF141418), Color(0xFF000000)],
        ),
      ),
      child: Center(
        child: Icon(
          CupertinoIcons.time_solid,
          size: 18,
          color: connected
              ? (ultra ? IosColors.ultraOrange : IosColors.systemOrange)
              : IosColors.systemGray2,
        ),
      ),
    );
  }
}
