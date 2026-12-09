import 'dart:math' as math;
import 'package:flutter/cupertino.dart';
import '../../l10n/strings.dart';
import '../../models/health_dashboard.dart';
import '../../theme/health_colors.dart';
import '../../theme/ios_colors.dart';
import 'health_primitives.dart';

/// Apple-Health-inspired ECG recording card with medical millimeter grid,
/// peak-preserving 512 Hz voltage trace, classification badge, and recording picker.
class EcgSectionCard extends StatefulWidget {
  final List<EcgRecord> recordings;

  const EcgSectionCard({super.key, required this.recordings});

  @override
  State<EcgSectionCard> createState() => _EcgSectionCardState();
}

class _EcgSectionCardState extends State<EcgSectionCard> {
  int _selectedIndex = 0;

  static Color _classificationColor(int code) => switch (code) {
    3 => IosColors.systemGreen, // Sinus Rhythm
    4 || 8 || 9 => IosColors.systemRed, // Atrial Fibrillation
    5 || 6 || 7 || 10 => IosColors.systemOrange, // High / Low HR
    _ => IosColors.secondaryLabel, // Inconclusive / Poor / Unclassified
  };

  @override
  Widget build(BuildContext context) {
    if (widget.recordings.isEmpty) return const SizedBox.shrink();
    final s = Strings.of(context);
    final idx = _selectedIndex.clamp(0, widget.recordings.length - 1);
    final ecg = widget.recordings[idx];
    final badgeColor = _classificationColor(ecg.classificationCode);
    final durationSec = math.max(
      0,
      ((ecg.endMs - ecg.startMs) / 1000.0).round(),
    );

    return HealthSectionCard(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            mainAxisAlignment: MainAxisAlignment.spaceBetween,
            children: [
              Expanded(
                child: HealthSectionTitle(s.healthEcgSection, maxLines: 1),
              ),
              const SizedBox(width: 8),
              Text(
                HealthFormat.dateTime(ecg.startMs),
                style: const TextStyle(
                  color: IosColors.secondaryLabel,
                  fontSize: 11,
                ),
              ),
            ],
          ),
          const SizedBox(height: 10),
          Wrap(
            spacing: 8,
            runSpacing: 8,
            crossAxisAlignment: WrapCrossAlignment.center,
            children: [
              Container(
                padding: const EdgeInsets.symmetric(
                  horizontal: 10,
                  vertical: 5,
                ),
                decoration: BoxDecoration(
                  color: badgeColor.withValues(alpha: 0.16),
                  borderRadius: BorderRadius.circular(999),
                  border: Border.all(
                    color: badgeColor.withValues(alpha: 0.45),
                  ),
                ),
                child: Row(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Icon(
                      CupertinoIcons.waveform_path_ecg,
                      color: badgeColor,
                      size: 14,
                    ),
                    const SizedBox(width: 6),
                    Flexible(
                      child: Text(
                        HealthUnits.of(s.localeName).localizeEcgClassification(
                          ecg.classificationCode,
                          ecg.classificationLabel,
                        ),
                        style: TextStyle(
                          color: badgeColor,
                          fontSize: 12,
                          fontWeight: FontWeight.w700,
                        ),
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                      ),
                    ),
                  ],
                ),
              ),
              if (ecg.averageHeartRateBpm != null)
                Text(
                  '${ecg.averageHeartRateBpm!.round()} ${s.bpm}',
                  style: const TextStyle(
                    color: IosColors.label,
                    fontSize: 15,
                    fontWeight: FontWeight.w800,
                  ),
                ),
              Text(
                '${s.healthEcgLeadLabel(ecg.samplingFrequencyHz.round().toString())}'
                '${durationSec > 0 ? ' · $durationSec ${HealthUnits.of(s.localeName).sec}' : ''}',
                style: const TextStyle(
                  color: IosColors.secondaryLabel,
                  fontSize: 11,
                ),
              ),
            ],
          ),
          if (ecg.waveformUv.length >= 2) ...[
            const SizedBox(height: 12),
            ClipRRect(
              borderRadius: BorderRadius.circular(12),
              child: Container(
                height: 118,
                width: double.infinity,
                decoration: BoxDecoration(
                  color: HealthColors.ecgPaperBackground,
                  borderRadius: BorderRadius.circular(12),
                  border: Border.all(
                    color: IosColors.systemRed.withValues(alpha: 0.28),
                  ),
                ),
                child: CustomPaint(
                  painter: _EcgWaveformPainter(samplesUv: ecg.waveformUv),
                ),
              ),
            ),
          ],
          if (widget.recordings.length > 1) ...[
            const SizedBox(height: 10),
            SingleChildScrollView(
              scrollDirection: Axis.horizontal,
              child: Row(
                children: [
                  for (var i = 0; i < widget.recordings.length; i++) ...[
                    if (i > 0) const SizedBox(width: 6),
                    CupertinoButton(
                      padding: const EdgeInsets.symmetric(
                        horizontal: 12,
                        vertical: 8,
                      ),
                      minimumSize: const Size(44, 36),
                      color: i == idx
                          ? IosColors.systemRed.withValues(alpha: 0.24)
                          : HealthColors.ecgChipInactive,
                      borderRadius: BorderRadius.circular(8),
                      onPressed: () => setState(() => _selectedIndex = i),
                      child: Text(
                        HealthFormat.dateTime(widget.recordings[i].startMs),
                        style: TextStyle(
                          color: i == idx
                              ? IosColors.label
                              : IosColors.secondaryLabel,
                          fontSize: 11,
                          fontWeight: FontWeight.w600,
                        ),
                      ),
                    ),
                  ],
                ],
              ),
            ),
          ],
        ],
      ),
    );
  }
}

