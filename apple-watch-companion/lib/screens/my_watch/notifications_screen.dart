import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../models/notification_relay_state.dart';
import '../../providers/watch_provider.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_nav_bar.dart';
import '../../widgets/notification_relay_panel.dart';

class NotificationsScreen extends StatelessWidget {
  final String? previousPageTitle;
  const NotificationsScreen({super.key, this.previousPageTitle});

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final notifications = context
        .select<WatchProvider, NotificationRelayState>((p) => p.notifications);
    final provider = context.read<WatchProvider>();
    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(
        title: s.notifications,
        previousPageTitle: previousPageTitle ?? s.myWatch,
      ),
      child: SafeArea(
        child: NotificationRelayPanel(
          state: notifications,
          lazyScrollView: true,
          requestAccess: provider.requestNotificationAccess,
          setPolicy: provider.setNotificationRelay,
          setOnlyWhenScreenOff: (enabled) => provider.setNotificationRelay(
            enabled,
            mode: 'onlyWhenScreenOff',
          ),
          retryPending: provider.retryPendingNotifications,
          operationStream: provider.operationStatusStream,
          sendTest: () => provider.queueTestNotification(
            s.testMessage,
            s.notificationTestBody,
          ),
        ),
      ),
    );
  }
}
