import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../controllers/native_face_controller.dart';
import '../../l10n/strings.dart';
import '../../models/native_face_collection.dart';
import '../../models/phone_find_state.dart';
import '../../models/watch_connection_state.dart';
import '../../providers/watch_connection_provider.dart';
import '../../providers/watch_provider.dart';
import '../../services/native_face_options.dart';
import '../../theme/companion_spacing.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/liquid_glass/liquid_glass_surface.dart';
import '../../widgets/liquid_glass/liquid_glass_tab_bar.dart';
import '../../widgets/native_face_collection_panel.dart';
import '../../widgets/phone_find_panel.dart';
import '../../widgets/watch_connection_card.dart';
import '../connection/watch_connection_screen.dart';
import '../connection/watch_diagnostics_screen.dart';
import '../face_gallery/native_face_editor_screen.dart';
import '../face_gallery/native_face_library_screen.dart';
import '../face_gallery/native_face_presentation.dart';
import '../face_gallery/native_face_preview.dart';
import 'about_device_screen.dart';
import 'general_settings_screen.dart';
import 'health_activity_screen.dart';
import 'notifications_screen.dart';
import 'orientation_screen.dart';
import 'software_update_screen.dart';
import 'storage_screen.dart';

typedef _MyWatchSlice = ({
  bool isConnected,
  int? batteryLevel,
  bool? isCharging,
  PhoneFindState phoneFind,
  NativeFaceController nativeFaces,
  NativeFaceCollection? cachedFaceCollection,
  bool faceProfilesLoaded,
  String? selectedFaceId,
  NativeWatchFace? selectedFace,
  bool updateBadge,
});

class MyWatchTab extends StatefulWidget {
  const MyWatchTab({super.key});

  @override
  State<MyWatchTab> createState() => _MyWatchTabState();
}

class _MyWatchTabState extends State<MyWatchTab> {
  final TextEditingController _searchController = TextEditingController();
  String _query = '';

