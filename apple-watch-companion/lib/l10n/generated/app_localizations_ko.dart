// ignore: unused_import
import 'package:intl/intl.dart' as intl;
import 'app_localizations.dart';

// ignore_for_file: type=lint

/// The translations for Korean (`ko`).
class AppLocalizationsKo extends AppLocalizations {
  AppLocalizationsKo([String locale = 'ko']) : super(locale);

  @override
  String get notificationImages => '이미지 및 스티커 포함';

  @override
  String get nowPlayingEnabled => '지금 재생 중 제어';

  @override
  String get weatherMapsCompass => '날씨, 지도 및 나침반';

  @override
  String get bluetoothAdapter => 'Bluetooth 어댑터';

  @override
  String get bluetoothController => 'Bluetooth 컨트롤러';

  @override
  String get refreshBluetoothAdapters => '어댑터 새로 고침';

  @override
  String get bluetoothAdaptersLoading => 'Bluetooth 어댑터를 찾는 중…';

  @override
  String get bluetoothAdaptersEmpty =>
      'Bluetooth 어댑터를 찾을 수 없습니다. 어댑터를 연결하고 목록을 새로 고치세요.';

  @override
  String get bluetoothAdapterChoiceHint =>
      '워치에 사용할 어댑터를 선택하세요. 선택한 어댑터는 다음 연결에도 사용됩니다.';

  @override
  String get bluetoothAdapterDisconnectHint =>
      'Bluetooth 어댑터를 변경하기 전에 워치 연결을 해제하세요.';

  @override
  String get bluetoothAdapterMissing => '저장된 어댑터를 사용할 수 없음';

  @override
  String get bluetoothAdapterMissingHint =>
      '저장된 어댑터를 다시 연결하거나 다른 어댑터를 선택하세요. 워치 페어링은 유지됩니다.';

  @override
  String get bluetoothAdapterDiscoveryFailed =>
      'Bluetooth 어댑터 정보를 읽을 수 없습니다. BlueZ가 실행 중인지 확인한 뒤 목록을 새로 고치세요.';

  @override
  String get bluetoothAdapterSaveFailed =>
      '어댑터 설정을 읽거나 저장할 수 없습니다. 앱 상태 폴더의 접근 권한을 확인한 뒤 어댑터를 다시 선택하세요.';

  @override
  String get bluetoothAdapterSaved => 'Bluetooth 어댑터를 저장했습니다.';

  @override
  String get opticalScanTitle => 'Apple Watch 페어링';

  @override
  String get opticalPairWithCamera => '카메라로 페어링';

  @override
  String get opticalScanHint =>
      '페어링 애니메이션을 프레임 안에 맞추고 스캔을 탭하세요. 코드를 읽는 동안 휴대폰을 움직이지 마세요.';

  @override
  String get opticalScan => '스캔';

  @override
  String get opticalNoMatch => '페어링 애니메이션을 찾을 수 없습니다. 카메라를 워치에 맞추고 다시 시도하세요.';

  @override
  String get opticalRecognizedTitle => 'Apple Watch 발견';

  @override
  String opticalRecognizedDetail(String name) {
    return '$name의 페어링 코드를 인식했습니다. 다음으로 Bluetooth 인증을 진행합니다.';
  }

  @override
  String opticalReplaceDetail(String name) {
    return '$name의 코드를 인식했습니다. 워치가 새 페어링을 기다리는 상태여야 합니다. 기존 암호화 페어링은 교체 전에 백업됩니다.';
  }

  @override
  String get opticalReplacePair => '저장된 페어링 교체';

  @override
  String get opticalStartPairing => '워치 페어링';

  @override
  String opticalAnalyzedFrames(int count) {
    return '프레임 $count개 분석됨';
  }

  @override
  String get opticalPairingLab => '광학 페어링 실험실';

  @override
  String get opticalCaptureHint =>
      '페어링 애니메이션을 프레임 안에 맞추세요. 짧은 샘플을 촬영해 광학 디코더를 테스트합니다. 인식 기능은 아직 활성화되지 않았습니다. 이 화면을 나가면 샘플이 삭제됩니다.';

  @override
  String get opticalCameraError => '카메라 촬영에 실패했습니다. 카메라 권한을 확인하고 다시 시도하세요.';

  @override
  String opticalFrames(int count) {
    return '프레임 $count개 촬영됨';
  }

  @override
  String get opticalCapture => '샘플 촬영';

  @override
  String get opticalRetry => '다시 시도';

  @override
  String get opticalStopCapture => '촬영 중지';

  @override
  String get backendFeatures => '사용 가능한 기능';

  @override
  String get backendFeaturesHint =>
      '이 목록은 현재 연결 백엔드에 구현된 서비스를 나타냅니다. 연결되었다고 해서 모든 watchOS 기능, 기기 또는 펌웨어 버전을 지원하는 것은 아닙니다.';

  @override
  String get backendFeaturesUnknown => '연결 서비스에서 지원 기능 정보를 아직 받지 못했습니다.';

  @override
  String get featureNotSupported => '아직 지원하지 않음';

  @override
  String get phoneFindFeature => '휴대폰 찾기';

  @override
  String get ok => '확인';

  @override
  String get rightWrist => '오른쪽 손목';

  @override
  String get rotateScreen180 => '화면 180° 회전';

  @override
  String get message24Hourtime => '24시간제';

  @override
  String get readyToConnect => '연결 준비됨';

  @override
  String get workout => '운동';

  @override
  String get activity => '활동';

  @override
  String get heartRate => '심박수';

  @override
  String get music => '음악';

  @override
  String get messages => '메시지';

  @override
  String get phone => '전화';

  @override
  String get weather => '날씨';

  @override
  String get maps => '지도';

  @override
  String get battery => '배터리';

  @override
  String get message72Bpm => '72 bpm';

  @override
  String get message21Sunny => '+21° 맑음';

  @override
  String get compass => '나침반';

  @override
  String get message124Se182M => '124° 남동 • 182 m';

  @override
  String get outdoorRun => '실외 달리기';

  @override
  String get nowPlaying => '지금 재생 중';

  @override
  String get calendar => '캘린더';

  @override
  String get meetingAt1930 => '19:30 회의';

  @override
  String get custom => '사용자 설정';

  @override
  String get imported => '가져온 항목';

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
  String get discover => '둘러보기';

  @override
  String get newInWatchos11 => 'WATCH COMPANION';

  @override
  String get appleWatchUltra2OnAndroid => 'Apple Watch Companion';

  @override
  String get syncNotificationsCallsWorkoutsAndWatchFacesWithYour =>
      '휴대폰이나 데스크톱으로 Apple Watch를 연결하세요. 나의 시계의 사용 가능한 기능에서 연결 백엔드에 구현된 서비스를 확인할 수 있습니다.';

  @override
  String get guidesTips => '사용 설명 및 팁';

  @override
  String get gesturesControls => '제스처 및 조작';

  @override
  String get doubleTapDigitalCrownAndActionButton =>
      '더블 탭, Digital Crown 및 동작 버튼';

  @override
  String get notificationMirroring => '알림 미러링';

  @override
  String get setUpSmsCallsAndMessagingApps => '워치로 알림을 미러링할 앱 선택';

  @override
  String get resources => '참고 자료';

  @override
  String get halSupportDiagnostics => 'HAL 지원 및 진단';

  @override
  String get appleWatchUltra2Controls => 'Apple Watch Ultra 2 조작법';

  @override
  String get useDoubleTapTheDigitalCrownAndTheOrange =>
      '더블 탭, Digital Crown 및 오렌지색 동작 버튼을 사용하세요.';

  @override
  String get essentialGestures => '기본 제스처';

  @override
  String get doubleTap => '더블 탭';

  @override
  String get tapYourIndexFingerAndThumbTogetherTwiceTo =>
      '검지와 엄지를 두 번 맞대어 전화를 받거나 타이머를 중지하거나 스마트 스택을 스크롤할 수 있습니다.';

  @override
  String get turnToScrollThroughListsAndZoomOrPress =>
      '돌려서 목록을 스크롤하거나 확대하고, 눌러서 시계 페이스로 돌아갑니다.';

  @override
  String get orangeActionButton => '오렌지색 동작 버튼';

  @override
  String get startAWorkoutMarkAWaypointOrHoldTo =>
      '운동을 시작하거나 경유지를 표시하거나 길게 눌러 86 dB 사이렌을 작동할 수 있습니다.';

  @override
  String get waterLock => '수중 잠금';

  @override
  String get preventsAccidentalTouchesInWaterUseTheDigitalCrown =>
      '물속에서 실수로 화면이 터치되는 것을 방지합니다. Digital Crown으로 화면 잠금을 해제하고 물을 배출하세요.';

  @override
  String get faceGallery => '페이스 갤러리';

  @override
  String get save => '저장';

  @override
  String get reset => '재설정';

  @override
  String get nightMode => '야간 모드';

  @override
  String get bezelStyle => '베젤 스타일';

  @override
  String get seconds => '초';

  @override
  String get exportWatchfacePackage => '.watchface 패키지 내보내기';

  @override
  String get cancel => '취소';

  @override
  String get topSubdial => '상단 서브 다이얼';

  @override
  String get topLeft => '왼쪽 상단';

  @override
  String get topRight => '오른쪽 상단';

  @override
  String get center => '중앙';

  @override
  String get bottomLeft => '왼쪽 하단';

  @override
  String get bottomRight => '오른쪽 하단';

  @override
  String get bottomSubdial => '하단 서브 다이얼';

  @override
  String get bezel => '베젤';

  @override
  String get import => '가져오기';

  @override
  String get myWatch => '나의 시계';

  @override
  String get about => '정보';

  @override
  String get general => '일반';

  @override
  String get name => '이름';

  @override
  String get model => '모델';

  @override
  String get modelNumber => '모델 번호';

  @override
  String get watchCase => '케이스';

  @override
  String get watchosVersion => 'watchOS 버전';

  @override
  String get serialNumber => '일련 번호';

  @override
  String get networkAddresses => '네트워크 주소';

  @override
  String get wiFiAddress => 'Wi-Fi 주소';

  @override
  String get storage => '저장 공간';

  @override
  String get available => '사용 가능';

  @override
  String get songs => '노래';

  @override
  String get photos => '사진';

  @override
  String get userApps => '사용자 앱';

  @override
  String get action => '동작';

  @override
  String get stopwatch => '스톱워치';

  @override
  String get backtrack => '경로 되짚기';

  @override
  String get flashlight => '손전등';

  @override
  String get holdForSiren => '길게 눌러 사이렌 실행';

  @override
  String version(String value0, String value1) {
    return '$value0 • 버전 $value1';
  }

  @override
  String get brightness => '밝기';

  @override
  String get textSize => '텍스트 크기';

  @override
  String get boldText => '볼드체 텍스트';

  @override
  String get wakeOnWristRaise => '손목을 올려 깨우기';

  @override
  String get wakeDuration => '깨우기 시간';

  @override
  String get fallDetection => '넘어짐 감지';

  @override
  String get crashDetection => '충돌 감지';

  @override
  String get softwareUpdate => '소프트웨어 업데이트';

  @override
  String get orientationTime => '방향 및 시간';

  @override
  String get leftWrist => '왼쪽 손목';

  @override
  String get notReceived => '수신되지 않음';

  @override
  String get backgroundAppRefresh => '백그라운드 앱 새로 고침';

  @override
  String get on => '켬';

  @override
  String get off => '끔';

  @override
  String get airplaneMode => '에어플레인 모드';

  @override
  String get activityHealth => '활동 및 건강';

  @override
  String get noHealthDataReceivedFromTheWatchYet => '워치에서 받은 건강 데이터가 아직 없습니다.';

  @override
  String get watchMeasurements => '워치 측정값';

  @override
  String get bpm => 'bpm';

  @override
  String get steps => '걸음 수';

  @override
  String km(String value0) {
    return '$value0 km';
  }

  @override
  String get move => '움직이기';

  @override
  String kcal(String value0, String value1) {
    return '$value0 / $value1 kcal';
  }

  @override
  String get exercise => '운동하기';

  @override
  String min(String value0, String value1) {
    return '$value0 / $value1분';
  }

  @override
  String get stand => '일어서기';

  @override
  String hr(String value0, String value1) {
    return '$value0 / $value1시간';
  }

  @override
  String get activityRings => '활동 링';

  @override
  String get standReminders => '일어서기 알림';

  @override
  String get remindsYouToStandAndMove10MinutesBefore =>
      '매시간이 끝나기 10분 전에 일어나 움직이도록 알려줍니다.';

  @override
  String get dailyCoaching => '일일 코칭';

  @override
  String get goalCompletions => '목표 달성';

  @override
  String get heartBreathing => '심장 및 호흡';

  @override
  String get highHeartRateNotifications => '고심박수 알림';

  @override
  String bpm2(String value0) {
    return '> $value0 bpm';
  }

  @override
  String get lowHeartRateNotifications => '저심박수 알림';

  @override
  String bpm3(String value0) {
    return '< $value0 bpm';
  }

  @override
  String get bloodOxygen => '혈중 산소';

  @override
  String get sleepTracking => '수면 추적';

  @override
  String get allWatches => '모든 시계';

  @override
  String get connected => '연결됨';

  @override
  String get disconnected => '연결 해제됨';

  @override
  String get notifications => '알림';

  @override
  String get installedOnAppleWatch => 'APPLE WATCH에 설치됨';

  @override
  String get installed => '설치됨';

  @override
  String get hidden => '숨겨짐';

  @override
  String get notificationIndicator => '알림 표시';

  @override
  String get notificationPrivacy => '알림 개인 정보 보호';

  @override
  String get mirrorPhoneAlerts => '휴대폰 알림 미러링';

  @override
  String get mail => '메일';

  @override
  String get sendTestNotification => '테스트 알림 보내기';

  @override
  String get testMessage => '테스트 메시지';

  @override
  String get unlockWithPhone => '휴대폰으로 잠금 해제';

  @override
  String get wristDetection => '손목 감지';

  @override
  String get checkingForUpdates => '업데이트 확인 중…';

  @override
  String get yourAppleWatchSoftwareIsUpToDate => 'Apple Watch 소프트웨어가 최신 버전입니다.';

  @override
  String get checkAgain => '다시 확인';

  @override
  String get alertVolume => '알림 음량';

  @override
  String get silentMode => '무음 모드';

  @override
  String get hapticAlerts => '햅틱 알림';

  @override
  String get prominent => '뚜렷하게';

  @override
  String get crownHaptics => '크라운 햅틱';

  @override
  String get systemHaptics => '시스템 햅틱';

  @override
  String get coverToMute => '가려서 소리 끄기';

  @override
  String get watchStorage => '워치 저장 공간';

  @override
  String get reclaimable => '확보 가능';

  @override
  String get purgeableData => '정리 가능한 데이터';

  @override
  String get watchContent => '워치 콘텐츠';

  @override
  String get pairAppleWatch => 'Apple Watch 페어링';

  @override
  String get alwaysOnDisplay => '상시표시형 디스플레이';

  @override
  String get exclusiveAppleWatchUltraFacesWithACustomizableBezel =>
      '맞춤형 베젤, 야간 모드 및 컴플리케이션 8개를 제공하는 Apple Watch Ultra 전용 페이스입니다.';

  @override
  String get modular => '모듈';

  @override
  String get largeInformationBlocksAndGraphsForDataAtA =>
      '큰 정보 블록과 그래프로 데이터를 한눈에 확인합니다.';

  @override
  String get classic => '클래식';

  @override
  String get traditionalAnalogFacesWithRomanAndArabicNumerals =>
      '로마 숫자와 아라비아 숫자를 사용하는 전통적인 아날로그 페이스입니다.';

  @override
  String get infographAstronomy => '인포그래프 및 천체';

  @override
  String get detailedAstronomicalAndWeatherDisplays => '천체 및 날씨 정보를 자세히 표시합니다.';

  @override
  String get activityNike => '활동 및 Nike';

  @override
  String get activityRingsWorkoutsAndSportsMetrics => '활동 링, 운동 및 스포츠 측정값입니다.';

  @override
  String get wayfinderAlpine => '길잡이 알파인';

  @override
  String get wayfinderNightMode => '길잡이 야간 모드';

  @override
  String get modularDuo => '모듈 듀오';

  @override
  String get modularMulticolor => '모듈 멀티컬러';

  @override
  String get california => '캘리포니아';

  @override
  String get californiaOcean => '캘리포니아 오션';

  @override
  String get chronographPro => '크로노그래프 프로';

  @override
  String get infograph => '인포그래프';

  @override
  String get solarDial => '태양 다이얼';

  @override
  String get activityAnalog => '활동 아날로그';

  @override
  String get modularUltra => '모듈 울트라';

  @override
  String get activityDigital => '활동 디지털';

  @override
  String get collectionReceivedFromTheWatch => '워치에서 페이스 모음을 받았습니다.';

  @override
  String get connectionChangedRefreshAgain => '연결이 변경되었습니다. 다시 새로 고치세요.';

  @override
  String get waitingForTheWatchFaceCollection => '워치의 페이스 모음을 기다리는 중…';

  @override
  String get requestNotSentCheckTheConnection => '요청을 보내지 못했습니다. 연결을 확인하세요.';

  @override
  String get newCollectionNotReceivedYetRefreshAgain =>
      '새 페이스 모음을 아직 받지 못했습니다. 다시 새로 고치세요.';

  @override
  String get myFaces => '나의 페이스';

  @override
  String myFacesCount(int count) {
    String _temp0 = intl.Intl.pluralLogic(
      count,
      locale: localeName,
      other: '나의 페이스 · $count',
      one: '나의 페이스 · 1',
      zero: '나의 페이스 · 0',
    );
    return '$_temp0';
  }

  @override
  String get collectionNotReceivedYet => '페이스 모음을 아직 받지 못함';

  @override
  String get partialCollectionReceived => '페이스 모음의 일부만 받음';

  @override
  String get collectionIsEmpty => '페이스 모음이 비어 있음';

  @override
  String face(String value0) {
    return '페이스 $value0';
  }

  @override
  String get selectedOnWatch => '워치에서 선택됨';

  @override
  String get createCopy => '복사본 생성';

  @override
  String get refreshFromWatch => '워치에서 새로 고침';

  @override
  String get enable => '활성화';

  @override
  String get disable => '비활성화';

  @override
  String get commandSentWaitingForTheWatchResult =>
      '명령을 보냈습니다. 워치의 결과를 기다리는 중입니다.';

  @override
  String get commandNotSentCheckTheConnection => '명령을 보내지 못했습니다. 연결을 확인하세요.';

  @override
  String get watchSettings => '워치 설정';

