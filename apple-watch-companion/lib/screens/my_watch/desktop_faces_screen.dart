import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../controllers/native_face_controller.dart';
import '../../l10n/strings.dart';
import '../../providers/watch_provider.dart';
import '../../services/native_face_gallery.dart';
import '../../theme/companion_spacing.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_filled_button.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_nav_bar.dart';
import '../../widgets/liquid_glass/liquid_glass_tab_bar.dart';
import '../face_gallery/native_face_creation_screen.dart';
import '../face_gallery/native_face_presentation.dart';
import '../face_gallery/native_face_preview.dart';

class DesktopFacesScreen extends StatefulWidget {
  const DesktopFacesScreen({super.key});

  @override
  State<DesktopFacesScreen> createState() => _DesktopFacesState();
}

class _DesktopFacesState extends State<DesktopFacesScreen> {
  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!mounted) return;
      final c = context.read<WatchProvider>().nativeFaces;
      if (c.collection.connected && !c.busy) c.refresh();
    });
  }

  void _subscribeFaceProfilesLoaded(BuildContext context) {
    try {
      context.select<WatchProvider, bool>((p) => p.faceProfilesLoaded);
    } on ProviderNotFoundException {
      // Optional in isolated widget trees without WatchProvider.
    }
  }

  @override
  Widget build(BuildContext context) {
    _subscribeFaceProfilesLoaded(context);
    final c = context.read<WatchProvider>().nativeFaces;
    final strings = Strings.of(context);
    final bottomClearance = LiquidGlassChromeScope.bottomClearanceOf(context);
    return ListenableBuilder(
      listenable: c,
      builder: (context, _) {
        final list = c.collection;
        final pair = list.pair;
        final epoch = list.epoch;
        final ids = list.displayOrder;
        final enabled = list.connected && epoch != null && !c.busy;
        final status = !list.connected
            ? strings.desktopFacesConnectToLoad
            : c.busy
            ? nativeFaceStatus(
                NativeFaceResult.waiting,
                refresh: c.lastOperationWasRefresh && !c.isSelecting,
              )
            : [
                NativeFaceResult.unknown,
                NativeFaceResult.rejected,
                NativeFaceResult.conflict,
                NativeFaceResult.connectionChanged,
              ].contains(c.result)
            ? nativeFaceStatus(c.result, refresh: c.lastOperationWasRefresh)
            : !list.complete
            ? strings.desktopFacesRefreshForComplete
            : ids.isEmpty
            ? strings.desktopFacesNoneReported
            : strings.desktopFacesTapToSelect;
        final faceTiles = <Widget>[
          if (ids.isEmpty)
            IosListTile(
              title: strings.desktopFacesRefresh,
              showChevron: false,
              enabled: enabled,
              onTap: enabled
                  ? () async {
                      await c.refresh();
                    }
                  : null,
            ),
          for (final (index, id) in ids.indexed)
            if (list.face(id) case final face?)
              IosListTile(
                leading: Text(
                  '${index + 1}',
                  style: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 15,
                  ),
                ),
                title: nativeFaceTitle(face),
                subtitle: id == list.selected ? strings.currentFaceBadge : null,
                showChevron: false,
                trailing: id == list.selected
                    ? const Icon(
                        CupertinoIcons.check_mark,
                        color: IosColors.systemGreen,
                        size: 18,
                      )
                    : null,
                enabled:
                    id == list.selected ||
                    (enabled && c.canSelect && list.ordered.contains(id)),
                onTap:
                    enabled &&
                        c.canSelect &&
                        id != list.selected &&
                        list.ordered.contains(id)
                    ? () async {
                        await c.select(id);
                      }
                    : null,
              ),
        ];
        return CupertinoPageScaffold(
          backgroundColor: IosColors.systemBackground,
          navigationBar: iosNavigationBar(
            title: strings.myFaces,
            trailing: c.busy
                ? const CupertinoActivityIndicator()
                : CupertinoButton(
                    padding: EdgeInsets.zero,
                    minimumSize: const Size.square(44),
                    onPressed: enabled ? () => c.refresh() : null,
                    child: Icon(
                      CupertinoIcons.refresh,
                      color: enabled
                          ? IosColors.systemOrange
                          : IosColors.systemGray2,
                    ),
                  ),
          ),
          child: ListView(
            padding: EdgeInsets.only(
              top:
                  MediaQuery.paddingOf(context).top +
                  CompanionSpacing.navBarTopOffset,
              bottom: bottomClearance,
            ),
            children: [
              Padding(
                padding: const EdgeInsets.all(16),
                child: Center(
                  child: IosFilledButton(
                    onPressed:
                        enabled && c.canMutate && ids.isNotEmpty && pair != null
                        ? () => Navigator.of(context).push(
                            CupertinoPageRoute<void>(
                              builder: (_) =>
                                  _DesktopGallery(pair: pair, epoch: epoch),
                            ),
                          )
                        : null,
                    child: Text(strings.nativeFaceAdd),
                  ),
                ),
              ),
              if (faceTiles.isNotEmpty)
                IosListSection(header: status, children: faceTiles)
              else
                Padding(
                  padding: const EdgeInsets.symmetric(
                    horizontal: 36,
                    vertical: 8,
                  ),
                  child: Text(
                    status,
                    style: const TextStyle(
                      color: IosColors.secondaryLabel,
                      fontSize: 15,
                    ),
                  ),
                ),
            ],
          ),
        );
      },
    );
  }
}

