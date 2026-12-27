part of 'rust_bridge_transport.dart';

typedef _DomainMetaSlice = ({int? seq, String? pair, String? epoch});

final class _ProjectedDomainMetadata {
  final _DomainMetaSlice watchApps;
  final _DomainMetaSlice watchStorage;
  final _DomainMetaSlice watchAppPrefs;
  final _DomainMetaSlice watchAppInstall;
  final _DomainMetaSlice watchProfiles;
  final _DomainMetaSlice watchConnectivity;
  final int? appleAccountSeq;
  final _DomainMetaSlice watchAccounts;
  final _DomainMetaSlice watchAccountSync;
  final _DomainMetaSlice watchWallet;
  final int? watchReadinessSeq;
  final String? watchReadinessPair;
  final String? watchReadinessEpoch;

  const _ProjectedDomainMetadata({
    required this.watchApps,
    required this.watchStorage,
    required this.watchAppPrefs,
    required this.watchAppInstall,
    required this.watchProfiles,
    required this.watchConnectivity,
    required this.appleAccountSeq,
    required this.watchAccounts,
    required this.watchAccountSync,
    required this.watchWallet,
    required this.watchReadinessSeq,
    required this.watchReadinessPair,
    required this.watchReadinessEpoch,
  });
}

final class _ProjectedFaces {
  final bool matches;
  final Map? rawFaces;
  final List<Map<String, dynamic>>? rows;
  final Uint8List? catalog;
  final bool? catalogComplete;
  final List<Object?>? order;

  const _ProjectedFaces({
    required this.matches,
    this.rawFaces,
    this.rows,
    this.catalog,
    this.catalogComplete,
    this.order,
  });
}

extension _RustBridgeTransportSnapshot on RustBridgeTransport {
  static Map<String, Map<String, dynamic>>? _projectWatchSettingsMap(
    Object? raw,
  ) {
    if (raw is! Map) return null;
    final projected = <String, Map<String, dynamic>>{};
    for (final entry in raw.entries) {
      final key = entry.key;
      final value = entry.value;
      if (key is! String ||
          value is! Map ||
          NativeWatchSetting.fromWireName(key) == null) {
        continue;
      }
      final clean = <String, dynamic>{};
      for (final field in const [
        'value',
        'valueType',
        'origin',
        'observedAtMs',
        'observedAt',
        'sourceTimestamp',
        'phoneWriteMs',
      ]) {
        if (value.containsKey(field) && value[field] != null) {
          clean[field] = value[field];
        }
      }
      if (clean.isNotEmpty) {
        projected[key] = clean;
      }
    }
    return projected;
  }

  static Map<String, dynamic> _projectFlatWatchSettings(
    Map<String, dynamic> snapshot,
  ) {
    final flat = <String, dynamic>{};
    for (final entry in snapshot.entries) {
      final key = entry.key;
      if (!key.startsWith('watchSetting_')) continue;
      final isObservedAt = key.endsWith('_observedAt');
      final wireName = isObservedAt
          ? key.substring(
              'watchSetting_'.length,
              key.length - '_observedAt'.length,
            )
          : key.substring('watchSetting_'.length);
      if (NativeWatchSetting.fromWireName(wireName) == null) continue;
      flat[key] = entry.value;
    }
    return flat;
  }

