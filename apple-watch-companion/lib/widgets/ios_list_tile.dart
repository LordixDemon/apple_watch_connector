import 'dart:async';
import 'package:flutter/cupertino.dart';
import '../theme/ios_colors.dart';
import '../theme/companion_spacing.dart';

typedef _IosListTileFitKey = ({
  String title,
  String trailingText,
  int maxWidthPx,
  double textScale,
  bool boldText,
  TextDirection textDirection,
  double fontSize,
});

/// Grouped iOS 26.2 list tile calibrated to Watch.app / Settings cells:
/// `52 pt` minimum height, `16 pt` horizontal padding, `17 pt` SF Pro typography,
/// circular `29 × 29` glossy icon badges, optional left checkmark slot (for
/// Complication Picker), and debounced tactile `#2C2C2E` press highlight.
class IosListTile extends StatefulWidget {
  final String title;
  final String? subtitle;
  final Color? subtitleColor;
  final Widget? leading;
  final IconData? icon;
  final Color? iconColor;
  final Color? iconBackgroundColor;
  final bool circularIconBadge;
  final bool showLeadingCheckmark;
  final bool reserveLeadingCheckmarkSlot;
  final Widget? trailing;
  final String? trailingText;
  final Color? trailingTextColor;
  final VoidCallback? onTap;
  final bool showChevron;
  final bool showChevronWithTrailing;
  final bool isDestructive;
  final bool isAccentAction;
  final bool enabled;

  const IosListTile({
    super.key,
    required this.title,
    this.subtitle,
    this.subtitleColor,
    this.leading,
    this.icon,
    this.iconColor = CupertinoColors.white,
    this.iconBackgroundColor = IosColors.systemBlue,
    this.circularIconBadge = true,
    this.showLeadingCheckmark = false,
    this.reserveLeadingCheckmarkSlot = false,
    this.trailing,
    this.trailingText,
    this.trailingTextColor,
    this.onTap,
    this.showChevron = true,
    this.showChevronWithTrailing = false,
    this.isDestructive = false,
    this.isAccentAction = false,
    this.enabled = true,
  });

  @visibleForTesting
  static int debugTextPainterLayoutCount = 0;

  @override
  State<IosListTile> createState() => _IosListTileState();
}

class _IosListTileState extends State<IosListTile> {
  bool _pressed = false;
  Timer? _highlightTimer;
  Offset? _downPosition;
  _IosListTileFitKey? _fitKey;
  bool _fits = true;

  static bool _isFastPathSafe(String value) {
    for (var i = 0; i < value.length; i++) {
      final unit = value.codeUnitAt(i);
      if (unit == 0x0A || unit == 0x0D || unit >= 0x0500) return false;
    }
    return true;
  }

  @override
  void dispose() {
    _highlightTimer?.cancel();
    super.dispose();
  }

  void _setPressed(bool value) {
    if (_pressed == value) return;
    if (mounted) setState(() => _pressed = value);
  }

  void _onPointerDown(PointerDownEvent event) {
    _downPosition = event.position;
    _highlightTimer?.cancel();
    _highlightTimer = Timer(const Duration(milliseconds: 45), () {
      if (_downPosition != null) _setPressed(true);
    });
  }

  void _onPointerMove(PointerMoveEvent event) {
    final start = _downPosition;
    if (start != null && (event.position - start).distanceSquared > 36.0) {
      _cancelHighlight();
    }
  }

  void _cancelHighlight() {
    _downPosition = null;
    _highlightTimer?.cancel();
    _highlightTimer = null;
    _setPressed(false);
  }

