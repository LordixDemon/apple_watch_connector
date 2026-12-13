import 'dart:typed_data';

/// Computes the exact target height matching Flutter's `instantiateCodec`
/// integer floor scaling for [targetWidth].
int scaledPreviewHeight(int srcWidth, int srcHeight, int targetWidth) =>
    (srcHeight * targetWidth ~/ srcWidth).clamp(1, srcHeight);

/// Downsamples directly from a verified uint16 index plane and packed RGBA8888
/// palette (little-endian: `R | G<<8 | B<<16 | A<<24`) to [targetWidth],
/// avoiding full-resolution RGBA allocation and engine-side CPU resizes.
({int width, int height, Uint8List rgba}) downsampleIndexedRgba({
  required Uint16List indices,
  required Uint32List packedPalette,
  required Uint8List paletteBytes,
  required int srcWidth,
  required int srcHeight,
  required int targetWidth,
}) {
  if (targetWidth < 1) {
    throw const FormatException('Invalid native preview target width.');
  }
  final outW = targetWidth;
  final outH = scaledPreviewHeight(srcWidth, srcHeight, outW);
  if (Endian.host != Endian.little) {
    return _downsampleIndexedBytesBigEndian(
      indices: indices,
      paletteBytes: paletteBytes,
      srcWidth: srcWidth,
      srcHeight: srcHeight,
      outW: outW,
      outH: outH,
    );
  }
  final out = Uint32List(outW * outH);
  if (outW * 2 >= srcWidth) {
    _bilinearIndexedLittleEndian(
      indices: indices,
      packedPalette: packedPalette,
      srcWidth: srcWidth,
      srcHeight: srcHeight,
      outW: outW,
      outH: outH,
      out: out,
    );
  } else {
    _boxAreaIndexedLittleEndian(
      indices: indices,
      packedPalette: packedPalette,
      srcWidth: srcWidth,
      srcHeight: srcHeight,
      outW: outW,
      outH: outH,
      out: out,
    );
  }
  return (width: outW, height: outH, rgba: Uint8List.view(out.buffer));
}

/// Downsamples an already-materialized RGBA8888 buffer (e.g., non-premultiplied
/// indexed frames after full-resolution pixel SHA-256 verification).
({int width, int height, Uint8List rgba}) downsampleRgbaBytes({
  required Uint8List rgba,
  required int srcWidth,
  required int srcHeight,
  required int targetWidth,
}) {
  if (targetWidth < 1) {
    throw const FormatException('Invalid native preview target width.');
  }
  final outW = targetWidth;
  final outH = scaledPreviewHeight(srcWidth, srcHeight, outW);
  final out = Uint8List(outW * outH * 4);
  if (outW * 2 >= srcWidth) {
    final scaleX = srcWidth / outW;
    final scaleY = srcHeight / outH;
    final x0 = Uint16List(outW);
    final x1 = Uint16List(outW);
    final wx = Uint16List(outW);
    for (var ox = 0; ox < outW; ox++) {
      final fx = (ox + 0.5) * scaleX - 0.5;
      if (fx <= 0) {
        x0[ox] = 0;
        x1[ox] = 0;
        wx[ox] = 0;
      } else if (fx >= srcWidth - 1) {
        x0[ox] = srcWidth - 1;
        x1[ox] = srcWidth - 1;
        wx[ox] = 0;
      } else {
        final ix = fx.floor();
        x0[ox] = ix;
        x1[ox] = ix + 1;
        wx[ox] = ((fx - ix) * 256.0 + 0.5).toInt();
      }
    }
    for (var oy = 0; oy < outH; oy++) {
      final fy = (oy + 0.5) * scaleY - 0.5;
      final int y0, y1, wy;
      if (fy <= 0) {
        y0 = 0;
        y1 = 0;
        wy = 0;
      } else if (fy >= srcHeight - 1) {
        y0 = srcHeight - 1;
        y1 = srcHeight - 1;
        wy = 0;
      } else {
        y0 = fy.floor();
        y1 = y0 + 1;
        wy = ((fy - y0) * 256.0 + 0.5).toInt();
      }
      final invWy = 256 - wy;
      final row0 = y0 * srcWidth;
      final row1 = y1 * srcWidth;
      final dstRow = oy * outW;
      for (var ox = 0; ox < outW; ox++) {
        final i00 = (row0 + x0[ox]) * 4;
        final i10 = (row0 + x1[ox]) * 4;
        final i01 = (row1 + x0[ox]) * 4;
        final i11 = (row1 + x1[ox]) * 4;
        final wxf = wx[ox];
        final invWx = 256 - wxf;
        final w00 = invWx * invWy;
        final w10 = wxf * invWy;
        final w01 = invWx * wy;
        final w11 = wxf * wy;
        final dst = (dstRow + ox) * 4;
        for (var c = 0; c < 4; c++) {
          out[dst + c] =
              (rgba[i00 + c] * w00 +
                  rgba[i10 + c] * w10 +
                  rgba[i01 + c] * w01 +
                  rgba[i11 + c] * w11 +
                  32768) >>>
              16;
        }
      }
    }
    return (width: outW, height: outH, rgba: out);
  }
  final xStarts = Uint16List(outW + 1);
  for (var ox = 0; ox <= outW; ox++) {
    xStarts[ox] = (ox * srcWidth) ~/ outW;
  }
  for (var oy = 0; oy < outH; oy++) {
    final sy0 = (oy * srcHeight) ~/ outH;
    var sy1 = ((oy + 1) * srcHeight) ~/ outH;
    if (sy1 <= sy0) sy1 = sy0 + 1;
    final dstRow = oy * outW;
    for (var ox = 0; ox < outW; ox++) {
      final sx0 = xStarts[ox];
      var sx1 = xStarts[ox + 1];
      if (sx1 <= sx0) sx1 = sx0 + 1;
      var r = 0, g = 0, b = 0, a = 0;
      for (var sy = sy0; sy < sy1; sy++) {
        final rowOff = sy * srcWidth;
        for (var sx = sx0; sx < sx1; sx++) {
          final off = (rowOff + sx) * 4;
          r += rgba[off];
          g += rgba[off + 1];
          b += rgba[off + 2];
          a += rgba[off + 3];
        }
      }
      final count = (sx1 - sx0) * (sy1 - sy0);
      final half = count >>> 1;
      final dst = (dstRow + ox) * 4;
      out[dst] = (r + half) ~/ count;
      out[dst + 1] = (g + half) ~/ count;
      out[dst + 2] = (b + half) ~/ count;
      out[dst + 3] = (a + half) ~/ count;
    }
  }
  return (width: outW, height: outH, rgba: out);
}

