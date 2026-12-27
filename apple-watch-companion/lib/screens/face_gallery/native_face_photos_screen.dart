import 'dart:convert';
import 'dart:ui' as ui;
import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../controllers/native_face_controller.dart';
import '../../l10n/strings.dart';
import '../../models/native_face_collection.dart';
import '../../providers/watch_provider.dart';
import '../../services/native_face_gallery.dart';
import '../../services/native_face_photos.dart';
import '../../services/native_photo_crop.dart';
import '../../services/watch_face_files.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_filled_button.dart';
import '../../widgets/ios_nav_bar.dart';
import 'native_face_editor_screen.dart';
import 'native_face_presentation.dart';
import 'widgets/native_face_dialogs.dart';
import 'widgets/native_face_photo_controls.dart';

/// Photo drafts own their decoded images and are tied to one connection epoch.
class NativeFacePhotosScreen extends StatefulWidget {
  final NativeFaceTemplate template;
  final String pair, epoch;
  final WatchFaceFiles? files;
  final NativeWatchFace? face;

  const NativeFacePhotosScreen({
    super.key,
    required this.template,
    required this.pair,
    required this.epoch,
    this.files,
    this.face,
  });

  @override
  State<NativeFacePhotosScreen> createState() => _NativeFacePhotosScreenState();
}

class _NativeFacePhotosScreenState extends State<NativeFacePhotosScreen> {
  ui.Image? _source;
  final _photos = <NativeFacePhoto>[];
  NativePhotoAlbum? _album;
  int? _editingPhoto;
  bool _changed = false;
  bool _layoutChanged = false;
  bool _processing = false;
  bool _unresolved = false, _resultIsRefresh = false;
  NativeFaceResult _result = NativeFaceResult.idle;
  bool _allowLeave = false, _askingToLeave = false;
  final _crop = ValueNotifier(const NativePhotoCrop());
  int _alignment = 0, _scale = 1;

  @override
  void initState() {
    super.initState();
    if (widget.face != null) {
      _processing = true;
      WidgetsBinding.instance.addPostFrameCallback((_) => _loadAlbum());
    }
  }

  Future<void> _loadAlbum() async {
    if (!mounted) return;
    try {
      final c = context.read<WatchProvider>().nativeFaces;
      final bytes = await c.export(widget.face!.id);
      if (bytes == null) {
        throw FormatException(
          Strings.current.nativeFaceResourceExportUnavailable,
        );
      }
      final album = await NativeFacePhotos.openPackage(bytes);
      if (!mounted ||
          !_sameConnection ||
          !NativeFaceController.structurallyEqual(
            jsonDecode(album.configurationJson),
            widget.face!.cachedConfiguration,
          )) {
        return;
      }
      setState(() {
        _album = album;
        _photos.addAll(album.photos);
        _applyInitialPreferredLayout(album);
      });
    } catch (error) {
      if (mounted) await showFaceFileError(context, error);
    } finally {
      if (mounted) setState(() => _processing = false);
    }
  }

  void _applyInitialPreferredLayout(NativePhotoAlbum album) {
    final imageList = album.manifest['imageList'];
    final firstEntry = imageList is List && imageList.isNotEmpty
        ? imageList.first
        : null;
    final preferred = firstEntry is Map
        ? firstEntry['preferredTimeLayout']
        : null;
    if (preferred is! Map) return;
    if (preferred['alignment'] is int &&
        preferred['alignment'] >= 0 &&
        preferred['alignment'] <= 1) {
      _alignment = preferred['alignment'] as int;
    }
    if (preferred['scale'] is int &&
        preferred['scale'] >= 0 &&
        preferred['scale'] <= 3) {
      _scale = preferred['scale'] as int;
    }
  }

  @override
  void dispose() {
    _source?.dispose();
    _crop.dispose();
    super.dispose();
  }

