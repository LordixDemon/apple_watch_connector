import 'dart:io';
import 'dart:typed_data';
import 'dart:ui' as ui;
import 'package:crypto/crypto.dart';
import 'package:flutter/services.dart';
import '../models/custom_face_design.dart';
import 'custom_face_renderer.dart';
import 'custom_face_studio_storage.dart';

/// Encoded Live Motion result returned by [CustomFaceVideoService].
final class ImportedMotionVideo {
  final CustomMotionClip clip;
  final Uint8List? posterJpeg;

  const ImportedMotionVideo({required this.clip, this.posterJpeg});
}

/// Bridges Flutter Pro Studio with Android's hardware `MediaCodec`/`MediaMuxer`
/// H.264 encoder to create watchOS 26.2 `NTKParmesanAssetVideoInfo` `.mov` clips
/// that animate live on Apple Watch wrist raise.
abstract final class CustomFaceVideoService {
  static const _channel = MethodChannel(
    'dev.applewatchandroid.companion/studio_video',
  );

  static const int watchVideoWidth = 416;
  static const int watchVideoHeight = 512;
  static const int defaultFps = 16;

  static bool get supportsHardwareEncoding => Platform.isAndroid;

  /// Generates a smooth `1.5s` procedural Live Motion `.mov` directly from the
  /// user's active Pro Studio design (rotating gradient light, subtle shimmer,
  /// gentle photo Ken Burns zoom).
  static Future<CustomMotionClip> generateProceduralMotion(
    CustomFaceDesign design, {
    ui.Image? userPhoto,
    Map<String, ui.Image> stickerImages = const {},
    int frameCount = 24,
    int fps = defaultFps,
  }) async {
    if (!Platform.isAndroid) {
      throw UnsupportedError(
        'Procedural H.264 encoding runs natively on Android hardware.',
      );
    }
    final frames = <Uint8List>[];
    final total = frameCount.clamp(12, 36);
    for (var i = 0; i < total; i++) {
      final phase = i / total;
      final rgba = await CustomFaceRenderer.renderMotionFrameRgba(
        design,
        phase,
        width: watchVideoWidth,
        height: watchVideoHeight,
        userPhoto: userPhoto,
        stickerImages: stickerImages,
      );
      frames.add(rgba);
    }
    final tag = sha256
        .convert([...frames.first.take(256), ...frames.last.take(256)])
        .toString()
        .substring(0, 20);
    final outPath = await CustomFaceStudioStorage.videoStoragePath('proc-$tag');
    if (outPath == null) {
      throw const FormatException('Could not prepare local video storage.');
    }
    final response = await _channel.invokeMapMethod<String, dynamic>(
      'encodeRgbaFramesToMov',
      {
        'frames': frames,
        'width': watchVideoWidth,
        'height': watchVideoHeight,
        'fps': fps,
        'outputPath': outPath,
      },
    );
    if (response == null) {
      throw const FormatException('Motion encoder returned no metadata.');
    }
    return CustomMotionClip(
      videoPath: response['videoPath'] as String? ?? outPath,
      durationSec: (response['durationSec'] as num?)?.toDouble() ?? 1.5,
      stillDisplayTimeSec:
          (response['stillDisplayTimeSec'] as num?)?.toDouble() ?? 0.75,
      width: (response['width'] as int?) ?? watchVideoWidth,
      height: (response['height'] as int?) ?? watchVideoHeight,
    );
  }

  /// Transcodes a user-selected video (`.mp4`, `.mov`, `.webm`, `.mkv`) into a
  /// Watch-sized H.264 `.mov` clip (`<= 1.8s`, `< 2.5 MiB`) and extracts a sharp
  /// middle-frame poster JPEG.
  static Future<ImportedMotionVideo> importVideoFile(String inputPath) async {
    if (inputPath.isEmpty) {
      throw const FormatException('Invalid video file path.');
    }
    final stamp = DateTime.now().millisecondsSinceEpoch;
    final outPath = await CustomFaceStudioStorage.videoStoragePath('vid-$stamp');
    if (outPath == null) {
      throw const FormatException('Could not prepare local video storage.');
    }

    if (Platform.isAndroid) {
      final response = await _channel.invokeMapMethod<String, dynamic>(
        'transcodeVideoToWatchMov',
        {
          'inputPath': inputPath,
          'outputPath': outPath,
          'width': watchVideoWidth,
          'height': watchVideoHeight,
          'fps': defaultFps,
          'maxDurationMs': 1800,
        },
      );
      if (response == null) {
        throw const FormatException('Could not transcode video.');
      }
      final clip = CustomMotionClip(
        videoPath: response['videoPath'] as String? ?? outPath,
        durationSec: (response['durationSec'] as num?)?.toDouble() ?? 1.5,
        stillDisplayTimeSec:
            (response['stillDisplayTimeSec'] as num?)?.toDouble() ?? 0.75,
        width: (response['width'] as int?) ?? watchVideoWidth,
        height: (response['height'] as int?) ?? watchVideoHeight,
      );
      final posterRaw = response['posterJpeg'];
      return ImportedMotionVideo(
        clip: clip,
        posterJpeg: posterRaw is Uint8List ? posterRaw : null,
      );
    }

    // Desktop fallback: allow pre-encoded watch-sized `.mov`/`.mp4` directly.
    final src = File(inputPath);
    final bytes = await src.readAsBytes();
    if (bytes.length < CustomFaceRenderer.minResourceBytes ||
        bytes.length > 3900000) {
      throw const FormatException(
        'On desktop, select a short .mov/.mp4 under 3.8 MiB (Android auto-transcodes any video).',
      );
    }
    await File(outPath).writeAsBytes(bytes, flush: true);
    return ImportedMotionVideo(
      clip: CustomMotionClip(
        videoPath: outPath,
        durationSec: 1.5,
        stillDisplayTimeSec: 0.75,
        width: watchVideoWidth,
        height: watchVideoHeight,
      ),
    );
  }
}
