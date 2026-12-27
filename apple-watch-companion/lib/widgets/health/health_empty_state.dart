import 'package:flutter/cupertino.dart';
import '../../l10n/strings.dart';
import '../../theme/ios_colors.dart';
import '../ios_filled_button.dart';
import 'health_primitives.dart';

/// Empty state displayed when no Watch Health dashboard, legacy metrics, or sleep data exist yet.
class HealthEmptyState extends StatelessWidget {
  final bool connected;
  final bool syncing;
  final VoidCallback onSync;
  final VoidCallback? onOpenLiveHeartRate;
  final String? statusMessage;
  final bool statusIsError;

  const HealthEmptyState({
    super.key,
    required this.connected,
    required this.syncing,
    required this.onSync,
    this.onOpenLiveHeartRate,
    this.statusMessage,
    this.statusIsError = false,
  });

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final u = HealthUnits.of(s.localeName);
    return Center(
      child: Padding(
        padding: const EdgeInsets.all(24),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            const Icon(
              CupertinoIcons.heart_circle,
              size: 52,
              color: IosColors.secondaryLabel,
            ),
            const SizedBox(height: 14),
            Text(
              s.noHealthDataReceivedFromTheWatchYet,
              textAlign: TextAlign.center,
              style: const TextStyle(color: IosColors.secondaryLabel),
            ),
            if (connected) ...[
              const SizedBox(height: 18),
              IosFilledButton(
                padding: const EdgeInsets.symmetric(
                  horizontal: 20,
                  vertical: 10,
                ),
                onPressed: syncing ? null : onSync,
                child: Text(s.healthSyncNow),
              ),
              if (onOpenLiveHeartRate != null) ...[
                const SizedBox(height: 10),
                CupertinoButton(
                  padding: const EdgeInsets.symmetric(
                    horizontal: 18,
                    vertical: 10,
                  ),
                  borderRadius: BorderRadius.circular(12),
                  color: IosColors.systemPink.withValues(alpha: 0.16),
                  onPressed: onOpenLiveHeartRate,
                  child: Row(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      const Icon(
                        CupertinoIcons.heart_fill,
                        size: 16,
                        color: IosColors.systemPink,
                      ),
                      const SizedBox(width: 7),
                      Flexible(
                        child: Text(
                          u.measurePulse,
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: const TextStyle(
                            color: IosColors.systemPink,
                            fontSize: 14,
                            fontWeight: FontWeight.w700,
                          ),
                        ),
                      ),
                    ],
                  ),
                ),
              ],
            ],
            if (statusMessage != null) ...[
              const SizedBox(height: 12),
              Text(
                statusMessage!,
                textAlign: TextAlign.center,
                style: TextStyle(
                  color: statusIsError
                      ? IosColors.systemOrange
                      : IosColors.systemGreen,
                  fontSize: 13,
                ),
              ),
            ],
          ],
        ),
      ),
    );
  }
}
