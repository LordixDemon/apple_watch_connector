import 'dart:math' as math;
import 'package:flutter/cupertino.dart';
import '../services/native_face_gallery.dart';

double _finiteDouble(Object? raw, double fallback, double min, double max) {
  final v = raw is num ? raw.toDouble() : null;
  if (v == null || !v.isFinite) return fallback.clamp(min, max);
  return v.clamp(min, max);
}

int _intVal(Object? raw, int fallback) =>
    raw is num && raw.isFinite ? raw.toInt() : fallback;

/// Native watchOS 26.2 engines proven via NTK manifest validators &
/// `isValidConfigurationToAddToLibrary == YES`.
enum CustomFaceEngine {
  /// `com.apple.NTKParmesanFaceBundle` (Photos v2) with optional `mask.style = 1`
  /// full-color RGBA foreground depth layer rendered directly IN FRONT OF the
  /// live watchOS clock, optional `videoInfo` Live Motion `.mov` on wrist raise,
  /// custom `imageAOTBrightness` (AOD), and up to 24 cycling slides.
  photosStudio,

  /// `type:kaleidoscope` (`NTKKaleidoscopeRichFaceBundle`) with `content: "asset custom"`,
  /// turning any custom Studio artwork or photo into a live 60 FPS Digital Crown
  /// Metal Kaleidoscope with 3 live complications and analog watch hands.
  kaleidoscopeStudio,
}

enum CustomBackgroundKind {
  solid,
  linearGradient,
  radialGradient,
  guilloche,
  carbonFiber,
  brushedTitanium,
  topographic,
  cyberGrid,
  nebula,
  photo,
  meteorite,
  damascus,
  clousDeParis,
  aurora,
  circuitPcb,
  matrix,
  liquidGlass,
  marble,
}

enum CustomBezelKind {
  none,
  analogTicks,
  tachymeter,
  compassBezel,
  diverBezel,
  luxuryRim,
  hudBrackets,
  neonFrame,
  romanDial,
  californiaDial,
  racingArabic,
  aviationHud,
  worldCities,
}

enum CustomComplicationPodStyle {
  none,
  frostedGlass,
  neonOutline,
  metallicRing,
  tacticalHud,
}

enum CustomEmblemShape {
  mountainPeak,
  compassRose,
  crown,
  lightning,
  star,
  diamond,
  crescent,
  shield,
  wave,
  ringOrbit,
  flame,
  heart,
  anchor,
  airplane,
  steeringWheel,
  mountainRange,
  sunburst,
  hexagon,
  infinity,
  musicNote,
  paw,
  rocket,
  leaf,
  skull,
}

enum CustomTextFontStyle { sans, serif, mono, condensed }

enum CustomTextArcMode { none, topArc, bottomArc }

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

/// A freehand 3D Depth Brush stroke painted directly over the user's photo to
/// lift arbitrary subjects (cars, pets, portraits, peaks) IN FRONT OF the live
/// watchOS clock via `mask.style = 1`.
final class CustomDepthBrushStroke {
  final List<Offset> points; // Normalized 0..1 coordinates
  final double radius; // 0.02..0.18 fraction of width
  final bool erase;

  const CustomDepthBrushStroke({
    required this.points,
    this.radius = 0.075,
    this.erase = false,
  });

  Map<String, dynamic> toJson() => {
    'pts': [
      for (final p in points) [p.dx, p.dy],
    ],
    'r': radius,
    if (erase) 'e': true,
  };

  factory CustomDepthBrushStroke.fromJson(Map<String, dynamic> json) {
    final pts = <Offset>[];
    final raw = json['pts'];
    if (raw is List) {
      for (final item in raw) {
        if (item is List && item.length >= 2) {
          final x = (item[0] as num?)?.toDouble();
          final y = (item[1] as num?)?.toDouble();
          if (x != null && y != null && x.isFinite && y.isFinite) {
            pts.add(Offset(x.clamp(0.0, 1.0), y.clamp(0.0, 1.0)));
          }
        }
      }
    }
    return CustomDepthBrushStroke(
      points: List.unmodifiable(pts),
      radius: _finiteDouble(json['r'], 0.075, 0.015, 0.25),
      erase: json['e'] == true,
    );
  }
}

/// Verified watchOS 26.2 `NTKParmesanAssetVideoInfo` Live Motion clip played
/// when raising the wrist on Apple Watch.
final class CustomMotionClip {
  final String videoPath;
  final double durationSec;
  final double stillDisplayTimeSec;
  final int width;
  final int height;

  const CustomMotionClip({
    required this.videoPath,
    this.durationSec = 1.5,
    this.stillDisplayTimeSec = 0.75,
    this.width = 422,
    this.height = 514,
  });

  CustomMotionClip copyWith({
    String? videoPath,
    double? durationSec,
    double? stillDisplayTimeSec,
    int? width,
    int? height,
  }) => CustomMotionClip(
    videoPath: videoPath ?? this.videoPath,
    durationSec: (durationSec ?? this.durationSec).clamp(0.4, 3.0),
    stillDisplayTimeSec: (stillDisplayTimeSec ?? this.stillDisplayTimeSec)
        .clamp(0.0, (durationSec ?? this.durationSec).clamp(0.4, 3.0)),
    width: width ?? this.width,
    height: height ?? this.height,
  );

  Map<String, dynamic> toJson() => {
    'videoPath': videoPath,
    'durationSec': durationSec,
    'stillDisplayTimeSec': stillDisplayTimeSec,
    'width': width,
    'height': height,
  };

  factory CustomMotionClip.fromJson(Map<String, dynamic> json) {
    final dur = _finiteDouble(json['durationSec'], 1.5, 0.4, 3.0);
    return CustomMotionClip(
      videoPath: json['videoPath'] as String? ?? '',
      durationSec: dur,
      stillDisplayTimeSec: _finiteDouble(
        json['stillDisplayTimeSec'],
        dur * 0.5,
        0.0,
        dur,
      ),
      width: _intVal(json['width'], 422).clamp(128, 1024),
      height: _intVal(json['height'], 514).clamp(128, 1576),
    );
  }
}

/// User-imported transparent PNG / WebP sticker/logo layer that can sit
/// behind OR directly IN FRONT OF the live watchOS clock via `mask.style = 1`!
final class CustomStickerLayer {
  final String id;
  final String imagePath;
  final String label;
  final double x; // 0..1
  final double y; // 0..1
  final double size; // 0.10..0.95 fraction of width
  final double rotationDeg; // -180..180
  final double opacity; // 0.15..1.0
  final bool dropShadow;
  final bool inFrontOfClock;
  final bool visible;
  final bool fullCanvas;

  const CustomStickerLayer({
    required this.id,
    required this.imagePath,
    this.label = 'PNG',
    this.x = 0.5,
    this.y = 0.58,
    this.size = 0.45,
    this.rotationDeg = 0,
    this.opacity = 1.0,
    this.dropShadow = true,
    this.inFrontOfClock = true,
    this.visible = true,
    this.fullCanvas = false,
  });

  CustomStickerLayer copyWith({
    String? id,
    String? imagePath,
    String? label,
    double? x,
    double? y,
    double? size,
    double? rotationDeg,
    double? opacity,
    bool? dropShadow,
    bool? inFrontOfClock,
    bool? visible,
    bool? fullCanvas,
  }) => CustomStickerLayer(
    id: id ?? this.id,
    imagePath: imagePath ?? this.imagePath,
    label: label ?? this.label,
    x: (x ?? this.x).clamp(0.05, 0.95),
    y: (y ?? this.y).clamp(0.05, 0.95),
    size: (size ?? this.size).clamp(0.10, 1.0),
    rotationDeg: (rotationDeg ?? this.rotationDeg).clamp(-180.0, 180.0),
    opacity: (opacity ?? this.opacity).clamp(0.15, 1.0),
    dropShadow: dropShadow ?? this.dropShadow,
    inFrontOfClock: inFrontOfClock ?? this.inFrontOfClock,
    visible: visible ?? this.visible,
    fullCanvas: fullCanvas ?? this.fullCanvas,
  );

  Map<String, dynamic> toJson() => {
    'id': id,
    'imagePath': imagePath,
    'label': label,
    'x': x,
    'y': y,
    'size': size,
    'rotationDeg': rotationDeg,
    'opacity': opacity,
    'dropShadow': dropShadow,
    'inFrontOfClock': inFrontOfClock,
    'visible': visible,
    if (fullCanvas) 'fullCanvas': true,
  };

  factory CustomStickerLayer.fromJson(Map<String, dynamic> json) =>
      CustomStickerLayer(
        id: json['id'] as String? ?? 'stk-1',
        imagePath: json['imagePath'] as String? ?? '',
        label: json['label'] as String? ?? 'PNG',
        x: _finiteDouble(json['x'], 0.5, 0.05, 0.95),
        y: _finiteDouble(json['y'], 0.58, 0.05, 0.95),
        size: _finiteDouble(json['size'], 0.45, 0.10, 1.0),
        rotationDeg: _finiteDouble(json['rotationDeg'], 0.0, -180.0, 180.0),
        opacity: _finiteDouble(json['opacity'], 1.0, 0.15, 1.0),
        dropShadow: json['dropShadow'] as bool? ?? true,
        inFrontOfClock: json['inFrontOfClock'] as bool? ?? true,
        visible: json['visible'] as bool? ?? true,
        fullCanvas: json['fullCanvas'] as bool? ?? false,
      );
}

