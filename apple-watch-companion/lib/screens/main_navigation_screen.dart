import 'dart:async';

import 'package:flutter/cupertino.dart';
import 'package:flutter/scheduler.dart';
import 'package:flutter/services.dart';
import 'package:provider/provider.dart';
import '../l10n/strings.dart';
import '../providers/watch_connection_provider.dart';
import '../services/app_launch_navigation.dart';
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
  final _NestedRouteTransitionTracker _transitionTracker =
      _NestedRouteTransitionTracker();
  late final Map<String, _NestedRouteTransitionObserver> _tabObservers = {
    for (final key in _navigatorKeys.keys)
      key: _NestedRouteTransitionObserver(_transitionTracker),
  };
  late final Map<String, List<NavigatorObserver>> _tabObserverLists = {
    for (final entry in _tabObservers.entries) entry.key: [entry.value],
  };
  final Set<String> _builtTabs = {'myWatch'};
  String _activeTabKey = 'myWatch';
  StreamSubscription<String>? _tabRequestSubscription;
  String? _pendingRequestedTab;

  @override
  void initState() {
    super.initState();
    _pendingRequestedTab = AppLaunchNavigation.takePendingTab();
    _tabRequestSubscription = AppLaunchNavigation.requests.listen(
      _handleRequestedTab,
    );
    unawaited(_consumeInitialLaunchTab());
  }

  Future<void> _consumeInitialLaunchTab() async {
    await AppLaunchNavigation.consumeInitialTab();
  }

  void _handleRequestedTab(String tab) {
    if (!mounted) return;
    setState(() {
      _pendingRequestedTab = tab;
    });
  }

  @override
  void dispose() {
    unawaited(_tabRequestSubscription?.cancel());
    _transitionTracker.dispose();
    super.dispose();
  }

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
    _pendingRequestedTab = null;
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
        .select<
          WatchConnectionProvider,
          ({bool known, bool faces, bool health})
        >(
          (c) => (
            known: c.state.features.known,
            faces: c.state.features.nativeFaces,
            health: c.state.features.health,
          ),
        );
    final tabEntries = _entries(s, faces: caps.faces, health: caps.health);
    final pendingTab = _pendingRequestedTab;
    if (pendingTab != null && caps.known) {
      _pendingRequestedTab = null;
      if (pendingTab == AppLaunchNavigation.healthTab && caps.health) {
        if (_activeTabKey != pendingTab) {
          _activeTabKey = pendingTab;
          _builtTabs.add(pendingTab);
        } else {
          WidgetsBinding.instance.addPostFrameCallback((_) {
            if (!mounted) return;
            _navigatorKeys[pendingTab]?.currentState?.popUntil(
              (route) => route.isFirst,
            );
          });
        }
      }
    }
    var activeIndex = tabEntries.indexWhere((e) => e.key == _activeTabKey);
    if (activeIndex < 0) {
      activeIndex = 0;
      _activeTabKey = tabEntries.first.key;
    }
    _builtTabs.add(_activeTabKey);

    final bottomInset = MediaQuery.paddingOf(context).bottom;
    final keyboardOpen = MediaQuery.viewInsetsOf(context).bottom > 0;
    final bottomClearance = keyboardOpen
        ? bottomInset + 16
        : bottomInset + CompanionSpacing.floatingTabBarClearance;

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
                      observer: _tabObservers[entry.key]!,
                      navigatorObservers: _tabObserverLists[entry.key]!,
                      transitionTracker: _transitionTracker,
                      built: _builtTabs.contains(entry.key),
                      child: entry.screen,
                    ),
                ],
              ),
            ),
            if (!keyboardOpen)
              Positioned(
                left: 0,
                right: 0,
                bottom: 0,
                child: LiquidGlassTabBar(
                  items: [for (final e in tabEntries) e.item],
                  currentIndex: activeIndex,
                  suppressBlur: _transitionTracker.suppressBlur,
                  onTap: (index) {
                    _pendingRequestedTab = null;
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

class _TabNavigatorHost extends StatefulWidget {
  final GlobalKey<NavigatorState> navigatorKey;
  final _NestedRouteTransitionObserver observer;
  final List<NavigatorObserver> navigatorObservers;
  final _NestedRouteTransitionTracker transitionTracker;
  final bool built;
  final Widget child;

  const _TabNavigatorHost({
    super.key,
    required this.navigatorKey,
    required this.observer,
    required this.navigatorObservers,
    required this.transitionTracker,
    required this.built,
    required this.child,
  });

  @override
  State<_TabNavigatorHost> createState() => _TabNavigatorHostState();
}

class _TabNavigatorHostState extends State<_TabNavigatorHost> {
  @override
  void didUpdateWidget(covariant _TabNavigatorHost oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.observer != widget.observer ||
        (oldWidget.built && !widget.built)) {
      oldWidget.transitionTracker.purgeObserver(oldWidget.observer);
    }
  }

  @override
  void dispose() {
    widget.transitionTracker.purgeObserver(widget.observer);
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    if (!widget.built) return const SizedBox.shrink();
    return CupertinoTabView(
      navigatorKey: widget.navigatorKey,
      navigatorObservers: widget.navigatorObservers,
      builder: (_) => widget.child,
    );
  }
}

/// Tracks active push/pop animations across nested tab navigators using
/// one-shot status listeners so the floating [LiquidGlassTabBar] pauses its
/// backdrop blur during slide transitions and restores it immediately on settle.
class _NestedRouteTransitionTracker {
  final ValueNotifier<bool> suppressBlur = ValueNotifier<bool>(false);
  final Map<
    Animation<double>,
    ({
      _NestedRouteTransitionObserver observer,
      AnimationStatusListener listener,
    })
  >
  _tracked = {};
  final Map<_NestedRouteTransitionObserver, int> _userGesturesByObserver = {};
  bool _disposed = false;

  bool get _hasActiveTransition =>
      _tracked.isNotEmpty || _userGesturesByObserver.isNotEmpty;

  void watchRoute(
    _NestedRouteTransitionObserver observer,
    Route<dynamic>? route,
  ) {
    if (_disposed || route is! TransitionRoute) return;
    final animation = route.animation;
    if (animation == null) return;
    final isOffstageModal = route is ModalRoute && route.offstage;
    final status = animation.status;
    final active =
        status == AnimationStatus.forward || status == AnimationStatus.reverse;
    if (!active && !isOffstageModal) {
      unwatchAnimation(animation);
      return;
    }
    if (!_tracked.containsKey(animation)) {
      late final AnimationStatusListener listener;
      listener = (AnimationStatus nextStatus) {
        // HeroController temporarily sets ModalRoute.offstage = true on Frame 0
        // (swapping ModalRoute's ProxyAnimation parent to kAlwaysCompleteAnimation)
        // before starting the visible slide transition. Ignore that synthetic
        // completed status and unwatch once the visible transition settles.
        if (route is ModalRoute && route.offstage) return;
        if (nextStatus == AnimationStatus.completed ||
            nextStatus == AnimationStatus.dismissed) {
          unwatchAnimation(animation);
        } else {
          _sync();
        }
      };
      _tracked[animation] = (observer: observer, listener: listener);
      animation.addStatusListener(listener);
      route.completed.then<void>(
        (_) => unwatchAnimation(animation),
        onError: (_, _) => unwatchAnimation(animation),
      );
      _sync();
    }
    if (isOffstageModal) {
      // Zero-duration ModalRoutes never emit a ProxyAnimation status transition
      // when HeroController clears `offstage` after Frame 0 (both parents are
      // already `completed`). Re-check once on the post-frame callback.
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (_disposed || !_tracked.containsKey(animation)) return;
        if (!route.offstage) {
          final currentStatus = animation.status;
          if (currentStatus == AnimationStatus.completed ||
              currentStatus == AnimationStatus.dismissed) {
            unwatchAnimation(animation);
          }
        }
      });
    }
  }

  void unwatchRoute(Route<dynamic>? route) {
    if (route is! TransitionRoute) return;
    final animation = route.animation;
    if (animation != null) unwatchAnimation(animation);
  }

  void unwatchAnimation(Animation<double> animation) {
    final entry = _tracked.remove(animation);
    if (entry != null) {
      animation.removeStatusListener(entry.listener);
      _sync();
    }
  }

  void startUserGesture(_NestedRouteTransitionObserver observer) {
    if (_disposed) return;
    _userGesturesByObserver[observer] =
        (_userGesturesByObserver[observer] ?? 0) + 1;
    _sync();
  }

  void stopUserGesture(_NestedRouteTransitionObserver observer) {
    if (_disposed) return;
    final count = _userGesturesByObserver[observer];
    if (count == null) return;
    if (count <= 1) {
      _userGesturesByObserver.remove(observer);
    } else {
      _userGesturesByObserver[observer] = count - 1;
    }
    _sync();
  }

  void purgeObserver(_NestedRouteTransitionObserver observer) {
    if (_disposed) return;
    var changed = _userGesturesByObserver.remove(observer) != null;
    final toRemove = <Animation<double>>[];
    for (final entry in _tracked.entries) {
      if (identical(entry.value.observer, observer)) {
        entry.key.removeStatusListener(entry.value.listener);
        toRemove.add(entry.key);
      }
    }
    if (toRemove.isNotEmpty) {
      for (final animation in toRemove) {
        _tracked.remove(animation);
      }
      changed = true;
    }
    if (changed) _sync();
  }

  void _sync() {
    if (_disposed) return;
    final active = _hasActiveTransition;
    if (suppressBlur.value == active) return;
    if (SchedulerBinding.instance.schedulerPhase ==
        SchedulerPhase.persistentCallbacks) {
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (_disposed) return;
        final current = _hasActiveTransition;
        if (suppressBlur.value != current) {
          suppressBlur.value = current;
        }
      });
      return;
    }
    suppressBlur.value = active;
  }

  void dispose() {
    _disposed = true;
    for (final entry in _tracked.entries) {
      entry.key.removeStatusListener(entry.value.listener);
    }
    _tracked.clear();
    _userGesturesByObserver.clear();
    suppressBlur.dispose();
  }
}

class _NestedRouteTransitionObserver extends NavigatorObserver {
  final _NestedRouteTransitionTracker _tracker;

  _NestedRouteTransitionObserver(this._tracker);

  @override
  void didPush(Route<dynamic> route, Route<dynamic>? previousRoute) {
    if (previousRoute != null) {
      _tracker.watchRoute(this, route);
    }
  }

  @override
  void didPop(Route<dynamic> route, Route<dynamic>? previousRoute) {
    _tracker.watchRoute(this, route);
  }

  @override
  void didRemove(Route<dynamic> route, Route<dynamic>? previousRoute) {
    _tracker.unwatchRoute(route);
  }

  @override
  void didReplace({Route<dynamic>? newRoute, Route<dynamic>? oldRoute}) {
    _tracker.unwatchRoute(oldRoute);
    _tracker.watchRoute(this, newRoute);
  }

  @override
  void didStartUserGesture(
    Route<dynamic> route,
    Route<dynamic>? previousRoute,
  ) {
    _tracker.startUserGesture(this);
  }

  @override
  void didStopUserGesture() {
    _tracker.stopUserGesture(this);
  }
}
