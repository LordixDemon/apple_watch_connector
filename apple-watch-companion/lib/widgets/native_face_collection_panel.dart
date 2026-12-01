import 'package:flutter/cupertino.dart';
import '../controllers/native_face_controller.dart';
import '../l10n/strings.dart';
import '../models/native_face_collection.dart';
import '../screens/face_gallery/native_face_preview.dart';
import '../services/native_face_options.dart';
import '../theme/ios_colors.dart';
import 'apple_watch_case_frame.dart';
import 'ios_list_section.dart';
import 'ios_list_tile.dart';
import 'native_face_status.dart';

/// Authentic iOS Watch.app "My Faces" horizontal carousel.
/// Uses the same operation owner as the gallery and editors.
class NativeFaceCollectionPanel extends StatelessWidget {
  final NativeFaceController controller;
  final VoidCallback? manage;
  final void Function(NativeWatchFace)? openFace;
  final String Function(NativeWatchFace)? faceTitle;
  final String? productType;

  const NativeFaceCollectionPanel({
    super.key,
    required this.controller,
    this.manage,
    this.openFace,
    this.faceTitle,
    this.productType,
  });

  @override
  Widget build(BuildContext context) => AnimatedBuilder(
    animation: controller,
    builder: (context, _) {
      final collection = controller.collection;
      final status = nativeFaceStatus(
        controller.result,
        refresh: controller.lastOperationWasRefresh,
      );
      final finish = AppleWatchFinish.forProductType(productType);
      return Padding(
        padding: const EdgeInsets.only(top: 18, bottom: 10),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Padding(
              padding: const EdgeInsets.symmetric(horizontal: 16),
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
            if (!collection.known)
              IosListSection(
                children: [
                  IosListTile(title: Strings.current.collectionNotReceivedYet),
                ],
              ),
            if (collection.known && !collection.complete)
              IosListSection(
                children: [
                  IosListTile(title: Strings.current.partialCollectionReceived),
                ],
              ),
            if (collection.complete && collection.ordered.isEmpty)
              IosListSection(
                children: [
                  IosListTile(title: Strings.current.collectionIsEmpty),
                ],
              ),
            if (collection.displayOrder.isNotEmpty) ...[
              const SizedBox(height: 10),
              LayoutBuilder(
                builder: (context, constraints) {
                  final cardWidth = ((constraints.maxWidth - 32) / 2.65).clamp(
                    112.0,
                    140.0,
                  );
                  // Reserve 8px horizontal margin for the selected green ring
                  // so Titanium Ultra bezels + Digital Crown + Action Button fit.
                  final screenWidth =
                      AppleWatchCaseFrame.screenWidthForOuterWidth(
                        cardWidth - 8,
                      );
                  final style = CupertinoTheme.of(context).textTheme.textStyle
                      .copyWith(
                        fontSize: 13,
                        fontWeight: FontWeight.w500,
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
                  final caseVisualHeight = AppleWatchCaseFrame.outerHeightFor(
                    screenWidth,
                    selected: true,
                  );
                  return SizedBox(
                    height: caseVisualHeight + 10 + labelHeight,
                    child: ListView.separated(
                      key: const ValueKey('native-my-faces-carousel'),
                      padding: const EdgeInsets.symmetric(horizontal: 16),
                      scrollDirection: Axis.horizontal,
                      itemCount: collection.displayOrder.length,
                      separatorBuilder: (_, _) => const SizedBox(width: 16),
                      itemBuilder: (context, index) {
                        final id = collection.displayOrder[index];
                        final face = collection.face(id);
                        final selected = id == collection.selected;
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
                          child: CupertinoButton(
                            padding: EdgeInsets.zero,
                            onPressed: face != null && openFace != null
                                ? () => openFace!(face)
                                : null,
                            child: RepaintBoundary(
                              child: SizedBox(
                                width: cardWidth,
                                child: Column(
                                  mainAxisAlignment: MainAxisAlignment.start,
                                  children: [
                                    SizedBox(
                                      height: caseVisualHeight,
                                      child: Center(
                                        child: AppleWatchCaseFrame(
                                          screenWidth: screenWidth,
                                          finish: finish,
                                          selected: selected,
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
                                                      face!.configuration,
                                                  fallbackToDefault: false,
                                                ),
                                        ),
                                      ),
                                    ),
                                    const SizedBox(height: 8),
                                    ExcludeSemantics(
                                      child: Text(
                                        titles[index],
                                        textAlign: TextAlign.center,
                                        maxLines: 2,
                                        overflow: TextOverflow.ellipsis,
                                        style: style.copyWith(
                                          color: selected
                                              ? IosColors.label
                                              : IosColors.secondaryLabel,
                                        ),
                                      ),
                                    ),
                                  ],
                                ),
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
}