  void _refreshSnapshot() {
    if (_closed) return;
    try {
      final snapshot = _api.command({'method': 'snapshot'});
      if (snapshot['apiVersion'] != 1) {
        throw StateError('Unsupported Rust core API');
      }
      final capabilities = snapshot['capabilities'] is Map
          ? snapshot['capabilities'] as Map
          : const {};
      final phase = snapshot['phase'] is String
          ? snapshot['phase'] as String
          : 'IDLE';
      final adapter = snapshot['adapterState'] is String
          ? snapshot['adapterState'] as String
          : 'UNKNOWN';
      final epoch = snapshot['epoch'] is int ? snapshot['epoch'] as int : 0;
      if (epoch != _epoch) {
        _epoch = epoch;
        _lastOperationSeq = 0;
        _resetAllCachesAndSeqs();
      }

      final devices = _projectDevices(snapshot, phase);
      _operationalIdsAvailable = capabilities['operationalIds'] == true;
      final pairId = snapshot['pairId'] is String
          ? snapshot['pairId'] as String
          : '';
      _maybeAutoResumeDesktop(snapshot, capabilities, pairId, phase);

      final ready =
          pairId.isNotEmpty &&
          phase == 'OPERATIONAL' &&
          snapshot['watchReady'] == true &&
          capabilities['operationalIds'] == true;
      final rawFaceEpoch = snapshot['faceEpoch'];
      final validFaceEpoch =
          rawFaceEpoch is String &&
              kWatchLowerUuidPattern.hasMatch(rawFaceEpoch)
          ? rawFaceEpoch
          : null;
      final normalizedPair = pairId.isNotEmpty ? pairId : null;

      final domains = _projectDomainMetadata(
        snapshot,
        ready: ready,
        normalizedPair: normalizedPair,
        validFaceEpoch: validFaceEpoch,
      );
      final faces = _projectFaces(
        snapshot,
        ready: ready,
        pairId: pairId,
        validFaceEpoch: validFaceEpoch,
      );

      final payload = _buildConnectionPayload(
        snapshot: snapshot,
        capabilities: capabilities,
        phase: phase,
        adapter: adapter,
        epoch: epoch,
        pairId: pairId,
        ready: ready,
        validFaceEpoch: validFaceEpoch,
        watches: devices.watches,
        selected: devices.selected,
        domains: domains,
        faces: faces,
      );
      _publish(payload);
      _emitOperationStatuses(snapshot);
    } catch (error) {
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
        'backendError': error.toString(),
        'bridgeJournal': error.toString(),
      });
    }
  }

  void _maybeAutoResumeDesktop(
    Map<String, dynamic> snapshot,
    Map capabilities,
    String pairId,
    String phase,
  ) {
    if (!_initialConnectionChecked &&
        (capabilities['adapterSelection'] != true ||
            snapshot['adapterSelectionStatus'] == 'READY')) {
      _initialConnectionChecked = true;
      if (const {'linux', 'windows'}.contains(capabilities['platform']) &&
          pairId.isNotEmpty &&
          snapshot['operationalEligible'] == true &&
          phase == 'IDLE') {
        _api.command({'method': 'resume'});
      }
    }
  }

  ({List<Map<String, dynamic>> watches, Map? selected}) _projectDevices(
    Map<String, dynamic> snapshot,
    String phase,
  ) {
    final watches = <Map<String, dynamic>>[];
    Map? selected;
    _discoveredIds.clear();
    final rawDevices = snapshot['devices'];
    for (final device in (rawDevices is List ? rawDevices : const []).take(
      64,
    )) {
      if (device is! Map || device['id'] is! String || device['rssi'] is! int) {
        continue;
      }
      final rawProductType = device['productType'];
      final rawWatchOs = device['watchOs'];
      final rawDisplayName = device['displayName'];
      final rawStrategy = device['strategy'];
      if ((rawProductType != null && rawProductType is! String) ||
          (rawWatchOs != null && rawWatchOs is! String) ||
          (rawDisplayName != null && rawDisplayName is! String)) {
        continue;
      }
      final productType = rawProductType as String? ?? '';
      final watchOs = rawWatchOs as String? ?? '';
      final displayName = (rawDisplayName as String?)?.trim() ?? '';
      if (productType.isEmpty && displayName.isEmpty && rawStrategy is! int) {
        continue;
      }
      final id = device['id'] as String;
      final token = id.toLowerCase();
      if (!kWatchLowerUuidPattern.hasMatch(token)) {
        continue;
      }
      if (id == snapshot['selectedId']) selected = device;
      if (phase == 'DISCOVERING') {
        _discoveredIds[token] = id;
        watches.add({
          'token': token,
          'productType': productType,
          'watchOs': watchOs,
          'rssi': device['rssi'],
          if (displayName.isNotEmpty) 'displayName': displayName,
          if (rawStrategy is int) 'strategy': rawStrategy,
          if (device['experimental'] is bool)
            'experimental': device['experimental'],
          if (device['authStyles'] is List) 'authStyles': device['authStyles'],
        });
      }
    }
    return (watches: watches, selected: selected);
  }

  _ProjectedDomainMetadata _projectDomainMetadata(
    Map<String, dynamic> snapshot, {
    required bool ready,
    required String? normalizedPair,
    required String? validFaceEpoch,
  }) {
    _DomainMetaSlice syncDomain(_SeqCachedDomain domain, String prefix) =>
        domain.syncFromSnapshot(
          snapshot,
          prefix: prefix,
          ready: ready,
          normalizedPair: normalizedPair,
          validFaceEpoch: validFaceEpoch,
          uuidPattern: kWatchLowerUuidPattern,
        );

    final watchApps = syncDomain(_watchAppsDomain, 'watchApps');
    final watchStorage = syncDomain(_watchStorageDomain, 'watchStorage');
    final watchAppPrefs = syncDomain(_watchAppPrefsDomain, 'watchAppPrefs');
    final watchAppInstall = syncDomain(
      _watchAppInstallDomain,
      'watchAppInstall',
    );
    final watchProfiles = syncDomain(_watchProfilesDomain, 'watchProfiles');
    final watchConnectivity = syncDomain(
      _watchConnectivityDomain,
      'watchConnectivity',
    );
    final appleAccountSeq = _appleAccountDomain.syncSeqOnly(
      snapshot,
      'appleAccountSeq',
    );
    final watchAccounts = syncDomain(_watchAccountsDomain, 'watchAccounts');
    final watchAccountSync = syncDomain(
      _watchAccountSyncDomain,
      'watchAccountSync',
    );
    final watchWallet = syncDomain(_watchWalletDomain, 'watchWallet');
    final watchReadinessSeq = _watchReadinessDomain.syncSeqOnly(
      snapshot,
      'watchReadinessSeq',
    );
    final rawReadinessPair = snapshot['watchReadinessPair'];
    final watchReadinessPair =
        ready &&
            rawReadinessPair is String &&
            kWatchLowerUuidPattern.hasMatch(rawReadinessPair)
        ? rawReadinessPair
        : null;
    final rawReadinessEpoch = snapshot['watchReadinessEpoch'];
    final watchReadinessEpoch =
        ready &&
            rawReadinessEpoch is String &&
            kWatchLowerUuidPattern.hasMatch(rawReadinessEpoch)
        ? rawReadinessEpoch
        : null;

    return _ProjectedDomainMetadata(
      watchApps: watchApps,
      watchStorage: watchStorage,
      watchAppPrefs: watchAppPrefs,
      watchAppInstall: watchAppInstall,
      watchProfiles: watchProfiles,
      watchConnectivity: watchConnectivity,
      appleAccountSeq: appleAccountSeq,
      watchAccounts: watchAccounts,
      watchAccountSync: watchAccountSync,
      watchWallet: watchWallet,
      watchReadinessSeq: watchReadinessSeq,
      watchReadinessPair: watchReadinessPair,
      watchReadinessEpoch: watchReadinessEpoch,
    );
  }

  _ProjectedFaces _projectFaces(
    Map<String, dynamic> snapshot, {
    required bool ready,
    required String pairId,
    required String? validFaceEpoch,
  }) {
    final faces = ready && snapshot['faceList'] is Map
        ? snapshot['faceList'] as Map
        : null;
    final facesMatch =
        faces != null &&
        validFaceEpoch != null &&
        faces['pair'] == pairId &&
        faces['epoch'] == validFaceEpoch;
    if (!facesMatch) {
      _clearFaceCache();
      return const _ProjectedFaces(matches: false);
    }

    final rawFaceListSeq = snapshot['faceListSeq'];
    final cacheKey = rawFaceListSeq is int
        ? (pairId, validFaceEpoch, rawFaceListSeq)
        : null;
    if (cacheKey != null &&
        _faceCacheKey == cacheKey &&
        _cachedFaceRows != null) {
      return _ProjectedFaces(
        matches: true,
        rawFaces: faces,
        rows: _cachedFaceRows,
        catalog: _cachedFaceCatalog,
        catalogComplete: _cachedFaceCatalogComplete,
        order: _cachedFaceOrder,
      );
    }

    final rawRows = faces['rows'];
    final projectedFaceRows = List<Map<String, dynamic>>.unmodifiable([
      if (rawRows is List)
        for (final row in rawRows.whereType<Map>())
          Map<String, dynamic>.unmodifiable({
            'id': row['id'],
            'bundle': row['bundle'],
            'configurationBytes': row['configurationBytes'],
            if (row['configuration'] is String)
              'configuration': utf8
                  .encode(row['configuration'] as String)
                  .asUnmodifiableView(),
          }),
    ]);
    Uint8List? projectedFaceCatalog;
    bool? projectedFaceCatalogComplete;
    final rawCatalog = faces['catalog'];
    if (rawCatalog is String) {
      projectedFaceCatalog = utf8.encode(rawCatalog).asUnmodifiableView();
      projectedFaceCatalogComplete = faces['catalogComplete'] == true;
    }
    final rawOrder = faces['order'];
    final projectedFaceOrder = rawOrder is List
        ? List<Object?>.unmodifiable(rawOrder)
        : null;
    if (cacheKey != null) {
      _faceCacheKey = cacheKey;
      _cachedFaceRows = projectedFaceRows;
      _cachedFaceCatalog = projectedFaceCatalog;
      _cachedFaceCatalogComplete = projectedFaceCatalogComplete;
      _cachedFaceOrder = projectedFaceOrder;
    } else {
      _clearFaceCache();
    }
    return _ProjectedFaces(
      matches: true,
      rawFaces: faces,
      rows: projectedFaceRows,
      catalog: projectedFaceCatalog,
      catalogComplete: projectedFaceCatalogComplete,
      order: projectedFaceOrder,
    );
  }

  Map<String, dynamic> _buildHealthAndSleepPayload(
    Map<String, dynamic> snapshot,
    Map featuresMap, {
    required bool ready,
  }) {
    final desktopHealth = snapshot['health'] is Map
        ? snapshot['health'] as Map
        : null;
    final healthFeatureEnabled = featuresMap['health'] == true;
    final desktopHistoryStatus =
        desktopHealth != null && desktopHealth['healthHistoryStatus'] is String
        ? desktopHealth['healthHistoryStatus'] as String
        : (ready && healthFeatureEnabled ? 'IDLE' : null);
    final desktopSyncCompletedAtMs =
        ready &&
            desktopHealth != null &&
            desktopHealth['healthSyncCompletedAtMs'] is num &&
            (desktopHealth['healthSyncCompletedAtMs'] as num) > 0
        ? (desktopHealth['healthSyncCompletedAtMs'] as num).toInt()
        : null;
    final desktopSleep =
        ready &&
            desktopHealth != null &&
            desktopHealth['sleep'] is Map &&
            (desktopHealth['sleep'] as Map)['present'] == true
        ? desktopHealth['sleep'] as Map
        : null;
    return {
      'health': ?desktopHealth,
      'healthHistoryStatus': ?desktopHistoryStatus,
      if (ready && desktopHealth != null) ...{
        'liveHeartRateActive': desktopHealth['liveHeartRateActive'] == true,
        if (desktopHealth['liveHeartRateBpm'] is num)
          'liveHeartRateBpm': desktopHealth['liveHeartRateBpm'],
        if (desktopHealth['liveHeartRateTimestampMs'] is num)
          'liveHeartRateTimestampMs': desktopHealth['liveHeartRateTimestampMs'],
        if (desktopHealth['liveHeartRateReceivedAtMs'] is num)
          'liveHeartRateReceivedAtMs':
              desktopHealth['liveHeartRateReceivedAtMs'],
        'liveHeartRateSpeculative':
            desktopHealth['liveHeartRateSpeculative'] == true,
        if (desktopHealth['watchWorkoutTriggerStatus'] is String)
          'watchWorkoutTriggerStatus':
              desktopHealth['watchWorkoutTriggerStatus'],
        'healthSyncCompletedAtMs': ?desktopSyncCompletedAtMs,
      },
      if (desktopSleep != null) ...{
        'sleepPresent': true,
        'sleepObservedAt': desktopHealth!['updatedAtMs'] ?? 0,
        'sleepSessionStartMs': desktopSleep['sessionStartMs'],
        'sleepSessionEndMs': desktopSleep['sessionEndMs'],
        'sleepAsleepMinutes': desktopSleep['asleepMinutes'],
        'sleepAwakeMinutes': desktopSleep['awakeMinutes'],
        'sleepCoreMinutes': desktopSleep['coreMinutes'],
        'sleepDeepMinutes': desktopSleep['deepMinutes'],
        'sleepRemMinutes': desktopSleep['remMinutes'],
        'sleepUnspecifiedMinutes':
            desktopSleep['unspecifiedMinutes'] ??
            desktopSleep['asleepUnspecifiedMinutes'] ??
            0,
        'sleepInBedPresent': desktopSleep['inBedPresent'] == true,
        if (desktopSleep['inBedMinutes'] != null)
          'sleepInBedMinutes': desktopSleep['inBedMinutes'],
        'sleepWindowMinutes': desktopSleep['windowMinutes'],
        'sleepMaskedUnionMinutes': desktopSleep['maskedUnionMinutes'],
        'sleepWindowUncoveredMinutes': desktopSleep['uncoveredMinutes'] ?? 0,
        'sleepStageOverlapMinutes': desktopSleep['overlapMinutes'] ?? 0,
        'sleepDayBoundaryHour': desktopSleep['sleepDayBoundaryHour'] ?? 18,
        if (desktopSleep['wakeDate'] is String)
          'sleepWakeDate': desktopSleep['wakeDate'],
        if (desktopSleep['boundaryStartDate'] is String)
          'sleepBoundaryStartDate': desktopSleep['boundaryStartDate'],
      },
    };
  }

  Map<String, dynamic> _buildDomainMetadataPayload(
    Map<String, dynamic> snapshot, {
    required bool ready,
    required String pairId,
    required _ProjectedDomainMetadata domains,
  }) {
    final watchAppsMeta = domains.watchApps;
    final watchStorageMeta = domains.watchStorage;
    final watchAppPrefsMeta = domains.watchAppPrefs;
    final watchAppInstallMeta = domains.watchAppInstall;
    final watchProfilesMeta = domains.watchProfiles;
    final watchConnectivityMeta = domains.watchConnectivity;
    final watchAccountsMeta = domains.watchAccounts;
    final watchAccountSyncMeta = domains.watchAccountSync;
    final watchWalletMeta = domains.watchWallet;

    return {
      if (ready && watchAppsMeta.seq != null) 'watchAppsSeq': watchAppsMeta.seq,
      if (ready &&
          snapshot['watchAppsObservedAt'] is int &&
          snapshot['watchAppsRevision'] is int) ...{
        'watchAppsObservedAt': snapshot['watchAppsObservedAt'],
        'watchAppsRevision': snapshot['watchAppsRevision'],
        if (snapshot['watchAppsCount'] is int)
          'watchAppsCount': snapshot['watchAppsCount'],
        if (snapshot['watchAppsAvailableSystemCount'] is int)
          'watchAppsAvailableSystemCount':
              snapshot['watchAppsAvailableSystemCount'],
        'watchAppsRemovabilityObserved':
            snapshot['watchAppsRemovabilityObserved'] == true,
        'watchAppsComplete': snapshot['watchAppsComplete'] == true,
        'watchAppsPair': ?watchAppsMeta.pair,
        'watchAppsEpoch': ?watchAppsMeta.epoch,
      },
      if (ready && watchStorageMeta.seq != null)
        'watchStorageSeq': watchStorageMeta.seq,
      if (ready &&
          snapshot['watchStorageObservedAt'] is int &&
          snapshot['watchStorageRevision'] is int) ...{
        'watchStorageObservedAt': snapshot['watchStorageObservedAt'],
        'watchStorageRevision': snapshot['watchStorageRevision'],
        if (snapshot['watchStorageCapacityBytes'] is int)
          'watchStorageCapacityBytes': snapshot['watchStorageCapacityBytes'],
        if (snapshot['watchStorageUsedBytes'] is int)
          'watchStorageUsedBytes': snapshot['watchStorageUsedBytes'],
        if (snapshot['watchStorageAvailableBytes'] is int)
          'watchStorageAvailableBytes': snapshot['watchStorageAvailableBytes'],
        if (snapshot['watchStorageAppCount'] is int)
          'watchStorageAppCount': snapshot['watchStorageAppCount'],
        'watchStoragePair': ?watchStorageMeta.pair,
        'watchStorageEpoch': ?watchStorageMeta.epoch,
      },
      if (ready && watchAppPrefsMeta.seq != null)
        'watchAppPrefsSeq': watchAppPrefsMeta.seq,
      if (ready &&
          snapshot['watchAppPrefsObservedAt'] is int &&
          snapshot['watchAppPrefsRevision'] is int) ...{
        'watchAppPrefsObservedAt': snapshot['watchAppPrefsObservedAt'],
        'watchAppPrefsRevision': snapshot['watchAppPrefsRevision'],
        if (snapshot['watchAppPrefsIconCount'] is int)
          'watchAppPrefsIconCount': snapshot['watchAppPrefsIconCount'],
        if (snapshot['watchAppPrefsFavoritesCount'] is int)
          'watchAppPrefsFavoritesCount':
              snapshot['watchAppPrefsFavoritesCount'],
        'watchAppPrefsAppStoreReady':
            snapshot['watchAppPrefsAppStoreReady'] == true,
        'watchAppPrefsPair': ?watchAppPrefsMeta.pair,
        'watchAppPrefsEpoch': ?watchAppPrefsMeta.epoch,
      },
      if (ready && watchAppInstallMeta.seq != null)
        'watchAppInstallSeq': watchAppInstallMeta.seq,
      if (ready &&
          snapshot['watchAppInstallObservedAt'] is int &&
          snapshot['watchAppInstallRevision'] is int) ...{
        'watchAppInstallObservedAt': snapshot['watchAppInstallObservedAt'],
        'watchAppInstallRevision': snapshot['watchAppInstallRevision'],
        if (snapshot['watchAppInstallState'] is String)
          'watchAppInstallState': snapshot['watchAppInstallState'],
        if (snapshot['watchAppInstallProgress'] is num)
          'watchAppInstallProgress': snapshot['watchAppInstallProgress'],
        if (snapshot['watchAppInstallBundleId'] is String)
          'watchAppInstallBundleId': snapshot['watchAppInstallBundleId'],
        if (snapshot['watchAppInstallInstallId'] is String)
          'watchAppInstallInstallId': snapshot['watchAppInstallInstallId'],
        'watchAppInstallPair': ?watchAppInstallMeta.pair,
        'watchAppInstallEpoch': ?watchAppInstallMeta.epoch,
      },
      if (ready && watchProfilesMeta.seq != null)
        'watchProfilesSeq': watchProfilesMeta.seq,
      if (ready &&
          snapshot['watchProfilesObservedAt'] is int &&
          snapshot['watchProfilesRevision'] is int) ...{
        'watchProfilesObservedAt': snapshot['watchProfilesObservedAt'],
        'watchProfilesRevision': snapshot['watchProfilesRevision'],
        if (snapshot['watchProfilesCount'] is int)
          'watchProfilesCount': snapshot['watchProfilesCount'],
        'watchProfilesPair': ?watchProfilesMeta.pair,
        'watchProfilesEpoch': ?watchProfilesMeta.epoch,
      },
      'watchConnectivitySeq': ?watchConnectivityMeta.seq,
      if (snapshot['watchConnectivityEndpoint'] is String &&
          (snapshot['watchConnectivityEndpoint'] as String).isNotEmpty)
        'watchConnectivityEndpoint': snapshot['watchConnectivityEndpoint'],
      if (pairId.isNotEmpty) ...{
        'watchConnectivityPair': watchConnectivityMeta.pair ?? pairId,
        if (snapshot['watchConnectivityBindingCount'] is int)
          'watchConnectivityBindingCount':
              snapshot['watchConnectivityBindingCount'],
        if (snapshot['watchConnectivityPendingApprovalCount'] is int)
          'watchConnectivityPendingApprovalCount':
              snapshot['watchConnectivityPendingApprovalCount'],
      },
      if (ready &&
          snapshot['watchConnectivityObservedAt'] is int &&
          snapshot['watchConnectivityRevision'] is int) ...{
        'watchConnectivityObservedAt': snapshot['watchConnectivityObservedAt'],
        'watchConnectivityRevision': snapshot['watchConnectivityRevision'],
        'watchConnectivityDaemonReady':
            snapshot['watchConnectivityDaemonReady'] == true,
        if (snapshot['watchConnectivityReachableCount'] is int)
          'watchConnectivityReachableCount':
              snapshot['watchConnectivityReachableCount'],
        'watchConnectivityEpoch': ?watchConnectivityMeta.epoch,
      },
      // Unconditional Companion Apple Account vault metadata (works offline & unpaired).
      'appleAccountSeq': ?domains.appleAccountSeq,
      if (snapshot['appleAccountRevision'] is int)
        'appleAccountRevision': snapshot['appleAccountRevision'],
      if (snapshot['appleAccountUpdatedAt'] is int)
        'appleAccountUpdatedAt': snapshot['appleAccountUpdatedAt'],
      if (snapshot['appleAccountPhase'] is String)
        'appleAccountPhase': snapshot['appleAccountPhase'],
      'appleAccountSignedIn': snapshot['appleAccountSignedIn'] == true,
      'appleAccountHasPendingPrompt':
          ready && snapshot['appleAccountHasPendingPrompt'] == true,
      if (ready && watchAccountsMeta.seq != null)
        'watchAccountsSeq': watchAccountsMeta.seq,
      if (ready &&
          snapshot['watchAccountsObservedAt'] is int &&
          snapshot['watchAccountsRevision'] is int) ...{
        'watchAccountsObservedAt': snapshot['watchAccountsObservedAt'],
        'watchAccountsRevision': snapshot['watchAccountsRevision'],
        'watchAccountsPair': ?watchAccountsMeta.pair,
        'watchAccountsEpoch': ?watchAccountsMeta.epoch,
      },
      if (ready && watchAccountSyncMeta.seq != null)
        'watchAccountSyncSeq': watchAccountSyncMeta.seq,
      if (ready &&
          snapshot['watchAccountSyncObservedAt'] is int &&
          snapshot['watchAccountSyncRevision'] is int) ...{
        'watchAccountSyncObservedAt': snapshot['watchAccountSyncObservedAt'],
        'watchAccountSyncRevision': snapshot['watchAccountSyncRevision'],
        if (snapshot['watchAccountSyncState'] is String)
          'watchAccountSyncState': snapshot['watchAccountSyncState'],
        'watchAccountSyncPair': ?watchAccountSyncMeta.pair,
        'watchAccountSyncEpoch': ?watchAccountSyncMeta.epoch,
      },
      if (ready && watchWalletMeta.seq != null)
        'watchWalletSeq': watchWalletMeta.seq,
      if (ready &&
          snapshot['watchWalletObservedAt'] is int &&
          snapshot['watchWalletRevision'] is int) ...{
        'watchWalletObservedAt': snapshot['watchWalletObservedAt'],
        'watchWalletRevision': snapshot['watchWalletRevision'],
        if (snapshot['watchWalletSyncPhase'] is String)
          'watchWalletSyncPhase': snapshot['watchWalletSyncPhase'],
        'watchWalletReconciled': snapshot['watchWalletReconciled'] == true,
        if (snapshot['watchWalletPassCount'] is int)
          'watchWalletPassCount': snapshot['watchWalletPassCount'],
        'watchWalletPair': ?watchWalletMeta.pair,
        'watchWalletEpoch': ?watchWalletMeta.epoch,
      },
      // Unconditional Watch Readiness metadata (offline probe + live Watch state).
      'watchReadinessSeq': ?domains.watchReadinessSeq,
      'watchReadinessPair': ?domains.watchReadinessPair,
      'watchReadinessEpoch': ?domains.watchReadinessEpoch,
      if (snapshot['watchReadinessRevision'] is int)
        'watchReadinessRevision': snapshot['watchReadinessRevision'],
      if (snapshot['watchReadinessObservedAt'] is int)
        'watchReadinessObservedAt': snapshot['watchReadinessObservedAt'],
      'watchReadinessPasscodeKnown':
          ready && snapshot['watchReadinessPasscodeKnown'] == true,
      if (ready &&
          snapshot['watchReadinessPasscodeKnown'] == true &&
          snapshot['watchReadinessHasPasscodeSet'] is bool)
        'watchReadinessHasPasscodeSet':
            snapshot['watchReadinessHasPasscodeSet'],
      'watchReadinessProxyAck':
          ready && snapshot['watchReadinessProxyAck'] == true,
      if (snapshot['watchReadinessLastProbeAt'] is int)
        'watchReadinessLastProbeAt': snapshot['watchReadinessLastProbeAt'],
    };
  }

  Map<String, dynamic> _buildWatchSettingsPayload(
    Map<String, dynamic> snapshot,
  ) {
    final desktopWatchSettings = _projectWatchSettingsMap(
      snapshot['watchSettings'],
    );
    final flatWatchSettings = _projectFlatWatchSettings(snapshot);
    bool? resolveLegacyNotificationBool(String legacyKey, String wireSetting) {
      if (snapshot[legacyKey] is bool) return snapshot[legacyKey] as bool;
      final flat = snapshot['watchSetting_$wireSetting'];
      if (flat is bool) return flat;
      final nested = desktopWatchSettings?[wireSetting];
      if (nested != null && nested['value'] is bool) {
        return nested['value'] as bool;
      }
      return null;
    }

    return {
      'watchSettings': ?desktopWatchSettings,
      ...flatWatchSettings,
      'watchNotificationIndicator': ?resolveLegacyNotificationBool(
        'watchNotificationIndicator',
        'NOTIFICATION_INDICATOR',
      ),
      'watchShowSummaryWhenLocked': ?resolveLegacyNotificationBool(
        'watchShowSummaryWhenLocked',
        'NOTIFICATION_SHOW_PREVIEWS',
      ),
      'watchTapToShowFullNotification': ?resolveLegacyNotificationBool(
        'watchTapToShowFullNotification',
        'NOTIFICATION_PRIVACY',
      ),
      'watchCoverToMute': ?resolveLegacyNotificationBool(
        'watchCoverToMute',
        'COVER_TO_MUTE',
      ),
    };
  }

  Map<String, dynamic> _buildConnectionPayload({
    required Map<String, dynamic> snapshot,
    required Map capabilities,
    required String phase,
    required String adapter,
    required int epoch,
    required String pairId,
    required bool ready,
    required String? validFaceEpoch,
    required List<Map<String, dynamic>> watches,
    required Map? selected,
    required _ProjectedDomainMetadata domains,
    required _ProjectedFaces faces,
  }) {
    final bluetoothLink =
        phase == 'BLUETOOTH_LINK' || snapshot['pairingStreamOpen'] == true;
    final pairing = capabilities['pairing'] == true;
    final setupPhase = switch (phase) {
      'DISCONNECTING' => 'STOPPING',
      'ACTIVATION_REJECTED' => 'FAILED',
      'OPERATIONAL' => ready ? 'VERIFIED' : 'IDS',
      'PAIRING_SECURITY' || 'PIN_AUTHENTICATION' => 'SECURITY',
      'PIN_DERIVATION' => 'CHECKING_CODE',
      'PIN_AUTHENTICATED' => 'BOND_REQUIRED',
      _ => phase,
    };
    final coreGitRev = snapshot['coreGitRev'] is String
        ? (snapshot['coreGitRev'] as String).trim()
        : '';
    final protocolFingerprint = snapshot['protocolFingerprint'] is String
        ? (snapshot['protocolFingerprint'] as String).trim()
        : '';
    final leLinkSummary = snapshot['leLinkSummary'] is String
        ? (snapshot['leLinkSummary'] as String).trim()
        : '';
    final coreHeader = StringBuffer(
      'Core ${snapshot['coreVersion'] ?? '—'} • API 1',
    );
    if (coreGitRev.isNotEmpty) {
      coreHeader.write(' • rev $coreGitRev');
    }
    if (protocolFingerprint.isNotEmpty) {
      coreHeader.write(' • jar $protocolFingerprint');
    }
    final selectedProduct = selected?['productType'] is String
        ? selected!['productType'] as String
        : null;
    final selectedDisplay = selected?['displayName'] is String
        ? selected!['displayName'] as String
        : null;
    final rawFeatures = capabilities['features'];
    final featuresMap = rawFeatures is Map
        ? rawFeatures
        : const <String, bool>{};
    final softwareUpdateMap = snapshot['softwareUpdate'] is Map
        ? snapshot['softwareUpdate'] as Map
        : null;
    final rawUpdateEpoch = softwareUpdateMap?['epoch'];
    final faceCollectionEpoch =
        validFaceEpoch ?? (rawUpdateEpoch is String ? rawUpdateEpoch : null);

    return {
      'bridgeAvailable': true,
      'identityKnown': true,
      // This backend exposes connection/setup commands only. IDS readiness
      // does not imply that application services have been wired into FFI.
      'features': featuresMap,
      ..._buildHealthAndSleepPayload(snapshot, featuresMap, ready: ready),
      'bluetoothPermission': adapter == 'POWERED_ON',
      'discoveryAvailable': capabilities['discovery'] == true,
      'pairingAvailable': pairing,
      'wifiAvailable': capabilities['wifi'] == true,
      'ownerConfirmationAvailable': capabilities['ownerConfirmation'] == true,
      'adapterSelectionAvailable': capabilities['adapterSelection'] == true,
      'bluetoothAdapters': snapshot['bluetoothAdapters'] is List
          ? snapshot['bluetoothAdapters'] as List
          : const [],
      'selectedAdapterId': snapshot['selectedAdapterId'] is String
          ? snapshot['selectedAdapterId'] as String
          : '',
      'adapterSelectionStatus': snapshot['adapterSelectionStatus'] is String
          ? snapshot['adapterSelectionStatus'] as String
          : '',
      'adapterSelectionError': snapshot['adapterSelectionError'] is String
          ? snapshot['adapterSelectionError'] as String
          : '',
      'adapterSelectionBusy': snapshot['adapterSelectionBusy'] == true,
      'adapterInventoryRefreshing':
          snapshot['adapterInventoryRefreshing'] == true,
      'bluetoothLink': bluetoothLink,
      'hasPair': pairId.isNotEmpty,
      'pairId': pairId,
      'connected': ready,
      'softwareUpdate': snapshot['softwareUpdate'],
      'faceCollectionEpoch': faceCollectionEpoch,
      if (ready && validFaceEpoch != null) 'faceCollectionPair': pairId,
      ..._buildDomainMetadataPayload(
        snapshot,
        ready: ready,
        pairId: pairId,
        domains: domains,
      ),
      if (faces.matches) ...{
        'faceCollectionKnown': true,
        'faceCollectionObservedAt': faces.rawFaces!['time'],
        'faceCollectionComplete': faces.rawFaces!['complete'],
        'faceCollectionOrderKnown': faces.rawFaces!['orderKnown'],
        'faceCollectionSelectionKnown': faces.rawFaces!['selectionKnown'],
        'activeFaceId': faces.rawFaces!['active'],
        'faceCollectionOrder': faces.order,
        'faceCollectionFaces': faces.rows,
        if (faces.catalog != null) ...{
          'faceComplicationCatalog': faces.catalog,
          'faceComplicationCatalogComplete': faces.catalogComplete == true,
        },
      },
      if (snapshot['activationChallengeId'] != null)
        'activationChallengeId': snapshot['activationChallengeId'],
      if (snapshot['activationTitle'] != null)
        'activationTitle': snapshot['activationTitle'],
      if (snapshot['activationMessage'] != null)
        'activationMessage': snapshot['activationMessage'],
      if (snapshot['activationFields'] != null)
        'activationFields': snapshot['activationFields'],
      if (snapshot.containsKey('aboutObservedAt'))
        'aboutObservedAt': snapshot['aboutObservedAt'],
      if (snapshot.containsKey('batteryLevel'))
        'batteryLevel': snapshot['batteryLevel'],
      if (snapshot.containsKey('isCharging'))
        'isCharging': snapshot['isCharging'],
      if (snapshot.containsKey('chargingObserved'))
        'chargingObserved': snapshot['chargingObserved'],
      if (snapshot.containsKey('availableStorageBytes'))
        'availableStorageBytes': snapshot['availableStorageBytes'],
      if (snapshot.containsKey('numberOfApps'))
        'numberOfApps': snapshot['numberOfApps'],
      if (snapshot.containsKey('numberOfSongs'))
        'numberOfSongs': snapshot['numberOfSongs'],
      if (snapshot.containsKey('numberOfPhotos'))
        'numberOfPhotos': snapshot['numberOfPhotos'],
      if (snapshot.containsKey('purgeableSpaceBytes'))
        'purgeableSpaceBytes': snapshot['purgeableSpaceBytes'],
      if (snapshot.containsKey('userDeletableSpaceBytes'))
        'userDeletableSpaceBytes': snapshot['userDeletableSpaceBytes'],
      if (ready &&
          snapshot['serialNumber'] is String &&
          (snapshot['serialNumber'] as String).trim().isNotEmpty)
        'serialNumber': (snapshot['serialNumber'] as String).trim(),
      if (ready &&
          snapshot['bluetoothAddress'] is String &&
          (snapshot['bluetoothAddress'] as String).trim().isNotEmpty)
        'bluetoothAddress': (snapshot['bluetoothAddress'] as String).trim(),
      if (ready &&
          snapshot['wifiAddress'] is String &&
          (snapshot['wifiAddress'] as String).trim().isNotEmpty)
        'wifiAddress': (snapshot['wifiAddress'] as String).trim(),
      if (ready && snapshot['sysdiagnoseObservedAt'] is int) ...{
        'sysdiagnoseObservedAt': snapshot['sysdiagnoseObservedAt'],
        if (snapshot['sysdiagnoseEntryCount'] is int)
          'sysdiagnoseEntryCount': snapshot['sysdiagnoseEntryCount'],
        if (snapshot['sysdiagnoseArchives'] is List)
          'sysdiagnoseArchives': List<String>.unmodifiable(
            (snapshot['sysdiagnoseArchives'] as List)
                .whereType<String>()
                .where(WatchSysdiagnoseInventory.isSafeFilename)
                .take(WatchSysdiagnoseInventory.maxArchives),
          ),
      },
      ..._buildWatchSettingsPayload(snapshot),
      if (snapshot['lastLightsObservedMs'] is int &&
          (snapshot['lastLightsObservedMs'] as int) > 0)
        'lastLightsObservedMs': snapshot['lastLightsObservedMs'],
      if (snapshot['lastLightsPlayed'] is bool)
        'lastLightsPlayed': snapshot['lastLightsPlayed'],
      'operationalEligible':
          snapshot['operationalEligible'] == true && pairId.isNotEmpty,
      'activationConfirmed':
          snapshot['activationConfirmed'] == true && pairId.isNotEmpty,
      'connectionStatus': ready
          ? 'CONNECTED'
          : switch (phase) {
              'CONNECTING' || 'RECONNECTING' => 'CONNECTING',
              'DISCONNECTING' => 'STOPPING',
              'BLUETOOTH_LINK' => 'BLUETOOTH_LINK',
              'PAIRING_SECURITY' ||
              'PIN_DERIVATION' ||
              'PIN_AUTHENTICATION' ||
              'PIN_REQUIRED' => 'CONNECTING',
              'PIN_AUTHENTICATED' => 'BLUETOOTH_LINK',
              _ => 'DISCONNECTED',
            },
      'setupRunning':
          snapshot['operationalEligible'] != true &&
          !const {
            'IDLE',
            'FAILED',
            'BLUETOOTH_LINK',
            'OPERATIONAL',
            'PIN_AUTHENTICATED',
          }.contains(phase),
      'setupPhase': setupPhase,
      'pinRequired':
          pairing && phase == 'PIN_REQUIRED' && snapshot['pinRequired'] == true,
      'discoveredProductType':
          (selectedProduct != null && selectedProduct.isNotEmpty)
          ? selectedProduct
          : (selectedDisplay ?? ''),
      'discoveredWatchOs': selected?['watchOs'] as String? ?? '',
      'productType': pairId.isNotEmpty && snapshot['productType'] is String
          ? snapshot['productType'] as String
          : '',
      'discoveredWatches': watches,
      if (capabilities['strategies'] is List)
        'capabilities': {'strategies': capabilities['strategies']},
      if (snapshot['pairingStrategy'] is int)
        'pairingStrategy': snapshot['pairingStrategy']
      else if (selected?['strategy'] is int)
        'pairingStrategy': selected!['strategy'],
      'backendError': snapshot['error'] is String
          ? snapshot['error'] as String
          : switch (capabilities['pairingUnavailableReason']) {
              'MACOS_PAIRING_BOOTSTRAP_RESTRICTED' =>
                Strings.current.macosPairingBootstrapRestricted,
              'WINDOWS_PAIRING_BOOTSTRAP_RESTRICTED' =>
                Strings.current.windowsPairingBootstrapRestricted,
              'WINDOWS_RAW_HCI_REQUIRED' =>
                Strings.current.windowsRawHciRequired,
              'LINUX_BACKEND_NOT_INSTALLED' =>
                Strings.current.desktopCoreUnavailable,
              _ => '',
            },
      'bridgeJournal':
          '$coreHeader\n'
          'Adapter: $adapter\nPhase: $phase • epoch: $epoch\n'
          'Pairing exchange: ${snapshot['pairingStage'] ?? '—'}\n'
          'Endpoint registered: ${snapshot['pairingEndpointRegistered'] == true} • stream open: ${snapshot['pairingStreamOpen'] == true}\n'
          'Verified setup advertisements: ${watches.length}\n'
          'Pairing available: $pairing • IDS available: ${capabilities['operationalIds'] == true}\n'
          'Pairing restriction: ${capabilities['pairingUnavailableReason'] ?? '—'}\n'
          '${leLinkSummary.isNotEmpty ? 'LE link: $leLinkSummary\n' : ''}'
          'Log file: ${snapshot['logPath'] ?? '—'}\n'
          '${snapshot['error'] is String ? snapshot['error'] as String : ''}\n'
          '${snapshot['journal'] is String ? snapshot['journal'] as String : ''}',
    };
  }

  void _emitOperationStatuses(Map<String, dynamic> snapshot) {
    final rawOperations = snapshot['operationStatuses'];
    if (rawOperations is! List) return;
    for (final entry in rawOperations.take(64)) {
      if (entry is! Map) continue;
      final seq = entry['seq'];
      final requestId = entry['requestId'];
      final status = entry['status'];
      if (seq is! int ||
          seq <= _lastOperationSeq ||
          requestId is! String ||
          !kWatchLowerUuidPattern.hasMatch(requestId) ||
          status is! String ||
          !RustBridgeTransport._validOperationStatuses.contains(status)) {
        continue;
      }
      _lastOperationSeq = seq;
      if (!_closed) {
        final rawOpEpoch = entry['epoch'];
        final validOpEpoch =
            rawOpEpoch is String && kWatchLowerUuidPattern.hasMatch(rawOpEpoch)
            ? rawOpEpoch
            : null;
        _events.add({
          'type': 'operation',
          'data': {
            'requestId': requestId,
            'status': status,
            'epoch': ?validOpEpoch,
          },
        });
      }
    }
  }
}