final class CustomTextLayer {
  final String id;
  final String text;
  final double x; // 0..1
  final double y; // 0..1
  final double fontSize; // logical pts on 211x257 Watch canvas
  final double letterSpacing;
  final int colorValue;
  final int? gradientEndColorValue;
  final double strokeWidth; // 0..3.5
  final int strokeColorValue;
  final double rotationDeg; // -180..180
  final double opacity; // 0.15..1.0
  final CustomTextFontStyle fontStyle;
  final CustomTextArcMode arcMode;
  final double arcRadius; // 0.30..0.58 of canvas width
  final bool bold;
  final bool uppercase;
  final bool pillBackground;
  final bool glow;
  final bool inFrontOfClock;
  final bool visible;

  const CustomTextLayer({
    required this.id,
    required this.text,
    this.x = 0.5,
    this.y = 0.86,
    this.fontSize = 13,
    this.letterSpacing = 2.0,
    this.colorValue = 0xFFFFFFFF,
    this.gradientEndColorValue,
    this.strokeWidth = 0.0,
    this.strokeColorValue = 0xFF000000,
    this.rotationDeg = 0.0,
    this.opacity = 1.0,
    this.fontStyle = CustomTextFontStyle.sans,
    this.arcMode = CustomTextArcMode.none,
    this.arcRadius = 0.44,
    this.bold = true,
    this.uppercase = true,
    this.pillBackground = false,
    this.glow = false,
    this.inFrontOfClock = false,
    this.visible = true,
  });

  Color get color => Color(colorValue);
  Color? get gradientEndColor =>
      gradientEndColorValue == null ? null : Color(gradientEndColorValue!);
  Color get strokeColor => Color(strokeColorValue);

  CustomTextLayer copyWith({
    String? id,
    String? text,
    double? x,
    double? y,
    double? fontSize,
    double? letterSpacing,
    int? colorValue,
    int? gradientEndColorValue,
    bool clearGradientEndColor = false,
    double? strokeWidth,
    int? strokeColorValue,
    double? rotationDeg,
    double? opacity,
    CustomTextFontStyle? fontStyle,
    CustomTextArcMode? arcMode,
    double? arcRadius,
    bool? bold,
    bool? uppercase,
    bool? pillBackground,
    bool? glow,
    bool? inFrontOfClock,
    bool? visible,
  }) => CustomTextLayer(
    id: id ?? this.id,
    text: text ?? this.text,
    x: (x ?? this.x).clamp(0.05, 0.95),
    y: (y ?? this.y).clamp(0.05, 0.95),
    fontSize: (fontSize ?? this.fontSize).clamp(8.0, 44.0),
    letterSpacing: (letterSpacing ?? this.letterSpacing).clamp(0.0, 8.0),
    colorValue: colorValue ?? this.colorValue,
    gradientEndColorValue: clearGradientEndColor
        ? null
        : (gradientEndColorValue ?? this.gradientEndColorValue),
    strokeWidth: (strokeWidth ?? this.strokeWidth).clamp(0.0, 3.5),
    strokeColorValue: strokeColorValue ?? this.strokeColorValue,
    rotationDeg: (rotationDeg ?? this.rotationDeg).clamp(-180.0, 180.0),
    opacity: (opacity ?? this.opacity).clamp(0.15, 1.0),
    fontStyle: fontStyle ?? this.fontStyle,
    arcMode: arcMode ?? this.arcMode,
    arcRadius: (arcRadius ?? this.arcRadius).clamp(0.28, 0.62),
    bold: bold ?? this.bold,
    uppercase: uppercase ?? this.uppercase,
    pillBackground: pillBackground ?? this.pillBackground,
    glow: glow ?? this.glow,
    inFrontOfClock: inFrontOfClock ?? this.inFrontOfClock,
    visible: visible ?? this.visible,
  );

  Map<String, dynamic> toJson() => {
    'id': id,
    'text': text,
    'x': x,
    'y': y,
    'fontSize': fontSize,
    'letterSpacing': letterSpacing,
    'colorValue': colorValue,
    if (gradientEndColorValue != null)
      'gradientEndColorValue': gradientEndColorValue,
    if (strokeWidth > 0) 'strokeWidth': strokeWidth,
    if (strokeWidth > 0) 'strokeColorValue': strokeColorValue,
    if (rotationDeg != 0) 'rotationDeg': rotationDeg,
    if (opacity != 1.0) 'opacity': opacity,
    if (fontStyle != CustomTextFontStyle.sans) 'fontStyle': fontStyle.name,
    if (arcMode != CustomTextArcMode.none) 'arcMode': arcMode.name,
    if (arcMode != CustomTextArcMode.none) 'arcRadius': arcRadius,
    'bold': bold,
    'uppercase': uppercase,
    'pillBackground': pillBackground,
    'glow': glow,
    'inFrontOfClock': inFrontOfClock,
    if (!visible) 'visible': false,
  };

  factory CustomTextLayer.fromJson(Map<String, dynamic> json) =>
      CustomTextLayer(
        id: json['id'] as String? ?? 'txt-1',
        text: (json['text'] as String? ?? '').substring(
          0,
          math.min((json['text'] as String? ?? '').length, 48),
        ),
        x: _finiteDouble(json['x'], 0.5, 0.05, 0.95),
        y: _finiteDouble(json['y'], 0.86, 0.05, 0.95),
        fontSize: _finiteDouble(json['fontSize'], 13.0, 8.0, 44.0),
        letterSpacing: _finiteDouble(json['letterSpacing'], 2.0, 0.0, 8.0),
        colorValue: _intVal(json['colorValue'], 0xFFFFFFFF),
        gradientEndColorValue: json['gradientEndColorValue'] is num
            ? (json['gradientEndColorValue'] as num).toInt()
            : null,
        strokeWidth: _finiteDouble(json['strokeWidth'], 0.0, 0.0, 3.5),
        strokeColorValue: _intVal(json['strokeColorValue'], 0xFF000000),
        rotationDeg: _finiteDouble(json['rotationDeg'], 0.0, -180.0, 180.0),
        opacity: _finiteDouble(json['opacity'], 1.0, 0.15, 1.0),
        fontStyle: CustomTextFontStyle.values.firstWhere(
          (v) => v.name == json['fontStyle'],
          orElse: () => CustomTextFontStyle.sans,
        ),
        arcMode: CustomTextArcMode.values.firstWhere(
          (v) => v.name == json['arcMode'],
          orElse: () => CustomTextArcMode.none,
        ),
        arcRadius: _finiteDouble(json['arcRadius'], 0.44, 0.28, 0.62),
        bold: json['bold'] as bool? ?? true,
        uppercase: json['uppercase'] as bool? ?? true,
        pillBackground: json['pillBackground'] as bool? ?? false,
        glow: json['glow'] as bool? ?? false,
        inFrontOfClock: json['inFrontOfClock'] as bool? ?? false,
        visible: json['visible'] as bool? ?? true,
      );
}

final class CustomEmblemLayer {
  final String id;
  final CustomEmblemShape shape;
  final double x; // 0..1
  final double y; // 0..1
  final double size; // 0.08..0.95 fraction of canvas width
  final double rotationDeg; // -180..180
  final int colorValue;
  final int secondaryColorValue;
  final double opacity; // 0.15..1.0
  final bool glow;
  final bool inFrontOfClock;
  final bool visible;

  const CustomEmblemLayer({
    required this.id,
    required this.shape,
    this.x = 0.5,
    this.y = 0.56,
    this.size = 0.42,
    this.rotationDeg = 0,
    this.colorValue = 0xFFFF6B1A,
    this.secondaryColorValue = 0xFFFFD166,
    this.opacity = 1.0,
    this.glow = false,
    this.inFrontOfClock = false,
    this.visible = true,
  });

  Color get color => Color(colorValue);
  Color get secondaryColor => Color(secondaryColorValue);

  CustomEmblemLayer copyWith({
    String? id,
    CustomEmblemShape? shape,
    double? x,
    double? y,
    double? size,
    double? rotationDeg,
    int? colorValue,
    int? secondaryColorValue,
    double? opacity,
    bool? glow,
    bool? inFrontOfClock,
    bool? visible,
  }) => CustomEmblemLayer(
    id: id ?? this.id,
    shape: shape ?? this.shape,
    x: (x ?? this.x).clamp(0.05, 0.95),
    y: (y ?? this.y).clamp(0.05, 0.95),
    size: (size ?? this.size).clamp(0.08, 0.95),
    rotationDeg: (rotationDeg ?? this.rotationDeg).clamp(-180.0, 180.0),
    colorValue: colorValue ?? this.colorValue,
    secondaryColorValue: secondaryColorValue ?? this.secondaryColorValue,
    opacity: (opacity ?? this.opacity).clamp(0.15, 1.0),
    glow: glow ?? this.glow,
    inFrontOfClock: inFrontOfClock ?? this.inFrontOfClock,
    visible: visible ?? this.visible,
  );

  Map<String, dynamic> toJson() => {
    'id': id,
    'shape': shape.name,
    'x': x,
    'y': y,
    'size': size,
    'rotationDeg': rotationDeg,
    'colorValue': colorValue,
    'secondaryColorValue': secondaryColorValue,
    'opacity': opacity,
    'glow': glow,
    'inFrontOfClock': inFrontOfClock,
    if (!visible) 'visible': false,
  };

  factory CustomEmblemLayer.fromJson(Map<String, dynamic> json) =>
      CustomEmblemLayer(
        id: json['id'] as String? ?? 'emb-1',
        shape: CustomEmblemShape.values.firstWhere(
          (v) => v.name == json['shape'],
          orElse: () => CustomEmblemShape.mountainPeak,
        ),
        x: _finiteDouble(json['x'], 0.5, 0.05, 0.95),
        y: _finiteDouble(json['y'], 0.56, 0.05, 0.95),
        size: _finiteDouble(json['size'], 0.42, 0.08, 0.95),
        rotationDeg: _finiteDouble(json['rotationDeg'], 0.0, -180.0, 180.0),
        colorValue: _intVal(json['colorValue'], 0xFFFF6B1A),
        secondaryColorValue: _intVal(json['secondaryColorValue'], 0xFFFFD166),
        opacity: _finiteDouble(json['opacity'], 1.0, 0.15, 1.0),
        glow: json['glow'] as bool? ?? false,
        inFrontOfClock: json['inFrontOfClock'] as bool? ?? false,
        visible: json['visible'] as bool? ?? true,
      );
}

