import 'package:flutter/cupertino.dart';
import '../../l10n/strings.dart';
import '../../services/native_gallery_collections.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/apple_watch_case_frame.dart';
import '../../widgets/watch_face_border_frame.dart';
import 'native_face_preview.dart';

/// The same native preset and editor action in horizontal rows and All Faces.
class NativeGalleryCard extends StatelessWidget {
  final NativeGalleryVariant variant;
  final double width;
  final VoidCallback? onPressed;
  final AppleWatchFinish finish;

  const NativeGalleryCard({
    super.key,
    required this.variant,
    required this.width,
    this.onPressed,
    this.finish = AppleWatchFinish.midnightAluminum,
  });

  static const labelStyle = TextStyle(
    fontSize: 13,
    color: IosColors.label,
    fontWeight: FontWeight.w500,
    letterSpacing: -0.1,
  );

  static const int _maxCacheEntries = 128;
  static final Map<String, double> _labelHeightCache = {};
  static final Map<String, String> _semanticsLabelCache = {};

  /// Outer height of the iOS 26.2 FaceBorder preview for a card of width [width].
  static double previewHeight(double width) =>
      WatchFaceBorderFrame.outerHeightFor(width);

  static double labelHeight(
    BuildContext context,
    Iterable<NativeGalleryVariant> variants,
    double width,
  ) {
    final locale = Strings.of(context).localeName;
    final scaler = MediaQuery.textScalerOf(context);
    final boldText = MediaQuery.boldTextOf(context);
    final direction = Directionality.of(context);
    final titles = variants.map((v) => v.template.title(locale)).toSet();
    final key =
        '$locale|${scaler.scale(13).toStringAsFixed(2)}|${boldText ? 1 : 0}|${direction.index}|${width.round()}|${titles.join('\u0000')}';
    final cached = _labelHeightCache.remove(key);
    if (cached != null) {
      _labelHeightCache[key] = cached;
      return cached;
    }

    var height = 0.0;
    final baseStyle = DefaultTextStyle.of(context).style.merge(labelStyle);
    final style = boldText
        ? baseStyle.copyWith(fontWeight: FontWeight.bold)
        : baseStyle;
    for (final title in titles) {
      final painter = TextPainter(
        text: TextSpan(text: title, style: style),
        textDirection: direction,
        textScaler: scaler,
      )..layout(maxWidth: width);
      if (painter.height > height) height = painter.height;
      painter.dispose();
    }
    if (_labelHeightCache.length >= _maxCacheEntries) {
      _labelHeightCache.remove(_labelHeightCache.keys.first);
    }
    _labelHeightCache[key] = height;
    return height;
  }

  static String _semanticLabelFor(
    NativeGalleryVariant variant,
    String title,
    String locale,
  ) {
    final profile = variant.template;
    final cacheKey = '$locale|${profile.family}|${variant.configurationKey}';
    final cached = _semanticsLabelCache.remove(cacheKey);
    if (cached != null) {
      _semanticsLabelCache[cacheKey] = cached;
      return cached;
    }
    final values = variant.configuration['customization'];
    final labels = values is Map
        ? [
            for (final entry in values.entries)
              if (entry.key is String && entry.value is String)
                profile.valueTitle(
                  entry.key as String,
                  entry.value as String,
                  locale,
                ),
          ].whereType<String>().toSet().join(', ')
        : '';
    final label = labels.isEmpty ? title : '$title, $labels';
    if (_semanticsLabelCache.length >= 256) {
      _semanticsLabelCache.remove(_semanticsLabelCache.keys.first);
    }
    _semanticsLabelCache[cacheKey] = label;
    return label;
  }

  @override
  Widget build(BuildContext context) {
    final locale = Strings.of(context).localeName;
    final profile = variant.template;
    final configuration = variant.configuration;
    final title = profile.title(locale);
    final semanticLabel = _semanticLabelFor(variant, title, locale);
    final screenWidth = WatchFaceBorderFrame.innerWidthFor(width);
    return RepaintBoundary(
      child: Semantics(
        label: semanticLabel,
        button: true,
        child: CupertinoButton(
          padding: EdgeInsets.zero,
          onPressed: onPressed,
          child: SizedBox(
            width: width,
            child: Column(
              children: [
                WatchFaceBorderFrame(
                  outerWidth: width,
                  child: NativeFacePreview(
                    template: profile,
                    configuration: configuration,
                    configurationKey: variant.configurationKey,
                    width: screenWidth,
                    fallbackToDefault: false,
                    clipRounded: false,
                  ),
                ),
                const SizedBox(height: 10),
                Text(title, style: labelStyle, textAlign: TextAlign.center),
              ],
            ),
          ),
        ),
      ),
    );
  }
}
