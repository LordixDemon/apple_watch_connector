import 'dart:async';

import 'package:flutter/foundation.dart';
import 'package:flutter/widgets.dart';
import 'package:flutter_localizations/flutter_localizations.dart';
import 'package:intl/intl.dart' as intl;

import 'app_localizations_en.dart';
import 'app_localizations_ko.dart';
import 'app_localizations_ru.dart';
import 'app_localizations_zh.dart';

// ignore_for_file: type=lint

/// Callers can lookup localized strings with an instance of AppLocalizations
/// returned by `AppLocalizations.of(context)`.
///
/// Applications need to include `AppLocalizations.delegate()` in their app's
/// `localizationDelegates` list, and the locales they support in the app's
/// `supportedLocales` list. For example:
///
/// ```dart
/// import 'generated/app_localizations.dart';
///
/// return MaterialApp(
///   localizationsDelegates: AppLocalizations.localizationsDelegates,
///   supportedLocales: AppLocalizations.supportedLocales,
///   home: MyApplicationHome(),
/// );
/// ```
///
/// ## Update pubspec.yaml
///
/// Please make sure to update your pubspec.yaml to include the following
/// packages:
///
/// ```yaml
/// dependencies:
///   # Internationalization support.
///   flutter_localizations:
///     sdk: flutter
///   intl: any # Use the pinned version from flutter_localizations
///
///   # Rest of dependencies
/// ```
///
/// ## iOS Applications
///
/// iOS applications define key application metadata, including supported
/// locales, in an Info.plist file that is built into the application bundle.
/// To configure the locales supported by your app, you’ll need to edit this
/// file.
///
/// First, open your project’s ios/Runner.xcworkspace Xcode workspace file.
/// Then, in the Project Navigator, open the Info.plist file under the Runner
/// project’s Runner folder.
///
/// Next, select the Information Property List item, select Add Item from the
/// Editor menu, then select Localizations from the pop-up menu.
///
/// Select and expand the newly-created Localizations item then, for each
/// locale your application supports, add a new item and select the locale
/// you wish to add from the pop-up menu in the Value field. This list should
/// be consistent with the languages listed in the AppLocalizations.supportedLocales
/// property.
abstract class AppLocalizations {
  AppLocalizations(String locale)
    : localeName = intl.Intl.canonicalizedLocale(locale.toString());

  final String localeName;

  static AppLocalizations of(BuildContext context) {
    return Localizations.of<AppLocalizations>(context, AppLocalizations)!;
  }

  static const LocalizationsDelegate<AppLocalizations> delegate =
      _AppLocalizationsDelegate();

  /// A list of this localizations delegate along with the default localizations
  /// delegates.
  ///
  /// Returns a list of localizations delegates containing this delegate along with
  /// GlobalMaterialLocalizations.delegate, GlobalCupertinoLocalizations.delegate,
  /// and GlobalWidgetsLocalizations.delegate.
  ///
  /// Additional delegates can be added by appending to this list in
  /// MaterialApp. This list does not have to be used at all if a custom list
  /// of delegates is preferred or required.
  static const List<LocalizationsDelegate<dynamic>> localizationsDelegates =
      <LocalizationsDelegate<dynamic>>[
        delegate,
        GlobalMaterialLocalizations.delegate,
        GlobalCupertinoLocalizations.delegate,
        GlobalWidgetsLocalizations.delegate,
      ];

  /// A list of this localizations delegate's supported locales.
  static const List<Locale> supportedLocales = <Locale>[
    Locale('en'),
    Locale('ko'),
    Locale('ru'),
    Locale('zh'),
  ];

  /// No description provided for @notificationImages.
  ///
  /// In en, this message translates to:
  /// **'Include Images & Stickers'**
  String get notificationImages;

  /// No description provided for @nowPlayingEnabled.
  ///
  /// In en, this message translates to:
  /// **'Now Playing controls'**
  String get nowPlayingEnabled;

  /// No description provided for @weatherMapsCompass.
  ///
  /// In en, this message translates to:
  /// **'Weather, Maps and Compass'**
  String get weatherMapsCompass;

  /// No description provided for @bluetoothAdapter.
  ///
  /// In en, this message translates to:
  /// **'Bluetooth Adapter'**
  String get bluetoothAdapter;

  /// No description provided for @bluetoothController.
  ///
  /// In en, this message translates to:
  /// **'Bluetooth controller'**
  String get bluetoothController;

  /// No description provided for @refreshBluetoothAdapters.
  ///
  /// In en, this message translates to:
  /// **'Refresh Adapters'**
  String get refreshBluetoothAdapters;

  /// No description provided for @bluetoothAdaptersLoading.
  ///
  /// In en, this message translates to:
  /// **'Looking for Bluetooth adapters…'**
  String get bluetoothAdaptersLoading;

  /// No description provided for @bluetoothAdaptersEmpty.
  ///
  /// In en, this message translates to:
  /// **'No Bluetooth adapters found. Connect an adapter and refresh the list.'**
  String get bluetoothAdaptersEmpty;

  /// No description provided for @bluetoothAdapterChoiceHint.
  ///
  /// In en, this message translates to:
  /// **'Choose an adapter for your Watch. Your choice is saved for future connections.'**
  String get bluetoothAdapterChoiceHint;

  /// No description provided for @bluetoothAdapterDisconnectHint.
  ///
  /// In en, this message translates to:
  /// **'Disconnect your Watch before changing the Bluetooth adapter.'**
  String get bluetoothAdapterDisconnectHint;

  /// No description provided for @bluetoothAdapterMissing.
  ///
  /// In en, this message translates to:
  /// **'Saved adapter unavailable'**
  String get bluetoothAdapterMissing;

  /// No description provided for @bluetoothAdapterMissingHint.
  ///
  /// In en, this message translates to:
  /// **'Reconnect your saved adapter or choose another one. Your Watch pairing is preserved.'**
  String get bluetoothAdapterMissingHint;

  /// No description provided for @bluetoothAdapterDiscoveryFailed.
  ///
  /// In en, this message translates to:
  /// **'Could not read Bluetooth adapters. Check that BlueZ is running, then refresh the list.'**
  String get bluetoothAdapterDiscoveryFailed;

  /// No description provided for @bluetoothAdapterSaveFailed.
  ///
  /// In en, this message translates to:
  /// **'Could not read or save the adapter preference. Check access to the application state folder, then select an adapter again.'**
  String get bluetoothAdapterSaveFailed;

  /// No description provided for @bluetoothAdapterSaved.
  ///
  /// In en, this message translates to:
  /// **'Bluetooth adapter saved.'**
  String get bluetoothAdapterSaved;

  /// No description provided for @opticalScanTitle.
  ///
  /// In en, this message translates to:
  /// **'Pair Apple Watch'**
  String get opticalScanTitle;

  /// No description provided for @opticalPairWithCamera.
  ///
  /// In en, this message translates to:
  /// **'Pair with Camera'**
  String get opticalPairWithCamera;

  /// No description provided for @opticalScanHint.
  ///
  /// In en, this message translates to:
  /// **'Keep the pairing animation inside the frame, then tap Scan. Hold your phone steady while it reads the code.'**
  String get opticalScanHint;

  /// No description provided for @opticalScan.
  ///
  /// In en, this message translates to:
  /// **'Scan'**
  String get opticalScan;

  /// No description provided for @opticalNoMatch.
  ///
  /// In en, this message translates to:
  /// **'No pairing animation found. Point the camera at your Watch and try again.'**
  String get opticalNoMatch;

  /// No description provided for @opticalRecognizedTitle.
  ///
  /// In en, this message translates to:
  /// **'Apple Watch Found'**
  String get opticalRecognizedTitle;

  /// No description provided for @opticalRecognizedDetail.
  ///
  /// In en, this message translates to:
  /// **'Pairing code recognized for {name}. Bluetooth authentication is the next step.'**
  String opticalRecognizedDetail(String name);

  /// No description provided for @opticalReplaceDetail.
  ///
  /// In en, this message translates to:
  /// **'Code recognized for {name}. Your Watch must be waiting for a new pair. The previous encrypted pair will be backed up before replacement.'**
  String opticalReplaceDetail(String name);

  /// No description provided for @opticalReplacePair.
  ///
  /// In en, this message translates to:
  /// **'Replace Saved Pair'**
  String get opticalReplacePair;

  /// No description provided for @opticalStartPairing.
  ///
  /// In en, this message translates to:
  /// **'Pair Watch'**
  String get opticalStartPairing;

  /// No description provided for @opticalAnalyzedFrames.
  ///
  /// In en, this message translates to:
  /// **'{count} frames analyzed'**
  String opticalAnalyzedFrames(int count);

  /// No description provided for @opticalPairingLab.
  ///
  /// In en, this message translates to:
  /// **'Optical Pairing Lab'**
  String get opticalPairingLab;

  /// No description provided for @opticalCaptureHint.
  ///
  /// In en, this message translates to:
  /// **'Keep the pairing animation inside the frame. Capture a short sample to test the optical decoder. Recognition is not yet enabled. The sample is deleted when you leave this screen.'**
  String get opticalCaptureHint;

  /// No description provided for @opticalCameraError.
  ///
  /// In en, this message translates to:
  /// **'Camera capture failed. Check camera permission and try again.'**
  String get opticalCameraError;

  /// No description provided for @opticalFrames.
  ///
  /// In en, this message translates to:
  /// **'{count} frames captured'**
  String opticalFrames(int count);

  /// No description provided for @opticalCapture.
  ///
  /// In en, this message translates to:
  /// **'Capture Sample'**
  String get opticalCapture;

  /// No description provided for @opticalRetry.
  ///
  /// In en, this message translates to:
  /// **'Try Again'**
  String get opticalRetry;

  /// No description provided for @opticalStopCapture.
  ///
  /// In en, this message translates to:
  /// **'Stop Capture'**
  String get opticalStopCapture;

  /// No description provided for @backendFeatures.
  ///
  /// In en, this message translates to:
  /// **'Available Features'**
  String get backendFeatures;

  /// No description provided for @backendFeaturesHint.
  ///
  /// In en, this message translates to:
  /// **'Availability describes this backend\'s implemented services. A connection does not guarantee every watchOS feature, device or firmware version is supported.'**
  String get backendFeaturesHint;

  /// No description provided for @backendFeaturesUnknown.
  ///
  /// In en, this message translates to:
  /// **'Feature capabilities have not been received from the connection service yet.'**
  String get backendFeaturesUnknown;

  /// No description provided for @featureNotSupported.
  ///
  /// In en, this message translates to:
  /// **'Not supported yet'**
  String get featureNotSupported;

  /// No description provided for @phoneFindFeature.
  ///
  /// In en, this message translates to:
  /// **'Find Phone'**
  String get phoneFindFeature;

  /// Dismiss an informational dialog.
  ///
  /// In en, this message translates to:
  /// **'OK'**
  String get ok;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Right wrist'**
  String get rightWrist;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Rotate screen 180°'**
  String get rotateScreen180;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'24-hour time'**
  String get message24Hourtime;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Ready to connect'**
  String get readyToConnect;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Workout'**
  String get workout;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Activity'**
  String get activity;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Heart Rate'**
  String get heartRate;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Music'**
  String get music;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Messages'**
  String get messages;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Phone'**
  String get phone;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Weather'**
  String get weather;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Maps'**
  String get maps;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Battery'**
  String get battery;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'72 bpm'**
  String get message72Bpm;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'+21° Sunny'**
  String get message21Sunny;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Compass'**
  String get compass;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'124° SE • 182 m'**
  String get message124Se182M;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Outdoor Run'**
  String get outdoorRun;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Now Playing'**
  String get nowPlaying;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Calendar'**
  String get calendar;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Meeting at 19:30'**
  String get meetingAt1930;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Custom'**
  String get custom;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Imported'**
  String get imported;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'{value0} GB'**
  String gb(String value0);

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'{value0} MB'**
  String mb(String value0);

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'{value0} KB'**
  String kb(String value0);

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'{value0} B'**
  String b(String value0);

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Discover'**
  String get discover;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'WATCH COMPANION'**
  String get newInWatchos11;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Apple Watch Companion'**
  String get appleWatchUltra2OnAndroid;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Connect your Apple Watch using your phone or desktop. See Available Features in My Watch for the services implemented by your connection backend.'**
  String get syncNotificationsCallsWorkoutsAndWatchFacesWithYour;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'GUIDES & TIPS'**
  String get guidesTips;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Gestures & Controls'**
  String get gesturesControls;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Double Tap, Digital Crown, and Action Button'**
  String get doubleTapDigitalCrownAndActionButton;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Notification Mirroring'**
  String get notificationMirroring;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Choose which apps mirror alerts to your watch'**
  String get setUpSmsCallsAndMessagingApps;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'RESOURCES'**
  String get resources;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'HAL Support & Diagnostics'**
  String get halSupportDiagnostics;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Apple Watch Controls'**
  String get appleWatchUltra2Controls;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Use Double Tap, the Digital Crown, and the Action button (Ultra models).'**
  String get useDoubleTapTheDigitalCrownAndTheOrange;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'ESSENTIAL GESTURES'**
  String get essentialGestures;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Double Tap'**
  String get doubleTap;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Tap your index finger and thumb together twice to answer a call, stop a timer, or scroll the Smart Stack.'**
  String get tapYourIndexFingerAndThumbTogetherTwiceTo;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Turn to scroll through lists and zoom, or press to return to the watch face.'**
  String get turnToScrollThroughListsAndZoomOrPress;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Orange Action Button'**
  String get orangeActionButton;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Start a workout, mark a waypoint, or hold to activate the 86 dB siren.'**
  String get startAWorkoutMarkAWaypointOrHoldTo;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Water Lock'**
  String get waterLock;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Prevents accidental touches in water. Use the Digital Crown to unlock the screen and eject water.'**
  String get preventsAccidentalTouchesInWaterUseTheDigitalCrown;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Face Gallery'**
  String get faceGallery;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'SAVE'**
  String get save;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Reset'**
  String get reset;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Night Mode'**
  String get nightMode;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'BEZEL STYLE'**
  String get bezelStyle;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Seconds'**
  String get seconds;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Export .watchface Package'**
  String get exportWatchfacePackage;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Cancel'**
  String get cancel;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Top Subdial'**
  String get topSubdial;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Top Left'**
  String get topLeft;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Top Right'**
  String get topRight;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Center'**
  String get center;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Bottom Left'**
  String get bottomLeft;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Bottom Right'**
  String get bottomRight;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Bottom Subdial'**
  String get bottomSubdial;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Bezel'**
  String get bezel;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Import'**
  String get import;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'My Watch'**
  String get myWatch;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'About'**
  String get about;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'General'**
  String get general;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Name'**
  String get name;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Model'**
  String get model;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Model Number'**
  String get modelNumber;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Case'**
  String get watchCase;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'watchOS Version'**
  String get watchosVersion;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Serial Number'**
  String get serialNumber;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Network Addresses'**
  String get networkAddresses;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Wi-Fi Address'**
  String get wiFiAddress;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Storage'**
  String get storage;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Available'**
  String get available;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Songs'**
  String get songs;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Photos'**
  String get photos;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'User Apps'**
  String get userApps;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'ACTION'**
  String get action;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Stopwatch'**
  String get stopwatch;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Backtrack'**
  String get backtrack;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Flashlight'**
  String get flashlight;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Hold for Siren'**
  String get holdForSiren;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'{value0} • Version {value1}'**
  String version(String value0, String value1);

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'BRIGHTNESS'**
  String get brightness;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'TEXT SIZE'**
  String get textSize;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Bold Text'**
  String get boldText;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Wake on Wrist Raise'**
  String get wakeOnWristRaise;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Wake Duration'**
  String get wakeDuration;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'FALL DETECTION'**
  String get fallDetection;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'CRASH DETECTION'**
  String get crashDetection;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Software Update'**
  String get softwareUpdate;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Orientation & Time'**
  String get orientationTime;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Left wrist'**
  String get leftWrist;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Not received'**
  String get notReceived;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Background App Refresh'**
  String get backgroundAppRefresh;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'On'**
  String get on;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Off'**
  String get off;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Airplane Mode'**
  String get airplaneMode;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Activity & Health'**
  String get activityHealth;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'No health data received from the watch yet.'**
  String get noHealthDataReceivedFromTheWatchYet;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'WATCH MEASUREMENTS'**
  String get watchMeasurements;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'bpm'**
  String get bpm;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Steps'**
  String get steps;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'{value0} km'**
  String km(String value0);

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Move'**
  String get move;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'{value0} / {value1} kcal'**
  String kcal(String value0, String value1);

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Exercise'**
  String get exercise;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'{value0} / {value1} min'**
  String min(String value0, String value1);

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Stand'**
  String get stand;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'{value0} / {value1} hr'**
  String hr(String value0, String value1);

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'ACTIVITY RINGS'**
  String get activityRings;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Stand Reminders'**
  String get standReminders;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Reminds you to stand and move 10 minutes before the end of each hour.'**
  String get remindsYouToStandAndMove10MinutesBefore;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Daily Coaching'**
  String get dailyCoaching;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Goal Completions'**
  String get goalCompletions;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'HEART & BREATHING'**
  String get heartBreathing;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'High Heart Rate Notifications'**
  String get highHeartRateNotifications;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'> {value0} bpm'**
  String bpm2(String value0);

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Low Heart Rate Notifications'**
  String get lowHeartRateNotifications;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'< {value0} bpm'**
  String bpm3(String value0);

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Blood Oxygen'**
  String get bloodOxygen;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Sleep Tracking'**
  String get sleepTracking;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'All Watches'**
  String get allWatches;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Connected'**
  String get connected;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Disconnected'**
  String get disconnected;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Notifications'**
  String get notifications;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'INSTALLED ON APPLE WATCH'**
  String get installedOnAppleWatch;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Installed'**
  String get installed;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Hidden'**
  String get hidden;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Notification Indicator'**
  String get notificationIndicator;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Notification Privacy'**
  String get notificationPrivacy;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'MIRROR PHONE ALERTS'**
  String get mirrorPhoneAlerts;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Mail'**
  String get mail;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Send Test Notification'**
  String get sendTestNotification;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Test Message'**
  String get testMessage;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Unlock with Phone'**
  String get unlockWithPhone;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'WRIST DETECTION'**
  String get wristDetection;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Checking for updates…'**
  String get checkingForUpdates;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Your Apple Watch software is up to date.'**
  String get yourAppleWatchSoftwareIsUpToDate;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Check Again'**
  String get checkAgain;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'ALERT VOLUME'**
  String get alertVolume;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Silent Mode'**
  String get silentMode;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Haptic Alerts'**
  String get hapticAlerts;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Prominent'**
  String get prominent;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Crown Haptics'**
  String get crownHaptics;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'System Haptics'**
  String get systemHaptics;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Cover to Mute'**
  String get coverToMute;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'WATCH STORAGE'**
  String get watchStorage;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Reclaimable'**
  String get reclaimable;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Purgeable Data'**
  String get purgeableData;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'WATCH CONTENT'**
  String get watchContent;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Pair Apple Watch'**
  String get pairAppleWatch;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Always-On Display'**
  String get alwaysOnDisplay;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Exclusive Apple Watch Ultra faces with a customizable bezel, Night Mode, and 8 complications.'**
  String get exclusiveAppleWatchUltraFacesWithACustomizableBezel;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Modular'**
  String get modular;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Large information blocks and graphs for data at a glance.'**
  String get largeInformationBlocksAndGraphsForDataAtA;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Classic'**
  String get classic;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Traditional analog faces with Roman and Arabic numerals.'**
  String get traditionalAnalogFacesWithRomanAndArabicNumerals;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Infograph & Astronomy'**
  String get infographAstronomy;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Detailed astronomical and weather displays.'**
  String get detailedAstronomicalAndWeatherDisplays;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Activity & Nike'**
  String get activityNike;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Activity rings, workouts, and sports metrics.'**
  String get activityRingsWorkoutsAndSportsMetrics;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Wayfinder Alpine'**
  String get wayfinderAlpine;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Wayfinder Night Mode'**
  String get wayfinderNightMode;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Modular Duo'**
  String get modularDuo;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Modular Multicolor'**
  String get modularMulticolor;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'California'**
  String get california;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'California Ocean'**
  String get californiaOcean;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Chronograph Pro'**
  String get chronographPro;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Infograph'**
  String get infograph;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Solar Dial'**
  String get solarDial;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Activity Analog'**
  String get activityAnalog;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Modular Ultra'**
  String get modularUltra;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Activity Digital'**
  String get activityDigital;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Collection received from the watch.'**
  String get collectionReceivedFromTheWatch;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Connection changed. Refresh again.'**
  String get connectionChangedRefreshAgain;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Waiting for the watch face collection…'**
  String get waitingForTheWatchFaceCollection;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Request not sent. Check the connection.'**
  String get requestNotSentCheckTheConnection;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'New collection not received yet. Refresh again.'**
  String get newCollectionNotReceivedYetRefreshAgain;

  /// Heading when the watch face collection size is unknown.
  ///
  /// In en, this message translates to:
  /// **'My Faces'**
  String get myFaces;

  /// Heading with the size of the complete watch face collection.
  ///
  /// In en, this message translates to:
  /// **'{count, plural, =0{My Faces · 0} =1{My Faces · 1} other{My Faces · {count}}}'**
  String myFacesCount(int count);

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Collection not received yet'**
  String get collectionNotReceivedYet;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Partial collection received'**
  String get partialCollectionReceived;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Collection is empty'**
  String get collectionIsEmpty;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Face {value0}'**
  String face(String value0);

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Selected on watch'**
  String get selectedOnWatch;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Create Copy'**
  String get createCopy;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Refresh from Watch'**
  String get refreshFromWatch;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Enable'**
  String get enable;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Disable'**
  String get disable;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Command sent. Waiting for the watch result.'**
  String get commandSentWaitingForTheWatchResult;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Command not sent. Check the connection.'**
  String get commandNotSentCheckTheConnection;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'WATCH SETTINGS'**
  String get watchSettings;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Values come from watch messages. “Not received” means the watch has not reported this setting yet.'**
  String get valuesComeFromWatchMessagesNotReceivedMeansThe;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Connect your watch to change settings.'**
  String get connectYourWatchToChangeSettings;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Stop not confirmed'**
  String get stopNotConfirmed;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Could not open flashlight permission'**
  String get couldNotOpenFlashlightPermission;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Phone service unavailable'**
  String get phoneServiceUnavailable;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Alert status is stale'**
  String get alertStatusIsStale;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Flashlight is on'**
  String get flashlightIsOn;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Sound and flashlight are on'**
  String get soundAndFlashlightAreOn;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Sound alert started'**
  String get soundAlertStarted;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Last alert did not start'**
  String get lastAlertDidNotStart;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Request had no sound or flashlight'**
  String get requestHadNoSoundOrFlashlight;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Alert stopped'**
  String get alertStopped;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'No alert is running'**
  String get noAlertIsRunning;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Find Phone from Watch'**
  String get findPhoneFromWatch;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Local APK Test'**
  String get localApkTest;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Stopping…'**
  String get stopping;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Stop Alert'**
  String get stopAlert;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Camera permission is required to find your phone with the flashlight.'**
  String get cameraPermissionIsRequiredToFindYourPhoneWith;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Allow Flashlight'**
  String get allowFlashlight;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'INCLINE 42°'**
  String get incline42;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'NORTH 124°'**
  String get north124;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'182 M'**
  String get message182M;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'ACTIVITY'**
  String get activity2;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'620 / 800 KCAL'**
  String get message620800Kcal;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'TODAY'**
  String get today;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'19:30 MEETING'**
  String get message1930Meeting;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Watch Sync'**
  String get watchSync;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'72 BPM • 5 min ago'**
  String get message72Bpm5Minago;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'The watch has not replied yet. Refresh again.'**
  String get theWatchHasNotRepliedYetRefreshAgain;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Data updated'**
  String get dataUpdated;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Could not send request'**
  String get couldNotSendRequest;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'No watch data yet'**
  String get noWatchDataYet;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'{value0} · {value1}:{value2}:{value3}'**
  String telemetryStatusTime(
    String value0,
    String value1,
    String value2,
    String value3,
  );

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'charging unknown'**
  String get chargingUnknown;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'charging'**
  String get charging;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'not charging'**
  String get notCharging;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Battery: —'**
  String get battery2;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'{value0}: {value1}% · {value2}'**
  String batteryReading(String value0, String value1, String value2);

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'No connection to watch'**
  String get noConnectionToWatch;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Waiting for watch reply…'**
  String get waitingForWatchReply;

  /// Application UI text.
  ///
  /// In en, this message translates to:
  /// **'Refresh Data'**
  String get refreshData;

  /// Application UI label.
  ///
  /// In en, this message translates to:
  /// **'Updated'**
  String get updated;

  /// Application UI label.
  ///
  /// In en, this message translates to:
  /// **'Data is stale'**
  String get dataIsStale;

  /// Application UI label.
  ///
  /// In en, this message translates to:
  /// **'Battery'**
  String get battery3;

  /// Application UI label.
  ///
  /// In en, this message translates to:
  /// **'Last battery'**
  String get lastBattery;

  /// Application UI label.
  ///
  /// In en, this message translates to:
  /// **'LIVE'**
  String get live;

  /// Application UI label.
  ///
  /// In en, this message translates to:
  /// **'Bluetooth'**
  String get bluetooth;

  /// Application UI label.
  ///
  /// In en, this message translates to:
  /// **'Wi-Fi'**
  String get wiFi;

  /// Application UI label.
  ///
  /// In en, this message translates to:
  /// **'Digital Crown'**
  String get digitalCrown;

  /// Application UI label.
  ///
  /// In en, this message translates to:
  /// **'Apple Watch'**
  String get appleWatch;

  /// Application UI label.
  ///
  /// In en, this message translates to:
  /// **'Watch'**
  String get watch;

  /// Application UI label.
  ///
  /// In en, this message translates to:
  /// **'Ultra'**
  String get ultra;

  /// Application UI label.
  ///
  /// In en, this message translates to:
  /// **'Wayfinder'**
  String get wayfinder;

  /// Application UI label.
  ///
  /// In en, this message translates to:
  /// **'Ultra Modular'**
  String get ultraModular;

  /// Application UI label.
  ///
  /// In en, this message translates to:
  /// **'Ultra Modular Trail'**
  String get ultraModularTrail;

  /// Application UI label.
  ///
  /// In en, this message translates to:
  /// **'Nike Bounce Volt'**
  String get nikeBounceVolt;

  /// Application UI label.
  ///
  /// In en, this message translates to:
  /// **'Apple Music'**
  String get appleMusic;

  /// Application UI label.
  ///
  /// In en, this message translates to:
  /// **'Apple Account'**
  String get appleAccount;

  /// No description provided for @watchConnection.
  ///
  /// In en, this message translates to:
  /// **'Watch connection'**
  String get watchConnection;

  /// No description provided for @savedWatch.
  ///
  /// In en, this message translates to:
  /// **'Saved watch'**
  String get savedWatch;

  /// No description provided for @noPairedWatch.
  ///
  /// In en, this message translates to:
  /// **'No paired watch'**
  String get noPairedWatch;

  /// No description provided for @noPairedWatchHint.
  ///
  /// In en, this message translates to:
  /// **'Keep your watch nearby and put it in pairing mode to begin.'**
  String get noPairedWatchHint;

  /// No description provided for @bridgeUnavailable.
  ///
  /// In en, this message translates to:
  /// **'Bridge is unavailable'**
  String get bridgeUnavailable;

  /// No description provided for @bridgeUnavailableHint.
  ///
  /// In en, this message translates to:
  /// **'Install the matching Bridge backend to connect your watch.'**
  String get bridgeUnavailableHint;

  /// No description provided for @identityLoading.
  ///
  /// In en, this message translates to:
  /// **'Reading saved pairing…'**
  String get identityLoading;

  /// No description provided for @identityReadError.
  ///
  /// In en, this message translates to:
  /// **'The saved pairing is unavailable. Check diagnostics before starting a new pair.'**
  String get identityReadError;

  /// No description provided for @connectWatch.
  ///
  /// In en, this message translates to:
  /// **'Connect'**
  String get connectWatch;

  /// No description provided for @disconnectWatch.
  ///
  /// In en, this message translates to:
  /// **'Disconnect'**
  String get disconnectWatch;

  /// No description provided for @connectionConnecting.
  ///
  /// In en, this message translates to:
  /// **'Connecting…'**
  String get connectionConnecting;

  /// No description provided for @connectionStopping.
  ///
  /// In en, this message translates to:
  /// **'Disconnecting…'**
  String get connectionStopping;

  /// No description provided for @connectionPermissions.
  ///
  /// In en, this message translates to:
  /// **'Allow Bluetooth access'**
  String get connectionPermissions;

  /// No description provided for @resumeWatchSetup.
  ///
  /// In en, this message translates to:
  /// **'Continue setup'**
  String get resumeWatchSetup;

  /// No description provided for @finishWatchSetup.
  ///
  /// In en, this message translates to:
  /// **'Finish setup'**
  String get finishWatchSetup;

  /// No description provided for @watchStillSettingUp.
  ///
  /// In en, this message translates to:
  /// **'My watch still shows setup'**
  String get watchStillSettingUp;

  /// No description provided for @resumeWatchSync.
  ///
  /// In en, this message translates to:
  /// **'Resume synchronization'**
  String get resumeWatchSync;

  /// No description provided for @resumeWatchSyncHint.
  ///
  /// In en, this message translates to:
  /// **'Use this only if your watch still displays setup. If its watch face is visible, finish setup instead.'**
  String get resumeWatchSyncHint;

  /// No description provided for @confirmWatchFace.
  ///
  /// In en, this message translates to:
  /// **'The watch face is visible'**
  String get confirmWatchFace;

  /// No description provided for @confirmWatchFaceHint.
  ///
  /// In en, this message translates to:
  /// **'Confirm only after your watch shows its watch face. The current setup connection will be stopped safely.'**
  String get confirmWatchFaceHint;

  /// No description provided for @confirmWatchFaceQuestion.
  ///
  /// In en, this message translates to:
  /// **'Does your watch show its watch face?'**
  String get confirmWatchFaceQuestion;

  /// No description provided for @confirmWatchFaceDetail.
  ///
  /// In en, this message translates to:
  /// **'This saves normal connection mode for the current activated pair.'**
  String get confirmWatchFaceDetail;

  /// No description provided for @connectionRequestAccepted.
  ///
  /// In en, this message translates to:
  /// **'Request accepted. Waiting for the watch…'**
  String get connectionRequestAccepted;

  /// No description provided for @connectionRequestRejected.
  ///
  /// In en, this message translates to:
  /// **'Request not accepted. Check the current connection and diagnostics.'**
  String get connectionRequestRejected;

  /// No description provided for @connectionPermissionRequired.
  ///
  /// In en, this message translates to:
  /// **'Allow Bluetooth access, then try again.'**
  String get connectionPermissionRequired;

  /// No description provided for @connectionBusy.
  ///
  /// In en, this message translates to:
  /// **'A connection or setup operation is already running.'**
  String get connectionBusy;

  /// No description provided for @syncCurrentWifi.
  ///
  /// In en, this message translates to:
  /// **'Send phone Wi-Fi network'**
  String get syncCurrentWifi;

  /// No description provided for @wifiReceiptHint.
  ///
  /// In en, this message translates to:
  /// **'The network is queued for delivery. Verify it in Settings → Wi-Fi on your watch.'**
  String get wifiReceiptHint;

  /// No description provided for @watchDiagnostics.
  ///
  /// In en, this message translates to:
  /// **'Connection diagnostics'**
  String get watchDiagnostics;

  /// No description provided for @bridgeJournal.
  ///
  /// In en, this message translates to:
  /// **'Bridge journal'**
  String get bridgeJournal;

  /// No description provided for @copyBridgeJournal.
  ///
  /// In en, this message translates to:
  /// **'Copy journal'**
  String get copyBridgeJournal;

  /// No description provided for @journalCopied.
  ///
  /// In en, this message translates to:
  /// **'Journal copied'**
  String get journalCopied;

  /// No description provided for @advancedConnectionTools.
  ///
  /// In en, this message translates to:
  /// **'Advanced connection tools'**
  String get advancedConnectionTools;

  /// No description provided for @stockBondAudit.
  ///
  /// In en, this message translates to:
  /// **'Audit system Bluetooth bond'**
  String get stockBondAudit;

  /// No description provided for @stockBondImport.
  ///
  /// In en, this message translates to:
  /// **'Import system Bluetooth bond'**
  String get stockBondImport;

  /// No description provided for @stockIdentityAlignment.
  ///
  /// In en, this message translates to:
  /// **'Align system Bluetooth identity'**
  String get stockIdentityAlignment;

  /// No description provided for @stockReconnectProbe.
  ///
  /// In en, this message translates to:
  /// **'Test system reconnect'**
  String get stockReconnectProbe;

  /// No description provided for @advancedToolHint.
  ///
  /// In en, this message translates to:
  /// **'These tools require the connection to be stopped and system Bluetooth to be off.'**
  String get advancedToolHint;

  /// No description provided for @advancedToolQuestion.
  ///
  /// In en, this message translates to:
  /// **'Run this connection tool?'**
  String get advancedToolQuestion;

