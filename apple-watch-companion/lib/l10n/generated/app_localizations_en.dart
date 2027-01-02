// ignore: unused_import
import 'package:intl/intl.dart' as intl;
import 'app_localizations.dart';

// ignore_for_file: type=lint

/// The translations for English (`en`).
class AppLocalizationsEn extends AppLocalizations {
  AppLocalizationsEn([String locale = 'en']) : super(locale);

  @override
  String get notificationImages => 'Include Images & Stickers';

  @override
  String get nowPlayingEnabled => 'Now Playing controls';

  @override
  String get weatherMapsCompass => 'Weather, Maps and Compass';

  @override
  String get bluetoothAdapter => 'Bluetooth Adapter';

  @override
  String get bluetoothController => 'Bluetooth controller';

  @override
  String get refreshBluetoothAdapters => 'Refresh Adapters';

  @override
  String get bluetoothAdaptersLoading => 'Looking for Bluetooth adapters…';

  @override
  String get bluetoothAdaptersEmpty =>
      'No Bluetooth adapters found. Connect an adapter and refresh the list.';

  @override
  String get bluetoothAdapterChoiceHint =>
      'Choose an adapter for your Watch. Your choice is saved for future connections.';

  @override
  String get bluetoothAdapterDisconnectHint =>
      'Disconnect your Watch before changing the Bluetooth adapter.';

  @override
  String get bluetoothAdapterMissing => 'Saved adapter unavailable';

  @override
  String get bluetoothAdapterMissingHint =>
      'Reconnect your saved adapter or choose another one. Your Watch pairing is preserved.';

  @override
  String get bluetoothAdapterDiscoveryFailed =>
      'Could not read Bluetooth adapters. Check that BlueZ is running, then refresh the list.';

  @override
  String get bluetoothAdapterSaveFailed =>
      'Could not read or save the adapter preference. Check access to the application state folder, then select an adapter again.';

  @override
  String get bluetoothAdapterSaved => 'Bluetooth adapter saved.';

  @override
  String get opticalScanTitle => 'Pair Apple Watch';

  @override
  String get opticalPairWithCamera => 'Pair with Camera';

  @override
  String get opticalScanHint =>
      'Keep the pairing animation inside the frame, then tap Scan. Hold your phone steady while it reads the code.';

  @override
  String get opticalScan => 'Scan';

  @override
  String get opticalNoMatch =>
      'No pairing animation found. Point the camera at your Watch and try again.';

  @override
  String get opticalRecognizedTitle => 'Apple Watch Found';

  @override
  String opticalRecognizedDetail(String name) {
    return 'Pairing code recognized for $name. Bluetooth authentication is the next step.';
  }

  @override
  String opticalReplaceDetail(String name) {
    return 'Code recognized for $name. Your Watch must be waiting for a new pair. The previous encrypted pair will be backed up before replacement.';
  }

  @override
  String get opticalReplacePair => 'Replace Saved Pair';

  @override
  String get opticalStartPairing => 'Pair Watch';

  @override
  String opticalAnalyzedFrames(int count) {
    return '$count frames analyzed';
  }

  @override
  String get opticalPairingLab => 'Optical Pairing Lab';

  @override
  String get opticalCaptureHint =>
      'Keep the pairing animation inside the frame. Capture a short sample to test the optical decoder. Recognition is not yet enabled. The sample is deleted when you leave this screen.';

  @override
  String get opticalCameraError =>
      'Camera capture failed. Check camera permission and try again.';

  @override
  String opticalFrames(int count) {
    return '$count frames captured';
  }

  @override
  String get opticalCapture => 'Capture Sample';

  @override
  String get opticalRetry => 'Try Again';

  @override
  String get opticalStopCapture => 'Stop Capture';

  @override
  String get backendFeatures => 'Available Features';

  @override
  String get backendFeaturesHint =>
      'Availability describes this backend\'s implemented services. A connection does not guarantee every watchOS feature, device or firmware version is supported.';

  @override
  String get backendFeaturesUnknown =>
      'Feature capabilities have not been received from the connection service yet.';

  @override
  String get featureNotSupported => 'Not supported yet';

  @override
  String get phoneFindFeature => 'Find Phone';

  @override
  String get ok => 'OK';

  @override
  String get rightWrist => 'Right wrist';

  @override
  String get rotateScreen180 => 'Rotate screen 180°';

  @override
  String get message24Hourtime => '24-hour time';

  @override
  String get readyToConnect => 'Ready to connect';

  @override
  String get workout => 'Workout';

  @override
  String get activity => 'Activity';

  @override
  String get heartRate => 'Heart Rate';

  @override
  String get music => 'Music';

  @override
  String get messages => 'Messages';

  @override
  String get phone => 'Phone';

  @override
  String get weather => 'Weather';

  @override
  String get maps => 'Maps';

  @override
  String get battery => 'Battery';

  @override
  String get message72Bpm => '72 bpm';

  @override
  String get message21Sunny => '+21° Sunny';

  @override
  String get compass => 'Compass';

  @override
  String get message124Se182M => '124° SE • 182 m';

  @override
  String get outdoorRun => 'Outdoor Run';

  @override
  String get nowPlaying => 'Now Playing';

  @override
  String get calendar => 'Calendar';

  @override
  String get meetingAt1930 => 'Meeting at 19:30';

  @override
  String get custom => 'Custom';

  @override
  String get imported => 'Imported';

  @override
  String gb(String value0) {
    return '$value0 GB';
  }

  @override
  String mb(String value0) {
    return '$value0 MB';
  }

  @override
  String kb(String value0) {
    return '$value0 KB';
  }

  @override
  String b(String value0) {
    return '$value0 B';
  }

  @override
  String get discover => 'Discover';

  @override
  String get newInWatchos11 => 'WATCH COMPANION';

  @override
  String get appleWatchUltra2OnAndroid => 'Apple Watch Companion';

  @override
  String get syncNotificationsCallsWorkoutsAndWatchFacesWithYour =>
      'Connect your Apple Watch using your phone or desktop. See Available Features in My Watch for the services implemented by your connection backend.';

  @override
  String get guidesTips => 'GUIDES & TIPS';

  @override
  String get gesturesControls => 'Gestures & Controls';

  @override
  String get doubleTapDigitalCrownAndActionButton =>
      'Double Tap, Digital Crown, and Action Button';

  @override
  String get notificationMirroring => 'Notification Mirroring';

  @override
  String get setUpSmsCallsAndMessagingApps =>
      'Choose which apps mirror alerts to your watch';

  @override
  String get resources => 'RESOURCES';

  @override
  String get halSupportDiagnostics => 'HAL Support & Diagnostics';

  @override
  String get appleWatchUltra2Controls => 'Apple Watch Controls';

  @override
  String get useDoubleTapTheDigitalCrownAndTheOrange =>
      'Use Double Tap, the Digital Crown, and the Action button (Ultra models).';

  @override
  String get essentialGestures => 'ESSENTIAL GESTURES';

  @override
  String get doubleTap => 'Double Tap';

  @override
  String get tapYourIndexFingerAndThumbTogetherTwiceTo =>
      'Tap your index finger and thumb together twice to answer a call, stop a timer, or scroll the Smart Stack.';

  @override
  String get turnToScrollThroughListsAndZoomOrPress =>
      'Turn to scroll through lists and zoom, or press to return to the watch face.';

  @override
  String get orangeActionButton => 'Orange Action Button';

  @override
  String get startAWorkoutMarkAWaypointOrHoldTo =>
      'Start a workout, mark a waypoint, or hold to activate the 86 dB siren.';

  @override
  String get waterLock => 'Water Lock';

  @override
  String get preventsAccidentalTouchesInWaterUseTheDigitalCrown =>
      'Prevents accidental touches in water. Use the Digital Crown to unlock the screen and eject water.';

  @override
  String get faceGallery => 'Face Gallery';

  @override
  String get save => 'SAVE';

  @override
  String get reset => 'Reset';

  @override
  String get nightMode => 'Night Mode';

  @override
  String get bezelStyle => 'BEZEL STYLE';

  @override
  String get seconds => 'Seconds';

  @override
  String get exportWatchfacePackage => 'Export .watchface Package';

  @override
  String get cancel => 'Cancel';

  @override
  String get topSubdial => 'Top Subdial';

  @override
  String get topLeft => 'Top Left';

  @override
  String get topRight => 'Top Right';

  @override
  String get center => 'Center';

  @override
  String get bottomLeft => 'Bottom Left';

  @override
  String get bottomRight => 'Bottom Right';

  @override
  String get bottomSubdial => 'Bottom Subdial';

  @override
  String get bezel => 'Bezel';

  @override
  String get import => 'Import';

  @override
  String get myWatch => 'My Watch';

  @override
  String get about => 'About';

  @override
  String get general => 'General';

  @override
  String get name => 'Name';

  @override
  String get model => 'Model';

  @override
  String get modelNumber => 'Model Number';

  @override
  String get watchCase => 'Case';

  @override
  String get watchosVersion => 'watchOS Version';

  @override
  String get serialNumber => 'Serial Number';

  @override
  String get networkAddresses => 'Network Addresses';

  @override
  String get wiFiAddress => 'Wi-Fi Address';

  @override
  String get storage => 'Storage';

  @override
  String get available => 'Available';

  @override
  String get songs => 'Songs';

  @override
  String get photos => 'Photos';

  @override
  String get userApps => 'User Apps';

  @override
  String get action => 'ACTION';

  @override
  String get stopwatch => 'Stopwatch';

  @override
  String get backtrack => 'Backtrack';

  @override
  String get flashlight => 'Flashlight';

  @override
  String get holdForSiren => 'Hold for Siren';

  @override
  String version(String value0, String value1) {
    return '$value0 • Version $value1';
  }

  @override
  String get brightness => 'BRIGHTNESS';

  @override
  String get textSize => 'TEXT SIZE';

  @override
  String get boldText => 'Bold Text';

  @override
  String get wakeOnWristRaise => 'Wake on Wrist Raise';

  @override
  String get wakeDuration => 'Wake Duration';

  @override
  String get fallDetection => 'FALL DETECTION';

  @override
  String get crashDetection => 'CRASH DETECTION';

  @override
  String get softwareUpdate => 'Software Update';

  @override
  String get orientationTime => 'Orientation & Time';

  @override
  String get leftWrist => 'Left wrist';

  @override
  String get notReceived => 'Not received';

  @override
  String get backgroundAppRefresh => 'Background App Refresh';

  @override
  String get on => 'On';

  @override
  String get off => 'Off';

  @override
  String get airplaneMode => 'Airplane Mode';

  @override
  String get activityHealth => 'Activity & Health';

  @override
  String get noHealthDataReceivedFromTheWatchYet =>
      'No health data received from the watch yet.';

  @override
  String get watchMeasurements => 'WATCH MEASUREMENTS';

  @override
  String get bpm => 'bpm';

  @override
  String get steps => 'Steps';

  @override
  String km(String value0) {
    return '$value0 km';
  }

  @override
  String get move => 'Move';

  @override
  String kcal(String value0, String value1) {
    return '$value0 / $value1 kcal';
  }

  @override
  String get exercise => 'Exercise';

  @override
  String min(String value0, String value1) {
    return '$value0 / $value1 min';
  }

  @override
  String get stand => 'Stand';

  @override
  String hr(String value0, String value1) {
    return '$value0 / $value1 hr';
  }

  @override
  String get activityRings => 'ACTIVITY RINGS';

  @override
  String get standReminders => 'Stand Reminders';

  @override
  String get remindsYouToStandAndMove10MinutesBefore =>
      'Reminds you to stand and move 10 minutes before the end of each hour.';

  @override
  String get dailyCoaching => 'Daily Coaching';

  @override
  String get goalCompletions => 'Goal Completions';

  @override
  String get heartBreathing => 'HEART & BREATHING';

  @override
  String get highHeartRateNotifications => 'High Heart Rate Notifications';

  @override
  String bpm2(String value0) {
    return '> $value0 bpm';
  }

  @override
  String get lowHeartRateNotifications => 'Low Heart Rate Notifications';

  @override
  String bpm3(String value0) {
    return '< $value0 bpm';
  }

  @override
  String get bloodOxygen => 'Blood Oxygen';

  @override
  String get sleepTracking => 'Sleep Tracking';

  @override
  String get allWatches => 'All Watches';

  @override
  String get connected => 'Connected';

  @override
  String get disconnected => 'Disconnected';

  @override
  String get notifications => 'Notifications';

  @override
  String get installedOnAppleWatch => 'INSTALLED ON APPLE WATCH';

  @override
  String get installed => 'Installed';

  @override
  String get hidden => 'Hidden';

  @override
  String get notificationIndicator => 'Notification Indicator';

  @override
  String get notificationPrivacy => 'Notification Privacy';

  @override
  String get mirrorPhoneAlerts => 'MIRROR PHONE ALERTS';

  @override
  String get mail => 'Mail';

  @override
  String get sendTestNotification => 'Send Test Notification';

  @override
  String get testMessage => 'Test Message';

  @override
  String get unlockWithPhone => 'Unlock with Phone';

  @override
  String get wristDetection => 'WRIST DETECTION';

  @override
  String get checkingForUpdates => 'Checking for updates…';

  @override
  String get yourAppleWatchSoftwareIsUpToDate =>
      'Your Apple Watch software is up to date.';

  @override
  String get checkAgain => 'Check Again';

  @override
  String get alertVolume => 'ALERT VOLUME';

  @override
  String get silentMode => 'Silent Mode';

  @override
  String get hapticAlerts => 'Haptic Alerts';

  @override
  String get prominent => 'Prominent';

  @override
  String get crownHaptics => 'Crown Haptics';

  @override
  String get systemHaptics => 'System Haptics';

  @override
  String get coverToMute => 'Cover to Mute';

  @override
  String get watchStorage => 'WATCH STORAGE';

  @override
  String get reclaimable => 'Reclaimable';

  @override
  String get purgeableData => 'Purgeable Data';

  @override
  String get watchContent => 'WATCH CONTENT';

  @override
  String get pairAppleWatch => 'Pair Apple Watch';

  @override
  String get alwaysOnDisplay => 'Always-On Display';

  @override
  String get exclusiveAppleWatchUltraFacesWithACustomizableBezel =>
      'Exclusive Apple Watch Ultra faces with a customizable bezel, Night Mode, and 8 complications.';

  @override
  String get modular => 'Modular';

  @override
  String get largeInformationBlocksAndGraphsForDataAtA =>
      'Large information blocks and graphs for data at a glance.';

  @override
  String get classic => 'Classic';

  @override
  String get traditionalAnalogFacesWithRomanAndArabicNumerals =>
      'Traditional analog faces with Roman and Arabic numerals.';

  @override
  String get infographAstronomy => 'Infograph & Astronomy';

  @override
  String get detailedAstronomicalAndWeatherDisplays =>
      'Detailed astronomical and weather displays.';

  @override
  String get activityNike => 'Activity & Nike';

  @override
  String get activityRingsWorkoutsAndSportsMetrics =>
      'Activity rings, workouts, and sports metrics.';

  @override
  String get wayfinderAlpine => 'Wayfinder Alpine';

  @override
  String get wayfinderNightMode => 'Wayfinder Night Mode';

  @override
  String get modularDuo => 'Modular Duo';

  @override
  String get modularMulticolor => 'Modular Multicolor';

  @override
  String get california => 'California';

  @override
  String get californiaOcean => 'California Ocean';

  @override
  String get chronographPro => 'Chronograph Pro';

  @override
  String get infograph => 'Infograph';

  @override
  String get solarDial => 'Solar Dial';

  @override
  String get activityAnalog => 'Activity Analog';

  @override
  String get modularUltra => 'Modular Ultra';

  @override
  String get activityDigital => 'Activity Digital';

  @override
  String get collectionReceivedFromTheWatch =>
      'Collection received from the watch.';

  @override
  String get connectionChangedRefreshAgain =>
      'Connection changed. Refresh again.';

  @override
  String get waitingForTheWatchFaceCollection =>
      'Waiting for the watch face collection…';

  @override
  String get requestNotSentCheckTheConnection =>
      'Request not sent. Check the connection.';

  @override
  String get newCollectionNotReceivedYetRefreshAgain =>
      'New collection not received yet. Refresh again.';

  @override
  String get myFaces => 'My Faces';

  @override
  String myFacesCount(int count) {
    String _temp0 = intl.Intl.pluralLogic(
      count,
      locale: localeName,
      other: 'My Faces · $count',
      one: 'My Faces · 1',
      zero: 'My Faces · 0',
    );
    return '$_temp0';
  }

  @override
  String get collectionNotReceivedYet => 'Collection not received yet';

  @override
  String get partialCollectionReceived => 'Partial collection received';

  @override
  String get collectionIsEmpty => 'Collection is empty';

