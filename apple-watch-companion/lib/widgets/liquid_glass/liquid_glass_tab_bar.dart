import 'package:flutter/cupertino.dart';
import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';
import '../../theme/companion_spacing.dart';
import '../../theme/ios_colors.dart';
import 'liquid_glass_surface.dart';

/// Descriptor for a single item in [LiquidGlassTabBar].
class LiquidGlassTabItem {
  final String keyId;
  final String label;
  final Widget Function(Color color) iconBuilder;
  final Color activeColor;

  const LiquidGlassTabItem({
    required this.keyId,
    required this.label,
    required this.iconBuilder,
    this.activeColor = IosColors.systemOrange,
  });
}

/// Propagates the floating Liquid Glass tab bar bottom clearance to descendant
/// scroll views so scrolled content never hides behind the floating glass pill.
class LiquidGlassChromeScope extends InheritedWidget {
  final double bottomClearance;

  const LiquidGlassChromeScope({
    super.key,
    required this.bottomClearance,
    required super.child,
  });

  static double bottomClearanceOf(BuildContext context) {
    final scope = context
        .dependOnInheritedWidgetOfExactType<LiquidGlassChromeScope>();
    if (scope != null) return scope.bottomClearance;
    return MediaQuery.paddingOf(context).bottom + 24;
  }

  @override
  bool updateShouldNotify(LiquidGlassChromeScope oldWidget) =>
      bottomClearance != oldWidget.bottomClearance;
}

/// Floating iOS 26.2 Liquid Glass capsule tab bar.
///
/// Matches measured iOS 26.2 geometry:
/// - `62 pt` capsule height (`r = 31 pt`), floating above the bottom edge
/// - `54 pt` animated frosted inner active pill (`inset = 4 pt`)
/// - Pure white inactive glyphs & labels, semantic accent on active tab
/// - Subtle bottom dimming scrim behind the capsule for legibility over media
class LiquidGlassTabBar extends StatelessWidget {
  final List<LiquidGlassTabItem> items;
  final int currentIndex;
  final ValueChanged<int> onTap;
  final bool enableBackdropBlur;
  final ValueListenable<bool>? suppressBlur;

  const LiquidGlassTabBar({
    super.key,
    required this.items,
    required this.currentIndex,
    required this.onTap,
    this.enableBackdropBlur = true,
    this.suppressBlur,
  });

  @override
  Widget build(BuildContext context) {
    if (items.isEmpty) return const SizedBox.shrink();
    final safeIndex = currentIndex.clamp(0, items.length - 1);
    final bottomInset = MediaQuery.paddingOf(context).bottom;
    final screenWidth = MediaQuery.sizeOf(context).width;
    final horizontalMargin = screenWidth < 360 ? 12.0 : 20.0;
    final maxPillWidth = items.length >= 4 ? 364.0 : 316.0;
    final pillWidth = (screenWidth - horizontalMargin * 2).clamp(
      240.0,
      maxPillWidth,
    );
    const pillHeight = CompanionSpacing.floatingTabBarHeight;
    const innerInset = 4.0;
    final innerWidth = pillWidth - innerInset * 2;
    final slotWidth = innerWidth / items.length;
    final bottomOffset = bottomInset + CompanionSpacing.floatingTabBarBottomGap;

    return Stack(
      alignment: Alignment.bottomCenter,
      clipBehavior: Clip.none,
      children: [
        // Subtle iOS 26 AdditionalDimmingOverlay behind the floating glass pill.
        IgnorePointer(
          child: Container(
            height: bottomOffset + pillHeight + 34,
            width: double.infinity,
            decoration: const BoxDecoration(
              gradient: LinearGradient(
                begin: Alignment.topCenter,
                end: Alignment.bottomCenter,
                stops: [0.0, 0.45, 1.0],
                colors: [
                  Color(0x00000000),
                  Color(0xA6000000),
                  IosColors.bottomScrimDark,
                ],
              ),
            ),
          ),
        ),
        Padding(
          padding: EdgeInsets.only(bottom: bottomOffset),
          child: _buildGlassPill(
            pillWidth: pillWidth,
            pillHeight: pillHeight,
            child: Stack(
              children: [
                // Animated frosted glass pill illuminating the active tab.
                AnimatedPositioned(
                  duration: const Duration(milliseconds: 240),
                  curve: Curves.easeOutCubic,
                  left: innerInset + slotWidth * safeIndex,
                  top: innerInset,
                  width: slotWidth,
                  height: pillHeight - innerInset * 2,
                  child: DecoratedBox(
                    decoration: BoxDecoration(
                      color: IosColors.glassActivePill,
                      borderRadius: BorderRadius.circular(
                        (pillHeight - innerInset * 2) / 2,
                      ),
                      border: Border.all(
                        color: IosColors.glassSpecularBorderSoft,
                        width: 0.6,
                      ),
                    ),
                  ),
                ),
                // Interactive tab slots
                Padding(
                  padding: const EdgeInsets.all(innerInset),
                  child: Row(
                    children: [
                      for (var i = 0; i < items.length; i++)
                        Expanded(
                          child: _TabSlot(
                            item: items[i],
                            selected: i == safeIndex,
                            onTap: () {
                              if (i != safeIndex) {
                                HapticFeedback.selectionClick();
                              }
                              onTap(i);
                            },
                          ),
                        ),
                    ],
                  ),
                ),
              ],
            ),
          ),
        ),
      ],
    );
  }