  /// No description provided for @advancedToolDetail.
  ///
  /// In en, this message translates to:
  /// **'The backend validates the saved pair and Bluetooth state before running.'**
  String get advancedToolDetail;

  /// No description provided for @pairingDiscovering.
  ///
  /// In en, this message translates to:
  /// **'Looking for a watch…'**
  String get pairingDiscovering;

  /// No description provided for @pairingConnecting.
  ///
  /// In en, this message translates to:
  /// **'Connecting to the discovered watch…'**
  String get pairingConnecting;

  /// No description provided for @pairingSecurity.
  ///
  /// In en, this message translates to:
  /// **'Establishing a secure pair…'**
  String get pairingSecurity;

  /// No description provided for @pairingActivation.
  ///
  /// In en, this message translates to:
  /// **'Activating with Apple…'**
  String get pairingActivation;

  /// No description provided for @pairingIds.
  ///
  /// In en, this message translates to:
  /// **'Connecting watch services…'**
  String get pairingIds;

  /// No description provided for @pairingRegistry.
  ///
  /// In en, this message translates to:
  /// **'Reading watch configuration…'**
  String get pairingRegistry;

  /// No description provided for @pairingConfiguring.
  ///
  /// In en, this message translates to:
  /// **'Applying watch settings…'**
  String get pairingConfiguring;

  /// No description provided for @pairingActivated.
  ///
  /// In en, this message translates to:
  /// **'Watch activated'**
  String get pairingActivated;

  /// No description provided for @pairingCheckWatch.
  ///
  /// In en, this message translates to:
  /// **'Initial synchronization sent. Check your watch.'**
  String get pairingCheckWatch;

  /// No description provided for @pairingVerifyReconnect.
  ///
  /// In en, this message translates to:
  /// **'Watch setup observed. Connection verification pending.'**
  String get pairingVerifyReconnect;

  /// No description provided for @pairingPaused.
  ///
  /// In en, this message translates to:
  /// **'Setup connection stopped'**
  String get pairingPaused;

  /// No description provided for @watchActivatedHint.
  ///
  /// In en, this message translates to:
  /// **'Activation is complete. Confirm below when your watch shows its watch face.'**
  String get watchActivatedHint;

  /// No description provided for @confirmWatchFaceActiveDetail.
  ///
  /// In en, this message translates to:
  /// **'This will disconnect the setup session safely and save normal connection mode for this activated pair.'**
  String get confirmWatchFaceActiveDetail;

  /// No description provided for @pairingSync.
  ///
  /// In en, this message translates to:
  /// **'Synchronizing watch setup…'**
  String get pairingSync;

  /// No description provided for @pairingVerified.
  ///
  /// In en, this message translates to:
  /// **'Watch setup complete'**
  String get pairingVerified;

  /// No description provided for @pairingFailed.
  ///
  /// In en, this message translates to:
  /// **'The setup session ended with an error. Check the journal.'**
  String get pairingFailed;

  /// No description provided for @pairingIdle.
  ///
  /// In en, this message translates to:
  /// **'No setup session is running.'**
  String get pairingIdle;

  /// No description provided for @pairingStarting.
  ///
  /// In en, this message translates to:
  /// **'Starting the watch session…'**
  String get pairingStarting;

  /// No description provided for @pairingPinHint.
  ///
  /// In en, this message translates to:
  /// **'Enter the six-digit code displayed on your watch.'**
  String get pairingPinHint;

  /// No description provided for @pairingCheckingCode.
  ///
  /// In en, this message translates to:
  /// **'Checking the watch code…'**
  String get pairingCheckingCode;

  /// No description provided for @pairingCodeVerifiedBondPending.
  ///
  /// In en, this message translates to:
  /// **'Watch code verified. Bluetooth bonding is not available in this build yet.'**
  String get pairingCodeVerifiedBondPending;

  /// No description provided for @macosPairingBootstrapRestricted.
  ///
  /// In en, this message translates to:
  /// **'macOS restricts the Bluetooth channel required for watch pairing. See Diagnostics for details.'**
  String get macosPairingBootstrapRestricted;

  /// No description provided for @windowsPairingBootstrapRestricted.
  ///
  /// In en, this message translates to:
  /// **'Bluetooth discovery and connection are available. Windows does not expose the channel required for Apple Watch pairing in this build.'**
  String get windowsPairingBootstrapRestricted;

  /// No description provided for @windowsRawHciRequired.
  ///
  /// In en, this message translates to:
  /// **'Full Watch pairing requires the bundled protocol runtime and signed UsbDk 1.0.21. Version 1.0.22 is blocked because it can crash Windows. Select a USB Bluetooth adapter; it is reserved for the Watch during the session.'**
  String get windowsRawHciRequired;

  /// No description provided for @sendWatchPin.
  ///
  /// In en, this message translates to:
  /// **'Send code'**
  String get sendWatchPin;

  /// No description provided for @pairingCodeOnlyHint.
  ///
  /// In en, this message translates to:
  /// **'On this computer, pair using the six-digit code shown on your watch.'**
  String get pairingCodeOnlyHint;

  /// No description provided for @findNearbyWatch.
  ///
  /// In en, this message translates to:
  /// **'Find a Watch'**
  String get findNearbyWatch;

  /// No description provided for @bluetoothLinkConnected.
  ///
  /// In en, this message translates to:
  /// **'Bluetooth link connected'**
  String get bluetoothLinkConnected;

  /// No description provided for @watchPairingUnavailable.
  ///
  /// In en, this message translates to:
  /// **'Watch pairing services are not available on this platform yet.'**
  String get watchPairingUnavailable;

  /// No description provided for @activationOwnerInput.
  ///
  /// In en, this message translates to:
  /// **'Apple requires owner confirmation'**
  String get activationOwnerInput;

  /// No description provided for @activationCredentialsHint.
  ///
  /// In en, this message translates to:
  /// **'Credentials are sent to Apple\'s activation service and are not saved by Companion.'**
  String get activationCredentialsHint;

  /// No description provided for @submitActivation.
  ///
  /// In en, this message translates to:
  /// **'Continue activation'**
  String get submitActivation;

  /// No description provided for @retryActivation.
  ///
  /// In en, this message translates to:
  /// **'Retry activation'**
  String get retryActivation;

  /// No description provided for @stopSetup.
  ///
  /// In en, this message translates to:
  /// **'Stop setup'**
  String get stopSetup;

  /// No description provided for @pairedIdentity.
  ///
  /// In en, this message translates to:
  /// **'Pairing ID'**
  String get pairedIdentity;

  /// No description provided for @hardwareIdentity.
  ///
  /// In en, this message translates to:
  /// **'Hardware identifier'**
  String get hardwareIdentity;

  /// No description provided for @systemBuild.
  ///
  /// In en, this message translates to:
  /// **'System build'**
  String get systemBuild;

  /// No description provided for @pendingWatchSetup.
  ///
  /// In en, this message translates to:
  /// **'This saved pair has not finished setup.'**
  String get pendingWatchSetup;

  /// No description provided for @oneWatchBackend.
  ///
  /// In en, this message translates to:
  /// **'The backend currently stores one pairing. A saved pair is retained when disconnected.'**
  String get oneWatchBackend;

  /// No description provided for @chooseDiscoveredWatch.
  ///
  /// In en, this message translates to:
  /// **'Choose a watch found nearby. Only supported setup advertisements are listed.'**
  String get chooseDiscoveredWatch;

  /// No description provided for @desktopCoreUnavailable.
  ///
  /// In en, this message translates to:
  /// **'The connection service could not start. See Diagnostics for details.'**
  String get desktopCoreUnavailable;

  /// No description provided for @manageWatchFaces.
  ///
  /// In en, this message translates to:
  /// **'Manage Watch Faces'**
  String get manageWatchFaces;

  /// No description provided for @nativeFaceChangesConfirmed.
  ///
  /// In en, this message translates to:
  /// **'Changes confirmed by the watch.'**
  String get nativeFaceChangesConfirmed;

  /// No description provided for @nativeFaceWaiting.
  ///
  /// In en, this message translates to:
  /// **'Waiting for the watch to confirm changes…'**
  String get nativeFaceWaiting;

  /// No description provided for @nativeFaceSaving.
  ///
  /// In en, this message translates to:
  /// **'Saving changes…'**
  String get nativeFaceSaving;

  /// No description provided for @nativeFaceRetry.
  ///
  /// In en, this message translates to:
  /// **'Retry'**
  String get nativeFaceRetry;

  /// No description provided for @nativeFaceEditPending.
  ///
  /// In en, this message translates to:
  /// **'Changes saved on this device. Waiting for the watch…'**
  String get nativeFaceEditPending;

  /// No description provided for @nativeFaceSaveFailed.
  ///
  /// In en, this message translates to:
  /// **'Changes could not be saved on this device. Keep this editor open and retry.'**
  String get nativeFaceSaveFailed;

  /// No description provided for @nativeFaceEditUncertain.
  ///
  /// In en, this message translates to:
  /// **'Changes are saved on this device, but the watch has not confirmed them. Retry to send them again.'**
  String get nativeFaceEditUncertain;

  /// No description provided for @nativeFaceRejected.
  ///
  /// In en, this message translates to:
  /// **'Changes were not sent. Refresh the collection and try again.'**
  String get nativeFaceRejected;

  /// No description provided for @nativeFaceUnknown.
  ///
  /// In en, this message translates to:
  /// **'The result is not confirmed. Refresh before making another change.'**
  String get nativeFaceUnknown;

  /// No description provided for @nativeFaceCustomization.
  ///
  /// In en, this message translates to:
  /// **'Customization'**
  String get nativeFaceCustomization;

  /// No description provided for @nativeFaceComplications.
  ///
  /// In en, this message translates to:
  /// **'Complications'**
  String get nativeFaceComplications;

  /// No description provided for @nativeFaceSetActive.
  ///
  /// In en, this message translates to:
  /// **'Set as Current Face'**
  String get nativeFaceSetActive;

  /// No description provided for @nativeFaceDelete.
  ///
  /// In en, this message translates to:
  /// **'Delete Watch Face'**
  String get nativeFaceDelete;

  /// No description provided for @nativeFaceDeleteQuestion.
  ///
  /// In en, this message translates to:
  /// **'Delete this watch face?'**
  String get nativeFaceDeleteQuestion;

  /// No description provided for @nativeFaceDeleteDetail.
  ///
  /// In en, this message translates to:
  /// **'The remaining faces will stay on the watch. The last face cannot be deleted.'**
  String get nativeFaceDeleteDetail;

  /// No description provided for @nativeFaceMoveEarlier.
  ///
  /// In en, this message translates to:
  /// **'Move Earlier'**
  String get nativeFaceMoveEarlier;

  /// No description provided for @nativeFaceMoveLater.
  ///
  /// In en, this message translates to:
  /// **'Move Later'**
  String get nativeFaceMoveLater;

  /// No description provided for @nativeFaceConfiguration.
  ///
  /// In en, this message translates to:
  /// **'Native Configuration'**
  String get nativeFaceConfiguration;

  /// No description provided for @nativeFaceApply.
  ///
  /// In en, this message translates to:
  /// **'Apply to Watch'**
  String get nativeFaceApply;

  /// No description provided for @nativeFaceValueHint.
  ///
  /// In en, this message translates to:
  /// **'Enter a JSON value. Strings must be quoted; numbers and booleans use JSON notation.'**
  String get nativeFaceValueHint;

  /// No description provided for @nativeFaceInvalidValue.
  ///
  /// In en, this message translates to:
  /// **'Invalid configuration value'**
  String get nativeFaceInvalidValue;

  /// No description provided for @nativeFaceConfigurationUnavailable.
  ///
  /// In en, this message translates to:
  /// **'Update Bridge and refresh the collection to load this face’s configuration.'**
  String get nativeFaceConfigurationUnavailable;

  /// No description provided for @nativeFaceFileSaved.
  ///
  /// In en, this message translates to:
  /// **'Watch face file saved'**
  String get nativeFaceFileSaved;

  /// No description provided for @nativeFaceFileError.
  ///
  /// In en, this message translates to:
  /// **'Could not open or save the watch face file'**
  String get nativeFaceFileError;

  /// No description provided for @nativeFaceResourceExportUnavailable.
  ///
  /// In en, this message translates to:
  /// **'This face may need photos or other resources. Export is unavailable until the complete native package can be read.'**
  String get nativeFaceResourceExportUnavailable;

  /// No description provided for @nativeFaceComplicationHint.
  ///
  /// In en, this message translates to:
  /// **'Choose a compatible complication from the watch\'s catalog or an existing face. Saved settings and native intents are preserved.'**
  String get nativeFaceComplicationHint;

  /// No description provided for @nativeFaceComplicationCatalogPartial.
  ///
  /// In en, this message translates to:
  /// **'Some descriptors are unavailable. Refresh the collection to update compatible choices.'**
  String get nativeFaceComplicationCatalogPartial;

  /// No description provided for @nativeFaceComplicationVariantsMissing.
  ///
  /// In en, this message translates to:
  /// **'Some complications on these faces have not supplied their available variants. You can still use their current settings.'**
  String get nativeFaceComplicationVariantsMissing;

  /// No description provided for @nativeFaceNoComplication.
  ///
  /// In en, this message translates to:
  /// **'None'**
  String get nativeFaceNoComplication;

  /// No description provided for @nativeFaceUnknownComplication.
  ///
  /// In en, this message translates to:
  /// **'Unknown complication'**
  String get nativeFaceUnknownComplication;

  /// No description provided for @nativeFaceConflict.
  ///
  /// In en, this message translates to:
  /// **'This face changed or the watch reconnected. Open the face again before applying edits.'**
  String get nativeFaceConflict;

  /// No description provided for @nativeFaceTimeStyle.
  ///
  /// In en, this message translates to:
  /// **'Time Style'**
  String get nativeFaceTimeStyle;

  /// No description provided for @nativeFaceDialStyle.
  ///
  /// In en, this message translates to:
  /// **'Dial Style'**
  String get nativeFaceDialStyle;

  /// No description provided for @nativeFaceWaypoint.
  ///
  /// In en, this message translates to:
  /// **'Waypoint'**
  String get nativeFaceWaypoint;

  /// No description provided for @nativeFacePink.
  ///
  /// In en, this message translates to:
  /// **'Pink'**
  String get nativeFacePink;

  /// No description provided for @nativeFaceNeonGreen.
  ///
  /// In en, this message translates to:
  /// **'Neon Green'**
  String get nativeFaceNeonGreen;

  /// No description provided for @nativeFaceOrange.
  ///
  /// In en, this message translates to:
  /// **'Orange'**
  String get nativeFaceOrange;

  /// No description provided for @nativeFacePinkSand.
  ///
  /// In en, this message translates to:
  /// **'Pink / Sand'**
  String get nativeFacePinkSand;

  /// No description provided for @nativeFaceNeonGreenCloud.
  ///
  /// In en, this message translates to:
  /// **'Neon Green / Cloud'**
  String get nativeFaceNeonGreenCloud;

  /// No description provided for @nativeFaceOrangeLightSage.
  ///
  /// In en, this message translates to:
  /// **'Orange / Light Sage'**
  String get nativeFaceOrangeLightSage;

  /// No description provided for @nativeFaceLightBlue.
  ///
  /// In en, this message translates to:
  /// **'Light Blue'**
  String get nativeFaceLightBlue;

  /// No description provided for @nativeFaceBrightBlue.
  ///
  /// In en, this message translates to:
  /// **'Bright Blue'**
  String get nativeFaceBrightBlue;

  /// No description provided for @nativeFaceTerraCotta.
  ///
  /// In en, this message translates to:
  /// **'Terra Cotta'**
  String get nativeFaceTerraCotta;

  /// No description provided for @nativeFaceTopLeft.
  ///
  /// In en, this message translates to:
  /// **'Top Left'**
  String get nativeFaceTopLeft;

  /// No description provided for @nativeFaceTop.
  ///
  /// In en, this message translates to:
  /// **'Top'**
  String get nativeFaceTop;

  /// No description provided for @nativeFaceBottom.
  ///
  /// In en, this message translates to:
  /// **'Bottom'**
  String get nativeFaceBottom;

  /// No description provided for @nativeFaceTopRight.
  ///
  /// In en, this message translates to:
  /// **'Top Right'**
  String get nativeFaceTopRight;

  /// No description provided for @nativeFaceBottomLeft.
  ///
  /// In en, this message translates to:
  /// **'Bottom Left'**
  String get nativeFaceBottomLeft;

  /// No description provided for @nativeFaceBottomRight.
  ///
  /// In en, this message translates to:
  /// **'Bottom Right'**
  String get nativeFaceBottomRight;

  /// No description provided for @nativeFaceCenter.
  ///
  /// In en, this message translates to:
  /// **'Center'**
  String get nativeFaceCenter;

  /// No description provided for @nativeFaceNightMode.
  ///
  /// In en, this message translates to:
  /// **'Night Mode'**
  String get nativeFaceNightMode;

  /// No description provided for @nativeFaceColor.
  ///
  /// In en, this message translates to:
  /// **'Color'**
  String get nativeFaceColor;

  /// No description provided for @nativeFaceAutomatic.
  ///
  /// In en, this message translates to:
  /// **'Automatic'**
  String get nativeFaceAutomatic;

  /// No description provided for @nativeFaceLeft.
  ///
  /// In en, this message translates to:
  /// **'Left'**
  String get nativeFaceLeft;

  /// No description provided for @nativeFaceRight.
  ///
  /// In en, this message translates to:
  /// **'Right'**
  String get nativeFaceRight;

  /// No description provided for @nativeFacePalette.
  ///
  /// In en, this message translates to:
  /// **'Palette {number}'**
  String nativeFacePalette(String number);

  /// No description provided for @nativeFaceSeasonalPalette.
  ///
  /// In en, this message translates to:
  /// **'Seasonal {number}'**
  String nativeFaceSeasonalPalette(String number);

  /// No description provided for @nativeFaceAdvanced.
  ///
  /// In en, this message translates to:
  /// **'Advanced'**
  String get nativeFaceAdvanced;

  /// No description provided for @nativeFaceEditHint.
  ///
  /// In en, this message translates to:
  /// **'Choose your settings, then apply them to your watch.'**
  String get nativeFaceEditHint;

  /// No description provided for @nativeFaceCopyHint.
  ///
  /// In en, this message translates to:
  /// **'Create a new face from one on your watch, or import a shared .watchface file.'**
  String get nativeFaceCopyHint;

  /// No description provided for @nativeFaceLocalLibrary.
  ///
  /// In en, this message translates to:
  /// **'Local Design Library'**
  String get nativeFaceLocalLibrary;

  /// No description provided for @nativeFaceUnsaved.
  ///
  /// In en, this message translates to:
  /// **'Discard unsaved changes?'**
  String get nativeFaceUnsaved;

  /// No description provided for @nativeFaceDiscard.
  ///
  /// In en, this message translates to:
  /// **'Discard'**
  String get nativeFaceDiscard;

  /// No description provided for @nativeFaceImport.
  ///
  /// In en, this message translates to:
  /// **'Import Watch Face'**
  String get nativeFaceImport;

  /// No description provided for @nativeFaceSharedPreview.
  ///
  /// In en, this message translates to:
  /// **'Shared preview'**
  String get nativeFaceSharedPreview;

  /// No description provided for @nativeFaceImportDone.
  ///
  /// In en, this message translates to:
  /// **'Done'**
  String get nativeFaceImportDone;

  /// No description provided for @nativeFaceSharedPreviewUnavailable.
  ///
  /// In en, this message translates to:
  /// **'This file has no usable shared preview.'**
  String get nativeFaceSharedPreviewUnavailable;

  /// No description provided for @nativeFaceSharedPreviewHint.
  ///
  /// In en, this message translates to:
  /// **'Preview supplied with the file. Compatibility and successful installation are confirmed by your watch.'**
  String get nativeFaceSharedPreviewHint;

  /// No description provided for @nativeFaceDraft.
  ///
  /// In en, this message translates to:
  /// **'Unsaved changes'**
  String get nativeFaceDraft;

  /// No description provided for @nativeFaceDigital.
  ///
  /// In en, this message translates to:
  /// **'Digital'**
  String get nativeFaceDigital;

  /// No description provided for @nativeFaceAnalog.
  ///
  /// In en, this message translates to:
  /// **'Analog'**
  String get nativeFaceAnalog;

  /// No description provided for @nativeFaceAdd.
  ///
  /// In en, this message translates to:
  /// **'Add Watch Face'**
  String get nativeFaceAdd;

  /// No description provided for @nativeFaceAvailable.
  ///
  /// In en, this message translates to:
  /// **'Available Faces'**
  String get nativeFaceAvailable;

  /// No description provided for @nativeFaceAddToWatch.
  ///
  /// In en, this message translates to:
  /// **'Add to Watch'**
  String get nativeFaceAddToWatch;

  /// No description provided for @nativeFaceDefaultPreview.
  ///
  /// In en, this message translates to:
  /// **'Default preview'**
  String get nativeFaceDefaultPreview;

  /// No description provided for @nativeFacePreviewUnavailable.
  ///
  /// In en, this message translates to:
  /// **'Preview unavailable for these settings'**
  String get nativeFacePreviewUnavailable;

  /// No description provided for @nativeFaceStylePreview.
  ///
  /// In en, this message translates to:
  /// **'Style preview'**
  String get nativeFaceStylePreview;

  /// No description provided for @nativeFaceStylePreviewHint.
  ///
  /// In en, this message translates to:
  /// **'Sample time. Live data and complications appear on your watch.'**
  String get nativeFaceStylePreviewHint;

  /// No description provided for @nativeFaceSearch.
  ///
  /// In en, this message translates to:
  /// **'Search'**
  String get nativeFaceSearch;

  /// No description provided for @nativePhotoChoose.
  ///
  /// In en, this message translates to:
  /// **'Choose Photo'**
  String get nativePhotoChoose;

  /// No description provided for @nativePhotoCropHint.
  ///
  /// In en, this message translates to:
  /// **'Drag to frame your photo. Pinch or use the slider to zoom.'**
  String get nativePhotoCropHint;

  /// No description provided for @nativeIntentSettings.
  ///
  /// In en, this message translates to:
  /// **'Settings for {slot}'**
  String nativeIntentSettings(String slot);

  /// No description provided for @nativeIntentParameterSeconds.
  ///
  /// In en, this message translates to:
  /// **'{name} (seconds)'**
  String nativeIntentParameterSeconds(String name);

  /// No description provided for @nativeIntentDurationValue.
  ///
  /// In en, this message translates to:
  /// **'{name}: {seconds} s'**
  String nativeIntentDurationValue(String name, String seconds);

  /// No description provided for @nativeIntentParameterInvalid.
  ///
  /// In en, this message translates to:
  /// **'Enter a finite duration within its supported range.'**
  String get nativeIntentParameterInvalid;

  /// No description provided for @nativeIntentLocalDraft.
  ///
  /// In en, this message translates to:
  /// **'These settings are saved in your draft. Apply the face to send them to your watch.'**
  String get nativeIntentLocalDraft;

  /// No description provided for @nativePhotoZoom.
  ///
  /// In en, this message translates to:
  /// **'Zoom'**
  String get nativePhotoZoom;

  /// No description provided for @nativePhotoAspect.
  ///
  /// In en, this message translates to:
  /// **'Frame Shape'**
  String get nativePhotoAspect;

  /// No description provided for @nativePhotoKeepCrop.
  ///
  /// In en, this message translates to:
  /// **'Keep Crop'**
  String get nativePhotoKeepCrop;

  /// No description provided for @nativePhotoSelected.
  ///
  /// In en, this message translates to:
  /// **'{count, plural, =1{1 photo selected} other{{count} photos selected}}'**
  String nativePhotoSelected(int count);

  /// No description provided for @nativePhotoTimeAlignment.
  ///
  /// In en, this message translates to:
  /// **'Time Alignment'**
  String get nativePhotoTimeAlignment;

  /// No description provided for @nativePhotoLeading.
  ///
  /// In en, this message translates to:
  /// **'Leading'**
  String get nativePhotoLeading;

  /// No description provided for @nativePhotoTrailing.
  ///
  /// In en, this message translates to:
  /// **'Trailing'**
  String get nativePhotoTrailing;

  /// No description provided for @nativePhotoTimeSize.
  ///
  /// In en, this message translates to:
  /// **'Time Size'**
  String get nativePhotoTimeSize;

  /// No description provided for @nativePhotoSmall.
  ///
  /// In en, this message translates to:
  /// **'Small'**
  String get nativePhotoSmall;

  /// No description provided for @nativePhotoMedium.
  ///
  /// In en, this message translates to:
  /// **'Medium'**
  String get nativePhotoMedium;

  /// No description provided for @nativePhotoLarge.
  ///
  /// In en, this message translates to:
  /// **'Large'**
  String get nativePhotoLarge;

  /// No description provided for @nativePhotoXLarge.
  ///
  /// In en, this message translates to:
  /// **'XL'**
  String get nativePhotoXLarge;

  /// No description provided for @nativePhotoRemove.
  ///
  /// In en, this message translates to:
  /// **'Remove Photo'**
  String get nativePhotoRemove;

  /// No description provided for @nativeFaceShade.
  ///
  /// In en, this message translates to:
  /// **'Shade'**
  String get nativeFaceShade;

  /// No description provided for @nativeFaceAddColors.
  ///
  /// In en, this message translates to:
  /// **'Add Colors'**
  String get nativeFaceAddColors;

  /// No description provided for @nativeFaceColorsDone.
  ///
  /// In en, this message translates to:
  /// **'Done'**
  String get nativeFaceColorsDone;

  /// No description provided for @nativeFaceColorsSaveError.
  ///
  /// In en, this message translates to:
  /// **'Could not save colors. Try again.'**
  String get nativeFaceColorsSaveError;

  /// No description provided for @nativeFaceColorsPending.
  ///
  /// In en, this message translates to:
  /// **'Waiting for color settings from your Apple Watch.'**
  String get nativeFaceColorsPending;

  /// No description provided for @nativeFaceColorsAwaiting.
  ///
  /// In en, this message translates to:
  /// **'Sending colors to your Apple Watch.'**
  String get nativeFaceColorsAwaiting;

  /// No description provided for @nativeFaceColorsUncertain.
  ///
  /// In en, this message translates to:
  /// **'Your Apple Watch reported different colors.'**
  String get nativeFaceColorsUncertain;

  /// No description provided for @nativeFaceColorsSent.
  ///
  /// In en, this message translates to:
  /// **'Colors sent to your Apple Watch.'**
  String get nativeFaceColorsSent;

  /// No description provided for @nativeFaceColorsDeliveryUncertain.
  ///
  /// In en, this message translates to:
  /// **'Color delivery could not be confirmed.'**
  String get nativeFaceColorsDeliveryUncertain;

  /// No description provided for @nativeFaceColorsRetry.
  ///
  /// In en, this message translates to:
  /// **'Retry Color Sync'**
  String get nativeFaceColorsRetry;

  /// No description provided for @nativeFaceMonogram.
  ///
  /// In en, this message translates to:
  /// **'Monogram'**
  String get nativeFaceMonogram;

  /// No description provided for @nativeMonogramDone.
  ///
  /// In en, this message translates to:
  /// **'Done'**
  String get nativeMonogramDone;

  /// No description provided for @nativeMonogramInvalid.
  ///
  /// In en, this message translates to:
  /// **'This text cannot be used as a monogram.'**
  String get nativeMonogramInvalid;

  /// No description provided for @nativeMonogramUnavailable.
  ///
  /// In en, this message translates to:
  /// **'Connect your Apple Watch to edit its monogram.'**
  String get nativeMonogramUnavailable;

  /// No description provided for @nativeMonogramSaveError.
  ///
  /// In en, this message translates to:
  /// **'Could not save the monogram. Try again.'**
  String get nativeMonogramSaveError;

  /// No description provided for @nativeMonogramAwaiting.
  ///
  /// In en, this message translates to:
  /// **'Sending the monogram to your Apple Watch.'**
  String get nativeMonogramAwaiting;

  /// No description provided for @nativeMonogramDelivered.
  ///
  /// In en, this message translates to:
  /// **'Monogram delivered. Waiting for confirmation from your Apple Watch.'**
  String get nativeMonogramDelivered;

  /// No description provided for @nativeMonogramUncertain.
  ///
  /// In en, this message translates to:
  /// **'Monogram sync could not be confirmed.'**
  String get nativeMonogramUncertain;

  /// No description provided for @nativeMonogramConfirmed.
  ///
  /// In en, this message translates to:
  /// **'Monogram confirmed by your Apple Watch.'**
  String get nativeMonogramConfirmed;

  /// No description provided for @nativeFaceSeeAllWatchFaces.
  ///
  /// In en, this message translates to:
  /// **'See All Watch Faces'**
  String get nativeFaceSeeAllWatchFaces;

  /// No description provided for @nativeFaceAllWatchFaces.
  ///
  /// In en, this message translates to:
  /// **'All Watch Faces'**
  String get nativeFaceAllWatchFaces;

  /// No description provided for @nativeFaceLibraryEdit.
  ///
  /// In en, this message translates to:
  /// **'Edit'**
  String get nativeFaceLibraryEdit;

  /// No description provided for @nativeFaceLibraryDone.
  ///
  /// In en, this message translates to:
  /// **'Done'**
  String get nativeFaceLibraryDone;

  /// No description provided for @nativeFaceLibraryReorder.
  ///
  /// In en, this message translates to:
  /// **'Reorder {face}'**
  String nativeFaceLibraryReorder(String face);

  /// No description provided for @notificationForwarding.
  ///
  /// In en, this message translates to:
  /// **'Forward Phone Notifications'**
  String get notificationForwarding;

  /// No description provided for @notificationForwardingDescription.
  ///
  /// In en, this message translates to:
  /// **'Forward notifications from Android apps to your Apple Watch. Existing notifications are restored silently after reconnecting.'**
  String get notificationForwardingDescription;

  /// No description provided for @notificationBridgeUnavailable.
  ///
  /// In en, this message translates to:
  /// **'Connect to an updated Android Bridge to configure forwarding.'**
  String get notificationBridgeUnavailable;

  /// No description provided for @notificationAccessRequired.
  ///
  /// In en, this message translates to:
  /// **'Allow notification access on your phone.'**
  String get notificationAccessRequired;

  /// No description provided for @notificationForwardingPaused.
  ///
  /// In en, this message translates to:
  /// **'Notification forwarding is paused.'**
  String get notificationForwardingPaused;

  /// No description provided for @notificationListenerWaiting.
  ///
  /// In en, this message translates to:
  /// **'Waiting for Android notification access to connect.'**
  String get notificationListenerWaiting;

  /// No description provided for @notificationWatchWaiting.
  ///
  /// In en, this message translates to:
  /// **'Waiting for your Apple Watch to connect.'**
  String get notificationWatchWaiting;

  /// No description provided for @notificationForwardingReady.
  ///
  /// In en, this message translates to:
  /// **'Ready to forward phone notifications.'**
  String get notificationForwardingReady;

  /// No description provided for @notificationAllowAccess.
  ///
  /// In en, this message translates to:
  /// **'Allow Notification Access'**
  String get notificationAllowAccess;

  /// No description provided for @notificationManageAccess.
  ///
  /// In en, this message translates to:
  /// **'Manage Notification Access'**
  String get notificationManageAccess;

  /// No description provided for @notificationAccessDescription.
  ///
  /// In en, this message translates to:
  /// **'Enable Apple Watch Notification Mirror in Android settings.'**
  String get notificationAccessDescription;

  /// No description provided for @notificationAccessFailed.
  ///
  /// In en, this message translates to:
  /// **'Could not open notification access settings.'**
  String get notificationAccessFailed;

  /// No description provided for @notificationSettingsFailed.
  ///
  /// In en, this message translates to:
  /// **'Could not save notification settings. Try again.'**
  String get notificationSettingsFailed;

  /// No description provided for @notificationAppDiscovery.
  ///
  /// In en, this message translates to:
  /// **'Installed Android apps appear here immediately, with recently notified apps highlighted. Tap any app to customize alerts, grouping, or sound.'**
  String get notificationAppDiscovery;

  /// No description provided for @notificationNoApps.
  ///
  /// In en, this message translates to:
  /// **'No apps observed yet'**
  String get notificationNoApps;

  /// No description provided for @notificationPending.
  ///
  /// In en, this message translates to:
  /// **'{count} notifications or removals are waiting for delivery.'**
  String notificationPending(int count);

  /// No description provided for @notificationTestDescription.
  ///
  /// In en, this message translates to:
  /// **'Send a test alert when forwarding is ready.'**
  String get notificationTestDescription;

  /// No description provided for @notificationTestBody.
  ///
  /// In en, this message translates to:
  /// **'This is a test notification from Watch Companion.'**
  String get notificationTestBody;

  /// No description provided for @notificationQueued.
  ///
  /// In en, this message translates to:
  /// **'Notification Queued'**
  String get notificationQueued;

  /// No description provided for @notificationQueuedDetails.
  ///
  /// In en, this message translates to:
  /// **'The test alert is queued for your Apple Watch. Check the watch to confirm it appears.'**
  String get notificationQueuedDetails;

