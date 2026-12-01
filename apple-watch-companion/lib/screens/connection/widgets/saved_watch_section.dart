import 'package:flutter/cupertino.dart';
import 'package:flutter/services.dart';
import '../../../l10n/strings.dart';
import '../../../models/watch_connection_state.dart';
import '../../../widgets/ios_list_section.dart';
import '../../../widgets/ios_list_tile.dart';

/// Displays saved watch hardware/build/pair metadata and the Forget Saved Watch action.
class SavedWatchSection extends StatelessWidget {
  final WatchConnectionState state;
  final bool enabled;
  final VoidCallback onForgetWatch;

  const SavedWatchSection({
    super.key,
    required this.state,
    required this.enabled,
    required this.onForgetWatch,
  });

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final forgetTile = IosListTile(
      title: s.forgetSavedWatch,
      isDestructive: true,
      showChevron: false,
      enabled: enabled && state.canUnpair,
      onTap: enabled && state.canUnpair ? onForgetWatch : null,
    );

    if (state.hasPair) {
      return IosListSection(
        header: s.savedWatch,
        children: [
          IosListTile(
            title: s.hardwareIdentity,
            trailingText: state.productType.isEmpty ? '—' : state.productType,
            showChevron: false,
          ),
          IosListTile(
            title: s.systemBuild,
            trailingText: state.buildVersion.isEmpty ? '—' : state.buildVersion,
            showChevron: false,
          ),
          IosListTile(
            title: s.pairedIdentity,
            subtitle: state.pairId,
            showChevron: false,
            onTap: state.pairId.isNotEmpty
                ? () {
                    HapticFeedback.selectionClick();
                    Clipboard.setData(ClipboardData(text: state.pairId));
                  }
                : null,
          ),
          forgetTile,
        ],
      );
    }

    if (!state.identityKnown && state.bridgeAvailable) {
      return IosListSection(header: s.savedWatch, children: [forgetTile]);
    }

    return const SizedBox.shrink();
  }
}
