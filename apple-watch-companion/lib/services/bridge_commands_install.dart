part of 'bridge_commands.dart';

extension _BridgeInstallCommandImpl on BridgeCommands {
  Future<
    ({
      String status,
      String? uploadId,
      int? byteOffset,
      int? totalBytes,
      String? errorCode,
      String? detail,
    })
  >
  _beginWatchAppUploadImpl({
    required String pairId,
    required String epoch,
    required int totalBytes,
    required String sha256,
  }) {
    ({
      String status,
      String? uploadId,
      int? byteOffset,
      int? totalBytes,
      String? errorCode,
      String? detail,
    })
    fail(String status, String? errorCode, String? detail) => (
      status: status,
      uploadId: null,
      byteOffset: null,
      totalBytes: null,
      errorCode: errorCode,
      detail: detail,
    );
    if (pairId.isEmpty ||
        epoch.isEmpty ||
        totalBytes < 1 ||
        totalBytes > 128 * 1024 * 1024 ||
        !kWatchSha256Pattern.hasMatch(sha256)) {
      return Future.value(fail('REJECTED', 'INVALID_ARGUMENT', null));
    }
    return _invokeMappedReceipt(
      'beginWatchAppUpload',
      {
        'pairId': pairId,
        'epoch': epoch,
        'totalBytes': totalBytes,
        'sha256': sha256,
      },
      onReceipt: (receipt, status) {
        final rawOffset = receipt['byteOffset'];
        final rawTotal = receipt['totalBytes'];
        return (
          status: status,
          uploadId: receipt['uploadId'] is String
              ? receipt['uploadId'] as String
              : null,
          byteOffset: rawOffset is int ? rawOffset : null,
          totalBytes: rawTotal is int ? rawTotal : null,
          errorCode: receipt['errorCode']?.toString(),
          detail: receipt['detail'] is String
              ? receipt['detail'] as String
              : null,
        );
      },
      onFailure: fail,
    );
  }

  Future<
    ({
      String status,
      int? byteOffset,
      int? totalBytes,
      String? errorCode,
      String? detail,
    })
  >
  _appendWatchAppUploadImpl({
    required String pairId,
    required String epoch,
    required String uploadId,
    required int byteOffset,
    required Uint8List chunk,
  }) {
    ({
      String status,
      int? byteOffset,
      int? totalBytes,
      String? errorCode,
      String? detail,
    })
    fail(String status, String? errorCode, String? detail) => (
      status: status,
      byteOffset: null,
      totalBytes: null,
      errorCode: errorCode,
      detail: detail,
    );
    if (pairId.isEmpty ||
        epoch.isEmpty ||
        !kWatchLowerUuidPattern.hasMatch(uploadId) ||
        byteOffset < 0 ||
        chunk.isEmpty ||
        chunk.length > 65536) {
      return Future.value(fail('REJECTED', 'INVALID_CHUNK', null));
    }
    return _invokeMappedReceipt(
      'appendWatchAppUpload',
      {
        'pairId': pairId,
        'epoch': epoch,
        'uploadId': uploadId,
        'byteOffset': byteOffset,
        'chunk': chunk,
      },
      onReceipt: (receipt, status) {
        final rawOffset = receipt['byteOffset'];
        final rawTotal = receipt['totalBytes'];
        return (
          status: status,
          byteOffset: rawOffset is int ? rawOffset : null,
          totalBytes: rawTotal is int ? rawTotal : null,
          errorCode: receipt['errorCode']?.toString(),
          detail: receipt['detail'] is String
              ? receipt['detail'] as String
              : null,
        );
      },
      onFailure: fail,
    );
  }

