import 'dart:math' as math;
import 'custom_face_design_model.dart';
import 'custom_face_enums.dart';
import 'custom_face_layers.dart';

/// Curated pro starter presets + harmonic "Surprise Me" randomizer showcasing
/// every native watchOS 26.2 Pro Studio capability.
abstract final class CustomFacePresets {
  static List<CustomFaceDesign>? _enCache;
  static List<CustomFaceDesign>? _ruCache;

  static List<CustomFaceDesign> all({String locale = 'en'}) {
    final ru = locale.toLowerCase().startsWith('ru');
    final cached = ru ? _ruCache : _enCache;
    if (cached != null) return cached;
    final built = List<CustomFaceDesign>.unmodifiable(_buildAll(ru: ru));
    if (ru) {
      _ruCache = built;
    } else {
      _enCache = built;
    }
    return built;
  }

  static List<CustomFaceDesign> _buildAll({required bool ru}) {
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
