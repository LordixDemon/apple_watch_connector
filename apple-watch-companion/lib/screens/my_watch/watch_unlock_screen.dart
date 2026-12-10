import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../providers/watch_provider.dart';
import '../../theme/companion_spacing.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_nav_bar.dart';

class WatchUnlockScreen extends StatelessWidget {
  const WatchUnlockScreen({super.key});

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(
        title: s.androidWatchUnlock,
        previousPageTitle: s.myWatch,
      ),
      child: SafeArea(
        child: ListView(
          padding: const EdgeInsets.all(CompanionSpacing.pageInset),
          children: [
            Text(s.androidWatchUnlockDetails),
            CupertinoButton(
              child: Text(s.openUnlockSettings),
              onPressed: () async {
                final opened = await context
                    .read<WatchProvider>()
                    .openWatchUnlockSettings();
                if (opened || !context.mounted) return;
                await showCupertinoDialog<void>(
                  context: context,
                  builder: (context) => CupertinoAlertDialog(
                    title: Text(s.bridgeUnavailable),
                    content: Text(s.bridgeUnavailableHint),
                    actions: [
                      CupertinoDialogAction(
                        onPressed: () => Navigator.pop(context),
                        child: Text(s.ok),
                      ),
                    ],
                  ),
                );
              },
            ),
          ],
        ),
      ),
    );
  }
}
