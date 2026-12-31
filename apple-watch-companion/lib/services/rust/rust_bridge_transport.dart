import 'dart:async';
import 'dart:convert';
import 'dart:typed_data';
import '../bridge_observation.dart';
import '../bridge_transport.dart';
import '../../l10n/strings.dart';
import '../../models/native_watch_settings.dart';
import '../../models/watch_app_catalog.dart';
import '../../models/watch_app_install.dart';
import '../../models/watch_app_preferences.dart';
import '../../models/watch_apple_account.dart';
import '../../models/watch_connectivity.dart';
import '../../models/watch_json_helpers.dart';
import '../../models/watch_storage.dart';
import '../../models/watch_wallet.dart';
import '../../models/weather_city.dart';
import 'rust_core_api.dart';

part 'rust_bridge_transport_account.dart';
part 'rust_bridge_transport_apps.dart';
part 'rust_bridge_transport_commands.dart';
part 'rust_bridge_transport_snapshot.dart';
part 'rust_bridge_transport_wallet.dart';

typedef _TransportCommandResult = ({
  Map<String, dynamic>? response,
  Map<String, dynamic>? request,
});

/// Projects observed Rust facts into the same contract used by Android Binder.
/// No native device UUID is a persisted pairing, and no BLE callback is IDS.
final class RustBridgeTransport implements OwnedBridgeTransport {
  static const Set<String> _validOperationStatuses = {
    'HAL_ACCEPTED',
    'IDS_QUEUED',
    'APP_ACK_RECEIVED',
    'APP_RESPONSE_RECEIVED',
    'REJECTED',
    'EXPIRED',
    'FAILED',
    'UNKNOWN',
    'NATIVE_FACE_APPLIED',
    'HAL_CONSUMED',
  };

  /// Copies [raw] before Base64-encoding and zeroes ONLY the temporary copy
  /// in `finally`, leaving the caller's `Uint8List` unmodified.
  static String? _encodeBytesBase64Zeroized(Object? raw, {int? maxBytes}) {
    if (raw is! Uint8List ||
        raw.isEmpty ||
        (maxBytes != null && raw.length > maxBytes)) {
      return null;
    }
    final copy = Uint8List.fromList(raw);
    try {
      return base64Encode(copy);
    } finally {
      copy.fillRange(0, copy.length, 0);
    }
  }

  static _TransportCommandResult _transportRejected({
    String? errorCode,
    bool includeAccepted = true,
  }) => (
    response: {
      'status': 'REJECTED',
      if (includeAccepted) 'accepted': false,
      'errorCode': ?errorCode,
    },
    request: null,
  );

  static _TransportCommandResult _transportUnavailable({
    String? errorCode,
    bool includeAccepted = true,
  }) => (
    response: {
      'status': 'UNAVAILABLE',
      if (includeAccepted) 'accepted': false,
      'errorCode': ?errorCode,
    },
    request: null,
  );

  static _TransportCommandResult _transportRequest(
    Map<String, dynamic> request,
  ) => (response: null, request: request);

  final CoreApi _api;
  late final StreamController<dynamic> _events;
  Timer? _poll;
  bool _closed = false;
  bool _hasPublished = false;
  bool _initialConnectionChecked = false;
  bool _operationalIdsAvailable = false;
  int _epoch = -1;
  int _lastOperationSeq = 0;
  final Map<String, String> _discoveredIds = {};
  (String, String, int)? _faceCacheKey;
  List<Map<String, dynamic>>? _cachedFaceRows;
  Uint8List? _cachedFaceCatalog;
  bool? _cachedFaceCatalogComplete;
  List<Object?>? _cachedFaceOrder;
  final _SeqCachedDomain _watchAppsDomain = _SeqCachedDomain();
  final _SeqCachedDomain _watchStorageDomain = _SeqCachedDomain();
  final _SeqCachedDomain _watchAppPrefsDomain = _SeqCachedDomain();
  final _SeqCachedDomain _watchAppInstallDomain = _SeqCachedDomain();
  final _SeqCachedDomain _watchProfilesDomain = _SeqCachedDomain();
  final _SeqCachedDomain _watchConnectivityDomain = _SeqCachedDomain();
  final _SeqCachedDomain _appleAccountDomain = _SeqCachedDomain();
  final _SeqCachedDomain _watchAccountsDomain = _SeqCachedDomain();
  final _SeqCachedDomain _watchAccountSyncDomain = _SeqCachedDomain();
  final _SeqCachedDomain _watchWalletDomain = _SeqCachedDomain();
  final _SeqCachedDomain _watchReadinessDomain = _SeqCachedDomain();
  Map<String, dynamic> _connection = const {};
  final Duration? pollInterval;

  void _clearFaceCache() {
    _faceCacheKey = null;
    _cachedFaceRows = null;
    _cachedFaceCatalog = null;
    _cachedFaceCatalogComplete = null;
    _cachedFaceOrder = null;
  }

  /// Clears Watch-session domain caches while deliberately preserving
  /// `_appleAccountDomain` (the offline Companion Apple Account vault).
  void _clearAllDomainCaches() {
    _watchAppsDomain.clearCache();
    _watchStorageDomain.clearCache();
    _watchAppPrefsDomain.clearCache();
    _watchAppInstallDomain.clearCache();
    _watchProfilesDomain.clearCache();
    _watchConnectivityDomain.clearCache();
    _watchAccountsDomain.clearCache();
    _watchAccountSyncDomain.clearCache();
    _watchWalletDomain.clearCache();
    _watchReadinessDomain.clearCache();
  }

