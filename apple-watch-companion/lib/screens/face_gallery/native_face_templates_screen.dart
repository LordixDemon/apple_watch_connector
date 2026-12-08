import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../providers/watch_provider.dart';
import '../../controllers/native_face_controller.dart';
import '../../services/native_face_gallery.dart';
import '../../services/native_gallery_collections.dart';
import '../../services/native_watch_face_import.dart';
import '../../services/watch_face_files.dart';
import '../../theme/companion_spacing.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/apple_watch_case_frame.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_nav_bar.dart';
import '../../widgets/liquid_glass/liquid_glass_surface.dart';
import '../../widgets/liquid_glass/liquid_glass_tab_bar.dart';
import 'native_face_creation_screen.dart';
import 'native_face_import_screen.dart';
import 'native_face_presentation.dart';
import 'native_gallery_card.dart';
import 'native_face_grid_screen.dart';
import 'native_face_photos_screen.dart';
import 'studio/custom_face_studio_screen.dart';
import 'widgets/bento_face_gallery.dart';

class NativeFaceTemplatesScreen extends StatefulWidget {
  final bool gallery;
  final VoidCallback? localDesigns;
  const NativeFaceTemplatesScreen({
    super.key,
    this.gallery = false,
    this.localDesigns,
  });
  @override
  State<NativeFaceTemplatesScreen> createState() =>
      _NativeFaceTemplatesScreenState();
}

class _NativeFaceTemplatesScreenState extends State<NativeFaceTemplatesScreen> {
  final _profiles = NativeGalleryCollections.load();
  final _search = TextEditingController();
  bool _openingImport = false;
  List<NativeGallerySection>? _cachedSource;
  List<BentoGalleryRow> _cachedBentoRows = const [];
  String? _cachedQuery;
  String? _cachedLocale;
  List<NativeGallerySection> _cachedFiltered = const [];

  List<BentoGalleryRow> _bentoRowsFor(List<NativeGallerySection> allSections) {
    if (!identical(_cachedSource, allSections)) {
      _cachedSource = allSections;
      _cachedBentoRows = BentoFaceGallerySliver.buildRows(allSections);
      _cachedQuery = null;
    }
    return _cachedBentoRows;
  }

  List<NativeGallerySection> _filterSections(
    List<NativeGallerySection> allSections,
    String query,
    String locale,
  ) {
    if (query.isEmpty) return allSections;
    if (identical(_cachedSource, allSections) &&
        _cachedQuery == query &&
        _cachedLocale == locale) {
      return _cachedFiltered;
    }
    _cachedSource = allSections;
    _cachedQuery = query;
    _cachedLocale = locale;
    _cachedFiltered = allSections
        .where(
          (v) =>
              v.title(locale).toLowerCase().contains(query) ||
              v.variants.any(
                (f) => f.template.title(locale).toLowerCase().contains(query),
              ),
        )
        .toList();
    return _cachedFiltered;
  }
  @override
  void dispose() {
    _search.dispose();
    super.dispose();
  }

  Future<void> _importDirectly(NativeFaceController controller) async {
    if (_openingImport || !controller.canMutate) return;
    final pair = controller.collection.pair;
    final epoch = controller.collection.epoch;
    if (pair == null || epoch == null) return;
    setState(() => _openingImport = true);
    try {
      final bytes = await WatchFaceFiles().open();
      if (bytes == null || !mounted) return;
      final package = await NativeWatchFaceImport.inspect(bytes);
      if (!mounted) return;
      if (controller.collection.pair != pair ||
          controller.collection.epoch != epoch ||
          !controller.canMutate) {
        throw FormatException(Strings.of(context).nativeFaceConflict);
      }
      await Navigator.of(context, rootNavigator: true).push<bool>(
        CupertinoPageRoute(
          builder: (_) => NativeFaceImportScreen(
            package: package,
            controller: controller,
            pair: pair,
            epoch: epoch,
          ),
        ),
      );
    } catch (error) {
      if (mounted) await showFaceFileError(context, error);
    } finally {
      if (mounted) setState(() => _openingImport = false);
    }
  }

  Future<void> _add(NativeFaceTemplate template) async {
    final controller = context.read<WatchProvider>().nativeFaces;
    final pair = controller.collection.pair,
        epoch = controller.collection.epoch;
    if (template.requiresPhotos) {
      if (pair == null || epoch == null || !controller.canMutate) return;
      await Navigator.of(context).push(
        CupertinoPageRoute(
          builder: (_) => NativeFacePhotosScreen(
            template: template,
            pair: pair,
            epoch: epoch,
          ),
        ),
      );
      return;
    }
    await Navigator.of(context).push(
      CupertinoPageRoute(
        builder: (_) => NativeFaceCreationScreen(
          template: template,
          pair: pair,
          epoch: epoch,
        ),
      ),
    );
  }

