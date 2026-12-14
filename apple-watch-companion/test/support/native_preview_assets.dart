import 'package:flutter/services.dart';
import 'package:apple_watch_companion/services/native_preview_catalog.dart';

Future<NativePreviewIndex>? _cachedIndex;
Future<Map<String, String>>? _cachedAllAssets;
Future<Map<String, String>>? _cachedShard00Entries;

/// Loads and caches the root sharded preview index once per test isolate.
Future<NativePreviewIndex> nativePreviewIndex() => _cachedIndex ??= () async {
  return NativePreviewIndex.decode(
    Uint8List.sublistView(await rootBundle.load(nativePreviewManifestAsset)),
  );
}();

/// Offline test traversal; production deliberately never flattens the catalog.
/// Memoized once per test isolate and returned as an unmodifiable map.
Future<Map<String, String>> allNativePreviewAssets() =>
    _cachedAllAssets ??= () async {
      final index = await nativePreviewIndex();
      final entries = <String, String>{...index.entries};
      for (final shard in index.shards.values) {
        entries.addAll(
          decodeNativePreviewShard(
            NativePreviewShardRequest(
              shard,
              Uint8List.sublistView(await rootBundle.load(shard.asset)),
            ),
          ),
        );
      }
      return Map<String, String>.unmodifiable(entries);
    }();

Future<Map<String, String>> _shard00Entries() =>
    _cachedShard00Entries ??= () async {
      final index = await nativePreviewIndex();
      if (index.shards.isEmpty) {
        return Map<String, String>.unmodifiable(index.entries);
      }
      final shard = index.shards['00'] ?? index.shards.values.first;
      return Map<String, String>.unmodifiable(
        decodeNativePreviewShard(
          NativePreviewShardRequest(
            shard,
            Uint8List.sublistView(await rootBundle.load(shard.asset)),
          ),
        ),
      );
    }();

/// Returns a single `.nfp` indexed preview asset path by reading only shard
/// `00`, avoiding full 256-shard parsing in fast unit and performance tests.
Future<String> sampleIndexedPreviewAsset() async {
  final samples = await sampleIndexedPreviewAssets(1);
  return samples.first;
}

/// Returns up to [count] distinct `.nfp` indexed preview asset paths, reading
/// shard `00` first and only consulting additional shards if [count] exceeds
/// the `.nfp` frames available in shard `00`.
Future<List<String>> sampleIndexedPreviewAssets(int count) async {
  if (count <= 0) return const [];
  final result = <String>[];
  final seen = <String>{};

  void collect(Iterable<String> assets) {
    for (final asset in assets) {
      if (asset.endsWith('.nfp') && seen.add(asset)) {
        result.add(asset);
        if (result.length >= count) return;
      }
    }
  }

  collect((await _shard00Entries()).values);
  if (result.length >= count) {
    return List<String>.unmodifiable(result);
  }

  final index = await nativePreviewIndex();
  for (final entry in index.shards.entries) {
    if (entry.key == '00') continue;
    final shardEntries = decodeNativePreviewShard(
      NativePreviewShardRequest(
        entry.value,
        Uint8List.sublistView(await rootBundle.load(entry.value.asset)),
      ),
    );
    collect(shardEntries.values);
    if (result.length >= count) break;
  }

  if (result.length < count) {
    throw StateError(
      'Requested $count indexed .nfp assets, but only found ${result.length}.',
    );
  }
  return List<String>.unmodifiable(result);
}
