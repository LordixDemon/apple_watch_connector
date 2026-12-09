import 'dart:ui';
import '../../models/custom_face_design.dart';

/// Color matrices for saturation adjustment and watchOS 26.2 Photos
/// (`NTKParmesan`) live style preview filters (`bw`, `monotone`, `duotone`,
/// `tritone`, `colorBackdrop`, `colorBackdropMono`).
abstract final class CustomFaceColorFilters {
  static List<double> saturationMatrix(double s) {
    final inv = 1.0 - s;
    final r = 0.2126 * inv;
    final g = 0.7152 * inv;
    final b = 0.0722 * inv;
    return [
      r + s, g, b, 0, 0,
      r, g + s, b, 0, 0,
      r, g, b + s, 0, 0,
      0, 0, 0, 1, 0,
    ];
  }

  /// Approximates the watchOS 26.2 Photos (`NTKParmesan`) live style color
  /// filter for previewing `bw`, `monotone`, `duotone`, `tritone`,
  /// `colorBackdrop`, and `colorBackdropMono` without mutating the exported
  /// master JPEG.
  static ColorFilter? watchOsPhotoStyleFilter(CustomFaceDesign design) {
    final styleToken = design.styleColorToken ?? '';
    switch (design.photoStyle) {
      case 'bw':
        return ColorFilter.matrix(saturationMatrix(0.0));
      case 'monotone':
        final tint = StudioTimeColorOption.previewColorFor(
          styleToken.isEmpty ? design.timeColorToken : styleToken,
        );
        final dark = Color.lerp(const Color(0xFF000000), tint, 0.24)!;
        final light = Color.lerp(tint, const Color(0xFFFFFFFF), 0.32)!;
        return ColorFilter.matrix(_duotoneMatrix(dark, light));
      case 'duotone':
        final (primary, secondary) = StudioTimeColorOption.duotoneColorsFor(
          styleToken.isEmpty ? 'standard.red' : styleToken,
        );
        final pLum = primary.computeLuminance();
        final sLum = secondary.computeLuminance();
        final dark = pLum <= sLum
            ? Color.lerp(const Color(0xFF05070D), primary, 0.58)!
            : Color.lerp(const Color(0xFF05070D), secondary, 0.58)!;
        final light = pLum <= sLum ? secondary : primary;
        return ColorFilter.matrix(_duotoneMatrix(dark, light));
      case 'tritone':
        final (shadow, mid, hi) = StudioTimeColorOption.tritoneColorsFor(
          styleToken.isEmpty ? 'tritone.tritone-01' : styleToken,
        );
        return ColorFilter.matrix(_tritoneMatrix(shadow, mid, hi));
      case 'colorBackdrop':
        final tint = StudioTimeColorOption.previewColorFor(
          styleToken.isEmpty ? design.timeColorToken : styleToken,
        );
        return ColorFilter.matrix(_backdropTintMatrix(tint, monochrome: false));
      case 'colorBackdropMono':
        final tint = StudioTimeColorOption.previewColorFor(
          styleToken.isEmpty ? design.timeColorToken : styleToken,
        );
        return ColorFilter.matrix(_backdropTintMatrix(tint, monochrome: true));
      default:
        return null;
    }
  }

  static List<double> _duotoneMatrix(Color dark, Color light) {
    final dr = dark.r;
    final dg = dark.g;
    final db = dark.b;
    final lr = light.r - dr;
    final lg = light.g - dg;
    final lb = light.b - db;
    return [
      lr * 0.2126, lr * 0.7152, lr * 0.0722, 0, dr * 255.0,
      lg * 0.2126, lg * 0.7152, lg * 0.0722, 0, dg * 255.0,
      lb * 0.2126, lb * 0.7152, lb * 0.0722, 0, db * 255.0,
      0, 0, 0, 1, 0,
    ];
  }

  static List<double> _tritoneMatrix(Color shadow, Color mid, Color hi) {
    final sr = shadow.r;
    final sg = shadow.g;
    final sb = shadow.b;
    final mr = mid.r;
    final mg = mid.g;
    final mb = mid.b;
    final hr = hi.r;
    final hg = hi.g;
    final hb = hi.b;
    return [
      (mr - sr) * 0.55 + (hr - mr) * 0.35, (hr - sr) * 0.45, (mr - sr) * 0.15, 0, sr * 255.0,
      (mr - sg) * 0.20, (mg - sg) * 0.55 + (hg - mg) * 0.45, (hg - sg) * 0.25, 0, sg * 255.0,
      (mb - sb) * 0.15, (hb - sb) * 0.30, (mb - sb) * 0.45 + (hb - mb) * 0.50, 0, sb * 255.0,
      0, 0, 0, 1, 0,
    ];
  }

  static List<double> _backdropTintMatrix(
    Color tint, {
    required bool monochrome,
  }) {
    const strength = 0.52;
    final inv = 1.0 - strength;
    final tr = tint.r * strength * 255.0;
    final tg = tint.g * strength * 255.0;
    final tb = tint.b * strength * 255.0;
    if (monochrome) {
      return [
        inv * 0.2126, inv * 0.7152, inv * 0.0722, 0, tr,
        inv * 0.2126, inv * 0.7152, inv * 0.0722, 0, tg,
        inv * 0.2126, inv * 0.7152, inv * 0.0722, 0, tb,
        0, 0, 0, 1, 0,
      ];
    }
    return [
      inv, 0, 0, 0, tr,
      0, inv, 0, 0, tg,
      0, 0, inv, 0, tb,
      0, 0, 0, 1, 0,
    ];
  }
}
