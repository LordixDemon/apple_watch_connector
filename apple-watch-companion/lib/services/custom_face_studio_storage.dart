import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';
import 'package:crypto/crypto.dart';
import 'package:path_provider/path_provider.dart';
import 'package:shared_preferences/shared_preferences.dart';
import '../models/custom_face_design.dart';

/// Persists user-created [CustomFaceDesign] projects and their local media
/// assets (photos, transparent PNG stickers, Live Motion `.mov` clips) cleanly
/// inside application storage without bloating SharedPreferences.
abstract final class CustomFaceStudioStorage {
  static const _prefsKey = 'custom_face_studio_designs_v1';
  static const int maxSavedDesigns = 40;

  static Future<List<CustomFaceDesign>> loadAll() async {
    final prefs = await SharedPreferences.getInstance();
    final raw = prefs.getString(_prefsKey);
    if (raw == null || raw.isEmpty) return const [];
    try {
      final decoded = jsonDecode(raw);
      if (decoded is! List) return const [];
      final out = <CustomFaceDesign>[];
      for (final row in decoded) {
        if (row is Map) {
          out.add(
            CustomFaceDesign.fromJson(Map<String, dynamic>.from(row)),
          );
        }
      }
      out.sort((a, b) => b.updatedAtMs.compareTo(a.updatedAtMs));
      return out;
    } on Exception {
      return const [];
    }
  }

  static Future<List<CustomFaceDesign>> save(CustomFaceDesign design) async {
    final existing = (await loadAll()).toList();
    final stamped = design.copyWith(
      updatedAtMs: DateTime.now().millisecondsSinceEpoch,
    );
    final idx = existing.indexWhere((d) => d.id == stamped.id);
    if (idx >= 0) {
      existing[idx] = stamped;
    } else {
      existing.insert(0, stamped);
    }
    if (existing.length > maxSavedDesigns) {
      existing.removeRange(maxSavedDesigns, existing.length);
    }
    await _persist(existing);
    return existing;
  }

  static Future<List<CustomFaceDesign>> delete(String id) async {
    final existing = (await loadAll()).where((d) => d.id != id).toList();
    await _persist(existing);
    return existing;
  }

  static Future<void> _persist(List<CustomFaceDesign> designs) async {
    final prefs = await SharedPreferences.getInstance();
    await prefs.setString(
      _prefsKey,
      jsonEncode([for (final d in designs) d.toJson()]),
    );
  }

  /// Stores a user-picked raw photo into app documents so saved drafts can
  /// reload it cleanly across restarts.
  static Future<String?> savePhotoBytes(Uint8List bytes) =>
      _saveMediaBytes(bytes, 'custom_studio_photos', 'img');

  /// Stores a user-imported transparent PNG/WebP sticker into app documents.
  static Future<String?> saveStickerBytes(Uint8List bytes) =>
      _saveMediaBytes(bytes, 'custom_studio_stickers', 'png');

  /// Stores a Live Motion `.mov` clip into app documents.
  static Future<String?> saveVideoBytes(Uint8List bytes) =>
      _saveMediaBytes(bytes, 'custom_studio_videos', 'mov');

  /// Allocates a deterministic destination path inside app documents for
  /// Android native `MediaCodec`/`MediaMuxer` Live Motion encoding.
  static Future<String?> videoStoragePath(String id) async {
    try {
      final safe = id.replaceAll(RegExp(r'[^A-Za-z0-9_-]'), '');
      if (safe.isEmpty) return null;
      final docs = await getApplicationDocumentsDirectory();
      final dir = Directory('${docs.path}/custom_studio_videos');
      if (!await dir.exists()) {
        await dir.create(recursive: true);
      }
      return '${dir.path}/$safe.mov';
    } on Exception {
      return null;
    }
  }

  static Future<String?> _saveMediaBytes(
    Uint8List bytes,
    String folder,
    String extension,
  ) async {
    try {
      final docs = await getApplicationDocumentsDirectory();
      final dir = Directory('${docs.path}/$folder');
      if (!await dir.exists()) {
        await dir.create(recursive: true);
      }
      final digest = sha256.convert(bytes).toString().substring(0, 24);
      final file = File('${dir.path}/$digest.$extension');
      if (!await file.exists()) {
        await file.writeAsBytes(bytes, flush: true);
      }
      return file.path;
    } on Exception {
      return null;
    }
  }

  static Future<Uint8List?> readPhotoBytes(String? path) => readBytes(path);

  static Future<Uint8List?> readBytes(String? path) async {
    if (path == null || path.isEmpty) return null;
    try {
      final file = File(path);
      if (!await file.exists()) return null;
      return await file.readAsBytes();
    } on Exception {
      return null;
    }
  }
}
