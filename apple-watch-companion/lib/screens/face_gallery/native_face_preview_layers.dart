import 'dart:typed_data';
import 'package:flutter/cupertino.dart';
import '../../services/native_complication_presentation.dart';
import '../../services/native_complication_visuals.dart';
import '../../services/native_component_previews.dart';
import '../../services/native_configured_previews.dart';
import '../../services/native_face_gallery.dart';
import '../../services/native_indexed_preview_image.dart';
import '../../services/native_preview_catalog.dart';

ImageProvider nativeFacePreviewImageProvider(String asset, int cacheWidth) =>
    asset.endsWith('.nfp')
    ? NativeIndexedPreviewImage(asset, cacheWidth: cacheWidth)
    // Managed native images have one exact file, without resolution variants.
    // Avoid loading the application's entire asset manifest just to find it.
    : ResizeImage(ExactAssetImage(asset), width: cacheWidth);

/// Renders a Photos watch face base image with monochrome filter and 10:09 time overlay.
class NativePhotosFaceLayer extends StatelessWidget {
  final NativeFaceTemplate template;
  final Map<String, dynamic>? configuration;
  final Uint8List? photoBytes;
  final int cacheWidth;
  final double width;
  final double height;

  const NativePhotosFaceLayer({
    super.key,
    required this.template,
    required this.configuration,
    required this.photoBytes,
    required this.cacheWidth,
    required this.width,
    required this.height,
  });

  @override
  Widget build(BuildContext context) {
    final customization = configuration?['customization'];
    final style = customization is Map
        ? customization['style']?.toString()
        : null;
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
          image: nativeFacePreviewImageProvider(
            template.previewAsset,
            cacheWidth,
          ),
          fit: BoxFit.cover,
          errorBuilder: (_, _, _) => const Icon(CupertinoIcons.photo),
        ),
      );
    } else {
      photo = Image(
        image: nativeFacePreviewImageProvider(
          template.previewAsset,
          cacheWidth,
        ),
        fit: BoxFit.cover,
        errorBuilder: (_, _, _) => const Icon(CupertinoIcons.photo),
      );
    }

    if (style == 'bw' || style == 'monotone' || style == 'colorBackdropMono') {
      photo = ColorFiltered(
        colorFilter: const ColorFilter.matrix(<double>[
          0.2126,
          0.7152,
          0.0722,
          0,
          0,
          0.2126,
          0.7152,
          0.0722,
          0,
          0,
          0.2126,
          0.7152,
          0.0722,
          0,
          0,
          0,
          0,
          0,
          1,
          0,
        ]),
        child: photo,
      );
    }

    if (photoBytes == null || photoBytes!.isEmpty) {
      // Official default preview asset already includes Apple's native 10:09 time overlay.
      return photo;
    }

    final fontSize = switch (position) {
      'large' => width * 0.31,
      'medium' => width * 0.27,
      'small' => width * 0.22,
      'xsmall' => width * 0.18,
      _ => width * 0.28,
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
          top: height * 0.12,
          left: width * 0.06,
          right: width * 0.06,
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
}