  void _resetAllCachesAndSeqs() {
    _clearFaceCache();
    _watchAppsDomain.reset();
    _watchStorageDomain.reset();
    _watchAppPrefsDomain.reset();
    _watchAppInstallDomain.reset();
    _watchProfilesDomain.reset();
    _watchConnectivityDomain.reset();
    _appleAccountDomain.reset();
    _watchAccountsDomain.reset();
    _watchAccountSyncDomain.reset();
    _watchWalletDomain.reset();
    _watchReadinessDomain.reset();
  }

  Map<String, dynamic> _handleCoreCommandFailure(Object error) {
    _discoveredIds.clear();
    _operationalIdsAvailable = false;
    _lastOperationSeq = 0;
    _resetAllCachesAndSeqs();
    _publish({
      'bridgeAvailable': false,
      'identityKnown': false,
      'discoveryAvailable': false,
      'pairingAvailable': false,
      'wifiAvailable': false,
      'backendError': 'Rust core command failed',
      'bridgeJournal': 'Rust core command failed: $error',
    });
    return {'status': 'UNAVAILABLE'};
  }

  RustBridgeTransport(
    this._api, {
    this.pollInterval = const Duration(milliseconds: 250),
  }) {
    _events = StreamController<dynamic>.broadcast(
      onListen: () {
        _hasPublished = false;
        refresh();
        final interval = pollInterval;
        if (interval != null) {
          _poll = Timer.periodic(interval, (_) => refresh());
        }
      },
      onCancel: () {
        _poll?.cancel();
        _poll = null;
      },
    );
  }

  @override
  Stream<dynamic> get events => _events.stream;

  void refresh() => _refreshSnapshot();

  static bool _deepEquals(Object? a, Object? b) {
    if (identical(a, b)) return true;
    if (a is Map && b is Map) {
      if (a.length != b.length) return false;
      for (final entry in a.entries) {
        if (!b.containsKey(entry.key) ||
            !_deepEquals(entry.value, b[entry.key])) {
          return false;
        }
      }
      return true;
    }
    if (a is List && b is List) {
      if (a.length != b.length) return false;
      for (var i = 0; i < a.length; i++) {
        if (!_deepEquals(a[i], b[i])) return false;
      }
      return true;
    }
    return a == b;
  }

  void _publish(Map<String, dynamic> connection) {
    final unchanged = _hasPublished && _deepEquals(_connection, connection);
    _connection = connection;
    if (unchanged || _closed) return;
    _hasPublished = true;
    _events.add({'type': 'connection', 'data': connection});
  }

  @override
  Future<dynamic> invoke(
    String method, [
    Map<String, dynamic>? arguments,
  ]) async {
    if (_closed) return {'status': 'UNAVAILABLE'};
    final preRefresh = _PreRefreshSession(
      connected: _connection['connected'] == true,
      pair: _connection['pairId'],
      faceEpoch: _connection['faceCollectionEpoch'],
      watchAppsEpoch:
          _connection['watchAppsEpoch'] ?? _connection['faceCollectionEpoch'],
      watchStorageEpoch:
          _connection['watchStorageEpoch'] ??
          _connection['faceCollectionEpoch'],
      watchAppPrefsEpoch:
          _connection['watchAppPrefsEpoch'] ??
          _connection['faceCollectionEpoch'],
      watchAppInstallEpoch:
          _connection['watchAppInstallEpoch'] ??
          _connection['faceCollectionEpoch'],
      watchProfilesEpoch:
          _connection['watchProfilesEpoch'] ??
          _connection['faceCollectionEpoch'],
      watchWalletEpoch:
          _connection['watchWalletEpoch'] ?? _connection['faceCollectionEpoch'],
    );
    refresh();
    if (_connection['bridgeAvailable'] != true && method != 'disconnectWatch') {
      return {'status': 'UNAVAILABLE'};
    }
    final command =
        _handleAppleAccountCommand(method, arguments) ??
        _handleWalletCommand(method, arguments, preRefresh) ??
        _handleAppEcosystemCommand(method, arguments, preRefresh) ??
        _handleCoreCommand(method, arguments, preRefresh);
    if (command.response != null) {
      return command.response!;
    }
    try {
      final result = _api.command(command.request!);
      scheduleMicrotask(refresh);
      return result;
    } catch (error) {
      return _handleCoreCommandFailure(error);
    }
  }

  bool get _watchNotificationsAvailable =>
      _operationalIdsAvailable &&
      (_connection['features'] as Map?)?['watchNotifications'] == true;

  @override
  void dispose() {
    if (_closed) return;
    _closed = true;
    _poll?.cancel();
    _discoveredIds.clear();
    _operationalIdsAvailable = false;
    _lastOperationSeq = 0;
    _resetAllCachesAndSeqs();
    _connection = const {};
    try {
      _api.command({'method': 'stop'});
    } catch (_) {
      /* Already unavailable. */
    }
    unawaited(_events.close());
  }
}

/// Loading errors stay visible in the common diagnostics screen; no fallback
/// to Android method channels is attempted on a desktop.
final class UnavailableRustTransport implements OwnedBridgeTransport {
  final String error;
  bool _closed = false;
  late final StreamController<dynamic> _events =
      StreamController<dynamic>.broadcast(
        onListen: () => _events.add({
          'type': 'connection',
          'data': {
            'bridgeAvailable': false,
            'identityKnown': false,
            'pairingAvailable': false,
            'discoveryAvailable': false,
            'wifiAvailable': false,
            'backendError': error,
            'bridgeJournal': error,
          },
        }),
      );
  UnavailableRustTransport(this.error);
  @override
  Stream<dynamic> get events => _events.stream;
  @override
  Future<dynamic> invoke(
    String method, [
    Map<String, dynamic>? arguments,
  ]) async => {'status': 'UNAVAILABLE'};
  @override
  void dispose() {
    if (_closed) return;
    _closed = true;
    unawaited(_events.close());
  }
}