/// One slide inside a multi-slide Parmesan album (up to 24 cycling designs in
/// a single Apple Watch face!).
final class CustomFaceSlide {
  final String id;
  final CustomBackgroundKind backgroundKind;
  final int primaryColorValue;
  final int secondaryColorValue;
  final int? tertiaryColorValue;
  final int accentColorValue;
  final double gradientAngleDeg;
  final String? photoPath;
  final double photoZoom;
  final double photoOffsetX;
  final double photoOffsetY;
  final double brightness;
  final double contrast;
  final double saturation;
  final double blurAmount;
  final double filmGrain;
  final double vignette;
  final double timeScrim;
  final double aotBrightness;
  final CustomBezelKind bezelKind;
  final int bezelColorValue;
  final double bezelOpacity;
  final bool bezelInFrontOfClock;
  final CustomComplicationPodStyle complicationPodStyle;
  final int complicationPodColorValue;
  final List<CustomTextLayer> textLayers;
  final List<CustomEmblemLayer> emblemLayers;
  final List<CustomStickerLayer> stickerLayers;
  final List<CustomDepthBrushStroke> depthBrushStrokes;
  final CustomMotionClip? motionClip;
  final int timeAlignment;
  final int timeScale;

  const CustomFaceSlide({
    required this.id,
    this.backgroundKind = CustomBackgroundKind.topographic,
    this.primaryColorValue = 0xFF0A1324,
    this.secondaryColorValue = 0xFF152944,
    this.tertiaryColorValue,
    this.accentColorValue = 0xFFFF6B1A,
    this.gradientAngleDeg = 135,
    this.photoPath,
    this.photoZoom = 1.0,
    this.photoOffsetX = 0.5,
    this.photoOffsetY = 0.5,
    this.brightness = 0.0,
    this.contrast = 1.0,
    this.saturation = 1.0,
    this.blurAmount = 0.0,
    this.filmGrain = 0.0,
    this.vignette = 0.35,
    this.timeScrim = 0.2,
    this.aotBrightness = 0.15,
    this.bezelKind = CustomBezelKind.none,
    this.bezelColorValue = 0xFFFF9F1C,
    this.bezelOpacity = 0.78,
    this.bezelInFrontOfClock = false,
    this.complicationPodStyle = CustomComplicationPodStyle.none,
    this.complicationPodColorValue = 0xFFFFFFFF,
    this.textLayers = const [],
    this.emblemLayers = const [],
    this.stickerLayers = const [],
    this.depthBrushStrokes = const [],
    this.motionClip,
    this.timeAlignment = 0,
    this.timeScale = 1,
  });

  Map<String, dynamic> toJson() => {
    'id': id,
    'backgroundKind': backgroundKind.name,
    'primaryColorValue': primaryColorValue,
    'secondaryColorValue': secondaryColorValue,
    if (tertiaryColorValue != null) 'tertiaryColorValue': tertiaryColorValue,
    'accentColorValue': accentColorValue,
    'gradientAngleDeg': gradientAngleDeg,
    if (photoPath != null) 'photoPath': photoPath,
    'photoZoom': photoZoom,
    'photoOffsetX': photoOffsetX,
    'photoOffsetY': photoOffsetY,
    'brightness': brightness,
    'contrast': contrast,
    'saturation': saturation,
    'blurAmount': blurAmount,
    'filmGrain': filmGrain,
    'vignette': vignette,
    'timeScrim': timeScrim,
    'aotBrightness': aotBrightness,
    'bezelKind': bezelKind.name,
    'bezelColorValue': bezelColorValue,
    'bezelOpacity': bezelOpacity,
    'bezelInFrontOfClock': bezelInFrontOfClock,
    'complicationPodStyle': complicationPodStyle.name,
    'complicationPodColorValue': complicationPodColorValue,
    'textLayers': [for (final t in textLayers) t.toJson()],
    'emblemLayers': [for (final e in emblemLayers) e.toJson()],
    'stickerLayers': [for (final s in stickerLayers) s.toJson()],
    'depthBrushStrokes': [for (final b in depthBrushStrokes) b.toJson()],
    if (motionClip != null) 'motionClip': motionClip!.toJson(),
    'timeAlignment': timeAlignment,
    'timeScale': timeScale,
  };

  factory CustomFaceSlide.fromJson(Map<String, dynamic> json) =>
      CustomFaceSlide(
        id: json['id'] as String? ?? 'slide-1',
        backgroundKind: CustomBackgroundKind.values.firstWhere(
          (v) => v.name == json['backgroundKind'],
          orElse: () => CustomBackgroundKind.topographic,
        ),
        primaryColorValue: (json['primaryColorValue'] as int?) ?? 0xFF0A1324,
        secondaryColorValue:
            (json['secondaryColorValue'] as int?) ?? 0xFF152944,
        tertiaryColorValue: json['tertiaryColorValue'] as int?,
        accentColorValue: (json['accentColorValue'] as int?) ?? 0xFFFF6B1A,
        gradientAngleDeg:
            (json['gradientAngleDeg'] as num?)?.toDouble() ?? 135.0,
        photoPath: json['photoPath'] as String?,
        photoZoom: ((json['photoZoom'] as num?)?.toDouble() ?? 1.0).clamp(
          1.0,
          4.0,
        ),
        photoOffsetX: ((json['photoOffsetX'] as num?)?.toDouble() ?? 0.5).clamp(
          0.0,
          1.0,
        ),
        photoOffsetY: ((json['photoOffsetY'] as num?)?.toDouble() ?? 0.5).clamp(
          0.0,
          1.0,
        ),
        brightness: ((json['brightness'] as num?)?.toDouble() ?? 0.0).clamp(
          -0.4,
          0.4,
        ),
        contrast: ((json['contrast'] as num?)?.toDouble() ?? 1.0).clamp(
          0.6,
          1.5,
        ),
        saturation: ((json['saturation'] as num?)?.toDouble() ?? 1.0).clamp(
          0.0,
          1.8,
        ),
        blurAmount: ((json['blurAmount'] as num?)?.toDouble() ?? 0.0).clamp(
          0.0,
          12.0,
        ),
        filmGrain: ((json['filmGrain'] as num?)?.toDouble() ?? 0.0).clamp(
          0.0,
          0.5,
        ),
        vignette: ((json['vignette'] as num?)?.toDouble() ?? 0.35).clamp(
          0.0,
          0.9,
        ),
        timeScrim: ((json['timeScrim'] as num?)?.toDouble() ?? 0.2).clamp(
          0.0,
          0.8,
        ),
        aotBrightness: ((json['aotBrightness'] as num?)?.toDouble() ?? 0.15)
            .clamp(0.0, 1.0),
        bezelKind: CustomBezelKind.values.firstWhere(
          (v) => v.name == json['bezelKind'],
          orElse: () => CustomBezelKind.none,
        ),
        bezelColorValue: (json['bezelColorValue'] as int?) ?? 0xFFFF9F1C,
        bezelOpacity: ((json['bezelOpacity'] as num?)?.toDouble() ?? 0.78)
            .clamp(0.15, 1.0),
        bezelInFrontOfClock: json['bezelInFrontOfClock'] as bool? ?? false,
        complicationPodStyle: CustomComplicationPodStyle.values.firstWhere(
          (v) => v.name == json['complicationPodStyle'],
          orElse: () => CustomComplicationPodStyle.none,
        ),
        complicationPodColorValue:
            (json['complicationPodColorValue'] as int?) ?? 0xFFFFFFFF,
        textLayers: [
          for (final row in (json['textLayers'] as List?) ?? const [])
            if (row is Map)
              CustomTextLayer.fromJson(Map<String, dynamic>.from(row)),
        ],
        emblemLayers: [
          for (final row in (json['emblemLayers'] as List?) ?? const [])
            if (row is Map)
              CustomEmblemLayer.fromJson(Map<String, dynamic>.from(row)),
        ],
        stickerLayers: [
          for (final row in (json['stickerLayers'] as List?) ?? const [])
            if (row is Map)
              CustomStickerLayer.fromJson(Map<String, dynamic>.from(row)),
        ],
        depthBrushStrokes: [
          for (final row in (json['depthBrushStrokes'] as List?) ?? const [])
            if (row is Map)
              CustomDepthBrushStroke.fromJson(Map<String, dynamic>.from(row)),
        ],
        motionClip: json['motionClip'] is Map
            ? CustomMotionClip.fromJson(
                Map<String, dynamic>.from(json['motionClip'] as Map),
              )
            : null,
        timeAlignment: ((json['timeAlignment'] as int?) ?? 0).clamp(0, 1),
        timeScale: ((json['timeScale'] as int?) ?? 1).clamp(0, 3),
      );
}

final class CustomFaceDesign {
  final String id;
  final String name;
  final CustomFaceEngine engine;

  // Background
  final CustomBackgroundKind backgroundKind;
  final int primaryColorValue;
  final int secondaryColorValue;
  final int? tertiaryColorValue;
  final int accentColorValue;
  final double gradientAngleDeg;
  final String? photoPath; // Local persisted photo file path if photo mode
  final double photoZoom; // 1.0..4.0
  final double photoOffsetX; // 0..1
  final double photoOffsetY; // 0..1

