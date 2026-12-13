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
import '../../widgets/liquid_glass/liquid_glass_surface.dart';
import '../../widgets/liquid_glass/liquid_glass_tab_bar.dart';
import '../../widgets/native_face_collection_panel.dart';
import '../../widgets/phone_find_panel.dart';
import '../../widgets/watch_connection_card.dart';
import '../connection/watch_connection_screen.dart';
import '../face_gallery/native_face_editor_screen.dart';
import '../face_gallery/native_face_library_screen.dart';
import '../face_gallery/native_face_presentation.dart';
import '../face_gallery/native_face_preview.dart';
import 'my_watch_sections.dart';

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

  Widget? _buildActiveFacePreview(
    BuildContext context,
    _MyWatchSlice slice,
    NativeFaceCollection? visibleCachedFaces,
  ) {
    final selectedFace =
        slice.selectedFace ??
        (visibleCachedFaces?.selected == null
            ? null
            : visibleCachedFaces!.face(visibleCachedFaces.selected!));
    if (selectedFace == null) return null;
    final profile = NativeFaceOptions.profile(selectedFace);
    if (profile == null) return null;
    final watch = context.read<WatchProvider>();
    final previewCatalog = slice.selectedFace != null
        ? watch.nativeFaces.collection.cachedComplicationCatalog
        : (visibleCachedFaces?.cachedComplicationCatalog ?? const {});
    return NativeFacePreview(
      template: profile,
      width: 40,
      configuration: selectedFace.cachedConfiguration,
      configurationKey: selectedFace.cachedConfigurationKey,
      fallbackToDefault: false,
      clipRounded: false,
      monogramText: watch.monogramSync.text,
      complicationCatalog: previewCatalog,
    );
  }

  void _openFace(BuildContext context, NativeWatchFace face) {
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

  void _openFaceLibrary(BuildContext context, NativeFaceController controller) {
    Navigator.of(context, rootNavigator: true).push(
      CupertinoPageRoute(
        fullscreenDialog: true,
        builder: (_) => NativeFaceLibraryScreen(
          controller: controller,
          faceTitle: nativeFaceTitle,
          monogramText: context.read<WatchProvider>().monogramSync.text,
          openFace: (face) => _openFace(context, face),
        ),
      ),
    );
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

    final cachedFaces = slice.cachedFaceCollection;
    final allowCachedFaces =
        cachedFaces != null &&
        (!connection.bridgeAvailable ||
            (connection.hasPair &&
                (connection.pairId.isEmpty ||
                    connection.pairId == cachedFaces.pair)));
    final visibleCachedFaces = allowCachedFaces ? cachedFaces : null;
    final activeFacePreview = _buildActiveFacePreview(
      context,
      slice,
      visibleCachedFaces,
    );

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
                ? MyWatchHeaderBatteryBadge(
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
                if ((!watch.nativeFaces.collection.complete ||
                        watch.nativeFaces.isMutationBaselineStale) &&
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
                  child: MyWatchSettingsSearchPill(
                    controller: _searchController,
                    placeholder: s.searchSettings,
                    onChanged: (value) => setState(() => _query = value),
                  ),
                ),
                if (normalizedQuery.isNotEmpty)
                  MyWatchSettingsSearchResults(
                    connection: connection,
                    query: normalizedQuery,
                    onOpenConnection: () => _openConnection(context),
                    onOpenFaceLibrary: () =>
                        _openFaceLibrary(context, slice.nativeFaces),
                    onPushScreen: (screen) => _push(context, screen),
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
                      openFace: (face) => _openFace(context, face),
                      controller: slice.nativeFaces,
                      cachedCollection: visibleCachedFaces,
                      productType: connection.productType,
                      monogramText: context
                          .read<WatchProvider>()
                          .monogramSync
                          .text,
                      manage: () =>
                          _openFaceLibrary(context, slice.nativeFaces),
                    ),
                  MyWatchSettingsGroups(
                    connection: connection,
                    updateBadge: slice.updateBadge,
                    onPushScreen: (screen) => _push(context, screen),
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
