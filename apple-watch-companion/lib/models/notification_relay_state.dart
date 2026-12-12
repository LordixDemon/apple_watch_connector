import 'package:flutter/foundation.dart';

/// How phone notifications behave on the Watch while the Android phone screen is unlocked.
enum NotificationScreenOnMode {
  always(0),
  deliverQuietly(1),
  skip(2);

  final int code;
  const NotificationScreenOnMode(this.code);

  static NotificationScreenOnMode fromCode(
    int? code, {
    bool legacyOnlyWhenScreenOff = false,
  }) => switch (code) {
    0 => NotificationScreenOnMode.always,
    1 => NotificationScreenOnMode.deliverQuietly,
    2 => NotificationScreenOnMode.skip,
    _ =>
      legacyOnlyWhenScreenOff
          ? NotificationScreenOnMode.skip
          : NotificationScreenOnMode.always,
  };
}

/// Per-app Watch notification alert delivery level (`bulletindistributor.settings`).
enum NotificationAlertLevel {
  off(0),
  notificationCenter(1),
  all(2),
  nonCritical(3);

  final int code;
  const NotificationAlertLevel(this.code);

  bool get allowsNotifications => this != NotificationAlertLevel.off;
  bool get deliversQuietly => this == NotificationAlertLevel.notificationCenter;

  static NotificationAlertLevel fromCode(
    int? code, {
    bool fallbackEnabled = true,
  }) => switch (code) {
    0 => NotificationAlertLevel.off,
    1 => NotificationAlertLevel.notificationCenter,
    2 => NotificationAlertLevel.all,
    3 => NotificationAlertLevel.nonCritical,
    _ =>
      fallbackEnabled
          ? NotificationAlertLevel.all
          : NotificationAlertLevel.off,
  };
}

/// Per-app Watch notification grouping mode (`bulletindistributor.settings`).
enum NotificationGrouping {
  auto(0),
  byApp(1),
  off(2);

  final int code;
  const NotificationGrouping(this.code);

  static NotificationGrouping fromCode(int? code) => switch (code) {
    0 => NotificationGrouping.auto,
    1 => NotificationGrouping.byApp,
    2 => NotificationGrouping.off,
    _ => NotificationGrouping.auto,
  };
}

/// Native watchOS notification preferences synced via `NanoPreferencesSync`.
final class WatchNotificationPreferences {
  static const String indicatorKey = 'notificationIndicator';
  static const String showSummaryWhenLockedKey = 'showSummaryWhenLocked';
  static const String tapToShowFullNotificationKey =
      'tapToShowFullNotification';
  static const String coverToMuteKey = 'coverToMute';

  final bool indicator;
  final bool showSummaryWhenLocked;
  final bool tapToShowFullNotification;
  final bool coverToMute;
  final bool known;

  const WatchNotificationPreferences({
    this.indicator = true,
    this.showSummaryWhenLocked = true,
    this.tapToShowFullNotification = false,
    this.coverToMute = true,
    this.known = false,
  });

  factory WatchNotificationPreferences.fromBridge(Map data) {
    final hasAny =
        data['watchNotificationIndicator'] is bool ||
        data['watchShowSummaryWhenLocked'] is bool ||
        data['watchTapToShowFullNotification'] is bool ||
        data['watchCoverToMute'] is bool;
    return WatchNotificationPreferences(
      indicator: data['watchNotificationIndicator'] is bool
          ? data['watchNotificationIndicator'] as bool
          : true,
      showSummaryWhenLocked: data['watchShowSummaryWhenLocked'] is bool
          ? data['watchShowSummaryWhenLocked'] as bool
          : true,
      tapToShowFullNotification: data['watchTapToShowFullNotification'] is bool
          ? data['watchTapToShowFullNotification'] as bool
          : false,
      coverToMute: data['watchCoverToMute'] is bool
          ? data['watchCoverToMute'] as bool
          : true,
      known: hasAny,
    );
  }

