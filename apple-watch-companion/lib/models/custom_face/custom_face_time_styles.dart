import 'package:flutter/cupertino.dart';
import '../../services/native_face_gallery.dart';

/// Curated watchOS 26.2 pigment tokens for Parmesan `time-color` paired with
/// their sRGB preview color (full 186-pigment catalog is also browsable from
/// `photos_26_2.json` via the Studio Pigment Picker).
final class StudioTimeColorOption {
  final String token;
  final String labelEn;
  final String labelRu;
  final Color previewColor;
  final bool isGlass;

  const StudioTimeColorOption({
    required this.token,
    required this.labelEn,
    required this.labelRu,
    required this.previewColor,
    this.isGlass = false,
  });

  String label(String locale) =>
      locale.toLowerCase().startsWith('ru') ? labelRu : labelEn;

  static const List<StudioTimeColorOption> curated = [
    StudioTimeColorOption(
      token: 'seasons.spring2015.white',
      labelEn: 'Pure White',
      labelRu: 'Белый',
      previewColor: Color(0xFFFFFFFF),
    ),
    StudioTimeColorOption(
      token: 'time.glass_05',
      labelEn: 'Liquid Glass',
      labelRu: 'Стекло',
      previewColor: Color(0xD8EEF4FF),
      isGlass: true,
    ),
    StudioTimeColorOption(
      token: 'seasons.spring2015.gold',
      labelEn: 'Champagne Gold',
      labelRu: 'Золото',
      previewColor: Color(0xFFF3CF7A),
    ),
    StudioTimeColorOption(
      token: 'seasons.fall2015.orange',
      labelEn: 'Ultra Orange',
      labelRu: 'Ультра-оранжевый',
      previewColor: Color(0xFFFF6B1A),
    ),
    StudioTimeColorOption(
      token: 'seasons.fall2015.turquoise',
      labelEn: 'Neon Cyan',
      labelRu: 'Бирюзовый',
      previewColor: Color(0xFF42E8E0),
    ),
    StudioTimeColorOption(
      token: 'seasons.spring2016.mint',
      labelEn: 'Mint',
      labelRu: 'Мятный',
      previewColor: Color(0xFF8EF0B5),
    ),
    StudioTimeColorOption(
      token: 'seasons.spring2016.yellow',
      labelEn: 'Solar Yellow',
      labelRu: 'Желтый',
      previewColor: Color(0xFFFFDC3C),
    ),
    StudioTimeColorOption(
      token: 'seasons.fall2015.red',
      labelEn: 'Crimson Red',
      labelRu: 'Красный',
      previewColor: Color(0xFFFF3B47),
    ),
    StudioTimeColorOption(
      token: 'seasons.fall2017.electricPink',
      labelEn: 'Electric Pink',
      labelRu: 'Неон-розовый',
      previewColor: Color(0xFFFF4D9E),
    ),
    StudioTimeColorOption(
      token: 'seasons.spring2016.royalBlue',
      labelEn: 'Royal Blue',
      labelRu: 'Сапфировый',
      previewColor: Color(0xFF4F8DFF),
    ),
    StudioTimeColorOption(
      token: 'seasons.spring2015.purple',
      labelEn: 'Ultraviolet',
      labelRu: 'Фиолетовый',
      previewColor: Color(0xFFAC7DFF),
    ),
    StudioTimeColorOption(
      token: 'seasons.spring2015.goldRose',
      labelEn: 'Rose Gold',
      labelRu: 'Розовое золото',
      previewColor: Color(0xFFF2B6A8),
    ),
  ];

