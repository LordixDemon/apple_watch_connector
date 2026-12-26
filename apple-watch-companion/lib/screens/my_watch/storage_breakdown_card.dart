import 'package:flutter/cupertino.dart';
import '../../l10n/strings.dart';
import '../../models/watch_storage.dart';
import '../../models/watch_telemetry.dart';
import '../../theme/ios_colors.dart';

class StorageBreakdownCard extends StatelessWidget {
  final WatchStorageSnapshot snapshot;
  final String watchName;

  const StorageBreakdownCard({
    super.key,
    required this.snapshot,
    required this.watchName,
  });

  static const List<Color> _fallbackPalette = [
    IosColors.systemRed,
    IosColors.systemYellow,
    IosColors.systemPink,
    IosColors.systemGreen,
    IosColors.systemOrange,
    IosColors.systemBlue,
    IosColors.systemTeal,
    IosColors.systemIndigo,
  ];

  static Color _colorForCategory(String id, int index) => switch (id) {
    'CAT_APPS' => IosColors.systemRed,
    'CAT_PHOTOS' => IosColors.systemYellow,
    'CAT_MEDIA' => IosColors.systemPink,
    'CAT_MESSAGES' => IosColors.systemGreen,
    'CAT_BOOKS' => IosColors.systemOrange,
    'CAT_MAIL' => IosColors.systemBlue,
    'CAT_CLOUD' => IosColors.systemTeal,
    'CAT_SYSTEM' => IosColors.systemGray,
    'CAT_OTHER' => IosColors.systemIndigo,
    _ => _fallbackPalette[index % _fallbackPalette.length],
  };

  static String _labelForCategory(
    WatchStorageCategory category,
    AppLocalizations s,
  ) => switch (category.id) {
    'CAT_APPS' => s.watchStorageCategoryApps,
    'CAT_PHOTOS' => s.watchStorageCategoryPhotos,
    'CAT_MEDIA' => s.watchStorageCategoryMedia,
    'CAT_MESSAGES' => s.watchStorageCategoryMessages,
    'CAT_BOOKS' => s.watchStorageCategoryBooks,
    'CAT_MAIL' => s.watchStorageCategoryMail,
    'CAT_CLOUD' => s.watchStorageCategoryCloud,
    'CAT_SYSTEM' => s.watchStorageCategorySystem,
    'CAT_OTHER' => s.watchStorageCategoryOther,
    _ => category.name,
  };

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final segments = <({String label, int bytes, Color color})>[];
    final positiveCategories = snapshot.categories
        .where((c) => c.totalBytes > 0)
        .toList(growable: false);
    if (positiveCategories.isNotEmpty) {
      for (var i = 0; i < positiveCategories.length; i++) {
        final cat = positiveCategories[i];
        segments.add((
          label: _labelForCategory(cat, s),
          bytes: cat.totalBytes,
          color: _colorForCategory(cat.id, i),
        ));
      }
    } else if (snapshot.usedBytes > 0) {
      segments.add((
        label: s.watchStorageCategoryUsed,
        bytes: snapshot.usedBytes,
        color: IosColors.systemBlue,
      ));
    }

    final segmentSum = segments.fold<int>(0, (sum, seg) => sum + seg.bytes);
    final totalBasis = snapshot.capacityBytes > 0
        ? (snapshot.capacityBytes > segmentSum
              ? snapshot.capacityBytes
              : segmentSum)
        : (segmentSum + snapshot.availableBytes);
    final freeBytes = totalBasis > segmentSum ? totalBasis - segmentSum : 0;

    final barWeights = <({Color color, int flex})>[];
    var usedFlex = 0;
    if (totalBasis > 0) {
      for (final seg in segments) {
        final flex = ((seg.bytes / totalBasis) * 10000).round().clamp(1, 10000);
        barWeights.add((color: seg.color, flex: flex));
        usedFlex += flex;
      }
    }
    final freeFlex = totalBasis > 0 && freeBytes > 0
        ? ((freeBytes / totalBasis) * 10000).round().clamp(1, 10000)
        : (usedFlex == 0 ? 10000 : 0);

    return Container(
      key: const ValueKey('watch-storage-bar-card'),
      padding: const EdgeInsets.all(16),
      decoration: BoxDecoration(
        color: IosColors.secondaryGroupedBackground,
        borderRadius: BorderRadius.circular(18),
        border: Border.all(color: IosColors.cardSpecularBorder, width: 0.5),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Row(
            children: [
              Expanded(
                child: Text(
                  watchName,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: const TextStyle(
                    color: IosColors.label,
                    fontSize: 16,
                    fontWeight: FontWeight.w600,
                    letterSpacing: -0.32,
                  ),
                ),
              ),
              const SizedBox(width: 8),
              Flexible(
                child: Text(
                  s.watchStorageUsedOfCapacity(
                    WatchTelemetry.formatBytes(snapshot.usedBytes),
                    WatchTelemetry.formatBytes(snapshot.capacityBytes),
                  ),
                  textAlign: TextAlign.end,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 13.5,
                  ),
                ),
              ),
            ],
          ),
          const SizedBox(height: 12),
          ClipRRect(
            borderRadius: BorderRadius.circular(6),
            child: SizedBox(
              height: 14,
              child: ColoredBox(
                color: IosColors.tertiarySystemBackground,
                child: Row(
                  children: [
                    for (var i = 0; i < barWeights.length; i++) ...[
                      if (i > 0)
                        const SizedBox(
                          width: 1,
                          child: ColoredBox(
                            color: IosColors.secondaryGroupedBackground,
                          ),
                        ),
                      Expanded(
                        flex: barWeights[i].flex,
                        child: ColoredBox(color: barWeights[i].color),
                      ),
                    ],
                    if (freeFlex > 0)
                      Expanded(
                        flex: freeFlex,
                        child: const ColoredBox(
                          color: IosColors.tertiarySystemBackground,
                        ),
                      ),
                  ],
                ),
              ),
            ),
          ),
          const SizedBox(height: 12),
          Wrap(
            spacing: 12,
            runSpacing: 6,
            children: [
              for (final seg in segments)
                _LegendPill(color: seg.color, label: seg.label),
              _LegendPill(
                color: IosColors.tertiarySystemBackground,
                label:
                    '${s.available}: ${WatchTelemetry.formatBytes(snapshot.availableBytes)}',
                outlined: true,
              ),
            ],
          ),
        ],
      ),
    );
  }
}

class _LegendPill extends StatelessWidget {
  final Color color;
  final String label;
  final bool outlined;

  const _LegendPill({
    required this.color,
    required this.label,
    this.outlined = false,
  });

  @override
  Widget build(BuildContext context) {
    return Row(
      mainAxisSize: MainAxisSize.min,
      children: [
        Container(
          width: 8,
          height: 8,
          decoration: BoxDecoration(
            color: color,
            shape: BoxShape.circle,
            border: outlined
                ? Border.all(color: IosColors.secondaryLabel, width: 0.8)
                : null,
          ),
        ),
        const SizedBox(width: 5),
        Text(
          label,
          style: const TextStyle(color: IosColors.secondaryLabel, fontSize: 12),
        ),
      ],
    );
  }
}
