import 'package:flutter/cupertino.dart';
import '../controllers/native_face_controller.dart';
import '../l10n/strings.dart';
import '../models/native_face_collection.dart';
import '../screens/face_gallery/native_face_preview.dart';
import '../services/native_face_options.dart';
import '../theme/companion_spacing.dart';
import '../theme/ios_colors.dart';
import 'ios_list_section.dart';
import 'ios_list_tile.dart';
import 'native_face_status.dart';
import 'watch_face_border_frame.dart';

/// Authentic iOS Watch.app "My Faces" horizontal carousel.
/// Uses the same operation owner as the gallery and editors.
class NativeFaceCollectionPanel extends StatelessWidget {
  final NativeFaceController controller;
  final NativeFaceCollection? cachedCollection;
  final VoidCallback? manage;
  final void Function(NativeWatchFace)? openFace;
  final String Function(NativeWatchFace)? faceTitle;
  final String? productType;
  final String? monogramText;

  const NativeFaceCollectionPanel({
    super.key,
    required this.controller,
    this.cachedCollection,
    this.manage,
    this.openFace,
    this.faceTitle,
    this.productType,
    this.monogramText,
  });

  @override
  Widget build(BuildContext context) => AnimatedBuilder(
    animation: controller,
    builder: (context, _) {
      final live = controller.collection;
      final usingCache =
          live.displayOrder.isEmpty &&
          cachedCollection != null &&
          cachedCollection!.displayOrder.isNotEmpty;
      final collection = usingCache ? cachedCollection! : live;
      final status = nativeFaceStatus(
        controller.result,
        refresh: controller.lastOperationWasRefresh,
      );
      return Padding(
        padding: const EdgeInsets.only(top: 18, bottom: 10),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Padding(
              padding: const EdgeInsets.symmetric(
                horizontal: CompanionSpacing.pageInset,
              ),
              child: LayoutBuilder(
                builder: (context, constraints) {
                  const headingStyle = TextStyle(
                    fontSize: 21,
                    fontWeight: FontWeight.w700,
                    letterSpacing: -0.4,
                    color: IosColors.label,
                  );
                  final heading = Semantics(
                    header: true,
                    label: collection.complete
                        ? Strings.current.myFacesCount(
                            collection.ordered.length,
                          )
                        : Strings.current.myFaces,
                    child: ExcludeSemantics(
                      child: Text(Strings.current.myFaces, style: headingStyle),
                    ),
                  );
                  if (manage == null) return heading;
                  final edit = CupertinoButton(
                    padding: const EdgeInsets.symmetric(horizontal: 4),
                    minimumSize: const Size(44, 36),
                    onPressed: manage,
                    child: Text(
                      Strings.current.nativeFaceLibraryEdit,
                      style: const TextStyle(
                        color: IosColors.systemOrange,
                        fontSize: 17,
                        fontWeight: FontWeight.w400,
                        letterSpacing: -0.41,
                      ),
                    ),
                  );
                  double textWidth(String text, TextStyle style) {
                    final painter = TextPainter(
                      text: TextSpan(text: text, style: style),
                      textDirection: Directionality.of(context),
                      textScaler: MediaQuery.textScalerOf(context),
                    )..layout();
                    final width = painter.width;
                    painter.dispose();
                    return width;
                  }

                  final theme = CupertinoTheme.of(context).textTheme;
                  final fits =
                      textWidth(
                            Strings.current.myFaces,
                            DefaultTextStyle.of(
                              context,
                            ).style.merge(headingStyle),
                          ) +
                          textWidth(
                            Strings.current.nativeFaceLibraryEdit,
                            theme.actionTextStyle,
                          ) +
                          16 <=
                      constraints.maxWidth;
                  if (!fits) {
                    return Column(
                      crossAxisAlignment: CrossAxisAlignment.stretch,
                      children: [
                        heading,
                        Align(
                          alignment: AlignmentDirectional.centerEnd,
                          child: edit,
                        ),
                      ],
                    );
                  }
                  return Row(
                    children: [
                      Expanded(child: heading),
                      edit,
                    ],
                  );
                },
              ),
            ),
            if (!live.complete && !usingCache)
              IosListSection(
                children: [
                  IosListTile(
                    title: live.known
                        ? Strings.current.partialCollectionReceived
                        : Strings.current.collectionNotReceivedYet,
                    showChevron: false,
                  ),
                  if (live.connected)
                    IosListTile(
                      title: Strings.current.refreshFromWatch,
                      isAccentAction: true,
                      showChevron: false,
                      enabled: !controller.busy,
                      trailing: controller.busy
                          ? const CupertinoActivityIndicator(radius: 9)
                          : null,
                      onTap: controller.busy ? null : controller.refresh,
                    ),
                ],
              ),
            if (live.complete && live.ordered.isEmpty && !usingCache)
              IosListSection(
                children: [
                  IosListTile(title: Strings.current.collectionIsEmpty),
                ],
              ),
            if (collection.displayOrder.isNotEmpty) ...[
              const SizedBox(height: 12),
              LayoutBuilder(
                builder: (context, constraints) {
                  // Measured iOS 26.2 My Faces geometry (`47_my_watch_multi_faces.png`):
                  // 20pt side inset, 15pt gap, ~132.7×158pt outer FaceBorder frame.
                  final cardWidth =
                      ((constraints.maxWidth -
                                  CompanionSpacing.pageInset * 2) /
                              2.7)
                          .clamp(112.0, 134.0);
                  final screenWidth = WatchFaceBorderFrame.innerWidthFor(
                    cardWidth,
                  );
                  final style = CupertinoTheme.of(context).textTheme.textStyle
                      .copyWith(
                        fontSize: 13.5,
                        fontWeight: FontWeight.w400,
                        letterSpacing: -0.1,
                        color: IosColors.label,
                      );
                  final s = Strings.of(context);
                  final titles = [
                    for (final (index, id) in collection.displayOrder.indexed)
                      faceTitle != null && collection.face(id) != null
                          ? faceTitle!(collection.face(id)!)
                          : s.face((index + 1).toString()),
                  ];
                  var labelHeight = 0.0;
                  for (final title in titles.toSet()) {
                    final text = TextPainter(
                      text: TextSpan(text: title, style: style),
                      textDirection: Directionality.of(context),
                      textScaler: MediaQuery.textScalerOf(context),
                      maxLines: 2,
                    )..layout(maxWidth: cardWidth);
                    if (text.height > labelHeight) labelHeight = text.height;
                    text.dispose();
                  }
                  final frameVisualHeight = WatchFaceBorderFrame.outerHeightFor(
                    cardWidth,
                  );
                  final showQuickSelect =
                      !usingCache &&
                      live.complete &&
                      collection.displayOrder.length > 1;
                  const quickSelectHeight = 32.0;
                  final activeSelected = usingCache
                      ? collection.selected
                      : controller.activeSelectedId;
                  final catalog = collection.cachedComplicationCatalog;
                  return SizedBox(
                    height:
                        frameVisualHeight +
                        10 +
                        labelHeight +
                        (showQuickSelect ? quickSelectHeight + 6 : 0),
                    child: ListView.separated(
                      key: const ValueKey('native-my-faces-carousel'),
                      padding: const EdgeInsets.symmetric(
                        horizontal: CompanionSpacing.pageInset,
                      ),
                      scrollDirection: Axis.horizontal,
                      cacheExtent: 260,
                      itemCount: collection.displayOrder.length,
                      separatorBuilder: (_, _) => const SizedBox(width: 15),
                      itemBuilder: (context, index) {
                        final id = collection.displayOrder[index];
                        final face = collection.face(id);
                        final selected = id == activeSelected;
                        final template = face == null
                            ? null
                            : NativeFaceOptions.profile(face);
                        return Semantics(
                          key: ValueKey(id),
                          label: titles[index],
                          selected: selected,
                          hint: selected
                              ? Strings.current.selectedOnWatch
                              : null,
                          child: RepaintBoundary(
                            child: SizedBox(
                              width: cardWidth,
                              child: Column(
                                mainAxisAlignment: MainAxisAlignment.start,
                                children: [
                                  CupertinoButton(
                                    padding: EdgeInsets.zero,
                                    onPressed:
                                        !usingCache &&
                                            face != null &&
                                            openFace != null
                                        ? () => openFace!(face)
                                        : null,
                                    child: Column(
                                      mainAxisSize: MainAxisSize.min,
                                      children: [
                                        WatchFaceBorderFrame(
                                          outerWidth: cardWidth,
                                          child: template == null
                                              ? const ColoredBox(
                                                  color: CupertinoColors.black,
                                                  child: Center(
                                                    child: Icon(
                                                      CupertinoIcons.clock,
                                                      color: IosColors
                                                          .secondaryLabel,
                                                    ),
                                                  ),
                                                )
                                              : NativeFacePreview(
                                                  template: template,
                                                  width: screenWidth,
                                                  configuration:
                                                      face!.cachedConfiguration,
                                                  configurationKey: face
                                                      .cachedConfigurationKey,
                                                  fallbackToDefault: false,
                                                  clipRounded: false,
                                                  monogramText: monogramText,
                                                  complicationCatalog: catalog,
                                                ),
                                        ),
                                        const SizedBox(height: 8),
                                        ExcludeSemantics(
                                          child: Text(
                                            titles[index],
                                            textAlign: TextAlign.center,
                                            maxLines: 2,
                                            overflow: TextOverflow.ellipsis,
                                            style: style,
                                          ),
                                        ),
                                      ],
                                    ),
                                  ),
                                  if (showQuickSelect && face != null) ...[
                                    const SizedBox(height: 6),
                                    _buildQuickSelectFooter(
                                      id: id,
                                      selected: selected,
                                      width: cardWidth,
                                      height: quickSelectHeight,
                                    ),
                                  ],
                                ],
                              ),
                            ),
                          ),
                        );
                      },
                    ),
                  );
                },
              ),
            ],
            if (controller.busy)
              const Padding(
                padding: EdgeInsets.only(left: 16, top: 8),
                child: CupertinoActivityIndicator(),
              ),
            if (status.isNotEmpty)
              Padding(
                padding: const EdgeInsets.fromLTRB(16, 6, 16, 0),
                child: Text(
                  status,
                  style: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 13,
                  ),
                ),
              ),
          ],
        ),
      );
    },
  );

  Widget _buildQuickSelectFooter({
    required String id,
    required bool selected,
    required double width,
    required double height,
  }) {
    return SizedBox(
      height: height,
      width: width,
      child: selected
          ? const Center(
              child: Icon(
                CupertinoIcons.checkmark_circle_fill,
                size: 18,
                color: IosColors.systemGreen,
              ),
            )
          : CupertinoButton(
              padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 4),
              minimumSize: const Size(44, 28),
              color: IosColors.systemOrange.withValues(alpha: 0.16),
              borderRadius: BorderRadius.circular(14),
              onPressed: controller.canSelect
                  ? () => controller.select(id)
                  : null,
              child: Text(
                Strings.current.nativeFaceSetActive,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: const TextStyle(
                  color: IosColors.systemOrange,
                  fontSize: 11,
                  fontWeight: FontWeight.w600,
                ),
              ),
            ),
    );
  }
}
