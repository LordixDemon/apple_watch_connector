import 'dart:async';
import 'dart:isolate';
import 'package:flutter/foundation.dart';
import 'native_component_preview_codec.dart';
import 'native_component_previews.dart';
import 'native_gallery_collections.dart';
import 'native_indexed_preview_codec.dart';
import 'native_preview_catalog.dart';

/// Persistent worker isolate pool with zero-copy [TransferableTypedData] RGBA
/// transfers, bounded per-worker verified plane LRU caches (with digest
/// affinity), and a dedicated warm shard/metadata worker isolate.
///
/// All background isolate ports and idle shutdown timers run inside [Zone.root]
/// so `FakeAsync` widget tests never observe pending UI timers.
final class NativePreviewWorkerPool {
  static final shared = NativePreviewWorkerPool._();
  NativePreviewWorkerPool._();

  static const _maxWorkers = 2;
  static const _idleTimeout = Duration(seconds: 45);
  static const _maxComponentPlanesPerWorker = 8;
  static const _maxIndexedMapsPerWorker = 12;

  final List<_PixelWorker> _workers = [];
  _ShardWorker? _shardWorker;
  int _nextWorker = 0;

  int _componentPlaneCacheHits = 0;
  int _componentPlaneCacheMisses = 0;
  int _indexedMapCacheHits = 0;
  int _indexedMapCacheMisses = 0;
  int _shardDecodeCount = 0;
  int _shardWorkerSpawnCount = 0;

  @visibleForTesting
  int get componentPlaneCacheHits => _componentPlaneCacheHits;
  @visibleForTesting
  int get componentPlaneCacheMisses => _componentPlaneCacheMisses;
  @visibleForTesting
  int get indexedMapCacheHits => _indexedMapCacheHits;
  @visibleForTesting
  int get indexedMapCacheMisses => _indexedMapCacheMisses;
  @visibleForTesting
  int get shardDecodeCount => _shardDecodeCount;
  @visibleForTesting
  int get shardWorkerSpawnCount => _shardWorkerSpawnCount;

  @visibleForTesting
  void resetStatsForTesting() {
    _componentPlaneCacheHits = 0;
    _componentPlaneCacheMisses = 0;
    _indexedMapCacheHits = 0;
    _indexedMapCacheMisses = 0;
    _shardDecodeCount = 0;
    _shardWorkerSpawnCount = 0;
  }

  Future<({int width, int height, Uint8List rgba})> decodeComponent({
    required Uint8List data,
    required String digest,
    required List<double> colors,
    int? targetWidth,
    bool trustedDigest = false,
  }) async {
    final selected = _selectPixelWorker(
      affinityKey: digest,
      sourceData: data,
      isComponent: true,
      trustedDigest: trustedDigest,
    );
    var worker = selected.worker;
    if (selected.cacheHitCandidate) {
      final hit = await worker.runComponentCached(
        digest: digest,
        colors: colors,
        targetWidth: targetWidth,
      );
      if (hit != null) {
        _componentPlaneCacheHits++;
        worker.rememberComponentDigest(digest, data);
        return hit;
      }
      worker.forgetComponentDigest(digest);
      if (worker.disposed) {
        worker = _selectPixelWorker(
          affinityKey: digest,
          sourceData: data,
          isComponent: true,
          trustedDigest: trustedDigest,
        ).worker;
      }
    }
    _componentPlaneCacheMisses++;
    final result = await worker.runComponentFull(
      data: data,
      digest: digest,
      colors: colors,
      targetWidth: targetWidth,
    );
    worker.rememberComponentDigest(digest, data);
    return result;
  }

  Future<({int width, int height, Uint8List rgba})> decodeIndexed({
    required Uint8List frame,
    required Uint8List map,
    required String digest,
    String? mapDigest,
    bool premultiply = true,
    int? targetWidth,
    bool trustedDigest = false,
  }) async {
    final resolvedMapDigest =
        mapDigest ?? NativeIndexedPreviewCodec.mapDigest(frame);
    final selected = _selectPixelWorker(
      affinityKey: resolvedMapDigest,
      sourceData: map,
      isComponent: false,
      trustedDigest: trustedDigest,
    );
    var worker = selected.worker;
    if (selected.cacheHitCandidate) {
      final hit = await worker.runIndexedCached(
        frame: frame,
        frameDigest: digest,
        mapDigest: resolvedMapDigest,
        premultiply: premultiply,
        targetWidth: targetWidth,
      );
      if (hit != null) {
        _indexedMapCacheHits++;
        worker.rememberIndexedMap(resolvedMapDigest, map);
        return hit;
      }
      worker.forgetIndexedMap(resolvedMapDigest);
      if (worker.disposed) {
        worker = _selectPixelWorker(
          affinityKey: resolvedMapDigest,
          sourceData: map,
          isComponent: false,
          trustedDigest: trustedDigest,
        ).worker;
      }
    }
    _indexedMapCacheMisses++;
    final result = await worker.runIndexedFull(
      frame: frame,
      map: map,
      frameDigest: digest,
      mapDigest: resolvedMapDigest,
      premultiply: premultiply,
      targetWidth: targetWidth,
    );
    worker.rememberIndexedMap(resolvedMapDigest, map);
    return result;
  }

