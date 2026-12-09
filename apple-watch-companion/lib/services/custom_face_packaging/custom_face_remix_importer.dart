import 'dart:typed_data';
import 'package:archive/archive.dart';
import '../../models/custom_face_design.dart';
import '../custom_face_renderer.dart';
import '../custom_face_studio_storage.dart';
import '../native_face_photos.dart';
import '../native_photos_plist.dart';
import '../native_watch_face_archive.dart';
import 'custom_face_config_builder.dart';

/// Imports existing Parmesan (`com.apple.NTKParmesanFaceBundle`) or
/// Kaleidoscope (`type:kaleidoscope` / `type:kaleidoscope rich`) `.watchface`
/// archives back into an editable Pro Studio [CustomFaceDesign].
abstract final class CustomFaceRemixImporter {
  static Future<CustomFaceDesign> importForRemix(
    Uint8List zipBytes, {
    String? nameOverride,
    Future<String?> Function(Uint8List bytes)? persistPhoto,
    Future<String?> Function(Uint8List bytes)? persistSticker,
    Future<String?> Function(Uint8List bytes)? persistVideo,
  }) async {
    final Archive archive;
    final Map<String, dynamic> config;
    try {
      archive = NativeWatchFaceArchive.validatedArchive(zipBytes);
      config = NativeWatchFaceArchive.configurationFromArchive(archive);
    } on FormatException {
      rethrow;
    } on Exception catch (e) {
      throw FormatException('Invalid .watchface archive: $e');
    }
    final family = NativeWatchFaceArchive.familyIdentity(config);
    final savePhoto = persistPhoto ?? CustomFaceStudioStorage.savePhotoBytes;
    final saveSticker =
        persistSticker ?? CustomFaceStudioStorage.saveStickerBytes;
    final saveVideo = persistVideo ?? CustomFaceStudioStorage.saveVideoBytes;

    final fileByName = <String, Uint8List>{};
    for (final file in archive) {
      if (file.isFile) {
        fileByName[file.name] = Uint8List.fromList(file.content as List<int>);
      }
    }
    final manifestBytes = fileByName['Resources/Images.plist'];
    if (manifestBytes == null) {
      throw const FormatException(
        'Only Photos or Kaleidoscope .watchface files with custom artwork can be remixed.',
      );
    }
    final Object manifest;
    try {
      manifest = NativePhotosPlist.decode(manifestBytes);
    } on FormatException {
      rethrow;
    } on Exception catch (e) {
      throw FormatException('Invalid Images.plist manifest: $e');
    }
    if (manifest is! Map) {
      throw const FormatException('Invalid Images.plist manifest.');
    }
    final imageList = manifest['imageList'];
    if (imageList is! List || imageList.isEmpty) {
      throw const FormatException('Watch face contains no photo assets.');
    }

    final custom = config['customization'] is Map
        ? Map<String, dynamic>.from(config['customization'] as Map)
        : const <String, dynamic>{};
    final rawComps = config['complications'] is Map
        ? Map<String, dynamic>.from(config['complications'] as Map)
        : const <String, dynamic>{};
    final id = 'remix-${DateTime.now().millisecondsSinceEpoch}';

    if (family == 'type:kaleidoscope' || family == 'type:kaleidoscope rich') {
      return _importKaleidoscope(
        id: id,
        nameOverride: nameOverride,
        imageList: imageList,
        fileByName: fileByName,
        custom: custom,
        rawComps: rawComps,
        savePhoto: savePhoto,
      );
    }

    if (family != 'bundle:com.apple.NTKParmesanFaceBundle') {
      throw const FormatException(
        'Remix supports Photos (Parmesan) and Kaleidoscope .watchface files.',
      );
    }

    return _importParmesan(
      id: id,
      nameOverride: nameOverride,
      imageList: imageList,
      fileByName: fileByName,
      custom: custom,
      rawComps: rawComps,
      savePhoto: savePhoto,
      saveSticker: saveSticker,
      saveVideo: saveVideo,
    );
  }

