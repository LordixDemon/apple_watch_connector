import 'package:flutter/cupertino.dart';
import '../../controllers/native_face_controller.dart';
import '../../l10n/strings.dart';
import '../../services/native_gallery_collections.dart';
import '../../theme/companion_spacing.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/apple_watch_case_frame.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/liquid_glass/liquid_glass_surface.dart';
import 'native_face_grid_screen.dart';
import 'native_face_presentation.dart';
import 'native_gallery_card.dart';

class NativeFaceGalleryTrailingActions extends StatelessWidget {
  final NativeFaceController controller;
  final bool openingImport;
  final VoidCallback onOpenStudio;
  final VoidCallback onImport;

  const NativeFaceGalleryTrailingActions({
    super.key,
    required this.controller,
    required this.openingImport,
    required this.onOpenStudio,
    required this.onImport,
  });

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    return LiquidGlassActionPill(
      height: 36,
      enableBackdropBlur: false,
      actions: [
        Semantics(
          label: s.customFaceStudioTitle,
          button: true,
          child: CupertinoButton(
            padding: const EdgeInsets.symmetric(horizontal: 6),
            minimumSize: const Size(34, 34),
            onPressed: onOpenStudio,
            child: const Icon(
              CupertinoIcons.wand_stars,
              size: 19,
              color: IosColors.systemOrange,
            ),
          ),
        ),
        ListenableBuilder(
          listenable: controller,
          builder: (context, _) {
            final canImport = controller.canMutate && !openingImport;
            return Semantics(
              label: s.nativeFaceImport,
              button: true,
              enabled: canImport,
              child: CupertinoButton(
                padding: const EdgeInsets.symmetric(horizontal: 6),
                minimumSize: const Size(34, 34),
                onPressed: canImport ? onImport : null,
                child: Icon(
                  CupertinoIcons.arrow_down_doc,
                  size: 19,
                  color: canImport
                      ? IosColors.systemOrange
                      : IosColors.systemGray2,
                ),
              ),
            );
          },
        ),
      ],
    );
  }
}

class NativeFaceTemplatesSearchField extends StatelessWidget {
  final TextEditingController controller;
  final ValueChanged<String> onChanged;

  const NativeFaceTemplatesSearchField({
    super.key,
    required this.controller,
    required this.onChanged,
  });

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    return Padding(
      padding: const EdgeInsets.fromLTRB(
        CompanionSpacing.pageInset,
        8,
        CompanionSpacing.pageInset,
        12,
      ),
      // Cupertino exposes the placeholder as the editable field's
      // label only while empty. Keep its accessible name after typing
      // without announcing the placeholder twice in an empty field.
      child: Semantics(
        label: controller.text.isEmpty ? null : s.nativeFaceSearch,
        child: SizedBox(
          height: 44,
          child: CupertinoSearchTextField(
            controller: controller,
            placeholder: s.nativeFaceSearch,
            backgroundColor: IosColors.searchFieldBackground,
            style: const TextStyle(color: IosColors.label, fontSize: 16),
            placeholderStyle: const TextStyle(
              color: IosColors.secondaryLabel,
              fontSize: 16,
            ),
            itemColor: IosColors.secondaryLabel,
            borderRadius: BorderRadius.circular(22),
            prefixInsets: const EdgeInsetsDirectional.fromSTEB(14, 0, 6, 0),
            suffixInsets: const EdgeInsetsDirectional.fromSTEB(0, 0, 12, 0),
            onChanged: onChanged,
          ),
        ),
      ),
    );
  }
}

class NativeFaceTemplatesStatusBanner extends StatelessWidget {
  final NativeFaceController controller;

  const NativeFaceTemplatesStatusBanner({super.key, required this.controller});

  @override
  Widget build(BuildContext context) {
    return ListenableBuilder(
      listenable: controller,
      builder: (context, _) {
        final status = nativeFaceStatus(
          controller.result,
          refresh: controller.lastOperationWasRefresh,
        );
        if (!controller.busy && status.isEmpty) {
          return const SizedBox.shrink();
        }
        return Column(
          children: [
            if (controller.busy)
              const Padding(
                padding: EdgeInsets.symmetric(vertical: 8),
                child: CupertinoActivityIndicator(),
              ),
            if (status.isNotEmpty)
              Padding(
                padding: const EdgeInsets.fromLTRB(16, 4, 16, 8),
                child: Text(
                  status,
                  style: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 13,
                  ),
                ),
              ),
          ],
        );
      },
    );
  }
}

class NativeFaceTemplatesSectionTile extends StatelessWidget {
  final NativeGallerySection section;
  final NativeFaceController controller;
  final AppleWatchFinish finish;
  final bool showTopDivider;
  final ValueChanged<NativeGalleryVariant> onSelect;

  const NativeFaceTemplatesSectionTile({
    super.key,
    required this.section,
    required this.controller,
    required this.finish,
    required this.showTopDivider,
    required this.onSelect,
  });

