import '../../l10n/strings.dart';

export '../../widgets/watch_status_banner.dart';

/// Maps known Apple Account, Wallet, Readiness, and Watch App bridge error
/// codes to clean localized user-facing prose. Returns `null` when [code] is
/// unrecognized so callers can retain domain-specific fallback formatting.
String? localizeWatchAccountOrWalletError(String? code, AppLocalizations s) {
  final normalized = code?.trim().toUpperCase();
  if (normalized == null || normalized.isEmpty) return null;
  return switch (normalized) {
    'WATCH_NOT_CONNECTED' ||
    'NOT_CONNECTED' ||
    'WATCH_OFFLINE' => s.appleErrorWatchNotConnected,
    'SESSION_MISMATCH' ||
    'STALE_SESSION' ||
    'PAIR_MISMATCH' => s.appleErrorSessionMismatch,
    'INVALID_ANISETTE_URL' => s.appleErrorInvalidAnisetteUrl,
    'RATE_LIMITED' => s.appleErrorRateLimited,
    'BUSY' ||
    'IN_PROGRESS' ||
    'ALREADY_IN_PROGRESS' ||
    'OPERATION_IN_PROGRESS' => s.appleErrorBusy,
    'WALLET_SYNC_TIMEOUT' ||
    'SYNC_TIMEOUT' ||
    'TIMEOUT' => s.appleErrorWalletSyncTimeout,
    'INVALID_CREDENTIALS' ||
    'AUTH_FAILED' ||
    'BAD_CREDENTIALS' ||
    'WRONG_PASSWORD' => s.appleErrorInvalidCredentials,
    'NETWORK_ERROR' ||
    'NETWORK_FAILED' ||
    'CONNECTION_FAILED' ||
    'UNREACHABLE' => s.appleErrorNetworkFailed,
    'TWO_FACTOR_INVALID_CODE' ||
    'INVALID_SECOND_FACTOR_CODE' ||
    'INVALID_TWO_FACTOR_CODE' => s.appleAccountTwoFactorInvalidCode,
    'OVERSIZED' => s.walletPassFileTooLarge,
    'EMPTY_FILE' => s.walletPassFileEmpty,
    'INVALID_PKPASS' => s.walletPassFileInvalid,
    _ => null,
  };
}

/// Formats byte sizes in IEC binary units (`B`, `KiB`, `MiB`, base 1024).
/// Keep separate from SI base-1000 `WatchTelemetry.formatBytes`.
String formatBinaryBytes(int bytes) {
  if (bytes >= 1024 * 1024) {
    return '${(bytes / (1024 * 1024)).toStringAsFixed(1)} MiB';
  }
  if (bytes >= 1024) {
    return '${(bytes / 1024).toStringAsFixed(1)} KiB';
  }
  return '$bytes B';
}