  @override
  String face(String value0) {
    return 'Face $value0';
  }

  @override
  String get selectedOnWatch => 'Selected on watch';

  @override
  String get createCopy => 'Create Copy';

  @override
  String get refreshFromWatch => 'Refresh from Watch';

  @override
  String get enable => 'Enable';

  @override
  String get disable => 'Disable';

  @override
  String get commandSentWaitingForTheWatchResult =>
      'Command sent. Waiting for the watch result.';

  @override
  String get commandNotSentCheckTheConnection =>
      'Command not sent. Check the connection.';

  @override
  String get watchSettings => 'WATCH SETTINGS';

  @override
  String get valuesComeFromWatchMessagesNotReceivedMeansThe =>
      'Values come from watch messages. “Not received” means the watch has not reported this setting yet.';

  @override
  String get connectYourWatchToChangeSettings =>
      'Connect your watch to change settings.';

  @override
  String get stopNotConfirmed => 'Stop not confirmed';

  @override
  String get couldNotOpenFlashlightPermission =>
      'Could not open flashlight permission';

  @override
  String get phoneServiceUnavailable => 'Phone service unavailable';

  @override
  String get alertStatusIsStale => 'Alert status is stale';

  @override
  String get flashlightIsOn => 'Flashlight is on';

  @override
  String get soundAndFlashlightAreOn => 'Sound and flashlight are on';

  @override
  String get soundAlertStarted => 'Sound alert started';

  @override
  String get lastAlertDidNotStart => 'Last alert did not start';

  @override
  String get requestHadNoSoundOrFlashlight =>
      'Request had no sound or flashlight';

  @override
  String get alertStopped => 'Alert stopped';

  @override
  String get noAlertIsRunning => 'No alert is running';

  @override
  String get findPhoneFromWatch => 'Find Phone from Watch';

  @override
  String get localApkTest => 'Local APK Test';

  @override
  String get stopping => 'Stopping…';

  @override
  String get stopAlert => 'Stop Alert';

  @override
  String get cameraPermissionIsRequiredToFindYourPhoneWith =>
      'Camera permission is required to find your phone with the flashlight.';

  @override
  String get allowFlashlight => 'Allow Flashlight';

  @override
  String get incline42 => 'INCLINE 42°';

  @override
  String get north124 => 'NORTH 124°';

  @override
  String get message182M => '182 M';

  @override
  String get activity2 => 'ACTIVITY';

  @override
  String get message620800Kcal => '620 / 800 KCAL';

  @override
  String get today => 'TODAY';

  @override
  String get message1930Meeting => '19:30 MEETING';

  @override
  String get watchSync => 'Watch Sync';

  @override
  String get message72Bpm5Minago => '72 BPM • 5 min ago';

  @override
  String get theWatchHasNotRepliedYetRefreshAgain =>
      'The watch has not replied yet. Refresh again.';

  @override
  String get dataUpdated => 'Data updated';

  @override
  String get couldNotSendRequest => 'Could not send request';

  @override
  String get noWatchDataYet => 'No watch data yet';

  @override
  String telemetryStatusTime(
    String value0,
    String value1,
    String value2,
    String value3,
  ) {
    return '$value0 · $value1:$value2:$value3';
  }

  @override
  String get chargingUnknown => 'charging unknown';

  @override
  String get charging => 'charging';

  @override
  String get notCharging => 'not charging';

  @override
  String get battery2 => 'Battery: —';

  @override
  String batteryReading(String value0, String value1, String value2) {
    return '$value0: $value1% · $value2';
  }

  @override
  String get noConnectionToWatch => 'No connection to watch';

  @override
  String get waitingForWatchReply => 'Waiting for watch reply…';

  @override
  String get refreshData => 'Refresh Data';

  @override
  String get updated => 'Updated';

  @override
  String get dataIsStale => 'Data is stale';

  @override
  String get battery3 => 'Battery';

  @override
  String get lastBattery => 'Last battery';

  @override
  String get live => 'LIVE';

  @override
  String get bluetooth => 'Bluetooth';

  @override
  String get wiFi => 'Wi-Fi';

  @override
  String get digitalCrown => 'Digital Crown';

  @override
  String get appleWatch => 'Apple Watch';

  @override
  String get watch => 'Watch';

  @override
  String get ultra => 'Ultra';

  @override
  String get wayfinder => 'Wayfinder';

  @override
  String get ultraModular => 'Ultra Modular';

  @override
  String get ultraModularTrail => 'Ultra Modular Trail';

  @override
  String get nikeBounceVolt => 'Nike Bounce Volt';

  @override
  String get appleMusic => 'Apple Music';

  @override
  String get appleAccount => 'Apple Account';

  @override
  String get watchConnection => 'Watch connection';

  @override
  String get savedWatch => 'Saved watch';

  @override
  String get noPairedWatch => 'No paired watch';

  @override
  String get noPairedWatchHint =>
      'Keep your watch nearby and put it in pairing mode to begin.';

  @override
  String get bridgeUnavailable => 'Bridge is unavailable';

  @override
  String get bridgeUnavailableHint =>
      'Install the matching Bridge backend to connect your watch.';

  @override
  String get identityLoading => 'Reading saved pairing…';

  @override
  String get identityReadError =>
      'The saved pairing is unavailable. Check diagnostics before starting a new pair.';

  @override
  String get connectWatch => 'Connect';

  @override
  String get disconnectWatch => 'Disconnect';

  @override
  String get connectionConnecting => 'Connecting…';

  @override
  String get connectionStopping => 'Disconnecting…';

  @override
  String get connectionPermissions => 'Allow Bluetooth access';

  @override
  String get resumeWatchSetup => 'Continue setup';

  @override
  String get finishWatchSetup => 'Finish setup';

  @override
  String get watchStillSettingUp => 'My watch still shows setup';

  @override
  String get resumeWatchSync => 'Resume synchronization';

  @override
  String get resumeWatchSyncHint =>
      'Use this only if your watch still displays setup. If its watch face is visible, finish setup instead.';

  @override
  String get confirmWatchFace => 'The watch face is visible';

  @override
  String get confirmWatchFaceHint =>
      'Confirm only after your watch shows its watch face. The current setup connection will be stopped safely.';

  @override
  String get confirmWatchFaceQuestion => 'Does your watch show its watch face?';

  @override
  String get confirmWatchFaceDetail =>
      'This saves normal connection mode for the current activated pair.';

  @override
  String get connectionRequestAccepted =>
      'Request accepted. Waiting for the watch…';

  @override
  String get connectionRequestRejected =>
      'Request not accepted. Check the current connection and diagnostics.';

  @override
  String get connectionPermissionRequired =>
      'Allow Bluetooth access, then try again.';

  @override
  String get connectionBusy =>
      'A connection or setup operation is already running.';

  @override
  String get syncCurrentWifi => 'Send phone Wi-Fi network';

  @override
  String get wifiReceiptHint =>
      'The network is queued for delivery. Verify it in Settings → Wi-Fi on your watch.';

  @override
  String get watchDiagnostics => 'Connection diagnostics';

  @override
  String get bridgeJournal => 'Bridge journal';

  @override
  String get copyBridgeJournal => 'Copy journal';

  @override
  String get journalCopied => 'Journal copied';

  @override
  String get advancedConnectionTools => 'Advanced connection tools';

  @override
  String get stockBondAudit => 'Audit system Bluetooth bond';

  @override
  String get stockBondImport => 'Import system Bluetooth bond';

  @override
  String get stockIdentityAlignment => 'Align system Bluetooth identity';

  @override
  String get stockReconnectProbe => 'Test system reconnect';

  @override
  String get advancedToolHint =>
      'These tools require the connection to be stopped and system Bluetooth to be off.';

  @override
  String get advancedToolQuestion => 'Run this connection tool?';

  @override
  String get advancedToolDetail =>
      'The backend validates the saved pair and Bluetooth state before running.';

  @override
  String get pairingDiscovering => 'Looking for a watch…';

  @override
  String get pairingConnecting => 'Connecting to the discovered watch…';

  @override
  String get pairingSecurity => 'Establishing a secure pair…';

  @override
  String get pairingActivation => 'Activating with Apple…';

  @override
  String get pairingIds => 'Connecting watch services…';

  @override
  String get pairingRegistry => 'Reading watch configuration…';

  @override
  String get pairingConfiguring => 'Applying watch settings…';

  @override
  String get pairingActivated => 'Watch activated';

  @override
  String get pairingCheckWatch =>
      'Initial synchronization sent. Check your watch.';

  @override
  String get pairingVerifyReconnect =>
      'Watch setup observed. Connection verification pending.';

  @override
  String get pairingPaused => 'Setup connection stopped';

  @override
  String get watchActivatedHint =>
      'Activation is complete. Confirm below when your watch shows its watch face.';

  @override
  String get confirmWatchFaceActiveDetail =>
      'This will disconnect the setup session safely and save normal connection mode for this activated pair.';

  @override
  String get pairingSync => 'Synchronizing watch setup…';

  @override
  String get pairingVerified => 'Watch setup complete';

  @override
  String get pairingFailed =>
      'The setup session ended with an error. Check the journal.';

  @override
  String get pairingIdle => 'No setup session is running.';

  @override
  String get pairingStarting => 'Starting the watch session…';

  @override
  String get pairingPinHint =>
      'Enter the six-digit code displayed on your watch.';

  @override
  String get pairingCheckingCode => 'Checking the watch code…';

  @override
  String get pairingCodeVerifiedBondPending =>
      'Watch code verified. Bluetooth bonding is not available in this build yet.';

  @override
  String get macosPairingBootstrapRestricted =>
      'macOS restricts the Bluetooth channel required for watch pairing. See Diagnostics for details.';

  @override
  String get windowsPairingBootstrapRestricted =>
      'Bluetooth discovery and connection are available. Windows does not expose the channel required for Apple Watch pairing in this build.';

  @override
  String get windowsRawHciRequired =>
      'Full Watch pairing requires the bundled protocol runtime and signed UsbDk 1.0.21. Version 1.0.22 is blocked because it can crash Windows. Select a USB Bluetooth adapter; it is reserved for the Watch during the session.';

  @override
  String get sendWatchPin => 'Send code';

  @override
  String get pairingCodeOnlyHint =>
      'On this computer, pair using the six-digit code shown on your watch.';

  @override
  String get findNearbyWatch => 'Find a Watch';

  @override
  String get bluetoothLinkConnected => 'Bluetooth link connected';

  @override
  String get watchPairingUnavailable =>
      'Watch pairing services are not available on this platform yet.';

  @override
  String get activationOwnerInput => 'Apple requires owner confirmation';

  @override
  String get activationCredentialsHint =>
      'Credentials are sent to Apple\'s activation service and are not saved by Companion.';

  @override
  String get submitActivation => 'Continue activation';

  @override
  String get retryActivation => 'Retry activation';

  @override
  String get stopSetup => 'Stop setup';

  @override
  String get pairedIdentity => 'Pairing ID';

  @override
  String get hardwareIdentity => 'Hardware identifier';

  @override
  String get systemBuild => 'System build';

  @override
  String get pendingWatchSetup => 'This saved pair has not finished setup.';

  @override
  String get oneWatchBackend =>
      'The backend currently stores one pairing. A saved pair is retained when disconnected.';

  @override
  String get chooseDiscoveredWatch =>
      'Choose a watch found nearby. Only supported setup advertisements are listed.';

  @override
  String get desktopCoreUnavailable =>
      'The connection service could not start. See Diagnostics for details.';

  @override
  String get manageWatchFaces => 'Manage Watch Faces';

  @override
  String get nativeFaceChangesConfirmed => 'Changes confirmed by the watch.';

  @override
  String get nativeFaceWaiting => 'Waiting for the watch to confirm changes…';

  @override
  String get nativeFaceSaving => 'Saving changes…';

  @override
  String get nativeFaceRetry => 'Retry';

  @override
  String get nativeFaceEditPending =>
      'Changes saved on this device. Waiting for the watch…';

  @override
  String get nativeFaceSaveFailed =>
      'Changes could not be saved on this device. Keep this editor open and retry.';

  @override
  String get nativeFaceEditUncertain =>
      'Changes are saved on this device, but the watch has not confirmed them. Retry to send them again.';

  @override
  String get nativeFaceRejected =>
      'Changes were not sent. Refresh the collection and try again.';

  @override
  String get nativeFaceUnknown =>
      'The result is not confirmed. Refresh before making another change.';

  @override
  String get nativeFaceCustomization => 'Customization';

  @override
  String get nativeFaceComplications => 'Complications';

  @override
  String get nativeFaceSetActive => 'Set as Current Face';

  @override
  String get nativeFaceDelete => 'Delete Watch Face';

  @override
  String get nativeFaceDeleteQuestion => 'Delete this watch face?';

  @override
  String get nativeFaceDeleteDetail =>
      'The remaining faces will stay on the watch. The last face cannot be deleted.';

  @override
  String get nativeFaceMoveEarlier => 'Move Earlier';

  @override
  String get nativeFaceMoveLater => 'Move Later';

  @override
  String get nativeFaceConfiguration => 'Native Configuration';

  @override
  String get nativeFaceApply => 'Apply to Watch';

  @override
  String get nativeFaceValueHint =>
      'Enter a JSON value. Strings must be quoted; numbers and booleans use JSON notation.';

  @override
  String get nativeFaceInvalidValue => 'Invalid configuration value';

  @override
  String get nativeFaceConfigurationUnavailable =>
      'Update Bridge and refresh the collection to load this face’s configuration.';

  @override
  String get nativeFaceFileSaved => 'Watch face file saved';

  @override
  String get nativeFaceFileError =>
      'Could not open or save the watch face file';

  @override
  String get nativeFaceResourceExportUnavailable =>
      'This face may need photos or other resources. Export is unavailable until the complete native package can be read.';

  @override
  String get nativeFaceComplicationHint =>
      'Choose a compatible complication from the watch\'s catalog or an existing face. Saved settings and native intents are preserved.';

  @override
  String get nativeFaceComplicationCatalogPartial =>
      'Some descriptors are unavailable. Refresh the collection to update compatible choices.';

  @override
  String get nativeFaceComplicationVariantsMissing =>
      'Some complications on these faces have not supplied their available variants. You can still use their current settings.';

  @override
  String get nativeFaceNoComplication => 'None';

  @override
  String get nativeFaceUnknownComplication => 'Unknown complication';

  @override
  String get nativeFaceConflict =>
      'This face changed or the watch reconnected. Open the face again before applying edits.';

  @override
  String get nativeFaceTimeStyle => 'Time Style';

  @override
  String get nativeFaceDialStyle => 'Dial Style';

  @override
  String get nativeFaceWaypoint => 'Waypoint';

  @override
  String get nativeFacePink => 'Pink';

  @override
  String get nativeFaceNeonGreen => 'Neon Green';

  @override
  String get nativeFaceOrange => 'Orange';

  @override
  String get nativeFacePinkSand => 'Pink / Sand';

  @override
  String get nativeFaceNeonGreenCloud => 'Neon Green / Cloud';

  @override
  String get nativeFaceOrangeLightSage => 'Orange / Light Sage';

  @override
  String get nativeFaceLightBlue => 'Light Blue';

  @override
  String get nativeFaceBrightBlue => 'Bright Blue';

  @override
  String get nativeFaceTerraCotta => 'Terra Cotta';

  @override
  String get nativeFaceTopLeft => 'Top Left';

  @override
  String get nativeFaceTop => 'Top';

  @override
  String get nativeFaceBottom => 'Bottom';

  @override
  String get nativeFaceTopRight => 'Top Right';

  @override
  String get nativeFaceBottomLeft => 'Bottom Left';

  @override
  String get nativeFaceBottomRight => 'Bottom Right';

  @override
  String get nativeFaceCenter => 'Center';

  @override
  String get nativeFaceNightMode => 'Night Mode';

  @override
  String get nativeFaceColor => 'Color';

  @override
  String get nativeFaceAutomatic => 'Automatic';

  @override
  String get nativeFaceLeft => 'Left';

  @override
  String get nativeFaceRight => 'Right';

  @override
  String nativeFacePalette(String number) {
    return 'Palette $number';
  }

  @override
  String nativeFaceSeasonalPalette(String number) {
    return 'Seasonal $number';
  }

  @override
  String get nativeFaceAdvanced => 'Advanced';

  @override
  String get nativeFaceEditHint =>
      'Choose your settings, then apply them to your watch.';

  @override
  String get nativeFaceCopyHint =>
      'Create a new face from one on your watch, or import a shared .watchface file.';

  @override
  String get nativeFaceLocalLibrary => 'Local Design Library';

  @override
  String get nativeFaceUnsaved => 'Discard unsaved changes?';

  @override
  String get nativeFaceDiscard => 'Discard';