  // Grading, Post-FX & Always-On Display
  final double brightness; // -0.4..0.4
  final double contrast; // 0.6..1.5
  final double saturation; // 0.0..1.8
  final double blurAmount; // 0.0..12.0 Gaussian background bokeh
  final double filmGrain; // 0.0..0.5
  final double vignette; // 0..0.9
  final double timeScrim; // 0..0.8
  final double aotBrightness; // 0.0..1.0 -> watchOS imageAOTBrightness

  // Bezel / Dial Frame & Complication Pods
  final CustomBezelKind bezelKind;
  final int bezelColorValue;
  final double bezelOpacity;
  final bool bezelInFrontOfClock;
  final CustomComplicationPodStyle complicationPodStyle;
  final int complicationPodColorValue;

  // Custom Draggable Layers + 3D Photo Brush + Live Motion Video
  final List<CustomTextLayer> textLayers;
  final List<CustomEmblemLayer> emblemLayers;
  final List<CustomStickerLayer> stickerLayers;
  final List<CustomDepthBrushStroke> depthBrushStrokes;
  final CustomMotionClip? motionClip;

  // Multi-slide album (up to 23 additional slides = 24 total slides!).
  // Active slide fields live directly on [CustomFaceDesign]; [extraSlides]
  // holds all OTHER slides in canonical order around [activeSlideIndex].
  final List<CustomFaceSlide> extraSlides;
  final int activeSlideIndex;
  final String? primarySlideId;

  // Native watchOS Parmesan (Photos Studio) settings
  final String typeface; // 'modern' | 'classic' | 'rounded'
  final int timeAlignment; // 0 = top/left, 1 = bottom/right
  final int timeScale; // 0 = xsmall, 1 = small, 2 = medium, 3 = large (stacked)
  final String numerals; // 'style 1' .. 'style 15'
  final String photoStyle; // 'natural' | 'bw' | 'monotone' | 'duotone' | 'tritone' | 'colorBackdrop' | 'colorBackdropMono'
  final String timeColorToken;
  final String? styleColorToken;
  final Map<String, Map<String, dynamic>> photosComplications; // 'top', 'bottom'

  // Native watchOS Kaleidoscope Studio settings
  final String kaleidoscopeStyle; // 'fullscreen facet' | 'faceted' | 'radial' | 'limit'
  final Map<String, Map<String, dynamic>> kaleidoscopeComplications; // 'top left', 'top right', 'bottom center'

  final int updatedAtMs;

  const CustomFaceDesign({
    required this.id,
    required this.name,
    this.engine = CustomFaceEngine.photosStudio,
    this.backgroundKind = CustomBackgroundKind.topographic,
    this.primaryColorValue = 0xFF0A1324,
    this.secondaryColorValue = 0xFF152944,
    this.tertiaryColorValue,
    this.accentColorValue = 0xFFFF6B1A,
    this.gradientAngleDeg = 135,
    this.photoPath,
    this.photoZoom = 1.0,
    this.photoOffsetX = 0.5,
    this.photoOffsetY = 0.5,
    this.brightness = 0.0,
    this.contrast = 1.0,
    this.saturation = 1.0,
    this.blurAmount = 0.0,
    this.filmGrain = 0.0,
    this.vignette = 0.35,
    this.timeScrim = 0.2,
    this.aotBrightness = 0.15,
    this.bezelKind = CustomBezelKind.compassBezel,
    this.bezelColorValue = 0xFFFF9F1C,
    this.bezelOpacity = 0.78,
    this.bezelInFrontOfClock = false,
    this.complicationPodStyle = CustomComplicationPodStyle.none,
    this.complicationPodColorValue = 0xFFFFFFFF,
    this.textLayers = const [],
    this.emblemLayers = const [],
    this.stickerLayers = const [],
    this.depthBrushStrokes = const [],
    this.motionClip,
    this.extraSlides = const [],
    this.activeSlideIndex = 0,
    this.primarySlideId,
    this.typeface = 'modern',
    this.timeAlignment = 1,
    this.timeScale = 3,
    this.numerals = 'style 1',
    this.photoStyle = 'natural',
    this.timeColorToken = 'seasons.spring2015.white',
    this.styleColorToken,
    this.photosComplications = const {
      'top': {'app': 'date', 'date style': 'weekday and day'},
      'bottom': {'app': 'battery'},
    },
    this.kaleidoscopeStyle = 'radial',
    this.kaleidoscopeComplications = const {
      'top left': {'app': 'battery'},
      'top right': {'app': 'date', 'date style': 'day'},
      'bottom center': {'app': 'now playing'},
    },
    this.updatedAtMs = 0,
  });

  Color get primaryColor => Color(primaryColorValue);
  Color get secondaryColor => Color(secondaryColorValue);
  Color? get tertiaryColor =>
      tertiaryColorValue == null ? null : Color(tertiaryColorValue!);
  Color get accentColor => Color(accentColorValue);
  Color get bezelColor => Color(bezelColorValue);
  Color get complicationPodColor => Color(complicationPodColorValue);

  int get totalSlideCount => 1 + extraSlides.length;

  /// True when any visible layer or painted photo brush stroke sits IN FRONT OF
  /// the live watchOS clock via verified `NTKParmesanAssetMask` (`style: 1`).
  bool get hasForegroundDepthLayer =>
      engine == CustomFaceEngine.photosStudio &&
      ((bezelKind != CustomBezelKind.none && bezelInFrontOfClock) ||
          textLayers.any(
            (t) => t.visible && t.inFrontOfClock && t.text.trim().isNotEmpty,
          ) ||
          emblemLayers.any((e) => e.visible && e.inFrontOfClock) ||
          stickerLayers.any((s) => s.visible && s.inFrontOfClock) ||
          (backgroundKind == CustomBackgroundKind.photo &&
              depthBrushStrokes.any((s) => !s.erase && s.points.isNotEmpty)));

  bool get hasMotionVideo =>
      engine == CustomFaceEngine.photosStudio &&
      motionClip != null &&
      motionClip!.videoPath.isNotEmpty;

  String get timePositionToken =>
      ParmesanTimeLayoutSpec.positionTokenForScale(timeScale);

  ParmesanTimeLayoutSpec get timeLayoutSpec =>
      ParmesanTimeLayoutSpec.resolve(timeAlignment, timeScale);

  /// Captures the active slide's fields as a [CustomFaceSlide].
  CustomFaceSlide toPrimarySlide({String? slideId}) => CustomFaceSlide(
    id: slideId ?? primarySlideId ?? '$id-s0',
    backgroundKind: backgroundKind,
    primaryColorValue: primaryColorValue,
    secondaryColorValue: secondaryColorValue,
    tertiaryColorValue: tertiaryColorValue,
    accentColorValue: accentColorValue,
    gradientAngleDeg: gradientAngleDeg,
    photoPath: photoPath,
    photoZoom: photoZoom,
    photoOffsetX: photoOffsetX,
    photoOffsetY: photoOffsetY,
    brightness: brightness,
    contrast: contrast,
    saturation: saturation,
    blurAmount: blurAmount,
    filmGrain: filmGrain,
    vignette: vignette,
    timeScrim: timeScrim,
    aotBrightness: aotBrightness,
    bezelKind: bezelKind,
    bezelColorValue: bezelColorValue,
    bezelOpacity: bezelOpacity,
    bezelInFrontOfClock: bezelInFrontOfClock,
    complicationPodStyle: complicationPodStyle,
    complicationPodColorValue: complicationPodColorValue,
    textLayers: textLayers,
    emblemLayers: emblemLayers,
    stickerLayers: stickerLayers,
    depthBrushStrokes: depthBrushStrokes,
    motionClip: motionClip,
    timeAlignment: timeAlignment,
    timeScale: timeScale,
  );

  /// Clamped 0-based index of the currently active slide in [orderedSlides].
  int get normalizedActiveSlideIndex =>
      extraSlides.isEmpty ? 0 : activeSlideIndex.clamp(0, extraSlides.length);

  /// Returns all slides in their true canonical album order (`0..totalSlideCount-1`),
  /// invariant under switching which slide is actively being edited.
  List<CustomFaceSlide> get orderedSlides {
    final idx = normalizedActiveSlideIndex;
    return [
      ...extraSlides.sublist(0, idx),
      toPrimarySlide(),
      ...extraSlides.sublist(idx),
    ];
  }

  /// Materializes a full [CustomFaceDesign] view for any slide (for previewing
  /// or rendering each slide in a multi-slide album).
  CustomFaceDesign forSlide(CustomFaceSlide slide) => copyWith(
    primarySlideId: slide.id,
    backgroundKind: slide.backgroundKind,
    primaryColorValue: slide.primaryColorValue,
    secondaryColorValue: slide.secondaryColorValue,
    tertiaryColorValue: slide.tertiaryColorValue,
    clearTertiaryColor: slide.tertiaryColorValue == null,
    accentColorValue: slide.accentColorValue,
    gradientAngleDeg: slide.gradientAngleDeg,
    photoPath: slide.photoPath,
    clearPhotoPath: slide.photoPath == null,
    photoZoom: slide.photoZoom,
    photoOffsetX: slide.photoOffsetX,
    photoOffsetY: slide.photoOffsetY,
    brightness: slide.brightness,
    contrast: slide.contrast,
    saturation: slide.saturation,
    blurAmount: slide.blurAmount,
    filmGrain: slide.filmGrain,
    vignette: slide.vignette,
    timeScrim: slide.timeScrim,
    aotBrightness: slide.aotBrightness,
    bezelKind: slide.bezelKind,
    bezelColorValue: slide.bezelColorValue,
    bezelOpacity: slide.bezelOpacity,
    bezelInFrontOfClock: slide.bezelInFrontOfClock,
    complicationPodStyle: slide.complicationPodStyle,
    complicationPodColorValue: slide.complicationPodColorValue,
    textLayers: slide.textLayers,
    emblemLayers: slide.emblemLayers,
    stickerLayers: slide.stickerLayers,
    depthBrushStrokes: slide.depthBrushStrokes,
    motionClip: slide.motionClip,
    clearMotionClip: slide.motionClip == null,
    timeAlignment: slide.timeAlignment,
    timeScale: slide.timeScale,
  );