class _DesktopGallery extends StatefulWidget {
  final String pair, epoch;
  const _DesktopGallery({required this.pair, required this.epoch});

  @override
  State<_DesktopGallery> createState() => _DesktopGalleryState();
}

class _DesktopGalleryState extends State<_DesktopGallery> {
  List<NativeFaceTemplate>? _templates;
  bool _loadFailed = false;
  int _loadToken = 0;
  String query = '';

  @override
  void initState() {
    super.initState();
    _loadTemplates();
  }

  Future<void> _loadTemplates() async {
    final token = ++_loadToken;
    if (_loadFailed) {
      setState(() {
        _loadFailed = false;
      });
    }
    try {
      final loaded = await NativeFaceGallery.load();
      if (!mounted || token != _loadToken) return;
      setState(() {
        _templates = loaded;
        _loadFailed = false;
      });
    } catch (_) {
      if (!mounted || token != _loadToken) return;
      setState(() {
        _loadFailed = true;
      });
    }
  }

  Future<void> open(NativeFaceTemplate template) async {
    final added = await Navigator.of(context).push<bool>(
      CupertinoPageRoute<bool>(
        builder: (_) => NativeFaceCreationScreen(
          template: template,
          pair: widget.pair,
          epoch: widget.epoch,
          returnAfterAdd: true,
        ),
      ),
    );
    if (mounted && added == true) Navigator.of(context).pop();
  }

  @override
  Widget build(BuildContext context) {
    final strings = Strings.of(context);
    final locale = strings.localeName;
    final bottomClearance = LiquidGlassChromeScope.bottomClearanceOf(context);
    final Widget galleryContent;
    if (_loadFailed) {
      galleryContent = Center(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            Text(
              strings.desktopFacesTemplatesLoadError,
              style: const TextStyle(
                color: IosColors.secondaryLabel,
                fontSize: 15,
              ),
            ),
            const SizedBox(height: 12),
            CupertinoButton(
              onPressed: _loadTemplates,
              child: Text(strings.nativeFaceRetry),
            ),
          ],
        ),
      );
    } else if (_templates == null) {
      galleryContent = const Center(child: CupertinoActivityIndicator());
    } else {
      final items =
          _templates!
              .where(
                (t) =>
                    !t.requiresPhotos &&
                    t.title(locale).toLowerCase().contains(query),
              )
              .toList()
            ..sort((a, b) => a.title(locale).compareTo(b.title(locale)));
      if (items.isEmpty) {
        galleryContent = Center(
          child: Text(
            strings.noMatchingWatchFaces,
            style: const TextStyle(
              color: IosColors.secondaryLabel,
              fontSize: 15,
            ),
          ),
        );
      } else {
        galleryContent = GridView.builder(
          padding: EdgeInsets.fromLTRB(16, 16, 16, 16 + bottomClearance),
          gridDelegate: const SliverGridDelegateWithMaxCrossAxisExtent(
            maxCrossAxisExtent: 195,
            mainAxisExtent: 206,
            crossAxisSpacing: 10,
            mainAxisSpacing: 10,
          ),
          itemCount: items.length,
          itemBuilder: (_, i) => CupertinoButton(
            padding: EdgeInsets.zero,
            onPressed: () => open(items[i]),
            child: Column(
              children: [
                Expanded(
                  child: Center(
                    child: FittedBox(
                      child: NativeFacePreview(template: items[i], width: 116),
                    ),
                  ),
                ),
                Text(
                  items[i].title(locale),
                  textAlign: TextAlign.center,
                  maxLines: 2,
                  overflow: TextOverflow.ellipsis,
                  style: const TextStyle(color: IosColors.label),
                ),
              ],
            ),
          ),
        );
      }
    }
    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(title: strings.nativeFaceAdd),
      child: Column(
        children: [
          SizedBox(
            height:
                MediaQuery.paddingOf(context).top +
                CompanionSpacing.navBarHeight,
          ),
          Padding(
            padding: const EdgeInsets.only(top: 16, left: 16, right: 16),
            child: Text(
              strings.desktopFacesAddMakesCurrent,
              textAlign: TextAlign.center,
              style: const TextStyle(
                color: IosColors.secondaryLabel,
                fontSize: 14,
              ),
            ),
          ),
          Padding(
            padding: const EdgeInsets.all(16),
            child: CupertinoSearchTextField(
              onChanged: (v) => setState(() => query = v.trim().toLowerCase()),
            ),
          ),
          Expanded(child: galleryContent),
        ],
      ),
    );
  }
}
