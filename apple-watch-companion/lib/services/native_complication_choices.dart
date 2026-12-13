import 'dart:convert';
import '../models/native_face_collection.dart';
import 'native_face_options.dart';
import 'native_face_gallery.dart';
import 'native_complication_presentation.dart';
import 'native_complication_visuals.dart';

typedef NativeComplicationChoice = ({String title, Map<String, dynamic> value});

/// Grouped iOS Watch.app complication picker item with localized App section
/// and genuine watchOS 26.2 complication artwork thumbnail.
final class NativeComplicationPickerItem {
  final String title;
  final String section;
  final Map<String, dynamic> value;
  final String? artworkAsset;

  const NativeComplicationPickerItem({
    required this.title,
    required this.section,
    required this.value,
    this.artworkAsset,
  });
}

/// Firmware slot descriptors rank alternative ClockKit families. If that slot
/// schema is unknown, preserve the conservative incumbent-family fallback.
abstract final class NativeComplicationChoices {
  /// Legacy ClockKit JSON need not contain a numeric type or WidgetKit
  /// descriptor. Reuse exact configurations proven in this native family/slot,
  /// including the original value after the user clears an unsaved draft.
  static List<NativeComplicationChoice> forFaceSlot(
    NativeWatchFace face,
    String slot,
    NativeFaceCollection collection, {
    Object? template,
    String Function(Map<String, dynamic>)? titleForObserved,
    bool copyValues = true,
  }) {
    final current = collection.face(face.id);
    if (current == null) return const [];
    final original = current.cachedConfiguration?['complications'];
    final incumbent = template ?? (original is Map ? original[slot] : null);
    return _choices(
      NativeFaceOptions.family(face),
      slot,
      collection,
      NativeFaceOptions.slotFamilies(face.bundle, slot, face: face),
      incumbent,
      titleForObserved,
      copyValues: copyValues,
    );
  }

  /// Drafts have no Watch UUID. Their compatibility comes from a native template
  /// slot, while every provider and opaque descriptor still comes from the Watch.
  static List<NativeComplicationChoice> forTemplateSlot(
    NativeFaceTemplate profile,
    String slot,
    NativeFaceCollection collection, {
    Object? template,
    bool copyValues = true,
  }) {
    final families = profile.slotFamilies[slot];
    if (families == null || families.isEmpty) return const [];
    return _choices(
      profile.family,
      slot,
      collection,
      families,
      template,
      null,
      copyValues: copyValues,
    );
  }

  /// Fast boolean equivalent of `pickerItemsForFaceSlot(...).isNotEmpty` with
  /// early return on the first valid built-in, catalog, or observed candidate.
  static bool hasAnyChoiceForFaceSlot(
    NativeWatchFace face,
    String slot,
    NativeFaceCollection collection, {
    Object? template,
  }) {
    final slotFamilies = NativeFaceOptions.slotFamilies(
      face.bundle,
      slot,
      face: face,
    );
    if (slotFamilies != null &&
        slotFamilies.isNotEmpty &&
        NativeComplicationVisuals.isLoaded &&
        NativeComplicationVisuals.hasPickableForFamilies(slotFamilies)) {
      return true;
    }
    final current = collection.face(face.id);
    if (current == null) return false;
    final original = current.cachedConfiguration?['complications'];
    final incumbent = template ?? (original is Map ? original[slot] : null);
    return _hasAnyChoice(
      NativeFaceOptions.family(face),
      slot,
      collection,
      slotFamilies,
      incumbent,
    );
  }

  /// Fast boolean equivalent of `pickerItemsForTemplateSlot(...).isNotEmpty`
  /// with early return on the first valid built-in, catalog, or observed candidate.
  static bool hasAnyChoiceForTemplateSlot(
    NativeFaceTemplate profile,
    String slot,
    NativeFaceCollection collection, {
    Object? template,
  }) {
    final families = profile.slotFamilies[slot];
    if (families == null || families.isEmpty) return false;
    if (NativeComplicationVisuals.isLoaded &&
        NativeComplicationVisuals.hasPickableForFamilies(families)) {
      return true;
    }
    return _hasAnyChoice(profile.family, slot, collection, families, template);
  }

