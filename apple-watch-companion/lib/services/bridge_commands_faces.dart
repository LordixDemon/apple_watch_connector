part of 'bridge_commands.dart';

extension _BridgeFaceCommandImpl on BridgeCommands {
  Future<({String status, String? requestId})> _setNativeMonogramImpl(
    String text,
    NativeMonogramMirror baseline,
  ) async {
    if (!NativeMonogramTextRules.valid(text) ||
        monogramMirror == null ||
        !baseline.sameBaseline(monogramMirror!) ||
        !baseline.canWrite(DateTime.now().millisecondsSinceEpoch) ||
        !_sameConnectedPairEpoch(baseline.pair, baseline.epoch)) {
      return (status: 'REJECTED', requestId: null);
    }
    return _invokeNativeRequest(
      'setNativeMonogram',
      {
        'pairId': baseline.pair,
        'epoch': baseline.epoch,
        'revision': baseline.revision,
        'text': text,
      },
      isStaleAfterCall: (_) =>
          !_sameConnectedPairEpoch(baseline.pair, baseline.epoch),
    );
  }

  Future<({String status, String? requestId})> _setNativePigmentVisibilityImpl(
    Map<String, bool> changes, {
    required NativePigmentBaseline baseline,
  }) async {
    if (baseline is! NativePigmentMirror ||
        baseline.automatic?.known != true ||
        pigmentMirror == null ||
        !samePigmentBaseline(baseline, pigmentMirror!) ||
        !baseline.canWrite(DateTime.now().millisecondsSinceEpoch) ||
        !baseline.connected ||
        !baseline.known ||
        !_sameConnectedPairEpoch(baseline.pair, baseline.epoch) ||
        changes.isEmpty ||
        changes.length > 1023 ||
        changes.keys.any(
          (name) =>
              name.isEmpty ||
              name.length > 256 ||
              name.contains(':') ||
              kWatchControlCharsPattern.hasMatch(name),
        )) {
      return (status: 'REJECTED', requestId: null);
    }
    return _invokeNativeRequest(
      'setNativePigmentVisibility',
      {
        'pairId': baseline.pair,
        'epoch': baseline.epoch,
        'sourceTimestamp': baseline.sourceTimestamp,
        'expectedNames': baseline.names,
        'automaticTimestamp': baseline.automatic!.sourceTimestamp,
        'expectedAutomaticNames': baseline.automatic!.names,
        'changes': Map<String, bool>.of(changes),
      },
      isStaleAfterCall: (status) =>
          status == 'QUEUED' &&
          !_sameConnectedPairEpoch(baseline.pair, baseline.epoch),
    );
  }

  Future<String> _refreshFaceCollectionImpl() async {
    try {
      final receipt = await invokeBridgeMethod('refreshFaceCollection');
      nativeFaceRequestId = _readNativeRequestId(receipt);
      return receipt is Map && receipt['status'] is String
          ? receipt['status'] as String
          : 'UNAVAILABLE';
    } on MissingPluginException {
      return 'UNAVAILABLE';
    } on PlatformException catch (e) {
      return _statusFromPlatformException(e);
    }
  }

  Future<({String status, String? faceId})> _selectNativeFaceImpl(
    String faceId,
  ) => _queueNativeFace('setActiveFace', {'faceId': faceId});

  Future<({String status, String? faceId})> _duplicateNativeFaceImpl(
    String source,
  ) => _queueNativeFace('duplicateNativeFace', {'sourceFaceId': source});

  Future<({String status, String? faceId})> _removeNativeFaceImpl(String id) =>
      _queueNativeFace('removeNativeFace', {'faceId': id});

  Future<({String status, String? faceId})> _reorderNativeFacesImpl(
    List<String> ids,
  ) => _queueNativeFace('reorderNativeFaces', {'faceIds': ids});

  Future<({String status, String? faceId})> _updateNativeFaceImpl(
    String id,
    Uint8List configuration,
  ) => _queueNativeFace('updateNativeFace', {
    'faceId': id,
    'configuration': configuration,
  });

  Future<({String status, String? faceId})> _addNativeFaceImpl(
    Uint8List archive,
  ) => _stageNativeFace(archive);

  Future<({String status, String? faceId})> _replaceNativeFaceResourcesImpl(
    String id,
    Uint8List archive,
    String baselineHash,
  ) => _stageNativeFace(archive, faceId: id, baselineHash: baselineHash);