  static Color previewColorFor(String token) {
    final exact = NativeFaceGallery.pigmentColor(token);
    if (exact != null) return exact;
    if (token.contains(' & ')) {
      final first = token.split(' & ').first.trim();
      final firstExact = NativeFaceGallery.pigmentColor(first);
      if (firstExact != null) return firstExact;
    }
    for (final opt in curated) {
      if (opt.token == token) return opt.previewColor;
    }
    if (token == 'time.vibrant') return const Color(0xFFFF9F0A);
    final lower = token.toLowerCase();
    if (lower.contains('red') ||
        lower.contains('crimson') ||
        lower.contains('ruby') ||
        lower.contains('pomegranate') ||
        lower.contains('hibiscus')) {
      return const Color(0xFFFF3B47);
    }
    if (lower.contains('orange') ||
        lower.contains('apricot') ||
        lower.contains('kumquat') ||
        lower.contains('papaya') ||
        lower.contains('tangerine')) {
      return const Color(0xFFFF7A26);
    }
    if (lower.contains('yellow') ||
        lower.contains('canary') ||
        lower.contains('pollen') ||
        lower.contains('sunflower') ||
        lower.contains('flash')) {
      return const Color(0xFFFFDC3C);
    }
    if (lower.contains('gold') ||
        lower.contains('amber') ||
        lower.contains('oat') ||
        lower.contains('sand') ||
        lower.contains('walnut')) {
      return const Color(0xFFF3CF7A);
    }
    if (lower.contains('green') ||
        lower.contains('mint') ||
        lower.contains('emerald') ||
        lower.contains('clover') ||
        lower.contains('cypress') ||
        lower.contains('olive') ||
        lower.contains('sage')) {
      return const Color(0xFF4ADE80);
    }
    if (lower.contains('turquoise') ||
        lower.contains('cyan') ||
        lower.contains('teal') ||
        lower.contains('aqua') ||
        lower.contains('surf') ||
        lower.contains('lagoon')) {
      return const Color(0xFF38E8E1);
    }
    if (lower.contains('blue') ||
        lower.contains('azure') ||
        lower.contains('cobalt') ||
        lower.contains('indigo') ||
        lower.contains('denim') ||
        lower.contains('abyss') ||
        lower.contains('navy')) {
      return const Color(0xFF5390FF);
    }
    if (lower.contains('purple') ||
        lower.contains('violet') ||
        lower.contains('lavender') ||
        lower.contains('plum') ||
        lower.contains('lilac') ||
        lower.contains('aubergine')) {
      return const Color(0xFFB388FF);
    }
    if (lower.contains('pink') ||
        lower.contains('rose') ||
        lower.contains('flamingo') ||
        lower.contains('magenta') ||
        lower.contains('coral') ||
        lower.contains('grapefruit') ||
        lower.contains('dragon')) {
      return const Color(0xFFFF5CA8);
    }
    if (lower.contains('black') || lower.contains('midnight')) {
      return const Color(0xFF2C2C32);
    }
    if (lower.contains('gray') ||
        lower.contains('grey') ||
        lower.contains('storm') ||
        lower.contains('stone') ||
        lower.contains('clay') ||
        lower.contains('salt')) {
      return const Color(0xFFAEB4BE);
    }
    if (lower.contains('glass')) return const Color(0xD8EEF4FF);
    return const Color(0xFFFFFFFF);
  }

  /// Resolves a duotone token (including `"pigmentA & pigmentB"` pairs) into
  /// its primary and secondary watchOS preview colors.
  static (Color primary, Color secondary) duotoneColorsFor(String token) {
    if (token.contains(' & ')) {
      final parts = token.split(' & ');
      return (
        previewColorFor(parts[0].trim()),
        previewColorFor(parts[1].trim()),
      );
    }
    final c = previewColorFor(token);
    return (c, Color.lerp(c, const Color(0xFF0A0D18), 0.72)!);
  }