  @override
  String get nativeFaceImport => 'Import Watch Face';

  @override
  String get nativeFaceSharedPreview => 'Shared preview';

  @override
  String get nativeFaceImportDone => 'Done';

  @override
  String get nativeFaceSharedPreviewUnavailable =>
      'This file has no usable shared preview.';

  @override
  String get nativeFaceSharedPreviewHint =>
      'Preview supplied with the file. Compatibility and successful installation are confirmed by your watch.';

  @override
  String get nativeFaceDraft => 'Unsaved changes';

  @override
  String get nativeFaceDigital => 'Digital';

  @override
  String get nativeFaceAnalog => 'Analog';

  @override
  String get nativeFaceAdd => 'Add Watch Face';

  @override
  String get nativeFaceAvailable => 'Available Faces';

  @override
  String get nativeFaceAddToWatch => 'Add to Watch';

  @override
  String get nativeFaceDefaultPreview => 'Default preview';

  @override
  String get nativeFacePreviewUnavailable =>
      'Preview unavailable for these settings';

  @override
  String get nativeFaceStylePreview => 'Style preview';

  @override
  String get nativeFaceStylePreviewHint =>
      'Sample time. Live data and complications appear on your watch.';

  @override
  String get nativeFaceSearch => 'Search';

  @override
  String get nativePhotoChoose => 'Choose Photo';

  @override
  String get nativePhotoCropHint =>
      'Drag to frame your photo. Pinch or use the slider to zoom.';

  @override
  String nativeIntentSettings(String slot) {
    return 'Settings for $slot';
  }

  @override
  String nativeIntentParameterSeconds(String name) {
    return '$name (seconds)';
  }

  @override
  String nativeIntentDurationValue(String name, String seconds) {
    return '$name: $seconds s';
  }

  @override
  String get nativeIntentParameterInvalid =>
      'Enter a finite duration within its supported range.';

  @override
  String get nativeIntentLocalDraft =>
      'These settings are saved in your draft. Apply the face to send them to your watch.';

  @override
  String get nativePhotoZoom => 'Zoom';

  @override
  String get nativePhotoAspect => 'Frame Shape';

  @override
  String get nativePhotoKeepCrop => 'Keep Crop';

  @override
  String nativePhotoSelected(int count) {
    String _temp0 = intl.Intl.pluralLogic(
      count,
      locale: localeName,
      other: '$count photos selected',
      one: '1 photo selected',
    );
    return '$_temp0';
  }

  @override
  String get nativePhotoTimeAlignment => 'Time Alignment';

  @override
  String get nativePhotoLeading => 'Leading';

  @override
  String get nativePhotoTrailing => 'Trailing';

  @override
  String get nativePhotoTimeSize => 'Time Size';

  @override
  String get nativePhotoSmall => 'Small';

  @override
  String get nativePhotoMedium => 'Medium';

  @override
  String get nativePhotoLarge => 'Large';

  @override
  String get nativePhotoXLarge => 'XL';

  @override
  String get nativePhotoRemove => 'Remove Photo';

  @override
  String get nativeFaceShade => 'Shade';

  @override
  String get nativeFaceAddColors => 'Add Colors';

  @override
  String get nativeFaceColorsDone => 'Done';

  @override
  String get nativeFaceColorsSaveError => 'Could not save colors. Try again.';

  @override
  String get nativeFaceColorsPending =>
      'Waiting for color settings from your Apple Watch.';

  @override
  String get nativeFaceColorsAwaiting => 'Sending colors to your Apple Watch.';

  @override
  String get nativeFaceColorsUncertain =>
      'Your Apple Watch reported different colors.';

  @override
  String get nativeFaceColorsSent => 'Colors sent to your Apple Watch.';

  @override
  String get nativeFaceColorsDeliveryUncertain =>
      'Color delivery could not be confirmed.';

  @override
  String get nativeFaceColorsRetry => 'Retry Color Sync';

  @override
  String get nativeFaceMonogram => 'Monogram';

  @override
  String get nativeMonogramDone => 'Done';

  @override
  String get nativeMonogramInvalid => 'This text cannot be used as a monogram.';

  @override
  String get nativeMonogramUnavailable =>
      'Connect your Apple Watch to edit its monogram.';

  @override
  String get nativeMonogramSaveError =>
      'Could not save the monogram. Try again.';

  @override
  String get nativeMonogramAwaiting =>
      'Sending the monogram to your Apple Watch.';

  @override
  String get nativeMonogramDelivered =>
      'Monogram delivered. Waiting for confirmation from your Apple Watch.';

  @override
  String get nativeMonogramUncertain => 'Monogram sync could not be confirmed.';

  @override
  String get nativeMonogramConfirmed =>
      'Monogram confirmed by your Apple Watch.';

  @override
  String get nativeFaceSeeAllWatchFaces => 'See All Watch Faces';

  @override
  String get nativeFaceAllWatchFaces => 'All Watch Faces';

  @override
  String get nativeFaceLibraryEdit => 'Edit';

  @override
  String get nativeFaceLibraryDone => 'Done';

  @override
  String nativeFaceLibraryReorder(String face) {
    return 'Reorder $face';
  }

  @override
  String get notificationForwarding => 'Forward Phone Notifications';

  @override
  String get notificationForwardingDescription =>
      'Forward notifications from Android apps to your Apple Watch. Existing notifications are restored silently after reconnecting.';

  @override
  String get notificationBridgeUnavailable =>
      'Connect to an updated Android Bridge to configure forwarding.';

  @override
  String get notificationAccessRequired =>
      'Allow notification access on your phone.';

  @override
  String get notificationForwardingPaused =>
      'Notification forwarding is paused.';

  @override
  String get notificationListenerWaiting =>
      'Waiting for Android notification access to connect.';

  @override
  String get notificationWatchWaiting =>
      'Waiting for your Apple Watch to connect.';

  @override
  String get notificationForwardingReady =>
      'Ready to forward phone notifications.';

  @override
  String get notificationAllowAccess => 'Allow Notification Access';

  @override
  String get notificationManageAccess => 'Manage Notification Access';

  @override
  String get notificationAccessDescription =>
      'Enable Apple Watch Notification Mirror in Android settings.';

  @override
  String get notificationAccessFailed =>
      'Could not open notification access settings.';

  @override
  String get notificationSettingsFailed =>
      'Could not save notification settings. Try again.';

  @override
  String get notificationAppDiscovery =>
      'Installed Android apps appear here immediately, with recently notified apps highlighted. Tap any app to customize alerts, grouping, or sound.';

  @override
  String get notificationNoApps => 'No apps observed yet';

  @override
  String notificationPending(int count) {
    return '$count notifications or removals are waiting for delivery.';
  }

  @override
  String get notificationTestDescription =>
      'Send a test alert when forwarding is ready.';

  @override
  String get notificationTestBody =>
      'This is a test notification from Watch Companion.';

  @override
  String get notificationQueued => 'Notification Queued';

  @override
  String get notificationQueuedDetails =>
      'The test alert is queued for your Apple Watch. Check the watch to confirm it appears.';

  @override
  String get notificationTestFailed => 'Notification Not Queued';

  @override
  String get notificationTestFailedDetails =>
      'Could not queue the test alert. Check your watch connection and try again.';

  @override
  String get notificationOnlyWhenLocked => 'Only When Phone Is Locked';

  @override
  String get notificationOnlyWhenLockedDescription =>
      'Suppress Watch notification alerts while your phone screen is unlocked and active.';

  @override
  String get notificationSearchApps => 'Search apps';

  @override
  String get notificationFilterAll => 'All';

  @override
  String get notificationFilterActive => 'Active';

  @override
  String get notificationRetryPending => 'Retry Pending Delivery';

  @override
  String get notificationTestAcknowledged =>
      'The Apple Watch acknowledged receipt over IDS. Check the watch screen to confirm it appeared.';

  @override
  String get notificationTestDeliveryFailed =>
      'The test alert did not reach the Apple Watch in time. Check the watch connection and try again.';

  @override
  String get updateUnavailable =>
      'Software updates are unavailable on this connection.';

  @override
  String get updateConnect => 'Connect your Apple Watch to check for updates.';

  @override
  String get updateUnknown => 'Waiting for the watch\'s update status.';

  @override
  String get updateIdle =>
      'No update is currently selected. Check for updates to query Apple\'s catalog.';

  @override
  String get updateAvailable => 'Update available';

  @override
  String get updatePreparing => 'Downloading and preparing on your Apple Watch';

  @override
  String get updateWaitingPreparation => 'Waiting for preparation conditions';

  @override
  String get updatePrepared => 'Ready to install';

  @override
  String get updateWaitingInstallation => 'Waiting for installation conditions';

  @override
  String get updateInstalling => 'Installing on your Apple Watch';

  @override
  String get updateRestart =>
      'Waiting for the watch to restart and confirm the new build';

  @override
  String get updateComplete => 'The watch has confirmed the installed build.';

  @override
  String get updateFailed =>
      'The watch reported an update error. Refresh its status before continuing.';

  @override
  String get updateStalled => 'The watch reports that progress has stalled.';

  @override
  String updateStageProgress(String percent) {
    return '$percent% of the current stage';
  }

  @override
  String get updateRequirements =>
      'Keep your watch on its charger with at least 50% battery and connected to Wi-Fi. Keep the companion nearby. Downloading, verification and installation are performed by the watch.';

  @override
  String get updateTerms =>
      'Review and accept the update agreement in Settings → General → Software Update on your watch, then refresh here.';

  @override
  String get updateDownload => 'Download and Prepare';

  @override
  String get updateInstall => 'Install Update';

  @override
  String get updateRefresh => 'Refresh Status';

  @override
  String updateConfirm(String version, String build) {
    return 'Install watchOS $version ($build)? The watch will restart. Keep it on the charger until installation finishes.';
  }

  @override
  String get updateQueued =>
      'Request queued. Waiting for confirmation from the watch.';

  @override
  String get updateNotQueued =>
      'The request could not be queued. Refresh the watch\'s status and try again.';

  @override
  String get updateUnconfirmed =>
      'Delivery is unconfirmed. Refresh status before issuing another command.';

  @override
  String get updateInstallUnconfirmed =>
      'An installation request was already submitted. Refresh status or finish installation on the watch. The request will not be resent automatically.';

  @override
  String updateDownloadSize(String size) {
    return 'Download: $size';
  }

  @override
  String updateRequiredSpace(String size) {
    return 'Required free space: $size';
  }

  @override
  String get opticalCameraPermissionDenied =>
      'Camera permission is required to scan the Apple Watch.';

  @override
  String get opticalNoCamera => 'No camera is available on this device.';

  @override
  String get filterJournal => 'Filter journal';

  @override
  String get jumpToBottom => 'Bottom';

  @override
  String get copiedToClipboard => 'Copied';

  @override
  String get noMatchingJournalLines => 'No matching log lines';

  @override
  String get watchConnectionSubtitle =>
      'Pair, reconnect, and check bridge link status';

  @override
  String get includeLegacyWatches => 'Include Legacy Watches (watchOS 1–11)';

  @override
  String get includeLegacyWatchesSubtitle =>
      'Experimental support for older Apple Watch models (Strategies 1–3).';

  @override
  String legacyStrategyBadge(String strategy) {
    return 'Legacy $strategy';
  }

  @override
  String get nativeFaceBuiltInSlot => 'Built-in';

  @override
  String get nativeFaceBuiltInSlotHint => 'Set on Apple Watch';

  @override
  String get sleepStages => 'SLEEP STAGES';

  @override
  String get sleepAsleep => 'Time Asleep';

  @override
  String get sleepAwake => 'Awake';

  @override
  String get sleepCore => 'Core';

  @override
  String get sleepDeep => 'Deep';

  @override
  String get sleepRem => 'REM';

  @override
  String get sleepUnspecified => 'Asleep (Unspecified)';

  @override
  String get sleepInBed => 'In Bed';

  @override
  String sleepCoverageGapNote(int minutes) {
    return '$minutes min uncovered in session window';
  }

  @override
  String sleepOverlapNote(int minutes) {
    return '$minutes min overlapping stage rows resolved';
  }

  @override
  String get healthSyncNow => 'Sync Now';

  @override
  String get healthSyncQueued => 'Health sync requested from Apple Watch.';

  @override
  String get healthSyncUnavailable =>
      'Connect your Apple Watch to sync fresh Health data.';

  @override
  String get healthExport => 'Export';

  @override
  String get healthExportTitle => 'Export Health Data';

  @override
  String get healthExportJson => 'Export JSON';

  @override
  String get healthExportCsv => 'Export CSV';

  @override
  String get healthExportSaved => 'Health data saved.';

  @override
  String get healthExportFailed => 'Could not save health export.';

  @override
  String get healthCached => 'CACHED';

  @override
  String get healthToday => 'Today';

  @override
  String get healthSevenDays => '7 Days';

  @override
  String get healthActivitySection => 'ACTIVITY';

  @override
  String get healthVitalsSection => 'VITALS';

  @override
  String get healthWorkoutsSection => 'RECENT WORKOUTS';

  @override
  String get healthRestingHr => 'Resting HR';

  @override
  String get healthWalkingHr => 'Walking HR Avg';

  @override
  String get healthHrRecovery => 'HR Recovery';

  @override
  String get healthHrv => 'HRV (SDNN)';

  @override
  String get healthRespiratoryRate => 'Respiratory Rate';

  @override
  String get healthWristTemp => 'Wrist Temp';

  @override
  String get healthBodyTemp => 'Body Temp';

  @override
  String get healthVo2Max => 'Cardio Fitness';

  @override
  String get healthBloodPressure => 'Blood Pressure';

  @override
  String get healthBreathingDisturbances => 'Breathing Dist.';

  @override
  String get healthAudioExposure => 'Env. Sound';

  @override
  String get healthHeadphoneAudio => 'Headphone Audio';

  @override
  String get healthBodyMass => 'Weight';

  @override
  String get healthBodyFat => 'Body Fat';

  @override
  String get healthFlights => 'Flights';

  @override
  String get healthDistance => 'Distance';

  @override
  String get healthBasalEnergy => 'Resting Energy';

  @override
  String get healthDaylight => 'Daylight';

  @override
  String get healthMindful => 'Mindful';

  @override
  String get healthWater => 'Water';

  @override
  String get healthStandHoursStrip => 'Stand Hours (24h)';

  @override
  String healthTodayRange(String min, String max, String avg) {
    return 'Today: $min–$max · Avg $avg';
  }

  @override
  String get healthAlertsSevenDays => 'Health alerts (7d)';

  @override
  String healthAvgMaxHr(String avg, String max) {
    return 'Avg $avg · Max $max bpm';
  }

  @override
  String healthLastUpdated(String time, int samples) {
    return 'Updated $time · $samples samples';
  }

  @override
  String get healthGoalUnobserved => 'Goal not reported';

  @override
  String get healthThirtyDays => '30 Days';

  @override
  String get healthRingsPaused => 'Paused';

  @override
  String get healthEcgSection => 'ECG RECORDINGS';

  @override
  String healthEcgLeadLabel(String hz) {
    return 'Lead I · $hz Hz';
  }

  @override
  String get healthPerformanceSection => 'ULTRA & PERFORMANCE';

  @override
  String get healthRunningPower => 'Running Power';

  @override
  String get healthRunningSpeed => 'Running Speed';

  @override
  String get healthStrideLength => 'Stride Length';

  @override
  String get healthVerticalOscillation => 'Vertical Osc.';

  @override
  String get healthGroundContact => 'Ground Contact';

  @override
  String get healthCyclingPower => 'Cycling Power';

  @override
  String get healthCyclingSpeed => 'Cycling Speed';

  @override
  String get healthCyclingCadence => 'Cadence';

  @override
  String get healthCyclingFtp => 'Cycling FTP';

  @override
  String get healthUnderwaterDepth => 'Underwater Depth';

  @override
  String get healthWaterTemp => 'Water Temp';

  @override
  String get healthWalkingSpeed => 'Walking Speed';

  @override
  String get healthStepLength => 'Step Length';

  @override
  String get healthWalkingSteadiness => 'Steadiness';

  @override
  String get healthWalkingAsymmetry => 'Asymmetry';

  @override
  String get healthDoubleSupport => 'Double Support';

  @override
  String get healthSixMinWalk => '6-Min Walk';

  @override
  String get healthAfibBurden => 'AFib Burden';

  @override
  String get healthWorkoutEffort => 'Workout Effort';

  @override
  String get healthExportGpx => 'Export GPX';

  @override
  String healthRoutePoints(int count) {
    return '$count GPS pts';
  }

  @override
  String healthElevationGain(String meters) {
    return '↑ $meters m';
  }

  @override
  String get healthHeight => 'Height';

  @override
  String get healthBmi => 'BMI';

  @override
  String get healthLeanBodyMass => 'Lean Body Mass';

