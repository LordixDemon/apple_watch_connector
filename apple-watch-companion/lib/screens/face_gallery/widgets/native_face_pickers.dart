import 'package:flutter/cupertino.dart';
import '../../../l10n/strings.dart';
import '../../../services/native_intent_parameters.dart';
import '../../../services/native_intent_variants.dart';
import '../native_complication_settings_screen.dart';
import '../native_face_value_picker.dart';

/// Presents a full-screen searchable value picker route.
Future<String?> pushNativeFaceValuePicker(
  BuildContext context, {
  required String title,
  required String selected,
  required List<String> values,
  required String Function(String) label,
  Widget? Function(String)? preview,
}) => Navigator.of(context).push<String>(
  CupertinoPageRoute(
    builder: (_) => NativeFaceValuePicker(
      title: title,
      selected: selected,
      values: values,
      label: label,
      preview: preview,
    ),
  ),
);

/// Presents a CupertinoActionSheet for short choice lists.
Future<String?> showNativeFaceActionSheet(
  BuildContext context, {
  required String title,
  required List<String> values,
  required String Function(String) label,
  String? selected,
  String? message,
  bool markSelected = false,
}) => showCupertinoModalPopup<String>(
  context: context,
  builder: (ctx) => CupertinoActionSheet(
    title: Text(title),
    message: message == null ? null : Text(message),
    actions: [
      for (final value in values)
        CupertinoActionSheetAction(
          onPressed: () => Navigator.pop(ctx, value),
          child: Text(
            '${markSelected && value == selected ? '✓ ' : ''}${label(value)}',
          ),
        ),
    ],
    cancelButton: CupertinoActionSheetAction(
      onPressed: () => Navigator.pop(ctx),
      child: Text(Strings.current.cancel),
    ),
  ),
);

/// Opens the native complication intent parameter / variant settings screen.
Future<Map<String, dynamic>?> openNativeComplicationSettings(
  BuildContext context, {
  required String slotTitle,
  required Map<String, dynamic> value,
  NativeIntentParameters? parameters,
  NativeIntentVariants? variants,
}) => Navigator.of(context).push<Map<String, dynamic>>(
  CupertinoPageRoute(
    builder: (_) => NativeComplicationSettingsScreen(
      title: Strings.current.nativeIntentSettings(slotTitle),
      value: value,
      parameters: parameters,
      variants: variants,
    ),
  ),
);