  @override
  Widget build(BuildContext context) {
    Widget row() => NativeGallerySectionRow(
      section: section,
      onSelect: onSelect,
      photosEnabled: controller.canMutate,
      finish: finish,
      showTopDivider: showTopDivider,
    );
    return section.variants.any((v) => v.template.requiresPhotos)
        ? ListenableBuilder(listenable: controller, builder: (_, _) => row())
        : row();
  }
}

class NativeFaceGalleryFooterSection extends StatelessWidget {
  final List<NativeGallerySection> allSections;
  final NativeFaceController controller;
  final ValueChanged<NativeGalleryVariant> onSelectVariant;
  final VoidCallback onOpenStudio;
  final VoidCallback? localDesigns;

  const NativeFaceGalleryFooterSection({
    super.key,
    required this.allSections,
    required this.controller,
    required this.onSelectVariant,
    required this.onOpenStudio,
    required this.localDesigns,
  });

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    return IosListSection(
      margin: const EdgeInsets.fromLTRB(
        CompanionSpacing.pageInset,
        6,
        CompanionSpacing.pageInset,
        16,
      ),
      children: [
        IosListTile(
          icon: CupertinoIcons.square_grid_2x2_fill,
          iconBackgroundColor: IosColors.systemOrange,
          title: s.nativeFaceSeeAllWatchFaces,
          onTap: () => Navigator.of(context).push(
            CupertinoPageRoute(
              builder: (_) => NativeFaceGridScreen(
                sections: allSections,
                controller: controller,
                onSelect: onSelectVariant,
              ),
            ),
          ),
        ),
        IosListTile(
          icon: CupertinoIcons.wand_stars,
          iconBackgroundColor: IosColors.systemIndigo,
          title: s.customFaceStudioTitle,
          subtitle: s.customFaceStudioSubtitle,
          onTap: onOpenStudio,
        ),
        if (localDesigns != null)
          IosListTile(
            icon: CupertinoIcons.rectangle_stack_fill,
            iconBackgroundColor: IosColors.systemGray,
            title: s.nativeFaceLocalLibrary,
            onTap: localDesigns,
          ),
      ],
    );
  }
}

class NativeFaceEmptySearchState extends StatelessWidget {
  const NativeFaceEmptySearchState({super.key});

  @override
  Widget build(BuildContext context) {
    return Center(
      child: Padding(
        padding: const EdgeInsets.all(24),
        child: Text(
          Strings.of(context).noMatchingWatchFaces,
          style: const TextStyle(color: IosColors.secondaryLabel, fontSize: 15),
          textAlign: TextAlign.center,
        ),
      ),
    );
  }
}

/// Native gallery collections are horizontal, with independently lazy cards.
/// Receipts update the status banner rather than rebuilding every appearance row.
class NativeGallerySectionRow extends StatelessWidget {
  final NativeGallerySection section;
  final ValueChanged<NativeGalleryVariant>? onSelect;
  final bool photosEnabled;
  final AppleWatchFinish finish;
  final bool showTopDivider;

  const NativeGallerySectionRow({
    super.key,
    required this.section,
    this.onSelect,
    this.photosEnabled = true,
    this.finish = AppleWatchFinish.midnightAluminum,
    this.showTopDivider = false,
  });

  @override
  Widget build(BuildContext context) {
    final width = (MediaQuery.sizeOf(context).width / 2.5).clamp(112.0, 144.0);
    final labelHeight = NativeGalleryCard.labelHeight(
      context,
      section.variants,
      width,
    );
    final cardHeight =
        NativeGalleryCard.previewHeight(width) + 10 + labelHeight;
    return Padding(
      padding: const EdgeInsets.only(bottom: 20),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          if (showTopDivider)
            Container(
              height: 0.5,
              margin: const EdgeInsets.only(left: 16, bottom: 14),
              color: IosColors.separator,
            ),
          Padding(
            padding: const EdgeInsets.fromLTRB(16, 4, 16, 12),
            child: Text(
              section.title(Strings.of(context).localeName),
              style: const TextStyle(
                fontSize: 20,
                color: IosColors.label,
                fontWeight: FontWeight.w700,
                letterSpacing: -0.4,
              ),
            ),
          ),
          SizedBox(
            height: cardHeight,
            child: ListView.separated(
              scrollDirection: Axis.horizontal,
              cacheExtent: 260,
              padding: const EdgeInsets.symmetric(horizontal: 16),
              itemCount: section.variants.length,
              separatorBuilder: (_, _) => const SizedBox(width: 14),
              itemBuilder: (_, index) {
                final variant = section.variants[index];
                return NativeGalleryCard(
                  variant: variant,
                  width: width,
                  finish: finish,
                  onPressed:
                      onSelect != null &&
                          (!variant.template.requiresPhotos || photosEnabled)
                      ? () => onSelect!(variant)
                      : null,
                );
              },
            ),
          ),
        ],
      ),
    );
  }
}
