import 'package:flutter/cupertino.dart';
import 'package:flutter/foundation.dart';
import 'package:flutter/semantics.dart';
import '../../controllers/native_face_controller.dart';
import '../../l10n/strings.dart';
import '../../models/native_face_collection.dart';
import '../../services/native_face_options.dart';
import '../../theme/companion_spacing.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_nav_bar.dart';
import '../../widgets/liquid_glass/liquid_glass_surface.dart';
import '../../widgets/native_face_status.dart';
import '../../widgets/watch_face_border_frame.dart';
import 'native_face_preview.dart';

/// iOS 26.2 "My Faces (N)" modal sheet (`48_my_faces_edit_multi.png`):
/// `#1C1C1E` sheet surface, top-right solid orange circular `✓` button, red `⊖`
/// delete triggers, "Current Watch Face" subtitle, and `≡` reorder handles.
class NativeFaceLibraryScreen extends StatefulWidget {
  final NativeFaceController controller;
  final String Function(NativeWatchFace) faceTitle;
  final void Function(NativeWatchFace) openFace;
  final String? monogramText;
  const NativeFaceLibraryScreen({
    super.key,
    required this.controller,
    required this.faceTitle,
    required this.openFace,
    this.monogramText,
  });

  @override
  State<NativeFaceLibraryScreen> createState() =>
      _NativeFaceLibraryScreenState();
}

class _NativeFaceLibraryScreenState extends State<NativeFaceLibraryScreen> {
  List<String>? _pendingOrder;
  String? _pendingPair;
  String? _pendingEpoch;
  NativeFaceCollection? _dragBaseline;

  Future<void> _reorder(int from, int to) async {
    final controller = widget.controller;
    final collection = controller.collection;
    if (!controller.canMutate || _pendingOrder != null) return;
    final baseline = _dragBaseline;
    _dragBaseline = null;
    if (baseline == null ||
        baseline.pair != collection.pair ||
        baseline.epoch != collection.epoch ||
        !listEquals(baseline.ordered, collection.ordered)) {
      return;
    }
    final order = [...collection.ordered];
    if (from < 0 || from >= order.length || to < 0 || to >= order.length) {
      return;
    }
    if (from == to) return;
    final id = order.removeAt(from);
    order.insert(to, id);
    setState(() {
      _pendingOrder = order;
      _pendingPair = collection.pair;
      _pendingEpoch = collection.epoch;
    });
    try {
      await controller.reorder(order);
    } finally {
      if (mounted) setState(() => _pendingOrder = null);
    }
  }

  Future<void> _delete(String id) async {
    final controller = widget.controller;
    final original = controller.collection;
    final face = original.face(id);
    if (!controller.canMutate || face == null || original.ordered.length < 2) {
      return;
    }
    final s = Strings.of(context);
    final accepted = await showCupertinoDialog<bool>(
      context: context,
      builder: (context) => CupertinoAlertDialog(
        title: Text(s.nativeFaceDeleteQuestion),
        content: Text(s.nativeFaceDeleteDetail),
        actions: [
          CupertinoDialogAction(
            onPressed: () => Navigator.pop(context, false),
            child: Text(s.cancel),
          ),
          CupertinoDialogAction(
            isDestructiveAction: true,
            onPressed: () => Navigator.pop(context, true),
            child: Text(s.nativeFaceDelete),
          ),
        ],
      ),
    );
    if (!mounted || accepted != true) return;
    final current = controller.collection;
    if (!controller.canMutate ||
        current.pair != original.pair ||
        current.epoch != original.epoch ||
        current.face(id) == null ||
        current.ordered.length < 2) {
      return;
    }
    await controller.remove(id);
  }

