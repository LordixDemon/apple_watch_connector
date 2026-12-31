import 'dart:async';
import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../models/weather_city.dart';
import '../../providers/watch_provider.dart';
import '../../services/weather_city_catalog.dart';
import '../../theme/companion_spacing.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_filled_button.dart';
import '../../widgets/ios_form_controls.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_subpage_scaffold.dart';
import '../../widgets/watch_operation_tracker.dart';
import '../../widgets/watch_status_banner.dart';

typedef _WeatherSlice = ({List<WeatherCity> cities, bool connected});

/// Manages the ordered list of saved cities pushed to the Apple Watch Weather
/// app via stateful Coherence CRDT v5 (`group.com.apple.weather` / `phoneData`).
///
/// City search is 100% offline using the bundled GeoNames `cities15000`
/// catalog (CC BY 4.0) parsed in a worker isolate and evicted on dispose.
class WeatherLocationsScreen extends StatefulWidget {
  final WeatherCityCatalog? catalog;

  const WeatherLocationsScreen({super.key, this.catalog});

  @override
  State<WeatherLocationsScreen> createState() => _WeatherLocationsScreenState();
}

class _WeatherLocationsScreenState extends State<WeatherLocationsScreen> {
  late final WeatherCityCatalog _catalog;
  late final WatchOperationTracker _tracker;
  String? _saveErrorMessage;

  @override
  void initState() {
    super.initState();
    _catalog = widget.catalog ?? WeatherCityCatalog.bundled;
    _catalog.acquire();
    _tracker = WatchOperationTracker(
      stream: context.read<WatchProvider>().operationStatusStream,
      completeOnAppAck: true,
      handleUnknownAsFailure: true,
    )..addListener(_onTrackerChanged);
  }

  @override
  void dispose() {
    _tracker.removeListener(_onTrackerChanged);
    _tracker.dispose();
    _catalog.release();
    super.dispose();
  }

  void _onTrackerChanged() {
    if (mounted) setState(() {});
  }

  Future<void> _saveLocalCities(List<WeatherCity> next) async {
    final s = Strings.of(context);
    setState(() => _saveErrorMessage = null);
    try {
      await context.read<WatchProvider>().saveWeatherCities(next);
    } catch (_) {
      if (mounted) {
        setState(() => _saveErrorMessage = s.weatherSaveFailed);
      }
    }
  }

  Future<void> _pushCities(List<WeatherCity> target) async {
    if (_tracker.isBusy) return;
    final provider = context.read<WatchProvider>();
    final s = Strings.of(context);
    setState(() => _saveErrorMessage = null);
    _tracker.beginSubmit();
    try {
      final receipt = await provider.syncWeatherCities(target);
      if (!mounted) return;
      _tracker.attachReceipt(receipt);
    } catch (_) {
      if (!mounted) return;
      _tracker.reset(clearStatus: true);
      setState(() => _saveErrorMessage = s.weatherSaveFailed);
    }
  }

  Future<void> _openEditor(
    List<WeatherCity> currentCities, {
    WeatherCity? initialCity,
    int? editingIndex,
  }) async {
    if (_tracker.isBusy) return;
    final result = await Navigator.of(context).push<WeatherCity>(
      CupertinoPageRoute<WeatherCity>(
        builder: (_) => _WeatherCityEditorScreen(
          catalog: _catalog,
          initialCity: initialCity,
          existingCities: currentCities,
          editingIndex: editingIndex,
        ),
      ),
    );
    if (!mounted || result == null) return;
    final updated = List<WeatherCity>.of(currentCities);
    if (editingIndex != null &&
        editingIndex >= 0 &&
        editingIndex < updated.length) {
      updated[editingIndex] = result;
    } else if (updated.length < WeatherCity.maxCities) {
      updated.add(result);
    }
    await _saveLocalCities(updated);
  }

  Future<void> _moveCity(
    List<WeatherCity> currentCities,
    int fromIndex,
    int toIndex,
  ) async {
    if (_tracker.isBusy ||
        fromIndex < 0 ||
        fromIndex >= currentCities.length ||
        toIndex < 0 ||
        toIndex >= currentCities.length ||
        fromIndex == toIndex) {
      return;
    }
    final updated = List<WeatherCity>.of(currentCities);
    final moved = updated.removeAt(fromIndex);
    updated.insert(toIndex, moved);
    await _saveLocalCities(updated);
  }

