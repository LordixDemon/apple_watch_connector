import 'dart:typed_data';
import 'package:flutter/cupertino.dart';
import '../../l10n/strings.dart';
import '../../services/native_component_preview_image.dart';
import '../../services/native_component_previews.dart';
import '../../services/native_configured_previews.dart';
import '../../services/native_face_gallery.dart';
import 'native_face_preview_layers.dart';

export 'native_face_preview_layers.dart' show NativePreviewAssetResolver;

/// A verified native watch face render with live watchOS 26.2 complication,
/// monogram, and Photos compositing in exact NTKFaceView slot coordinates.
class NativeFacePreview extends StatelessWidget {
  final NativeFaceTemplate template;
  final double width;
  final Map<String, dynamic>? configuration;
  final String? configurationKey;
  final bool fallbackToDefault;
  final bool clipRounded;
  final double maxDpr;
  final String? monogramText;
  final Map<String, dynamic>? complicationCatalog;
  final Uint8List? photoBytes;
  final String? _matchedAsset;
  final bool _hideUnavailable;

  const NativeFacePreview({
    super.key,
    required this.template,
    this.width = 52,
    this.configuration,
    this.configurationKey,
    this.fallbackToDefault = true,
    this.clipRounded = true,
    this.maxDpr = 3.0,
    this.monogramText,
    this.complicationCatalog,
    this.photoBytes,
  }) : _matchedAsset = null,
       _hideUnavailable = false;

  const NativeFacePreview._matched({
    required this.template,
    required String asset,
  }) : _matchedAsset = asset,
       width = 36,
       configuration = null,
       configurationKey = null,
       fallbackToDefault = false,
       clipRounded = true,
       maxDpr = 3.0,
       monogramText = null,
       complicationCatalog = null,
       photoBytes = null,
       _hideUnavailable = false;

  const NativeFacePreview._candidate({
    required this.template,
    required this.configuration,
    this.configurationKey,
  }) : _matchedAsset = null,
       width = 36,
       fallbackToDefault = false,
       clipRounded = true,
       maxDpr = 3.0,
       monogramText = null,
       complicationCatalog = null,
       photoBytes = null,
       _hideUnavailable = true;

  static String caption(
    NativeFaceTemplate template,
    Map<String, dynamic>? configuration,
  ) {
    final key = NativeConfiguredPreviews.keyFor(template.family, configuration);
    return _caption(
      template,
      configuration,
      key == null ? null : NativeConfiguredPreviews.catalog.peek(key),
      NativeComponentPreviews.resolve(
        template.family,
        configuration,
        configurationKey: key,
      ),
      configurationKey: key,
      componentChecked: true,
    );
  }

  // A default sample is evidence only for the default customization. In
  // particular, changing a pigment fraction must not replace SUBDIALS with RINGS.
  static bool _matchesDefault(
    NativeFaceTemplate template,
    Map<String, dynamic>? configuration, {
    String? configurationKey,
  }) =>
      configuration == null ||
      identical(configuration, template.defaultConfiguration) ||
      (configurationKey ??
              NativeConfiguredPreviews.keyFor(
                template.family,
                configuration,
              )) ==
          template.defaultConfigurationKey;

  static String _caption(
    NativeFaceTemplate template,
    Map<String, dynamic>? configuration,
    String? asset,
    NativeComponentPreviewRequest? component, {
    String? configurationKey,
    bool componentChecked = false,
  }) => template.requiresPhotos
      ? Strings.current.nativeFaceDefaultPreview
      : asset != null ||
            component != null ||
            (!componentChecked &&
                NativeComponentPreviews.resolve(
                      template.family,
                      configuration,
                      configurationKey: configurationKey,
                    ) !=
                    null)
      ? Strings.current.nativeFaceStylePreview
      : _matchesDefault(
          template,
          configuration,
          configurationKey: configurationKey,
        )
      ? Strings.current.nativeFaceDefaultPreview
      : Strings.current.nativeFacePreviewUnavailable;

  static Object? _copyCustomization(Object? value) => switch (value) {
    Map map => <String, dynamic>{
      for (final entry in map.entries)
        entry.key.toString(): _copyCustomization(entry.value),
    },
    List list => [for (final item in list) _copyCustomization(item)],
    _ => value,
  };