  /// Switches the active editor slot to logical slide [index] (`0..totalSlideCount-1`)
  /// while preserving the exact canonical order of all slides in the album.
  CustomFaceDesign switchActiveSlide(int index) {
    final total = totalSlideCount;
    final currentIdx = normalizedActiveSlideIndex;
    if (index < 0 || index >= total || index == currentIdx) return this;
    final all = orderedSlides;
    final target = all[index];
    final nextExtras = [
      ...all.sublist(0, index),
      ...all.sublist(index + 1),
    ];
    return forSlide(target).copyWith(
      extraSlides: nextExtras,
      activeSlideIndex: index,
    );
  }

  /// Appends a copy of the active slide to the end of the album and focuses it.
  CustomFaceDesign addNewSlide({String? slideId}) {
    final all = orderedSlides;
    final newSlide = toPrimarySlide(
      slideId: slideId ?? 'slide-${DateTime.now().microsecondsSinceEpoch}',
    );
    return forSlide(newSlide).copyWith(
      extraSlides: all,
      activeSlideIndex: all.length,
    );
  }

  /// Deletes the currently active slide (when `totalSlideCount > 1`) and focuses
  /// the nearest neighbor without reordering remaining slides.
  CustomFaceDesign deleteActiveSlide() {
    if (extraSlides.isEmpty) return this;
    final currentIdx = normalizedActiveSlideIndex;
    final remaining = extraSlides;
    final nextIdx = currentIdx.clamp(0, remaining.length - 1);
    final target = remaining[nextIdx];
    final nextExtras = [
      ...remaining.sublist(0, nextIdx),
      ...remaining.sublist(nextIdx + 1),
    ];
    return forSlide(target).copyWith(
      extraSlides: nextExtras,
      activeSlideIndex: nextIdx,
    );
  }

  CustomFaceDesign copyWith({
    String? id,
    String? name,
    CustomFaceEngine? engine,
    CustomBackgroundKind? backgroundKind,
    int? primaryColorValue,
    int? secondaryColorValue,
    int? tertiaryColorValue,
    bool clearTertiaryColor = false,
    int? accentColorValue,
    double? gradientAngleDeg,
    String? photoPath,
    bool clearPhotoPath = false,
    double? photoZoom,
    double? photoOffsetX,
    double? photoOffsetY,
    double? brightness,
    double? contrast,
    double? saturation,
    double? blurAmount,
    double? filmGrain,
    double? vignette,
    double? timeScrim,
    double? aotBrightness,
    CustomBezelKind? bezelKind,
    int? bezelColorValue,
    double? bezelOpacity,
    bool? bezelInFrontOfClock,
    CustomComplicationPodStyle? complicationPodStyle,
    int? complicationPodColorValue,
    List<CustomTextLayer>? textLayers,
    List<CustomEmblemLayer>? emblemLayers,
    List<CustomStickerLayer>? stickerLayers,
    List<CustomDepthBrushStroke>? depthBrushStrokes,
    CustomMotionClip? motionClip,
    bool clearMotionClip = false,
    List<CustomFaceSlide>? extraSlides,
    int? activeSlideIndex,
    String? primarySlideId,
    String? typeface,
    int? timeAlignment,
    int? timeScale,
    String? numerals,
    String? photoStyle,
    String? timeColorToken,
    String? styleColorToken,
    bool clearStyleColorToken = false,
    Map<String, Map<String, dynamic>>? photosComplications,
    String? kaleidoscopeStyle,
    Map<String, Map<String, dynamic>>? kaleidoscopeComplications,
    int? updatedAtMs,
  }) => CustomFaceDesign(
    id: id ?? this.id,
    name: name ?? this.name,
    engine: engine ?? this.engine,
    backgroundKind: backgroundKind ?? this.backgroundKind,
    primaryColorValue: primaryColorValue ?? this.primaryColorValue,
    secondaryColorValue: secondaryColorValue ?? this.secondaryColorValue,
    tertiaryColorValue: clearTertiaryColor
        ? null
        : (tertiaryColorValue ?? this.tertiaryColorValue),
    accentColorValue: accentColorValue ?? this.accentColorValue,
    gradientAngleDeg: (gradientAngleDeg ?? this.gradientAngleDeg) % 360.0,
    photoPath: clearPhotoPath ? null : (photoPath ?? this.photoPath),
    photoZoom: (photoZoom ?? this.photoZoom).clamp(1.0, 4.0),
    photoOffsetX: (photoOffsetX ?? this.photoOffsetX).clamp(0.0, 1.0),
    photoOffsetY: (photoOffsetY ?? this.photoOffsetY).clamp(0.0, 1.0),
    brightness: (brightness ?? this.brightness).clamp(-0.4, 0.4),
    contrast: (contrast ?? this.contrast).clamp(0.6, 1.5),
    saturation: (saturation ?? this.saturation).clamp(0.0, 1.8),
    blurAmount: (blurAmount ?? this.blurAmount).clamp(0.0, 12.0),
    filmGrain: (filmGrain ?? this.filmGrain).clamp(0.0, 0.5),
    vignette: (vignette ?? this.vignette).clamp(0.0, 0.9),
    timeScrim: (timeScrim ?? this.timeScrim).clamp(0.0, 0.8),
    aotBrightness: (aotBrightness ?? this.aotBrightness).clamp(0.0, 1.0),
    bezelKind: bezelKind ?? this.bezelKind,
    bezelColorValue: bezelColorValue ?? this.bezelColorValue,
    bezelOpacity: (bezelOpacity ?? this.bezelOpacity).clamp(0.15, 1.0),
    bezelInFrontOfClock: bezelInFrontOfClock ?? this.bezelInFrontOfClock,
    complicationPodStyle: complicationPodStyle ?? this.complicationPodStyle,
    complicationPodColorValue:
        complicationPodColorValue ?? this.complicationPodColorValue,
    textLayers: textLayers ?? this.textLayers,
    emblemLayers: emblemLayers ?? this.emblemLayers,
    stickerLayers: stickerLayers ?? this.stickerLayers,
    depthBrushStrokes: depthBrushStrokes ?? this.depthBrushStrokes,
    motionClip: clearMotionClip ? null : (motionClip ?? this.motionClip),
    extraSlides: extraSlides ?? this.extraSlides,
    activeSlideIndex: (activeSlideIndex ?? this.activeSlideIndex).clamp(
      0,
      (extraSlides ?? this.extraSlides).length,
    ),
    primarySlideId: primarySlideId ?? this.primarySlideId,
    typeface: typeface ?? this.typeface,
    timeAlignment: (timeAlignment ?? this.timeAlignment).clamp(0, 1),
    timeScale: (timeScale ?? this.timeScale).clamp(0, 3),
    numerals: numerals ?? this.numerals,
    photoStyle: photoStyle ?? this.photoStyle,
    timeColorToken: timeColorToken ?? this.timeColorToken,
    styleColorToken: clearStyleColorToken
        ? null
        : (styleColorToken ?? this.styleColorToken),
    photosComplications: photosComplications ?? this.photosComplications,
    kaleidoscopeStyle: kaleidoscopeStyle ?? this.kaleidoscopeStyle,
    kaleidoscopeComplications:
        kaleidoscopeComplications ?? this.kaleidoscopeComplications,
    updatedAtMs: updatedAtMs ?? this.updatedAtMs,
  );

  Map<String, dynamic> toJson() => {
    'v': 2,
    'id': id,
    'name': name,
    'engine': engine.name,
    'backgroundKind': backgroundKind.name,
    'primaryColorValue': primaryColorValue,
    'secondaryColorValue': secondaryColorValue,
    if (tertiaryColorValue != null) 'tertiaryColorValue': tertiaryColorValue,
    'accentColorValue': accentColorValue,
    'gradientAngleDeg': gradientAngleDeg,
    'photoPath': photoPath,
    'photoZoom': photoZoom,
    'photoOffsetX': photoOffsetX,
    'photoOffsetY': photoOffsetY,
    'brightness': brightness,
    'contrast': contrast,
    'saturation': saturation,
    'blurAmount': blurAmount,
    'filmGrain': filmGrain,
    'vignette': vignette,
    'timeScrim': timeScrim,
    'aotBrightness': aotBrightness,
    'bezelKind': bezelKind.name,
    'bezelColorValue': bezelColorValue,
    'bezelOpacity': bezelOpacity,
    'bezelInFrontOfClock': bezelInFrontOfClock,
    'complicationPodStyle': complicationPodStyle.name,
    'complicationPodColorValue': complicationPodColorValue,
    'textLayers': [for (final t in textLayers) t.toJson()],
    'emblemLayers': [for (final e in emblemLayers) e.toJson()],
    'stickerLayers': [for (final s in stickerLayers) s.toJson()],
    'depthBrushStrokes': [for (final b in depthBrushStrokes) b.toJson()],
    if (motionClip != null) 'motionClip': motionClip!.toJson(),
    if (extraSlides.isNotEmpty)
      'extraSlides': [for (final sl in extraSlides) sl.toJson()],
    if (activeSlideIndex > 0) 'activeSlideIndex': normalizedActiveSlideIndex,
    if (primarySlideId != null) 'primarySlideId': primarySlideId,
    'typeface': typeface,
    'timeAlignment': timeAlignment,
    'timeScale': timeScale,
    'numerals': numerals,
    'photoStyle': photoStyle,
    'timeColorToken': timeColorToken,
    if (styleColorToken != null) 'styleColorToken': styleColorToken,
    'photosComplications': photosComplications,
    'kaleidoscopeStyle': kaleidoscopeStyle,
    'kaleidoscopeComplications': kaleidoscopeComplications,
    'updatedAtMs': updatedAtMs,
  };

