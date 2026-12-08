import 'dart:convert';
import 'dart:typed_data';
import 'dart:ui' as ui;
import 'package:archive/archive.dart';
import 'package:crypto/crypto.dart';
import 'package:flutter/foundation.dart';
import '../models/custom_face_design.dart';
import 'custom_face_renderer.dart';
import 'custom_face_studio_storage.dart';
import 'native_face_edit_metadata.dart';
import 'native_face_gallery.dart';
import 'native_face_photos.dart';
import 'native_photos_plist.dart';
import 'native_watch_face_archive.dart';

/// Builds watchOS 26.2-validated `.watchface` ZIP packages from any
/// [CustomFaceDesign] for BOTH native custom-resource engines, AND imports
/// existing Parmesan/Kaleidoscope `.watchface` files back into Pro Studio for
/// remixing:
///
/// 1. [CustomFaceEngine.photosStudio] -> `com.apple.NTKParmesanFaceBundle`
///    (`version: 2`, `Resources/Images.plist` + base JPEG + optional
///    `mask: {imageName, style: 1}` fullColor RGBA PNG rendered IN FRONT OF the
///    live watchOS clock + optional `videoInfo` Live Motion `.mov` + custom
///    `imageAOTBrightness` + up to 24 cycling slides + full 186 time colors /
///    184 style colors / 15 numerals / complications).
/// 2. [CustomFaceEngine.kaleidoscopeStudio] -> `type:kaleidoscope`
///    (`NTKKaleidoscopeRichFaceBundle`, `content: "asset custom"`, `version: 1`
///    `Resources/Images.plist` + `512×512` JPEG + style + 3 live complications).
abstract final class CustomFacePackager {
  static const _validTypefaces = {'modern', 'classic', 'rounded'};
  static const _validStyles = {
    'natural',
    'bw',
    'monotone',
    'duotone',
    'tritone',
    'colorBackdrop',
    'colorBackdropMono',
  };
  static const _validKaleidoscopeStyles = {
    'fullscreen facet',
    'faceted',
    'radial',
    'limit',
  };
  static const int maxVideoBytes = 3900000;

  /// Default `style-color` token matching watchOS 26.2 `photos_26_2.json`
  /// `NTKParmesanFaceBundle` control groups for each photo style.
  static String defaultStyleColorFor(String photoStyle) => switch (photoStyle) {
    'tritone' => 'tritone.tritone-01',
    'monotone' ||
    'duotone' ||
    'colorBackdrop' ||
    'colorBackdropMono' => 'standard.red',
    _ => 'plain.plain',
  };

  /// Matching `customData` key (`'2'`..`'6'`) remembered by watchOS 26.2 for
  /// each tinted Parmesan photo style.
  static String? customDataKeyForStyle(String photoStyle) =>
      switch (photoStyle) {
        'monotone' => '2',
        'duotone' => '3',
        'tritone' => '4',
        'colorBackdrop' => '5',
        'colorBackdropMono' => '6',
        _ => null,
      };

  /// Resolves a valid `time-color` token using the loaded watchOS 26.2
  /// Parmesan profile when available.
  static String resolveTimeColor(String? requestedToken) {
    final trimmed = requestedToken?.trim();
    if (trimmed == null || trimmed.isEmpty) {
      return 'seasons.spring2015.white';
    }
    final profile = NativeFaceGallery.profile(
      'bundle:com.apple.NTKParmesanFaceBundle',
    );
    if (profile != null) {
      for (final control in profile.controls) {
        if (control.path.isNotEmpty && control.path.last == 'time-color') {
          final group = control.groups['*'];
          if (group != null && group.labels.isNotEmpty) {
            if (group.labels.containsKey(trimmed)) return trimmed;
            return 'seasons.spring2015.white';
          }
        }
      }
    }
    return trimmed;
  }

