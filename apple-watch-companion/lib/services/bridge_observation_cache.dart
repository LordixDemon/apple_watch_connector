import '../models/health_dashboard.dart';
import '../models/software_update_state.dart';

/// Avoids re-parsing up to 128 KiB of HealthDashboard JSON on the UI isolate
/// when unrelated Bridge events (e.g. battery ticks or journal lines) republish
/// the exact same health snapshot.
final class HealthObservationCache {
  bool _hasCached = false;
  bool _connected = false;
  bool _healthPresent = false;
  Object? _observedAt;
  Object? _productType;
  String? _rawJson;
  Map? _desktopDashboardRef;
  bool _desktopLive = false;
  Object? _desktopUpdatedAt;
  Object? _desktopProduct;
  HealthDashboard? _decoded;

  HealthDashboard? decode(Map data) {
    final connected = data['connected'] == true;
    final healthPresent = data['healthPresent'] == true;
    final rawJson = data['healthDashboardJson'];
    if (connected && healthPresent && rawJson is String) {
      final observedAt = data['healthObservedAt'];
      final productType = data['productType'];
      if (_hasCached &&
          _connected &&
          _healthPresent &&
          _rawJson != null &&
          _observedAt == observedAt &&
          _productType == productType &&
          _rawJson == rawJson) {
        return _decoded;
      }
      final decoded = HealthDashboard.fromBridge(data);
      _hasCached = true;
      _connected = true;
      _healthPresent = true;
      _observedAt = observedAt;
      _productType = productType;
      _rawJson = rawJson;
      _desktopDashboardRef = null;
      _decoded = decoded;
      return decoded;
    }

    final desktopHealth = data['health'];
    if (desktopHealth is Map && data['hasPair'] == true) {
      final dashboardMap = desktopHealth['dashboard'];
      if (dashboardMap is Map) {
        final live = connected && desktopHealth['live'] == true;
        final updatedAt = desktopHealth['updatedAtMs'];
        final product = desktopHealth['product'] ?? data['productType'];
        if (_hasCached &&
            _rawJson == null &&
            identical(_desktopDashboardRef, dashboardMap) &&
            _desktopLive == live &&
            _desktopUpdatedAt == updatedAt &&
            _desktopProduct == product) {
          return _decoded;
        }
        final decoded = HealthDashboard.fromBridge(data);
        _hasCached = true;
        _connected = connected;
        _healthPresent = false;
        _rawJson = null;
        _desktopDashboardRef = dashboardMap;
        _desktopLive = live;
        _desktopUpdatedAt = updatedAt;
        _desktopProduct = product;
        _decoded = decoded;
        return decoded;
      }
    }

    _reset();
    return null;
  }

  void _reset() {
    _hasCached = false;
    _connected = false;
    _healthPresent = false;
    _observedAt = null;
    _productType = null;
    _rawJson = null;
    _desktopDashboardRef = null;
    _decoded = null;
  }
}

/// Caches wire-identical JSON software update observations to skip redundant
/// UTF-8 length checks and `jsonDecode` calls across Bridge heartbeats.
final class SoftwareUpdateObservationCache {
  bool _hasCached = false;
  bool _available = false;
  bool _connected = false;
  Object? _pairId;
  Object? _epoch;
  String? _rawJson;
  SoftwareUpdateState _decoded = const SoftwareUpdateState();

  SoftwareUpdateState decode(Map data) {
    final features = data['features'];
    final available = features is Map && features['softwareUpdates'] == true;
    final connected = available && data['connected'] == true;
    final rawJson = data['softwareUpdateJson'];
    if (rawJson is String) {
      final pairId = data['pairId'];
      final epoch = data['faceCollectionEpoch'];
      if (_hasCached &&
          _available == available &&
          _connected == connected &&
          _pairId == pairId &&
          _epoch == epoch &&
          _rawJson == rawJson) {
        return _decoded;
      }
      final decoded = SoftwareUpdateState.fromBridge(data);
      _hasCached = true;
      _available = available;
      _connected = connected;
      _pairId = pairId;
      _epoch = epoch;
      _rawJson = rawJson;
      _decoded = decoded;
      return decoded;
    }

    _hasCached = false;
    _rawJson = null;
    return SoftwareUpdateState.fromBridge(data);
  }
}