class _EcgWaveformPainter extends CustomPainter {
  final List<double> samplesUv;

  final Paint _fineGridPaint = Paint()
    ..color = HealthColors.ecgGridFine
    ..strokeWidth = 0.6;
  final Paint _majorGridPaint = Paint()
    ..color = HealthColors.ecgGridMajor
    ..strokeWidth = 0.9;
  final Paint _glowPaint = Paint()
    ..color = HealthColors.ecgTraceGlow
    ..style = PaintingStyle.stroke
    ..strokeWidth = 3.2
    ..strokeJoin = StrokeJoin.round
    ..strokeCap = StrokeCap.round;
  final Paint _tracePaint = Paint()
    ..color = HealthColors.ecgTrace
    ..style = PaintingStyle.stroke
    ..strokeWidth = 1.65
    ..strokeJoin = StrokeJoin.round
    ..strokeCap = StrokeCap.round;
  final Path _wavePath = Path();

  _EcgWaveformPainter({required this.samplesUv});

  @override
  void paint(Canvas canvas, Size size) {
    if (samplesUv.length < 2 || size.width <= 0 || size.height <= 0) return;

    // Medical ECG grid: 1mm fine lines + 5mm major gridlines.
    const minorStep = 8.0;
    var col = 0;
    for (double x = 0; x <= size.width; x += minorStep, col++) {
      canvas.drawLine(
        Offset(x, 0),
        Offset(x, size.height),
        col % 5 == 0 ? _majorGridPaint : _fineGridPaint,
      );
    }
    var row = 0;
    for (double y = 0; y <= size.height; y += minorStep, row++) {
      canvas.drawLine(
        Offset(0, y),
        Offset(size.width, y),
        row % 5 == 0 ? _majorGridPaint : _fineGridPaint,
      );
    }

    var minV = samplesUv.first;
    var maxV = samplesUv.first;
    for (final v in samplesUv) {
      if (v < minV) minV = v;
      if (v > maxV) maxV = v;
    }
    final span = math.max(100.0, (maxV - minV) * 1.18);
    final mid = (minV + maxV) / 2.0;

    const padX = 6.0;
    const padY = 10.0;
    final usableW = math.max(1.0, size.width - padX * 2);
    final usableH = math.max(1.0, size.height - padY * 2);

    _wavePath.reset();
    for (var i = 0; i < samplesUv.length; i++) {
      final x = padX + (i / (samplesUv.length - 1)) * usableW;
      final norm = ((samplesUv[i] - mid) / span).clamp(-0.5, 0.5);
      final y = padY + (0.5 - norm) * usableH;
      if (i == 0) {
        _wavePath.moveTo(x, y);
      } else {
        _wavePath.lineTo(x, y);
      }
    }

    canvas.drawPath(_wavePath, _glowPaint);
    canvas.drawPath(_wavePath, _tracePaint);
  }

  @override
  bool shouldRepaint(covariant _EcgWaveformPainter oldDelegate) =>
      oldDelegate.samplesUv != samplesUv;
}
