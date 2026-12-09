import 'dart:convert';
import 'dart:typed_data';
import 'dart:ui' as ui;
import '../../models/custom_face_design.dart';
import '../custom_face_renderer.dart';
import '../custom_face_studio_storage.dart';
import '../native_face_edit_metadata.dart';
import '../native_face_gallery.dart';

/// Builds watchOS 26.2 Parmesan & Kaleidoscope `face.json` configurations,
/// resolves pigment style/time color tokens against loaded NTK profiles, and
/// validates/decodes image resource bytes.
abstract final class CustomFaceConfigBuilder {
  static const validTypefaces = {'modern', 'classic', 'rounded'};
  static const validStyles = {
    'natural',
    'bw',
    'monotone',
    'duotone',
    'tritone',
    'colorBackdrop',
    'colorBackdropMono',
  };
  static const validKaleidoscopeStyles = {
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

    final typeface = validTypefaces.contains(design.typeface)
        ? design.typeface
        : 'modern';
    final style = validStyles.contains(design.photoStyle)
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
    final style = validKaleidoscopeStyles.contains(design.kaleidoscopeStyle)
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

  static bool isSupportedImageBytes(Uint8List bytes, {required int maxBytes}) {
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

  static bool isValidPngBytes(Uint8List bytes) =>
      bytes.length >= CustomFaceRenderer.minResourceBytes &&
      bytes.length <= CustomFaceRenderer.maxParmesanBytes &&
      bytes.length >= 8 &&
      bytes[0] == 0x89 &&
      bytes[1] == 0x50 &&
      bytes[2] == 0x4E &&
      bytes[3] == 0x47;

  static Future<ui.Image?> decodeFileImage(String path) async {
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

  static void validateJpeg(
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

  static void validatePng(Uint8List bytes) {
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
