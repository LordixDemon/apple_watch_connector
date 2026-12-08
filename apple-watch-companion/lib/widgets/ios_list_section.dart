import 'package:flutter/cupertino.dart';
import '../theme/ios_colors.dart';
import '../theme/companion_spacing.dart';
import 'ios_list_tile.dart';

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
            child is IosListTile &&
            (child.icon != null ||
                child.leading != null ||
                child.reserveLeadingCheckmarkSlot);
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
