import 'package:flutter/cupertino.dart';
import '../../../l10n/strings.dart';
import '../../../models/custom_face_design.dart';
import '../../../theme/ios_colors.dart';
import 'studio_slides_strip.dart';

export 'studio_slides_strip.dart';

/// Trailing navigation bar buttons: rename, save draft, and export `.watchface`.
class StudioNavBarActions extends StatelessWidget {
  final bool exporting;
  final bool submitting;
  final VoidCallback onRename;
  final VoidCallback onSaveDraft;
  final VoidCallback onExport;

  const StudioNavBarActions({
    super.key,
    required this.exporting,
    required this.submitting,
    required this.onRename,
    required this.onSaveDraft,
    required this.onExport,
  });

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    return Row(
      mainAxisSize: MainAxisSize.min,
      children: [
        CupertinoButton(
          padding: const EdgeInsets.symmetric(horizontal: 6),
          minimumSize: const Size(32, 32),
          onPressed: onRename,
          child: const Icon(
            CupertinoIcons.pencil,
            size: 19,
            color: IosColors.systemOrange,
          ),
        ),
        Semantics(
          label: s.customFaceSaveDraft,
          button: true,
          child: CupertinoButton(
            padding: const EdgeInsets.symmetric(horizontal: 6),
            minimumSize: const Size(32, 32),
            onPressed: onSaveDraft,
            child: const Icon(
              CupertinoIcons.bookmark,
              size: 19,
              color: IosColors.systemOrange,
            ),
          ),
        ),
        Semantics(
          label: s.customFaceExportPackage,
          button: true,
          child: CupertinoButton(
            padding: const EdgeInsets.only(left: 6),
            minimumSize: const Size(32, 32),
            onPressed: exporting || submitting ? null : onExport,
            child: exporting
                ? const CupertinoActivityIndicator(radius: 9)
                : const Icon(
                    CupertinoIcons.share,
                    size: 19,
                    color: IosColors.systemOrange,
                  ),
          ),
        ),
      ],
    );
  }
}

/// Interactive Watch stage header: Undo/Redo toolbar, stage preview slot,
/// engine switcher chips, active feature badges, and multi-slide strip.
class StudioStageSection extends StatelessWidget {
  final CustomFaceDesign design;
  final bool canUndo;
  final bool canRedo;
  final bool brushMode;
  final VoidCallback onUndo;
  final VoidCallback onRedo;
  final VoidCallback onExitBrushMode;
  final ValueChanged<CustomFaceEngine> onSelectEngine;
  final ValueChanged<int> onSelectSlide;
  final VoidCallback onAddSlide;
  final VoidCallback onDeleteActiveSlide;
  final Widget Function(double screenWidth) previewBuilder;

  const StudioStageSection({
    super.key,
    required this.design,
    required this.canUndo,
    required this.canRedo,
    required this.brushMode,
    required this.onUndo,
    required this.onRedo,
    required this.onExitBrushMode,
    required this.onSelectEngine,
    required this.onSelectSlide,
    required this.onAddSlide,
    required this.onDeleteActiveSlide,
    required this.previewBuilder,
  });

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final isKaleido = design.engine == CustomFaceEngine.kaleidoscopeStudio;

