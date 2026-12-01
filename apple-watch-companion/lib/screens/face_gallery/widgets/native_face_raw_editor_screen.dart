import 'dart:convert';
import 'package:flutter/cupertino.dart';
import '../../../l10n/strings.dart';
import '../../../services/native_watch_face_archive.dart';
import '../../../theme/ios_colors.dart';
import '../native_face_presentation.dart';

/// Opens a full-screen monospace JSON editor for the raw NTK configuration dictionary.
Future<Map<String, dynamic>?> showNativeFaceRawEditor(
  BuildContext context, {
  required Map<String, dynamic> baseConfig,
}) => Navigator.of(context).push<Map<String, dynamic>>(
  CupertinoPageRoute(
    builder: (_) => _NativeFaceRawEditorPage(baseConfig: baseConfig),
  ),
);

class _NativeFaceRawEditorPage extends StatefulWidget {
  final Map<String, dynamic> baseConfig;

  const _NativeFaceRawEditorPage({required this.baseConfig});

  @override
  State<_NativeFaceRawEditorPage> createState() =>
      _NativeFaceRawEditorPageState();
}

class _NativeFaceRawEditorPageState extends State<_NativeFaceRawEditorPage> {
  late final TextEditingController _json = TextEditingController(
    text: const JsonEncoder.withIndent('  ').convert(widget.baseConfig),
  );

  @override
  void dispose() {
    _json.dispose();
    super.dispose();
  }

  Future<void> _save() async {
    try {
      final value = jsonDecode(_json.text);
      if (value is! Map<String, dynamic> ||
          NativeWatchFaceArchive.familyIdentity(value) !=
              NativeWatchFaceArchive.familyIdentity(widget.baseConfig)) {
        throw const FormatException('Invalid face family.');
      }
      Navigator.pop(context, value);
    } catch (error) {
      if (mounted) await showFaceFileError(context, error);
    }
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: CupertinoNavigationBar(
        backgroundColor: IosColors.barBackground,
        border: const Border(
          bottom: BorderSide(color: IosColors.hairlineBorder, width: 0.5),
        ),
        middle: Text(
          s.nativeFaceConfiguration,
          maxLines: 1,
          overflow: TextOverflow.ellipsis,
        ),
        trailing: CupertinoButton(
          padding: EdgeInsets.zero,
          minimumSize: const Size(44, 44),
          onPressed: _save,
          child: Text(
            s.save,
            style: const TextStyle(fontWeight: FontWeight.w600),
          ),
        ),
      ),
      child: SafeArea(
        child: Padding(
          padding: const EdgeInsets.all(12),
          child: CupertinoTextField(
            controller: _json,
            maxLines: null,
            expands: true,
            textAlignVertical: TextAlignVertical.top,
            style: const TextStyle(
              fontFamily: 'monospace',
              color: IosColors.label,
              fontSize: 13,
            ),
          ),
        ),
      ),
    );
  }
}
