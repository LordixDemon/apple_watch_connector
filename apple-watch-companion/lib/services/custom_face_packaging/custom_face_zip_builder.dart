import 'dart:convert';
import 'dart:typed_data';
import 'package:archive/archive.dart';
import 'package:crypto/crypto.dart';
import '../../models/custom_face_design.dart';
import '../custom_face_renderer.dart';
import '../native_photos_plist.dart';
import '../native_watch_face_archive.dart';
import 'custom_face_config_builder.dart';

/// Isolate-safe ZIP builders producing watchOS 26.2-validated `.watchface`
/// archives for Parmesan (`NTKParmesanFaceBundle`) and Kaleidoscope
/// (`NTKKaleidoscopeRichFaceBundle`).
abstract final class CustomFaceZipBuilder {
  static Uint8List buildParmesanZip(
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
      CustomFaceConfigBuilder.validateJpeg(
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
        CustomFaceConfigBuilder.validatePng(fgPng);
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
          videoBytes.length <= CustomFaceConfigBuilder.maxVideoBytes) {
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

    final config = CustomFaceConfigBuilder.buildParmesanConfiguration(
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

  static Uint8List buildKaleidoscopeZip(
    (CustomFaceDesign, RenderedCustomFaceAssets, DateTime) input,
  ) {
    final (design, slide, now) = input;
    CustomFaceConfigBuilder.validateJpeg(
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

    final config = CustomFaceConfigBuilder.buildKaleidoscopeConfiguration(
      design,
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
}
