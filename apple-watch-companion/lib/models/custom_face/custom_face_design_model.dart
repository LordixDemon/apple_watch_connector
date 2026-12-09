import 'package:flutter/cupertino.dart';
import 'custom_face_enums.dart';
import 'custom_face_layers.dart';
import 'custom_face_time_styles.dart';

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
      extraSlides: parsedExtraSlides,
      activeSlideIndex: intVal(json['activeSlideIndex'], 0).clamp(
        0,
        parsedExtraSlides.length,
      ),
      primarySlideId: json['primarySlideId'] as String?,
      typeface: json['typeface'] as String? ?? 'modern',
      timeAlignment: intVal(json['timeAlignment'], 0).clamp(0, 1),
      timeScale: intVal(json['timeScale'], 1).clamp(0, 3),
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
      updatedAtMs: intVal(json['updatedAtMs'], 0),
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
