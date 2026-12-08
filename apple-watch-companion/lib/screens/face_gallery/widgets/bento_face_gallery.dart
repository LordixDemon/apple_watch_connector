import 'dart:math' as math;
import 'package:flutter/cupertino.dart';
import '../../../controllers/native_face_controller.dart';
import '../../../l10n/strings.dart';
import '../../../services/native_gallery_collections.dart';
import '../../../theme/companion_spacing.dart';
import '../../../theme/ios_colors.dart';
import '../../../widgets/apple_watch_case_frame.dart';
import '../../../widgets/ios_nav_bar.dart';
import '../../../widgets/liquid_glass/liquid_glass_tab_bar.dart';
import '../../../widgets/watch_face_border_frame.dart';
import '../native_face_preview.dart';
import '../native_gallery_card.dart';

/// Precomputed row descriptor for the lazy [BentoFaceGallerySliver].
sealed class BentoGalleryRow {
  const BentoGalleryRow();
}

final class BentoHeroRow extends BentoGalleryRow {
  final NativeGallerySection section;
  const BentoHeroRow(this.section);
}

final class BentoPairRow extends BentoGalleryRow {
  final NativeGallerySection left;
  final NativeGallerySection right;
  const BentoPairRow(this.left, this.right);
}

final class BentoWideRow extends BentoGalleryRow {
  final NativeGallerySection section;
  const BentoWideRow(this.section);
}

/// iOS 26.2 Editorial Bento Face Gallery (`25_face_gallery_top.png`) built as a
/// true lazy [SliverList.builder]:
/// - Only the 2–4 visible rows (plus cacheExtent) are mounted and decoded
/// - Full-width blue-indigo gradient hero card ("New Watch Faces") with fanned
///   live watch stack using Apple's ultra-light `FaceBorderViewModifer` bezel
///   (zero `Opacity` saveLayers, zero per-card 3D crown stacks)
/// - Alternating 2-column Bento collection pairs and full-width showcases
class BentoFaceGallerySliver extends StatelessWidget {
  final List<BentoGalleryRow> rows;
  final NativeFaceController controller;
  final AppleWatchFinish finish;
  final ValueChanged<NativeGalleryVariant> onSelectVariant;

  const BentoFaceGallerySliver({
    super.key,
    required this.rows,
    required this.controller,
    required this.finish,
    required this.onSelectVariant,
  });

  /// Precomputes the Hero + alternating Pair/Pair/Wide Bento row list once
  /// whenever [sections] changes.
  static List<BentoGalleryRow> buildRows(List<NativeGallerySection> sections) {
    if (sections.isEmpty) return const [];
    final out = <BentoGalleryRow>[BentoHeroRow(sections.first)];
    var i = 1;
    var pairCount = 0;
    while (i < sections.length) {
      final remaining = sections.length - i;
      if (pairCount == 2 || remaining == 1) {
        out.add(BentoWideRow(sections[i]));
        i += 1;
        pairCount = 0;
      } else {
        out.add(BentoPairRow(sections[i], sections[i + 1]));
        i += 2;
        pairCount += 1;
      }
    }
    return List.unmodifiable(out);
  }

