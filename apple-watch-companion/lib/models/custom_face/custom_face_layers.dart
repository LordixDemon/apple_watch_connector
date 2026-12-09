import 'dart:math' as math;
import 'package:flutter/cupertino.dart';
import 'custom_face_enums.dart';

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
      radius: finiteDouble(json['r'], 0.075, 0.015, 0.25),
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
    final dur = finiteDouble(json['durationSec'], 1.5, 0.4, 3.0);
    return CustomMotionClip(
      videoPath: json['videoPath'] as String? ?? '',
      durationSec: dur,
      stillDisplayTimeSec: finiteDouble(
        json['stillDisplayTimeSec'],
        dur * 0.5,
        0.0,
        dur,
      ),
      width: intVal(json['width'], 422).clamp(128, 1024),
      height: intVal(json['height'], 514).clamp(128, 1576),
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
        x: finiteDouble(json['x'], 0.5, 0.05, 0.95),
        y: finiteDouble(json['y'], 0.58, 0.05, 0.95),
        size: finiteDouble(json['size'], 0.45, 0.10, 1.0),
        rotationDeg: finiteDouble(json['rotationDeg'], 0.0, -180.0, 180.0),
        opacity: finiteDouble(json['opacity'], 1.0, 0.15, 1.0),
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
        x: finiteDouble(json['x'], 0.5, 0.05, 0.95),
        y: finiteDouble(json['y'], 0.86, 0.05, 0.95),
        fontSize: finiteDouble(json['fontSize'], 13.0, 8.0, 44.0),
        letterSpacing: finiteDouble(json['letterSpacing'], 2.0, 0.0, 8.0),
        colorValue: intVal(json['colorValue'], 0xFFFFFFFF),
        gradientEndColorValue: json['gradientEndColorValue'] is num
            ? (json['gradientEndColorValue'] as num).toInt()
            : null,
        strokeWidth: finiteDouble(json['strokeWidth'], 0.0, 0.0, 3.5),
        strokeColorValue: intVal(json['strokeColorValue'], 0xFF000000),
        rotationDeg: finiteDouble(json['rotationDeg'], 0.0, -180.0, 180.0),
        opacity: finiteDouble(json['opacity'], 1.0, 0.15, 1.0),
        fontStyle: CustomTextFontStyle.values.firstWhere(
          (v) => v.name == json['fontStyle'],
          orElse: () => CustomTextFontStyle.sans,
        ),
        arcMode: CustomTextArcMode.values.firstWhere(
          (v) => v.name == json['arcMode'],
          orElse: () => CustomTextArcMode.none,
        ),
        arcRadius: finiteDouble(json['arcRadius'], 0.44, 0.28, 0.62),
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
        x: finiteDouble(json['x'], 0.5, 0.05, 0.95),
        y: finiteDouble(json['y'], 0.56, 0.05, 0.95),
        size: finiteDouble(json['size'], 0.42, 0.08, 0.95),
        rotationDeg: finiteDouble(json['rotationDeg'], 0.0, -180.0, 180.0),
        colorValue: intVal(json['colorValue'], 0xFFFF6B1A),
        secondaryColorValue: intVal(json['secondaryColorValue'], 0xFFFFD166),
        opacity: finiteDouble(json['opacity'], 1.0, 0.15, 1.0),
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
        primaryColorValue: intVal(json['primaryColorValue'], 0xFF0A1324),
        secondaryColorValue: intVal(json['secondaryColorValue'], 0xFF152944),
        tertiaryColorValue: json['tertiaryColorValue'] is num
            ? (json['tertiaryColorValue'] as num).toInt()
            : null,
        accentColorValue: intVal(json['accentColorValue'], 0xFFFF6B1A),
        gradientAngleDeg: finiteDouble(
          json['gradientAngleDeg'],
          135.0,
          -360.0,
          360.0,
        ),
        photoPath: json['photoPath'] as String?,
        photoZoom: finiteDouble(json['photoZoom'], 1.0, 1.0, 4.0),
        photoOffsetX: finiteDouble(json['photoOffsetX'], 0.5, 0.0, 1.0),
        photoOffsetY: finiteDouble(json['photoOffsetY'], 0.5, 0.0, 1.0),
        brightness: finiteDouble(json['brightness'], 0.0, -0.4, 0.4),
        contrast: finiteDouble(json['contrast'], 1.0, 0.6, 1.5),
        saturation: finiteDouble(json['saturation'], 1.0, 0.0, 1.8),
        blurAmount: finiteDouble(json['blurAmount'], 0.0, 0.0, 12.0),
        filmGrain: finiteDouble(json['filmGrain'], 0.0, 0.0, 0.5),
        vignette: finiteDouble(json['vignette'], 0.35, 0.0, 0.9),
        timeScrim: finiteDouble(json['timeScrim'], 0.2, 0.0, 0.8),
        aotBrightness: finiteDouble(json['aotBrightness'], 0.15, 0.0, 1.0),
        bezelKind: CustomBezelKind.values.firstWhere(
          (v) => v.name == json['bezelKind'],
          orElse: () => CustomBezelKind.none,
        ),
        bezelColorValue: intVal(json['bezelColorValue'], 0xFFFF9F1C),
        bezelOpacity: finiteDouble(json['bezelOpacity'], 0.78, 0.15, 1.0),
        bezelInFrontOfClock: json['bezelInFrontOfClock'] as bool? ?? false,
        complicationPodStyle: CustomComplicationPodStyle.values.firstWhere(
          (v) => v.name == json['complicationPodStyle'],
          orElse: () => CustomComplicationPodStyle.none,
        ),
        complicationPodColorValue: intVal(
          json['complicationPodColorValue'],
          0xFFFFFFFF,
        ),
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
        timeAlignment: intVal(json['timeAlignment'], 0).clamp(0, 1),
        timeScale: intVal(json['timeScale'], 1).clamp(0, 3),
      );
}
