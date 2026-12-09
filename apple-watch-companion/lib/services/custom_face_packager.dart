import 'dart:ui' as ui;
import 'package:flutter/foundation.dart';
import '../models/custom_face_design.dart';
import 'custom_face_packaging/custom_face_config_builder.dart';
import 'custom_face_packaging/custom_face_remix_importer.dart';
import 'custom_face_packaging/custom_face_zip_builder.dart';
import 'custom_face_renderer.dart';
import 'custom_face_studio_storage.dart';
import 'native_face_gallery.dart';
import 'native_face_photos.dart';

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
  static const int maxVideoBytes = CustomFaceConfigBuilder.maxVideoBytes;

  /// Default `style-color` token matching watchOS 26.2 `photos_26_2.json`
  /// `NTKParmesanFaceBundle` control groups for each photo style.
  static String defaultStyleColorFor(String photoStyle) =>
      CustomFaceConfigBuilder.defaultStyleColorFor(photoStyle);

  /// Matching `customData` key (`'2'`..`'6'`) remembered by watchOS 26.2 for
  /// each tinted Parmesan photo style.
  static String? customDataKeyForStyle(String photoStyle) =>
      CustomFaceConfigBuilder.customDataKeyForStyle(photoStyle);

  /// Resolves a valid `time-color` token using the loaded watchOS 26.2
  /// Parmesan profile when available.
  static String resolveTimeColor(String? requestedToken) =>
      CustomFaceConfigBuilder.resolveTimeColor(requestedToken);

  /// Resolves a valid `style-color` token for [photoStyle] using the loaded
  /// watchOS 26.2 Parmesan profile when available.
  static String resolveStyleColor(String photoStyle, String? requestedToken) =>
      CustomFaceConfigBuilder.resolveStyleColor(photoStyle, requestedToken);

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
        activePhotoImg = await CustomFaceConfigBuilder.decodeFileImage(
          design.photoPath!,
        );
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
            final decoded = await CustomFaceConfigBuilder.decodeFileImage(
              st.imagePath,
            );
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
        final decoded = await CustomFaceConfigBuilder.decodeFileImage(
          d.photoPath!,
        );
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
      return compute(
        CustomFaceZipBuilder.buildKaleidoscopeZip,
        (design, primary, timestamp),
      );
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
    return compute(CustomFaceZipBuilder.buildParmesanZip, (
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
  }) => CustomFaceRemixImporter.importForRemix(
    zipBytes,
    nameOverride: nameOverride,
    persistPhoto: persistPhoto,
    persistSticker: persistSticker,
    persistVideo: persistVideo,
  );

  static Map<String, dynamic> buildParmesanConfiguration(
    CustomFaceDesign design, {
    String? baseTemplateJson,
    String? resolvedStyleColor,
    String? resolvedTimeColor,
    DateTime? now,
  }) => CustomFaceConfigBuilder.buildParmesanConfiguration(
    design,
    baseTemplateJson: baseTemplateJson,
    resolvedStyleColor: resolvedStyleColor,
    resolvedTimeColor: resolvedTimeColor,
    now: now,
  );

  static Map<String, dynamic> buildKaleidoscopeConfiguration(
    CustomFaceDesign design, {
    DateTime? now,
  }) => CustomFaceConfigBuilder.buildKaleidoscopeConfiguration(
    design,
    now: now,
  );
}
