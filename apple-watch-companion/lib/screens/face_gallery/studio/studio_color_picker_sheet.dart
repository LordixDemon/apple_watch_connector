import 'dart:math' as math;
import 'package:flutter/cupertino.dart';
import 'package:flutter/services.dart';
import '../../../l10n/strings.dart';
import '../../../theme/ios_colors.dart';

/// Opens a full HSV + HEX modal color picker sheet so the user can pick ANY of
/// 16.7 million RGB colors for canvases, bezels, emblems, text, or outlines.
Future<int?> showStudioColorPickerSheet(
  BuildContext context, {
  required String title,
  required int initialColorValue,
}) {
  return showCupertinoModalPopup<int>(
    context: context,
    builder: (_) => _StudioColorPickerSheet(
      title: title,
      initialColor: Color(initialColorValue),
    ),
  );
}

class _StudioColorPickerSheet extends StatefulWidget {
  final String title;
  final Color initialColor;

  const _StudioColorPickerSheet({
    required this.title,
    required this.initialColor,
  });

  @override
  State<_StudioColorPickerSheet> createState() =>
      _StudioColorPickerSheetState();
}

class _StudioColorPickerSheetState extends State<_StudioColorPickerSheet> {
  late HSVColor _hsv;
  late TextEditingController _hexCtrl;

  static const _quickSwatches = [
    Color(0xFF000000),
    Color(0xFFFFFFFF),
    Color(0xFFFF3B30),
    Color(0xFFFF6B1A),
    Color(0xFFFFCC00),
    Color(0xFF30D158),
    Color(0xFF00F0FF),
    Color(0xFF0A84FF),
    Color(0xFF5E5CE6),
    Color(0xFFBF5AF2),
    Color(0xFFFF2D78),
    Color(0xFFE5C17B),
  ];

  @override
  void initState() {
    super.initState();
    _hsv = HSVColor.fromColor(widget.initialColor);
    _hexCtrl = TextEditingController(text: _formatHex(_hsv.toColor()));
  }

  @override
  void dispose() {
    _hexCtrl.dispose();
    super.dispose();
  }

  static String _formatHex(Color c) {
    final rgb = c.toARGB32() & 0x00FFFFFF;
    return '#${rgb.toRadixString(16).padLeft(6, '0').toUpperCase()}';
  }

  void _setHsv(HSVColor next) {
    setState(() {
      _hsv = next;
      final hex = _formatHex(next.toColor());
      if (_hexCtrl.text.trim().toUpperCase() != hex) {
        _hexCtrl.value = TextEditingValue(
          text: hex,
          selection: TextSelection.collapsed(offset: hex.length),
        );
      }
    });
  }