  Future<void> _confirmDeleteCity(
    List<WeatherCity> currentCities,
    int index,
  ) async {
    if (_tracker.isBusy || index < 0 || index >= currentCities.length) return;
    final s = Strings.of(context);
    final city = currentCities[index];
    final confirmed = await showIosConfirmDialog(
      context,
      title: s.weatherDeleteCityTitle(city.name),
      message: s.weatherDeleteCityMessage,
      confirmLabel: s.weatherDeleteAction,
      cancelLabel: s.cancel,
      isDestructive: true,
      confirmKey: const ValueKey('weather_confirm_delete_button'),
    );
    if (!mounted || !confirmed) return;
    final updated = List<WeatherCity>.of(currentCities)..removeAt(index);
    await _saveLocalCities(updated);
  }

  Future<void> _confirmClearWatch() async {
    if (_tracker.isBusy) return;
    final s = Strings.of(context);
    final confirmed = await showIosConfirmDialog(
      context,
      title: s.weatherClearWatchTitle,
      message: s.weatherClearWatchMessage,
      confirmLabel: s.weatherClearWatchAction,
      cancelLabel: s.cancel,
      isDestructive: true,
      confirmKey: const ValueKey('weather_confirm_clear_button'),
    );
    if (!mounted || !confirmed) return;
    await _pushCities(const []);
  }

  Widget? _buildStatusBanner(AppLocalizations s, bool connected) {
    if (_saveErrorMessage != null) {
      return WatchStatusBanner.feedback(
        key: const ValueKey('weather_save_error_banner'),
        text: _saveErrorMessage!,
        isError: true,
        onDismiss: () => setState(() => _saveErrorMessage = null),
      );
    }
    if (_tracker.showBanner) {
      final messages = WatchOperationMessages(
        queued: s.weatherPushQueued,
        confirmed: s.weatherPushConfirmed,
        rejected: s.weatherPushRejected,
        failed: s.weatherPushFailed,
        unavailable: s.weatherPushUnavailable,
      );
      final text = messages.textFor(_tracker.phase);
      if (text != null) {
        return WatchStatusBanner.feedback(
          key: const ValueKey('weather_status_banner'),
          text: text,
          isError: _tracker.isError,
          pending: _tracker.isPending,
          onDismiss: _tracker.isPending
              ? null
              : () => _tracker.reset(clearStatus: true),
        );
      }
    }
    if (!connected) {
      return WatchStatusBanner.offline(
        key: const ValueKey('weather_offline_banner'),
        text: s.weatherPushUnavailable,
      );
    }
    return null;
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final slice = context.select<WatchProvider, _WeatherSlice>(
      (p) => (cities: p.weatherCities, connected: p.device.isConnected),
    );
    final cities = slice.cities;
    final canAddMore =
        !_tracker.isBusy && cities.length < WeatherCity.maxCities;
    final statusBanner = _buildStatusBanner(s, slice.connected);

    return IosSubpageScaffold(
      title: s.weatherLocationsTitle,
      trailing: CupertinoButton(
        key: const ValueKey('weather_add_nav_button'),
        padding: EdgeInsets.zero,
        minimumSize: const Size.square(CompanionSpacing.minimumTapExtent),
        onPressed: canAddMore ? () => _openEditor(cities) : null,
        child: Semantics(
          button: true,
          label: s.weatherAddCity,
          child: Icon(
            CupertinoIcons.add,
            size: 24,
            color: canAddMore
                ? IosColors.systemOrange
                : IosColors.secondaryLabel,
          ),
        ),
      ),
      children: [
        ?statusBanner,
        IosListSection(
          header: s.weatherLocationsTitle,
          footer: s.weatherLocationsDescription,
          children: [
            if (cities.isEmpty)
              Padding(
                padding: const EdgeInsets.symmetric(
                  horizontal: 16,
                  vertical: 18,
                ),
                child: Text(
                  s.weatherNoCities,
                  style: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 15,
                    height: 1.35,
                  ),
                ),
              ),
            for (var i = 0; i < cities.length; i++)
              _WeatherCityRow(
                city: cities[i],
                index: i,
                totalCount: cities.length,
                busy: _tracker.isBusy,
                onEdit: () => _openEditor(
                  cities,
                  initialCity: cities[i],
                  editingIndex: i,
                ),
                onMoveUp: i > 0 && !_tracker.isBusy
                    ? () => _moveCity(cities, i, i - 1)
                    : null,
                onMoveDown: i < cities.length - 1 && !_tracker.isBusy
                    ? () => _moveCity(cities, i, i + 1)
                    : null,
                onDelete: !_tracker.isBusy
                    ? () => _confirmDeleteCity(cities, i)
                    : null,
              ),
            if (cities.length < WeatherCity.maxCities)
              IosListTile(
                key: const ValueKey('weather_add_city_tile'),
                icon: CupertinoIcons.plus_circle_fill,
                iconBackgroundColor: IosColors.systemBlue,
                title: s.weatherAddCity,
                isAccentAction: true,
                showChevron: false,
                enabled: !_tracker.isBusy,
                onTap: () => _openEditor(cities),
              ),
          ],
        ),
        Padding(
          padding: const EdgeInsets.fromLTRB(
            CompanionSpacing.pageInset,
            12,
            CompanionSpacing.pageInset,
            8,
          ),
          child: SizedBox(
            width: double.infinity,
            child: IosFilledButton(
              key: const ValueKey('weather_send_button'),
              onPressed: _tracker.isBusy
                  ? null
                  : () => cities.isEmpty
                        ? _confirmClearWatch()
                        : _pushCities(cities),
              child: Text(s.weatherSendCities),
            ),
          ),
        ),
        IosListSection(
          footer: s.weatherCityDataSource,
          children: [
            IosListTile(
              key: const ValueKey('weather_clear_watch_tile'),
              title: s.weatherClearWatchAction,
              isDestructive: true,
              showChevron: false,
              enabled: !_tracker.isBusy,
              onTap: _confirmClearWatch,
            ),
          ],
        ),
      ],
    );
  }
}

