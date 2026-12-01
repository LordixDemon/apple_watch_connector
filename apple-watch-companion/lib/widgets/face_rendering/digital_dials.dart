import 'package:flutter/cupertino.dart';
import 'package:flutter/material.dart';
import '../../l10n/strings.dart';
import '../../models/watch_face.dart';
import '../../theme/ios_colors.dart';

/// Ultra Modular digital dial renderer.
class UltraModularDial extends StatelessWidget {
  final WatchFace face;
  final double size;
  final DateTime time;

  const UltraModularDial({
    super.key,
    required this.face,
    required this.size,
    required this.time,
  });

  @override
  Widget build(BuildContext context) {
    final hour = time.hour.toString().padLeft(2, '0');
    final min = time.minute.toString().padLeft(2, '0');
    final sec = time.second.toString().padLeft(2, '0');
    final night = face.nightMode;
    final textColor = night ? IosColors.nightModeRed : face.primaryColor;
    final mutedNight = IosColors.nightModeRed.withValues(alpha: 0.67);

    return Padding(
      padding: EdgeInsets.all(size * 0.08),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Row(
            mainAxisAlignment: MainAxisAlignment.spaceBetween,
            children: [
              Flexible(
                child: Text(
                  face.bezelStyle == BezelStyle.incline
                      ? Strings.current.incline42
                      : Strings.current.north124,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: TextStyle(
                    color: textColor,
                    fontSize: size * 0.05,
                    fontWeight: FontWeight.w700,
                    letterSpacing: 0.5,
                  ),
                ),
              ),
              const SizedBox(width: 4),
              Text(
                Strings.current.message182M,
                style: TextStyle(
                  color: night ? mutedNight : IosColors.secondaryLabel,
                  fontSize: size * 0.05,
                  fontWeight: FontWeight.w600,
                ),
              ),
            ],
          ),
          const Spacer(),
          Center(
            child: FittedBox(
              fit: BoxFit.scaleDown,
              child: Row(
                mainAxisAlignment: MainAxisAlignment.center,
                crossAxisAlignment: CrossAxisAlignment.baseline,
                textBaseline: TextBaseline.alphabetic,
                children: [
                  Text(
                    '$hour:$min',
                    style: TextStyle(
                      color: textColor,
                      fontSize: size * 0.26,
                      fontWeight: FontWeight.w800,
                      letterSpacing: -1.5,
                    ),
                  ),
                  SizedBox(width: size * 0.02),
                  Text(
                    sec,
                    style: TextStyle(
                      color: night ? mutedNight : IosColors.secondaryLabel,
                      fontSize: size * 0.11,
                      fontWeight: FontWeight.w700,
                    ),
                  ),
                ],
              ),
            ),
          ),
          const Spacer(),
          Container(
            height: size * 0.22,
            padding: EdgeInsets.symmetric(horizontal: size * 0.04),
            decoration: BoxDecoration(
              color: night
                  ? IosColors.nightModeRed.withValues(alpha: 0.13)
                  : IosColors.secondarySystemBackground,
              borderRadius: BorderRadius.circular(size * 0.06),
              border: night
                  ? Border.all(
                      color: IosColors.nightModeRed.withValues(alpha: 0.27),
                    )
                  : null,
            ),
            child: Row(
              children: [
                Icon(
                  CupertinoIcons.flame_fill,
                  color: night ? IosColors.nightModeRed : IosColors.activityRed,
                  size: size * 0.09,
                ),
                SizedBox(width: size * 0.02),
                Expanded(
                  child: Column(
                    mainAxisAlignment: MainAxisAlignment.center,
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        Strings.current.activity2,
                        style: TextStyle(
                          color: night
                              ? IosColors.nightModeRed
                              : IosColors.activityRed,
                          fontSize: size * 0.045,
                          fontWeight: FontWeight.w700,
                        ),
                      ),
                      Text(
                        Strings.current.message620800Kcal,
                        style: TextStyle(
                          color: night ? Colors.white : IosColors.label,
                          fontSize: size * 0.055,
                          fontWeight: FontWeight.w600,
                        ),
                      ),
                    ],
                  ),
                ),
              ],
            ),
          ),
        ],
      ),
    );
  }
}

/// Classic Modular digital dial renderer.
class ModularDial extends StatelessWidget {
  final WatchFace face;
  final double size;
  final DateTime time;

  const ModularDial({
    super.key,
    required this.face,
    required this.size,
    required this.time,
  });