  /// No description provided for @notificationTestFailed.
  ///
  /// In en, this message translates to:
  /// **'Notification Not Queued'**
  String get notificationTestFailed;

  /// No description provided for @notificationTestFailedDetails.
  ///
  /// In en, this message translates to:
  /// **'Could not queue the test alert. Check your watch connection and try again.'**
  String get notificationTestFailedDetails;

  /// No description provided for @notificationOnlyWhenLocked.
  ///
  /// In en, this message translates to:
  /// **'Only When Phone Is Locked'**
  String get notificationOnlyWhenLocked;

  /// No description provided for @notificationOnlyWhenLockedDescription.
  ///
  /// In en, this message translates to:
  /// **'Suppress Watch notification alerts while your phone screen is unlocked and active.'**
  String get notificationOnlyWhenLockedDescription;

  /// No description provided for @notificationSearchApps.
  ///
  /// In en, this message translates to:
  /// **'Search apps'**
  String get notificationSearchApps;

  /// No description provided for @notificationFilterAll.
  ///
  /// In en, this message translates to:
  /// **'All'**
  String get notificationFilterAll;

  /// No description provided for @notificationFilterActive.
  ///
  /// In en, this message translates to:
  /// **'Active'**
  String get notificationFilterActive;

  /// No description provided for @notificationRetryPending.
  ///
  /// In en, this message translates to:
  /// **'Retry Pending Delivery'**
  String get notificationRetryPending;

  /// No description provided for @notificationTestAcknowledged.
  ///
  /// In en, this message translates to:
  /// **'The Apple Watch acknowledged receipt over IDS. Check the watch screen to confirm it appeared.'**
  String get notificationTestAcknowledged;

  /// No description provided for @notificationTestDeliveryFailed.
  ///
  /// In en, this message translates to:
  /// **'The test alert did not reach the Apple Watch in time. Check the watch connection and try again.'**
  String get notificationTestDeliveryFailed;

  /// No description provided for @updateUnavailable.
  ///
  /// In en, this message translates to:
  /// **'Software updates are unavailable on this connection.'**
  String get updateUnavailable;

  /// No description provided for @updateConnect.
  ///
  /// In en, this message translates to:
  /// **'Connect your Apple Watch to check for updates.'**
  String get updateConnect;

  /// No description provided for @updateUnknown.
  ///
  /// In en, this message translates to:
  /// **'Waiting for the watch\'s update status.'**
  String get updateUnknown;

  /// No description provided for @updateIdle.
  ///
  /// In en, this message translates to:
  /// **'No update is currently selected. Check for updates to query Apple\'s catalog.'**
  String get updateIdle;

  /// No description provided for @updateAvailable.
  ///
  /// In en, this message translates to:
  /// **'Update available'**
  String get updateAvailable;

  /// No description provided for @updatePreparing.
  ///
  /// In en, this message translates to:
  /// **'Downloading and preparing on your Apple Watch'**
  String get updatePreparing;

  /// No description provided for @updateWaitingPreparation.
  ///
  /// In en, this message translates to:
  /// **'Waiting for preparation conditions'**
  String get updateWaitingPreparation;

  /// No description provided for @updatePrepared.
  ///
  /// In en, this message translates to:
  /// **'Ready to install'**
  String get updatePrepared;

  /// No description provided for @updateWaitingInstallation.
  ///
  /// In en, this message translates to:
  /// **'Waiting for installation conditions'**
  String get updateWaitingInstallation;

  /// No description provided for @updateInstalling.
  ///
  /// In en, this message translates to:
  /// **'Installing on your Apple Watch'**
  String get updateInstalling;

  /// No description provided for @updateRestart.
  ///
  /// In en, this message translates to:
  /// **'Waiting for the watch to restart and confirm the new build'**
  String get updateRestart;

  /// No description provided for @updateComplete.
  ///
  /// In en, this message translates to:
  /// **'The watch has confirmed the installed build.'**
  String get updateComplete;

  /// No description provided for @updateFailed.
  ///
  /// In en, this message translates to:
  /// **'The watch reported an update error. Refresh its status before continuing.'**
  String get updateFailed;

  /// No description provided for @updateStalled.
  ///
  /// In en, this message translates to:
  /// **'The watch reports that progress has stalled.'**
  String get updateStalled;

  /// No description provided for @updateStageProgress.
  ///
  /// In en, this message translates to:
  /// **'{percent}% of the current stage'**
  String updateStageProgress(String percent);

  /// No description provided for @updateRequirements.
  ///
  /// In en, this message translates to:
  /// **'Keep your watch on its charger with at least 50% battery and connected to Wi-Fi. Keep the companion nearby. Downloading, verification and installation are performed by the watch.'**
  String get updateRequirements;

  /// No description provided for @updateTerms.
  ///
  /// In en, this message translates to:
  /// **'Review and accept the update agreement in Settings → General → Software Update on your watch, then refresh here.'**
  String get updateTerms;

  /// No description provided for @updateDownload.
  ///
  /// In en, this message translates to:
  /// **'Download and Prepare'**
  String get updateDownload;

  /// No description provided for @updateInstall.
  ///
  /// In en, this message translates to:
  /// **'Install Update'**
  String get updateInstall;

  /// No description provided for @updateRefresh.
  ///
  /// In en, this message translates to:
  /// **'Refresh Status'**
  String get updateRefresh;

  /// No description provided for @updateConfirm.
  ///
  /// In en, this message translates to:
  /// **'Install watchOS {version} ({build})? The watch will restart. Keep it on the charger until installation finishes.'**
  String updateConfirm(String version, String build);

  /// No description provided for @updateQueued.
  ///
  /// In en, this message translates to:
  /// **'Request queued. Waiting for confirmation from the watch.'**
  String get updateQueued;

  /// No description provided for @updateNotQueued.
  ///
  /// In en, this message translates to:
  /// **'The request could not be queued. Refresh the watch\'s status and try again.'**
  String get updateNotQueued;

  /// No description provided for @updateUnconfirmed.
  ///
  /// In en, this message translates to:
  /// **'Delivery is unconfirmed. Refresh status before issuing another command.'**
  String get updateUnconfirmed;

  /// No description provided for @updateInstallUnconfirmed.
  ///
  /// In en, this message translates to:
  /// **'An installation request was already submitted. Refresh status or finish installation on the watch. The request will not be resent automatically.'**
  String get updateInstallUnconfirmed;

  /// No description provided for @updateDownloadSize.
  ///
  /// In en, this message translates to:
  /// **'Download: {size}'**
  String updateDownloadSize(String size);

  /// No description provided for @updateRequiredSpace.
  ///
  /// In en, this message translates to:
  /// **'Required free space: {size}'**
  String updateRequiredSpace(String size);

  /// No description provided for @opticalCameraPermissionDenied.
  ///
  /// In en, this message translates to:
  /// **'Camera permission is required to scan the Apple Watch.'**
  String get opticalCameraPermissionDenied;

  /// No description provided for @opticalNoCamera.
  ///
  /// In en, this message translates to:
  /// **'No camera is available on this device.'**
  String get opticalNoCamera;

  /// No description provided for @filterJournal.
  ///
  /// In en, this message translates to:
  /// **'Filter journal'**
  String get filterJournal;

  /// No description provided for @jumpToBottom.
  ///
  /// In en, this message translates to:
  /// **'Bottom'**
  String get jumpToBottom;

  /// No description provided for @copiedToClipboard.
  ///
  /// In en, this message translates to:
  /// **'Copied'**
  String get copiedToClipboard;

  /// No description provided for @noMatchingJournalLines.
  ///
  /// In en, this message translates to:
  /// **'No matching log lines'**
  String get noMatchingJournalLines;

  /// No description provided for @watchConnectionSubtitle.
  ///
  /// In en, this message translates to:
  /// **'Pair, reconnect, and check bridge link status'**
  String get watchConnectionSubtitle;

  /// Opt-in toggle to include experimental pairing strategies for legacy Apple Watch models.
  ///
  /// In en, this message translates to:
  /// **'Include Legacy Watches (watchOS 1–11)'**
  String get includeLegacyWatches;

  /// Subtitle explaining the experimental legacy Apple Watch pairing strategies toggle.
  ///
  /// In en, this message translates to:
  /// **'Experimental support for older Apple Watch models (Strategies 1–3).'**
  String get includeLegacyWatchesSubtitle;

  /// Badge showing an experimental legacy pairing strategy identifier such as S1, S2, or S3.
  ///
  /// In en, this message translates to:
  /// **'Legacy {strategy}'**
  String legacyStrategyBadge(String strategy);

  /// Trailing label for an internal-only watch face complication slot that has no published providers.
  ///
  /// In en, this message translates to:
  /// **'Built-in'**
  String get nativeFaceBuiltInSlot;

  /// Subtitle explaining that an internal-only watch face complication slot cannot be changed from Companion.
  ///
  /// In en, this message translates to:
  /// **'Set on Apple Watch'**
  String get nativeFaceBuiltInSlotHint;

  /// Section header for the observed sleep stage breakdown card.
  ///
  /// In en, this message translates to:
  /// **'SLEEP STAGES'**
  String get sleepStages;

  /// Label for total asleep duration.
  ///
  /// In en, this message translates to:
  /// **'Time Asleep'**
  String get sleepAsleep;

  /// Sleep analysis stage label for Awake.
  ///
  /// In en, this message translates to:
  /// **'Awake'**
  String get sleepAwake;

  /// Sleep analysis stage label for Core sleep.
  ///
  /// In en, this message translates to:
  /// **'Core'**
  String get sleepCore;

  /// Sleep analysis stage label for Deep sleep.
  ///
  /// In en, this message translates to:
  /// **'Deep'**
  String get sleepDeep;

  /// Sleep analysis stage label for REM sleep.
  ///
  /// In en, this message translates to:
  /// **'REM'**
  String get sleepRem;

  /// Sleep analysis stage label for AsleepUnspecified.
  ///
  /// In en, this message translates to:
  /// **'Asleep (Unspecified)'**
  String get sleepUnspecified;

  /// Label for In Bed duration union.
  ///
  /// In en, this message translates to:
  /// **'In Bed'**
  String get sleepInBed;

  /// Transparency note showing uncovered minutes inside the sleep session window.
  ///
  /// In en, this message translates to:
  /// **'{minutes} min uncovered in session window'**
  String sleepCoverageGapNote(int minutes);

  /// Transparency note showing overlapping stage minutes resolved via prevailing stage.
  ///
  /// In en, this message translates to:
  /// **'{minutes} min overlapping stage rows resolved'**
  String sleepOverlapNote(int minutes);

  /// Button label to request fresh Health data from Apple Watch.
  ///
  /// In en, this message translates to:
  /// **'Sync Now'**
  String get healthSyncNow;

  /// Status message when on-demand Health pull is queued.
  ///
  /// In en, this message translates to:
  /// **'Health sync requested from Apple Watch.'**
  String get healthSyncQueued;

  /// Status message when on-demand Health pull is unavailable.
  ///
  /// In en, this message translates to:
  /// **'Connect your Apple Watch to sync fresh Health data.'**
  String get healthSyncUnavailable;

  /// Action label to export Health data.
  ///
  /// In en, this message translates to:
  /// **'Export'**
  String get healthExport;

  /// Action sheet title for exporting Health data.
  ///
  /// In en, this message translates to:
  /// **'Export Health Data'**
  String get healthExportTitle;

  /// Option to export Health data as JSON.
  ///
  /// In en, this message translates to:
  /// **'Export JSON'**
  String get healthExportJson;

  /// Option to export Health data as CSV.
  ///
  /// In en, this message translates to:
  /// **'Export CSV'**
  String get healthExportCsv;

  /// Feedback after saving Health export file.
  ///
  /// In en, this message translates to:
  /// **'Health data saved.'**
  String get healthExportSaved;

  /// Feedback when saving Health export file fails.
  ///
  /// In en, this message translates to:
  /// **'Could not save health export.'**
  String get healthExportFailed;

  /// Badge indicating cached offline Health data from last Watch sync.
  ///
  /// In en, this message translates to:
  /// **'CACHED'**
  String get healthCached;

  /// Segmented control label for Today activity view.
  ///
  /// In en, this message translates to:
  /// **'Today'**
  String get healthToday;

  /// Segmented control label for 7-day trend view.
  ///
  /// In en, this message translates to:
  /// **'7 Days'**
  String get healthSevenDays;

  /// Section header for Activity rings and totals.
  ///
  /// In en, this message translates to:
  /// **'ACTIVITY'**
  String get healthActivitySection;

  /// Section header for physiological vitals.
  ///
  /// In en, this message translates to:
  /// **'VITALS'**
  String get healthVitalsSection;

  /// Section header for decoded HealthKit workouts.
  ///
  /// In en, this message translates to:
  /// **'RECENT WORKOUTS'**
  String get healthWorkoutsSection;

  /// Label for resting heart rate.
  ///
  /// In en, this message translates to:
  /// **'Resting HR'**
  String get healthRestingHr;

  /// Label for walking heart rate average.
  ///
  /// In en, this message translates to:
  /// **'Walking HR Avg'**
  String get healthWalkingHr;

  /// Label for 1-minute heart rate recovery.
  ///
  /// In en, this message translates to:
  /// **'HR Recovery'**
  String get healthHrRecovery;

  /// Label for heart rate variability SDNN.
  ///
  /// In en, this message translates to:
  /// **'HRV (SDNN)'**
  String get healthHrv;

  /// Label for respiratory rate.
  ///
  /// In en, this message translates to:
  /// **'Respiratory Rate'**
  String get healthRespiratoryRate;

  /// Label for sleeping wrist temperature.
  ///
  /// In en, this message translates to:
  /// **'Wrist Temp'**
  String get healthWristTemp;

  /// Label for body temperature.
  ///
  /// In en, this message translates to:
  /// **'Body Temp'**
  String get healthBodyTemp;

  /// Label for VO2 Max cardio fitness.
  ///
  /// In en, this message translates to:
  /// **'Cardio Fitness'**
  String get healthVo2Max;

  /// Label for blood pressure systolic/diastolic.
  ///
  /// In en, this message translates to:
  /// **'Blood Pressure'**
  String get healthBloodPressure;

  /// Label for sleeping breathing disturbances.
  ///
  /// In en, this message translates to:
  /// **'Breathing Dist.'**
  String get healthBreathingDisturbances;

  /// Label for environmental audio exposure.
  ///
  /// In en, this message translates to:
  /// **'Env. Sound'**
  String get healthAudioExposure;

  /// Label for headphone audio exposure.
  ///
  /// In en, this message translates to:
  /// **'Headphone Audio'**
  String get healthHeadphoneAudio;

  /// Label for body mass / weight.
  ///
  /// In en, this message translates to:
  /// **'Weight'**
  String get healthBodyMass;

  /// Label for body fat percentage.
  ///
  /// In en, this message translates to:
  /// **'Body Fat'**
  String get healthBodyFat;

  /// Label for flights climbed.
  ///
  /// In en, this message translates to:
  /// **'Flights'**
  String get healthFlights;

  /// Label for distance traveled.
  ///
  /// In en, this message translates to:
  /// **'Distance'**
  String get healthDistance;

  /// Label for basal/resting energy burned.
  ///
  /// In en, this message translates to:
  /// **'Resting Energy'**
  String get healthBasalEnergy;

  /// Label for time in daylight.
  ///
  /// In en, this message translates to:
  /// **'Daylight'**
  String get healthDaylight;

  /// Label for mindful session minutes.
  ///
  /// In en, this message translates to:
  /// **'Mindful'**
  String get healthMindful;

  /// Label for dietary water.
  ///
  /// In en, this message translates to:
  /// **'Water'**
  String get healthWater;

  /// Caption above the 24-hour stand bar strip.
  ///
  /// In en, this message translates to:
  /// **'Stand Hours (24h)'**
  String get healthStandHoursStrip;

  /// Subtitle showing today min, max, and average heart rate.
  ///
  /// In en, this message translates to:
  /// **'Today: {min}–{max} · Avg {avg}'**
  String healthTodayRange(String min, String max, String avg);

  /// Banner title for recent 7-day heart or sleep apnea alert events.
  ///
  /// In en, this message translates to:
  /// **'Health alerts (7d)'**
  String get healthAlertsSevenDays;

  /// Correlated workout average and maximum heart rate.
  ///
  /// In en, this message translates to:
  /// **'Avg {avg} · Max {max} bpm'**
  String healthAvgMaxHr(String avg, String max);

  /// Footer showing last sync timestamp and deduplicated sample count.
  ///
  /// In en, this message translates to:
  /// **'Updated {time} · {samples} samples'**
  String healthLastUpdated(String time, int samples);

  /// Caption when the Watch has not synced a daily goal yet.
  ///
  /// In en, this message translates to:
  /// **'Goal not reported'**
  String get healthGoalUnobserved;

  /// Segmented control tab for 30-day activity trend.
  ///
  /// In en, this message translates to:
  /// **'30 Days'**
  String get healthThirtyDays;

  /// Badge when Activity Rings are paused on watchOS.
  ///
  /// In en, this message translates to:
  /// **'Paused'**
  String get healthRingsPaused;

  /// Section header for Apple Watch ECG recordings.
  ///
  /// In en, this message translates to:
  /// **'ECG RECORDINGS'**
  String get healthEcgSection;

  /// ECG lead and sampling rate subtitle.
  ///
  /// In en, this message translates to:
  /// **'Lead I · {hz} Hz'**
  String healthEcgLeadLabel(String hz);

  /// Section header for running, cycling, diving, and mobility telemetry.
  ///
  /// In en, this message translates to:
  /// **'ULTRA & PERFORMANCE'**
  String get healthPerformanceSection;

  /// Label for running power in watts.
  ///
  /// In en, this message translates to:
  /// **'Running Power'**
  String get healthRunningPower;

  /// Label for running speed.
  ///
  /// In en, this message translates to:
  /// **'Running Speed'**
  String get healthRunningSpeed;

  /// Label for running stride length.
  ///
  /// In en, this message translates to:
  /// **'Stride Length'**
  String get healthStrideLength;

  /// Label for running vertical oscillation.
  ///
  /// In en, this message translates to:
  /// **'Vertical Osc.'**
  String get healthVerticalOscillation;

  /// Label for running ground contact time.
  ///
  /// In en, this message translates to:
  /// **'Ground Contact'**
  String get healthGroundContact;

  /// Label for cycling power in watts.
  ///
  /// In en, this message translates to:
  /// **'Cycling Power'**
  String get healthCyclingPower;

  /// Label for cycling speed.
  ///
  /// In en, this message translates to:
  /// **'Cycling Speed'**
  String get healthCyclingSpeed;

  /// Label for cycling cadence in rpm.
  ///
  /// In en, this message translates to:
  /// **'Cadence'**
  String get healthCyclingCadence;

  /// Label for functional threshold power.
  ///
  /// In en, this message translates to:
  /// **'Cycling FTP'**
  String get healthCyclingFtp;

  /// Label for Apple Watch Ultra underwater depth.
  ///
  /// In en, this message translates to:
  /// **'Underwater Depth'**
  String get healthUnderwaterDepth;

  /// Label for Apple Watch Ultra water temperature.
  ///
  /// In en, this message translates to:
  /// **'Water Temp'**
  String get healthWaterTemp;

  /// Label for walking speed.
  ///
  /// In en, this message translates to:
  /// **'Walking Speed'**
  String get healthWalkingSpeed;

  /// Label for walking step length.
  ///
  /// In en, this message translates to:
  /// **'Step Length'**
  String get healthStepLength;

  /// Label for walking steadiness.
  ///
  /// In en, this message translates to:
  /// **'Steadiness'**
  String get healthWalkingSteadiness;

  /// Label for walking asymmetry percentage.
  ///
  /// In en, this message translates to:
  /// **'Asymmetry'**
  String get healthWalkingAsymmetry;

  /// Label for walking double support percentage.
  ///
  /// In en, this message translates to:
  /// **'Double Support'**
  String get healthDoubleSupport;

  /// Label for six-minute walk test distance.
  ///
  /// In en, this message translates to:
  /// **'6-Min Walk'**
  String get healthSixMinWalk;

  /// Label for atrial fibrillation burden.
  ///
  /// In en, this message translates to:
  /// **'AFib Burden'**
  String get healthAfibBurden;

  /// Label for watchOS workout effort score.
  ///
  /// In en, this message translates to:
  /// **'Workout Effort'**
  String get healthWorkoutEffort;

  /// Button label to export a workout GPS route as GPX.
  ///
  /// In en, this message translates to:
  /// **'Export GPX'**
  String get healthExportGpx;

  /// Count of recorded GPS points in a workout route.
  ///
  /// In en, this message translates to:
  /// **'{count} GPS pts'**
  String healthRoutePoints(int count);

  /// Cumulative elevation gain along a workout route.
  ///
  /// In en, this message translates to:
  /// **'↑ {meters} m'**
  String healthElevationGain(String meters);

  /// Label for body height measurement.
  ///
  /// In en, this message translates to:
  /// **'Height'**
  String get healthHeight;

  /// Label for body mass index measurement.
  ///
  /// In en, this message translates to:
  /// **'BMI'**
  String get healthBmi;

  /// Label for lean body mass measurement.
  ///
  /// In en, this message translates to:
  /// **'Lean Body Mass'**
  String get healthLeanBodyMass;

  /// Label for daily move time duration.
  ///
  /// In en, this message translates to:
  /// **'Move Time'**
  String get healthMoveTime;

  /// Label for daily cycling distance.
  ///
  /// In en, this message translates to:
  /// **'Cycling'**
  String get healthCyclingDistance;

  /// Label for daily swimming distance.
  ///
  /// In en, this message translates to:
  /// **'Swimming'**
  String get healthSwimmingDistance;

  /// High heart rate alert count over 7 days.
  ///
  /// In en, this message translates to:
  /// **'High HR ×{count}'**
  String healthAlertHighHr(int count);

  /// Low heart rate alert count over 7 days.
  ///
  /// In en, this message translates to:
  /// **'Low HR ×{count}'**
  String healthAlertLowHr(int count);

  /// Irregular heart rhythm alert count over 7 days.
  ///
  /// In en, this message translates to:
  /// **'Irregular Rhythm ×{count}'**
  String healthAlertIrregularRhythm(int count);

  /// Sleep apnea alert count over 7 days.
  ///
  /// In en, this message translates to:
  /// **'Sleep Apnea ×{count}'**
  String healthAlertSleepApnea(int count);

  /// Shown when notification app search/filter returns no matches.
  ///
  /// In en, this message translates to:
  /// **'No matching apps'**
  String get noMatchingApps;

  /// Shown when watch face gallery search returns no matches.
  ///
  /// In en, this message translates to:
  /// **'No matching watch faces'**
  String get noMatchingWatchFaces;

  /// Shown when a searchable option picker returns no matches.
  ///
  /// In en, this message translates to:
  /// **'No matching options'**
  String get noMatchingItems;

  /// Destructive button to clear a previously paired Apple Watch from this device.
  ///
  /// In en, this message translates to:
  /// **'Remove Saved Watch'**
  String get forgetSavedWatch;

  /// Confirmation dialog message before removing the saved watch pairing.
  ///
  /// In en, this message translates to:
  /// **'Removes the saved watch pairing and keys from this device so you can pair again. If the watch still shows paired, erase or unpair it on the watch too.'**
  String get forgetSavedWatchDetail;

  /// Destructive confirmation action to remove the saved watch pairing.
  ///
  /// In en, this message translates to:
  /// **'Remove Watch'**
  String get forgetSavedWatchAction;

  /// Title of the native custom watch face studio.
  ///
  /// In en, this message translates to:
  /// **'Custom Face Studio'**
  String get customFaceStudioTitle;

  /// Subtitle on the Face Gallery entry card for Custom Face Studio.
  ///
  /// In en, this message translates to:
  /// **'3D depth layers, dials, photos & live kaleidoscope'**
  String get customFaceStudioSubtitle;

  /// Action button to create a new custom watch face.
  ///
  /// In en, this message translates to:
  /// **'Create Custom Face'**
  String get customFaceStudioNew;

  /// Studio engine option using native watchOS Photos v2 with 3D foreground depth layer.
  ///
  /// In en, this message translates to:
  /// **'3D Depth Face'**
  String get customFaceEnginePhotos3d;

  /// Studio engine option using native watchOS 60 FPS custom Kaleidoscope.
  ///
  /// In en, this message translates to:
  /// **'Live Kaleidoscope'**
  String get customFaceEngineKaleidoscope;

  /// Studio tab for templates and saved drafts.
  ///
  /// In en, this message translates to:
  /// **'Presets'**
  String get customFaceTabPresets;

  /// Studio tab for backgrounds, photos, and color grading.
  ///
  /// In en, this message translates to:
  /// **'Backdrop'**
  String get customFaceTabBackdrop;

  /// Studio tab for bezels, emblems, text, and 3D depth over clock.
  ///
  /// In en, this message translates to:
  /// **'Dial & 3D'**
  String get customFaceTabLayers;

  /// Studio tab for watchOS clock font, size, color, and filter style.
  ///
  /// In en, this message translates to:
  /// **'Clock'**
  String get customFaceTabClock;

  /// Studio tab for Kaleidoscope geometry style and Digital Crown preview.
  ///
  /// In en, this message translates to:
  /// **'Motion'**
  String get customFaceTabMotion;

  /// Studio tab for native watchOS complications.
  ///
  /// In en, this message translates to:
  /// **'Widgets'**
  String get customFaceTabComplications;

  /// Toggle placing a bezel, emblem, or text layer in front of the live watchOS time digits.
  ///
  /// In en, this message translates to:
  /// **'3D In Front of Clock'**
  String get customFaceDepthOverClock;

  /// Indicator badge when the current design includes a native foreground layer over the watchOS clock.
  ///
  /// In en, this message translates to:
  /// **'3D Depth Active'**
  String get customFaceDepthBadge;

  /// Section header for locally saved custom watch face designs.
  ///
  /// In en, this message translates to:
  /// **'My Custom Designs'**
  String get customFaceSavedDrafts;

  /// Action to save the current custom watch face design locally.
  ///
  /// In en, this message translates to:
  /// **'Save Draft'**
  String get customFaceSaveDraft;

  /// Confirmation status after saving a custom design draft.
  ///
  /// In en, this message translates to:
  /// **'Saved to My Custom Designs'**
  String get customFaceDraftSaved;

  /// Action to export a native watchOS .watchface package file.
  ///
  /// In en, this message translates to:
  /// **'Export .watchface'**
  String get customFaceExportPackage;

  /// Confirmation status after exporting a .watchface file.
  ///
  /// In en, this message translates to:
  /// **'Exported .watchface package'**
  String get customFaceExported;

  /// Primary CTA button to compile and install the custom watch face onto Apple Watch.
  ///
  /// In en, this message translates to:
  /// **'Add to Apple Watch'**
  String get customFaceAddToWatch;

  /// Hint shown below Add button when Apple Watch is disconnected.
  ///
  /// In en, this message translates to:
  /// **'Connect Watch to install (you can still save & export)'**
  String get customFaceConnectToInstall;

  /// Button to pick a background photo from device storage.
  ///
  /// In en, this message translates to:
  /// **'Choose Photo'**
  String get customFacePickPhoto;

  /// Button to add a custom text/brand layer.
  ///
  /// In en, this message translates to:
  /// **'Add Text'**
  String get customFaceAddText;

  /// Button to add a vector emblem/sticker layer.
  ///
  /// In en, this message translates to:
  /// **'Add Emblem'**
  String get customFaceAddEmblem;

  /// Short interactive hint when a layer or photo is selected.
  ///
  /// In en, this message translates to:
  /// **'Drag on Watch screen to position layer'**
  String get customFaceDragHint;

  /// Slider label previewing live Digital Crown kaleidoscope animation.
  ///
  /// In en, this message translates to:
  /// **'Digital Crown Rotation'**
  String get customFaceCrownPreview;

  /// Undo last edit in Custom Face Studio.
  ///
  /// In en, this message translates to:
  /// **'Undo'**
  String get customFaceUndo;

  /// Redo reverted edit in Custom Face Studio.
  ///
  /// In en, this message translates to:
  /// **'Redo'**
  String get customFaceRedo;

  /// Generates a random harmonic custom watch face.
  ///
  /// In en, this message translates to:
  /// **'Surprise Me'**
  String get customFaceSurpriseMe;

  /// Import an existing Photos or Kaleidoscope .watchface file to remix it.
  ///
  /// In en, this message translates to:
  /// **'Remix .watchface'**
  String get customFaceRemixImport;

  /// Extracts matching accent and watchOS clock colors from the selected photo.
  ///
  /// In en, this message translates to:
  /// **'Auto-Theme from Photo'**
  String get customFaceAutoTheme;

  /// Interactive brush lifting painted photo areas in front of the live clock.
  ///
  /// In en, this message translates to:
  /// **'3D Depth Brush'**
  String get customFaceDepthBrush;

  /// Erase mode for the 3D Depth Brush.
  ///
  /// In en, this message translates to:
  /// **'Eraser'**
  String get customFaceBrushErase;

  /// Clears all 3D Depth Brush strokes.
  ///
  /// In en, this message translates to:
  /// **'Clear Mask'**
  String get customFaceBrushClear;

  /// Short guidance shown while 3D Depth Brush mode is active.
  ///
  /// In en, this message translates to:
  /// **'Paint directly over your photo to lift the subject in front of the clock'**
  String get customFaceBrushHint;

  /// Button to import a transparent PNG/WebP sticker or logo layer.
  ///
  /// In en, this message translates to:
  /// **'Add PNG'**
  String get customFaceAddSticker;

  /// Section title for watchOS 26.2 video animation on wrist raise.
  ///
  /// In en, this message translates to:
  /// **'Live Motion (Wrist Raise)'**
  String get customFaceMotionLive;

  /// Button to pick a short video clip for Live Motion.
  ///
  /// In en, this message translates to:
  /// **'Import Video'**
  String get customFaceMotionImportVideo;

  /// Button to generate a procedural H.264 Live Motion clip from the current canvas.
  ///
  /// In en, this message translates to:
  /// **'Animate Canvas'**
  String get customFaceMotionGenerate;

  /// Badge shown when a Live Motion video clip is attached to the watch face.
  ///
  /// In en, this message translates to:
  /// **'Live Motion Active'**
  String get customFaceMotionActive;

  /// Opens the full watchOS 26.2 time-color pigment picker.
  ///
  /// In en, this message translates to:
  /// **'All 186 watchOS Colors'**
  String get customFaceAllWatchColors;

  /// Opens the watchOS 26.2 style-color pigment picker for Duotone/Tritone/Monotone.
  ///
  /// In en, this message translates to:
  /// **'Filter Color'**
  String get customFaceStyleColor;

  /// Picker for watchOS 26.2 numeral scripts (15 scripts).
  ///
  /// In en, this message translates to:
  /// **'Numerals Script'**
  String get customFaceNumerals;

  /// Slider controlling watchOS imageAOTBrightness in Always-On Display.
  ///
  /// In en, this message translates to:
  /// **'Always-On Brightness'**
  String get customFaceAotBrightness;

  /// Selector for decorative framing pods behind watchOS complications.
  ///
  /// In en, this message translates to:
  /// **'Widget Frame Pods'**
  String get customFaceComplicationPods;

  /// Label for the multi-slide cycling album strip.
  ///
  /// In en, this message translates to:
  /// **'Album Slides'**
  String get customFaceSlides;

  /// Button adding another slide to the watch face album (up to 24).
  ///
  /// In en, this message translates to:
  /// **'Add Slide'**
  String get customFaceAddSlide;

  /// Header for the layer Z-order and visibility list.
  ///
  /// In en, this message translates to:
  /// **'Layer Stack'**
  String get customFaceLayerStack;

  /// Dialog title for entering or managing WPA2 Wi-Fi credentials sent to the watch.
  ///
  /// In en, this message translates to:
  /// **'Wi-Fi for Watch'**
  String get wifiCredentialsTitle;

  /// Explanation shown in the Wi-Fi credentials dialog.
  ///
  /// In en, this message translates to:
  /// **'Enter your WPA2 or WPA3 Wi-Fi name and password. Bridge stores them encrypted in Android Keystore and sends them to your watch during setup and sync.'**
  String get wifiCredentialsHint;

  /// Placeholder for Wi-Fi SSID input field.
  ///
  /// In en, this message translates to:
  /// **'Wi-Fi name (SSID)'**
  String get wifiSsidPlaceholder;

  /// Placeholder for WPA2 Wi-Fi password input field.
  ///
  /// In en, this message translates to:
  /// **'Password (8–63 characters)'**
  String get wifiPasswordPlaceholder;

  /// Primary action when watch is connected: save Wi-Fi credentials and send to watch.
  ///
  /// In en, this message translates to:
  /// **'Save & Send to Watch'**
  String get wifiSendToWatch;

  /// Primary action when watch is disconnected: save Wi-Fi credentials for automatic setup transfer.
  ///
  /// In en, this message translates to:
  /// **'Save Wi-Fi'**
  String get wifiSaveForSetup;