  @override
  String get healthMoveTime => 'Move Time';

  @override
  String get healthCyclingDistance => 'Cycling';

  @override
  String get healthSwimmingDistance => 'Swimming';

  @override
  String healthAlertHighHr(int count) {
    return 'High HR ×$count';
  }

  @override
  String healthAlertLowHr(int count) {
    return 'Low HR ×$count';
  }

  @override
  String healthAlertIrregularRhythm(int count) {
    return 'Irregular Rhythm ×$count';
  }

  @override
  String healthAlertSleepApnea(int count) {
    return 'Sleep Apnea ×$count';
  }

  @override
  String get noMatchingApps => 'No matching apps';

  @override
  String get noMatchingWatchFaces => 'No matching watch faces';

  @override
  String get noMatchingItems => 'No matching options';

  @override
  String get forgetSavedWatch => 'Remove Saved Watch';

  @override
  String get forgetSavedWatchDetail =>
      'Removes the saved watch pairing and keys from this device so you can pair again. If the watch still shows paired, erase or unpair it on the watch too.';

  @override
  String get forgetSavedWatchAction => 'Remove Watch';

  @override
  String get customFaceStudioTitle => 'Custom Face Studio';

  @override
  String get customFaceStudioSubtitle =>
      '3D depth layers, dials, photos & live kaleidoscope';

  @override
  String get customFaceStudioNew => 'Create Custom Face';

  @override
  String get customFaceEnginePhotos3d => '3D Depth Face';

  @override
  String get customFaceEngineKaleidoscope => 'Live Kaleidoscope';

  @override
  String get customFaceTabPresets => 'Presets';

  @override
  String get customFaceTabBackdrop => 'Backdrop';

  @override
  String get customFaceTabLayers => 'Dial & 3D';

  @override
  String get customFaceTabClock => 'Clock';

  @override
  String get customFaceTabMotion => 'Motion';

  @override
  String get customFaceTabComplications => 'Widgets';

  @override
  String get customFaceDepthOverClock => '3D In Front of Clock';

  @override
  String get customFaceDepthBadge => '3D Depth Active';

  @override
  String get customFaceSavedDrafts => 'My Custom Designs';

  @override
  String get customFaceSaveDraft => 'Save Draft';

  @override
  String get customFaceDraftSaved => 'Saved to My Custom Designs';

  @override
  String get customFaceExportPackage => 'Export .watchface';

  @override
  String get customFaceExported => 'Exported .watchface package';

  @override
  String get customFaceAddToWatch => 'Add to Apple Watch';

  @override
  String get customFaceConnectToInstall =>
      'Connect Watch to install (you can still save & export)';

  @override
  String get customFacePickPhoto => 'Choose Photo';

  @override
  String get customFaceAddText => 'Add Text';

  @override
  String get customFaceAddEmblem => 'Add Emblem';

  @override
  String get customFaceDragHint => 'Drag on Watch screen to position layer';

  @override
  String get customFaceCrownPreview => 'Digital Crown Rotation';

  @override
  String get customFaceUndo => 'Undo';

  @override
  String get customFaceRedo => 'Redo';

  @override
  String get customFaceSurpriseMe => 'Surprise Me';

  @override
  String get customFaceRemixImport => 'Remix .watchface';

  @override
  String get customFaceAutoTheme => 'Auto-Theme from Photo';

  @override
  String get customFaceDepthBrush => '3D Depth Brush';

  @override
  String get customFaceBrushErase => 'Eraser';

  @override
  String get customFaceBrushClear => 'Clear Mask';

  @override
  String get customFaceBrushHint =>
      'Paint directly over your photo to lift the subject in front of the clock';

  @override
  String get customFaceAddSticker => 'Add PNG';

  @override
  String get customFaceMotionLive => 'Live Motion (Wrist Raise)';

  @override
  String get customFaceMotionImportVideo => 'Import Video';

  @override
  String get customFaceMotionGenerate => 'Animate Canvas';

  @override
  String get customFaceMotionActive => 'Live Motion Active';

  @override
  String get customFaceAllWatchColors => 'All 186 watchOS Colors';

  @override
  String get customFaceStyleColor => 'Filter Color';

  @override
  String get customFaceNumerals => 'Numerals Script';

  @override
  String get customFaceAotBrightness => 'Always-On Brightness';

  @override
  String get customFaceComplicationPods => 'Widget Frame Pods';

  @override
  String get customFaceSlides => 'Album Slides';

  @override
  String get customFaceAddSlide => 'Add Slide';

  @override
  String get customFaceLayerStack => 'Layer Stack';

  @override
  String get wifiCredentialsTitle => 'Wi-Fi for Watch';

  @override
  String get wifiCredentialsHint =>
      'Enter your WPA2 or WPA3 Wi-Fi name and password. Bridge stores them encrypted in Android Keystore and sends them to your watch during setup and sync.';

  @override
  String get wifiSsidPlaceholder => 'Wi-Fi name (SSID)';

  @override
  String get wifiPasswordPlaceholder => 'Password (8–63 characters)';

  @override
  String get wifiSendToWatch => 'Save & Send to Watch';

  @override
  String get wifiSaveForSetup => 'Save Wi-Fi';

  @override
  String get wifiSendExisting => 'Send saved / phone Wi-Fi';

  @override
  String get wifiClearSaved => 'Clear saved Wi-Fi';

  @override
  String wifiSavedSubtitle(String ssid) {
    return 'Saved: $ssid';
  }

  @override
  String get wifiSavedHint =>
      'Wi-Fi saved encrypted in Bridge. It will be sent automatically during watch setup or when you connect.';

  @override
  String get wifiClearedHint =>
      'Saved Wi-Fi credentials were removed from Bridge.';

  @override
  String get wifiInvalidPasswordHint =>
      'Enter a network name (1–32 bytes) and an ASCII password (8–63 characters).';

  @override
  String get searchSettings => 'Search Settings';

  @override
  String get searchSettingsNoMatches => 'No matching settings';

  @override
  String get healthTab => 'Health';

  @override
  String get fitnessMode => 'Fitness';

  @override
  String get healthMode => 'Health';

  @override
  String get healthCategories => 'Health Categories';

  @override
  String get pinnedSection => 'Pinned';

  @override
  String get trendsSection => 'Trends';

  @override
  String get sleepScoreLabel => 'Sleep Efficiency (est.)';

  @override
  String get stepCountLabel => 'Step Count';

  @override
  String get stepDistanceLabel => 'Step Distance';

  @override
  String get newFacesHeroTitle => 'New Watch Faces';

  @override
  String get newFacesHeroSubtitle => 'The latest Apple Watch faces.';

  @override
  String get watchInfoTitle => 'About Watch';

  @override
  String get addWatchAction => 'Add Watch';

  @override
  String get currentFaceBadge => 'Current Watch Face';

  @override
  String get faceColorsTitle => 'Face Colors';

  @override
  String get heartCategory => 'Heart';

  @override
  String get sleepCategory => 'Sleep';

  @override
  String get vitalsCategory => 'Vitals';

  @override
  String get workoutsCategory => 'Workouts';

  @override
  String get ultraCategory => 'Ultra & Performance';

  @override
  String get activityDetailTitle => 'Activity Rings';

  @override
  String get viewAllFaces => 'See All';

  @override
  String get healthSharingSettings => 'Health sharing';

  @override
  String get healthSharingUnavailable => 'The request could not be completed.';

  @override
  String get healthConnectTitle => 'Share to Health Connect';

  @override
  String get healthConnectDescription =>
      'Share permitted Watch data with Health Connect. Use Android Settings to manage access or delete shared records.';

  @override
  String get healthConnectPermissions => 'Manage permissions';

  @override
  String get healthConnectPermissionRequired => 'Permission required';

  @override
  String get healthConnectSharing => 'Sharing records…';

  @override
  String get healthConnectRetry => 'Sharing needs a retry';

  @override
  String get healthConnectRetryAction => 'Retry sharing';

  @override
  String get healthConnectUpToDate => 'Up to date';

  @override
  String get healthHistoryBackfill => 'Fetch Watch history';

  @override
  String get healthHistoryDescription =>
      'Request older records your Watch still has. Sync resumes when the Watch reconnects.';

  @override
  String get healthHistoryPending => 'History sync queued';

  @override
  String get healthHistoryComplete => 'History sync complete';

  @override
  String get phoneServices => 'Phone Services';

  @override
  String get phoneCalls => 'Calls';

  @override
  String get phoneContacts => 'Contacts';

  @override
  String get phoneCallHistory => 'Call History';

  @override
  String get phoneSmsSync => 'Sync SMS';

  @override
  String get phoneSmsSend => 'Send SMS from Watch';

  @override
  String get phoneCallReady => 'Android call access is enabled';

  @override
  String get phoneCallAccess =>
      'Mobile calls need the Bridge wearable call service enabled on Android.';

  @override
  String get phoneCallPermission => 'Allow outgoing calls';

  @override
  String get phoneCallNotificationAccess => 'Allow call notification access';

  @override
  String get phoneGrantPermission => 'Grant Android access';

  @override
  String get phoneSyncNow => 'Sync now';

  @override
  String get phoneSmsNumber => 'Receiving SIM number';

  @override
  String get phoneSaveNumber => 'Save receiving number';

  @override
  String get phoneSmsNumberNeeded =>
      'Enter the phone number for the receiving SIM.';

  @override
  String get phoneSmsSimNeeded => 'Choose an SMS SIM in Android settings.';

  @override
  String get phoneSyncRunning => 'Syncing…';

  @override
  String get phoneSyncNeedsWatch => 'Connect your Apple Watch to sync.';

  @override
  String get phoneSyncConfirmed => 'Up to date';

  @override
  String get phoneSyncTransferred => 'Delivery acknowledged by Watch';

  @override
  String get phoneSyncRetry => 'Sync incomplete. Try again.';

  @override
  String get phoneSettingsUnavailable =>
      'Phone settings unavailable. Try again.';

  @override
  String get androidWatchUnlock => 'Unlock phone with Apple Watch';

  @override
  String get androidWatchUnlockDetails =>
      'Wear your unlocked, passcode-protected Watch nearby. After a failed fingerprint, Android can ask the Watch for a fresh proof. Bluetooth signal strength cannot measure distance or prevent relays.';

  @override
  String get openUnlockSettings => 'Open unlock settings';

  @override
  String get clockSyncTitle => 'Clock Sync';

  @override
  String get clockAlarms => 'Alarms';

  @override
  String get clockTimers => 'Timers';

  @override
  String get clockCities => 'World Clock';

  @override
  String get clockShareWithAndroid => 'Share with Android Clock';

  @override
  String get clockSendCities => 'Send Android cities to Watch';

  @override
  String get clockSendNow => 'Send Cities Now';

  @override
  String get clockBridgeUnavailable => 'Bridge is unavailable.';

  @override
  String get clockAppUnavailable => 'Phone sharing requires AOSP Clock.';

  @override
  String get clockRootRequired =>
      'Phone sharing requires a rooted Bridge connection.';

  @override
  String get clockAlarmAppUnsupported =>
      'This AOSP Clock build does not support alarm sharing.';

  @override
  String get clockWatchUnavailable => 'Waiting for Apple Watch.';

  @override
  String get clockSyncing => 'Syncing…';

  @override
  String get clockConfirming => 'Waiting for Clock to confirm the change.';

  @override
  String get clockRequestFailed => 'Clock sync needs a retry.';

  @override
  String get clockShortPaused => 'Resume the short paused timer to share it.';

  @override
  String get clockNoCities =>
      'Add a city in Android Clock to send it to Watch.';

  @override
  String get clockSynced => 'Synced';

  @override
  String clockCitiesSent(int count) {
    String _temp0 = intl.Intl.pluralLogic(
      count,
      locale: localeName,
      other: '$count cities sent',
      one: '1 city sent',
    );
    return '$_temp0';
  }

  @override
  String get clockNewTimer => 'New Watch Timer';

  @override
  String get clockTimerLabel => 'Label (optional)';

  @override
  String get clockPause => 'Pause';

  @override
  String get clockResume => 'Resume';

  @override
  String get clockStop => 'Stop';

  @override
  String get clockStart => 'Start';

  @override
  String get clockOn => 'On';

  @override
  String get clockOff => 'Off';

  @override
  String get healthExportAppleXml => 'Export Apple Health XML';

  @override
  String get healthBloodGlucose => 'Blood Glucose';

  @override
  String get healthBasalBodyTemp => 'Basal Body Temp';

  @override
  String get healthSoundReduction => 'Sound Reduction';

  @override
  String get healthWaistCircumference => 'Waist';

  @override
  String get healthStairAscent => 'Stair Ascent';

  @override
  String get healthStairDescent => 'Stair Descent';

  @override
  String get healthRowingSpeed => 'Rowing Speed';

  @override
  String get healthSkiingSpeed => 'XC Skiing Speed';

  @override
  String get healthPaddleSpeed => 'Paddle Speed';

  @override
  String get healthPhysicalEffort => 'Physical Effort';

  @override
  String get healthSwimStrokes => 'Swim Strokes';

  @override
  String get healthPushCount => 'Pushes';

  @override
  String get healthWheelchairDistance => 'Wheelchair';

  @override
  String get healthSnowSportsDistance => 'Snow Sports';

  @override
  String get healthPaddleDistance => 'Paddle Sports';

  @override
  String get healthRowingDistance => 'Rowing';

  @override
  String get healthXcSkiingDistance => 'XC Skiing';

  @override
  String get healthSkatingDistance => 'Skating';

  @override
  String get healthDietaryEnergy => 'Dietary Energy';

  @override
  String get healthDietaryCaffeine => 'Caffeine';

  @override
  String get healthAlertsRecent => 'Health alerts';

  @override
  String healthAlertHypertension(int count) {
    return 'Hypertension (30d) ×$count';
  }

  @override
  String healthAlertLowCardioFitness(int count) {
    return 'Low Cardio Fitness (30d) ×$count';
  }

  @override
  String healthAlertAudioExposure(int count) {
    return 'Loud Environment (7d) ×$count';
  }

  @override
  String healthAlertHeadphoneAudio(int count) {
    return 'Loud Headphones (7d) ×$count';
  }

  @override
  String healthAlertWalkingSteadiness(int count) {
    return 'Walking Steadiness (30d) ×$count';
  }

  @override
  String get healthSleepSevenDayTrend => '7-Night Sleep Trend';

  @override
  String get healthVitalsSevenDayTrend => '7-Day Vitals Trend';

  @override
  String get bodyMeasurementsCategory => 'Body Measurements';

  @override
  String get mobilityCategory => 'Mobility';

  @override
  String get hearingCategory => 'Hearing';

  @override
  String get cycleSymptomsCategory => 'Cycle & Symptoms';

  @override
  String get mindfulnessHygieneCategory => 'Mindfulness & Hygiene';

  @override
  String get healthWellnessSection => 'WELLNESS & HYGIENE';

  @override
  String get healthHandwashing => 'Handwashing';

  @override
  String get healthToothbrushing => 'Toothbrushing';

  @override
  String get healthMenstrualFlow => 'Menstrual Flow';

  @override
  String get healthIntermenstrualBleeding => 'Spotting (30d)';

  @override
  String get healthOvulationTest => 'Ovulation Test';

  @override
  String get healthCervicalMucus => 'Cervical Mucus';

  @override
  String get healthRecentSymptoms => 'Recent Symptoms (7d)';

  @override
  String get healthNoObservedCategories =>
      'Observed health categories will appear here once synced from your Apple Watch.';

  @override
  String healthWorkoutStrokes(int count) {
    return '$count strokes';
  }

  @override
  String healthWorkoutFlights(int count) {
    return '$count flights';
  }

  @override
  String get notificationWatchSettingsSection => 'Watch Settings';

  @override
  String get notificationWatchSettingsFooter =>
      'Synced natively with your Apple Watch.';

  @override
  String get notificationIndicatorDescription =>
      'Show a red dot at the top of the watch face for unread notifications.';

  @override
  String get notificationShowSummaryWhenLocked => 'Show Summary When Locked';

  @override
  String get notificationShowSummaryWhenLockedDescription =>
      'Show brief notification summaries while your Apple Watch is locked.';

  @override
  String get notificationTapToShowFull => 'Tap to Show Full Notification';

  @override
  String get notificationTapToShowFullDescription =>
      'Hide notification details until you tap the alert on your watch.';

  @override
  String get notificationCoverToMuteDescription =>
      'Rest your palm on the watch display to silence alerts.';

  @override
  String get notificationForwardingSection => 'Phone Forwarding';

  @override
  String get notificationWhenPhoneUnlocked => 'When Phone Is Unlocked';

  @override
  String get notificationScreenOnAlways => 'Always';

  @override
  String get notificationScreenOnQuietly => 'Quietly';