List<Widget> buildNativeComplicationOverlays({
  required NativeFaceTemplate template,
  required Map<String, dynamic>? configuration,
  required String? monogramText,
  required Map<String, dynamic>? complicationCatalog,
  required double width,
  required double height,
  required double dpr,
}) {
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
    final left = rect.nx * width;
    final top = rect.ny * height;
    final slotW = rect.nw * width;
    final slotH = rect.nh * height;

    Widget? child;
    if (NativeComplicationVisuals.isMonogramConfiguration(slot, value)) {
      child = _NativeMonogramOverlay(
        monogramText: monogramText,
        slotWidth: slotW,
        slotHeight: slotH,
      );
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
        presentation ??= NativeComplicationPresentation.forCatalog(
          complicationCatalog,
        );
        final label = presentation.title(value, slot: slot);
        child = _buildThirdPartyBadge(label, width, slotW, slotH);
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

class _NativeMonogramOverlay extends StatelessWidget {
  final String? monogramText;
  final double slotWidth;
  final double slotHeight;

  const _NativeMonogramOverlay({
    required this.monogramText,
    required this.slotWidth,
    required this.slotHeight,
  });

  @override
  Widget build(BuildContext context) {
    final raw = monogramText?.trim();
    final text = (raw != null && raw.isNotEmpty) ? raw : 'ABC';
    return Center(
      child: FittedBox(
        fit: BoxFit.scaleDown,
        child: Padding(
          padding: EdgeInsets.symmetric(horizontal: slotWidth * 0.06),
          child: Text(
            text,
            maxLines: 1,
            style: TextStyle(
              color: const Color(0xF5FFFFFF),
              fontSize: (slotHeight * 0.62).clamp(6.0, 26.0),
              fontWeight: FontWeight.w600,
              letterSpacing: 0.6,
              height: 1.0,
            ),
          ),
        ),
      ),
    );
  }
}

Widget? _buildThirdPartyBadge(
  String label,
  double faceWidth,
  double slotW,
  double slotH,
) {
  final cleaned = label.trim();
  if (cleaned.isEmpty) return null;
  final isWide = slotW > slotH * 1.6;
  final display = isWide
      ? (cleaned.length > 14 ? '${cleaned.substring(0, 13)}…' : cleaned)
      : _complicationInitials(cleaned);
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
          width: (faceWidth * 0.008).clamp(0.5, 1.2),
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

final _initialsSep = RegExp(r'[\s._-]+');

String _complicationInitials(String text) {
  final words = text.split(_initialsSep).where((w) => w.isNotEmpty).toList();
  if (words.isEmpty) return '•';
  if (words.length == 1) {
    final w = words.first;
    return w.length <= 3 ? w.toUpperCase() : w.substring(0, 2).toUpperCase();
  }
  return '${words[0][0]}${words[1][0]}'.toUpperCase();
}

class NativeUnifiedPreviewResolver extends StatefulWidget {
  final String family;
  final Map<String, dynamic>? configuration;
  final String? configurationKey;
  final Widget Function(BuildContext, String?, NativeComponentPreviewRequest?)
  builder;

  const NativeUnifiedPreviewResolver({
    super.key,
    required this.family,
    required this.configuration,
    required this.configurationKey,
    required this.builder,
  });

  @override
  State<NativeUnifiedPreviewResolver> createState() =>
      _NativeUnifiedPreviewResolverState();
}

class _NativeUnifiedPreviewResolverState
    extends State<NativeUnifiedPreviewResolver> {
  String? _key, _asset;
  NativeComponentPreviewRequest? _component;
  int _generation = 0;

  @override
  void initState() {
    super.initState();
    _resolve();
  }

  @override
  void didUpdateWidget(covariant NativeUnifiedPreviewResolver oldWidget) {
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
      bool isCurrent() => mounted && generation == _generation;
      var componentMatched = false;
      Future<NativeComponentPreviewRequest?>? compFuture;
      Future<String?>? confFuture;
      if (needComponent) {
        compFuture =
            NativeComponentPreviews.resolveAsync(
              widget.family,
              widget.configuration,
              configurationKey: key,
              shouldRun: isCurrent,
              prioritize: true,
            ).then<NativeComponentPreviewRequest?>(
              (v) => v,
              onError: (_, _) => null,
            );
      }
      if (needConfigured) {
        confFuture = NativeConfiguredPreviews.catalog
            .resolve(
              key,
              shouldRun: () => isCurrent() && !componentMatched,
              prioritize: true,
            )
            .then<String?>((v) => v, onError: (_, _) => null);
      }
      final comp = compFuture != null ? await compFuture : null;
      if (comp != null) {
        componentMatched = true;
      }
      final asset = comp != null
          ? null
          : (confFuture != null ? await confFuture : _asset);
      if (isCurrent()) {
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
        .resolve(
          key,
          shouldRun: () => mounted && generation == _generation,
          prioritize: true,
        )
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