  /// Action to send already-saved or root-detected phone Wi-Fi without re-entering the password.
  ///
  /// In en, this message translates to:
  /// **'Send saved / phone Wi-Fi'**
  String get wifiSendExisting;

  /// Destructive action removing saved Wi-Fi credentials from Bridge.
  ///
  /// In en, this message translates to:
  /// **'Clear saved Wi-Fi'**
  String get wifiClearSaved;

  /// Subtitle on the Wi-Fi row showing the currently saved network SSID.
  ///
  /// In en, this message translates to:
  /// **'Saved: {ssid}'**
  String wifiSavedSubtitle(String ssid);

  /// Confirmation message after saving Wi-Fi credentials.
  ///
  /// In en, this message translates to:
  /// **'Wi-Fi saved encrypted in Bridge. It will be sent automatically during watch setup or when you connect.'**
  String get wifiSavedHint;

  /// Confirmation message after clearing saved Wi-Fi credentials.
  ///
  /// In en, this message translates to:
  /// **'Saved Wi-Fi credentials were removed from Bridge.'**
  String get wifiClearedHint;

  /// Validation message shown when Wi-Fi SSID or password fails WPA2 rules.
  ///
  /// In en, this message translates to:
  /// **'Enter a network name (1–32 bytes) and an ASCII password (8–63 characters).'**
  String get wifiInvalidPasswordHint;

  /// Placeholder text in the My Watch inline settings search bar.
  ///
  /// In en, this message translates to:
  /// **'Search Settings'**
  String get searchSettings;

  /// Empty state shown when inline Watch settings search returns no rows.
  ///
  /// In en, this message translates to:
  /// **'No matching settings'**
  String get searchSettingsNoMatches;

  /// Bottom tab label for the combined Health & Fitness tab.
  ///
  /// In en, this message translates to:
  /// **'Health'**
  String get healthTab;

  /// Segmented switcher label for Fitness rings and trends view.
  ///
  /// In en, this message translates to:
  /// **'Fitness'**
  String get fitnessMode;

  /// Segmented switcher label for Health summary and categories view.
  ///
  /// In en, this message translates to:
  /// **'Health'**
  String get healthMode;

  /// Section heading above the grouped Health categories card.
  ///
  /// In en, this message translates to:
  /// **'Health Categories'**
  String get healthCategories;

  /// Section heading above pinned Health summary metric cards.
  ///
  /// In en, this message translates to:
  /// **'Pinned'**
  String get pinnedSection;

  /// Section heading above Fitness trends bento card.
  ///
  /// In en, this message translates to:
  /// **'Trends'**
  String get trendsSection;

  /// Card title for the locally derived sleep efficiency estimate (distinct from native HKDataTypeAppleSleepScore).
  ///
  /// In en, this message translates to:
  /// **'Sleep Efficiency (est.)'**
  String get sleepScoreLabel;

  /// Fitness bento card title for daily step count.
  ///
  /// In en, this message translates to:
  /// **'Step Count'**
  String get stepCountLabel;

  /// Fitness bento card title for daily walking/running distance.
  ///
  /// In en, this message translates to:
  /// **'Step Distance'**
  String get stepDistanceLabel;

  /// Editorial hero card title at the top of the Face Gallery.
  ///
  /// In en, this message translates to:
  /// **'New Watch Faces'**
  String get newFacesHeroTitle;

  /// Editorial hero card caption in the Face Gallery.
  ///
  /// In en, this message translates to:
  /// **'The latest Apple Watch faces.'**
  String get newFacesHeroSubtitle;

  /// Navigation bar title for the Watch Info (i) details screen.
  ///
  /// In en, this message translates to:
  /// **'About Watch'**
  String get watchInfoTitle;

  /// Action pill label inside the All Watches modal sheet.
  ///
  /// In en, this message translates to:
  /// **'Add Watch'**
  String get addWatchAction;

  /// Muted subtitle on the active face row inside the Edit My Faces sheet.
  ///
  /// In en, this message translates to:
  /// **'Current Watch Face'**
  String get currentFaceBadge;

  /// Modal sheet title for the seasonal watch face color pigment catalog.
  ///
  /// In en, this message translates to:
  /// **'Face Colors'**
  String get faceColorsTitle;

  /// Health category row label for Heart Rate, HRV, and ECG.
  ///
  /// In en, this message translates to:
  /// **'Heart'**
  String get heartCategory;

  /// Health category row label for Sleep and Sleep Score.
  ///
  /// In en, this message translates to:
  /// **'Sleep'**
  String get sleepCategory;

  /// Health category row label for Vitals (SpO2, Respiratory, Wrist Temp).
  ///
  /// In en, this message translates to:
  /// **'Vitals'**
  String get vitalsCategory;

  /// Health category row label for recorded Workouts.
  ///
  /// In en, this message translates to:
  /// **'Workouts'**
  String get workoutsCategory;

  /// Health category row label for Running Power, Depth, and Effort metrics.
  ///
  /// In en, this message translates to:
  /// **'Ultra & Performance'**
  String get ultraCategory;

  /// Detail screen title for Activity Rings daily & 7-day breakdown.
  ///
  /// In en, this message translates to:
  /// **'Activity Rings'**
  String get activityDetailTitle;

  /// Button label to view all watch faces in a full grid.
  ///
  /// In en, this message translates to:
  /// **'See All'**
  String get viewAllFaces;

  /// No description provided for @healthSharingSettings.
  ///
  /// In en, this message translates to:
  /// **'Health sharing'**
  String get healthSharingSettings;

  /// No description provided for @healthSharingUnavailable.
  ///
  /// In en, this message translates to:
  /// **'The request could not be completed.'**
  String get healthSharingUnavailable;

  /// No description provided for @healthConnectTitle.
  ///
  /// In en, this message translates to:
  /// **'Share to Health Connect'**
  String get healthConnectTitle;

  /// No description provided for @healthConnectDescription.
  ///
  /// In en, this message translates to:
  /// **'Share permitted Watch data with Health Connect. Use Android Settings to manage access or delete shared records.'**
  String get healthConnectDescription;

  /// No description provided for @healthConnectPermissions.
  ///
  /// In en, this message translates to:
  /// **'Manage permissions'**
  String get healthConnectPermissions;

  /// No description provided for @healthConnectPermissionRequired.
  ///
  /// In en, this message translates to:
  /// **'Permission required'**
  String get healthConnectPermissionRequired;

  /// No description provided for @healthConnectSharing.
  ///
  /// In en, this message translates to:
  /// **'Sharing records…'**
  String get healthConnectSharing;

  /// No description provided for @healthConnectRetry.
  ///
  /// In en, this message translates to:
  /// **'Sharing needs a retry'**
  String get healthConnectRetry;

  /// No description provided for @healthConnectRetryAction.
  ///
  /// In en, this message translates to:
  /// **'Retry sharing'**
  String get healthConnectRetryAction;

  /// No description provided for @healthConnectUpToDate.
  ///
  /// In en, this message translates to:
  /// **'Up to date'**
  String get healthConnectUpToDate;

  /// No description provided for @healthHistoryBackfill.
  ///
  /// In en, this message translates to:
  /// **'Fetch Watch history'**
  String get healthHistoryBackfill;

  /// No description provided for @healthHistoryDescription.
  ///
  /// In en, this message translates to:
  /// **'Request older records your Watch still has. Sync resumes when the Watch reconnects.'**
  String get healthHistoryDescription;

  /// No description provided for @healthHistoryPending.
  ///
  /// In en, this message translates to:
  /// **'History sync queued'**
  String get healthHistoryPending;

  /// No description provided for @healthHistoryComplete.
  ///
  /// In en, this message translates to:
  /// **'History sync complete'**
  String get healthHistoryComplete;

  /// No description provided for @phoneServices.
  ///
  /// In en, this message translates to:
  /// **'Phone Services'**
  String get phoneServices;

  /// No description provided for @phoneCalls.
  ///
  /// In en, this message translates to:
  /// **'Calls'**
  String get phoneCalls;

  /// No description provided for @phoneContacts.
  ///
  /// In en, this message translates to:
  /// **'Contacts'**
  String get phoneContacts;

  /// No description provided for @phoneCallHistory.
  ///
  /// In en, this message translates to:
  /// **'Call History'**
  String get phoneCallHistory;

  /// No description provided for @phoneSmsSync.
  ///
  /// In en, this message translates to:
  /// **'Sync SMS'**
  String get phoneSmsSync;

  /// No description provided for @phoneSmsSend.
  ///
  /// In en, this message translates to:
  /// **'Send SMS from Watch'**
  String get phoneSmsSend;

  /// No description provided for @phoneCallReady.
  ///
  /// In en, this message translates to:
  /// **'Android call access is enabled'**
  String get phoneCallReady;

  /// No description provided for @phoneCallAccess.
  ///
  /// In en, this message translates to:
  /// **'Mobile calls need the Bridge wearable call service enabled on Android.'**
  String get phoneCallAccess;

  /// No description provided for @phoneCallPermission.
  ///
  /// In en, this message translates to:
  /// **'Allow outgoing calls'**
  String get phoneCallPermission;

  /// No description provided for @phoneCallNotificationAccess.
  ///
  /// In en, this message translates to:
  /// **'Allow call notification access'**
  String get phoneCallNotificationAccess;

  /// No description provided for @phoneGrantPermission.
  ///
  /// In en, this message translates to:
  /// **'Grant Android access'**
  String get phoneGrantPermission;

  /// No description provided for @phoneSyncNow.
  ///
  /// In en, this message translates to:
  /// **'Sync now'**
  String get phoneSyncNow;

  /// No description provided for @phoneSmsNumber.
  ///
  /// In en, this message translates to:
  /// **'Receiving SIM number'**
  String get phoneSmsNumber;

  /// No description provided for @phoneSaveNumber.
  ///
  /// In en, this message translates to:
  /// **'Save receiving number'**
  String get phoneSaveNumber;

  /// No description provided for @phoneSmsNumberNeeded.
  ///
  /// In en, this message translates to:
  /// **'Enter the phone number for the receiving SIM.'**
  String get phoneSmsNumberNeeded;

  /// No description provided for @phoneSmsSimNeeded.
  ///
  /// In en, this message translates to:
  /// **'Choose an SMS SIM in Android settings.'**
  String get phoneSmsSimNeeded;

  /// No description provided for @phoneSyncRunning.
  ///
  /// In en, this message translates to:
  /// **'Syncing…'**
  String get phoneSyncRunning;

  /// No description provided for @phoneSyncNeedsWatch.
  ///
  /// In en, this message translates to:
  /// **'Connect your Apple Watch to sync.'**
  String get phoneSyncNeedsWatch;

  /// No description provided for @phoneSyncConfirmed.
  ///
  /// In en, this message translates to:
  /// **'Up to date'**
  String get phoneSyncConfirmed;

  /// No description provided for @phoneSyncTransferred.
  ///
  /// In en, this message translates to:
  /// **'Delivery acknowledged by Watch'**
  String get phoneSyncTransferred;

  /// No description provided for @phoneSyncRetry.
  ///
  /// In en, this message translates to:
  /// **'Sync incomplete. Try again.'**
  String get phoneSyncRetry;

  /// No description provided for @phoneSettingsUnavailable.
  ///
  /// In en, this message translates to:
  /// **'Phone settings unavailable. Try again.'**
  String get phoneSettingsUnavailable;

  /// No description provided for @androidWatchUnlock.
  ///
  /// In en, this message translates to:
  /// **'Unlock phone with Apple Watch'**
  String get androidWatchUnlock;

  /// No description provided for @androidWatchUnlockDetails.
  ///
  /// In en, this message translates to:
  /// **'Wear your unlocked, passcode-protected Watch nearby. After a failed fingerprint, Android can ask the Watch for a fresh proof. Bluetooth signal strength cannot measure distance or prevent relays.'**
  String get androidWatchUnlockDetails;

  /// No description provided for @openUnlockSettings.
  ///
  /// In en, this message translates to:
  /// **'Open unlock settings'**
  String get openUnlockSettings;

  /// Clock settings page title.
  ///
  /// In en, this message translates to:
  /// **'Clock Sync'**
  String get clockSyncTitle;

  /// No description provided for @clockAlarms.
  ///
  /// In en, this message translates to:
  /// **'Alarms'**
  String get clockAlarms;

  /// No description provided for @clockTimers.
  ///
  /// In en, this message translates to:
  /// **'Timers'**
  String get clockTimers;

  /// No description provided for @clockCities.
  ///
  /// In en, this message translates to:
  /// **'World Clock'**
  String get clockCities;

  /// No description provided for @clockShareWithAndroid.
  ///
  /// In en, this message translates to:
  /// **'Share with Android Clock'**
  String get clockShareWithAndroid;

  /// No description provided for @clockSendCities.
  ///
  /// In en, this message translates to:
  /// **'Send Android cities to Watch'**
  String get clockSendCities;

  /// No description provided for @clockSendNow.
  ///
  /// In en, this message translates to:
  /// **'Send Cities Now'**
  String get clockSendNow;

  /// No description provided for @clockBridgeUnavailable.
  ///
  /// In en, this message translates to:
  /// **'Bridge is unavailable.'**
  String get clockBridgeUnavailable;

  /// No description provided for @clockAppUnavailable.
  ///
  /// In en, this message translates to:
  /// **'Phone sharing requires AOSP Clock.'**
  String get clockAppUnavailable;

  /// No description provided for @clockRootRequired.
  ///
  /// In en, this message translates to:
  /// **'Phone sharing requires a rooted Bridge connection.'**
  String get clockRootRequired;

  /// No description provided for @clockAlarmAppUnsupported.
  ///
  /// In en, this message translates to:
  /// **'This AOSP Clock build does not support alarm sharing.'**
  String get clockAlarmAppUnsupported;

  /// No description provided for @clockWatchUnavailable.
  ///
  /// In en, this message translates to:
  /// **'Waiting for Apple Watch.'**
  String get clockWatchUnavailable;

  /// No description provided for @clockSyncing.
  ///
  /// In en, this message translates to:
  /// **'Syncing…'**
  String get clockSyncing;

  /// No description provided for @clockConfirming.
  ///
  /// In en, this message translates to:
  /// **'Waiting for Clock to confirm the change.'**
  String get clockConfirming;

  /// No description provided for @clockRequestFailed.
  ///
  /// In en, this message translates to:
  /// **'Clock sync needs a retry.'**
  String get clockRequestFailed;

  /// No description provided for @clockShortPaused.
  ///
  /// In en, this message translates to:
  /// **'Resume the short paused timer to share it.'**
  String get clockShortPaused;

  /// No description provided for @clockNoCities.
  ///
  /// In en, this message translates to:
  /// **'Add a city in Android Clock to send it to Watch.'**
  String get clockNoCities;

  /// No description provided for @clockSynced.
  ///
  /// In en, this message translates to:
  /// **'Synced'**
  String get clockSynced;

  /// No description provided for @clockCitiesSent.
  ///
  /// In en, this message translates to:
  /// **'{count, plural, one{1 city sent} other{{count} cities sent}}'**
  String clockCitiesSent(int count);

  /// No description provided for @clockNewTimer.
  ///
  /// In en, this message translates to:
  /// **'New Watch Timer'**
  String get clockNewTimer;

  /// No description provided for @clockTimerLabel.
  ///
  /// In en, this message translates to:
  /// **'Label (optional)'**
  String get clockTimerLabel;

  /// No description provided for @clockPause.
  ///
  /// In en, this message translates to:
  /// **'Pause'**
  String get clockPause;

  /// No description provided for @clockResume.
  ///
  /// In en, this message translates to:
  /// **'Resume'**
  String get clockResume;

  /// No description provided for @clockStop.
  ///
  /// In en, this message translates to:
  /// **'Stop'**
  String get clockStop;

  /// No description provided for @clockStart.
  ///
  /// In en, this message translates to:
  /// **'Start'**
  String get clockStart;

  /// No description provided for @clockOn.
  ///
  /// In en, this message translates to:
  /// **'On'**
  String get clockOn;

  /// No description provided for @clockOff.
  ///
  /// In en, this message translates to:
  /// **'Off'**
  String get clockOff;

  /// Export action sheet button to save Apple Health export.xml.
  ///
  /// In en, this message translates to:
  /// **'Export Apple Health XML'**
  String get healthExportAppleXml;

  /// No description provided for @healthBloodGlucose.
  ///
  /// In en, this message translates to:
  /// **'Blood Glucose'**
  String get healthBloodGlucose;

  /// No description provided for @healthBasalBodyTemp.
  ///
  /// In en, this message translates to:
  /// **'Basal Body Temp'**
  String get healthBasalBodyTemp;

  /// No description provided for @healthSoundReduction.
  ///
  /// In en, this message translates to:
  /// **'Sound Reduction'**
  String get healthSoundReduction;

  /// No description provided for @healthWaistCircumference.
  ///
  /// In en, this message translates to:
  /// **'Waist'**
  String get healthWaistCircumference;

  /// No description provided for @healthStairAscent.
  ///
  /// In en, this message translates to:
  /// **'Stair Ascent'**
  String get healthStairAscent;

  /// No description provided for @healthStairDescent.
  ///
  /// In en, this message translates to:
  /// **'Stair Descent'**
  String get healthStairDescent;

  /// No description provided for @healthRowingSpeed.
  ///
  /// In en, this message translates to:
  /// **'Rowing Speed'**
  String get healthRowingSpeed;

  /// No description provided for @healthSkiingSpeed.
  ///
  /// In en, this message translates to:
  /// **'XC Skiing Speed'**
  String get healthSkiingSpeed;

  /// No description provided for @healthPaddleSpeed.
  ///
  /// In en, this message translates to:
  /// **'Paddle Speed'**
  String get healthPaddleSpeed;

  /// No description provided for @healthPhysicalEffort.
  ///
  /// In en, this message translates to:
  /// **'Physical Effort'**
  String get healthPhysicalEffort;

  /// No description provided for @healthSwimStrokes.
  ///
  /// In en, this message translates to:
  /// **'Swim Strokes'**
  String get healthSwimStrokes;

  /// No description provided for @healthPushCount.
  ///
  /// In en, this message translates to:
  /// **'Pushes'**
  String get healthPushCount;

  /// No description provided for @healthWheelchairDistance.
  ///
  /// In en, this message translates to:
  /// **'Wheelchair'**
  String get healthWheelchairDistance;

  /// No description provided for @healthSnowSportsDistance.
  ///
  /// In en, this message translates to:
  /// **'Snow Sports'**
  String get healthSnowSportsDistance;

  /// No description provided for @healthPaddleDistance.
  ///
  /// In en, this message translates to:
  /// **'Paddle Sports'**
  String get healthPaddleDistance;

  /// No description provided for @healthRowingDistance.
  ///
  /// In en, this message translates to:
  /// **'Rowing'**
  String get healthRowingDistance;

  /// No description provided for @healthXcSkiingDistance.
  ///
  /// In en, this message translates to:
  /// **'XC Skiing'**
  String get healthXcSkiingDistance;

  /// No description provided for @healthSkatingDistance.
  ///
  /// In en, this message translates to:
  /// **'Skating'**
  String get healthSkatingDistance;

  /// No description provided for @healthDietaryEnergy.
  ///
  /// In en, this message translates to:
  /// **'Dietary Energy'**
  String get healthDietaryEnergy;

  /// No description provided for @healthDietaryCaffeine.
  ///
  /// In en, this message translates to:
  /// **'Caffeine'**
  String get healthDietaryCaffeine;

  /// No description provided for @healthAlertsRecent.
  ///
  /// In en, this message translates to:
  /// **'Health alerts'**
  String get healthAlertsRecent;

  /// No description provided for @healthAlertHypertension.
  ///
  /// In en, this message translates to:
  /// **'Hypertension (30d) ×{count}'**
  String healthAlertHypertension(int count);

  /// No description provided for @healthAlertLowCardioFitness.
  ///
  /// In en, this message translates to:
  /// **'Low Cardio Fitness (30d) ×{count}'**
  String healthAlertLowCardioFitness(int count);

  /// No description provided for @healthAlertAudioExposure.
  ///
  /// In en, this message translates to:
  /// **'Loud Environment (7d) ×{count}'**
  String healthAlertAudioExposure(int count);

  /// No description provided for @healthAlertHeadphoneAudio.
  ///
  /// In en, this message translates to:
  /// **'Loud Headphones (7d) ×{count}'**
  String healthAlertHeadphoneAudio(int count);

  /// No description provided for @healthAlertWalkingSteadiness.
  ///
  /// In en, this message translates to:
  /// **'Walking Steadiness (30d) ×{count}'**
  String healthAlertWalkingSteadiness(int count);

  /// No description provided for @healthSleepSevenDayTrend.
  ///
  /// In en, this message translates to:
  /// **'7-Night Sleep Trend'**
  String get healthSleepSevenDayTrend;

  /// No description provided for @healthVitalsSevenDayTrend.
  ///
  /// In en, this message translates to:
  /// **'7-Day Vitals Trend'**
  String get healthVitalsSevenDayTrend;

  /// No description provided for @bodyMeasurementsCategory.
  ///
  /// In en, this message translates to:
  /// **'Body Measurements'**
  String get bodyMeasurementsCategory;

  /// No description provided for @mobilityCategory.
  ///
  /// In en, this message translates to:
  /// **'Mobility'**
  String get mobilityCategory;

  /// No description provided for @hearingCategory.
  ///
  /// In en, this message translates to:
  /// **'Hearing'**
  String get hearingCategory;

  /// No description provided for @cycleSymptomsCategory.
  ///
  /// In en, this message translates to:
  /// **'Cycle & Symptoms'**
  String get cycleSymptomsCategory;

  /// No description provided for @mindfulnessHygieneCategory.
  ///
  /// In en, this message translates to:
  /// **'Mindfulness & Hygiene'**
  String get mindfulnessHygieneCategory;

  /// No description provided for @healthWellnessSection.
  ///
  /// In en, this message translates to:
  /// **'WELLNESS & HYGIENE'**
  String get healthWellnessSection;

  /// No description provided for @healthHandwashing.
  ///
  /// In en, this message translates to:
  /// **'Handwashing'**
  String get healthHandwashing;

  /// No description provided for @healthToothbrushing.
  ///
  /// In en, this message translates to:
  /// **'Toothbrushing'**
  String get healthToothbrushing;

  /// No description provided for @healthMenstrualFlow.
  ///
  /// In en, this message translates to:
  /// **'Menstrual Flow'**
  String get healthMenstrualFlow;

  /// No description provided for @healthIntermenstrualBleeding.
  ///
  /// In en, this message translates to:
  /// **'Spotting (30d)'**
  String get healthIntermenstrualBleeding;

  /// No description provided for @healthOvulationTest.
  ///
  /// In en, this message translates to:
  /// **'Ovulation Test'**
  String get healthOvulationTest;

  /// No description provided for @healthCervicalMucus.
  ///
  /// In en, this message translates to:
  /// **'Cervical Mucus'**
  String get healthCervicalMucus;

  /// No description provided for @healthRecentSymptoms.
  ///
  /// In en, this message translates to:
  /// **'Recent Symptoms (7d)'**
  String get healthRecentSymptoms;

  /// No description provided for @healthNoObservedCategories.
  ///
  /// In en, this message translates to:
  /// **'Observed health categories will appear here once synced from your Apple Watch.'**
  String get healthNoObservedCategories;

  /// No description provided for @healthWorkoutStrokes.
  ///
  /// In en, this message translates to:
  /// **'{count} strokes'**
  String healthWorkoutStrokes(int count);

  /// No description provided for @healthWorkoutFlights.
  ///
  /// In en, this message translates to:
  /// **'{count} flights'**
  String healthWorkoutFlights(int count);

  /// No description provided for @notificationWatchSettingsSection.
  ///
  /// In en, this message translates to:
  /// **'Watch Settings'**
  String get notificationWatchSettingsSection;

  /// No description provided for @notificationWatchSettingsFooter.
  ///
  /// In en, this message translates to:
  /// **'Synced natively with your Apple Watch.'**
  String get notificationWatchSettingsFooter;

  /// No description provided for @notificationIndicatorDescription.
  ///
  /// In en, this message translates to:
  /// **'Show a red dot at the top of the watch face for unread notifications.'**
  String get notificationIndicatorDescription;

  /// No description provided for @notificationShowSummaryWhenLocked.
  ///
  /// In en, this message translates to:
  /// **'Show Summary When Locked'**
  String get notificationShowSummaryWhenLocked;

  /// No description provided for @notificationShowSummaryWhenLockedDescription.
  ///
  /// In en, this message translates to:
  /// **'Show brief notification summaries while your Apple Watch is locked.'**
  String get notificationShowSummaryWhenLockedDescription;

  /// No description provided for @notificationTapToShowFull.
  ///
  /// In en, this message translates to:
  /// **'Tap to Show Full Notification'**
  String get notificationTapToShowFull;

  /// No description provided for @notificationTapToShowFullDescription.
  ///
  /// In en, this message translates to:
  /// **'Hide notification details until you tap the alert on your watch.'**
  String get notificationTapToShowFullDescription;

  /// No description provided for @notificationCoverToMuteDescription.
  ///
  /// In en, this message translates to:
  /// **'Rest your palm on the watch display to silence alerts.'**
  String get notificationCoverToMuteDescription;

  /// No description provided for @notificationForwardingSection.
  ///
  /// In en, this message translates to:
  /// **'Phone Forwarding'**
  String get notificationForwardingSection;

  /// No description provided for @notificationWhenPhoneUnlocked.
  ///
  /// In en, this message translates to:
  /// **'When Phone Is Unlocked'**
  String get notificationWhenPhoneUnlocked;

  /// No description provided for @notificationScreenOnAlways.
  ///
  /// In en, this message translates to:
  /// **'Always'**
  String get notificationScreenOnAlways;

  /// No description provided for @notificationScreenOnQuietly.
  ///
  /// In en, this message translates to:
  /// **'Quietly'**
  String get notificationScreenOnQuietly;

  /// No description provided for @notificationScreenOnSkip.
  ///
  /// In en, this message translates to:
  /// **'Skip'**
  String get notificationScreenOnSkip;

  /// No description provided for @notificationScreenOnAlwaysDescription.
  ///
  /// In en, this message translates to:
  /// **'Alert on your watch even while you are using your phone.'**
  String get notificationScreenOnAlwaysDescription;

  /// No description provided for @notificationScreenOnQuietlyDescription.
  ///
  /// In en, this message translates to:
  /// **'Deliver silently to Notification Center on your watch while using your phone.'**
  String get notificationScreenOnQuietlyDescription;

  /// No description provided for @notificationScreenOnSkipDescription.
  ///
  /// In en, this message translates to:
  /// **'Do not forward new alerts while your phone screen is unlocked.'**
  String get notificationScreenOnSkipDescription;

  /// No description provided for @notificationMirrorDnd.
  ///
  /// In en, this message translates to:
  /// **'Mirror Android Do Not Disturb'**
  String get notificationMirrorDnd;

  /// No description provided for @notificationMirrorDndDescription.
  ///
  /// In en, this message translates to:
  /// **'Suppress Watch alerts while Do Not Disturb is active on your phone.'**
  String get notificationMirrorDndDescription;

  /// No description provided for @notificationFilterQuietOff.
  ///
  /// In en, this message translates to:
  /// **'Quiet & Off'**
  String get notificationFilterQuietOff;

  /// No description provided for @notificationEnableAll.
  ///
  /// In en, this message translates to:
  /// **'Enable All'**
  String get notificationEnableAll;

  /// No description provided for @notificationDisableAll.
  ///
  /// In en, this message translates to:
  /// **'Disable All'**
  String get notificationDisableAll;

  /// No description provided for @notificationSummaryCounts.
  ///
  /// In en, this message translates to:
  /// **'{blocked} off · {quiet} quiet'**
  String notificationSummaryCounts(int blocked, int quiet);

  /// No description provided for @notificationAppStatusOff.
  ///
  /// In en, this message translates to:
  /// **'Off'**
  String get notificationAppStatusOff;

  /// No description provided for @notificationAppStatusQuiet.
  ///
  /// In en, this message translates to:
  /// **'Deliver Quietly'**
  String get notificationAppStatusQuiet;

  /// No description provided for @notificationAppStatusRecent.
  ///
  /// In en, this message translates to:
  /// **'Recent'**
  String get notificationAppStatusRecent;

  /// No description provided for @notificationAppAlertDelivery.
  ///
  /// In en, this message translates to:
  /// **'Alert Delivery'**
  String get notificationAppAlertDelivery;

  /// No description provided for @notificationAppAllowNotifications.
  ///
  /// In en, this message translates to:
  /// **'Allow Notifications'**
  String get notificationAppAllowNotifications;

  /// No description provided for @notificationAppDeliverQuietly.
  ///
  /// In en, this message translates to:
  /// **'Deliver Quietly'**
  String get notificationAppDeliverQuietly;

  /// No description provided for @notificationAppNotificationsOff.
  ///
  /// In en, this message translates to:
  /// **'Notifications Off'**
  String get notificationAppNotificationsOff;

  /// No description provided for @notificationGroupingSection.
  ///
  /// In en, this message translates to:
  /// **'Notification Grouping'**
  String get notificationGroupingSection;

  /// No description provided for @notificationGroupingAuto.
  ///
  /// In en, this message translates to:
  /// **'Automatically'**
  String get notificationGroupingAuto;

  /// No description provided for @notificationGroupingByApp.
  ///
  /// In en, this message translates to:
  /// **'By App'**
  String get notificationGroupingByApp;

  /// No description provided for @notificationGroupingOff.
  ///
  /// In en, this message translates to:
  /// **'Off'**
  String get notificationGroupingOff;

  /// No description provided for @notificationSoundSection.
  ///
  /// In en, this message translates to:
  /// **'Sound'**
  String get notificationSoundSection;

  /// No description provided for @notificationSoundOff.
  ///
  /// In en, this message translates to:
  /// **'Sound Off'**
  String get notificationSoundOff;

  /// No description provided for @notificationTestSection.
  ///
  /// In en, this message translates to:
  /// **'Test & Diagnostics'**
  String get notificationTestSection;

  /// No description provided for @notificationCustomizeTest.
  ///
  /// In en, this message translates to:
  /// **'Customize Test Message'**
  String get notificationCustomizeTest;

  /// No description provided for @notificationTestTitlePlaceholder.
  ///
  /// In en, this message translates to:
  /// **'Title (optional)'**
  String get notificationTestTitlePlaceholder;

  /// No description provided for @notificationTestMessagePlaceholder.
  ///
  /// In en, this message translates to:
  /// **'Message (optional)'**
  String get notificationTestMessagePlaceholder;

  /// No description provided for @notificationTestDeliveredTitle.
  ///
  /// In en, this message translates to:
  /// **'Delivered to Apple Watch'**
  String get notificationTestDeliveredTitle;

  /// No description provided for @notificationTestWaiting.
  ///
  /// In en, this message translates to:
  /// **'Waiting for Apple Watch confirmation…'**
  String get notificationTestWaiting;

  /// No description provided for @notificationTestTimedOutTitle.
  ///
  /// In en, this message translates to:
  /// **'No Confirmation Received'**
  String get notificationTestTimedOutTitle;

  /// No description provided for @notificationTestTimedOutDetails.
  ///
  /// In en, this message translates to:
  /// **'The alert was queued, but your Apple Watch did not acknowledge it within 15 seconds.'**
  String get notificationTestTimedOutDetails;

  /// No description provided for @notificationDeliveryDiagnostics.
  ///
  /// In en, this message translates to:
  /// **'Recent Delivery Diagnostics'**
  String get notificationDeliveryDiagnostics;

  /// No description provided for @notificationDiagnosticsEmpty.
  ///
  /// In en, this message translates to:
  /// **'No recent delivery events recorded yet.'**
  String get notificationDiagnosticsEmpty;

  /// No description provided for @notificationDiagnosticsPrivacyNote.
  ///
  /// In en, this message translates to:
  /// **'Only package IDs, timestamps, and status codes are recorded — never notification text.'**
  String get notificationDiagnosticsPrivacyNote;

  /// No description provided for @notificationLastWatchAlertPlayed.
  ///
  /// In en, this message translates to:
  /// **'Last Watch alert: Played'**
  String get notificationLastWatchAlertPlayed;

  /// No description provided for @notificationLastWatchAlertSuppressed.
  ///
  /// In en, this message translates to:
  /// **'Last Watch alert: Delivered quietly'**
  String get notificationLastWatchAlertSuppressed;

  /// No description provided for @notificationLastWatchAlertNone.
  ///
  /// In en, this message translates to:
  /// **'No Watch alert telemetry recorded yet'**
  String get notificationLastWatchAlertNone;

  /// No description provided for @notificationDiagQueued.
  ///
  /// In en, this message translates to:
  /// **'Queued'**
  String get notificationDiagQueued;

  /// No description provided for @notificationDiagAppAck.
  ///
  /// In en, this message translates to:
  /// **'Watch Acknowledged'**
  String get notificationDiagAppAck;

  /// No description provided for @notificationDiagLightsPlayed.
  ///
  /// In en, this message translates to:
  /// **'Watch Alerted'**
  String get notificationDiagLightsPlayed;