  @override
  String get valuesComeFromWatchMessagesNotReceivedMeansThe =>
      '워치에서 보낸 값을 표시합니다. “수신되지 않음”은 워치가 아직 해당 설정을 보고하지 않았다는 뜻입니다.';

  @override
  String get connectYourWatchToChangeSettings => '설정을 변경하려면 워치를 연결하세요.';

  @override
  String get stopNotConfirmed => '중지가 확인되지 않음';

  @override
  String get couldNotOpenFlashlightPermission => '손전등 권한 화면을 열 수 없음';

  @override
  String get phoneServiceUnavailable => '휴대폰 서비스를 사용할 수 없음';

  @override
  String get alertStatusIsStale => '알림 상태가 오래됨';

  @override
  String get flashlightIsOn => '손전등이 켜져 있음';

  @override
  String get soundAndFlashlightAreOn => '소리 및 손전등이 켜져 있음';

  @override
  String get soundAlertStarted => '소리 알림 시작됨';

  @override
  String get lastAlertDidNotStart => '마지막 알림이 시작되지 않음';

  @override
  String get requestHadNoSoundOrFlashlight => '요청에 소리 또는 손전등이 포함되지 않음';

  @override
  String get alertStopped => '알림 중지됨';

  @override
  String get noAlertIsRunning => '실행 중인 알림 없음';

  @override
  String get findPhoneFromWatch => '워치에서 휴대폰 찾기';

  @override
  String get localApkTest => '로컬 APK 테스트';

  @override
  String get stopping => '중지 중…';

  @override
  String get stopAlert => '알림 중지';

  @override
  String get cameraPermissionIsRequiredToFindYourPhoneWith =>
      '손전등으로 휴대폰을 찾으려면 카메라 권한이 필요합니다.';

  @override
  String get allowFlashlight => '손전등 허용';

  @override
  String get incline42 => '경사 42°';

  @override
  String get north124 => '북쪽 124°';

  @override
  String get message182M => '182 M';

  @override
  String get activity2 => '활동';

  @override
  String get message620800Kcal => '620 / 800 KCAL';

  @override
  String get today => '오늘';

  @override
  String get message1930Meeting => '19:30 회의';

  @override
  String get watchSync => '워치 동기화';

  @override
  String get message72Bpm5Minago => '72 BPM • 5분 전';

  @override
  String get theWatchHasNotRepliedYetRefreshAgain =>
      '워치가 아직 응답하지 않았습니다. 다시 새로 고치세요.';

  @override
  String get dataUpdated => '데이터를 업데이트했습니다';

  @override
  String get couldNotSendRequest => '요청을 보내지 못했습니다';

  @override
  String get noWatchDataYet => '워치 데이터가 아직 없음';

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
  String get chargingUnknown => '충전 상태 알 수 없음';

  @override
  String get charging => '충전 중';

  @override
  String get notCharging => '충전 중 아님';

  @override
  String get battery2 => '배터리: —';

  @override
  String batteryReading(String value0, String value1, String value2) {
    return '$value0: $value1% · $value2';
  }

  @override
  String get noConnectionToWatch => '워치에 연결되지 않음';

  @override
  String get waitingForWatchReply => '워치 응답 대기 중…';

  @override
  String get refreshData => '데이터 새로 고침';

  @override
  String get updated => '업데이트됨';

  @override
  String get dataIsStale => '데이터가 오래됨';

  @override
  String get battery3 => '배터리';

  @override
  String get lastBattery => '마지막 배터리 정보';

  @override
  String get live => '실시간';

  @override
  String get bluetooth => 'Bluetooth';

  @override
  String get wiFi => 'Wi-Fi';

  @override
  String get digitalCrown => 'Digital Crown';

  @override
  String get appleWatch => 'Apple Watch';

  @override
  String get watch => '시계';

  @override
  String get ultra => 'Ultra';

  @override
  String get wayfinder => '길잡이';

  @override
  String get ultraModular => '울트라 모듈';

  @override
  String get ultraModularTrail => '울트라 모듈 트레일';

  @override
  String get nikeBounceVolt => 'Nike 바운스 볼트';

  @override
  String get appleMusic => 'Apple Music';

  @override
  String get appleAccount => 'Apple 계정';

  @override
  String get watchConnection => '워치 연결';

  @override
  String get savedWatch => '저장된 워치';

  @override
  String get noPairedWatch => '페어링된 워치 없음';

  @override
  String get noPairedWatchHint => '워치를 가까이 두고 페어링 모드로 전환하여 시작하세요.';

  @override
  String get bridgeUnavailable => 'Bridge를 사용할 수 없음';

  @override
  String get bridgeUnavailableHint => '워치를 연결하려면 호환되는 Bridge 백엔드를 설치하세요.';

  @override
  String get identityLoading => '저장된 페어링을 읽는 중…';

  @override
  String get identityReadError =>
      '저장된 페어링을 사용할 수 없습니다. 새로 페어링하기 전에 진단 정보를 확인하세요.';

  @override
  String get connectWatch => '연결';

  @override
  String get disconnectWatch => '연결 해제';

  @override
  String get connectionConnecting => '연결 중…';

  @override
  String get connectionStopping => '연결 해제 중…';

  @override
  String get connectionPermissions => 'Bluetooth 접근 허용';

  @override
  String get resumeWatchSetup => '설정 계속하기';

  @override
  String get finishWatchSetup => '설정 완료';

  @override
  String get watchStillSettingUp => '워치에 아직 설정 화면이 표시됨';

  @override
  String get resumeWatchSync => '동기화 재개';

  @override
  String get resumeWatchSyncHint =>
      '워치에 아직 설정 화면이 표시될 때만 사용하세요. 시계 페이스가 보이면 대신 설정을 완료하세요.';

  @override
  String get confirmWatchFace => '시계 페이스가 표시됨';

  @override
  String get confirmWatchFaceHint =>
      '워치에 시계 페이스가 표시된 후에만 확인하세요. 현재 설정 연결을 안전하게 중지합니다.';

  @override
  String get confirmWatchFaceQuestion => '워치에 시계 페이스가 표시되나요?';

  @override
  String get confirmWatchFaceDetail => '현재 활성화된 페어링의 연결 방식을 일반 연결 모드로 저장합니다.';

  @override
  String get connectionRequestAccepted => '요청을 수락했습니다. 워치를 기다리는 중…';

  @override
  String get connectionRequestRejected =>
      '요청이 수락되지 않았습니다. 현재 연결과 진단 정보를 확인하세요.';

  @override
  String get connectionPermissionRequired => 'Bluetooth 접근을 허용한 뒤 다시 시도하세요.';

  @override
  String get connectionBusy => '연결 또는 설정 작업이 이미 진행 중입니다.';

  @override
  String get syncCurrentWifi => '휴대폰 Wi-Fi 네트워크 보내기';

  @override
  String get wifiReceiptHint =>
      '네트워크가 전송 대기열에 추가되었습니다. 워치의 설정 → Wi-Fi에서 확인하세요.';

  @override
  String get watchDiagnostics => '연결 진단';

  @override
  String get bridgeJournal => 'Bridge 로그';

  @override
  String get copyBridgeJournal => '로그 복사';

  @override
  String get journalCopied => '로그를 복사했습니다';

  @override
  String get advancedConnectionTools => '고급 연결 도구';

  @override
  String get stockBondAudit => '시스템 Bluetooth 본딩 검사';

  @override
  String get stockBondImport => '시스템 Bluetooth 본딩 가져오기';

  @override
  String get stockIdentityAlignment => '시스템 Bluetooth 식별 정보 맞추기';

  @override
  String get stockReconnectProbe => '시스템 재연결 테스트';

  @override
  String get advancedToolHint => '이 도구를 사용하려면 연결을 중지하고 시스템 Bluetooth를 꺼야 합니다.';

  @override
  String get advancedToolQuestion => '이 연결 도구를 실행할까요?';

  @override
  String get advancedToolDetail => '백엔드에서 실행 전에 저장된 페어링과 Bluetooth 상태를 검증합니다.';

  @override
  String get pairingDiscovering => '워치를 찾는 중…';

  @override
  String get pairingConnecting => '발견한 워치에 연결 중…';

  @override
  String get pairingSecurity => '보안 페어링 설정 중…';

  @override
  String get pairingActivation => 'Apple 서버에서 활성화 중…';

  @override
  String get pairingIds => '워치 서비스에 연결 중…';

  @override
  String get pairingRegistry => '워치 구성을 읽는 중…';

  @override
  String get pairingConfiguring => '워치 설정 적용 중…';

  @override
  String get pairingActivated => '워치 활성화됨';

  @override
  String get pairingCheckWatch => '초기 동기화를 보냈습니다. 워치를 확인하세요.';

  @override
  String get pairingVerifyReconnect => '워치 설정 상태를 확인했습니다. 연결 검증은 대기 중입니다.';

  @override
  String get pairingPaused => '설정 연결 중지됨';

  @override
  String get watchActivatedHint => '활성화가 완료되었습니다. 워치에 시계 페이스가 표시되면 아래에서 확인하세요.';

  @override
  String get confirmWatchFaceActiveDetail =>
      '설정 세션을 안전하게 연결 해제하고 이 활성화된 페어링의 연결 방식을 일반 연결 모드로 저장합니다.';

  @override
  String get pairingSync => '워치 설정 동기화 중…';

  @override
  String get pairingVerified => '워치 설정 완료';

  @override
  String get pairingFailed => '설정 세션이 오류로 종료되었습니다. 로그를 확인하세요.';

  @override
  String get pairingIdle => '진행 중인 설정 세션이 없습니다.';

  @override
  String get pairingStarting => '워치 세션 시작 중…';

  @override
  String get pairingPinHint => '워치에 표시된 6자리 코드를 입력하세요.';

  @override
  String get pairingCheckingCode => '워치 코드 확인 중…';

  @override
  String get pairingCodeVerifiedBondPending =>
      '워치 코드를 확인했습니다. 이 빌드에서는 Bluetooth 본딩을 아직 사용할 수 없습니다.';

  @override
  String get macosPairingBootstrapRestricted =>
      'macOS에서 워치 페어링에 필요한 Bluetooth 채널을 제한합니다. 자세한 내용은 진단 정보를 확인하세요.';

  @override
  String get windowsPairingBootstrapRestricted =>
      'Bluetooth 검색과 연결은 사용할 수 있습니다. 이 빌드에서는 Windows가 Apple Watch 페어링에 필요한 채널을 제공하지 않습니다.';

  @override
  String get windowsRawHciRequired =>
      '워치의 전체 페어링 기능을 사용하려면 함께 제공되는 프로토콜 런타임과 서명된 UsbDk 1.0.21이 필요합니다. 1.0.22 버전은 Windows 충돌을 일으킬 수 있어 차단됩니다. USB Bluetooth 어댑터를 선택하세요. 세션 중에는 해당 어댑터를 워치 전용으로 사용합니다.';

  @override
  String get sendWatchPin => '코드 보내기';

  @override
  String get pairingCodeOnlyHint => '이 컴퓨터에서는 워치에 표시된 6자리 코드로 페어링하세요.';

  @override
  String get findNearbyWatch => '워치 찾기';

  @override
  String get bluetoothLinkConnected => 'Bluetooth 링크 연결됨';

  @override
  String get watchPairingUnavailable => '이 플랫폼에서는 워치 페어링 서비스를 아직 사용할 수 없습니다.';

  @override
  String get activationOwnerInput => 'Apple에서 소유자 확인을 요청했습니다';

  @override
  String get activationCredentialsHint =>
      '자격 증명은 Apple 활성화 서비스로 전송되며 Companion에는 저장되지 않습니다.';

  @override
  String get submitActivation => '활성화 계속하기';

  @override
  String get retryActivation => '활성화 다시 시도';

  @override
  String get stopSetup => '설정 중지';

  @override
  String get pairedIdentity => '페어링 ID';

  @override
  String get hardwareIdentity => '하드웨어 식별자';

  @override
  String get systemBuild => '시스템 빌드';

  @override
  String get pendingWatchSetup => '이 저장된 페어링은 설정이 완료되지 않았습니다.';

  @override
  String get oneWatchBackend =>
      '백엔드는 현재 페어링 하나를 저장합니다. 연결을 해제해도 저장된 페어링은 유지됩니다.';

  @override
  String get chooseDiscoveredWatch =>
      '주변에서 발견한 워치를 선택하세요. 지원되는 설정 광고 신호만 표시됩니다.';

  @override
  String get desktopCoreUnavailable =>
      '연결 서비스를 시작할 수 없습니다. 자세한 내용은 진단 정보를 확인하세요.';

  @override
  String get manageWatchFaces => '시계 페이스 관리';

  @override
  String get nativeFaceChangesConfirmed => '워치에서 변경 사항을 확인했습니다.';

  @override
  String get nativeFaceWaiting => '워치의 변경 사항 확인 대기 중…';

  @override
  String get nativeFaceSaving => '변경 사항 저장 중…';

  @override
  String get nativeFaceRetry => '다시 시도';

  @override
  String get nativeFaceEditPending => '이 기기에 변경 사항을 저장했습니다. 워치를 기다리는 중…';

  @override
  String get nativeFaceSaveFailed =>
      '이 기기에 변경 사항을 저장할 수 없습니다. 편집기를 닫지 말고 다시 시도하세요.';

  @override
  String get nativeFaceEditUncertain =>
      '변경 사항을 이 기기에 저장했지만 워치에서 확인하지 못했습니다. 다시 시도하여 재전송하세요.';

  @override
  String get nativeFaceRejected =>
      '변경 사항을 보내지 못했습니다. 페이스 모음을 새로 고친 뒤 다시 시도하세요.';

  @override
  String get nativeFaceUnknown => '결과가 확인되지 않았습니다. 다른 항목을 변경하기 전에 새로 고치세요.';

  @override
  String get nativeFaceCustomization => '사용자화';

  @override
  String get nativeFaceComplications => '컴플리케이션';

  @override
  String get nativeFaceSetActive => '현재 페이스로 설정';

  @override
  String get nativeFaceDelete => '시계 페이스 삭제';

  @override
  String get nativeFaceDeleteQuestion => '이 시계 페이스를 삭제할까요?';

  @override
  String get nativeFaceDeleteDetail =>
      '나머지 페이스는 워치에 유지됩니다. 마지막 페이스는 삭제할 수 없습니다.';

  @override
  String get nativeFaceMoveEarlier => '앞으로 이동';

  @override
  String get nativeFaceMoveLater => '뒤로 이동';

  @override
  String get nativeFaceConfiguration => '네이티브 구성';

  @override
  String get nativeFaceApply => '워치에 적용';

  @override
  String get nativeFaceValueHint =>
      'JSON 값을 입력하세요. 문자열은 따옴표로 감싸고 숫자와 불리언은 JSON 표기법을 사용해야 합니다.';

  @override
  String get nativeFaceInvalidValue => '올바르지 않은 구성 값';

  @override
  String get nativeFaceConfigurationUnavailable =>
      '이 페이스의 구성을 불러오려면 Bridge를 업데이트하고 페이스 모음을 새로 고치세요.';

  @override
  String get nativeFaceFileSaved => '시계 페이스 파일을 저장했습니다';

  @override
  String get nativeFaceFileError => '시계 페이스 파일을 열거나 저장할 수 없습니다';

  @override
  String get nativeFaceResourceExportUnavailable =>
      '이 페이스에는 사진이나 다른 리소스가 필요할 수 있습니다. 전체 네이티브 패키지를 읽을 수 있을 때까지 내보내기를 사용할 수 없습니다.';

  @override
  String get nativeFaceComplicationHint =>
      '워치 카탈로그나 기존 페이스에서 호환되는 컴플리케이션을 선택하세요. 저장된 설정과 네이티브 인텐트는 유지됩니다.';

  @override
  String get nativeFaceComplicationCatalogPartial =>
      '일부 설명 정보를 사용할 수 없습니다. 호환되는 선택 항목을 업데이트하려면 페이스 모음을 새로 고치세요.';

  @override
  String get nativeFaceComplicationVariantsMissing =>
      '이 페이스의 일부 컴플리케이션에서 사용 가능한 변형 정보를 제공하지 않았습니다. 현재 설정은 계속 사용할 수 있습니다.';

  @override
  String get nativeFaceNoComplication => '없음';

  @override
  String get nativeFaceUnknownComplication => '알 수 없는 컴플리케이션';

  @override
  String get nativeFaceConflict =>
      '이 페이스가 변경되었거나 워치가 다시 연결되었습니다. 편집 내용을 적용하기 전에 페이스를 다시 여세요.';

  @override
  String get nativeFaceTimeStyle => '시간 스타일';

  @override
  String get nativeFaceDialStyle => '다이얼 스타일';

  @override
  String get nativeFaceWaypoint => '경유지';

  @override
  String get nativeFacePink => '핑크';

  @override
  String get nativeFaceNeonGreen => '네온 그린';

  @override
  String get nativeFaceOrange => '오렌지';

  @override
  String get nativeFacePinkSand => '핑크 / 샌드';

  @override
  String get nativeFaceNeonGreenCloud => '네온 그린 / 클라우드';

  @override
  String get nativeFaceOrangeLightSage => '오렌지 / 라이트 세이지';

  @override
  String get nativeFaceLightBlue => '라이트 블루';

  @override
  String get nativeFaceBrightBlue => '브라이트 블루';

  @override
  String get nativeFaceTerraCotta => '테라코타';

  @override
  String get nativeFaceTopLeft => '왼쪽 상단';

  @override
  String get nativeFaceTop => '상단';

  @override
  String get nativeFaceBottom => '하단';

  @override
  String get nativeFaceTopRight => '오른쪽 상단';

  @override
  String get nativeFaceBottomLeft => '왼쪽 하단';

  @override
  String get nativeFaceBottomRight => '오른쪽 하단';

  @override
  String get nativeFaceCenter => '중앙';

  @override
  String get nativeFaceNightMode => '야간 모드';

  @override
  String get nativeFaceColor => '색상';

  @override
  String get nativeFaceAutomatic => '자동';

  @override
  String get nativeFaceLeft => '왼쪽';

  @override
  String get nativeFaceRight => '오른쪽';

  @override
  String nativeFacePalette(String number) {
    return '팔레트 $number';
  }

  @override
  String nativeFaceSeasonalPalette(String number) {
    return '시즌 색상 $number';
  }

  @override
  String get nativeFaceAdvanced => '고급';

  @override
  String get nativeFaceEditHint => '원하는 설정을 선택한 뒤 워치에 적용하세요.';

  @override
  String get nativeFaceCopyHint =>
      '워치에 있는 페이스로 새 페이스를 만들거나 공유받은 .watchface 파일을 가져오세요.';

