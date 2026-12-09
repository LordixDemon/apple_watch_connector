import 'package:flutter/cupertino.dart';
import '../../../l10n/strings.dart';
import '../../../models/custom_face_design.dart';
import '../../../theme/ios_colors.dart';
import '../../../widgets/ios_list_section.dart';
import '../../../widgets/ios_list_tile.dart';
import 'custom_face_stage_preview.dart';

/// Tab 0: Curated Pro Presets (12) + Surprise Me + Remix `.watchface` + Saved Drafts.
class StudioPresetsPanel extends StatelessWidget {
  final CustomFaceDesign current;
  final List<CustomFaceDesign> presets;
  final List<CustomFaceDesign> savedDrafts;
  final bool importingRemix;
  final VoidCallback onSurpriseMe;
  final VoidCallback onRemixImport;
  final ValueChanged<CustomFaceDesign> onApplyPreset;
  final ValueChanged<CustomFaceDesign> onOpenDraft;
  final ValueChanged<String> onDeleteDraft;

  const StudioPresetsPanel({
    super.key,
    required this.current,
    required this.presets,
    required this.savedDrafts,
    required this.importingRemix,
    required this.onSurpriseMe,
    required this.onRemixImport,
    required this.onApplyPreset,
    required this.onOpenDraft,
    required this.onDeleteDraft,
  });

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Padding(
          padding: const EdgeInsets.fromLTRB(16, 10, 16, 6),
          child: Row(
            children: [
              Expanded(
                child: CupertinoButton(
                  color: IosColors.secondarySystemBackground,
                  padding: const EdgeInsets.symmetric(
                    vertical: 9,
                    horizontal: 10,
                  ),
                  onPressed: onSurpriseMe,
                  child: Row(
                    mainAxisAlignment: MainAxisAlignment.center,
                    children: [
                      const Icon(
                        CupertinoIcons.shuffle,
                        size: 15,
                        color: IosColors.systemOrange,
                      ),
                      const SizedBox(width: 6),
                      Flexible(
                        child: Text(
                          s.customFaceSurpriseMe,
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: const TextStyle(
                            color: IosColors.label,
                            fontSize: 13,
                            fontWeight: FontWeight.w600,
                          ),
                        ),
                      ),
                    ],
                  ),
                ),
              ),
              const SizedBox(width: 10),
              Expanded(
                child: CupertinoButton(
                  color: IosColors.secondarySystemBackground,
                  padding: const EdgeInsets.symmetric(
                    vertical: 9,
                    horizontal: 10,
                  ),
                  onPressed: importingRemix ? null : onRemixImport,
                  child: Row(
                    mainAxisAlignment: MainAxisAlignment.center,
                    children: [
                      if (importingRemix)
                        const CupertinoActivityIndicator(radius: 8)
                      else
                        const Icon(
                          CupertinoIcons.tray_arrow_down,
                          size: 15,
                          color: IosColors.systemOrange,
                        ),
                      const SizedBox(width: 6),
                      Flexible(
                        child: Text(
                          s.customFaceRemixImport,
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: const TextStyle(
                            color: IosColors.label,
                            fontSize: 13,
                            fontWeight: FontWeight.w600,
                          ),
                        ),
                      ),
                    ],
                  ),
                ),
              ),
            ],
          ),
        ),
        Padding(
          padding: const EdgeInsets.fromLTRB(16, 6, 16, 8),
          child: Text(
            s.customFaceTabPresets,
            style: const TextStyle(
              color: IosColors.secondaryLabel,
              fontSize: 12,
              fontWeight: FontWeight.w600,
            ),
          ),
        ),
        SizedBox(
          height: (84.0 + 36.0 * MediaQuery.textScalerOf(context).scale(1.0))
              .clamp(120.0, 180.0),
          child: ListView.separated(
            scrollDirection: Axis.horizontal,
            padding: const EdgeInsets.symmetric(horizontal: 16),
            itemCount: presets.length,
            separatorBuilder: (_, _) => const SizedBox(width: 12),
            itemBuilder: (_, idx) {
              final preset = presets[idx];
              final isCurrent = preset.id == current.id;
              return GestureDetector(
                onTap: () => onApplyPreset(preset),
                child: SizedBox(
                  width: 78,
                  child: Column(
                    children: [
                      CustomFaceMiniPreview(
                        design: preset,
                        width: 60,
                        selected: isCurrent,
                      ),
                      const SizedBox(height: 6),
                      Text(
                        preset.name,
                        maxLines: 2,
                        overflow: TextOverflow.ellipsis,
                        textAlign: TextAlign.center,
                        style: TextStyle(
                          color: isCurrent
                              ? IosColors.systemOrange
                              : IosColors.label,
                          fontSize: 11,
                          fontWeight: FontWeight.w500,
                        ),
                      ),
                    ],
                  ),
                ),
              );
            },
          ),
        ),
        if (savedDrafts.isNotEmpty) ...[
          IosListSection(
            header: s.customFaceSavedDrafts,
            children: [
              for (final draft in savedDrafts)
                IosListTile(
                  title: draft.name,
                  subtitle: _draftSubtitle(draft, s),
                  leading: CustomFaceMiniPreview(
                    design: draft,
                    width: 34,
                    selected: draft.id == current.id,
                  ),
                  trailing: CupertinoButton(
                    padding: EdgeInsets.zero,
                    minimumSize: const Size(32, 32),
                    onPressed: () => onDeleteDraft(draft.id),
                    child: const Icon(
                      CupertinoIcons.trash,
                      size: 18,
                      color: IosColors.systemRed,
                    ),
                  ),
                  onTap: () => onOpenDraft(draft),
                ),
            ],
          ),
        ],
      ],
    );
  }

  String _draftSubtitle(CustomFaceDesign draft, AppLocalizations s) {
    if (draft.engine == CustomFaceEngine.kaleidoscopeStudio) {
      return s.customFaceEngineKaleidoscope;
    }
    final tags = <String>[s.customFaceEnginePhotos3d];
    if (draft.hasForegroundDepthLayer) tags.add('3D');
    if (draft.hasMotionVideo) tags.add('Live');
    if (draft.totalSlideCount > 1) tags.add('${draft.totalSlideCount}×');
    return tags.join(' · ');
  }
}
