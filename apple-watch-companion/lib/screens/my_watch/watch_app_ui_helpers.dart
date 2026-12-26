import 'package:flutter/cupertino.dart';
import '../../theme/companion_spacing.dart';
import '../../theme/ios_colors.dart';

/// Shared rounded status/notice banner used across My Watch app management screens.
class WatchStatusBanner extends StatelessWidget {
  final IconData icon;
  final Color tint;
  final String text;
  final Widget? leading;
  final Color? borderColor;
  final Color? textColor;
  final VoidCallback? onTap;

  const WatchStatusBanner({
    super.key,
    required this.icon,
    required this.tint,
    required this.text,
    this.leading,
    this.borderColor,
    this.textColor,
    this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    final card = Container(
      padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 12),
      decoration: BoxDecoration(
        color: IosColors.secondaryGroupedBackground,
        borderRadius: BorderRadius.circular(18),
        border: Border.all(
          color: borderColor ?? IosColors.cardSpecularBorder,
          width: 0.5,
        ),
      ),
      child: Row(
        children: [
          leading ?? Icon(icon, size: 18, color: tint),
          const SizedBox(width: 10),
          Expanded(
            child: Text(
              text,
              style: TextStyle(
                color: textColor ?? IosColors.secondaryLabel,
                fontSize: 13.5,
                height: 1.35,
              ),
            ),
          ),
          if (onTap != null) ...[
            const SizedBox(width: 8),
            const Icon(
              CupertinoIcons.chevron_forward,
              color: IosColors.systemGray2,
              size: 14,
            ),
          ],
        ],
      ),
    );
    return Padding(
      padding: const EdgeInsets.fromLTRB(
        CompanionSpacing.pageInset,
        8,
        CompanionSpacing.pageInset,
        8,
      ),
      child: onTap == null
          ? card
          : CupertinoButton(
              padding: EdgeInsets.zero,
              minimumSize: const Size.square(CompanionSpacing.minimumTapExtent),
              onPressed: onTap,
              child: card,
            ),
    );
  }
}

/// Formats byte sizes in IEC binary units (`B`, `KiB`, `MiB`, base 1024).
/// Keep separate from SI base-1000 `WatchTelemetry.formatBytes`.
String formatBinaryBytes(int bytes) {
  if (bytes >= 1024 * 1024) {
    return '${(bytes / (1024 * 1024)).toStringAsFixed(1)} MiB';
  }
  if (bytes >= 1024) {
    return '${(bytes / 1024).toStringAsFixed(1)} KiB';
  }
  return '$bytes B';
}
