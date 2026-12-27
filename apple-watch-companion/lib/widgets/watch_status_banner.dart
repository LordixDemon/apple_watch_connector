import 'package:flutter/cupertino.dart';
import '../l10n/strings.dart';
import '../theme/companion_spacing.dart';
import '../theme/ios_colors.dart';

/// Shared rounded status/notice banner aligned with [WatchSettingStatusBanner].
class WatchStatusBanner extends StatelessWidget {
  final IconData icon;
  final Color tint;
  final String text;
  final Widget? leading;
  final Color? borderColor;
  final Color? textColor;
  final VoidCallback? onTap;
  final VoidCallback? onDismiss;

  const WatchStatusBanner({
    super.key,
    required this.icon,
    required this.tint,
    required this.text,
    this.leading,
    this.borderColor,
    this.textColor,
    this.onTap,
    this.onDismiss,
  });

  /// Convenience factory for command feedback banners (success, error, or pending).
  factory WatchStatusBanner.feedback({
    Key? key,
    required String text,
    required bool isError,
    bool pending = false,
    VoidCallback? onDismiss,
  }) {
    final tint = isError
        ? IosColors.systemRed
        : (pending ? IosColors.systemBlue : IosColors.systemGreen);
    final icon = isError
        ? CupertinoIcons.exclamationmark_triangle_fill
        : CupertinoIcons.checkmark_circle_fill;
    return WatchStatusBanner(
      key: key,
      icon: icon,
      tint: tint,
      text: text,
      leading: pending && !isError
          ? const CupertinoActivityIndicator(radius: 8)
          : null,
      borderColor: tint.withValues(alpha: 0.32),
      textColor: IosColors.label,
      onDismiss: onDismiss,
    );
  }

  /// Convenience factory for offline / read-only watch notices.
  factory WatchStatusBanner.offline({Key? key, required String text}) {
    return WatchStatusBanner(
      key: key,
      icon: CupertinoIcons.wifi_slash,
      tint: IosColors.systemOrange,
      text: text,
      borderColor: IosColors.systemOrange.withValues(alpha: 0.32),
    );
  }

  @override
  Widget build(BuildContext context) {
    final surfaceColor = Color.alphaBlend(
      tint.withValues(alpha: 0.14),
      IosColors.secondaryGroupedBackground,
    );
    final contentPadding = EdgeInsetsDirectional.fromSTEB(
      14,
      12,
      onDismiss != null ? 4 : 14,
      12,
    );
    final contentRow = Row(
      crossAxisAlignment: CrossAxisAlignment.center,
      children: [
        leading ?? Icon(icon, size: 18, color: tint),
        const SizedBox(width: 10),
        Expanded(
          child: Text(
            text,
            style: TextStyle(
              color: textColor ?? IosColors.label,
              fontSize: 13.5,
              height: 1.35,
              letterSpacing: -0.08,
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
    );

    final Widget mainContent = onTap != null
        ? CupertinoButton(
            padding: contentPadding,
            minimumSize: const Size.square(CompanionSpacing.minimumTapExtent),
            alignment: AlignmentDirectional.centerStart,
            borderRadius: BorderRadius.circular(18),
            onPressed: onTap,
            child: contentRow,
          )
        : Padding(padding: contentPadding, child: contentRow);

    return Padding(
      padding: const EdgeInsets.fromLTRB(
        CompanionSpacing.pageInset,
        8,
        CompanionSpacing.pageInset,
        8,
      ),
      child: Container(
        decoration: BoxDecoration(
          color: surfaceColor,
          borderRadius: BorderRadius.circular(18),
          border: Border.all(
            color: borderColor ?? tint.withValues(alpha: 0.32),
            width: 0.75,
          ),
        ),
        child: Row(
          crossAxisAlignment: CrossAxisAlignment.center,
          children: [
            Expanded(child: mainContent),
            if (onDismiss != null)
              CupertinoButton(
                padding: EdgeInsets.zero,
                minimumSize: const Size.square(
                  CompanionSpacing.minimumTapExtent,
                ),
                onPressed: onDismiss,
                child: Semantics(
                  label: Strings.of(context).watchSettingDismiss,
                  child: const Icon(
                    CupertinoIcons.xmark_circle_fill,
                    color: IosColors.secondaryLabel,
                    size: 18,
                  ),
                ),
              ),
          ],
        ),
      ),
    );
  }
}