  @override
  String get notificationScreenOnSkip => 'Skip';

  @override
  String get notificationScreenOnAlwaysDescription =>
      'Alert on your watch even while you are using your phone.';

  @override
  String get notificationScreenOnQuietlyDescription =>
      'Deliver silently to Notification Center on your watch while using your phone.';

  @override
  String get notificationScreenOnSkipDescription =>
      'Do not forward new alerts while your phone screen is unlocked.';

  @override
  String get notificationMirrorDnd => 'Mirror Android Do Not Disturb';

  @override
  String get notificationMirrorDndDescription =>
      'Suppress Watch alerts while Do Not Disturb is active on your phone.';

  @override
  String get notificationFilterQuietOff => 'Quiet & Off';

  @override
  String get notificationEnableAll => 'Enable All';

  @override
  String get notificationDisableAll => 'Disable All';

  @override
  String notificationSummaryCounts(int blocked, int quiet) {
    return '$blocked off · $quiet quiet';
  }

  @override
  String get notificationAppStatusOff => 'Off';

  @override
  String get notificationAppStatusQuiet => 'Deliver Quietly';

  @override
  String get notificationAppStatusRecent => 'Recent';

  @override
  String get notificationAppAlertDelivery => 'Alert Delivery';

  @override
  String get notificationAppAllowNotifications => 'Allow Notifications';

  @override
  String get notificationAppDeliverQuietly => 'Deliver Quietly';

  @override
  String get notificationAppNotificationsOff => 'Notifications Off';

  @override
  String get notificationGroupingSection => 'Notification Grouping';

  @override
  String get notificationGroupingAuto => 'Automatically';

  @override
  String get notificationGroupingByApp => 'By App';

  @override
  String get notificationGroupingOff => 'Off';

  @override
  String get notificationSoundSection => 'Sound';

  @override
  String get notificationSoundOff => 'Sound Off';

  @override
  String get notificationTestSection => 'Test & Diagnostics';

  @override
  String get notificationCustomizeTest => 'Customize Test Message';

  @override
  String get notificationTestTitlePlaceholder => 'Title (optional)';

  @override
  String get notificationTestMessagePlaceholder => 'Message (optional)';

  @override
  String get notificationTestDeliveredTitle => 'Delivered to Apple Watch';

  @override
  String get notificationTestWaiting => 'Waiting for Apple Watch confirmation…';

  @override
  String get notificationTestTimedOutTitle => 'No Confirmation Received';

  @override
  String get notificationTestTimedOutDetails =>
      'The alert was queued, but your Apple Watch did not acknowledge it within 15 seconds.';

  @override
  String get notificationDeliveryDiagnostics => 'Recent Delivery Diagnostics';

  @override
  String get notificationDiagnosticsEmpty =>
      'No recent delivery events recorded yet.';

  @override
  String get notificationDiagnosticsPrivacyNote =>
      'Only package IDs, timestamps, and status codes are recorded — never notification text.';

  @override
  String get notificationLastWatchAlertPlayed => 'Last Watch alert: Played';

  @override
  String get notificationLastWatchAlertSuppressed =>
      'Last Watch alert: Delivered quietly';

  @override
  String get notificationLastWatchAlertNone =>
      'No Watch alert telemetry recorded yet';

  @override
  String get notificationDiagQueued => 'Queued';

  @override
  String get notificationDiagAppAck => 'Watch Acknowledged';

  @override
  String get notificationDiagLightsPlayed => 'Watch Alerted';

  @override
  String get notificationDiagLightsSuppressed => 'Delivered Quietly';

  @override
  String get notificationDiagFailed => 'Delivery Failed';

  @override
  String get notificationDiagExpired => 'Delivery Expired';

  @override
  String get notificationDiagRejected => 'Rejected';

  @override
  String get notificationDiagDismissed => 'Dismissed on Watch';

  @override
  String get notificationDiagReplied => 'Replied from Watch';

  @override
  String get notificationDiagAction => 'Action from Watch';

  @override
  String get notificationDiagSnoozed => 'Snoozed on Watch';

  @override
  String get notificationDiagImageAttached => 'Image Included';

  @override
  String get notificationDiagImageDropped => 'Image Not Included';

  @override
  String get companionServicesSection => 'Media & Services';

  @override
  String get companionServicesFooter =>
      'Control media playback and live companion feeds mirrored to your Apple Watch.';

  @override
  String get watchSettingStoredOfflineNotice =>
      'Saved on this device. Changes will sync when your Apple Watch connects.';

  @override
  String get watchSettingUnpairedNotice =>
      'Pair an Apple Watch to view and change Watch settings.';

  @override
  String get watchSettingCommandRejected =>
      'This setting change was rejected. Try again when your Apple Watch is ready.';

  @override
  String get watchSettingCommandFailed =>
      'Could not send setting to Apple Watch. Check the connection and try again.';

  @override
  String get watchSettingDismiss => 'Dismiss';

  @override
  String get displayBrightnessTitle => 'Display & Brightness';

  @override
  String get displayBrightnessHeader => 'Brightness';

  @override
  String get displayBrightnessLow => 'Low';

  @override
  String get displayBrightnessMedium => 'Medium';

  @override
  String get displayBrightnessHigh => 'High';

  @override
  String get displayAlwaysOnHideComplications => 'Hide Sensitive Complications';

  @override
  String get displayAlwaysOnFooter =>
      'Always-On keeps the watch face visible when your wrist is down. Hide sensitive complications to obscure personal data while dimmed.';

  @override
  String get displayTextSize => 'Text Size';

  @override
  String get displayTextSizePreview =>
      'Apps that support Dynamic Type will adjust to your preferred reading size.';

  @override
  String get displayWakeSection => 'Wake';

  @override
  String get displayWakeOnCrownUp => 'Wake on Crown Up';

  @override
  String get displayWakeDuration => 'Wake Duration';

  @override
  String get displayWakeFor15Seconds => 'Wake for 15 Seconds';

  @override
  String get displayWakeFor70Seconds => 'Wake for 70 Seconds';

  @override
  String get displayWakeDurationFooter =>
      'Choose how long the Apple Watch display stays on when you tap to wake it.';

  @override
  String get appViewTitle => 'App View';

  @override
  String get appViewGrid => 'Grid View';

  @override
  String get appViewList => 'List View';

  @override
  String get appViewFooter =>
      'Choose whether apps on your Apple Watch appear as a cloud of icons in Grid View or an alphabetical List View.';

  @override
  String get watchOrientationTitle => 'Watch Orientation';

  @override
  String get orientationWearWatchOn => 'Wear Watch On';

  @override
  String get orientationCrownOnLeft => 'Digital Crown on Left Side';

  @override
  String get orientationCrownOnRight => 'Digital Crown on Right Side';

  @override
  String get orientationFooter =>
      'Choosing your wrist and Digital Crown preference lets Apple Watch wake when you raise your wrist and orient the display properly.';

  @override
  String get returnToClockTitle => 'Return to Clock';

  @override
  String get returnToClockAlways => 'Always';

  @override
  String get returnToClockAfter2Minutes => 'After 2 Minutes';

  @override
  String get returnToClockAfter1Hour => 'After 1 Hour';

  @override
  String get returnToClockPressCrown => 'When Digital Crown Pressed';

  @override
  String get returnToClockFooter =>
      'Choose when Apple Watch returns to the watch face from an open app after the screen sleeps.';

  @override
  String get generalAutoLaunchSection => 'Auto-Launch';

  @override
  String get generalAutoLaunchAudioApps => 'Auto-Launch Audio Apps';

  @override
  String get generalAutoLaunchPhone => 'Auto-Launch Phone Controls';

  @override
  String get generalFeaturesSection => 'Features';

  @override
  String get generalNightstandMode => 'Nightstand Mode';

  @override
  String get generalEnableScreenshots => 'Enable Screenshots';

  @override
  String get generalBackgroundAppRefresh => 'Background App Refresh';

  @override
  String get generalHandoff => 'Enable Handoff';

  @override
  String get generalFocusSection => 'Focus & Do Not Disturb';

  @override
  String get generalMirrorDnd => 'Mirror Do Not Disturb';

  @override
  String get generalWorkoutDnd => 'Workout Do Not Disturb';

  @override
  String get generalUnitsSection => 'Units & Measurement';

  @override
  String get generalTemperatureUnit => 'Temperature';

  @override
  String get unitCelsius => 'Celsius (°C)';

  @override
  String get unitFahrenheit => 'Fahrenheit (°F)';

  @override
  String get generalMeasurementSystem => 'Measurement System';

  @override
  String get unitMetric => 'Metric';

  @override
  String get unitUS => 'US';

  @override
  String get unitUK => 'UK';

  @override
  String get watchClockTitle => 'Clock';

  @override
  String get clockWatchSettingsSection => 'Watch Clock';

  @override
  String get clockSpeakTime => 'Speak Time';

  @override
  String get clockSpeakTimeControlWithSilent => 'Control With Silent Mode';

  @override
  String get clockSpeakTimeAlways => 'Always Speak';

  @override
  String get clockSpeakTimeCharacterVoice => 'Character Voices';

  @override
  String get clockChimes => 'Chimes';

  @override
  String get clockChimesSchedule => 'Schedule';

  @override
  String get clockChimesHourly => 'Hourly';

  @override
  String get clockChimesEvery30Minutes => 'Every 30 Minutes';

  @override
  String get clockChimesEvery15Minutes => 'Every 15 Minutes';

  @override
  String get clockChimesSound => 'Sounds';

  @override
  String get clockChimesBells => 'Bells';

  @override
  String get clockChimesBirds => 'Birds';

  @override
  String get clockTapticTime => 'Taptic Time';

  @override
  String get clockTapticTimeStyle => 'Taptic Time Style';

  @override
  String get clockTapticTimeDigits => 'Digits';

  @override
  String get clockTapticTimeTerse => 'Terse';

  @override
  String get clockTapticTimeMorse => 'Morse Code';

  @override
  String get clockTapticTimeSpeed => 'Taptic Time Speed';

  @override
  String get clockAndroidSyncSection => 'Android Clock Sync';

  @override
  String get soundsHapticsTitle => 'Sounds & Haptics';

  @override
  String get soundsHapticsSection => 'Haptics';

  @override
  String get soundsProminentHaptic => 'Prominent Haptic';

  @override
  String get soundsHapticsFooter =>
      'Crown Haptics gives tactile feedback when you rotate the Digital Crown. Prominent Haptic pre-announces common alerts.';

  @override
  String get soundsGesturesSection => 'Gestures & Alerts';

  @override
  String get soundsAudioControlTitle => 'Controlled on Apple Watch';

  @override
  String get soundsAudioControlNotice =>
      'Silent Mode, Alert Volume, and Haptic Alert Strength are controlled directly on your Apple Watch. watchOS manages live audio levels over Apple\'s separate NanoAudioControl protocol rather than preference sync.';

  @override
  String get gesturesTitle => 'Gestures';

  @override
  String get gesturesHandSection => 'Hand Gestures';

  @override
  String get gesturesAllHandGestures => 'All Hand Gestures';

  @override
  String get gesturesHandFooter =>
      'Enable one-handed watchOS gestures such as Double Tap and Wrist Flick.';

  @override
  String get gesturesDoubleTapPlayback => 'Playback';

  @override
  String get gesturesDoubleTapPlayPause => 'Play / Pause';

  @override
  String get gesturesDoubleTapSkip => 'Skip';

  @override
  String get gesturesDoubleTapSmartStack => 'Smart Stack';

  @override
  String get gesturesDoubleTapAdvance => 'Advance';

  @override
  String get gesturesDoubleTapSelect => 'Select';

  @override
  String get gesturesIgnoreVisionPro => 'Ignore While Wearing Apple Vision Pro';

  @override
  String get gesturesDoubleTapFooter =>
      'Tap your index finger and thumb together twice to control media playback or browse your Smart Stack.';

  @override
  String get gesturesWristCoverSection => 'Wrist & Cover';

  @override
  String get gesturesWristFlick => 'Wrist Flick';

  @override
  String get gesturesWristCoverFooter =>
      'Flick your wrist away to dismiss alerts and timers, or cover the display with your palm to mute incoming alerts.';

  @override
  String get accessibilityTitle => 'Accessibility';

  @override
  String get accessibilityVisionSection => 'Vision';

  @override
  String get accessibilityZoom => 'Zoom';

  @override
  String get accessibilityGrayscale => 'Grayscale';

  @override
  String get accessibilityReduceTransparency => 'Reduce Transparency';

  @override
  String get accessibilityIncreaseContrast => 'Increase Contrast';

  @override
  String get accessibilityOnOffLabels => 'On/Off Labels';

  @override
  String get accessibilityButtonShapes => 'Button Shapes';

  @override
  String get accessibilityMinimumBrightness => 'Minimum Brightness';

  @override
  String get accessibilityVisionFooter =>
      'Minimum Brightness raises the dimmest display floor so text remains easier to read in dark environments.';

  @override
  String get accessibilityMotionSection => 'Motion';

  @override
  String get accessibilityReduceMotion => 'Reduce Motion';

  @override
  String get accessibilityAutoplayMessageEffects => 'Auto-Play Message Effects';

  @override
  String get accessibilityMotionFooter =>
      'Reduce Motion limits user interface animations, including icon parallax and app transitions.';

  @override
  String get accessibilityHearingSection => 'Hearing';

  @override
  String get accessibilityMonoAudio => 'Mono Audio';

  @override
  String get accessibilityAudioBalance => 'Audio Balance';

  @override
  String get accessibilityAudioBalanceLeftShort => 'L';

  @override
  String get accessibilityAudioBalanceRightShort => 'R';

  @override
  String get accessibilityAudioBalanceCenter => 'Center';

  @override
  String accessibilityAudioBalanceLeft(int percent) {
    return 'Left $percent%';
  }

  @override
  String accessibilityAudioBalanceRight(int percent) {
    return 'Right $percent%';
  }

  @override
  String get accessibilityAudioBalanceFooter =>
      'Combine left and right audio channels with Mono Audio, or adjust the stereo volume balance between left and right channels.';

  @override
  String get accessibilityMotorSection => 'Motor';

  @override
  String get accessibilityAssistiveTouch => 'AssistiveTouch';

  @override
  String get accessibilityQuickActions => 'Quick Actions';

  @override
  String get accessibilityQuickActionsWhenAssistiveTouch =>
      'When AssistiveTouch Is On';

  @override
  String get accessibilityQuickActionsOn => 'On';

  @override
  String get accessibilityQuickActionsOff => 'Off';

  @override
  String get accessibilityMotorFooter =>
      'Use AssistiveTouch and Quick Actions to navigate Apple Watch and respond to alerts without touching the display.';

  @override
  String get privacySensorsTitle => 'Privacy & Sensors';

  @override
  String get privacyHeartSection => 'Heart & Notifications';

  @override
  String get privacyHighHrThreshold => 'High Heart Rate Threshold';

  @override
  String get privacyLowHrThreshold => 'Low Heart Rate Threshold';

  @override
  String privacyHrBpmValue(int bpm) {
    return '$bpm BPM';
  }

  @override
  String get privacyIrregularRhythmNotifications =>
      'Irregular Rhythm Notifications';

  @override
  String get privacyCardioFitnessNotifications =>
      'Cardio Fitness Notifications';

  @override
  String get privacyHeartFooter =>
      'Apple Watch can alert you when your heart rate stays above or below a selected threshold while inactive, or when irregular rhythms or low cardio fitness are detected.';

  @override
  String get privacyHealthSensorsSection => 'Health & Fitness Sensors';

  @override
  String get privacyFitnessTracking => 'Fitness Tracking';

  @override
  String get privacyTimeInDaylight => 'Time in Daylight';

  @override
  String get privacyHealthSensorsFooter =>
      'Sensors measure body motion, respiratory rate during sleep, and ambient daylight exposure to populate Health and Activity metrics.';

  @override
  String get privacyBloodOxygenMeasurements => 'Blood Oxygen Measurements';

  @override
  String get privacyBloodOxygenInSleep => 'In Sleep Focus';

  @override
  String get privacyBloodOxygenInTheater => 'In Theater Mode';

  @override
  String get privacyBloodOxygenFooter =>
      'Allow background Blood Oxygen measurements during Sleep Focus or Theater Mode. The bright red sensor light may be visible in dark rooms.';

  @override
  String get privacyLockScreenSection => 'Lock Screen Privacy';

  @override
  String get privacyShowComplicationsWhenLocked =>
      'Show Complication Data When Locked';

  @override
  String get privacyShowComplicationsLockedFooter =>
      'When off, personal data inside watch face complications is hidden whenever Apple Watch is locked.';

  @override
  String get updateTermsTitle => 'Terms and Conditions';

  @override
  String get updateReadTerms => 'Read Terms and Conditions';