  static bool _hasAnyChoice(
    String? family,
    String slot,
    NativeFaceCollection collection,
    List<int>? slotFamilies,
    Object? incumbent,
  ) {
    final catalog = collection.cachedComplicationCatalog;
    if (_hasSlotChoice(incumbent, catalog, requiredFamilies: slotFamilies)) {
      return true;
    }
    for (final observed in collection.faces) {
      final complications = observed.cachedConfiguration?['complications'];
      if (complications is! Map) continue;
      for (final entry in complications.entries) {
        final value = entry.value;
        if (slotFamilies != null &&
            value is Map<String, dynamic> &&
            value['type'] == 56 &&
            value['descriptor'] is Map) {
          final sourceFamilies = NativeFaceOptions.slotFamilies(
            observed.bundle,
            entry.key.toString(),
            face: observed,
          );
          if (sourceFamilies?.length == 1 &&
              slotFamilies.contains(sourceFamilies!.single)) {
            return true;
          }
        }
        if (slotFamilies == null &&
            (NativeFaceOptions.family(observed) != family ||
                entry.key != slot)) {
          continue;
        }
        if (_hasBundleChoice(
          entry.value,
          catalog,
          requiredFamilies: slotFamilies,
        )) {
          return true;
        }
      }
    }
    if (family != null) {
      for (final observed in collection.faces) {
        if (NativeFaceOptions.family(observed) != family) continue;
        final complications = observed.cachedConfiguration?['complications'];
        final value = complications is Map ? complications[slot] : null;
        if (value is Map<String, dynamic> && value.isNotEmpty) return true;
      }
    }
    return false;
  }

  static bool _hasBundleChoice(
    Object? template,
    Map<String, dynamic> catalog, {
    List<int>? requiredFamilies,
  }) {
    if (template is! Map<String, dynamic> ||
        template['bundle identifier'] is! String ||
        template['bundle app identifier'] is! String) {
      return false;
    }
    final extension = template['bundle identifier'] as String;
    final app = template['bundle app identifier'] as String;
    if (extension.isEmpty || app.isEmpty) return false;
    final group = catalog['BundleComplications:$extension'];
    if (group is! Map) return false;
    final original = template['bundle app complication descriptor'];
    final families =
        requiredFamilies ??
        (original is Map ? original['supportedFamilies'] : null);
    if (families is! List ||
        families.isEmpty ||
        families.any((v) => v is! int)) {
      return false;
    }
    for (final row in group.values.whereType<Map>()) {
      final descriptor = row['bundleDescriptor'];
      final supported = row['families'];
      if (descriptor is! Map<String, dynamic> ||
          descriptor['identifier'] is! String ||
          (descriptor['identifier'] as String).isEmpty ||
          supported is! List ||
          supported.any((v) => v is! int)) {
        continue;
      }
      final compatible = requiredFamilies != null
          ? families.any(supported.contains)
          : families.every(supported.contains);
      if (compatible) return true;
    }
    return false;
  }