  static Map<String, Map<String, dynamic>> _filterComps(
    Map<String, dynamic> rawComps,
    Set<String> allowedSlots,
  ) {
    final out = <String, Map<String, dynamic>>{};
    for (final e in rawComps.entries) {
      if (allowedSlots.contains(e.key) &&
          e.value is Map &&
          (e.value as Map).isNotEmpty) {
        out[e.key] = Map<String, dynamic>.from(e.value as Map);
      }
    }
    return out;
  }

  static Future<CustomFaceDesign> _importKaleidoscope({
    required String id,
    required String? nameOverride,
    required List<dynamic> imageList,
    required Map<String, Uint8List> fileByName,
    required Map<String, dynamic> custom,
    required Map<String, dynamic> rawComps,
    required Future<String?> Function(Uint8List bytes) savePhoto,
  }) async {
    final first = imageList.first is Map
        ? Map<String, dynamic>.from(imageList.first as Map)
        : const <String, dynamic>{};
    final imageUrl = first['imageURL'] as String?;
    final imgBytes = imageUrl == null ? null : fileByName['Resources/$imageUrl'];
    if (imgBytes == null ||
        !CustomFaceConfigBuilder.isSupportedImageBytes(
          imgBytes,
          maxBytes: NativeFacePhotos.maxInputBytes,
        )) {
      throw const FormatException(
        'Kaleidoscope image resource missing or invalid.',
      );
    }
    final savedPath = await savePhoto(imgBytes);
    final style = custom['style'] as String? ?? 'radial';
    final kaleidoComps = _filterComps(rawComps, const {
      'top left',
      'top right',
      'bottom center',
    });
    return CustomFaceDesign(
      id: id,
      name: nameOverride ?? 'Remixed Kaleidoscope',
      engine: CustomFaceEngine.kaleidoscopeStudio,
      backgroundKind: savedPath != null
          ? CustomBackgroundKind.photo
          : CustomBackgroundKind.nebula,
      photoPath: savedPath,
      vignette: 0.0,
      timeScrim: 0.0,
      bezelKind: CustomBezelKind.none,
      kaleidoscopeStyle:
          CustomFaceConfigBuilder.validKaleidoscopeStyles.contains(style)
          ? style
          : 'radial',
      kaleidoscopeComplications: kaleidoComps.isNotEmpty
          ? kaleidoComps
          : const {
              'top left': {'app': 'battery'},
              'top right': {'app': 'date', 'date style': 'day'},
              'bottom center': {'app': 'now playing'},
            },
      updatedAtMs: DateTime.now().millisecondsSinceEpoch,
    );
  }

