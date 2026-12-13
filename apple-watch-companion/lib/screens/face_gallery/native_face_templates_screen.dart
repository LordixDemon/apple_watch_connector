import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../controllers/native_face_controller.dart';
import '../../l10n/strings.dart';
import '../../providers/watch_provider.dart';
import '../../services/native_face_gallery.dart';
import '../../services/native_gallery_collections.dart';
import '../../services/native_watch_face_import.dart';
import '../../services/watch_face_files.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/apple_watch_case_frame.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_nav_bar.dart';
import '../../widgets/liquid_glass/liquid_glass_tab_bar.dart';
import 'native_face_creation_screen.dart';
import 'native_face_import_screen.dart';
import 'native_face_photos_screen.dart';
import 'native_face_presentation.dart';
import 'native_face_template_sections.dart';
import 'studio/custom_face_studio_screen.dart';
import 'widgets/bento_face_gallery.dart';

export 'native_face_template_sections.dart' show NativeGallerySectionRow;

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
      final navigator = Navigator.of(context, rootNavigator: true);
      await navigator.push<bool>(
        CupertinoPageRoute(
          builder: (_) => NativeFaceImportScreen(
            package: package,
            controller: controller,
            pair: pair,
            epoch: epoch,
          ),
        ),
      );
      if (!mounted) return;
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
    final navigator = Navigator.of(context);
    if (template.requiresPhotos) {
      if (pair == null || epoch == null || !controller.canMutate) return;
      await navigator.push(
        CupertinoPageRoute(
          builder: (_) => NativeFacePhotosScreen(
            template: template,
            pair: pair,
            epoch: epoch,
          ),
        ),
      );
      if (!mounted) return;
      return;
    }
    await navigator.push(
      CupertinoPageRoute(
        builder: (_) => NativeFaceCreationScreen(
          template: template,
          pair: pair,
          epoch: epoch,
        ),
      ),
    );
    if (!mounted) return;
  }

  void _openVariant(NativeGalleryVariant variant) => _add(
    variant.template.requiresPhotos
        ? variant.template
        : variant.template.withConfiguration(
            variant.configurationJson,
            configuration: variant.configuration,
            configurationKey: variant.configurationKey,
            frozen: true,
          ),
  );

  void _openStudio() {
    Navigator.of(
      context,
      rootNavigator: true,
    ).push(CupertinoPageRoute(builder: (_) => const CustomFaceStudioScreen()));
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
                trailing: NativeFaceGalleryTrailingActions(
                  controller: controller,
                  openingImport: _openingImport,
                  onOpenStudio: _openStudio,
                  onImport: () => _importDirectly(controller),
                ),
              ),
              SliverToBoxAdapter(
                child: NativeFaceTemplatesSearchField(
                  controller: _search,
                  onChanged: (_) => setState(() {}),
                ),
              ),
              SliverToBoxAdapter(
                child: NativeFaceTemplatesStatusBanner(controller: controller),
              ),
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
                const SliverFillRemaining(
                  hasScrollBody: false,
                  child: NativeFaceEmptySearchState(),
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
                    child: NativeFaceGalleryFooterSection(
                      allSections: allSections,
                      controller: controller,
                      onSelectVariant: _openVariant,
                      onOpenStudio: _openStudio,
                      localDesigns: widget.localDesigns,
                    ),
                  ),
                ] else
                  SliverList(
                    delegate: SliverChildBuilderDelegate((context, index) {
                      return NativeFaceTemplatesSectionTile(
                        section: faces[index],
                        controller: controller,
                        finish: finish,
                        showTopDivider: index > 0,
                        onSelect: _openVariant,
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
            NativeFaceTemplatesSearchField(
              controller: _search,
              onChanged: (_) => setState(() {}),
            ),
            NativeFaceTemplatesStatusBanner(controller: controller),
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
                  final faces = _filterSections(
                    snapshot.data!,
                    query,
                    s.localeName,
                  );
                  if (faces.isEmpty && query.isNotEmpty) {
                    return const NativeFaceEmptySearchState();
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
                      return NativeFaceTemplatesSectionTile(
                        section: faces[faceIndex],
                        controller: controller,
                        finish: finish,
                        showTopDivider: faceIndex > 0,
                        onSelect: _openVariant,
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