  Future<NativePreviewIndex> decodeConfiguredIndex(Uint8List bytes) {
    _shardDecodeCount++;
    return _ensureShardWorker().run<NativePreviewIndex>([
      _ShardOp.configuredIndex.index,
      TransferableTypedData.fromList([bytes]),
    ]);
  }

  Future<Map<String, String>> decodeConfiguredShard(
    NativePreviewShardRequest request,
  ) {
    _shardDecodeCount++;
    final ref = request.reference;
    return _ensureShardWorker().run<Map<String, String>>([
      _ShardOp.configuredShard.index,
      TransferableTypedData.fromList([request.bytes]),
      ref.prefix,
      ref.asset,
      ref.count,
      ref.bytes,
    ]);
  }

  Future<NativeComponentShardIndex> decodeComponentShardIndex(Uint8List bytes) {
    _shardDecodeCount++;
    return _ensureShardWorker().run<NativeComponentShardIndex>([
      _ShardOp.componentIndex.index,
      TransferableTypedData.fromList([bytes]),
    ]);
  }

  Future<Map<String, NativeComponentPreviewDefinition>> decodeComponentShard({
    required Uint8List bytes,
    required String expectedPrefix,
    required String expectedSha256,
    required int expectedCount,
    required int expectedBytes,
  }) {
    _shardDecodeCount++;
    return _ensureShardWorker()
        .run<Map<String, NativeComponentPreviewDefinition>>([
          _ShardOp.componentShard.index,
          TransferableTypedData.fromList([bytes]),
          expectedPrefix,
          expectedSha256,
          expectedCount,
          expectedBytes,
        ]);
  }

  Future<List<DecodedNativeGallerySection>> decodeGalleryCollections({
    required Uint8List bytes,
    required Map<String, NativeGalleryFamilyMeta> families,
  }) {
    _shardDecodeCount++;
    return _ensureShardWorker().run<List<DecodedNativeGallerySection>>([
      _ShardOp.galleryCollections.index,
      TransferableTypedData.fromList([bytes]),
      families,
    ]);
  }

  _ShardWorker _ensureShardWorker() {
    final existing = _shardWorker;
    if (existing != null && !existing.disposed) return existing;
    _shardWorkerSpawnCount++;
    final created = _ShardWorker(
      onIdleDisposed: (dead) {
        if (identical(_shardWorker, dead)) _shardWorker = null;
      },
    );
    _shardWorker = created;
    return created;
  }

  ({_PixelWorker worker, bool cacheHitCandidate}) _selectPixelWorker({
    required String affinityKey,
    required Uint8List sourceData,
    required bool isComponent,
    required bool trustedDigest,
  }) {
    _workers.removeWhere((w) => w.disposed);
    bool hasCached(_PixelWorker w) => isComponent
        ? w.hasComponentDigest(
            affinityKey,
            sourceData,
            trustedDigest: trustedDigest,
          )
        : w.hasIndexedMap(
            affinityKey,
            sourceData,
            trustedDigest: trustedDigest,
          );

    // 1. Strongest preference: affinity worker already holding this verified
    // plane/map that is idle or lightly loaded (inFlight <= 1).
    _PixelWorker? busyAffinity;
    for (final w in _workers) {
      if (!hasCached(w)) continue;
      if (w.inFlight == 0) return (worker: w, cacheHitCandidate: true);
      if (w.inFlight <= 1 && busyAffinity == null) {
        busyAffinity = w;
      }
    }
    if (busyAffinity != null) {
      return (worker: busyAffinity, cacheHitCandidate: true);
    }

    // 2. Otherwise prefer any idle already-spawned worker.
    for (final w in _workers) {
      if (w.inFlight == 0) return (worker: w, cacheHitCandidate: false);
    }

    // 3. Spawn up to _maxWorkers workers when all existing ones are busy.
    if (_workers.length < _maxWorkers) {
      final w = _PixelWorker(onIdleDisposed: (dead) => _workers.remove(dead));
      _workers.add(w);
      return (worker: w, cacheHitCandidate: false);
    }

    // 4. All workers busy: still prefer affinity worker if one holds the key.
    for (final w in _workers) {
      if (hasCached(w)) return (worker: w, cacheHitCandidate: true);
    }

    final chosen = _workers[_nextWorker++ % _workers.length];
    return (worker: chosen, cacheHitCandidate: false);
  }
}

