import 'package:flutter/cupertino.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:apple_watch_companion/widgets/ios_list_tile.dart';
import 'package:apple_watch_companion/widgets/liquid_glass/ios26_controls.dart';
import 'package:apple_watch_companion/theme/ios_colors.dart';

void main() {
  testWidgets('Unavailable native slot is muted and cannot invoke its action', (
    tester,
  ) async {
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
  });
  testWidgets(
    'Interactive rows use Cupertino press behavior; read-only rows have no button',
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
}