  void _onHexChanged(String raw) {
    final cleaned = raw.replaceAll(RegExp(r'[\s#]'), '');
    if (cleaned.length != 6) return;
    final parsed = int.tryParse(cleaned, radix: 16);
    if (parsed == null) return;
    setState(() {
      _hsv = HSVColor.fromColor(Color(0xFF000000 | parsed));
    });
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final currentColor = _hsv.toColor();
    final screenH = MediaQuery.sizeOf(context).height;
    final bottomInset = MediaQuery.viewInsetsOf(context).bottom;
    final maxH = math.max(200.0, screenH - bottomInset - 24.0);

    return Padding(
      padding: EdgeInsets.only(bottom: bottomInset),
      child: ConstrainedBox(
        constraints: BoxConstraints(maxHeight: maxH),
        child: Container(
          decoration: const BoxDecoration(
            color: IosColors.secondarySystemBackground,
            borderRadius: BorderRadius.vertical(top: Radius.circular(20)),
          ),
          child: SafeArea(
            top: false,
            child: SingleChildScrollView(
              padding: const EdgeInsets.fromLTRB(18, 12, 18, 18),
              child: Column(
                mainAxisSize: MainAxisSize.min,
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Center(
                    child: Container(
                      width: 36,
                      height: 4,
                      margin: const EdgeInsets.only(bottom: 10),
                      decoration: BoxDecoration(
                        color: const Color(0x55FFFFFF),
                        borderRadius: BorderRadius.circular(2),
                      ),
                    ),
                  ),
                  Row(
                    children: [
                      Container(
                        width: 28,
                        height: 28,
                        decoration: BoxDecoration(
                          color: currentColor,
                          shape: BoxShape.circle,
                          border: Border.all(
                            color: const Color(0x88FFFFFF),
                            width: 1.5,
                          ),
                        ),
                      ),
                      const SizedBox(width: 10),
                      Expanded(
                        child: Text(
                          widget.title,
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: const TextStyle(
                            color: IosColors.label,
                            fontSize: 16,
                            fontWeight: FontWeight.w700,
                          ),
                        ),
                      ),
                      CupertinoButton(
                        padding: const EdgeInsets.symmetric(horizontal: 10),
                        minimumSize: const Size(32, 32),
                        onPressed: () => Navigator.of(
                          context,
                        ).pop(currentColor.toARGB32()),
                        child: Text(
                          s.nativeFaceImportDone,
                          style: const TextStyle(
                            color: IosColors.systemOrange,
                            fontWeight: FontWeight.w700,
                          ),
                        ),
                      ),
                    ],
                  ),
                  const SizedBox(height: 12),

                  // 2D Saturation / Value Picker Pad
                  LayoutBuilder(
                    builder: (context, constraints) {
                      final padW = constraints.maxWidth;
                      const padH = 160.0;
                      void updateFromLocal(Offset pos) {
                        if (padW <= 0) return;
                        final sat = (pos.dx / padW).clamp(0.0, 1.0);
                        final val = (1.0 - pos.dy / padH).clamp(0.0, 1.0);
                        _setHsv(_hsv.withSaturation(sat).withValue(val));
                      }

                      return GestureDetector(
                        onPanDown: (d) => updateFromLocal(d.localPosition),
                        onPanUpdate: (d) => updateFromLocal(d.localPosition),
                        child: ClipRRect(
                          borderRadius: BorderRadius.circular(12),
                          child: SizedBox(
                            width: padW,
                            height: padH,
                            child: CustomPaint(
                              painter: _SvPadPainter(
                                hue: _hsv.hue,
                                saturation: _hsv.saturation,
                                value: _hsv.value,
                              ),
                            ),
                          ),
                        ),
                      );
                    },
                  ),
                  const SizedBox(height: 14),

                  // Rainbow Hue Slider
                  LayoutBuilder(
                    builder: (context, constraints) {
                      final barW = constraints.maxWidth;
                      void updateHue(Offset pos) {
                        if (barW <= 0) return;
                        const pad = 11.0;
                        final usable = math.max(1.0, barW - pad * 2);
                        final t = ((pos.dx - pad) / usable).clamp(0.0, 1.0);
                        final h = t * 360.0;
                        _setHsv(_hsv.withHue(h >= 360.0 ? 359.9 : h));
                      }

                      return GestureDetector(
                        onPanDown: (d) => updateHue(d.localPosition),
                        onPanUpdate: (d) => updateHue(d.localPosition),
                        child: SizedBox(
                          width: barW,
                          height: 28,
                          child: CustomPaint(
                            painter: _HueBarPainter(hue: _hsv.hue),
                          ),
                        ),
                      );
                    },
                  ),
                  const SizedBox(height: 14),

                  // HEX input + live HSV readout (wraps cleanly at 320dp & 2x scale)
                  SizedBox(
                    width: double.infinity,
                    child: Wrap(
                      spacing: 10,
                      runSpacing: 8,
                      crossAxisAlignment: WrapCrossAlignment.center,
                      alignment: WrapAlignment.spaceBetween,
                      children: [
                        Row(
                          mainAxisSize: MainAxisSize.min,
                          children: [
                            const Text(
                              'HEX',
                              style: TextStyle(
                                color: IosColors.secondaryLabel,
                                fontSize: 13,
                                fontWeight: FontWeight.w600,
                              ),
                            ),
                            const SizedBox(width: 8),
                            SizedBox(
                              width: 120,
                              child: CupertinoTextField(
                                controller: _hexCtrl,
                                maxLength: 9,
                                placeholder: '#FF6B1A',
                                inputFormatters: [
                                  FilteringTextInputFormatter.allow(
                                    RegExp(r'[#0-9a-fA-F\s]'),
                                  ),
                                ],
                                style: const TextStyle(
                                  color: IosColors.label,
                                  fontSize: 14,
                                  fontWeight: FontWeight.w600,
                                  letterSpacing: 1.0,
                                ),
                                decoration: BoxDecoration(
                                  color: IosColors.tertiarySystemBackground,
                                  borderRadius: BorderRadius.circular(8),
                                ),
                                onChanged: _onHexChanged,
                              ),
                            ),
                          ],
                        ),
                        Text(
                          'H:${_hsv.hue.round()}° S:${(_hsv.saturation * 100).round()}% V:${(_hsv.value * 100).round()}%',
                          style: const TextStyle(
                            color: IosColors.secondaryLabel,
                            fontSize: 11,
                          ),
                        ),
                      ],
                    ),
                  ),
                  const SizedBox(height: 12),

                  // Quick Swatches
                  Wrap(
                    spacing: 8,
                    runSpacing: 8,
                    children: [
                      for (final c in _quickSwatches)
                        GestureDetector(
                          onTap: () => _setHsv(HSVColor.fromColor(c)),
                          child: Container(
                            width: 26,
                            height: 26,
                            decoration: BoxDecoration(
                              shape: BoxShape.circle,
                              color: c,
                              border: Border.all(
                                color: c.toARGB32() == currentColor.toARGB32()
                                    ? IosColors.systemOrange
                                    : const Color(0x55FFFFFF),
                                width: c.toARGB32() == currentColor.toARGB32()
                                    ? 2.2
                                    : 1.0,
                              ),
                            ),
                          ),
                        ),
                    ],
                  ),
                ],
              ),
            ),
          ),
        ),
      ),
    );
  }
}