  static bool _hasSlotChoice(
    Object? template,
    Map<String, dynamic> catalog, {
    List<int>? requiredFamilies,
  }) {
    if (_hasBundleChoice(
      template,
      catalog,
      requiredFamilies: requiredFamilies,
    )) {
      return true;
    }
    final Map original;
    if (template is! Map<String, dynamic> || template['type'] != 56) {
      if (requiredFamilies == null || requiredFamilies.isEmpty) {
        return false;
      }
      original = const {};
    } else {
      if (template['descriptor'] is! Map) return false;
      original = template['descriptor'] as Map;
    }
    if (requiredFamilies != null) {
      if (requiredFamilies.isEmpty) return false;
      for (final group in catalog.entries) {
        if (!group.key.startsWith('WidgetComplications:') ||
            group.value is! Map) {
          continue;
        }
        for (final value in (group.value as Map).values) {
          if (value is! Map<String, dynamic> ||
              value['descriptor'] is! Map<String, dynamic> ||
              value['families'] is! List) {
            continue;
          }
          final supported = value['families'] as List;
          if (!requiredFamilies.any(supported.contains)) continue;
          final descriptor = value['descriptor'] as Map<String, dynamic>;
          if (descriptor['containerBundleIdentifier'] is String &&
              descriptor['kind'] is String &&
              descriptor['extensionBundleIdentifier'] is String) {
            return true;
          }
        }
      }
      return false;
    }
    final rows = <Map<String, dynamic>>[];
    Map<String, dynamic>? incumbent;
    for (final group in catalog.entries) {
      if (!group.key.startsWith('WidgetComplications:') ||
          group.value is! Map) {
        continue;
      }
      for (final value in (group.value as Map).values) {
        if (value is Map<String, dynamic> &&
            value['descriptor'] is Map<String, dynamic> &&
            value['families'] is List) {
          rows.add(value);
          if (incumbent == null) {
            final descriptor = value['descriptor'] as Map;
            if (descriptor['kind'] == original['kind'] &&
                descriptor['containerBundleIdentifier'] ==
                    original['containerBundleIdentifier'] &&
                descriptor['extensionBundleIdentifier'] ==
                    original['extensionBundleIdentifier']) {
              incumbent = value;
            }
          }
        }
      }
    }
    final families = incumbent?['families'];
    if (families is! List ||
        families.isEmpty ||
        families.any((v) => v is! int)) {
      return false;
    }
    for (final row in rows) {
      final supported = row['families'] as List;
      if (!families.every(supported.contains)) continue;
      final descriptor = row['descriptor'] as Map<String, dynamic>;
      if (descriptor['containerBundleIdentifier'] is String &&
          descriptor['kind'] is String &&
          descriptor['extensionBundleIdentifier'] is String) {
        return true;
      }
    }
    return false;
  }

  /// Grouped iOS Watch.app picker items for an installed Watch face slot,
  /// merging Watch-observed providers with verified watchOS 26.2 built-ins.
  static List<NativeComplicationPickerItem> pickerItemsForFaceSlot(
    NativeWatchFace face,
    String slot,
    NativeFaceCollection collection, {
    Object? template,
    String Function(Map<String, dynamic>)? titleForObserved,
    String locale = 'en',
  }) {
    final observed = forFaceSlot(
      face,
      slot,
      collection,
      template: template,
      titleForObserved: titleForObserved,
    );
    final slotFamilies = NativeFaceOptions.slotFamilies(
      face.bundle,
      slot,
      face: face,
    );
    return _mergePickerItems(
      observed,
      slotFamilies: slotFamilies,
      incumbent: template,
      catalog: collection.cachedComplicationCatalog,
      locale: locale,
    );
  }

  /// Grouped iOS Watch.app picker items for a new face creation draft slot,
  /// merging Watch-observed providers with verified watchOS 26.2 built-ins.
  static List<NativeComplicationPickerItem> pickerItemsForTemplateSlot(
    NativeFaceTemplate profile,
    String slot,
    NativeFaceCollection collection, {
    Object? template,
    String locale = 'en',
  }) {
    final families = profile.slotFamilies[slot];
    if (families == null || families.isEmpty) return const [];
    final observed = forTemplateSlot(
      profile,
      slot,
      collection,
      template: template,
    );
    return _mergePickerItems(
      observed,
      slotFamilies: families,
      incumbent: template,
      catalog: collection.cachedComplicationCatalog,
      locale: locale,
    );
  }

