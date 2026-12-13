import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';
import 'package:crypto/crypto.dart';
import 'native_preview_downsample.dart';

/// Verified, inflated NFCP geometry/occlusion plane and role-weight table.
/// Retained only inside bounded worker isolate LRU caches keyed by SHA-256.
final class PreparedNativeComponentPlane {
  final int width;
  final int height;
  final int roles;
  final int classes;
  final int stride;
  final Uint16List indices;
  final Uint8List table;

  const PreparedNativeComponentPlane({
    required this.width,
    required this.height,
    required this.roles,
    required this.classes,
    required this.stride,
    required this.indices,
    required this.table,
  });
}

/// Native component geometry/occlusion, indexed once and evaluated with native
/// palette roles. Output is premultiplied RGBA, ready for ImageDescriptor.raw.
abstract final class NativeComponentPreviewCodec {
  static const maxEncodedBytes = 1024 * 1024;
  static const maxPixels = 512 * 1024;

  static PreparedNativeComponentPlane prepare(Uint8List data, String digest) {
    if (data.length <= 24 ||
        data.length > maxEncodedBytes ||
        sha256.convert(data).toString() != digest) {
      throw const FormatException('Native component identity mismatch.');
    }
    final h = ByteData.sublistView(data);
    final roles = data[5];
    final width = h.getUint16(8, Endian.little);
    final height = h.getUint16(10, Endian.little);
    final classes = h.getUint32(12, Endian.little);
    final planeBytes = h.getUint32(16, Endian.little);
    final tableBytes = h.getUint32(20, Endian.little);
    if (ascii.decode(data.sublist(0, 4), allowInvalid: true) != 'NFCP' ||
        data[4] != 1 ||
        roles < 1 ||
        roles > 4 ||
        h.getUint16(6, Endian.little) != 0 ||
        width < 1 ||
        height < 1 ||
        width > 1024 ||
        height > 1024 ||
        width * height > maxPixels ||
        classes < 1 ||
        classes > 65536 ||
        planeBytes < 1 ||
        tableBytes < 1 ||
        24 + planeBytes + tableBytes != data.length) {
      throw const FormatException('Invalid native component header/palette.');
    }
    final pixelCount = width * height;
    final plane = _inflate(
      Uint8List.sublistView(data, 24, 24 + planeBytes),
      pixelCount * 2,
    );
    final stride = 4 + roles * 3;
    final table = _inflate(
      Uint8List.sublistView(data, 24 + planeBytes),
      classes * stride,
    );
    for (var index = 0; index < classes; index++) {
      final offset = index * stride;
      final alpha = table[offset + 3];
      for (var channel = 0; channel < 3; channel++) {
        var maximum = table[offset + channel];
        for (var role = 0; role < roles; role++) {
          maximum += table[offset + 4 + role * 3 + channel];
        }
        if (maximum > alpha) {
          throw const FormatException('Native component alpha exceeded.');
        }
      }
    }
    final Uint16List indices;
    if (Endian.host == Endian.little && plane.offsetInBytes.isEven) {
      indices = Uint16List.view(plane.buffer, plane.offsetInBytes, pixelCount);
      for (var index = 0; index < pixelCount; index++) {
        if (indices[index] >= classes) {
          throw const FormatException('Native component index exceeded.');
        }
      }
    } else {
      final view = ByteData.sublistView(plane);
      indices = Uint16List(pixelCount);
      for (var index = 0; index < pixelCount; index++) {
        final color = view.getUint16(index * 2, Endian.little);
        if (color >= classes) {
          throw const FormatException('Native component index exceeded.');
        }
        indices[index] = color;
      }
    }
    return PreparedNativeComponentPlane(
      width: width,
      height: height,
      roles: roles,
      classes: classes,
      stride: stride,
      indices: indices,
      table: table,
    );
  }

  static ({int width, int height, Uint8List rgba}) evaluate(
    PreparedNativeComponentPlane prepared,
    List<double> colors, {
    int? targetWidth,
  }) {
    final roles = prepared.roles;
    if (colors.length != roles * 3 ||
        colors.any((v) => !v.isFinite || v < 0 || v > 1)) {
      throw const FormatException('Invalid native component header/palette.');
    }
    if (targetWidth != null && targetWidth < 1) {
      throw const FormatException('Invalid native component target width.');
    }
    final classes = prepared.classes;
    final stride = prepared.stride;
    final table = prepared.table;
    final palette = Uint8List(classes * 4);
    for (var index = 0; index < classes; index++) {
      final offset = index * stride, alpha = table[offset + 3];
      palette[index * 4 + 3] = alpha;
      for (var channel = 0; channel < 3; channel++) {
        var value = table[offset + channel].toDouble();
        var maximum = table[offset + channel];
        for (var role = 0; role < roles; role++) {
          final weight = table[offset + 4 + role * 3 + channel];
          value += weight * colors[role * 3 + channel];
          maximum += weight;
        }
        if (maximum > alpha) {
          throw const FormatException('Native component alpha exceeded.');
        }
        palette[index * 4 + channel] = value.round().clamp(0, alpha);
      }
    }
    final packed = Uint32List.view(palette.buffer);
    final indices = prepared.indices;
    if (targetWidth != null && targetWidth < prepared.width) {
      return downsampleIndexedRgba(
        indices: indices,
        packedPalette: packed,
        paletteBytes: palette,
        srcWidth: prepared.width,
        srcHeight: prepared.height,
        targetWidth: targetWidth,
      );
    }
    final rgba = Uint32List(prepared.width * prepared.height);
    for (var index = 0; index < rgba.length; index++) {
      rgba[index] = packed[indices[index]];
    }
    return (
      width: prepared.width,
      height: prepared.height,
      rgba: Uint8List.view(rgba.buffer),
    );
  }

  static ({int width, int height, Uint8List rgba}) decode(
    Uint8List data,
    String digest,
    List<double> colors, {
    int? targetWidth,
  }) {
    final prepared = prepare(data, digest);
    return evaluate(prepared, colors, targetWidth: targetWidth);
  }

  static Uint8List _inflate(Uint8List data, int length) {
    final sink = _ComponentByteSink(length);
    try {
      ZLibDecoder().startChunkedConversion(sink)
        ..add(data)
        ..close();
    } on FormatException {
      rethrow;
    } catch (_) {
      throw const FormatException('Invalid native component compression.');
    }
    if (!sink.closed || sink.offset != length) {
      throw const FormatException('Native component expanded size mismatch.');
    }
    return sink.bytes;
  }
}

final class _ComponentByteSink extends ByteConversionSinkBase {
  _ComponentByteSink(int length) : bytes = Uint8List(length);
  final Uint8List bytes;
  int offset = 0;
  bool closed = false;
  @override
  void add(List<int> chunk) => addSlice(chunk, 0, chunk.length, false);
  @override
  void addSlice(List<int> chunk, int start, int end, bool isLast) {
    if (closed || end - start > bytes.length - offset) {
      throw const FormatException('Native component expanded size exceeded.');
    }
    bytes.setRange(offset, offset + end - start, chunk, start);
    offset += end - start;
    if (isLast) close();
  }

  @override
  void close() => closed = true;
}
