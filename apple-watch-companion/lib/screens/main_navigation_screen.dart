import '../l10n/strings.dart';
import 'package:flutter/cupertino.dart';
import 'package:flutter/services.dart';
import 'package:provider/provider.dart';
import '../theme/ios_colors.dart';
import '../providers/watch_connection_provider.dart';
import '../widgets/apple_watch_tab_icons.dart';
import 'my_watch/my_watch_tab.dart';
import 'face_gallery/face_gallery_tab.dart';
import 'discover/discover_tab.dart';

class MainNavigationScreen extends StatefulWidget {
  const MainNavigationScreen({super.key});

  @override
  State<MainNavigationScreen> createState() => _MainNavigationScreenState();
}

class _MainNavigationScreenState extends State<MainNavigationScreen> {
  CupertinoTabController _tabController = CupertinoTabController();
  final List<CupertinoTabController> _retiredControllers = [];
  final Map<String, GlobalKey<NavigatorState>> _navigatorKeys = {
    'myWatch': GlobalKey<NavigatorState>(),
    'faceGallery': GlobalKey<NavigatorState>(),
    'discover': GlobalKey<NavigatorState>(),
  };
  int _currentIndex = 0;
  bool _facesAvailable = false;

  @override
  void dispose() {
    _tabController.dispose();
    for (final old in _retiredControllers) {
      old.dispose();
    }
    _retiredControllers.clear();
    super.dispose();
  }

  void _replaceTabController(int initialIndex) {
    final previous = _tabController;
    _retiredControllers.add(previous);
    _tabController = CupertinoTabController(initialIndex: initialIndex);
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (_retiredControllers.remove(previous)) {
        previous.dispose();
      }
    });
  }

  List<(String, Widget)> _entries(bool faces) => [
    ('myWatch', const MyWatchTab()),
    if (faces) ('faceGallery', const FaceGalleryTab()),
    ('discover', const DiscoverTab()),
  ];

  Future<void> _handleBackPop(List<(String, Widget)> tabEntries) async {
    final safeIndex = _currentIndex.clamp(0, tabEntries.length - 1);
    final activeKey = tabEntries[safeIndex].$1;
    final activeNav = _navigatorKeys[activeKey]?.currentState;
    if (activeNav != null && await activeNav.maybePop()) {
      return;
    }
    if (_currentIndex != 0 && mounted) {
      HapticFeedback.selectionClick();
      _tabController.index = 0;
      setState(() => _currentIndex = 0);
      return;
    }
    await SystemNavigator.pop();
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final faces = context.select<WatchConnectionProvider, bool>(
      (c) => c.state.features.nativeFaces,
    );
    if (faces != _facesAvailable) {
      if (_currentIndex > 0) {
        _currentIndex = _facesAvailable && _currentIndex == 1
            ? 0
            : faces
            ? 2
            : 1;
      }
      _facesAvailable = faces;
      if (_tabController.index != _currentIndex) {
        _replaceTabController(_currentIndex);
      }
    }
    final tabEntries = _entries(faces);
    if (_currentIndex >= tabEntries.length) {
      _currentIndex = 0;
      if (_tabController.index != 0) {
        _replaceTabController(0);
      }
    }

    return PopScope(
      canPop: false,
      onPopInvokedWithResult: (didPop, _) {
        if (!didPop) {
          _handleBackPop(tabEntries);
        }
      },
      child: CupertinoTabScaffold(
        controller: _tabController,
        backgroundColor: IosColors.systemBackground,
        tabBar: CupertinoTabBar(
          backgroundColor: IosColors.tabBarBackground,
          border: const Border(
            top: BorderSide(color: IosColors.hairlineBorder, width: 0.5),
          ),
          activeColor: IosColors.systemOrange,
          inactiveColor: IosColors.systemGray,
          iconSize: 24,
          currentIndex: _currentIndex,
          onTap: (index) {
            if (index == _currentIndex) {
              final safeIndex = index.clamp(0, tabEntries.length - 1);
              final activeKey = tabEntries[safeIndex].$1;
              _navigatorKeys[activeKey]?.currentState?.popUntil(
                (route) => route.isFirst,
              );
              return;
            }
            HapticFeedback.selectionClick();
            _tabController.index = index;
            setState(() => _currentIndex = index);
          },
          items: [
            BottomNavigationBarItem(
              icon: const AppleWatchTabIcon(size: 24),
              label: s.myWatch,
            ),
            if (faces)
              BottomNavigationBarItem(
                icon: const Icon(CupertinoIcons.square_grid_2x2_fill),
                label: s.faceGallery,
              ),
            BottomNavigationBarItem(
              icon: const Icon(CupertinoIcons.compass_fill),
              label: s.discover,
            ),
          ],
        ),
        tabBuilder: (context, index) {
          final safeIndex = index.clamp(0, tabEntries.length - 1);
          final (tabKey, tabWidget) = tabEntries[safeIndex];
          return CupertinoTabView(
            key: ValueKey(tabKey),
            navigatorKey: _navigatorKeys[tabKey],
            builder: (context) => tabWidget,
          );
        },
      ),
    );
  }
}
