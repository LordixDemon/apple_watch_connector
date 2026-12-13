import 'package:flutter/cupertino.dart';
import '../../../l10n/strings.dart';
import '../../../models/custom_face_design.dart';
import '../../../models/native_face_collection.dart';
import '../../../services/native_complication_presentation.dart';
import '../../../widgets/ios_list_section.dart';
import '../../../widgets/ios_list_tile.dart';
import 'studio_shared_controls.dart';

/// Localized display label for a watchOS Studio complication slot key.
String studioComplicationSlotLabel(String slot, String locale) {
  final ru = locale.toLowerCase().startsWith('ru');
  return switch (slot) {
    'top' => ru ? 'Сверху' : 'Top',
    'bottom' => ru ? 'Снизу' : 'Bottom',
    'top left' => ru ? 'Сверху слева' : 'Top Left',
    'top right' => ru ? 'Сверху справа' : 'Top Right',
    'bottom center' => ru ? 'Снизу по центру' : 'Bottom Center',
    _ => slot,
  };
}

/// Tab 4: WatchOS complication slot pickers and complication frame pods.
class StudioComplicationsPanel extends StatelessWidget {
  final CustomFaceDesign design;
  final NativeFaceCollection collection;
  final ValueChanged<String> onPickSlot;
  final ValueChanged<CustomFaceDesign> onChange;

  const StudioComplicationsPanel({
    super.key,
    required this.design,
    required this.collection,
    required this.onPickSlot,
    required this.onChange,
  });

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final ru = s.localeName.toLowerCase().startsWith('ru');
    final isKaleido = design.engine == CustomFaceEngine.kaleidoscopeStudio;
    final slots = isKaleido
        ? const ['top left', 'top right', 'bottom center']
        : const ['top', 'bottom'];
    final map = isKaleido
        ? design.kaleidoscopeComplications
        : design.photosComplications;
    final presentation = NativeComplicationPresentation.forCatalog(
      collection.cachedComplicationCatalog,
    );

    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        IosListSection(
          header: s.nativeFaceComplications,
          children: [
            for (final slot in slots)
              IosListTile(
                title: studioComplicationSlotLabel(slot, s.localeName),
                trailingText: map[slot] == null || map[slot]!.isEmpty
                    ? s.nativeFaceNoComplication
                    : presentation.title(map[slot]!, slot: slot),
                onTap: () => onPickSlot(slot),
              ),
          ],
        ),
        if (!isKaleido)
          StudioPillStrip<CustomComplicationPodStyle>(
            title: s.customFaceComplicationPods,
            items: studioComplicationPodItems(ru),
            selected: design.complicationPodStyle,
            onSelect: (p) => onChange(design.copyWith(complicationPodStyle: p)),
          ),
      ],
    );
  }
}