  factory CustomFaceDesign.fromJson(Map<String, dynamic> json) {
    Map<String, Map<String, dynamic>> readCompMap(
      Object? raw,
      Map<String, Map<String, dynamic>> fallback,
    ) {
      if (raw is! Map) return fallback;
      final out = <String, Map<String, dynamic>>{};
      for (final entry in raw.entries) {
        if (entry.key is String && entry.value is Map) {
          out[entry.key as String] = Map<String, dynamic>.from(
            entry.value as Map,
          );
        }
      }
      return out;
    }

    final parsedExtraSlides = [
      for (final row in (json['extraSlides'] as List?) ?? const [])
        if (row is Map)
          CustomFaceSlide.fromJson(Map<String, dynamic>.from(row)),
    ];

    return CustomFaceDesign(
      id: json['id'] as String? ?? 'custom-1',
      name: json['name'] as String? ?? 'Custom Face',
      engine: CustomFaceEngine.values.firstWhere(
        (v) => v.name == json['engine'],
        orElse: () => CustomFaceEngine.photosStudio,
      ),
      backgroundKind: CustomBackgroundKind.values.firstWhere(
        (v) => v.name == json['backgroundKind'],
        orElse: () => CustomBackgroundKind.topographic,
      ),
      primaryColorValue: (json['primaryColorValue'] as int?) ?? 0xFF0A1324,
      secondaryColorValue: (json['secondaryColorValue'] as int?) ?? 0xFF152944,
      tertiaryColorValue: json['tertiaryColorValue'] as int?,
      accentColorValue: (json['accentColorValue'] as int?) ?? 0xFFFF6B1A,
      gradientAngleDeg: (json['gradientAngleDeg'] as num?)?.toDouble() ?? 135.0,
      photoPath: json['photoPath'] as String?,
      photoZoom: ((json['photoZoom'] as num?)?.toDouble() ?? 1.0).clamp(
        1.0,
        4.0,
      ),
      photoOffsetX: ((json['photoOffsetX'] as num?)?.toDouble() ?? 0.5).clamp(
        0.0,
        1.0,
      ),
      photoOffsetY: ((json['photoOffsetY'] as num?)?.toDouble() ?? 0.5).clamp(
        0.0,
        1.0,
      ),
      brightness: ((json['brightness'] as num?)?.toDouble() ?? 0.0).clamp(
        -0.4,
        0.4,
      ),
      contrast: ((json['contrast'] as num?)?.toDouble() ?? 1.0).clamp(0.6, 1.5),
      saturation: ((json['saturation'] as num?)?.toDouble() ?? 1.0).clamp(
        0.0,
        1.8,
      ),
      blurAmount: ((json['blurAmount'] as num?)?.toDouble() ?? 0.0).clamp(
        0.0,
        12.0,
      ),
      filmGrain: ((json['filmGrain'] as num?)?.toDouble() ?? 0.0).clamp(
        0.0,
        0.5,
      ),
      vignette: ((json['vignette'] as num?)?.toDouble() ?? 0.35).clamp(
        0.0,
        0.9,
      ),
      timeScrim: ((json['timeScrim'] as num?)?.toDouble() ?? 0.2).clamp(
        0.0,
        0.8,
      ),
      aotBrightness: ((json['aotBrightness'] as num?)?.toDouble() ?? 0.15)
          .clamp(0.0, 1.0),
      bezelKind: CustomBezelKind.values.firstWhere(
        (v) => v.name == json['bezelKind'],
        orElse: () => CustomBezelKind.none,
      ),
      bezelColorValue: (json['bezelColorValue'] as int?) ?? 0xFFFF9F1C,
      bezelOpacity: ((json['bezelOpacity'] as num?)?.toDouble() ?? 0.78).clamp(
        0.15,
        1.0,
      ),
      bezelInFrontOfClock: json['bezelInFrontOfClock'] as bool? ?? false,
      complicationPodStyle: CustomComplicationPodStyle.values.firstWhere(
        (v) => v.name == json['complicationPodStyle'],
        orElse: () => CustomComplicationPodStyle.none,
      ),
      complicationPodColorValue:
          (json['complicationPodColorValue'] as int?) ?? 0xFFFFFFFF,
      textLayers: [
        for (final row in (json['textLayers'] as List?) ?? const [])
          if (row is Map)
            CustomTextLayer.fromJson(Map<String, dynamic>.from(row)),
      ],
      emblemLayers: [
        for (final row in (json['emblemLayers'] as List?) ?? const [])
          if (row is Map)
            CustomEmblemLayer.fromJson(Map<String, dynamic>.from(row)),
      ],
      stickerLayers: [
        for (final row in (json['stickerLayers'] as List?) ?? const [])
          if (row is Map)
            CustomStickerLayer.fromJson(Map<String, dynamic>.from(row)),
      ],
      depthBrushStrokes: [
        for (final row in (json['depthBrushStrokes'] as List?) ?? const [])
          if (row is Map)
            CustomDepthBrushStroke.fromJson(Map<String, dynamic>.from(row)),
      ],
      motionClip: json['motionClip'] is Map
          ? CustomMotionClip.fromJson(
              Map<String, dynamic>.from(json['motionClip'] as Map),
            )
          : null,
      extraSlides: parsedExtraSlides,
      activeSlideIndex: _intVal(json['activeSlideIndex'], 0).clamp(
        0,
        parsedExtraSlides.length,
      ),
      primarySlideId: json['primarySlideId'] as String?,
      typeface: json['typeface'] as String? ?? 'modern',
      timeAlignment: _intVal(json['timeAlignment'], 0).clamp(0, 1),
      timeScale: _intVal(json['timeScale'], 1).clamp(0, 3),
      numerals: json['numerals'] as String? ?? 'style 1',
      photoStyle: json['photoStyle'] as String? ?? 'natural',
      timeColorToken:
          json['timeColorToken'] as String? ?? 'seasons.spring2015.white',
      styleColorToken: json['styleColorToken'] as String?,
      photosComplications: readCompMap(json['photosComplications'], const {
        'top': {'app': 'date', 'date style': 'weekday and day'},
        'bottom': {'app': 'battery'},
      }),
      kaleidoscopeStyle: json['kaleidoscopeStyle'] as String? ?? 'radial',
      kaleidoscopeComplications: readCompMap(
        json['kaleidoscopeComplications'],
        const {
          'top left': {'app': 'battery'},
          'top right': {'app': 'date', 'date style': 'day'},
          'bottom center': {'app': 'now playing'},
        },
      ),
      updatedAtMs: (json['updatedAtMs'] as int?) ?? 0,
    );
  }
}

/// 40-step immutable Undo / Redo history manager for the Pro Studio editor.
final class CustomFaceHistory {
  static const int maxDepth = 40;
  final List<CustomFaceDesign> _past = [];
  final List<CustomFaceDesign> _future = [];
  CustomFaceDesign _current;
  CustomFaceDesign? _transactionBaseline;
  bool _transactionDirty = false;

  CustomFaceHistory(this._current);

  CustomFaceDesign get current => _current;
  bool get canUndo => _past.isNotEmpty;
  bool get canRedo => _future.isNotEmpty;

  void record(CustomFaceDesign next) {
    _transactionBaseline = null;
    _transactionDirty = false;
    if (identical(next, _current)) return;
    _past.add(_current);
    if (_past.length > maxDepth) {
      _past.removeAt(0);
    }
    _future.clear();
    _current = next;
  }

  /// Marks the start of a continuous gesture (slider drag or canvas pan).
  /// The baseline is pushed lazily on the first actual change in
  /// [updateTransaction], so a cancelled touch never adds a no-op undo step.
  void beginTransaction() {
    _transactionBaseline = _current;
    _transactionDirty = false;
  }

  /// Applies an intermediate frame during a continuous gesture. Records at most
  /// one undo step for the entire gesture; falls back to [record] if called
  /// outside an active transaction (e.g. a direct tap on a slider track).
  void updateTransaction(CustomFaceDesign next) {
    if (identical(next, _current)) return;
    if (_transactionBaseline == null) {
      record(next);
      return;
    }
    if (!_transactionDirty) {
      _past.add(_transactionBaseline!);
      if (_past.length > maxDepth) {
        _past.removeAt(0);
      }
      _future.clear();
      _transactionDirty = true;
    }
    _current = next;
  }

  /// Completes a continuous gesture transaction.
  void endTransaction() {
    _transactionBaseline = null;
    _transactionDirty = false;
  }

  /// Updates current state without pushing an undo step.
  void replaceCurrent(CustomFaceDesign next) {
    _current = next;
  }

  CustomFaceDesign? undo() {
    _transactionBaseline = null;
    _transactionDirty = false;
    if (_past.isEmpty) return null;
    _future.add(_current);
    _current = _past.removeLast();
    return _current;
  }

  CustomFaceDesign? redo() {
    _transactionBaseline = null;
    _transactionDirty = false;
    if (_future.isEmpty) return null;
    _past.add(_current);
    _current = _future.removeLast();
    return _current;
  }

  void reset(CustomFaceDesign design) {
    _transactionBaseline = null;
    _transactionDirty = false;
    _past.clear();
    _future.clear();
    _current = design;
  }
}

