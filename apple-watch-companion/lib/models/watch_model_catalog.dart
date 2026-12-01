import '../l10n/strings.dart';

/// Display metadata only. Catalog membership never controls pairing or features.
final class WatchModelCatalog {
  static const _models = <String, ({String name, String caseSize, bool ultra})>{
    // Apple Watch Series 1–3
    'Watch2,6': (name: 'Apple Watch Series 1', caseSize: '38 mm', ultra: false),
    'Watch2,7': (name: 'Apple Watch Series 1', caseSize: '42 mm', ultra: false),
    'Watch2,3': (name: 'Apple Watch Series 2', caseSize: '38 mm', ultra: false),
    'Watch2,4': (name: 'Apple Watch Series 2', caseSize: '42 mm', ultra: false),
    'Watch3,1': (name: 'Apple Watch Series 3', caseSize: '38 mm', ultra: false),
    'Watch3,2': (name: 'Apple Watch Series 3', caseSize: '42 mm', ultra: false),
    'Watch3,3': (name: 'Apple Watch Series 3', caseSize: '38 mm', ultra: false),
    'Watch3,4': (name: 'Apple Watch Series 3', caseSize: '42 mm', ultra: false),
    // Apple Watch Series 4
    'Watch4,1': (name: 'Apple Watch Series 4', caseSize: '40 mm', ultra: false),
    'Watch4,2': (name: 'Apple Watch Series 4', caseSize: '44 mm', ultra: false),
    'Watch4,3': (name: 'Apple Watch Series 4', caseSize: '40 mm', ultra: false),
    'Watch4,4': (name: 'Apple Watch Series 4', caseSize: '44 mm', ultra: false),
    // Apple Watch Series 5
    'Watch5,1': (name: 'Apple Watch Series 5', caseSize: '40 mm', ultra: false),
    'Watch5,2': (name: 'Apple Watch Series 5', caseSize: '44 mm', ultra: false),
    'Watch5,3': (name: 'Apple Watch Series 5', caseSize: '40 mm', ultra: false),
    'Watch5,4': (name: 'Apple Watch Series 5', caseSize: '44 mm', ultra: false),
    // Apple Watch SE (1st gen)
    'Watch5,9': (name: 'Apple Watch SE', caseSize: '40 mm', ultra: false),
    'Watch5,10': (name: 'Apple Watch SE', caseSize: '44 mm', ultra: false),
    'Watch5,11': (name: 'Apple Watch SE', caseSize: '40 mm', ultra: false),
    'Watch5,12': (name: 'Apple Watch SE', caseSize: '44 mm', ultra: false),
    // Apple Watch Series 6
    'Watch6,1': (name: 'Apple Watch Series 6', caseSize: '40 mm', ultra: false),
    'Watch6,2': (name: 'Apple Watch Series 6', caseSize: '44 mm', ultra: false),
    'Watch6,3': (name: 'Apple Watch Series 6', caseSize: '40 mm', ultra: false),
    'Watch6,4': (name: 'Apple Watch Series 6', caseSize: '44 mm', ultra: false),
    // Apple Watch Series 7
    'Watch6,6': (name: 'Apple Watch Series 7', caseSize: '41 mm', ultra: false),
    'Watch6,7': (name: 'Apple Watch Series 7', caseSize: '45 mm', ultra: false),
    'Watch6,8': (name: 'Apple Watch Series 7', caseSize: '41 mm', ultra: false),
    'Watch6,9': (name: 'Apple Watch Series 7', caseSize: '45 mm', ultra: false),
    // Apple Watch SE (2nd gen)
    'Watch6,10': (name: 'Apple Watch SE (2nd gen)', caseSize: '40 mm', ultra: false),
    'Watch6,11': (name: 'Apple Watch SE (2nd gen)', caseSize: '44 mm', ultra: false),
    'Watch6,12': (name: 'Apple Watch SE (2nd gen)', caseSize: '40 mm', ultra: false),
    'Watch6,13': (name: 'Apple Watch SE (2nd gen)', caseSize: '44 mm', ultra: false),
    // Apple Watch Series 8 & Ultra
    'Watch6,14': (name: 'Apple Watch Series 8', caseSize: '41 mm', ultra: false),
    'Watch6,15': (name: 'Apple Watch Series 8', caseSize: '45 mm', ultra: false),
    'Watch6,16': (name: 'Apple Watch Series 8', caseSize: '41 mm', ultra: false),
    'Watch6,17': (name: 'Apple Watch Series 8', caseSize: '45 mm', ultra: false),
    'Watch6,18': (name: 'Apple Watch Ultra', caseSize: '49 mm', ultra: true),
    // Apple Watch Series 9 & Ultra 2
    'Watch7,1': (name: 'Apple Watch Series 9', caseSize: '41 mm', ultra: false),
    'Watch7,2': (name: 'Apple Watch Series 9', caseSize: '45 mm', ultra: false),
    'Watch7,3': (name: 'Apple Watch Series 9', caseSize: '41 mm', ultra: false),
    'Watch7,4': (name: 'Apple Watch Series 9', caseSize: '45 mm', ultra: false),
    'Watch7,5': (name: 'Apple Watch Ultra 2', caseSize: '49 mm', ultra: true),
    // Apple Watch Series 10
    'Watch7,8': (name: 'Apple Watch Series 10', caseSize: '42 mm', ultra: false),
    'Watch7,9': (name: 'Apple Watch Series 10', caseSize: '46 mm', ultra: false),
    'Watch7,10': (name: 'Apple Watch Series 10', caseSize: '42 mm', ultra: false),
    'Watch7,11': (name: 'Apple Watch Series 10', caseSize: '46 mm', ultra: false),
    // Apple Watch Ultra 3 & Series 11 / SE 3
    'Watch7,12': (name: 'Apple Watch Ultra 3', caseSize: '49 mm', ultra: true),
    'Watch7,13': (name: 'Apple Watch SE 3', caseSize: '40 mm', ultra: false),
    'Watch7,14': (name: 'Apple Watch SE 3', caseSize: '44 mm', ultra: false),
    'Watch7,15': (name: 'Apple Watch SE 3', caseSize: '40 mm', ultra: false),
    'Watch7,16': (name: 'Apple Watch SE 3', caseSize: '44 mm', ultra: false),
    'Watch7,17': (name: 'Apple Watch Series 11', caseSize: '42 mm', ultra: false),
    'Watch7,18': (name: 'Apple Watch Series 11', caseSize: '46 mm', ultra: false),
    'Watch7,19': (name: 'Apple Watch Series 11', caseSize: '42 mm', ultra: false),
    'Watch7,20': (name: 'Apple Watch Series 11', caseSize: '46 mm', ultra: false),
  };

  static bool isKnownProduct(String product) =>
      _models.containsKey(product.trim());

  static bool isUltraProduct(String? product) =>
      _models[(product ?? '').trim()]?.ultra ?? false;

  static String nameForProduct(String product) =>
      _models[product.trim()]?.name ??
      (product.isEmpty
          ? Strings.current.appleWatch
          : (product.startsWith('Apple Watch') ||
                    product.startsWith(Strings.current.appleWatch)
                ? product
                : '${Strings.current.appleWatch} ($product)'));

  static String caseSizeForProduct(String product) =>
      _models[product.trim()]?.caseSize ?? '—';
}
