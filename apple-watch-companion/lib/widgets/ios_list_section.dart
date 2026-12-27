import 'dart:math' as math;
import 'package:flutter/cupertino.dart';
import '../theme/ios_colors.dart';
import '../theme/companion_spacing.dart';
import 'ios_list_tile.dart';

/// Marker interface for custom grouped-card rows with a leading icon badge so
/// [IosListSection] automatically applies the `60 pt` leading-aligned divider.
abstract interface class IosLeadingAlignedRow {}

/// iOS 26.2 Inset Grouped card container (`20 pt` horizontal margin, `26 pt`
/// corner radius, sentence-case section header, and `x = 80` inset separators).
class IosListSection extends StatelessWidget {
  final String? header;
  final Widget? headerWidget;
  final String? footer;
  final List<Widget> children;
  final EdgeInsetsGeometry margin;
  final double borderRadius;
  final Color? backgroundColor;

  const IosListSection({
    super.key,
    this.header,
    this.headerWidget,
    this.footer,
    required this.children,
    this.margin = CompanionSpacing.sectionMargin,
    this.borderRadius = CompanionSpacing.cardRadius,
    this.backgroundColor,
  }) : assert(header == null || headerWidget == null);

  @override
  Widget build(BuildContext context) {
    final radius = BorderRadius.circular(borderRadius);
    return Padding(
      padding: margin,
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          ?headerWidget,
          if (header != null && header!.isNotEmpty)
            Padding(
              padding: const EdgeInsets.only(left: 16, right: 16, bottom: 8),
              child: Text(
                header!,
                style: const TextStyle(
                  color: IosColors.secondaryLabel,
                  fontSize: 15,
                  fontWeight: FontWeight.w400,
                  letterSpacing: -0.24,
                ),
              ),
            ),
          Container(
            decoration: BoxDecoration(
              color: backgroundColor ?? IosColors.secondaryGroupedBackground,
              borderRadius: radius,
              border: Border.all(
                color: IosColors.cardSpecularBorder,
                width: 0.5,
              ),
            ),
            child: ClipRRect(
              borderRadius: radius,
              child: Column(children: _buildSeparatedChildren()),
            ),
          ),
          if (footer != null && footer!.isNotEmpty)
            Padding(
              padding: const EdgeInsets.only(left: 16, top: 8, right: 16),
              child: Text(
                footer!,
                style: const TextStyle(
                  color: IosColors.secondaryLabel,
                  fontSize: 13,
                  height: 1.38,
                  letterSpacing: -0.08,
                ),
              ),
            ),
        ],
      ),
    );
  }

  List<Widget> _buildSeparatedChildren() {
    final list = <Widget>[];
    for (int i = 0; i < children.length; i++) {
      final child = children[i];
      list.add(child);
      if (i < children.length - 1) {
        final hasLeading =
            child is IosLeadingAlignedRow ||
            (child is IosListTile &&
                (child.icon != null ||
                    child.leading != null ||
                    child.reserveLeadingCheckmarkSlot));
        list.add(
          Padding(
            padding: EdgeInsets.only(left: hasLeading ? 60 : 16),
            child: const SizedBox(
              height: 0.5,
              width: double.infinity,
              child: ColoredBox(color: IosColors.separator),
            ),
          ),
        );
      }
    }
    return list;
  }
}

/// Standalone section header matching [IosListSection] for lazy sliver/list layouts.
class IosListSectionHeader extends StatelessWidget {
  final String text;
  final double horizontalMargin;
  final double topSpacing;

  const IosListSectionHeader({
    super.key,
    required this.text,
    this.horizontalMargin = CompanionSpacing.pageInset,
    this.topSpacing = CompanionSpacing.sectionGap / 2,
  });

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: EdgeInsets.fromLTRB(
        horizontalMargin + 16,
        topSpacing,
        horizontalMargin + 16,
        8,
      ),
      child: Text(
        text,
        style: const TextStyle(
          color: IosColors.secondaryLabel,
          fontSize: 15,
          fontWeight: FontWeight.w400,
          letterSpacing: -0.24,
        ),
      ),
    );
  }
}

/// Standalone section footer matching [IosListSection] for lazy sliver/list layouts.
class IosListSectionFooter extends StatelessWidget {
  final String text;
  final double horizontalMargin;
  final double bottomSpacing;

  const IosListSectionFooter({
    super.key,
    required this.text,
    this.horizontalMargin = CompanionSpacing.pageInset,
    this.bottomSpacing = CompanionSpacing.sectionGap / 2,
  });

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: EdgeInsets.fromLTRB(
        horizontalMargin + 16,
        8,
        horizontalMargin + 16,
        bottomSpacing,
      ),
      child: Text(
        text,
        style: const TextStyle(
          color: IosColors.secondaryLabel,
          fontSize: 13,
          height: 1.38,
          letterSpacing: -0.08,
        ),
      ),
    );
  }
}