  @override
  String get nativeFaceLocalLibrary => '로컬 디자인 라이브러리';

  @override
  String get nativeFaceUnsaved => '저장하지 않은 변경 사항을 버릴까요?';

  @override
  String get nativeFaceDiscard => '버리기';

  @override
  String get nativeFaceImport => '시계 페이스 가져오기';

  @override
  String get nativeFaceSharedPreview => '공유 미리보기';

  @override
  String get nativeFaceImportDone => '완료';

  @override
  String get nativeFaceSharedPreviewUnavailable =>
      '이 파일에는 사용할 수 있는 공유 미리보기가 없습니다.';

  @override
  String get nativeFaceSharedPreviewHint =>
      '파일과 함께 제공된 미리보기입니다. 호환 여부와 설치 성공 여부는 워치에서 확인합니다.';

  @override
  String get nativeFaceDraft => '저장하지 않은 변경 사항';

  @override
  String get nativeFaceDigital => '디지털';

  @override
  String get nativeFaceAnalog => '아날로그';

  @override
  String get nativeFaceAdd => '시계 페이스 추가';

  @override
  String get nativeFaceAvailable => '사용 가능한 페이스';

  @override
  String get nativeFaceAddToWatch => '워치에 추가';

  @override
  String get nativeFaceDefaultPreview => '기본 미리보기';

  @override
  String get nativeFacePreviewUnavailable => '이 설정에서는 미리보기를 사용할 수 없습니다';

  @override
  String get nativeFaceStylePreview => '스타일 미리보기';

  @override
  String get nativeFaceStylePreviewHint =>
      '예시 시간입니다. 실시간 데이터와 컴플리케이션은 워치에 표시됩니다.';

  @override
  String get nativeFaceSearch => '검색';

  @override
  String get nativePhotoChoose => '사진 선택';

  @override
  String get nativePhotoCropHint =>
      '사진을 드래그하여 구도를 맞추세요. 손가락을 벌리거나 슬라이더를 사용해 확대할 수 있습니다.';

  @override
  String nativeIntentSettings(String slot) {
    return '$slot 설정';
  }

  @override
  String nativeIntentParameterSeconds(String name) {
    return '$name (초)';
  }

  @override
  String nativeIntentDurationValue(String name, String seconds) {
    return '$name: $seconds초';
  }

  @override
  String get nativeIntentParameterInvalid => '지원 범위 내의 유한한 시간을 입력하세요.';

  @override
  String get nativeIntentLocalDraft => '이 설정은 초안에 저장됩니다. 워치로 보내려면 페이스를 적용하세요.';

  @override
  String get nativePhotoZoom => '확대';

  @override
  String get nativePhotoAspect => '프레임 모양';

  @override
  String get nativePhotoKeepCrop => '자르기 적용';

  @override
  String nativePhotoSelected(int count) {
    String _temp0 = intl.Intl.pluralLogic(
      count,
      locale: localeName,
      other: '사진 $count장 선택됨',
      one: '사진 1장 선택됨',
    );
    return '$_temp0';
  }

  @override
  String get nativePhotoTimeAlignment => '시간 정렬';

  @override
  String get nativePhotoLeading => '시작 쪽';

  @override
  String get nativePhotoTrailing => '끝 쪽';

  @override
  String get nativePhotoTimeSize => '시간 크기';

  @override
  String get nativePhotoSmall => '작게';

  @override
  String get nativePhotoMedium => '중간';

  @override
  String get nativePhotoLarge => '크게';

  @override
  String get nativePhotoXLarge => '매우 크게';

  @override
  String get nativePhotoRemove => '사진 제거';

  @override
  String get nativeFaceShade => '색조';

  @override
  String get nativeFaceAddColors => '색상 추가';

  @override
  String get nativeFaceColorsDone => '완료';

  @override
  String get nativeFaceColorsSaveError => '색상을 저장할 수 없습니다. 다시 시도하세요.';

  @override
  String get nativeFaceColorsPending => 'Apple Watch의 색상 설정을 기다리는 중입니다.';

  @override
  String get nativeFaceColorsAwaiting => 'Apple Watch에 색상을 보내는 중입니다.';

  @override
  String get nativeFaceColorsUncertain => 'Apple Watch에서 다른 색상을 보고했습니다.';

  @override
  String get nativeFaceColorsSent => 'Apple Watch에 색상을 보냈습니다.';

  @override
  String get nativeFaceColorsDeliveryUncertain => '색상 전달 여부를 확인할 수 없습니다.';

  @override
  String get nativeFaceColorsRetry => '색상 동기화 다시 시도';

  @override
  String get nativeFaceMonogram => '모노그램';

  @override
  String get nativeMonogramDone => '완료';

  @override
  String get nativeMonogramInvalid => '이 텍스트는 모노그램으로 사용할 수 없습니다.';

  @override
  String get nativeMonogramUnavailable => '모노그램을 편집하려면 Apple Watch를 연결하세요.';

  @override
  String get nativeMonogramSaveError => '모노그램을 저장할 수 없습니다. 다시 시도하세요.';

  @override
  String get nativeMonogramAwaiting => 'Apple Watch에 모노그램을 보내는 중입니다.';

  @override
  String get nativeMonogramDelivered =>
      '모노그램을 전달했습니다. Apple Watch의 확인을 기다리는 중입니다.';

  @override
  String get nativeMonogramUncertain => '모노그램 동기화를 확인할 수 없습니다.';

  @override
  String get nativeMonogramConfirmed => 'Apple Watch에서 모노그램을 확인했습니다.';

  @override
  String get nativeFaceSeeAllWatchFaces => '모든 시계 페이스 보기';

  @override
  String get nativeFaceAllWatchFaces => '모든 시계 페이스';

  @override
  String get nativeFaceLibraryEdit => '편집';

  @override
  String get nativeFaceLibraryDone => '완료';

  @override
  String nativeFaceLibraryReorder(String face) {
    return '$face 순서 변경';
  }

  @override
  String get notificationForwarding => '휴대전화 알림 전달';

  @override
  String get notificationForwardingDescription =>
      'Android 앱의 알림을 Apple Watch로 전달합니다. 다시 연결하면 기존 알림이 조용히 복원됩니다.';

  @override
  String get notificationBridgeUnavailable =>
      '알림 전달을 설정하려면 최신 Android Bridge에 연결하세요.';

  @override
  String get notificationAccessRequired => '휴대전화에서 알림 접근 권한을 허용하세요.';

  @override
  String get notificationForwardingPaused => '알림 전달이 일시 중지되었습니다.';

  @override
  String get notificationListenerWaiting => 'Android 알림 접근 서비스 연결을 기다리는 중입니다.';

  @override
  String get notificationWatchWaiting => 'Apple Watch 연결을 기다리는 중입니다.';

  @override
  String get notificationForwardingReady => '휴대전화 알림을 전달할 준비가 되었습니다.';

  @override
  String get notificationAllowAccess => '알림 접근 허용';

  @override
  String get notificationManageAccess => '알림 접근 관리';

  @override
  String get notificationAccessDescription =>
      'Android 설정에서 Apple Watch Notification Mirror를 활성화하세요.';

  @override
  String get notificationAccessFailed => '알림 접근 설정을 열 수 없습니다.';

  @override
  String get notificationSettingsFailed => '알림 설정을 저장할 수 없습니다. 다시 시도하세요.';

  @override
  String get notificationAppDiscovery =>
      '설치된 Android 앱이 즉시 표시되며 최근 알림을 보낸 앱이 강조됩니다. 앱을 탭하여 알림 방식, 그룹화 및 사운드를 맞춤 설정하세요.';

  @override
  String get notificationNoApps => '아직 감지된 앱이 없습니다';

  @override
  String notificationPending(int count) {
    return '$count개의 알림 또는 삭제 요청이 전송 대기 중입니다.';
  }

  @override
  String get notificationTestDescription => '알림 전달 준비가 완료되면 테스트 알림을 보냅니다.';

  @override
  String get notificationTestBody => 'Watch Companion에서 보낸 테스트 알림입니다.';

  @override
  String get notificationQueued => '알림 대기열에 추가됨';

  @override
  String get notificationQueuedDetails =>
      '테스트 알림이 Apple Watch 전송 대기열에 추가되었습니다. 워치 화면에서 표시되는지 확인하세요.';

  @override
  String get notificationTestFailed => '알림을 대기열에 추가하지 못함';

  @override
  String get notificationTestFailedDetails =>
      '테스트 알림을 대기열에 추가할 수 없습니다. 워치 연결을 확인한 후 다시 시도하세요.';

  @override
  String get notificationOnlyWhenLocked => '휴대전화가 잠겨 있을 때만';

  @override
  String get notificationOnlyWhenLockedDescription =>
      '휴대전화 화면이 잠금 해제되어 활성 상태일 때는 워치 알림을 표시하지 않습니다.';

  @override
  String get notificationSearchApps => '앱 검색';

  @override
  String get notificationFilterAll => '전체';

  @override
  String get notificationFilterActive => '활성';

  @override
  String get notificationRetryPending => '대기 중인 전송 다시 시도';

  @override
  String get notificationTestAcknowledged =>
      'Apple Watch가 IDS를 통해 수신을 확인했습니다. 워치 화면에 표시되었는지 확인하세요.';

  @override
  String get notificationTestDeliveryFailed =>
      '테스트 알림이 제한 시간 내에 Apple Watch에 도달하지 못했습니다. 워치 연결을 확인하고 다시 시도하세요.';

  @override
  String get updateUnavailable => '이 연결에서는 소프트웨어 업데이트를 사용할 수 없습니다.';

  @override
  String get updateConnect => '업데이트를 확인하려면 Apple Watch를 연결하세요.';

  @override
  String get updateUnknown => '워치의 업데이트 상태를 기다리는 중입니다.';

  @override
  String get updateIdle => '현재 선택된 업데이트가 없습니다. 업데이트 확인을 눌러 Apple 카탈로그를 조회하세요.';

  @override
  String get updateAvailable => '업데이트 사용 가능';

  @override
  String get updatePreparing => 'Apple Watch에서 다운로드 및 준비 중';

  @override
  String get updateWaitingPreparation => '준비 조건 충족 대기 중';

  @override
  String get updatePrepared => '설치 준비 완료';

  @override
  String get updateWaitingInstallation => '설치 조건 충족 대기 중';

  @override
  String get updateInstalling => 'Apple Watch에 설치 중';

  @override
  String get updateRestart => '워치가 재시동되어 새 빌드를 확인할 때까지 기다리는 중입니다';

  @override
  String get updateComplete => '워치가 설치된 빌드를 확인했습니다.';

  @override
  String get updateFailed => '워치에서 업데이트 오류가 보고되었습니다. 계속하기 전에 상태를 새로 고치세요.';

  @override
  String get updateStalled => '워치에서 진행이 중단되었다고 보고했습니다.';

  @override
  String updateStageProgress(String percent) {
    return '현재 단계 $percent%';
  }

  @override
  String get updateRequirements =>
      '워치를 배터리가 50% 이상인 상태로 충전기에 올려두고 Wi-Fi에 연결된 상태를 유지하세요. Companion을 가까이에 두세요. 다운로드, 검증 및 설치는 워치에서 직접 수행됩니다.';

  @override
  String get updateTerms =>
      '워치의 설정 → 일반 → 소프트웨어 업데이트에서 업데이트 약관을 검토하고 동의한 후 여기에서 새로 고치세요.';

  @override
  String get updateDownload => '다운로드 및 준비';

  @override
  String get updateInstall => '업데이트 설치';

  @override
  String get updateRefresh => '상태 새로 고침';

  @override
  String updateConfirm(String version, String build) {
    return 'watchOS $version($build)을(를) 설치하시겠습니까? 워치가 재시동됩니다. 설치가 완료될 때까지 충전기에 올려두세요.';
  }

  @override
  String get updateQueued => '요청이 대기열에 추가되었습니다. 워치의 확인을 기다리는 중입니다.';

  @override
  String get updateNotQueued => '요청을 대기열에 추가할 수 없습니다. 워치 상태를 새로 고친 후 다시 시도하세요.';

  @override
  String get updateUnconfirmed => '전송이 확인되지 않았습니다. 다른 명령을 보내기 전에 상태를 새로 고치세요.';

  @override
  String get updateInstallUnconfirmed =>
      '설치 요청이 이미 전송되었습니다. 상태를 새로 고치거나 워치에서 설치를 완료하세요. 요청은 자동으로 다시 전송되지 않습니다.';

  @override
  String updateDownloadSize(String size) {
    return '다운로드: $size';
  }

  @override
  String updateRequiredSpace(String size) {
    return '필요한 여유 공간: $size';
  }

  @override
  String get opticalCameraPermissionDenied =>
      'Apple Watch를 스캔하려면 카메라 권한이 필요합니다.';

  @override
  String get opticalNoCamera => '이 기기에서는 카메라를 사용할 수 없습니다.';

  @override
  String get filterJournal => '로그 필터';

  @override
  String get jumpToBottom => '맨 아래';

  @override
  String get copiedToClipboard => '복사됨';

  @override
  String get noMatchingJournalLines => '일치하는 로그 항목 없음';

  @override
  String get watchConnectionSubtitle => '페어링, 재연결 및 브리지 링크 상태 확인';

  @override
  String get includeLegacyWatches => '구형 Apple Watch 포함 (watchOS 1–11)';

  @override
  String get includeLegacyWatchesSubtitle => '구형 모델용 레거시 페어링 전략 1–3 실험적 지원.';

  @override
  String legacyStrategyBadge(String strategy) {
    return '레거시 $strategy';
  }

  @override
  String get nativeFaceBuiltInSlot => '내장';

  @override
  String get nativeFaceBuiltInSlotHint => 'Apple Watch에서 설정';

  @override
  String get sleepStages => '수면 단계';

  @override
  String get sleepAsleep => '수면 시간';

  @override
  String get sleepAwake => '깨어 있음';

  @override
  String get sleepCore => '코어 수면';

  @override
  String get sleepDeep => '깊은 수면';

  @override
  String get sleepRem => 'REM 수면';

  @override
  String get sleepUnspecified => '수면(단계 미지정)';

  @override
  String get sleepInBed => '침대에 누워 있음';

  @override
  String sleepCoverageGapNote(int minutes) {
    return '수면 구간 내 $minutes분 데이터 공백';
  }

  @override
  String sleepOverlapNote(int minutes) {
    return '겹치는 수면 단계 $minutes분 병합됨';
  }

  @override
  String get healthSyncNow => '지금 동기화';

  @override
  String get healthSyncQueued => 'Apple Watch에 건강 데이터 동기화를 요청했습니다.';

  @override
  String get healthSyncUnavailable => '최신 건강 데이터를 동기화하려면 Apple Watch를 연결하세요.';

  @override
  String get healthExport => '내보내기';

  @override
  String get healthExportTitle => '건강 데이터 내보내기';

  @override
  String get healthExportJson => 'JSON으로 내보내기';

  @override
  String get healthExportCsv => 'CSV로 내보내기';

  @override
  String get healthExportSaved => '건강 데이터가 저장되었습니다.';

  @override
  String get healthExportFailed => '건강 데이터를 저장할 수 없습니다.';

  @override
  String get healthCached => '캐시됨';

  @override
  String get healthToday => '오늘';

  @override
  String get healthSevenDays => '7일';

  @override
  String get healthActivitySection => '활동';

  @override
  String get healthVitalsSection => '활력 징후';

  @override
  String get healthWorkoutsSection => '최근 운동';

  @override
  String get healthRestingHr => '안정 시 심박수';

  @override
  String get healthWalkingHr => '걷기 평균 심박수';

  @override
  String get healthHrRecovery => '심박수 회복';

  @override
  String get healthHrv => '심박 변이도';

  @override
  String get healthRespiratoryRate => '호흡수';

  @override
  String get healthWristTemp => '손목 온도';

  @override
  String get healthBodyTemp => '체온';

  @override
  String get healthVo2Max => '유산소 피트니스';

  @override
  String get healthBloodPressure => '혈압';

  @override
  String get healthBreathingDisturbances => '호흡 장애';

  @override
  String get healthAudioExposure => '주변 소음';

  @override
  String get healthHeadphoneAudio => '헤드폰 오디오';

  @override
  String get healthBodyMass => '체중';

  @override
  String get healthBodyFat => '체지방률';

  @override
  String get healthFlights => '오른 층수';

  @override
  String get healthDistance => '거리';

  @override
  String get healthBasalEnergy => '안정 에너지';

  @override
  String get healthDaylight => '일광 시간';

  @override
  String get healthMindful => '마음 챙기기';

  @override
  String get healthWater => '물 섭취';

  @override
  String get healthStandHoursStrip => '일어서기 시간 (24시간)';

  @override
  String healthTodayRange(String min, String max, String avg) {
    return '오늘: $min–$max · 평균 $avg';
  }

  @override
  String get healthAlertsSevenDays => '건강 알림 (7일)';

  @override
  String healthAvgMaxHr(String avg, String max) {
    return '평균 $avg · 최대 $max bpm';
  }

  @override
  String healthLastUpdated(String time, int samples) {
    return '업데이트 $time · 샘플 $samples개';
  }

  @override
  String get healthGoalUnobserved => '목표 미수신';

  @override
  String get healthThirtyDays => '30일';

  @override
  String get healthRingsPaused => '일시 정지됨';

  @override
  String get healthEcgSection => '심전도 기록';

  @override
  String healthEcgLeadLabel(String hz) {
    return '유도 I · $hz Hz';
  }

  @override
  String get healthPerformanceSection => 'ULTRA 및 퍼포먼스';

  @override
  String get healthRunningPower => '달리기 파워';

  @override
  String get healthRunningSpeed => '달리기 속도';

  @override
  String get healthStrideLength => '보폭';

  @override
  String get healthVerticalOscillation => '수직 진폭';

  @override
  String get healthGroundContact => '지면 접촉';

  @override
  String get healthCyclingPower => '사이클링 파워';

  @override
  String get healthCyclingSpeed => '사이클링 속도';

  @override
  String get healthCyclingCadence => '케이던스';

  @override
  String get healthCyclingFtp => '사이클링 FTP';

  @override
  String get healthUnderwaterDepth => '수심';

  @override
  String get healthWaterTemp => '수온';

  @override
  String get healthWalkingSpeed => '보행 속도';

  @override
  String get healthStepLength => '걸음 길이';

  @override
  String get healthWalkingSteadiness => '보행 안정성';

  @override
  String get healthWalkingAsymmetry => '보행 비대칭';

  @override
  String get healthDoubleSupport => '이중 지지';

  @override
  String get healthSixMinWalk => '6분 보행';

  @override
  String get healthAfibBurden => '심방세동 부담';

  @override
  String get healthWorkoutEffort => '운동 강도';

