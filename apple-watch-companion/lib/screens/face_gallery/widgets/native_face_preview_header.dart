import 'dart:typed_data';
import 'package:flutter/cupertino.dart';
import '../../../controllers/native_face_transient_preview.dart';
import '../../../l10n/strings.dart';
import '../../../services/native_configured_previews.dart';
import '../../../services/native_face_gallery.dart';
import '../../../theme/ios_colors.dart';
import '../../../widgets/watch_face_border_frame.dart';
import '../native_face_preview.dart';

/// Live face preview header shared between NativeFaceEditorScreen and NativeFaceCreationScreen.
class NativeFacePreviewHeader extends StatelessWidget {
  final NativeFaceTemplate template;
  final NativeFaceTransientPreview preview;
  final double previewWidth;
  final EdgeInsetsGeometry padding;
  final TextStyle captionStyle;
  final EdgeInsetsGeometry hintPadding;
  final String? monogramText;
  final Map<String, dynamic>? complicationCatalog;
  final Uint8List? photoBytes;
  final bool showDescription;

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
    this.monogramText,
    this.complicationCatalog,
    this.photoBytes,
    this.showDescription = true,
  });

  @override
  Widget build(BuildContext context) {
    final locale = Strings.of(context).localeName;
    final description = showDescription ? template.description(locale) : null;
    return Padding(
      padding: padding,
      child: ListenableBuilder(
        listenable: preview,
        builder: (context, _) {
          final config = preview.configuration;
          final effectiveConfig = config ?? template.defaultConfiguration;
          final configKey = template.requiresPhotos
              ? null
              : identical(effectiveConfig, template.defaultConfiguration)
              ? template.defaultConfigurationKey
              : NativeConfiguredPreviews.keyFor(
                  template.family,
                  effectiveConfig,
                );
          return Column(
            children: [
              WatchFaceBorderFrame.fromScreenWidth(
                screenWidth: previewWidth,
                child: NativeFacePreview(
                  template: template,
                  configuration: config,
                  configurationKey: configKey,
                  width: previewWidth,
                  clipRounded: false,
                  monogramText: monogramText,
                  complicationCatalog: complicationCatalog,
                  photoBytes: photoBytes,
                ),
              ),
              const SizedBox(height: 12),
              NativeFacePreviewCaption(
                template: template,
                configuration: config,
                configurationKey: configKey,
                style: captionStyle,
              ),
              if (description != null && description.isNotEmpty)
                Padding(
                  padding: const EdgeInsets.fromLTRB(20, 8, 20, 4),
                  child: Text(
                    description,
                    textAlign: TextAlign.center,
                    style: const TextStyle(
                      color: IosColors.secondaryLabel,
                      fontSize: 13,
                      height: 1.35,
                    ),
                  ),
                )
              else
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
          );
        },
      ),
    );
  }
}