  /// No description provided for @notificationDiagLightsSuppressed.
  ///
  /// In en, this message translates to:
  /// **'Delivered Quietly'**
  String get notificationDiagLightsSuppressed;

  /// No description provided for @notificationDiagFailed.
  ///
  /// In en, this message translates to:
  /// **'Delivery Failed'**
  String get notificationDiagFailed;

  /// No description provided for @notificationDiagExpired.
  ///
  /// In en, this message translates to:
  /// **'Delivery Expired'**
  String get notificationDiagExpired;

  /// No description provided for @notificationDiagRejected.
  ///
  /// In en, this message translates to:
  /// **'Rejected'**
  String get notificationDiagRejected;

  /// No description provided for @notificationDiagDismissed.
  ///
  /// In en, this message translates to:
  /// **'Dismissed on Watch'**
  String get notificationDiagDismissed;

  /// No description provided for @notificationDiagReplied.
  ///
  /// In en, this message translates to:
  /// **'Replied from Watch'**
  String get notificationDiagReplied;

  /// No description provided for @notificationDiagAction.
  ///
  /// In en, this message translates to:
  /// **'Action from Watch'**
  String get notificationDiagAction;

  /// No description provided for @notificationDiagSnoozed.
  ///
  /// In en, this message translates to:
  /// **'Snoozed on Watch'**
  String get notificationDiagSnoozed;

  /// No description provided for @notificationDiagImageAttached.
  ///
  /// In en, this message translates to:
  /// **'Image Included'**
  String get notificationDiagImageAttached;

  /// No description provided for @notificationDiagImageDropped.
  ///
  /// In en, this message translates to:
  /// **'Image Not Included'**
  String get notificationDiagImageDropped;

  /// No description provided for @companionServicesSection.
  ///
  /// In en, this message translates to:
  /// **'Media & Services'**
  String get companionServicesSection;

  /// No description provided for @companionServicesFooter.
  ///
  /// In en, this message translates to:
  /// **'Control media playback and live companion feeds mirrored to your Apple Watch.'**
  String get companionServicesFooter;

  /// No description provided for @watchSettingStoredOfflineNotice.
  ///
  /// In en, this message translates to:
  /// **'Saved on this device. Changes will sync when your Apple Watch connects.'**
  String get watchSettingStoredOfflineNotice;

  /// No description provided for @watchSettingUnpairedNotice.
  ///
  /// In en, this message translates to:
  /// **'Pair an Apple Watch to view and change Watch settings.'**
  String get watchSettingUnpairedNotice;

  /// No description provided for @watchSettingCommandRejected.
  ///
  /// In en, this message translates to:
  /// **'This setting change was rejected. Try again when your Apple Watch is ready.'**
  String get watchSettingCommandRejected;

  /// No description provided for @watchSettingCommandFailed.
  ///
  /// In en, this message translates to:
  /// **'Could not send setting to Apple Watch. Check the connection and try again.'**
  String get watchSettingCommandFailed;

  /// No description provided for @watchSettingDismiss.
  ///
  /// In en, this message translates to:
  /// **'Dismiss'**
  String get watchSettingDismiss;

  /// No description provided for @displayBrightnessTitle.
  ///
  /// In en, this message translates to:
  /// **'Display & Brightness'**
  String get displayBrightnessTitle;

  /// No description provided for @displayBrightnessHeader.
  ///
  /// In en, this message translates to:
  /// **'Brightness'**
  String get displayBrightnessHeader;

  /// No description provided for @displayBrightnessLow.
  ///
  /// In en, this message translates to:
  /// **'Low'**
  String get displayBrightnessLow;

  /// No description provided for @displayBrightnessMedium.
  ///
  /// In en, this message translates to:
  /// **'Medium'**
  String get displayBrightnessMedium;

  /// No description provided for @displayBrightnessHigh.
  ///
  /// In en, this message translates to:
  /// **'High'**
  String get displayBrightnessHigh;

  /// No description provided for @displayAlwaysOnHideComplications.
  ///
  /// In en, this message translates to:
  /// **'Hide Sensitive Complications'**
  String get displayAlwaysOnHideComplications;

  /// No description provided for @displayAlwaysOnFooter.
  ///
  /// In en, this message translates to:
  /// **'Always-On keeps the watch face visible when your wrist is down. Hide sensitive complications to obscure personal data while dimmed.'**
  String get displayAlwaysOnFooter;

  /// No description provided for @displayTextSize.
  ///
  /// In en, this message translates to:
  /// **'Text Size'**
  String get displayTextSize;

  /// No description provided for @displayTextSizePreview.
  ///
  /// In en, this message translates to:
  /// **'Apps that support Dynamic Type will adjust to your preferred reading size.'**
  String get displayTextSizePreview;

  /// No description provided for @displayWakeSection.
  ///
  /// In en, this message translates to:
  /// **'Wake'**
  String get displayWakeSection;

  /// No description provided for @displayWakeOnCrownUp.
  ///
  /// In en, this message translates to:
  /// **'Wake on Crown Up'**
  String get displayWakeOnCrownUp;

  /// No description provided for @displayWakeDuration.
  ///
  /// In en, this message translates to:
  /// **'Wake Duration'**
  String get displayWakeDuration;

  /// No description provided for @displayWakeFor15Seconds.
  ///
  /// In en, this message translates to:
  /// **'Wake for 15 Seconds'**
  String get displayWakeFor15Seconds;

  /// No description provided for @displayWakeFor70Seconds.
  ///
  /// In en, this message translates to:
  /// **'Wake for 70 Seconds'**
  String get displayWakeFor70Seconds;

  /// No description provided for @displayWakeDurationFooter.
  ///
  /// In en, this message translates to:
  /// **'Choose how long the Apple Watch display stays on when you tap to wake it.'**
  String get displayWakeDurationFooter;

  /// No description provided for @appViewTitle.
  ///
  /// In en, this message translates to:
  /// **'App View'**
  String get appViewTitle;

  /// No description provided for @appViewGrid.
  ///
  /// In en, this message translates to:
  /// **'Grid View'**
  String get appViewGrid;

  /// No description provided for @appViewList.
  ///
  /// In en, this message translates to:
  /// **'List View'**
  String get appViewList;

  /// No description provided for @appViewFooter.
  ///
  /// In en, this message translates to:
  /// **'Choose whether apps on your Apple Watch appear as a cloud of icons in Grid View or an alphabetical List View.'**
  String get appViewFooter;

  /// No description provided for @watchOrientationTitle.
  ///
  /// In en, this message translates to:
  /// **'Watch Orientation'**
  String get watchOrientationTitle;

  /// No description provided for @orientationWearWatchOn.
  ///
  /// In en, this message translates to:
  /// **'Wear Watch On'**
  String get orientationWearWatchOn;

  /// No description provided for @orientationCrownOnLeft.
  ///
  /// In en, this message translates to:
  /// **'Digital Crown on Left Side'**
  String get orientationCrownOnLeft;

  /// No description provided for @orientationCrownOnRight.
  ///
  /// In en, this message translates to:
  /// **'Digital Crown on Right Side'**
  String get orientationCrownOnRight;

  /// No description provided for @orientationFooter.
  ///
  /// In en, this message translates to:
  /// **'Choosing your wrist and Digital Crown preference lets Apple Watch wake when you raise your wrist and orient the display properly.'**
  String get orientationFooter;

  /// No description provided for @returnToClockTitle.
  ///
  /// In en, this message translates to:
  /// **'Return to Clock'**
  String get returnToClockTitle;

  /// No description provided for @returnToClockAlways.
  ///
  /// In en, this message translates to:
  /// **'Always'**
  String get returnToClockAlways;

  /// No description provided for @returnToClockAfter2Minutes.
  ///
  /// In en, this message translates to:
  /// **'After 2 Minutes'**
  String get returnToClockAfter2Minutes;

  /// No description provided for @returnToClockAfter1Hour.
  ///
  /// In en, this message translates to:
  /// **'After 1 Hour'**
  String get returnToClockAfter1Hour;

  /// No description provided for @returnToClockPressCrown.
  ///
  /// In en, this message translates to:
  /// **'When Digital Crown Pressed'**
  String get returnToClockPressCrown;

  /// No description provided for @returnToClockFooter.
  ///
  /// In en, this message translates to:
  /// **'Choose when Apple Watch returns to the watch face from an open app after the screen sleeps.'**
  String get returnToClockFooter;

  /// No description provided for @generalAutoLaunchSection.
  ///
  /// In en, this message translates to:
  /// **'Auto-Launch'**
  String get generalAutoLaunchSection;

  /// No description provided for @generalAutoLaunchAudioApps.
  ///
  /// In en, this message translates to:
  /// **'Auto-Launch Audio Apps'**
  String get generalAutoLaunchAudioApps;

  /// No description provided for @generalAutoLaunchPhone.
  ///
  /// In en, this message translates to:
  /// **'Auto-Launch Phone Controls'**
  String get generalAutoLaunchPhone;

  /// No description provided for @generalFeaturesSection.
  ///
  /// In en, this message translates to:
  /// **'Features'**
  String get generalFeaturesSection;

  /// No description provided for @generalNightstandMode.
  ///
  /// In en, this message translates to:
  /// **'Nightstand Mode'**
  String get generalNightstandMode;

  /// No description provided for @generalEnableScreenshots.
  ///
  /// In en, this message translates to:
  /// **'Enable Screenshots'**
  String get generalEnableScreenshots;

  /// No description provided for @generalBackgroundAppRefresh.
  ///
  /// In en, this message translates to:
  /// **'Background App Refresh'**
  String get generalBackgroundAppRefresh;

  /// No description provided for @generalHandoff.
  ///
  /// In en, this message translates to:
  /// **'Enable Handoff'**
  String get generalHandoff;

  /// No description provided for @generalFocusSection.
  ///
  /// In en, this message translates to:
  /// **'Focus & Do Not Disturb'**
  String get generalFocusSection;

  /// No description provided for @generalMirrorDnd.
  ///
  /// In en, this message translates to:
  /// **'Mirror Do Not Disturb'**
  String get generalMirrorDnd;

  /// No description provided for @generalWorkoutDnd.
  ///
  /// In en, this message translates to:
  /// **'Workout Do Not Disturb'**
  String get generalWorkoutDnd;

  /// No description provided for @generalUnitsSection.
  ///
  /// In en, this message translates to:
  /// **'Units & Measurement'**
  String get generalUnitsSection;

  /// No description provided for @generalTemperatureUnit.
  ///
  /// In en, this message translates to:
  /// **'Temperature'**
  String get generalTemperatureUnit;

  /// No description provided for @unitCelsius.
  ///
  /// In en, this message translates to:
  /// **'Celsius (°C)'**
  String get unitCelsius;

  /// No description provided for @unitFahrenheit.
  ///
  /// In en, this message translates to:
  /// **'Fahrenheit (°F)'**
  String get unitFahrenheit;

  /// No description provided for @generalMeasurementSystem.
  ///
  /// In en, this message translates to:
  /// **'Measurement System'**
  String get generalMeasurementSystem;

  /// No description provided for @unitMetric.
  ///
  /// In en, this message translates to:
  /// **'Metric'**
  String get unitMetric;

  /// No description provided for @unitUS.
  ///
  /// In en, this message translates to:
  /// **'US'**
  String get unitUS;

  /// No description provided for @unitUK.
  ///
  /// In en, this message translates to:
  /// **'UK'**
  String get unitUK;

  /// No description provided for @watchClockTitle.
  ///
  /// In en, this message translates to:
  /// **'Clock'**
  String get watchClockTitle;

  /// No description provided for @clockWatchSettingsSection.
  ///
  /// In en, this message translates to:
  /// **'Watch Clock'**
  String get clockWatchSettingsSection;

  /// No description provided for @clockSpeakTime.
  ///
  /// In en, this message translates to:
  /// **'Speak Time'**
  String get clockSpeakTime;

  /// No description provided for @clockSpeakTimeControlWithSilent.
  ///
  /// In en, this message translates to:
  /// **'Control With Silent Mode'**
  String get clockSpeakTimeControlWithSilent;

  /// No description provided for @clockSpeakTimeAlways.
  ///
  /// In en, this message translates to:
  /// **'Always Speak'**
  String get clockSpeakTimeAlways;

  /// No description provided for @clockSpeakTimeCharacterVoice.
  ///
  /// In en, this message translates to:
  /// **'Character Voices'**
  String get clockSpeakTimeCharacterVoice;

  /// No description provided for @clockChimes.
  ///
  /// In en, this message translates to:
  /// **'Chimes'**
  String get clockChimes;

  /// No description provided for @clockChimesSchedule.
  ///
  /// In en, this message translates to:
  /// **'Schedule'**
  String get clockChimesSchedule;

  /// No description provided for @clockChimesHourly.
  ///
  /// In en, this message translates to:
  /// **'Hourly'**
  String get clockChimesHourly;

  /// No description provided for @clockChimesEvery30Minutes.
  ///
  /// In en, this message translates to:
  /// **'Every 30 Minutes'**
  String get clockChimesEvery30Minutes;

  /// No description provided for @clockChimesEvery15Minutes.
  ///
  /// In en, this message translates to:
  /// **'Every 15 Minutes'**
  String get clockChimesEvery15Minutes;

  /// No description provided for @clockChimesSound.
  ///
  /// In en, this message translates to:
  /// **'Sounds'**
  String get clockChimesSound;

  /// No description provided for @clockChimesBells.
  ///
  /// In en, this message translates to:
  /// **'Bells'**
  String get clockChimesBells;

  /// No description provided for @clockChimesBirds.
  ///
  /// In en, this message translates to:
  /// **'Birds'**
  String get clockChimesBirds;

  /// No description provided for @clockTapticTime.
  ///
  /// In en, this message translates to:
  /// **'Taptic Time'**
  String get clockTapticTime;

  /// No description provided for @clockTapticTimeStyle.
  ///
  /// In en, this message translates to:
  /// **'Taptic Time Style'**
  String get clockTapticTimeStyle;

  /// No description provided for @clockTapticTimeDigits.
  ///
  /// In en, this message translates to:
  /// **'Digits'**
  String get clockTapticTimeDigits;

  /// No description provided for @clockTapticTimeTerse.
  ///
  /// In en, this message translates to:
  /// **'Terse'**
  String get clockTapticTimeTerse;

  /// No description provided for @clockTapticTimeMorse.
  ///
  /// In en, this message translates to:
  /// **'Morse Code'**
  String get clockTapticTimeMorse;

  /// No description provided for @clockTapticTimeSpeed.
  ///
  /// In en, this message translates to:
  /// **'Taptic Time Speed'**
  String get clockTapticTimeSpeed;

  /// No description provided for @clockAndroidSyncSection.
  ///
  /// In en, this message translates to:
  /// **'Android Clock Sync'**
  String get clockAndroidSyncSection;

  /// No description provided for @soundsHapticsTitle.
  ///
  /// In en, this message translates to:
  /// **'Sounds & Haptics'**
  String get soundsHapticsTitle;

  /// No description provided for @soundsHapticsSection.
  ///
  /// In en, this message translates to:
  /// **'Haptics'**
  String get soundsHapticsSection;

  /// No description provided for @soundsProminentHaptic.
  ///
  /// In en, this message translates to:
  /// **'Prominent Haptic'**
  String get soundsProminentHaptic;

  /// No description provided for @soundsHapticsFooter.
  ///
  /// In en, this message translates to:
  /// **'Crown Haptics gives tactile feedback when you rotate the Digital Crown. Prominent Haptic pre-announces common alerts.'**
  String get soundsHapticsFooter;

  /// No description provided for @soundsGesturesSection.
  ///
  /// In en, this message translates to:
  /// **'Gestures & Alerts'**
  String get soundsGesturesSection;

  /// No description provided for @soundsAudioControlTitle.
  ///
  /// In en, this message translates to:
  /// **'Controlled on Apple Watch'**
  String get soundsAudioControlTitle;

  /// No description provided for @soundsAudioControlNotice.
  ///
  /// In en, this message translates to:
  /// **'Silent Mode, Alert Volume, and Haptic Alert Strength are controlled directly on your Apple Watch. watchOS manages live audio levels over Apple\'s separate NanoAudioControl protocol rather than preference sync.'**
  String get soundsAudioControlNotice;

  /// No description provided for @gesturesTitle.
  ///
  /// In en, this message translates to:
  /// **'Gestures'**
  String get gesturesTitle;

  /// No description provided for @gesturesHandSection.
  ///
  /// In en, this message translates to:
  /// **'Hand Gestures'**
  String get gesturesHandSection;

  /// No description provided for @gesturesAllHandGestures.
  ///
  /// In en, this message translates to:
  /// **'All Hand Gestures'**
  String get gesturesAllHandGestures;

  /// No description provided for @gesturesHandFooter.
  ///
  /// In en, this message translates to:
  /// **'Enable one-handed watchOS gestures such as Double Tap and Wrist Flick.'**
  String get gesturesHandFooter;

  /// No description provided for @gesturesDoubleTapPlayback.
  ///
  /// In en, this message translates to:
  /// **'Playback'**
  String get gesturesDoubleTapPlayback;

  /// No description provided for @gesturesDoubleTapPlayPause.
  ///
  /// In en, this message translates to:
  /// **'Play / Pause'**
  String get gesturesDoubleTapPlayPause;

  /// No description provided for @gesturesDoubleTapSkip.
  ///
  /// In en, this message translates to:
  /// **'Skip'**
  String get gesturesDoubleTapSkip;

  /// No description provided for @gesturesDoubleTapSmartStack.
  ///
  /// In en, this message translates to:
  /// **'Smart Stack'**
  String get gesturesDoubleTapSmartStack;

  /// No description provided for @gesturesDoubleTapAdvance.
  ///
  /// In en, this message translates to:
  /// **'Advance'**
  String get gesturesDoubleTapAdvance;

  /// No description provided for @gesturesDoubleTapSelect.
  ///
  /// In en, this message translates to:
  /// **'Select'**
  String get gesturesDoubleTapSelect;

  /// No description provided for @gesturesIgnoreVisionPro.
  ///
  /// In en, this message translates to:
  /// **'Ignore While Wearing Apple Vision Pro'**
  String get gesturesIgnoreVisionPro;

  /// No description provided for @gesturesDoubleTapFooter.
  ///
  /// In en, this message translates to:
  /// **'Tap your index finger and thumb together twice to control media playback or browse your Smart Stack.'**
  String get gesturesDoubleTapFooter;

  /// No description provided for @gesturesWristCoverSection.
  ///
  /// In en, this message translates to:
  /// **'Wrist & Cover'**
  String get gesturesWristCoverSection;

  /// No description provided for @gesturesWristFlick.
  ///
  /// In en, this message translates to:
  /// **'Wrist Flick'**
  String get gesturesWristFlick;

  /// No description provided for @gesturesWristCoverFooter.
  ///
  /// In en, this message translates to:
  /// **'Flick your wrist away to dismiss alerts and timers, or cover the display with your palm to mute incoming alerts.'**
  String get gesturesWristCoverFooter;

  /// No description provided for @accessibilityTitle.
  ///
  /// In en, this message translates to:
  /// **'Accessibility'**
  String get accessibilityTitle;

  /// No description provided for @accessibilityVisionSection.
  ///
  /// In en, this message translates to:
  /// **'Vision'**
  String get accessibilityVisionSection;

  /// No description provided for @accessibilityZoom.
  ///
  /// In en, this message translates to:
  /// **'Zoom'**
  String get accessibilityZoom;

  /// No description provided for @accessibilityGrayscale.
  ///
  /// In en, this message translates to:
  /// **'Grayscale'**
  String get accessibilityGrayscale;

  /// No description provided for @accessibilityReduceTransparency.
  ///
  /// In en, this message translates to:
  /// **'Reduce Transparency'**
  String get accessibilityReduceTransparency;

  /// No description provided for @accessibilityIncreaseContrast.
  ///
  /// In en, this message translates to:
  /// **'Increase Contrast'**
  String get accessibilityIncreaseContrast;

  /// No description provided for @accessibilityOnOffLabels.
  ///
  /// In en, this message translates to:
  /// **'On/Off Labels'**
  String get accessibilityOnOffLabels;

  /// No description provided for @accessibilityButtonShapes.
  ///
  /// In en, this message translates to:
  /// **'Button Shapes'**
  String get accessibilityButtonShapes;

  /// No description provided for @accessibilityMinimumBrightness.
  ///
  /// In en, this message translates to:
  /// **'Minimum Brightness'**
  String get accessibilityMinimumBrightness;

  /// No description provided for @accessibilityVisionFooter.
  ///
  /// In en, this message translates to:
  /// **'Minimum Brightness raises the dimmest display floor so text remains easier to read in dark environments.'**
  String get accessibilityVisionFooter;

  /// No description provided for @accessibilityMotionSection.
  ///
  /// In en, this message translates to:
  /// **'Motion'**
  String get accessibilityMotionSection;

  /// No description provided for @accessibilityReduceMotion.
  ///
  /// In en, this message translates to:
  /// **'Reduce Motion'**
  String get accessibilityReduceMotion;

  /// No description provided for @accessibilityAutoplayMessageEffects.
  ///
  /// In en, this message translates to:
  /// **'Auto-Play Message Effects'**
  String get accessibilityAutoplayMessageEffects;

  /// No description provided for @accessibilityMotionFooter.
  ///
  /// In en, this message translates to:
  /// **'Reduce Motion limits user interface animations, including icon parallax and app transitions.'**
  String get accessibilityMotionFooter;

  /// No description provided for @accessibilityHearingSection.
  ///
  /// In en, this message translates to:
  /// **'Hearing'**
  String get accessibilityHearingSection;

  /// No description provided for @accessibilityMonoAudio.
  ///
  /// In en, this message translates to:
  /// **'Mono Audio'**
  String get accessibilityMonoAudio;

  /// No description provided for @accessibilityAudioBalance.
  ///
  /// In en, this message translates to:
  /// **'Audio Balance'**
  String get accessibilityAudioBalance;

  /// No description provided for @accessibilityAudioBalanceLeftShort.
  ///
  /// In en, this message translates to:
  /// **'L'**
  String get accessibilityAudioBalanceLeftShort;

  /// No description provided for @accessibilityAudioBalanceRightShort.
  ///
  /// In en, this message translates to:
  /// **'R'**
  String get accessibilityAudioBalanceRightShort;

  /// No description provided for @accessibilityAudioBalanceCenter.
  ///
  /// In en, this message translates to:
  /// **'Center'**
  String get accessibilityAudioBalanceCenter;

  /// No description provided for @accessibilityAudioBalanceLeft.
  ///
  /// In en, this message translates to:
  /// **'Left {percent}%'**
  String accessibilityAudioBalanceLeft(int percent);

  /// No description provided for @accessibilityAudioBalanceRight.
  ///
  /// In en, this message translates to:
  /// **'Right {percent}%'**
  String accessibilityAudioBalanceRight(int percent);

  /// No description provided for @accessibilityAudioBalanceFooter.
  ///
  /// In en, this message translates to:
  /// **'Combine left and right audio channels with Mono Audio, or adjust the stereo volume balance between left and right channels.'**
  String get accessibilityAudioBalanceFooter;

  /// No description provided for @accessibilityMotorSection.
  ///
  /// In en, this message translates to:
  /// **'Motor'**
  String get accessibilityMotorSection;

  /// No description provided for @accessibilityAssistiveTouch.
  ///
  /// In en, this message translates to:
  /// **'AssistiveTouch'**
  String get accessibilityAssistiveTouch;

  /// No description provided for @accessibilityQuickActions.
  ///
  /// In en, this message translates to:
  /// **'Quick Actions'**
  String get accessibilityQuickActions;

  /// No description provided for @accessibilityQuickActionsWhenAssistiveTouch.
  ///
  /// In en, this message translates to:
  /// **'When AssistiveTouch Is On'**
  String get accessibilityQuickActionsWhenAssistiveTouch;

  /// No description provided for @accessibilityQuickActionsOn.
  ///
  /// In en, this message translates to:
  /// **'On'**
  String get accessibilityQuickActionsOn;

  /// No description provided for @accessibilityQuickActionsOff.
  ///
  /// In en, this message translates to:
  /// **'Off'**
  String get accessibilityQuickActionsOff;

  /// No description provided for @accessibilityMotorFooter.
  ///
  /// In en, this message translates to:
  /// **'Use AssistiveTouch and Quick Actions to navigate Apple Watch and respond to alerts without touching the display.'**
  String get accessibilityMotorFooter;

  /// No description provided for @privacySensorsTitle.
  ///
  /// In en, this message translates to:
  /// **'Privacy & Sensors'**
  String get privacySensorsTitle;

  /// No description provided for @privacyHeartSection.
  ///
  /// In en, this message translates to:
  /// **'Heart & Notifications'**
  String get privacyHeartSection;

  /// No description provided for @privacyHighHrThreshold.
  ///
  /// In en, this message translates to:
  /// **'High Heart Rate Threshold'**
  String get privacyHighHrThreshold;

  /// No description provided for @privacyLowHrThreshold.
  ///
  /// In en, this message translates to:
  /// **'Low Heart Rate Threshold'**
  String get privacyLowHrThreshold;

  /// No description provided for @privacyHrBpmValue.
  ///
  /// In en, this message translates to:
  /// **'{bpm} BPM'**
  String privacyHrBpmValue(int bpm);

  /// No description provided for @privacyIrregularRhythmNotifications.
  ///
  /// In en, this message translates to:
  /// **'Irregular Rhythm Notifications'**
  String get privacyIrregularRhythmNotifications;

  /// No description provided for @privacyCardioFitnessNotifications.
  ///
  /// In en, this message translates to:
  /// **'Cardio Fitness Notifications'**
  String get privacyCardioFitnessNotifications;

  /// No description provided for @privacyHeartFooter.
  ///
  /// In en, this message translates to:
  /// **'Apple Watch can alert you when your heart rate stays above or below a selected threshold while inactive, or when irregular rhythms or low cardio fitness are detected.'**
  String get privacyHeartFooter;

  /// No description provided for @privacyHealthSensorsSection.
  ///
  /// In en, this message translates to:
  /// **'Health & Fitness Sensors'**
  String get privacyHealthSensorsSection;

  /// No description provided for @privacyFitnessTracking.
  ///
  /// In en, this message translates to:
  /// **'Fitness Tracking'**
  String get privacyFitnessTracking;

  /// No description provided for @privacyTimeInDaylight.
  ///
  /// In en, this message translates to:
  /// **'Time in Daylight'**
  String get privacyTimeInDaylight;

  /// No description provided for @privacyHealthSensorsFooter.
  ///
  /// In en, this message translates to:
  /// **'Sensors measure body motion, respiratory rate during sleep, and ambient daylight exposure to populate Health and Activity metrics.'**
  String get privacyHealthSensorsFooter;

  /// No description provided for @privacyBloodOxygenMeasurements.
  ///
  /// In en, this message translates to:
  /// **'Blood Oxygen Measurements'**
  String get privacyBloodOxygenMeasurements;

  /// No description provided for @privacyBloodOxygenInSleep.
  ///
  /// In en, this message translates to:
  /// **'In Sleep Focus'**
  String get privacyBloodOxygenInSleep;

  /// No description provided for @privacyBloodOxygenInTheater.
  ///
  /// In en, this message translates to:
  /// **'In Theater Mode'**
  String get privacyBloodOxygenInTheater;

  /// No description provided for @privacyBloodOxygenFooter.
  ///
  /// In en, this message translates to:
  /// **'Allow background Blood Oxygen measurements during Sleep Focus or Theater Mode. The bright red sensor light may be visible in dark rooms.'**
  String get privacyBloodOxygenFooter;

  /// No description provided for @privacyLockScreenSection.
  ///
  /// In en, this message translates to:
  /// **'Lock Screen Privacy'**
  String get privacyLockScreenSection;

  /// No description provided for @privacyShowComplicationsWhenLocked.
  ///
  /// In en, this message translates to:
  /// **'Show Complication Data When Locked'**
  String get privacyShowComplicationsWhenLocked;

  /// No description provided for @privacyShowComplicationsLockedFooter.
  ///
  /// In en, this message translates to:
  /// **'When off, personal data inside watch face complications is hidden whenever Apple Watch is locked.'**
  String get privacyShowComplicationsLockedFooter;

  /// No description provided for @updateTermsTitle.
  ///
  /// In en, this message translates to:
  /// **'Terms and Conditions'**
  String get updateTermsTitle;

  /// No description provided for @updateReadTerms.
  ///
  /// In en, this message translates to:
  /// **'Read Terms and Conditions'**
  String get updateReadTerms;

  /// No description provided for @updateTermsAgree.
  ///
  /// In en, this message translates to:
  /// **'Agree'**
  String get updateTermsAgree;

  /// No description provided for @updateTermsLoadFailed.
  ///
  /// In en, this message translates to:
  /// **'Could not load the update agreement. Refresh status and try again.'**
  String get updateTermsLoadFailed;

  /// No description provided for @updateTermsReady.
  ///
  /// In en, this message translates to:
  /// **'Review and accept Apple’s update agreement below before downloading.'**
  String get updateTermsReady;

  /// No description provided for @updateTermsLegacyUnavailable.
  ///
  /// In en, this message translates to:
  /// **'watchOS 5 does not have an on-watch Software Update menu. Waiting for Apple’s update agreement to load here — check your Internet connection and tap Refresh Status to retry.'**
  String get updateTermsLegacyUnavailable;

  /// No description provided for @pingWatchTitle.
  ///
  /// In en, this message translates to:
  /// **'Ping Apple Watch'**
  String get pingWatchTitle;

  /// No description provided for @pingWatchQueued.
  ///
  /// In en, this message translates to:
  /// **'Ping sent to Apple Watch.'**
  String get pingWatchQueued;

  /// No description provided for @pingWatchFailed.
  ///
  /// In en, this message translates to:
  /// **'Could not ping Apple Watch.'**
  String get pingWatchFailed;

  /// No description provided for @restartWatchTitle.
  ///
  /// In en, this message translates to:
  /// **'Restart Apple Watch'**
  String get restartWatchTitle;

  /// No description provided for @restartWatchConfirmDetail.
  ///
  /// In en, this message translates to:
  /// **'This performs an ordinary restart of your Apple Watch and does not erase any data. Only one restart can be requested per connection session, and it is unavailable while editing watch faces.'**
  String get restartWatchConfirmDetail;

  /// No description provided for @restartWatchAction.
  ///
  /// In en, this message translates to:
  /// **'Restart'**
  String get restartWatchAction;

  /// No description provided for @restartWatchQueued.
  ///
  /// In en, this message translates to:
  /// **'Restart requested. Your Apple Watch will reboot shortly.'**
  String get restartWatchQueued;

  /// No description provided for @restartWatchRejected.
  ///
  /// In en, this message translates to:
  /// **'Restart request rejected. Wait for watch face edits to finish or reconnect.'**
  String get restartWatchRejected;

  /// No description provided for @restartWatchUnavailable.
  ///
  /// In en, this message translates to:
  /// **'Restart is unavailable right now.'**
  String get restartWatchUnavailable;

  /// No description provided for @sysdiagnoseSectionTitle.
  ///
  /// In en, this message translates to:
  /// **'Watch Sysdiagnose'**
  String get sysdiagnoseSectionTitle;

  /// No description provided for @sysdiagnoseListArchives.
  ///
  /// In en, this message translates to:
  /// **'List Watch Sysdiagnose Archives'**
  String get sysdiagnoseListArchives;

  /// No description provided for @sysdiagnoseCollect.
  ///
  /// In en, this message translates to:
  /// **'Collect Watch Sysdiagnose'**
  String get sysdiagnoseCollect;

  /// No description provided for @sysdiagnoseCollectConfirmTitle.
  ///
  /// In en, this message translates to:
  /// **'Collect Watch Sysdiagnose?'**
  String get sysdiagnoseCollectConfirmTitle;

  /// No description provided for @sysdiagnoseCollectConfirmDetail.
  ///
  /// In en, this message translates to:
  /// **'This starts a non-destructive diagnostic capture on your Apple Watch. It takes several minutes and does not erase any data.'**
  String get sysdiagnoseCollectConfirmDetail;

  /// No description provided for @sysdiagnoseCollectAction.
  ///
  /// In en, this message translates to:
  /// **'Collect'**
  String get sysdiagnoseCollectAction;

  /// No description provided for @sysdiagnoseRequestQueued.
  ///
  /// In en, this message translates to:
  /// **'Request queued. Waiting for Watch reply.'**
  String get sysdiagnoseRequestQueued;

  /// No description provided for @sysdiagnoseRequestFailed.
  ///
  /// In en, this message translates to:
  /// **'Sysdiagnose request could not be sent.'**
  String get sysdiagnoseRequestFailed;

  /// No description provided for @sysdiagnoseArchivesCount.
  ///
  /// In en, this message translates to:
  /// **'{count, plural, =0{No sysdiagnose archives on Apple Watch} one{1 archive on Apple Watch} other{{count} archives on Apple Watch}}'**
  String sysdiagnoseArchivesCount(int count);

  /// No description provided for @clockNewAlarm.
  ///
  /// In en, this message translates to:
  /// **'New Watch Alarm'**
  String get clockNewAlarm;

