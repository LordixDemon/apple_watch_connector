import 'package:flutter/cupertino.dart';
import 'package:flutter/material.dart' show SelectableText, Theme, ThemeData;
import 'package:flutter/services.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../models/watch_connection_state.dart';
import '../../providers/watch_connection_provider.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_nav_bar.dart';
import '../../widgets/watch_features_panel.dart';
import 'optical_pairing_lab_screen.dart';

class WatchDiagnosticsScreen extends StatefulWidget {
  const WatchDiagnosticsScreen({super.key});

  @override
  State<WatchDiagnosticsScreen> createState() => _WatchDiagnosticsScreenState();
}

class _WatchDiagnosticsScreenState extends State<WatchDiagnosticsScreen> {
  final ScrollController _scroll = ScrollController();
  final TextEditingController _filterController = TextEditingController();
  String _filter = '';

  @override
  void dispose() {
    _scroll.dispose();
    _filterController.dispose();
    super.dispose();
  }

  Future<void> _run(
    BuildContext context,
    WatchConnectionProvider connection,
    String method,
    String label,
  ) async {
    final s = Strings.of(context);
    final confirmed = await showCupertinoDialog<bool>(
      context: context,
      builder: (ctx) => CupertinoAlertDialog(
        title: Text(label),
        content: Text(s.advancedToolDetail),
        actions: [
          CupertinoDialogAction(
            onPressed: () => Navigator.pop(ctx, false),
            child: Text(s.cancel),
          ),
          CupertinoDialogAction(
            onPressed: () => Navigator.pop(ctx, true),
            child: Text(s.advancedToolQuestion),
          ),
        ],
      ),
    );
    if (confirmed == true) await connection.command(method);
  }

  String _filteredJournal(String journal) {
    final query = _filter.trim().toLowerCase();
    if (query.isEmpty || journal.isEmpty) return journal;
    final lines = journal
        .split('\n')
        .where((line) => line.toLowerCase().contains(query))
        .toList();
    return lines.join('\n');
  }

  void _jumpToBottom() {
    if (!_scroll.hasClients) return;
    _scroll.animateTo(
      _scroll.position.maxScrollExtent,
      duration: const Duration(milliseconds: 220),
      curve: Curves.easeOut,
    );
  }