  @override
  String get healthExportGpx => 'GPX 내보내기';

  @override
  String healthRoutePoints(int count) {
    return 'GPS $count개 지점';
  }

  @override
  String healthElevationGain(String meters) {
    return '↑ $meters m';
  }

  @override
  String get healthHeight => '키';

  @override
  String get healthBmi => 'BMI';

  @override
  String get healthLeanBodyMass => '제지방량';

  @override
  String get healthMoveTime => '움직이기 시간';

  @override
  String get healthCyclingDistance => '사이클링';

  @override
  String get healthSwimmingDistance => '수영';

  @override
  String healthAlertHighHr(int count) {
    return '높은 심박수 ×$count';
  }

  @override
  String healthAlertLowHr(int count) {
    return '낮은 심박수 ×$count';
  }

  @override
  String healthAlertIrregularRhythm(int count) {
    return '불규칙한 심장 박동 ×$count';
  }

  @override
  String healthAlertSleepApnea(int count) {
    return '수면 무호흡 ×$count';
  }

  @override
  String get noMatchingApps => '일치하는 앱이 없습니다';

  @override
  String get noMatchingWatchFaces => '일치하는 워치 페이스가 없습니다';

  @override
  String get noMatchingItems => '일치하는 항목이 없습니다';

  @override
  String get forgetSavedWatch => '저장된 워치 제거';

  @override
  String get forgetSavedWatchDetail =>
      '다시 페어링할 수 있도록 이 기기에서 저장된 워치 페어링과 키를 제거합니다. 워치에도 이전 페어링이 남아 있다면 워치에서도 해제하거나 초기화하세요.';

  @override
  String get forgetSavedWatchAction => '제거';

  @override
  String get customFaceStudioTitle => '커스텀 페이스 스튜디오';

  @override
  String get customFaceStudioSubtitle => '3D 심도 레이어, 베젤, 사진 및 라이브 만화경';

  @override
  String get customFaceStudioNew => '커스텀 페이스 만들기';

  @override
  String get customFaceEnginePhotos3d => '3D 심도 페이스';

  @override
  String get customFaceEngineKaleidoscope => '라이브 만화경';

  @override
  String get customFaceTabPresets => '프리셋';

  @override
  String get customFaceTabBackdrop => '배경';

  @override
  String get customFaceTabLayers => '베젤 & 3D';

  @override
  String get customFaceTabClock => '시계';

  @override
  String get customFaceTabMotion => '모션';

  @override
  String get customFaceTabComplications => '컴플리케이션';

  @override
  String get customFaceDepthOverClock => '시간 앞에 배치 (3D)';

  @override
  String get customFaceDepthBadge => '3D 심도 활성';

  @override
  String get customFaceSavedDrafts => '내 커스텀 디자인';

  @override
  String get customFaceSaveDraft => '초안 저장';

  @override
  String get customFaceDraftSaved => '내 커스텀 디자인에 저장됨';

  @override
  String get customFaceExportPackage => '.watchface 내보내기';

  @override
  String get customFaceExported => '.watchface 패키지 내보냄';

  @override
  String get customFaceAddToWatch => 'Apple Watch에 설치';

  @override
  String get customFaceConnectToInstall =>
      '설치하려면 워치를 연결하세요 (저장 및 내보내기는 오프라인 가능)';

  @override
  String get customFacePickPhoto => '사진 선택';

  @override
  String get customFaceAddText => '텍스트 추가';

  @override
  String get customFaceAddEmblem => '엠블럼 추가';

  @override
  String get customFaceDragHint => '워치 화면에서 직접 드래그해 이동';

  @override
  String get customFaceCrownPreview => 'Digital Crown 회전 미리보기';

  @override
  String get customFaceUndo => '실행 취소';

  @override
  String get customFaceRedo => '다시 실행';

  @override
  String get customFaceSurpriseMe => '랜덤 디자인';

  @override
  String get customFaceRemixImport => '.watchface 리믹스';

  @override
  String get customFaceAutoTheme => '사진 자동 테마';

  @override
  String get customFaceDepthBrush => '3D 심도 브러시';

  @override
  String get customFaceBrushErase => '지우개';

  @override
  String get customFaceBrushClear => '마스크 지우기';

  @override
  String get customFaceBrushHint => '사진 위를 직접 칠해 피사체를 시계 앞으로 띄우세요';

  @override
  String get customFaceAddSticker => 'PNG 스티커';

  @override
  String get customFaceMotionLive => '라이브 모션 (손목 올릴 때)';

  @override
  String get customFaceMotionImportVideo => '비디오 가져오기';

  @override
  String get customFaceMotionGenerate => '배경 애니메이션 생성';

  @override
  String get customFaceMotionActive => '라이브 모션 활성';

  @override
  String get customFaceAllWatchColors => '전체 186개 watchOS 색상';

  @override
  String get customFaceStyleColor => '필터 색상';

  @override
  String get customFaceNumerals => '숫자 표기 (15)';

  @override
  String get customFaceAotBrightness => '상시 표시 밝기';

  @override
  String get customFaceComplicationPods => '위젯 프레임 포드';

  @override
  String get customFaceSlides => '앨범 슬라이드';

  @override
  String get customFaceAddSlide => '슬라이드 추가';

  @override
  String get customFaceLayerStack => '레이어 스택';

  @override
  String get wifiCredentialsTitle => '워치용 Wi-Fi';

  @override
  String get wifiCredentialsHint =>
      'WPA2 또는 WPA3 Wi-Fi 이름과 비밀번호를 입력하세요. Bridge가 Android Keystore에 암호화하여 저장하고 설정 및 동기화 시 워치로 전송합니다.';

  @override
  String get wifiSsidPlaceholder => 'Wi-Fi 이름 (SSID)';

  @override
  String get wifiPasswordPlaceholder => '비밀번호 (8–63자)';

  @override
  String get wifiSendToWatch => '저장 후 워치로 전송';

  @override
  String get wifiSaveForSetup => 'Wi-Fi 저장';

  @override
  String get wifiSendExisting => '저장된 / 휴대폰 Wi-Fi 전송';

  @override
  String get wifiClearSaved => '저장된 Wi-Fi 삭제';

  @override
  String wifiSavedSubtitle(String ssid) {
    return '저장됨: $ssid';
  }

  @override
  String get wifiSavedHint =>
      'Wi-Fi가 Bridge에 암호화되어 저장되었습니다. 워치 설정 또는 연결 시 자동으로 전송됩니다.';

  @override
  String get wifiClearedHint => '저장된 Wi-Fi 정보가 Bridge에서 삭제되었습니다.';

  @override
  String get wifiInvalidPasswordHint =>
      '네트워크 이름(1–32바이트)과 ASCII 비밀번호(8–63자)를 입력하세요.';

  @override
  String get searchSettings => '설정 검색';

  @override
  String get searchSettingsNoMatches => '일치하는 설정 없음';

  @override
  String get healthTab => '건강';

  @override
  String get fitnessMode => '피트니스';

  @override
  String get healthMode => '건강';

  @override
  String get healthCategories => '건강 카테고리';

  @override
  String get pinnedSection => '고정됨';

  @override
  String get trendsSection => '추세';

  @override
  String get sleepScoreLabel => '수면 효율 (추정)';

  @override
  String get stepCountLabel => '걸음 수';

  @override
  String get stepDistanceLabel => '이동 거리';

  @override
  String get newFacesHeroTitle => '새로운 시계 페이스';

  @override
  String get newFacesHeroSubtitle => '최신 Apple Watch 페이스.';

  @override
  String get watchInfoTitle => '시계 정보';

  @override
  String get addWatchAction => '시계 추가';

  @override
  String get currentFaceBadge => '현재 시계 페이스';

  @override
  String get faceColorsTitle => '페이스 색상';

  @override
  String get heartCategory => '심장';

  @override
  String get sleepCategory => '수면';

  @override
  String get vitalsCategory => '활력 징후';

  @override
  String get workoutsCategory => '운동';

  @override
  String get ultraCategory => 'Ultra 및 퍼포먼스';

  @override
  String get activityDetailTitle => '활동 링';

  @override
  String get viewAllFaces => '모두 보기';

  @override
  String get healthSharingSettings => '건강 데이터 공유';

  @override
  String get healthSharingUnavailable => '요청을 완료할 수 없습니다.';

  @override
  String get healthConnectTitle => '헬스 커넥트에 공유';

  @override
  String get healthConnectDescription =>
      '허용한 Watch 데이터를 헬스 커넥트에 공유합니다. Android 설정에서 접근 권한을 관리하거나 공유 기록을 삭제할 수 있습니다.';

  @override
  String get healthConnectPermissions => '권한 관리';

  @override
  String get healthConnectPermissionRequired => '권한 필요';

  @override
  String get healthConnectSharing => '기록 공유 중…';

  @override
  String get healthConnectRetry => '공유를 다시 시도해야 합니다';

  @override
  String get healthConnectRetryAction => '공유 다시 시도';

  @override
  String get healthConnectUpToDate => '최신 상태';

  @override
  String get healthHistoryBackfill => 'Watch 기록 가져오기';

  @override
  String get healthHistoryDescription =>
      'Watch에 남아 있는 이전 기록을 요청합니다. Watch가 다시 연결되면 동기화가 재개됩니다.';

  @override
  String get healthHistoryPending => '이전 기록 동기화 대기 중';

  @override
  String get healthHistoryComplete => '이전 기록 동기화 완료';

  @override
  String get phoneServices => '전화 서비스';

  @override
  String get phoneCalls => '통화';

  @override
  String get phoneContacts => '연락처';

  @override
  String get phoneCallHistory => '통화 기록';

  @override
  String get phoneSmsSync => 'SMS 동기화';

  @override
  String get phoneSmsSend => '시계에서 SMS 보내기';

  @override
  String get phoneCallReady => 'Android 통화 접근이 허용됨';

  @override
  String get phoneCallAccess =>
      '휴대전화 통화를 사용하려면 Android에서 Bridge 웨어러블 통화 서비스를 활성화하세요.';

  @override
  String get phoneCallPermission => '발신 통화 허용';

  @override
  String get phoneCallNotificationAccess => '통화 알림 접근 허용';

  @override
  String get phoneGrantPermission => 'Android 접근 허용';

  @override
  String get phoneSyncNow => '지금 동기화';

  @override
  String get phoneSmsNumber => '수신 SIM 번호';

  @override
  String get phoneSaveNumber => '수신 번호 저장';

  @override
  String get phoneSmsNumberNeeded => 'SMS를 받는 SIM의 전화번호를 입력하세요.';

  @override
  String get phoneSmsSimNeeded => 'Android 설정에서 SMS용 SIM을 선택하세요.';

  @override
  String get phoneSyncRunning => '동기화 중…';

  @override
  String get phoneSyncNeedsWatch => '동기화하려면 Apple Watch를 연결하세요.';

  @override
  String get phoneSyncConfirmed => '최신 상태';

  @override
  String get phoneSyncTransferred => '시계에서 수신을 확인함';

  @override
  String get phoneSyncRetry => '동기화가 완료되지 않았습니다. 다시 시도하세요.';

  @override
  String get phoneSettingsUnavailable => '전화 설정을 사용할 수 없습니다. 다시 시도하세요.';

  @override
  String get androidWatchUnlock => 'Apple Watch로 휴대전화 잠금 해제';

  @override
  String get androidWatchUnlockDetails =>
      '암호가 설정된 시계의 잠금을 풀고 손목에 착용한 채 휴대전화 가까이에 두세요. 지문 인식에 실패하면 Android가 시계에 새 인증을 요청할 수 있습니다. 블루투스 신호 세기로는 거리를 측정하거나 릴레이 공격을 막을 수 없습니다.';

  @override
  String get openUnlockSettings => '잠금 해제 설정 열기';

  @override
  String get clockSyncTitle => '시계 동기화';

  @override
  String get clockAlarms => '알람';

  @override
  String get clockTimers => '타이머';

  @override
  String get clockCities => '세계 시계';

  @override
  String get clockShareWithAndroid => 'Android 시계와 공유';

  @override
  String get clockSendCities => 'Android 도시 목록을 시계로 보내기';

  @override
  String get clockSendNow => '지금 도시 보내기';

  @override
  String get clockBridgeUnavailable => 'Bridge를 사용할 수 없습니다.';

  @override
  String get clockAppUnavailable => '휴대전화와 공유하려면 AOSP 시계가 필요합니다.';

  @override
  String get clockRootRequired => '휴대전화와 공유하려면 루트 권한이 있는 Bridge 연결이 필요합니다.';

  @override
  String get clockAlarmAppUnsupported => '이 AOSP 시계 빌드는 알람 공유를 지원하지 않습니다.';

  @override
  String get clockWatchUnavailable => 'Apple Watch를 기다리는 중입니다.';

  @override
  String get clockSyncing => '동기화 중…';

  @override
  String get clockConfirming => '시계에서 변경 사항을 확인하는 중입니다.';

  @override
  String get clockRequestFailed => '시계 동기화를 다시 시도하세요.';

  @override
  String get clockShortPaused => '짧은 타이머를 공유하려면 다시 시작하세요.';

  @override
  String get clockNoCities => '시계로 보내려면 Android 시계에서 도시를 추가하세요.';

  @override
  String get clockSynced => '동기화됨';

  @override
  String clockCitiesSent(int count) {
    return '도시 $count개 전송됨';
  }

  @override
  String get clockNewTimer => '새 시계 타이머';

  @override
  String get clockTimerLabel => '이름(선택 사항)';

  @override
  String get clockPause => '일시 정지';

  @override
  String get clockResume => '재개';

  @override
  String get clockStop => '중지';

  @override
  String get clockStart => '시작';

  @override
  String get clockOn => '켜짐';

  @override
  String get clockOff => '꺼짐';

  @override
  String get healthExportAppleXml => 'Apple 건강 XML 내보내기';

  @override
  String get healthBloodGlucose => '혈당';

  @override
  String get healthBasalBodyTemp => '기초 체온';

  @override
  String get healthSoundReduction => '소음 감소';

  @override
  String get healthWaistCircumference => '허리둘레';

  @override
  String get healthStairAscent => '계단 오르기';

  @override
  String get healthStairDescent => '계단 내려가기';

  @override
  String get healthRowingSpeed => '로잉 속도';

  @override
  String get healthSkiingSpeed => '크로스컨트리 속도';

  @override
  String get healthPaddleSpeed => '패들 속도';

  @override
  String get healthPhysicalEffort => '신체 활동 강도';

  @override
  String get healthSwimStrokes => '수영 스트로크';

  @override
  String get healthPushCount => '밀기 횟수';

  @override
  String get healthWheelchairDistance => '휠체어 거리';

  @override
  String get healthSnowSportsDistance => '설상 스포츠';

  @override
  String get healthPaddleDistance => '패들 스포츠';

  @override
  String get healthRowingDistance => '로잉 거리';

  @override
  String get healthXcSkiingDistance => '크로스컨트리';

  @override
  String get healthSkatingDistance => '스케이팅';

  @override
  String get healthDietaryEnergy => '섭취 에너지';

  @override
  String get healthDietaryCaffeine => '카페인';

  @override
  String get healthAlertsRecent => '건강 알림';

  @override
  String healthAlertHypertension(int count) {
    return '고혈압 알림 (30일) ×$count';
  }

  @override
  String healthAlertLowCardioFitness(int count) {
    return '낮은 심폐 피트니스 (30일) ×$count';
  }

  @override
  String healthAlertAudioExposure(int count) {
    return '소음 노출 (7일) ×$count';
  }

  @override
  String healthAlertHeadphoneAudio(int count) {
    return '높은 헤드폰 음량 (7일) ×$count';
  }

  @override
  String healthAlertWalkingSteadiness(int count) {
    return '보행 안정성 (30일) ×$count';
  }

  @override
  String get healthSleepSevenDayTrend => '최근 7일 수면 추세';

  @override
  String get healthVitalsSevenDayTrend => '최근 7일 활력 징후 추세';

  @override
  String get bodyMeasurementsCategory => '신체 측정';

  @override
  String get mobilityCategory => '이동성';

  @override
  String get hearingCategory => '청력';

  @override
  String get cycleSymptomsCategory => '주기 및 증상';

  @override
  String get mindfulnessHygieneCategory => '마음 챙기기 및 위생';

  @override
  String get healthWellnessSection => '웰니스 및 위생';

  @override
  String get healthHandwashing => '손 씻기';

  @override
  String get healthToothbrushing => '양치질';

  @override
  String get healthMenstrualFlow => '생리량';

  @override
  String get healthIntermenstrualBleeding => '부정 출혈 (30일)';

  @override
  String get healthOvulationTest => '배란 테스트';

  @override
  String get healthCervicalMucus => '자궁경부 점액';

  @override
  String get healthRecentSymptoms => '최근 증상 (7일)';

  @override
  String get healthNoObservedCategories =>
      'Apple Watch에서 데이터를 동기화하면 기록된 건강 항목이 여기에 표시됩니다.';

  @override
  String healthWorkoutStrokes(int count) {
    return '$count 스트로크';
  }

  @override
  String healthWorkoutFlights(int count) {
    return '$count층';
  }

  @override
  String get notificationWatchSettingsSection => '시계 설정';

  @override
  String get notificationWatchSettingsFooter => 'Apple Watch와 기본 설정으로 동기화됩니다.';

  @override
  String get notificationIndicatorDescription =>
      '읽지 않은 알림이 있을 때 시계 페이스 상단에 빨간 점을 표시합니다.';

  @override
  String get notificationShowSummaryWhenLocked => '잠겨 있을 때 요약 보기';

  @override
  String get notificationShowSummaryWhenLockedDescription =>
      'Apple Watch가 잠겨 있을 때 간단한 알림 요약을 표시합니다.';

  @override
  String get notificationTapToShowFull => '탭하여 전체 알림 보기';

  @override
  String get notificationTapToShowFullDescription =>
      '시계에서 알림을 탭할 때까지 세부 내용을 가립니다.';

  @override
  String get notificationCoverToMuteDescription =>
      '손바닥으로 시계 화면을 덮어 알림 소리를 끕니다.';

  @override
  String get notificationForwardingSection => '휴대폰 전달';

  @override
  String get notificationWhenPhoneUnlocked => '휴대폰 잠금 해제 시';

  @override
  String get notificationScreenOnAlways => '항상';

  @override
  String get notificationScreenOnQuietly => '조용히';

  @override
  String get notificationScreenOnSkip => '건너뛰기';

  @override
  String get notificationScreenOnAlwaysDescription =>
      '휴대폰을 사용 중일 때도 시계로 알림을 보냅니다.';