  @override
  Widget build(BuildContext context) {
    return ListenableBuilder(
      listenable: widget.controller,
      builder: (context, _) {
        final s = Strings.of(context);
        final controller = widget.controller;
        final collection = controller.collection;
        final pending = _pendingOrder;
        final order =
            pending != null &&
                collection.pair == _pendingPair &&
                collection.epoch == _pendingEpoch &&
                pending.toSet().containsAll(collection.displayOrder) &&
                pending.length == collection.displayOrder.length
            ? pending
            : collection.displayOrder;
        final canMutate = controller.canMutate && pending == null;
        final status = nativeFaceStatus(
          controller.result,
          refresh: controller.lastOperationWasRefresh,
        );
        final sheetTitle = order.isNotEmpty
            ? s.myFacesCount(order.length)
            : s.myFaces;
        return CupertinoPageScaffold(
          backgroundColor: IosColors.modalSheetBackground,
          navigationBar: iosNavigationBar(
            automaticallyImplyLeading: false,
            backgroundColor: IosColors.modalSheetBackground,
            title: sheetTitle,
            trailing: LiquidGlassConfirmButton(
              semanticLabel: s.nativeFaceLibraryDone,
              onPressed: () => Navigator.pop(context),
            ),
          ),
          child: SafeArea(
            child: CustomScrollView(
              slivers: [
                const SliverToBoxAdapter(child: SizedBox(height: 12)),
                if (!collection.known || !collection.complete)
                  SliverToBoxAdapter(
                    child: IosListSection(
                      backgroundColor: IosColors.elevatedBackground,
                      children: [
                        IosListTile(
                          title: collection.known
                              ? s.partialCollectionReceived
                              : s.collectionNotReceivedYet,
                          showChevron: false,
                        ),
                      ],
                    ),
                  ),
                SliverPadding(
                  padding: const EdgeInsets.symmetric(
                    horizontal: CompanionSpacing.pageInset,
                  ),
                  sliver: SliverReorderableList(
                    itemCount: order.length,
                    onReorderStart: (_) =>
                        _dragBaseline = canMutate ? collection : null,
                    onReorderItem: _reorder,
                    proxyDecorator: (child, _, animation) => AnimatedBuilder(
                      animation: animation,
                      builder: (context, child) => DecoratedBox(
                        decoration: BoxDecoration(
                          borderRadius: BorderRadius.circular(
                            CompanionSpacing.cardRadius,
                          ),
                          boxShadow: [
                            BoxShadow(
                              color: CupertinoColors.black.withValues(
                                alpha: 0.48,
                              ),
                              blurRadius: 18,
                              offset: const Offset(0, 8),
                            ),
                          ],
                        ),
                        child: child,
                      ),
                      child: child,
                    ),
                    itemBuilder: (context, index) {
                      final id = order[index];
                      final face = collection.face(id);
                      final title = face == null
                          ? s.face((index + 1).toString())
                          : widget.faceTitle(face);
                      final template = face == null
                          ? null
                          : NativeFaceOptions.profile(face);
                      final canDelete =
                          canMutate && face != null && order.length > 1;
                      final isFirst = index == 0;
                      final isLast = index == order.length - 1;
                      final radius = BorderRadius.vertical(
                        top: isFirst
                            ? const Radius.circular(CompanionSpacing.cardRadius)
                            : Radius.zero,
                        bottom: isLast
                            ? const Radius.circular(CompanionSpacing.cardRadius)
                            : Radius.zero,
                      );
                      return ClipRRect(
                        key: ValueKey(id),
                        borderRadius: radius,
                        child: Container(
                          decoration: BoxDecoration(
                            color: IosColors.elevatedBackground,
                            border: isLast
                                ? null
                                : const Border(
                                    bottom: BorderSide(
                                      color: IosColors.separator,
                                      width: 0.5,
                                    ),
                                  ),
                          ),
                          child: Row(
                            children: [
                              CupertinoButton(
                                padding: const EdgeInsets.only(
                                  left: 14,
                                  right: 4,
                                ),
                                minimumSize: const Size(44, 44),
                                onPressed: canDelete ? () => _delete(id) : null,
                                child: Semantics(
                                  label: '${s.nativeFaceDelete}: $title',
                                  child: Icon(
                                    CupertinoIcons.minus_circle_fill,
                                    size: 22,
                                    color: canDelete
                                        ? IosColors.systemRed
                                        : IosColors.systemRed.withValues(
                                            alpha: 0.3,
                                          ),
                                  ),
                                ),
                              ),
                              Expanded(
                                child: IosListTile(
                                  title: title,
                                  showChevron: false,
                                  leading: WatchFaceBorderFrame(
                                    outerWidth: 62,
                                    child: template == null
                                        ? const ColoredBox(
                                            color: CupertinoColors.black,
                                            child: Center(
                                              child: Icon(
                                                CupertinoIcons.clock,
                                                size: 18,
                                                color: IosColors.secondaryLabel,
                                              ),
                                            ),
                                          )
                                        : NativeFacePreview(
                                            template: template,
                                            width: WatchFaceBorderFrame
                                                .innerWidthFor(62),
                                            configuration:
                                                face!.cachedConfiguration,
                                            configurationKey:
                                                face.cachedConfigurationKey,
                                            fallbackToDefault: false,
                                            clipRounded: false,
                                            monogramText: widget.monogramText,
                                            complicationCatalog: collection
                                                .cachedComplicationCatalog,
                                          ),
                                  ),
                                  subtitle: id == collection.selected
                                      ? s.currentFaceBadge
                                      : null,
                                  onTap: face != null && pending == null
                                      ? () => widget.openFace(face)
                                      : null,
                                ),
                              ),
                              ReorderableDragStartListener(
                                index: index,
                                enabled: canMutate,
                                child: Semantics(
                                  enabled: canMutate,
                                  label: s.nativeFaceLibraryReorder(title),
                                  customSemanticsActions: {
                                    if (canMutate && index > 0)
                                      CustomSemanticsAction(
                                        label: s.nativeFaceMoveEarlier,
                                      ): () {
                                        _dragBaseline = collection;
                                        _reorder(index, index - 1);
                                      },
                                    if (canMutate && index < order.length - 1)
                                      CustomSemanticsAction(
                                        label: s.nativeFaceMoveLater,
                                      ): () {
                                        _dragBaseline = collection;
                                        _reorder(index, index + 1);
                                      },
                                  },
                                  child: ExcludeSemantics(
                                    child: SizedBox(
                                      width: 44,
                                      height: 52,
                                      child: Icon(
                                        CupertinoIcons.line_horizontal_3,
                                        size: 20,
                                        color: canMutate
                                            ? IosColors.secondaryLabel
                                            : IosColors.systemGray2,
                                      ),
                                    ),
                                  ),
                                ),
                              ),
                            ],
                          ),
                        ),
                      );
                    },
                  ),
                ),
                if (status.isNotEmpty)
                  SliverToBoxAdapter(
                    child: Padding(
                      padding: const EdgeInsets.fromLTRB(24, 14, 24, 4),
                      child: Text(
                        status,
                        style: const TextStyle(
                          color: IosColors.secondaryLabel,
                          fontSize: 13,
                        ),
                      ),
                    ),
                  ),
                SliverToBoxAdapter(
                  child: Padding(
                    padding: const EdgeInsets.symmetric(vertical: 12),
                    child: CupertinoButton(
                      onPressed: collection.connected && !controller.busy
                          ? controller.refresh
                          : null,
                      child: controller.busy
                          ? const CupertinoActivityIndicator()
                          : Text(s.refreshFromWatch),
                    ),
                  ),
                ),
              ],
            ),
          ),
        );
      },
    );
  }
}
