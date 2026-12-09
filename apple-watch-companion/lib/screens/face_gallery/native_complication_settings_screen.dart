import 'dart:convert';
import 'package:flutter/cupertino.dart';
import '../../l10n/strings.dart';
import '../../services/native_intent_parameters.dart';
import '../../services/native_intent_variants.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_nav_bar.dart';
import 'native_face_value_picker.dart';

/// A local draft only. The caller verifies pair/epoch before retaining it;
/// its ordinary Apply/Add path still requires native ACK and readback.
class NativeComplicationSettingsScreen extends StatefulWidget {
  final String title;
  final Map<String, dynamic> value;
  final NativeIntentParameters? parameters;
  final NativeIntentVariants? variants;
  const NativeComplicationSettingsScreen({
    super.key,
    required this.title,
    required this.value,
    this.parameters,
    this.variants,
  }) : assert((parameters == null) != (variants == null));
  @override
  State<NativeComplicationSettingsScreen> createState() =>
      _NativeComplicationSettingsScreenState();
}

class _NativeComplicationSettingsScreenState
    extends State<NativeComplicationSettingsScreen> {
  late final _inputs = {
    for (final p
        in widget.parameters?.durations ?? const <NativeIntentDuration>[])
      p.name: TextEditingController(
        text: p.seconds == p.seconds.truncateToDouble()
            ? p.seconds.toStringAsFixed(0)
            : '${p.seconds}',
      ),
  };
  late final _selected = Map<String, String>.from(
    widget.variants?.initial ?? const {},
  );
  bool get _valid => widget.variants?.accepts(_selected) ?? (_values != null);
  Map<String, double>? get _values {
    final result = <String, double>{};
    for (final p
        in widget.parameters?.durations ?? const <NativeIntentDuration>[]) {
      final value = double.tryParse(_inputs[p.name]!.text.trim());
      if (value == null || !p.accepts(value)) return null;
      result[p.name] = value;
    }
    return result;
  }

  @override
  void dispose() {
    for (final input in _inputs.values) {
      input.dispose();
    }
    super.dispose();
  }

  void _save() {
    if (widget.variants case final variants?) {
      if (_valid) Navigator.of(context).pop(variants.update(_selected));
      return;
    }
    final values = _values;
    if (values == null) return;
    final result = jsonDecode(jsonEncode(widget.value)) as Map<String, dynamic>;
    (result['descriptor'] as Map)['intent'] = widget.parameters!.update(values);
    Navigator.of(context).pop(result);
  }

  Future<void> _chooseVariant(String field) async {
    final variants = widget.variants!;
    final options = variants.options(field, _selected);
    final before = Map<String, String>.from(_selected);
    final navigator = Navigator.of(context);
    final selected = await navigator.push<String>(
      CupertinoPageRoute(
        builder: (_) => NativeFaceValuePicker(
          title: NativeIntentVariants.fieldTitle(field),
          selected: _selected[field] ?? '',
          values: options.map((o) => o.value).toList(),
          label: (value) => options.singleWhere((o) => o.value == value).label,
        ),
      ),
    );
    if (!mounted) return;
    if (selected == null || !options.any((o) => o.value == selected)) {
      return;
    }
    final next = {...before, field: selected};
    if (!variants.accepts(next)) return;
    setState(() {
      _selected[field] = selected;
    });
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(
        title: widget.title,
        trailing: CupertinoButton(
          padding: EdgeInsets.zero,
          minimumSize: const Size(44, 44),
          onPressed: _valid ? _save : null,
          child: Text(
            s.save,
            style: const TextStyle(fontWeight: FontWeight.w600),
          ),
        ),
      ),
      child: SafeArea(
        child: ListView(
          padding: const EdgeInsets.symmetric(vertical: 12),
          children: [
            if (widget.variants case final variants?)
              IosListSection(
                children: [
                  for (final field in variants.fields)
                    IosListTile(
                      title: NativeIntentVariants.fieldTitle(field),
                      trailingText: variants.label(field, _selected),
                      onTap: variants.options(field, _selected).length > 1
                          ? () => _chooseVariant(field)
                          : null,
                    ),
                ],
              ),
            for (final p
                in widget.parameters?.durations ??
                    const <NativeIntentDuration>[])
              Padding(
                padding: const EdgeInsets.fromLTRB(16, 8, 16, 8),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Padding(
                      padding: const EdgeInsets.only(left: 4, bottom: 8),
                      child: Text(
                        s.nativeIntentParameterSeconds(p.title),
                        style: const TextStyle(
                          color: IosColors.secondaryLabel,
                          fontSize: 13,
                        ),
                      ),
                    ),
                    CupertinoTextField(
                      controller: _inputs[p.name],
                      style: const TextStyle(
                        color: IosColors.label,
                        fontSize: 17,
                      ),
                      padding: const EdgeInsets.all(14),
                      decoration: BoxDecoration(
                        color: IosColors.secondaryGroupedBackground,
                        borderRadius: BorderRadius.circular(12),
                        border: Border.all(
                          color: IosColors.separator,
                          width: 0.5,
                        ),
                      ),
                      keyboardType: const TextInputType.numberWithOptions(
                        decimal: true,
                      ),
                      onChanged: (_) => setState(() {}),
                    ),
                  ],
                ),
              ),
            if (!_valid)
              Padding(
                padding: const EdgeInsets.fromLTRB(20, 8, 20, 4),
                child: Text(
                  s.nativeIntentParameterInvalid,
                  style: const TextStyle(
                    color: IosColors.systemRed,
                    fontSize: 13,
                  ),
                ),
              ),
            Padding(
              padding: const EdgeInsets.fromLTRB(20, 8, 20, 16),
              child: Text(
                s.nativeIntentLocalDraft,
                style: const TextStyle(
                  color: IosColors.secondaryLabel,
                  fontSize: 13,
                  height: 1.35,
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }
}
