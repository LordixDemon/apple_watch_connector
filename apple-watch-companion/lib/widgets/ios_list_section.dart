import 'package:flutter/cupertino.dart';
import '../theme/ios_colors.dart';
import '../theme/companion_spacing.dart';
import 'ios_list_tile.dart';

/// Grouped iOS list container with optional header and footer.
class IosListSection extends StatelessWidget {
  final String? header;
  final Widget? headerWidget;
  final String? footer;
  final List<Widget> children;
  final EdgeInsetsGeometry margin;

  const IosListSection({
    super.key,
    this.header,
    this.headerWidget,
    this.footer,
    required this.children,
    this.margin = CompanionSpacing.sectionMargin,
  }) : assert(header == null || headerWidget == null);

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: margin,
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          ?headerWidget,
          if (header != null)
            Padding(
              padding: const EdgeInsets.only(left: 16, right: 16, bottom: 7),
              child: Text(
                header!.toUpperCase(),
                style: const TextStyle(
                  color: IosColors.secondaryLabel,
                  fontSize: 13,
                  fontWeight: FontWeight.w400,
                  letterSpacing: -0.08,
                ),
              ),
            ),
          Container(
            decoration: BoxDecoration(
              color: IosColors.secondaryGroupedBackground,
              borderRadius: BorderRadius.circular(12),
            ),
            child: ClipRRect(
              borderRadius: BorderRadius.circular(12),
              child: Column(children: _buildSeparatedChildren()),
            ),
          ),
          if (footer != null && footer!.isNotEmpty)
            Padding(
              padding: const EdgeInsets.only(left: 16, top: 7, right: 16),
              child: Text(
                footer!,
                style: const TextStyle(
                  color: IosColors.secondaryLabel,
                  fontSize: 13,
                  height: 1.35,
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
            (child.icon != null || child.leading != null);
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