  static Widget? option(
    NativeFaceTemplate template,
    Map<String, dynamic>? configuration,
    String field,
    String value,
  ) {
    if (configuration == null ||
        template.options[field]?.contains(value) != true) {
      return null;
    }
    // Only visual customization participates; no copy of opaque complication intents.
    final candidate = <String, dynamic>{
      'customization': _copyCustomization(configuration['customization']),
    };
    template.selectOption(candidate, field, value);
    final key = NativeConfiguredPreviews.keyFor(template.family, candidate);
    if (NativeComponentPreviews.resolve(
          template.family,
          candidate,
          configurationKey: key,
        ) !=
        null) {
      return NativeFacePreview._candidate(
        template: template,
        configuration: candidate,
        configurationKey: key,
      );
    }
    final asset = key == null
        ? null
        : NativeConfiguredPreviews.catalog.peek(key);
    if (asset == null) {
      final resolved =
          (key == null || NativeConfiguredPreviews.catalog.isResolved(key)) &&
          NativeComponentPreviews.isResolved(
            template.family,
            candidate,
            configurationKey: key,
          );
      return resolved
          ? null
          : NativeFacePreview._candidate(
              template: template,
              configuration: candidate,
              configurationKey: key,
            );
    }
    return NativeFacePreview._matched(template: template, asset: asset);
  }

  /// Quantizes preview decode width into 3 coarse global mip tiers (128 / 256 /
  /// 422) so Bento center, CollectionDetail, AllFaces, MyWatch, Creation, and
  /// Editor sticky headers share identical [ImageCache] GPU textures.
  @visibleForTesting
  static int bucketedCacheWidth(double width, double dpr) {
    final raw = (width * dpr).ceil();
    if (raw <= 144) return 128;
    if (raw <= 368) return 256;
    return 422;
  }

  @override
  Widget build(BuildContext context) {
    if (_matchedAsset != null) {
      return _buildImage(context, _matchedAsset, null, componentChecked: true);
    }
    // The template already contains a verified default render. Avoid starting
    // a metadata worker when the caller requested that sample without edits.
    if (template.requiresPhotos ||
        (configuration == null && fallbackToDefault)) {
      return _buildImage(
        context,
        template.previewAsset,
        null,
        componentChecked: true,
      );
    }
    final config =
        configuration ??
        (fallbackToDefault ? template.defaultConfiguration : null);
    final key =
        configurationKey ??
        (config == null
            ? null
            : identical(config, template.defaultConfiguration)
            ? template.defaultConfigurationKey
            : NativeConfiguredPreviews.keyFor(template.family, config));
    final syncComponent = NativeComponentPreviews.resolve(
      template.family,
      config,
      configurationKey: key,
    );
    if (syncComponent != null) {
      return _buildImage(
        context,
        null,
        syncComponent,
        configurationKey: key,
        componentChecked: true,
      );
    }
    // Fast-path: if both component & configured catalogs already resolved this
    // configuration synchronously (e.g., scrolling back over cached cards),
    // skip instantiating a StatefulWidget resolver completely.
    final compResolved = NativeComponentPreviews.isResolved(
      template.family,
      config,
      configurationKey: key,
    );
    final confResolved =
        key == null || NativeConfiguredPreviews.catalog.isResolved(key);
    if (compResolved && confResolved) {
      final syncAsset = key == null
          ? null
          : NativeConfiguredPreviews.catalog.peek(key);
      return _buildImage(
        context,
        syncAsset,
        null,
        configurationKey: key,
        componentChecked: true,
      );
    }
    return NativeUnifiedPreviewResolver(
      family: template.family,
      configuration: config,
      configurationKey: key,
      builder: (context, asset, component) => _buildImage(
        context,
        asset,
        component,
        configurationKey: key,
        componentChecked: true,
      ),
    );
  }