enum _PixelOp { componentFull, componentCached, indexedFull, indexedCached }

enum _ShardOp {
  configuredIndex,
  configuredShard,
  componentIndex,
  componentShard,
  galleryCollections,
}

const _statusOk = 0;
const _statusCacheMiss = 1;
const _statusFormatError = 2;
const _statusError = 3;

final class _PixelWorker {
  final void Function(_PixelWorker) onIdleDisposed;
  _PixelWorker({required this.onIdleDisposed});

  Future<SendPort>? _ready;
  Isolate? _isolate;
  ReceivePort? _receive;
  ReceivePort? _exitPort;
  final Map<int, Completer<({int width, int height, Uint8List rgba})?>>
  _pending = {};
  final Map<String, WeakReference<Uint8List>> _knownComponentDigests = {};
  final Map<String, WeakReference<Uint8List>> _knownIndexedMaps = {};
  int _startingInFlight = 0;
  int _nextId = 1;
  Timer? _idleTimer;
  bool disposed = false;

  int get inFlight => _pending.length + _startingInFlight;

  bool hasComponentDigest(
    String digest,
    Uint8List data, {
    required bool trustedDigest,
  }) {
    final ref = _knownComponentDigests[digest];
    if (ref == null) return false;
    return trustedDigest || identical(ref.target, data);
  }

  void rememberComponentDigest(String digest, Uint8List data) {
    _knownComponentDigests.remove(digest);
    _knownComponentDigests[digest] = WeakReference(data);
    while (_knownComponentDigests.length >
        NativePreviewWorkerPool._maxComponentPlanesPerWorker) {
      _knownComponentDigests.remove(_knownComponentDigests.keys.first);
    }
  }

  void forgetComponentDigest(String digest) =>
      _knownComponentDigests.remove(digest);

  bool hasIndexedMap(
    String mapDigest,
    Uint8List map, {
    required bool trustedDigest,
  }) {
    final ref = _knownIndexedMaps[mapDigest];
    if (ref == null) return false;
    return trustedDigest || identical(ref.target, map);
  }

  void rememberIndexedMap(String mapDigest, Uint8List map) {
    _knownIndexedMaps.remove(mapDigest);
    _knownIndexedMaps[mapDigest] = WeakReference(map);
    while (_knownIndexedMaps.length >
        NativePreviewWorkerPool._maxIndexedMapsPerWorker) {
      _knownIndexedMaps.remove(_knownIndexedMaps.keys.first);
    }
  }

  void forgetIndexedMap(String mapDigest) =>
      _knownIndexedMaps.remove(mapDigest);

  Future<SendPort> _ensureStarted() {
    if (_ready != null) return _ready!;
    // Create the shared readiness completer and run port setup/idle timers in
    // Zone.root so widget tests running inside FakeAsync never trap `_ready`
    // in a dead test zone or observe background isolate timers as pending UI timers.
    final completer = Zone.root.run(Completer<SendPort>.new);
    _ready = completer.future;
    Zone.root.run(() async {
      try {
        final receive = ReceivePort();
        final exitPort = ReceivePort();
        _receive = receive;
        _exitPort = exitPort;
        exitPort.listen((_) {
          _ready = null;
          if (!completer.isCompleted) {
            completer.completeError(
              const FormatException('Preview worker exited unexpectedly.'),
            );
          }
          _disposeNow();
        });
        final isolate = await Isolate.spawn(
          _pixelWorkerMain,
          receive.sendPort,
          onExit: exitPort.sendPort,
          debugName: 'NativePreviewWorker',
        );
        if (disposed) {
          isolate.kill(priority: Isolate.immediate);
          return;
        }
        _isolate = isolate;
        receive.listen((Object? message) {
          if (message is SendPort) {
            if (!completer.isCompleted) completer.complete(message);
            return;
          }
          if (message is List && message.length == 5) {
            final id = message[0] as int;
            final req = _pending.remove(id);
            if (req != null) {
              final status = message[1] as int;
              if (status == _statusOk) {
                final width = message[2] as int;
                final height = message[3] as int;
                final transfer = message[4] as TransferableTypedData;
                req.complete((
                  width: width,
                  height: height,
                  rgba: transfer.materialize().asUint8List(),
                ));
              } else if (status == _statusCacheMiss) {
                req.complete(null);
              } else {
                final detail =
                    message[4] as String? ?? 'Preview decode failed.';
                req.completeError(
                  status == _statusFormatError
                      ? FormatException(detail)
                      : StateError(detail),
                );
              }
            }
            _scheduleIdleShutdown();
          }
        });
      } catch (error, stack) {
        _ready = null;
        if (!completer.isCompleted) completer.completeError(error, stack);
        _disposeNow();
      }
    });
    return _ready!;
  }