  @override
  String get notificationScreenOnQuietlyDescription =>
      '휴대폰 사용 중에는 시계 알림 센터로 소리 없이 전달합니다.';

  @override
  String get notificationScreenOnSkipDescription =>
      '휴대폰 화면이 잠금 해제된 동안 새 알림을 전달하지 않습니다.';

  @override
  String get notificationMirrorDnd => 'Android 방해 금지 모드 미러링';

  @override
  String get notificationMirrorDndDescription =>
      '휴대폰에서 방해 금지 모드가 켜져 있을 때 시계 알림을 억제합니다.';

  @override
  String get notificationFilterQuietOff => '조용히 및 끔';

  @override
  String get notificationEnableAll => '모두 켜기';

  @override
  String get notificationDisableAll => '모두 끄기';

  @override
  String notificationSummaryCounts(int blocked, int quiet) {
    return '끔 $blocked · 조용히 $quiet';
  }

  @override
  String get notificationAppStatusOff => '끔';

  @override
  String get notificationAppStatusQuiet => '조용히 전달';

  @override
  String get notificationAppStatusRecent => '최근';

  @override
  String get notificationAppAlertDelivery => '알림 전달';

  @override
  String get notificationAppAllowNotifications => '알림 허용';

  @override
  String get notificationAppDeliverQuietly => '조용히 전달';

  @override
  String get notificationAppNotificationsOff => '알림 끄기';

  @override
  String get notificationGroupingSection => '알림 그룹화';

  @override
  String get notificationGroupingAuto => '자동';

  @override
  String get notificationGroupingByApp => '앱별';

  @override
  String get notificationGroupingOff => '끔';

  @override
  String get notificationSoundSection => '사운드';

  @override
  String get notificationSoundOff => '소리 끔';

  @override
  String get notificationTestSection => '테스트 및 진단';

  @override
  String get notificationCustomizeTest => '테스트 메시지 사용자화';

  @override
  String get notificationTestTitlePlaceholder => '제목 (선택 사항)';

  @override
  String get notificationTestMessagePlaceholder => '메시지 (선택 사항)';

  @override
  String get notificationTestDeliveredTitle => 'Apple Watch에 전달됨';

  @override
  String get notificationTestWaiting => 'Apple Watch 확인을 기다리는 중…';

  @override
  String get notificationTestTimedOutTitle => '확인 응답 없음';

  @override
  String get notificationTestTimedOutDetails =>
      '알림이 대기열에 추가되었지만 Apple Watch가 15초 이내에 응답하지 않았습니다.';

  @override
  String get notificationDeliveryDiagnostics => '최근 전달 진단';

  @override
  String get notificationDiagnosticsEmpty => '최근 기록된 전달 이벤트가 없습니다.';

  @override
  String get notificationDiagnosticsPrivacyNote =>
      '패키지 ID, 타임스탬프 및 상태 코드만 기록되며 알림 텍스트는 저장되지 않습니다.';

  @override
  String get notificationLastWatchAlertPlayed => '마지막 시계 알림: 재생됨';

  @override
  String get notificationLastWatchAlertSuppressed => '마지막 시계 알림: 조용히 전달됨';

  @override
  String get notificationLastWatchAlertNone => '기록된 시계 알림 텔레메트리가 없습니다';

  @override
  String get notificationDiagQueued => '대기 중';

  @override
  String get notificationDiagAppAck => '시계 수신 확인';

  @override
  String get notificationDiagLightsPlayed => '시계 알림 울림';

  @override
  String get notificationDiagLightsSuppressed => '조용히 전달됨';

  @override
  String get notificationDiagFailed => '전달 실패';

  @override
  String get notificationDiagExpired => '전달 시간 초과';

  @override
  String get notificationDiagRejected => '거부됨';

  @override
  String get notificationDiagDismissed => '시계에서 닫음';

  @override
  String get notificationDiagReplied => '시계에서 답장함';

  @override
  String get notificationDiagAction => '시계에서 동작 실행';

  @override
  String get notificationDiagSnoozed => '시계에서 다시 알림';

  @override
  String get notificationDiagImageAttached => '이미지 포함됨';

  @override
  String get notificationDiagImageDropped => '이미지 포함 안 됨';

  @override
  String get companionServicesSection => '미디어 및 서비스';

  @override
  String get companionServicesFooter =>
      'Apple Watch에 미러링되는 미디어 제어 및 보조 서비스를 관리합니다.';

  @override
  String get watchSettingStoredOfflineNotice =>
      '이 기기에 저장되었습니다. Apple Watch가 연결되면 변경 사항이 동기화됩니다.';

  @override
  String get watchSettingUnpairedNotice =>
      'Watch 설정을 보거나 변경하려면 Apple Watch를 페어링하세요.';

  @override
  String get watchSettingCommandRejected =>
      '설정 변경이 거부되었습니다. Apple Watch가 준비되면 다시 시도하세요.';

  @override
  String get watchSettingCommandFailed =>
      'Apple Watch로 설정을 전송할 수 없습니다. 연결을 확인하고 다시 시도하세요.';

  @override
  String get watchSettingDismiss => '닫기';

  @override
  String get displayBrightnessTitle => '디스플레이 및 밝기';

  @override
  String get displayBrightnessHeader => '밝기';

  @override
  String get displayBrightnessLow => '낮음';

  @override
  String get displayBrightnessMedium => '중간';

  @override
  String get displayBrightnessHigh => '높음';

  @override
  String get displayAlwaysOnHideComplications => '민감한 컴플리케이션 가리기';

  @override
  String get displayAlwaysOnFooter =>
      '상시표시형 디스플레이는 손목을 내렸을 때도 시계 페이스를 표시합니다. 민감한 컴플리케이션을 가리면 화면이 어두워졌을 때 개인 데이터를 숨깁니다.';

  @override
  String get displayTextSize => '텍스트 크기';

  @override
  String get displayTextSizePreview =>
      '유동적 글자 크기를 지원하는 앱이 선호하는 읽기 크기에 맞게 조정됩니다.';

  @override
  String get displayWakeSection => '깨우기';

  @override
  String get displayWakeOnCrownUp => 'Crown을 위로 돌려 깨우기';

  @override
  String get displayWakeDuration => '깨우기 시간';

  @override
  String get displayWakeFor15Seconds => '15초 동안 깨우기';

  @override
  String get displayWakeFor70Seconds => '70초 동안 깨우기';

  @override
  String get displayWakeDurationFooter =>
      '화면을 탭하여 깨웠을 때 Apple Watch 디스플레이가 켜져 있는 시간을 선택합니다.';

  @override
  String get appViewTitle => '앱 보기';

  @override
  String get appViewGrid => '격자 보기';

  @override
  String get appViewList => '목록 보기';

  @override
  String get appViewFooter =>
      'Apple Watch의 앱을 아이콘 격자 보기 또는 알파벳순 목록 보기로 표시할지 선택합니다.';

  @override
  String get watchOrientationTitle => '시계 방향';

  @override
  String get orientationWearWatchOn => '시계 착용 손목';

  @override
  String get orientationCrownOnLeft => '왼쪽에 Digital Crown';

  @override
  String get orientationCrownOnRight => '오른쪽에 Digital Crown';

  @override
  String get orientationFooter =>
      '손목 및 Digital Crown 위치를 선택하면 손목을 올릴 때 Apple Watch가 제때 켜지고 화면 방향이 올바르게 표시됩니다.';

  @override
  String get returnToClockTitle => '시계로 돌아가기';

  @override
  String get returnToClockAlways => '항상';

  @override
  String get returnToClockAfter2Minutes => '2분 후';

  @override
  String get returnToClockAfter1Hour => '1시간 후';

  @override
  String get returnToClockPressCrown => 'Digital Crown을 누를 때';

  @override
  String get returnToClockFooter =>
      '화면이 꺼진 후 열려 있는 앱에서 시계 페이스로 돌아가는 시점을 선택합니다.';

  @override
  String get generalAutoLaunchSection => '자동 실행';

  @override
  String get generalAutoLaunchAudioApps => '오디오 앱 자동 실행';

  @override
  String get generalAutoLaunchPhone => '전화 제어 자동 실행';

  @override
  String get generalFeaturesSection => '기능';

  @override
  String get generalNightstandMode => '탁상시계 모드';

  @override
  String get generalEnableScreenshots => '스크린샷 활성화';

  @override
  String get generalBackgroundAppRefresh => '백그라운드 앱 새로 고침';

  @override
  String get generalHandoff => 'Handoff 활성화';

  @override
  String get generalFocusSection => '집중 모드 및 방해금지';

  @override
  String get generalMirrorDnd => '방해금지 모드 미러링';

  @override
  String get generalWorkoutDnd => '운동 중 방해금지';

  @override
  String get generalUnitsSection => '단위 및 측정';

  @override
  String get generalTemperatureUnit => '온도';

  @override
  String get unitCelsius => '섭씨 (°C)';

  @override
  String get unitFahrenheit => '화씨 (°F)';

  @override
  String get generalMeasurementSystem => '측정 시스템';

  @override
  String get unitMetric => '미터법';

  @override
  String get unitUS => '미국';

  @override
  String get unitUK => '영국';

  @override
  String get watchClockTitle => '시계';

  @override
  String get clockWatchSettingsSection => '시계 설정';

  @override
  String get clockSpeakTime => '시간 말하기';

  @override
  String get clockSpeakTimeControlWithSilent => '무음 모드로 제어';

  @override
  String get clockSpeakTimeAlways => '항상 말하기';

  @override
  String get clockSpeakTimeCharacterVoice => '캐릭터 음성';

  @override
  String get clockChimes => '차임';

  @override
  String get clockChimesSchedule => '일정';

  @override
  String get clockChimesHourly => '매시간';

  @override
  String get clockChimesEvery30Minutes => '30분마다';

  @override
  String get clockChimesEvery15Minutes => '15분마다';

  @override
  String get clockChimesSound => '사운드';

  @override
  String get clockChimesBells => '종소리';

  @override
  String get clockChimesBirds => '새소리';

  @override
  String get clockTapticTime => '탭틱 시간';

  @override
  String get clockTapticTimeStyle => '탭틱 시간 스타일';

  @override
  String get clockTapticTimeDigits => '숫자';

  @override
  String get clockTapticTimeTerse => '간결하게';

  @override
  String get clockTapticTimeMorse => '모스 부호';

  @override
  String get clockTapticTimeSpeed => '탭틱 시간 속도';

  @override
  String get clockAndroidSyncSection => 'Android 시계 동기화';

  @override
  String get soundsHapticsTitle => '사운드 및 햅틱';

  @override
  String get soundsHapticsSection => '햅틱';

  @override
  String get soundsProminentHaptic => '뚜렷한 햅틱';

  @override
  String get soundsHapticsFooter =>
      '크라운 햅틱은 Digital Crown을 돌릴 때 촉각 피드백을 제공합니다. 뚜렷한 햅틱은 일반 알림 전에 추가 진동으로 미리 알려 줍니다.';

  @override
  String get soundsGesturesSection => '제스처 및 알림';

  @override
  String get soundsAudioControlTitle => 'Apple Watch에서 제어';

  @override
  String get soundsAudioControlNotice =>
      '무음 모드, 알림 음량 및 햅틱 알림 강도는 Apple Watch에서 직접 제어합니다. watchOS는 설정 동기화가 아닌 별도의 NanoAudioControl 프로토콜로 실시간 오디오 수준을 관리합니다.';

  @override
  String get gesturesTitle => '제스처';

  @override
  String get gesturesHandSection => '손 제스처';

  @override
  String get gesturesAllHandGestures => '모든 손 제스처';

  @override
  String get gesturesHandFooter => '더블 탭 및 손목 돌리기와 같은 한 손 watchOS 제스처를 활성화합니다.';

  @override
  String get gesturesDoubleTapPlayback => '재생';

  @override
  String get gesturesDoubleTapPlayPause => '재생 / 일시 정지';

  @override
  String get gesturesDoubleTapSkip => '건너뛰기';

  @override
  String get gesturesDoubleTapSmartStack => '스마트 스택';

  @override
  String get gesturesDoubleTapAdvance => '다음으로 이동';

  @override
  String get gesturesDoubleTapSelect => '선택';

  @override
  String get gesturesIgnoreVisionPro => 'Apple Vision Pro 착용 중 무시';

  @override
  String get gesturesDoubleTapFooter =>
      '검지와 엄지를 두 번 맞대어 미디어 재생을 제어하거나 스마트 스택을 탐색할 수 있습니다.';

  @override
  String get gesturesWristCoverSection => '손목 및 덮기';

  @override
  String get gesturesWristFlick => '손목 돌리기';

  @override
  String get gesturesWristCoverFooter =>
      '손목을 가볍게 돌려 알림과 타이머를 닫거나, 손바닥으로 화면을 덮어 알림 소리를 끌 수 있습니다.';

  @override
  String get accessibilityTitle => '손쉬운 사용';

  @override
  String get accessibilityVisionSection => '시각';

  @override
  String get accessibilityZoom => '확대/축소';

  @override
  String get accessibilityGrayscale => '흑백 음영';

  @override
  String get accessibilityReduceTransparency => '투명도 줄이기';

  @override
  String get accessibilityIncreaseContrast => '대비 증가';

  @override
  String get accessibilityOnOffLabels => '켬/끔 레이블';

  @override
  String get accessibilityButtonShapes => '버튼 모양';

  @override
  String get accessibilityMinimumBrightness => '최소 밝기';

  @override
  String get accessibilityVisionFooter =>
      '최소 밝기는 어두운 환경에서도 텍스트를 더 쉽게 읽을 수 있도록 화면의 최저 밝기 수준을 높입니다.';

  @override
  String get accessibilityMotionSection => '동작';

  @override
  String get accessibilityReduceMotion => '동작 줄이기';

  @override
  String get accessibilityAutoplayMessageEffects => '메시지 효과 자동 재생';

  @override
  String get accessibilityMotionFooter =>
      '동작 줄이기는 아이콘 시차 효과 및 앱 전환을 포함한 인터페이스 애니메이션을 줄입니다.';

  @override
  String get accessibilityHearingSection => '청각';

  @override
  String get accessibilityMonoAudio => '모노 오디오';

  @override
  String get accessibilityAudioBalance => '오디오 밸런스';

  @override
  String get accessibilityAudioBalanceLeftShort => '좌';

  @override
  String get accessibilityAudioBalanceRightShort => '우';

  @override
  String get accessibilityAudioBalanceCenter => '중앙';

  @override
  String accessibilityAudioBalanceLeft(int percent) {
    return '왼쪽 $percent%';
  }

  @override
  String accessibilityAudioBalanceRight(int percent) {
    return '오른쪽 $percent%';
  }

  @override
  String get accessibilityAudioBalanceFooter =>
      '모노 오디오로 좌우 채널을 하나로 합치거나, 좌우 스테레오 채널 간의 음량 밸런스를 조절할 수 있습니다.';

  @override
  String get accessibilityMotorSection => '신체 및 동작 제어';

  @override
  String get accessibilityAssistiveTouch => 'AssistiveTouch';

  @override
  String get accessibilityQuickActions => '빠른 동작';

  @override
  String get accessibilityQuickActionsWhenAssistiveTouch =>
      'AssistiveTouch가 켜져 있을 때';

  @override
  String get accessibilityQuickActionsOn => '켬';

  @override
  String get accessibilityQuickActionsOff => '끔';

  @override
  String get accessibilityMotorFooter =>
      'AssistiveTouch 및 빠른 동작을 사용하면 화면을 터치하지 않고도 Apple Watch를 탐색하고 알림에 응답할 수 있습니다.';

  @override
  String get privacySensorsTitle => '개인정보 보호 및 센서';

  @override
  String get privacyHeartSection => '심장 및 알림';

  @override
  String get privacyHighHrThreshold => '고심박수 임계값';

  @override
  String get privacyLowHrThreshold => '저심박수 임계값';

  @override
  String privacyHrBpmValue(int bpm) {
    return '$bpm BPM';
  }

  @override
  String get privacyIrregularRhythmNotifications => '불규칙한 박동 알림';

  @override
  String get privacyCardioFitnessNotifications => '심폐 피트니스 알림';

  @override
  String get privacyHeartFooter =>
      'Apple Watch는 비활동 상태에서 심박수가 선택한 임계값을 초과하거나 미만이 될 때, 또는 불규칙한 박동이나 낮은 심폐 피트니스가 감지될 때 알림을 보낼 수 있습니다.';

  @override
  String get privacyHealthSensorsSection => '건강 및 피트니스 센서';

  @override
  String get privacyFitnessTracking => '피트니스 추적';

  @override
  String get privacyTimeInDaylight => '일광 시간';

  @override
  String get privacyHealthSensorsFooter =>
      '센서는 건강 및 활동 지표를 기록하기 위해 신체 움직임, 수면 중 호흡수 및 주변 일광 노출 시간을 측정합니다.';

  @override
  String get privacyBloodOxygenMeasurements => '혈중 산소 측정';

  @override
  String get privacyBloodOxygenInSleep => '수면 집중 모드에서';

  @override
  String get privacyBloodOxygenInTheater => '극장 모드에서';

  @override
  String get privacyBloodOxygenFooter =>
      '수면 집중 모드 또는 극장 모드 중 백그라운드 혈중 산소 측정을 허용합니다. 어두운 곳에서는 센서의 밝은 빨간색 빛이 보일 수 있습니다.';

  @override
  String get privacyLockScreenSection => '잠금 화면 개인정보 보호';

  @override
  String get privacyShowComplicationsWhenLocked => '잠겨 있을 때 컴플리케이션 데이터 표시';

  @override
  String get privacyShowComplicationsLockedFooter =>
      '끄면 Apple Watch가 잠겨 있을 때 시계 페이스 컴플리케이션의 개인 데이터가 가려집니다.';

  @override
  String get updateTermsTitle => '이용 약관';

  @override
  String get updateReadTerms => '이용 약관 읽기';

  @override
  String get updateTermsAgree => '동의';

  @override
  String get updateTermsLoadFailed =>
      '업데이트 약관을 불러올 수 없습니다. 상태를 새로고침한 후 다시 시도하세요.';

  @override
  String get updateTermsReady => '다운로드하기 전에 아래에서 Apple 업데이트 약관을 검토하고 동의하세요.';

  @override
  String get updateTermsLegacyUnavailable =>
      'watchOS 5에는 워치 자체 소프트웨어 업데이트 메뉴가 없습니다. 여기에서 Apple 업데이트 약관을 불러오는 중입니다. 인터넷 연결을 확인한 뒤 상태 새로고침을 눌러 다시 시도하세요.';

  @override
  String get pingWatchTitle => 'Apple Watch 핑';

  @override
  String get pingWatchQueued => 'Apple Watch로 핑을 보냈습니다.';