void _bilinearIndexedLittleEndian({
  required Uint16List indices,
  required Uint32List packedPalette,
  required int srcWidth,
  required int srcHeight,
  required int outW,
  required int outH,
  required Uint32List out,
}) {
  final scaleX = srcWidth / outW;
  final scaleY = srcHeight / outH;
  final x0 = Uint16List(outW);
  final x1 = Uint16List(outW);
  final wx = Uint16List(outW);
  for (var ox = 0; ox < outW; ox++) {
    final fx = (ox + 0.5) * scaleX - 0.5;
    if (fx <= 0) {
      x0[ox] = 0;
      x1[ox] = 0;
      wx[ox] = 0;
    } else if (fx >= srcWidth - 1) {
      x0[ox] = srcWidth - 1;
      x1[ox] = srcWidth - 1;
      wx[ox] = 0;
    } else {
      final ix = fx.floor();
      x0[ox] = ix;
      x1[ox] = ix + 1;
      wx[ox] = ((fx - ix) * 256.0 + 0.5).toInt();
    }
  }
  for (var oy = 0; oy < outH; oy++) {
    final fy = (oy + 0.5) * scaleY - 0.5;
    final int y0, y1, wy;
    if (fy <= 0) {
      y0 = 0;
      y1 = 0;
      wy = 0;
    } else if (fy >= srcHeight - 1) {
      y0 = srcHeight - 1;
      y1 = srcHeight - 1;
      wy = 0;
    } else {
      y0 = fy.floor();
      y1 = y0 + 1;
      wy = ((fy - y0) * 256.0 + 0.5).toInt();
    }
    final invWy = 256 - wy;
    final row0 = y0 * srcWidth;
    final row1 = y1 * srcWidth;
    final dstRow = oy * outW;
    for (var ox = 0; ox < outW; ox++) {
      final ix0 = x0[ox];
      final ix1 = x1[ox];
      final p00 = packedPalette[indices[row0 + ix0]];
      final p10 = packedPalette[indices[row0 + ix1]];
      final p01 = packedPalette[indices[row1 + ix0]];
      final p11 = packedPalette[indices[row1 + ix1]];
      if (p00 == p10 && p00 == p01 && p00 == p11) {
        out[dstRow + ox] = p00;
        continue;
      }
      final wxf = wx[ox];
      final invWx = 256 - wxf;
      final w00 = invWx * invWy;
      final w10 = wxf * invWy;
      final w01 = invWx * wy;
      final w11 = wxf * wy;
      final r =
          ((p00 & 0xFF) * w00 +
              (p10 & 0xFF) * w10 +
              (p01 & 0xFF) * w01 +
              (p11 & 0xFF) * w11 +
              32768) >>>
          16;
      final g =
          (((p00 >>> 8) & 0xFF) * w00 +
              ((p10 >>> 8) & 0xFF) * w10 +
              ((p01 >>> 8) & 0xFF) * w01 +
              ((p11 >>> 8) & 0xFF) * w11 +
              32768) >>>
          16;
      final b =
          (((p00 >>> 16) & 0xFF) * w00 +
              ((p10 >>> 16) & 0xFF) * w10 +
              ((p01 >>> 16) & 0xFF) * w01 +
              ((p11 >>> 16) & 0xFF) * w11 +
              32768) >>>
          16;
      final a =
          (((p00 >>> 24) & 0xFF) * w00 +
              ((p10 >>> 24) & 0xFF) * w10 +
              ((p01 >>> 24) & 0xFF) * w01 +
              ((p11 >>> 24) & 0xFF) * w11 +
              32768) >>>
          16;
      out[dstRow + ox] = r | (g << 8) | (b << 16) | (a << 24);
    }
  }
}

