import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../controllers/native_face_controller.dart';
import '../../services/native_face_gallery.dart';
import '../face_gallery/native_face_creation_screen.dart';
import '../face_gallery/native_face_preview.dart';
import '../../l10n/strings.dart';
import '../../providers/watch_provider.dart';
import '../face_gallery/native_face_presentation.dart';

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

  @override
  Widget build(BuildContext context) {
    final c = context.read<WatchProvider>().nativeFaces;
    final strings = Strings.of(context);
    return ListenableBuilder(
      listenable: c,
      builder: (context, _) {
        final list = c.collection;
        final ids = list.displayOrder;
        final enabled = list.connected && list.epoch != null && !c.busy;
        final status = !list.connected
            ? 'Connect your watch to load its faces.'
            : c.busy
            ? (c.isSelecting
                  ? 'Waiting for the watch to confirm…'
                  : 'Reading faces from your watch…')
            : [
                NativeFaceResult.unknown,
                NativeFaceResult.rejected,
                NativeFaceResult.conflict,
                NativeFaceResult.connectionChanged,
              ].contains(c.result)
            ? 'The watch did not confirm the request. Refresh to check the current face.'
            : !list.complete
            ? 'Refresh to load the complete collection.'
            : ids.isEmpty
            ? 'No installed faces were reported.'
            : 'Tap a face to make it current. The checkmark follows the watch.';
        return CupertinoPageScaffold(
          navigationBar: CupertinoNavigationBar(
            middle: Text(strings.myFaces),
            trailing: c.busy
                ? const CupertinoActivityIndicator()
                : CupertinoButton(
                    padding: EdgeInsets.zero,
                    onPressed: enabled ? () => c.refresh() : null,
                    child: const Icon(CupertinoIcons.refresh),
                  ),
          ),
          child: SafeArea(
            child: ListView(
              children: [
                Padding(
                  padding: const EdgeInsets.all(16),
                  child: Center(
                    child: CupertinoButton.filled(
                      onPressed: enabled && c.canMutate && ids.isNotEmpty
                          ? () => Navigator.of(context).push(
                              CupertinoPageRoute<void>(
                                builder: (_) => _DesktopGallery(
                                  pair: list.pair!,
                                  epoch: list.epoch!,
                                ),
                              ),
                            )
                          : null,
                      child: const Text('Add Face'),
                    ),
                  ),
                ),
                CupertinoListSection.insetGrouped(
                  header: Text(status, style: const TextStyle(fontSize: 14)),
                  children: [
                    if (ids.isEmpty)
                      CupertinoListTile(
                        title: const Text('Refresh faces'),
                        onTap: enabled
                            ? () async {
                                await c.refresh();
                              }
                            : null,
                      ),
                    for (final (index, id) in ids.indexed)
                      if (list.face(id) case final face?)
                        CupertinoListTile(
                          leading: Text('${index + 1}'),
                          title: Text(nativeFaceTitle(face)),
                          subtitle: id == list.selected
                              ? const Text('Current face')
                              : null,
                          trailing: id == list.selected
                              ? const Icon(
                                  CupertinoIcons.check_mark,
                                  color: CupertinoColors.activeGreen,
                                )
                              : null,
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
                  ],
                ),
              ],
            ),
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
  final templates = NativeFaceGallery.load();
  String query = '';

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
    final locale = Strings.of(context).localeName;
    return CupertinoPageScaffold(
      navigationBar: const CupertinoNavigationBar(middle: Text('Add Face')),
      child: SafeArea(
        child: Column(
          children: [
            const Padding(
              padding: EdgeInsets.only(top: 16),
              child: Text('Adding a face makes it current on your watch.'),
            ),
            Padding(
              padding: const EdgeInsets.all(16),
              child: CupertinoSearchTextField(
                onChanged: (v) =>
                    setState(() => query = v.trim().toLowerCase()),
              ),
            ),
            Expanded(
              child: FutureBuilder<List<NativeFaceTemplate>>(
                future: templates,
                builder: (context, snapshot) {
                  if (snapshot.hasError)
                    return const Center(
                      child: Text('Unable to load face templates.'),
                    );
                  if (!snapshot.hasData)
                    return const Center(child: CupertinoActivityIndicator());
                  final items =
                      snapshot.data!
                          .where(
                            (t) =>
                                !t.requiresPhotos &&
                                t.title(locale).toLowerCase().contains(query),
                          )
                          .toList()
                        ..sort(
                          (a, b) => a.title(locale).compareTo(b.title(locale)),
                        );
                  if (items.isEmpty)
                    return const Center(child: Text('No matching faces'));
                  return GridView.builder(
                    padding: const EdgeInsets.all(16),
                    gridDelegate:
                        const SliverGridDelegateWithMaxCrossAxisExtent(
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
                                child: NativeFacePreview(
                                  template: items[i],
                                  width: 116,
                                ),
                              ),
                            ),
                          ),
                          Text(
                            items[i].title(locale),
                            textAlign: TextAlign.center,
                            maxLines: 2,
                            overflow: TextOverflow.ellipsis,
                          ),
                        ],
                      ),
                    ),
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