  @override
  String get pingWatchFailed => 'Apple Watch에 핑을 보낼 수 없습니다.';

  @override
  String get restartWatchTitle => 'Apple Watch 재시동';

  @override
  String get restartWatchConfirmDetail =>
      '데이터를 지우지 않고 Apple Watch를 일반 재시동합니다. 연결 세션당 한 번만 요청할 수 있으며 시계 페이스를 편집하는 동안에는 사용할 수 없습니다.';

  @override
  String get restartWatchAction => '재시동';

  @override
  String get restartWatchQueued => '재시동을 요청했습니다. Apple Watch가 곧 재시동됩니다.';

  @override
  String get restartWatchRejected =>
      '재시동 요청이 거부되었습니다. 시계 페이스 편집이 끝날 때까지 기다리거나 다시 연결하세요.';

  @override
  String get restartWatchUnavailable => '지금은 재시동할 수 없습니다.';

  @override
  String get sysdiagnoseSectionTitle => '워치 Sysdiagnose';

  @override
  String get sysdiagnoseListArchives => '워치 Sysdiagnose 아카이브 목록';

  @override
  String get sysdiagnoseCollect => '워치 Sysdiagnose 수집';

  @override
  String get sysdiagnoseCollectConfirmTitle => '워치 Sysdiagnose를 수집하시겠습니까?';

  @override
  String get sysdiagnoseCollectConfirmDetail =>
      'Apple Watch에서 데이터를 지우지 않는 진단 수집을 시작합니다. 완료까지 몇 분이 소요됩니다.';

  @override
  String get sysdiagnoseCollectAction => '수집';

  @override
  String get sysdiagnoseRequestQueued => '요청이 대기열에 추가되었습니다. 워치 응답을 기다리는 중입니다.';

  @override
  String get sysdiagnoseRequestFailed => 'Sysdiagnose 요청을 보낼 수 없습니다.';

  @override
  String sysdiagnoseArchivesCount(int count) {
    String _temp0 = intl.Intl.pluralLogic(
      count,
      locale: localeName,
      other: 'Apple Watch에 아카이브 $count개',
      zero: 'Apple Watch에 Sysdiagnose 아카이브가 없습니다',
    );
    return '$_temp0';
  }

  @override
  String get clockNewAlarm => '새 워치 알람';

  @override
  String get clockEditAlarm => '워치 알람 편집';

  @override
  String get clockAlarmEditAction => '편집';

  @override
  String get clockAlarmDeleteAction => '삭제';

  @override
  String get clockAlarmSaveAction => '저장';

  @override
  String get clockRepeatNever => '안 함';

  @override
  String get clockRepeatEveryDay => '매일';

  @override
  String get clockRepeatWeekdays => '주중';

  @override
  String get clockRepeatWeekends => '주말';

  @override
  String get weekdayMonShort => '월';

  @override
  String get weekdayTueShort => '화';

  @override
  String get weekdayWedShort => '수';

  @override
  String get weekdayThuShort => '목';

  @override
  String get weekdayFriShort => '금';

  @override
  String get weekdaySatShort => '토';

  @override
  String get weekdaySunShort => '일';

  @override
  String get clockAppUnavailableDirectOk =>
      'Android 시계 미러링에는 AOSP 시계가 필요합니다. 워치 알람 및 타이머 직접 제어는 바로 사용할 수 있습니다.';

  @override
  String get clockRootRequiredDirectOk =>
      'Android 시계 미러링에는 루트 권한이 있는 Bridge 연결이 필요합니다. 워치 알람 및 타이머 직접 제어는 루트 없이 작동합니다.';

  @override
  String get wifiSecurityLabel => '보안';

  @override
  String get wifiSecurityWpa2 => 'WPA2';

  @override
  String get wifiSecurityWpa2Wpa3 => 'WPA2/3';

  @override
  String get wifiSecurityWpa3 => 'WPA3';

  @override
  String get wifiHiddenNetwork => '가려진 네트워크';

  @override
  String get healthConnectNewPermissionsHint => '허용할 수 있는 새 헬스 커넥트 권한이 있습니다.';

  @override
  String get desktopFacesConnectToLoad => '워치를 연결해 페이스를 불러오세요.';

  @override
  String get desktopFacesRefreshForComplete => '전체 모음을 불러오려면 새로 고치세요.';

  @override
  String get desktopFacesNoneReported => '설치된 페이스가 보고되지 않았습니다.';

  @override
  String get desktopFacesTapToSelect =>
      '페이스를 탭하여 현재 페이스로 설정하세요. 확인 표시는 워치 상태를 따릅니다.';

  @override
  String get desktopFacesRefresh => '페이스 새로 고침';

  @override
  String get desktopFacesAddMakesCurrent => '페이스를 추가하면 워치의 현재 페이스로 설정됩니다.';

  @override
  String get desktopFacesTemplatesLoadError => '페이스 템플릿을 불러올 수 없습니다.';

  @override
  String get installedAppsTitle => '설치된 앱';

  @override
  String get watchAppsSearchPlaceholder => '앱 검색';

  @override
  String get watchAppsUserSection => '설치된 앱';

  @override
  String get watchAppsBuiltInSection => '기본 Apple 앱';

  @override
  String get watchAppsAvailableBuiltInSection => '설치 가능한 기본 앱';

  @override
  String get watchAppsOfflineBanner =>
      '마지막 연결 시 캐시된 앱 목록을 표시하고 있습니다. 앱을 새로 고치거나 관리하려면 Apple Watch를 연결하세요.';

  @override
  String get watchAppsHydratingBanner => 'Apple Watch에서 설치된 앱을 동기화하는 중…';

  @override
  String get watchAppsConnectToLoad => '설치된 앱을 보려면 Apple Watch를 연결하세요.';

  @override
  String get watchAppsEmptyList => 'Apple Watch에서 보고된 앱이 없습니다.';

  @override
  String get watchAppsNoMatches => '일치하는 앱 없음';

  @override
  String get watchAppsInstallingPlaceholder => '설치 중…';

  @override
  String get watchAppsInstallButton => '설치';

  @override
  String get watchAppsUninstallButton => '앱 제거';

  @override
  String watchAppsUninstallConfirmTitle(String appName) {
    return '“$appName”을(를) 제거하시겠습니까?';
  }

  @override
  String watchAppsUninstallConfirmMessage(String appName) {
    return 'Apple Watch에서 “$appName” 및 해당 데이터가 제거됩니다.';
  }

  @override
  String get watchAppsUninstallConfirmAction => '제거';

  @override
  String get watchAppsDetailInfoSection => '앱 정보';

  @override
  String get watchAppsBundleIdLabel => '번들 ID';

  @override
  String get watchAppsVersionLabel => '버전';

  @override
  String get watchAppsTypeLabel => '유형';

  @override
  String get watchAppsTypeUser => '사용자 앱';

  @override
  String get watchAppsTypeSystem => '기본 Apple 앱';

  @override
  String get watchAppsTypeUnknown => '알 수 없음';

  @override
  String get watchAppsModeLabel => '모드';

  @override
  String get watchAppsModeWatchOnly => '워치 전용';

  @override
  String get watchAppsModeIndependent => '독립 실행';

  @override
  String get watchAppsModeDependent => '연동 앱 필요';

  @override
  String get watchAppsCompanionIdLabel => '연동 앱';

  @override
  String get watchAppsRemovabilityLabel => '제거 가능 여부';

  @override
  String get watchAppsRemovabilityAllowed => '제거 가능';

  @override
  String get watchAppsRemovabilityDisallowed => '제한됨';

  @override
  String get watchAppsRemovabilityNotPossible => '시스템 필수';

  @override
  String get watchAppsRemovabilityChecking =>
      'Apple Watch에서 이 앱의 제거 가능 여부를 확인하는 중입니다.';

  @override
  String get watchAppsOfflineCannotModify =>
      '앱을 제거하거나 설치하려면 Apple Watch를 연결하세요.';

  @override
  String get watchAppsCannotBeRemoved => '이 기본 앱은 watchOS에 필요하므로 제거할 수 없습니다.';

  @override
  String get watchAppsRemovalDisallowed =>
      '현재 Apple Watch에서 이 앱의 제거가 허용되지 않습니다.';

  @override
  String get watchAppsBetaTag => '베타';

  @override
  String get watchAppsProfileValidatedTag => '프로파일 확인됨';

  @override
  String get watchAppsStatusQueued => 'Apple Watch로 요청을 보냈습니다…';

  @override
  String get watchAppsStatusConfirmed => 'Apple Watch에서 확인되었습니다.';

  @override
  String get watchAppsStatusRejected => '요청이 거부되었습니다. 앱 목록을 새로 고친 후 다시 시도하세요.';

  @override
  String get watchAppsStatusFailed => 'Apple Watch에서 요청을 완료할 수 없었습니다.';

  @override
  String watchAppsStatusFailedCode(String code) {
    return 'Apple Watch에서 오류 $code을(를) 보고했습니다.';
  }

  @override
  String get watchAppsStatusUnavailable =>
      'Apple Watch를 사용할 수 없습니다. 연결을 확인한 후 다시 시도하세요.';

  @override
  String get watchAppsRefreshButton => '새로 고침';

  @override
  String watchStorageUsedOfCapacity(String used, String capacity) {
    return '$capacity 중 $used 사용됨';
  }

  @override
  String get watchStorageCalculatingBanner => 'Apple Watch 저장 공간 계산 중…';

  @override
  String get watchStorageOfflineBanner =>
      '마지막으로 저장된 저장 공간 정보를 표시하고 있습니다. 새로 고치거나 캐시를 비우려면 Apple Watch를 연결하세요.';

  @override
  String get watchStorageConnectToLoad =>
      '저장 공간 세부 정보를 보려면 Apple Watch를 연결하세요.';

  @override
  String get watchStorageAppsSection => '앱';

  @override
  String get watchStorageEmptyApps => 'Apple Watch에서 앱별 저장 공간 정보를 보고하지 않았습니다.';

  @override
  String get watchStorageAppBreakdownSection => '저장 공간 사용량';

  @override
  String get watchStorageAppSize => '앱 크기';

  @override
  String get watchStorageDocsAndData => '문서 및 데이터';

  @override
  String get watchStoragePurgeableCache => '정리 가능한 캐시';

  @override
  String get watchStorageVendorLabel => '개발자';

  @override
  String get watchStoragePurgeButton => '캐시 비우기';

  @override
  String watchStoragePurgeConfirmTitle(String appName) {
    return '“$appName” 캐시를 비우시겠습니까?';
  }

  @override
  String watchStoragePurgeConfirmMessage(String appName) {
    return 'Apple Watch에 “$appName”의 임시 캐시 파일을 지우도록 요청합니다. 앱과 계정 데이터는 그대로 유지됩니다.';
  }

  @override
  String get watchStoragePurgeConfirmAction => '캐시 비우기';

  @override
  String get watchStorageOfflineCannotPurge =>
      '캐시 데이터를 비우려면 Apple Watch를 연결하세요.';

  @override
  String get watchStoragePurgeNotSupported =>
      '이 앱은 watchOS에서 수동 캐시 비우기를 지원하지 않습니다.';

  @override
  String get watchStorageStatusQueued => 'Apple Watch로 요청을 보냈습니다…';

  @override
  String get watchStorageStatusConfirmed => 'Apple Watch에서 저장 공간 정보를 업데이트했습니다.';

  @override
  String get watchStorageStatusPurgeConfirmed =>
      'Apple Watch에서 캐시 비우기가 확인되었습니다.';

  @override
  String get watchStorageStatusRejected =>
      '요청이 거부되었습니다. 저장 공간 정보를 새로 고친 후 다시 시도하세요.';

  @override
  String get watchStorageStatusFailed => 'Apple Watch에서 저장 공간 요청을 완료할 수 없었습니다.';

  @override
  String get watchStorageStatusUnavailable =>
      'Apple Watch를 사용할 수 없습니다. 연결을 확인한 후 다시 시도하세요.';

  @override
  String watchStoragePurgeErrorBanner(String appName, String code) {
    return '$appName의 캐시를 비울 수 없습니다(오류 $code).';
  }

  @override
  String get watchStorageCategoryApps => '앱';

  @override
  String get watchStorageCategoryPhotos => '사진';

  @override
  String get watchStorageCategoryMedia => '미디어';

  @override
  String get watchStorageCategoryMessages => '메시지';

  @override
  String get watchStorageCategoryBooks => '도서';

  @override
  String get watchStorageCategoryMail => 'Mail';

  @override
  String get watchStorageCategoryCloud => 'iCloud';

  @override
  String get watchStorageCategorySystem => 'watchOS';

  @override
  String get watchStorageCategoryOther => '기타';

  @override
  String get watchStorageCategoryUsed => '사용됨';

  @override
  String get appLayoutFeature => '앱 레이아웃 및 환경설정';

  @override
  String get appStoreTitle => 'App Store';

  @override
  String get appStoreAutomaticDownloadsSection => '자동 다운로드';

  @override
  String get appStoreAutoDownloads => '자동 다운로드';

  @override
  String get appStoreAutoUpdates => '자동 업데이트';

  @override
  String get appStoreFooter =>
      '다른 기기에서 구입한 새 앱을 자동으로 다운로드하고 watchOS 앱 업데이트를 자동으로 설치합니다.';

  @override
  String get appStoreAccountNotReadyBanner =>
      '자동 다운로드 및 업데이트를 구성하려면 Apple Watch에서 App Store에 로그인하세요.';

  @override
  String get appStoreOfflineBanner =>
      '마지막으로 저장된 App Store 설정을 표시하고 있습니다. 변경하려면 Apple Watch를 연결하세요.';

  @override
  String get appStoreConnectToLoad => 'App Store 설정을 보려면 Apple Watch를 연결하세요.';

  @override
  String get appPrefsStatusQueued => 'Apple Watch에 환경설정 저장 중…';

  @override
  String get appPrefsStatusConfirmed => 'Apple Watch에 저장되었습니다.';

  @override
  String get appPrefsStatusRejected => 'Apple Watch에서 변경 사항이 거부되었습니다.';

  @override
  String get appPrefsStatusFailed => 'Apple Watch에서 환경설정을 적용할 수 없었습니다.';

  @override
  String get appPrefsStatusUnavailable => '이 환경설정을 업데이트하려면 Apple Watch를 연결하세요.';

  @override
  String get appPrefsOfflineBanner =>
      '마지막으로 저장된 환경설정을 표시하고 있습니다. 변경하려면 Apple Watch를 연결하세요.';

  @override
  String get appSwitcherHeader => '앱 전환기';

  @override
  String get appSwitcherFavorites => '즐겨찾기';

  @override
  String get appSwitcherRecents => '최근 사용';

  @override
  String get appSwitcherFooter => '앱 전환기에 즐겨찾는 앱을 표시할지 최근 사용한 앱을 표시할지 선택합니다.';

  @override
  String get appLayoutFavoritesHeader => '즐겨찾기 순서';

  @override
  String appLayoutFavoritesFooter(int count) {
    return '앱 전환기에 즐겨찾는 앱을 최대 $count개까지 고정할 수 있습니다.';
  }

  @override
  String get appLayoutFavoritesEmpty => 'Apple Watch에 설정된 즐겨찾는 앱이 없습니다.';

  @override
  String get appLayoutAddFavorite => '즐겨찾는 앱 추가';

  @override
  String get appLayoutArrangementHeader => '홈 화면 배치';

  @override
  String get appLayoutArrangementFooter =>
      'Apple Watch 격자 보기에 표시되는 앱 순서를 재정렬합니다.';

  @override
  String get appLayoutArrangementEmpty =>
      '홈 화면 앱 레이아웃을 불러오려면 Apple Watch를 연결하세요.';

  @override
  String get appLayoutMoveUp => '위로 이동';

  @override
  String get appLayoutMoveDown => '아래로 이동';

  @override
  String get appLayoutRemove => '제거';

  @override
  String get appPrefsSectionHeader => '앱 환경설정';

  @override
  String get appPrefsReturnToClock => '시계로 돌아가기';

  @override
  String get appPrefsReturnDefault => '기본값';

  @override
  String get appPrefsReturnAlwaysInSession => '세션 중 앱으로 돌아가기';

  @override
  String get appPrefsAlwaysOnHeader => '항상 표시 개인정보 보호';

  @override
  String get appPrefsHideAppData => '앱 데이터 가리기';

  @override
  String get appPrefsHideNotifications => '알림 가리기';

  @override
  String get appPrefsHideLiveActivities => '실시간 현황 가리기';

  @override
  String get appPrefsLiveActivitiesHeader => '실시간 현황';

  @override
  String get appPrefsAllowLiveActivities => '실시간 현황 허용';

  @override
  String get appPrefsAutoLaunchBehavior => '실시간 현황 자동 실행';

  @override
  String get appPrefsAutoLaunchOff => '끔';

  @override
  String get appPrefsAutoLaunchSmartStack => '스마트 스택';

  @override
  String get appPrefsAutoLaunchApp => '앱';

  @override
  String get appPrefsResetToDefault => '기본값으로 재설정';

  @override
  String get appPrefsNotificationsLink => '알림 설정';

  @override
  String get displayAlwaysOnPrivacyHeader => '항상 표시 기본 개인정보 보호';

  @override
  String get displayAlwaysOnPrivacyFooter =>
      '손목을 내렸을 때 앱 콘텐츠, 알림 또는 실시간 현황을 가립니다.';

  @override
  String get displayLiveActivitiesHeader => '실시간 현황 기본값';

  @override
  String get displayAutoLaunchLiveActivities => '실시간 현황 자동 실행';

  @override
  String get generalDepthAutoLaunchHeader => '수중 진입 시';

  @override
  String get generalDepthAutoLaunchBehavior => '앱 자동 실행';

  @override
  String get generalDepthBehaviorOff => '끔';

  @override
  String get generalDepthBehaviorSelectedApp => '선택한 앱';

  @override
  String get generalDepthBehaviorWatchFace => '시계 페이스';

  @override
  String get generalDepthThreshold => '실행 기준';

  @override
  String get generalDepthThresholdImmediate => '즉시';

  @override
  String get generalDepthThresholdOneMeter => '수심 1m에서';

  @override
  String get generalDepthSelectedApp => '선택한 앱';

  @override
  String get generalQuickSwitchHeader => '동작 버튼 빠른 전환';

  @override
  String get generalQuickSwitchEnabled => '빠른 전환';

  @override
  String get generalQuickSwitchFooter =>
      'Apple Watch Ultra에서 동작 버튼을 길게 눌러 활성화된 동작 간에 전환합니다.';

  @override
  String get watchAppInstallerFeature => '앱 설치 및 프로파일';

