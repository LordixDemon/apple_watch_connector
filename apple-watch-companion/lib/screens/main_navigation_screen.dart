import 'package:flutter/cupertino.dart';
import 'package:flutter/services.dart';
import 'package:provider/provider.dart';
import '../l10n/strings.dart';
import '../providers/watch_connection_provider.dart';
import '../theme/companion_spacing.dart';
import '../theme/ios_colors.dart';
import '../widgets/apple_watch_tab_icons.dart';
import '../widgets/liquid_glass/liquid_glass_tab_bar.dart';
import 'discover/discover_tab.dart';
import 'face_gallery/face_gallery_tab.dart';
import 'my_watch/health_activity_screen.dart';
import 'my_watch/my_watch_tab.dart';

class MainNavigationScreen extends StatefulWidget {
  const MainNavigationScreen({super.key});

  @override
  State<MainNavigationScreen> createState() => _MainNavigationScreenState();
}

class _MainNavigationScreenState extends State<MainNavigationScreen> {
  final Map<String, GlobalKey<NavigatorState>> _navigatorKeys = {
    'myWatch': GlobalKey<NavigatorState>(),
    'faceGallery': GlobalKey<NavigatorState>(),
    'health': GlobalKey<NavigatorState>(),
    'discover': GlobalKey<NavigatorState>(),
  };
  final Set<String> _builtTabs = {'myWatch'};
  String _activeTabKey = 'myWatch';

  List<({String key, Widget screen, LiquidGlassTabItem item})> _entries(
    AppLocalizations s, {
    required bool faces,
    required bool health,
  }) => [
    (
      key: 'myWatch',
      screen: const MyWatchTab(),
      item: LiquidGlassTabItem(
        keyId: 'myWatch',
        label: s.myWatch,
        activeColor: IosColors.systemOrange,
        iconBuilder: (color) => AppleWatchSideTabIcon(color: color, size: 25),
      ),
    ),
    if (faces)
      (
        key: 'faceGallery',
        screen: const FaceGalleryTab(),
        item: LiquidGlassTabItem(
          keyId: 'faceGallery',
          label: s.faceGallery,
          activeColor: IosColors.systemOrange,
          iconBuilder: (color) => AppleWatchTabIcon(color: color, size: 24),
        ),
      ),
    if (health)
      (
        key: 'health',
        screen: const HealthActivityScreen(),
        item: LiquidGlassTabItem(
          keyId: 'health',
          label: s.healthTab,
          activeColor: IosColors.fitnessLime,
          iconBuilder: (color) => ActivityRingsTabIcon(color: color, size: 24),
        ),
      ),
    (
      key: 'discover',
      screen: const DiscoverTab(),
      item: LiquidGlassTabItem(
        keyId: 'discover',
        label: s.discover,
        activeColor: IosColors.systemOrange,
        iconBuilder: (color) =>
            Icon(CupertinoIcons.compass_fill, color: color, size: 24),
      ),
    ),
  ];

  Future<void> _handleBackPop(
    List<({String key, Widget screen, LiquidGlassTabItem item})> tabEntries,
  ) async {
    final activeNav = _navigatorKeys[_activeTabKey]?.currentState;
    if (activeNav != null && await activeNav.maybePop()) {
      return;
    }
    if (_activeTabKey != 'myWatch' && mounted) {
      HapticFeedback.selectionClick();
      setState(() => _activeTabKey = 'myWatch');
      return;
    }
    await SystemNavigator.pop();
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final caps = context
        .select<WatchConnectionProvider, ({bool faces, bool health})>(
          (c) => (
            faces: c.state.features.nativeFaces,
            health: c.state.features.health,
          ),
        );
    final tabEntries = _entries(s, faces: caps.faces, health: caps.health);
    var activeIndex = tabEntries.indexWhere((e) => e.key == _activeTabKey);
    if (activeIndex < 0) {
      activeIndex = 0;
      _activeTabKey = tabEntries.first.key;
    }
    _builtTabs.add(_activeTabKey);

    final bottomInset = MediaQuery.paddingOf(context).bottom;
    final bottomClearance =
        bottomInset + CompanionSpacing.floatingTabBarClearance;

    return PopScope(
      canPop: false,
      onPopInvokedWithResult: (didPop, _) {
        if (!didPop) {
          _handleBackPop(tabEntries);
        }
      },
      child: ColoredBox(
        color: IosColors.systemBackground,
        child: Stack(
          children: [
            LiquidGlassChromeScope(
              bottomClearance: bottomClearance,
              child: IndexedStack(
                index: activeIndex,
                children: [
                  for (final entry in tabEntries)
                    _TabNavigatorHost(
                      key: ValueKey('tab_${entry.key}'),
                      navigatorKey: _navigatorKeys[entry.key]!,
                      built: _builtTabs.contains(entry.key),
                      child: entry.screen,
                    ),
                ],
              ),
            ),
            Positioned(
              left: 0,
              right: 0,
              bottom: 0,
              child: LiquidGlassTabBar(
                items: [for (final e in tabEntries) e.item],
                currentIndex: activeIndex,
                onTap: (index) {
                  final target = tabEntries[index];
                  if (target.key == _activeTabKey) {
                    _navigatorKeys[target.key]?.currentState?.popUntil(
                      (route) => route.isFirst,
                    );
                    return;
                  }
                  setState(() {
                    _activeTabKey = target.key;
                    _builtTabs.add(target.key);
                  });
                },
              ),
            ),
          ],
        ),
      ),
    );
  }
}

class _TabNavigatorHost extends StatelessWidget {
  final GlobalKey<NavigatorState> navigatorKey;
  final bool built;
  final Widget child;

  const _TabNavigatorHost({
    super.key,
    required this.navigatorKey,
    required this.built,
    required this.child,
  });

  @override
  Widget build(BuildContext context) {
    if (!built) return const SizedBox.shrink();
    return CupertinoTabView(
      navigatorKey: navigatorKey,
      builder: (_) => child,
    );
  }
}