class _WeatherCityRow extends StatelessWidget {
  final WeatherCity city;
  final int index;
  final int totalCount;
  final bool busy;
  final VoidCallback onEdit;
  final VoidCallback? onMoveUp;
  final VoidCallback? onMoveDown;
  final VoidCallback? onDelete;

  const _WeatherCityRow({
    required this.city,
    required this.index,
    required this.totalCount,
    required this.busy,
    required this.onEdit,
    required this.onMoveUp,
    required this.onMoveDown,
    required this.onDelete,
  });

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final subtitle =
        '${city.timeZone} · ${city.latitude.toStringAsFixed(4)}, ${city.longitude.toStringAsFixed(4)}';
    return ConstrainedBox(
      constraints: const BoxConstraints(
        minHeight: CompanionSpacing.rowMinHeight,
      ),
      child: Row(
        crossAxisAlignment: CrossAxisAlignment.center,
        children: [
          Expanded(
            child: CupertinoButton(
              key: ValueKey('weather_city_row_$index'),
              padding: const EdgeInsetsDirectional.fromSTEB(16, 10, 4, 10),
              minimumSize: const Size.square(CompanionSpacing.minimumTapExtent),
              alignment: AlignmentDirectional.centerStart,
              onPressed: busy ? null : onEdit,
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                mainAxisSize: MainAxisSize.min,
                children: [
                  Text(
                    city.name,
                    maxLines: 2,
                    overflow: TextOverflow.ellipsis,
                    style: const TextStyle(
                      color: IosColors.label,
                      fontSize: 17,
                      fontWeight: FontWeight.w400,
                      letterSpacing: -0.41,
                      height: 1.24,
                    ),
                  ),
                  const SizedBox(height: 2),
                  Text(
                    subtitle,
                    maxLines: 2,
                    overflow: TextOverflow.ellipsis,
                    style: const TextStyle(
                      color: IosColors.secondaryLabel,
                      fontSize: 13,
                      letterSpacing: -0.08,
                      height: 1.3,
                    ),
                  ),
                ],
              ),
            ),
          ),
          if (totalCount > 1) ...[
            CupertinoButton(
              key: ValueKey('weather_move_up_$index'),
              padding: EdgeInsets.zero,
              minimumSize: const Size.square(CompanionSpacing.minimumTapExtent),
              onPressed: onMoveUp,
              child: Semantics(
                button: true,
                label: s.weatherMoveCityUp(city.name),
                child: Icon(
                  CupertinoIcons.chevron_up,
                  size: 18,
                  color: onMoveUp != null
                      ? IosColors.label
                      : IosColors.tertiaryLabel,
                ),
              ),
            ),
            CupertinoButton(
              key: ValueKey('weather_move_down_$index'),
              padding: EdgeInsets.zero,
              minimumSize: const Size.square(CompanionSpacing.minimumTapExtent),
              onPressed: onMoveDown,
              child: Semantics(
                button: true,
                label: s.weatherMoveCityDown(city.name),
                child: Icon(
                  CupertinoIcons.chevron_down,
                  size: 18,
                  color: onMoveDown != null
                      ? IosColors.label
                      : IosColors.tertiaryLabel,
                ),
              ),
            ),
          ],
          CupertinoButton(
            key: ValueKey('weather_delete_$index'),
            padding: EdgeInsets.zero,
            minimumSize: const Size.square(CompanionSpacing.minimumTapExtent),
            onPressed: onDelete,
            child: Semantics(
              button: true,
              label: s.weatherDeleteCityAction(city.name),
              child: Icon(
                CupertinoIcons.trash,
                size: 18,
                color: onDelete != null
                    ? IosColors.systemRed
                    : IosColors.tertiaryLabel,
              ),
            ),
          ),
        ],
      ),
    );
  }
}

