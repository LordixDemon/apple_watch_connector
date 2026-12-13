import 'dart:async';
import 'dart:ui' as ui;
import 'package:flutter/foundation.dart';
import 'package:flutter/painting.dart';
import 'package:flutter/services.dart';
import 'native_component_preview_codec.dart';
import 'native_component_previews.dart';
import 'native_preview_decode_queue.dart';
import 'native_preview_worker_pool.dart';

@immutable
final class NativeComponentPreviewImage
    extends ImageProvider<NativeComponentPreviewImage> {
  const NativeComponentPreviewImage(this.request, {required this.cacheWidth});
  final NativeComponentPreviewRequest request;
  final int cacheWidth;
  static final _programs = <String, Uint8List>{};
  static final _loading = <String, Future<Uint8List>>{};
  static int _bytes = 0;
  static final _workerMicros = <int>[];
  static int _errors = 0;
  static Map<String, num> get profileMetrics {
    final values = _workerMicros.toList()..sort();
    return {
      'decodes': values.length,
      'errors': _errors,
      'workerP95Ms': values.isEmpty
          ? 0
          : values[((values.length - 1) * .95).round()] / 1000,
      'workerMaxMs': values.isEmpty ? 0 : values.last / 1000,
      'compressedProgramBytes': _bytes,
      'compressedProgramEntries': _programs.length,
      'queuePeak': NativePreviewDecodeQueue.shared.peak,
      'queuePending': NativePreviewDecodeQueue.shared.pending,
      'queueActive': NativePreviewDecodeQueue.shared.active,
    };
  }

  static final _path = RegExp(
    r'^assets/native_faces/component_previews/([a-f0-9]{64})\.nfc$',
  );
  @override
  Future<NativeComponentPreviewImage> obtainKey(
    ImageConfiguration configuration,
  ) => SynchronousFuture(this);
  @override
  ImageStreamCompleter loadImage(
    NativeComponentPreviewImage key,
    ImageDecoderCallback decode,
  ) {
    final completer = _CancellableComponentCompleter();
    _load(completer);
    return completer;
  }

  Future<void> _load(
    _CancellableComponentCompleter completer, {
    int attempt = 0,
  }) async {
    try {
      final info = await NativePreviewDecodeQueue.shared.run(
        () async {
          final match = _path.firstMatch(request.asset);
          if (match == null || cacheWidth < 1 || cacheWidth > 1024) {
            throw const FormatException('Invalid native component image key.');
          }
          final program = await _program(request.asset);
          if (!completer.isStillNeeded) {
            throw const NativePreviewCancelledException();
          }
          final watch = kProfileMode ? (Stopwatch()..start()) : null;
          final pixels = await NativePreviewWorkerPool.shared.decodeComponent(
            data: program,
            digest: match.group(1)!,
            colors: request.colors,
            targetWidth: cacheWidth,
            trustedDigest: true,
          );
          if (watch != null && _workerMicros.length < 10000) {
            _workerMicros.add(watch.elapsedMicroseconds);
          }
          if (!completer.isStillNeeded) {
            throw const NativePreviewCancelledException();
          }
          final buffer = await ui.ImmutableBuffer.fromUint8List(pixels.rgba);
          ui.ImageDescriptor? descriptor;
          ui.Codec? codec;
          try {
            descriptor = ui.ImageDescriptor.raw(
              buffer,
              width: pixels.width,
              height: pixels.height,
              pixelFormat: ui.PixelFormat.rgba8888,
            );
            final target = cacheWidth.clamp(1, pixels.width);
            codec = target == pixels.width
                ? await descriptor.instantiateCodec()
                : await descriptor.instantiateCodec(targetWidth: target);
            final frame = await codec.getNextFrame();
            return ImageInfo(
              image: frame.image,
              scale: 1,
              debugLabel: request.asset,
            );
          } finally {
            codec?.dispose();
            descriptor?.dispose();
            buffer.dispose();
          }
        },
        shouldRun: () => completer.isStillNeeded,
        prioritize: true,
      );
      if (completer.isDisposed) {
        info.dispose();
        PaintingBinding.instance.imageCache.evict(this);
        return;
      }
      completer.deliver(info);
    } on NativePreviewCancelledException catch (error, stack) {
      if (completer.hasActiveListeners) {
        if (attempt < 3) {
          unawaited(_load(completer, attempt: attempt + 1));
          return;
        }
        PaintingBinding.instance.imageCache.evict(this);
        completer.fail(error, stack);
        return;
      }
      PaintingBinding.instance.imageCache.evict(this);
    } catch (error, stack) {
      if (kProfileMode) _errors++;
      scheduleMicrotask(() => PaintingBinding.instance.imageCache.evict(this));
      if (!completer.isDisposed) {
        completer.fail(error, stack);
      }
    }
  }

  static Future<Uint8List> _program(String asset) async {
    final cached = _programs.remove(asset);
    if (cached != null) {
      _programs[asset] = cached;
      return cached;
    }
    return _loading.putIfAbsent(asset, () async {
      try {
        final data = Uint8List.sublistView(await rootBundle.load(asset));
        if (data.length > NativeComponentPreviewCodec.maxEncodedBytes) {
          throw const FormatException('Native component program exceeded.');
        }
        if (data.length <= 6 * 1024 * 1024) {
          while (_programs.isNotEmpty &&
              (_programs.length >= 48 ||
                  _bytes + data.length > 6 * 1024 * 1024)) {
            _bytes -= _programs.remove(_programs.keys.first)!.length;
          }
          _programs[asset] = data;
          _bytes += data.length;
        }
        return data;
      } finally {
        _loading.remove(asset);
      }
    });
  }

  @override
  bool operator ==(Object other) =>
      other is NativeComponentPreviewImage &&
      request.asset == other.request.asset &&
      listEquals(request.colors, other.request.colors) &&
      cacheWidth == other.cacheWidth;
  @override
  int get hashCode =>
      Object.hash(request.asset, Object.hashAll(request.colors), cacheWidth);
}

final class _CancellableComponentCompleter extends ImageStreamCompleter {
  bool _hadListener = false;
  bool _disposed = false;

  bool get isDisposed => _disposed;
  bool get hasActiveListeners => !_disposed && hasListeners;
  bool get isStillNeeded => !_disposed && (!_hadListener || hasListeners);

  @override
  void addListener(ImageStreamListener listener) {
    _hadListener = true;
    super.addListener(listener);
  }

  @override
  void onDisposed() {
    _disposed = true;
    super.onDisposed();
  }

  void deliver(ImageInfo image) => setImage(image);

  void fail(Object error, StackTrace stack) =>
      reportError(exception: error, stack: stack);
}