  static List<NativeComplicationPickerItem> _mergePickerItems(
    List<NativeComplicationChoice> observed, {
    required List<int>? slotFamilies,
    required Object? incumbent,
    required Map<String, dynamic> catalog,
    required String locale,
  }) {
    final presentation = NativeComplicationPresentation.forCatalog(catalog);
    final items = <NativeComplicationPickerItem>[];
    final seenIds = <String>{};
    final coveredBuiltins = <String>{};

    for (final choice in observed) {
      final key = _identity(choice.value);
      if (!seenIds.add(key)) continue;
      final matched = NativeComplicationVisuals.matchConfiguration(
        choice.value,
      );
      if (matched != null) {
        coveredBuiltins.add(matched.id);
      }
      final section =
          matched?.sectionTitle(locale) ??
          NativeComplicationVisuals.sectionTitleForConfiguration(
            choice.value,
            locale,
          );
      items.add(
        NativeComplicationPickerItem(
          title: choice.title,
          section: section,
          value: choice.value,
          artworkAsset: matched?.thumbnailAsset,
        ),
      );
    }

    if (slotFamilies != null &&
        slotFamilies.isNotEmpty &&
        NativeComplicationVisuals.isLoaded) {
      for (final builtin in NativeComplicationVisuals.pickableForFamilies(
        slotFamilies,
      )) {
        final wire = builtin.wire;
        if (wire == null) continue;
        if (coveredBuiltins.contains(builtin.id)) continue;
        final source =
            incumbent is Map<String, dynamic> &&
                presentation.sameConfiguration(wire, incumbent)
            ? incumbent
            : wire;
        final key = _identity(source);
        if (!seenIds.add(key)) continue;
        final copy = _deepCopyMap(source);
        items.add(
          NativeComplicationPickerItem(
            title: builtin.title(locale),
            section: builtin.sectionTitle(locale),
            value: copy,
            artworkAsset: builtin.thumbnailAsset,
          ),
        );
      }
    }

    items.sort((a, b) {
      final secCmp = a.section.toLowerCase().compareTo(b.section.toLowerCase());
      if (secCmp != 0) return secCmp;
      return a.title.toLowerCase().compareTo(b.title.toLowerCase());
    });
    return List.unmodifiable(items);
  }

  static List<NativeComplicationChoice> _choices(
    String? family,
    String slot,
    NativeFaceCollection collection,
    List<int>? slotFamilies,
    Object? incumbent,
    String Function(Map<String, dynamic>)? titleForObserved, {
    bool copyValues = true,
  }) {
    final catalog = collection.cachedComplicationCatalog;
    final presentation = NativeComplicationPresentation.forCatalog(catalog);
    final result = <String, NativeComplicationChoice>{};
    final groups = <String, List<Map<String, dynamic>>>{};
    void add(Map<String, dynamic> value, String title) {
      // Equivalent catalog settings should mark the received incumbent, not
      // replace its archive with a new donation UUID just by opening the picker.
      final source =
          incumbent is Map<String, dynamic> &&
              presentation.sameConfiguration(value, incumbent)
          ? incumbent
          : value;
      final key = _identity(source);
      final group = groups.putIfAbsent(_pickerGroup(source), () => []);
      if (result.containsKey(key) ||
          group.any(
            (choice) => presentation.sameConfiguration(choice, source),
          )) {
        return;
      }
      final stored = copyValues ? _deepCopyMap(source) : source;
      result[key] = (title: title, value: stored);
      group.add(stored);
    }

    for (final choice in forSlot(
      incumbent,
      catalog,
      requiredFamilies: slotFamilies,
      copyValues: false,
    )) {
      add(choice.value, choice.title);
    }
    // A legacy inventory identifies an extension, not its containing app.
    // Learn that relationship only from configurations received from this Watch.
    // Firmware-proven slot families permit using an observed provider from a
    // different face; without them keep the same-family/same-slot fallback.
    for (final observed in collection.faces) {
      final complications = observed.cachedConfiguration?['complications'];
      if (complications is! Map) continue;
      for (final entry in complications.entries) {
        final value = entry.value;
        if (slotFamilies != null &&
            value is Map<String, dynamic> &&
            value['type'] == 56 &&
            value['descriptor'] is Map) {
          final sourceFamilies = NativeFaceOptions.slotFamilies(
            observed.bundle,
            entry.key.toString(),
            face: observed,
          );
          // A single-family native source slot proves where this exact received
          // widget was used. Ranked alternatives alone do not prove which family
          // its provider supports, so they cannot authorize cross-slot reuse.
          if (sourceFamilies?.length == 1 &&
              slotFamilies.contains(sourceFamilies!.single)) {
            add(
              value,
              presentation.title(
                value,
                faceId: observed.id,
                slot: entry.key.toString(),
              ),
            );
          }
        }
        if (slotFamilies == null &&
            (NativeFaceOptions.family(observed) != family ||
                entry.key != slot)) {
          continue;
        }
        for (final choice in forBundleSlot(
          entry.value,
          catalog,
          requiredFamilies: slotFamilies,
          copyValues: false,
        )) {
          add(choice.value, choice.title);
        }
      }
    }
    if (family != null) {
      for (final observed in collection.faces) {
        if (NativeFaceOptions.family(observed) != family) continue;
        final complications = observed.cachedConfiguration?['complications'];
        final value = complications is Map ? complications[slot] : null;
        if (value is! Map<String, dynamic> || value.isEmpty) continue;
        add(
          value,
          titleForObserved?.call(value) ??
              presentation.title(value, faceId: observed.id, slot: slot),
        );
      }
    }
    final choices = result.values.toList()
      ..sort((a, b) => a.title.compareTo(b.title));
    return List.unmodifiable(choices);
  }

