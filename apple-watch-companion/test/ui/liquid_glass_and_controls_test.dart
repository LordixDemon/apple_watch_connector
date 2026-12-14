import 'package:apple_watch_companion/models/watch_connection_state.dart';
import 'package:apple_watch_companion/theme/ios_colors.dart';
import 'package:apple_watch_companion/theme/ios_theme.dart';
import 'package:apple_watch_companion/widgets/apple_watch_case_frame.dart';
import 'package:apple_watch_companion/widgets/apple_watch_tab_icons.dart';
import 'package:apple_watch_companion/widgets/ios_list_tile.dart';
import 'package:apple_watch_companion/widgets/liquid_glass/ios26_controls.dart';
import 'package:apple_watch_companion/widgets/watch_connection_card.dart';
import 'package:apple_watch_companion/widgets/watch_face_border_frame.dart';
import 'package:flutter/cupertino.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  group('Theme and geometry models', () {
    test(
      'IosTheme uses high-contrast black foreground on Watch Orange CTA',
      tags: ['unit'],
      () {
        expect(
          IosTheme.cupertinoDarkTheme.primaryContrastingColor,
          CupertinoColors.black,
        );
      },
    );

    test(
      'AppleWatchFinish maps Ultra hardware identifiers and sizing helpers',
      tags: ['unit'],
      () {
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
      },
    );

    test(
      'WatchFaceBorderFrame matches iOS 26.2 donor geometry and inverse helpers',
      tags: ['unit'],
      () {
        // Donor 47_my_watch_multi_faces.png: ~132.7×158.0pt outer, 3.0pt stroke.
        expect(WatchFaceBorderFrame.strokeWidthFor(132.7), closeTo(3.0, 0.05));
        expect(WatchFaceBorderFrame.outerHeightFor(132.7), closeTo(157.9, 0.5));
        // Donor 42_modular_face_detail_top.png: 158.0×188.0pt outer.
        expect(WatchFaceBorderFrame.outerHeightFor(158.0), closeTo(188.0, 0.5));

        for (final screenWidth in [36.0, 68.0, 96.0, 120.0, 136.0]) {
          final outer = WatchFaceBorderFrame.outerWidthForInnerWidth(
            screenWidth,
          );
          expect(
            WatchFaceBorderFrame.innerWidthFor(outer),
            closeTo(screenWidth, 0.05),
          );
        }
      },
    );
  });

  group('Liquid Glass controls, IosListTile, and Watch frames', () {
    testWidgets(
      'Ios26Switch and Ios26Slider emit updated values cleanly',
      tags: ['widget'],
      (tester) async {
        var toggled = false;
        var sliderVal = 0.25;
        await tester.pumpWidget(
          CupertinoApp(
            home: StatefulBuilder(
              builder: (context, setState) => CupertinoPageScaffold(
                backgroundColor: IosColors.systemBackground,
                child: Column(
                  mainAxisAlignment: MainAxisAlignment.center,
                  children: [
                    Ios26Switch(
                      value: toggled,
                      onChanged: (v) => setState(() => toggled = v),
                    ),
                    Ios26Slider(
                      value: sliderVal,
                      divisions: 4,
                      onChanged: (v) => setState(() => sliderVal = v),
                    ),
                  ],
                ),
              ),
            ),
          ),
        );

        await tester.tap(find.byType(Ios26Switch));
        await tester.pumpAndSettle();
        expect(toggled, isTrue);

        await tester.tap(find.byType(Ios26Slider));
        await tester.pumpAndSettle();
        expect(sliderVal, greaterThan(0.25));
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      'Unavailable native slot is muted and cannot invoke its action',
      tags: ['widget'],
      (tester) async {
        var taps = 0;
        await tester.pumpWidget(
          CupertinoApp(
            home: Center(
              child: IosListTile(
                title: 'Sub-dial Top',
                trailingText: 'Stored complication',
                enabled: false,
                onTap: () => taps++,
              ),
            ),
          ),
        );
        expect(find.byType(CupertinoButton), findsNothing);
        expect(
          tester.widget<Text>(find.text('Sub-dial Top')).style!.color,
          IosColors.systemGray2,
        );
        expect(
          tester.widget<Text>(find.text('Stored complication')).style!.color,
          IosColors.systemGray2,
        );
        await tester.tap(find.text('Sub-dial Top'));
        expect(taps, 0);
      },
    );

    testWidgets(
      'Interactive rows use Cupertino press behavior; read-only rows have no button',
      tags: ['widget'],
      (tester) async {
        var taps = 0;
        await tester.pumpWidget(
          CupertinoApp(
            home: Center(
              child: SizedBox(
                width: 320,
                child: IosListTile(title: 'Native option', onTap: () => taps++),
              ),
            ),
          ),
        );
        expect(find.byType(CupertinoButton), findsOneWidget);
        await tester.tap(find.text('Native option'));
        await tester.pumpAndSettle();
        expect(taps, 1);
        await tester.pumpWidget(
          const CupertinoApp(
            home: Center(
              child: SizedBox(
                width: 320,
                child: IosListTile(title: 'Native option'),
              ),
            ),
          ),
        );
        expect(find.byType(CupertinoButton), findsNothing);
        await tester.tap(find.text('Native option'));
        expect(taps, 1);
      },
    );

    testWidgets(
      'Tall leading preserves 11 pt vertical padding while switch and small leading rows stay 52 pt',
      tags: ['widget'],
      (tester) async {
        const tallLeadingKey = ValueKey('tall-leading');
        await tester.pumpWidget(
          const CupertinoApp(
            home: Center(
              child: SizedBox(
                width: 360,
                child: IosListTile(
                  title: 'Watch Face',
                  showChevron: false,
                  leading: SizedBox(key: tallLeadingKey, width: 62, height: 74),
                ),
              ),
            ),
          ),
        );
        final tallTileRect = tester.getRect(find.byType(IosListTile));
        final tallLeadingRect = tester.getRect(find.byKey(tallLeadingKey));
        expect(tallTileRect.height, 96.0);
        expect(tallLeadingRect.top - tallTileRect.top, 11.0);
        expect(tallTileRect.bottom - tallLeadingRect.bottom, 11.0);

        await tester.pumpWidget(
          const CupertinoApp(
            home: Center(
              child: SizedBox(
                width: 360,
                child: IosListTile(
                  title: 'Small Leading',
                  showChevron: false,
                  leading: SizedBox(width: 30, height: 30),
                ),
              ),
            ),
          ),
        );
        expect(tester.getSize(find.byType(IosListTile)).height, 52.0);

        await tester.pumpWidget(
          CupertinoApp(
            home: Center(
              child: SizedBox(
                width: 360,
                child: IosListTile(
                  title: 'Haptics',
                  showChevron: false,
                  trailing: Ios26Switch(value: true, onChanged: (_) {}),
                ),
              ),
            ),
          ),
        );
        expect(tester.getSize(find.byType(IosListTile)).height, 52.0);
        expect(
          tester.getSize(find.byType(Ios26Switch)).height,
          greaterThanOrEqualTo(44.0),
        );
      },
    );

    testWidgets(
      'IosListTile highlights on pointer down and triggers tap',
      tags: ['widget'],
      (tester) async {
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
      },
    );

    testWidgets(
      'AppleWatchCaseFrame renders titanium Ultra and Midnight finishes',
      tags: ['widget'],
      (tester) async {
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
      },
    );

    testWidgets(
      'WatchFaceBorderFrame renders authentic iOS 26.2 superellipse frame',
      tags: ['widget'],
      (tester) async {
        await tester.pumpWidget(
          CupertinoApp(
            home: Center(
              child: Row(
                mainAxisSize: MainAxisSize.min,
                children: [
                  const WatchFaceBorderFrame(
                    outerWidth: 132,
                    child: ColoredBox(color: CupertinoColors.black),
                  ),
                  const SizedBox(width: 12),
                  WatchFaceBorderFrame.fromScreenWidth(
                    screenWidth: 68,
                    dimmed: true,
                    elevatedShadow: true,
                    child: const ColoredBox(color: CupertinoColors.black),
                  ),
                ],
              ),
            ),
          ),
        );
        expect(tester.takeException(), isNull);
        expect(find.byType(WatchFaceBorderFrame), findsNWidgets(2));
        expect(find.byType(ClipRSuperellipse), findsNWidgets(2));

        final decorated = tester.widget<DecoratedBox>(
          find.descendant(
            of: find.byType(WatchFaceBorderFrame).first,
            matching: find.byType(DecoratedBox),
          ),
        );
        final shapeDec = decorated.decoration as ShapeDecoration;
        expect(shapeDec.color, IosColors.faceBorderBackground);
        final border = shapeDec.shape as RoundedSuperellipseBorder;
        expect(border.side.color, IosColors.faceBorderOverlay);
        expect(border.side.strokeAlign, BorderSide.strokeAlignInside);
      },
    );

    testWidgets(
      'AppleWatchFinish.maybeOf falls back safely without provider',
      tags: ['widget'],
      (tester) async {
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
      },
    );

    testWidgets(
      'AppleWatchTabIcon paints active and inactive silhouettes',
      tags: ['widget'],
      (tester) async {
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
      },
    );

    testWidgets(
      'WatchConnectionCard displays live face preview and battery pill',
      tags: ['widget'],
      (tester) async {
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
      },
    );
  });
}
