import 'dart:io';
import 'package:crypto/crypto.dart';
import 'package:file_selector/file_selector.dart';
import 'package:flutter/services.dart';
import '../models/watch_app_install.dart';
import '../models/watch_json_helpers.dart';
import '../models/watch_wallet.dart';
import 'native_watch_face_archive.dart';
import 'native_face_photos.dart';

/// File dialogs belong to the platform; no storage permissions or hardcoded paths.
class WatchFaceFiles {
  static const int maxWatchAppBytes = 128 * 1024 * 1024;
  static const int maxWatchProfileBytes = 128 * 1024;
  static const int maxWatchWalletPassBytes = kWatchWalletMaxPassBytes;

  /// Best-effort deletion of a temporary file created by an Android document picker.
  static Future<void> deleteTemporaryFile(
    String path, {
    required bool isTemporaryFile,
  }) async {
    if (!isTemporaryFile) return;
    try {
      await File(path).delete();
    } catch (_) {
      // Best-effort cleanup of Android picker temp file.
    }
  }

  Future<Uint8List?> openPhoto() async {
    final file = await openFile(
      acceptedTypeGroups: const [
        XTypeGroup(
          label: 'Photo',
          extensions: ['jpg', 'jpeg', 'png', 'heic', 'heif', 'webp'],
          mimeTypes: ['image/*'],
          uniformTypeIdentifiers: ['public.image'],
        ),
      ],
    );
    if (file == null) return null;
    if (await file.length() > NativeFacePhotos.maxInputBytes) {
      throw const FormatException('Photo exceeds 24 MiB.');
    }
    return file.readAsBytes();
  }

  /// Picks a transparent PNG/WebP sticker or logo image for Custom Face Studio.
  Future<(Uint8List bytes, String name)?> openSticker() async {
    final file = await openFile(
      acceptedTypeGroups: const [
        XTypeGroup(
          label: 'Sticker / PNG',
          extensions: ['png', 'webp', 'gif', 'jpg', 'jpeg'],
          mimeTypes: ['image/png', 'image/webp', 'image/*'],
          uniformTypeIdentifiers: ['public.png', 'public.image'],
        ),
      ],
    );
    if (file == null) return null;
    if (await file.length() > NativeFacePhotos.maxInputBytes) {
      throw const FormatException('Sticker image exceeds 24 MiB.');
    }
    return (await file.readAsBytes(), file.name);
  }

  /// Picks a short video file for Live Motion on wrist raise (`.mov`/`.mp4`).
  /// On Android this returns a `content://` URI directly via `ACTION_OPEN_DOCUMENT`
  /// so large smartphone videos are never copied into RAM across the platform channel.
  Future<String?> openVideo() async {
    if (Platform.isAndroid) {
      try {
        final uri = await _android.invokeMethod<String>('pickVideo');
        if (uri == null || uri.isEmpty) return null;
        return uri;
      } on PlatformException catch (e) {
        if (e.code == 'OVERSIZED') {
          throw const FormatException('Video exceeds 80 MiB.');
        }
        rethrow;
      }
    }
    final file = await openFile(
      acceptedTypeGroups: const [
        XTypeGroup(
          label: 'Video',
          extensions: ['mp4', 'mov', 'm4v', 'webm', 'mkv'],
          mimeTypes: ['video/*'],
          uniformTypeIdentifiers: ['public.movie'],
        ),
      ],
    );
    if (file == null) return null;
    if (await file.length() > 80 * 1024 * 1024) {
      throw const FormatException('Video exceeds 80 MiB.');
    }
    if (file.path.isEmpty) {
      throw const FormatException('Selected video path is unavailable.');
    }
    return file.path;
  }

  static const _android = MethodChannel(
    'dev.applewatchandroid.companion/face_files',
  );
  Future<Uint8List?> open() async {
    final file = await openFile(
      acceptedTypeGroups: const [
        XTypeGroup(
          label: 'Watch face',
          extensions: ['watchface', 'zip'],
          mimeTypes: ['*/*'],
          uniformTypeIdentifiers: ['public.data'],
        ),
      ],
    );
    if (file == null) return null;
    if (await file.length() > NativeWatchFaceArchive.maxBytes) {
      throw const FormatException(
        'Native .watchface packages support up to 16 MiB.',
      );
    }
    return file.readAsBytes();
  }

