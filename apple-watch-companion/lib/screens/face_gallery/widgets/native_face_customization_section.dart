import 'package:flutter/cupertino.dart';
import '../../../services/native_face_edit_section.dart';
import '../../../services/native_face_pigment.dart';
import '../../../services/native_pigment_favorites.dart';
import '../../../widgets/ios_list_section.dart';
import '../../../widgets/ios_list_tile.dart';
import '../native_face_option_section.dart';
import '../native_face_pigment_section.dart';

/// Renders one customizable Watch Face field as a pigment strip, inline option strip, or picker tile.
class NativeFaceFieldSection extends StatelessWidget {
  final String field;
  final String title;
  final String selectedToken;
  final String selectedLabel;
  final String Function(String) valueLabel;
  final NativeFacePigmentSection? pigmentSection;
  final NativeFaceEditSection? editSection;
  final NativePigmentFavorites? pigmentFavorites;
  final bool Function()? canCommitPigment;
  final ValueChanged<String>? onSelectPigment;
  final ValueChanged<String>? onPreviewPigment;
  final ValueChanged<String>? onSelectOption;
  final VoidCallback? onChoosePicker;

  const NativeFaceFieldSection({
    super.key,
    required this.field,
    required this.title,
    required this.selectedToken,
    required this.selectedLabel,
    required this.valueLabel,
    this.pigmentSection,
    this.editSection,
    this.pigmentFavorites,
    this.canCommitPigment,
    this.onSelectPigment,
    this.onPreviewPigment,
    this.onSelectOption,
    this.onChoosePicker,
  });

  @override
  Widget build(BuildContext context) {
    if (pigmentSection case final section?) {
      return NativeFacePigmentSectionView(
        key: ValueKey('native-pigment-$field'),
        section: section,
        favorites: pigmentFavorites,
        canCommit: canCommitPigment,
        title: title,
        selected: selectedToken,
        label: valueLabel,
        onSelected: onSelectPigment,
        onPreviewSelected: onPreviewPigment,
      );
    }
    if (editSection case final section?) {
      return NativeFaceOptionSection(
        key: ValueKey('native-option-$field'),
        section: section,
        title: title,
        selected: selectedToken,
        label: valueLabel,
        onSelected: onSelectOption,
      );
    }
    return IosListSection(
      children: [
        IosListTile(
          title: title,
          trailingText: selectedLabel,
          onTap: onChoosePicker,
        ),
      ],
    );
  }
}
