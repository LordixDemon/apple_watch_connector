import 'dart:math' as math;
import 'dart:ui' as ui;
import 'package:flutter/cupertino.dart';
import '../models/custom_face_design.dart';

/// Extracted Studio color theme computed directly from a user's photo.
final class ExtractedPhotoTheme {
  final int primaryColorValue;
  final int secondaryColorValue;
  final int accentColorValue;
  final String watchTimeColorToken;

  const ExtractedPhotoTheme({
    required this.primaryColorValue,
    required this.secondaryColorValue,
    required this.accentColorValue,
    required this.watchTimeColorToken,
  });
}

/// Fast on-device dominant + vibrant accent palette extractor ("Auto-Theme from
/// Photo") that also selects the closest native watchOS 26.2 `time-color`.
abstract final class CustomFacePaletteExtractor {
  static Future<ExtractedPhotoTheme> extract(ui.Image image) async {
    final recorder = ui.PictureRecorder();
    const sampleSize = 36;
    final canvas = Canvas(
      recorder,
      const Rect.fromLTWH(0, 0, sampleSize * 1.0, sampleSize * 1.0),
    );
    canvas.drawImageRect(
      image,
      Rect.fromLTWH(0, 0, image.width.toDouble(), image.height.toDouble()),
      const Rect.fromLTWH(0, 0, sampleSize * 1.0, sampleSize * 1.0),
      Paint()..filterQuality = FilterQuality.low,
    );
    final pic = recorder.endRecording();
    ui.Image? thumb;
    try {
      thumb = await pic.toImage(sampleSize, sampleSize);
      final data = await thumb.toByteData(format: ui.ImageByteFormat.rawRgba);
      if (data == null) {
        return _fallback();
      }
      final bytes = data.buffer.asUint8List(
        data.offsetInBytes,
        data.lengthInBytes,
      );

      // Bucket by hue (12 buckets) + accumulate dark & average colors.
      final hueWeights = List<double>.filled(12, 0.0);
      final hueR = List<double>.filled(12, 0.0);
      final hueG = List<double>.filled(12, 0.0);
      final hueB = List<double>.filled(12, 0.0);

      double sumR = 0, sumG = 0, sumB = 0;
      double darkR = 0, darkG = 0, darkB = 0, darkWeight = 0;
      final totalPixels = sampleSize * sampleSize;

      for (var i = 0; i < totalPixels; i++) {
        final off = i * 4;
        final r = bytes[off] / 255.0;
        final g = bytes[off + 1] / 255.0;
        final b = bytes[off + 2] / 255.0;
        sumR += r;
        sumG += g;
        sumB += b;

        final hsv = HSVColor.fromColor(
          Color.fromARGB(255, bytes[off], bytes[off + 1], bytes[off + 2]),
        );
        final lum = 0.2126 * r + 0.7152 * g + 0.0722 * b;
        if (lum < 0.35) {
          final w = 1.0 - lum;
          darkR += r * w;
          darkG += g * w;
          darkB += b * w;
          darkWeight += w;
        }
        if (hsv.saturation > 0.22 && hsv.value > 0.22) {
          final bucket = ((hsv.hue / 30.0).floor()) % 12;
          final w = hsv.saturation * hsv.saturation * (0.4 + hsv.value * 0.6);
          hueWeights[bucket] += w;
          hueR[bucket] += r * w;
          hueG[bucket] += g * w;
          hueB[bucket] += b * w;
        }
      }

      final avgColor = Color.fromARGB(
        255,
        ((sumR / totalPixels) * 255).round().clamp(0, 255),
        ((sumG / totalPixels) * 255).round().clamp(0, 255),
        ((sumB / totalPixels) * 255).round().clamp(0, 255),
      );
      final primaryColor = darkWeight > 1.0
          ? Color.fromARGB(
              255,
              ((darkR / darkWeight) * 180).round().clamp(6, 64),
              ((darkG / darkWeight) * 180).round().clamp(6, 64),
              ((darkB / darkWeight) * 180).round().clamp(6, 72),
            )
          : Color.lerp(avgColor, const Color(0xFF000000), 0.78)!;

      var bestBucket = -1;
      var bestWeight = 0.0;
      for (var b = 0; b < 12; b++) {
        if (hueWeights[b] > bestWeight) {
          bestWeight = hueWeights[b];
          bestBucket = b;
        }
      }

      Color accent;
      if (bestBucket >= 0 && bestWeight > 0.25) {
        final r = (hueR[bestBucket] / bestWeight).clamp(0.0, 1.0);
        final g = (hueG[bestBucket] / bestWeight).clamp(0.0, 1.0);
        final b = (hueB[bestBucket] / bestWeight).clamp(0.0, 1.0);
        final raw = Color.fromARGB(
          255,
          (r * 255).round(),
          (g * 255).round(),
          (b * 255).round(),
        );
        final hsv = HSVColor.fromColor(raw);
        accent = hsv
            .withSaturation(math.max(hsv.saturation, 0.72).clamp(0.0, 1.0))
            .withValue(math.max(hsv.value, 0.88).clamp(0.0, 1.0))
            .toColor();
      } else {
        accent = const Color(0xFFFF9F0A);
      }

      final secondary = Color.lerp(primaryColor, accent, 0.26)!;
      final token = _closestWatchTimeToken(accent);
      return ExtractedPhotoTheme(
        primaryColorValue: primaryColor.toARGB32(),
        secondaryColorValue: secondary.toARGB32(),
        accentColorValue: accent.toARGB32(),
        watchTimeColorToken: token,
      );
    } finally {
      thumb?.dispose();
      pic.dispose();
    }
  }

  static String _closestWatchTimeToken(Color target) {
    final th = HSVColor.fromColor(target);
    if (th.saturation < 0.16) return 'seasons.spring2015.white';
    var bestToken = 'seasons.spring2015.white';
    var bestDist = double.infinity;
    for (final opt in StudioTimeColorOption.curated) {
      if (opt.isGlass) continue;
      final oh = HSVColor.fromColor(opt.previewColor);
      if (oh.saturation < 0.16) continue;
      final dh = ((th.hue - oh.hue).abs() % 360.0);
      final hueDist = math.min(dh, 360.0 - dh) / 180.0;
      final satDist = (th.saturation - oh.saturation).abs() * 0.35;
      final dist = hueDist + satDist;
      if (dist < bestDist) {
        bestDist = dist;
        bestToken = opt.token;
      }
    }
    return bestToken;
  }

  static ExtractedPhotoTheme _fallback() => const ExtractedPhotoTheme(
    primaryColorValue: 0xFF0A1324,
    secondaryColorValue: 0xFF1A2C46,
    accentColorValue: 0xFFFF9F0A,
    watchTimeColorToken: 'seasons.spring2015.white',
  );
}