/// Curated pro starter presets + harmonic "Surprise Me" randomizer showcasing
/// every native watchOS 26.2 Pro Studio capability.
abstract final class CustomFacePresets {
  static List<CustomFaceDesign> all({String locale = 'en'}) {
    final ru = locale.toLowerCase().startsWith('ru');
    return [
      // 1. Ultra Alpine 3D Depth
      CustomFaceDesign(
        id: 'preset-ultra-alpine',
        name: ru ? 'Ультра Альпы 3D' : 'Ultra Alpine 3D',
        engine: CustomFaceEngine.photosStudio,
        backgroundKind: CustomBackgroundKind.topographic,
        primaryColorValue: 0xFF07111E,
        secondaryColorValue: 0xFF132842,
        accentColorValue: 0xFFFF6A1A,
        vignette: 0.35,
        timeScrim: 0.15,
        bezelKind: CustomBezelKind.compassBezel,
        bezelColorValue: 0xFFFF9A2E,
        bezelOpacity: 0.72,
        bezelInFrontOfClock: true,
        typeface: 'modern',
        timeAlignment: 1,
        timeScale: 3,
        timeColorToken: 'seasons.spring2015.white',
        emblemLayers: const [
          CustomEmblemLayer(
            id: 'emb-alpine',
            shape: CustomEmblemShape.mountainPeak,
            x: 0.36,
            y: 0.66,
            size: 0.68,
            colorValue: 0xFFFF5E1A,
            secondaryColorValue: 0xFFFFC145,
            opacity: 0.96,
            glow: true,
            inFrontOfClock: true,
          ),
        ],
        textLayers: const [
          CustomTextLayer(
            id: 'txt-alpine',
            text: 'ULTRA EDITION',
            x: 0.5,
            y: 0.91,
            fontSize: 10,
            letterSpacing: 2.6,
            colorValue: 0xFFFFB266,
            bold: true,
            uppercase: true,
            inFrontOfClock: true,
          ),
        ],
        photosComplications: const {
          'top': {'app': 'date', 'date style': 'weekday and day'},
          'bottom': {'app': 'battery'},
        },
      ),
      // 2. Swiss Guilloché Gold (with Curved Arc Engraving!)
      CustomFaceDesign(
        id: 'preset-swiss-gold',
        name: ru ? 'Швейцарское золото' : 'Swiss Guilloché',
        engine: CustomFaceEngine.photosStudio,
        backgroundKind: CustomBackgroundKind.guilloche,
        primaryColorValue: 0xFF09090C,
        secondaryColorValue: 0xFF211C13,
        accentColorValue: 0xFFD9AE5F,
        vignette: 0.45,
        timeScrim: 0.12,
        bezelKind: CustomBezelKind.romanDial,
        bezelColorValue: 0xFFE5C17B,
        bezelOpacity: 0.88,
        bezelInFrontOfClock: true,
        typeface: 'classic',
        timeAlignment: 0,
        timeScale: 2,
        timeColorToken: 'seasons.spring2015.gold',
        emblemLayers: const [
          CustomEmblemLayer(
            id: 'emb-crown',
            shape: CustomEmblemShape.crown,
            x: 0.5,
            y: 0.64,
            size: 0.28,
            colorValue: 0xFFE8C478,
            secondaryColorValue: 0xFFFFE7B0,
            glow: true,
            inFrontOfClock: true,
          ),
        ],
        textLayers: const [
          CustomTextLayer(
            id: 'txt-geneve',
            text: 'SWISS CHRONOMETRE',
            x: 0.5,
            y: 0.80,
            fontSize: 9.5,
            letterSpacing: 2.6,
            colorValue: 0xFFE5C17B,
            fontStyle: CustomTextFontStyle.serif,
            arcMode: CustomTextArcMode.bottomArc,
            arcRadius: 0.44,
            bold: true,
            uppercase: true,
            inFrontOfClock: true,
          ),
        ],
        photosComplications: const {
          'top': {'app': 'date', 'date style': 'weekday and day'},
          'bottom': {'app': 'battery'},
        },
      ),
      // 3. Cyber Horizon Neon + Tactical HUD Widget Pods!
      CustomFaceDesign(
        id: 'preset-cyber-neon',
        name: ru ? 'Кибер Неон' : 'Cyber Horizon',
        engine: CustomFaceEngine.photosStudio,
        backgroundKind: CustomBackgroundKind.cyberGrid,
        primaryColorValue: 0xFF0A031A,
        secondaryColorValue: 0xFF240942,
        accentColorValue: 0xFF00F0FF,
        vignette: 0.3,
        timeScrim: 0.1,
        bezelKind: CustomBezelKind.hudBrackets,
        bezelColorValue: 0xFF00F0FF,
        bezelOpacity: 0.9,
        bezelInFrontOfClock: true,
        complicationPodStyle: CustomComplicationPodStyle.neonOutline,
        complicationPodColorValue: 0xFF00F0FF,
        typeface: 'modern',
        timeAlignment: 0,
        timeScale: 2,
        timeColorToken: 'seasons.fall2015.turquoise',
        emblemLayers: const [
          CustomEmblemLayer(
            id: 'emb-bolt',
            shape: CustomEmblemShape.lightning,
            x: 0.5,
            y: 0.68,
            size: 0.24,
            colorValue: 0xFFFF2E97,
            secondaryColorValue: 0xFF00F0FF,
            glow: true,
            inFrontOfClock: true,
          ),
        ],
        textLayers: const [
          CustomTextLayer(
            id: 'txt-cyber',
            text: 'SYS // ONLINE',
            x: 0.5,
            y: 0.85,
            fontSize: 10,
            letterSpacing: 2.8,
            colorValue: 0xFF00F0FF,
            fontStyle: CustomTextFontStyle.mono,
            pillBackground: true,
            glow: true,
            inFrontOfClock: true,
          ),
        ],
      ),
      // 4. Live 60 FPS Prism Kaleidoscope!
      CustomFaceDesign(
        id: 'preset-kaleido-prism',
        name: ru ? 'Живой Калейдоскоп' : 'Live Kaleidoscope',
        engine: CustomFaceEngine.kaleidoscopeStudio,
        backgroundKind: CustomBackgroundKind.nebula,
        primaryColorValue: 0xFF0C0526,
        secondaryColorValue: 0xFF00E5D4,
        accentColorValue: 0xFFFF2D78,
        vignette: 0.0,
        timeScrim: 0.0,
        bezelKind: CustomBezelKind.none,
        kaleidoscopeStyle: 'radial',
        emblemLayers: const [
          CustomEmblemLayer(
            id: 'emb-prism1',
            shape: CustomEmblemShape.diamond,
            x: 0.35,
            y: 0.35,
            size: 0.42,
            colorValue: 0xFF00F5D4,
            secondaryColorValue: 0xFFFFBE0B,
            glow: true,
          ),
          CustomEmblemLayer(
            id: 'emb-prism2',
            shape: CustomEmblemShape.star,
            x: 0.68,
            y: 0.66,
            size: 0.38,
            colorValue: 0xFFFF2A85,
            secondaryColorValue: 0xFF7B2CBF,
            glow: true,
          ),
        ],
        kaleidoscopeComplications: const {
          'top left': {'app': 'battery'},
          'top right': {'app': 'date', 'date style': 'day'},
          'bottom center': {'app': 'now playing'},
        },
      ),
      // 5. Meteorite Luxury (Rolex-style Widmanstätten dial!)
      CustomFaceDesign(
        id: 'preset-meteorite',
        name: ru ? 'Метеорит Люкс' : 'Meteorite Dial',
        engine: CustomFaceEngine.photosStudio,
        backgroundKind: CustomBackgroundKind.meteorite,
        primaryColorValue: 0xFF14171D,
        secondaryColorValue: 0xFF39414E,
        accentColorValue: 0xFF9FB8D8,
        vignette: 0.4,
        timeScrim: 0.14,
        bezelKind: CustomBezelKind.californiaDial,
        bezelColorValue: 0xFFE2E8F0,
        bezelOpacity: 0.82,
        bezelInFrontOfClock: true,
        complicationPodStyle: CustomComplicationPodStyle.frostedGlass,
        complicationPodColorValue: 0xFFE2E8F0,
        typeface: 'classic',
        timeAlignment: 0,
        timeScale: 1,
        timeColorToken: 'seasons.spring2015.white',
        textLayers: const [
          CustomTextLayer(
            id: 'txt-met',
            text: 'METEORITE · 1926',
            x: 0.5,
            y: 0.72,
            fontSize: 9.5,
            letterSpacing: 2.6,
            colorValue: 0xFFCBD5E1,
            fontStyle: CustomTextFontStyle.serif,
            inFrontOfClock: true,
          ),
        ],
      ),
      // 6. Aurora Borealis 3D
      CustomFaceDesign(
        id: 'preset-aurora-3d',
        name: ru ? 'Северное сияние' : 'Aurora 3D',
        engine: CustomFaceEngine.photosStudio,
        backgroundKind: CustomBackgroundKind.aurora,
        primaryColorValue: 0xFF040D14,
        secondaryColorValue: 0xFF00F5A0,
        tertiaryColorValue: 0xFF00D9F5,
        accentColorValue: 0xFFA855F7,
        vignette: 0.35,
        timeScrim: 0.12,
        bezelKind: CustomBezelKind.none,
        typeface: 'rounded',
        timeAlignment: 0,
        timeScale: 2,
        timeColorToken: 'seasons.spring2016.mint',
        emblemLayers: const [
          CustomEmblemLayer(
            id: 'emb-range',
            shape: CustomEmblemShape.mountainRange,
            x: 0.5,
            y: 0.74,
            size: 0.90,
            colorValue: 0xFF08121E,
            secondaryColorValue: 0xFF00F5A0,
            glow: true,
            inFrontOfClock: true,
          ),
        ],
      ),
      // 7. Stealth Carbon Chrono
      CustomFaceDesign(
        id: 'preset-carbon-chrono',
        name: ru ? 'Карбон Хроно' : 'Carbon Chrono',
        engine: CustomFaceEngine.photosStudio,
        backgroundKind: CustomBackgroundKind.carbonFiber,
        primaryColorValue: 0xFF0D0E12,
        secondaryColorValue: 0xFF1D2028,
        accentColorValue: 0xFFFF3B30,
        vignette: 0.45,
        timeScrim: 0.15,
        bezelKind: CustomBezelKind.tachymeter,
        bezelColorValue: 0xFFFF3B30,
        bezelOpacity: 0.85,
        bezelInFrontOfClock: true,
        typeface: 'rounded',
        timeAlignment: 1,
        timeScale: 1,
        timeColorToken: 'seasons.spring2015.white',
        textLayers: const [
          CustomTextLayer(
            id: 'txt-chrono',
            text: 'SPORT CHRONO',
            x: 0.5,
            y: 0.42,
            fontSize: 10.5,
            letterSpacing: 2.5,
            colorValue: 0xFFFF453A,
            bold: true,
            uppercase: true,
            inFrontOfClock: true,
          ),
        ],
      ),
      // 8. Aviation Pilot HUD
      CustomFaceDesign(
        id: 'preset-aviation-hud',
        name: ru ? 'Авиация HUD' : 'Pilot HUD',
        engine: CustomFaceEngine.photosStudio,
        backgroundKind: CustomBackgroundKind.circuitPcb,
        primaryColorValue: 0xFF04140B,
        secondaryColorValue: 0xFF0A2A17,
        accentColorValue: 0xFF30D158,
        vignette: 0.42,
        timeScrim: 0.15,
        bezelKind: CustomBezelKind.aviationHud,
        bezelColorValue: 0xFF30D158,
        bezelOpacity: 0.85,
        bezelInFrontOfClock: true,
        complicationPodStyle: CustomComplicationPodStyle.tacticalHud,
        complicationPodColorValue: 0xFF30D158,
        typeface: 'modern',
        timeAlignment: 0,
        timeScale: 1,
        timeColorToken: 'seasons.spring2016.mint',
        emblemLayers: const [
          CustomEmblemLayer(
            id: 'emb-plane',
            shape: CustomEmblemShape.airplane,
            x: 0.5,
            y: 0.64,
            size: 0.30,
            colorValue: 0xFF30D158,
            secondaryColorValue: 0xFFB8FFD0,
            glow: true,
            inFrontOfClock: true,
          ),
        ],
      ),
      // 9. Damascus Obsidian & Gold
      CustomFaceDesign(
        id: 'preset-damascus',
        name: ru ? 'Дамасская сталь' : 'Damascus Steel',
        engine: CustomFaceEngine.photosStudio,
        backgroundKind: CustomBackgroundKind.damascus,
        primaryColorValue: 0xFF0E1014,
        secondaryColorValue: 0xFF2B303A,
        accentColorValue: 0xFFD4AF37,
        vignette: 0.46,
        timeScrim: 0.16,
        bezelKind: CustomBezelKind.worldCities,
        bezelColorValue: 0xFFD4AF37,
        bezelOpacity: 0.82,
        bezelInFrontOfClock: true,
        typeface: 'classic',
        timeAlignment: 1,
        timeScale: 1,
        timeColorToken: 'seasons.spring2015.gold',
      ),
      // 10. Brushed Titanium Minimal
      CustomFaceDesign(
        id: 'preset-titanium',
        name: ru ? 'Титан Минимал' : 'Brushed Titanium',
        engine: CustomFaceEngine.photosStudio,
        backgroundKind: CustomBackgroundKind.brushedTitanium,
        primaryColorValue: 0xFF1C1E22,
        secondaryColorValue: 0xFF393E46,
        accentColorValue: 0xFFFF9500,
        vignette: 0.42,
        timeScrim: 0.15,
        bezelKind: CustomBezelKind.analogTicks,
        bezelColorValue: 0xFFE5E7EB,
        bezelOpacity: 0.65,
        bezelInFrontOfClock: true,
        typeface: 'modern',
        timeAlignment: 0,
        timeScale: 1,
        timeColorToken: 'time.glass_05',
        textLayers: const [
          CustomTextLayer(
            id: 'txt-ti',
            text: 'GRADE 5 TITANIUM',
            x: 0.5,
            y: 0.78,
            fontSize: 9.5,
            letterSpacing: 2.2,
            colorValue: 0xFFD1D5DB,
            bold: true,
            uppercase: true,
          ),
        ],
      ),
      // 11. Cosmic Orbit 3D
      CustomFaceDesign(
        id: 'preset-cosmos-3d',
        name: ru ? 'Космос 3D' : 'Cosmic Orbit 3D',
        engine: CustomFaceEngine.photosStudio,
        backgroundKind: CustomBackgroundKind.nebula,
        primaryColorValue: 0xFF040615,
        secondaryColorValue: 0xFF2B1354,
        accentColorValue: 0xFF64D2FF,
        vignette: 0.3,
        timeScrim: 0.1,
        bezelKind: CustomBezelKind.neonFrame,
        bezelColorValue: 0xFF7B61FF,
        bezelOpacity: 0.72,
        bezelInFrontOfClock: true,
        typeface: 'rounded',
        timeAlignment: 0,
        timeScale: 3,
        timeColorToken: 'seasons.spring2015.white',
        emblemLayers: const [
          CustomEmblemLayer(
            id: 'emb-orbit',
            shape: CustomEmblemShape.ringOrbit,
            x: 0.62,
            y: 0.52,
            size: 0.62,
            rotationDeg: -18,
            colorValue: 0xFF64D2FF,
            secondaryColorValue: 0xFFC77DFF,
            glow: true,
            inFrontOfClock: true,
          ),
        ],
      ),
      // 12. Pure OLED / Photo Studio
      CustomFaceDesign(
        id: 'preset-oled-minimal',
        name: ru ? 'OLED / Моё фото' : 'OLED / My Photo',
        engine: CustomFaceEngine.photosStudio,
        backgroundKind: CustomBackgroundKind.radialGradient,
        primaryColorValue: 0xFF000000,
        secondaryColorValue: 0xFF1A1A22,
        accentColorValue: 0xFFFF9F0A,
        vignette: 0.25,
        timeScrim: 0.18,
        bezelKind: CustomBezelKind.none,
        typeface: 'modern',
        timeAlignment: 0,
        timeScale: 1,
        timeColorToken: 'seasons.spring2015.white',
      ),
    ];
  }

