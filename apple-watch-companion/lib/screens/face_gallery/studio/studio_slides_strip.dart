import 'package:flutter/cupertino.dart';
import '../../../l10n/strings.dart';
import '../../../services/native_face_photos.dart';
import '../../../theme/ios_colors.dart';

/// Multi-slide cycling album pill bar for Photos Studio watch faces.
class StudioSlidesStrip extends StatelessWidget {
  final int totalSlides;
  final int activeIndex;
  final ValueChanged<int> onSelectSlide;
  final VoidCallback onAddSlide;
  final VoidCallback onDeleteActiveSlide;

  const StudioSlidesStrip({
    super.key,
    required this.totalSlides,
    required this.activeIndex,
    required this.onSelectSlide,
    required this.onAddSlide,
    required this.onDeleteActiveSlide,
  });

  Widget _pill({
    required Color color,
    Border? border,
    required Widget child,
    VoidCallback? onTap,
  }) {
    final body = Container(
      padding: const EdgeInsets.symmetric(horizontal: 10),
      alignment: Alignment.center,
      decoration: BoxDecoration(
        color: color,
        borderRadius: BorderRadius.circular(14),
        border: border,
      ),
      child: child,
    );
    return onTap == null ? body : GestureDetector(onTap: onTap, child: body);
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final textScale = MediaQuery.textScalerOf(context).scale(1.0);
    final stripHeight = (30.0 * textScale).clamp(30.0, 52.0);
    return Padding(
      padding: const EdgeInsets.only(top: 8),
      child: SizedBox(
        height: stripHeight,
        child: ListView(
          scrollDirection: Axis.horizontal,
          shrinkWrap: true,
          children: [
            for (var i = 0; i < totalSlides; i++) ...[
              if (i > 0) const SizedBox(width: 6),
              if (i == activeIndex)
                _pill(
                  color: IosColors.systemOrange,
                  child: Row(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      Text(
                        '${i + 1}/$totalSlides',
                        style: const TextStyle(
                          color: Color(0xFF000000),
                          fontSize: 11,
                          fontWeight: FontWeight.w700,
                        ),
                      ),
                      if (totalSlides > 1) ...[
                        const SizedBox(width: 4),
                        GestureDetector(
                          onTap: onDeleteActiveSlide,
                          child: const Icon(
                            CupertinoIcons.xmark_circle_fill,
                            size: 14,
                            color: Color(0xCC000000),
                          ),
                        ),
                      ],
                    ],
                  ),
                )
              else
                _pill(
                  color: IosColors.secondarySystemBackground,
                  border: Border.all(color: const Color(0x33FFFFFF)),
                  onTap: () => onSelectSlide(i),
                  child: Text(
                    '${i + 1}',
                    style: const TextStyle(
                      color: IosColors.label,
                      fontSize: 11,
                      fontWeight: FontWeight.w600,
                    ),
                  ),
                ),
            ],
            if (totalSlides < NativeFacePhotos.maxPhotos) ...[
              const SizedBox(width: 6),
              _pill(
                color: IosColors.tertiarySystemBackground,
                border: Border.all(color: const Color(0x66FF9F0A), width: 0.8),
                onTap: onAddSlide,
                child: Text(
                  '+ ${s.customFaceAddSlide}',
                  style: const TextStyle(
                    color: IosColors.systemOrange,
                    fontSize: 11,
                    fontWeight: FontWeight.w700,
                  ),
                ),
              ),
            ],
          ],
        ),
      ),
    );
  }
}
