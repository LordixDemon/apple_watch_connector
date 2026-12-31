@Tags(['widget'])
library;

import 'dart:convert';
import 'package:flutter/cupertino.dart';
import 'package:flutter/foundation.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:apple_watch_companion/l10n/strings.dart';
import 'package:apple_watch_companion/models/watch_connection_state.dart';
import 'package:apple_watch_companion/models/watch_features.dart';
import 'package:apple_watch_companion/models/weather_city.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/screens/my_watch/my_watch_sections.dart';
import 'package:apple_watch_companion/screens/my_watch/weather_locations_screen.dart';
import 'package:apple_watch_companion/services/rust/rust_bridge_transport.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:apple_watch_companion/services/weather_city_catalog.dart';
import '../support/bridge_fixtures.dart';
import '../support/fake_bridge_transport.dart';
import '../support/fake_core_api.dart';
import '../support/fake_watch_face_api.dart';
import '../support/test_app.dart';

const _testCatalogJson = '['
    '["Chicago","Chicago","Illinois","United States",41.8781136,-87.6297982,"America/Chicago","Чикаго"],'
    '["Cupertino","Cupertino","California","United States",37.3229978,-122.0321823,"America/Los_Angeles","Купертино"],'
    '["Tokyo","Tokyo","Tokyo","Japan",35.6895,139.69171,"Asia/Tokyo","Токио|东京|도쿄"],'
    '["London","London","England","United Kingdom",51.50853,-0.12574,"Europe/London","Лондон"]'
    ']';

