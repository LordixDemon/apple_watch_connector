@Tags(['unit'])
library;

import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'package:flutter_test/flutter_test.dart';
import 'package:apple_watch_companion/models/weather_city.dart';
import 'package:apple_watch_companion/services/weather_city_catalog.dart';

void main() {
  group('WeatherCityCatalog offline search, isolate parsing, and eviction', () {
    const sampleJson = '['
        '["Chicago","Chicago","Illinois","United States",41.8781136,-87.6297982,"America/Chicago","Чикаго|芝加哥|시카고"],'
        '["Chicago Duplicate","Chicago Duplicate","Illinois","United States",41.8781136,-87.6297982,"America/Chicago","Dup"],'
        '["Cupertino","Cupertino","California","United States",37.3229978,-122.0321823,"America/Los_Angeles","Купертино"],'
        '["Moscow","Moscow","Moscow","Russia",55.75222,37.61556,"Europe/Moscow","Москва|莫斯科|모스크바"],'
        '["Chingford","Chingford","England","United Kingdom",51.63098,0.00051,"Europe/London",""],'
        '["Null Island","Null Island","","",-0.0,0.0,"UTC",""],'
        '["Invalid Zone","Invalid Zone","X","Y",10.0,20.0,"Bad Zone/Name",""],'
        '["Invalid Coord","Invalid Coord","X","Y",99.0,20.0,"UTC",""]'
        ']';

    test(
      'parses inside Isolate.run, deduplicates coordinates, and searches multilingual altNames',
      () async {
        final catalog = WeatherCityCatalog.fromJsonString(sampleJson);
        catalog.acquire();
        addTearDown(catalog.release);

        final chicagoResults = await catalog.search('Chicago');
        expect(chicagoResults, hasLength(1));
        expect(chicagoResults.single.name, 'Chicago');
        expect(chicagoResults.single.latitude, 41.8781136);
        expect(chicagoResults.single.longitude, -87.6297982);
        expect(chicagoResults.single.timeZone, 'America/Chicago');
        expect(chicagoResults.single.regionLabel, 'Illinois, United States');

        // Russian, Chinese, and Korean alternate-name lookups.
        expect((await catalog.search('Чикаго')).single.name, 'Chicago');
        expect((await catalog.search('芝加哥')).single.name, 'Chicago');
        expect((await catalog.search('시카고')).single.name, 'Chicago');
        expect((await catalog.search('Москва')).single.name, 'Moscow');
        expect((await catalog.search('모스크바')).single.name, 'Moscow');

        // Short queries (< 2 chars) return empty without work.
        expect(await catalog.search('C'), isEmpty);
        expect(await catalog.search('  '), isEmpty);

        // Normalizes -0.0 latitude cleanly.
        final nullIsland = (await catalog.search('Null Island')).single;
        expect(nullIsland.latitude.isNegative, isFalse);
        expect(nullIsland.latitude, 0.0);
        expect(nullIsland.longitude, 0.0);
      },
    );

    test(
      'isKnownTimeZone awaits catalog load and validates against known zones plus UTC',
      () async {
        final completer = Completer<String>();
        final catalog = WeatherCityCatalog.fromLoader(() => completer.future);
        catalog.acquire();
        addTearDown(catalog.release);

        final pendingCheck = catalog.isKnownTimeZone('America/Chicago');
        completer.complete(sampleJson);
        expect(await pendingCheck, isTrue);

        expect(await catalog.isKnownTimeZone('Europe/Moscow'), isTrue);
        expect(await catalog.isKnownTimeZone('UTC'), isTrue);
        expect(await catalog.isKnownTimeZone('Etc/UTC'), isTrue);
        expect(await catalog.isKnownTimeZone('Mars/Olympus_Mons'), isFalse);
        expect(await catalog.isKnownTimeZone('America/New York'), isFalse);
        expect(await catalog.isKnownTimeZone(''), isFalse);
      },
    );

    test(
      'release() drops cache and generation guard prevents in-flight Isolate.run from leaking RAM',
      () async {
        final completer = Completer<String>();
        var loads = 0;
        final catalog = WeatherCityCatalog.fromLoader(() {
          loads++;
          return completer.future;
        });

        catalog.acquire();
        expect(catalog.refCount, 1);
        final inFlight = catalog.search('Chicago');

        // Release BEFORE the in-flight load finishes.
        catalog.release();
        expect(catalog.refCount, 0);
        expect(catalog.hasCachedIndex, isFalse);

        // Now complete the old loader — stale completion MUST NOT repopulate cache.
        completer.complete(sampleJson);
        await inFlight;
        expect(catalog.hasCachedIndex, isFalse);
        expect(loads, 1);

        // Re-acquiring populates cache, and balanced release evicts it.
        final catalog2 = WeatherCityCatalog.fromJsonString(sampleJson);
        catalog2.acquire();
        catalog2.acquire();
        await catalog2.search('Cupertino');
        expect(catalog2.hasCachedIndex, isTrue);
        catalog2.release();
        expect(catalog2.hasCachedIndex, isTrue);
        catalog2.release();
        expect(catalog2.hasCachedIndex, isFalse);
      },
    );

    test('failed load resets _loadFuture so subsequent search retries', () async {
      var attempt = 0;
      final catalog = WeatherCityCatalog.fromLoader(() async {
        attempt++;
        if (attempt == 1) {
          throw StateError('Simulated asset read failure');
        }
        return sampleJson;
      });
      catalog.acquire();
      addTearDown(catalog.release);

      expect(await catalog.search('Chicago'), isEmpty);
      expect(catalog.hasCachedIndex, isFalse);
      expect(attempt, 1);

      final retried = await catalog.search('Chicago');
      expect(retried, hasLength(1));
      expect(retried.single.name, 'Chicago');
      expect(catalog.hasCachedIndex, isTrue);
      expect(attempt, 2);
    });

    test(
      'bundled assets/weather/cities.json has 34,298 unique cities, 0 duplicate coords, and 356 IANA zones',
      () {
        final raw = File('assets/weather/cities.json').readAsStringSync();
        final decoded = jsonDecode(raw) as List<dynamic>;
        expect(decoded.length, 34298);

        final seenCoords = <(double, double)>{};
        final zones = <String>{};
        for (final row in decoded) {
          expect(row, isA<List<dynamic>>());
          final list = row as List<dynamic>;
          expect(list.length, 8);
          final city = WeatherCity.tryCreate(
            name: list[0] as String,
            latitude: (list[4] as num).toDouble(),
            longitude: (list[5] as num).toDouble(),
            timeZone: list[6] as String,
          );
          expect(city, isNotNull, reason: 'Malformed city row: $list');
          expect(
            seenCoords.add((city!.latitude, city.longitude)),
            isTrue,
            reason: 'Duplicate coordinates for ${city.name}',
          );
          zones.add(city.timeZone);
        }
        expect(seenCoords.length, 34298);
        expect(zones.length, 356);
        expect(File('assets/weather/NOTICE.txt').existsSync(), isTrue);
      },
    );
  });
}