  @override
  void dispose() {
    _searchController.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final slice = context.select<WatchProvider, _MyWatchSlice>((p) {
      final selectedId = p.nativeFaces.activeSelectedId;
      final phase = p.softwareUpdate.phase;
      return (
        isConnected: p.device.isConnected,
        batteryLevel: p.device.telemetry.batteryLevel,
        isCharging: p.device.telemetry.isCharging,
        phoneFind: p.phoneFind,
        nativeFaces: p.nativeFaces,
        cachedFaceCollection: p.cachedFaceCollection,
        faceProfilesLoaded: p.faceProfilesLoaded,
        selectedFaceId: selectedId,
        selectedFace: selectedId == null
            ? null
            : p.faceCollection.face(selectedId),
        updateBadge:
            p.softwareUpdate.connected &&
            (phase == 'AVAILABLE' || phase == 'PREPARED'),
      );
    });
    final connection = context
        .select<WatchConnectionProvider, WatchConnectionState>((c) => c.state);

    void openFace(NativeWatchFace face, {bool fromLibrary = false}) {
      final collection = context.read<WatchProvider>().faceCollection;
      final current = collection.face(face.id);
      if (current == null ||
          collection.pair == null ||
          collection.epoch == null) {
        return;
      }
      Navigator.of(context, rootNavigator: true).push(
        CupertinoPageRoute(
          builder: (_) => NativeFaceEditorScreen(
            face: current,
            pair: collection.pair!,
            epoch: collection.epoch!,
          ),
        ),
      );
    }

    void openFaceLibrary() {
      Navigator.of(context, rootNavigator: true).push(
        CupertinoPageRoute(
          fullscreenDialog: true,
          builder: (_) => NativeFaceLibraryScreen(
            controller: slice.nativeFaces,
            faceTitle: nativeFaceTitle,
            monogramText: context.read<WatchProvider>().monogramSync.text,
            openFace: (face) => openFace(face, fromLibrary: true),
          ),
        ),
      );
    }

    final cachedFaces = slice.cachedFaceCollection;
    final allowCachedFaces =
        cachedFaces != null &&
        (!connection.bridgeAvailable ||
            (connection.hasPair &&
                (connection.pairId.isEmpty ||
                    connection.pairId == cachedFaces.pair)));
    final visibleCachedFaces = allowCachedFaces ? cachedFaces : null;

    Widget? activeFacePreview;
    final selectedFace =
        slice.selectedFace ??
        (visibleCachedFaces?.selected == null
            ? null
            : visibleCachedFaces!.face(visibleCachedFaces.selected!));
    if (selectedFace != null) {
      final profile = NativeFaceOptions.profile(selectedFace);
      if (profile != null) {
        final previewCatalog = slice.selectedFace != null
            ? context
                  .read<WatchProvider>()
                  .nativeFaces
                  .collection
                  .cachedComplicationCatalog
            : (visibleCachedFaces?.cachedComplicationCatalog ?? const {});
        activeFacePreview = NativeFacePreview(
          template: profile,
          width: 40,
          configuration: selectedFace.cachedConfiguration,
          configurationKey: selectedFace.cachedConfigurationKey,
          fallbackToDefault: false,
          clipRounded: false,
          monogramText: context.read<WatchProvider>().monogramSync.text,
          complicationCatalog: previewCatalog,
        );
      }
    }

    final showPhoneFindBanner =
        connection.features.phoneFind &&
        (slice.phoneFind.active ||
            (slice.phoneFind.available && !slice.phoneFind.flashPermission));

    final showConnectionCard =
        !connection.connected ||
        !connection.hasPair ||
        !connection.bridgeAvailable ||
        connection.setupRunning ||
        connection.pinRequired ||
        connection.needsWatchConfirmation;

    final headerTitle =
        connection.connected &&
            connection.hasPair &&
            connection.modelName.isNotEmpty
        ? connection.modelName
        : s.myWatch;

    final validBattery =
        slice.batteryLevel != null &&
        slice.batteryLevel! >= 0 &&
        slice.batteryLevel! <= 100;

    final bottomClearance = LiquidGlassChromeScope.bottomClearanceOf(context);
    final normalizedQuery = _query.trim().toLowerCase();

    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      child: CustomScrollView(
        physics: const BouncingScrollPhysics(
          parent: AlwaysScrollableScrollPhysics(),
        ),
        slivers: [
          CupertinoSliverNavigationBar(
            largeTitle: Text(headerTitle),
            backgroundColor: IosColors.systemBackground,
            border: null,
            // Authentic iOS 26.2 Watch.app floating glass pill "All Watches".
            leading: LiquidGlassPillButton(
              label: s.allWatches,
              onPressed: () => _openConnection(context),
            ),
            trailing: connection.connected && validBattery
                ? _HeaderBatteryBadge(
                    level: slice.batteryLevel!,
                    charging: slice.isCharging == true,
                    onTap: () => _openConnection(context),
                  )
                : null,
          ),
          if (slice.isConnected && connection.features.telemetry)
            CupertinoSliverRefreshControl(
              onRefresh: () async {
                final watch = context.read<WatchProvider>();
                await watch.refreshDeviceInfo();
                if (!watch.nativeFaces.collection.complete &&
                    !watch.nativeFaces.busy) {
                  await watch.nativeFaces.refresh();
                }
              },
            ),
          SliverToBoxAdapter(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                if (showConnectionCard) ...[
                  const SizedBox(height: CompanionSpacing.contentGap),
                  Padding(
                    padding: const EdgeInsets.symmetric(
                      horizontal: CompanionSpacing.pageInset,
                    ),
                    child: WatchConnectionCard(
                      state: connection,
                      showChevron: true,
                      activeFacePreview: activeFacePreview,
                      batteryLevel: slice.batteryLevel,
                      isCharging: slice.isCharging,
                      onTap: () => _openConnection(context),
                    ),
                  ),
                ],
                // iOS 26.2 inline "Search Settings" rounded pill (`44 pt` height).
                Padding(
                  padding: const EdgeInsets.fromLTRB(
                    CompanionSpacing.pageInset,
                    12,
                    CompanionSpacing.pageInset,
                    6,
                  ),
                  child: _SettingsSearchPill(
                    controller: _searchController,
                    placeholder: s.searchSettings,
                    onChanged: (value) => setState(() => _query = value),
                  ),
                ),
                if (normalizedQuery.isNotEmpty)
                  _buildSearchResults(
                    context,
                    s,
                    connection,
                    slice,
                    normalizedQuery,
                    openFaceLibrary,
                  )
                else ...[
                  if (showPhoneFindBanner)
                    PhoneFindPanel(
                      state: slice.phoneFind,
                      stop: () => context.read<WatchProvider>().stopPhonePing(),
                      permission: () => context
                          .read<WatchProvider>()
                          .requestPhoneFlashPermission(),
                    ),
                  if (connection.features.nativeFaces)
                    NativeFaceCollectionPanel(
                      faceTitle: nativeFaceTitle,
                      openFace: openFace,
                      controller: slice.nativeFaces,
                      cachedCollection: visibleCachedFaces,
                      productType: connection.productType,
                      monogramText: context
                          .read<WatchProvider>()
                          .monogramSync
                          .text,
                      manage: openFaceLibrary,
                    ),
                  // Group 1: Watch interactive surfaces (Notifications, Health)
                  if (connection.features.notifications ||
                      connection.features.health)
                    IosListSection(
                      margin: const EdgeInsets.fromLTRB(
                        CompanionSpacing.pageInset,
                        10,
                        CompanionSpacing.pageInset,
                        8,
                      ),
                      children: [
                        if (connection.features.notifications)
                          IosListTile(
                            icon: CupertinoIcons.bell_fill,
                            iconBackgroundColor: IosColors.systemRed,
                            title: s.notifications,
                            onTap: () => _push(
                              context,
                              const NotificationsScreen(),
                            ),
                          ),
                        if (connection.features.health)
                          IosListTile(
                            icon: CupertinoIcons.heart_fill,
                            iconBackgroundColor: IosColors.activityRed,
                            title: s.activityHealth,
                            onTap: () => _push(
                              context,
                              const HealthActivityScreen(),
                            ),
                          ),
                      ],
                    ),
                  // Group 2: System Settings (General, Orientation, Updates, Storage)
                  if (connection.features.watchSettings ||
                      connection.features.telemetry ||
                      connection.features.softwareUpdates)
                    IosListSection(
                      margin: const EdgeInsets.fromLTRB(
                        CompanionSpacing.pageInset,
                        8,
                        CompanionSpacing.pageInset,
                        12,
                      ),
                      children: [
                        IosListTile(
                          icon: CupertinoIcons.gear_alt_fill,
                          iconBackgroundColor: IosColors.systemGray,
                          title: s.general,
                          trailing: slice.updateBadge
                              ? _UpdateCountBadge()
                              : null,
                          onTap: () => _push(
                            context,
                            const GeneralSettingsScreen(),
                          ),
                        ),
                        if (connection.features.watchSettings)
                          IosListTile(
                            icon: CupertinoIcons.arrow_2_circlepath,
                            iconBackgroundColor: IosColors.systemBlue,
                            title: s.orientationTime,
                            onTap: () => _push(
                              context,
                              const OrientationScreen(),
                            ),
                          ),
                        if (connection.features.softwareUpdates)
                          IosListTile(
                            icon: CupertinoIcons.arrow_down_circle_fill,
                            iconBackgroundColor: IosColors.systemIndigo,
                            title: s.softwareUpdate,
                            trailing: slice.updateBadge
                                ? _UpdateCountBadge()
                                : null,
                            onTap: () => _push(
                              context,
                              const SoftwareUpdateScreen(),
                            ),
                          ),
                        if (connection.features.telemetry)
                          IosListTile(
                            icon: CupertinoIcons.tray_full_fill,
                            iconBackgroundColor: IosColors.systemTeal,
                            title: s.storage,
                            onTap: () => _push(context, const StorageScreen()),
                          ),
                      ],
                    ),
                ],
              ],
            ),
          ),
          SliverToBoxAdapter(child: SizedBox(height: bottomClearance)),
        ],
      ),
    );
  }

  Widget _buildSearchResults(
    BuildContext context,
    AppLocalizations s,
    WatchConnectionState connection,
    _MyWatchSlice slice,
    String query,
    VoidCallback openFaceLibrary,
  ) {
    final entries = <({
      String title,
      String keywords,
      IconData icon,
      Color color,
      VoidCallback onTap,
    })>[
      (
        title: s.allWatches,
        keywords: 'watch pair bluetooth wifi connect disconnect unpair часы пара',
        icon: CupertinoIcons.link,
        color: IosColors.systemOrange,
        onTap: () => _openConnection(context),
      ),
      if (connection.features.nativeFaces)
        (
          title: s.myFaces,
          keywords: 'faces циферблаты edit reorder delete',
          icon: CupertinoIcons.square_grid_2x2_fill,
          color: IosColors.systemOrange,
          onTap: openFaceLibrary,
        ),
      if (connection.features.notifications)
        (
          title: s.notifications,
          keywords: 'notifications mirror alerts sms уведомления',
          icon: CupertinoIcons.bell_fill,
          color: IosColors.systemRed,
          onTap: () => _push(context, const NotificationsScreen()),
        ),
      if (connection.features.health)
        (
          title: s.activityHealth,
          keywords: 'health fitness rings heart sleep ecg workouts здоровье фитнес пульс сон',
          icon: CupertinoIcons.heart_fill,
          color: IosColors.activityRed,
          onTap: () => _push(context, const HealthActivityScreen()),
        ),
      if (connection.features.watchSettings ||
          connection.features.telemetry ||
          connection.features.softwareUpdates) ...[
        (
          title: s.general,
          keywords: 'general основные settings',
          icon: CupertinoIcons.gear_alt_fill,
          color: IosColors.systemGray,
          onTap: () => _push(context, const GeneralSettingsScreen()),
        ),
        (
          title: s.about,
          keywords: 'about model serial mac wifi seid об устройстве о часах',
          icon: CupertinoIcons.info_circle_fill,
          color: IosColors.systemBlue,
          onTap: () => _push(context, const AboutDeviceScreen()),
        ),
      ],
      if (connection.features.watchSettings)
        (
          title: s.orientationTime,
          keywords: 'orientation wrist crown left right 24 положение запястье',
          icon: CupertinoIcons.arrow_2_circlepath,
          color: IosColors.systemBlue,
          onTap: () => _push(context, const OrientationScreen()),
        ),
      if (connection.features.softwareUpdates)
        (
          title: s.softwareUpdate,
          keywords: 'software update watchos ota обновление по',
          icon: CupertinoIcons.arrow_down_circle_fill,
          color: IosColors.systemIndigo,
          onTap: () => _push(context, const SoftwareUpdateScreen()),
        ),
      if (connection.features.telemetry)
        (
          title: s.storage,
          keywords: 'storage capacity memory songs photos хранилище память',
          icon: CupertinoIcons.tray_full_fill,
          color: IosColors.systemTeal,
          onTap: () => _push(context, const StorageScreen()),
        ),
      (
        title: s.watchDiagnostics,
        keywords: 'diagnostics logs bridge hal диагностика журнал',
        icon: CupertinoIcons.waveform_path_ecg,
        color: IosColors.systemGreen,
        onTap: () => _push(context, const WatchDiagnosticsScreen()),
      ),
    ];

    final matches = entries
        .where(
          (e) =>
              e.title.toLowerCase().contains(query) ||
              e.keywords.toLowerCase().contains(query),
        )
        .toList(growable: false);

    if (matches.isEmpty) {
      return Padding(
        padding: const EdgeInsets.symmetric(horizontal: 24, vertical: 36),
        child: Center(
          child: Text(
            s.searchSettingsNoMatches,
            style: const TextStyle(
              color: IosColors.secondaryLabel,
              fontSize: 16,
            ),
          ),
        ),
      );
    }

    return IosListSection(
      margin: const EdgeInsets.fromLTRB(
        CompanionSpacing.pageInset,
        8,
        CompanionSpacing.pageInset,
        12,
      ),
      children: [
        for (final match in matches)
          IosListTile(
            icon: match.icon,
            iconBackgroundColor: match.color,
            title: match.title,
            onTap: match.onTap,
          ),
      ],
    );
  }

  void _push(BuildContext context, Widget screen) {
    Navigator.of(context).push(CupertinoPageRoute(builder: (_) => screen));
  }

  void _openConnection(BuildContext context) {
    Navigator.of(
      context,
      rootNavigator: true,
    ).push(CupertinoPageRoute(builder: (_) => const WatchConnectionScreen()));
  }
}