  @override
  String get updateTermsAgree => 'Agree';

  @override
  String get updateTermsLoadFailed =>
      'Could not load the update agreement. Refresh status and try again.';

  @override
  String get updateTermsReady =>
      'Review and accept Apple’s update agreement below before downloading.';

  @override
  String get updateTermsLegacyUnavailable =>
      'watchOS 5 does not have an on-watch Software Update menu. Waiting for Apple’s update agreement to load here — check your Internet connection and tap Refresh Status to retry.';

  @override
  String get pingWatchTitle => 'Ping Apple Watch';

  @override
  String get pingWatchQueued => 'Ping sent to Apple Watch.';

  @override
  String get pingWatchFailed => 'Could not ping Apple Watch.';

  @override
  String get restartWatchTitle => 'Restart Apple Watch';

  @override
  String get restartWatchConfirmDetail =>
      'This performs an ordinary restart of your Apple Watch and does not erase any data. Only one restart can be requested per connection session, and it is unavailable while editing watch faces.';

  @override
  String get restartWatchAction => 'Restart';

  @override
  String get restartWatchQueued =>
      'Restart requested. Your Apple Watch will reboot shortly.';

  @override
  String get restartWatchRejected =>
      'Restart request rejected. Wait for watch face edits to finish or reconnect.';

  @override
  String get restartWatchUnavailable => 'Restart is unavailable right now.';

  @override
  String get sysdiagnoseSectionTitle => 'Watch Sysdiagnose';

  @override
  String get sysdiagnoseListArchives => 'List Watch Sysdiagnose Archives';

  @override
  String get sysdiagnoseCollect => 'Collect Watch Sysdiagnose';

  @override
  String get sysdiagnoseCollectConfirmTitle => 'Collect Watch Sysdiagnose?';

  @override
  String get sysdiagnoseCollectConfirmDetail =>
      'This starts a non-destructive diagnostic capture on your Apple Watch. It takes several minutes and does not erase any data.';

  @override
  String get sysdiagnoseCollectAction => 'Collect';

  @override
  String get sysdiagnoseRequestQueued =>
      'Request queued. Waiting for Watch reply.';

  @override
  String get sysdiagnoseRequestFailed =>
      'Sysdiagnose request could not be sent.';

  @override
  String sysdiagnoseArchivesCount(int count) {
    String _temp0 = intl.Intl.pluralLogic(
      count,
      locale: localeName,
      other: '$count archives on Apple Watch',
      one: '1 archive on Apple Watch',
      zero: 'No sysdiagnose archives on Apple Watch',
    );
    return '$_temp0';
  }

  @override
  String get clockNewAlarm => 'New Watch Alarm';

  @override
  String get clockEditAlarm => 'Edit Watch Alarm';

  @override
  String get clockAlarmEditAction => 'Edit';

  @override
  String get clockAlarmDeleteAction => 'Delete';

  @override
  String get clockAlarmSaveAction => 'Save';

  @override
  String get clockRepeatNever => 'Never';

  @override
  String get clockRepeatEveryDay => 'Every day';

  @override
  String get clockRepeatWeekdays => 'Weekdays';

  @override
  String get clockRepeatWeekends => 'Weekends';

  @override
  String get weekdayMonShort => 'Mon';

  @override
  String get weekdayTueShort => 'Tue';

  @override
  String get weekdayWedShort => 'Wed';

  @override
  String get weekdayThuShort => 'Thu';

  @override
  String get weekdayFriShort => 'Fri';

  @override
  String get weekdaySatShort => 'Sat';

  @override
  String get weekdaySunShort => 'Sun';

  @override
  String get clockAppUnavailableDirectOk =>
      'Android Clock mirroring requires AOSP Clock. Direct Watch alarms and timers work without it.';

  @override
  String get clockRootRequiredDirectOk =>
      'Android Clock mirroring requires a rooted Bridge connection. Direct Watch alarms and timers work without root.';

  @override
  String get wifiSecurityLabel => 'Security';

  @override
  String get wifiSecurityWpa2 => 'WPA2';

  @override
  String get wifiSecurityWpa2Wpa3 => 'WPA2/3';

  @override
  String get wifiSecurityWpa3 => 'WPA3';

  @override
  String get wifiHiddenNetwork => 'Hidden Network';

  @override
  String get healthConnectNewPermissionsHint =>
      'New Health Connect permissions are available to grant.';

  @override
  String get desktopFacesConnectToLoad =>
      'Connect your watch to load its faces.';

  @override
  String get desktopFacesRefreshForComplete =>
      'Refresh to load the complete collection.';

  @override
  String get desktopFacesNoneReported => 'No installed faces were reported.';

  @override
  String get desktopFacesTapToSelect =>
      'Tap a face to make it current. The checkmark follows the watch.';

  @override
  String get desktopFacesRefresh => 'Refresh faces';

  @override
  String get desktopFacesAddMakesCurrent =>
      'Adding a face makes it current on your watch.';

  @override
  String get desktopFacesTemplatesLoadError => 'Unable to load face templates.';

  @override
  String get installedAppsTitle => 'Installed Apps';

  @override
  String get watchAppsSearchPlaceholder => 'Search Apps';

  @override
  String get watchAppsUserSection => 'Installed Apps';

  @override
  String get watchAppsBuiltInSection => 'Built-in Apple Apps';

  @override
  String get watchAppsAvailableBuiltInSection => 'Available Built-in Apps';

  @override
  String get watchAppsOfflineBanner =>
      'Showing cached apps from your last connection. Connect Apple Watch to refresh or manage apps.';

  @override
  String get watchAppsHydratingBanner =>
      'Syncing installed apps from Apple Watch…';

  @override
  String get watchAppsConnectToLoad =>
      'Connect your Apple Watch to view installed apps.';

  @override
  String get watchAppsEmptyList => 'No apps were reported by Apple Watch.';

  @override
  String get watchAppsNoMatches => 'No Matching Apps';

  @override
  String get watchAppsInstallingPlaceholder => 'Installing…';

  @override
  String get watchAppsInstallButton => 'Install';

  @override
  String get watchAppsUninstallButton => 'Uninstall App';

  @override
  String watchAppsUninstallConfirmTitle(String appName) {
    return 'Remove “$appName”?';
  }

  @override
  String watchAppsUninstallConfirmMessage(String appName) {
    return 'This removes “$appName” and its data from your Apple Watch.';
  }

  @override
  String get watchAppsUninstallConfirmAction => 'Remove';

  @override
  String get watchAppsDetailInfoSection => 'App Information';

  @override
  String get watchAppsBundleIdLabel => 'Bundle ID';

  @override
  String get watchAppsVersionLabel => 'Version';

  @override
  String get watchAppsTypeLabel => 'Type';

  @override
  String get watchAppsTypeUser => 'User App';

  @override
  String get watchAppsTypeSystem => 'Built-in Apple App';

  @override
  String get watchAppsTypeUnknown => 'Unknown';

  @override
  String get watchAppsModeLabel => 'Mode';

  @override
  String get watchAppsModeWatchOnly => 'Watch Only';

  @override
  String get watchAppsModeIndependent => 'Independent';

  @override
  String get watchAppsModeDependent => 'Companion Dependent';

  @override
  String get watchAppsCompanionIdLabel => 'Companion App';

  @override
  String get watchAppsRemovabilityLabel => 'Removability';

  @override
  String get watchAppsRemovabilityAllowed => 'Allowed';

  @override
  String get watchAppsRemovabilityDisallowed => 'Restricted';

  @override
  String get watchAppsRemovabilityNotPossible => 'System Required';

  @override
  String get watchAppsRemovabilityChecking =>
      'Waiting for Apple Watch to confirm whether this app can be removed.';

  @override
  String get watchAppsOfflineCannotModify =>
      'Connect Apple Watch to remove or install apps.';

  @override
  String get watchAppsCannotBeRemoved =>
      'This built-in app is required by watchOS and cannot be removed.';

  @override
  String get watchAppsRemovalDisallowed =>
      'Removing this app is currently disallowed by Apple Watch.';

  @override
  String get watchAppsBetaTag => 'Beta';

  @override
  String get watchAppsProfileValidatedTag => 'Provisioned';

  @override
  String get watchAppsStatusQueued => 'Request sent to Apple Watch…';

  @override
  String get watchAppsStatusConfirmed => 'Confirmed by Apple Watch.';

  @override
  String get watchAppsStatusRejected =>
      'Request was rejected. Refresh the app list and try again.';

  @override
  String get watchAppsStatusFailed =>
      'Apple Watch could not complete the request.';

  @override
  String watchAppsStatusFailedCode(String code) {
    return 'Apple Watch reported error $code.';
  }

  @override
  String get watchAppsStatusUnavailable =>
      'Apple Watch is unavailable. Check the connection and try again.';

  @override
  String get watchAppsRefreshButton => 'Refresh';

  @override
  String watchStorageUsedOfCapacity(String used, String capacity) {
    return '$used of $capacity Used';
  }

  @override
  String get watchStorageCalculatingBanner =>
      'Calculating Apple Watch storage…';

  @override
  String get watchStorageOfflineBanner =>
      'Showing last saved storage usage. Connect Apple Watch to refresh or purge cache.';

  @override
  String get watchStorageConnectToLoad =>
      'Connect your Apple Watch to view storage breakdown.';

  @override
  String get watchStorageAppsSection => 'Apps';

  @override
  String get watchStorageEmptyApps =>
      'No per-app storage breakdown was reported by Apple Watch.';

  @override
  String get watchStorageAppBreakdownSection => 'Storage Usage';

  @override
  String get watchStorageAppSize => 'App Size';

  @override
  String get watchStorageDocsAndData => 'Documents & Data';

  @override
  String get watchStoragePurgeableCache => 'Purgeable Cache';

  @override
  String get watchStorageVendorLabel => 'Developer';

  @override
  String get watchStoragePurgeButton => 'Purge Cache';

  @override
  String watchStoragePurgeConfirmTitle(String appName) {
    return 'Purge cache for “$appName”?';
  }

  @override
  String watchStoragePurgeConfirmMessage(String appName) {
    return 'This asks your Apple Watch to clear temporary cached files for “$appName”. The app and your account data remain installed.';
  }

  @override
  String get watchStoragePurgeConfirmAction => 'Purge Cache';

  @override
  String get watchStorageOfflineCannotPurge =>
      'Connect Apple Watch to purge cached data.';

  @override
  String get watchStoragePurgeNotSupported =>
      'This app does not support manual cache purging on watchOS.';

  @override
  String get watchStorageStatusQueued => 'Request sent to Apple Watch…';

  @override
  String get watchStorageStatusConfirmed =>
      'Storage usage updated from Apple Watch.';

  @override
  String get watchStorageStatusPurgeConfirmed =>
      'Cache purge confirmed by Apple Watch.';

  @override
  String get watchStorageStatusRejected =>
      'Request was rejected. Refresh storage data and try again.';

  @override
  String get watchStorageStatusFailed =>
      'Apple Watch could not complete the storage request.';

  @override
  String get watchStorageStatusUnavailable =>
      'Apple Watch is unavailable. Check the connection and try again.';

  @override
  String watchStoragePurgeErrorBanner(String appName, String code) {
    return 'Could not purge cache for $appName (error $code).';
  }

  @override
  String get watchStorageCategoryApps => 'Apps';

  @override
  String get watchStorageCategoryPhotos => 'Photos';

  @override
  String get watchStorageCategoryMedia => 'Media';

  @override
  String get watchStorageCategoryMessages => 'Messages';

  @override
  String get watchStorageCategoryBooks => 'Books';

  @override
  String get watchStorageCategoryMail => 'Mail';

  @override
  String get watchStorageCategoryCloud => 'iCloud';

  @override
  String get watchStorageCategorySystem => 'watchOS';

  @override
  String get watchStorageCategoryOther => 'Other';

  @override
  String get watchStorageCategoryUsed => 'Used';

  @override
  String get appLayoutFeature => 'App Layout & Preferences';

  @override
  String get appStoreTitle => 'App Store';

  @override
  String get appStoreAutomaticDownloadsSection => 'Automatic Downloads';

  @override
  String get appStoreAutoDownloads => 'Automatic Downloads';

  @override
  String get appStoreAutoUpdates => 'Automatic Updates';

  @override
  String get appStoreFooter =>
      'Automatically download new apps purchased on your other devices and install watchOS app updates.';

  @override
  String get appStoreAccountNotReadyBanner =>
      'Sign in to the App Store on Apple Watch to configure automatic downloads and updates.';

  @override
  String get appStoreOfflineBanner =>
      'Showing last saved App Store settings. Connect Apple Watch to make changes.';

  @override
  String get appStoreConnectToLoad =>
      'Connect your Apple Watch to view App Store settings.';

  @override
  String get appPrefsStatusQueued => 'Saving preference to Apple Watch…';

  @override
  String get appPrefsStatusConfirmed => 'Saved on Apple Watch.';

  @override
  String get appPrefsStatusRejected => 'Change was rejected by Apple Watch.';

  @override
  String get appPrefsStatusFailed =>
      'Apple Watch could not apply the preference.';

  @override
  String get appPrefsStatusUnavailable =>
      'Connect Apple Watch to update this preference.';

  @override
  String get appPrefsOfflineBanner =>
      'Showing last saved preferences. Connect Apple Watch to make changes.';

  @override
  String get appSwitcherHeader => 'App Switcher';

  @override
  String get appSwitcherFavorites => 'Favorites';

  @override
  String get appSwitcherRecents => 'Most Recently Used';

  @override
  String get appSwitcherFooter =>
      'Choose whether the App Switcher shows your favorite apps or most recently used apps.';

  @override
  String get appLayoutFavoritesHeader => 'Favorites Order';

  @override
  String appLayoutFavoritesFooter(int count) {
    return 'Up to $count favorite apps can be pinned in the App Switcher.';
  }

  @override
  String get appLayoutFavoritesEmpty =>
      'No favorite apps configured on Apple Watch.';

  @override
  String get appLayoutAddFavorite => 'Add Favorite App';

  @override
  String get appLayoutArrangementHeader => 'Home Screen Arrangement';

  @override
  String get appLayoutArrangementFooter =>
      'Reorder apps as they appear in the Apple Watch Grid View.';

  @override
  String get appLayoutArrangementEmpty =>
      'Connect Apple Watch to load the Home Screen app layout.';

  @override
  String get appLayoutMoveUp => 'Move Up';

  @override
  String get appLayoutMoveDown => 'Move Down';

  @override
  String get appLayoutRemove => 'Remove';

  @override
  String get appPrefsSectionHeader => 'App Preferences';

  @override
  String get appPrefsReturnToClock => 'Return to Clock';

  @override
  String get appPrefsReturnDefault => 'Default';

  @override
  String get appPrefsReturnAlwaysInSession => 'Return to App in Session';

  @override
  String get appPrefsAlwaysOnHeader => 'Always On Privacy';

  @override
  String get appPrefsHideAppData => 'Hide App Data';

  @override
  String get appPrefsHideNotifications => 'Hide Notifications';

  @override
  String get appPrefsHideLiveActivities => 'Hide Live Activities';

  @override
  String get appPrefsLiveActivitiesHeader => 'Live Activities';

  @override
  String get appPrefsAllowLiveActivities => 'Allow Live Activities';

  @override
  String get appPrefsAutoLaunchBehavior => 'Auto-Launch Live Activities';

  @override
  String get appPrefsAutoLaunchOff => 'Off';

  @override
  String get appPrefsAutoLaunchSmartStack => 'Smart Stack';

  @override
  String get appPrefsAutoLaunchApp => 'App';

  @override
  String get appPrefsResetToDefault => 'Reset to Default';

  @override
  String get appPrefsNotificationsLink => 'Notification Settings';

  @override
  String get displayAlwaysOnPrivacyHeader => 'Always On Privacy Defaults';

  @override
  String get displayAlwaysOnPrivacyFooter =>
      'Hide app content, notifications, or Live Activities when your wrist is down.';

  @override
  String get displayLiveActivitiesHeader => 'Live Activities Defaults';

  @override
  String get displayAutoLaunchLiveActivities => 'Auto-Launch Live Activities';

  @override
  String get generalDepthAutoLaunchHeader => 'When Submerged';

  @override
  String get generalDepthAutoLaunchBehavior => 'Auto-Launch App';

  @override
  String get generalDepthBehaviorOff => 'Off';

  @override
  String get generalDepthBehaviorSelectedApp => 'Selected App';

  @override
  String get generalDepthBehaviorWatchFace => 'Watch Face';

  @override
  String get generalDepthThreshold => 'Launch Threshold';

  @override
  String get generalDepthThresholdImmediate => 'Immediately';

  @override
  String get generalDepthThresholdOneMeter => 'At 1 Meter';