  /// Resolves a valid `style-color` token for [photoStyle] using the loaded
  /// watchOS 26.2 Parmesan profile when available.
  static String resolveStyleColor(String photoStyle, String? requestedToken) {
    final trimmed = requestedToken?.trim();
    if (trimmed == null || trimmed.isEmpty) {
      return defaultStyleColorFor(photoStyle);
    }
    if (photoStyle == 'natural' || photoStyle == 'bw') {
      return 'plain.plain';
    }
    final profile = NativeFaceGallery.profile(
      'bundle:com.apple.NTKParmesanFaceBundle',
    );
    if (profile != null) {
      for (final control in profile.controls) {
        if (control.path.isNotEmpty && control.path.last == 'style-color') {
          final group = control.groups[photoStyle];
          if (group != null) {
            if (group.labels.containsKey(trimmed)) return trimmed;
            return defaultStyleColorFor(photoStyle);
          }
        }
      }
    }
    if (photoStyle == 'tritone' && !trimmed.startsWith('tritone.')) {
      return defaultStyleColorFor(photoStyle);
    }
    if (photoStyle != 'tritone' && trimmed.startsWith('tritone.')) {
      return defaultStyleColorFor(photoStyle);
    }
    return trimmed;
  }

  /// Renders and packages a [CustomFaceDesign] (including all multi-slide
  /// album entries, stickers, 3D depth brush cutouts, and Live Motion `.mov`
  /// clips) into a verified watchOS 26.2 `.watchface` ZIP.
  static Future<Uint8List> package(
    CustomFaceDesign design, {
    ui.Image? userPhoto,
    Map<String, ui.Image> stickerImages = const {},
    Uint8List? primaryMotionVideoBytes,
    List<RenderedCustomFaceAssets> extraSlides = const [],
    DateTime? now,
  }) async {
    final primaryVideo =
        primaryMotionVideoBytes ??
        (design.hasMotionVideo
            ? await CustomFaceStudioStorage.readBytes(
                design.motionClip!.videoPath,
              )
            : null);

    // Ensure any stickers referenced by the active slide are decoded if not
    // already supplied by the active Studio screen.
    final ownedImages = <ui.Image>[];
    final cachedStickers = Map<String, ui.Image>.of(stickerImages);
    final cachedPhotos = <String, ui.Image>{};
    try {
      ui.Image? activePhotoImg = userPhoto;
      if (activePhotoImg != null && design.photoPath != null) {
        cachedPhotos[design.photoPath!] = activePhotoImg;
      } else if (activePhotoImg == null &&
          design.backgroundKind == CustomBackgroundKind.photo &&
          design.photoPath != null) {
        activePhotoImg = await _decodeFileImage(design.photoPath!);
        if (activePhotoImg != null) {
          ownedImages.add(activePhotoImg);
          cachedPhotos[design.photoPath!] = activePhotoImg;
        }
      }

      Future<Map<String, ui.Image>> stickersFor(CustomFaceDesign d) async {
        final out = <String, ui.Image>{};
        for (final st in d.stickerLayers) {
          if (!st.visible || st.imagePath.isEmpty) continue;
          final existing = cachedStickers[st.imagePath];
          if (existing != null) {
            out[st.imagePath] = existing;
          } else {
            final decoded = await _decodeFileImage(st.imagePath);
            if (decoded != null) {
              ownedImages.add(decoded);
              cachedStickers[st.imagePath] = decoded;
              out[st.imagePath] = decoded;
            }
          }
        }
        return out;
      }

      Future<ui.Image?> photoFor(CustomFaceDesign d) async {
        if (d.backgroundKind != CustomBackgroundKind.photo ||
            d.photoPath == null) {
          return null;
        }
        final cached = cachedPhotos[d.photoPath!];
        if (cached != null) return cached;
        final decoded = await _decodeFileImage(d.photoPath!);
        if (decoded != null) {
          ownedImages.add(decoded);
          cachedPhotos[d.photoPath!] = decoded;
        }
        return decoded;
      }

      if (design.engine == CustomFaceEngine.photosStudio &&
          extraSlides.isEmpty &&
          design.extraSlides.isNotEmpty) {
        // Render every slide in canonical album order (0..N-1), invariant under
        // which slide the user currently has open in the editor.
        final allSlides = design.orderedSlides
            .take(NativeFacePhotos.maxPhotos)
            .toList();
        final activeIdx = design.normalizedActiveSlideIndex;
        final renderedAll = <RenderedCustomFaceAssets>[];
        for (var i = 0; i < allSlides.length; i++) {
          final isActive = i == activeIdx;
          final slideDesign = isActive ? design : design.forSlide(allSlides[i]);
          final slidePhoto = isActive
              ? activePhotoImg
              : await photoFor(slideDesign);
          final slideStickers = await stickersFor(slideDesign);
          final slideVideo = isActive
              ? primaryVideo
              : (slideDesign.hasMotionVideo
                    ? await CustomFaceStudioStorage.readBytes(
                        slideDesign.motionClip!.videoPath,
                      )
                    : null);
          renderedAll.add(
            await CustomFaceRenderer.renderForWatch(
              slideDesign,
              userPhoto: slidePhoto,
              stickerImages: slideStickers,
              motionVideoBytes: slideVideo,
            ),
          );
        }
        return await packageRendered(
          design,
          renderedAll.first,
          extraSlides: renderedAll.sublist(1),
          now: now,
        );
      }

      final primaryStickers = await stickersFor(design);
      final primary = await CustomFaceRenderer.renderForWatch(
        design,
        userPhoto: activePhotoImg,
        stickerImages: primaryStickers,
        motionVideoBytes: primaryVideo,
      );

      return await packageRendered(
        design,
        primary,
        extraSlides: extraSlides,
        now: now,
      );
    } finally {
      for (final img in ownedImages) {
        img.dispose();
      }
    }
  }