  @override
  Widget build(BuildContext context) {
    final interactive = widget.enabled && widget.onTap != null;
    final content = AnimatedContainer(
      duration: const Duration(milliseconds: 80),
      curve: Curves.easeOut,
      color: interactive && _pressed
          ? IosColors.cellHighlight
          : CupertinoColors.transparent,
      child: ConstrainedBox(
        constraints: const BoxConstraints(
          minHeight: CompanionSpacing.rowMinHeight,
        ),
        child: Padding(
          padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 4),
          child: Row(
            children: [
              if (widget.reserveLeadingCheckmarkSlot) ...[
                SizedBox(
                  width: 29,
                  child: widget.showLeadingCheckmark
                      ? const Icon(
                          CupertinoIcons.check_mark,
                          color: IosColors.systemOrange,
                          size: 18,
                        )
                      : null,
                ),
                const SizedBox(width: 15),
              ] else if (widget.leading != null) ...[
                Padding(
                  padding: const EdgeInsets.symmetric(vertical: 7),
                  child: widget.leading!,
                ),
                const SizedBox(width: 14),
              ] else if (widget.icon != null) ...[
                _IosIconBadge(
                  icon: widget.icon!,
                  iconColor: widget.iconColor ?? CupertinoColors.white,
                  backgroundColor:
                      widget.iconBackgroundColor ?? IosColors.systemBlue,
                  circular: widget.circularIconBadge,
                  enabled: widget.enabled,
                ),
                const SizedBox(width: 15),
              ],
              Expanded(
                child: Padding(
                  padding: const EdgeInsets.symmetric(vertical: 7),
                  child: _labels(context),
                ),
              ),
              if (widget.trailing != null) ...[
                const SizedBox(width: 8),
                widget.trailing!,
                if (interactive &&
                    widget.showChevron &&
                    widget.showChevronWithTrailing) ...[
                  const SizedBox(width: 6),
                  const Icon(
                    CupertinoIcons.chevron_forward,
                    color: IosColors.systemGray2,
                    size: 14,
                  ),
                ],
              ] else if (interactive && widget.showChevron) ...[
                const SizedBox(width: 6),
                const Icon(
                  CupertinoIcons.chevron_forward,
                  color: IosColors.systemGray2,
                  size: 14,
                ),
              ],
            ],
          ),
        ),
      ),
    );
    if (!widget.enabled) return Semantics(enabled: false, child: content);
    if (widget.onTap == null) return content;
    return Listener(
      onPointerDown: _onPointerDown,
      onPointerMove: _onPointerMove,
      onPointerUp: (_) => _cancelHighlight(),
      onPointerCancel: (_) => _cancelHighlight(),
      child: CupertinoButton(
        onPressed: widget.onTap,
        padding: EdgeInsets.zero,
        pressedOpacity: 1.0,
        minimumSize: const Size.square(CompanionSpacing.minimumTapExtent),
        child: content,
      ),
    );
  }

  Widget _labels(BuildContext context) {
    final titleStyle = TextStyle(
      color: !widget.enabled
          ? IosColors.systemGray2
          : widget.isDestructive
          ? IosColors.systemRed
          : widget.isAccentAction
          ? IosColors.systemOrange
          : IosColors.label,
      fontSize: 17,
      fontWeight: FontWeight.w400,
      letterSpacing: -0.41,
      height: 1.24,
    );
    final valueStyle = TextStyle(
      color: widget.enabled
          ? (widget.trailingTextColor ?? IosColors.secondaryLabel)
          : IosColors.systemGray2,
      fontSize: 17,
      fontWeight: FontWeight.w400,
      letterSpacing: -0.41,
      height: 1.24,
    );
    Widget labels({bool valueBelow = false}) => Column(
      mainAxisSize: MainAxisSize.min,
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Text(widget.title, style: titleStyle),
        if (widget.subtitle != null) ...[
          const SizedBox(height: 2),
          Text(
            widget.subtitle!,
            style: TextStyle(
              color: widget.subtitleColor ?? IosColors.secondaryLabel,
              fontSize: 13,
              letterSpacing: -0.08,
              height: 1.3,
            ),
          ),
        ],
        if (valueBelow) ...[
          const SizedBox(height: 2),
          Text(widget.trailingText!, style: valueStyle),
        ],
      ],
    );
    final trailingText = widget.trailingText;
    if (trailingText == null) return labels();
    return LayoutBuilder(
      builder: (context, constraints) {
        final maxWidth = constraints.maxWidth;
        final textScaler = MediaQuery.textScalerOf(context);
        final boldText = MediaQuery.boldTextOf(context);
        final textDirection = Directionality.of(context);
        final baseStyle = DefaultTextStyle.of(context).style;
        final mergedTitleStyle = baseStyle.merge(titleStyle);
        final fontSize = mergedTitleStyle.fontSize ?? 17.0;
        final textScale = textScaler.scale(fontSize) / fontSize;

        final bool fits;
        if (maxWidth.isFinite &&
            _isFastPathSafe(widget.title) &&
            _isFastPathSafe(trailingText) &&
            (widget.title.length + trailingText.length) *
                    (fontSize * (boldText ? 1.00 : 0.90) * textScale) <
                maxWidth - 28 &&
            trailingText.length * (fontSize * textScale) < maxWidth - 28) {
          fits = true;
        } else {
          final key = (
            title: widget.title,
            trailingText: trailingText,
            maxWidthPx: maxWidth.isFinite ? maxWidth.round() : -1,
            textScale: textScale,
            boldText: boldText,
            textDirection: textDirection,
            fontSize: fontSize,
          );
          if (_fitKey == key) {
            fits = _fits;
          } else {
            final effectiveTitleStyle = boldText
                ? mergedTitleStyle.copyWith(fontWeight: FontWeight.bold)
                : mergedTitleStyle;
            final mergedValueStyle = baseStyle.merge(valueStyle);
            final effectiveValueStyle = boldText
                ? mergedValueStyle.copyWith(fontWeight: FontWeight.bold)
                : mergedValueStyle;
            double textWidth(String value, TextStyle style) {
              final painter = TextPainter(
                text: TextSpan(text: value, style: style),
                textDirection: textDirection,
                textScaler: textScaler,
              )..layout();
              IosListTile.debugTextPainterLayoutCount++;
              final width = painter.width;
              painter.dispose();
              return width;
            }

            // Reflow the value rather than squeezing the title or clipping either.
            fits =
                textWidth(widget.title, effectiveTitleStyle) +
                    8 +
                    textWidth(trailingText, effectiveValueStyle) <=
                maxWidth;
            _fitKey = key;
            _fits = fits;
          }
        }
        if (!fits) return labels(valueBelow: true);
        return Row(
          children: [
            Expanded(child: labels()),
            const SizedBox(width: 8),
            Text(trailingText, style: valueStyle),
          ],
        );
      },
    );
  }
}

class _IosIconBadge extends StatelessWidget {
  final IconData icon;
  final Color iconColor;
  final Color backgroundColor;
  final bool circular;
  final bool enabled;

  const _IosIconBadge({
    required this.icon,
    required this.iconColor,
    required this.backgroundColor,
    required this.circular,
    required this.enabled,
  });

  @override
  Widget build(BuildContext context) {
    final topColor = Color.lerp(backgroundColor, CupertinoColors.white, 0.16)!;
    final bottomColor = Color.lerp(
      backgroundColor,
      CupertinoColors.black,
      0.12,
    )!;
    return Opacity(
      opacity: enabled ? 1.0 : 0.45,
      child: Container(
        width: 29,
        height: 29,
        decoration: BoxDecoration(
          gradient: LinearGradient(
            begin: Alignment.topCenter,
            end: Alignment.bottomCenter,
            colors: [topColor, bottomColor],
          ),
          shape: circular ? BoxShape.circle : BoxShape.rectangle,
          borderRadius: circular ? null : BorderRadius.circular(8),
        ),
        child: Icon(icon, color: iconColor, size: 16),
      ),
    );
  }
}
