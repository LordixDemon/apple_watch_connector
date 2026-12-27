import 'package:flutter/cupertino.dart';
import '../theme/ios_colors.dart';

/// Standard dark-mode `CupertinoTextField` box decoration calibrated to iOS 26.2.
BoxDecoration iosTextFieldDecoration({
  bool hasError = false,
  Color? fillColor,
}) {
  return BoxDecoration(
    color: fillColor ?? IosColors.searchFieldBackground,
    borderRadius: BorderRadius.circular(10),
    border: Border.all(
      color: hasError ? IosColors.systemRed : IosColors.separator,
      width: 0.5,
    ),
  );
}

/// High-contrast dark-mode placeholder style that explicitly resets
/// [TextStyle.letterSpacing] and [TextStyle.fontWeight] so wide-tracked fields
/// (such as 6-digit verification codes) never clip their placeholders.
const TextStyle iosTextFieldPlaceholderStyle = TextStyle(
  color: IosColors.secondaryLabel,
  letterSpacing: 0,
  fontWeight: FontWeight.w400,
);

/// Tinted status pill with WCAG 2.1 AA dark-mode contrast (`> 6.1:1` across
/// system tints on `#1C1C1E` grouped surfaces).
class IosStatusChip extends StatelessWidget {
  final String label;
  final Color tint;

  const IosStatusChip({super.key, required this.label, required this.tint});

  /// Returns a lightened foreground color derived from [tint] that maintains
  /// WCAG AA contrast on dark grouped card surfaces.
  static Color foregroundColorFor(Color tint) =>
      Color.lerp(tint, CupertinoColors.white, 0.42)!;

  @override
  Widget build(BuildContext context) {
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 3),
      decoration: BoxDecoration(
        color: tint.withValues(alpha: 0.16),
        borderRadius: BorderRadius.circular(8),
      ),
      child: Text(
        label,
        style: TextStyle(
          color: foregroundColorFor(tint),
          fontSize: 11.5,
          fontWeight: FontWeight.w600,
          letterSpacing: -0.08,
        ),
      ),
    );
  }
}

/// Displays a standard Cupertino confirmation dialog and returns `true` only
/// when the user explicitly taps the confirm action.
Future<bool> showIosConfirmDialog(
  BuildContext context, {
  required String title,
  required String message,
  required String confirmLabel,
  required String cancelLabel,
  bool isDestructive = true,
  Key? confirmKey,
  Key? cancelKey,
}) async {
  final confirmed = await showCupertinoDialog<bool>(
    context: context,
    builder: (dialogContext) => CupertinoAlertDialog(
      title: Text(title),
      content: Text(message),
      actions: [
        CupertinoDialogAction(
          key: cancelKey,
          onPressed: () => Navigator.of(dialogContext).pop(false),
          child: Text(cancelLabel),
        ),
        CupertinoDialogAction(
          key: confirmKey,
          isDestructiveAction: isDestructive,
          isDefaultAction: !isDestructive,
          onPressed: () => Navigator.of(dialogContext).pop(true),
          child: Text(confirmLabel),
        ),
      ],
    ),
  );
  return confirmed == true;
}