  /// Packages already-rendered assets off the UI isolate.
  static Future<Uint8List> packageRendered(
    CustomFaceDesign design,
    RenderedCustomFaceAssets primary, {
    List<RenderedCustomFaceAssets> extraSlides = const [],
    DateTime? now,
  }) {
    final timestamp = now ?? DateTime.now();
    if (design.engine == CustomFaceEngine.kaleidoscopeStudio) {
      return compute(_buildKaleidoscopeZip, (design, primary, timestamp));
    }
    final slides = [primary, ...extraSlides];
    if (slides.length > NativeFacePhotos.maxPhotos) {
      throw const FormatException('Maximum 24 custom slides supported.');
    }
    var totalBytes = 0;
    for (final s in slides) {
      totalBytes += s.baseJpeg.length + (s.foregroundMaskPng?.length ?? 0);
      final vb = s.motionVideoBytes;
      if (s.motionClip != null && vb != null) {
        if (vb.length > maxVideoBytes) {
          throw const FormatException(
            'Motion video clip exceeds native 3.9 MiB limit.',
          );
        }
        if (vb.length >= CustomFaceRenderer.minResourceBytes) {
          totalBytes += vb.length;
        }
      }
    }
    if (totalBytes > NativeFacePhotos.maxTotalPhotoBytes) {
      throw const FormatException('Custom face resources exceed 12 MiB.');
    }
    final parmesanProfile = NativeFaceGallery.profile(
      'bundle:com.apple.NTKParmesanFaceBundle',
    );
    final resolvedStyleColor = resolveStyleColor(
      design.photoStyle,
      design.styleColorToken,
    );
    final resolvedTimeColor = resolveTimeColor(design.timeColorToken);
    return compute(_buildParmesanZip, (
      design,
      slides,
      parmesanProfile?.configurationJson,
      resolvedStyleColor,
      resolvedTimeColor,
      timestamp,
    ));
  }

