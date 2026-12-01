import 'package:apple_watch_companion/models/watch_connection_state.dart';
import 'package:apple_watch_companion/theme/ios_colors.dart';
import 'package:apple_watch_companion/widgets/apple_watch_case_frame.dart';
import 'package:apple_watch_companion/widgets/apple_watch_tab_icons.dart';
import 'package:apple_watch_companion/widgets/ios_list_tile.dart';
import 'package:apple_watch_companion/widgets/watch_connection_card.dart';
import 'package:flutter/cupertino.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  test('AppleWatchFinish maps Ultra hardware identifiers and sizing helpers', () {
    expect(
      AppleWatchFinish.forProductType('Watch7,5'),
      AppleWatchFinish.titaniumUltra,
    );
    expect(
      AppleWatchFinish.forProductType('Watch6,18'),
      AppleWatchFinish.titaniumUltra,
    );
    expect(
      AppleWatchFinish.forProductType('Watch7,1'),
      AppleWatchFinish.midnightAluminum,
    );
    expect(
      AppleWatchFinish.forProductType(null),
      AppleWatchFinish.midnightAluminum,
    );

    final screenWidth = AppleWatchCaseFrame.screenWidthForOuterWidth(128);
    expect(screenWidth, greaterThanOrEqualTo(24));
    expect(screenWidth, lessThan(128));
    expect(
      AppleWatchCaseFrame.outerHeightFor(screenWidth, showBands: true),
      greaterThan(AppleWatchCaseFrame.outerHeightFor(screenWidth)),
    );
  });

  testWidgets('AppleWatchCaseFrame renders titanium Ultra and Midnight finishes', (
    tester,
  ) async {
    await tester.pumpWidget(
      const CupertinoApp(
        home: Center(
          child: Row(
            mainAxisSize: MainAxisSize.min,
            children: [
              AppleWatchCaseFrame(
                screenWidth: 56,
                finish: AppleWatchFinish.titaniumUltra,
                showBands: true,
                selected: true,
                child: ColoredBox(color: CupertinoColors.black),
              ),
              SizedBox(width: 16),
              AppleWatchCaseFrame(
                screenWidth: 44,
                finish: AppleWatchFinish.midnightAluminum,
                child: ColoredBox(color: CupertinoColors.black),
              ),
            ],
          ),
        ),
      ),
    );
    expect(tester.takeException(), isNull);
    expect(find.byType(AppleWatchCaseFrame), findsNWidgets(2));
  });

  testWidgets('AppleWatchFinish.maybeOf falls back safely without provider', (
    tester,
  ) async {
    late AppleWatchFinish resolved;
    await tester.pumpWidget(
      CupertinoApp(
        home: Builder(
          builder: (context) {
            resolved = AppleWatchFinish.maybeOf(context);
            return const SizedBox.shrink();
          },
        ),
      ),
    );
    expect(resolved, AppleWatchFinish.midnightAluminum);
  });

  testWidgets('AppleWatchTabIcon paints active and inactive silhouettes', (
    tester,
  ) async {
    await tester.pumpWidget(
      const CupertinoApp(
        home: Row(
          children: [
            AppleWatchTabIcon(color: IosColors.systemOrange),
            AppleWatchTabIcon(color: IosColors.secondaryLabel, size: 22),
          ],
        ),
      ),
    );
    expect(tester.takeException(), isNull);
    expect(find.byType(AppleWatchTabIcon), findsNWidgets(2));
  });

  testWidgets('WatchConnectionCard displays live face preview and battery pill', (
    tester,
  ) async {
    final state = WatchConnectionState.fromBridge({
      'bridgeAvailable': true,
      'identityKnown': true,
      'hasPair': true,
      'connected': true,
      'operationalEligible': true,
      'productType': 'Watch7,5',
      'modelName': 'Apple Watch Ultra 2',
      'pairId': '11111111-1111-4111-8111-111111111111',
    });
    await tester.pumpWidget(
      CupertinoApp(
        home: Center(
          child: SizedBox(
            width: 360,
            child: WatchConnectionCard(
              state: state,
              showChevron: true,
              batteryLevel: 87,
              isCharging: true,
              activeFacePreview: const ColoredBox(
                key: ValueKey('live-face-preview'),
                color: IosColors.systemOrange,
              ),
            ),
          ),
        ),
      ),
    );
    expect(tester.takeException(), isNull);
    expect(find.byKey(const ValueKey('live-face-preview')), findsOneWidget);
    expect(find.text('87%'), findsOneWidget);
    expect(find.text('Apple Watch Ultra 2'), findsOneWidget);
  });

  testWidgets('IosListTile highlights on pointer down and triggers tap', (
    tester,
  ) async {
    var tapped = false;
    await tester.pumpWidget(
      CupertinoApp(
        home: Center(
          child: IosListTile(
            icon: CupertinoIcons.gear_solid,
            iconBackgroundColor: IosColors.systemGray,
            title: 'General',
            onTap: () => tapped = true,
          ),
        ),
      ),
    );
    final gesture = await tester.startGesture(
      tester.getCenter(find.text('General')),
    );
    await tester.pump();
    await gesture.up();
    await tester.pump();
    expect(tapped, isTrue);
    expect(tester.takeException(), isNull);
  });
}