  /// No description provided for @clockEditAlarm.
  ///
  /// In en, this message translates to:
  /// **'Edit Watch Alarm'**
  String get clockEditAlarm;

  /// No description provided for @clockAlarmEditAction.
  ///
  /// In en, this message translates to:
  /// **'Edit'**
  String get clockAlarmEditAction;

  /// No description provided for @clockAlarmDeleteAction.
  ///
  /// In en, this message translates to:
  /// **'Delete'**
  String get clockAlarmDeleteAction;

  /// No description provided for @clockAlarmSaveAction.
  ///
  /// In en, this message translates to:
  /// **'Save'**
  String get clockAlarmSaveAction;

  /// No description provided for @clockRepeatNever.
  ///
  /// In en, this message translates to:
  /// **'Never'**
  String get clockRepeatNever;

  /// No description provided for @clockRepeatEveryDay.
  ///
  /// In en, this message translates to:
  /// **'Every day'**
  String get clockRepeatEveryDay;

  /// No description provided for @clockRepeatWeekdays.
  ///
  /// In en, this message translates to:
  /// **'Weekdays'**
  String get clockRepeatWeekdays;

  /// No description provided for @clockRepeatWeekends.
  ///
  /// In en, this message translates to:
  /// **'Weekends'**
  String get clockRepeatWeekends;

  /// No description provided for @weekdayMonShort.
  ///
  /// In en, this message translates to:
  /// **'Mon'**
  String get weekdayMonShort;

  /// No description provided for @weekdayTueShort.
  ///
  /// In en, this message translates to:
  /// **'Tue'**
  String get weekdayTueShort;

  /// No description provided for @weekdayWedShort.
  ///
  /// In en, this message translates to:
  /// **'Wed'**
  String get weekdayWedShort;

  /// No description provided for @weekdayThuShort.
  ///
  /// In en, this message translates to:
  /// **'Thu'**
  String get weekdayThuShort;

  /// No description provided for @weekdayFriShort.
  ///
  /// In en, this message translates to:
  /// **'Fri'**
  String get weekdayFriShort;

  /// No description provided for @weekdaySatShort.
  ///
  /// In en, this message translates to:
  /// **'Sat'**
  String get weekdaySatShort;

  /// No description provided for @weekdaySunShort.
  ///
  /// In en, this message translates to:
  /// **'Sun'**
  String get weekdaySunShort;

  /// No description provided for @clockAppUnavailableDirectOk.
  ///
  /// In en, this message translates to:
  /// **'Android Clock mirroring requires AOSP Clock. Direct Watch alarms and timers work without it.'**
  String get clockAppUnavailableDirectOk;

  /// No description provided for @clockRootRequiredDirectOk.
  ///
  /// In en, this message translates to:
  /// **'Android Clock mirroring requires a rooted Bridge connection. Direct Watch alarms and timers work without root.'**
  String get clockRootRequiredDirectOk;

  /// No description provided for @wifiSecurityLabel.
  ///
  /// In en, this message translates to:
  /// **'Security'**
  String get wifiSecurityLabel;

  /// No description provided for @wifiSecurityWpa2.
  ///
  /// In en, this message translates to:
  /// **'WPA2'**
  String get wifiSecurityWpa2;

  /// No description provided for @wifiSecurityWpa2Wpa3.
  ///
  /// In en, this message translates to:
  /// **'WPA2/3'**
  String get wifiSecurityWpa2Wpa3;

  /// No description provided for @wifiSecurityWpa3.
  ///
  /// In en, this message translates to:
  /// **'WPA3'**
  String get wifiSecurityWpa3;

  /// No description provided for @wifiHiddenNetwork.
  ///
  /// In en, this message translates to:
  /// **'Hidden Network'**
  String get wifiHiddenNetwork;

  /// No description provided for @healthConnectNewPermissionsHint.
  ///
  /// In en, this message translates to:
  /// **'New Health Connect permissions are available to grant.'**
  String get healthConnectNewPermissionsHint;

  /// No description provided for @desktopFacesConnectToLoad.
  ///
  /// In en, this message translates to:
  /// **'Connect your watch to load its faces.'**
  String get desktopFacesConnectToLoad;

  /// No description provided for @desktopFacesRefreshForComplete.
  ///
  /// In en, this message translates to:
  /// **'Refresh to load the complete collection.'**
  String get desktopFacesRefreshForComplete;

  /// No description provided for @desktopFacesNoneReported.
  ///
  /// In en, this message translates to:
  /// **'No installed faces were reported.'**
  String get desktopFacesNoneReported;

  /// No description provided for @desktopFacesTapToSelect.
  ///
  /// In en, this message translates to:
  /// **'Tap a face to make it current. The checkmark follows the watch.'**
  String get desktopFacesTapToSelect;

  /// No description provided for @desktopFacesRefresh.
  ///
  /// In en, this message translates to:
  /// **'Refresh faces'**
  String get desktopFacesRefresh;

  /// No description provided for @desktopFacesAddMakesCurrent.
  ///
  /// In en, this message translates to:
  /// **'Adding a face makes it current on your watch.'**
  String get desktopFacesAddMakesCurrent;

  /// No description provided for @desktopFacesTemplatesLoadError.
  ///
  /// In en, this message translates to:
  /// **'Unable to load face templates.'**
  String get desktopFacesTemplatesLoadError;

  /// No description provided for @installedAppsTitle.
  ///
  /// In en, this message translates to:
  /// **'Installed Apps'**
  String get installedAppsTitle;

  /// No description provided for @watchAppsSearchPlaceholder.
  ///
  /// In en, this message translates to:
  /// **'Search Apps'**
  String get watchAppsSearchPlaceholder;

  /// No description provided for @watchAppsUserSection.
  ///
  /// In en, this message translates to:
  /// **'Installed Apps'**
  String get watchAppsUserSection;

  /// No description provided for @watchAppsBuiltInSection.
  ///
  /// In en, this message translates to:
  /// **'Built-in Apple Apps'**
  String get watchAppsBuiltInSection;

  /// No description provided for @watchAppsAvailableBuiltInSection.
  ///
  /// In en, this message translates to:
  /// **'Available Built-in Apps'**
  String get watchAppsAvailableBuiltInSection;

  /// No description provided for @watchAppsOfflineBanner.
  ///
  /// In en, this message translates to:
  /// **'Showing cached apps from your last connection. Connect Apple Watch to refresh or manage apps.'**
  String get watchAppsOfflineBanner;

  /// No description provided for @watchAppsHydratingBanner.
  ///
  /// In en, this message translates to:
  /// **'Syncing installed apps from Apple Watch…'**
  String get watchAppsHydratingBanner;

  /// No description provided for @watchAppsConnectToLoad.
  ///
  /// In en, this message translates to:
  /// **'Connect your Apple Watch to view installed apps.'**
  String get watchAppsConnectToLoad;

  /// No description provided for @watchAppsEmptyList.
  ///
  /// In en, this message translates to:
  /// **'No apps were reported by Apple Watch.'**
  String get watchAppsEmptyList;

  /// No description provided for @watchAppsNoMatches.
  ///
  /// In en, this message translates to:
  /// **'No Matching Apps'**
  String get watchAppsNoMatches;

  /// No description provided for @watchAppsInstallingPlaceholder.
  ///
  /// In en, this message translates to:
  /// **'Installing…'**
  String get watchAppsInstallingPlaceholder;

  /// No description provided for @watchAppsInstallButton.
  ///
  /// In en, this message translates to:
  /// **'Install'**
  String get watchAppsInstallButton;

  /// No description provided for @watchAppsUninstallButton.
  ///
  /// In en, this message translates to:
  /// **'Uninstall App'**
  String get watchAppsUninstallButton;

  /// No description provided for @watchAppsUninstallConfirmTitle.
  ///
  /// In en, this message translates to:
  /// **'Remove “{appName}”?'**
  String watchAppsUninstallConfirmTitle(String appName);

  /// No description provided for @watchAppsUninstallConfirmMessage.
  ///
  /// In en, this message translates to:
  /// **'This removes “{appName}” and its data from your Apple Watch.'**
  String watchAppsUninstallConfirmMessage(String appName);

  /// No description provided for @watchAppsUninstallConfirmAction.
  ///
  /// In en, this message translates to:
  /// **'Remove'**
  String get watchAppsUninstallConfirmAction;

  /// No description provided for @watchAppsDetailInfoSection.
  ///
  /// In en, this message translates to:
  /// **'App Information'**
  String get watchAppsDetailInfoSection;

  /// No description provided for @watchAppsBundleIdLabel.
  ///
  /// In en, this message translates to:
  /// **'Bundle ID'**
  String get watchAppsBundleIdLabel;

  /// No description provided for @watchAppsVersionLabel.
  ///
  /// In en, this message translates to:
  /// **'Version'**
  String get watchAppsVersionLabel;

  /// No description provided for @watchAppsTypeLabel.
  ///
  /// In en, this message translates to:
  /// **'Type'**
  String get watchAppsTypeLabel;

  /// No description provided for @watchAppsTypeUser.
  ///
  /// In en, this message translates to:
  /// **'User App'**
  String get watchAppsTypeUser;

  /// No description provided for @watchAppsTypeSystem.
  ///
  /// In en, this message translates to:
  /// **'Built-in Apple App'**
  String get watchAppsTypeSystem;

  /// No description provided for @watchAppsTypeUnknown.
  ///
  /// In en, this message translates to:
  /// **'Unknown'**
  String get watchAppsTypeUnknown;

  /// No description provided for @watchAppsModeLabel.
  ///
  /// In en, this message translates to:
  /// **'Mode'**
  String get watchAppsModeLabel;

  /// No description provided for @watchAppsModeWatchOnly.
  ///
  /// In en, this message translates to:
  /// **'Watch Only'**
  String get watchAppsModeWatchOnly;

  /// No description provided for @watchAppsModeIndependent.
  ///
  /// In en, this message translates to:
  /// **'Independent'**
  String get watchAppsModeIndependent;

  /// No description provided for @watchAppsModeDependent.
  ///
  /// In en, this message translates to:
  /// **'Companion Dependent'**
  String get watchAppsModeDependent;

  /// No description provided for @watchAppsCompanionIdLabel.
  ///
  /// In en, this message translates to:
  /// **'Companion App'**
  String get watchAppsCompanionIdLabel;

  /// No description provided for @watchAppsRemovabilityLabel.
  ///
  /// In en, this message translates to:
  /// **'Removability'**
  String get watchAppsRemovabilityLabel;

  /// No description provided for @watchAppsRemovabilityAllowed.
  ///
  /// In en, this message translates to:
  /// **'Allowed'**
  String get watchAppsRemovabilityAllowed;

  /// No description provided for @watchAppsRemovabilityDisallowed.
  ///
  /// In en, this message translates to:
  /// **'Restricted'**
  String get watchAppsRemovabilityDisallowed;

  /// No description provided for @watchAppsRemovabilityNotPossible.
  ///
  /// In en, this message translates to:
  /// **'System Required'**
  String get watchAppsRemovabilityNotPossible;

  /// No description provided for @watchAppsRemovabilityChecking.
  ///
  /// In en, this message translates to:
  /// **'Waiting for Apple Watch to confirm whether this app can be removed.'**
  String get watchAppsRemovabilityChecking;

  /// No description provided for @watchAppsOfflineCannotModify.
  ///
  /// In en, this message translates to:
  /// **'Connect Apple Watch to remove or install apps.'**
  String get watchAppsOfflineCannotModify;

  /// No description provided for @watchAppsCannotBeRemoved.
  ///
  /// In en, this message translates to:
  /// **'This built-in app is required by watchOS and cannot be removed.'**
  String get watchAppsCannotBeRemoved;

  /// No description provided for @watchAppsRemovalDisallowed.
  ///
  /// In en, this message translates to:
  /// **'Removing this app is currently disallowed by Apple Watch.'**
  String get watchAppsRemovalDisallowed;

  /// No description provided for @watchAppsBetaTag.
  ///
  /// In en, this message translates to:
  /// **'Beta'**
  String get watchAppsBetaTag;

  /// No description provided for @watchAppsProfileValidatedTag.
  ///
  /// In en, this message translates to:
  /// **'Provisioned'**
  String get watchAppsProfileValidatedTag;

  /// No description provided for @watchAppsStatusQueued.
  ///
  /// In en, this message translates to:
  /// **'Request sent to Apple Watch…'**
  String get watchAppsStatusQueued;

  /// No description provided for @watchAppsStatusConfirmed.
  ///
  /// In en, this message translates to:
  /// **'Confirmed by Apple Watch.'**
  String get watchAppsStatusConfirmed;

  /// No description provided for @watchAppsStatusRejected.
  ///
  /// In en, this message translates to:
  /// **'Request was rejected. Refresh the app list and try again.'**
  String get watchAppsStatusRejected;

  /// No description provided for @watchAppsStatusFailed.
  ///
  /// In en, this message translates to:
  /// **'Apple Watch could not complete the request.'**
  String get watchAppsStatusFailed;

  /// No description provided for @watchAppsStatusFailedCode.
  ///
  /// In en, this message translates to:
  /// **'Apple Watch reported error {code}.'**
  String watchAppsStatusFailedCode(String code);

  /// No description provided for @watchAppsStatusUnavailable.
  ///
  /// In en, this message translates to:
  /// **'Apple Watch is unavailable. Check the connection and try again.'**
  String get watchAppsStatusUnavailable;

  /// No description provided for @watchAppsRefreshButton.
  ///
  /// In en, this message translates to:
  /// **'Refresh'**
  String get watchAppsRefreshButton;

  /// No description provided for @watchStorageUsedOfCapacity.
  ///
  /// In en, this message translates to:
  /// **'{used} of {capacity} Used'**
  String watchStorageUsedOfCapacity(String used, String capacity);

  /// No description provided for @watchStorageCalculatingBanner.
  ///
  /// In en, this message translates to:
  /// **'Calculating Apple Watch storage…'**
  String get watchStorageCalculatingBanner;

  /// No description provided for @watchStorageOfflineBanner.
  ///
  /// In en, this message translates to:
  /// **'Showing last saved storage usage. Connect Apple Watch to refresh or purge cache.'**
  String get watchStorageOfflineBanner;

  /// No description provided for @watchStorageConnectToLoad.
  ///
  /// In en, this message translates to:
  /// **'Connect your Apple Watch to view storage breakdown.'**
  String get watchStorageConnectToLoad;

  /// No description provided for @watchStorageAppsSection.
  ///
  /// In en, this message translates to:
  /// **'Apps'**
  String get watchStorageAppsSection;

  /// No description provided for @watchStorageEmptyApps.
  ///
  /// In en, this message translates to:
  /// **'No per-app storage breakdown was reported by Apple Watch.'**
  String get watchStorageEmptyApps;

  /// No description provided for @watchStorageAppBreakdownSection.
  ///
  /// In en, this message translates to:
  /// **'Storage Usage'**
  String get watchStorageAppBreakdownSection;

  /// No description provided for @watchStorageAppSize.
  ///
  /// In en, this message translates to:
  /// **'App Size'**
  String get watchStorageAppSize;

  /// No description provided for @watchStorageDocsAndData.
  ///
  /// In en, this message translates to:
  /// **'Documents & Data'**
  String get watchStorageDocsAndData;

  /// No description provided for @watchStoragePurgeableCache.
  ///
  /// In en, this message translates to:
  /// **'Purgeable Cache'**
  String get watchStoragePurgeableCache;

  /// No description provided for @watchStorageVendorLabel.
  ///
  /// In en, this message translates to:
  /// **'Developer'**
  String get watchStorageVendorLabel;

  /// No description provided for @watchStoragePurgeButton.
  ///
  /// In en, this message translates to:
  /// **'Purge Cache'**
  String get watchStoragePurgeButton;

  /// No description provided for @watchStoragePurgeConfirmTitle.
  ///
  /// In en, this message translates to:
  /// **'Purge cache for “{appName}”?'**
  String watchStoragePurgeConfirmTitle(String appName);

  /// No description provided for @watchStoragePurgeConfirmMessage.
  ///
  /// In en, this message translates to:
  /// **'This asks your Apple Watch to clear temporary cached files for “{appName}”. The app and your account data remain installed.'**
  String watchStoragePurgeConfirmMessage(String appName);

  /// No description provided for @watchStoragePurgeConfirmAction.
  ///
  /// In en, this message translates to:
  /// **'Purge Cache'**
  String get watchStoragePurgeConfirmAction;

  /// No description provided for @watchStorageOfflineCannotPurge.
  ///
  /// In en, this message translates to:
  /// **'Connect Apple Watch to purge cached data.'**
  String get watchStorageOfflineCannotPurge;

  /// No description provided for @watchStoragePurgeNotSupported.
  ///
  /// In en, this message translates to:
  /// **'This app does not support manual cache purging on watchOS.'**
  String get watchStoragePurgeNotSupported;

  /// No description provided for @watchStorageStatusQueued.
  ///
  /// In en, this message translates to:
  /// **'Request sent to Apple Watch…'**
  String get watchStorageStatusQueued;

  /// No description provided for @watchStorageStatusConfirmed.
  ///
  /// In en, this message translates to:
  /// **'Storage usage updated from Apple Watch.'**
  String get watchStorageStatusConfirmed;

  /// No description provided for @watchStorageStatusPurgeConfirmed.
  ///
  /// In en, this message translates to:
  /// **'Cache purge confirmed by Apple Watch.'**
  String get watchStorageStatusPurgeConfirmed;

  /// No description provided for @watchStorageStatusRejected.
  ///
  /// In en, this message translates to:
  /// **'Request was rejected. Refresh storage data and try again.'**
  String get watchStorageStatusRejected;

  /// No description provided for @watchStorageStatusFailed.
  ///
  /// In en, this message translates to:
  /// **'Apple Watch could not complete the storage request.'**
  String get watchStorageStatusFailed;

  /// No description provided for @watchStorageStatusUnavailable.
  ///
  /// In en, this message translates to:
  /// **'Apple Watch is unavailable. Check the connection and try again.'**
  String get watchStorageStatusUnavailable;

  /// No description provided for @watchStoragePurgeErrorBanner.
  ///
  /// In en, this message translates to:
  /// **'Could not purge cache for {appName} (error {code}).'**
  String watchStoragePurgeErrorBanner(String appName, String code);

  /// No description provided for @watchStorageCategoryApps.
  ///
  /// In en, this message translates to:
  /// **'Apps'**
  String get watchStorageCategoryApps;

  /// No description provided for @watchStorageCategoryPhotos.
  ///
  /// In en, this message translates to:
  /// **'Photos'**
  String get watchStorageCategoryPhotos;

  /// No description provided for @watchStorageCategoryMedia.
  ///
  /// In en, this message translates to:
  /// **'Media'**
  String get watchStorageCategoryMedia;

  /// No description provided for @watchStorageCategoryMessages.
  ///
  /// In en, this message translates to:
  /// **'Messages'**
  String get watchStorageCategoryMessages;

  /// No description provided for @watchStorageCategoryBooks.
  ///
  /// In en, this message translates to:
  /// **'Books'**
  String get watchStorageCategoryBooks;

  /// No description provided for @watchStorageCategoryMail.
  ///
  /// In en, this message translates to:
  /// **'Mail'**
  String get watchStorageCategoryMail;

  /// No description provided for @watchStorageCategoryCloud.
  ///
  /// In en, this message translates to:
  /// **'iCloud'**
  String get watchStorageCategoryCloud;

  /// No description provided for @watchStorageCategorySystem.
  ///
  /// In en, this message translates to:
  /// **'watchOS'**
  String get watchStorageCategorySystem;

  /// No description provided for @watchStorageCategoryOther.
  ///
  /// In en, this message translates to:
  /// **'Other'**
  String get watchStorageCategoryOther;

  /// No description provided for @watchStorageCategoryUsed.
  ///
  /// In en, this message translates to:
  /// **'Used'**
  String get watchStorageCategoryUsed;

  /// No description provided for @appLayoutFeature.
  ///
  /// In en, this message translates to:
  /// **'App Layout & Preferences'**
  String get appLayoutFeature;

  /// No description provided for @appStoreTitle.
  ///
  /// In en, this message translates to:
  /// **'App Store'**
  String get appStoreTitle;

  /// No description provided for @appStoreAutomaticDownloadsSection.
  ///
  /// In en, this message translates to:
  /// **'Automatic Downloads'**
  String get appStoreAutomaticDownloadsSection;

  /// No description provided for @appStoreAutoDownloads.
  ///
  /// In en, this message translates to:
  /// **'Automatic Downloads'**
  String get appStoreAutoDownloads;

  /// No description provided for @appStoreAutoUpdates.
  ///
  /// In en, this message translates to:
  /// **'Automatic Updates'**
  String get appStoreAutoUpdates;

  /// No description provided for @appStoreFooter.
  ///
  /// In en, this message translates to:
  /// **'Automatically download new apps purchased on your other devices and install watchOS app updates.'**
  String get appStoreFooter;

  /// No description provided for @appStoreAccountNotReadyBanner.
  ///
  /// In en, this message translates to:
  /// **'Sign in to the App Store on Apple Watch to configure automatic downloads and updates.'**
  String get appStoreAccountNotReadyBanner;

  /// No description provided for @appStoreOfflineBanner.
  ///
  /// In en, this message translates to:
  /// **'Showing last saved App Store settings. Connect Apple Watch to make changes.'**
  String get appStoreOfflineBanner;

  /// No description provided for @appStoreConnectToLoad.
  ///
  /// In en, this message translates to:
  /// **'Connect your Apple Watch to view App Store settings.'**
  String get appStoreConnectToLoad;

  /// No description provided for @appPrefsStatusQueued.
  ///
  /// In en, this message translates to:
  /// **'Saving preference to Apple Watch…'**
  String get appPrefsStatusQueued;

  /// No description provided for @appPrefsStatusConfirmed.
  ///
  /// In en, this message translates to:
  /// **'Saved on Apple Watch.'**
  String get appPrefsStatusConfirmed;

  /// No description provided for @appPrefsStatusRejected.
  ///
  /// In en, this message translates to:
  /// **'Change was rejected by Apple Watch.'**
  String get appPrefsStatusRejected;

  /// No description provided for @appPrefsStatusFailed.
  ///
  /// In en, this message translates to:
  /// **'Apple Watch could not apply the preference.'**
  String get appPrefsStatusFailed;

  /// No description provided for @appPrefsStatusUnavailable.
  ///
  /// In en, this message translates to:
  /// **'Connect Apple Watch to update this preference.'**
  String get appPrefsStatusUnavailable;

  /// No description provided for @appPrefsOfflineBanner.
  ///
  /// In en, this message translates to:
  /// **'Showing last saved preferences. Connect Apple Watch to make changes.'**
  String get appPrefsOfflineBanner;

  /// No description provided for @appSwitcherHeader.
  ///
  /// In en, this message translates to:
  /// **'App Switcher'**
  String get appSwitcherHeader;

  /// No description provided for @appSwitcherFavorites.
  ///
  /// In en, this message translates to:
  /// **'Favorites'**
  String get appSwitcherFavorites;

  /// No description provided for @appSwitcherRecents.
  ///
  /// In en, this message translates to:
  /// **'Most Recently Used'**
  String get appSwitcherRecents;

  /// No description provided for @appSwitcherFooter.
  ///
  /// In en, this message translates to:
  /// **'Choose whether the App Switcher shows your favorite apps or most recently used apps.'**
  String get appSwitcherFooter;

  /// No description provided for @appLayoutFavoritesHeader.
  ///
  /// In en, this message translates to:
  /// **'Favorites Order'**
  String get appLayoutFavoritesHeader;

  /// No description provided for @appLayoutFavoritesFooter.
  ///
  /// In en, this message translates to:
  /// **'Up to {count} favorite apps can be pinned in the App Switcher.'**
  String appLayoutFavoritesFooter(int count);

  /// No description provided for @appLayoutFavoritesEmpty.
  ///
  /// In en, this message translates to:
  /// **'No favorite apps configured on Apple Watch.'**
  String get appLayoutFavoritesEmpty;

  /// No description provided for @appLayoutAddFavorite.
  ///
  /// In en, this message translates to:
  /// **'Add Favorite App'**
  String get appLayoutAddFavorite;

  /// No description provided for @appLayoutArrangementHeader.
  ///
  /// In en, this message translates to:
  /// **'Home Screen Arrangement'**
  String get appLayoutArrangementHeader;

  /// No description provided for @appLayoutArrangementFooter.
  ///
  /// In en, this message translates to:
  /// **'Reorder apps as they appear in the Apple Watch Grid View.'**
  String get appLayoutArrangementFooter;

  /// No description provided for @appLayoutArrangementEmpty.
  ///
  /// In en, this message translates to:
  /// **'Connect Apple Watch to load the Home Screen app layout.'**
  String get appLayoutArrangementEmpty;

  /// No description provided for @appLayoutMoveUp.
  ///
  /// In en, this message translates to:
  /// **'Move Up'**
  String get appLayoutMoveUp;

  /// No description provided for @appLayoutMoveDown.
  ///
  /// In en, this message translates to:
  /// **'Move Down'**
  String get appLayoutMoveDown;

  /// No description provided for @appLayoutRemove.
  ///
  /// In en, this message translates to:
  /// **'Remove'**
  String get appLayoutRemove;

  /// No description provided for @appPrefsSectionHeader.
  ///
  /// In en, this message translates to:
  /// **'App Preferences'**
  String get appPrefsSectionHeader;

  /// No description provided for @appPrefsReturnToClock.
  ///
  /// In en, this message translates to:
  /// **'Return to Clock'**
  String get appPrefsReturnToClock;

  /// No description provided for @appPrefsReturnDefault.
  ///
  /// In en, this message translates to:
  /// **'Default'**
  String get appPrefsReturnDefault;

  /// No description provided for @appPrefsReturnAlwaysInSession.
  ///
  /// In en, this message translates to:
  /// **'Return to App in Session'**
  String get appPrefsReturnAlwaysInSession;

  /// No description provided for @appPrefsAlwaysOnHeader.
  ///
  /// In en, this message translates to:
  /// **'Always On Privacy'**
  String get appPrefsAlwaysOnHeader;

  /// No description provided for @appPrefsHideAppData.
  ///
  /// In en, this message translates to:
  /// **'Hide App Data'**
  String get appPrefsHideAppData;

  /// No description provided for @appPrefsHideNotifications.
  ///
  /// In en, this message translates to:
  /// **'Hide Notifications'**
  String get appPrefsHideNotifications;

  /// No description provided for @appPrefsHideLiveActivities.
  ///
  /// In en, this message translates to:
  /// **'Hide Live Activities'**
  String get appPrefsHideLiveActivities;

  /// No description provided for @appPrefsLiveActivitiesHeader.
  ///
  /// In en, this message translates to:
  /// **'Live Activities'**
  String get appPrefsLiveActivitiesHeader;

  /// No description provided for @appPrefsAllowLiveActivities.
  ///
  /// In en, this message translates to:
  /// **'Allow Live Activities'**
  String get appPrefsAllowLiveActivities;

  /// No description provided for @appPrefsAutoLaunchBehavior.
  ///
  /// In en, this message translates to:
  /// **'Auto-Launch Live Activities'**
  String get appPrefsAutoLaunchBehavior;

  /// No description provided for @appPrefsAutoLaunchOff.
  ///
  /// In en, this message translates to:
  /// **'Off'**
  String get appPrefsAutoLaunchOff;

  /// No description provided for @appPrefsAutoLaunchSmartStack.
  ///
  /// In en, this message translates to:
  /// **'Smart Stack'**
  String get appPrefsAutoLaunchSmartStack;

  /// No description provided for @appPrefsAutoLaunchApp.
  ///
  /// In en, this message translates to:
  /// **'App'**
  String get appPrefsAutoLaunchApp;

  /// No description provided for @appPrefsResetToDefault.
  ///
  /// In en, this message translates to:
  /// **'Reset to Default'**
  String get appPrefsResetToDefault;

  /// No description provided for @appPrefsNotificationsLink.
  ///
  /// In en, this message translates to:
  /// **'Notification Settings'**
  String get appPrefsNotificationsLink;

  /// No description provided for @displayAlwaysOnPrivacyHeader.
  ///
  /// In en, this message translates to:
  /// **'Always On Privacy Defaults'**
  String get displayAlwaysOnPrivacyHeader;

  /// No description provided for @displayAlwaysOnPrivacyFooter.
  ///
  /// In en, this message translates to:
  /// **'Hide app content, notifications, or Live Activities when your wrist is down.'**
  String get displayAlwaysOnPrivacyFooter;

  /// No description provided for @displayLiveActivitiesHeader.
  ///
  /// In en, this message translates to:
  /// **'Live Activities Defaults'**
  String get displayLiveActivitiesHeader;

  /// No description provided for @displayAutoLaunchLiveActivities.
  ///
  /// In en, this message translates to:
  /// **'Auto-Launch Live Activities'**
  String get displayAutoLaunchLiveActivities;

  /// No description provided for @generalDepthAutoLaunchHeader.
  ///
  /// In en, this message translates to:
  /// **'When Submerged'**
  String get generalDepthAutoLaunchHeader;

  /// No description provided for @generalDepthAutoLaunchBehavior.
  ///
  /// In en, this message translates to:
  /// **'Auto-Launch App'**
  String get generalDepthAutoLaunchBehavior;

  /// No description provided for @generalDepthBehaviorOff.
  ///
  /// In en, this message translates to:
  /// **'Off'**
  String get generalDepthBehaviorOff;

  /// No description provided for @generalDepthBehaviorSelectedApp.
  ///
  /// In en, this message translates to:
  /// **'Selected App'**
  String get generalDepthBehaviorSelectedApp;

  /// No description provided for @generalDepthBehaviorWatchFace.
  ///
  /// In en, this message translates to:
  /// **'Watch Face'**
  String get generalDepthBehaviorWatchFace;

  /// No description provided for @generalDepthThreshold.
  ///
  /// In en, this message translates to:
  /// **'Launch Threshold'**
  String get generalDepthThreshold;

  /// No description provided for @generalDepthThresholdImmediate.
  ///
  /// In en, this message translates to:
  /// **'Immediately'**
  String get generalDepthThresholdImmediate;

  /// No description provided for @generalDepthThresholdOneMeter.
  ///
  /// In en, this message translates to:
  /// **'At 1 Meter'**
  String get generalDepthThresholdOneMeter;

  /// No description provided for @generalDepthSelectedApp.
  ///
  /// In en, this message translates to:
  /// **'Selected App'**
  String get generalDepthSelectedApp;

  /// No description provided for @generalQuickSwitchHeader.
  ///
  /// In en, this message translates to:
  /// **'Action Button Quick Switch'**
  String get generalQuickSwitchHeader;

  /// No description provided for @generalQuickSwitchEnabled.
  ///
  /// In en, this message translates to:
  /// **'Quick Switch'**
  String get generalQuickSwitchEnabled;

  /// No description provided for @generalQuickSwitchFooter.
  ///
  /// In en, this message translates to:
  /// **'Press and hold the Action Button on Apple Watch Ultra to switch between enabled actions.'**
  String get generalQuickSwitchFooter;

  /// No description provided for @watchAppInstallerFeature.
  ///
  /// In en, this message translates to:
  /// **'App Installer & Profiles'**
  String get watchAppInstallerFeature;

  /// No description provided for @watchAppInstallerTitle.
  ///
  /// In en, this message translates to:
  /// **'Install Watch App (.ipa)'**
  String get watchAppInstallerTitle;

  /// No description provided for @watchAppInstallerSectionHeader.
  ///
  /// In en, this message translates to:
  /// **'Install & Profiles'**
  String get watchAppInstallerSectionHeader;

  /// No description provided for @watchAppInstallerPickButton.
  ///
  /// In en, this message translates to:
  /// **'Choose .ipa Package'**
  String get watchAppInstallerPickButton;

  /// No description provided for @watchAppInstallerPickFooter.
  ///
  /// In en, this message translates to:
  /// **'Select a signed WatchKit .ipa or .zip archive (up to 128 MiB) to install onto Apple Watch.'**
  String get watchAppInstallerPickFooter;

  /// No description provided for @watchAppInstallerConnectRequired.
  ///
  /// In en, this message translates to:
  /// **'Connect Apple Watch to install signed WatchKit apps.'**
  String get watchAppInstallerConnectRequired;

  /// No description provided for @watchAppInstallerCancelButton.
  ///
  /// In en, this message translates to:
  /// **'Cancel Installation'**
  String get watchAppInstallerCancelButton;

  /// No description provided for @watchAppInstallerStagePreparing.
  ///
  /// In en, this message translates to:
  /// **'Preparing package…'**
  String get watchAppInstallerStagePreparing;

  /// No description provided for @watchAppInstallerStageUploading.
  ///
  /// In en, this message translates to:
  /// **'Uploading package…'**
  String get watchAppInstallerStageUploading;

  /// No description provided for @watchAppInstallerStageFinalizing.
  ///
  /// In en, this message translates to:
  /// **'Validating package…'**
  String get watchAppInstallerStageFinalizing;

  /// No description provided for @watchAppInstallerStageQueued.
  ///
  /// In en, this message translates to:
  /// **'Queued for Apple Watch…'**
  String get watchAppInstallerStageQueued;