  Future<({String status, String? faceId})> _stageNativeFace(
    Uint8List archive, {
    String? faceId,
    String? baselineHash,
  }) async {
    if (faceId == null && archive.length <= 128 * 1024) {
      return _queueNativeFace('addNativeFace', {'archive': archive});
    }
    if (archive.length > 16 * 1024 * 1024 ||
        faceCollection.pair == null ||
        faceCollection.epoch == null) {
      return (status: 'REJECTED', faceId: null);
    }
    final pair = faceCollection.pair!, epoch = faceCollection.epoch!;
    String? upload;
    bool queued = false;
    try {
      final start = await invokeBridgeMethod('beginNativeFaceImport', {
        'pairId': pair,
        'epoch': epoch,
        'total': archive.length,
        'faceId': ?faceId,
        'baselineHash': ?baselineHash,
      });
      if (start is! Map ||
          start['status'] != 'UPLOADING' ||
          start['uploadId'] is! String) {
        return (status: 'UNAVAILABLE', faceId: null);
      }
      upload = start['uploadId'] as String;
      var offset = 0;
      while (offset < archive.length) {
        if (!_sameConnectedPairEpoch(pair, epoch)) {
          return (status: 'UNAVAILABLE', faceId: null);
        }
        final end = (offset + 65536).clamp(0, archive.length);
        final result = await invokeBridgeMethod('appendNativeFaceImport', {
          'pairId': pair,
          'epoch': epoch,
          'uploadId': upload,
          'offset': offset,
          'chunk': Uint8List.sublistView(archive, offset, end),
        });
        if (result is! Map ||
            result['status'] != 'UPLOADING' ||
            result['offset'] != end) {
          return (status: 'REJECTED', faceId: null);
        }
        offset = end;
      }
      final result = await _queueNativeFace('finishNativeFaceImport', {
        'pairId': pair,
        'epoch': epoch,
        'uploadId': upload,
      });
      queued = result.status == 'QUEUED' || result.status == 'UNKNOWN';
      return result;
    } on PlatformException catch (e) {
      return (status: _statusFromPlatformException(e), faceId: null);
    } on MissingPluginException {
      return (status: 'UNAVAILABLE', faceId: null);
    } finally {
      if (upload != null && !queued) {
        try {
          await invokeBridgeMethod('cancelNativeFaceImport', {
            'uploadId': upload,
          });
        } on PlatformException {
          // Bridge also expires incomplete transfers.
        } on MissingPluginException {
          // Bridge channel unavailable on non-Android hosts or unit tests.
        }
      }
    }
  }

  Future<Uint8List?> _exportNativeFaceImpl(
    String id,
    String pair,
    String epoch,
  ) async {
    try {
      final bytes = BytesBuilder(copy: false);
      String? hash;
      int? total;
      do {
        if (!_sameConnectedPairEpoch(pair, epoch)) return null;
        final value = await invokeBridgeMethod('exportNativeFace', {
          'faceId': id,
          'pairId': pair,
          'epoch': epoch,
          'offset': bytes.length,
          'sha256': ?hash,
        });
        if (value is! Map ||
            value['status'] != 'EXPORTED' ||
            value['archive'] is! Uint8List ||
            value['offset'] != bytes.length ||
            value['total'] is! int ||
            value['sha256'] is! String) {
          return null;
        }
        final chunk = value['archive'] as Uint8List;
        final reportedTotal = value['total'] as int;
        if (chunk.isEmpty ||
            chunk.length > 65536 ||
            reportedTotal < 1 ||
            reportedTotal > 16 * 1024 * 1024 ||
            total != null && total != reportedTotal ||
            hash != null && hash != value['sha256']) {
          return null;
        }
        hash = value['sha256'] as String;
        total = reportedTotal;
        if (bytes.length + chunk.length > total) return null;
        bytes.add(chunk);
      } while (bytes.length < total);
      final result = bytes.takeBytes();
      if (sha256.convert(result).toString() == hash) {
        return result;
      }
    } on PlatformException {
      return null;
    } on MissingPluginException {
      return null;
    }
    return null;
  }

  Future<({String status, String? faceId})> _queueNativeFace(
    String method,
    Map<String, dynamic> args,
  ) async {
    try {
      final receipt = await invokeBridgeMethod(method, args);
      if (receipt is Map && receipt['status'] is String) {
        nativeFaceRequestId = _readNativeRequestId(receipt);
        return (
          status: receipt['status'] as String,
          faceId: BridgeCommands._readUuid(receipt['faceId']),
        );
      }
    } on MissingPluginException {
      return (status: 'UNAVAILABLE', faceId: null);
    } on PlatformException catch (e) {
      return (status: _statusFromPlatformException(e), faceId: null);
    }
    return (status: 'UNAVAILABLE', faceId: null);
  }
}