  Widget _buildGlassPill({
    required double pillWidth,
    required double pillHeight,
    required Widget child,
  }) {
    Widget container(bool blurEnabled, Widget inner) => LiquidGlassContainer(
      width: pillWidth,
      height: pillHeight,
      borderRadius: BorderRadius.circular(pillHeight / 2),
      fillColor: IosColors.glassFillStrong,
      borderColor: IosColors.glassSpecularBorder,
      blurSigma: 14,
      enableBackdropBlur: blurEnabled,
      shadows: const [
        BoxShadow(
          color: Color(0x88000000),
          blurRadius: 18,
          offset: Offset(0, 8),
        ),
      ],
      child: inner,
    );

    final listenable = suppressBlur;
    if (listenable == null) {
      return container(enableBackdropBlur, child);
    }
    return ValueListenableBuilder<bool>(
      valueListenable: listenable,
      child: child,
      builder: (_, suppressed, inner) =>
          container(enableBackdropBlur && !suppressed, inner!),
    );
  }
}

class _TabSlot extends StatelessWidget {
  final LiquidGlassTabItem item;
  final bool selected;
  final VoidCallback onTap;

  const _TabSlot({
    required this.item,
    required this.selected,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    final tint = selected
        ? item.activeColor
        : IosColors.label.withValues(alpha: 0.92);
    // Keep tab captions legible and overflow-free even at 2.0x accessibility scale.
    final clampedScale = MediaQuery.textScalerOf(
      context,
    ).clamp(minScaleFactor: 1.0, maxScaleFactor: 1.25);

    return Semantics(
      button: true,
      selected: selected,
      label: item.label,
      child: GestureDetector(
        behavior: HitTestBehavior.opaque,
        onTap: onTap,
        child: SizedBox.expand(
          child: Column(
            mainAxisAlignment: MainAxisAlignment.center,
            children: [
              SizedBox(
                height: 26,
                child: Center(child: item.iconBuilder(tint)),
              ),
              const SizedBox(height: 2),
              Padding(
                padding: const EdgeInsets.symmetric(horizontal: 4),
                child: MediaQuery(
                  data: MediaQuery.of(
                    context,
                  ).copyWith(textScaler: clampedScale),
                  child: Text(
                    item.label,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(
                      color: tint,
                      fontSize: 10.5,
                      fontWeight: selected ? FontWeight.w600 : FontWeight.w500,
                      letterSpacing: -0.18,
                      height: 1.15,
                    ),
                  ),
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}