  Future<bool> save(Uint8List bytes, String name) async {
    if (Platform.isAndroid) {
      return await _android.invokeMethod<bool>('save', {
            'bytes': bytes,
            'name': name,
          }) ??
          false;
    }
    final location = await getSaveLocation(
      suggestedName: name,
      acceptedTypeGroups: [
        XTypeGroup(
          label: 'Watch face',
          extensions: [
            name.endsWith('.watchlayout') ? 'watchlayout' : 'watchface',
          ],
          uniformTypeIdentifiers: const ['public.data'],
        ),
      ],
    );
    if (location == null) return false;
    await XFile.fromData(
      bytes,
      mimeType: 'application/zip',
      name: name,
    ).saveTo(location.path);
    return true;
  }

  Future<
    ({
      String path,
      String name,
      int totalBytes,
      String? sha256,
      bool isTemporaryFile,
    })?
  >
  _pickStreamedFile({
    required String androidMethod,
    required int maxBytes,
    required XTypeGroup typeGroup,
    required String defaultName,
    required bool hashDesktopFile,
    required String invalidMetadataError,
    required String oversizedError,
    required String emptyError,
    required String unavailablePathError,
    String? hashError,
  }) async {
    if (Platform.isAndroid) {
      try {
        final raw = await _android.invokeMethod<Map<Object?, Object?>>(
          androidMethod,
        );
        if (raw == null) return null;
        final path = raw['path'];
        final name = raw['name'];
        final totalBytes = raw['totalBytes'];
        final digest = raw['sha256'];
        if (path is! String ||
            path.isEmpty ||
            name is! String ||
            name.isEmpty ||
            totalBytes is! int ||
            totalBytes < 1 ||
            totalBytes > maxBytes ||
            digest is! String ||
            !isValidWatchSha256Hex(digest)) {
          throw FormatException(invalidMetadataError);
        }
        return (
          path: path,
          name: name,
          totalBytes: totalBytes,
          sha256: digest,
          isTemporaryFile: true,
        );
      } on PlatformException catch (e) {
        if (e.code == 'OVERSIZED') {
          throw FormatException(oversizedError);
        }
        if (e.code == 'EMPTY') {
          throw FormatException(emptyError);
        }
        rethrow;
      }
    }
    final file = await openFile(acceptedTypeGroups: [typeGroup]);
    if (file == null) return null;
    if (file.path.isEmpty) {
      throw FormatException(unavailablePathError);
    }
    final length = await file.length();
    if (length < 1) {
      throw FormatException(emptyError);
    }
    if (length > maxBytes) {
      throw FormatException(oversizedError);
    }
    String? digest;
    if (hashDesktopFile) {
      final sink = _FileSha256Sink();
      final conv = sha256.startChunkedConversion(sink);
      var hashedBytes = 0;
      await for (final chunk in File(file.path).openRead()) {
        hashedBytes += chunk.length;
        if (hashedBytes > maxBytes) {
          conv.close();
          throw FormatException(oversizedError);
        }
        conv.add(chunk);
      }
      conv.close();
      if (hashedBytes != length || sink.digest == null) {
        throw FormatException(hashError ?? invalidMetadataError);
      }
      digest = sink.digest.toString();
    }
    return (
      path: file.path,
      name: file.name.isNotEmpty ? file.name : defaultName,
      totalBytes: length,
      sha256: digest,
      isTemporaryFile: false,
    );
  }