  Widget _buildImage(
    BuildContext context,
    String? asset,
    NativeComponentPreviewRequest? resolvedComponent, {
    String? configurationKey,
    bool componentChecked = false,
  }) {
    // Keep one native demo timeline across a supported shade range, including
    // its catalogued midpoint; mixing dates from two captures would flicker.
    final component =
        resolvedComponent ??
        (componentChecked
            ? null
            : NativeComponentPreviews.resolve(
                template.family,
                configuration,
                configurationKey: configurationKey,
              ));
    if (_hideUnavailable &&
        !template.requiresPhotos &&
        asset == null &&
        component == null) {
      return const SizedBox.shrink();
    }
    final verifiedAsset =
        asset ??
        ((template.requiresPhotos ||
                (fallbackToDefault &&
                    _matchesDefault(
                      template,
                      configuration,
                      configurationKey: configurationKey,
                    )))
            ? template.previewAsset
            : null);
    final height = width * 1.22;
    final dpr = MediaQuery.devicePixelRatioOf(context).clamp(1.0, maxDpr);
    final cacheWidth = bucketedCacheWidth(width, dpr);

    final Widget? baseFace;
    if (template.requiresPhotos) {
      baseFace = NativePhotosFaceLayer(
        template: template,
        configuration: configuration,
        photoBytes: photoBytes,
        cacheWidth: cacheWidth,
        width: width,
        height: height,
      );
    } else if (verifiedAsset == null && component == null) {
      baseFace = null;
    } else {
      baseFace = Image(
        image: component != null
            ? NativeComponentPreviewImage(component, cacheWidth: cacheWidth)
            : nativeFacePreviewImageProvider(verifiedAsset!, cacheWidth),
        fit: BoxFit.contain,
        filterQuality: FilterQuality.medium,
        gaplessPlayback: true,
        errorBuilder: (_, _, _) => const Icon(CupertinoIcons.clock),
      );
    }

    final overlays = baseFace == null
        ? const <Widget>[]
        : buildNativeComplicationOverlays(
            template: template,
            configuration: configuration,
            monogramText: monogramText,
            complicationCatalog: complicationCatalog,
            width: width,
            height: height,
            dpr: dpr,
          );

    final Widget content;
    if (baseFace == null) {
      content = const Icon(CupertinoIcons.clock);
    } else {
      final layered = overlays.isEmpty
          ? baseFace
          : Stack(fit: StackFit.expand, children: [baseFace, ...overlays]);
      content = clipRounded
          ? ClipRRect(
              borderRadius: BorderRadius.circular(width * .2),
              child: layered,
            )
          : layered;
    }

    return ExcludeSemantics(
      child: SizedBox(width: width, height: height, child: content),
    );
  }
}

/// Caption shares the same coalesced lookup as the image and never calls an
/// unrelated default sample the selected style while metadata is still loading.
class NativeFacePreviewCaption extends StatelessWidget {
  final NativeFaceTemplate template;
  final Map<String, dynamic>? configuration;
  final String? configurationKey;
  final TextStyle? style;

  const NativeFacePreviewCaption({
    super.key,
    required this.template,
    required this.configuration,
    this.configurationKey,
    this.style,
  });

  @override
  Widget build(BuildContext context) {
    if (template.requiresPhotos) {
      return Text(Strings.current.nativeFaceDefaultPreview, style: style);
    }
    final config = configuration ?? template.defaultConfiguration;
    final key =
        configurationKey ??
        (identical(config, template.defaultConfiguration)
            ? template.defaultConfigurationKey
            : NativeConfiguredPreviews.keyFor(template.family, config));
    final syncComponent = NativeComponentPreviews.resolve(
      template.family,
      config,
      configurationKey: key,
    );
    if (syncComponent != null) {
      return Text(Strings.current.nativeFaceStylePreview, style: style);
    }
    final compResolved = NativeComponentPreviews.isResolved(
      template.family,
      config,
      configurationKey: key,
    );
    final confResolved =
        key == null || NativeConfiguredPreviews.catalog.isResolved(key);
    if (compResolved && confResolved) {
      final syncAsset = key == null
          ? null
          : NativeConfiguredPreviews.catalog.peek(key);
      return Text(
        NativeFacePreview._caption(
          template,
          configuration,
          syncAsset,
          null,
          configurationKey: key,
          componentChecked: true,
        ),
        style: style,
      );
    }
    return NativeUnifiedPreviewResolver(
      family: template.family,
      configuration: config,
      configurationKey: key,
      builder: (_, asset, component) => Text(
        NativeFacePreview._caption(
          template,
          configuration,
          asset,
          component,
          configurationKey: key,
          componentChecked: true,
        ),
        style: style,
      ),
    );
  }
}