void _boxAreaIndexedLittleEndian({
  required Uint16List indices,
  required Uint32List packedPalette,
  required int srcWidth,
  required int srcHeight,
  required int outW,
  required int outH,
  required Uint32List out,
}) {
  final xStarts = Uint16List(outW + 1);
  for (var ox = 0; ox <= outW; ox++) {
    xStarts[ox] = (ox * srcWidth) ~/ outW;
  }
  for (var oy = 0; oy < outH; oy++) {
    final sy0 = (oy * srcHeight) ~/ outH;
    var sy1 = ((oy + 1) * srcHeight) ~/ outH;
    if (sy1 <= sy0) sy1 = sy0 + 1;
    final dstRow = oy * outW;
    for (var ox = 0; ox < outW; ox++) {
      final sx0 = xStarts[ox];
      var sx1 = xStarts[ox + 1];
      if (sx1 <= sx0) sx1 = sx0 + 1;
      var r = 0, g = 0, b = 0, a = 0;
      for (var sy = sy0; sy < sy1; sy++) {
        final rowOff = sy * srcWidth;
        for (var sx = sx0; sx < sx1; sx++) {
          final px = packedPalette[indices[rowOff + sx]];
          r += px & 0xFF;
          g += (px >>> 8) & 0xFF;
          b += (px >>> 16) & 0xFF;
          a += (px >>> 24) & 0xFF;
        }
      }
      final count = (sx1 - sx0) * (sy1 - sy0);
      final half = count >>> 1;
      out[dstRow + ox] =
          ((r + half) ~/ count) |
          (((g + half) ~/ count) << 8) |
          (((b + half) ~/ count) << 16) |
          (((a + half) ~/ count) << 24);
    }
  }
}

({int width, int height, Uint8List rgba}) _downsampleIndexedBytesBigEndian({
  required Uint16List indices,
  required Uint8List paletteBytes,
  required int srcWidth,
  required int srcHeight,
  required int outW,
  required int outH,
}) {
  final out = Uint8List(outW * outH * 4);
  final xStarts = Uint16List(outW + 1);
  for (var ox = 0; ox <= outW; ox++) {
    xStarts[ox] = (ox * srcWidth) ~/ outW;
  }
  for (var oy = 0; oy < outH; oy++) {
    final sy0 = (oy * srcHeight) ~/ outH;
    var sy1 = ((oy + 1) * srcHeight) ~/ outH;
    if (sy1 <= sy0) sy1 = sy0 + 1;
    final dstRow = oy * outW;
    for (var ox = 0; ox < outW; ox++) {
      final sx0 = xStarts[ox];
      var sx1 = xStarts[ox + 1];
      if (sx1 <= sx0) sx1 = sx0 + 1;
      var r = 0, g = 0, b = 0, a = 0;
      for (var sy = sy0; sy < sy1; sy++) {
        final rowOff = sy * srcWidth;
        for (var sx = sx0; sx < sx1; sx++) {
          final off = indices[rowOff + sx] * 4;
          r += paletteBytes[off];
          g += paletteBytes[off + 1];
          b += paletteBytes[off + 2];
          a += paletteBytes[off + 3];
        }
      }
      final count = (sx1 - sx0) * (sy1 - sy0);
      final half = count >>> 1;
      final dst = (dstRow + ox) * 4;
      out[dst] = (r + half) ~/ count;
      out[dst + 1] = (g + half) ~/ count;
      out[dst + 2] = (b + half) ~/ count;
      out[dst + 3] = (a + half) ~/ count;
    }
  }
  return (width: outW, height: outH, rgba: out);
}
