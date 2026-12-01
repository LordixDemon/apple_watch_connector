import 'package:flutter/cupertino.dart';
import '../../../controllers/native_face_transient_preview.dart';
import '../../../l10n/strings.dart';
import '../../../services/native_face_gallery.dart';
import '../../../theme/ios_colors.dart';
import '../../../widgets/apple_watch_case_frame.dart';
import '../native_face_preview.dart';

/// Live face preview header shared between NativeFaceEditorScreen and NativeFaceCreationScreen.
class NativeFacePreviewHeader extends StatelessWidget {
  final NativeFaceTemplate template;
  final NativeFaceTransientPreview preview;
  final double previewWidth;
  final EdgeInsetsGeometry padding;
  final TextStyle captionStyle;
  final EdgeInsetsGeometry hintPadding;

  const NativeFacePreviewHeader({
    super.key,
    required this.template,
    required this.preview,
    required this.previewWidth,
    this.padding = const EdgeInsets.fromLTRB(16, 12, 16, 0),
    this.captionStyle = const TextStyle(
      color: IosColors.secondaryLabel,
      fontSize: 13,
    ),
    this.hintPadding = const EdgeInsets.only(top: 4),
  });

  @override
  Widget build(BuildContext context) {
    final finish = AppleWatchFinish.maybeOf(context);
    return Padding(
      padding: padding,
      child: ListenableBuilder(
        listenable: preview,
        builder: (context, _) => Column(
          children: [
            AppleWatchCaseFrame(
              screenWidth: previewWidth,
              finish: finish,
              showBands: true,
              child: NativeFacePreview(
                template: template,
                configuration: preview.configuration,
                width: previewWidth,
              ),
            ),
            const SizedBox(height: 12),
            NativeFacePreviewCaption(
              template: template,
              configuration: preview.configuration,
              style: captionStyle,
            ),
            Padding(
              padding: hintPadding,
              child: Text(
                Strings.current.nativeFaceStylePreviewHint,
                textAlign: TextAlign.center,
                style: const TextStyle(
                  color: IosColors.secondaryLabel,
                  fontSize: 12,
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }
}
