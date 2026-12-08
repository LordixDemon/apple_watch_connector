import 'package:flutter/cupertino.dart';
import 'package:flutter/material.dart'
    show
        Material,
        RoundSliderOverlayShape,
        RoundSliderThumbShape,
        RoundedRectSliderTrackShape,
        Slider,
        SliderTheme,
        SliderThemeData,
        SliderTickMarkShape;
import '../../../l10n/strings.dart';
import '../../../services/native_face_pigment.dart';
import '../../../services/native_pigment_check_artwork.dart';
import '../../../theme/ios_colors.dart';

/// One shared native palette basis; selecting a color never decodes another glyph.
class NativeFacePigmentCheck extends StatelessWidget {
  final NativePigmentCheckArtwork artwork;
  final Color? primary;
  const NativeFacePigmentCheck({
    super.key,
    required this.artwork,
    this.primary,
  });

  @override
  Widget build(BuildContext context) => SizedBox(
    width: artwork.width,
    height: artwork.height,
    child: Image(
      image: ExactAssetImage(
        primary == null ? artwork.templateImage : artwork.paletteImage,
      ),
      color: artwork.primaryColor(primary),
      colorBlendMode: primary == null ? null : BlendMode.modulate,
      excludeFromSemantics: true,
    ),
  );
}

class NativeFacePigmentSwatch extends StatelessWidget {
  final NativeFacePigment pigment;
  final int? percent;
  final double diameter;
  const NativeFacePigmentSwatch({
    super.key,
    required this.pigment,
    this.percent,
    this.diameter = 42,
  });

  @override
  Widget build(BuildContext context) => SizedBox.square(
    dimension: diameter,
    child: pigment.image != null
        ? Image(
            image: ExactAssetImage(pigment.image!),
            fit: BoxFit.contain,
            color:
                percent != null &&
                    percent != pigment.defaultPercent &&
                    pigment.shadeImageMask
                ? pigment.colorAt(percent!)
                : null,
            colorBlendMode: pigment.shadeImageMask ? BlendMode.srcIn : null,
            errorBuilder: (_, _, _) =>
                const Icon(CupertinoIcons.exclamationmark_circle),
          )
        : DecoratedBox(
            decoration: BoxDecoration(
              shape: BoxShape.circle,
              color: percent != null && pigment.supportsShade
                  ? pigment.colorAt(percent!)
                  : pigment.color,
              border: Border.all(color: IosColors.separator, width: .5),
            ),
          ),
  );
}

/// Interactive gradient shade slider owning transient drag state locally.
class NativePigmentShadeSlider extends StatefulWidget {
  final NativeFacePigment pigment;
  final String selected;
  final ValueChanged<String>? onSelected;
  final ValueChanged<String>? onPreviewSelected;
  final double diameter;

  const NativePigmentShadeSlider({
    super.key,
    required this.pigment,
    required this.selected,
    this.onSelected,
    this.onPreviewSelected,
    required this.diameter,
  });

  @override
  State<NativePigmentShadeSlider> createState() =>
      _NativePigmentShadeSliderState();
}

class _NativePigmentShadeSliderState extends State<NativePigmentShadeSlider> {
  late int _percent;

  @override
  void initState() {
    super.initState();
    _percent =
        widget.pigment.percentFor(widget.selected) ??
        widget.pigment.defaultPercent ??
        50;
  }

  @override
  void didUpdateWidget(NativePigmentShadeSlider oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.selected != widget.selected || widget.onSelected == null) {
      _percent =
          widget.pigment.percentFor(widget.selected) ??
          widget.pigment.defaultPercent ??
          50;
    }
  }

  @override
  Widget build(BuildContext context) => Padding(
    padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
    child: Row(
      children: [
        ExcludeSemantics(
          child: NativeFacePigmentSwatch(
            pigment: widget.pigment,
            percent: _percent,
            diameter: widget.diameter,
          ),
        ),
        Expanded(
          child: Material(
            color: CupertinoColors.transparent,
            child: SliderTheme(
              data: SliderThemeData(
                trackHeight: 8,
                trackShape: _NativePigmentTrack(widget.pigment.stops),
                thumbColor: CupertinoColors.white,
                disabledThumbColor: IosColors.secondaryLabel,
                overlayColor: CupertinoColors.transparent,
                thumbShape: const RoundSliderThumbShape(enabledThumbRadius: 12),
                overlayShape: const RoundSliderOverlayShape(overlayRadius: 18),
                tickMarkShape: const _NoTicks(),
              ),
              child: Semantics(
                label: Strings.current.nativeFaceShade,
                child: Slider(
                  value: _percent.toDouble(),
                  min: 0,
                  max: 100,
                  divisions: 100,
                  semanticFormatterCallback: (value) => '${value.round()}%',
                  onChanged: widget.onSelected == null
                      ? null
                      : (value) {
                          setState(() => _percent = value.round());
                          widget.onPreviewSelected?.call(
                            widget.pigment.tokenAt(_percent),
                          );
                        },
                  onChangeEnd: widget.onSelected == null
                      ? null
                      : (value) => widget.onSelected!(
                          widget.pigment.tokenAt(value.round()),
                        ),
                ),
              ),
            ),
          ),
        ),
      ],
    ),
  );
}

class _NativePigmentTrack extends RoundedRectSliderTrackShape {
  final List<Color> colors;
  const _NativePigmentTrack(this.colors);

  @override
  void paint(
    PaintingContext context,
    Offset offset, {
    required RenderBox parentBox,
    required SliderThemeData sliderTheme,
    required Animation<double> enableAnimation,
    required Offset thumbCenter,
    Offset? secondaryOffset,
    bool isEnabled = false,
    bool isDiscrete = false,
    required TextDirection textDirection,
    double additionalActiveTrackHeight = 2,
  }) {
    final rect = getPreferredRect(
      parentBox: parentBox,
      offset: offset,
      sliderTheme: sliderTheme,
      isEnabled: isEnabled,
      isDiscrete: isDiscrete,
    );
    final gradient = LinearGradient(
      colors: textDirection == TextDirection.rtl
          ? colors.reversed.toList()
          : colors,
      stops: const [0, .5, 1],
    );
    context.canvas.drawRRect(
      RRect.fromRectAndRadius(rect, const Radius.circular(4)),
      Paint()..shader = gradient.createShader(rect),
    );
  }
}

// Shade ticks are native serialization steps, not visible marks on the gradient.
class _NoTicks extends SliderTickMarkShape {
  const _NoTicks();

  @override
  Size getPreferredSize({
    required SliderThemeData sliderTheme,
    bool isEnabled = false,
  }) => Size.zero;

  @override
  void paint(
    PaintingContext context,
    Offset center, {
    required RenderBox parentBox,
    required SliderThemeData sliderTheme,
    required Animation<double> enableAnimation,
    required Offset thumbCenter,
    required bool isEnabled,
    required TextDirection textDirection,
  }) {}
}
