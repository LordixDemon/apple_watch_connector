/// Package-internal numeric parsing helpers shared across Custom Face models.
double finiteDouble(Object? raw, double fallback, double min, double max) {
  final v = raw is num ? raw.toDouble() : null;
  if (v == null || !v.isFinite) return fallback.clamp(min, max);
  return v.clamp(min, max);
}

int intVal(Object? raw, int fallback) =>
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