  WatchNotificationPreferences copyWith({
    bool? indicator,
    bool? showSummaryWhenLocked,
    bool? tapToShowFullNotification,
    bool? coverToMute,
    bool? known,
  }) => WatchNotificationPreferences(
    indicator: indicator ?? this.indicator,
    showSummaryWhenLocked: showSummaryWhenLocked ?? this.showSummaryWhenLocked,
    tapToShowFullNotification:
        tapToShowFullNotification ?? this.tapToShowFullNotification,
    coverToMute: coverToMute ?? this.coverToMute,
    known: known ?? this.known,
  );

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WatchNotificationPreferences &&
          indicator == other.indicator &&
          showSummaryWhenLocked == other.showSummaryWhenLocked &&
          tapToShowFullNotification == other.tapToShowFullNotification &&
          coverToMute == other.coverToMute &&
          known == other.known;

  @override
  int get hashCode => Object.hash(
    indicator,
    showSummaryWhenLocked,
    tapToShowFullNotification,
    coverToMute,
    known,
  );
}

/// Strictly content-free notification delivery telemetry row.
final class NotificationDiagnosticEntry {
  final int timestampMs;
  final String sectionId;
  final String kind;
  final String detailCode;

  const NotificationDiagnosticEntry({
    required this.timestampMs,
    required this.sectionId,
    required this.kind,
    required this.detailCode,
  });