class _SettingsSearchPill extends StatelessWidget {
  final TextEditingController controller;
  final String placeholder;
  final ValueChanged<String> onChanged;

  const _SettingsSearchPill({
    required this.controller,
    required this.placeholder,
    required this.onChanged,
  });

  @override
  Widget build(BuildContext context) {
    return SizedBox(
      height: 44,
      child: CupertinoSearchTextField(
        controller: controller,
        onChanged: onChanged,
        placeholder: placeholder,
        placeholderStyle: const TextStyle(
          color: IosColors.secondaryLabel,
          fontSize: 16,
          letterSpacing: -0.32,
        ),
        style: const TextStyle(
          color: IosColors.label,
          fontSize: 16,
          letterSpacing: -0.32,
        ),
        backgroundColor: IosColors.searchFieldBackground,
        borderRadius: BorderRadius.circular(22),
        prefixInsets: const EdgeInsetsDirectional.fromSTEB(14, 0, 6, 0),
        suffixInsets: const EdgeInsetsDirectional.fromSTEB(0, 0, 12, 0),
        itemColor: IosColors.secondaryLabel,
        itemSize: 18,
      ),
    );
  }
}

class _HeaderBatteryBadge extends StatelessWidget {
  final int level;
  final bool charging;
  final VoidCallback onTap;