  /// "Surprise Me" harmonic custom watch face generator producing tasteful
  /// combinations of procedural backgrounds, bezels, 3D emblems & watchOS colors.
  static CustomFaceDesign randomize({
    required String id,
    String locale = 'en',
    int? seed,
  }) {
    final rng = math.Random(seed ?? DateTime.now().microsecondsSinceEpoch);
    final ru = locale.toLowerCase().startsWith('ru');
    final palettes = const [
      (0xFF07111E, 0xFF143052, 0xFFFF6B1A, 'seasons.fall2015.orange'),
      (0xFF09080E, 0xFF221A10, 0xFFE5C17B, 'seasons.spring2015.gold'),
      (0xFF050A18, 0xFF1A0D3D, 0xFF00F0FF, 'seasons.fall2015.turquoise'),
      (0xFF04140D, 0xFF0D3322, 0xFF30D158, 'seasons.spring2016.mint'),
      (0xFF12060B, 0xFF30101D, 0xFFFF3B6B, 'seasons.fall2017.electricPink'),
      (0xFF0D0E12, 0xFF282C34, 0xFFE2E8F0, 'seasons.spring2015.white'),
      (0xFF07071A, 0xFF23134F, 0xFFAC7DFF, 'seasons.spring2015.purple'),
    ];
    final pal = palettes[rng.nextInt(palettes.length)];
    final procBgs = CustomBackgroundKind.values
        .where((k) => k != CustomBackgroundKind.photo)
        .toList();
    final bg = procBgs[rng.nextInt(procBgs.length)];
    final bezel =
        CustomBezelKind.values[rng.nextInt(CustomBezelKind.values.length)];
    final emblem =
        CustomEmblemShape.values[rng.nextInt(CustomEmblemShape.values.length)];
    final typefaces = const ['modern', 'classic', 'rounded'];
    final tf = typefaces[rng.nextInt(typefaces.length)];
    final scale = 1 + rng.nextInt(3); // M, L, or XL 3D
    final align = rng.nextInt(2);
    final pod = CustomComplicationPodStyle
        .values[rng.nextInt(CustomComplicationPodStyle.values.length)];

    return CustomFaceDesign(
      id: id,
      name: ru ? 'Студийный микс' : 'Studio Remix',
      engine: CustomFaceEngine.photosStudio,
      backgroundKind: bg,
      primaryColorValue: pal.$1,
      secondaryColorValue: pal.$2,
      accentColorValue: pal.$3,
      vignette: 0.32,
      timeScrim: 0.14,
      bezelKind: bezel,
      bezelColorValue: pal.$3,
      bezelOpacity: 0.78,
      bezelInFrontOfClock: bezel != CustomBezelKind.none,
      complicationPodStyle: pod,
      complicationPodColorValue: pal.$3,
      typeface: tf,
      timeAlignment: align,
      timeScale: scale,
      timeColorToken: pal.$4,
      emblemLayers: [
        CustomEmblemLayer(
          id: 'emb-rand-${rng.nextInt(99999)}',
          shape: emblem,
          x: scale == 3 ? (align == 0 ? 0.62 : 0.38) : 0.5,
          y: scale == 3 ? 0.56 : (align == 0 ? 0.66 : 0.34),
          size: scale == 3 ? 0.54 : 0.36,
          colorValue: pal.$3,
          secondaryColorValue: 0xFFFFFFFF,
          glow: true,
          inFrontOfClock: true,
        ),
      ],
    );
  }
}