  Future<({int width, int height, Uint8List rgba})> runComponentFull({
    required Uint8List data,
    required String digest,
    required List<double> colors,
    required int? targetWidth,
  }) async {
    final res = await _send([
      _PixelOp.componentFull.index,
      TransferableTypedData.fromList([data]),
      null,
      digest,
      null,
      colors,
      true,
      targetWidth,
    ]);
    return res!;
  }

  Future<({int width, int height, Uint8List rgba})?> runComponentCached({
    required String digest,
    required List<double> colors,
    required int? targetWidth,
  }) => _send([
    _PixelOp.componentCached.index,
    null,
    null,
    digest,
    null,
    colors,
    true,
    targetWidth,
  ]);

  Future<({int width, int height, Uint8List rgba})> runIndexedFull({
    required Uint8List frame,
    required Uint8List map,
    required String frameDigest,
    required String mapDigest,
    required bool premultiply,
    required int? targetWidth,
  }) async {
    final res = await _send([
      _PixelOp.indexedFull.index,
      TransferableTypedData.fromList([frame]),
      TransferableTypedData.fromList([map]),
      frameDigest,
      mapDigest,
      null,
      premultiply,
      targetWidth,
    ]);
    return res!;
  }

  Future<({int width, int height, Uint8List rgba})?> runIndexedCached({
    required Uint8List frame,
    required String frameDigest,
    required String mapDigest,
    required bool premultiply,
    required int? targetWidth,
  }) => _send([
    _PixelOp.indexedCached.index,
    TransferableTypedData.fromList([frame]),
    null,
    frameDigest,
    mapDigest,
    null,
    premultiply,
    targetWidth,
  ]);

  Future<({int width, int height, Uint8List rgba})?> _send(
    List<Object?> body,
  ) async {
    _idleTimer?.cancel();
    _idleTimer = null;
    _startingInFlight++;
    final SendPort port;
    try {
      port = await _ensureStarted();
    } finally {
      _startingInFlight--;
    }
    if (disposed) {
      throw const FormatException('Preview worker disposed.');
    }
    final id = _nextId++;
    final completer = Completer<({int width, int height, Uint8List rgba})?>();
    _pending[id] = completer;
    port.send([id, ...body]);
    return completer.future;
  }

  void _scheduleIdleShutdown() {
    if (_pending.isNotEmpty || _startingInFlight > 0 || disposed) return;
    _idleTimer?.cancel();
    _idleTimer = Zone.root.createTimer(
      NativePreviewWorkerPool._idleTimeout,
      () {
        if (_pending.isEmpty && _startingInFlight == 0 && !disposed) {
          _disposeNow();
        }
      },
    );
  }

  void _disposeNow() {
    if (disposed) return;
    disposed = true;
    _idleTimer?.cancel();
    _idleTimer = null;
    _receive?.close();
    _receive = null;
    _exitPort?.close();
    _exitPort = null;
    _isolate?.kill(priority: Isolate.immediate);
    _isolate = null;
    _knownComponentDigests.clear();
    _knownIndexedMaps.clear();
    for (final c in _pending.values) {
      if (!c.isCompleted) {
        c.completeError(const FormatException('Preview worker closed.'));
      }
    }
    _pending.clear();
    onIdleDisposed(this);
  }
}

final class _ShardWorker {
  final void Function(_ShardWorker) onIdleDisposed;
  _ShardWorker({required this.onIdleDisposed});

