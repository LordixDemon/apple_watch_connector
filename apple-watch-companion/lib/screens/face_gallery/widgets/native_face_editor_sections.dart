import 'package:flutter/cupertino.dart';
import '../../../l10n/strings.dart';
import '../../../theme/ios_colors.dart';
import '../../../widgets/ios_list_section.dart';
import '../../../widgets/ios_list_tile.dart';

/// Expandable Advanced NTK section (duplicate, reorder, raw customization entries, raw JSON, retry).
class NativeFaceEditorAdvancedSection extends StatelessWidget {
  final bool expanded;
  final VoidCallback onToggleExpanded;
  final bool enabled;
  final bool actionable;
  final bool canCopy;
  final VoidCallback onCopy;
  final bool canMoveEarlier;
  final VoidCallback onMoveEarlier;
  final bool canMoveLater;
  final VoidCallback onMoveLater;
  final Map<String, dynamic>? customization;
  final ValueChanged<String> onEditField;
  final VoidCallback onEditRaw;
  final bool showRetry;
  final bool canRetry;
  final bool busy;
  final VoidCallback onRetry;

  const NativeFaceEditorAdvancedSection({
    super.key,
    required this.expanded,
    required this.onToggleExpanded,
    required this.enabled,
    required this.actionable,
    required this.canCopy,
    required this.onCopy,
    required this.canMoveEarlier,
    required this.onMoveEarlier,
    required this.canMoveLater,
    required this.onMoveLater,
    required this.customization,
    required this.onEditField,
    required this.onEditRaw,
    required this.showRetry,
    required this.canRetry,
    required this.busy,
    required this.onRetry,
  });

  @override
  Widget build(BuildContext context) {
    return IosListSection(
      children: [
        IosListTile(
          title: Strings.current.nativeFaceAdvanced,
          onTap: onToggleExpanded,
          trailing: Icon(
            expanded
                ? CupertinoIcons.chevron_up
                : CupertinoIcons.chevron_down,
            color: IosColors.secondaryLabel,
            size: 16,
          ),
        ),
        if (expanded && canCopy)
          IosListTile(
            title: Strings.current.createCopy,
            enabled: actionable,
            onTap: actionable ? onCopy : null,
          ),
        if (expanded && canMoveEarlier)
          IosListTile(
            title: Strings.current.nativeFaceMoveEarlier,
            enabled: actionable,
            onTap: actionable ? onMoveEarlier : null,
          ),
        if (expanded && canMoveLater)
          IosListTile(
            title: Strings.current.nativeFaceMoveLater,
            enabled: actionable,
            onTap: actionable ? onMoveLater : null,
          ),
        if (expanded && customization != null)
          for (final entry in customization!.entries)
            IosListTile(
              title: entry.key,
              enabled: enabled,
              trailingText: entry.value.toString(),
              onTap: enabled ? () => onEditField(entry.key) : null,
            ),
        if (expanded)
          IosListTile(
            title: Strings.current.nativeFaceConfiguration,
            enabled: enabled,
            onTap: enabled ? onEditRaw : null,
          ),
        if (showRetry)
          CupertinoButton(
            onPressed: canRetry ? onRetry : null,
            child: busy
                ? const CupertinoActivityIndicator()
                : Text(Strings.current.nativeFaceRetry),
          ),
      ],
    );
  }
}

/// Bottom action section for Photos album management, .watchface export, and deletion.
class NativeFaceEditorActionsSection extends StatelessWidget {
  final bool showPhotos;
  final bool archiveActionable;
  final VoidCallback onOpenPhotos;
  final VoidCallback onExport;
  final bool canDelete;
  final VoidCallback onDelete;

  const NativeFaceEditorActionsSection({
    super.key,
    required this.showPhotos,
    required this.archiveActionable,
    required this.onOpenPhotos,
    required this.onExport,
    required this.canDelete,
    required this.onDelete,
  });

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    return IosListSection(
      children: [
        if (showPhotos)
          IosListTile(
            title: s.photos,
            enabled: archiveActionable,
            onTap: archiveActionable ? onOpenPhotos : null,
          ),
        IosListTile(
          title: s.exportWatchfacePackage,
          showChevron: false,
          enabled: archiveActionable,
          onTap: archiveActionable ? onExport : null,
        ),
        IosListTile(
          title: s.nativeFaceDelete,
          showChevron: false,
          isDestructive: true,
          enabled: canDelete,
          onTap: canDelete ? onDelete : null,
        ),
      ],
    );
  }
}