  @override
  String get watchAppInstallerTitle => 'Watch 앱 설치 (.ipa)';

  @override
  String get watchAppInstallerSectionHeader => '설치 및 프로파일';

  @override
  String get watchAppInstallerPickButton => '.ipa 패키지 선택';

  @override
  String get watchAppInstallerPickFooter =>
      'Apple Watch에 설치할 서명된 WatchKit .ipa 또는 .zip 아카이브(최대 128 MiB)를 선택하세요.';

  @override
  String get watchAppInstallerConnectRequired =>
      '서명된 WatchKit 앱을 설치하려면 Apple Watch를 연결하세요.';

  @override
  String get watchAppInstallerCancelButton => '설치 취소';

  @override
  String get watchAppInstallerStagePreparing => '패키지 준비 중…';

  @override
  String get watchAppInstallerStageUploading => '패키지 업로드 중…';

  @override
  String get watchAppInstallerStageFinalizing => '패키지 검증 중…';

  @override
  String get watchAppInstallerStageQueued => 'Apple Watch 대기열에 추가됨…';

  @override
  String get watchAppInstallerStageOpeningChannel => 'AppConduit 채널 여는 중…';

  @override
  String get watchAppInstallerStagePlaceholder => '앱 자리표시자 설치 중…';

  @override
  String get watchAppInstallerStageTransferring => 'Apple Watch로 앱 전송 중…';

  @override
  String get watchAppInstallerStageInstalling => 'Apple Watch에 설치 중…';

  @override
  String get watchAppInstallerStageCancelling => '설치 취소 중…';

  @override
  String get watchAppInstallerStageCompleted => 'Apple Watch에 설치되었습니다.';

  @override
  String get watchAppInstallerStageCancelled => '설치가 취소되었습니다.';

  @override
  String get watchAppInstallerStageFailed => '설치에 실패했습니다.';

  @override
  String get watchAppInstallerSummaryHeader => '패키지 요약';

  @override
  String get watchAppInstallerBundleIdLabel => '번들 ID';

  @override
  String get watchAppInstallerVersionLabel => '버전';

  @override
  String get watchAppInstallerUdidStatusLabel => '프로비저닝 프로파일';

  @override
  String get watchAppInstallerUdidMatched => 'Watch UDID 일치';

  @override
  String get watchAppInstallerUdidMismatch => 'Watch UDID 불일치';

  @override
  String get watchAppInstallerUdidEnterprise => '엔터프라이즈 프로파일';

  @override
  String get watchAppInstallerUdidUnchecked => 'UDID 미확인';

  @override
  String get watchAppInstallerUdidNone => '포함된 프로파일 없음';

  @override
  String watchAppInstallerErrorCode(String code) {
    return '오류 코드: $code';
  }

  @override
  String watchAppInstallerMisErrorCode(String code) {
    return 'MIS 오류: $code';
  }

  @override
  String get watchAppInstallerPackageTooLarge =>
      'Watch 앱 패키지가 128 MiB 제한을 초과합니다.';

  @override
  String get watchAppInstallerPackageInvalid => '선택한 Watch 앱 패키지를 읽을 수 없습니다.';

  @override
  String get watchProfilesTitle => '프로비저닝 프로파일';

  @override
  String get watchProfilesInstallButton => '.mobileprovision 설치';

  @override
  String get watchProfilesInstallFooter =>
      'Apple Watch 프로비저닝 프로파일(.mobileprovision, 최대 128 KiB)을 설치하거나 제거합니다.';

  @override
  String get watchProfilesConnectRequired =>
      '프로비저닝 프로파일을 보거나 관리하려면 Apple Watch를 연결하세요.';

  @override
  String get watchProfilesOfflineBanner =>
      '마지막으로 불러온 프로파일을 표시하고 있습니다. 설치하거나 제거하려면 Apple Watch를 연결하세요.';

  @override
  String get watchProfilesEmpty => 'Apple Watch에 설치된 프로비저닝 프로파일이 없습니다.';

  @override
  String get watchProfilesCountLabel => '설치된 프로파일';

  @override
  String get watchProfilesTeamLabel => '팀';

  @override
  String get watchProfilesAppIdLabel => '앱 ID';

  @override
  String get watchProfilesUuidLabel => 'UUID';

  @override
  String get watchProfilesExpiresLabel => '만료';

  @override
  String get watchProfilesExpiredBadge => '만료됨';

  @override
  String get watchProfilesEnterpriseBadge => '엔터프라이즈';

  @override
  String get watchProfilesRemoveButton => '제거';

  @override
  String get watchProfilesRemoveTitle => '프로비저닝 프로파일을 제거할까요?';

  @override
  String watchProfilesRemoveMessage(String name) {
    return 'Apple Watch에서 \"$name\"을(를) 제거할까요? 이 프로파일에 의존하는 서명된 앱이 더 이상 실행되지 않을 수 있습니다.';
  }

  @override
  String get watchProfilesStatusQueued => 'Apple Watch로 요청 전송 중…';

  @override
  String get watchProfilesStatusConfirmed => 'Apple Watch에서 업데이트되었습니다.';

  @override
  String get watchProfilesStatusRejected => 'Apple Watch에서 요청을 거부했습니다.';

  @override
  String get watchProfilesStatusFailed => 'Apple Watch에서 프로파일 작업을 완료하지 못했습니다.';

  @override
  String get watchProfilesStatusUnavailable =>
      '프로비저닝 프로파일을 관리하려면 Apple Watch를 연결하세요.';

  @override
  String get watchProfilesFileTooLarge => '프로비저닝 프로파일이 128 KiB 제한을 초과합니다.';

  @override
  String watchProfilesErrorDetail(String action, String code) {
    return '최근 오류($action): $code';
  }

  @override
  String get watchProfilesActionFetch => '가져오기';

  @override
  String get watchProfilesActionInstall => '설치';

  @override
  String get watchProfilesActionRemove => '제거';

  @override
  String watchProfilesErrorCodeWithMis(String code, String misCode) {
    return '$code (MIS 오류 $misCode)';
  }

  @override
  String get watchConnectivityFeature => 'WatchConnectivity 플러그인';

  @override
  String get watchConnectivityTitle => '플러그인 연결';

  @override
  String get watchConnectivitySectionHeader => '플러그인 브리지 (WatchConnectivity)';

  @override
  String get watchConnectivityStatusHeader => '데몬 상태';

  @override
  String get watchConnectivityDaemonReadyLabel => '워치 데몬 (wcd)';

  @override
  String get watchConnectivityDaemonReadyYes => '준비됨';

  @override
  String get watchConnectivityDaemonReadyNo => '준비되지 않음';

  @override
  String get watchConnectivityFirstUnlockLabel => '워치 잠금 해제';

  @override
  String get watchConnectivityFirstUnlockYes => '잠금 해제됨';

  @override
  String get watchConnectivityFirstUnlockNo => '잠김';

  @override
  String get watchConnectivityEndpointLabel => '로컬 플러그인 엔드포인트';

  @override
  String get watchConnectivityCopyEndpoint => '엔드포인트 복사';

  @override
  String get watchConnectivityCopiedNotice => '클립보드에 복사되었습니다.';

  @override
  String get watchConnectivityOfflineBanner =>
      'Apple Watch가 오프라인입니다. 로컬 플러그인 승인, 토큰 재발급 및 철회는 가능하며 다시 연결되면 자동으로 동기화됩니다.';

  @override
  String get watchConnectivityPairRequired =>
      'WatchConnectivity 플러그인을 관리하려면 Apple Watch를 페어링하세요.';

  @override
  String get watchConnectivityReachableHeader => '연결 가능한 워치 앱';

  @override
  String get watchConnectivityReachableBadge => '연결 가능';

  @override
  String get watchConnectivityDiscoveredHeader => '감지된 워치 앱';

  @override
  String get watchConnectivityDiscoveredFooter =>
      '컴패니언 플러그인과 통신을 시도한 타사 WatchKit 앱입니다.';

  @override
  String get watchConnectivityTransfersHeader => '진행 중인 전송';

  @override
  String get watchConnectivityTransferOutgoing => '보내는 중';

  @override
  String get watchConnectivityTransferIncoming => '받는 중';

  @override
  String get watchConnectivityTransferKindFile => '파일';

  @override
  String get watchConnectivityTransferKindUserInfo => '사용자 정보';

  @override
  String get watchConnectivityPendingHeader => '승인 대기 중인 Android 호출자';

  @override
  String get watchConnectivityPendingFooter =>
      'WatchConnectivityPluginService 연결을 시도한 Android 앱입니다. 승인을 눌러 서명 인증서를 확인하고 워치 앱을 지정하세요.';

  @override
  String get watchConnectivityBindingsHeader => '승인된 플러그인';

  @override
  String get watchConnectivityBindingsFooter =>
      '명시적으로 승인된 타사 앱만 WatchConnectivity 메시지, 컨텍스트, userInfo 및 파일을 주고받을 수 있습니다. Apple 시스템 번들 ID(com.apple.*)는 허용되지 않습니다.';

  @override
  String get watchConnectivityBindingsEmpty =>
      '이 Apple Watch에 승인된 플러그인이 아직 없습니다.';

  @override
  String watchConnectivityClientsConnected(int count) {
    return '$count개 연결됨';
  }

  @override
  String get watchConnectivityApproveButton => '플러그인 승인';

  @override
  String get watchConnectivityApproveAction => '승인';

  @override
  String get watchConnectivityRevokeButton => '철회';

  @override
  String get watchConnectivityRotateButton => '토큰 재발급';

  @override
  String get watchConnectivityRevokeTitle => '플러그인 권한을 철회할까요?';

  @override
  String watchConnectivityRevokeMessage(String name, String bundleId) {
    return '\"$name\"($bundleId) 권한을 철회할까요? 활성 플러그인 연결이 즉시 종료됩니다.';
  }

  @override
  String get watchConnectivityDialogTitle => '플러그인 승인';

  @override
  String get watchConnectivityPluginNameLabel => '플러그인 이름';

  @override
  String get watchConnectivityPluginNamePlaceholder => '내 데스크톱 플러그인';

  @override
  String get watchConnectivityDisplayNameLabel => '표시 이름 (선택 사항)';

  @override
  String get watchConnectivityAndroidPackageLabel => 'Android 패키지';

  @override
  String get watchConnectivityAndroidPackagePlaceholder =>
      'com.example.androidplugin';

  @override
  String get watchConnectivityCertSha256Label => '서명 인증서 SHA-256';

  @override
  String get watchConnectivityCertSha256Placeholder => '소문자 16진수 64자리';

  @override
  String get watchConnectivityWatchBundleLabel => '워치 앱 번들 ID';

  @override
  String get watchConnectivityWatchBundlePlaceholder =>
      'com.example.MyWatchApp';

  @override
  String get watchConnectivityValidationAppleReserved =>
      'Apple 시스템 번들 ID(com.apple.*)는 절대 허용되지 않습니다.';

  @override
  String get watchConnectivityValidationInvalidBundle =>
      '올바른 역방향 DNS 번들 ID를 입력하세요(예: com.example.MyApp).';

  @override
  String get watchConnectivityValidationInvalidName =>
      '플러그인 이름을 입력하세요(최대 80자).';

  @override
  String get watchConnectivityValidationInvalidDisplayName =>
      '표시 이름은 최대 120자까지 입력할 수 있습니다.';

  @override
  String get watchConnectivityValidationInvalidPackage =>
      '올바른 Android 패키지 이름을 입력하세요.';

  @override
  String get watchConnectivityValidationInvalidCert =>
      '64자리 소문자 SHA-256 16진수 값을 입력하세요.';

  @override
  String get watchConnectivityTokenDialogTitle => '일회용 플러그인 토큰';

  @override
  String get watchConnectivityTokenDialogMessage =>
      '지금 이 클라이언트 토큰을 복사하세요. 평문으로 저장되지 않으며 이 창을 닫으면 다시 볼 수 없습니다.';

  @override
  String get watchConnectivityCopyToken => '토큰 복사';

  @override
  String get watchConnectivityStatusApproved => '플러그인이 승인되었습니다.';

  @override
  String get watchConnectivityStatusRevoked => '플러그인 권한이 철회되었습니다.';

  @override
  String get watchConnectivityStatusRotated => '플러그인 토큰이 재발급되었습니다.';

  @override
  String get watchConnectivityStatusRejected => '요청이 거부되었습니다.';

  @override
  String get watchConnectivityStatusUnavailable =>
      'WatchConnectivity 관리를 사용할 수 없습니다.';

  @override
  String get appleAccountTitle => 'Apple 계정';

  @override
  String get appleAccountSignedInBadge => '로그인됨';

  @override
  String get appleAccountSignedOutBadge => '로그인 안 됨';

  @override
  String get appleAccountActionRequiredBadge => '조치 필요';

  @override
  String get appleAccountCompanionSection => '컴패니언 Apple 계정';

  @override
  String get appleAccountCompanionFooter =>
      '자격 증명은 로컬 암호화 볼트에 보관되며 로그나 앱 설정에 저장되지 않습니다.';

  @override
  String get appleAccountStatusRow => '상태';

  @override
  String get appleAccountAuthTypeRow => '인증 방식';

  @override
  String get appleAccountAnisetteModeLabel => 'Anisette 소스';

  @override
  String get appleAccountAnisetteWatchHardware => '워치 하드웨어';

  @override
  String get appleAccountAnisetteCompanionProxied => '컴패니언 서버';

  @override
  String get appleAccountAnisetteUrlLabel => 'Anisette 서버 URL';

  @override
  String get appleAccountAnisetteUrlPlaceholder =>
      'https://anisette.example.com';

  @override
  String get appleAccountAnisetteUrlInvalid =>
      '올바른 HTTPS URL을 입력하세요(예: https://anisette.example.com).';

  @override
  String get appleAccountWatchRequiredForHardwareAnisette =>
      '워치 하드웨어 Anisette로 로그인하려면 Apple Watch를 연결하거나 컴패니언 서버로 전환하세요.';

  @override
  String get appleAccountEmailLabel => 'Apple 계정';

  @override
  String get appleAccountEmailPlaceholder => 'name@example.com';

  @override
  String get appleAccountPasswordLabel => '암호';

  @override
  String get appleAccountPasswordPlaceholder => '필수';

  @override
  String get appleAccountSignInButton => '로그인';

  @override
  String get appleAccountSigningIn => '로그인 중…';

  @override
  String get appleAccountVerifyingTwoFactor => '이중 인증 코드 확인 중…';

  @override
  String get appleAccountTokenReadinessSection => '볼트 토큰 준비 상태';

  @override
  String get appleAccountTokenMediaPurchases => '미디어 및 구입 항목';

  @override
  String get appleAccountTokenICloud => 'iCloud';

  @override
  String get appleAccountTokenPassbook => 'Apple Pay (Passbook)';

  @override
  String get appleAccountTokenReady => '준비됨';

  @override
  String get appleAccountTokenMissing => '없음';

  @override
  String get appleAccountSignOutButton => '로그아웃';

  @override
  String get appleAccountSignOutDialogTitle => 'Apple 계정에서 로그아웃하시겠습니까?';

  @override
  String get appleAccountSignOutDialogMessage =>
      '이 기기에 저장된 Apple 계정 토큰이 삭제됩니다.';

  @override
  String get appleAccountSignOutAlsoRemoveFromWatch =>
      'Apple Watch에 동기화된 계정도 함께 제거';

  @override
  String get appleAccountTwoFactorTitle => '이중 인증';

  @override
  String get appleAccountTwoFactorTrustedDeviceMessage =>
      '신뢰하는 Apple 기기에 표시된 6자리 확인 코드를 입력하세요.';

  @override
  String appleAccountTwoFactorSmsMessage(String phone) {
    return '$phone(으)로 문자 발송된 6자리 확인 코드를 입력하세요.';
  }

  @override
  String get appleAccountTwoFactorCodePlaceholder => '6자리 코드';

  @override
  String get appleAccountTwoFactorVerifyButton => '확인';

  @override
  String get appleAccountTwoFactorResendPush => '신뢰하는 기기로 다시 보내기';

  @override
  String get appleAccountTwoFactorUseSms => 'SMS로 코드 받기';

  @override
  String get appleAccountTwoFactorSelectPhoneTitle => '신뢰하는 전화번호 선택';

  @override
  String get appleAccountTwoFactorInvalidCode => '확인 코드가 올바르지 않습니다. 다시 시도하세요.';

  @override
  String get appleAccountTwoFactorCodeMustBeSixDigits => '6자리 숫자 코드를 입력하세요.';

  @override
  String get appleAccountEnterTwoFactorCode => '확인 코드 입력';

  @override
  String get appleAccountWatchSection => 'Apple Watch 계정';

  @override
  String get appleAccountWatchConnectHint =>
      '워치의 계정을 보거나 동기화하려면 Apple Watch를 연결하세요.';

  @override
  String get appleAccountICloudRow => 'iCloud';

  @override
  String get appleAccountMediaPurchasesRow => '미디어 및 구입 항목';

  @override
  String get appleAccountWatchPresent => '로그인됨';

  @override
  String get appleAccountWatchNotSignedIn => '로그인 안 됨';

  @override
  String get appleAccountWatchHardwareSection => '워치 하드웨어 준비 상태';

  @override
  String get appleAccountWatchAkDeviceRow => '워치 식별 정보';

  @override
  String get appleAccountWatchHardwareAnisetteRow => '하드웨어 Anisette';

  @override
  String get appleAccountWatchAnisetteOnDemand => '요청 시';

  @override
  String get appleAccountWatchAnisetteUnlockWatch => '워치 잠금 해제';

  @override
  String get appleAccountRefreshWatchAccounts => '워치 계정 새로고침';

  @override
  String get appleAccountSyncMediaButton => '미디어 및 구입 항목 동기화';

  @override
  String get appleAccountSyncICloudButton => 'iCloud 동기화';

  @override
  String get appleAccountRemoveFromWatchButton => '워치에서 제거';

  @override
  String get appleAccountRemoveDialogTitle => 'Apple Watch에서 계정을 제거하시겠습니까?';

  @override
  String get appleAccountRemoveMediaAction => '미디어 및 구입 항목 제거';

  @override
  String get appleAccountRemoveICloudAction => 'iCloud 제거';

  @override
  String get appleAccountRawPasswordDialogTitle => '일회용 암호 필요';

  @override
  String get appleAccountRawPasswordDialogMessage =>
      '볼트에 암호 없는 iCloud 토큰(PLT + idmsdata)이 없습니다. Apple Watch에 iCloud를 동기화하려면 Apple 계정 암호를 한 번 입력하세요. 암호는 저장되지 않습니다.';

  @override
  String get appleAccountSyncAction => '동기화';

