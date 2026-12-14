import 'package:flutter/cupertino.dart';
import 'package:flutter/material.dart' show SelectableText, Theme, ThemeData;
import 'package:flutter/services.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../models/watch_connection_state.dart';
import '../../providers/watch_connection_provider.dart';
import '../../providers/watch_provider.dart';
import '../../services/bridge_observation.dart';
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

  WatchSysdiagnoseInventory _sysdiagnoseInventory(
    BuildContext context,
    WatchConnectionProvider connection,
  ) {
    try {
      return context.select<WatchProvider, WatchSysdiagnoseInventory>(
        (p) => p.sysdiagnose,
      );
    } on ProviderNotFoundException {
      return connection.sysdiagnose;
    }
  }

  Future<String> _listSysdiagnose(
    BuildContext context,
    WatchConnectionProvider connection,
  ) async {
    try {
      return await context.read<WatchProvider>().listWatchSysdiagnose();
    } on ProviderNotFoundException {
      return connection.listWatchSysdiagnose();
    }
  }

  Future<String> _collectSysdiagnose(
    BuildContext context,
    WatchConnectionProvider connection,
  ) async {
    try {
      return await context.read<WatchProvider>().collectWatchSysdiagnose();
    } on ProviderNotFoundException {
      return connection.collectWatchSysdiagnose();
    }
  }

  @override
  Widget build(BuildContext context) {
    final slice = context
        .select<
          WatchConnectionProvider,
          ({
            WatchConnectionState state,
            bool sending,
            WatchSysdiagnoseInventory sysdiagnose,
          })
        >(
          (c) =>
              (state: c.state, sending: c.sending, sysdiagnose: c.sysdiagnose),
        );
    final connection = context.read<WatchConnectionProvider>();
    final state = slice.state;
    final sysdiagnose = _sysdiagnoseInventory(context, connection);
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
            _WatchSysdiagnoseSection(
              connected: state.connected,
              inventory: sysdiagnose,
              onListArchives: () => _listSysdiagnose(context, connection),
              onCollect: () => _collectSysdiagnose(context, connection),
            ),
            if (connection.platform.opticalPairing)
              IosListSection(
                children: [
                  IosListTile(
                    icon: CupertinoIcons.viewfinder,
                    iconBackgroundColor: IosColors.systemOrange,
                    title: s.opticalPairingLab,
                    onTap: () =>
                        Navigator.of(context, rootNavigator: true).push(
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

class _WatchSysdiagnoseSection extends StatefulWidget {
  final bool connected;
  final WatchSysdiagnoseInventory inventory;
  final Future<String> Function() onListArchives;
  final Future<String> Function() onCollect;

  const _WatchSysdiagnoseSection({
    required this.connected,
    required this.inventory,
    required this.onListArchives,
    required this.onCollect,
  });

  @override
  State<_WatchSysdiagnoseSection> createState() =>
      _WatchSysdiagnoseSectionState();
}

class _WatchSysdiagnoseSectionState extends State<_WatchSysdiagnoseSection> {
  bool _listing = false;
  bool _collecting = false;
  String? _listStatus;
  String? _collectStatus;

  @override
  void didUpdateWidget(covariant _WatchSysdiagnoseSection oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (!widget.connected && oldWidget.connected) {
      _listStatus = null;
      _collectStatus = null;
    }
  }

  Future<void> _handleList() async {
    if (_listing || _collecting || !widget.connected) return;
    setState(() {
      _listing = true;
      _listStatus = null;
    });
    String status;
    try {
      status = await widget.onListArchives();
    } catch (_) {
      status = 'UNAVAILABLE';
    }
    if (!mounted) return;
    setState(() {
      _listing = false;
      _listStatus = widget.connected ? status : null;
    });
  }

  Future<void> _handleCollect() async {
    if (_listing || _collecting || !widget.connected) return;
    final s = Strings.of(context);
    final confirmed = await showCupertinoDialog<bool>(
      context: context,
      builder: (ctx) => CupertinoAlertDialog(
        title: Text(s.sysdiagnoseCollectConfirmTitle),
        content: Text(s.sysdiagnoseCollectConfirmDetail),
        actions: [
          CupertinoDialogAction(
            onPressed: () => Navigator.pop(ctx, false),
            child: Text(s.cancel),
          ),
          CupertinoDialogAction(
            isDefaultAction: true,
            onPressed: () => Navigator.pop(ctx, true),
            child: Text(s.sysdiagnoseCollectAction),
          ),
        ],
      ),
    );
    if (confirmed != true || !mounted || !widget.connected) return;
    setState(() {
      _collecting = true;
      _collectStatus = null;
    });
    String status;
    try {
      status = await widget.onCollect();
    } catch (_) {
      status = 'UNAVAILABLE';
    }
    if (!mounted) return;
    setState(() {
      _collecting = false;
      _collectStatus = widget.connected ? status : null;
    });
  }

  String? _receiptText(AppLocalizations s, String? status) => switch (status) {
    null => null,
    'QUEUED' => s.sysdiagnoseRequestQueued,
    _ => s.sysdiagnoseRequestFailed,
  };

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final busy = _listing || _collecting;
    final canAct = widget.connected && !busy;
    final listSubtitle = _receiptText(s, _listStatus);
    final collectSubtitle = _receiptText(s, _collectStatus);
    final observedCount =
        widget.inventory.entryCount ?? widget.inventory.archives.length;

    return IosListSection(
      header: s.sysdiagnoseSectionTitle,
      children: [
        IosListTile(
          key: const ValueKey('sysdiagnose-list-tile'),
          icon: CupertinoIcons.doc_text_search,
          iconBackgroundColor: IosColors.systemBlue,
          title: s.sysdiagnoseListArchives,
          subtitle: listSubtitle,
          subtitleColor: listSubtitle == null
              ? null
              : (_listStatus == 'QUEUED'
                    ? IosColors.systemGreen
                    : IosColors.systemRed),
          trailing: _listing ? const CupertinoActivityIndicator() : null,
          showChevron: false,
          enabled: canAct,
          onTap: canAct ? _handleList : null,
        ),
        if (widget.inventory.observed) ...[
          IosListTile(
            key: const ValueKey('sysdiagnose-count-tile'),
            title: s.sysdiagnoseArchivesCount(observedCount),
            showChevron: false,
          ),
          for (final archive in widget.inventory.archives)
            IosListTile(title: archive, showChevron: false),
        ],
        IosListTile(
          key: const ValueKey('sysdiagnose-collect-tile'),
          icon: CupertinoIcons.arrow_down_doc_fill,
          iconBackgroundColor: IosColors.systemOrange,
          title: s.sysdiagnoseCollect,
          subtitle: collectSubtitle,
          subtitleColor: collectSubtitle == null
              ? null
              : (_collectStatus == 'QUEUED'
                    ? IosColors.systemGreen
                    : IosColors.systemRed),
          trailing: _collecting ? const CupertinoActivityIndicator() : null,
          showChevron: false,
          enabled: canAct,
          onTap: canAct ? _handleCollect : null,
        ),
      ],
    );
  }
}
