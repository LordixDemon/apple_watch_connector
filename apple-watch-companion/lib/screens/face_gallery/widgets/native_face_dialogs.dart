import 'dart:convert';
import 'package:flutter/cupertino.dart';
import '../../../l10n/strings.dart';
import '../../../theme/ios_colors.dart';

/// Shared Cupertino dialogs for native Watch Face editor and photo draft screens.
Future<bool?> showDiscardFaceDraftDialog(BuildContext context) =>
    showCupertinoDialog<bool>(
      context: context,
      builder: (ctx) => CupertinoAlertDialog(
        title: Text(Strings.current.nativeFaceUnsaved),
        actions: [
          CupertinoDialogAction(
            onPressed: () => Navigator.pop(ctx, false),
            child: Text(Strings.current.cancel),
          ),
          CupertinoDialogAction(
            isDestructiveAction: true,
            onPressed: () => Navigator.pop(ctx, true),
            child: Text(Strings.current.nativeFaceDiscard),
          ),
        ],
      ),
    );

Future<bool?> showDeleteFaceDialog(BuildContext context) =>
    showCupertinoDialog<bool>(
      context: context,
      builder: (ctx) => CupertinoAlertDialog(
        title: Text(Strings.current.nativeFaceDeleteQuestion),
        content: Text(Strings.current.nativeFaceDeleteDetail),
        actions: [
          CupertinoDialogAction(
            onPressed: () => Navigator.pop(ctx, false),
            child: Text(Strings.current.cancel),
          ),
          CupertinoDialogAction(
            isDestructiveAction: true,
            onPressed: () => Navigator.pop(ctx, true),
            child: Text(Strings.current.nativeFaceDelete),
          ),
        ],
      ),
    );

Future<void> showFaceSavedDialog(BuildContext context) =>
    showCupertinoDialog<void>(
      context: context,
      builder: (ctx) => CupertinoAlertDialog(
        title: Text(Strings.current.nativeFaceFileSaved),
        actions: [
          CupertinoDialogAction(
            onPressed: () => Navigator.pop(ctx),
            child: Text(Strings.current.ok),
          ),
        ],
      ),
    );

/// Dialog for editing a single NTK customization dictionary entry (string or raw JSON).
Future<({bool accepted, Object? value})> showEditFaceFieldDialog(
  BuildContext context, {
  required String fieldKey,
  required Object? currentValue,
}) async {
  final isString = currentValue is String;
  final input = TextEditingController(
    text: isString ? currentValue : jsonEncode(currentValue),
  );
  String? error;
  final accepted = await showCupertinoDialog<bool>(
    context: context,
    builder: (ctx) => StatefulBuilder(
      builder: (ctx, update) => CupertinoAlertDialog(
        title: Text(fieldKey),
        content: Column(
          children: [
            if (!isString) Text(Strings.current.nativeFaceValueHint),
            const SizedBox(height: 8),
            CupertinoTextField(
              controller: input,
              maxLines: 4,
              style: const TextStyle(color: IosColors.label),
            ),
            if (error != null)
              Text(error!, style: const TextStyle(color: IosColors.systemRed)),
          ],
        ),
        actions: [
          CupertinoDialogAction(
            onPressed: () => Navigator.pop(ctx, false),
            child: Text(Strings.current.cancel),
          ),
          CupertinoDialogAction(
            onPressed: () {
              try {
                if (!isString) jsonDecode(input.text);
                Navigator.pop(ctx, true);
              } on FormatException {
                update(() {
                  error = Strings.current.nativeFaceInvalidValue;
                });
              }
            },
            child: Text(Strings.current.save),
          ),
        ],
      ),
    ),
  );
  final text = input.text;
  // Dialog route transitions can still use the controller until their animation ends.
  await Future<void>.delayed(const Duration(milliseconds: 300));
  input.dispose();
  if (accepted != true) return (accepted: false, value: null);
  return (accepted: true, value: isString ? text : jsonDecode(text));
}