  static Map<String, dynamic> _deepCopyMap(Map<String, dynamic> value) =>
      <String, dynamic>{
        for (final entry in value.entries) entry.key: _deepCopy(entry.value),
      };

  static Object? _deepCopy(Object? value) => switch (value) {
    Map map => <String, dynamic>{
      for (final entry in map.entries)
        entry.key.toString(): _deepCopy(entry.value),
    },
    List list => [for (final item in list) _deepCopy(item)],
    _ => value,
  };

  static String _identity(Map<String, dynamic> value) {
    Object? ordered(Object? item) {
      if (item is Map<String, dynamic>) {
        return <String, dynamic>{
          for (final key in item.keys.toList()..sort()) key: ordered(item[key]),
        };
      }
      if (item is List) return item.map(ordered).toList();
      return item;
    }

    return jsonEncode(ordered(value));
  }

  // Compare re-archived intents only within the exact same provider/settings
  // group. Large inventories should not parse unrelated provider archives.
  static String _pickerGroup(Map<String, dynamic> value) {
    final descriptor = value['descriptor'];
    if (descriptor is! Map<String, dynamic> ||
        descriptor['intent'] is! String) {
      return _identity(value);
    }
    return _identity({
      ...value,
      'descriptor': Map<String, dynamic>.from(descriptor)..remove('intent'),
    });
  }

  /// NTKBundleComplication's JSON shape is different from WidgetKit's.
  /// Keep the actual provider/app identity and replace only the received
  /// CLKComplicationDescriptor. Its userInfo is provider-owned opaque data.
  static List<NativeComplicationChoice> forBundleSlot(
    Object? template,
    Map<String, dynamic> catalog, {
    List<int>? requiredFamilies,
    bool copyValues = true,
  }) {
    if (template is! Map<String, dynamic> ||
        template['bundle identifier'] is! String ||
        template['bundle app identifier'] is! String) {
      return const [];
    }
    final extension = template['bundle identifier'] as String;
    final app = template['bundle app identifier'] as String;
    if (extension.isEmpty || app.isEmpty) return const [];
    final group = catalog['BundleComplications:$extension'];
    if (group is! Map) return const [];
    final original = template['bundle app complication descriptor'];
    final families =
        requiredFamilies ??
        (original is Map ? original['supportedFamilies'] : null);
    if (families is! List ||
        families.isEmpty ||
        families.any((v) => v is! int)) {
      return const [];
    }
    final result = <NativeComplicationChoice>[];
    for (final row in group.values.whereType<Map>()) {
      final descriptor = row['bundleDescriptor'];
      final supported = row['families'];
      if (descriptor is! Map<String, dynamic> ||
          descriptor['identifier'] is! String ||
          (descriptor['identifier'] as String).isEmpty ||
          supported is! List ||
          supported.any((v) => v is! int)) {
        continue;
      }
      final compatible = requiredFamilies != null
          ? families.any(supported.contains)
          : families.every(supported.contains);
      if (!compatible) continue;
      final value = copyValues
          ? (_deepCopyMap(template)
              ..['bundle app complication descriptor'] = _deepCopyMap(
                descriptor,
              ))
          : <String, dynamic>{
              ...template,
              'bundle app complication descriptor': descriptor,
            };
      result.add((
        title:
            (row['name'] ??
                    descriptor['displayName'] ??
                    descriptor['identifier'])
                .toString(),
        value: value,
      ));
    }
    result.sort((a, b) => a.title.compareTo(b.title));
    return List.unmodifiable(result);
  }