class _SvPadPainter extends CustomPainter {
  final double hue;
  final double saturation;
  final double value;

  final Paint _hueFillPaint = Paint();
  final Paint _valueFillPaint = Paint();
  final Paint _innerRingPaint = Paint()
    ..style = PaintingStyle.stroke
    ..strokeWidth = 2.5
    ..color = const Color(0xFFFFFFFF);
  final Paint _outerRingPaint = Paint()
    ..style = PaintingStyle.stroke
    ..strokeWidth = 1.0
    ..color = const Color(0xAA000000);

  _SvPadPainter({
    required this.hue,
    required this.saturation,
    required this.value,
  });

  static const _valueGradient = LinearGradient(
    begin: Alignment.topCenter,
    end: Alignment.bottomCenter,
    colors: [Color(0x00000000), Color(0xFF000000)],
  );

  @override
  void paint(Canvas canvas, Size size) {
    final rect = Offset.zero & size;
    final pureHue = HSVColor.fromAHSV(1.0, hue, 1.0, 1.0).toColor();
    _hueFillPaint.shader = LinearGradient(
      colors: [const Color(0xFFFFFFFF), pureHue],
    ).createShader(rect);
    canvas.drawRect(rect, _hueFillPaint);

    _valueFillPaint.shader = _valueGradient.createShader(rect);
    canvas.drawRect(rect, _valueFillPaint);

    final center = Offset(saturation * size.width, (1.0 - value) * size.height);
    canvas.drawCircle(center, 9, _innerRingPaint);
    canvas.drawCircle(center, 10.5, _outerRingPaint);
  }

  @override
  bool shouldRepaint(covariant _SvPadPainter old) =>
      old.hue != hue || old.saturation != saturation || old.value != value;
}

class _HueBarPainter extends CustomPainter {
  final double hue;

  final Paint _barPaint = Paint();
  final Paint _thumbFillPaint = Paint();
  final Paint _thumbStrokePaint = Paint()
    ..style = PaintingStyle.stroke
    ..strokeWidth = 2.5
    ..color = const Color(0xFFFFFFFF);

  _HueBarPainter({required this.hue});

  static const _hueGradient = LinearGradient(
    colors: [
      Color(0xFFFF0000),
      Color(0xFFFFFF00),
      Color(0xFF00FF00),
      Color(0xFF00FFFF),
      Color(0xFF0000FF),
      Color(0xFFFF00FF),
      Color(0xFFFF0000),
    ],
    stops: [0.0, 0.167, 0.333, 0.5, 0.667, 0.833, 1.0],
  );

  @override
  void paint(Canvas canvas, Size size) {
    final barRect = Rect.fromLTWH(0, 6, size.width, size.height - 12);
    final rrect = RRect.fromRectAndRadius(barRect, const Radius.circular(8));
    _barPaint.shader = _hueGradient.createShader(barRect);
    canvas.drawRRect(rrect, _barPaint);

    const pad = 11.0;
    final usable = math.max(0.0, size.width - pad * 2);
    final x = pad + (hue / 360.0).clamp(0.0, 1.0) * usable;
    final center = Offset(x, size.height * 0.5);
    _thumbFillPaint.color = HSVColor.fromAHSV(1.0, hue, 1.0, 1.0).toColor();
    canvas.drawCircle(center, 11, _thumbFillPaint);
    canvas.drawCircle(center, 11, _thumbStrokePaint);
  }

  @override
  bool shouldRepaint(covariant _HueBarPainter old) => old.hue != hue;
}