  Future<void> _leave() async {
    if (_processing || _askingToLeave) return;
    _askingToLeave = true;
    try {
      final discard = await showDiscardFaceDraftDialog(context);
      if (discard == true && mounted) {
        setState(() => _allowLeave = true);
        await WidgetsBinding.instance.endOfFrame;
        if (mounted) await Navigator.of(context).maybePop();
      }
    } finally {
      _askingToLeave = false;
    }
  }

  bool get _sameConnection {
    final c = context.read<WatchProvider>().nativeFaces;
    return c.collection.pair == widget.pair &&
        c.collection.epoch == widget.epoch &&
        (widget.face == null ||
            c.collection.face(widget.face!.id)?.configurationJson ==
                widget.face!.configurationJson) &&
        c.canMutate;
  }

  Future<void> _replaceSource(
    ui.Image? next, {
    int? editingIndex,
    NativePhotoCrop? nextCrop,
  }) async {
    final old = _source;
    setState(() {
      _source = next;
      _editingPhoto = editingIndex;
      if (nextCrop != null) _crop.value = nextCrop;
    });
    // Let the previous paint complete before releasing its image.
    await WidgetsBinding.instance.endOfFrame;
    old?.dispose();
  }

  Future<void> _pick() async {
    if (_processing) return;
    setState(() => _processing = true);
    try {
      final bytes = await (widget.files ?? WatchFaceFiles()).openPhoto();
      if (bytes == null || !mounted) return;
      final source = await NativeFacePhotos.decode(bytes);
      if (!mounted) {
        source.dispose();
        return;
      }
      await _replaceSource(
        source,
        editingIndex: null,
        nextCrop: NativePhotoCrop(aspect: _crop.value.aspect),
      );
    } catch (error) {
      if (mounted) await showFaceFileError(context, error);
    } finally {
      if (mounted) setState(() => _processing = false);
    }
  }

  Future<void> _keepCrop() async {
    if (_processing ||
        _source == null ||
        _editingPhoto == null && _photos.length >= NativeFacePhotos.maxPhotos) {
      return;
    }
    setState(() => _processing = true);
    try {
      final photo = await NativeFacePhotos.render(
        _source!,
        _crop.value.rect(_source!.width, _source!.height),
      );
      final currentBytes = _photos.fold<int>(
        0,
        (sum, p) => sum + p.jpeg.length,
      );
      final replacedBytes = _editingPhoto == null
          ? 0
          : _photos[_editingPhoto!].jpeg.length;
      if (currentBytes - replacedBytes + photo.jpeg.length >
          NativeFacePhotos.maxTotalPhotoBytes) {
        throw const FormatException('Selected photos exceed 12 MiB.');
      }
      if (mounted && _sameConnection) {
        final old = _source;
        setState(() {
          if (_editingPhoto == null) {
            _photos.add(photo);
          } else {
            _photos[_editingPhoto!] = photo;
          }
          _changed = true;
          _source = null;
          _editingPhoto = null;
        });
        await WidgetsBinding.instance.endOfFrame;
        old?.dispose();
      }
    } catch (error) {
      if (mounted) await showFaceFileError(context, error);
    } finally {
      if (mounted) setState(() => _processing = false);
    }
  }

  Future<void> _editPhoto(int index) async {
    if (_processing || index < 0 || index >= _photos.length) return;
    setState(() => _processing = true);
    try {
      final source = await NativeFacePhotos.decode(_photos[index].jpeg);
      if (!mounted) {
        source.dispose();
        return;
      }
      await _replaceSource(
        source,
        editingIndex: index,
        nextCrop: NativePhotoCrop(
          aspect: (source.width / source.height).clamp(.65, 1.0),
        ),
      );
    } catch (error) {
      if (mounted) await showFaceFileError(context, error);
    } finally {
      if (mounted) setState(() => _processing = false);
    }
  }