class _WeatherCityEditorScreen extends StatefulWidget {
  final WeatherCityCatalog catalog;
  final WeatherCity? initialCity;
  final List<WeatherCity> existingCities;
  final int? editingIndex;

  const _WeatherCityEditorScreen({
    required this.catalog,
    required this.existingCities,
    this.initialCity,
    this.editingIndex,
  });

  @override
  State<_WeatherCityEditorScreen> createState() =>
      _WeatherCityEditorScreenState();
}

class _WeatherCityEditorScreenState extends State<_WeatherCityEditorScreen> {
  static const Duration _searchDebounce = Duration(milliseconds: 200);

  late final TextEditingController _searchController;
  late final TextEditingController _nameController;
  late final TextEditingController _latController;
  late final TextEditingController _lonController;
  late final TextEditingController _tzController;

  Timer? _debounceTimer;
  int _searchGeneration = 0;
  bool _searching = false;
  bool _hasSearched = false;
  bool _validating = false;
  List<WeatherCity> _suggestions = const [];
  String? _errorText;
  bool _nameError = false;
  bool _latError = false;
  bool _lonError = false;
  bool _tzError = false;

  bool get _isEditing => widget.initialCity != null;

  @override
  void initState() {
    super.initState();
    final initial = widget.initialCity;
    _searchController = TextEditingController();
    _nameController = TextEditingController(text: initial?.name ?? '');
    // Preserve full floating-point coordinate precision on edit.
    _latController = TextEditingController(
      text: initial != null ? initial.latitude.toString() : '',
    );
    _lonController = TextEditingController(
      text: initial != null ? initial.longitude.toString() : '',
    );
    _tzController = TextEditingController(text: initial?.timeZone ?? '');
  }

  @override
  void dispose() {
    _debounceTimer?.cancel();
    _searchController.dispose();
    _nameController.dispose();
    _latController.dispose();
    _lonController.dispose();
    _tzController.dispose();
    super.dispose();
  }

  void _onSearchChanged(String raw) {
    _debounceTimer?.cancel();
    final query = raw.trim();
    if (query.length < 2) {
      _searchGeneration++;
      setState(() {
        _searching = false;
        _hasSearched = false;
        _suggestions = const [];
      });
      return;
    }
    final generation = ++_searchGeneration;
    setState(() => _searching = true);
    _debounceTimer = Timer(_searchDebounce, () async {
      final results = await widget.catalog.search(query, limit: 8);
      if (!mounted || generation != _searchGeneration) return;
      setState(() {
        _searching = false;
        _hasSearched = true;
        _suggestions = results;
      });
    });
  }