const _reqId1 = '11111111-1111-4111-8111-111111111111';
const _reqId2 = '22222222-2222-4222-8222-222222222222';
const _reqId3 = '33333333-3333-4333-8333-333333333333';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  group('WeatherCity model, storage, and desktop RustBridgeTransport', () {
    test('strict validation, -0.0 normalization, 50-city cap, and dedup', () {
      final zeroCity = WeatherCity(
        name: '  Null Island  ',
        latitude: -0.0,
        longitude: -0.0,
        timeZone: ' UTC ',
      );
      expect(zeroCity.name, 'Null Island');
      expect(zeroCity.timeZone, 'UTC');
      expect(zeroCity.latitude.isNegative, isFalse);
      expect(zeroCity.longitude.isNegative, isFalse);
      expect(zeroCity.toJson().keys.toSet(), {
        'name',
        'latitude',
        'longitude',
        'timeZone',
      });

      // Strict 4-key allowlist rejects extra/missing keys and invalid bounds.
      expect(
        WeatherCity.fromJson({
          'name': 'Chicago',
          'latitude': 41.8,
          'longitude': -87.6,
          'timeZone': 'America/Chicago',
          'extra': true,
        }),
        isNull,
      );
      expect(
        WeatherCity.fromJson({
          'name': 'Bad\nName',
          'latitude': 41.8,
          'longitude': -87.6,
          'timeZone': 'America/Chicago',
        }),
        isNull,
      );
      expect(
        WeatherCity.fromJson({
          'name': 'Chicago',
          'latitude': 91.0,
          'longitude': -87.6,
          'timeZone': 'America/Chicago',
        }),
        isNull,
      );
      expect(
        WeatherCity.fromJson({
          'name': 'Chicago',
          'latitude': 41.8,
          'longitude': -87.6,
          'timeZone': 'America/New York',
        }),
        isNull,
      );

      // Deduplicates normalized coordinates and caps at 50 cities.
      final many = [
        for (var i = 0; i < 60; i++)
          WeatherCity(
            name: 'City $i',
            latitude: i.toDouble(),
            longitude: i.toDouble(),
            timeZone: 'UTC',
          ),
      ];
      final encoded = WeatherCity.encodeList([many[0], many[0], ...many]);
      final decoded = WeatherCity.decodeList(encoded);
      expect(decoded.length, WeatherCity.maxCities);
      expect(decoded.first.name, 'City 0');
      expect(decoded.last.name, 'City 49');
    });

    test('SettingsStorage persists and WatchProvider loads synchronously', () async {
      final chicago = WeatherCity(
        name: 'Chicago',
        latitude: 41.8781136,
        longitude: -87.6297982,
        timeZone: 'America/Chicago',
      );
      SharedPreferences.setMockInitialValues({
        'aw_weather_cities_v1': WeatherCity.encodeList([chicago]),
      });
      final prefs = await SharedPreferences.getInstance();
      final storage = SettingsStorage(prefs);
      expect(storage.loadWeatherCities(), [chicago]);

      final transport = FakeBridgeTransport();
      final bridge = WatchBridgeService(transport: transport);
      final provider = WatchProvider(
        storage: storage,
        bridge: bridge,
        apiService: NoNetworkWatchFaceApi(),
      );
      addTearDown(() async {
        provider.dispose();
        bridge.dispose();
        await transport.close();
      });

      // Loaded synchronously in constructor — zero frame-1 empty flash.
      expect(provider.weatherCities, [chicago]);
    });

    test('WatchFeatures maps setWeatherCities to watchSettings', () {
      expect(
        WatchFeatures.featureForCommand('setWeatherCities'),
        'watchSettings',
      );
    });

    test('RustBridgeTransport gates and validates setWeatherCities cleanly', () async {
      final api = FakeCoreApi(
        initialState: {
          'apiVersion': 1,
          'epoch': 1,
          'phase': 'OPERATIONAL',
          'watchReady': true,
          'hasPair': true,
          'pairId': '4a8c08cd-7bdb-5718-b9f6-316651d517b5',
          'transportEpoch': '22222222-2222-4222-8222-222222222222',
          'capabilities': {
            'discovery': true,
            'pairing': true,
            'operationalIds': true,
            'features': {'watchSettings': true},
          },
        },
        onCommand: (req) {
          if (req['method'] == 'setWeatherCities') {
            return {'status': 'QUEUED', 'requestId': _reqId1};
          }
          return null;
        },
      );
      final transport = RustBridgeTransport(api, pollInterval: null);
      addTearDown(transport.dispose);

      // Invalid payload rejected before hitting Rust FFI.
      expect(
        await transport.invoke('setWeatherCities', {'cities': 42}),
        {'status': 'REJECTED'},
      );
      expect(
        await transport.invoke('setWeatherCities', {
          'cities': '[{"name":"X","latitude":1,"longitude":2,"timeZone":"UTC","extra":1}]',
        }),
        {'status': 'REJECTED'},
      );
      expect(api.commands, isEmpty);

      // Valid payload forwarded cleanly with requestId preserved.
      final validJson = WeatherCity.encodeList([
        WeatherCity(
          name: 'Chicago',
          latitude: 41.8781136,
          longitude: -87.6297982,
          timeZone: 'America/Chicago',
        ),
      ]);
      final receipt = await transport.invoke('setWeatherCities', {
        'cities': validJson,
      });
      expect(receipt, {'status': 'QUEUED', 'requestId': _reqId1});
      expect(api.commands.single, {
        'method': 'setWeatherCities',
        'cities': validJson,
      });

      // Disconnected watch returns UNAVAILABLE without calling Rust FFI.
      api.state['watchReady'] = false;
      api.state['phase'] = 'IDLE';
      final offline = await transport.invoke('setWeatherCities', {
        'cities': validJson,
      });
      expect(offline, {'status': 'UNAVAILABLE'});
      expect(api.commands, hasLength(1));
    });
  });

  group('WeatherLocationsScreen UI workflows and operation tracking', () {
    testWidgets(
      'add via offline search, edit preserving >5 decimals, validate dup/tz, reorder, delete, clear, and track APP_ACK',
      (tester) async {
        final catalog = WeatherCityCatalog.fromJsonString(
          _testCatalogJson,
          useIsolate: false,
        );
        final pushedPayloads = <String>[];
        var nextReceipt = <String, dynamic>{
          'status': 'QUEUED',
          'requestId': _reqId1,
        };
        final transport = FakeBridgeTransport(
          onInvoke: (method, arguments) async {
            if (method == 'setWeatherCities') {
              pushedPayloads.add(arguments?['cities'] as String);
              return nextReceipt;
            }
            return {'status': 'QUEUED'};
          },
        );

        final h = await pumpWithWatchProviders(
          tester,
          WeatherLocationsScreen(catalog: catalog),
          transport: transport,
          initialConnection: watchSettingsConnectionPayload(
            connected: true,
            hasPair: true,
          ),
          locale: const Locale('en'),
        );

        expect(catalog.refCount, 1);
        expect(find.text('No cities yet. Add a city to build the Watch list.'), findsOneWidget);

        // 1. Add Chicago via offline autocomplete search.
        await tester.tap(find.byKey(const ValueKey('weather_add_city_tile')));
        await tester.pumpAndSettle();

        await tester.enterText(
          find.byKey(const ValueKey('weather_editor_search_field')),
          'Chicago',
        );
        await tester.pump(const Duration(milliseconds: 250));
        await tester.pumpAndSettle();

        expect(find.byKey(const ValueKey('weather_suggestion_0')), findsOneWidget);
        await tester.tap(find.byKey(const ValueKey('weather_suggestion_0')));
        await tester.pumpAndSettle();

        // Confirm full precision populated into fields (>5 decimals preserved!).
        final latField = tester.widget<CupertinoTextField>(
          find.byKey(const ValueKey('weather_field_lat')),
        );
        expect(latField.controller!.text, '41.8781136');

        await tester.tap(find.byKey(const ValueKey('weather_editor_save_nav_button')));
        await tester.pumpAndSettle();

        expect(h.provider.weatherCities, hasLength(1));
        expect(h.provider.weatherCities.single.latitude, 41.8781136);

        // 2. Add second city: first verify duplicate coord & unknown IANA zone are rejected inline.
        await tester.tap(find.byKey(const ValueKey('weather_add_nav_button')));
        await tester.pumpAndSettle();

        await tester.enterText(find.byKey(const ValueKey('weather_field_name')), 'Dup Chicago');
        await tester.enterText(find.byKey(const ValueKey('weather_field_lat')), '41.8781136');
        await tester.enterText(find.byKey(const ValueKey('weather_field_lon')), '-87.6297982');
        await tester.enterText(find.byKey(const ValueKey('weather_field_tz')), 'America/Chicago');
        await tester.tap(find.byKey(const ValueKey('weather_editor_save_nav_button')));
        await tester.pumpAndSettle();
        expect(
          find.text('A city with these exact coordinates is already in your list.'),
          findsOneWidget,
        );

        // Unknown IANA timezone rejected inline.
        await tester.enterText(find.byKey(const ValueKey('weather_field_name')), 'Cupertino');
        await tester.enterText(find.byKey(const ValueKey('weather_field_lat')), '37.3229978');
        await tester.enterText(find.byKey(const ValueKey('weather_field_lon')), '-122.0321823');
        await tester.enterText(find.byKey(const ValueKey('weather_field_tz')), 'Mars/Olympus');
        await tester.tap(find.byKey(const ValueKey('weather_editor_save_nav_button')));
        await tester.pumpAndSettle();
        expect(find.byKey(const ValueKey('weather_editor_error_banner')), findsOneWidget);

        // Fix timezone -> saves cleanly with full precision.
        await tester.enterText(find.byKey(const ValueKey('weather_field_tz')), 'America/Los_Angeles');
        await tester.tap(find.byKey(const ValueKey('weather_editor_save_nav_button')));
        await tester.pumpAndSettle();

        expect(h.provider.weatherCities.map((c) => c.name).toList(), [
          'Chicago',
          'Cupertino',
        ]);

        // 3. Edit Chicago name WITHOUT touching coords — full >5-decimal precision preserved!
        await tester.tap(find.byKey(const ValueKey('weather_city_row_0')));
        await tester.pumpAndSettle();
        final editLatField = tester.widget<CupertinoTextField>(
          find.byKey(const ValueKey('weather_field_lat')),
        );
        final editLonField = tester.widget<CupertinoTextField>(
          find.byKey(const ValueKey('weather_field_lon')),
        );
        expect(editLatField.controller!.text, '41.8781136');
        expect(editLonField.controller!.text, '-87.6297982');

        await tester.enterText(find.byKey(const ValueKey('weather_field_name')), 'Windy City');
        await tester.tap(find.byKey(const ValueKey('weather_editor_save_nav_button')));
        await tester.pumpAndSettle();

        expect(h.provider.weatherCities[0].name, 'Windy City');
        expect(h.provider.weatherCities[0].latitude, 41.8781136);
        expect(h.provider.weatherCities[0].longitude, -87.6297982);

        // 4. Reorder: move Cupertino up above Windy City.
        await tester.tap(find.byKey(const ValueKey('weather_move_up_1')));
        await tester.pumpAndSettle();
        expect(h.provider.weatherCities.map((c) => c.name).toList(), [
          'Cupertino',
          'Windy City',
        ]);

        // 5. Send to Apple Watch -> QUEUED -> APP_ACK_RECEIVED (confirmed).
        await scrollIntoView(tester, find.byKey(const ValueKey('weather_send_button')));
        await tester.tap(find.byKey(const ValueKey('weather_send_button')));
        await tester.pump();
        expect(find.text('Sending city list to Apple Watch…'), findsOneWidget);
        expect(pushedPayloads, hasLength(1));
        final sent = jsonDecode(pushedPayloads.single) as List<dynamic>;
        expect(sent.map((e) => (e as Map)['name']).toList(), [
          'Cupertino',
          'Windy City',
        ]);
        expect((sent[1] as Map)['latitude'], 41.8781136);

        transport.publishOperation({
          'requestId': _reqId1,
          'status': 'APP_ACK_RECEIVED',
        });
        await tester.pumpAndSettle();
        expect(
          find.text('City list delivered to Apple Watch. Check the Weather app on your Watch.'),
          findsOneWidget,
        );

        // 6. Delete individual city (Windy City).
        await scrollIntoView(tester, find.byKey(const ValueKey('weather_delete_1')));
        await tester.tap(find.byKey(const ValueKey('weather_delete_1')));
        await tester.pumpAndSettle();
        await tester.tap(find.byKey(const ValueKey('weather_confirm_delete_button')));
        await tester.pumpAndSettle();
        expect(h.provider.weatherCities.map((c) => c.name).toList(), ['Cupertino']);

        // 7. Clear Watch list sends empty array '[]' and tracks EXPIRED -> failed banner.
        nextReceipt = {'status': 'QUEUED', 'requestId': _reqId2};
        await scrollIntoView(tester, find.byKey(const ValueKey('weather_clear_watch_tile')));
        await tester.tap(find.byKey(const ValueKey('weather_clear_watch_tile')));
        await tester.pumpAndSettle();
        await tester.tap(find.byKey(const ValueKey('weather_confirm_clear_button')));
        await tester.pump();
        expect(h.provider.weatherCities, isEmpty);
        expect(pushedPayloads.last, '[]');

        transport.publishOperation({
          'requestId': _reqId2,
          'status': 'EXPIRED',
        });
        await tester.pumpAndSettle();
        expect(
          find.text('The city list could not be delivered to Apple Watch.'),
          findsOneWidget,
        );
      },
    );

    testWidgets(
      'distinguishes REJECTED vs UNAVAILABLE receipts and releases catalog on dispose',
      (tester) async {
        final catalog = WeatherCityCatalog.fromJsonString(
          _testCatalogJson,
          useIsolate: false,
        );
        var nextStatus = 'REJECTED';
        final transport = FakeBridgeTransport(
          onInvoke: (method, arguments) async {
            if (method == 'setWeatherCities') {
              return {
                'status': nextStatus,
                if (nextStatus == 'QUEUED') 'requestId': _reqId3,
              };
            }
            return {'status': 'QUEUED'};
          },
        );
        final chicago = WeatherCity(
          name: 'Chicago',
          latitude: 41.8781136,
          longitude: -87.6297982,
          timeZone: 'America/Chicago',
        );

        await pumpWithWatchProviders(
          tester,
          WeatherLocationsScreen(catalog: catalog),
          transport: transport,
          initialPrefs: {
            'aw_weather_cities_v1': WeatherCity.encodeList([chicago]),
          },
          initialConnection: watchSettingsConnectionPayload(
            connected: true,
            hasPair: true,
          ),
          locale: const Locale('en'),
        );

        expect(catalog.refCount, 1);

        // REJECTED banner is distinct from UNAVAILABLE.
        await scrollIntoView(tester, find.byKey(const ValueKey('weather_send_button')));
        await tester.tap(find.byKey(const ValueKey('weather_send_button')));
        await tester.pumpAndSettle();
        expect(
          find.text(
            'The city list was rejected. Check names, coordinates, duplicates, and IANA time zones.',
          ),
          findsOneWidget,
        );

        // UNAVAILABLE banner.
        nextStatus = 'UNAVAILABLE';
        await tester.tap(find.byKey(const ValueKey('weather_send_button')));
        await tester.pumpAndSettle();
        expect(
          find.text('Connect your Apple Watch and try again.'),
          findsOneWidget,
        );

        // Disposing the screen releases the catalog and evicts memory.
        await tester.pumpWidget(const SizedBox.shrink());
        await tester.pumpAndSettle();
        expect(catalog.refCount, 0);
        expect(catalog.hasCachedIndex, isFalse);
      },
    );

    testWidgets(
      'MyWatchSettingsGroups exposes Weather Cities tile and multilingual search entry',
      (tester) async {
        debugDefaultTargetPlatformOverride = TargetPlatform.linux;
        addTearDown(() => debugDefaultTargetPlatformOverride = null);

        final connection = WatchConnectionState(
          connected: true,
          hasPair: true,
          features: WatchFeatures.fromMap({'watchSettings': true}),
        );
        Widget? pushed;

        await tester.pumpWidget(
          CupertinoApp(
            localizationsDelegates: const [
              Strings.delegate,
              ...AppLocalizations.localizationsDelegates,
            ],
            supportedLocales: Strings.supportedLocales,
            locale: const Locale('en'),
            home: CupertinoPageScaffold(
              child: SingleChildScrollView(
                child: Column(
                  children: [
                    MyWatchSettingsGroups(
                      connection: connection,
                      updateBadge: false,
                      onPushScreen: (w) => pushed = w,
                    ),
                    MyWatchSettingsSearchResults(
                      connection: connection,
                      query: 'погода',
                      onOpenConnection: () {},
                      onOpenFaceLibrary: () {},
                      onPushScreen: (w) => pushed = w,
                    ),
                  ],
                ),
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();

        expect(
          find.byKey(const ValueKey('my_watch_weather_locations_row')),
          findsOneWidget,
        );
        // Matches both the settings group row and the Russian search result!
        expect(find.text('Weather Cities'), findsNWidgets(2));
        await tester.tap(find.byKey(const ValueKey('my_watch_weather_locations_row')));
        await tester.pumpAndSettle();
        expect(pushed, isA<WeatherLocationsScreen>());
      },
    );
  });
}