  Future<SendPort>? _ready;
  Isolate? _isolate;
  ReceivePort? _receive;
  ReceivePort? _exitPort;
  final Map<int, Completer<Object?>> _pending = {};
  int _startingInFlight = 0;
  int _nextId = 1;
  Timer? _idleTimer;
  bool disposed = false;

  Future<SendPort> _ensureStarted() {
    if (_ready != null) return _ready!;
    final completer = Zone.root.run(Completer<SendPort>.new);
    _ready = completer.future;
    Zone.root.run(() async {
      try {
        final receive = ReceivePort();
        final exitPort = ReceivePort();
        _receive = receive;
        _exitPort = exitPort;
        exitPort.listen((_) {
          _ready = null;
          if (!completer.isCompleted) {
            completer.completeError(
              const FormatException(
                'Preview shard worker exited unexpectedly.',
              ),
            );
          }
          _disposeNow();
        });
        final isolate = await Isolate.spawn(
          _shardWorkerMain,
          receive.sendPort,
          onExit: exitPort.sendPort,
          debugName: 'NativePreviewShardWorker',
        );
        if (disposed) {
          isolate.kill(priority: Isolate.immediate);
          return;
        }
        _isolate = isolate;
        receive.listen((Object? message) {
          if (message is SendPort) {
            if (!completer.isCompleted) completer.complete(message);
            return;
          }
          if (message is List && message.length == 3) {
            final id = message[0] as int;
            final req = _pending.remove(id);
            if (req != null) {
              final status = message[1] as int;
              if (status == _statusOk) {
                req.complete(message[2]);
              } else {
                final detail = message[2] as String? ?? 'Shard decode failed.';
                req.completeError(
                  status == _statusFormatError
                      ? FormatException(detail)
                      : StateError(detail),
                );
              }
            }
            _scheduleIdleShutdown();
          }
        });
      } catch (error, stack) {
        _ready = null;
        if (!completer.isCompleted) completer.completeError(error, stack);
        _disposeNow();
      }
    });
    return _ready!;
  }

  Future<T> run<T>(List<Object?> body) async {
    _idleTimer?.cancel();
    _idleTimer = null;
    _startingInFlight++;
    final SendPort port;
    try {
      port = await _ensureStarted();
    } finally {
      _startingInFlight--;
    }
    if (disposed) {
      throw const FormatException('Preview shard worker disposed.');
    }
    final id = _nextId++;
    final completer = Completer<Object?>();
    _pending[id] = completer;
    port.send([id, ...body]);
    return (await completer.future) as T;
  }

  void _scheduleIdleShutdown() {
    if (_pending.isNotEmpty || _startingInFlight > 0 || disposed) return;
    _idleTimer?.cancel();
    _idleTimer = Zone.root.createTimer(
      NativePreviewWorkerPool._idleTimeout,
      () {
        if (_pending.isEmpty && _startingInFlight == 0 && !disposed) {
          _disposeNow();
        }
      },
    );
  }

  void _disposeNow() {
    if (disposed) return;
    disposed = true;
    _idleTimer?.cancel();
    _idleTimer = null;
    _receive?.close();
    _receive = null;
    _exitPort?.close();
    _exitPort = null;
    _isolate?.kill(priority: Isolate.immediate);
    _isolate = null;
    for (final c in _pending.values) {
      if (!c.isCompleted) {
        c.completeError(const FormatException('Preview shard worker closed.'));
      }
    }
    _pending.clear();
    onIdleDisposed(this);
  }
}