  static Future<CustomFaceDesign> _importParmesan({
    required String id,
    required String? nameOverride,
    required List<dynamic> imageList,
    required Map<String, Uint8List> fileByName,
    required Map<String, dynamic> custom,
    required Map<String, dynamic> rawComps,
    required Future<String?> Function(Uint8List bytes) savePhoto,
    required Future<String?> Function(Uint8List bytes) saveSticker,
    required Future<String?> Function(Uint8List bytes) saveVideo,
  }) async {
    final colorSlots =
        (custom['color'] is Map && (custom['color'] as Map)['slots'] is Map)
        ? Map<String, dynamic>.from((custom['color'] as Map)['slots'] as Map)
        : const <String, dynamic>{};
    final typeface =
        CustomFaceConfigBuilder.validTypefaces.contains(custom['typeface'])
        ? custom['typeface'] as String
        : 'modern';
    final photoStyle =
        CustomFaceConfigBuilder.validStyles.contains(custom['style'])
        ? custom['style'] as String
        : 'natural';
    final numerals =
        custom['numerals'] is String &&
            RegExp(
              r'^style ([1-9]|1[0-5])$',
            ).hasMatch(custom['numerals'] as String)
        ? custom['numerals'] as String
        : 'style 1';
    final timeColor = CustomFaceConfigBuilder.resolveTimeColor(
      colorSlots['time-color'] as String?,
    );
    final rawStyleColor = colorSlots['style-color'] as String?;
    final resolvedStyle = CustomFaceConfigBuilder.resolveStyleColor(
      photoStyle,
      rawStyleColor,
    );
    final styleColor = resolvedStyle == 'plain.plain' ? null : resolvedStyle;
    final parmesanComps = _filterComps(rawComps, const {'top', 'bottom'});

    final parsedSlides = <CustomFaceSlide>[];
    for (var i = 0;
        i < imageList.length && parsedSlides.length < NativeFacePhotos.maxPhotos;
        i++) {
      final asset = imageList[i];
      if (asset is! Map) continue;
      final slide = await _importParmesanSlide(
        id: id,
        index: i,
        asset: asset,
        fileByName: fileByName,
        savePhoto: savePhoto,
        saveSticker: saveSticker,
        saveVideo: saveVideo,
      );
      if (slide != null) parsedSlides.add(slide);
    }

    if (parsedSlides.isEmpty) {
      throw const FormatException('Could not extract any slide from .watchface.');
    }

    final first = parsedSlides.first;
    final extras = parsedSlides.length > 1
        ? parsedSlides.sublist(1)
        : const <CustomFaceSlide>[];

    return CustomFaceDesign(
      id: id,
      name: nameOverride ?? 'Remixed Watch Face',
      engine: CustomFaceEngine.photosStudio,
      backgroundKind: first.backgroundKind,
      photoPath: first.photoPath,
      vignette: 0.0,
      timeScrim: 0.0,
      aotBrightness: first.aotBrightness,
      bezelKind: CustomBezelKind.none,
      stickerLayers: first.stickerLayers,
      motionClip: first.motionClip,
      extraSlides: extras,
      activeSlideIndex: 0,
      primarySlideId: first.id,
      typeface: typeface,
      timeAlignment: first.timeAlignment,
      timeScale: first.timeScale,
      numerals: numerals,
      photoStyle: photoStyle,
      timeColorToken: timeColor,
      styleColorToken: styleColor,
      photosComplications: parmesanComps,
      updatedAtMs: DateTime.now().millisecondsSinceEpoch,
    );
  }