  /// Imports an existing Parmesan (`com.apple.NTKParmesanFaceBundle`) or
  /// Kaleidoscope (`type:kaleidoscope` / `type:kaleidoscope rich`) `.watchface`
  /// archive back into a fully editable Pro Studio [CustomFaceDesign]
  /// (including multi-slide albums, `mask.style = 1` RGBA 3D foreground layers,
  /// and attached Live Motion clips).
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
    Map<String, Map<String, dynamic>> filterComps(Set<String> allowedSlots) {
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

    final id = 'remix-${DateTime.now().millisecondsSinceEpoch}';

    if (family == 'type:kaleidoscope' || family == 'type:kaleidoscope rich') {
      final first = imageList.first is Map
          ? Map<String, dynamic>.from(imageList.first as Map)
          : const <String, dynamic>{};
      final imageUrl = first['imageURL'] as String?;
      final imgBytes =
          imageUrl == null ? null : fileByName['Resources/$imageUrl'];
      if (imgBytes == null ||
          !_isSupportedImageBytes(
            imgBytes,
            maxBytes: NativeFacePhotos.maxInputBytes,
          )) {
        throw const FormatException(
          'Kaleidoscope image resource missing or invalid.',
        );
      }
      final savedPath = await savePhoto(imgBytes);
      final style = custom['style'] as String? ?? 'radial';
      final kaleidoComps = filterComps(const {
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
        kaleidoscopeStyle: _validKaleidoscopeStyles.contains(style)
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

    if (family != 'bundle:com.apple.NTKParmesanFaceBundle') {
      throw const FormatException(
        'Remix supports Photos (Parmesan) and Kaleidoscope .watchface files.',
      );
    }

    final colorSlots =
        (custom['color'] is Map && (custom['color'] as Map)['slots'] is Map)
        ? Map<String, dynamic>.from((custom['color'] as Map)['slots'] as Map)
        : const <String, dynamic>{};
    final typeface = _validTypefaces.contains(custom['typeface'])
        ? custom['typeface'] as String
        : 'modern';
    final photoStyle = _validStyles.contains(custom['style'])
        ? custom['style'] as String
        : 'natural';
    final numerals =
        custom['numerals'] is String &&
            RegExp(
              r'^style ([1-9]|1[0-5])$',
            ).hasMatch(custom['numerals'] as String)
        ? custom['numerals'] as String
        : 'style 1';
    final timeColor = resolveTimeColor(colorSlots['time-color'] as String?);
    final rawStyleColor = colorSlots['style-color'] as String?;
    final resolvedStyle = resolveStyleColor(photoStyle, rawStyleColor);
    final styleColor = resolvedStyle == 'plain.plain' ? null : resolvedStyle;
    final parmesanComps = filterComps(const {'top', 'bottom'});

    final parsedSlides = <CustomFaceSlide>[];
    for (var i = 0;
        i < imageList.length && parsedSlides.length < NativeFacePhotos.maxPhotos;
        i++) {
      final asset = imageList[i];
      if (asset is! Map) continue;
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
      if (baseImageName == null) continue;
      final jpgBytes = fileByName['Resources/$baseImageName'];
      if (jpgBytes == null ||
          !_isSupportedImageBytes(
            jpgBytes,
            maxBytes: NativeFacePhotos.maxInputBytes,
          )) {
        continue;
      }
      double aot = 0.15;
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
        if (maskBytes != null && _isValidPngBytes(maskBytes)) {
          final maskPath = await saveSticker(maskBytes);
          if (maskPath != null && maskPath.isNotEmpty) {
            slideStickers.add(
              CustomStickerLayer(
                id: '$id-mask-$i',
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
            vBytes.length <= maxVideoBytes) {
          final vPath = await saveVideo(vBytes);
          if (vPath != null) {
            final rawDur = (videoInfo['duration'] as num?)?.toDouble();
            final dur = (rawDur != null && rawDur.isFinite ? rawDur : 1.5)
                .clamp(0.4, 3.0);
            final rawStill = (videoInfo['stillDisplayTime'] as num?)?.toDouble();
            final still =
                (rawStill != null && rawStill.isFinite ? rawStill : dur * 0.5)
                    .clamp(0.0, dur);
            int vw = 416;
            int vh = 512;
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

      parsedSlides.add(
        CustomFaceSlide(
          id: '$id-s$i',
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
        ),
      );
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

  static Map<String, dynamic> buildParmesanConfiguration(
    CustomFaceDesign design, {
    String? baseTemplateJson,
    String? resolvedStyleColor,
    String? resolvedTimeColor,
    DateTime? now,
  }) {
    final base = baseTemplateJson != null
        ? Map<String, dynamic>.from(
            jsonDecode(baseTemplateJson) as Map<String, dynamic>,
          )
        : <String, dynamic>{
            'analytics id': 'parmesan',
            'face type': 'bundle',
            'bundle id': 'com.apple.NTKParmesanFaceBundle',
            'resource directory': true,
            'forMigration': false,
            'version': 4,
            'customData': {
              '0': 'plain.plain',
              '1': 'plain.plain',
              '2': 'standard.red',
              '3': 'standard.red',
              '4': 'tritone.tritone-01',
              '5': 'standard.red',
              '6': 'standard.red',
            },
          };

    final typeface = _validTypefaces.contains(design.typeface)
        ? design.typeface
        : 'modern';
    final style = _validStyles.contains(design.photoStyle)
        ? design.photoStyle
        : 'natural';
    final numerals = RegExp(r'^style ([1-9]|1[0-5])$').hasMatch(design.numerals)
        ? design.numerals
        : 'style 1';
    // WatchOS 26.2 uses `preferredTimeLayout` (exact alignment + scale)
    // deterministically when customization.position is 'dynamic'.
    const position = 'dynamic';
    final timeColor =
        resolvedTimeColor ?? resolveTimeColor(design.timeColorToken);
    final styleColor =
        resolvedStyleColor ??
        resolveStyleColor(style, design.styleColorToken);

    final customDataKey = customDataKeyForStyle(style);
    if (customDataKey != null) {
      final cd = base['customData'] is Map
          ? Map<String, dynamic>.from(base['customData'] as Map)
          : <String, dynamic>{};
      cd[customDataKey] = styleColor;
      base['customData'] = cd;
    }

    base['resource directory'] = true;
    base['customization'] = {
      'content': 'manual',
      'typeface': typeface,
      'position': position,
      'style': style,
      'numerals': numerals,
      'color': {
        'slots': {'style-color': styleColor, 'time-color': timeColor},
      },
    };

    final comps = <String, dynamic>{};
    for (final slot in const ['top', 'bottom']) {
      final value = design.photosComplications[slot];
      if (value != null && value.isNotEmpty) {
        comps[slot] = Map<String, dynamic>.from(value);
      }
    }
    if (comps.isNotEmpty) {
      base['complications'] = comps;
    } else {
      base.remove('complications');
    }

    return NativeFaceEditMetadata.forGalleryAddition(base, now: now);
  }

  static Map<String, dynamic> buildKaleidoscopeConfiguration(
    CustomFaceDesign design, {
    DateTime? now,
  }) {
    final style = _validKaleidoscopeStyles.contains(design.kaleidoscopeStyle)
        ? design.kaleidoscopeStyle
        : 'radial';
    final config = <String, dynamic>{
      'analytics id': 'kaleidoscope',
      'face type': 'kaleidoscope',
      'resource directory': true,
      'forMigration': false,
      'version': 4,
      'customization': {'content': 'asset custom', 'style': style},
    };
    final comps = <String, dynamic>{};
    for (final slot in const ['top left', 'top right', 'bottom center']) {
      final value = design.kaleidoscopeComplications[slot];
      if (value != null && value.isNotEmpty) {
        comps[slot] = Map<String, dynamic>.from(value);
      }
    }
    if (comps.isNotEmpty) {
      config['complications'] = comps;
    }
    return NativeFaceEditMetadata.forGalleryAddition(config, now: now);
  }

  static Uint8List _buildParmesanZip(
    (
      CustomFaceDesign,
      List<RenderedCustomFaceAssets>,
      String?,
      String,
      String,
      DateTime,
    )
    input,
  ) {
    final (
      design,
      slides,
      baseTemplateJson,
      resolvedStyleColor,
      resolvedTimeColor,
      now,
    ) = input;
    final archive = Archive();
    final files = <String>{};
    final assignedIds = <String>{};
    final assets = <Map<String, dynamic>>[];

    final modDateCf = now.millisecondsSinceEpoch / 1000.0 - 978307200.0;

    for (final slide in slides) {
      _validateJpeg(
        slide.baseJpeg,
        slide.width,
        slide.height,
        maxBytes: CustomFaceRenderer.maxParmesanBytes,
      );
      final digest = sha256.convert(slide.baseJpeg).toString();
      var id = digest;
      var suffix = 0;
      while (!assignedIds.add(id)) {
        id = '$digest-${++suffix}';
      }
      final baseName = '$id.jpg';
      if (files.add('Resources/$baseName')) {
        archive.addFile(
          ArchiveFile(
            'Resources/$baseName',
            slide.baseJpeg.length,
            slide.baseJpeg,
          ),
        );
      }

      String? maskName;
      final fgPng = slide.foregroundMaskPng;
      if (fgPng != null) {
        _validatePng(fgPng);
        maskName = '$id-fg.png';
        if (files.add('Resources/$maskName')) {
          archive.addFile(
            ArchiveFile('Resources/$maskName', fgPng.length, fgPng),
          );
        }
      }

      Map<String, dynamic>? videoInfo;
      final clip = slide.motionClip;
      final videoBytes = slide.motionVideoBytes;
      if (clip != null &&
          videoBytes != null &&
          videoBytes.length >= CustomFaceRenderer.minResourceBytes &&
          videoBytes.length <= maxVideoBytes) {
        final videoName = '$id.mov';
        if (files.add('Resources/$videoName')) {
          archive.addFile(
            ArchiveFile('Resources/$videoName', videoBytes.length, videoBytes),
          );
        }
        // Verified watchOS 26.2 `NTKParmesanAssetVideoInfo` Swift Codable schema:
        // `cleanAperture` MUST be nested 2x2 array `[[x, y], [w, h]]`.
        videoInfo = {
          'videoURL': videoName,
          'duration': clip.durationSec,
          'stillDisplayTime': clip.stillDisplayTimeSec,
          'cleanAperture': [
            [0, 0],
            [clip.width, clip.height],
          ],
        };
      }

      final alignment = slide.timeAlignment.clamp(0, 1);
      final scale = slide.timeScale.clamp(0, 3);
      final aotBrightness = slide.aotBrightness.clamp(0.0, 1.0);

      // Native Swift Dictionary encoding alternates TimeLayout key and value dicts.
      final layouts = <Map<String, dynamic>>[];
      for (var a = 0; a < 2; a++) {
        for (var s = 0; s < 4; s++) {
          final tl = {'alignment': a, 'scale': s};
          layouts.add(tl);
          final entry = <String, dynamic>{
            'timeLayout': tl,
            'baseImageName': baseName,
            'originalCrop': {
              'origin': {'x': 0, 'y': 0},
              'size': {'width': 1, 'height': 1},
            },
            'imageAOTBrightness': aotBrightness,
            'userEdited': true,
          };
          if (maskName != null) {
            // Verified watchOS 26.2 `NTKParmesanAssetMask` style 1 = fullColor
            // RGBA foreground PNG composited directly IN FRONT OF live clock!
            entry['mask'] = {'imageName': maskName, 'style': 1};
          }
          layouts.add(entry);
        }
      }

      final assetMap = <String, dynamic>{
        'localIdentifier': id,
        'modificationDate': modDateCf,
        'presentationSize': [slide.width, slide.height],
        'preferredTimeLayout': {'alignment': alignment, 'scale': scale},
        'layouts': layouts,
      };
      if (videoInfo != null) {
        assetMap['videoInfo'] = videoInfo;
      }
      assets.add(assetMap);
    }

    final manifest = NativePhotosPlist.encode({
      'version': 2,
      'imageList': assets,
    });
    archive.addFile(
      ArchiveFile('Resources/Images.plist', manifest.length, manifest),
    );

    final config = buildParmesanConfiguration(
      design,
      baseTemplateJson: baseTemplateJson,
      resolvedStyleColor: resolvedStyleColor,
      resolvedTimeColor: resolvedTimeColor,
      now: now,
    );
    final configBytes = Uint8List.fromList(utf8.encode(jsonEncode(config)));
    archive.addFile(ArchiveFile('face.json', configBytes.length, configBytes));

    final zipBytes = Uint8List.fromList(ZipEncoder().encode(archive)!);
    if (zipBytes.length > NativeWatchFaceArchive.maxBytes) {
      throw const FormatException(
        'Custom .watchface package exceeds native 16 MiB limit.',
      );
    }
    NativeWatchFaceArchive.configuration(zipBytes);
    return zipBytes;
  }

  static Uint8List _buildKaleidoscopeZip(
    (CustomFaceDesign, RenderedCustomFaceAssets, DateTime) input,
  ) {
    final (design, slide, now) = input;
    _validateJpeg(
      slide.baseJpeg,
      slide.width,
      slide.height,
      maxBytes: CustomFaceRenderer.maxKaleidoscopeBytes,
    );

    final archive = Archive();
    final id = sha256.convert(slide.baseJpeg).toString();
    final imageName = '$id.jpg';
    archive.addFile(
      ArchiveFile('Resources/$imageName', slide.baseJpeg.length, slide.baseJpeg),
    );

    // Whole-second UTC DateTime required by XML plist `<date>` encoding.
    final utcNow = now.toUtc();
    final plistDate = DateTime.utc(
      utcNow.year,
      utcNow.month,
      utcNow.day,
      utcNow.hour,
      utcNow.minute,
      utcNow.second,
    );

    final w = slide.width.toDouble();
    final h = slide.height.toDouble();
    final manifest = NativePhotosPlist.encode({
      'version': 1,
      'imageList': [
        {
          'cropH': h,
          'cropW': w,
          'cropX': 0.0,
          'cropY': 0.0,
          'imageURL': imageName,
          'irisDuration': 0,
          'irisStillDisplayTime': 0,
          'irisVideoURL': '',
          'isIris': false,
          'localIdentifier': id,
          'modificationDate': plistDate,
          'originalCropH': h,
          'originalCropW': w,
          'originalCropX': 0.0,
          'originalCropY': 0.0,
        },
      ],
    });
    archive.addFile(
      ArchiveFile('Resources/Images.plist', manifest.length, manifest),
    );

    final config = buildKaleidoscopeConfiguration(design, now: now);
    final configBytes = Uint8List.fromList(utf8.encode(jsonEncode(config)));
    archive.addFile(ArchiveFile('face.json', configBytes.length, configBytes));

    final zipBytes = Uint8List.fromList(ZipEncoder().encode(archive)!);
    if (zipBytes.length > NativeWatchFaceArchive.maxBytes) {
      throw const FormatException(
        'Custom .watchface package exceeds native 16 MiB limit.',
      );
    }
    NativeWatchFaceArchive.configuration(zipBytes);
    return zipBytes;
  }

  static bool _isSupportedImageBytes(Uint8List bytes, {required int maxBytes}) {
    if (bytes.length < CustomFaceRenderer.minResourceBytes ||
        bytes.length > maxBytes ||
        bytes.length < 8) {
      return false;
    }
    final isJpeg = bytes[0] == 0xFF && bytes[1] == 0xD8;
    final isPng =
        bytes[0] == 0x89 &&
        bytes[1] == 0x50 &&
        bytes[2] == 0x4E &&
        bytes[3] == 0x47;
    return isJpeg || isPng;
  }

  static bool _isValidPngBytes(Uint8List bytes) =>
      bytes.length >= CustomFaceRenderer.minResourceBytes &&
      bytes.length <= CustomFaceRenderer.maxParmesanBytes &&
      bytes.length >= 8 &&
      bytes[0] == 0x89 &&
      bytes[1] == 0x50 &&
      bytes[2] == 0x4E &&
      bytes[3] == 0x47;

  static Future<ui.Image?> _decodeFileImage(String path) async {
    final bytes = await CustomFaceStudioStorage.readBytes(path);
    if (bytes == null || bytes.isEmpty) return null;
    try {
      final codec = await ui.instantiateImageCodec(bytes);
      final frame = await codec.getNextFrame();
      codec.dispose();
      return frame.image;
    } on Exception {
      return null;
    }
  }

  static void _validateJpeg(
    Uint8List bytes,
    int width,
    int height, {
    required int maxBytes,
  }) {
    if (bytes.length < CustomFaceRenderer.minResourceBytes ||
        bytes.length > maxBytes ||
        bytes[0] != 0xFF ||
        bytes[1] != 0xD8 ||
        width < 1 ||
        width > 1024 ||
        height < 1 ||
        height > 1576) {
      throw const FormatException('Invalid custom face JPEG asset.');
    }
  }

  static void _validatePng(Uint8List bytes) {
    if (bytes.length < CustomFaceRenderer.minResourceBytes ||
        bytes.length > CustomFaceRenderer.maxParmesanBytes ||
        bytes.length < 8 ||
        bytes[0] != 0x89 ||
        bytes[1] != 0x50 ||
        bytes[2] != 0x4E ||
        bytes[3] != 0x47) {
      throw const FormatException('Invalid custom face foreground PNG mask.');
    }
  }
}