  /// No description provided for @watchAppInstallerStageOpeningChannel.
  ///
  /// In en, this message translates to:
  /// **'Opening AppConduit channel…'**
  String get watchAppInstallerStageOpeningChannel;

  /// No description provided for @watchAppInstallerStagePlaceholder.
  ///
  /// In en, this message translates to:
  /// **'Installing app placeholder…'**
  String get watchAppInstallerStagePlaceholder;

  /// No description provided for @watchAppInstallerStageTransferring.
  ///
  /// In en, this message translates to:
  /// **'Transferring app to Apple Watch…'**
  String get watchAppInstallerStageTransferring;

  /// No description provided for @watchAppInstallerStageInstalling.
  ///
  /// In en, this message translates to:
  /// **'Installing on Apple Watch…'**
  String get watchAppInstallerStageInstalling;

  /// No description provided for @watchAppInstallerStageCancelling.
  ///
  /// In en, this message translates to:
  /// **'Cancelling installation…'**
  String get watchAppInstallerStageCancelling;

  /// No description provided for @watchAppInstallerStageCompleted.
  ///
  /// In en, this message translates to:
  /// **'Installed on Apple Watch.'**
  String get watchAppInstallerStageCompleted;

  /// No description provided for @watchAppInstallerStageCancelled.
  ///
  /// In en, this message translates to:
  /// **'Installation cancelled.'**
  String get watchAppInstallerStageCancelled;

  /// No description provided for @watchAppInstallerStageFailed.
  ///
  /// In en, this message translates to:
  /// **'Installation failed.'**
  String get watchAppInstallerStageFailed;

  /// No description provided for @watchAppInstallerSummaryHeader.
  ///
  /// In en, this message translates to:
  /// **'Package Summary'**
  String get watchAppInstallerSummaryHeader;

  /// No description provided for @watchAppInstallerBundleIdLabel.
  ///
  /// In en, this message translates to:
  /// **'Bundle ID'**
  String get watchAppInstallerBundleIdLabel;

  /// No description provided for @watchAppInstallerVersionLabel.
  ///
  /// In en, this message translates to:
  /// **'Version'**
  String get watchAppInstallerVersionLabel;

  /// No description provided for @watchAppInstallerUdidStatusLabel.
  ///
  /// In en, this message translates to:
  /// **'Provisioning Profile'**
  String get watchAppInstallerUdidStatusLabel;

  /// No description provided for @watchAppInstallerUdidMatched.
  ///
  /// In en, this message translates to:
  /// **'Watch UDID Matched'**
  String get watchAppInstallerUdidMatched;

  /// No description provided for @watchAppInstallerUdidMismatch.
  ///
  /// In en, this message translates to:
  /// **'Watch UDID Mismatch'**
  String get watchAppInstallerUdidMismatch;

  /// No description provided for @watchAppInstallerUdidEnterprise.
  ///
  /// In en, this message translates to:
  /// **'Enterprise Profile'**
  String get watchAppInstallerUdidEnterprise;

  /// No description provided for @watchAppInstallerUdidUnchecked.
  ///
  /// In en, this message translates to:
  /// **'UDID Not Verified'**
  String get watchAppInstallerUdidUnchecked;

  /// No description provided for @watchAppInstallerUdidNone.
  ///
  /// In en, this message translates to:
  /// **'No Embedded Profile'**
  String get watchAppInstallerUdidNone;

  /// No description provided for @watchAppInstallerErrorCode.
  ///
  /// In en, this message translates to:
  /// **'Error code: {code}'**
  String watchAppInstallerErrorCode(String code);

  /// No description provided for @watchAppInstallerMisErrorCode.
  ///
  /// In en, this message translates to:
  /// **'MIS error: {code}'**
  String watchAppInstallerMisErrorCode(String code);

  /// No description provided for @watchAppInstallerPackageTooLarge.
  ///
  /// In en, this message translates to:
  /// **'Watch app package exceeds the 128 MiB limit.'**
  String get watchAppInstallerPackageTooLarge;

  /// No description provided for @watchAppInstallerPackageInvalid.
  ///
  /// In en, this message translates to:
  /// **'Could not read the selected Watch app package.'**
  String get watchAppInstallerPackageInvalid;

  /// No description provided for @watchProfilesTitle.
  ///
  /// In en, this message translates to:
  /// **'Provisioning Profiles'**
  String get watchProfilesTitle;

  /// No description provided for @watchProfilesInstallButton.
  ///
  /// In en, this message translates to:
  /// **'Install .mobileprovision'**
  String get watchProfilesInstallButton;

  /// No description provided for @watchProfilesInstallFooter.
  ///
  /// In en, this message translates to:
  /// **'Install or remove Apple Watch provisioning profiles (.mobileprovision, up to 128 KiB).'**
  String get watchProfilesInstallFooter;

  /// No description provided for @watchProfilesConnectRequired.
  ///
  /// In en, this message translates to:
  /// **'Connect Apple Watch to view or manage provisioning profiles.'**
  String get watchProfilesConnectRequired;

  /// No description provided for @watchProfilesOfflineBanner.
  ///
  /// In en, this message translates to:
  /// **'Showing last loaded profiles. Connect Apple Watch to install or remove profiles.'**
  String get watchProfilesOfflineBanner;

  /// No description provided for @watchProfilesEmpty.
  ///
  /// In en, this message translates to:
  /// **'No provisioning profiles installed on Apple Watch.'**
  String get watchProfilesEmpty;

  /// No description provided for @watchProfilesCountLabel.
  ///
  /// In en, this message translates to:
  /// **'Installed Profiles'**
  String get watchProfilesCountLabel;

  /// No description provided for @watchProfilesTeamLabel.
  ///
  /// In en, this message translates to:
  /// **'Team'**
  String get watchProfilesTeamLabel;

  /// No description provided for @watchProfilesAppIdLabel.
  ///
  /// In en, this message translates to:
  /// **'App ID'**
  String get watchProfilesAppIdLabel;

  /// No description provided for @watchProfilesUuidLabel.
  ///
  /// In en, this message translates to:
  /// **'UUID'**
  String get watchProfilesUuidLabel;

  /// No description provided for @watchProfilesExpiresLabel.
  ///
  /// In en, this message translates to:
  /// **'Expires'**
  String get watchProfilesExpiresLabel;

  /// No description provided for @watchProfilesExpiredBadge.
  ///
  /// In en, this message translates to:
  /// **'Expired'**
  String get watchProfilesExpiredBadge;

  /// No description provided for @watchProfilesEnterpriseBadge.
  ///
  /// In en, this message translates to:
  /// **'Enterprise'**
  String get watchProfilesEnterpriseBadge;

  /// No description provided for @watchProfilesRemoveButton.
  ///
  /// In en, this message translates to:
  /// **'Remove'**
  String get watchProfilesRemoveButton;

  /// No description provided for @watchProfilesRemoveTitle.
  ///
  /// In en, this message translates to:
  /// **'Remove Provisioning Profile?'**
  String get watchProfilesRemoveTitle;

  /// No description provided for @watchProfilesRemoveMessage.
  ///
  /// In en, this message translates to:
  /// **'Remove \"{name}\" from Apple Watch? Signed apps relying on this profile may stop launching.'**
  String watchProfilesRemoveMessage(String name);

  /// No description provided for @watchProfilesStatusQueued.
  ///
  /// In en, this message translates to:
  /// **'Sending request to Apple Watch…'**
  String get watchProfilesStatusQueued;

  /// No description provided for @watchProfilesStatusConfirmed.
  ///
  /// In en, this message translates to:
  /// **'Updated on Apple Watch.'**
  String get watchProfilesStatusConfirmed;

  /// No description provided for @watchProfilesStatusRejected.
  ///
  /// In en, this message translates to:
  /// **'Request was rejected by Apple Watch.'**
  String get watchProfilesStatusRejected;

  /// No description provided for @watchProfilesStatusFailed.
  ///
  /// In en, this message translates to:
  /// **'Apple Watch could not complete the profile operation.'**
  String get watchProfilesStatusFailed;

  /// No description provided for @watchProfilesStatusUnavailable.
  ///
  /// In en, this message translates to:
  /// **'Connect Apple Watch to manage provisioning profiles.'**
  String get watchProfilesStatusUnavailable;

  /// No description provided for @watchProfilesFileTooLarge.
  ///
  /// In en, this message translates to:
  /// **'Provisioning profile exceeds the 128 KiB limit.'**
  String get watchProfilesFileTooLarge;

  /// No description provided for @watchProfilesErrorDetail.
  ///
  /// In en, this message translates to:
  /// **'Last error ({action}): {code}'**
  String watchProfilesErrorDetail(String action, String code);

  /// No description provided for @watchProfilesActionFetch.
  ///
  /// In en, this message translates to:
  /// **'fetch'**
  String get watchProfilesActionFetch;

  /// No description provided for @watchProfilesActionInstall.
  ///
  /// In en, this message translates to:
  /// **'install'**
  String get watchProfilesActionInstall;

  /// No description provided for @watchProfilesActionRemove.
  ///
  /// In en, this message translates to:
  /// **'remove'**
  String get watchProfilesActionRemove;

  /// No description provided for @watchProfilesErrorCodeWithMis.
  ///
  /// In en, this message translates to:
  /// **'{code} (MIS {misCode})'**
  String watchProfilesErrorCodeWithMis(String code, String misCode);

  /// No description provided for @watchConnectivityFeature.
  ///
  /// In en, this message translates to:
  /// **'WatchConnectivity Plugins'**
  String get watchConnectivityFeature;

  /// No description provided for @watchConnectivityTitle.
  ///
  /// In en, this message translates to:
  /// **'Plugin Connectivity'**
  String get watchConnectivityTitle;

  /// No description provided for @watchConnectivitySectionHeader.
  ///
  /// In en, this message translates to:
  /// **'Plugin Bridge (WatchConnectivity)'**
  String get watchConnectivitySectionHeader;

  /// No description provided for @watchConnectivityStatusHeader.
  ///
  /// In en, this message translates to:
  /// **'Daemon Status'**
  String get watchConnectivityStatusHeader;

  /// No description provided for @watchConnectivityDaemonReadyLabel.
  ///
  /// In en, this message translates to:
  /// **'Watch Daemon (wcd)'**
  String get watchConnectivityDaemonReadyLabel;

  /// No description provided for @watchConnectivityDaemonReadyYes.
  ///
  /// In en, this message translates to:
  /// **'Ready'**
  String get watchConnectivityDaemonReadyYes;

  /// No description provided for @watchConnectivityDaemonReadyNo.
  ///
  /// In en, this message translates to:
  /// **'Not Ready'**
  String get watchConnectivityDaemonReadyNo;

  /// No description provided for @watchConnectivityFirstUnlockLabel.
  ///
  /// In en, this message translates to:
  /// **'Watch Unlocked'**
  String get watchConnectivityFirstUnlockLabel;

  /// No description provided for @watchConnectivityFirstUnlockYes.
  ///
  /// In en, this message translates to:
  /// **'Unlocked'**
  String get watchConnectivityFirstUnlockYes;

  /// No description provided for @watchConnectivityFirstUnlockNo.
  ///
  /// In en, this message translates to:
  /// **'Locked'**
  String get watchConnectivityFirstUnlockNo;

  /// No description provided for @watchConnectivityEndpointLabel.
  ///
  /// In en, this message translates to:
  /// **'Local Plugin Endpoint'**
  String get watchConnectivityEndpointLabel;

  /// No description provided for @watchConnectivityCopyEndpoint.
  ///
  /// In en, this message translates to:
  /// **'Copy Endpoint'**
  String get watchConnectivityCopyEndpoint;

  /// No description provided for @watchConnectivityCopiedNotice.
  ///
  /// In en, this message translates to:
  /// **'Copied to clipboard.'**
  String get watchConnectivityCopiedNotice;

  /// No description provided for @watchConnectivityOfflineBanner.
  ///
  /// In en, this message translates to:
  /// **'Apple Watch is offline. You can still authorize, rotate, or revoke local plugins; changes sync automatically on reconnect.'**
  String get watchConnectivityOfflineBanner;

  /// No description provided for @watchConnectivityPairRequired.
  ///
  /// In en, this message translates to:
  /// **'Pair an Apple Watch to manage WatchConnectivity plugins.'**
  String get watchConnectivityPairRequired;

  /// No description provided for @watchConnectivityReachableHeader.
  ///
  /// In en, this message translates to:
  /// **'Reachable Watch Apps'**
  String get watchConnectivityReachableHeader;

  /// No description provided for @watchConnectivityReachableBadge.
  ///
  /// In en, this message translates to:
  /// **'Reachable'**
  String get watchConnectivityReachableBadge;

  /// No description provided for @watchConnectivityDiscoveredHeader.
  ///
  /// In en, this message translates to:
  /// **'Discovered Watch Apps'**
  String get watchConnectivityDiscoveredHeader;

  /// No description provided for @watchConnectivityDiscoveredFooter.
  ///
  /// In en, this message translates to:
  /// **'Third-party WatchKit apps that attempted to reach a companion plugin.'**
  String get watchConnectivityDiscoveredFooter;

  /// No description provided for @watchConnectivityTransfersHeader.
  ///
  /// In en, this message translates to:
  /// **'Active Transfers'**
  String get watchConnectivityTransfersHeader;

  /// No description provided for @watchConnectivityTransferOutgoing.
  ///
  /// In en, this message translates to:
  /// **'Outgoing'**
  String get watchConnectivityTransferOutgoing;

  /// No description provided for @watchConnectivityTransferIncoming.
  ///
  /// In en, this message translates to:
  /// **'Incoming'**
  String get watchConnectivityTransferIncoming;

  /// No description provided for @watchConnectivityTransferKindFile.
  ///
  /// In en, this message translates to:
  /// **'File'**
  String get watchConnectivityTransferKindFile;

  /// No description provided for @watchConnectivityTransferKindUserInfo.
  ///
  /// In en, this message translates to:
  /// **'User Info'**
  String get watchConnectivityTransferKindUserInfo;

  /// No description provided for @watchConnectivityPendingHeader.
  ///
  /// In en, this message translates to:
  /// **'Pending Android Callers'**
  String get watchConnectivityPendingHeader;

  /// No description provided for @watchConnectivityPendingFooter.
  ///
  /// In en, this message translates to:
  /// **'Android apps that attempted to connect to WatchConnectivityPluginService. Tap Approve to verify their signing certificate and assign a Watch app.'**
  String get watchConnectivityPendingFooter;

  /// No description provided for @watchConnectivityBindingsHeader.
  ///
  /// In en, this message translates to:
  /// **'Authorized Plugins'**
  String get watchConnectivityBindingsHeader;

  /// No description provided for @watchConnectivityBindingsFooter.
  ///
  /// In en, this message translates to:
  /// **'Only explicitly authorized third-party apps can exchange WatchConnectivity messages, contexts, userInfo, or files. Apple system bundle IDs (com.apple.*) are never allowed.'**
  String get watchConnectivityBindingsFooter;

  /// No description provided for @watchConnectivityBindingsEmpty.
  ///
  /// In en, this message translates to:
  /// **'No plugins authorized for this Apple Watch yet.'**
  String get watchConnectivityBindingsEmpty;

  /// No description provided for @watchConnectivityClientsConnected.
  ///
  /// In en, this message translates to:
  /// **'{count} connected'**
  String watchConnectivityClientsConnected(int count);

  /// No description provided for @watchConnectivityApproveButton.
  ///
  /// In en, this message translates to:
  /// **'Authorize Plugin'**
  String get watchConnectivityApproveButton;

  /// No description provided for @watchConnectivityApproveAction.
  ///
  /// In en, this message translates to:
  /// **'Approve'**
  String get watchConnectivityApproveAction;

  /// No description provided for @watchConnectivityRevokeButton.
  ///
  /// In en, this message translates to:
  /// **'Revoke'**
  String get watchConnectivityRevokeButton;

  /// No description provided for @watchConnectivityRotateButton.
  ///
  /// In en, this message translates to:
  /// **'Rotate Token'**
  String get watchConnectivityRotateButton;

  /// No description provided for @watchConnectivityRevokeTitle.
  ///
  /// In en, this message translates to:
  /// **'Revoke Plugin Access?'**
  String get watchConnectivityRevokeTitle;

  /// No description provided for @watchConnectivityRevokeMessage.
  ///
  /// In en, this message translates to:
  /// **'Revoke \"{name}\" ({bundleId})? Active plugin connections will disconnect immediately.'**
  String watchConnectivityRevokeMessage(String name, String bundleId);

  /// No description provided for @watchConnectivityDialogTitle.
  ///
  /// In en, this message translates to:
  /// **'Authorize Plugin'**
  String get watchConnectivityDialogTitle;

  /// No description provided for @watchConnectivityPluginNameLabel.
  ///
  /// In en, this message translates to:
  /// **'Plugin Name'**
  String get watchConnectivityPluginNameLabel;

  /// No description provided for @watchConnectivityPluginNamePlaceholder.
  ///
  /// In en, this message translates to:
  /// **'My Desktop Plugin'**
  String get watchConnectivityPluginNamePlaceholder;

  /// No description provided for @watchConnectivityDisplayNameLabel.
  ///
  /// In en, this message translates to:
  /// **'Display Name (Optional)'**
  String get watchConnectivityDisplayNameLabel;

  /// No description provided for @watchConnectivityAndroidPackageLabel.
  ///
  /// In en, this message translates to:
  /// **'Android Package'**
  String get watchConnectivityAndroidPackageLabel;

  /// No description provided for @watchConnectivityAndroidPackagePlaceholder.
  ///
  /// In en, this message translates to:
  /// **'com.example.androidplugin'**
  String get watchConnectivityAndroidPackagePlaceholder;

  /// No description provided for @watchConnectivityCertSha256Label.
  ///
  /// In en, this message translates to:
  /// **'Signing Certificate SHA-256'**
  String get watchConnectivityCertSha256Label;

  /// No description provided for @watchConnectivityCertSha256Placeholder.
  ///
  /// In en, this message translates to:
  /// **'64 lowercase hex characters'**
  String get watchConnectivityCertSha256Placeholder;

  /// No description provided for @watchConnectivityWatchBundleLabel.
  ///
  /// In en, this message translates to:
  /// **'Watch App Bundle ID'**
  String get watchConnectivityWatchBundleLabel;

  /// No description provided for @watchConnectivityWatchBundlePlaceholder.
  ///
  /// In en, this message translates to:
  /// **'com.example.MyWatchApp'**
  String get watchConnectivityWatchBundlePlaceholder;

  /// No description provided for @watchConnectivityValidationAppleReserved.
  ///
  /// In en, this message translates to:
  /// **'Apple system bundle IDs (com.apple.*) are strictly forbidden.'**
  String get watchConnectivityValidationAppleReserved;

  /// No description provided for @watchConnectivityValidationInvalidBundle.
  ///
  /// In en, this message translates to:
  /// **'Enter a valid reverse-DNS bundle ID (for example, com.example.MyApp).'**
  String get watchConnectivityValidationInvalidBundle;

  /// No description provided for @watchConnectivityValidationInvalidName.
  ///
  /// In en, this message translates to:
  /// **'Enter a plugin name (up to 80 characters).'**
  String get watchConnectivityValidationInvalidName;

  /// No description provided for @watchConnectivityValidationInvalidDisplayName.
  ///
  /// In en, this message translates to:
  /// **'Display name must be up to 120 characters.'**
  String get watchConnectivityValidationInvalidDisplayName;

  /// No description provided for @watchConnectivityValidationInvalidPackage.
  ///
  /// In en, this message translates to:
  /// **'Enter a valid Android package name.'**
  String get watchConnectivityValidationInvalidPackage;

  /// No description provided for @watchConnectivityValidationInvalidCert.
  ///
  /// In en, this message translates to:
  /// **'Enter a 64-character lowercase SHA-256 hex digest.'**
  String get watchConnectivityValidationInvalidCert;

  /// No description provided for @watchConnectivityTokenDialogTitle.
  ///
  /// In en, this message translates to:
  /// **'One-Time Plugin Token'**
  String get watchConnectivityTokenDialogTitle;

  /// No description provided for @watchConnectivityTokenDialogMessage.
  ///
  /// In en, this message translates to:
  /// **'Copy this client token now. It is never stored in plain text and will not be shown again after you close this dialog.'**
  String get watchConnectivityTokenDialogMessage;

  /// No description provided for @watchConnectivityCopyToken.
  ///
  /// In en, this message translates to:
  /// **'Copy Token'**
  String get watchConnectivityCopyToken;

  /// No description provided for @watchConnectivityStatusApproved.
  ///
  /// In en, this message translates to:
  /// **'Plugin authorized.'**
  String get watchConnectivityStatusApproved;

  /// No description provided for @watchConnectivityStatusRevoked.
  ///
  /// In en, this message translates to:
  /// **'Plugin access revoked.'**
  String get watchConnectivityStatusRevoked;

  /// No description provided for @watchConnectivityStatusRotated.
  ///
  /// In en, this message translates to:
  /// **'Plugin token rotated.'**
  String get watchConnectivityStatusRotated;

  /// No description provided for @watchConnectivityStatusRejected.
  ///
  /// In en, this message translates to:
  /// **'Request was rejected.'**
  String get watchConnectivityStatusRejected;

  /// No description provided for @watchConnectivityStatusUnavailable.
  ///
  /// In en, this message translates to:
  /// **'WatchConnectivity management is unavailable.'**
  String get watchConnectivityStatusUnavailable;

  /// No description provided for @appleAccountTitle.
  ///
  /// In en, this message translates to:
  /// **'Apple Account'**
  String get appleAccountTitle;

  /// No description provided for @appleAccountSignedInBadge.
  ///
  /// In en, this message translates to:
  /// **'Signed In'**
  String get appleAccountSignedInBadge;

  /// No description provided for @appleAccountSignedOutBadge.
  ///
  /// In en, this message translates to:
  /// **'Not Signed In'**
  String get appleAccountSignedOutBadge;

  /// No description provided for @appleAccountActionRequiredBadge.
  ///
  /// In en, this message translates to:
  /// **'Action Required'**
  String get appleAccountActionRequiredBadge;

  /// No description provided for @appleAccountCompanionSection.
  ///
  /// In en, this message translates to:
  /// **'Companion Apple Account'**
  String get appleAccountCompanionSection;

  /// No description provided for @appleAccountCompanionFooter.
  ///
  /// In en, this message translates to:
  /// **'Credentials are sealed in the local encrypted vault and are never written to logs or app preferences.'**
  String get appleAccountCompanionFooter;

  /// No description provided for @appleAccountStatusRow.
  ///
  /// In en, this message translates to:
  /// **'Status'**
  String get appleAccountStatusRow;

  /// No description provided for @appleAccountAuthTypeRow.
  ///
  /// In en, this message translates to:
  /// **'Authentication'**
  String get appleAccountAuthTypeRow;

  /// No description provided for @appleAccountAnisetteModeLabel.
  ///
  /// In en, this message translates to:
  /// **'Anisette Source'**
  String get appleAccountAnisetteModeLabel;

  /// No description provided for @appleAccountAnisetteWatchHardware.
  ///
  /// In en, this message translates to:
  /// **'Watch Hardware'**
  String get appleAccountAnisetteWatchHardware;

  /// No description provided for @appleAccountAnisetteCompanionProxied.
  ///
  /// In en, this message translates to:
  /// **'Companion Server'**
  String get appleAccountAnisetteCompanionProxied;

  /// No description provided for @appleAccountAnisetteUrlLabel.
  ///
  /// In en, this message translates to:
  /// **'Anisette Server URL'**
  String get appleAccountAnisetteUrlLabel;

  /// No description provided for @appleAccountAnisetteUrlPlaceholder.
  ///
  /// In en, this message translates to:
  /// **'https://anisette.example.com'**
  String get appleAccountAnisetteUrlPlaceholder;

  /// No description provided for @appleAccountAnisetteUrlInvalid.
  ///
  /// In en, this message translates to:
  /// **'Enter a valid HTTPS URL (for example, https://anisette.example.com).'**
  String get appleAccountAnisetteUrlInvalid;

  /// No description provided for @appleAccountWatchRequiredForHardwareAnisette.
  ///
  /// In en, this message translates to:
  /// **'Connect your Apple Watch to sign in with Watch Hardware Anisette, or switch to Companion Server.'**
  String get appleAccountWatchRequiredForHardwareAnisette;

  /// No description provided for @appleAccountEmailLabel.
  ///
  /// In en, this message translates to:
  /// **'Apple Account'**
  String get appleAccountEmailLabel;

  /// No description provided for @appleAccountEmailPlaceholder.
  ///
  /// In en, this message translates to:
  /// **'name@example.com'**
  String get appleAccountEmailPlaceholder;

  /// No description provided for @appleAccountPasswordLabel.
  ///
  /// In en, this message translates to:
  /// **'Password'**
  String get appleAccountPasswordLabel;

  /// No description provided for @appleAccountPasswordPlaceholder.
  ///
  /// In en, this message translates to:
  /// **'Required'**
  String get appleAccountPasswordPlaceholder;

  /// No description provided for @appleAccountSignInButton.
  ///
  /// In en, this message translates to:
  /// **'Sign In'**
  String get appleAccountSignInButton;

  /// No description provided for @appleAccountSigningIn.
  ///
  /// In en, this message translates to:
  /// **'Signing In…'**
  String get appleAccountSigningIn;

  /// No description provided for @appleAccountVerifyingTwoFactor.
  ///
  /// In en, this message translates to:
  /// **'Verifying Two-Factor Code…'**
  String get appleAccountVerifyingTwoFactor;

  /// No description provided for @appleAccountTokenReadinessSection.
  ///
  /// In en, this message translates to:
  /// **'Vault Token Readiness'**
  String get appleAccountTokenReadinessSection;

  /// No description provided for @appleAccountTokenMediaPurchases.
  ///
  /// In en, this message translates to:
  /// **'Media & Purchases'**
  String get appleAccountTokenMediaPurchases;

  /// No description provided for @appleAccountTokenICloud.
  ///
  /// In en, this message translates to:
  /// **'iCloud'**
  String get appleAccountTokenICloud;

  /// No description provided for @appleAccountTokenPassbook.
  ///
  /// In en, this message translates to:
  /// **'Apple Pay (Passbook)'**
  String get appleAccountTokenPassbook;

  /// No description provided for @appleAccountTokenReady.
  ///
  /// In en, this message translates to:
  /// **'Ready'**
  String get appleAccountTokenReady;

  /// No description provided for @appleAccountTokenMissing.
  ///
  /// In en, this message translates to:
  /// **'Unavailable'**
  String get appleAccountTokenMissing;

  /// No description provided for @appleAccountSignOutButton.
  ///
  /// In en, this message translates to:
  /// **'Sign Out'**
  String get appleAccountSignOutButton;

  /// No description provided for @appleAccountSignOutDialogTitle.
  ///
  /// In en, this message translates to:
  /// **'Sign Out of Apple Account?'**
  String get appleAccountSignOutDialogTitle;

  /// No description provided for @appleAccountSignOutDialogMessage.
  ///
  /// In en, this message translates to:
  /// **'This clears stored Apple Account tokens from this device.'**
  String get appleAccountSignOutDialogMessage;

  /// No description provided for @appleAccountSignOutAlsoRemoveFromWatch.
  ///
  /// In en, this message translates to:
  /// **'Also remove synced accounts from Apple Watch'**
  String get appleAccountSignOutAlsoRemoveFromWatch;

  /// No description provided for @appleAccountTwoFactorTitle.
  ///
  /// In en, this message translates to:
  /// **'Two-Factor Authentication'**
  String get appleAccountTwoFactorTitle;

  /// No description provided for @appleAccountTwoFactorTrustedDeviceMessage.
  ///
  /// In en, this message translates to:
  /// **'Enter the 6-digit verification code shown on your trusted Apple devices.'**
  String get appleAccountTwoFactorTrustedDeviceMessage;

  /// No description provided for @appleAccountTwoFactorSmsMessage.
  ///
  /// In en, this message translates to:
  /// **'Enter the 6-digit verification code sent by SMS to {phone}.'**
  String appleAccountTwoFactorSmsMessage(String phone);

  /// No description provided for @appleAccountTwoFactorCodePlaceholder.
  ///
  /// In en, this message translates to:
  /// **'6-digit code'**
  String get appleAccountTwoFactorCodePlaceholder;

  /// No description provided for @appleAccountTwoFactorVerifyButton.
  ///
  /// In en, this message translates to:
  /// **'Verify'**
  String get appleAccountTwoFactorVerifyButton;

  /// No description provided for @appleAccountTwoFactorResendPush.
  ///
  /// In en, this message translates to:
  /// **'Resend to Trusted Devices'**
  String get appleAccountTwoFactorResendPush;

  /// No description provided for @appleAccountTwoFactorUseSms.
  ///
  /// In en, this message translates to:
  /// **'Send Code via SMS'**
  String get appleAccountTwoFactorUseSms;

  /// No description provided for @appleAccountTwoFactorSelectPhoneTitle.
  ///
  /// In en, this message translates to:
  /// **'Choose a Trusted Phone Number'**
  String get appleAccountTwoFactorSelectPhoneTitle;

  /// No description provided for @appleAccountTwoFactorInvalidCode.
  ///
  /// In en, this message translates to:
  /// **'Incorrect verification code. Try again.'**
  String get appleAccountTwoFactorInvalidCode;

  /// No description provided for @appleAccountTwoFactorCodeMustBeSixDigits.
  ///
  /// In en, this message translates to:
  /// **'Enter a 6-digit numeric code.'**
  String get appleAccountTwoFactorCodeMustBeSixDigits;

  /// No description provided for @appleAccountEnterTwoFactorCode.
  ///
  /// In en, this message translates to:
  /// **'Enter Verification Code'**
  String get appleAccountEnterTwoFactorCode;

  /// No description provided for @appleAccountWatchSection.
  ///
  /// In en, this message translates to:
  /// **'Apple Watch Accounts'**
  String get appleAccountWatchSection;

  /// No description provided for @appleAccountWatchConnectHint.
  ///
  /// In en, this message translates to:
  /// **'Connect your Apple Watch to inspect or sync accounts on the Watch.'**
  String get appleAccountWatchConnectHint;

  /// No description provided for @appleAccountICloudRow.
  ///
  /// In en, this message translates to:
  /// **'iCloud'**
  String get appleAccountICloudRow;

  /// No description provided for @appleAccountMediaPurchasesRow.
  ///
  /// In en, this message translates to:
  /// **'Media & Purchases'**
  String get appleAccountMediaPurchasesRow;

  /// No description provided for @appleAccountWatchPresent.
  ///
  /// In en, this message translates to:
  /// **'Signed In'**
  String get appleAccountWatchPresent;

  /// No description provided for @appleAccountWatchNotSignedIn.
  ///
  /// In en, this message translates to:
  /// **'Not Signed In'**
  String get appleAccountWatchNotSignedIn;

  /// No description provided for @appleAccountWatchHardwareSection.
  ///
  /// In en, this message translates to:
  /// **'Watch Hardware Readiness'**
  String get appleAccountWatchHardwareSection;

  /// No description provided for @appleAccountWatchAkDeviceRow.
  ///
  /// In en, this message translates to:
  /// **'Watch Identity'**
  String get appleAccountWatchAkDeviceRow;

  /// No description provided for @appleAccountWatchHardwareAnisetteRow.
  ///
  /// In en, this message translates to:
  /// **'Hardware Anisette'**
  String get appleAccountWatchHardwareAnisetteRow;

  /// No description provided for @appleAccountWatchAnisetteOnDemand.
  ///
  /// In en, this message translates to:
  /// **'On-demand'**
  String get appleAccountWatchAnisetteOnDemand;

  /// No description provided for @appleAccountWatchAnisetteUnlockWatch.
  ///
  /// In en, this message translates to:
  /// **'Unlock Watch'**
  String get appleAccountWatchAnisetteUnlockWatch;

  /// No description provided for @appleAccountRefreshWatchAccounts.
  ///
  /// In en, this message translates to:
  /// **'Refresh Watch Accounts'**
  String get appleAccountRefreshWatchAccounts;

  /// No description provided for @appleAccountSyncMediaButton.
  ///
  /// In en, this message translates to:
  /// **'Sync Media & Purchases'**
  String get appleAccountSyncMediaButton;

  /// No description provided for @appleAccountSyncICloudButton.
  ///
  /// In en, this message translates to:
  /// **'Sync iCloud'**
  String get appleAccountSyncICloudButton;

  /// No description provided for @appleAccountRemoveFromWatchButton.
  ///
  /// In en, this message translates to:
  /// **'Remove from Watch'**
  String get appleAccountRemoveFromWatchButton;

  /// No description provided for @appleAccountRemoveDialogTitle.
  ///
  /// In en, this message translates to:
  /// **'Remove Account from Apple Watch?'**
  String get appleAccountRemoveDialogTitle;

  /// No description provided for @appleAccountRemoveMediaAction.
  ///
  /// In en, this message translates to:
  /// **'Remove Media & Purchases'**
  String get appleAccountRemoveMediaAction;