  static List<NativeComplicationChoice> forSlot(
    Object? template,
    Map<String, dynamic> catalog, {
    List<int>? requiredFamilies,
    bool copyValues = true,
  }) {
    final bundleChoices = forBundleSlot(
      template,
      catalog,
      requiredFamilies: requiredFamilies,
      copyValues: copyValues,
    );
    if (template is! Map<String, dynamic> || template['type'] != 56) {
      if (requiredFamilies == null || requiredFamilies.isEmpty) {
        return bundleChoices;
      }
      // NTKWidgetComplication's native JSON shape, also observed on the Watch.
      // Only received descriptors and firmware-proven slot families are used.
      template = <String, dynamic>{
        'type': 56,
        'descriptor': <String, dynamic>{},
      };
    }
    if (template['descriptor'] is! Map) return bundleChoices;
    final original = template['descriptor'] as Map;
    final rows = <Map<String, dynamic>>[];
    for (final group in catalog.entries) {
      if (!group.key.startsWith('WidgetComplications:') ||
          group.value is! Map) {
        continue;
      }
      for (final value in (group.value as Map).values) {
        if (value is Map<String, dynamic> &&
            value['descriptor'] is Map<String, dynamic> &&
            value['families'] is List) {
          rows.add(value);
        }
      }
    }
    final incumbent = rows.where((row) {
      final descriptor = row['descriptor'] as Map;
      return descriptor['kind'] == original['kind'] &&
          descriptor['containerBundleIdentifier'] ==
              original['containerBundleIdentifier'] &&
          descriptor['extensionBundleIdentifier'] ==
              original['extensionBundleIdentifier'];
    }).firstOrNull;
    final families = requiredFamilies ?? incumbent?['families'];
    if (families is! List ||
        families.isEmpty ||
        families.any((v) => v is! int)) {
      return bundleChoices;
    }
    final result = <NativeComplicationChoice>[...bundleChoices];
    for (final row in rows) {
      final supported = row['families'] as List;
      final compatible = requiredFamilies != null
          ? families.any(supported.contains)
          : families.every(supported.contains);
      if (!compatible) continue;
      final descriptor = row['descriptor'] as Map<String, dynamic>;
      final app = descriptor['containerBundleIdentifier'];
      if (app is! String ||
          descriptor['kind'] is! String ||
          descriptor['extensionBundleIdentifier'] is! String) {
        continue;
      }
      final value = copyValues
          ? (_deepCopyMap(template)
              ..['app'] = app
              ..['extension'] = app
              ..['descriptor'] = _deepCopyMap(descriptor))
          : <String, dynamic>{
              ...template,
              'app': app,
              'extension': app,
              'descriptor': descriptor,
            };
      result.add((
        title: (row['name'] ?? descriptor['kind']).toString(),
        value: value,
      ));
    }
    result.sort((a, b) => a.title.compareTo(b.title));
    return List.unmodifiable(result);
  }
}