    return LayoutBuilder(
      builder: (context, constraints) {
        final screenW = (constraints.maxWidth * 0.42).clamp(112.0, 158.0);
        return Container(
          padding: const EdgeInsets.fromLTRB(16, 8, 16, 8),
          decoration: const BoxDecoration(
            gradient: LinearGradient(
              begin: Alignment.topCenter,
              end: Alignment.bottomCenter,
              colors: [Color(0xFF14151A), IosColors.systemBackground],
            ),
          ),
          child: Column(
            children: [
              Row(
                children: [
                  StudioStageActionPill(
                    icon: CupertinoIcons.arrow_uturn_left,
                    label: s.customFaceUndo,
                    enabled: canUndo,
                    onTap: onUndo,
                  ),
                  const SizedBox(width: 6),
                  StudioStageActionPill(
                    icon: CupertinoIcons.arrow_uturn_right,
                    label: s.customFaceRedo,
                    enabled: canRedo,
                    onTap: onRedo,
                  ),
                  const Spacer(),
                  if (brushMode)
                    GestureDetector(
                      onTap: onExitBrushMode,
                      child: Container(
                        padding: const EdgeInsets.symmetric(
                          horizontal: 9,
                          vertical: 4,
                        ),
                        decoration: BoxDecoration(
                          color: IosColors.systemRed,
                          borderRadius: BorderRadius.circular(12),
                        ),
                        child: Text(
                          s.nativeFaceImportDone,
                          style: const TextStyle(
                            color: Color(0xFFFFFFFF),
                            fontSize: 11,
                            fontWeight: FontWeight.w700,
                          ),
                        ),
                      ),
                    ),
                ],
              ),
              const SizedBox(height: 6),
              previewBuilder(screenW),
              const SizedBox(height: 10),
              Wrap(
                alignment: WrapAlignment.center,
                crossAxisAlignment: WrapCrossAlignment.center,
                spacing: 8,
                runSpacing: 6,
                children: [
                  StudioEngineChip(
                    label: s.customFaceEnginePhotos3d,
                    icon: CupertinoIcons.layers_fill,
                    selected: !isKaleido,
                    onTap: () => onSelectEngine(CustomFaceEngine.photosStudio),
                  ),
                  StudioEngineChip(
                    label: s.customFaceEngineKaleidoscope,
                    icon: CupertinoIcons.sparkles,
                    selected: isKaleido,
                    onTap: () =>
                        onSelectEngine(CustomFaceEngine.kaleidoscopeStudio),
                  ),
                ],
              ),
              if (design.hasForegroundDepthLayer || design.hasMotionVideo)
                Padding(
                  padding: const EdgeInsets.only(top: 6),
                  child: Wrap(
                    alignment: WrapAlignment.center,
                    spacing: 6,
                    runSpacing: 4,
                    children: [
                      if (design.hasForegroundDepthLayer)
                        StudioStatusBadge(
                          icon: CupertinoIcons.cube_box_fill,
                          label: s.customFaceDepthBadge,
                          color: IosColors.systemOrange,
                        ),
                      if (design.hasMotionVideo)
                        StudioStatusBadge(
                          icon: CupertinoIcons.play_circle_fill,
                          label: s.customFaceMotionActive,
                          color: IosColors.systemGreen,
                        ),
                    ],
                  ),
                ),
              if (!isKaleido)
                StudioSlidesStrip(
                  totalSlides: design.totalSlideCount,
                  activeIndex: design.normalizedActiveSlideIndex,
                  onSelectSlide: onSelectSlide,
                  onAddSlide: onAddSlide,
                  onDeleteActiveSlide: onDeleteActiveSlide,
                ),
            ],
          ),
        );
      },
    );
  }
}

/// Horizontal 5-tab Studio tool switcher bar.
class StudioTabBar extends StatelessWidget {
  final int activeTab;
  final bool isKaleido;
  final ValueChanged<int> onSelectTab;

  const StudioTabBar({
    super.key,
    required this.activeTab,
    required this.isKaleido,
    required this.onSelectTab,
  });

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final textScale = MediaQuery.textScalerOf(context).scale(1.0);
    final barHeight = (44.0 * textScale).clamp(44.0, 74.0);
    final tabs = [
      (idx: 0, label: s.customFaceTabPresets, icon: CupertinoIcons.wand_stars),
      (idx: 1, label: s.customFaceTabBackdrop, icon: CupertinoIcons.photo),
      (idx: 2, label: s.customFaceTabLayers, icon: CupertinoIcons.layers),
      (
        idx: 3,
        label: isKaleido ? s.customFaceTabMotion : s.customFaceTabClock,
        icon: isKaleido ? CupertinoIcons.sparkles : CupertinoIcons.clock,
      ),
      (
        idx: 4,
        label: s.customFaceTabComplications,
        icon: CupertinoIcons.square_grid_2x2,
      ),
    ];

    return Container(
      height: barHeight,
      margin: const EdgeInsets.only(top: 4),
      decoration: const BoxDecoration(
        border: Border(
          top: BorderSide(color: IosColors.hairlineBorder, width: 0.5),
          bottom: BorderSide(color: IosColors.hairlineBorder, width: 0.5),
        ),
      ),
      child: ListView.separated(
        key: const ValueKey('studio-tab-bar'),
        scrollDirection: Axis.horizontal,
        padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 5),
        itemCount: tabs.length,
        separatorBuilder: (_, _) => const SizedBox(width: 6),
        itemBuilder: (_, i) {
          final t = tabs[i];
          final active = activeTab == t.idx;
          return GestureDetector(
            onTap: () => onSelectTab(t.idx),
            child: Container(
              alignment: Alignment.center,
              padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 4),
              decoration: BoxDecoration(
                color: active
                    ? IosColors.secondarySystemBackground
                    : const Color(0x00000000),
                borderRadius: BorderRadius.circular(16),
                border: active
                    ? Border.all(color: IosColors.systemOrange, width: 1.2)
                    : null,
              ),
              child: Row(
                mainAxisSize: MainAxisSize.min,
                children: [
                  Icon(
                    t.icon,
                    size: 14,
                    color: active
                        ? IosColors.systemOrange
                        : IosColors.secondaryLabel,
                  ),
                  const SizedBox(width: 5),
                  Text(
                    t.label,
                    style: TextStyle(
                      color: active ? IosColors.label : IosColors.secondaryLabel,
                      fontSize: 13,
                      fontWeight: active ? FontWeight.w700 : FontWeight.w500,
                    ),
                  ),
                ],
              ),
            ),
          );
        },
      ),
    );
  }
}

/// Sticky bottom dock with status feedback, Watch install CTA, and offline hint.
class StudioBottomInstallBar extends StatelessWidget {
  final String? statusMessage;
  final bool statusIsError;
  final bool canMutate;
  final bool canInstall;
  final bool submitting;
  final VoidCallback onInstall;