  void _openCollection(BuildContext context, NativeGallerySection section) {
    Navigator.of(context).push(
      CupertinoPageRoute(
        builder: (_) => BentoCollectionDetailScreen(
          section: section,
          controller: controller,
          finish: finish,
          onSelect: onSelectVariant,
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    if (rows.isEmpty) {
      return const SliverToBoxAdapter(child: SizedBox.shrink());
    }
    final s = Strings.of(context);
    final locale = s.localeName;

    return SliverPadding(
      padding: const EdgeInsets.symmetric(
        horizontal: CompanionSpacing.pageInset,
      ),
      sliver: SliverList.builder(
        itemCount: rows.length,
        itemBuilder: (context, index) {
          final row = rows[index];
          final child = switch (row) {
            BentoHeroRow(:final section) => _BentoHeroCard(
              title: section.title(locale).isNotEmpty
                  ? section.title(locale)
                  : s.newFacesHeroTitle,
              subtitle: s.newFacesHeroSubtitle,
              variants: section.variants,
              onTap: () => _openCollection(context, section),
            ),
            BentoWideRow(:final section) => _BentoFeaturedWideCard(
              title: section.title(locale),
              variants: section.variants,
              locale: locale,
              onTap: () => _openCollection(context, section),
            ),
            BentoPairRow(:final left, :final right) => Row(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Expanded(
                  child: _BentoCompactCard(
                    title: left.title(locale),
                    variants: left.variants,
                    locale: locale,
                    onTap: () => _openCollection(context, left),
                  ),
                ),
                const SizedBox(width: 12),
                Expanded(
                  child: _BentoCompactCard(
                    title: right.title(locale),
                    variants: right.variants,
                    locale: locale,
                    onTap: () => _openCollection(context, right),
                  ),
                ),
              ],
            ),
          };
          return Padding(
            padding: const EdgeInsets.only(bottom: 12),
            child: child,
          );
        },
      ),
    );
  }
}

class _BentoHeroCard extends StatelessWidget {
  final String title;
  final String subtitle;
  final List<NativeGalleryVariant> variants;
  final VoidCallback onTap;

  const _BentoHeroCard({
    required this.title,
    required this.subtitle,
    required this.variants,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    return RepaintBoundary(
      child: GestureDetector(
        onTap: onTap,
        child: Container(
          padding: const EdgeInsets.fromLTRB(18, 18, 18, 16),
          decoration: BoxDecoration(
            borderRadius: BorderRadius.circular(CompanionSpacing.cardRadius),
            gradient: const LinearGradient(
              begin: Alignment.topCenter,
              end: Alignment.bottomCenter,
              stops: [0.0, 0.55, 1.0],
              colors: [
                IosColors.galleryHeroTop,
                IosColors.galleryHeroMid,
                IosColors.galleryHeroBottom,
              ],
            ),
            border: Border.all(
              color: IosColors.glassSpecularBorderSoft,
              width: 0.6,
            ),
          ),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              Text(
                title,
                maxLines: 2,
                overflow: TextOverflow.ellipsis,
                style: const TextStyle(
                  color: IosColors.label,
                  fontSize: 22,
                  fontWeight: FontWeight.w700,
                  letterSpacing: -0.45,
                ),
              ),
              const SizedBox(height: 14),
              Center(
                child: _FannedWatchStack(
                  variants: variants,
                  centerScreenWidth: 88,
                ),
              ),
              const SizedBox(height: 14),
              Text(
                subtitle,
                textAlign: TextAlign.center,
                maxLines: 2,
                overflow: TextOverflow.ellipsis,
                style: const TextStyle(
                  color: Color(0xD9FFFFFF),
                  fontSize: 14,
                  letterSpacing: -0.15,
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

class _BentoCompactCard extends StatelessWidget {
  final String title;
  final List<NativeGalleryVariant> variants;
  final String locale;
  final VoidCallback onTap;

  const _BentoCompactCard({
    required this.title,
    required this.variants,
    required this.locale,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    final caption = variants.isNotEmpty
        ? variants.first.template.title(locale)
        : '';
    return RepaintBoundary(
      child: GestureDetector(
        onTap: onTap,
        child: Container(
          height: 236,
          padding: const EdgeInsets.fromLTRB(14, 14, 14, 12),
          decoration: BoxDecoration(
            color: IosColors.secondaryGroupedBackground,
            borderRadius: BorderRadius.circular(CompanionSpacing.cardRadius),
            border: Border.all(color: IosColors.cardSpecularBorder, width: 0.5),
          ),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              Text(
                title,
                maxLines: 2,
                overflow: TextOverflow.ellipsis,
                style: const TextStyle(
                  color: IosColors.label,
                  fontSize: 17,
                  fontWeight: FontWeight.w700,
                  letterSpacing: -0.35,
                  height: 1.15,
                ),
              ),
              const Spacer(),
              Center(
                child: _FannedWatchStack(
                  variants: variants,
                  centerScreenWidth: 68,
                ),
              ),
              const Spacer(),
              if (caption.isNotEmpty)
                Text(
                  caption,
                  textAlign: TextAlign.center,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 12.5,
                    letterSpacing: -0.1,
                  ),
                ),
            ],
          ),
        ),
      ),
    );
  }
}

class _BentoFeaturedWideCard extends StatelessWidget {
  final String title;
  final List<NativeGalleryVariant> variants;
  final String locale;
  final VoidCallback onTap;

  const _BentoFeaturedWideCard({
    required this.title,
    required this.variants,
    required this.locale,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    final names = variants
        .take(3)
        .map((v) => v.template.title(locale))
        .toSet()
        .join(' • ');
    return RepaintBoundary(
      child: GestureDetector(
        onTap: onTap,
        child: Container(
          padding: const EdgeInsets.fromLTRB(18, 16, 18, 14),
          decoration: BoxDecoration(
            color: IosColors.secondaryGroupedBackground,
            borderRadius: BorderRadius.circular(CompanionSpacing.cardRadius),
            border: Border.all(color: IosColors.cardSpecularBorder, width: 0.5),
          ),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              Text(
                title,
                maxLines: 2,
                overflow: TextOverflow.ellipsis,
                style: const TextStyle(
                  color: IosColors.label,
                  fontSize: 20,
                  fontWeight: FontWeight.w700,
                  letterSpacing: -0.4,
                ),
              ),
              const SizedBox(height: 12),
              Center(
                child: _FannedWatchStack(
                  variants: variants,
                  centerScreenWidth: 80,
                ),
              ),
              if (names.isNotEmpty) ...[
                const SizedBox(height: 12),
                Text(
                  names,
                  textAlign: TextAlign.center,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 13,
                    letterSpacing: -0.1,
                  ),
                ),
              ],
            ],
          ),
        ),
      ),
    );
  }
}

/// Authentic iOS 26.2 `CurationStack` + `FaceBorderViewModifer` fanned display:
/// - Exact donor `#434345` continuous superellipse border + `#000000` OLED
///   bezel via [WatchFaceBorderFrame], matching `25_face_gallery_top.png`
/// - Zero `Opacity` saveLayer passes (side faces use a zero-saveLayer scrim)
/// - Side faces cap decode DPR to 2.0x to cut GPU upload & texture memory
class _FannedWatchStack extends StatelessWidget {
  final List<NativeGalleryVariant> variants;
  final double centerScreenWidth;

  const _FannedWatchStack({
    required this.variants,
    required this.centerScreenWidth,
  });

  Widget _face(
    NativeGalleryVariant variant,
    double screenWidth, {
    required bool isCenter,
  }) {
    return WatchFaceBorderFrame.fromScreenWidth(
      screenWidth: screenWidth,
      borderColor: isCenter
          ? IosColors.faceBorderOverlay
          : IosColors.faceBorderOverlayDimmed,
      dimmed: !isCenter,
      elevatedShadow: isCenter,
      child: NativeFacePreview(
        template: variant.template,
        width: screenWidth,
        configuration: variant.configuration,
        configurationKey: variant.configurationKey,
        clipRounded: false,
        maxDpr: isCenter ? 3.0 : 2.0,
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    if (variants.isEmpty) return const SizedBox(height: 96);
    final sideWidth = (centerScreenWidth * 0.78).roundToDouble();
    final centerVariant = variants.first;
    final leftVariant = variants.length > 1 ? variants[1] : null;
    final rightVariant = variants.length > 2 ? variants[2] : null;
    final centerOuterWidth = WatchFaceBorderFrame.outerWidthForInnerWidth(
      centerScreenWidth,
    );
    final totalHeight = WatchFaceBorderFrame.outerHeightFor(centerOuterWidth);
    final sideOffset = centerOuterWidth * 0.48;

    return SizedBox(
      height: totalHeight,
      width: centerOuterWidth * 2.0,
      child: Stack(
        alignment: Alignment.center,
        clipBehavior: Clip.none,
        children: [
          if (leftVariant != null)
            Transform.translate(
              offset: Offset(-sideOffset, 2),
              child: _face(leftVariant, sideWidth, isCenter: false),
            ),
          if (rightVariant != null)
            Transform.translate(
              offset: Offset(sideOffset, 2),
              child: _face(rightVariant, sideWidth, isCenter: false),
            ),
          _face(centerVariant, centerScreenWidth, isCenter: true),
        ],
      ),
    );
  }
}

/// Collection detail view matching iOS 26.2 `41_informative_collection.png`:
/// Large bold title + 3-column live watch face grid.
class BentoCollectionDetailScreen extends StatelessWidget {
  final NativeGallerySection section;
  final NativeFaceController controller;
  final AppleWatchFinish finish;
  final ValueChanged<NativeGalleryVariant> onSelect;

  const BentoCollectionDetailScreen({
    super.key,
    required this.section,
    required this.controller,
    required this.finish,
    required this.onSelect,
  });

  @override
  Widget build(BuildContext context) {
    final locale = Strings.of(context).localeName;
    final title = section.title(locale);
    final bottomClearance = LiquidGlassChromeScope.bottomClearanceOf(context);

    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(title: title),
      child: LayoutBuilder(
        builder: (context, constraints) {
          const horizontalPad = CompanionSpacing.pageInset;
          const spacing = 12.0;
          final available = math.max(
            1.0,
            constraints.maxWidth - horizontalPad * 2,
          );
          final columns = available < 300 ? 2 : 3;
          final cellWidth = (available - spacing * (columns - 1)) / columns;
          final cardWidth = math.min(130.0, cellWidth);
          final cardHeight =
              NativeGalleryCard.previewHeight(cardWidth) +
              10 +
              NativeGalleryCard.labelHeight(
                context,
                section.variants,
                cardWidth,
              );

          return CustomScrollView(
            cacheExtent: 360,
            physics: const BouncingScrollPhysics(
              parent: AlwaysScrollableScrollPhysics(),
            ),
            slivers: [
              SliverToBoxAdapter(
                child: Padding(
                  padding: EdgeInsets.fromLTRB(
                    horizontalPad,
                    MediaQuery.paddingOf(context).top + 66,
                    horizontalPad,
                    16,
                  ),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        title,
                        style: const TextStyle(
                          color: IosColors.label,
                          fontSize: 32,
                          fontWeight: FontWeight.w700,
                          letterSpacing: 0.2,
                        ),
                      ),
                      const SizedBox(height: 12),
                      Container(height: 0.5, color: IosColors.separator),
                    ],
                  ),
                ),
              ),
              SliverPadding(
                padding: const EdgeInsets.symmetric(horizontal: horizontalPad),
                sliver: SliverGrid(
                  gridDelegate: SliverGridDelegateWithFixedCrossAxisCount(
                    crossAxisCount: columns,
                    crossAxisSpacing: spacing,
                    mainAxisSpacing: 18,
                    mainAxisExtent: cardHeight,
                  ),
                  delegate: SliverChildBuilderDelegate((context, index) {
                    final variant = section.variants[index];
                    Widget card() => Align(
                      alignment: Alignment.topCenter,
                      child: NativeGalleryCard(
                        variant: variant,
                        width: cardWidth,
                        finish: finish,
                        onPressed:
                            !variant.template.requiresPhotos ||
                                controller.canMutate
                            ? () => onSelect(variant)
                            : null,
                      ),
                    );
                    return variant.template.requiresPhotos
                        ? ListenableBuilder(
                            listenable: controller,
                            builder: (_, _) => card(),
                          )
                        : card();
                  }, childCount: section.variants.length),
                ),
              ),
              SliverToBoxAdapter(child: SizedBox(height: bottomClearance)),
            ],
          );
        },
      ),
    );
  }
}
