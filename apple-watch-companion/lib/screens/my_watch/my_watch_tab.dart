import '../../l10n/strings.dart';
import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../controllers/native_face_controller.dart';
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
import '../../widgets/native_face_collection_panel.dart';
import '../../widgets/phone_find_panel.dart';
import '../../widgets/watch_connection_card.dart';
import '../connection/watch_connection_screen.dart';
import '../face_gallery/native_face_editor_screen.dart';
import '../face_gallery/native_face_library_screen.dart';
import '../face_gallery/native_face_presentation.dart';
import '../face_gallery/native_face_preview.dart';
import 'general_settings_screen.dart';
import 'health_activity_screen.dart';
import 'notifications_screen.dart';

typedef _MyWatchSlice = ({
  bool isConnected,
  int? batteryLevel,
  bool? isCharging,
  PhoneFindState phoneFind,
  NativeFaceController nativeFaces,
  String? selectedFaceId,
  NativeWatchFace? selectedFace,
  bool updateBadge,
});

class MyWatchTab extends StatelessWidget {
  const MyWatchTab({super.key});

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final slice = context.select<WatchProvider, _MyWatchSlice>((p) {
      final selectedId = p.faceCollection.selected;
      final phase = p.softwareUpdate.phase;
      return (
        isConnected: p.device.isConnected,
        batteryLevel: p.device.telemetry.batteryLevel,
        isCharging: p.device.telemetry.isCharging,
        phoneFind: p.phoneFind,
        nativeFaces: p.nativeFaces,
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

    Widget? activeFacePreview;
    final selectedFace = slice.selectedFace;
    if (selectedFace != null) {
      final profile = NativeFaceOptions.profile(selectedFace);
      if (profile != null) {
        activeFacePreview = NativeFacePreview(
          template: profile,
          width: 38,
          configuration: selectedFace.configuration,
          fallbackToDefault: false,
        );
      }
    }

    final showPhoneFindBanner =
        connection.features.phoneFind &&
        (slice.phoneFind.active ||
            (slice.phoneFind.available && !slice.phoneFind.flashPermission));

    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      child: CustomScrollView(
        physics: const BouncingScrollPhysics(
          parent: AlwaysScrollableScrollPhysics(),
        ),
        slivers: [
          CupertinoSliverNavigationBar(
            largeTitle: Text(s.myWatch),
            backgroundColor: IosColors.barBackground,
            border: const Border(
              bottom: BorderSide(color: IosColors.hairlineBorder, width: 0.5),
            ),
            // Authentic iOS Watch.app places "All Watches" on the top-left.
            leading: CupertinoButton(
              padding: EdgeInsets.zero,
              minimumSize: const Size(44, 44),
              onPressed: () => _openConnection(context),
              child: Text(
                s.allWatches,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: const TextStyle(
                  color: IosColors.systemOrange,
                  fontSize: 17,
                  fontWeight: FontWeight.w400,
                  letterSpacing: -0.41,
                ),
              ),
            ),
          ),
          if (slice.isConnected && connection.features.telemetry)
            CupertinoSliverRefreshControl(
              onRefresh: () async {
                await context.read<WatchProvider>().refreshDeviceInfo();
              },
            ),
          SliverToBoxAdapter(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                const SizedBox(height: CompanionSpacing.contentGap),
                Padding(
                  padding: const EdgeInsets.symmetric(horizontal: 16),
                  child: WatchConnectionCard(
                    state: connection,
                    showChevron: true,
                    activeFacePreview: activeFacePreview,
                    batteryLevel: slice.batteryLevel,
                    isCharging: slice.isCharging,
                    onTap: () => _openConnection(context),
                  ),
                ),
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
                    productType: connection.productType,
                    manage: () =>
                        Navigator.of(context, rootNavigator: true).push(
                          CupertinoPageRoute(
                            fullscreenDialog: true,
                            builder: (_) => NativeFaceLibraryScreen(
                              controller: slice.nativeFaces,
                              faceTitle: nativeFaceTitle,
                              openFace: (face) =>
                                  openFace(face, fromLibrary: true),
                            ),
                          ),
                        ),
                  ),
                if (connection.features.watchSettings ||
                    connection.features.telemetry ||
                    connection.features.softwareUpdates ||
                    connection.features.notifications ||
                    connection.features.health)
                  IosListSection(
                    margin: const EdgeInsets.fromLTRB(16, 10, 16, 12),
                    children: [
                      if (connection.features.watchSettings ||
                          connection.features.telemetry ||
                          connection.features.softwareUpdates)
                        IosListTile(
                          icon: CupertinoIcons.gear_alt_fill,
                          iconBackgroundColor: IosColors.systemGray,
                          title: s.general,
                          trailing: slice.updateBadge
                              ? Row(
                                  mainAxisSize: MainAxisSize.min,
                                  children: [
                                    Container(
                                      padding: const EdgeInsets.symmetric(
                                        horizontal: 7,
                                        vertical: 2,
                                      ),
                                      decoration: BoxDecoration(
                                        color: IosColors.systemRed,
                                        borderRadius: BorderRadius.circular(10),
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
                                )
                              : null,
                          onTap: () {
                            Navigator.of(context).push(
                              CupertinoPageRoute(
                                builder: (_) => const GeneralSettingsScreen(),
                              ),
                            );
                          },
                        ),
                      if (connection.features.notifications)
                        IosListTile(
                          icon: CupertinoIcons.bell_fill,
                          iconBackgroundColor: IosColors.systemRed,
                          title: s.notifications,
                          onTap: () {
                            Navigator.of(context).push(
                              CupertinoPageRoute(
                                builder: (_) => const NotificationsScreen(),
                              ),
                            );
                          },
                        ),
                      if (connection.features.health)
                        IosListTile(
                          icon: CupertinoIcons.heart_fill,
                          iconBackgroundColor: IosColors.activityRed,
                          title: s.activityHealth,
                          onTap: () {
                            Navigator.of(context).push(
                              CupertinoPageRoute(
                                builder: (_) => const HealthActivityScreen(),
                              ),
                            );
                          },
                        ),
                    ],
                  ),
              ],
            ),
          ),
          const SliverSafeArea(
            top: false,
            sliver: SliverToBoxAdapter(
              child: SizedBox(height: CompanionSpacing.pageInset + 8),
            ),
          ),
        ],
      ),
    );
  }

  void _openConnection(BuildContext context) {
    Navigator.of(
      context,
      rootNavigator: true,
    ).push(CupertinoPageRoute(builder: (_) => const WatchConnectionScreen()));
  }
}