  @override
  Widget build(BuildContext context) {
    final hour = time.hour.toString().padLeft(2, '0');
    final min = time.minute.toString().padLeft(2, '0');

    return Padding(
      padding: EdgeInsets.all(size * 0.08),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Row(
            mainAxisAlignment: MainAxisAlignment.spaceBetween,
            children: [
              Flexible(
                child: Text(
                  Strings.current.today,
                  overflow: TextOverflow.ellipsis,
                  maxLines: 1,
                  style: TextStyle(
                    color: face.primaryColor,
                    fontSize: size * 0.065,
                    fontWeight: FontWeight.w700,
                  ),
                ),
              ),
              const SizedBox(width: 4),
              Text(
                '$hour:$min',
                style: TextStyle(
                  color: IosColors.label,
                  fontSize: size * 0.13,
                  fontWeight: FontWeight.w800,
                ),
              ),
            ],
          ),
          SizedBox(height: size * 0.03),
          Container(
            padding: EdgeInsets.all(size * 0.035),
            decoration: BoxDecoration(
              color: IosColors.secondarySystemBackground,
              borderRadius: BorderRadius.circular(size * 0.05),
            ),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  Strings.current.message1930Meeting,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: TextStyle(
                    color: face.primaryColor,
                    fontSize: size * 0.055,
                    fontWeight: FontWeight.w700,
                  ),
                ),
                Text(
                  Strings.current.watchSync,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: size * 0.05,
                  ),
                ),
              ],
            ),
          ),
          SizedBox(height: size * 0.03),
          Container(
            padding: EdgeInsets.all(size * 0.035),
            decoration: BoxDecoration(
              color: IosColors.secondarySystemBackground,
              borderRadius: BorderRadius.circular(size * 0.05),
            ),
            child: Row(
              children: [
                Icon(
                  CupertinoIcons.heart_fill,
                  color: IosColors.systemRed,
                  size: size * 0.08,
                ),
                SizedBox(width: size * 0.02),
                Expanded(
                  child: Text(
                    Strings.current.message72Bpm5Minago,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(
                      color: IosColors.label,
                      fontSize: size * 0.05,
                      fontWeight: FontWeight.w600,
                    ),
                  ),
                ),
              ],
            ),
          ),
        ],
      ),
    );
  }
}

/// Nike Bounce stacked digital dial renderer.
class NikeDial extends StatelessWidget {
  final WatchFace face;
  final double size;
  final DateTime time;

  const NikeDial({
    super.key,
    required this.face,
    required this.size,
    required this.time,
  });

  @override
  Widget build(BuildContext context) {
    final hour = (time.hour % 12 == 0 ? 12 : time.hour % 12).toString().padLeft(
      2,
      '0',
    );
    final min = time.minute.toString().padLeft(2, '0');
    final digitStyle = TextStyle(
      fontSize: size * 0.36,
      fontWeight: FontWeight.w900,
      height: 0.88,
      fontStyle: FontStyle.italic,
      letterSpacing: -2,
    );

    return Center(
      child: Column(
        mainAxisAlignment: MainAxisAlignment.center,
        children: [
          Text(hour, style: digitStyle.copyWith(color: face.primaryColor)),
          Text(min, style: digitStyle.copyWith(color: Colors.white)),
        ],
      ),
    );
  }
}

/// Corner complications overlay badges for WatchFaceView.
class WatchFaceComplicationsOverlay extends StatelessWidget {
  final WatchFace face;
  final double size;

  const WatchFaceComplicationsOverlay({
    super.key,
    required this.face,
    required this.size,
  });

  static const _slotAlignments = {
    ComplicationSlot.topLeft: Alignment.topLeft,
    ComplicationSlot.topRight: Alignment.topRight,
    ComplicationSlot.bottomLeft: Alignment.bottomLeft,
    ComplicationSlot.bottomRight: Alignment.bottomRight,
  };

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: EdgeInsets.all(size * 0.07),
      child: Stack(
        children: [
          for (final entry in _slotAlignments.entries)
            if (face.complications[entry.key] case final item?)
              Align(
                alignment: entry.value,
                child: _ComplicationBadge(face: face, size: size, item: item),
              ),
        ],
      ),
    );
  }
}

class _ComplicationBadge extends StatelessWidget {
  final WatchFace face;
  final double size;
  final ComplicationItem item;

  const _ComplicationBadge({
    required this.face,
    required this.size,
    required this.item,
  });

  @override
  Widget build(BuildContext context) {
    final night = face.nightMode;
    return Container(
      width: size * 0.17,
      height: size * 0.17,
      decoration: BoxDecoration(
        color: night
            ? IosColors.nightModeRed.withValues(alpha: 0.2)
            : IosColors.secondarySystemBackground.withValues(alpha: 0.4),
        shape: BoxShape.circle,
        border: Border.all(
          color: night
              ? IosColors.nightModeRed.withValues(alpha: 0.4)
              : IosColors.label.withValues(alpha: 0.2),
          width: 0.8,
        ),
      ),
      child: Icon(
        item.icon,
        size: size * 0.08,
        color: night ? IosColors.nightModeRed : item.tintColor,
      ),
    );
  }
}
