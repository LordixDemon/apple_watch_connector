import 'dart:math' as math;
import 'package:flutter/cupertino.dart';
import '../../../l10n/strings.dart';
import '../../../models/custom_face_design.dart';
import '../../../services/native_face_controls.dart';
import '../../../services/native_face_gallery.dart';
import '../../../theme/ios_colors.dart';

/// Represents a native watchOS 26.2 Parmesan token (pigment or numeral script)
/// loaded directly from `photos_26_2.json`.
final class WatchOsStudioOption {
  final String token;
  final String label;
  final Color? swatchColor;
  final Color? secondarySwatchColor;
  final Color? tertiarySwatchColor;

  const WatchOsStudioOption({
    required this.token,
    required this.label,
    this.swatchColor,
    this.secondarySwatchColor,
    this.tertiarySwatchColor,
  });
}

/// Loads all verified watchOS 26.2 `time-color` pigments (186), `style-color`
/// pigments (up to 184 per style, or 6 for Tritone), and `numerals` scripts (15)
/// from the firmware profile in `NativeFaceGallery`.
abstract final class WatchOsStudioCatalog {
  static const _family = 'bundle:com.apple.NTKParmesanFaceBundle';

  static List<WatchOsStudioOption> timeColors(String locale) {
    final profile = NativeFaceGallery.profile(_family);
    if (profile != null) {
      for (final control in profile.controls) {
        if (control.path.isNotEmpty && control.path.last == 'time-color') {
          final group = control.groups['*'];
          if (group != null && group.labels.isNotEmpty) {
            return [
              for (final token in group.labels.keys)
                WatchOsStudioOption(
                  token: token,
                  label: group.title(token, locale),
                  swatchColor: StudioTimeColorOption.previewColorFor(token),
                ),
            ];
          }
        }
      }
    }
    return [
      for (final c in StudioTimeColorOption.curated)
        WatchOsStudioOption(
          token: c.token,
          label: c.label(locale),
          swatchColor: c.previewColor,
        ),
    ];
  }

  static List<WatchOsStudioOption> styleColors(
    String photoStyle,
    String locale,
  ) {
    if (photoStyle == 'natural' ||
        photoStyle == 'original' ||
        photoStyle == 'bw') {
      return const [];
    }
    final profile = NativeFaceGallery.profile(_family);
    if (profile != null) {
      for (final control in profile.controls) {
        if (control.path.isNotEmpty && control.path.last == 'style-color') {
          final group = control.groups[photoStyle];
          if (group != null && group.labels.isNotEmpty) {
            return [
              for (final token in group.labels.keys)
                _buildStyleOption(
                  photoStyle: photoStyle,
                  token: token,
                  label: group.title(token, locale),
                ),
            ];
          }
        }
      }
    }
    if (photoStyle == 'tritone') {
      return [
        for (var i = 1; i <= 6; i++)
          _buildStyleOption(
            photoStyle: photoStyle,
            token: 'tritone.tritone-0$i',
            label: 'Tritone $i',
          ),
      ];
    }
    return [
      for (final c in StudioTimeColorOption.curated)
        if (!c.isGlass)
          WatchOsStudioOption(
            token: c.token,
            label: c.label(locale),
            swatchColor: c.previewColor,
          ),
    ];
  }

  static WatchOsStudioOption _buildStyleOption({
    required String photoStyle,
    required String token,
    required String label,
  }) {
    if (photoStyle == 'tritone' || token.startsWith('tritone.')) {
      final (c1, c2, c3) = StudioTimeColorOption.tritoneColorsFor(token);
      return WatchOsStudioOption(
        token: token,
        label: label,
        swatchColor: c1,
        secondarySwatchColor: c2,
        tertiarySwatchColor: c3,
      );
    }
    if (photoStyle == 'duotone' && token.contains(' & ')) {
      final (c1, c2) = StudioTimeColorOption.duotoneColorsFor(token);
      return WatchOsStudioOption(
        token: token,
        label: label,
        swatchColor: c1,
        secondarySwatchColor: c2,
      );
    }
    return WatchOsStudioOption(
      token: token,
      label: label,
      swatchColor: StudioTimeColorOption.previewColorFor(token),
    );
  }

  static List<WatchOsStudioOption> numerals(String locale) {
    final profile = NativeFaceGallery.profile(_family);
    final tokens = profile?.options['numerals'];
    if (profile != null && tokens != null && tokens.isNotEmpty) {
      return [
        for (final token in tokens)
          WatchOsStudioOption(
            token: token,
            label: profile.valueTitle('numerals', token, locale) ?? token,
          ),
      ];
    }
    return const [
      WatchOsStudioOption(token: 'style 1', label: 'Arabic, Western'),
      WatchOsStudioOption(token: 'style 2', label: 'Arabic, Eastern'),
      WatchOsStudioOption(token: 'style 3', label: 'Devanagari'),
      WatchOsStudioOption(token: 'style 4', label: 'Bangla'),
    ];
  }

  static String labelForToken(
    List<WatchOsStudioOption> options,
    String? token,
  ) {
    if (token == null || token.isEmpty) return '';
    for (final opt in options) {
      if (opt.token == token) return opt.label;
    }
    return token.split('.').last;
  }
}

/// Opens a searchable watchOS 26.2 picker modal for all 186 time colors,
/// 184 style colors, or 15 numeral scripts.
Future<String?> showWatchOsOptionPickerSheet(
  BuildContext context, {
  required String title,
  required List<WatchOsStudioOption> options,
  required String? selectedToken,
}) {
  return showCupertinoModalPopup<String>(
    context: context,
    builder: (_) => _WatchOsOptionPickerSheet(
      title: title,
      options: options,
      selectedToken: selectedToken,
    ),
  );
}