  const _HeaderBatteryBadge({
    required this.level,
    required this.charging,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    final tint = charging
        ? IosColors.systemGreen
        : level <= 20
        ? IosColors.systemRed
        : IosColors.systemGreen;
    return LiquidGlassPillButton(
      label: '$level%',
      leadingIcon: charging
          ? CupertinoIcons.bolt_fill
          : CupertinoIcons.battery_75_percent,
      textColor: tint,
      padding: const EdgeInsets.symmetric(horizontal: 11),
      onPressed: onTap,
    );
  }
}

class _UpdateCountBadge extends StatelessWidget {
  @override
  Widget build(BuildContext context) {
    return Row(
      mainAxisSize: MainAxisSize.min,
      children: [
        Container(
          width: 22,
          height: 22,
          alignment: Alignment.center,
          decoration: const BoxDecoration(
            color: IosColors.systemRed,
            shape: BoxShape.circle,
          ),
          child: const Text(
            '1',
            style: TextStyle(
              color: CupertinoColors.white,
              fontSize: 12,
              fontWeight: FontWeight.w700,
            ),
          ),
        ),
        const SizedBox(width: 6),
        const Icon(
          CupertinoIcons.chevron_forward,
          color: IosColors.systemGray2,
          size: 14,
        ),
      ],
    );
  }
}