  @override
  String appleAccountPromptBanner(String accountType) {
    return 'Apple Watch에서 $accountType 인증을 요청했습니다.';
  }

  @override
  String get appleAccountPromptRespondButton => '응답';

  @override
  String get appleAccountPromptDialogTitle => '워치 계정 요청 응답';

  @override
  String get appleAccountPromptDialogMessage =>
      'Apple Watch에서 요청한 일회용 자격 증명을 입력하세요. 저장되지 않습니다.';

  @override
  String get appleAccountPromptCredentialPlaceholder => '암호 또는 확인 코드';

  @override
  String get appleAccountPromptSubmitButton => '보내기';

  @override
  String get appleAccountSyncStateSyncing => 'Apple 계정을 Apple Watch와 동기화하는 중…';

  @override
  String get appleAccountSyncStateSynced => 'Apple 계정이 Apple Watch에 동기화되었습니다.';

  @override
  String appleAccountSyncStateFailed(String reason) {
    return '워치 계정 동기화에 실패했습니다($reason).';
  }

  @override
  String appleAccountErrorBanner(String code) {
    return 'Apple 계정 오류: $code';
  }

  @override
  String get appleAccountCommandQueued => '요청을 보냈습니다.';

  @override
  String appleAccountCommandRejected(String code) {
    return '요청이 거부되었습니다($code).';
  }

  @override
  String get appleAccountCommandUnavailable => 'Apple 계정 서비스를 사용할 수 없습니다.';

  @override
  String get walletAndApplePayTitle => '지갑 및 Apple Pay';

  @override
  String get walletPassesSectionTitle => '지갑 패스 (.pkpass)';

  @override
  String get walletPassesSectionFooter =>
      '새로 고침은 워치 지갑 동기화 기준선을 설정하며, 현재 세션에서 동기화된 패스와 Apple Watch에서 보고한 업데이트를 표시합니다.';

  @override
  String get walletImportPassButton => '.pkpass 가져오기';

  @override
  String get walletRefreshButton => '새로 고침';

  @override
  String get walletConnectToSyncHint =>
      '.pkpass 패스를 동기화하려면 Apple Watch를 연결하세요.';

  @override
  String get walletNoPassesSynced => '이 세션에서 아직 동기화된 패스가 없습니다.';

  @override
  String get walletSyncPhaseIdle => '대기 중';

  @override
  String get walletSyncPhaseReconciling => '기준선 조정 중…';

  @override
  String get walletSyncPhasePushing => '패스 동기화 중…';

  @override
  String get walletSyncPhaseRemoving => '패스 제거 중…';

  @override
  String get walletSyncPhaseSynced => '동기화됨';

  @override
  String get walletSyncPhaseError => '동기화 오류';

  @override
  String get walletBaselineReconciled => '기준선 동기화됨';

  @override
  String get walletBaselineNotReconciled => '기준선 대기 중';

  @override
  String walletUploadingPass(String fileName, int percent) {
    return '$fileName 업로드 중 ($percent%)…';
  }

  @override
  String walletTransferProgress(int percent) {
    return 'Apple Watch로 동기화 중 ($percent%)…';
  }

  @override
  String get walletPassStyleBoardingPass => '탑승권';

  @override
  String get walletPassStyleCoupon => '쿠폰';

  @override
  String get walletPassStyleEventTicket => '이벤트 티켓';

  @override
  String get walletPassStyleStoreCard => '매장 카드';

  @override
  String get walletPassStyleGeneric => '패스';

  @override
  String get walletBadgeNfc => 'NFC';

  @override
  String get walletBadgeBarcode => '바코드';

  @override
  String walletPassExpires(String date) {
    return '만료: $date';
  }

  @override
  String get walletPassRemoveButton => '제거';

  @override
  String get walletPassRemoveDialogTitle => 'Apple Watch에서 패스를 제거할까요?';

  @override
  String walletPassRemoveDialogMessage(String passName) {
    return 'Apple Watch의 Apple 지갑에서 \"$passName\"을(를) 제거할까요?';
  }

  @override
  String get walletCommandQueued => '지갑 요청을 보냈습니다.';

  @override
  String walletCommandRejected(String code) {
    return '지갑 요청이 거부되었습니다($code).';
  }

  @override
  String get walletCommandUnavailable => '지갑 서비스를 사용할 수 없습니다.';

  @override
  String get walletRateLimitedBanner => '준비 상태를 다시 확인하기 전에 몇 초 기다려 주세요.';

  @override
  String get walletReadinessSectionTitle => '독립 실행형 Apple Pay 준비 상태';

  @override
  String get walletReadinessSectionFooter =>
      '결제 카드는 Apple Watch의 하드웨어 Secure Element에 저장되며 워치에서 직접 등록해야 합니다.';

  @override
  String get walletReadinessAppleAccountRow => 'Apple 계정 및 지갑 인증';

  @override
  String get walletReadinessAppleAccountReady => '준비됨 (지갑 인증)';

  @override
  String get walletReadinessAppleAccountSignedInNoAuth => '로그인됨 · 지갑 토큰 없음';

  @override
  String get walletReadinessAppleAccountNotSignedIn => '로그인되지 않음';

  @override
  String get walletReadinessPasscodeRow => '워치 암호';

  @override
  String get walletReadinessPasscodeSetUnlocked => '설정됨 · 잠금 해제됨';

  @override
  String get walletReadinessPasscodeSetLocked => '설정됨 · 잠김';

  @override
  String get walletReadinessPasscodeNotSet => '설정되지 않음 (필수)';

  @override
  String get walletReadinessPasscodeUnknown => '확인하려면 워치 연결';

  @override
  String get walletReadinessRelayRow => '워치 인터넷 릴레이';

  @override
  String walletReadinessRelayActive(int flows) {
    return '활성 ($flows개 흐름)';
  }

  @override
  String get walletReadinessRelayLegacyS3 => '레거시 S3 연결';

  @override
  String get walletReadinessRelayStandby => '대기';

  @override
  String get walletReadinessRelayOffline => '워치 오프라인';

  @override
  String get walletReadinessApplePayEndpointsRow => 'Apple Pay 및 APNs 서버';

  @override
  String get walletReadinessAppStoreEndpointsRow => 'App Store Bag 및 CDN 서버';

  @override
  String get walletReadinessEndpointsReachable => '연결 가능';

  @override
  String get walletReadinessEndpointsDegraded => '일부 연결 가능';

  @override
  String get walletReadinessEndpointsUnreachable => '연결 불가';

  @override
  String get walletReadinessEndpointsNotChecked => '아직 확인되지 않음';

  @override
  String get walletReadinessCheckButton => '준비 상태 확인';

  @override
  String get walletReadinessViaSocks => 'SOCKS5 프록시 경유';

  @override
  String get walletAddCardGuideTitle => 'Apple Watch에서 카드 추가 방법';

  @override
  String get walletAddCardGuideSteps =>
      '1. Apple 계정에 로그인하고 iCloud를 Apple Watch에 동기화하세요.\n2. 워치 암호가 설정되어 있고 잠금이 해제되어 있는지 확인하세요.\n3. Apple Watch에서 지갑 앱을 열고 카드 추가(+)를 탭한 뒤 카드 정보를 입력하고 워치에서 직접 은행 인증을 완료하세요.\n\n결제 카드는 워치의 하드웨어 Secure Element에 직접 등록됩니다.';

  @override
  String get appStoreReadinessSectionTitle => '워치 App Store 준비 상태';

  @override
  String get appStoreReadinessSectionFooter =>
      '미디어 및 구입 항목 계정 상태, 워치 인터넷 릴레이 및 Apple App Store 서버(bag.itunes.apple.com, is1-ssl.mzstatic.com)를 확인합니다.';

  @override
  String get appStoreReadinessAccountRow => '미디어 및 구입 항목 계정';

  @override
  String get appStoreReadinessAccountReady => '준비됨';

  @override
  String get appStoreReadinessAccountMissing => '로그인 필요';

  @override
  String get watchReadinessCommandQueued => '준비 상태 확인을 시작했습니다.';

  @override
  String get watchReadinessCommandUnavailable => '준비 상태 확인 서비스를 사용할 수 없습니다.';

  @override
  String watchReadinessCommandRejected(String code) {
    return '준비 상태 확인에 실패했습니다($code).';
  }

  @override
  String get appleAccountEmailRequired => 'Apple 계정 이메일을 입력하세요.';

  @override
  String get appleAccountPasswordRequired => 'Apple 계정 암호를 입력하세요.';

  @override
  String get walletPassFileTooLarge => '패스 파일 크기가 너무 큽니다(최대 8 MiB).';

  @override
  String get walletPassFileEmpty => '선택한 패스 파일이 비어 있습니다.';

  @override
  String get walletPassFileInvalid => '선택한 파일은 유효한 Apple 지갑 패스(.pkpass)가 아닙니다.';

  @override
  String get appleErrorWatchNotConnected => 'Apple Watch가 연결되어 있지 않습니다.';

  @override
  String get appleErrorSessionMismatch => '워치 세션이 변경되었습니다. 다시 시도하세요.';

  @override
  String get appleErrorInvalidAnisetteUrl =>
      '유효한 HTTPS Anisette 서버 URL을 입력하세요.';

  @override
  String get appleErrorRateLimited => '요청이 너무 많습니다. 잠시 후 다시 시도하세요.';

  @override
  String get appleErrorBusy => '다른 작업이 이미 진행 중입니다. 잠시 기다려 주세요.';

  @override
  String get appleErrorWalletSyncTimeout => 'Apple Watch와의 지갑 동기화 시간이 초과되었습니다.';

  @override
  String get appleErrorInvalidCredentials => 'Apple 계정 이메일 또는 암호가 올바르지 않습니다.';

  @override
  String get appleErrorNetworkFailed => '네트워크 요청에 실패했습니다. 연결을 확인하고 다시 시도하세요.';

  @override
  String get appStoreReadinessVaultOnly => '워치로 동기화 준비됨';

  @override
  String get appleAccountAuthTypeHsa2 => '이중 인증';

  @override
  String get appleAccountAuthTypeHsa1 => '2단계 확인';

  @override
  String get appleAccountAuthTypeSa => '표준 암호';

  @override
  String get appleAccountAuthTypeManaged => '관리형 Apple 계정';

  @override
  String get unlockWatchWithPhoneTitle => '이 휴대전화로 Apple Watch 잠금 해제';

  @override
  String get unlockWatchWithPhoneSubtitle =>
      '휴대전화의 잠금을 해제하면 착용 중인 Apple Watch도 자동으로 잠금 해제됩니다.';

  @override
  String get unlockWatchWithPhoneSetupPrompt =>
      '휴대전화로 잠금 해제 설정을 완료하려면 Apple Watch에서 암호를 입력하세요.';

  @override
  String get unlockWatchWithPhoneSetupFailed =>
      '휴대전화로 잠금 해제를 설정할 수 없습니다. Apple Watch에 암호가 설정되어 있는지 확인하고 가까이 둔 채 다시 시도하세요.';

  @override
  String get unlockWatchWhenWornTitle => '손목에 착용 시 잠금 해제';

  @override
  String get unlockWatchWhenWornSubtitle =>
      '휴대전화가 이미 잠금 해제된 상태에서 Apple Watch를 착용하면 잠금을 해제합니다.';

  @override
  String get unlockWatchSecurePhoneRequired =>
      'Apple Watch 잠금을 해제하려면 휴대전화에 화면 잠금(PIN, 패턴 또는 비밀번호)을 설정하세요.';

  @override
  String get unlockPhoneWithWatchTitle => 'Apple Watch로 이 휴대전화 잠금 해제';

  @override
  String get unlockPhoneWithWatchReset => '시계 잠금 해제 등록 재설정';

  @override
  String get unlockPhoneWithWatchResetConfirm =>
      '이 휴대전화의 시계 잠금 해제 등록이 초기화됩니다. Apple Watch의 페어링을 해제하지 않고 다시 등록할 수 있습니다.';

  @override
  String get unlockStatusConnectWatch => '계속하려면 페어링된 Apple Watch를 연결하세요.';

  @override
  String get unlockStatusNeedsPrivilege =>
      '휴대전화 잠금 해제에는 권한이 부여된 Bridge 모듈이 필요합니다.';

  @override
  String get unlockStatusUnsupportedAndroid =>
      'Apple Watch로 휴대전화 잠금 해제를 사용하려면 Android 14 이상이 필요합니다.';

  @override
  String get unlockStatusCredentialCancelled =>
      '휴대전화 인증이 취소되었습니다. 계속하려면 PIN, 패턴 또는 비밀번호를 확인하세요.';

  @override
  String get unlockStatusFailed =>
      '인증에 실패했습니다. 잠금 해제된 Apple Watch를 착용하고 가까이 둔 채 다시 시도하세요.';

  @override
  String get unlockStatusActive => '활성';

  @override
  String get unlockStatusSetupPending => 'Apple Watch 암호 입력 대기 중…';

  @override
  String get unlockStatusPhoneCredentialRequired =>
      '시계 잠금 해제를 준비하려면 PIN, 패턴 또는 비밀번호로 휴대전화를 한 번 잠금 해제하세요.';

  @override
  String get clockAlarmSnoozeNote =>
      'Apple Watch에서 다시 알림 또는 중단을 탭하면 휴대전화에서 울리는 알람에도 반영됩니다. Apple Watch의 기본 다시 알림 간격은 9분입니다.';

  @override
  String get weatherLocationsTitle => '날씨 도시';

  @override
  String get weatherLocationsDescription =>
      '이 저장된 도시 목록은 Apple Watch 날씨 앱으로 전송됩니다. 일기예보는 워치가 Apple에서 직접 가져옵니다.';

  @override
  String get weatherNoCities => '아직 도시가 없습니다. 도시를 추가해 워치 목록을 만드세요.';

  @override
  String get weatherAddCity => '도시 추가';

  @override
  String get weatherEditCity => '도시 편집';

  @override
  String get weatherManualEntryHeader => '도시 정보';

  @override
  String get weatherCityName => '도시 이름';

  @override
  String get weatherCityTimeZone => '시간대';

  @override
  String get weatherCityTimeZoneHint => '예: America/Chicago';

  @override
  String get weatherCityLatitude => '위도';

  @override
  String get weatherCityLongitude => '경도';

  @override
  String get weatherCityInvalid =>
      '도시 이름, -90~90 사이의 위도, -180~180 사이의 경도, 올바른 IANA 시간대를 입력하세요.';

  @override
  String get weatherCityDuplicate => '동일한 좌표의 도시가 이미 목록에 있습니다.';

  @override
  String get weatherSaveCity => '저장';

  @override
  String weatherMoveCityUp(String name) {
    return '$name 위로 이동';
  }

  @override
  String weatherMoveCityDown(String name) {
    return '$name 아래로 이동';
  }

  @override
  String weatherDeleteCityAction(String name) {
    return '$name 삭제';
  }

  @override
  String get weatherDeleteAction => '삭제';

  @override
  String weatherDeleteCityTitle(String name) {
    return '$name을(를) 삭제할까요?';
  }

  @override
  String get weatherDeleteCityMessage => '다음에 도시 목록을 워치로 보내면 워치에서 제거됩니다.';

  @override
  String get weatherSendCities => 'Apple Watch로 보내기';

  @override
  String get weatherPushQueued => '도시 목록을 Apple Watch로 보내는 중…';

  @override
  String get weatherPushConfirmed =>
      '도시 목록이 Apple Watch에 전달되었습니다. 워치의 날씨 앱을 확인하세요.';

  @override
  String get weatherPushRejected =>
      '도시 목록이 거부되었습니다. 이름, 좌표, 중복 여부 및 IANA 시간대를 확인하세요.';

  @override
  String get weatherPushUnavailable => 'Apple Watch를 연결한 후 다시 시도하세요.';

  @override
  String get weatherPushFailed => '도시 목록을 Apple Watch로 전달하지 못했습니다.';

  @override
  String get weatherSaveFailed => '도시 목록을 저장하지 못했습니다.';

  @override
  String get weatherClearWatchTitle => '워치 도시 목록을 비울까요?';

  @override
  String get weatherClearWatchMessage =>
      '빈 도시 목록을 전송하며, 다음 동기화 후 워치 날씨 앱에 저장된 도시가 남지 않습니다.';

  @override
  String get weatherClearWatchAction => '워치 목록 비우기';

  @override
  String get weatherSearchCity => '오프라인 도시 카탈로그 검색';

  @override
  String get weatherSearchNoResults => '일치하는 도시가 없습니다.';

  @override
  String get weatherCityDataSource =>
      '100% 오프라인 도시 검색은 내장된 GeoNames 데이터(CC BY 4.0)를 사용하며 검색 기록은 기기 밖으로 전송되지 않습니다.';

  @override
  String updateErrorWithDomain(String domain, String code) {
    return '$domain (오류 $code)';
  }

  @override
  String updateErrorCode(String code) {
    return '업데이트 오류 $code';
  }

  @override
  String get updateErrorHintCatalogDownload =>
      'Apple Watch에서 Apple 업데이트 카탈로그를 다운로드하지 못했습니다. Apple Watch를 Wi-Fi에 연결하고 인터넷 연결을 확인한 후 다시 시도하세요.';

  @override
  String get updateErrorHintCompanionVersion =>
      '이 watchOS 업데이트를 설치하려면 더 최신 호환성 버전의 컴패니언이 필요합니다. Bridge 앱을 업데이트한 후 다시 시도하세요.';

  @override
  String get updateErrorHintMobileAssetNetwork =>
      '업데이트 다운로드가 중단되었거나 시간이 초과되었습니다. Apple Watch를 안정적인 Wi-Fi 네트워크에 연결하고 충전기에 올려둔 상태에서 다시 시도하세요.';

  @override
  String updateRebootingStatus(String version) {
    return 'watchOS $version 설치를 완료하기 위해 워치를 재시동하는 중입니다. 워치를 충전기에 올려두고 가까이에 두세요.';
  }

  @override
  String get updateResetCheckpoint => '초기화 후 업데이트 다시 확인';

  @override
  String get updateResetCheckpointTitle => '미확인 업데이트 상태를 초기화할까요?';

  @override
  String get updateResetCheckpointConfirm =>
      'Apple Watch에서 설치가 시작되지 않은 경우에만 계속하세요. 워치 화면에 Apple 로고나 설치 진행 링이 표시되고 있다면 누르지 마세요.';

  @override
  String get updateChecklist =>
      '업데이트 전 확인 사항: Apple Watch 배터리가 50% 이상인 상태로 충전기에 올려두고, 빠른 다운로드를 위해 워치를 Wi-Fi에 연결하며, 요청 시 워치 잠금을 해제하세요.';
}