  const StudioBottomInstallBar({
    super.key,
    required this.statusMessage,
    required this.statusIsError,
    required this.canMutate,
    required this.canInstall,
    required this.submitting,
    required this.onInstall,
  });

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    return Container(
      padding: const EdgeInsets.fromLTRB(16, 8, 16, 10),
      decoration: const BoxDecoration(
        color: IosColors.barBackground,
        border: Border(
          top: BorderSide(color: IosColors.hairlineBorder, width: 0.5),
        ),
      ),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          if (statusMessage != null && statusMessage!.isNotEmpty)
            Padding(
              padding: const EdgeInsets.only(bottom: 6),
              child: Text(
                statusMessage!,
                textAlign: TextAlign.center,
                style: TextStyle(
                  color: statusIsError
                      ? IosColors.systemRed
                      : IosColors.systemGreen,
                  fontSize: 12,
                  fontWeight: FontWeight.w500,
                ),
              ),
            ),
          SizedBox(
            width: double.infinity,
            child: CupertinoButton(
              color: IosColors.systemOrange,
              disabledColor: const Color(0xFF3A3A3E),
              padding: const EdgeInsets.symmetric(vertical: 12),
              borderRadius: BorderRadius.circular(12),
              onPressed: canInstall ? onInstall : null,
              child: submitting
                  ? const CupertinoActivityIndicator(color: Color(0xFFFFFFFF))
                  : Text(
                      s.customFaceAddToWatch,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: TextStyle(
                        color: canInstall
                            ? const Color(0xFF000000)
                            : IosColors.secondaryLabel,
                        fontSize: 16,
                        fontWeight: FontWeight.w700,
                      ),
                    ),
            ),
          ),
          if (!canMutate && !submitting)
            Padding(
              padding: const EdgeInsets.only(top: 5),
              child: Text(
                s.customFaceConnectToInstall,
                textAlign: TextAlign.center,
                style: const TextStyle(
                  color: IosColors.secondaryLabel,
                  fontSize: 11,
                ),
              ),
            ),
        ],
      ),
    );
  }
}

/// Compact stage icon action pill (Undo / Redo).
class StudioStageActionPill extends StatelessWidget {
  final IconData icon;
  final String label;
  final bool enabled;
  final VoidCallback onTap;

  const StudioStageActionPill({
    super.key,
    required this.icon,
    required this.label,
    required this.enabled,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    return Semantics(
      label: label,
      button: true,
      enabled: enabled,
      child: GestureDetector(
        onTap: enabled ? onTap : null,
        child: Container(
          padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 5),
          decoration: BoxDecoration(
            color: IosColors.secondarySystemBackground,
            borderRadius: BorderRadius.circular(12),
          ),
          child: Icon(
            icon,
            size: 15,
            color: enabled ? IosColors.systemOrange : const Color(0x44FFFFFF),
          ),
        ),
      ),
    );
  }
}

/// Compact colored status pill below the Watch preview (3D Depth / Live Motion).
class StudioStatusBadge extends StatelessWidget {
  final IconData icon;
  final String label;
  final Color color;

  const StudioStatusBadge({
    super.key,
    required this.icon,
    required this.label,
    required this.color,
  });

  @override
  Widget build(BuildContext context) {
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 3),
      decoration: BoxDecoration(
        color: color.withValues(alpha: 0.16),
        borderRadius: BorderRadius.circular(10),
        border: Border.all(color: color.withValues(alpha: 0.4), width: 0.8),
      ),
      child: Row(
        mainAxisSize: MainAxisSize.min,
        children: [
          Icon(icon, size: 12, color: color),
          const SizedBox(width: 5),
          Flexible(
            child: Text(
              label,
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
              style: TextStyle(
                color: color,
                fontSize: 11,
                fontWeight: FontWeight.w600,
              ),
            ),
          ),
        ],
      ),
    );
  }
}

/// Engine selector chip (3D Depth Face / Live Kaleidoscope).
class StudioEngineChip extends StatelessWidget {
  final String label;
  final IconData icon;
  final bool selected;
  final VoidCallback onTap;

  const StudioEngineChip({
    super.key,
    required this.label,
    required this.icon,
    required this.selected,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    return GestureDetector(
      onTap: onTap,
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 11, vertical: 5),
        decoration: BoxDecoration(
          color: selected
              ? IosColors.systemOrange
              : IosColors.secondarySystemBackground,
          borderRadius: BorderRadius.circular(16),
        ),
        child: Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            Icon(
              icon,
              size: 13,
              color: selected ? const Color(0xFF000000) : IosColors.label,
            ),
            const SizedBox(width: 5),
            Flexible(
              child: Text(
                label,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: TextStyle(
                  color: selected ? const Color(0xFF000000) : IosColors.label,
                  fontSize: 12,
                  fontWeight: FontWeight.w700,
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }
}