  void _applySuggestion(WeatherCity suggestion) {
    _debounceTimer?.cancel();
    _searchGeneration++;
    _nameController.text = suggestion.name;
    _latController.text = suggestion.latitude.toString();
    _lonController.text = suggestion.longitude.toString();
    _tzController.text = suggestion.timeZone;
    _searchController.clear();
    setState(() {
      _searching = false;
      _hasSearched = false;
      _suggestions = const [];
      _errorText = null;
      _nameError = false;
      _latError = false;
      _lonError = false;
      _tzError = false;
    });
  }

  Future<void> _save() async {
    if (_validating) return;
    final s = Strings.of(context);
    final rawName = _nameController.text;
    final rawTz = _tzController.text;
    final lat = double.tryParse(_latController.text.trim().replaceAll(',', '.'));
    final lon = double.tryParse(_lonController.text.trim().replaceAll(',', '.'));

    final nameValid = WeatherCity.isValidName(rawName);
    final latValid = lat != null && WeatherCity.isValidLatitude(lat);
    final lonValid = lon != null && WeatherCity.isValidLongitude(lon);
    final tzSyntaxValid = WeatherCity.isValidTimeZone(rawTz);

    if (!nameValid || !latValid || !lonValid || !tzSyntaxValid) {
      setState(() {
        _errorText = s.weatherCityInvalid;
        _nameError = !nameValid;
        _latError = !latValid;
        _lonError = !lonValid;
        _tzError = !tzSyntaxValid;
      });
      return;
    }

    final candidate = WeatherCity.tryCreate(
      name: rawName,
      latitude: lat,
      longitude: lon,
      timeZone: rawTz,
    );
    if (candidate == null) {
      setState(() {
        _errorText = s.weatherCityInvalid;
        _nameError = true;
        _latError = true;
        _lonError = true;
        _tzError = true;
      });
      return;
    }

    for (var i = 0; i < widget.existingCities.length; i++) {
      if (i == widget.editingIndex) continue;
      if (widget.existingCities[i].sameCoordinates(candidate)) {
        setState(() {
          _errorText = s.weatherCityDuplicate;
          _nameError = false;
          _latError = true;
          _lonError = true;
          _tzError = false;
        });
        return;
      }
    }

    setState(() {
      _validating = true;
      _errorText = null;
      _nameError = false;
      _latError = false;
      _lonError = false;
      _tzError = false;
    });

    final knownTz = await widget.catalog.isKnownTimeZone(candidate.timeZone);
    if (!mounted) return;
    if (!knownTz) {
      setState(() {
        _validating = false;
        _errorText = s.weatherCityInvalid;
        _tzError = true;
      });
      return;
    }

    Navigator.of(context).pop(candidate);
  }