  static NotificationDiagnosticEntry? fromMap(Object? raw) {
    if (raw is! Map) return null;
    final ts = raw['timestampMs'];
    final sectionId = raw['sectionId'];
    final kind = raw['kind'];
    final detailCode = raw['detailCode'];
    if (ts is! int || sectionId is! String || kind is! String) return null;
    return NotificationDiagnosticEntry(
      timestampMs: ts < 0 ? 0 : ts,
      sectionId: sectionId,
      kind: kind,
      detailCode: detailCode is String && detailCode.isNotEmpty
          ? detailCode
          : 'none',
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is NotificationDiagnosticEntry &&
          timestampMs == other.timestampMs &&
          sectionId == other.sectionId &&
          kind == other.kind &&
          detailCode == other.detailCode;

  @override
  int get hashCode => Object.hash(timestampMs, sectionId, kind, detailCode);
}

/// Response snapshot returned by `notificationDiagnostics`.
final class NotificationDiagnosticsSnapshot {
  final List<NotificationDiagnosticEntry> entries;
  final int lastLightsObservedMs;
  final bool? lastLightsPlayed;

  const NotificationDiagnosticsSnapshot({
    this.entries = const [],
    this.lastLightsObservedMs = 0,
    this.lastLightsPlayed,
  });

  static NotificationDiagnosticsSnapshot? fromBridge(Object? raw) {
    if (raw is! Map || raw['status'] != 'OK') return null;
    final rawEntries = raw['entries'];
    final entries = <NotificationDiagnosticEntry>[];
    if (rawEntries is List) {
      for (final row in rawEntries.take(200)) {
        final parsed = NotificationDiagnosticEntry.fromMap(row);
        if (parsed != null) entries.add(parsed);
      }
    }
    final ts = raw['lastLightsObservedMs'];
    return NotificationDiagnosticsSnapshot(
      entries: List.unmodifiable(entries),
      lastLightsObservedMs: ts is int && ts > 0 ? ts : 0,
      lastLightsPlayed: raw['lastLightsPlayed'] is bool
          ? raw['lastLightsPlayed'] as bool
          : null,
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is NotificationDiagnosticsSnapshot &&
          lastLightsObservedMs == other.lastLightsObservedMs &&
          lastLightsPlayed == other.lastLightsPlayed &&
          listEquals(entries, other.entries);

  @override
  int get hashCode =>
      Object.hash(lastLightsObservedMs, lastLightsPlayed, Object.hashAll(entries));
}

/// Per-app notification forwarding and Watch presentation policy.
final class NotificationAppPolicy {
  static final RegExp _packagePattern = RegExp(
    r'^[A-Za-z0-9_]+(?:\.[A-Za-z0-9_]+)+$',
  );

  final String packageName;
  final String name;
  final bool enabled;
  final bool observed;
  final NotificationAlertLevel alertLevel;
  final NotificationGrouping grouping;
  final bool soundEnabled;

  const NotificationAppPolicy(
    this.packageName,
    this.name,
    this.enabled, {
    this.observed = true,
    NotificationAlertLevel? alertLevel,
    this.grouping = NotificationGrouping.auto,
    this.soundEnabled = true,
  }) : alertLevel =
           alertLevel ??
           (enabled ? NotificationAlertLevel.all : NotificationAlertLevel.off);

  bool get deliversQuietly => enabled && alertLevel.deliversQuietly;

  bool get isCustomized =>
      alertLevel != NotificationAlertLevel.all ||
      grouping != NotificationGrouping.auto ||
      !soundEnabled;

  NotificationAppPolicy copyWith({
    String? name,
    bool? enabled,
    bool? observed,
    NotificationAlertLevel? alertLevel,
    NotificationGrouping? grouping,
    bool? soundEnabled,
  }) {
    final nextLevel = alertLevel ?? this.alertLevel;
    final nextEnabled = enabled ?? nextLevel.allowsNotifications;
    return NotificationAppPolicy(
      packageName,
      name ?? this.name,
      nextEnabled,
      observed: observed ?? this.observed,
      alertLevel: alertLevel ??
          (nextEnabled
              ? (this.alertLevel == NotificationAlertLevel.off
                    ? NotificationAlertLevel.all
                    : this.alertLevel)
              : NotificationAlertLevel.off),
      grouping: grouping ?? this.grouping,
      soundEnabled: soundEnabled ?? this.soundEnabled,
    );
  }

  static List<NotificationAppPolicy> parseList(Object? rows) {
    final apps = <NotificationAppPolicy>[];
    final seen = <String>{};
    if (rows is! List || rows.length > 1024) return const [];
    for (final row in rows) {
      if (row is! Map || row['packageName'] is! String || row['enabled'] is! bool) {
        continue;
      }
      final rawName = row['name'] is String
          ? row['name'] as String
          : (row['label'] is String ? row['label'] as String : null);
      if (rawName == null) continue;
      final pkg = row['packageName'] as String;
      if (pkg.length > 256 || !_packagePattern.hasMatch(pkg) || !seen.add(pkg)) {
        continue;
      }
      final enabled = row['enabled'] as bool;
      final rawLevel = row['alertLevel'] is int ? row['alertLevel'] as int : null;
      final level = !enabled
          ? NotificationAlertLevel.off
          : NotificationAlertLevel.fromCode(rawLevel, fallbackEnabled: enabled);
      final rawGrouping = row['grouping'] is int ? row['grouping'] as int : null;
      apps.add(
        NotificationAppPolicy(
          pkg,
          rawName.isEmpty ? pkg : rawName,
          enabled && level.allowsNotifications,
          observed: row['observed'] != false,
          alertLevel: level,
          grouping: NotificationGrouping.fromCode(rawGrouping),
          soundEnabled: row['soundEnabled'] != false,
        ),
      );
    }
    return List.unmodifiable(apps);
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is NotificationAppPolicy &&
          packageName == other.packageName &&
          name == other.name &&
          enabled == other.enabled &&
          observed == other.observed &&
          alertLevel == other.alertLevel &&
          grouping == other.grouping &&
          soundEnabled == other.soundEnabled;

  @override
  int get hashCode => Object.hash(
    packageName,
    name,
    enabled,
    observed,
    alertLevel,
    grouping,
    soundEnabled,
  );
}

typedef NotificationApp = NotificationAppPolicy;

/// Snapshot returned by the lazy `listNotificationApps` IPC method.
final class NotificationAppCatalog {
  final int catalogRevision;
  final int blockedCount;
  final int quietCount;
  final List<NotificationAppPolicy> apps;

  const NotificationAppCatalog({
    required this.catalogRevision,
    required this.blockedCount,
    required this.quietCount,
    required this.apps,
  });

  static NotificationAppCatalog? fromBridge(Object? raw) {
    if (raw is! Map || raw['status'] != 'OK') return null;
    final apps = NotificationAppPolicy.parseList(raw['apps']);
    final rev = raw['catalogRevision'];
    final blocked = raw['blockedCount'];
    final quiet = raw['quietCount'];
    return NotificationAppCatalog(
      catalogRevision: rev is int && rev >= 0 ? rev : 0,
      blockedCount: blocked is int && blocked >= 0 && blocked <= 1024
          ? blocked
          : apps.where((a) => !a.enabled).length,
      quietCount: quiet is int && quiet >= 0 && quiet <= 1024
          ? quiet
          : apps.where((a) => a.deliversQuietly).length,
      apps: apps,
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is NotificationAppCatalog &&
          catalogRevision == other.catalogRevision &&
          blockedCount == other.blockedCount &&
          quietCount == other.quietCount &&
          listEquals(apps, other.apps);

  @override
  int get hashCode => Object.hash(
    catalogRevision,
    blockedCount,
    quietCount,
    Object.hashAll(apps),
  );
}

/// Phone-side permission and policy observations, separate from Watch delivery.
final class NotificationRelayState {
  final bool available,
      accessGranted,
      listenerConnected,
      enabled,
      mirrorDnd,
      connected,
      ready;
  final NotificationScreenOnMode screenOnMode;
  final bool? nowPlayingEnabled;
  final bool? notificationImages;
  final bool? weatherMapsCompass;
  final WatchNotificationPreferences watchPreferences;
  final int pending;
  final int catalogRevision;
  final int blockedCount;
  final int quietCount;
  final int lastLightsObservedMs;
  final bool? lastLightsPlayed;
  final List<NotificationAppPolicy> apps;

  const NotificationRelayState({
    this.available = false,
    this.accessGranted = false,
    this.listenerConnected = false,
    this.enabled = false,
    this.screenOnMode = NotificationScreenOnMode.always,
    this.mirrorDnd = false,
    this.nowPlayingEnabled,
    this.notificationImages,
    this.weatherMapsCompass,
    this.watchPreferences = const WatchNotificationPreferences(),
    this.connected = false,
    this.ready = false,
    this.pending = 0,
    this.catalogRevision = 0,
    this.blockedCount = 0,
    this.quietCount = 0,
    this.lastLightsObservedMs = 0,
    this.lastLightsPlayed,
    this.apps = const [],
  });

  bool get onlyWhenScreenOff => screenOnMode == NotificationScreenOnMode.skip;

  NotificationRelayState disconnected() => NotificationRelayState(
    available: available,
    accessGranted: accessGranted,
    listenerConnected: listenerConnected,
    enabled: enabled,
    screenOnMode: screenOnMode,
    mirrorDnd: mirrorDnd,
    nowPlayingEnabled: nowPlayingEnabled,
    notificationImages: notificationImages,
    weatherMapsCompass: weatherMapsCompass,
    watchPreferences: watchPreferences,
    connected: false,
    ready: false,
    pending: pending,
    catalogRevision: catalogRevision,
    blockedCount: blockedCount,
    quietCount: quietCount,
    lastLightsObservedMs: lastLightsObservedMs,
    lastLightsPlayed: lastLightsPlayed,
    apps: apps,
  );

  NotificationRelayState copyWithApps(
    List<NotificationAppPolicy> nextApps, {
    int? catalogRevision,
    int? blockedCount,
    int? quietCount,
  }) => NotificationRelayState(
    available: available,
    accessGranted: accessGranted,
    listenerConnected: listenerConnected,
    enabled: enabled,
    screenOnMode: screenOnMode,
    mirrorDnd: mirrorDnd,
    nowPlayingEnabled: nowPlayingEnabled,
    notificationImages: notificationImages,
    weatherMapsCompass: weatherMapsCompass,
    watchPreferences: watchPreferences,
    connected: connected,
    ready: ready,
    pending: pending,
    catalogRevision: catalogRevision ?? this.catalogRevision,
    blockedCount: blockedCount ?? this.blockedCount,
    quietCount: quietCount ?? this.quietCount,
    lastLightsObservedMs: lastLightsObservedMs,
    lastLightsPlayed: lastLightsPlayed,
    apps: List.unmodifiable(nextApps),
  );

  factory NotificationRelayState.fromBridge(Map data) {
    if (data['bridgeAvailable'] != true) {
      return const NotificationRelayState();
    }
    final connected = data['connected'] == true;
    final watchPreferences = WatchNotificationPreferences.fromBridge(data);
    final rawLightsMs = data['lastLightsObservedMs'];
    final lastLightsObservedMs = rawLightsMs is int && rawLightsMs > 0
        ? rawLightsMs
        : 0;
    final lastLightsPlayed = data['lastLightsPlayed'] is bool
        ? data['lastLightsPlayed'] as bool
        : null;
    if (const [
      'notificationAccessGranted',
      'notificationListenerConnected',
      'notificationRelayEnabled',
      'notificationRelayReady',
    ].any((key) => data[key] is! bool)) {
      return NotificationRelayState(
        available: false,
        watchPreferences: watchPreferences,
        connected: connected,
        lastLightsObservedMs: lastLightsObservedMs,
        lastLightsPlayed: lastLightsPlayed,
      );
    }
    final access = data['notificationAccessGranted'] == true;
    final listener = data['notificationListenerConnected'] == true;
    final enabled = data['notificationRelayEnabled'] == true;
    final legacyScreenOff = data['notificationOnlyWhenScreenOff'] == true;
    final screenOnMode = NotificationScreenOnMode.fromCode(
      data['notificationScreenOnMode'] is int
          ? data['notificationScreenOnMode'] as int
          : null,
      legacyOnlyWhenScreenOff: legacyScreenOff,
    );
    final mirrorDnd = data['notificationMirrorDnd'] == true;
    final apps = NotificationAppPolicy.parseList(data['notificationApps']);
    final rawRevision = data['notificationCatalogRevision'];
    final rawBlocked = data['notificationBlockedCount'];
    final rawQuiet = data['notificationQuietCount'];
    return NotificationRelayState(
      available: true,
      accessGranted: access,
      listenerConnected: listener,
      enabled: enabled,
      screenOnMode: screenOnMode,
      mirrorDnd: mirrorDnd,
      nowPlayingEnabled: data['nowPlayingEnabled'] is bool
          ? data['nowPlayingEnabled'] as bool
          : null,
      notificationImages: data['notificationImages'] is bool
          ? data['notificationImages'] as bool
          : null,
      weatherMapsCompass: data['weatherMapsCompass'] is bool
          ? data['weatherMapsCompass'] as bool
          : null,
      watchPreferences: watchPreferences,
      connected: connected,
      ready:
          enabled &&
          access &&
          listener &&
          connected &&
          data['notificationRelayReady'] == true,
      pending:
          data['notificationPendingCount'] is int &&
              (data['notificationPendingCount'] as int) >= 0 &&
              (data['notificationPendingCount'] as int) <= 256
          ? data['notificationPendingCount'] as int
          : 0,
      catalogRevision: rawRevision is int && rawRevision >= 0 ? rawRevision : 0,
      blockedCount:
          rawBlocked is int && rawBlocked >= 0 && rawBlocked <= 1024
          ? rawBlocked
          : apps.where((a) => !a.enabled).length,
      quietCount: rawQuiet is int && rawQuiet >= 0 && rawQuiet <= 1024
          ? rawQuiet
          : apps.where((a) => a.deliversQuietly).length,
      lastLightsObservedMs: lastLightsObservedMs,
      lastLightsPlayed: lastLightsPlayed,
      apps: apps,
    );
  }

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is NotificationRelayState &&
          available == other.available &&
          accessGranted == other.accessGranted &&
          listenerConnected == other.listenerConnected &&
          enabled == other.enabled &&
          screenOnMode == other.screenOnMode &&
          mirrorDnd == other.mirrorDnd &&
          nowPlayingEnabled == other.nowPlayingEnabled &&
          notificationImages == other.notificationImages &&
          weatherMapsCompass == other.weatherMapsCompass &&
          watchPreferences == other.watchPreferences &&
          connected == other.connected &&
          ready == other.ready &&
          pending == other.pending &&
          catalogRevision == other.catalogRevision &&
          blockedCount == other.blockedCount &&
          quietCount == other.quietCount &&
          lastLightsObservedMs == other.lastLightsObservedMs &&
          lastLightsPlayed == other.lastLightsPlayed &&
          listEquals(apps, other.apps);

  @override
  int get hashCode => Object.hash(
    available,
    accessGranted,
    listenerConnected,
    enabled,
    screenOnMode,
    mirrorDnd,
    nowPlayingEnabled,
    notificationImages,
    weatherMapsCompass,
    watchPreferences,
    connected,
    ready,
    pending,
    catalogRevision,
    blockedCount,
    quietCount,
    lastLightsObservedMs,
    lastLightsPlayed,
    Object.hashAll(apps),
  );
}
