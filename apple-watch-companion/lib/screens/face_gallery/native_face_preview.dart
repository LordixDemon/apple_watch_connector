import 'dart:convert';
import 'dart:typed_data';
import 'package:flutter/cupertino.dart';
import '../../services/native_face_gallery.dart';
import '../../services/native_configured_previews.dart';
import '../../services/native_indexed_preview_image.dart';
import '../../services/native_component_previews.dart';
import '../../services/native_component_preview_image.dart';
import '../../services/native_complication_presentation.dart';
import '../../services/native_complication_visuals.dart';
import '../../services/native_preview_catalog.dart';
import '../../l10n/strings.dart';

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
  }) : _matchedAsset = null,
       width = 36,
       configurationKey = null,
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
  ) => _caption(
    template,
    configuration,
    NativeConfiguredPreviews.asset(template.family, configuration),
    NativeComponentPreviews.resolve(template.family, configuration),
  );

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
              NativeConfiguredPreviews.keyFor(template.family, configuration)) ==
          template.defaultConfigurationKey;

  static String _caption(
    NativeFaceTemplate template,
    Map<String, dynamic>? configuration,
    String? asset,
    NativeComponentPreviewRequest? component,
  ) =>
      template.requiresPhotos
      ? Strings.current.nativeFaceDefaultPreview
      : asset != null ||
            component != null ||
            NativeComponentPreviews.resolve(template.family, configuration) !=
                null
      ? Strings.current.nativeFaceStylePreview
      : _matchesDefault(template, configuration)
      ? Strings.current.nativeFaceDefaultPreview
      : Strings.current.nativeFacePreviewUnavailable;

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
      'customization': jsonDecode(jsonEncode(configuration['customization'])),
    };
    template.selectOption(candidate, field, value);
    if (NativeComponentPreviews.resolve(template.family, candidate) != null) {
      return NativeFacePreview._candidate(
        template: template,
        configuration: candidate,
      );
    }
    final asset = NativeConfiguredPreviews.asset(template.family, candidate);
    if (asset == null) {
      final key = NativeConfiguredPreviews.keyFor(template.family, candidate)!;
      final resolved =
          NativeConfiguredPreviews.catalog.isResolved(key) &&
          NativeComponentPreviews.isResolved(template.family, candidate);
      return resolved
          ? null
          : NativeFacePreview._candidate(
              template: template,
              configuration: candidate,
            );
    }
    return NativeFacePreview._matched(template: template, asset: asset);
  }

  /// Quantizes preview decode width into discrete buckets (matching Apple's
  /// BucketedSnapshotKey pattern) so nearby gallery card widths share cached
  /// GPU textures while never exceeding the logical DPR target.
  static int _bucketedCacheWidth(double width, double dpr) {
    final raw = (width * dpr).ceil();
    if (raw < 96) return raw.clamp(1, 1024);
    final bucketed = (raw ~/ 32) * 32;
    return bucketed.clamp(64, raw);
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
    return _NativeUnifiedPreviewResolver(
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
    final cacheWidth = _bucketedCacheWidth(width, dpr);

    final Widget? baseFace;
    if (template.requiresPhotos) {
      baseFace = _buildPhotosFace(cacheWidth, width, height);
    } else if (verifiedAsset == null && component == null) {
      baseFace = null;
    } else {
      baseFace = Image(
        image: component != null
            ? NativeComponentPreviewImage(component, cacheWidth: cacheWidth)
            : _image(verifiedAsset!, cacheWidth),
        fit: BoxFit.contain,
        filterQuality: FilterQuality.medium,
        gaplessPlayback: true,
        errorBuilder: (_, _, _) => const Icon(CupertinoIcons.clock),
      );
    }

    final overlays = baseFace == null
        ? const <Widget>[]
        : _buildComplicationOverlays(width, height, dpr);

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

  Widget _buildPhotosFace(int cacheWidth, double w, double h) {
    final customization = configuration?['customization'];
    final style = customization is Map ? customization['style']?.toString() : null;
    final position = customization is Map
        ? customization['position']?.toString()
        : null;
    final typeface = customization is Map
        ? customization['typeface']?.toString()
        : null;

    Widget photo;
    if (photoBytes != null && photoBytes!.isNotEmpty) {
      photo = Image.memory(
        photoBytes!,
        fit: BoxFit.cover,
        cacheWidth: cacheWidth,
        errorBuilder: (_, _, _) => Image(
          image: _image(template.previewAsset, cacheWidth),
          fit: BoxFit.cover,
          errorBuilder: (_, _, _) => const Icon(CupertinoIcons.photo),
        ),
      );
    } else {
      photo = Image(
        image: _image(template.previewAsset, cacheWidth),
        fit: BoxFit.cover,
        errorBuilder: (_, _, _) => const Icon(CupertinoIcons.photo),
      );
    }

    if (style == 'bw' || style == 'monotone' || style == 'colorBackdropMono') {
      photo = ColorFiltered(
        colorFilter: const ColorFilter.matrix(<double>[
          0.2126, 0.7152, 0.0722, 0, 0,
          0.2126, 0.7152, 0.0722, 0, 0,
          0.2126, 0.7152, 0.0722, 0, 0,
          0, 0, 0, 1, 0,
        ]),
        child: photo,
      );
    }

    if (photoBytes == null || photoBytes!.isEmpty) {
      // Official default preview asset already includes Apple's native 10:09 time overlay.
      return photo;
    }

    final fontSize = switch (position) {
      'large' => w * 0.31,
      'medium' => w * 0.27,
      'small' => w * 0.22,
      'xsmall' => w * 0.18,
      _ => w * 0.28,
    };
    final fontWeight = switch (typeface) {
      'classic' => FontWeight.w500,
      'rounded' => FontWeight.w700,
      _ => FontWeight.w600,
    };
    return Stack(
      fit: StackFit.expand,
      children: [
        photo,
        const DecoratedBox(
          decoration: BoxDecoration(
            gradient: LinearGradient(
              begin: Alignment.topCenter,
              end: Alignment.center,
              colors: [Color(0x42000000), Color(0x00000000)],
            ),
          ),
        ),
        Positioned(
          top: h * 0.12,
          left: w * 0.06,
          right: w * 0.06,
          child: FittedBox(
            fit: BoxFit.scaleDown,
            child: Text(
              '10:09',
              textAlign: TextAlign.center,
              style: TextStyle(
                color: const Color(0xF2FFFFFF),
                fontSize: fontSize,
                fontWeight: fontWeight,
                letterSpacing: -0.6,
                height: 1.0,
                shadows: const [
                  Shadow(
                    color: Color(0x55000000),
                    blurRadius: 6,
                    offset: Offset(0, 1),
                  ),
                ],
              ),
            ),
          ),
        ),
      ],
    );
  }

  List<Widget> _buildComplicationOverlays(double w, double h, double dpr) {
    final config = configuration;
    if (config == null || !NativeComplicationVisuals.isLoaded) {
      return const [];
    }
    final comps = config['complications'];
    if (comps is! Map || comps.isEmpty) return const [];
    final customization = config['customization'];
    final frames = NativeComplicationVisuals.slotFrames(
      template.family,
      customization,
    );
    if (frames.isEmpty) return const [];
    final unavailable =
        template.complicationLayout?.unavailable(customization) ??
        const <String>{};

    NativeComplicationPresentation? presentation;
    final widgets = <Widget>[];
    for (final entry in comps.entries) {
      final slot = entry.key.toString();
      final value = entry.value;
      if (value is! Map || value.isEmpty || unavailable.contains(slot)) {
        continue;
      }
      final rect = frames[slot];
      if (rect == null || rect.nw <= 0 || rect.nh <= 0) continue;
      final left = rect.nx * w;
      final top = rect.ny * h;
      final slotW = rect.nw * w;
      final slotH = rect.nh * h;

      Widget? child;
      if (NativeComplicationVisuals.isMonogramConfiguration(slot, value)) {
        child = _buildMonogramOverlay(slotW, slotH);
      } else {
        final matched = NativeComplicationVisuals.matchConfiguration(value);
        final asset = matched?.artworkAssetForSlot(
          slot,
          template.slotFamilies[slot],
        );
        if (asset != null) {
          final targetPx = (slotW * dpr).ceil().clamp(16, 384);
          child = Image(
            image: ResizeImage(ExactAssetImage(asset), width: targetPx),
            fit: BoxFit.contain,
            filterQuality: FilterQuality.medium,
            errorBuilder: (_, _, _) => const SizedBox.shrink(),
          );
        } else {
          presentation ??= NativeComplicationPresentation(
            complicationCatalog ?? const {},
          );
          final label = presentation.title(value, slot: slot);
          child = _buildThirdPartyBadge(label, slotW, slotH);
        }
      }

      if (child != null) {
        if (rect.clips) {
          child = ClipRect(child: child);
        }
        widgets.add(
          Positioned(
            left: left,
            top: top,
            width: slotW,
            height: slotH,
            child: child,
          ),
        );
      }
    }
    return widgets;
  }

  Widget _buildMonogramOverlay(double slotW, double slotH) {
    final raw = monogramText?.trim();
    final text = (raw != null && raw.isNotEmpty) ? raw : 'ABC';
    return Center(
      child: FittedBox(
        fit: BoxFit.scaleDown,
        child: Padding(
          padding: EdgeInsets.symmetric(horizontal: slotW * 0.06),
          child: Text(
            text,
            maxLines: 1,
            style: TextStyle(
              color: const Color(0xF5FFFFFF),
              fontSize: (slotH * 0.62).clamp(6.0, 26.0),
              fontWeight: FontWeight.w600,
              letterSpacing: 0.6,
              height: 1.0,
            ),
          ),
        ),
      ),
    );
  }

  Widget? _buildThirdPartyBadge(String label, double slotW, double slotH) {
    final cleaned = label.trim();
    if (cleaned.isEmpty) return null;
    final isWide = slotW > slotH * 1.6;
    final display = isWide
        ? (cleaned.length > 14 ? '${cleaned.substring(0, 13)}…' : cleaned)
        : _initials(cleaned);
    return Center(
      child: Container(
        constraints: BoxConstraints(
          maxWidth: slotW * 0.92,
          maxHeight: slotH * 0.92,
        ),
        padding: EdgeInsets.symmetric(
          horizontal: isWide ? slotH * 0.22 : slotW * 0.12,
          vertical: slotH * 0.08,
        ),
        decoration: BoxDecoration(
          color: const Color(0xCC1C1C1E),
          borderRadius: BorderRadius.circular(isWide ? slotH * 0.35 : slotW),
          border: Border.all(
            color: const Color(0x44FFFFFF),
            width: (width * 0.008).clamp(0.5, 1.2),
          ),
        ),
        child: FittedBox(
          fit: BoxFit.scaleDown,
          child: Text(
            display,
            maxLines: 1,
            style: TextStyle(
              color: const Color(0xEFFFFFFF),
              fontSize: (slotH * (isWide ? 0.55 : 0.42)).clamp(5.0, 18.0),
              fontWeight: FontWeight.w600,
              height: 1.0,
            ),
          ),
        ),
      ),
    );
  }

  static String _initials(String text) {
    final words = text
        .split(RegExp(r'[\s._-]+'))
        .where((w) => w.isNotEmpty)
        .toList();
    if (words.isEmpty) return '•';
    if (words.length == 1) {
      final w = words.first;
      return w.length <= 3 ? w.toUpperCase() : w.substring(0, 2).toUpperCase();
    }
    return '${words[0][0]}${words[1][0]}'.toUpperCase();
  }

  static ImageProvider _image(String asset, int cacheWidth) =>
      asset.endsWith('.nfp')
      ? NativeIndexedPreviewImage(asset, cacheWidth: cacheWidth)
      // Managed native images have one exact file, without resolution variants.
      // Avoid loading the application's entire asset manifest just to find it.
      : ResizeImage(ExactAssetImage(asset), width: cacheWidth);
}

/// Caption shares the same coalesced lookup as the image and never calls an
/// unrelated default sample the selected style while metadata is still loading.
class NativeFacePreviewCaption extends StatelessWidget {
  final NativeFaceTemplate template;
  final Map<String, dynamic>? configuration;
  final TextStyle? style;
  const NativeFacePreviewCaption({
    super.key,
    required this.template,
    required this.configuration,
    this.style,
  });
  @override
  Widget build(BuildContext context) {
    final config = configuration ?? template.defaultConfiguration;
    final key = identical(config, template.defaultConfiguration)
        ? template.defaultConfigurationKey
        : NativeConfiguredPreviews.keyFor(template.family, config);
    final syncComponent = NativeComponentPreviews.resolve(
      template.family,
      config,
      configurationKey: key,
    );
    if (syncComponent != null) {
      return Text(Strings.current.nativeFaceStylePreview, style: style);
    }
    return _NativeUnifiedPreviewResolver(
      family: template.family,
      configuration: config,
      configurationKey: key,
      builder: (_, asset, component) => Text(
        NativeFacePreview._caption(template, configuration, asset, component),
        style: style,
      ),
    );
  }
}

class _NativeUnifiedPreviewResolver extends StatefulWidget {
  final String family;
  final Map<String, dynamic>? configuration;
  final String? configurationKey;
  final Widget Function(
    BuildContext,
    String?,
    NativeComponentPreviewRequest?,
  )
  builder;
  const _NativeUnifiedPreviewResolver({
    required this.family,
    required this.configuration,
    required this.configurationKey,
    required this.builder,
  });
  @override
  State<_NativeUnifiedPreviewResolver> createState() =>
      _NativeUnifiedPreviewResolverState();
}

class _NativeUnifiedPreviewResolverState
    extends State<_NativeUnifiedPreviewResolver> {
  String? _key, _asset;
  NativeComponentPreviewRequest? _component;
  int _generation = 0;

  @override
  void initState() {
    super.initState();
    _resolve();
  }

  @override
  void didUpdateWidget(covariant _NativeUnifiedPreviewResolver oldWidget) {
    super.didUpdateWidget(oldWidget);
    _resolve();
  }

  void _resolve() {
    final key = widget.configurationKey;
    if (_generation != 0 && _key == key) return;
    _key = key;
    final generation = ++_generation;
    _component = NativeComponentPreviews.resolve(
      widget.family,
      widget.configuration,
      configurationKey: key,
    );
    _asset = key == null ? null : NativeConfiguredPreviews.catalog.peek(key);
    if (_component != null) return;
    final needComponent = !NativeComponentPreviews.isResolved(
      widget.family,
      widget.configuration,
      configurationKey: key,
    );
    final needConfigured =
        key != null && !NativeConfiguredPreviews.catalog.isResolved(key);
    if (!needComponent && !needConfigured) return;

    Future<void> run() async {
      NativeComponentPreviewRequest? comp;
      String? asset = _asset;
      if (needComponent) {
        try {
          comp = await NativeComponentPreviews.resolveAsync(
            widget.family,
            widget.configuration,
            configurationKey: key,
          );
        } catch (_) {
          comp = null;
        }
      }
      if (comp == null && needConfigured) {
        try {
          asset = await NativeConfiguredPreviews.catalog.resolve(key);
        } catch (_) {
          asset = null;
        }
      }
      if (mounted && generation == _generation) {
        setState(() {
          _component = comp;
          _asset = asset;
        });
      }
    }

    run();
  }

  @override
  Widget build(BuildContext context) =>
      widget.builder(context, _asset, _component);
}

class NativePreviewAssetResolver extends StatefulWidget {
  final String? configurationKey;
  final NativePreviewCatalog? catalog;
  final Widget Function(BuildContext, String?) builder;
  const NativePreviewAssetResolver({
    super.key,
    required this.configurationKey,
    required this.builder,
    this.catalog,
  });
  @override
  State<NativePreviewAssetResolver> createState() =>
      _NativePreviewResolutionState();
}

class _NativePreviewResolutionState extends State<NativePreviewAssetResolver> {
  String? _key, _asset;
  int _generation = 0;
  @override
  void initState() {
    super.initState();
    _resolve();
  }

  @override
  void didUpdateWidget(covariant NativePreviewAssetResolver oldWidget) {
    super.didUpdateWidget(oldWidget);
    _resolve(force: oldWidget.catalog != widget.catalog);
  }

  void _resolve({bool force = false}) {
    final key = widget.configurationKey;
    final catalog = widget.catalog ?? NativeConfiguredPreviews.catalog;
    if (!force && _generation != 0 && _key == key) return;
    _key = key;
    final generation = ++_generation;
    _asset = key == null ? null : catalog.peek(key);
    if (key == null || catalog.isResolved(key)) return;
    catalog
        .resolve(key)
        .then(
          (asset) {
            if (mounted && generation == _generation) {
              setState(() => _asset = asset);
            }
          },
          onError: (Object error, StackTrace stack) {
            // A missing/corrupt preview cannot block editing or publish a false style.
            if (mounted && generation == _generation) {
              setState(() => _asset = null);
            }
          },
        );
  }

  @override
  Widget build(BuildContext context) => widget.builder(context, _asset);
}
