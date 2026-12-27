import 'package:flutter/cupertino.dart';
import '../../l10n/strings.dart';
import '../../models/watch_wallet.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_list_tile.dart';
import 'watch_app_ui_helpers.dart';

/// Tri-state readiness icon (`true` = green check, `false` = orange alert, `null`/neutral = gray minus).
class WatchReadinessStatusIcon extends StatelessWidget {
  final bool? ok;
  final bool neutral;

  const WatchReadinessStatusIcon({
    super.key,
    required this.ok,
    this.neutral = false,
  });

  @override
  Widget build(BuildContext context) {
    if (neutral || ok == null) {
      return const Icon(
        CupertinoIcons.minus_circle_fill,
        size: 18,
        color: IosColors.secondaryLabel,
      );
    }
    return Icon(
      ok!
          ? CupertinoIcons.checkmark_circle_fill
          : CupertinoIcons.exclamationmark_circle_fill,
      size: 18,
      color: ok! ? IosColors.systemGreen : IosColors.systemOrange,
    );
  }
}

/// Maps a Wallet command receipt to a localized banner message & severity.
({String message, bool isError}) formatWalletCommandReceiptBanner(
  WatchWalletCommandReceipt receipt,
  AppLocalizations s,
) {
  if (receipt.accepted) {
    return (message: s.walletCommandQueued, isError: false);
  }
  if (receipt.errorCode == 'RATE_LIMITED') {
    return (message: s.walletRateLimitedBanner, isError: true);
  }
  if (receipt.status == 'UNAVAILABLE') {
    return (message: s.walletCommandUnavailable, isError: true);
  }
  final localized = localizeWatchAccountOrWalletError(receipt.errorCode, s);
  if (localized != null) {
    return (message: localized, isError: true);
  }
  return (
    message: s.walletCommandRejected(receipt.errorCode ?? receipt.status),
    isError: true,
  );
}

/// Maps a domain-neutral Watch readiness command receipt to a localized banner
/// message & severity (shared by Wallet & App Store without Wallet copy leaks).
({String message, bool isError}) formatWatchReadinessReceiptBanner(
  WatchWalletCommandReceipt receipt,
  AppLocalizations s,
) {
  if (receipt.accepted) {
    return (message: s.watchReadinessCommandQueued, isError: false);
  }
  if (receipt.errorCode == 'RATE_LIMITED') {
    return (message: s.appleErrorRateLimited, isError: true);
  }
  if (receipt.status == 'UNAVAILABLE') {
    return (message: s.watchReadinessCommandUnavailable, isError: true);
  }
  final localized = localizeWatchAccountOrWalletError(receipt.errorCode, s);
  if (localized != null) {
    return (message: localized, isError: true);
  }
  return (
    message: s.watchReadinessCommandRejected(
      receipt.errorCode ?? receipt.status,
    ),
    isError: true,
  );
}

/// Summarizes Watch Internet Relay readiness status & label.
({bool? ok, String label}) summarizeWatchRelayReadiness({
  required bool connected,
  required WatchReadinessSnapshot? readiness,
  required AppLocalizations s,
}) {
  if (!connected || readiness == null || !readiness.live) {
    return (ok: null, label: s.walletReadinessRelayOffline);
  }
  if (readiness.internetRelayLegacyS3) {
    return (ok: false, label: s.walletReadinessRelayLegacyS3);
  }
  if (readiness.proxyAnnouncementAcknowledged) {
    return (
      ok: true,
      label: s.walletReadinessRelayActive(readiness.activeRelayFlows),
    );
  }
  return (ok: false, label: s.walletReadinessRelayStandby);
}

/// Summarizes a paired-endpoint reachability check (e.g. Apple Pay + APNs or App Store Bag + CDN).
({bool? ok, String label}) summarizeWatchEndpointReadiness({
  required WatchReadinessSnapshot? readiness,
  required bool primaryReachable,
  required bool secondaryReachable,
  required AppLocalizations s,
}) {
  if (readiness == null || !readiness.hasCompletedProbe) {
    return (ok: null, label: s.walletReadinessEndpointsNotChecked);
  }
  if (primaryReachable && secondaryReachable) {
    return (ok: true, label: s.walletReadinessEndpointsReachable);
  }
  if (primaryReachable || secondaryReachable) {
    return (ok: false, label: s.walletReadinessEndpointsDegraded);
  }
  return (ok: false, label: s.walletReadinessEndpointsUnreachable);
}

/// Builds a direct `IosListTile` displaying Watch Internet Relay status & optional SOCKS suffix.
/// Returning `IosListTile` directly lets `IosListSection` detect `icon != null` for `60 pt` dividers.
IosListTile buildWatchReadinessRelayTile({
  Key? key,
  required bool connected,
  required WatchReadinessSnapshot? readiness,
  required AppLocalizations strings,
}) {
  final summary = summarizeWatchRelayReadiness(
    connected: connected,
    readiness: readiness,
    s: strings,
  );
  return IosListTile(
    key: key,
    icon: CupertinoIcons.wifi,
    iconBackgroundColor: IosColors.systemTeal,
    title: strings.walletReadinessRelayRow,
    subtitle: readiness?.socksProxyConfigured == true
        ? '${summary.label} · ${strings.walletReadinessViaSocks}'
        : summary.label,
    showChevron: false,
    trailing: WatchReadinessStatusIcon(ok: summary.ok),
  );
}

/// Builds a direct `IosListTile` displaying paired Apple endpoint reachability & optional SOCKS suffix.
/// Returning `IosListTile` directly lets `IosListSection` detect `icon != null` for `60 pt` dividers.
IosListTile buildWatchReadinessEndpointsTile({
  Key? key,
  required String title,
  required WatchReadinessSnapshot? readiness,
  required bool primaryReachable,
  required bool secondaryReachable,
  required AppLocalizations strings,
}) {
  final summary = summarizeWatchEndpointReadiness(
    readiness: readiness,
    primaryReachable: primaryReachable,
    secondaryReachable: secondaryReachable,
    s: strings,
  );
  return IosListTile(
    key: key,
    icon: CupertinoIcons.globe,
    iconBackgroundColor: IosColors.systemGreen,
    title: title,
    subtitle: readiness?.probeViaSocksProxy == true
        ? '${summary.label} · ${strings.walletReadinessViaSocks}'
        : summary.label,
    showChevron: false,
    trailing: WatchReadinessStatusIcon(ok: summary.ok),
  );
}

/// Builds a direct `IosListTile` action row that triggers the on-demand readiness network probe.
/// Returning `IosListTile` directly lets `IosListSection` detect `icon != null` for `60 pt` dividers.
IosListTile buildWatchReadinessCheckTile({
  Key? key,
  required bool probing,
  required VoidCallback onTap,
  required AppLocalizations strings,
}) {
  return IosListTile(
    key: key,
    icon: CupertinoIcons.checkmark_shield_fill,
    iconBackgroundColor: IosColors.systemBlue,
    title: strings.walletReadinessCheckButton,
    isAccentAction: true,
    showChevron: false,
    enabled: !probing,
    trailing: probing ? const CupertinoActivityIndicator(radius: 8) : null,
    onTap: probing ? null : onTap,
  );
}