  @override
  String get generalDepthSelectedApp => 'Selected App';

  @override
  String get generalQuickSwitchHeader => 'Action Button Quick Switch';

  @override
  String get generalQuickSwitchEnabled => 'Quick Switch';

  @override
  String get generalQuickSwitchFooter =>
      'Press and hold the Action Button on Apple Watch Ultra to switch between enabled actions.';

  @override
  String get watchAppInstallerFeature => 'App Installer & Profiles';

  @override
  String get watchAppInstallerTitle => 'Install Watch App (.ipa)';

  @override
  String get watchAppInstallerSectionHeader => 'Install & Profiles';

  @override
  String get watchAppInstallerPickButton => 'Choose .ipa Package';

  @override
  String get watchAppInstallerPickFooter =>
      'Select a signed WatchKit .ipa or .zip archive (up to 128 MiB) to install onto Apple Watch.';

  @override
  String get watchAppInstallerConnectRequired =>
      'Connect Apple Watch to install signed WatchKit apps.';

  @override
  String get watchAppInstallerCancelButton => 'Cancel Installation';

  @override
  String get watchAppInstallerStagePreparing => 'Preparing package…';

  @override
  String get watchAppInstallerStageUploading => 'Uploading package…';

  @override
  String get watchAppInstallerStageFinalizing => 'Validating package…';

  @override
  String get watchAppInstallerStageQueued => 'Queued for Apple Watch…';

  @override
  String get watchAppInstallerStageOpeningChannel =>
      'Opening AppConduit channel…';

  @override
  String get watchAppInstallerStagePlaceholder => 'Installing app placeholder…';

  @override
  String get watchAppInstallerStageTransferring =>
      'Transferring app to Apple Watch…';

  @override
  String get watchAppInstallerStageInstalling => 'Installing on Apple Watch…';

  @override
  String get watchAppInstallerStageCancelling => 'Cancelling installation…';

  @override
  String get watchAppInstallerStageCompleted => 'Installed on Apple Watch.';

  @override
  String get watchAppInstallerStageCancelled => 'Installation cancelled.';

  @override
  String get watchAppInstallerStageFailed => 'Installation failed.';

  @override
  String get watchAppInstallerSummaryHeader => 'Package Summary';

  @override
  String get watchAppInstallerBundleIdLabel => 'Bundle ID';

  @override
  String get watchAppInstallerVersionLabel => 'Version';

  @override
  String get watchAppInstallerUdidStatusLabel => 'Provisioning Profile';

  @override
  String get watchAppInstallerUdidMatched => 'Watch UDID Matched';

  @override
  String get watchAppInstallerUdidMismatch => 'Watch UDID Mismatch';

  @override
  String get watchAppInstallerUdidEnterprise => 'Enterprise Profile';

  @override
  String get watchAppInstallerUdidUnchecked => 'UDID Not Verified';

  @override
  String get watchAppInstallerUdidNone => 'No Embedded Profile';

  @override
  String watchAppInstallerErrorCode(String code) {
    return 'Error code: $code';
  }

  @override
  String watchAppInstallerMisErrorCode(String code) {
    return 'MIS error: $code';
  }

  @override
  String get watchAppInstallerPackageTooLarge =>
      'Watch app package exceeds the 128 MiB limit.';

  @override
  String get watchAppInstallerPackageInvalid =>
      'Could not read the selected Watch app package.';

  @override
  String get watchProfilesTitle => 'Provisioning Profiles';

  @override
  String get watchProfilesInstallButton => 'Install .mobileprovision';

  @override
  String get watchProfilesInstallFooter =>
      'Install or remove Apple Watch provisioning profiles (.mobileprovision, up to 128 KiB).';

  @override
  String get watchProfilesConnectRequired =>
      'Connect Apple Watch to view or manage provisioning profiles.';

  @override
  String get watchProfilesOfflineBanner =>
      'Showing last loaded profiles. Connect Apple Watch to install or remove profiles.';

  @override
  String get watchProfilesEmpty =>
      'No provisioning profiles installed on Apple Watch.';

  @override
  String get watchProfilesCountLabel => 'Installed Profiles';

  @override
  String get watchProfilesTeamLabel => 'Team';

  @override
  String get watchProfilesAppIdLabel => 'App ID';

  @override
  String get watchProfilesUuidLabel => 'UUID';

  @override
  String get watchProfilesExpiresLabel => 'Expires';

  @override
  String get watchProfilesExpiredBadge => 'Expired';

  @override
  String get watchProfilesEnterpriseBadge => 'Enterprise';

  @override
  String get watchProfilesRemoveButton => 'Remove';

  @override
  String get watchProfilesRemoveTitle => 'Remove Provisioning Profile?';

  @override
  String watchProfilesRemoveMessage(String name) {
    return 'Remove \"$name\" from Apple Watch? Signed apps relying on this profile may stop launching.';
  }

  @override
  String get watchProfilesStatusQueued => 'Sending request to Apple Watch…';

  @override
  String get watchProfilesStatusConfirmed => 'Updated on Apple Watch.';

  @override
  String get watchProfilesStatusRejected =>
      'Request was rejected by Apple Watch.';

  @override
  String get watchProfilesStatusFailed =>
      'Apple Watch could not complete the profile operation.';

  @override
  String get watchProfilesStatusUnavailable =>
      'Connect Apple Watch to manage provisioning profiles.';

  @override
  String get watchProfilesFileTooLarge =>
      'Provisioning profile exceeds the 128 KiB limit.';

  @override
  String watchProfilesErrorDetail(String action, String code) {
    return 'Last error ($action): $code';
  }

  @override
  String get watchProfilesActionFetch => 'fetch';

  @override
  String get watchProfilesActionInstall => 'install';

  @override
  String get watchProfilesActionRemove => 'remove';

  @override
  String watchProfilesErrorCodeWithMis(String code, String misCode) {
    return '$code (MIS $misCode)';
  }

  @override
  String get watchConnectivityFeature => 'WatchConnectivity Plugins';

  @override
  String get watchConnectivityTitle => 'Plugin Connectivity';

  @override
  String get watchConnectivitySectionHeader =>
      'Plugin Bridge (WatchConnectivity)';

  @override
  String get watchConnectivityStatusHeader => 'Daemon Status';

  @override
  String get watchConnectivityDaemonReadyLabel => 'Watch Daemon (wcd)';

  @override
  String get watchConnectivityDaemonReadyYes => 'Ready';

  @override
  String get watchConnectivityDaemonReadyNo => 'Not Ready';

  @override
  String get watchConnectivityFirstUnlockLabel => 'Watch Unlocked';

  @override
  String get watchConnectivityFirstUnlockYes => 'Unlocked';

  @override
  String get watchConnectivityFirstUnlockNo => 'Locked';

  @override
  String get watchConnectivityEndpointLabel => 'Local Plugin Endpoint';

  @override
  String get watchConnectivityCopyEndpoint => 'Copy Endpoint';

  @override
  String get watchConnectivityCopiedNotice => 'Copied to clipboard.';

  @override
  String get watchConnectivityOfflineBanner =>
      'Apple Watch is offline. You can still authorize, rotate, or revoke local plugins; changes sync automatically on reconnect.';

  @override
  String get watchConnectivityPairRequired =>
      'Pair an Apple Watch to manage WatchConnectivity plugins.';

  @override
  String get watchConnectivityReachableHeader => 'Reachable Watch Apps';

  @override
  String get watchConnectivityReachableBadge => 'Reachable';

  @override
  String get watchConnectivityDiscoveredHeader => 'Discovered Watch Apps';

  @override
  String get watchConnectivityDiscoveredFooter =>
      'Third-party WatchKit apps that attempted to reach a companion plugin.';

  @override
  String get watchConnectivityTransfersHeader => 'Active Transfers';

  @override
  String get watchConnectivityTransferOutgoing => 'Outgoing';

  @override
  String get watchConnectivityTransferIncoming => 'Incoming';

  @override
  String get watchConnectivityTransferKindFile => 'File';

  @override
  String get watchConnectivityTransferKindUserInfo => 'User Info';

  @override
  String get watchConnectivityPendingHeader => 'Pending Android Callers';

  @override
  String get watchConnectivityPendingFooter =>
      'Android apps that attempted to connect to WatchConnectivityPluginService. Tap Approve to verify their signing certificate and assign a Watch app.';

  @override
  String get watchConnectivityBindingsHeader => 'Authorized Plugins';

  @override
  String get watchConnectivityBindingsFooter =>
      'Only explicitly authorized third-party apps can exchange WatchConnectivity messages, contexts, userInfo, or files. Apple system bundle IDs (com.apple.*) are never allowed.';

  @override
  String get watchConnectivityBindingsEmpty =>
      'No plugins authorized for this Apple Watch yet.';

  @override
  String watchConnectivityClientsConnected(int count) {
    return '$count connected';
  }

  @override
  String get watchConnectivityApproveButton => 'Authorize Plugin';

  @override
  String get watchConnectivityApproveAction => 'Approve';

  @override
  String get watchConnectivityRevokeButton => 'Revoke';

  @override
  String get watchConnectivityRotateButton => 'Rotate Token';

  @override
  String get watchConnectivityRevokeTitle => 'Revoke Plugin Access?';

  @override
  String watchConnectivityRevokeMessage(String name, String bundleId) {
    return 'Revoke \"$name\" ($bundleId)? Active plugin connections will disconnect immediately.';
  }

  @override
  String get watchConnectivityDialogTitle => 'Authorize Plugin';

  @override
  String get watchConnectivityPluginNameLabel => 'Plugin Name';

  @override
  String get watchConnectivityPluginNamePlaceholder => 'My Desktop Plugin';

  @override
  String get watchConnectivityDisplayNameLabel => 'Display Name (Optional)';

  @override
  String get watchConnectivityAndroidPackageLabel => 'Android Package';

  @override
  String get watchConnectivityAndroidPackagePlaceholder =>
      'com.example.androidplugin';

  @override
  String get watchConnectivityCertSha256Label => 'Signing Certificate SHA-256';

  @override
  String get watchConnectivityCertSha256Placeholder =>
      '64 lowercase hex characters';

  @override
  String get watchConnectivityWatchBundleLabel => 'Watch App Bundle ID';

  @override
  String get watchConnectivityWatchBundlePlaceholder =>
      'com.example.MyWatchApp';

  @override
  String get watchConnectivityValidationAppleReserved =>
      'Apple system bundle IDs (com.apple.*) are strictly forbidden.';

  @override
  String get watchConnectivityValidationInvalidBundle =>
      'Enter a valid reverse-DNS bundle ID (for example, com.example.MyApp).';

  @override
  String get watchConnectivityValidationInvalidName =>
      'Enter a plugin name (up to 80 characters).';

  @override
  String get watchConnectivityValidationInvalidDisplayName =>
      'Display name must be up to 120 characters.';

  @override
  String get watchConnectivityValidationInvalidPackage =>
      'Enter a valid Android package name.';

  @override
  String get watchConnectivityValidationInvalidCert =>
      'Enter a 64-character lowercase SHA-256 hex digest.';

  @override
  String get watchConnectivityTokenDialogTitle => 'One-Time Plugin Token';

  @override
  String get watchConnectivityTokenDialogMessage =>
      'Copy this client token now. It is never stored in plain text and will not be shown again after you close this dialog.';

  @override
  String get watchConnectivityCopyToken => 'Copy Token';

  @override
  String get watchConnectivityStatusApproved => 'Plugin authorized.';

  @override
  String get watchConnectivityStatusRevoked => 'Plugin access revoked.';

  @override
  String get watchConnectivityStatusRotated => 'Plugin token rotated.';

  @override
  String get watchConnectivityStatusRejected => 'Request was rejected.';

  @override
  String get watchConnectivityStatusUnavailable =>
      'WatchConnectivity management is unavailable.';

  @override
  String get appleAccountTitle => 'Apple Account';

  @override
  String get appleAccountSignedInBadge => 'Signed In';

  @override
  String get appleAccountSignedOutBadge => 'Not Signed In';

  @override
  String get appleAccountActionRequiredBadge => 'Action Required';

  @override
  String get appleAccountCompanionSection => 'Companion Apple Account';

  @override
  String get appleAccountCompanionFooter =>
      'Credentials are sealed in the local encrypted vault and are never written to logs or app preferences.';

  @override
  String get appleAccountStatusRow => 'Status';

  @override
  String get appleAccountAuthTypeRow => 'Authentication';

  @override
  String get appleAccountAnisetteModeLabel => 'Anisette Source';

  @override
  String get appleAccountAnisetteWatchHardware => 'Watch Hardware';

  @override
  String get appleAccountAnisetteCompanionProxied => 'Companion Server';

  @override
  String get appleAccountAnisetteUrlLabel => 'Anisette Server URL';

  @override
  String get appleAccountAnisetteUrlPlaceholder =>
      'https://anisette.example.com';

  @override
  String get appleAccountAnisetteUrlInvalid =>
      'Enter a valid HTTPS URL (for example, https://anisette.example.com).';

  @override
  String get appleAccountWatchRequiredForHardwareAnisette =>
      'Connect your Apple Watch to sign in with Watch Hardware Anisette, or switch to Companion Server.';

  @override
  String get appleAccountEmailLabel => 'Apple Account';

  @override
  String get appleAccountEmailPlaceholder => 'name@example.com';

  @override
  String get appleAccountPasswordLabel => 'Password';

  @override
  String get appleAccountPasswordPlaceholder => 'Required';

  @override
  String get appleAccountSignInButton => 'Sign In';

  @override
  String get appleAccountSigningIn => 'Signing In…';

  @override
  String get appleAccountVerifyingTwoFactor => 'Verifying Two-Factor Code…';

  @override
  String get appleAccountTokenReadinessSection => 'Vault Token Readiness';

  @override
  String get appleAccountTokenMediaPurchases => 'Media & Purchases';

  @override
  String get appleAccountTokenICloud => 'iCloud';

  @override
  String get appleAccountTokenPassbook => 'Apple Pay (Passbook)';

  @override
  String get appleAccountTokenReady => 'Ready';

  @override
  String get appleAccountTokenMissing => 'Unavailable';

  @override
  String get appleAccountSignOutButton => 'Sign Out';

  @override
  String get appleAccountSignOutDialogTitle => 'Sign Out of Apple Account?';

  @override
  String get appleAccountSignOutDialogMessage =>
      'This clears stored Apple Account tokens from this device.';

  @override
  String get appleAccountSignOutAlsoRemoveFromWatch =>
      'Also remove synced accounts from Apple Watch';

  @override
  String get appleAccountTwoFactorTitle => 'Two-Factor Authentication';

  @override
  String get appleAccountTwoFactorTrustedDeviceMessage =>
      'Enter the 6-digit verification code shown on your trusted Apple devices.';

  @override
  String appleAccountTwoFactorSmsMessage(String phone) {
    return 'Enter the 6-digit verification code sent by SMS to $phone.';
  }

  @override
  String get appleAccountTwoFactorCodePlaceholder => '6-digit code';

  @override
  String get appleAccountTwoFactorVerifyButton => 'Verify';

  @override
  String get appleAccountTwoFactorResendPush => 'Resend to Trusted Devices';

  @override
  String get appleAccountTwoFactorUseSms => 'Send Code via SMS';

  @override
  String get appleAccountTwoFactorSelectPhoneTitle =>
      'Choose a Trusted Phone Number';

  @override
  String get appleAccountTwoFactorInvalidCode =>
      'Incorrect verification code. Try again.';

  @override
  String get appleAccountTwoFactorCodeMustBeSixDigits =>
      'Enter a 6-digit numeric code.';

  @override
  String get appleAccountEnterTwoFactorCode => 'Enter Verification Code';

  @override
  String get appleAccountWatchSection => 'Apple Watch Accounts';

  @override
  String get appleAccountWatchConnectHint =>
      'Connect your Apple Watch to inspect or sync accounts on the Watch.';

  @override
  String get appleAccountICloudRow => 'iCloud';

  @override
  String get appleAccountMediaPurchasesRow => 'Media & Purchases';

  @override
  String get appleAccountWatchPresent => 'Signed In';

  @override
  String get appleAccountWatchNotSignedIn => 'Not Signed In';

  @override
  String get appleAccountWatchHardwareSection => 'Watch Hardware Readiness';

  @override
  String get appleAccountWatchAkDeviceRow => 'Watch Identity';

  @override
  String get appleAccountWatchHardwareAnisetteRow => 'Hardware Anisette';

  @override
  String get appleAccountWatchAnisetteOnDemand => 'On-demand';

  @override
  String get appleAccountWatchAnisetteUnlockWatch => 'Unlock Watch';

  @override
  String get appleAccountRefreshWatchAccounts => 'Refresh Watch Accounts';

  @override
  String get appleAccountSyncMediaButton => 'Sync Media & Purchases';