  /// No description provided for @appleAccountRemoveICloudAction.
  ///
  /// In en, this message translates to:
  /// **'Remove iCloud'**
  String get appleAccountRemoveICloudAction;

  /// No description provided for @appleAccountRawPasswordDialogTitle.
  ///
  /// In en, this message translates to:
  /// **'One-Time Password Required'**
  String get appleAccountRawPasswordDialogTitle;

  /// No description provided for @appleAccountRawPasswordDialogMessage.
  ///
  /// In en, this message translates to:
  /// **'Passwordless iCloud tokens (PLT + idmsdata) are unavailable in the vault. Enter your Apple Account password once to sync iCloud to your Apple Watch. It is never saved.'**
  String get appleAccountRawPasswordDialogMessage;

  /// No description provided for @appleAccountSyncAction.
  ///
  /// In en, this message translates to:
  /// **'Sync'**
  String get appleAccountSyncAction;

  /// No description provided for @appleAccountPromptBanner.
  ///
  /// In en, this message translates to:
  /// **'Apple Watch requested verification for {accountType}.'**
  String appleAccountPromptBanner(String accountType);

  /// No description provided for @appleAccountPromptRespondButton.
  ///
  /// In en, this message translates to:
  /// **'Respond'**
  String get appleAccountPromptRespondButton;

  /// No description provided for @appleAccountPromptDialogTitle.
  ///
  /// In en, this message translates to:
  /// **'Respond to Watch Account Prompt'**
  String get appleAccountPromptDialogTitle;

  /// No description provided for @appleAccountPromptDialogMessage.
  ///
  /// In en, this message translates to:
  /// **'Enter the one-time credential requested by your Apple Watch. It is never saved.'**
  String get appleAccountPromptDialogMessage;

  /// No description provided for @appleAccountPromptCredentialPlaceholder.
  ///
  /// In en, this message translates to:
  /// **'Password or verification code'**
  String get appleAccountPromptCredentialPlaceholder;

  /// No description provided for @appleAccountPromptSubmitButton.
  ///
  /// In en, this message translates to:
  /// **'Send'**
  String get appleAccountPromptSubmitButton;

  /// No description provided for @appleAccountSyncStateSyncing.
  ///
  /// In en, this message translates to:
  /// **'Syncing Apple Account with Apple Watch…'**
  String get appleAccountSyncStateSyncing;

  /// No description provided for @appleAccountSyncStateSynced.
  ///
  /// In en, this message translates to:
  /// **'Apple Account synced with Apple Watch.'**
  String get appleAccountSyncStateSynced;

  /// No description provided for @appleAccountSyncStateFailed.
  ///
  /// In en, this message translates to:
  /// **'Watch account sync failed ({reason}).'**
  String appleAccountSyncStateFailed(String reason);

  /// No description provided for @appleAccountErrorBanner.
  ///
  /// In en, this message translates to:
  /// **'Apple Account error: {code}'**
  String appleAccountErrorBanner(String code);

  /// No description provided for @appleAccountCommandQueued.
  ///
  /// In en, this message translates to:
  /// **'Request sent.'**
  String get appleAccountCommandQueued;

  /// No description provided for @appleAccountCommandRejected.
  ///
  /// In en, this message translates to:
  /// **'Request rejected ({code}).'**
  String appleAccountCommandRejected(String code);

  /// No description provided for @appleAccountCommandUnavailable.
  ///
  /// In en, this message translates to:
  /// **'Apple Account service is unavailable.'**
  String get appleAccountCommandUnavailable;

  /// No description provided for @walletAndApplePayTitle.
  ///
  /// In en, this message translates to:
  /// **'Wallet & Apple Pay'**
  String get walletAndApplePayTitle;

  /// No description provided for @walletPassesSectionTitle.
  ///
  /// In en, this message translates to:
  /// **'Wallet Passes (.pkpass)'**
  String get walletPassesSectionTitle;

  /// No description provided for @walletPassesSectionFooter.
  ///
  /// In en, this message translates to:
  /// **'Refresh establishes the Watch Wallet sync baseline and shows passes synced in this session along with updates reported by your Apple Watch.'**
  String get walletPassesSectionFooter;

  /// No description provided for @walletImportPassButton.
  ///
  /// In en, this message translates to:
  /// **'Import .pkpass'**
  String get walletImportPassButton;

  /// No description provided for @walletRefreshButton.
  ///
  /// In en, this message translates to:
  /// **'Refresh'**
  String get walletRefreshButton;

  /// No description provided for @walletConnectToSyncHint.
  ///
  /// In en, this message translates to:
  /// **'Connect your Apple Watch to sync .pkpass passes.'**
  String get walletConnectToSyncHint;

  /// No description provided for @walletNoPassesSynced.
  ///
  /// In en, this message translates to:
  /// **'No passes synced in this session yet.'**
  String get walletNoPassesSynced;

  /// No description provided for @walletSyncPhaseIdle.
  ///
  /// In en, this message translates to:
  /// **'Idle'**
  String get walletSyncPhaseIdle;

  /// No description provided for @walletSyncPhaseReconciling.
  ///
  /// In en, this message translates to:
  /// **'Reconciling…'**
  String get walletSyncPhaseReconciling;

  /// No description provided for @walletSyncPhasePushing.
  ///
  /// In en, this message translates to:
  /// **'Syncing pass…'**
  String get walletSyncPhasePushing;

  /// No description provided for @walletSyncPhaseRemoving.
  ///
  /// In en, this message translates to:
  /// **'Removing pass…'**
  String get walletSyncPhaseRemoving;

  /// No description provided for @walletSyncPhaseSynced.
  ///
  /// In en, this message translates to:
  /// **'Synced'**
  String get walletSyncPhaseSynced;

  /// No description provided for @walletSyncPhaseError.
  ///
  /// In en, this message translates to:
  /// **'Sync error'**
  String get walletSyncPhaseError;

  /// No description provided for @walletBaselineReconciled.
  ///
  /// In en, this message translates to:
  /// **'Baseline synced'**
  String get walletBaselineReconciled;

  /// No description provided for @walletBaselineNotReconciled.
  ///
  /// In en, this message translates to:
  /// **'Baseline pending'**
  String get walletBaselineNotReconciled;

  /// No description provided for @walletUploadingPass.
  ///
  /// In en, this message translates to:
  /// **'Uploading {fileName} ({percent}%)…'**
  String walletUploadingPass(String fileName, int percent);

  /// No description provided for @walletTransferProgress.
  ///
  /// In en, this message translates to:
  /// **'Syncing to Apple Watch ({percent}%)…'**
  String walletTransferProgress(int percent);

  /// No description provided for @walletPassStyleBoardingPass.
  ///
  /// In en, this message translates to:
  /// **'Boarding Pass'**
  String get walletPassStyleBoardingPass;

  /// No description provided for @walletPassStyleCoupon.
  ///
  /// In en, this message translates to:
  /// **'Coupon'**
  String get walletPassStyleCoupon;

  /// No description provided for @walletPassStyleEventTicket.
  ///
  /// In en, this message translates to:
  /// **'Event Ticket'**
  String get walletPassStyleEventTicket;

  /// No description provided for @walletPassStyleStoreCard.
  ///
  /// In en, this message translates to:
  /// **'Store Card'**
  String get walletPassStyleStoreCard;

  /// No description provided for @walletPassStyleGeneric.
  ///
  /// In en, this message translates to:
  /// **'Pass'**
  String get walletPassStyleGeneric;

  /// No description provided for @walletBadgeNfc.
  ///
  /// In en, this message translates to:
  /// **'NFC'**
  String get walletBadgeNfc;

  /// No description provided for @walletBadgeBarcode.
  ///
  /// In en, this message translates to:
  /// **'Barcode'**
  String get walletBadgeBarcode;

  /// No description provided for @walletPassExpires.
  ///
  /// In en, this message translates to:
  /// **'Expires {date}'**
  String walletPassExpires(String date);

  /// No description provided for @walletPassRemoveButton.
  ///
  /// In en, this message translates to:
  /// **'Remove'**
  String get walletPassRemoveButton;

  /// No description provided for @walletPassRemoveDialogTitle.
  ///
  /// In en, this message translates to:
  /// **'Remove Pass from Apple Watch?'**
  String get walletPassRemoveDialogTitle;

  /// No description provided for @walletPassRemoveDialogMessage.
  ///
  /// In en, this message translates to:
  /// **'Remove \"{passName}\" from Apple Wallet on your Apple Watch?'**
  String walletPassRemoveDialogMessage(String passName);

  /// No description provided for @walletCommandQueued.
  ///
  /// In en, this message translates to:
  /// **'Wallet request sent.'**
  String get walletCommandQueued;

  /// No description provided for @walletCommandRejected.
  ///
  /// In en, this message translates to:
  /// **'Wallet request rejected ({code}).'**
  String walletCommandRejected(String code);

  /// No description provided for @walletCommandUnavailable.
  ///
  /// In en, this message translates to:
  /// **'Wallet service is unavailable.'**
  String get walletCommandUnavailable;

  /// No description provided for @walletRateLimitedBanner.
  ///
  /// In en, this message translates to:
  /// **'Please wait a few seconds before checking readiness again.'**
  String get walletRateLimitedBanner;

  /// No description provided for @walletReadinessSectionTitle.
  ///
  /// In en, this message translates to:
  /// **'Autonomous Apple Pay Readiness'**
  String get walletReadinessSectionTitle;

  /// No description provided for @walletReadinessSectionFooter.
  ///
  /// In en, this message translates to:
  /// **'Payment cards are stored inside your Apple Watch\'s hardware Secure Element and must be provisioned directly on the Watch.'**
  String get walletReadinessSectionFooter;

  /// No description provided for @walletReadinessAppleAccountRow.
  ///
  /// In en, this message translates to:
  /// **'Apple Account & Wallet Auth'**
  String get walletReadinessAppleAccountRow;

  /// No description provided for @walletReadinessAppleAccountReady.
  ///
  /// In en, this message translates to:
  /// **'Ready (Wallet Auth)'**
  String get walletReadinessAppleAccountReady;

  /// No description provided for @walletReadinessAppleAccountSignedInNoAuth.
  ///
  /// In en, this message translates to:
  /// **'Signed in · Missing Wallet token'**
  String get walletReadinessAppleAccountSignedInNoAuth;

  /// No description provided for @walletReadinessAppleAccountNotSignedIn.
  ///
  /// In en, this message translates to:
  /// **'Not signed in'**
  String get walletReadinessAppleAccountNotSignedIn;

  /// No description provided for @walletReadinessPasscodeRow.
  ///
  /// In en, this message translates to:
  /// **'Watch Passcode'**
  String get walletReadinessPasscodeRow;

  /// No description provided for @walletReadinessPasscodeSetUnlocked.
  ///
  /// In en, this message translates to:
  /// **'Set · Unlocked'**
  String get walletReadinessPasscodeSetUnlocked;

  /// No description provided for @walletReadinessPasscodeSetLocked.
  ///
  /// In en, this message translates to:
  /// **'Set · Locked'**
  String get walletReadinessPasscodeSetLocked;

  /// No description provided for @walletReadinessPasscodeNotSet.
  ///
  /// In en, this message translates to:
  /// **'Not set (required)'**
  String get walletReadinessPasscodeNotSet;

  /// No description provided for @walletReadinessPasscodeUnknown.
  ///
  /// In en, this message translates to:
  /// **'Connect Watch to check'**
  String get walletReadinessPasscodeUnknown;

  /// No description provided for @walletReadinessRelayRow.
  ///
  /// In en, this message translates to:
  /// **'Watch Internet Relay'**
  String get walletReadinessRelayRow;

  /// No description provided for @walletReadinessRelayActive.
  ///
  /// In en, this message translates to:
  /// **'Active ({flows} flows)'**
  String walletReadinessRelayActive(int flows);

  /// No description provided for @walletReadinessRelayLegacyS3.
  ///
  /// In en, this message translates to:
  /// **'Legacy S3 link'**
  String get walletReadinessRelayLegacyS3;

  /// No description provided for @walletReadinessRelayStandby.
  ///
  /// In en, this message translates to:
  /// **'Standby'**
  String get walletReadinessRelayStandby;

  /// No description provided for @walletReadinessRelayOffline.
  ///
  /// In en, this message translates to:
  /// **'Watch offline'**
  String get walletReadinessRelayOffline;

  /// No description provided for @walletReadinessApplePayEndpointsRow.
  ///
  /// In en, this message translates to:
  /// **'Apple Pay & APNs Endpoints'**
  String get walletReadinessApplePayEndpointsRow;

  /// No description provided for @walletReadinessAppStoreEndpointsRow.
  ///
  /// In en, this message translates to:
  /// **'App Store Bag & CDN Endpoints'**
  String get walletReadinessAppStoreEndpointsRow;

  /// No description provided for @walletReadinessEndpointsReachable.
  ///
  /// In en, this message translates to:
  /// **'Reachable'**
  String get walletReadinessEndpointsReachable;

  /// No description provided for @walletReadinessEndpointsDegraded.
  ///
  /// In en, this message translates to:
  /// **'Partially reachable'**
  String get walletReadinessEndpointsDegraded;

  /// No description provided for @walletReadinessEndpointsUnreachable.
  ///
  /// In en, this message translates to:
  /// **'Unreachable'**
  String get walletReadinessEndpointsUnreachable;

  /// No description provided for @walletReadinessEndpointsNotChecked.
  ///
  /// In en, this message translates to:
  /// **'Not checked yet'**
  String get walletReadinessEndpointsNotChecked;

  /// No description provided for @walletReadinessCheckButton.
  ///
  /// In en, this message translates to:
  /// **'Check Readiness'**
  String get walletReadinessCheckButton;

  /// No description provided for @walletReadinessViaSocks.
  ///
  /// In en, this message translates to:
  /// **'Via SOCKS5 proxy'**
  String get walletReadinessViaSocks;

  /// No description provided for @walletAddCardGuideTitle.
  ///
  /// In en, this message translates to:
  /// **'Add a Payment Card on Apple Watch'**
  String get walletAddCardGuideTitle;

  /// No description provided for @walletAddCardGuideSteps.
  ///
  /// In en, this message translates to:
  /// **'1. Sign in to your Apple Account and sync iCloud to Apple Watch.\n2. Ensure a Watch passcode is set and the Watch is unlocked.\n3. Open Wallet on Apple Watch, tap Add Card (+), enter your card details, and complete bank verification directly on the Watch.\n\nCards are provisioned directly into the Watch\'s hardware Secure Element.'**
  String get walletAddCardGuideSteps;

  /// No description provided for @appStoreReadinessSectionTitle.
  ///
  /// In en, this message translates to:
  /// **'On-Watch App Store Readiness'**
  String get appStoreReadinessSectionTitle;

  /// No description provided for @appStoreReadinessSectionFooter.
  ///
  /// In en, this message translates to:
  /// **'Checks Media & Purchases account status, Watch Internet Relay, and Apple App Store endpoints (bag.itunes.apple.com, is1-ssl.mzstatic.com).'**
  String get appStoreReadinessSectionFooter;

  /// No description provided for @appStoreReadinessAccountRow.
  ///
  /// In en, this message translates to:
  /// **'Media & Purchases Account'**
  String get appStoreReadinessAccountRow;

  /// No description provided for @appStoreReadinessAccountReady.
  ///
  /// In en, this message translates to:
  /// **'Ready'**
  String get appStoreReadinessAccountReady;

  /// No description provided for @appStoreReadinessAccountMissing.
  ///
  /// In en, this message translates to:
  /// **'Sign in required'**
  String get appStoreReadinessAccountMissing;

  /// No description provided for @watchReadinessCommandQueued.
  ///
  /// In en, this message translates to:
  /// **'Readiness check started.'**
  String get watchReadinessCommandQueued;

  /// No description provided for @watchReadinessCommandUnavailable.
  ///
  /// In en, this message translates to:
  /// **'Readiness service is unavailable.'**
  String get watchReadinessCommandUnavailable;

  /// No description provided for @watchReadinessCommandRejected.
  ///
  /// In en, this message translates to:
  /// **'Readiness check failed ({code}).'**
  String watchReadinessCommandRejected(String code);

  /// No description provided for @appleAccountEmailRequired.
  ///
  /// In en, this message translates to:
  /// **'Enter your Apple Account email.'**
  String get appleAccountEmailRequired;

  /// No description provided for @appleAccountPasswordRequired.
  ///
  /// In en, this message translates to:
  /// **'Enter your Apple Account password.'**
  String get appleAccountPasswordRequired;

  /// No description provided for @walletPassFileTooLarge.
  ///
  /// In en, this message translates to:
  /// **'This pass file is too large (maximum 8 MiB).'**
  String get walletPassFileTooLarge;

  /// No description provided for @walletPassFileEmpty.
  ///
  /// In en, this message translates to:
  /// **'The selected pass file is empty.'**
  String get walletPassFileEmpty;

  /// No description provided for @walletPassFileInvalid.
  ///
  /// In en, this message translates to:
  /// **'The selected file is not a valid Apple Wallet pass (.pkpass).'**
  String get walletPassFileInvalid;

  /// No description provided for @appleErrorWatchNotConnected.
  ///
  /// In en, this message translates to:
  /// **'Apple Watch is not connected.'**
  String get appleErrorWatchNotConnected;

  /// No description provided for @appleErrorSessionMismatch.
  ///
  /// In en, this message translates to:
  /// **'Watch session changed. Please try again.'**
  String get appleErrorSessionMismatch;

  /// No description provided for @appleErrorInvalidAnisetteUrl.
  ///
  /// In en, this message translates to:
  /// **'Enter a valid HTTPS Anisette server URL.'**
  String get appleErrorInvalidAnisetteUrl;

  /// No description provided for @appleErrorRateLimited.
  ///
  /// In en, this message translates to:
  /// **'Too many requests. Wait a moment and try again.'**
  String get appleErrorRateLimited;

  /// No description provided for @appleErrorBusy.
  ///
  /// In en, this message translates to:
  /// **'Another operation is already in progress. Please wait.'**
  String get appleErrorBusy;

  /// No description provided for @appleErrorWalletSyncTimeout.
  ///
  /// In en, this message translates to:
  /// **'Wallet sync with Apple Watch timed out.'**
  String get appleErrorWalletSyncTimeout;

  /// No description provided for @appleErrorInvalidCredentials.
  ///
  /// In en, this message translates to:
  /// **'Incorrect Apple Account email or password.'**
  String get appleErrorInvalidCredentials;

  /// No description provided for @appleErrorNetworkFailed.
  ///
  /// In en, this message translates to:
  /// **'Network request failed. Check your connection and try again.'**
  String get appleErrorNetworkFailed;

  /// No description provided for @appStoreReadinessVaultOnly.
  ///
  /// In en, this message translates to:
  /// **'Ready to sync to Watch'**
  String get appStoreReadinessVaultOnly;

  /// No description provided for @appleAccountAuthTypeHsa2.
  ///
  /// In en, this message translates to:
  /// **'Two-Factor Authentication'**
  String get appleAccountAuthTypeHsa2;

  /// No description provided for @appleAccountAuthTypeHsa1.
  ///
  /// In en, this message translates to:
  /// **'Two-Step Verification'**
  String get appleAccountAuthTypeHsa1;

  /// No description provided for @appleAccountAuthTypeSa.
  ///
  /// In en, this message translates to:
  /// **'Standard Password'**
  String get appleAccountAuthTypeSa;

  /// No description provided for @appleAccountAuthTypeManaged.
  ///
  /// In en, this message translates to:
  /// **'Managed Apple Account'**
  String get appleAccountAuthTypeManaged;

  /// No description provided for @unlockWatchWithPhoneTitle.
  ///
  /// In en, this message translates to:
  /// **'Unlock Apple Watch with this phone'**
  String get unlockWatchWithPhoneTitle;

  /// No description provided for @unlockWatchWithPhoneSubtitle.
  ///
  /// In en, this message translates to:
  /// **'Unlocking your phone automatically unlocks your Apple Watch while you wear it.'**
  String get unlockWatchWithPhoneSubtitle;

  /// No description provided for @unlockWatchWithPhoneSetupPrompt.
  ///
  /// In en, this message translates to:
  /// **'Enter your passcode on Apple Watch to finish setting up Unlock with Phone.'**
  String get unlockWatchWithPhoneSetupPrompt;

  /// No description provided for @unlockWatchWithPhoneSetupFailed.
  ///
  /// In en, this message translates to:
  /// **'Could not set up Unlock with Phone. Make sure a passcode is set on Apple Watch, keep it nearby, and try again.'**
  String get unlockWatchWithPhoneSetupFailed;

  /// No description provided for @unlockWatchWhenWornTitle.
  ///
  /// In en, this message translates to:
  /// **'Unlock when put on wrist'**
  String get unlockWatchWhenWornTitle;

  /// No description provided for @unlockWatchWhenWornSubtitle.
  ///
  /// In en, this message translates to:
  /// **'Unlock Apple Watch when you put it on while your phone is already unlocked.'**
  String get unlockWatchWhenWornSubtitle;

  /// No description provided for @unlockWatchSecurePhoneRequired.
  ///
  /// In en, this message translates to:
  /// **'Set a screen lock (PIN, pattern, or password) on your phone to unlock Apple Watch.'**
  String get unlockWatchSecurePhoneRequired;

  /// No description provided for @unlockPhoneWithWatchTitle.
  ///
  /// In en, this message translates to:
  /// **'Unlock this phone with Apple Watch'**
  String get unlockPhoneWithWatchTitle;

  /// No description provided for @unlockPhoneWithWatchReset.
  ///
  /// In en, this message translates to:
  /// **'Reset Watch unlock enrollment'**
  String get unlockPhoneWithWatchReset;

  /// No description provided for @unlockPhoneWithWatchResetConfirm.
  ///
  /// In en, this message translates to:
  /// **'This clears the Watch unlock enrollment on this phone. You can enroll again without unpairing your Apple Watch.'**
  String get unlockPhoneWithWatchResetConfirm;

  /// No description provided for @unlockStatusConnectWatch.
  ///
  /// In en, this message translates to:
  /// **'Connect your paired Apple Watch to continue.'**
  String get unlockStatusConnectWatch;

  /// No description provided for @unlockStatusNeedsPrivilege.
  ///
  /// In en, this message translates to:
  /// **'Unlocking this phone requires the privileged Bridge module.'**
  String get unlockStatusNeedsPrivilege;

  /// No description provided for @unlockStatusUnsupportedAndroid.
  ///
  /// In en, this message translates to:
  /// **'Unlocking this phone with Apple Watch requires Android 14 or newer.'**
  String get unlockStatusUnsupportedAndroid;

  /// No description provided for @unlockStatusCredentialCancelled.
  ///
  /// In en, this message translates to:
  /// **'Phone credential verification was cancelled. Verify your PIN, pattern, or password to continue.'**
  String get unlockStatusCredentialCancelled;

  /// No description provided for @unlockStatusFailed.
  ///
  /// In en, this message translates to:
  /// **'Verification failed. Wear your unlocked Apple Watch nearby and try again.'**
  String get unlockStatusFailed;

  /// No description provided for @unlockStatusActive.
  ///
  /// In en, this message translates to:
  /// **'Active'**
  String get unlockStatusActive;

  /// No description provided for @unlockStatusSetupPending.
  ///
  /// In en, this message translates to:
  /// **'Waiting for Apple Watch passcode…'**
  String get unlockStatusSetupPending;

  /// No description provided for @unlockStatusPhoneCredentialRequired.
  ///
  /// In en, this message translates to:
  /// **'Unlock your phone once with your PIN, pattern, or password to arm Watch unlock.'**
  String get unlockStatusPhoneCredentialRequired;

  /// No description provided for @clockAlarmSnoozeNote.
  ///
  /// In en, this message translates to:
  /// **'Tapping Snooze or Stop on Apple Watch mirrors to your phone\'s active alarm. Apple Watch snoozes alarms for 9 minutes.'**
  String get clockAlarmSnoozeNote;

  /// No description provided for @weatherLocationsTitle.
  ///
  /// In en, this message translates to:
  /// **'Weather Cities'**
  String get weatherLocationsTitle;

  /// No description provided for @weatherLocationsDescription.
  ///
  /// In en, this message translates to:
  /// **'These saved cities are pushed to the Apple Watch Weather app. The Watch fetches its own forecasts from Apple.'**
  String get weatherLocationsDescription;

  /// No description provided for @weatherNoCities.
  ///
  /// In en, this message translates to:
  /// **'No cities yet. Add a city to build the Watch list.'**
  String get weatherNoCities;

  /// No description provided for @weatherAddCity.
  ///
  /// In en, this message translates to:
  /// **'Add City'**
  String get weatherAddCity;

  /// No description provided for @weatherEditCity.
  ///
  /// In en, this message translates to:
  /// **'Edit City'**
  String get weatherEditCity;

  /// No description provided for @weatherManualEntryHeader.
  ///
  /// In en, this message translates to:
  /// **'City Details'**
  String get weatherManualEntryHeader;

  /// No description provided for @weatherCityName.
  ///
  /// In en, this message translates to:
  /// **'City name'**
  String get weatherCityName;

  /// No description provided for @weatherCityTimeZone.
  ///
  /// In en, this message translates to:
  /// **'Time zone'**
  String get weatherCityTimeZone;

  /// No description provided for @weatherCityTimeZoneHint.
  ///
  /// In en, this message translates to:
  /// **'e.g. America/Chicago'**
  String get weatherCityTimeZoneHint;

  /// No description provided for @weatherCityLatitude.
  ///
  /// In en, this message translates to:
  /// **'Latitude'**
  String get weatherCityLatitude;

  /// No description provided for @weatherCityLongitude.
  ///
  /// In en, this message translates to:
  /// **'Longitude'**
  String get weatherCityLongitude;

  /// No description provided for @weatherCityInvalid.
  ///
  /// In en, this message translates to:
  /// **'Enter a city name, latitude from -90 to 90, longitude from -180 to 180, and a valid IANA time zone.'**
  String get weatherCityInvalid;

  /// No description provided for @weatherCityDuplicate.
  ///
  /// In en, this message translates to:
  /// **'A city with these exact coordinates is already in your list.'**
  String get weatherCityDuplicate;

  /// No description provided for @weatherSaveCity.
  ///
  /// In en, this message translates to:
  /// **'Save'**
  String get weatherSaveCity;

  /// No description provided for @weatherMoveCityUp.
  ///
  /// In en, this message translates to:
  /// **'Move {name} up'**
  String weatherMoveCityUp(String name);

  /// No description provided for @weatherMoveCityDown.
  ///
  /// In en, this message translates to:
  /// **'Move {name} down'**
  String weatherMoveCityDown(String name);

  /// No description provided for @weatherDeleteCityAction.
  ///
  /// In en, this message translates to:
  /// **'Delete {name}'**
  String weatherDeleteCityAction(String name);

  /// No description provided for @weatherDeleteAction.
  ///
  /// In en, this message translates to:
  /// **'Delete'**
  String get weatherDeleteAction;

  /// No description provided for @weatherDeleteCityTitle.
  ///
  /// In en, this message translates to:
  /// **'Delete {name}?'**
  String weatherDeleteCityTitle(String name);

  /// No description provided for @weatherDeleteCityMessage.
  ///
  /// In en, this message translates to:
  /// **'It will be removed from your Watch the next time you send the city list.'**
  String get weatherDeleteCityMessage;

  /// No description provided for @weatherSendCities.
  ///
  /// In en, this message translates to:
  /// **'Send to Apple Watch'**
  String get weatherSendCities;

  /// No description provided for @weatherPushQueued.
  ///
  /// In en, this message translates to:
  /// **'Sending city list to Apple Watch…'**
  String get weatherPushQueued;

  /// No description provided for @weatherPushConfirmed.
  ///
  /// In en, this message translates to:
  /// **'City list delivered to Apple Watch. Check the Weather app on your Watch.'**
  String get weatherPushConfirmed;

  /// No description provided for @weatherPushRejected.
  ///
  /// In en, this message translates to:
  /// **'The city list was rejected. Check names, coordinates, duplicates, and IANA time zones.'**
  String get weatherPushRejected;

  /// No description provided for @weatherPushUnavailable.
  ///
  /// In en, this message translates to:
  /// **'Connect your Apple Watch and try again.'**
  String get weatherPushUnavailable;

  /// No description provided for @weatherPushFailed.
  ///
  /// In en, this message translates to:
  /// **'The city list could not be delivered to Apple Watch.'**
  String get weatherPushFailed;

  /// No description provided for @weatherSaveFailed.
  ///
  /// In en, this message translates to:
  /// **'The city list could not be saved.'**
  String get weatherSaveFailed;

  /// No description provided for @weatherClearWatchTitle.
  ///
  /// In en, this message translates to:
  /// **'Clear Watch city list?'**
  String get weatherClearWatchTitle;

  /// No description provided for @weatherClearWatchMessage.
  ///
  /// In en, this message translates to:
  /// **'This sends an empty city list so the Watch Weather app has no saved cities after syncing.'**
  String get weatherClearWatchMessage;

  /// No description provided for @weatherClearWatchAction.
  ///
  /// In en, this message translates to:
  /// **'Clear Watch List'**
  String get weatherClearWatchAction;

  /// No description provided for @weatherSearchCity.
  ///
  /// In en, this message translates to:
  /// **'Search offline city catalog'**
  String get weatherSearchCity;

  /// No description provided for @weatherSearchNoResults.
  ///
  /// In en, this message translates to:
  /// **'No matching cities found.'**
  String get weatherSearchNoResults;

  /// No description provided for @weatherCityDataSource.
  ///
  /// In en, this message translates to:
  /// **'100% offline city search using bundled GeoNames data (CC BY 4.0). Searches stay on this device.'**
  String get weatherCityDataSource;

  /// No description provided for @updateErrorWithDomain.
  ///
  /// In en, this message translates to:
  /// **'{domain} (error {code})'**
  String updateErrorWithDomain(String domain, String code);

  /// No description provided for @updateErrorCode.
  ///
  /// In en, this message translates to:
  /// **'Update error {code}'**
  String updateErrorCode(String code);

  /// No description provided for @updateErrorHintCatalogDownload.
  ///
  /// In en, this message translates to:
  /// **'Apple Watch could not download Apple’s update catalog. Connect your Apple Watch to Wi-Fi, verify internet access, and check again.'**
  String get updateErrorHintCatalogDownload;

  /// No description provided for @updateErrorHintCompanionVersion.
  ///
  /// In en, this message translates to:
  /// **'This watchOS update requires a newer companion compatibility version before it can be installed. Update the companion bridge app and try again.'**
  String get updateErrorHintCompanionVersion;

  /// No description provided for @updateErrorHintMobileAssetNetwork.
  ///
  /// In en, this message translates to:
  /// **'The update download was interrupted or timed out. Connect your Apple Watch to a stable Wi-Fi network, keep it on its charger, and try again.'**
  String get updateErrorHintMobileAssetNetwork;

  /// No description provided for @updateRebootingStatus.
  ///
  /// In en, this message translates to:
  /// **'Watch is restarting to finish installing watchOS {version} — keep Watch on charger and nearby.'**
  String updateRebootingStatus(String version);

  /// No description provided for @updateResetCheckpoint.
  ///
  /// In en, this message translates to:
  /// **'Clear & Re-check Update'**
  String get updateResetCheckpoint;

  /// No description provided for @updateResetCheckpointTitle.
  ///
  /// In en, this message translates to:
  /// **'Clear Pending Update State?'**
  String get updateResetCheckpointTitle;

  /// No description provided for @updateResetCheckpointConfirm.
  ///
  /// In en, this message translates to:
  /// **'Only continue if the update did not start on your Apple Watch. Do not tap this if your Watch is currently showing the Apple logo or an installation progress ring.'**
  String get updateResetCheckpointConfirm;

  /// No description provided for @updateChecklist.
  ///
  /// In en, this message translates to:
  /// **'Before updating: place your Apple Watch on its charger with at least 50% battery, connect your Watch to Wi-Fi for faster download, and unlock your Watch if prompted.'**
  String get updateChecklist;
}

class _AppLocalizationsDelegate
    extends LocalizationsDelegate<AppLocalizations> {
  const _AppLocalizationsDelegate();

  @override
  Future<AppLocalizations> load(Locale locale) {
    return SynchronousFuture<AppLocalizations>(lookupAppLocalizations(locale));
  }

  @override
  bool isSupported(Locale locale) =>
      <String>['en', 'ko', 'ru', 'zh'].contains(locale.languageCode);

  @override
  bool shouldReload(_AppLocalizationsDelegate old) => false;
}

AppLocalizations lookupAppLocalizations(Locale locale) {
  // Lookup logic when only language code is specified.
  switch (locale.languageCode) {
    case 'en':
      return AppLocalizationsEn();
    case 'ko':
      return AppLocalizationsKo();
    case 'ru':
      return AppLocalizationsRu();
    case 'zh':
      return AppLocalizationsZh();
  }

  throw FlutterError(
    'AppLocalizations.delegate failed to load unsupported locale "$locale". This is likely '
    'an issue with the localizations generation tool. Please file an issue '
    'on GitHub with a reproducible sample app and the gen-l10n configuration '
    'that was used.',
  );
}