  Widget _buildField({
    required Key fieldKey,
    required String label,
    required String placeholder,
    required TextEditingController controller,
    required bool hasError,
    TextInputType keyboardType = TextInputType.text,
  }) {
    return Padding(
      padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 10),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(
            label,
            style: const TextStyle(
              color: IosColors.secondaryLabel,
              fontSize: 13,
              fontWeight: FontWeight.w500,
              letterSpacing: -0.08,
            ),
          ),
          const SizedBox(height: 6),
          CupertinoTextField(
            key: fieldKey,
            controller: controller,
            placeholder: placeholder,
            placeholderStyle: iosTextFieldPlaceholderStyle,
            style: const TextStyle(color: IosColors.label, fontSize: 16),
            decoration: iosTextFieldDecoration(hasError: hasError),
            padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 12),
            keyboardType: keyboardType,
            autocorrect: false,
            onChanged: (_) {
              if (_errorText != null) {
                setState(() {
                  _errorText = null;
                  _nameError = false;
                  _latError = false;
                  _lonError = false;
                  _tzError = false;
                });
              }
            },
          ),
        ],
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    return IosSubpageScaffold(
      title: _isEditing ? s.weatherEditCity : s.weatherAddCity,
      trailing: CupertinoButton(
        key: const ValueKey('weather_editor_save_nav_button'),
        padding: const EdgeInsets.symmetric(horizontal: 8),
        minimumSize: const Size.square(CompanionSpacing.minimumTapExtent),
        onPressed: _validating ? null : _save,
        child: Text(
          s.weatherSaveCity,
          style: TextStyle(
            color: _validating
                ? IosColors.secondaryLabel
                : IosColors.systemOrange,
            fontWeight: FontWeight.w600,
          ),
        ),
      ),
      children: [
        Padding(
          padding: const EdgeInsets.fromLTRB(
            CompanionSpacing.pageInset,
            10,
            CompanionSpacing.pageInset,
            6,
          ),
          child: CupertinoSearchTextField(
            key: const ValueKey('weather_editor_search_field'),
            controller: _searchController,
            onChanged: _onSearchChanged,
            placeholder: s.weatherSearchCity,
            placeholderStyle: iosTextFieldPlaceholderStyle,
            style: const TextStyle(color: IosColors.label, fontSize: 16),
            backgroundColor: IosColors.searchFieldBackground,
            borderRadius: BorderRadius.circular(14),
            itemColor: IosColors.secondaryLabel,
          ),
        ),
        if (_searching)
          const Padding(
            padding: EdgeInsets.symmetric(vertical: 12),
            child: Center(child: CupertinoActivityIndicator()),
          )
        else if (_suggestions.isNotEmpty)
          IosListSection(
            children: [
              for (var i = 0; i < _suggestions.length; i++)
                IosListTile(
                  key: ValueKey('weather_suggestion_$i'),
                  title: _suggestions[i].name,
                  subtitle: _suggestions[i].regionLabel != null
                      ? '${_suggestions[i].regionLabel} · ${_suggestions[i].timeZone}'
                      : _suggestions[i].timeZone,
                  showChevron: false,
                  onTap: () => _applySuggestion(_suggestions[i]),
                ),
            ],
          )
        else if (_hasSearched)
          IosListSection(
            children: [
              Padding(
                padding: const EdgeInsets.symmetric(
                  horizontal: 16,
                  vertical: 14,
                ),
                child: Text(
                  s.weatherSearchNoResults,
                  style: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 15,
                  ),
                ),
              ),
            ],
          ),
        if (_errorText != null)
          WatchStatusBanner.feedback(
            key: const ValueKey('weather_editor_error_banner'),
            text: _errorText!,
            isError: true,
          ),
        IosListSection(
          header: s.weatherManualEntryHeader,
          footer: s.weatherCityDataSource,
          children: [
            _buildField(
              fieldKey: const ValueKey('weather_field_name'),
              label: s.weatherCityName,
              placeholder: s.weatherCityName,
              controller: _nameController,
              hasError: _nameError,
            ),
            _buildField(
              fieldKey: const ValueKey('weather_field_lat'),
              label: s.weatherCityLatitude,
              placeholder: '41.8781',
              controller: _latController,
              hasError: _latError,
              keyboardType: const TextInputType.numberWithOptions(
                signed: true,
                decimal: true,
              ),
            ),
            _buildField(
              fieldKey: const ValueKey('weather_field_lon'),
              label: s.weatherCityLongitude,
              placeholder: '-87.6298',
              controller: _lonController,
              hasError: _lonError,
              keyboardType: const TextInputType.numberWithOptions(
                signed: true,
                decimal: true,
              ),
            ),
            _buildField(
              fieldKey: const ValueKey('weather_field_tz'),
              label: s.weatherCityTimeZone,
              placeholder: s.weatherCityTimeZoneHint,
              controller: _tzController,
              hasError: _tzError,
            ),
          ],
        ),
        Padding(
          padding: const EdgeInsets.fromLTRB(
            CompanionSpacing.pageInset,
            12,
            CompanionSpacing.pageInset,
            16,
          ),
          child: SizedBox(
            width: double.infinity,
            child: IosFilledButton(
              key: const ValueKey('weather_editor_save_button'),
              onPressed: _validating ? null : _save,
              child: Text(s.weatherSaveCity),
            ),
          ),
        ),
      ],
    );
  }
}