/// Single row inside a lazily-built grouped iOS 26.2 card (`SliverList.builder`
/// or `ListView.builder`), preserving rounded top/bottom corners, specular
/// outer hairline border, and inset inter-row separator matching [IosListSection].
class IosGroupedCardRow extends StatelessWidget {
  final Widget child;
  final bool isFirst;
  final bool isLast;
  final bool dividerInsetForLeading;
  final double horizontalMargin;
  final double topMargin;
  final double bottomMargin;
  final double borderRadius;
  final Color? backgroundColor;

  const IosGroupedCardRow({
    super.key,
    required this.child,
    required this.isFirst,
    required this.isLast,
    this.dividerInsetForLeading = false,
    this.horizontalMargin = CompanionSpacing.pageInset,
    this.topMargin = 0,
    this.bottomMargin = 0,
    this.borderRadius = CompanionSpacing.cardRadius,
    this.backgroundColor,
  });

  @override
  Widget build(BuildContext context) {
    final BorderRadius rowRadius;
    if (isFirst && isLast) {
      rowRadius = BorderRadius.circular(borderRadius);
    } else if (isFirst) {
      rowRadius = BorderRadius.vertical(top: Radius.circular(borderRadius));
    } else if (isLast) {
      rowRadius = BorderRadius.vertical(bottom: Radius.circular(borderRadius));
    } else {
      rowRadius = BorderRadius.zero;
    }

    Widget row = ColoredBox(
      color: backgroundColor ?? IosColors.secondaryGroupedBackground,
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          child,
          if (!isLast)
            Padding(
              padding: EdgeInsets.only(left: dividerInsetForLeading ? 60 : 16),
              child: const SizedBox(
                height: 0.5,
                width: double.infinity,
                child: ColoredBox(color: IosColors.separator),
              ),
            ),
        ],
      ),
    );

    if (rowRadius != BorderRadius.zero) {
      row = ClipRRect(borderRadius: rowRadius, child: row);
    }

    row = CustomPaint(
      foregroundPainter: _GroupedCardRowBorderPainter(
        isFirst: isFirst,
        isLast: isLast,
        radius: borderRadius,
      ),
      child: row,
    );

    return Padding(
      padding: EdgeInsets.fromLTRB(
        horizontalMargin,
        topMargin,
        horizontalMargin,
        bottomMargin,
      ),
      child: row,
    );
  }
}

class _GroupedCardRowBorderPainter extends CustomPainter {
  static final Paint _borderPaint = Paint()
    ..color = IosColors.cardSpecularBorder
    ..style = PaintingStyle.stroke
    ..strokeWidth = 0.5;
  static final Path _borderPath = Path();

  final bool isFirst;
  final bool isLast;
  final double radius;

  const _GroupedCardRowBorderPainter({
    required this.isFirst,
    required this.isLast,
    required this.radius,
  });

  @override
  void paint(Canvas canvas, Size size) {
    if (size.width <= 0 || size.height <= 0) return;
    const half = 0.25;
    final l = half;
    final t = half;
    final r = size.width - half;
    final b = size.height - half;

    if (isFirst && isLast) {
      final rad = math.min(radius, math.min(size.width, size.height) / 2);
      canvas.drawRRect(
        RRect.fromLTRBR(l, t, r, b, Radius.circular(rad)),
        _borderPaint,
      );
      return;
    }

    if (!isFirst && !isLast) {
      canvas.drawLine(Offset(l, 0), Offset(l, size.height), _borderPaint);
      canvas.drawLine(Offset(r, 0), Offset(r, size.height), _borderPaint);
      return;
    }

    final rad = math.min(radius, math.min(size.width / 2, size.height - half));
    _borderPath.reset();
    if (isFirst) {
      _borderPath
        ..moveTo(l, size.height)
        ..lineTo(l, t + rad)
        ..arcToPoint(Offset(l + rad, t), radius: Radius.circular(rad))
        ..lineTo(r - rad, t)
        ..arcToPoint(Offset(r, t + rad), radius: Radius.circular(rad))
        ..lineTo(r, size.height);
    } else {
      _borderPath
        ..moveTo(l, 0)
        ..lineTo(l, b - rad)
        ..arcToPoint(
          Offset(l + rad, b),
          radius: Radius.circular(rad),
          clockwise: false,
        )
        ..lineTo(r - rad, b)
        ..arcToPoint(
          Offset(r, b - rad),
          radius: Radius.circular(rad),
          clockwise: false,
        )
        ..lineTo(r, 0);
    }
    canvas.drawPath(_borderPath, _borderPaint);
  }

  @override
  bool shouldRepaint(covariant _GroupedCardRowBorderPainter oldDelegate) =>
      oldDelegate.isFirst != isFirst ||
      oldDelegate.isLast != isLast ||
      oldDelegate.radius != radius;
}
