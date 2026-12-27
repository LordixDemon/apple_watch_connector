import 'dart:io';
import 'package:crypto/crypto.dart';
import 'package:file_selector/file_selector.dart';
import 'package:flutter/services.dart';
import '../models/watch_app_install.dart';
import '../models/watch_wallet.dart';
import 'native_watch_face_archive.dart';
import 'native_face_photos.dart';

/// File dialogs belong to the platform; no storage permissions or hardcoded paths.
class WatchFaceFiles {
  static const int maxWatchAppBytes = 128 * 1024 * 1024;
  static const int maxWatchProfileBytes = 128 * 1024;
  static const int maxWatchWalletPassBytes = kWatchWalletMaxPassBytes;
  static final RegExp _sha256Pattern = RegExp(r'^[0-9a-f]{64}$');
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

  /// Picks a signed WatchKit `.ipa` or `.zip` package (`<= 128 MiB`) without loading
  /// the archive into RAM.
  /// - Android uses `WatchFaceFilesAdapter.pickWatchAppPackage` (`ACTION_OPEN_DOCUMENT`
  ///   streamed on a background executor into `cacheDir` with incremental SHA-256),
  ///   avoiding `file_selector_android`'s main-thread `readFully(byte[size])` OOM/ANR.
  /// - Desktop uses path-based `file_selector` without calling `XFile.readAsBytes()`.
  Future<PickedWatchAppPackage?> pickWatchAppPackage() async {
    if (Platform.isAndroid) {
      try {
        final raw = await _android.invokeMethod<Map<Object?, Object?>>(
          'pickWatchAppPackage',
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
            totalBytes > maxWatchAppBytes ||
            digest is! String ||
            !_sha256Pattern.hasMatch(digest)) {
          throw const FormatException('Invalid Watch app package metadata.');
        }
        return PickedWatchAppPackage(
          path: path,
          name: name,
          totalBytes: totalBytes,
          sha256: digest,
          isTemporaryFile: true,
        );
      } on PlatformException catch (e) {
        if (e.code == 'OVERSIZED') {
          throw const FormatException('Watch app package exceeds 128 MiB.');
        }
        if (e.code == 'EMPTY') {
          throw const FormatException('Selected Watch app package is empty.');
        }
        rethrow;
      }
    }
    final file = await openFile(
      acceptedTypeGroups: const [
        XTypeGroup(
          label: 'Watch App Package',
          extensions: ['ipa', 'zip'],
          mimeTypes: ['*/*'],
          uniformTypeIdentifiers: ['com.apple.itunes.ipa', 'public.zip-archive', 'public.data'],
        ),
      ],
    );
    if (file == null) return null;
    if (file.path.isEmpty) {
      throw const FormatException('Selected package path is unavailable.');
    }
    final length = await file.length();
    if (length < 1) {
      throw const FormatException('Selected Watch app package is empty.');
    }
    if (length > maxWatchAppBytes) {
      throw const FormatException('Watch app package exceeds 128 MiB.');
    }
    return PickedWatchAppPackage(
      path: file.path,
      name: file.name.isNotEmpty ? file.name : 'watch-app.ipa',
      totalBytes: length,
      isTemporaryFile: false,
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
    if (Platform.isAndroid) {
      try {
        final raw = await _android.invokeMethod<Map<Object?, Object?>>(
          'pickWalletPass',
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
            totalBytes > maxWatchWalletPassBytes ||
            digest is! String ||
            !_sha256Pattern.hasMatch(digest)) {
          throw const FormatException('Invalid Wallet pass metadata.');
        }
        return PickedWalletPassFile(
          path: path,
          name: name,
          totalBytes: totalBytes,
          sha256: digest,
          isTemporaryFile: true,
        );
      } on PlatformException catch (e) {
        if (e.code == 'OVERSIZED') {
          throw const FormatException('Wallet pass exceeds 8 MiB.');
        }
        if (e.code == 'EMPTY') {
          throw const FormatException('Selected Wallet pass is empty.');
        }
        rethrow;
      }
    }
    final file = await openFile(
      acceptedTypeGroups: const [
        XTypeGroup(
          label: 'Apple Wallet Pass',
          extensions: ['pkpass'],
          mimeTypes: [
            'application/vnd.apple.pkpass',
            'application/octet-stream',
          ],
          uniformTypeIdentifiers: ['com.apple.pkpass', 'public.data'],
        ),
      ],
    );
    if (file == null) return null;
    if (file.path.isEmpty) {
      throw const FormatException('Selected Wallet pass path is unavailable.');
    }
    final length = await file.length();
    if (length < 1) {
      throw const FormatException('Selected Wallet pass is empty.');
    }
    if (length > maxWatchWalletPassBytes) {
      throw const FormatException('Wallet pass exceeds 8 MiB.');
    }
    final sink = _FileSha256Sink();
    final conv = sha256.startChunkedConversion(sink);
    var hashedBytes = 0;
    await for (final chunk in File(file.path).openRead()) {
      hashedBytes += chunk.length;
      if (hashedBytes > maxWatchWalletPassBytes) {
        conv.close();
        throw const FormatException('Wallet pass exceeds 8 MiB.');
      }
      conv.add(chunk);
    }
    conv.close();
    if (hashedBytes != length || sink.digest == null) {
      throw const FormatException('Could not hash selected Wallet pass.');
    }
    return PickedWalletPassFile(
      path: file.path,
      name: file.name.isNotEmpty ? file.name : 'pass.pkpass',
      totalBytes: length,
      sha256: sink.digest.toString(),
      isTemporaryFile: false,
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