void _pixelWorkerMain(SendPort mainPort) {
  final inbox = ReceivePort();
  mainPort.send(inbox.sendPort);
  final componentCache = <String, PreparedNativeComponentPlane>{};
  final indexedMapCache = <String, PreparedNativeIndexedMap>{};

  void cacheComponent(String digest, PreparedNativeComponentPlane plane) {
    componentCache.remove(digest);
    componentCache[digest] = plane;
    while (componentCache.length >
        NativePreviewWorkerPool._maxComponentPlanesPerWorker) {
      componentCache.remove(componentCache.keys.first);
    }
  }

  void cacheIndexedMap(String mapDigest, PreparedNativeIndexedMap map) {
    indexedMapCache.remove(mapDigest);
    indexedMapCache[mapDigest] = map;
    while (indexedMapCache.length >
        NativePreviewWorkerPool._maxIndexedMapsPerWorker) {
      indexedMapCache.remove(indexedMapCache.keys.first);
    }
  }

  inbox.listen((Object? raw) {
    if (raw is! List || raw.length != 9) return;
    final id = raw[0] as int;
    final op = _PixelOp.values[raw[1] as int];
    final a = raw[2] as TransferableTypedData?;
    final b = raw[3] as TransferableTypedData?;
    final digest = raw[4] as String;
    final mapDigest = raw[5] as String?;
    final colors = raw[6] as List<double>?;
    final premultiply = raw[7] as bool;
    final targetWidth = raw[8] as int?;
    try {
      final ({int width, int height, Uint8List rgba}) result;
      switch (op) {
        case _PixelOp.componentFull:
          final prepared = NativeComponentPreviewCodec.prepare(
            a!.materialize().asUint8List(),
            digest,
          );
          result = NativeComponentPreviewCodec.evaluate(
            prepared,
            colors!,
            targetWidth: targetWidth,
          );
          cacheComponent(digest, prepared);
        case _PixelOp.componentCached:
          final prepared = componentCache.remove(digest);
          if (prepared == null) {
            mainPort.send([id, _statusCacheMiss, 0, 0, null]);
            return;
          }
          componentCache[digest] = prepared;
          result = NativeComponentPreviewCodec.evaluate(
            prepared,
            colors!,
            targetWidth: targetWidth,
          );
        case _PixelOp.indexedFull:
          final frameBytes = a!.materialize().asUint8List();
          final mapBytes = b!.materialize().asUint8List();
          final expectedMapDigest =
              mapDigest ?? NativeIndexedPreviewCodec.mapDigest(frameBytes);
          final preparedMap = NativeIndexedPreviewCodec.prepareMap(
            mapBytes,
            expectedMapDigest,
          );
          result = NativeIndexedPreviewCodec.decodeWithPreparedMap(
            frameBytes,
            digest,
            preparedMap,
            expectedMapDigest,
            premultiply: premultiply,
            targetWidth: targetWidth,
          );
          cacheIndexedMap(expectedMapDigest, preparedMap);
        case _PixelOp.indexedCached:
          final preparedMap = indexedMapCache.remove(mapDigest);
          if (preparedMap == null) {
            mainPort.send([id, _statusCacheMiss, 0, 0, null]);
            return;
          }
          indexedMapCache[mapDigest!] = preparedMap;
          result = NativeIndexedPreviewCodec.decodeWithPreparedMap(
            a!.materialize().asUint8List(),
            digest,
            preparedMap,
            mapDigest,
            premultiply: premultiply,
            targetWidth: targetWidth,
          );
      }
      mainPort.send([
        id,
        _statusOk,
        result.width,
        result.height,
        TransferableTypedData.fromList([result.rgba]),
      ]);
    } on FormatException catch (error) {
      mainPort.send([id, _statusFormatError, 0, 0, error.message]);
    } catch (error) {
      mainPort.send([id, _statusError, 0, 0, error.toString()]);
    }
  });
}

void _shardWorkerMain(SendPort mainPort) {
  final inbox = ReceivePort();
  mainPort.send(inbox.sendPort);

  inbox.listen((Object? raw) {
    if (raw is! List || raw.length < 3) return;
    final id = raw[0] as int;
    final op = _ShardOp.values[raw[1] as int];
    final transfer = raw[2] as TransferableTypedData;
    try {
      final bytes = transfer.materialize().asUint8List();
      final Object result = switch (op) {
        _ShardOp.configuredIndex => NativePreviewIndex.decode(bytes),
        _ShardOp.configuredShard => decodeNativePreviewShard(
          NativePreviewShardRequest(
            NativePreviewShard(
              raw[3] as String,
              raw[4] as String,
              raw[5] as int,
              raw[6] as int,
            ),
            bytes,
          ),
        ),
        _ShardOp.componentIndex => NativeComponentPreviews.decodeShardIndex(
          bytes,
        ),
        _ShardOp.componentShard => NativeComponentPreviews.decodeShard(
          bytes,
          expectedPrefix: raw[3] as String,
          expectedSha256: raw[4] as String,
          expectedCount: raw[5] as int,
          expectedBytes: raw[6] as int,
        ),
        _ShardOp.galleryCollections =>
          NativeGalleryCollections.decodeRawSectionsFromBytes(
            bytes,
            (raw[3] as Map).cast<String, NativeGalleryFamilyMeta>(),
          ),
      };
      mainPort.send([id, _statusOk, result]);
    } on FormatException catch (error) {
      mainPort.send([id, _statusFormatError, error.message]);
    } catch (error) {
      mainPort.send([id, _statusError, error.toString()]);
    }
  });
}