  Future<
    ({
      String status,
      String? requestId,
      String? uploadId,
      String? bundleId,
      String? displayName,
      String? shortVersion,
      WatchAppProfileUdidStatus? profileUdidStatus,
      String? errorCode,
      String? detail,
    })
  >
  _finishWatchAppUploadImpl({
    required String pairId,
    required String epoch,
    required String uploadId,
    required String sha256,
  }) {
    ({
      String status,
      String? requestId,
      String? uploadId,
      String? bundleId,
      String? displayName,
      String? shortVersion,
      WatchAppProfileUdidStatus? profileUdidStatus,
      String? errorCode,
      String? detail,
    })
    fail(String status, String? errorCode, String? detail) => (
      status: status,
      requestId: null,
      uploadId: null,
      bundleId: null,
      displayName: null,
      shortVersion: null,
      profileUdidStatus: null,
      errorCode: errorCode,
      detail: detail,
    );
    if (pairId.isEmpty ||
        epoch.isEmpty ||
        !kWatchLowerUuidPattern.hasMatch(uploadId) ||
        !kWatchSha256Pattern.hasMatch(sha256)) {
      return Future.value(fail('REJECTED', 'INVALID_ARGUMENT', null));
    }
    return _invokeMappedReceipt(
      'finishWatchAppUpload',
      {
        'pairId': pairId,
        'epoch': epoch,
        'uploadId': uploadId,
        'sha256': sha256,
      },
      onReceipt: (receipt, rawStatus) {
        final requestId = _readNativeRequestId(receipt);
        final stale =
            rawStatus == 'QUEUED' &&
            !_sameActiveDomainSession(_watchAppInstallSession, pairId, epoch);
        return (
          status: stale ? 'UNKNOWN' : rawStatus,
          requestId: requestId,
          uploadId: receipt['uploadId'] is String
              ? receipt['uploadId'] as String
              : uploadId,
          bundleId: receipt['bundleId'] is String
              ? receipt['bundleId'] as String
              : null,
          displayName: receipt['displayName'] is String
              ? receipt['displayName'] as String
              : null,
          shortVersion: receipt['shortVersion'] is String
              ? receipt['shortVersion'] as String
              : null,
          profileUdidStatus: WatchAppProfileUdidStatus.fromWire(
            receipt['profileUdidStatus'],
          ),
          errorCode: receipt['errorCode']?.toString(),
          detail: receipt['detail'] is String
              ? receipt['detail'] as String
              : null,
        );
      },
      onFailure: fail,
    );
  }

  Future<void> _cancelWatchAppUploadImpl(String uploadId) async {
    if (!kWatchLowerUuidPattern.hasMatch(uploadId)) return;
    try {
      await invokeBridgeMethod('cancelWatchAppUpload', {'uploadId': uploadId});
    } on MissingPluginException {
      // Host unavailable.
    } on PlatformException {
      // Host also expires incomplete uploads automatically.
    }
  }

  Future<
    ({
      String status,
      String? requestId,
      String? uploadId,
      String? errorCode,
      String? detail,
    })
  >
  _installWatchAppFromPathImpl({
    required String pairId,
    required String epoch,
    required String filePath,
  }) {
    ({
      String status,
      String? requestId,
      String? uploadId,
      String? errorCode,
      String? detail,
    })
    fail(String status, String? errorCode, String? detail) => (
      status: status,
      requestId: null,
      uploadId: null,
      errorCode: errorCode,
      detail: detail,
    );
    if (pairId.isEmpty ||
        epoch.isEmpty ||
        filePath.isEmpty ||
        filePath.length > 4096 ||
        kWatchControlCharsPattern.hasMatch(filePath)) {
      return Future.value(fail('REJECTED', 'INVALID_PATH', null));
    }
    return _invokeMappedReceipt(
      'installWatchAppFromPath',
      {'pairId': pairId, 'epoch': epoch, 'filePath': filePath},
      onReceipt: (receipt, rawStatus) {
        final requestId = _readNativeRequestId(receipt);
        final stale =
            rawStatus == 'QUEUED' &&
            !_sameActiveDomainSession(_watchAppInstallSession, pairId, epoch);
        return (
          status: stale ? 'UNKNOWN' : rawStatus,
          requestId: requestId,
          uploadId: receipt['uploadId'] is String
              ? receipt['uploadId'] as String
              : null,
          errorCode: receipt['errorCode']?.toString(),
          detail: receipt['detail'] is String
              ? receipt['detail'] as String
              : null,
        );
      },
      onFailure: fail,
    );
  }

  Future<({String status, String? requestId})> _cancelWatchAppInstallImpl({
    String? pairId,
    String? epoch,
  }) => _invokeSessionNativeRequest(
    'cancelWatchAppInstall',
    readDomainSession: _watchAppInstallSession,
    pairId: pairId,
    epoch: epoch,
  );

  Future<WatchAppInstallState?> _getWatchAppInstallStateImpl() =>
      _invokeDomainRead(
        'getWatchAppInstallState',
        WatchAppInstallState.fromBridgeResponse,
      );
}
