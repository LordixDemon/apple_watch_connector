import 'package:flutter/cupertino.dart';
import '../../services/native_pigment_layout.dart';

typedef _PigmentHeaderTitleKey = ({
  String title,
  double? fontSize,
  FontWeight? fontWeight,
  double? letterSpacing,
  double textScale,
  bool boldText,
  TextDirection textDirection,
});

/// Original section title and selected option subtitle share the first baseline.
class NativeFacePigmentHeader extends StatelessWidget {
  final NativePigmentRowLayout layout;
  final String title, subtitle;
  final bool expanded;
  const NativeFacePigmentHeader({
    super.key,
    required this.layout,
    required this.title,
    required this.subtitle,
    required this.expanded,
  });

  static const int _maxTitleWidthCacheEntries = 128;
  static final Map<_PigmentHeaderTitleKey, double> _titleWidthCache = {};

  @visibleForTesting
  static int debugTextPainterLayoutCount = 0;

  @visibleForTesting
  static void clearWidthCacheForTest() {
    _titleWidthCache.clear();
    debugTextPainterLayoutCount = 0;
  }

  static double _measureTitleWidth({
    required String title,
    required TextStyle style,
    required TextScaler scaler,
    required double textScale,
    required bool boldText,
    required TextDirection direction,
  }) {
    final key = (
      title: title,
      fontSize: style.fontSize,
      fontWeight: style.fontWeight,
      letterSpacing: style.letterSpacing,
      textScale: textScale,
      boldText: boldText,
      textDirection: direction,
    );
    final cached = _titleWidthCache.remove(key);
    if (cached != null) {
      _titleWidthCache[key] = cached;
      return cached;
    }
    final effectiveStyle = boldText
        ? style.copyWith(fontWeight: FontWeight.bold)
        : style;
    final painter = TextPainter(
      text: TextSpan(text: title, style: effectiveStyle),
      textDirection: direction,
      textScaler: scaler,
      maxLines: 1,
    )..layout();
    debugTextPainterLayoutCount++;
    final width = painter.width;
    painter.dispose();
    if (_titleWidthCache.length >= _maxTitleWidthCacheEntries) {
      _titleWidthCache.remove(_titleWidthCache.keys.first);
    }
    _titleWidthCache[key] = width;
    return width;
  }

  @override
  Widget build(BuildContext context) {
    final scaler = MediaQuery.textScalerOf(
      context,
    ).clamp(maxScaleFactor: layout.headerMaxFontSize / layout.headerFontSize);
    final scale = scaler.scale(layout.headerFontSize) / layout.headerFontSize;
    final boldText = MediaQuery.boldTextOf(context);
    final direction = Directionality.of(context);
    final pixels = MediaQuery.devicePixelRatioOf(context);
    final lineHeight =
        (layout.headerLineHeight * scale * pixels).ceil() / pixels;
    final style = TextStyle(
      fontSize: layout.headerFontSize,
      height: layout.headerLineHeight / layout.headerFontSize,
      fontWeight: FontWeight.normal,
      color: CupertinoColors.label.resolveFrom(context),
    );
    final naturalTitleWidth = _measureTitleWidth(
      title: title,
      style: style,
      scaler: scaler,
      textScale: scale,
      boldText: boldText,
      direction: direction,
    );
    return Padding(
      padding: EdgeInsets.symmetric(
        horizontal: layout.horizontalInset(expanded),
      ),
      child: Padding(
        padding: EdgeInsets.only(top: layout.headerTopInset * scale),
        child: SizedBox(
          height: lineHeight,
          child: LayoutBuilder(
            builder: (context, constraints) {
              final titleWidth = naturalTitleWidth.clamp(
                0.0,
                constraints.maxWidth,
              );
              final gap = layout.headerLabelGap.clamp(
                0.0,
                (constraints.maxWidth - titleWidth).clamp(0.0, double.infinity),
              );
              return Row(
                crossAxisAlignment: CrossAxisAlignment.baseline,
                textBaseline: TextBaseline.alphabetic,
                children: [
                  SizedBox(
                    width: titleWidth,
                    child: Text(
                      title,
                      style: style,
                      textScaler: scaler,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                    ),
                  ),
                  SizedBox(width: gap),
                  Expanded(
                    child: Text(
                      subtitle,
                      style: style.copyWith(
                        color: CupertinoColors.secondaryLabel.resolveFrom(
                          context,
                        ),
                      ),
                      textScaler: scaler,
                      textAlign: TextAlign.end,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                    ),
                  ),
                ],
              );
            },
          ),
        ),
      ),
    );
  }
}