class _WatchOsOptionPickerSheet extends StatefulWidget {
  final String title;
  final List<WatchOsStudioOption> options;
  final String? selectedToken;

  const _WatchOsOptionPickerSheet({
    required this.title,
    required this.options,
    required this.selectedToken,
  });

  @override
  State<_WatchOsOptionPickerSheet> createState() =>
      _WatchOsOptionPickerSheetState();
}

class _WatchOsOptionPickerSheetState extends State<_WatchOsOptionPickerSheet> {
  String _query = '';

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final q = _query.trim().toLowerCase();
    final filtered = q.isEmpty
        ? widget.options
        : [
            for (final o in widget.options)
              if (o.label.toLowerCase().contains(q) ||
                  o.token.toLowerCase().contains(q))
                o,
          ];
    final screenH = MediaQuery.sizeOf(context).height;
    final bottomInset = MediaQuery.viewInsetsOf(context).bottom;
    final availableH = math.max(200.0, screenH - bottomInset - 24.0);
    final maxH = math.min(screenH * 0.72, availableH);

    return Padding(
      padding: EdgeInsets.only(bottom: bottomInset),
      child: Container(
        height: maxH,
        decoration: const BoxDecoration(
          color: IosColors.secondarySystemBackground,
          borderRadius: BorderRadius.vertical(top: Radius.circular(20)),
        ),
        child: SafeArea(
          top: false,
          child: Column(
            children: [
              const SizedBox(height: 8),
              Container(
                width: 36,
                height: 4,
                decoration: BoxDecoration(
                  color: const Color(0x55FFFFFF),
                  borderRadius: BorderRadius.circular(2),
                ),
              ),
              Padding(
                padding: const EdgeInsets.fromLTRB(16, 10, 12, 8),
                child: Row(
                  children: [
                    Expanded(
                      child: Text(
                        '${widget.title} (${widget.options.length})',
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
                      padding: const EdgeInsets.symmetric(horizontal: 8),
                      minimumSize: const Size(32, 32),
                      onPressed: () => Navigator.of(context).pop(),
                      child: Text(
                        s.cancel,
                        style: const TextStyle(color: IosColors.systemOrange),
                      ),
                    ),
                  ],
                ),
              ),
              if (widget.options.length > 10)
                Padding(
                  padding: const EdgeInsets.fromLTRB(16, 0, 16, 10),
                  child: CupertinoSearchTextField(
                    placeholder: s.nativeFaceSearch,
                    onChanged: (v) => setState(() => _query = v),
                  ),
                ),
              Expanded(
                child: filtered.isEmpty
                    ? Center(
                        child: Text(
                          s.noMatchingItems,
                          style: const TextStyle(
                            color: IosColors.secondaryLabel,
                          ),
                        ),
                      )
                    : ListView.separated(
                        itemCount: filtered.length,
                        separatorBuilder: (_, _) => const DecoratedBox(
                          decoration: BoxDecoration(
                            border: Border(
                              bottom: BorderSide(
                                color: IosColors.hairlineBorder,
                                width: 0.5,
                              ),
                            ),
                          ),
                          child: SizedBox(height: 0.5),
                        ),
                        itemBuilder: (_, idx) {
                          final opt = filtered[idx];
                          final active = opt.token == widget.selectedToken;
                          return CupertinoButton(
                            padding: const EdgeInsets.symmetric(
                              horizontal: 16,
                              vertical: 11,
                            ),
                            onPressed: () =>
                                Navigator.of(context).pop(opt.token),
                            child: Row(
                              children: [
                                if (opt.swatchColor != null) ...[
                                  _buildSwatch(opt, active),
                                  const SizedBox(width: 12),
                                ],
                                Expanded(
                                  child: Text(
                                    opt.label,
                                    maxLines: 1,
                                    overflow: TextOverflow.ellipsis,
                                    style: TextStyle(
                                      color: active
                                          ? IosColors.systemOrange
                                          : IosColors.label,
                                      fontSize: 15,
                                      fontWeight: active
                                          ? FontWeight.w700
                                          : FontWeight.w400,
                                    ),
                                  ),
                                ),
                                if (active)
                                  const Icon(
                                    CupertinoIcons.checkmark_alt,
                                    size: 18,
                                    color: IosColors.systemOrange,
                                  ),
                              ],
                            ),
                          );
                        },
                      ),
              ),
            ],
          ),
        ),
      ),
    );
  }

  Widget _buildSwatch(WatchOsStudioOption opt, bool active) {
    final c1 = opt.swatchColor!;
    final c2 = opt.secondarySwatchColor;
    final c3 = opt.tertiarySwatchColor;
    Gradient? gradient;
    if (c2 != null && c3 != null) {
      gradient = LinearGradient(
        begin: Alignment.topLeft,
        end: Alignment.bottomRight,
        colors: [c1, c2, c3],
        stops: const [0.0, 0.5, 1.0],
      );
    } else if (c2 != null) {
      gradient = LinearGradient(
        begin: Alignment.topLeft,
        end: Alignment.bottomRight,
        colors: [c1, c1, c2, c2],
        stops: const [0.0, 0.5, 0.5, 1.0],
      );
    }
    return Container(
      width: 24,
      height: 24,
      decoration: BoxDecoration(
        shape: BoxShape.circle,
        color: gradient == null ? c1 : null,
        gradient: gradient,
        border: Border.all(
          color: active ? IosColors.systemOrange : const Color(0x66FFFFFF),
          width: active ? 2.2 : 1.0,
        ),
      ),
    );
  }
}

/// Helper to read localized control group title cleanly.
String? studioControlLabel(
  Map<String, String> labels,
  String locale,
) => NativeFaceControl.localized(labels, locale);
