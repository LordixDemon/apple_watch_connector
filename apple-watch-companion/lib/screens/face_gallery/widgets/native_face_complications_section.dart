import 'package:flutter/cupertino.dart';
import '../../../l10n/strings.dart';
import '../../../services/native_intent_parameters.dart';
import '../../../services/native_intent_variants.dart';
import '../../../widgets/ios_list_section.dart';
import '../../../widgets/ios_list_tile.dart';

/// Resolved UI model for one complication slot row (plus optional intent settings rows).
final class NativeComplicationSlotItem {
  final String title;
  final String trailingText;
  final bool fixedBuiltIn;
  final bool available;
  final VoidCallback? onTapSlot;
  final NativeIntentParameters? parameters;
  final bool parametersEnabled;
  final VoidCallback? onTapParameters;
  final NativeIntentVariants? variants;
  final bool variantsEnabled;
  final VoidCallback? onTapVariants;

  const NativeComplicationSlotItem({
    required this.title,
    required this.trailingText,
    required this.fixedBuiltIn,
    required this.available,
    required this.onTapSlot,
    this.parameters,
    this.parametersEnabled = false,
    this.onTapParameters,
    this.variants,
    this.variantsEnabled = false,
    this.onTapVariants,
  });
}

/// Complication slot list shared by NativeFaceEditorScreen and NativeFaceCreationScreen.
class NativeFaceComplicationsSection extends StatelessWidget {
  final String? footer;
  final List<NativeComplicationSlotItem> items;

  const NativeFaceComplicationsSection({
    super.key,
    required this.items,
    this.footer,
  });

  @override
  Widget build(BuildContext context) {
    return IosListSection(
      header: Strings.current.nativeFaceComplications,
      footer: footer,
      children: [
        for (final item in items) ...[
          IosListTile(
            title: item.title,
            subtitle: item.fixedBuiltIn
                ? Strings.current.nativeFaceBuiltInSlotHint
                : null,
            enabled: item.available,
            trailingText: item.trailingText,
            onTap: item.onTapSlot,
          ),
          if (item.parameters case final parameters?)
            IosListTile(
              title: Strings.current.nativeIntentSettings(item.title),
              enabled: item.parametersEnabled,
              trailingText: parameters.durations
                  .map((p) => p.summary)
                  .join(' · '),
              onTap: item.onTapParameters,
            ),
          if (item.variants case final variants?)
            IosListTile(
              title: Strings.current.nativeIntentSettings(item.title),
              enabled: item.variantsEnabled,
              trailingText: variants.summary,
              onTap: item.onTapVariants,
            ),
        ],
      ],
    );
  }
}
