import 'dart:async';
import 'dart:typed_data';
import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../models/notification_relay_state.dart';
import '../../models/watch_features.dart';
import '../../providers/watch_provider.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_nav_bar.dart';
import '../../widgets/liquid_glass/liquid_glass_tab_bar.dart';
import '../../widgets/notification_relay_panel.dart';

typedef _NotificationsScreenSlice = ({
  NotificationRelayState notifications,
  WatchFeatures features,
  Map<String, Uint8List> appIcons,
  bool catalogLoading,
  int cacheGeneration,
});

class NotificationsScreen extends StatefulWidget {
  final String? previousPageTitle;
  const NotificationsScreen({super.key, this.previousPageTitle});

  @override
  State<NotificationsScreen> createState() => _NotificationsScreenState();
}

class _NotificationsScreenState extends State<NotificationsScreen> {
  bool _lastAvailable = false;
  bool _lastConnected = false;
  int _lastRequestedRevision = -1;
  int _lastRequestedGeneration = -1;

  void _ensureCatalogLoaded(
    WatchProvider provider,
    NotificationRelayState notifications,
    int cacheGeneration,
  ) {
    if (!notifications.available) {
      _lastAvailable = false;
      _lastConnected = false;
      _lastRequestedRevision = -1;
      _lastRequestedGeneration = -1;
      return;
    }
    if (notifications.apps.isNotEmpty) {
      _lastAvailable = true;
      _lastConnected = notifications.connected;
      _lastRequestedRevision = notifications.catalogRevision;
      _lastRequestedGeneration = cacheGeneration;
      return;
    }
    final reconnected = !_lastConnected && notifications.connected;
    final shouldRequest =
        !_lastAvailable ||
        reconnected ||
        notifications.catalogRevision != _lastRequestedRevision ||
        cacheGeneration != _lastRequestedGeneration;
    _lastAvailable = true;
    _lastConnected = notifications.connected;
    if (!shouldRequest) return;
    _lastRequestedRevision = notifications.catalogRevision;
    _lastRequestedGeneration = cacheGeneration;
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!mounted) return;
      unawaited(provider.listNotificationApps());
    });
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final slice = context.select<WatchProvider, _NotificationsScreenSlice>(
      (p) => (
        notifications: p.notifications,
        features: p.features,
        appIcons: p.notificationAppIcons,
        catalogLoading: p.notificationCatalogLoading,
        cacheGeneration: p.notificationCacheGeneration,
      ),
    );
    final provider = context.read<WatchProvider>();
    _ensureCatalogLoaded(provider, slice.notifications, slice.cacheGeneration);
    final watchOnlyDesktop =
        !slice.notifications.available &&
        slice.features.known &&
        !slice.features.notifications &&
        (slice.features.watchNotifications || slice.features.watchSettings);
    final bottomClearance = LiquidGlassChromeScope.bottomClearanceOf(context);
    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(
        title: s.notifications,
        previousPageTitle: widget.previousPageTitle ?? s.myWatch,
      ),
      child: Padding(
        padding: EdgeInsets.only(
          top: MediaQuery.paddingOf(context).top + 54,
          bottom: bottomClearance,
        ),
        child: NotificationRelayPanel(
          state: slice.notifications,
          lazyScrollView: true,
          showForwardingSection: !watchOnlyDesktop,
          watchSettingsAvailable:
              watchOnlyDesktop && slice.features.watchSettings,
          watchDiagnosticsAvailable:
              watchOnlyDesktop && slice.features.watchNotifications,
          requestAccess: provider.requestNotificationAccess,
          setPolicy: provider.setNotificationRelay,
          setScreenOnMode: provider.setNotificationScreenOnMode,
          setMirrorDnd: provider.setNotificationMirrorDnd,
          setWatchNotificationSetting: provider.setWatchNotificationSetting,
          setAppConfig: provider.setNotificationAppConfig,
          setBulkApps: provider.setBulkNotificationApps,
          setFeature: (mode, enabled) =>
              provider.setNotificationRelay(enabled, mode: mode),
          retryPending: provider.retryPendingNotifications,
          loadDiagnostics: provider.loadNotificationDiagnostics,
          appIcons: slice.appIcons,
          loadAppIcons: provider.loadNotificationAppIcons,
          catalogLoading: slice.catalogLoading,
          operationStream: provider.operationStatusStream,
          sendCustomTest: ({title, message}) => provider.queueTestNotification(
            title ?? s.testMessage,
            message ?? s.notificationTestBody,
          ),
        ),
      ),
    );
  }
}