  static Future<CustomFaceSlide?> _importParmesanSlide({
    required String id,
    required int index,
    required Map<dynamic, dynamic> asset,
    required Map<String, Uint8List> fileByName,
    required Future<String?> Function(Uint8List bytes) savePhoto,
    required Future<String?> Function(Uint8List bytes) saveSticker,
    required Future<String?> Function(Uint8List bytes) saveVideo,
  }) async {
    final pref = asset['preferredTimeLayout'] is Map
        ? Map<String, dynamic>.from(asset['preferredTimeLayout'] as Map)
        : const <String, dynamic>{};
    final align = ((pref['alignment'] as num?)?.toInt() ?? 0).clamp(0, 1);
    final scale = ((pref['scale'] as num?)?.toInt() ?? 1).clamp(0, 3);

    // Prefer the layout entry matching `preferredTimeLayout`; fall back to
    // the first entry carrying a valid `baseImageName`.
    Map? chosenLayout;
    final layouts = asset['layouts'];
    if (layouts is List) {
      for (final entry in layouts) {
        if (entry is! Map || entry['baseImageName'] is! String) continue;
        final tl = entry['timeLayout'];
        final isPreferred =
            tl is Map &&
            (tl['alignment'] as num?)?.toInt() == align &&
            (tl['scale'] as num?)?.toInt() == scale;
        if (chosenLayout == null || isPreferred) {
          chosenLayout = entry;
          if (isPreferred) break;
        }
      }
    }
    final baseImageName = chosenLayout?['baseImageName'] as String?;
    if (baseImageName == null) return null;
    final jpgBytes = fileByName['Resources/$baseImageName'];
    if (jpgBytes == null ||
        !CustomFaceConfigBuilder.isSupportedImageBytes(
          jpgBytes,
          maxBytes: NativeFacePhotos.maxInputBytes,
        )) {
      return null;
    }

    var aot = 0.15;
    final rawAot = chosenLayout?['imageAOTBrightness'];
    if (rawAot is num && rawAot.isFinite) {
      aot = rawAot.toDouble().clamp(0.0, 1.0);
    }
    final photoPath = await savePhoto(jpgBytes);

    // Preserve verified fullColor RGBA foreground masks (`mask.style == 1`)
    // as a pixel-exact fullCanvas foreground layer. Other mask styles (e.g.
    // grayscale alpha mattes `style == 2`) are intentionally skipped rather
    // than misinterpreted as RGBA pixels.
    final slideStickers = <CustomStickerLayer>[];
    final mask = chosenLayout?['mask'];
    if (mask is Map &&
        (mask['style'] as num?)?.toInt() == 1 &&
        mask['imageName'] is String) {
      final maskName = mask['imageName'] as String;
      final maskBytes = fileByName['Resources/$maskName'];
      if (maskBytes != null &&
          CustomFaceConfigBuilder.isValidPngBytes(maskBytes)) {
        final maskPath = await saveSticker(maskBytes);
        if (maskPath != null && maskPath.isNotEmpty) {
          slideStickers.add(
            CustomStickerLayer(
              id: '$id-mask-$index',
              imagePath: maskPath,
              label: '3D Layer',
              x: 0.5,
              y: 0.5,
              size: 1.0,
              dropShadow: false,
              inFrontOfClock: true,
              fullCanvas: true,
            ),
          );
        }
      }
    }

    CustomMotionClip? motionClip;
    final videoInfo = asset['videoInfo'];
    if (videoInfo is Map && videoInfo['videoURL'] is String) {
      final vName = videoInfo['videoURL'] as String;
      final vBytes = fileByName['Resources/$vName'];
      if (vBytes != null &&
          vBytes.length >= CustomFaceRenderer.minResourceBytes &&
          vBytes.length <= CustomFaceConfigBuilder.maxVideoBytes) {
        final vPath = await saveVideo(vBytes);
        if (vPath != null) {
          final rawDur = (videoInfo['duration'] as num?)?.toDouble();
          final dur = (rawDur != null && rawDur.isFinite ? rawDur : 1.5).clamp(
            0.4,
            3.0,
          );
          final rawStill = (videoInfo['stillDisplayTime'] as num?)?.toDouble();
          final still =
              (rawStill != null && rawStill.isFinite ? rawStill : dur * 0.5)
                  .clamp(0.0, dur);
          var vw = 416;
          var vh = 512;
          final ca = videoInfo['cleanAperture'];
          if (ca is List &&
              ca.length >= 2 &&
              ca[1] is List &&
              (ca[1] as List).length >= 2) {
            vw = ((ca[1][0] as num?)?.toInt() ?? 416).clamp(128, 1024);
            vh = ((ca[1][1] as num?)?.toInt() ?? 512).clamp(128, 1576);
          }
          motionClip = CustomMotionClip(
            videoPath: vPath,
            durationSec: dur,
            stillDisplayTimeSec: still,
            width: vw,
            height: vh,
          );
        }
      }
    }

    return CustomFaceSlide(
      id: '$id-s$index',
      backgroundKind: photoPath != null
          ? CustomBackgroundKind.photo
          : CustomBackgroundKind.radialGradient,
      photoPath: photoPath,
      vignette: 0.0,
      timeScrim: 0.0,
      aotBrightness: aot,
      bezelKind: CustomBezelKind.none,
      stickerLayers: slideStickers,
      motionClip: motionClip,
      timeAlignment: align,
      timeScale: scale,
    );
  }
}