  @override
  String get appleAccountSyncICloudButton => 'Sync iCloud';

  @override
  String get appleAccountRemoveFromWatchButton => 'Remove from Watch';

  @override
  String get appleAccountRemoveDialogTitle =>
      'Remove Account from Apple Watch?';

  @override
  String get appleAccountRemoveMediaAction => 'Remove Media & Purchases';

  @override
  String get appleAccountRemoveICloudAction => 'Remove iCloud';

  @override
  String get appleAccountRawPasswordDialogTitle => 'One-Time Password Required';

  @override
  String get appleAccountRawPasswordDialogMessage =>
      'Passwordless iCloud tokens (PLT + idmsdata) are unavailable in the vault. Enter your Apple Account password once to sync iCloud to your Apple Watch. It is never saved.';

  @override
  String get appleAccountSyncAction => 'Sync';

  @override
  String appleAccountPromptBanner(String accountType) {
    return 'Apple Watch requested verification for $accountType.';
  }

  @override
  String get appleAccountPromptRespondButton => 'Respond';

  @override
  String get appleAccountPromptDialogTitle => 'Respond to Watch Account Prompt';

  @override
  String get appleAccountPromptDialogMessage =>
      'Enter the one-time credential requested by your Apple Watch. It is never saved.';

  @override
  String get appleAccountPromptCredentialPlaceholder =>
      'Password or verification code';

  @override
  String get appleAccountPromptSubmitButton => 'Send';

  @override
  String get appleAccountSyncStateSyncing =>
      'Syncing Apple Account with Apple Watch…';

  @override
  String get appleAccountSyncStateSynced =>
      'Apple Account synced with Apple Watch.';

  @override
  String appleAccountSyncStateFailed(String reason) {
    return 'Watch account sync failed ($reason).';
  }

  @override
  String appleAccountErrorBanner(String code) {
    return 'Apple Account error: $code';
  }

  @override
  String get appleAccountCommandQueued => 'Request sent.';

  @override
  String appleAccountCommandRejected(String code) {
    return 'Request rejected ($code).';
  }

  @override
  String get appleAccountCommandUnavailable =>
      'Apple Account service is unavailable.';

  @override
  String get walletAndApplePayTitle => 'Wallet & Apple Pay';

  @override
  String get walletPassesSectionTitle => 'Wallet Passes (.pkpass)';

  @override
  String get walletPassesSectionFooter =>
      'Refresh establishes the Watch Wallet sync baseline and shows passes synced in this session along with updates reported by your Apple Watch.';

  @override
  String get walletImportPassButton => 'Import .pkpass';

  @override
  String get walletRefreshButton => 'Refresh';

  @override
  String get walletConnectToSyncHint =>
      'Connect your Apple Watch to sync .pkpass passes.';

  @override
  String get walletNoPassesSynced => 'No passes synced in this session yet.';

  @override
  String get walletSyncPhaseIdle => 'Idle';

  @override
  String get walletSyncPhaseReconciling => 'Reconciling…';

  @override
  String get walletSyncPhasePushing => 'Syncing pass…';

  @override
  String get walletSyncPhaseRemoving => 'Removing pass…';

  @override
  String get walletSyncPhaseSynced => 'Synced';

  @override
  String get walletSyncPhaseError => 'Sync error';

  @override
  String get walletBaselineReconciled => 'Baseline synced';

  @override
  String get walletBaselineNotReconciled => 'Baseline pending';

  @override
  String walletUploadingPass(String fileName, int percent) {
    return 'Uploading $fileName ($percent%)…';
  }

  @override
  String walletTransferProgress(int percent) {
    return 'Syncing to Apple Watch ($percent%)…';
  }

  @override
  String get walletPassStyleBoardingPass => 'Boarding Pass';

  @override
  String get walletPassStyleCoupon => 'Coupon';

  @override
  String get walletPassStyleEventTicket => 'Event Ticket';

  @override
  String get walletPassStyleStoreCard => 'Store Card';

  @override
  String get walletPassStyleGeneric => 'Pass';

  @override
  String get walletBadgeNfc => 'NFC';

  @override
  String get walletBadgeBarcode => 'Barcode';

  @override
  String walletPassExpires(String date) {
    return 'Expires $date';
  }

  @override
  String get walletPassRemoveButton => 'Remove';

  @override
  String get walletPassRemoveDialogTitle => 'Remove Pass from Apple Watch?';

  @override
  String walletPassRemoveDialogMessage(String passName) {
    return 'Remove \"$passName\" from Apple Wallet on your Apple Watch?';
  }

  @override
  String get walletCommandQueued => 'Wallet request sent.';

  @override
  String walletCommandRejected(String code) {
    return 'Wallet request rejected ($code).';
  }

  @override
  String get walletCommandUnavailable => 'Wallet service is unavailable.';

  @override
  String get walletRateLimitedBanner =>
      'Please wait a few seconds before checking readiness again.';

  @override
  String get walletReadinessSectionTitle => 'Autonomous Apple Pay Readiness';

  @override
  String get walletReadinessSectionFooter =>
      'Payment cards are stored inside your Apple Watch\'s hardware Secure Element and must be provisioned directly on the Watch.';

  @override
  String get walletReadinessAppleAccountRow => 'Apple Account & Wallet Auth';

  @override
  String get walletReadinessAppleAccountReady => 'Ready (Wallet Auth)';

  @override
  String get walletReadinessAppleAccountSignedInNoAuth =>
      'Signed in · Missing Wallet token';

  @override
  String get walletReadinessAppleAccountNotSignedIn => 'Not signed in';

  @override
  String get walletReadinessPasscodeRow => 'Watch Passcode';

  @override
  String get walletReadinessPasscodeSetUnlocked => 'Set · Unlocked';

  @override
  String get walletReadinessPasscodeSetLocked => 'Set · Locked';

  @override
  String get walletReadinessPasscodeNotSet => 'Not set (required)';

  @override
  String get walletReadinessPasscodeUnknown => 'Connect Watch to check';

  @override
  String get walletReadinessRelayRow => 'Watch Internet Relay';

  @override
  String walletReadinessRelayActive(int flows) {
    return 'Active ($flows flows)';
  }

  @override
  String get walletReadinessRelayLegacyS3 => 'Legacy S3 link';

  @override
  String get walletReadinessRelayStandby => 'Standby';

  @override
  String get walletReadinessRelayOffline => 'Watch offline';

  @override
  String get walletReadinessApplePayEndpointsRow =>
      'Apple Pay & APNs Endpoints';

  @override
  String get walletReadinessAppStoreEndpointsRow =>
      'App Store Bag & CDN Endpoints';

  @override
  String get walletReadinessEndpointsReachable => 'Reachable';

  @override
  String get walletReadinessEndpointsDegraded => 'Partially reachable';

  @override
  String get walletReadinessEndpointsUnreachable => 'Unreachable';

  @override
  String get walletReadinessEndpointsNotChecked => 'Not checked yet';

  @override
  String get walletReadinessCheckButton => 'Check Readiness';

  @override
  String get walletReadinessViaSocks => 'Via SOCKS5 proxy';

  @override
  String get walletAddCardGuideTitle => 'Add a Payment Card on Apple Watch';

  @override
  String get walletAddCardGuideSteps =>
      '1. Sign in to your Apple Account and sync iCloud to Apple Watch.\n2. Ensure a Watch passcode is set and the Watch is unlocked.\n3. Open Wallet on Apple Watch, tap Add Card (+), enter your card details, and complete bank verification directly on the Watch.\n\nCards are provisioned directly into the Watch\'s hardware Secure Element.';

  @override
  String get appStoreReadinessSectionTitle => 'On-Watch App Store Readiness';

  @override
  String get appStoreReadinessSectionFooter =>
      'Checks Media & Purchases account status, Watch Internet Relay, and Apple App Store endpoints (bag.itunes.apple.com, is1-ssl.mzstatic.com).';

  @override
  String get appStoreReadinessAccountRow => 'Media & Purchases Account';

  @override
  String get appStoreReadinessAccountReady => 'Ready';

  @override
  String get appStoreReadinessAccountMissing => 'Sign in required';

  @override
  String get watchReadinessCommandQueued => 'Readiness check started.';

  @override
  String get watchReadinessCommandUnavailable =>
      'Readiness service is unavailable.';

  @override
  String watchReadinessCommandRejected(String code) {
    return 'Readiness check failed ($code).';
  }

  @override
  String get appleAccountEmailRequired => 'Enter your Apple Account email.';

  @override
  String get appleAccountPasswordRequired =>
      'Enter your Apple Account password.';

  @override
  String get walletPassFileTooLarge =>
      'This pass file is too large (maximum 8 MiB).';

  @override
  String get walletPassFileEmpty => 'The selected pass file is empty.';

  @override
  String get walletPassFileInvalid =>
      'The selected file is not a valid Apple Wallet pass (.pkpass).';

  @override
  String get appleErrorWatchNotConnected => 'Apple Watch is not connected.';

  @override
  String get appleErrorSessionMismatch =>
      'Watch session changed. Please try again.';

  @override
  String get appleErrorInvalidAnisetteUrl =>
      'Enter a valid HTTPS Anisette server URL.';

  @override
  String get appleErrorRateLimited =>
      'Too many requests. Wait a moment and try again.';

  @override
  String get appleErrorBusy =>
      'Another operation is already in progress. Please wait.';

  @override
  String get appleErrorWalletSyncTimeout =>
      'Wallet sync with Apple Watch timed out.';

  @override
  String get appleErrorInvalidCredentials =>
      'Incorrect Apple Account email or password.';

  @override
  String get appleErrorNetworkFailed =>
      'Network request failed. Check your connection and try again.';

  @override
  String get appStoreReadinessVaultOnly => 'Ready to sync to Watch';

  @override
  String get appleAccountAuthTypeHsa2 => 'Two-Factor Authentication';

  @override
  String get appleAccountAuthTypeHsa1 => 'Two-Step Verification';

  @override
  String get appleAccountAuthTypeSa => 'Standard Password';

  @override
  String get appleAccountAuthTypeManaged => 'Managed Apple Account';

  @override
  String get unlockWatchWithPhoneTitle => 'Unlock Apple Watch with this phone';

  @override
  String get unlockWatchWithPhoneSubtitle =>
      'Unlocking your phone automatically unlocks your Apple Watch while you wear it.';

  @override
  String get unlockWatchWithPhoneSetupPrompt =>
      'Enter your passcode on Apple Watch to finish setting up Unlock with Phone.';

  @override
  String get unlockWatchWithPhoneSetupFailed =>
      'Could not set up Unlock with Phone. Make sure a passcode is set on Apple Watch, keep it nearby, and try again.';

  @override
  String get unlockWatchWhenWornTitle => 'Unlock when put on wrist';

  @override
  String get unlockWatchWhenWornSubtitle =>
      'Unlock Apple Watch when you put it on while your phone is already unlocked.';

  @override
  String get unlockWatchSecurePhoneRequired =>
      'Set a screen lock (PIN, pattern, or password) on your phone to unlock Apple Watch.';

  @override
  String get unlockPhoneWithWatchTitle => 'Unlock this phone with Apple Watch';

  @override
  String get unlockPhoneWithWatchReset => 'Reset Watch unlock enrollment';

  @override
  String get unlockPhoneWithWatchResetConfirm =>
      'This clears the Watch unlock enrollment on this phone. You can enroll again without unpairing your Apple Watch.';

  @override
  String get unlockStatusConnectWatch =>
      'Connect your paired Apple Watch to continue.';

  @override
  String get unlockStatusNeedsPrivilege =>
      'Unlocking this phone requires the privileged Bridge module.';

  @override
  String get unlockStatusUnsupportedAndroid =>
      'Unlocking this phone with Apple Watch requires Android 14 or newer.';

  @override
  String get unlockStatusCredentialCancelled =>
      'Phone credential verification was cancelled. Verify your PIN, pattern, or password to continue.';

  @override
  String get unlockStatusFailed =>
      'Verification failed. Wear your unlocked Apple Watch nearby and try again.';

  @override
  String get unlockStatusActive => 'Active';

  @override
  String get unlockStatusSetupPending => 'Waiting for Apple Watch passcode…';

  @override
  String get unlockStatusPhoneCredentialRequired =>
      'Unlock your phone once with your PIN, pattern, or password to arm Watch unlock.';

  @override
  String get clockAlarmSnoozeNote =>
      'Tapping Snooze or Stop on Apple Watch mirrors to your phone\'s active alarm. Apple Watch snoozes alarms for 9 minutes.';

  @override
  String get weatherLocationsTitle => 'Weather Cities';

  @override
  String get weatherLocationsDescription =>
      'These saved cities are pushed to the Apple Watch Weather app. The Watch fetches its own forecasts from Apple.';

  @override
  String get weatherNoCities =>
      'No cities yet. Add a city to build the Watch list.';

  @override
  String get weatherAddCity => 'Add City';

  @override
  String get weatherEditCity => 'Edit City';

  @override
  String get weatherManualEntryHeader => 'City Details';

  @override
  String get weatherCityName => 'City name';

  @override
  String get weatherCityTimeZone => 'Time zone';

  @override
  String get weatherCityTimeZoneHint => 'e.g. America/Chicago';

  @override
  String get weatherCityLatitude => 'Latitude';

  @override
  String get weatherCityLongitude => 'Longitude';

  @override
  String get weatherCityInvalid =>
      'Enter a city name, latitude from -90 to 90, longitude from -180 to 180, and a valid IANA time zone.';

  @override
  String get weatherCityDuplicate =>
      'A city with these exact coordinates is already in your list.';

  @override
  String get weatherSaveCity => 'Save';

  @override
  String weatherMoveCityUp(String name) {
    return 'Move $name up';
  }

  @override
  String weatherMoveCityDown(String name) {
    return 'Move $name down';
  }

  @override
  String weatherDeleteCityAction(String name) {
    return 'Delete $name';
  }

  @override
  String get weatherDeleteAction => 'Delete';

  @override
  String weatherDeleteCityTitle(String name) {
    return 'Delete $name?';
  }

  @override
  String get weatherDeleteCityMessage =>
      'It will be removed from your Watch the next time you send the city list.';

  @override
  String get weatherSendCities => 'Send to Apple Watch';

  @override
  String get weatherPushQueued => 'Sending city list to Apple Watch…';

  @override
  String get weatherPushConfirmed =>
      'City list delivered to Apple Watch. Check the Weather app on your Watch.';

  @override
  String get weatherPushRejected =>
      'The city list was rejected. Check names, coordinates, duplicates, and IANA time zones.';

  @override
  String get weatherPushUnavailable =>
      'Connect your Apple Watch and try again.';

  @override
  String get weatherPushFailed =>
      'The city list could not be delivered to Apple Watch.';

  @override
  String get weatherSaveFailed => 'The city list could not be saved.';

  @override
  String get weatherClearWatchTitle => 'Clear Watch city list?';

  @override
  String get weatherClearWatchMessage =>
      'This sends an empty city list so the Watch Weather app has no saved cities after syncing.';

  @override
  String get weatherClearWatchAction => 'Clear Watch List';

  @override
  String get weatherSearchCity => 'Search offline city catalog';

  @override
  String get weatherSearchNoResults => 'No matching cities found.';

  @override
  String get weatherCityDataSource =>
      '100% offline city search using bundled GeoNames data (CC BY 4.0). Searches stay on this device.';

  @override
  String updateErrorWithDomain(String domain, String code) {
    return '$domain (error $code)';
  }

  @override
  String updateErrorCode(String code) {
    return 'Update error $code';
  }

  @override
  String get updateErrorHintCatalogDownload =>
      'Apple Watch could not download Apple’s update catalog. Connect your Apple Watch to Wi-Fi, verify internet access, and check again.';

  @override
  String get updateErrorHintCompanionVersion =>
      'This watchOS update requires a newer companion compatibility version before it can be installed. Update the companion bridge app and try again.';

  @override
  String get updateErrorHintMobileAssetNetwork =>
      'The update download was interrupted or timed out. Connect your Apple Watch to a stable Wi-Fi network, keep it on its charger, and try again.';

  @override
  String updateRebootingStatus(String version) {
    return 'Watch is restarting to finish installing watchOS $version — keep Watch on charger and nearby.';
  }

  @override
  String get updateResetCheckpoint => 'Clear & Re-check Update';

  @override
  String get updateResetCheckpointTitle => 'Clear Pending Update State?';

  @override
  String get updateResetCheckpointConfirm =>
      'Only continue if the update did not start on your Apple Watch. Do not tap this if your Watch is currently showing the Apple logo or an installation progress ring.';

  @override
  String get updateChecklist =>
      'Before updating: place your Apple Watch on its charger with at least 50% battery, connect your Watch to Wi-Fi for faster download, and unlock your Watch if prompted.';
}