  /// Picks a signed WatchKit `.ipa` or `.zip` package (`<= 128 MiB`) without loading
  /// the archive into RAM.
  /// - Android uses `WatchFaceFilesAdapter.pickWatchAppPackage` (`ACTION_OPEN_DOCUMENT`
  ///   streamed on a background executor into `cacheDir` with incremental SHA-256),
  ///   avoiding `file_selector_android`'s main-thread `readFully(byte[size])` OOM/ANR.
  /// - Desktop uses path-based `file_selector` without calling `XFile.readAsBytes()`.
  Future<PickedWatchAppPackage?> pickWatchAppPackage() async {
    final picked = await _pickStreamedFile(
      androidMethod: 'pickWatchAppPackage',
      maxBytes: maxWatchAppBytes,
      typeGroup: const XTypeGroup(
        label: 'Watch App Package',
        extensions: ['ipa', 'zip'],
        mimeTypes: ['*/*'],
        uniformTypeIdentifiers: [
          'com.apple.itunes.ipa',
          'public.zip-archive',
          'public.data',
        ],
      ),
      defaultName: 'watch-app.ipa',
      hashDesktopFile: false,
      invalidMetadataError: 'Invalid Watch app package metadata.',
      oversizedError: 'Watch app package exceeds 128 MiB.',
      emptyError: 'Selected Watch app package is empty.',
      unavailablePathError: 'Selected package path is unavailable.',
    );
    if (picked == null) return null;
    return PickedWatchAppPackage(
      path: picked.path,
      name: picked.name,
      totalBytes: picked.totalBytes,
      sha256: picked.sha256,
      isTemporaryFile: picked.isTemporaryFile,
    );
  }

  /// Picks a `.mobileprovision` provisioning profile (`<= 128 KiB`).
  Future<PickedProvisioningProfile?> pickProvisioningProfile() async {
    final file = await openFile(
      acceptedTypeGroups: const [
        XTypeGroup(
          label: 'Provisioning Profile',
          extensions: ['mobileprovision'],
          mimeTypes: ['*/*'],
          uniformTypeIdentifiers: [
            'com.apple.mobileprovision',
            'public.data',
          ],
        ),
      ],
    );
    if (file == null) return null;
    final length = await file.length();
    if (length < 1) {
      throw const FormatException('Selected provisioning profile is empty.');
    }
    if (length > maxWatchProfileBytes) {
      throw const FormatException('Provisioning profile exceeds 128 KiB.');
    }
    final bytes = await file.readAsBytes();
    if (bytes.isEmpty || bytes.length > maxWatchProfileBytes) {
      throw const FormatException('Provisioning profile exceeds 128 KiB.');
    }
    final digest = sha256.convert(bytes).toString();
    return PickedProvisioningProfile(
      bytes: bytes,
      name: file.name.isNotEmpty ? file.name : 'profile.mobileprovision',
      sha256: digest,
    );
  }

  /// Picks an Apple Wallet `.pkpass` archive (`<= 8 MiB`) with incremental SHA-256.
  /// - Android streams into private `cacheDir/wallet-pass-picks/*.tmp` via
  ///   `WatchFaceFilesAdapter.pickWalletPass`.
  /// - Desktop uses path-based `file_selector` and computes incremental SHA-256
  ///   without buffering the archive in memory.
  Future<PickedWalletPassFile?> pickWalletPassFile() async {
    final picked = await _pickStreamedFile(
      androidMethod: 'pickWalletPass',
      maxBytes: maxWatchWalletPassBytes,
      typeGroup: const XTypeGroup(
        label: 'Apple Wallet Pass',
        extensions: ['pkpass'],
        mimeTypes: [
          'application/vnd.apple.pkpass',
          'application/octet-stream',
        ],
        uniformTypeIdentifiers: ['com.apple.pkpass', 'public.data'],
      ),
      defaultName: 'pass.pkpass',
      hashDesktopFile: true,
      invalidMetadataError: 'Invalid Wallet pass metadata.',
      oversizedError: 'Wallet pass exceeds 8 MiB.',
      emptyError: 'Selected Wallet pass is empty.',
      unavailablePathError: 'Selected Wallet pass path is unavailable.',
      hashError: 'Could not hash selected Wallet pass.',
    );
    if (picked == null) return null;
    return PickedWalletPassFile(
      path: picked.path,
      name: picked.name,
      totalBytes: picked.totalBytes,
      sha256: picked.sha256!,
      isTemporaryFile: picked.isTemporaryFile,
    );
  }
}

final class _FileSha256Sink implements Sink<Digest> {
  Digest? digest;

  @override
  void add(Digest data) {
    digest = data;
  }

  @override
  void close() {}
}