  @override
  Widget build(BuildContext context) {
    final slice = context
        .select<
          WatchConnectionProvider,
          ({WatchConnectionState state, bool sending})
        >((c) => (state: c.state, sending: c.sending));
    final connection = context.read<WatchConnectionProvider>();
    final state = slice.state;
    final s = Strings.of(context);
    final tools = {
      'auditStockBond': s.stockBondAudit,
      'importStockBond': s.stockBondImport,
      'alignStockIdentity': s.stockIdentityAlignment,
      'probeStockReconnect': s.stockReconnectProbe,
    };
    final ready =
        state.bridgeAvailable &&
        state.identityKnown &&
        !state.connected &&
        !state.busy &&
        !slice.sending;
    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(title: s.watchDiagnostics),
      child: SafeArea(
        child: ListView(
          controller: _scroll,
          children: [
            const SizedBox(height: 8),
            WatchFeaturesPanel(state: state),
            if (connection.platform.opticalPairing)
              IosListSection(
                children: [
                  IosListTile(
                    icon: CupertinoIcons.viewfinder,
                    iconBackgroundColor: IosColors.systemOrange,
                    title: s.opticalPairingLab,
                    onTap: () => Navigator.of(context, rootNavigator: true).push(
                      CupertinoPageRoute<void>(
                        builder: (_) => const OpticalPairingLabScreen(),
                      ),
                    ),
                  ),
                ],
              ),
            if (connection.platform.androidDiagnostics)
              IosListSection(
                header: s.advancedConnectionTools,
                footer: s.advancedToolHint,
                children: [
                  for (final tool in tools.entries)
                    IosListTile(
                      icon: CupertinoIcons.wrench_fill,
                      iconBackgroundColor: IosColors.systemGray,
                      title: tool.value,
                      enabled: ready,
                      onTap: ready
                          ? () =>
                                _run(context, connection, tool.key, tool.value)
                          : null,
                    ),
                ],
              ),
            ValueListenableBuilder<String>(
              valueListenable: connection.journalListenable,
              builder: (context, journal, _) {
                final filtered = _filteredJournal(journal);
                final copyPayload = _filter.trim().isEmpty ? journal : filtered;
                return Padding(
                  padding: const EdgeInsets.fromLTRB(16, 12, 16, 0),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.stretch,
                    children: [
                      Padding(
                        padding: const EdgeInsets.symmetric(horizontal: 4),
                        child: Wrap(
                          alignment: WrapAlignment.spaceBetween,
                          crossAxisAlignment: WrapCrossAlignment.center,
                          spacing: 8,
                          runSpacing: 4,
                          children: [
                            Text(
                              s.bridgeJournal.toUpperCase(),
                              style: const TextStyle(
                                color: IosColors.secondaryLabel,
                                fontSize: 13,
                                fontWeight: FontWeight.w500,
                                letterSpacing: -0.08,
                              ),
                            ),
                            Row(
                              mainAxisSize: MainAxisSize.min,
                              children: [
                                if (journal.isNotEmpty)
                                  CupertinoButton(
                                    padding: const EdgeInsets.symmetric(
                                      horizontal: 8,
                                    ),
                                    minimumSize: const Size(44, 44),
                                    onPressed: _jumpToBottom,
                                    child: Text(
                                      s.jumpToBottom,
                                      style: const TextStyle(fontSize: 14),
                                    ),
                                  ),
                                CupertinoButton(
                                  padding: const EdgeInsets.symmetric(
                                    horizontal: 8,
                                  ),
                                  minimumSize: const Size(44, 44),
                                  onPressed: copyPayload.isEmpty
                                      ? null
                                      : () async {
                                          HapticFeedback.selectionClick();
                                          await Clipboard.setData(
                                            ClipboardData(text: copyPayload),
                                          );
                                          if (context.mounted) {
                                            await showCupertinoDialog<void>(
                                              context: context,
                                              builder: (ctx) =>
                                                  CupertinoAlertDialog(
                                                    content: Text(
                                                      s.journalCopied,
                                                    ),
                                                    actions: [
                                                      CupertinoDialogAction(
                                                        onPressed: () =>
                                                            Navigator.pop(ctx),
                                                        child: Text(s.ok),
                                                      ),
                                                    ],
                                                  ),
                                            );
                                          }
                                        },
                                  child: Text(
                                    s.copyBridgeJournal,
                                    style: const TextStyle(fontSize: 14),
                                  ),
                                ),
                              ],
                            ),
                          ],
                        ),
                      ),
                      if (journal.isNotEmpty)
                        Padding(
                          padding: const EdgeInsets.only(top: 6, bottom: 10),
                          child: CupertinoSearchTextField(
                            controller: _filterController,
                            placeholder: s.filterJournal,
                            backgroundColor:
                                IosColors.secondarySystemBackground,
                            style: const TextStyle(
                              color: IosColors.label,
                              fontSize: 15,
                            ),
                            placeholderStyle: const TextStyle(
                              color: IosColors.secondaryLabel,
                              fontSize: 15,
                            ),
                            itemColor: IosColors.secondaryLabel,
                            borderRadius: BorderRadius.circular(10),
                            onChanged: (value) =>
                                setState(() => _filter = value),
                          ),
                        ),
                      Container(
                        padding: const EdgeInsets.all(14),
                        decoration: BoxDecoration(
                          color: IosColors.secondaryGroupedBackground,
                          borderRadius: BorderRadius.circular(14),
                        ),
                        child: Theme(
                          data: ThemeData.dark(),
                          child: SelectableText(
                            journal.isEmpty
                                ? '—'
                                : filtered.isEmpty
                                ? s.noMatchingJournalLines
                                : filtered,
                            style: const TextStyle(
                              color: IosColors.secondaryLabel,
                              fontFamily: 'monospace',
                              fontSize: 11,
                              height: 1.4,
                            ),
                          ),
                        ),
                      ),
                    ],
                  ),
                );
              },
            ),
            const SizedBox(height: 32),
          ],
        ),
      ),
    );
  }
}
