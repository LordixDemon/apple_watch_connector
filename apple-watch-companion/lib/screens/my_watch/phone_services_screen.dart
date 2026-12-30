import 'package:flutter/cupertino.dart';
import 'package:flutter/services.dart';
import 'package:provider/provider.dart';

import '../../l10n/strings.dart';
import '../../providers/watch_provider.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_nav_bar.dart';
import '../../widgets/liquid_glass/liquid_glass_tab_bar.dart';

class PhoneServicesScreen extends StatefulWidget {
  const PhoneServicesScreen({super.key});

  @override
  State<PhoneServicesScreen> createState() => _PhoneServicesScreenState();
}

class _PhoneServicesScreenState extends State<PhoneServicesScreen>
    with WidgetsBindingObserver {
  final _number = TextEditingController();
  Map<String, dynamic> _calls = const {};
  Map<String, dynamic> _contacts = const {};
  Map<String, dynamic> _calendar = const {};
  Map<String, dynamic> _history = const {};
  Map<String, dynamic> _sms = const {};
  bool _busy = false;
  bool _failed = false;
  bool _numberEdited = false;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted) _run();
    });
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed && mounted) _run();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _number.dispose();
    super.dispose();
  }

  Future<void> _run([String? method, Map<String, dynamic>? arguments]) async {
    if (_busy) return;
    final bridge = context.read<WatchProvider>();
    setState(() {
      _busy = true;
      _failed = false;
    });
    try {
      if (method != null) {
        final result = await bridge.phoneServicesCommand(method, arguments);
        if (result['status'] == 'OPENED') return;
        if (result['status'] != 'OK') {
          throw PlatformException(code: 'UNAVAILABLE');
        }
        if (method == 'setSmsReceivingNumber') _numberEdited = false;
      }
      final values = await Future.wait([
        bridge.phoneServicesCommand('getCallsStatus'),
        bridge.phoneServicesCommand('getContactsStatus'),
        bridge.phoneServicesCommand('getCalendarStatus'),
        bridge.phoneServicesCommand('getCallHistoryStatus'),
        bridge.phoneServicesCommand('getSmsStatus'),
      ]);
      if (!mounted) return;
      if (values.any((value) => value['status'] != 'OK')) {
        throw PlatformException(code: 'UNAVAILABLE');
      }
      setState(() {
        _calls = values[0];
        _contacts = values[1];
        _calendar = values[2];
        _history = values[3];
        _sms = values[4];
        if (!_numberEdited) {
          final saved = _sms['receivingNumber'] as String? ?? '';
          if (_number.text != saved) _number.text = saved;
        }
      });
    } on PlatformException {
      if (mounted) setState(() => _failed = true);
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _syncCalendar() async {
    if (_busy) return;
    final bridge = context.read<WatchProvider>();
    setState(() {
      _busy = true;
      _failed = false;
    });
    try {
      final result = await bridge.phoneServicesCommand('syncCalendar');
      if (result['status'] != 'OK') {
        throw PlatformException(code: 'UNAVAILABLE');
      }
      if (!mounted) return;
      setState(() => _calendar = result);
      if (result['featureStatus'] != 'SYNCING') return;
      for (var attempt = 0; attempt < 120; attempt++) {
        await Future<void>.delayed(const Duration(seconds: 1));
        if (!mounted) return;
        final status = await bridge.phoneServicesCommand('getCalendarStatus');
        if (!mounted) return;
        if (status['status'] != 'OK') {
          throw PlatformException(code: 'UNAVAILABLE');
        }
        setState(() => _calendar = status);
        if (status['featureStatus'] != 'SYNCING') break;
      }
    } on PlatformException {
      if (mounted) setState(() => _failed = true);
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  String? _status(AppLocalizations s, Map<String, dynamic> status) =>
      switch (status['featureStatus']) {
        'SYNCING' => s.phoneSyncRunning,
        'WAITING_FOR_WATCH' => s.phoneSyncNeedsWatch,
        'UP_TO_DATE' => s.phoneSyncConfirmed,
        'TRANSFERRED' => s.phoneSyncTransferred,
        'NUMBER_REQUIRED' => s.phoneSmsNumberNeeded,
        'SMS_SIM_REQUIRED' => s.phoneSmsSimNeeded,
        'RETRY_NEEDED' => s.phoneSyncRetry,
        _ => null,
      };

  Widget _action(String title, String method, {bool? enabled}) => IosListTile(
    title: title,
    showChevron: false,
    isAccentAction: true,
    enabled: !_busy && (enabled ?? true),
    onTap: () => _run(method),
  );

  Widget _toggle(
    String title,
    String key,
    String method,
    Map<String, dynamic> state,
  ) {
    return IosListTile(
      title: title,
      showChevron: false,
      trailing: CupertinoSwitch(
        value: state[key] == true,
        onChanged: _busy || state.isEmpty
            ? null
            : (value) => _run(method, {'value': value}),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final hasNotificationAccess = context.select<WatchProvider, bool>(
      (provider) => provider.notifications.accessGranted,
    );
    final bottomClearance = LiquidGlassChromeScope.bottomClearanceOf(context);

    Widget syncSection(
      String title,
      String key,
      String set,
      String sync,
      String permission,
      Map<String, dynamic> status,
    ) {
      return IosListSection(
        footer: _status(s, status),
        children: [
          _toggle(title, key, set, status),
          if (status['featureStatus'] == 'PERMISSION_REQUIRED')
            _action(s.phoneGrantPermission, permission)
          else if (status[key] == true)
            _action(
              s.phoneSyncNow,
              sync,
              enabled: status['featureStatus'] != 'WAITING_FOR_WATCH',
            ),
        ],
      );
    }

    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(
        title: s.phoneServices,
        previousPageTitle: s.myWatch,
      ),
      child: SafeArea(
        bottom: false,
        child: CustomScrollView(
          physics: const BouncingScrollPhysics(
            parent: AlwaysScrollableScrollPhysics(),
          ),
          slivers: [
            CupertinoSliverRefreshControl(onRefresh: () => _run()),
            SliverList.list(
              children: [
                if (_failed)
                  IosListSection(
                    children: [
                      IosListTile(
                        title: s.phoneSettingsUnavailable,
                        onTap: () => _run(),
                      ),
                    ],
                  ),
                IosListSection(
                  footer: _calls.isEmpty || _calls['callsEnabled'] != true
                      ? null
                      : _calls['callsAvailable'] == true
                      ? s.phoneCallReady
                      : s.phoneCallAccess,
                  children: [
                    _toggle(
                      s.phoneCalls,
                      'callsEnabled',
                      'setCallsEnabled',
                      _calls,
                    ),
                    if (_calls['callsEnabled'] == true &&
                        !hasNotificationAccess)
                      _action(
                        s.phoneCallNotificationAccess,
                        'requestNotificationAccess',
                      ),
                    if (_calls['callsEnabled'] == true &&
                        _calls['callPhoneGranted'] == false)
                      _action(
                        s.phoneCallPermission,
                        'requestCallPhonePermission',
                      ),
                  ],
                ),
                syncSection(
                  s.phoneContacts,
                  'contactsEnabled',
                  'setContactsEnabled',
                  'syncContacts',
                  'requestContactsPermission',
                  _contacts,
                ),
                IosListSection(
                  footer: _status(s, _calendar),
                  children: [
                    _toggle(
                      s.calendar,
                      'calendarEnabled',
                      'setCalendarEnabled',
                      _calendar,
                    ),
                    if (_calendar['featureStatus'] == 'PERMISSION_REQUIRED')
                      _action(
                        s.phoneGrantPermission,
                        'requestCalendarPermission',
                      )
                    else if (_calendar['calendarEnabled'] == true)
                      IosListTile(
                        title: s.phoneSyncNow,
                        showChevron: false,
                        isAccentAction: true,
                        enabled:
                            !_busy &&
                            _calendar['featureStatus'] != 'WAITING_FOR_WATCH',
                        onTap: _syncCalendar,
                      ),
                  ],
                ),
                syncSection(
                  s.phoneCallHistory,
                  'callHistoryEnabled',
                  'setCallHistoryEnabled',
                  'syncCallHistory',
                  'requestCallHistoryPermission',
                  _history,
                ),
                IosListSection(
                  footer: _status(s, _sms),
                  children: [
                    _toggle(
                      s.phoneSmsSync,
                      'smsEnabled',
                      'setSmsSyncEnabled',
                      _sms,
                    ),
                    if (_sms['featureStatus'] == 'PERMISSION_REQUIRED')
                      _action(s.phoneGrantPermission, 'requestSmsPermission')
                    else if (_sms['smsEnabled'] == true) ...[
                      _action(
                        s.phoneSyncNow,
                        'syncSms',
                        enabled: _sms['featureStatus'] != 'WAITING_FOR_WATCH',
                      ),
                      CupertinoTextField.borderless(
                        controller: _number,
                        padding: const EdgeInsets.all(16),
                        placeholder: s.phoneSmsNumber,
                        keyboardType: TextInputType.phone,
                        maxLength: 40,
                        onChanged: (_) => _numberEdited = true,
                      ),
                      IosListTile(
                        title: s.phoneSaveNumber,
                        showChevron: false,
                        isAccentAction: true,
                        enabled: !_busy,
                        onTap: () => _run('setSmsReceivingNumber', {
                          'number': _number.text,
                        }),
                      ),
                    ],
                    _toggle(
                      s.phoneSmsSend,
                      'smsSendEnabled',
                      'setSmsSendEnabled',
                      _sms,
                    ),
                    if (_sms['smsSendEnabled'] == true &&
                        _sms['smsSendPermission'] == false)
                      _action(
                        s.phoneGrantPermission,
                        'requestSmsSendPermission',
                      ),
                  ],
                ),
                SizedBox(height: bottomClearance),
              ],
            ),
          ],
        ),
      ),
    );
  }
}