  void _openVariant(NativeGalleryVariant variant) => _add(
    variant.template.requiresPhotos
        ? variant.template
        : variant.template.withConfiguration(variant.configurationJson),
  );

  void _openStudio() {
    Navigator.of(context, rootNavigator: true).push(
      CupertinoPageRoute(builder: (_) => const CustomFaceStudioScreen()),
    );
  }

  Widget _buildGalleryTrailing(
    BuildContext context,
    NativeFaceController controller,
    AppLocalizations s,
  ) {
    return LiquidGlassActionPill(
      height: 36,
      actions: [
        Semantics(
          label: s.customFaceStudioTitle,
          button: true,
          child: CupertinoButton(
            padding: const EdgeInsets.symmetric(horizontal: 6),
            minimumSize: const Size(34, 34),
            onPressed: _openStudio,
            child: const Icon(
              CupertinoIcons.wand_stars,
              size: 19,
              color: IosColors.systemOrange,
            ),
          ),
        ),
        _buildImportTrailing(context, controller, s),
      ],
    );
  }

  Widget _buildImportTrailing(
    BuildContext context,
    NativeFaceController controller,
    AppLocalizations s,
  ) {
    return ListenableBuilder(
      listenable: controller,
      builder: (context, _) {
        final canImport = controller.canMutate && !_openingImport;
        return Semantics(
          label: s.nativeFaceImport,
          button: true,
          enabled: canImport,
          child: CupertinoButton(
            padding: const EdgeInsets.symmetric(horizontal: 6),
            minimumSize: const Size(34, 34),
            onPressed: canImport ? () => _importDirectly(controller) : null,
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
    );
  }

  Widget _buildSearchField(AppLocalizations s) {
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
        label: _search.text.isEmpty ? null : s.nativeFaceSearch,
        child: SizedBox(
          height: 44,
          child: CupertinoSearchTextField(
            controller: _search,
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
            onChanged: (_) => setState(() {}),
          ),
        ),
      ),
    );
  }

  Widget _buildStatusBanner(NativeFaceController controller) {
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

  Widget _buildSectionTile(
    BuildContext context,
    NativeGallerySection section,
    NativeFaceController controller,
    AppleWatchFinish finish,
    bool showTopDivider,
  ) {
    Widget row() => NativeGallerySectionRow(
      section: section,
      onSelect: _openVariant,
      photosEnabled: controller.canMutate,
      finish: finish,
      showTopDivider: showTopDivider,
    );
    return section.variants.any((v) => v.template.requiresPhotos)
        ? ListenableBuilder(listenable: controller, builder: (_, _) => row())
        : row();
  }

  @override
  Widget build(BuildContext context) {
    final controller = context.select<WatchProvider, NativeFaceController>(
      (provider) => provider.nativeFaces,
    );
    final finish = AppleWatchFinish.maybeOf(context);
    return widget.gallery
        ? _buildGalleryTab(context, controller, finish)
        : _buildPushedTemplates(context, controller, finish);
  }

  /// Top-level iOS Watch.app Face Gallery tab with collapsing large title.
  Widget _buildGalleryTab(
    BuildContext context,
    NativeFaceController controller,
    AppleWatchFinish finish,
  ) {
    final s = Strings.of(context);
    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      child: FutureBuilder<List<NativeGallerySection>>(
        future: _profiles,
        builder: (context, snapshot) {
          final query = _search.text.trim().toLowerCase();
          final allSections = snapshot.data;
          final faces = allSections == null
              ? const <NativeGallerySection>[]
              : _filterSections(allSections, query, s.localeName);
          final showAll = allSections != null && query.isEmpty;
          final bottomClearance = LiquidGlassChromeScope.bottomClearanceOf(
            context,
          );
          return CustomScrollView(
            cacheExtent: 360,
            physics: const BouncingScrollPhysics(
              parent: AlwaysScrollableScrollPhysics(),
            ),
            slivers: [
              CupertinoSliverNavigationBar(
                largeTitle: Text(s.faceGallery),
                // Opaque OLED black avoids a redundant full-width BackdropFilter
                // directly beneath the trailing LiquidGlassActionPill every frame.
                backgroundColor: IosColors.systemBackground,
                border: null,
                trailing: _buildGalleryTrailing(context, controller, s),
              ),
              SliverToBoxAdapter(child: _buildSearchField(s)),
              SliverToBoxAdapter(child: _buildStatusBanner(controller)),
              if (snapshot.hasError)
                SliverFillRemaining(
                  hasScrollBody: false,
                  child: Center(
                    child: Text(
                      s.nativeFaceConfigurationUnavailable,
                      style: const TextStyle(color: IosColors.secondaryLabel),
                    ),
                  ),
                )
              else if (allSections == null)
                const SliverFillRemaining(
                  hasScrollBody: false,
                  child: Center(child: CupertinoActivityIndicator()),
                )
              else if (faces.isEmpty && query.isNotEmpty)
                SliverFillRemaining(
                  hasScrollBody: false,
                  child: Center(
                    child: Padding(
                      padding: const EdgeInsets.all(24),
                      child: Text(
                        s.noMatchingWatchFaces,
                        style: const TextStyle(
                          color: IosColors.secondaryLabel,
                          fontSize: 15,
                        ),
                        textAlign: TextAlign.center,
                      ),
                    ),
                  ),
                )
              else ...[
                if (showAll) ...[
                  BentoFaceGallerySliver(
                    rows: _bentoRowsFor(allSections),
                    controller: controller,
                    finish: finish,
                    onSelectVariant: _openVariant,
                  ),
                  SliverToBoxAdapter(
                    child: IosListSection(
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
                                onSelect: _openVariant,
                              ),
                            ),
                          ),
                        ),
                        IosListTile(
                          icon: CupertinoIcons.wand_stars,
                          iconBackgroundColor: IosColors.systemIndigo,
                          title: s.customFaceStudioTitle,
                          subtitle: s.customFaceStudioSubtitle,
                          onTap: _openStudio,
                        ),
                        if (widget.localDesigns != null)
                          IosListTile(
                            icon: CupertinoIcons.rectangle_stack_fill,
                            iconBackgroundColor: IosColors.systemGray,
                            title: s.nativeFaceLocalLibrary,
                            onTap: widget.localDesigns,
                          ),
                      ],
                    ),
                  ),
                ] else
                  SliverList(
                    delegate: SliverChildBuilderDelegate((context, index) {
                      return _buildSectionTile(
                        context,
                        faces[index],
                        controller,
                        finish,
                        index > 0,
                      );
                    }, childCount: faces.length),
                  ),
                SliverToBoxAdapter(child: SizedBox(height: bottomClearance)),
              ],
            ],
          );
        },
      ),
    );
  }

  /// Pushed picker view ("Available Faces") from My Faces library.
  Widget _buildPushedTemplates(
    BuildContext context,
    NativeFaceController controller,
    AppleWatchFinish finish,
  ) {
    final s = Strings.of(context);
    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(title: s.nativeFaceAvailable),
      child: SafeArea(
        child: Column(
          children: [
            _buildSearchField(s),
            _buildStatusBanner(controller),
            Expanded(
              child: FutureBuilder<List<NativeGallerySection>>(
                future: _profiles,
                builder: (context, snapshot) {
                  if (snapshot.hasError) {
                    return Center(
                      child: Text(s.nativeFaceConfigurationUnavailable),
                    );
                  }
                  if (!snapshot.hasData) {
                    return const Center(child: CupertinoActivityIndicator());
                  }
                  final query = _search.text.trim().toLowerCase();
                  final faces = snapshot.data!
                      .where(
                        (v) =>
                            v
                                .title(s.localeName)
                                .toLowerCase()
                                .contains(query) ||
                            v.variants.any(
                              (f) => f.template
                                  .title(s.localeName)
                                  .toLowerCase()
                                  .contains(query),
                            ),
                      )
                      .toList();
                  if (faces.isEmpty && query.isNotEmpty) {
                    return Center(
                      child: Padding(
                        padding: const EdgeInsets.all(24),
                        child: Text(
                          s.noMatchingWatchFaces,
                          style: const TextStyle(
                            color: IosColors.secondaryLabel,
                            fontSize: 15,
                          ),
                          textAlign: TextAlign.center,
                        ),
                      ),
                    );
                  }
                  final showStudioHeader = query.isEmpty;
                  final leadingCount = showStudioHeader ? 1 : 0;
                  return ListView.builder(
                    itemCount:
                        leadingCount +
                        faces.length +
                        (widget.localDesigns == null ? 0 : 1),
                    itemBuilder: (_, index) {
                      if (showStudioHeader && index == 0) {
                        return IosListSection(
                          margin: const EdgeInsets.fromLTRB(16, 6, 16, 10),
                          children: [
                            IosListTile(
                              icon: CupertinoIcons.wand_stars,
                              iconBackgroundColor: IosColors.systemIndigo,
                              title: s.customFaceStudioTitle,
                              subtitle: s.customFaceStudioSubtitle,
                              onTap: _openStudio,
                            ),
                          ],
                        );
                      }
                      final faceIndex = index - leadingCount;
                      if (faceIndex == faces.length) {
                        return IosListSection(
                          children: [
                            IosListTile(
                              title: s.nativeFaceLocalLibrary,
                              onTap: widget.localDesigns,
                            ),
                          ],
                        );
                      }
                      return _buildSectionTile(
                        context,
                        faces[faceIndex],
                        controller,
                        finish,
                        faceIndex > 0,
                      );
                    },
                  );
                },
              ),
            ),
          ],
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
    final cardHeight = NativeGalleryCard.previewHeight(width) + 10 + labelHeight;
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