  void _movePhoto(int index, int offset) {
    final target = index + offset;
    if (index < 0 ||
        index >= _photos.length ||
        target < 0 ||
        target >= _photos.length) {
      return;
    }
    setState(() {
      final photo = _photos.removeAt(index);
      _photos.insert(target, photo);
      if (_editingPhoto == index) {
        _editingPhoto = target;
      } else if (_editingPhoto != null) {
        if (index < _editingPhoto! && target >= _editingPhoto!) {
          _editingPhoto = _editingPhoto! - 1;
        } else if (index > _editingPhoto! && target <= _editingPhoto!) {
          _editingPhoto = _editingPhoto! + 1;
        }
      }
      _changed = true;
    });
  }

  void _removePhoto(int index) {
    if (index < 0 || index >= _photos.length) return;
    setState(() {
      _photos.removeAt(index);
      if (_editingPhoto == index) {
        _editingPhoto = null;
      } else if (_editingPhoto != null && _editingPhoto! > index) {
        _editingPhoto = _editingPhoto! - 1;
      }
      _changed = true;
    });
  }

  Future<void> _install() async {
    if (_processing || _unresolved || !_sameConnection) return;
    if (widget.face != null &&
        (_album == null || (!_changed && _source == null))) {
      return;
    }
    if (_source != null) {
      await _keepCrop();
      if (!mounted || _source != null) return;
    }
    if (!mounted || _photos.isEmpty || !_sameConnection) return;
    setState(() {
      _processing = true;
      _result = NativeFaceResult.waiting;
      _resultIsRefresh = false;
    });
    try {
      final originalConfigJson =
          widget.face?.configurationJson ?? _album?.configurationJson;
      final package = _album != null
          ? await NativeFacePhotos.editPackage(
              _album!,
              _photos,
              configurationJson: originalConfigJson ?? '{}',
              changeTimeLayout: _layoutChanged,
              alignment: _alignment,
              scale: _scale,
            )
          : await NativeFacePhotos.package(
              widget.template,
              _photos,
              alignment: _alignment,
              scale: _scale,
            );
      if (!mounted || !_sameConnection) return;
      final c = context.read<WatchProvider>().nativeFaces;
      final applied = widget.face != null
          ? await c.replaceResources(
              widget.face!.id,
              package,
              originalJson: originalConfigJson ?? '{}',
              originalArchiveHash: _album!.archiveHash,
              pair: widget.pair,
              epoch: widget.epoch,
            )
          : await c.import(package);
      if (!mounted) return;
      setState(() {
        _result = c.result;
        // An UNKNOWN preflight read never submitted the photo mutation.
        _resultIsRefresh = !applied && c.lastOperationWasRefresh;
        _unresolved =
            !_resultIsRefresh &&
            (_result == NativeFaceResult.unknown ||
                _result == NativeFaceResult.connectionChanged);
      });
      if (!applied) return;
      if (widget.face != null) {
        setState(() => _allowLeave = true);
        await WidgetsBinding.instance.endOfFrame;
        if (mounted) Navigator.of(context).pop(true);
        return;
      }
      final face = c.collection.face(c.collection.selected ?? '');
      if (face == null) return;
      await Navigator.of(context).pushReplacement(
        CupertinoPageRoute(
          builder: (_) => NativeFaceEditorScreen(
            face: face,
            pair: widget.pair,
            epoch: widget.epoch,
          ),
        ),
      );
    } catch (error) {
      if (mounted) {
        setState(() => _result = NativeFaceResult.rejected);
        await showFaceFileError(context, error);
      }
    } finally {
      if (mounted) setState(() => _processing = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final c = context.select<WatchProvider, NativeFaceController>(
      (provider) => provider.nativeFaces,
    );
    return ListenableBuilder(
      listenable: c,
      builder: (context, _) => _buildAlbum(context, c),
    );
  }

  Widget _buildAlbum(BuildContext context, NativeFaceController c) {
    final enabled =
        !_processing &&
        _sameConnection &&
        (widget.face == null || _album != null);
    final s = Strings.of(context);
    final source = _source;
    final statusText = nativeFaceStatus(
      _resultIsRefresh ? c.result : _result,
      refresh: _resultIsRefresh,
    );
    return PopScope<Object?>(
      canPop: !_processing && (_allowLeave || _source == null && !_changed),
      onPopInvokedWithResult: (didPop, _) {
        if (!didPop) _leave();
      },
      child: CupertinoPageScaffold(
        backgroundColor: IosColors.systemBackground,
        navigationBar: iosNavigationBar(title: s.photos),
        child: SafeArea(
          child: ListView(
            padding: const EdgeInsets.symmetric(vertical: 16),
            children: [
              if (!enabled && !_processing)
                Padding(
                  padding: const EdgeInsets.fromLTRB(16, 0, 16, 12),
                  child: Text(
                    s.nativeFaceConflict,
                    style: const TextStyle(
                      color: IosColors.systemOrange,
                      fontSize: 13,
                    ),
                  ),
                ),
              Padding(
                padding: const EdgeInsets.symmetric(horizontal: 16),
                child: IosFilledButton(
                  borderRadius: BorderRadius.circular(14),
                  padding: const EdgeInsets.symmetric(
                    vertical: 14,
                    horizontal: 20,
                  ),
                  onPressed: enabled ? _pick : null,
                  child: Text(
                    s.nativePhotoChoose,
                    style: const TextStyle(
                      fontSize: 17,
                      fontWeight: FontWeight.w600,
                      letterSpacing: -0.41,
                    ),
                  ),
                ),
              ),
              if (source != null)
                Padding(
                  padding: const EdgeInsets.symmetric(horizontal: 16),
                  child: NativeFacePhotoCropPanel(
                    source: source,
                    crop: _crop,
                    enabled: enabled,
                    canKeepCrop:
                        enabled &&
                        (_editingPhoto != null ||
                            _photos.length < NativeFacePhotos.maxPhotos),
                    onKeepCrop: _keepCrop,
                  ),
                ),
              if (_photos.isNotEmpty)
                Padding(
                  padding: const EdgeInsets.fromLTRB(16, 16, 16, 0),
                  child: NativeFacePhotoStrip(
                    photos: _photos,
                    canMutateItems: enabled && _source == null,
                    onEditPhoto: _editPhoto,
                    onMovePhoto: _movePhoto,
                    onRemovePhoto: _removePhoto,
                  ),
                ),
              NativeFacePhotoTimeLayoutControls(
                alignment: _alignment,
                scale: _scale,
                enabled: enabled,
                onAlignmentChanged: (v) => setState(() {
                  _alignment = v;
                  _changed = _layoutChanged = true;
                }),
                onScaleChanged: (v) => setState(() {
                  _scale = v;
                  _changed = _layoutChanged = true;
                }),
              ),
              const SizedBox(height: 16),
              if (_processing || c.busy)
                const Padding(
                  padding: EdgeInsets.only(bottom: 10),
                  child: CupertinoActivityIndicator(),
                ),
              if (statusText.isNotEmpty)
                Padding(
                  padding: const EdgeInsets.fromLTRB(20, 0, 20, 12),
                  child: Text(
                    statusText,
                    textAlign: TextAlign.center,
                    style: const TextStyle(
                      color: IosColors.secondaryLabel,
                      fontSize: 13,
                    ),
                  ),
                ),
              Padding(
                padding: const EdgeInsets.symmetric(horizontal: 16),
                child: IosFilledButton(
                  borderRadius: BorderRadius.circular(14),
                  padding: const EdgeInsets.symmetric(
                    vertical: 15,
                    horizontal: 20,
                  ),
                  onPressed:
                      enabled &&
                          !_unresolved &&
                          (widget.face == null
                              ? source != null || _photos.isNotEmpty
                              : (_changed && _photos.isNotEmpty) ||
                                    source != null)
                      ? _install
                      : null,
                  child: Text(
                    widget.face == null
                        ? s.nativeFaceAddToWatch
                        : s.nativeFaceApply,
                    style: const TextStyle(
                      fontSize: 17,
                      fontWeight: FontWeight.w600,
                      letterSpacing: -0.41,
                    ),
                  ),
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}
