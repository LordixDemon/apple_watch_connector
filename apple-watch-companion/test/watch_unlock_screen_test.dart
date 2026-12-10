import 'package:apple_watch_companion/l10n/strings.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/screens/my_watch/watch_unlock_screen.dart';
import 'package:flutter/cupertino.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:provider/provider.dart';

class _UnlockProvider extends ChangeNotifier implements WatchProvider {
  bool available = false;
  int opens = 0;

  @override
  Future<bool> openWatchUnlockSettings() async {
    opens++;
    return available;
  }

  @override
  dynamic noSuchMethod(Invocation invocation) => super.noSuchMethod(invocation);
}

void main() {
  for (final locale in Strings.supportedLocales) {
    testWidgets(
      'Watch unlock handles Bridge availability in ${locale.languageCode}',
      (tester) async {
        final provider = _UnlockProvider();
        await tester.pumpWidget(
          ChangeNotifierProvider<WatchProvider>.value(
            value: provider,
            child: CupertinoApp(
              locale: locale,
              localizationsDelegates: AppLocalizations.localizationsDelegates,
              supportedLocales: Strings.supportedLocales,
              home: const WatchUnlockScreen(),
            ),
          ),
        );
        await tester.pumpAndSettle();
        final strings = lookupAppLocalizations(locale);
        expect(find.text(strings.androidWatchUnlockDetails), findsOneWidget);
        await tester.tap(find.text(strings.openUnlockSettings));
        await tester.pumpAndSettle();
        expect(find.text(strings.bridgeUnavailable), findsOneWidget);
        await tester.tap(find.text(strings.ok));
        await tester.pumpAndSettle();
        provider.available = true;
        await tester.tap(find.text(strings.openUnlockSettings));
        await tester.pumpAndSettle();
        expect(find.byType(CupertinoAlertDialog), findsNothing);
        expect(provider.opens, 2);
      },
    );
  }
}