  /// Resolves the 3 watchOS Tritone palette colors (shadows, midtones, highlights).
  static (Color shadow, Color mid, Color highlight) tritoneColorsFor(
    String token,
  ) => switch (token) {
    'tritone.tritone-01' => (
      const Color(0xFF1F1238),
      const Color(0xFFFF5A5F),
      const Color(0xFFFFE082),
    ),
    'tritone.tritone-02' => (
      const Color(0xFF0A2239),
      const Color(0xFF1D8A99),
      const Color(0xFFA8F9FF),
    ),
    'tritone.tritone-03' => (
      const Color(0xFF28190E),
      const Color(0xFFFF8C24),
      const Color(0xFFFFF0A5),
    ),
    'tritone.tritone-04' => (
      const Color(0xFF140B2D),
      const Color(0xFF8338EC),
      const Color(0xFFFF9EF5),
    ),
    'tritone.tritone-05' => (
      const Color(0xFF0B1C3A),
      const Color(0xFF3A86FF),
      const Color(0xFF9BF6FF),
    ),
    _ => (
      const Color(0xFF230B1D),
      const Color(0xFFFF006E),
      const Color(0xFFFFBE0B),
    ),
  };
}

/// WatchOS 26.2 `NTKParmesanTimeLayout` normalized time rects measured directly
/// from `watchOS 23S303` (`normalizedTimeRectWithoutComplications`).
final class ParmesanTimeLayoutSpec {
  final int alignment; // 0 = top/left (leading), 1 = bottom/right (trailing)
  final int scale; // 0 = xsmall, 1 = small, 2 = medium, 3 = large (stacked)
  final Rect normalizedRect;
  final bool stacked;

  const ParmesanTimeLayoutSpec({
    required this.alignment,
    required this.scale,
    required this.normalizedRect,
    required this.stacked,
  });

  static ParmesanTimeLayoutSpec resolve(int alignment, int scale) {
    final a = alignment.clamp(0, 1);
    final s = scale.clamp(0, 3);
    return switch ((a, s)) {
      (0, 0) => const ParmesanTimeLayoutSpec(
        alignment: 0,
        scale: 0,
        normalizedRect: Rect.fromLTWH(0.365, 0.097, 0.552, 0.276),
        stacked: false,
      ),
      (1, 0) => const ParmesanTimeLayoutSpec(
        alignment: 1,
        scale: 0,
        normalizedRect: Rect.fromLTWH(0.365, 0.626, 0.552, 0.276),
        stacked: false,
      ),
      (0, 1) => const ParmesanTimeLayoutSpec(
        alignment: 0,
        scale: 1,
        normalizedRect: Rect.fromLTWH(0.083, 0.097, 0.834, 0.276),
        stacked: false,
      ),
      (1, 1) => const ParmesanTimeLayoutSpec(
        alignment: 1,
        scale: 1,
        normalizedRect: Rect.fromLTWH(0.083, 0.626, 0.834, 0.276),
        stacked: false,
      ),
      (0, 2) => const ParmesanTimeLayoutSpec(
        alignment: 0,
        scale: 2,
        normalizedRect: Rect.fromLTWH(0.083, 0.097, 0.834, 0.385),
        stacked: false,
      ),
      (1, 2) => const ParmesanTimeLayoutSpec(
        alignment: 1,
        scale: 2,
        normalizedRect: Rect.fromLTWH(0.083, 0.518, 0.834, 0.385),
        stacked: false,
      ),
      (0, 3) => const ParmesanTimeLayoutSpec(
        alignment: 0,
        scale: 3,
        normalizedRect: Rect.fromLTWH(0.083, 0.097, 0.396, 0.805),
        stacked: true,
      ),
      _ => const ParmesanTimeLayoutSpec(
        alignment: 1,
        scale: 3,
        normalizedRect: Rect.fromLTWH(0.507, 0.097, 0.410, 0.805),
        stacked: true,
      ),
    };
  }

  static String positionTokenForScale(int scale) => switch (scale.clamp(0, 3)) {
    0 => 'xsmall',
    1 => 'small',
    2 => 'medium',
    _ => 'large',
  };

  static int scaleForPositionToken(String token) => switch (token) {
    'xsmall' => 0,
    'small' => 1,
    'medium' => 2,
    'large' => 3,
    _ => 1,
  };
}
