// ignore: unused_import
import 'package:intl/intl.dart' as intl;
import 'app_localizations.dart';

// ignore_for_file: type=lint

/// The translations for Russian (`ru`).
class AppLocalizationsRu extends AppLocalizations {
  AppLocalizationsRu([String locale = 'ru']) : super(locale);

  @override
  String get notificationImages => 'Изображения и стикеры';

  @override
  String get nowPlayingEnabled => 'Управление воспроизведением';

  @override
  String get weatherMapsCompass => 'Погода, Карты и Компас';

  @override
  String get bluetoothAdapter => 'Адаптер Bluetooth';

  @override
  String get bluetoothController => 'Контроллер Bluetooth';

  @override
  String get refreshBluetoothAdapters => 'Обновить адаптеры';

  @override
  String get bluetoothAdaptersLoading => 'Поиск адаптеров Bluetooth…';

  @override
  String get bluetoothAdaptersEmpty =>
      'Адаптеры Bluetooth не найдены. Подключите адаптер и обновите список.';

  @override
  String get bluetoothAdapterChoiceHint =>
      'Выберите адаптер для часов. Выбор сохраняется для будущих подключений.';

  @override
  String get bluetoothAdapterDisconnectHint =>
      'Отключите часы перед сменой адаптера Bluetooth.';

  @override
  String get bluetoothAdapterMissing => 'Сохранённый адаптер недоступен';

  @override
  String get bluetoothAdapterMissingHint =>
      'Подключите сохранённый адаптер снова или выберите другой. Сопряжение с часами сохранено.';

  @override
  String get bluetoothAdapterDiscoveryFailed =>
      'Не удалось прочитать список адаптеров Bluetooth. Убедитесь, что BlueZ запущен, и обновите список.';

  @override
  String get bluetoothAdapterSaveFailed =>
      'Не удалось прочитать или сохранить настройки адаптера. Проверьте доступ к каталогу состояния приложения и повторите выбор.';

  @override
  String get bluetoothAdapterSaved => 'Адаптер Bluetooth сохранён.';

  @override
  String get opticalScanTitle => 'Создать пару с Apple Watch';

  @override
  String get opticalPairWithCamera => 'Навести камеру на часы';

  @override
  String get opticalScanHint =>
      'Держите анимацию сопряжения внутри рамки, затем нажмите «Сканировать». Не двигайте телефон во время считывания кода.';

  @override
  String get opticalScan => 'Сканировать';

  @override
  String get opticalNoMatch =>
      'Анимация сопряжения не распознана. Наведите камеру на экран часов и попробуйте снова.';

  @override
  String get opticalRecognizedTitle => 'Apple Watch найдены';

  @override
  String opticalRecognizedDetail(String name) {
    return 'Распознан код сопряжения для $name. Следующий шаг — аутентификация по Bluetooth.';
  }

  @override
  String opticalReplaceDetail(String name) {
    return 'Распознан код для $name. Часы должны ожидать новой пары. Предыдущее зашифрованное сопряжение будет сохранено в резервной копии перед заменой.';
  }

  @override
  String get opticalReplacePair => 'Заменить сохранённую пару';

  @override
  String get opticalStartPairing => 'Создать пару';

  @override
  String opticalAnalyzedFrames(int count) {
    return 'Проанализировано кадров: $count';
  }

  @override
  String get opticalPairingLab => 'Лаборатория оптического сопряжения';

  @override
  String get opticalCaptureHint =>
      'Удерживайте анимацию сопряжения в рамке. Захватите короткий образец для проверки декодера. После выхода с экрана образец удаляется.';

  @override
  String get opticalCameraError =>
      'Не удалось запустить камеру. Проверьте разрешение и попробуйте снова.';

  @override
  String opticalFrames(int count) {
    return 'Захвачено кадров: $count';
  }

  @override
  String get opticalCapture => 'Захватить образец';

  @override
  String get opticalRetry => 'Повторить';

  @override
  String get opticalStopCapture => 'Остановить захват';

  @override
  String get backendFeatures => 'Доступные функции';

  @override
  String get backendFeaturesHint =>
      'Доступность отражает сервисы, реализованные текущим бэкендом. Подключение не гарантирует поддержку всех функций, моделей и версий watchOS.';

  @override
  String get backendFeaturesUnknown =>
      'Сведения о доступных функциях ещё не получены от службы подключения.';

  @override
  String get featureNotSupported => 'Пока не поддерживается';

  @override
  String get phoneFindFeature => 'Поиск телефона';

  @override
  String get ok => 'ОК';

  @override
  String get rightWrist => 'Правое запястье';

  @override
  String get rotateScreen180 => 'Повернуть экран на 180°';

  @override
  String get message24Hourtime => '24-часовой формат';

  @override
  String get readyToConnect => 'Готово к подключению';

  @override
  String get workout => 'Тренировка';

  @override
  String get activity => 'Активность';

  @override
  String get heartRate => 'Пульс';

  @override
  String get music => 'Музыка';

  @override
  String get messages => 'Сообщения';

  @override
  String get phone => 'Телефон';

  @override
  String get weather => 'Погода';

  @override
  String get maps => 'Карты';

  @override
  String get battery => 'Аккумулятор';

  @override
  String get message72Bpm => '72 уд/мин';

  @override
  String get message21Sunny => '+21° Солнечно';

  @override
  String get compass => 'Компас';

  @override
  String get message124Se182M => '124° ЮВ • 182 м';

  @override
  String get outdoorRun => 'Бег на улице';

  @override
  String get nowPlaying => 'Сейчас играет';

  @override
  String get calendar => 'Календарь';

  @override
  String get meetingAt1930 => 'Встреча в 19:30';

  @override
  String get custom => 'Пользовательский';

  @override
  String get imported => 'Импортированные';

  @override
  String gb(String value0) {
    return '$value0 ГБ';
  }

  @override
  String mb(String value0) {
    return '$value0 МБ';
  }

  @override
  String kb(String value0) {
    return '$value0 КБ';
  }

  @override
  String b(String value0) {
    return '$value0 Б';
  }

  @override
  String get discover => 'Обзор';

  @override
  String get newInWatchos11 => 'WATCH COMPANION';

  @override
  String get appleWatchUltra2OnAndroid => 'Apple Watch Companion';

  @override
  String get syncNotificationsCallsWorkoutsAndWatchFacesWithYour =>
      'Подключите Apple Watch со смартфона или компьютера. Список сервисов вашего бэкенда можно посмотреть в «Доступных функциях».';

  @override
  String get guidesTips => 'СОВЕТЫ И РАЗДЕЛЫ';

  @override
  String get gesturesControls => 'Жесты и управление';

  @override
  String get doubleTapDigitalCrownAndActionButton =>
      'Двойное сжатие, Digital Crown и кнопка действия';

  @override
  String get notificationMirroring => 'Дублирование уведомлений';

  @override
  String get setUpSmsCallsAndMessagingApps =>
      'Выберите приложения для пересылки уведомлений на часы';

  @override
  String get resources => 'РЕСУРСЫ';

  @override
  String get halSupportDiagnostics => 'Диагностика и журнал Bridge';

  @override
  String get appleWatchUltra2Controls => 'Управление Apple Watch';

  @override
  String get useDoubleTapTheDigitalCrownAndTheOrange =>
      'Используйте двойное сжатие, колёсико Digital Crown и кнопку действия (на моделях Ultra).';

  @override
  String get essentialGestures => 'ОСНОВНЫЕ ЖЕСТЫ';

  @override
  String get doubleTap => 'Двойное сжатие';

  @override
  String get tapYourIndexFingerAndThumbTogetherTwiceTo =>
      'Дважды соедините большой и указательный пальцы, чтобы ответить на вызов, остановить таймер или открыть Смарт-стопку.';

  @override
  String get turnToScrollThroughListsAndZoomOrPress =>
      'Прокручивайте списки и масштабируйте или нажмите для возврата к циферблату.';

  @override
  String get orangeActionButton => 'Кнопка действия';

  @override
  String get startAWorkoutMarkAWaypointOrHoldTo =>
      'Запустите тренировку, поставьте путевую точку или удерживайте для включения сирены.';

  @override
  String get waterLock => 'Блокировка воды';

  @override
  String get preventsAccidentalTouchesInWaterUseTheDigitalCrown =>
      'Предотвращает случайные нажатия в воде. Удерживайте Digital Crown для разблокировки и удаления влаги.';

  @override
  String get faceGallery => 'Циферблаты';

  @override
  String get save => 'СОХРАНИТЬ';

  @override
  String get reset => 'Сбросить';

  @override
  String get nightMode => 'Ночной режим';

  @override
  String get bezelStyle => 'СТИЛЬ БЕЗЕЛЯ';

  @override
  String get seconds => 'Секунды';

  @override
  String get exportWatchfacePackage => 'Экспорт .watchface';

  @override
  String get cancel => 'Отмена';

  @override
  String get topSubdial => 'Верхний циферблат';

  @override
  String get topLeft => 'Верхний левый';

  @override
  String get topRight => 'Верхний правый';

  @override
  String get center => 'Центр';

  @override
  String get bottomLeft => 'Нижний левый';

  @override
  String get bottomRight => 'Нижний правый';

  @override
  String get bottomSubdial => 'Нижний циферблат';

  @override
  String get bezel => 'Безель';

  @override
  String get import => 'Импорт';

  @override
  String get myWatch => 'Мои часы';

  @override
  String get about => 'Об устройстве';

  @override
  String get general => 'Основные';

  @override
  String get name => 'Имя';

  @override
  String get model => 'Модель';

  @override
  String get modelNumber => 'Номер модели';

  @override
  String get watchCase => 'Корпус';

  @override
  String get watchosVersion => 'Версия watchOS';

  @override
  String get serialNumber => 'Серийный номер';

  @override
  String get networkAddresses => 'Сетевые адреса';

  @override
  String get wiFiAddress => 'Адрес Wi-Fi';

  @override
  String get storage => 'Хранилище';

  @override
  String get available => 'Доступно';

  @override
  String get songs => 'Песни';

  @override
  String get photos => 'Фотографии';

  @override
  String get userApps => 'Приложения';

  @override
  String get action => 'ДЕЙСТВИЕ';

  @override
  String get stopwatch => 'Секундомер';

  @override
  String get backtrack => 'Возврат по маршруту';

  @override
  String get flashlight => 'Фонарик';

  @override
  String get holdForSiren => 'Удержание для сирены';

  @override
  String version(String value0, String value1) {
    return '$value0 • Версия $value1';
  }

  @override
  String get brightness => 'ЯРКОСТЬ';

  @override
  String get textSize => 'РАЗМЕР ТЕКСТА';

  @override
  String get boldText => 'Жирный шрифт';

  @override
  String get wakeOnWristRaise => 'Активация при поднятии запястья';

  @override
  String get wakeDuration => 'Время активности экрана';

  @override
  String get fallDetection => 'ОБНАРУЖЕНИЕ ПАДЕНИЯ';

  @override
  String get crashDetection => 'ОБНАРУЖЕНИЕ ДТП';

  @override
  String get softwareUpdate => 'Обновление ПО';

  @override
  String get orientationTime => 'Ориентация и время';

  @override
  String get leftWrist => 'Левое запястье';

  @override
  String get notReceived => 'Не получено';

  @override
  String get backgroundAppRefresh => 'Обновление контента';

  @override
  String get on => 'Вкл.';

  @override
  String get off => 'Выкл.';

  @override
  String get airplaneMode => 'Авиарежим';

  @override
  String get activityHealth => 'Активность и здоровье';

  @override
  String get noHealthDataReceivedFromTheWatchYet =>
      'Данные о здоровье с часов ещё не получены.';

  @override
  String get watchMeasurements => 'ПОКАЗАТЕЛИ ЧАСОВ';

  @override
  String get bpm => 'уд/мин';

  @override
  String get steps => 'Шаги';

  @override
  String km(String value0) {
    return '$value0 км';
  }

  @override
  String get move => 'Подвижность';

  @override
  String kcal(String value0, String value1) {
    return '$value0 / $value1 ккал';
  }

  @override
  String get exercise => 'Упражнения';

  @override
  String min(String value0, String value1) {
    return '$value0 / $value1 мин';
  }

  @override
  String get stand => 'С разминкой';

  @override
  String hr(String value0, String value1) {
    return '$value0 / $value1 ч';
  }

  @override
  String get activityRings => 'КОЛЬЦА АКТИВНОСТИ';

  @override
  String get standReminders => 'Напоминания о разминке';

  @override
  String get remindsYouToStandAndMove10MinutesBefore =>
      'Напоминает встать и размяться за 10 минут до конца каждого часа.';

  @override
  String get dailyCoaching => 'Подсказки по цели';

  @override
  String get goalCompletions => 'Достижение целей';

  @override
  String get heartBreathing => 'ПУЛЬС И ДЫХАНИЕ';

  @override
  String get highHeartRateNotifications => 'Высокий пульс';

  @override
  String bpm2(String value0) {
    return '> $value0 уд/мин';
  }

  @override
  String get lowHeartRateNotifications => 'Низкий пульс';

  @override
  String bpm3(String value0) {
    return '< $value0 уд/мин';
  }

  @override
  String get bloodOxygen => 'Кислород в крови';

  @override
  String get sleepTracking => 'Отслеживание сна';

  @override
  String get allWatches => 'Все часы';

  @override
  String get connected => 'Подключены';

  @override
  String get disconnected => 'Отключены';

  @override
  String get notifications => 'Уведомления';

  @override
  String get installedOnAppleWatch => 'УСТАНОВЛЕНО НА APPLE WATCH';

  @override
  String get installed => 'Установлено';

  @override
  String get hidden => 'Скрыто';

  @override
  String get notificationIndicator => 'Индикатор уведомлений';

  @override
  String get notificationPrivacy => 'Конфиденциальность уведомлений';

  @override
  String get mirrorPhoneAlerts => 'ДУБЛИРОВАНИЕ УВЕДОМЛЕНИЙ';

  @override
  String get mail => 'Почта';

  @override
  String get sendTestNotification => 'Отправить тестовое уведомление';

  @override
  String get testMessage => 'Тестовое сообщение';

  @override
  String get unlockWithPhone => 'Разблокировка с телефоном';

  @override
  String get wristDetection => 'РАСПОЗНАВАНИЕ ЗАПЯСТЬЯ';

  @override
  String get checkingForUpdates => 'Проверка обновлений…';

  @override
  String get yourAppleWatchSoftwareIsUpToDate =>
      'Установлена актуальная версия ПО Apple Watch.';

  @override
  String get checkAgain => 'Проверить снова';

  @override
  String get alertVolume => 'ГРОМКОСТЬ СИГНАЛОВ';

  @override
  String get silentMode => 'Бесшумный режим';

  @override
  String get hapticAlerts => 'Тактильные сигналы';

  @override
  String get prominent => 'Ощутимый';

  @override
  String get crownHaptics => 'Тактильный отклик Crown';

  @override
  String get systemHaptics => 'Системные тактильные сигналы';

  @override
  String get coverToMute => 'Выключать звук прикрытием';

  @override
  String get watchStorage => 'ПАМЯТЬ ЧАСОВ';

  @override
  String get reclaimable => 'Освобождаемо';

  @override
  String get purgeableData => 'Очищаемые данные';

  @override
  String get watchContent => 'СОДЕРЖИМОЕ ЧАСОВ';

  @override
  String get pairAppleWatch => 'Создать пару с Apple Watch';

  @override
  String get alwaysOnDisplay => 'Всегда включённый дисплей';

  @override
  String get exclusiveAppleWatchUltraFacesWithACustomizableBezel =>
      'Фирменные циферблаты Apple Watch Ultra с настраиваемым безелем, ночным режимом и 8 расширениями.';

  @override
  String get modular => 'Модульный';

  @override
  String get largeInformationBlocksAndGraphsForDataAtA =>
      'Крупные инфоблоки и графики для быстрого просмотра данных.';

  @override
  String get classic => 'Классический';

  @override
  String get traditionalAnalogFacesWithRomanAndArabicNumerals =>
      'Традиционные аналоговые циферблаты с римскими и арабскими цифрами.';

  @override
  String get infographAstronomy => 'Инфограф и Астрономия';

  @override
  String get detailedAstronomicalAndWeatherDisplays =>
      'Подробные астрономические и погодные экраны.';

  @override
  String get activityNike => 'Активность и Nike';

  @override
  String get activityRingsWorkoutsAndSportsMetrics =>
      'Кольца активности, тренировки и спортивные показатели.';

  @override
  String get wayfinderAlpine => 'Путеводитель Альпы';

  @override
  String get wayfinderNightMode => 'Путеводитель Ночной';

  @override
  String get modularDuo => 'Модульный дуэт';

  @override
  String get modularMulticolor => 'Модульный разноцветный';

  @override
  String get california => 'Калифорния';

  @override
  String get californiaOcean => 'Калифорния Океан';

  @override
  String get chronographPro => 'Хронограф Про';

  @override
  String get infograph => 'Инфограф';

  @override
  String get solarDial => 'Солнечный циферблат';

  @override
  String get activityAnalog => 'Активность (стрелки)';

  @override
  String get modularUltra => 'Модульный Ultra';

  @override
  String get activityDigital => 'Активность (цифры)';

  @override
  String get collectionReceivedFromTheWatch => 'Коллекция получена от часов.';

  @override
  String get connectionChangedRefreshAgain =>
      'Состояние подключения изменилось. Обновите ещё раз.';

  @override
  String get waitingForTheWatchFaceCollection =>
      'Ожидание коллекции циферблатов с часов…';

  @override
  String get requestNotSentCheckTheConnection =>
      'Запрос не отправлен. Проверьте подключение.';

  @override
  String get newCollectionNotReceivedYetRefreshAgain =>
      'Обновлённая коллекция ещё не получена. Обновите ещё раз.';

  @override
  String get myFaces => 'Мои циферблаты';

  @override
  String myFacesCount(int count) {
    String _temp0 = intl.Intl.pluralLogic(
      count,
      locale: localeName,
      other: 'Мои циферблаты · $count',
      many: 'Мои циферблаты · $count',
      few: 'Мои циферблаты · $count',
      one: 'Мои циферблаты · 1',
      zero: 'Мои циферблаты · 0',
    );
    return '$_temp0';
  }

  @override
  String get collectionNotReceivedYet => 'Коллекция ещё не получена';

  @override
  String get partialCollectionReceived => 'Получена неполная коллекция';

  @override
  String get collectionIsEmpty => 'Коллекция пуста';

  @override
  String face(String value0) {
    return 'Циферблат $value0';
  }

  @override
  String get selectedOnWatch => 'Активен на часах';

  @override
  String get createCopy => 'Создать копию';

  @override
  String get refreshFromWatch => 'Обновить с часов';

  @override
  String get enable => 'Включить';

  @override
  String get disable => 'Выключить';

  @override
  String get commandSentWaitingForTheWatchResult =>
      'Команда отправлена. Ожидание ответа от часов…';

  @override
  String get commandNotSentCheckTheConnection =>
      'Команда не отправлена. Проверьте подключение.';

  @override
  String get watchSettings => 'НАСТРОЙКИ ЧАСОВ';

  @override
  String get valuesComeFromWatchMessagesNotReceivedMeansThe =>
      'Значения поступают из сообщений часов. «Не получено» означает, что часы ещё не передали настройку.';

  @override
  String get connectYourWatchToChangeSettings =>
      'Подключите часы для изменения настроек.';

  @override
  String get stopNotConfirmed => 'Остановка не подтверждена';

  @override
  String get couldNotOpenFlashlightPermission =>
      'Не удалось открыть запрос разрешения на фонарик';

  @override
  String get phoneServiceUnavailable => 'Служба поиска телефона недоступна';

  @override
  String get alertStatusIsStale => 'Статус сигнала устарел';

  @override
  String get flashlightIsOn => 'Фонарик включён';

  @override
  String get soundAndFlashlightAreOn => 'Звук и фонарик включены';

  @override
  String get soundAlertStarted => 'Звуковой сигнал включён';

  @override
  String get lastAlertDidNotStart => 'Последний сигнал не запустился';

  @override
  String get requestHadNoSoundOrFlashlight => 'Запрос был без звука и фонарика';

  @override
  String get alertStopped => 'Сигнал остановлен';

  @override
  String get noAlertIsRunning => 'Активный сигнал отсутствует';

  @override
  String get findPhoneFromWatch => 'Поиск телефона с часов';

  @override
  String get localApkTest => 'Локальный тест APK';

  @override
  String get stopping => 'Остановка…';

  @override
  String get stopAlert => 'Остановить сигнал';

  @override
  String get cameraPermissionIsRequiredToFindYourPhoneWith =>
      'Для мигания фонариком при поиске телефона требуется разрешение на камеру.';

  @override
  String get allowFlashlight => 'Разрешить фонарик';

  @override
  String get incline42 => 'УКЛОН 42°';

  @override
  String get north124 => 'СЕВЕР 124°';

  @override
  String get message182M => '182 М';

  @override
  String get activity2 => 'АКТИВНОСТЬ';

  @override
  String get message620800Kcal => '620 / 800 ККАЛ';

  @override
  String get today => 'СЕГОДНЯ';

  @override
  String get message1930Meeting => '19:30 ВСТРЕЧА';

  @override
  String get watchSync => 'Watch Sync';

  @override
  String get message72Bpm5Minago => '72 УД/МИН • 5 мин назад';

  @override
  String get theWatchHasNotRepliedYetRefreshAgain =>
      'Часы ещё не ответили. Попробуйте обновить снова.';

  @override
  String get dataUpdated => 'Данные обновлены';

  @override
  String get couldNotSendRequest => 'Не удалось отправить запрос';

  @override
  String get noWatchDataYet => 'Данных с часов пока нет';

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
  String get chargingUnknown => 'статус зарядки неизвестен';

  @override
  String get charging => 'заряжаются';

  @override
  String get notCharging => 'не заряжаются';

  @override
  String get battery2 => 'Заряд: —';

  @override
  String batteryReading(String value0, String value1, String value2) {
    return '$value0: $value1% · $value2';
  }

  @override
  String get noConnectionToWatch => 'Нет соединения с часами';

  @override
  String get waitingForWatchReply => 'Ожидание ответа часов…';

  @override
  String get refreshData => 'Обновить данные';

  @override
  String get updated => 'Обновлено';

  @override
  String get dataIsStale => 'Данные устарели';

  @override
  String get battery3 => 'Заряд';

  @override
  String get lastBattery => 'Последний заряд';

  @override
  String get live => 'ОНЛАЙН';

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
  String get wayfinder => 'Путеводитель';

  @override
  String get ultraModular => 'Модульный Ultra';

  @override
  String get ultraModularTrail => 'Модульный Ultra Trail';

  @override
  String get nikeBounceVolt => 'Nike Отскок Volt';

  @override
  String get appleMusic => 'Apple Music';

  @override
  String get appleAccount => 'Аккаунт Apple';

  @override
  String get watchConnection => 'Подключение часов';

  @override
  String get savedWatch => 'Сохранённые часы';

  @override
  String get noPairedWatch => 'Нет сопряжённых часов';

  @override
  String get noPairedWatchHint =>
      'Держите часы рядом и переведите их в режим сопряжения.';

  @override
  String get bridgeUnavailable => 'Bridge недоступен';

  @override
  String get bridgeUnavailableHint =>
      'Установите совместимый бэкенд Bridge для подключения часов.';

  @override
  String get identityLoading => 'Чтение сохранённой пары…';

  @override
  String get identityReadError =>
      'Сохранённая пара недоступна. Проверьте диагностику перед новым сопряжением.';

  @override
  String get connectWatch => 'Подключить';

  @override
  String get disconnectWatch => 'Отключить';

  @override
  String get connectionConnecting => 'Подключение…';

  @override
  String get connectionStopping => 'Отключение…';

  @override
  String get connectionPermissions => 'Разрешить доступ к Bluetooth';

  @override
  String get resumeWatchSetup => 'Продолжить настройку';

  @override
  String get finishWatchSetup => 'Завершить настройку';

  @override
  String get watchStillSettingUp => 'На часах всё ещё идёт настройка';

  @override
  String get resumeWatchSync => 'Возобновить синхронизацию';

  @override
  String get resumeWatchSyncHint =>
      'Используйте это только если часы ещё показывают экран настройки. Если виден циферблат — завершите настройку.';

  @override
  String get confirmWatchFace => 'Циферблат отображается';

  @override
  String get confirmWatchFaceHint =>
      'Подтвердите только после появления циферблата на часах. Текущая сессия настройки будет безопасно завершена.';

  @override
  String get confirmWatchFaceQuestion => 'На часах уже виден циферблат?';

  @override
  String get confirmWatchFaceDetail =>
      'Сохраняет обычный режим подключения для текущей активированной пары.';

  @override
  String get connectionRequestAccepted => 'Запрос принят. Ожидание часов…';

  @override
  String get connectionRequestRejected =>
      'Запрос отклонён. Проверьте подключение и диагностику.';

  @override
  String get connectionPermissionRequired =>
      'Предоставьте доступ к Bluetooth и повторите попытку.';

  @override
  String get connectionBusy =>
      'Операция подключения или настройки уже выполняется.';

  @override
  String get syncCurrentWifi => 'Передать текущую сеть Wi-Fi';

  @override
  String get wifiReceiptHint =>
      'Сеть поставлена в очередь на передачу. Проверьте «Настройки → Wi-Fi» на часах.';

  @override
  String get watchDiagnostics => 'Диагностика подключения';

  @override
  String get bridgeJournal => 'Журнал Bridge';

  @override
  String get copyBridgeJournal => 'Копировать';

  @override
  String get journalCopied => 'Журнал скопирован';

  @override
  String get advancedConnectionTools => 'Расширенные инструменты';

  @override
  String get stockBondAudit => 'Аудит системной связки Bluetooth';

  @override
  String get stockBondImport => 'Импорт системной связки Bluetooth';

  @override
  String get stockIdentityAlignment => 'Выравнивание системного идентификатора';

  @override
  String get stockReconnectProbe => 'Проверка системного переподключения';

  @override
  String get advancedToolHint =>
      'Для этих инструментов подключение должно быть остановлено, а системный Bluetooth — выключен.';

  @override
  String get advancedToolQuestion => 'Запустить инструмент?';

  @override
  String get advancedToolDetail =>
      'Перед выполнением бэкенд проверяет сохранённую пару и состояние Bluetooth.';

  @override
  String get pairingDiscovering => 'Поиск часов…';

  @override
  String get pairingConnecting => 'Подключение к найденным часам…';

  @override
  String get pairingSecurity => 'Установка защищённой пары…';

  @override
  String get pairingActivation => 'Активация в Apple…';

  @override
  String get pairingIds => 'Подключение сервисов часов…';

  @override
  String get pairingRegistry => 'Чтение конфигурации часов…';

  @override
  String get pairingConfiguring => 'Применение настроек часов…';

  @override
  String get pairingActivated => 'Часы активированы';

  @override
  String get pairingCheckWatch =>
      'Начальная синхронизация отправлена. Проверьте часы.';

  @override
  String get pairingVerifyReconnect =>
      'Настройка часов обнаружена. Проверка подключения…';

  @override
  String get pairingPaused => 'Сессия настройки остановлена';

  @override
  String get watchActivatedHint =>
      'Активация завершена. Нажмите ниже, когда на часах появится циферблат.';

  @override
  String get confirmWatchFaceActiveDetail =>
      'Безопасно завершит сессию настройки и сохранит обычный режим подключения.';

  @override
  String get pairingSync => 'Синхронизация настройки часов…';

  @override
  String get pairingVerified => 'Настройка часов завершена';

  @override
  String get pairingFailed =>
      'Сессия настройки завершилась с ошибкой. Проверьте журнал.';

  @override
  String get pairingIdle => 'Активной сессии настройки нет.';

  @override
  String get pairingStarting => 'Запуск сессии с часами…';

  @override
  String get pairingPinHint => 'Введите 6-значный код с экрана часов.';

  @override
  String get pairingCheckingCode => 'Проверка кода часов…';

  @override
  String get pairingCodeVerifiedBondPending =>
      'Код проверен. Создание системной Bluetooth-связки пока недоступно в этой сборке.';

  @override
  String get macosPairingBootstrapRestricted =>
      'macOS ограничивает Bluetooth-канал, необходимый для сопряжения часов. Подробности в диагностике.';

  @override
  String get windowsPairingBootstrapRestricted =>
      'Поиск и подключение Bluetooth доступны, но Windows не предоставляет канал для первичного сопряжения в этой сборке.';

  @override
  String get windowsRawHciRequired =>
      'Для полного сопряжения нужен встроенный протокольный рантайм и подписанный UsbDk 1.0.21 (1.0.22 заблокирован из-за BSOD). Выберите USB-адаптер Bluetooth.';

  @override
  String get sendWatchPin => 'Отправить код';

  @override
  String get pairingCodeOnlyHint =>
      'На этом компьютере сопряжение выполняется по 6-значному коду на экране часов.';

  @override
  String get findNearbyWatch => 'Найти часы';

  @override
  String get bluetoothLinkConnected => 'Соединение Bluetooth установлено';

  @override
  String get watchPairingUnavailable =>
      'Сервисы сопряжения на этой платформе пока недоступны.';

  @override
  String get activationOwnerInput => 'Apple требует подтверждения владельца';

  @override
  String get activationCredentialsHint =>
      'Учётные данные отправляются напрямую в сервис активации Apple и не сохраняются приложением.';

  @override
  String get submitActivation => 'Продолжить активацию';

  @override
  String get retryActivation => 'Повторить активацию';

  @override
  String get stopSetup => 'Остановить настройку';

  @override
  String get pairedIdentity => 'ID пары';

  @override
  String get hardwareIdentity => 'Модель (идентификатор)';

  @override
  String get systemBuild => 'Сборка системы';

  @override
  String get pendingWatchSetup =>
      'Для этой сохранённой пары настройка не завершена.';

  @override
  String get oneWatchBackend =>
      'Сейчас бэкенд хранит одну пару. Сохранённая пара остаётся при отключении.';

  @override
  String get chooseDiscoveredWatch =>
      'Выберите обнаруженные рядом часы. Показываются только поддерживаемые объявления.';

  @override
  String get desktopCoreUnavailable =>
      'Не удалось запустить службу подключения. Подробности в диагностике.';

  @override
  String get manageWatchFaces => 'Управление циферблатами';

  @override
  String get nativeFaceChangesConfirmed => 'Изменения подтверждены часами.';

  @override
  String get nativeFaceWaiting => 'Ожидание подтверждения изменений от часов…';

  @override
  String get nativeFaceSaving => 'Сохранение изменений…';

  @override
  String get nativeFaceRetry => 'Повторить';

  @override
  String get nativeFaceEditPending =>
      'Изменения сохранены на устройстве. Ожидание часов…';

  @override
  String get nativeFaceSaveFailed =>
      'Не удалось сохранить изменения на устройстве. Не закрывайте редактор и повторите попытку.';

  @override
  String get nativeFaceEditUncertain =>
      'Изменения сохранены, но часы не подтвердили получение. Отправьте снова.';

  @override
  String get nativeFaceRejected =>
      'Изменения не отправлены. Обновите коллекцию и попробуйте снова.';

  @override
  String get nativeFaceUnknown =>
      'Результат не подтверждён. Обновите перед следующим изменением.';

  @override
  String get nativeFaceCustomization => 'Настройка';

  @override
  String get nativeFaceComplications => 'Расширения';

  @override
  String get nativeFaceSetActive => 'Сделать текущим циферблатом';

  @override
  String get nativeFaceDelete => 'Удалить циферблат';

  @override
  String get nativeFaceDeleteQuestion => 'Удалить этот циферблат?';

  @override
  String get nativeFaceDeleteDetail =>
      'Остальные циферблаты останутся на часах. Последний циферблат удалить нельзя.';

  @override
  String get nativeFaceMoveEarlier => 'Сдвинуть раньше';

  @override
  String get nativeFaceMoveLater => 'Сдвинуть позже';

  @override
  String get nativeFaceConfiguration => 'Конфигурация часов';

  @override
  String get nativeFaceApply => 'Применить к часам';

  @override
  String get nativeFaceValueHint =>
      'Введите значение JSON. Строки в кавычках; числа и boolean в формате JSON.';

  @override
  String get nativeFaceInvalidValue => 'Некорректное значение конфигурации';

  @override
  String get nativeFaceConfigurationUnavailable =>
      'Обновите Bridge и коллекцию, чтобы загрузить параметры этого циферблата.';

  @override
  String get nativeFaceFileSaved => 'Файл циферблата сохранён';

  @override
  String get nativeFaceFileError =>
      'Не удалось открыть или сохранить файл циферблата';

  @override
  String get nativeFaceResourceExportUnavailable =>
      'Циферблат может требовать фото или ресурсы. Экспорт недоступен, пока не считан полный пакет.';

  @override
  String get nativeFaceComplicationHint =>
      'Выберите совместимое расширение из каталога часов или готового циферблата. Настройки и интенты сохраняются.';

  @override
  String get nativeFaceComplicationCatalogPartial =>
      'Часть дескрипторов недоступна. Обновите коллекцию для получения вариантов.';

  @override
  String get nativeFaceComplicationVariantsMissing =>
      'Некоторые расширения не передали список вариантов. Текущие настройки можно продолжать использовать.';

  @override
  String get nativeFaceNoComplication => 'Нет';

  @override
  String get nativeFaceUnknownComplication => 'Неизвестное расширение';

  @override
  String get nativeFaceConflict =>
      'Циферблат изменился или часы переподключились. Откройте его заново перед правками.';

  @override
  String get nativeFaceTimeStyle => 'Стиль времени';

  @override
  String get nativeFaceDialStyle => 'Стиль циферблата';

  @override
  String get nativeFaceWaypoint => 'Путевые точки';

  @override
  String get nativeFacePink => 'Розовый';

  @override
  String get nativeFaceNeonGreen => 'Неоново-зелёный';

  @override
  String get nativeFaceOrange => 'Оранжевый';

  @override
  String get nativeFacePinkSand => 'Розовый / Песок';

  @override
  String get nativeFaceNeonGreenCloud => 'Неоново-зелёный / Облако';

  @override
  String get nativeFaceOrangeLightSage => 'Оранжевый / Светлый шалфей';

  @override
  String get nativeFaceLightBlue => 'Голубой';

  @override
  String get nativeFaceBrightBlue => 'Ярко-синий';

  @override
  String get nativeFaceTerraCotta => 'Терракотовый';

  @override
  String get nativeFaceTopLeft => 'Сверху слева';

  @override
  String get nativeFaceTop => 'Сверху';

  @override
  String get nativeFaceBottom => 'Снизу';

  @override
  String get nativeFaceTopRight => 'Сверху справа';

  @override
  String get nativeFaceBottomLeft => 'Снизу слева';

  @override
  String get nativeFaceBottomRight => 'Снизу справа';

  @override
  String get nativeFaceCenter => 'По центру';

  @override
  String get nativeFaceNightMode => 'Ночной режим';

  @override
  String get nativeFaceColor => 'Цвет';

  @override
  String get nativeFaceAutomatic => 'Автоматически';

  @override
  String get nativeFaceLeft => 'Слева';

  @override
  String get nativeFaceRight => 'Справа';

  @override
  String nativeFacePalette(String number) {
    return 'Палитра $number';
  }

  @override
  String nativeFaceSeasonalPalette(String number) {
    return 'Сезонная $number';
  }

  @override
  String get nativeFaceAdvanced => 'Дополнительно';

  @override
  String get nativeFaceEditHint => 'Выберите параметры и примените их к часам.';

  @override
  String get nativeFaceCopyHint =>
      'Создайте новый циферблат на основе имеющегося или импортируйте файл .watchface.';

  @override
  String get nativeFaceLocalLibrary => 'Локальная библиотека';

  @override
  String get nativeFaceUnsaved => 'Отменить несохранённые изменения?';

  @override
  String get nativeFaceDiscard => 'Отменить';

  @override
  String get nativeFaceImport => 'Импорт циферблата';

  @override
  String get nativeFaceSharedPreview => 'Встроенное превью';

  @override
  String get nativeFaceImportDone => 'Готово';

  @override
  String get nativeFaceSharedPreviewUnavailable =>
      'В этом файле нет подходящего превью.';

  @override
  String get nativeFaceSharedPreviewHint =>
      'Превью из файла. Совместимость и установку подтверждают сами часы.';

  @override
  String get nativeFaceDraft => 'Несохранённые изменения';

  @override
  String get nativeFaceDigital => 'Цифровой';

  @override
  String get nativeFaceAnalog => 'Аналоговый';

  @override
  String get nativeFaceAdd => 'Добавить циферблат';

  @override
  String get nativeFaceAvailable => 'Доступные циферблаты';

  @override
  String get nativeFaceAddToWatch => 'Добавить на часы';

  @override
  String get nativeFaceDefaultPreview => 'Превью по умолчанию';

  @override
  String get nativeFacePreviewUnavailable =>
      'Превью для этих настроек недоступно';

  @override
  String get nativeFaceStylePreview => 'Предпросмотр стиля';

  @override
  String get nativeFaceStylePreviewHint =>
      'Примерное время. Живые данные и расширения отображаются на часах.';

  @override
  String get nativeFaceSearch => 'Поиск';

  @override
  String get nativePhotoChoose => 'Выбрать фото';

  @override
  String get nativePhotoCropHint =>
      'Перетащите для кадрирования. Масштабируйте жестом или ползунком.';

  @override
  String nativeIntentSettings(String slot) {
    return 'Параметры для $slot';
  }

  @override
  String nativeIntentParameterSeconds(String name) {
    return '$name (секунды)';
  }

  @override
  String nativeIntentDurationValue(String name, String seconds) {
    return '$name: $seconds с';
  }

  @override
  String get nativeIntentParameterInvalid =>
      'Введите корректную длительность в допустимых пределах.';

  @override
  String get nativeIntentLocalDraft =>
      'Параметры сохранены в черновике. Примените циферблат для отправки на часы.';

  @override
  String get nativePhotoZoom => 'Масштаб';

  @override
  String get nativePhotoAspect => 'Форма рамки';

  @override
  String get nativePhotoKeepCrop => 'Сохранять кадр';

  @override
  String nativePhotoSelected(int count) {
    String _temp0 = intl.Intl.pluralLogic(
      count,
      locale: localeName,
      other: 'Выбрано $count фото',
      many: 'Выбрано $count фото',
      few: 'Выбрано $count фото',
      one: 'Выбрано 1 фото',
    );
    return '$_temp0';
  }

  @override
  String get nativePhotoTimeAlignment => 'Расположение времени';

  @override
  String get nativePhotoLeading => 'Слева';

  @override
  String get nativePhotoTrailing => 'Справа';

  @override
  String get nativePhotoTimeSize => 'Размер цифр';

  @override
  String get nativePhotoSmall => 'Мелкий';

  @override
  String get nativePhotoMedium => 'Средний';

  @override
  String get nativePhotoLarge => 'Крупный';

  @override
  String get nativePhotoXLarge => 'Очень крупный';

  @override
  String get nativePhotoRemove => 'Удалить фото';

  @override
  String get nativeFaceShade => 'Оттенок';

  @override
  String get nativeFaceAddColors => 'Добавить цвета';

  @override
  String get nativeFaceColorsDone => 'Готово';

  @override
  String get nativeFaceColorsSaveError =>
      'Не удалось сохранить цвета. Попробуйте снова.';

  @override
  String get nativeFaceColorsPending =>
      'Ожидание настроек цветов с Apple Watch.';

  @override
  String get nativeFaceColorsAwaiting => 'Отправка цветов на Apple Watch.';

  @override
  String get nativeFaceColorsUncertain =>
      'Apple Watch сообщили другой набор цветов.';

  @override
  String get nativeFaceColorsSent => 'Цвета отправлены на Apple Watch.';

  @override
  String get nativeFaceColorsDeliveryUncertain =>
      'Не удалось подтвердить доставку цветов.';

  @override
  String get nativeFaceColorsRetry => 'Повторить отправку цветов';

  @override
  String get nativeFaceMonogram => 'Монограмма';

  @override
  String get nativeMonogramDone => 'Готово';

  @override
  String get nativeMonogramInvalid =>
      'Этот текст нельзя использовать как монограмму.';

  @override
  String get nativeMonogramUnavailable =>
      'Подключите Apple Watch для изменения монограммы.';

  @override
  String get nativeMonogramSaveError =>
      'Не удалось сохранить монограмму. Попробуйте снова.';

  @override
  String get nativeMonogramAwaiting => 'Отправка монограммы на Apple Watch.';

  @override
  String get nativeMonogramDelivered =>
      'Монограмма доставлена. Ожидание подтверждения от часов.';

  @override
  String get nativeMonogramUncertain =>
      'Синхронизация монограммы не подтверждена.';

  @override
  String get nativeMonogramConfirmed => 'Монограмма подтверждена Apple Watch.';

  @override
  String get nativeFaceSeeAllWatchFaces => 'Все циферблаты';

  @override
  String get nativeFaceAllWatchFaces => 'Все циферблаты';

  @override
  String get nativeFaceLibraryEdit => 'Изменить';

  @override
  String get nativeFaceLibraryDone => 'Готово';

  @override
  String nativeFaceLibraryReorder(String face) {
    return 'Переместить $face';
  }

  @override
  String get notificationForwarding => 'Пересылать уведомления на часы';

  @override
  String get notificationForwardingDescription =>
      'Пересылка уведомлений приложений Android на Apple Watch. Актуальные уведомления тихо восстанавливаются при переподключении.';

  @override
  String get notificationBridgeUnavailable =>
      'Подключите обновлённый Android Bridge для настройки пересылки.';

  @override
  String get notificationAccessRequired =>
      'Разрешите доступ к уведомлениям на телефоне.';

  @override
  String get notificationForwardingPaused =>
      'Пересылка уведомлений приостановлена.';

  @override
  String get notificationListenerWaiting =>
      'Ожидание подключения системного сервиса уведомлений Android.';

  @override
  String get notificationWatchWaiting => 'Ожидание подключения Apple Watch.';

  @override
  String get notificationForwardingReady =>
      'Готово к пересылке уведомлений на часы.';

  @override
  String get notificationAllowAccess => 'Разрешить доступ к уведомлениям';

  @override
  String get notificationManageAccess => 'Настроить доступ к уведомлениям';

  @override
  String get notificationAccessDescription =>
      'Включите Apple Watch Notification Mirror в настройках Android.';

  @override
  String get notificationAccessFailed =>
      'Не удалось открыть настройки доступа к уведомлениям.';

  @override
  String get notificationSettingsFailed =>
      'Не удалось сохранить настройки уведомлений. Попробуйте снова.';

  @override
  String get notificationAppDiscovery =>
      'Установленные приложения Android отображаются сразу, а недавно присылавшие уведомления выделены отдельно. Нажмите на приложение для настройки доставки, группировки и звука.';

  @override
  String get notificationNoApps => 'Приложения ещё не зафиксированы';

  @override
  String notificationPending(int count) {
    return 'В очереди на доставку: $count';
  }

  @override
  String get notificationTestDescription =>
      'Отправить тестовое уведомление, когда пересылка готова.';

  @override
  String get notificationTestBody =>
      'Это тестовое уведомление из Watch Companion.';

  @override
  String get notificationQueued => 'Уведомление поставлено в очередь';

  @override
  String get notificationQueuedDetails =>
      'Тестовое уведомление поставлено в очередь на Apple Watch. Проверьте экран часов.';

  @override
  String get notificationTestFailed => 'Не удалось поставить в очередь';

  @override
  String get notificationTestFailedDetails =>
      'Не удалось отправить тестовое уведомление. Проверьте подключение часов.';

  @override
  String get notificationOnlyWhenLocked =>
      'Только при заблокированном телефоне';

  @override
  String get notificationOnlyWhenLockedDescription =>
      'Не пересылать уведомления на часы, пока экран телефона разблокирован.';

  @override
  String get notificationSearchApps => 'Поиск приложений';

  @override
  String get notificationFilterAll => 'Все';

  @override
  String get notificationFilterActive => 'Активные';

  @override
  String get notificationRetryPending => 'Повторить отправку очереди';

  @override
  String get notificationTestAcknowledged =>
      'Apple Watch подтвердили получение по IDS. Проверьте экран часов.';

  @override
  String get notificationTestDeliveryFailed =>
      'Тестовое уведомление не дошло до Apple Watch вовремя. Проверьте соединение.';

  @override
  String get updateUnavailable =>
      'Обновления ПО недоступны при текущем подключении.';

  @override
  String get updateConnect => 'Подключите Apple Watch для проверки обновлений.';

  @override
  String get updateUnknown => 'Ожидание статуса обновления от часов.';

  @override
  String get updateIdle =>
      'Обновление не выбрано. Нажмите проверку для запроса каталога Apple.';

  @override
  String get updateAvailable => 'Доступно обновление';

  @override
  String get updatePreparing => 'Загрузка и подготовка на Apple Watch';

  @override
  String get updateWaitingPreparation => 'Ожидание условий для подготовки';

  @override
  String get updatePrepared => 'Готово к установке';

  @override
  String get updateWaitingInstallation => 'Ожидание условий для установки';

  @override
  String get updateInstalling => 'Установка на Apple Watch';

  @override
  String get updateRestart =>
      'Ожидание перезагрузки часов и подтверждения новой сборки';

  @override
  String get updateComplete => 'Часы подтвердили установленную сборку.';

  @override
  String get updateFailed =>
      'Часы сообщили об ошибке обновления. Обновите статус перед продолжением.';

  @override
  String get updateStalled => 'Часы сообщают, что прогресс приостановлен.';

  @override
  String updateStageProgress(String percent) {
    return '$percent% текущего этапа';
  }

  @override
  String get updateRequirements =>
      'Часы должны стоять на зарядке (минимум 50% заряда) и быть подключены к Wi-Fi. Держите телефон рядом.';

  @override
  String get updateTerms =>
      'Примите условия обновления на часах: «Настройки → Основные → Обновление ПО», затем обновите статус здесь.';

  @override
  String get updateDownload => 'Загрузить и подготовить';

  @override
  String get updateInstall => 'Установить обновление';

  @override
  String get updateRefresh => 'Обновить статус';

  @override
  String updateConfirm(String version, String build) {
    return 'Установить watchOS $version ($build)? Часы перезагрузятся. Не снимайте их с зарядки до завершения.';
  }

  @override
  String get updateQueued =>
      'Запрос в очереди. Ожидание подтверждения от часов.';

  @override
  String get updateNotQueued =>
      'Не удалось поставить запрос в очередь. Обновите статус и повторите.';

  @override
  String get updateUnconfirmed =>
      'Доставка не подтверждена. Обновите статус перед следующей командой.';

  @override
  String get updateInstallUnconfirmed =>
      'Запрос на установку уже отправлен. Обновите статус или завершите установку на часах.';

  @override
  String updateDownloadSize(String size) {
    return 'Размер загрузки: $size';
  }

  @override
  String updateRequiredSpace(String size) {
    return 'Требуется свободно: $size';
  }

  @override
  String get opticalCameraPermissionDenied =>
      'Для сканирования Apple Watch требуется разрешение на использование камеры.';

  @override
  String get opticalNoCamera => 'На этом устройстве не найдена камера.';

  @override
  String get filterJournal => 'Фильтр журнала';

  @override
  String get jumpToBottom => 'Вниз';

  @override
  String get copiedToClipboard => 'Скопировано';

  @override
  String get noMatchingJournalLines => 'Совпадающих строк не найдено';

  @override
  String get watchConnectionSubtitle =>
      'Сопряжение, переподключение и статус Bridge';

  @override
  String get includeLegacyWatches => 'Старые часы Apple Watch (watchOS 1–11)';

  @override
  String get includeLegacyWatchesSubtitle =>
      'Экспериментальная поддержка стратегий 1–3 для ранних моделей.';

  @override
  String legacyStrategyBadge(String strategy) {
    return 'Устаревшая $strategy';
  }

  @override
  String get nativeFaceBuiltInSlot => 'Встроенный';

  @override
  String get nativeFaceBuiltInSlotHint => 'Настраивается на Apple Watch';

  @override
  String get sleepStages => 'ФАЗЫ СНА';

  @override
  String get sleepAsleep => 'Время во сне';

  @override
  String get sleepAwake => 'Бодрствование';

  @override
  String get sleepCore => 'Основной';

  @override
  String get sleepDeep => 'Глубокий';

  @override
  String get sleepRem => 'Быстрый (REM)';

  @override
  String get sleepUnspecified => 'Сон (без фаз)';

  @override
  String get sleepInBed => 'В постели';

  @override
  String sleepCoverageGapNote(int minutes) {
    return '$minutes мин без данных внутри окна сна';
  }

  @override
  String sleepOverlapNote(int minutes) {
    return '$minutes мин пересечений фаз разрешено';
  }

  @override
  String get healthSyncNow => 'Синхронизировать';

  @override
  String get healthSyncQueued =>
      'Запрос синхронизации здоровья отправлен на Apple Watch.';

  @override
  String get healthSyncUnavailable =>
      'Подключите Apple Watch для обновления данных здоровья.';

  @override
  String get healthExport => 'Экспорт';

  @override
  String get healthExportTitle => 'Экспорт данных здоровья';

  @override
  String get healthExportJson => 'Экспорт в JSON';

  @override
  String get healthExportCsv => 'Экспорт в CSV';

  @override
  String get healthExportSaved => 'Данные здоровья сохранены.';

  @override
  String get healthExportFailed => 'Не удалось сохранить экспорт.';

  @override
  String get healthCached => 'КЭШ';

  @override
  String get healthToday => 'Сегодня';

  @override
  String get healthSevenDays => '7 дней';

  @override
  String get healthActivitySection => 'АКТИВНОСТЬ';

  @override
  String get healthVitalsSection => 'ПОКАЗАТЕЛИ';

  @override
  String get healthWorkoutsSection => 'ПОСЛЕДНИЕ ТРЕНИРОВКИ';

  @override
  String get healthRestingHr => 'Пульс покоя';

  @override
  String get healthWalkingHr => 'Пульс при ходьбе';

  @override
  String get healthHrRecovery => 'Восст. пульса';

  @override
  String get healthHrv => 'ВСР (SDNN)';

  @override
  String get healthRespiratoryRate => 'Частота дыхания';

  @override
  String get healthWristTemp => 'Темп. запястья';

  @override
  String get healthBodyTemp => 'Температура тела';

  @override
  String get healthVo2Max => 'VO2 Max';

  @override
  String get healthBloodPressure => 'Давление';

  @override
  String get healthBreathingDisturbances => 'Наруш. дыхания';

  @override
  String get healthAudioExposure => 'Шум среды';

  @override
  String get healthHeadphoneAudio => 'Звук наушников';

  @override
  String get healthBodyMass => 'Вес';

  @override
  String get healthBodyFat => 'Жир в теле';

  @override
  String get healthFlights => 'Пролёты';

  @override
  String get healthDistance => 'Дистанция';

  @override
  String get healthBasalEnergy => 'Базовый расход';

  @override
  String get healthDaylight => 'Дневной свет';

  @override
  String get healthMindful => 'Осознанность';

  @override
  String get healthWater => 'Вода';

  @override
  String get healthStandHoursStrip => 'Часы с разминкой (24ч)';

  @override
  String healthTodayRange(String min, String max, String avg) {
    return 'Сегодня: $min–$max · Средн. $avg';
  }

  @override
  String get healthAlertsSevenDays => 'Оповещения здоровья (7 дн.)';

  @override
  String healthAvgMaxHr(String avg, String max) {
    return 'Средн. $avg · Макс. $max уд/мин';
  }

  @override
  String healthLastUpdated(String time, int samples) {
    return 'Обновлено $time · $samples зап.';
  }

  @override
  String get healthGoalUnobserved => 'Цель не передана';

  @override
  String get healthThirtyDays => '30 дней';

  @override
  String get healthRingsPaused => 'На паузе';

  @override
  String get healthEcgSection => 'ЗАПИСИ ЭКГ';

  @override
  String healthEcgLeadLabel(String hz) {
    return 'Отведение I · $hz Гц';
  }

  @override
  String get healthPerformanceSection => 'ULTRA И МЕТРИКИ';

  @override
  String get healthRunningPower => 'Мощность бега';

  @override
  String get healthRunningSpeed => 'Скорость бега';

  @override
  String get healthStrideLength => 'Длина шага';

  @override
  String get healthVerticalOscillation => 'Верт. колебания';

  @override
  String get healthGroundContact => 'Контакт с землёй';

  @override
  String get healthCyclingPower => 'Мощность вело';

  @override
  String get healthCyclingSpeed => 'Скорость вело';

  @override
  String get healthCyclingCadence => 'Каденс';

  @override
  String get healthCyclingFtp => 'Вело FTP';

  @override
  String get healthUnderwaterDepth => 'Глубина';

  @override
  String get healthWaterTemp => 'Темп. воды';

  @override
  String get healthWalkingSpeed => 'Скорость ходьбы';

  @override
  String get healthStepLength => 'Шаг ходьбы';

  @override
  String get healthWalkingSteadiness => 'Устойчивость';

  @override
  String get healthWalkingAsymmetry => 'Асимметрия';

  @override
  String get healthDoubleSupport => 'Двойная опора';

  @override
  String get healthSixMinWalk => '6-мин ходьба';

  @override
  String get healthAfibBurden => 'Доля ФП';

  @override
  String get healthWorkoutEffort => 'Нагрузка';

  @override
  String get healthExportGpx => 'Экспорт GPX';

  @override
  String healthRoutePoints(int count) {
    return '$count GPS точек';
  }

  @override
  String healthElevationGain(String meters) {
    return '↑ $meters м';
  }

  @override
  String get healthHeight => 'Рост';

  @override
  String get healthBmi => 'ИМТ';

  @override
  String get healthLeanBodyMass => 'Мышечная масса';

  @override
  String get healthMoveTime => 'Время движения';

  @override
  String get healthCyclingDistance => 'Велосипед';

  @override
  String get healthSwimmingDistance => 'Плавание';

  @override
  String healthAlertHighHr(int count) {
    return 'Высокий пульс ×$count';
  }

  @override
  String healthAlertLowHr(int count) {
    return 'Низкий пульс ×$count';
  }

  @override
  String healthAlertIrregularRhythm(int count) {
    return 'Нерегулярный ритм ×$count';
  }

  @override
  String healthAlertSleepApnea(int count) {
    return 'Апноэ во сне ×$count';
  }

  @override
  String get noMatchingApps => 'Подходящие приложения не найдены';

  @override
  String get noMatchingWatchFaces => 'Подходящие циферблаты не найдены';

  @override
  String get noMatchingItems => 'Подходящие варианты не найдены';

  @override
  String get forgetSavedWatch => 'Удалить сохранённые часы';

  @override
  String get forgetSavedWatchDetail =>
      'Удалит сохранённую пару и ключи часов с этого устройства, чтобы можно было подключить часы заново. Если на самих часах осталась старая пара, сбросьте её и на часах.';

  @override
  String get forgetSavedWatchAction => 'Удалить';

  @override
  String get customFaceStudioTitle => 'Конструктор циферблатов';

  @override
  String get customFaceStudioSubtitle =>
      '3D-слои поверх часов, безели, фото и живой калейдоскоп';

  @override
  String get customFaceStudioNew => 'Создать свой циферблат';

  @override
  String get customFaceEnginePhotos3d => '3D Глубина';

  @override
  String get customFaceEngineKaleidoscope => 'Живой калейдоскоп';

  @override
  String get customFaceTabPresets => 'Пресеты';

  @override
  String get customFaceTabBackdrop => 'Фон';

  @override
  String get customFaceTabLayers => 'Безель и 3D';

  @override
  String get customFaceTabClock => 'Часы';

  @override
  String get customFaceTabMotion => 'Движение';

  @override
  String get customFaceTabComplications => 'Виджеты';

  @override
  String get customFaceDepthOverClock => '3D поверх времени';

  @override
  String get customFaceDepthBadge => '3D-слой активен';

  @override
  String get customFaceSavedDrafts => 'Мои кастомные дизайны';

  @override
  String get customFaceSaveDraft => 'Сохранить черновик';

  @override
  String get customFaceDraftSaved => 'Сохранено в «Мои кастомные дизайны»';

  @override
  String get customFaceExportPackage => 'Экспорт .watchface';

  @override
  String get customFaceExported => 'Файл .watchface экспортирован';

  @override
  String get customFaceAddToWatch => 'Установить на Apple Watch';

  @override
  String get customFaceConnectToInstall =>
      'Подключите часы для установки (сохранение и экспорт доступны офлайн)';

  @override
  String get customFacePickPhoto => 'Выбрать фото';

  @override
  String get customFaceAddText => 'Добавить текст';

  @override
  String get customFaceAddEmblem => 'Добавить эмблему';

  @override
  String get customFaceDragHint => 'Перетаскивайте слой прямо на экране часов';

  @override
  String get customFaceCrownPreview => 'Вращение Digital Crown';

  @override
  String get customFaceUndo => 'Отменить';

  @override
  String get customFaceRedo => 'Повторить';

  @override
  String get customFaceSurpriseMe => 'Удиви меня';

  @override
  String get customFaceRemixImport => 'Ремикс .watchface';

  @override
  String get customFaceAutoTheme => 'Авто-палитра по фото';

  @override
  String get customFaceDepthBrush => '3D-кисть глубины';

  @override
  String get customFaceBrushErase => 'Ластик';

  @override
  String get customFaceBrushClear => 'Очистить маску';

  @override
  String get customFaceBrushHint =>
      'Рисуйте прямо по фото — объект выйдет поверх живых цифр часов';

  @override
  String get customFaceAddSticker => 'PNG-стикер';

  @override
  String get customFaceMotionLive => 'Живая анимация (при поднятии руки)';

  @override
  String get customFaceMotionImportVideo => 'Выбрать видео';

  @override
  String get customFaceMotionGenerate => 'Оживить фон';

  @override
  String get customFaceMotionActive => 'Анимация активна';

  @override
  String get customFaceAllWatchColors => 'Все 186 цветов watchOS';

  @override
  String get customFaceStyleColor => 'Цвет фильтра';

  @override
  String get customFaceNumerals => 'Система цифр (15)';

  @override
  String get customFaceAotBrightness => 'Яркость Always-On';

  @override
  String get customFaceComplicationPods => 'Рамки виджетов';

  @override
  String get customFaceSlides => 'Слайды альбома';

  @override
  String get customFaceAddSlide => 'Слайд';

  @override
  String get customFaceLayerStack => 'Слои';

  @override
  String get wifiCredentialsTitle => 'Wi-Fi для часов';

  @override
  String get wifiCredentialsHint =>
      'Введите имя и пароль сети Wi-Fi (WPA2 или WPA3). Bridge сохранит их в зашифрованном виде в Android Keystore и передаст часам при настройке и подключении.';

  @override
  String get wifiSsidPlaceholder => 'Имя сети Wi-Fi (SSID)';

  @override
  String get wifiPasswordPlaceholder => 'Пароль (8–63 символа)';

  @override
  String get wifiSendToWatch => 'Сохранить и отправить';

  @override
  String get wifiSaveForSetup => 'Сохранить Wi-Fi';

  @override
  String get wifiSendExisting => 'Отправить сохранённый / с телефона';

  @override
  String get wifiClearSaved => 'Удалить сохранённый Wi-Fi';

  @override
  String wifiSavedSubtitle(String ssid) {
    return 'Сохранено: $ssid';
  }

  @override
  String get wifiSavedHint =>
      'Сеть Wi-Fi сохранена в зашифрованном виде в Bridge и будет автоматически передана часам при настройке или подключении.';

  @override
  String get wifiClearedHint => 'Сохранённые данные Wi-Fi удалены из Bridge.';

  @override
  String get wifiInvalidPasswordHint =>
      'Введите имя сети (1–32 байта) и ASCII-пароль (8–63 символа).';

  @override
  String get searchSettings => 'Поиск в Настройках';

  @override
  String get searchSettingsNoMatches => 'Ничего не найдено';

  @override
  String get healthTab => 'Здоровье';

  @override
  String get fitnessMode => 'Фитнес';

  @override
  String get healthMode => 'Здоровье';

  @override
  String get healthCategories => 'Категории Здоровья';

  @override
  String get pinnedSection => 'Закрепленное';

  @override
  String get trendsSection => 'Тренды';

  @override
  String get sleepScoreLabel => 'Эффективность сна (оц.)';

  @override
  String get stepCountLabel => 'Шаги';

  @override
  String get stepDistanceLabel => 'Дистанция';

  @override
  String get newFacesHeroTitle => 'Новые циферблаты';

  @override
  String get newFacesHeroSubtitle => 'Новейшие циферблаты Apple Watch.';

  @override
  String get watchInfoTitle => 'О часах';

  @override
  String get addWatchAction => 'Добавить часы';

  @override
  String get currentFaceBadge => 'Текущий циферблат';

  @override
  String get faceColorsTitle => 'Цвета циферблатов';

  @override
  String get heartCategory => 'Сердце';

  @override
  String get sleepCategory => 'Сон';

  @override
  String get vitalsCategory => 'Основные показатели';

  @override
  String get workoutsCategory => 'Тренировки';

  @override
  String get ultraCategory => 'Ultra и показатели';

  @override
  String get activityDetailTitle => 'Кольца активности';

  @override
  String get viewAllFaces => 'Все';

  @override
  String get healthSharingSettings => 'Обмен данными о здоровье';

  @override
  String get healthSharingUnavailable => 'Не удалось выполнить запрос.';

  @override
  String get healthConnectTitle => 'Передавать в Health Connect';

  @override
  String get healthConnectDescription =>
      'Разрешённые данные часов передаются в Health Connect. Управлять доступом и удалять записи можно в настройках Android.';

  @override
  String get healthConnectPermissions => 'Управление разрешениями';

  @override
  String get healthConnectPermissionRequired => 'Требуется разрешение';

  @override
  String get healthConnectSharing => 'Передача записей…';

  @override
  String get healthConnectRetry => 'Нужно повторить передачу';

  @override
  String get healthConnectRetryAction => 'Повторить передачу';

  @override
  String get healthConnectUpToDate => 'Данные актуальны';

  @override
  String get healthHistoryBackfill => 'Загрузить историю часов';

  @override
  String get healthHistoryDescription =>
      'Запросите более ранние записи, которые сохранились на часах. При повторном подключении синхронизация продолжится.';

  @override
  String get healthHistoryPending => 'Синхронизация истории в очереди';

  @override
  String get healthHistoryComplete => 'Синхронизация истории завершена';

  @override
  String get phoneServices => 'Службы телефона';

  @override
  String get phoneCalls => 'Звонки';

  @override
  String get phoneContacts => 'Контакты';

  @override
  String get phoneCallHistory => 'Журнал звонков';

  @override
  String get phoneSmsSync => 'Синхронизация SMS';

  @override
  String get phoneSmsSend => 'Отправка SMS с часов';

  @override
  String get phoneCallReady => 'Доступ к звонкам Android включён';

  @override
  String get phoneCallAccess =>
      'Для мобильных звонков включите службу Bridge для часов в Android.';

  @override
  String get phoneCallPermission => 'Разрешить исходящие звонки';

  @override
  String get phoneCallNotificationAccess =>
      'Разрешить доступ к уведомлениям о звонках';

  @override
  String get phoneGrantPermission => 'Разрешить доступ в Android';

  @override
  String get phoneSyncNow => 'Синхронизировать';

  @override
  String get phoneSmsNumber => 'Номер SIM для приёма SMS';

  @override
  String get phoneSaveNumber => 'Сохранить номер SIM';

  @override
  String get phoneSmsNumberNeeded =>
      'Введите номер SIM, на которую приходят SMS.';

  @override
  String get phoneSmsSimNeeded => 'Выберите SIM для SMS в настройках Android.';

  @override
  String get phoneSyncRunning => 'Синхронизация…';

  @override
  String get phoneSyncNeedsWatch => 'Подключите Apple Watch для синхронизации.';

  @override
  String get phoneSyncConfirmed => 'Данные актуальны';

  @override
  String get phoneSyncTransferred => 'Часы подтвердили доставку';

  @override
  String get phoneSyncRetry => 'Синхронизация не завершена. Повторите попытку.';

  @override
  String get phoneSettingsUnavailable =>
      'Настройки телефона недоступны. Повторите попытку.';

  @override
  String get androidWatchUnlock => 'Разблокировка телефона с Apple Watch';

  @override
  String get androidWatchUnlockDetails =>
      'Держите разблокированные часы с код-паролем на запястье рядом с телефоном. После неудачного распознавания отпечатка Android может запросить подтверждение у часов. Уровень сигнала Bluetooth не измеряет расстояние и не защищает от ретрансляции.';

  @override
  String get openUnlockSettings => 'Открыть настройки разблокировки';

  @override
  String get clockSyncTitle => 'Синхронизация часов';

  @override
  String get clockAlarms => 'Будильники';

  @override
  String get clockTimers => 'Таймеры';

  @override
  String get clockCities => 'Мировое время';

  @override
  String get clockShareWithAndroid => 'Синхронизация с часами Android';

  @override
  String get clockSendCities => 'Отправлять города с Android на часы';

  @override
  String get clockSendNow => 'Отправить города сейчас';

  @override
  String get clockBridgeUnavailable => 'Bridge недоступен.';

  @override
  String get clockAppUnavailable => 'Для синхронизации нужен AOSP Clock.';

  @override
  String get clockRootRequired =>
      'Для синхронизации нужен Bridge с root-доступом.';

  @override
  String get clockAlarmAppUnsupported =>
      'Эта сборка AOSP Clock не поддерживает синхронизацию будильников.';

  @override
  String get clockWatchUnavailable => 'Ожидание Apple Watch.';

  @override
  String get clockSyncing => 'Синхронизация…';

  @override
  String get clockConfirming => 'Ожидание подтверждения изменения от часов.';

  @override
  String get clockRequestFailed => 'Повторите синхронизацию часов.';

  @override
  String get clockShortPaused =>
      'Возобновите короткий таймер, чтобы синхронизировать его.';

  @override
  String get clockNoCities =>
      'Добавьте город в часы Android, чтобы отправить его на Apple Watch.';

  @override
  String get clockSynced => 'Синхронизировано';

  @override
  String clockCitiesSent(int count) {
    return 'Отправлено городов: $count';
  }

  @override
  String get clockNewTimer => 'Новый таймер на часах';

  @override
  String get clockTimerLabel => 'Название (необязательно)';

  @override
  String get clockPause => 'Пауза';

  @override
  String get clockResume => 'Возобновить';

  @override
  String get clockStop => 'Остановить';

  @override
  String get clockStart => 'Запустить';

  @override
  String get clockOn => 'Вкл.';

  @override
  String get clockOff => 'Выкл.';

  @override
  String get healthExportAppleXml => 'Экспорт Apple Health XML';

  @override
  String get healthBloodGlucose => 'Глюкоза крови';

  @override
  String get healthBasalBodyTemp => 'Базальная темп.';

  @override
  String get healthSoundReduction => 'Шумоподавление';

  @override
  String get healthWaistCircumference => 'Обхват талии';

  @override
  String get healthStairAscent => 'Подъём по лестн.';

  @override
  String get healthStairDescent => 'Спуск по лестн.';

  @override
  String get healthRowingSpeed => 'Скорость гребли';

  @override
  String get healthSkiingSpeed => 'Скорость лыж';

  @override
  String get healthPaddleSpeed => 'Скорость весла';

  @override
  String get healthPhysicalEffort => 'Физ. нагрузка';

  @override
  String get healthSwimStrokes => 'Гребки';

  @override
  String get healthPushCount => 'Толчки';

  @override
  String get healthWheelchairDistance => 'Коляска';

  @override
  String get healthSnowSportsDistance => 'Зимний спорт';

  @override
  String get healthPaddleDistance => 'Гребля (байдарка)';

  @override
  String get healthRowingDistance => 'Гребля';

  @override
  String get healthXcSkiingDistance => 'Беговые лыжи';

  @override
  String get healthSkatingDistance => 'Коньки';

  @override
  String get healthDietaryEnergy => 'Потребление';

  @override
  String get healthDietaryCaffeine => 'Кофеин';

  @override
  String get healthAlertsRecent => 'Оповещения здоровья';

  @override
  String healthAlertHypertension(int count) {
    return 'Гипертония (30 дн) ×$count';
  }

  @override
  String healthAlertLowCardioFitness(int count) {
    return 'Низкая кардиовыносл. (30 дн) ×$count';
  }

  @override
  String healthAlertAudioExposure(int count) {
    return 'Громкая среда (7 дн) ×$count';
  }

  @override
  String healthAlertHeadphoneAudio(int count) {
    return 'Громкие наушники (7 дн) ×$count';
  }

  @override
  String healthAlertWalkingSteadiness(int count) {
    return 'Устойчивость ходьбы (30 дн) ×$count';
  }

  @override
  String get healthSleepSevenDayTrend => 'Сон за 7 ночей';

  @override
  String get healthVitalsSevenDayTrend => 'Показатели за 7 дней';

  @override
  String get bodyMeasurementsCategory => 'Параметры тела';

  @override
  String get mobilityCategory => 'Подвижность';

  @override
  String get hearingCategory => 'Слух';

  @override
  String get cycleSymptomsCategory => 'Цикл и симптомы';

  @override
  String get mindfulnessHygieneCategory => 'Осознанность и гигиена';

  @override
  String get healthWellnessSection => 'ЗДОРОВЬЕ И ГИГИЕНА';

  @override
  String get healthHandwashing => 'Мытьё рук';

  @override
  String get healthToothbrushing => 'Чистка зубов';

  @override
  String get healthMenstrualFlow => 'Менструация';

  @override
  String get healthIntermenstrualBleeding => 'Выделения (30 дн)';

  @override
  String get healthOvulationTest => 'Тест на овуляцию';

  @override
  String get healthCervicalMucus => 'Цервикальная слизь';

  @override
  String get healthRecentSymptoms => 'Симптомы за 7 дней';

  @override
  String get healthNoObservedCategories =>
      'Категории здоровья появятся здесь после синхронизации данных с Apple Watch.';

  @override
  String healthWorkoutStrokes(int count) {
    return '$count гребк.';
  }

  @override
  String healthWorkoutFlights(int count) {
    return '$count прол.';
  }

  @override
  String get notificationWatchSettingsSection => 'Настройки часов';

  @override
  String get notificationWatchSettingsFooter =>
      'Синхронизируется напрямую с Apple Watch.';

  @override
  String get notificationIndicatorDescription =>
      'Показывать красную точку вверху циферблата при непрочитанных уведомлениях.';

  @override
  String get notificationShowSummaryWhenLocked =>
      'Сводка на заблокированном экране';

  @override
  String get notificationShowSummaryWhenLockedDescription =>
      'Показывать краткую сводку уведомлений, когда часы заблокированы.';

  @override
  String get notificationTapToShowFull => 'Нажатие для полного текста';

  @override
  String get notificationTapToShowFullDescription =>
      'Скрывать подробности уведомления до нажатия на экране часов.';

  @override
  String get notificationCoverToMuteDescription =>
      'Накройте экран часов ладонью, чтобы приглушить уведомление.';

  @override
  String get notificationForwardingSection => 'Пересылка с телефона';

  @override
  String get notificationWhenPhoneUnlocked => 'Когда телефон разблокирован';

  @override
  String get notificationScreenOnAlways => 'Всегда';

  @override
  String get notificationScreenOnQuietly => 'Тихо';

  @override
  String get notificationScreenOnSkip => 'Не слать';

  @override
  String get notificationScreenOnAlwaysDescription =>
      'Оповещать на часах, даже когда экран телефона разблокирован.';

  @override
  String get notificationScreenOnQuietlyDescription =>
      'Доставлять без звука в Центр уведомлений часов, пока телефон разблокирован.';

  @override
  String get notificationScreenOnSkipDescription =>
      'Не пересылать новые уведомления, пока экран телефона разблокирован.';

  @override
  String get notificationMirrorDnd => 'Зеркалировать «Не беспокоить»';

  @override
  String get notificationMirrorDndDescription =>
      'Не тревожить на часах, пока на телефоне включён режим «Не беспокоить».';

  @override
  String get notificationFilterQuietOff => 'Тихие и выкл.';

  @override
  String get notificationEnableAll => 'Включить все';

  @override
  String get notificationDisableAll => 'Отключить все';

  @override
  String notificationSummaryCounts(int blocked, int quiet) {
    return '$blocked выкл. · $quiet тихо';
  }

  @override
  String get notificationAppStatusOff => 'Выкл.';

  @override
  String get notificationAppStatusQuiet => 'Доставлять тихо';

  @override
  String get notificationAppStatusRecent => 'Недавнее';

  @override
  String get notificationAppAlertDelivery => 'Доставка оповещений';

  @override
  String get notificationAppAllowNotifications => 'Разрешить уведомления';

  @override
  String get notificationAppDeliverQuietly => 'Доставлять тихо';

  @override
  String get notificationAppNotificationsOff => 'Уведомления выкл.';

  @override
  String get notificationGroupingSection => 'Группировка уведомлений';

  @override
  String get notificationGroupingAuto => 'Автоматически';

  @override
  String get notificationGroupingByApp => 'По приложению';

  @override
  String get notificationGroupingOff => 'Выкл.';

  @override
  String get notificationSoundSection => 'Звук';

  @override
  String get notificationSoundOff => 'Без звука';

  @override
  String get notificationTestSection => 'Тест и диагностика';

  @override
  String get notificationCustomizeTest => 'Свой текст теста';

  @override
  String get notificationTestTitlePlaceholder => 'Заголовок (необязательно)';

  @override
  String get notificationTestMessagePlaceholder =>
      'Текст сообщения (необязательно)';

  @override
  String get notificationTestDeliveredTitle => 'Доставлено на Apple Watch';

  @override
  String get notificationTestWaiting =>
      'Ожидание подтверждения от Apple Watch…';

  @override
  String get notificationTestTimedOutTitle => 'Подтверждение не получено';

  @override
  String get notificationTestTimedOutDetails =>
      'Уведомление поставлено в очередь, но Apple Watch не подтвердили получение за 15 секунд.';

  @override
  String get notificationDeliveryDiagnostics => 'Диагностика доставок';

  @override
  String get notificationDiagnosticsEmpty =>
      'Недавних событий доставки пока нет.';

  @override
  String get notificationDiagnosticsPrivacyNote =>
      'Хранятся только идентификаторы пакетов, время и коды статусов — без текста уведомлений.';

  @override
  String get notificationLastWatchAlertPlayed =>
      'Последний сигнал часов: сработал';

  @override
  String get notificationLastWatchAlertSuppressed =>
      'Последний сигнал часов: без звука';

  @override
  String get notificationLastWatchAlertNone => 'Нет данных о сигналах часов';

  @override
  String get notificationDiagQueued => 'В очереди';

  @override
  String get notificationDiagAppAck => 'Часы подтвердили';

  @override
  String get notificationDiagLightsPlayed => 'Сигнал на часах';

  @override
  String get notificationDiagLightsSuppressed => 'Доставлено тихо';

  @override
  String get notificationDiagFailed => 'Ошибка доставки';

  @override
  String get notificationDiagExpired => 'Время доставки истекло';

  @override
  String get notificationDiagRejected => 'Отклонено';

  @override
  String get notificationDiagDismissed => 'Закрыто на часах';

  @override
  String get notificationDiagReplied => 'Ответ с часов';

  @override
  String get notificationDiagAction => 'Действие с часов';

  @override
  String get notificationDiagSnoozed => 'Отложено на часах';

  @override
  String get notificationDiagImageAttached => 'Изображение прикреплено';

  @override
  String get notificationDiagImageDropped => 'Изображение не прикреплено';

  @override
  String get companionServicesSection => 'Медиа и сервисы';

  @override
  String get companionServicesFooter =>
      'Управление воспроизведением медиа и вспомогательными сервисами, синхронизируемыми с Apple Watch.';

  @override
  String get watchSettingStoredOfflineNotice =>
      'Сохранено на этом устройстве. Изменения синхронизируются при подключении Apple Watch.';

  @override
  String get watchSettingUnpairedNotice =>
      'Создайте пару с Apple Watch, чтобы просматривать и изменять настройки часов.';

  @override
  String get watchSettingCommandRejected =>
      'Изменение настройки отклонено. Повторите попытку, когда Apple Watch будут готовы.';

  @override
  String get watchSettingCommandFailed =>
      'Не удалось отправить настройку на Apple Watch. Проверьте подключение и повторите попытку.';

  @override
  String get watchSettingDismiss => 'Закрыть';

  @override
  String get displayBrightnessTitle => 'Экран и яркость';

  @override
  String get displayBrightnessHeader => 'Яркость';

  @override
  String get displayBrightnessLow => 'Низкая';

  @override
  String get displayBrightnessMedium => 'Средняя';

  @override
  String get displayBrightnessHigh => 'Высокая';

  @override
  String get displayAlwaysOnHideComplications =>
      'Скрывать конфиденциальные расширения';

  @override
  String get displayAlwaysOnFooter =>
      'Всегда включённый дисплей показывает циферблат, даже когда запястье опущено. Скройте конфиденциальные расширения, чтобы защитить личные данные.';

  @override
  String get displayTextSize => 'Размер текста';

  @override
  String get displayTextSizePreview =>
      'Приложения с поддержкой динамического шрифта подстроятся под выбранный размер текста.';

  @override
  String get displayWakeSection => 'Активация';

  @override
  String get displayWakeOnCrownUp => 'При повороте колёсика';

  @override
  String get displayWakeDuration => 'Длительность выхода из сна';

  @override
  String get displayWakeFor15Seconds => 'На 15 секунд';

  @override
  String get displayWakeFor70Seconds => 'На 70 секунд';

  @override
  String get displayWakeDurationFooter =>
      'Выберите, как долго экран Apple Watch остаётся включённым после касания для активации.';

  @override
  String get appViewTitle => 'Вид приложений';

  @override
  String get appViewGrid => 'Сетка';

  @override
  String get appViewList => 'Список';

  @override
  String get appViewFooter =>
      'Выберите, как отображать приложения на Apple Watch: в виде сетки значков или алфавитного списка.';

  @override
  String get watchOrientationTitle => 'Положение часов';

  @override
  String get orientationWearWatchOn => 'Где вы носите Apple Watch';

  @override
  String get orientationCrownOnLeft => 'Digital Crown слева';

  @override
  String get orientationCrownOnRight => 'Digital Crown справа';

  @override
  String get orientationFooter =>
      'Выбор запястья и стороны Digital Crown позволяет Apple Watch вовремя включать экран и правильно его ориентировать.';

  @override
  String get returnToClockTitle => 'Возврат к циферблату';

  @override
  String get returnToClockAlways => 'Всегда';

  @override
  String get returnToClockAfter2Minutes => 'Через 2 минуты';

  @override
  String get returnToClockAfter1Hour => 'Через 1 час';

  @override
  String get returnToClockPressCrown => 'При нажатии Digital Crown';

  @override
  String get returnToClockFooter =>
      'Выберите, когда Apple Watch возвращаются на циферблат из открытого приложения после выключения экрана.';

  @override
  String get generalAutoLaunchSection => 'Автозапуск';

  @override
  String get generalAutoLaunchAudioApps => 'Автозапуск аудиоприложений';

  @override
  String get generalAutoLaunchPhone => 'Автозапуск управления звонками';

  @override
  String get generalFeaturesSection => 'Функции';

  @override
  String get generalNightstandMode => 'Ночной режим';

  @override
  String get generalEnableScreenshots => 'Снимки экрана';

  @override
  String get generalBackgroundAppRefresh => 'Обновление контента';

  @override
  String get generalHandoff => 'Включение Handoff';

  @override
  String get generalFocusSection => 'Фокусирование и Не беспокоить';

  @override
  String get generalMirrorDnd => 'Повтор «Не беспокоить»';

  @override
  String get generalWorkoutDnd => '«Не беспокоить» во время тренировок';

  @override
  String get generalUnitsSection => 'Единицы измерения';

  @override
  String get generalTemperatureUnit => 'Температура';

  @override
  String get unitCelsius => 'Градусы Цельсия (°C)';

  @override
  String get unitFahrenheit => 'Градусы Фаренгейта (°F)';

  @override
  String get generalMeasurementSystem => 'Система мер';

  @override
  String get unitMetric => 'Метрическая';

  @override
  String get unitUS => 'США';

  @override
  String get unitUK => 'Великобритания';

  @override
  String get watchClockTitle => 'Часы';

  @override
  String get clockWatchSettingsSection => 'Часы на Apple Watch';

  @override
  String get clockSpeakTime => 'Проговаривание времени';

  @override
  String get clockSpeakTimeControlWithSilent => 'Регулировка бесшумным режимом';

  @override
  String get clockSpeakTimeAlways => 'Проговаривать всегда';

  @override
  String get clockSpeakTimeCharacterVoice => 'Голоса персонажей';

  @override
  String get clockChimes => 'Перезвон';

  @override
  String get clockChimesSchedule => 'Расписание';

  @override
  String get clockChimesHourly => 'Каждый час';

  @override
  String get clockChimesEvery30Minutes => 'Каждые 30 минут';

  @override
  String get clockChimesEvery15Minutes => 'Каждые 15 минут';

  @override
  String get clockChimesSound => 'Звуки';

  @override
  String get clockChimesBells => 'Колокольчики';

  @override
  String get clockChimesBirds => 'Птицы';

  @override
  String get clockTapticTime => 'Тактильное время';

  @override
  String get clockTapticTimeStyle => 'Стиль тактильного времени';

  @override
  String get clockTapticTimeDigits => 'Цифры';

  @override
  String get clockTapticTimeTerse => 'Кратко';

  @override
  String get clockTapticTimeMorse => 'Азбука Морзе';

  @override
  String get clockTapticTimeSpeed => 'Скорость тактильного времени';

  @override
  String get clockAndroidSyncSection => 'Синхронизация с часами Android';

  @override
  String get soundsHapticsTitle => 'Звуки, тактильные сигналы';

  @override
  String get soundsHapticsSection => 'Тактильные сигналы';

  @override
  String get soundsProminentHaptic => 'Чёткий тактильный сигнал';

  @override
  String get soundsHapticsFooter =>
      'Тактильный отклик Crown даёт ощущение щелчков при повороте колёсика. Чёткий тактильный сигнал заранее предупреждает о важных уведомлениях.';

  @override
  String get soundsGesturesSection => 'Жесты и сигналы';

  @override
  String get soundsAudioControlTitle => 'Управление на Apple Watch';

  @override
  String get soundsAudioControlNotice =>
      'Бесшумный режим, громкость сигналов и сила тактильных уведомлений настраиваются прямо на Apple Watch. watchOS управляет громкостью в реальном времени по отдельному протоколу NanoAudioControl, а не через синхронизацию настроек.';

  @override
  String get gesturesTitle => 'Жесты';

  @override
  String get gesturesHandSection => 'Жесты рукой';

  @override
  String get gesturesAllHandGestures => 'Все жесты рукой';

  @override
  String get gesturesHandFooter =>
      'Включите управление Apple Watch одной рукой с помощью двойного сжатия и взмаха запястьем.';

  @override
  String get gesturesDoubleTapPlayback => 'Воспроизведение';

  @override
  String get gesturesDoubleTapPlayPause => 'Воспроизведение / пауза';

  @override
  String get gesturesDoubleTapSkip => 'Пропустить';

  @override
  String get gesturesDoubleTapSmartStack => 'Смарт-стопка';

  @override
  String get gesturesDoubleTapAdvance => 'Листать';

  @override
  String get gesturesDoubleTapSelect => 'Выбрать';

  @override
  String get gesturesIgnoreVisionPro => 'Игнорировать в Apple Vision Pro';

  @override
  String get gesturesDoubleTapFooter =>
      'Дважды сожмите указательный и большой пальцы, чтобы управлять воспроизведением или просматривать Смарт-стопку.';

  @override
  String get gesturesWristCoverSection => 'Запястье и прикрытие';

  @override
  String get gesturesWristFlick => 'Взмах запястьем';

  @override
  String get gesturesWristCoverFooter =>
      'Отведите запястье, чтобы закрыть уведомления и таймеры, или прикройте экран ладонью, чтобы приглушить сигнал.';

  @override
  String get accessibilityTitle => 'Универсальный доступ';

  @override
  String get accessibilityVisionSection => 'Зрение';

  @override
  String get accessibilityZoom => 'Увеличение';

  @override
  String get accessibilityGrayscale => 'Оттенки серого';

  @override
  String get accessibilityReduceTransparency => 'Понижение прозрачности';

  @override
  String get accessibilityIncreaseContrast => 'Увеличение контраста';

  @override
  String get accessibilityOnOffLabels => 'Этикетки Вкл/Выкл';

  @override
  String get accessibilityButtonShapes => 'Фигуры кнопок';

  @override
  String get accessibilityMinimumBrightness => 'Минимальная яркость';

  @override
  String get accessibilityVisionFooter =>
      '«Минимальная яркость» повышает нижний порог подсветки экрана, чтобы текст лучше читался в темноте.';

  @override
  String get accessibilityMotionSection => 'Движение';

  @override
  String get accessibilityReduceMotion => 'Уменьшение движения';

  @override
  String get accessibilityAutoplayMessageEffects =>
      'Автовоспроизведение эффектов сообщений';

  @override
  String get accessibilityMotionFooter =>
      'Уменьшение движения ограничивает анимации интерфейса, включая параллакс значков и переходы приложений.';

  @override
  String get accessibilityHearingSection => 'Слух';

  @override
  String get accessibilityMonoAudio => 'Моно-аудио';

  @override
  String get accessibilityAudioBalance => 'Баланс звука';

  @override
  String get accessibilityAudioBalanceLeftShort => 'Л';

  @override
  String get accessibilityAudioBalanceRightShort => 'П';

  @override
  String get accessibilityAudioBalanceCenter => 'По центру';

  @override
  String accessibilityAudioBalanceLeft(int percent) {
    return 'Левый $percent%';
  }

  @override
  String accessibilityAudioBalanceRight(int percent) {
    return 'Правый $percent%';
  }

  @override
  String get accessibilityAudioBalanceFooter =>
      'Моно-аудио объединяет левый и правый каналы, а баланс регулирует относительную громкость между ними.';

  @override
  String get accessibilityMotorSection => 'Опорно-двигательный аппарат';

  @override
  String get accessibilityAssistiveTouch => 'AssistiveTouch';

  @override
  String get accessibilityQuickActions => 'Быстрые действия';

  @override
  String get accessibilityQuickActionsWhenAssistiveTouch =>
      'При включённом AssistiveTouch';

  @override
  String get accessibilityQuickActionsOn => 'Вкл.';

  @override
  String get accessibilityQuickActionsOff => 'Выкл.';

  @override
  String get accessibilityMotorFooter =>
      'AssistiveTouch и Быстрые действия позволяют управлять Apple Watch и отвечать на уведомления без касания экрана.';

  @override
  String get privacySensorsTitle => 'Конфиденциальность и датчики';

  @override
  String get privacyHeartSection => 'Сердце и уведомления';

  @override
  String get privacyHighHrThreshold => 'Порог высокого пульса';

  @override
  String get privacyLowHrThreshold => 'Порог низкого пульса';

  @override
  String privacyHrBpmValue(int bpm) {
    return '$bpm уд/мин';
  }

  @override
  String get privacyIrregularRhythmNotifications =>
      'Уведомления о нерегулярном ритме';

  @override
  String get privacyCardioFitnessNotifications =>
      'Уведомления о кардиовыносливости';

  @override
  String get privacyHeartFooter =>
      'Apple Watch предупредят, если пульс в состоянии покоя выйдет за выбранные пороги, либо при обнаружении нерегулярного ритма или низкой кардиовыносливости.';

  @override
  String get privacyHealthSensorsSection => 'Датчики здоровья и фитнеса';

  @override
  String get privacyFitnessTracking => 'Отслеживание фитнеса';

  @override
  String get privacyTimeInDaylight => 'Время на дневном свету';

  @override
  String get privacyHealthSensorsFooter =>
      'Датчики измеряют физическую активность, частоту дыхания во сне и время на дневном свету для показателей здоровья и активности.';

  @override
  String get privacyBloodOxygenMeasurements => 'Измерения кислорода в крови';

  @override
  String get privacyBloodOxygenInSleep => 'В режиме сна';

  @override
  String get privacyBloodOxygenInTheater => 'В режиме театра';

  @override
  String get privacyBloodOxygenFooter =>
      'Разрешите фоновые измерения уровня кислорода в крови в режиме сна или театра. В темноте может быть заметен яркий красный свет датчика.';

  @override
  String get privacyLockScreenSection =>
      'Конфиденциальность на экране блокировки';

  @override
  String get privacyShowComplicationsWhenLocked =>
      'Данные расширений при блокировке';

  @override
  String get privacyShowComplicationsLockedFooter =>
      'Если параметр выключен, личные данные в расширениях циферблата скрываются, пока Apple Watch заблокированы.';

  @override
  String get updateTermsTitle => 'Условия и положения';

  @override
  String get updateReadTerms => 'Прочитать условия и положения';

  @override
  String get updateTermsAgree => 'Принять';

  @override
  String get updateTermsLoadFailed =>
      'Не удалось загрузить текст соглашения. Обновите статус и попробуйте снова.';

  @override
  String get updateTermsReady =>
      'Прочитайте и примите лицензионное соглашение Apple ниже перед загрузкой обновления.';

  @override
  String get updateTermsLegacyUnavailable =>
      'В watchOS 5 нет меню «Обновление ПО» на самих часах. Соглашение Apple загружается прямо сюда — проверьте подключение к интернету и нажмите «Обновить статус», чтобы повторить.';

  @override
  String get pingWatchTitle => 'Найти часы';

  @override
  String get pingWatchQueued => 'Сигнал отправлен на Apple Watch.';

  @override
  String get pingWatchFailed => 'Не удалось отправить сигнал на Apple Watch.';

  @override
  String get restartWatchTitle => 'Перезагрузить Apple Watch';

  @override
  String get restartWatchConfirmDetail =>
      'Выполняется обычная перезагрузка Apple Watch без удаления данных. За один сеанс подключения можно отправить только один запрос, и функция недоступна во время редактирования циферблатов.';

  @override
  String get restartWatchAction => 'Перезагрузить';

  @override
  String get restartWatchQueued =>
      'Запрос на перезагрузку отправлен. Apple Watch скоро перезагрузятся.';

  @override
  String get restartWatchRejected =>
      'Запрос на перезагрузку отклонён. Завершите редактирование циферблатов или переподключитесь.';

  @override
  String get restartWatchUnavailable => 'Перезагрузка сейчас недоступна.';

  @override
  String get sysdiagnoseSectionTitle => 'Системная диагностика часов';

  @override
  String get sysdiagnoseListArchives => 'Список архивов Sysdiagnose';

  @override
  String get sysdiagnoseCollect => 'Собрать Sysdiagnose на часах';

  @override
  String get sysdiagnoseCollectConfirmTitle => 'Собрать Sysdiagnose на часах?';

  @override
  String get sysdiagnoseCollectConfirmDetail =>
      'На Apple Watch запустится безопасный сбор системной диагностики. Процесс занимает несколько минут и не удаляет данные.';

  @override
  String get sysdiagnoseCollectAction => 'Собрать';

  @override
  String get sysdiagnoseRequestQueued =>
      'Запрос поставлен в очередь. Ожидание ответа от часов.';

  @override
  String get sysdiagnoseRequestFailed =>
      'Не удалось отправить запрос Sysdiagnose.';

  @override
  String sysdiagnoseArchivesCount(int count) {
    String _temp0 = intl.Intl.pluralLogic(
      count,
      locale: localeName,
      other: '$count архива на Apple Watch',
      many: '$count архивов на Apple Watch',
      few: '$count архива на Apple Watch',
      one: '$count архив на Apple Watch',
      zero: 'На Apple Watch нет архивов Sysdiagnose',
    );
    return '$_temp0';
  }

  @override
  String get clockNewAlarm => 'Новый будильник на часах';

  @override
  String get clockEditAlarm => 'Изменить будильник';

  @override
  String get clockAlarmEditAction => 'Изменить';

  @override
  String get clockAlarmDeleteAction => 'Удалить';

  @override
  String get clockAlarmSaveAction => 'Сохранить';

  @override
  String get clockRepeatNever => 'Никогда';

  @override
  String get clockRepeatEveryDay => 'Каждый день';

  @override
  String get clockRepeatWeekdays => 'По будням';

  @override
  String get clockRepeatWeekends => 'По выходным';

  @override
  String get weekdayMonShort => 'Пн';

  @override
  String get weekdayTueShort => 'Вт';

  @override
  String get weekdayWedShort => 'Ср';

  @override
  String get weekdayThuShort => 'Чт';

  @override
  String get weekdayFriShort => 'Пт';

  @override
  String get weekdaySatShort => 'Сб';

  @override
  String get weekdaySunShort => 'Вс';

  @override
  String get clockAppUnavailableDirectOk =>
      'Зеркалирование с будильником телефона требует AOSP Clock. Прямое управление будильниками и таймерами на часах работает сразу.';

  @override
  String get clockRootRequiredDirectOk =>
      'Зеркалирование с будильником телефона требует Bridge с root-доступом. Прямое управление будильниками и таймерами на часах работает без root.';

  @override
  String get wifiSecurityLabel => 'Защита';

  @override
  String get wifiSecurityWpa2 => 'WPA2';

  @override
  String get wifiSecurityWpa2Wpa3 => 'WPA2/3';

  @override
  String get wifiSecurityWpa3 => 'WPA3';

  @override
  String get wifiHiddenNetwork => 'Скрытая сеть';

  @override
  String get healthConnectNewPermissionsHint =>
      'Доступны новые разрешения Health Connect для предоставления.';

  @override
  String get desktopFacesConnectToLoad =>
      'Подключите часы, чтобы загрузить их циферблаты.';

  @override
  String get desktopFacesRefreshForComplete =>
      'Обновите, чтобы загрузить полную коллекцию.';

  @override
  String get desktopFacesNoneReported => 'Установленные циферблаты не найдены.';

  @override
  String get desktopFacesTapToSelect =>
      'Нажмите на циферблат, чтобы сделать его текущим. Отметка обновляется после подтверждения часами.';

  @override
  String get desktopFacesRefresh => 'Обновить циферблаты';

  @override
  String get desktopFacesAddMakesCurrent =>
      'Добавленный циферблат станет текущим на часах.';

  @override
  String get desktopFacesTemplatesLoadError =>
      'Не удалось загрузить шаблоны циферблатов.';

  @override
  String get installedAppsTitle => 'Установленные приложения';

  @override
  String get watchAppsSearchPlaceholder => 'Поиск приложений';

  @override
  String get watchAppsUserSection => 'Установленные приложения';

  @override
  String get watchAppsBuiltInSection => 'Встроенные приложения Apple';

  @override
  String get watchAppsAvailableBuiltInSection =>
      'Доступные встроенные приложения';

  @override
  String get watchAppsOfflineBanner =>
      'Показан кэшированный список с последнего подключения. Подключите Apple Watch для обновления и управления приложениями.';

  @override
  String get watchAppsHydratingBanner =>
      'Синхронизация списка приложений с Apple Watch…';

  @override
  String get watchAppsConnectToLoad =>
      'Подключите Apple Watch, чтобы посмотреть установленные приложения.';

  @override
  String get watchAppsEmptyList => 'Apple Watch не передали список приложений.';

  @override
  String get watchAppsNoMatches => 'Приложения не найдены';

  @override
  String get watchAppsInstallingPlaceholder => 'Установка…';

  @override
  String get watchAppsInstallButton => 'Установить';

  @override
  String get watchAppsUninstallButton => 'Удалить приложение';

  @override
  String watchAppsUninstallConfirmTitle(String appName) {
    return 'Удалить «$appName»?';
  }

  @override
  String watchAppsUninstallConfirmMessage(String appName) {
    return 'Приложение «$appName» и его данные будут удалены с Apple Watch.';
  }

  @override
  String get watchAppsUninstallConfirmAction => 'Удалить';

  @override
  String get watchAppsDetailInfoSection => 'Сведения о приложении';

  @override
  String get watchAppsBundleIdLabel => 'Идентификатор';

  @override
  String get watchAppsVersionLabel => 'Версия';

  @override
  String get watchAppsTypeLabel => 'Тип';

  @override
  String get watchAppsTypeUser => 'Пользовательское';

  @override
  String get watchAppsTypeSystem => 'Встроенное Apple';

  @override
  String get watchAppsTypeUnknown => 'Неизвестно';

  @override
  String get watchAppsModeLabel => 'Режим';

  @override
  String get watchAppsModeWatchOnly => 'Только для часов';

  @override
  String get watchAppsModeIndependent => 'Независимое';

  @override
  String get watchAppsModeDependent => 'Зависит от компаньона';

  @override
  String get watchAppsCompanionIdLabel => 'Приложение-компаньон';

  @override
  String get watchAppsRemovabilityLabel => 'Удаление';

  @override
  String get watchAppsRemovabilityAllowed => 'Разрешено';

  @override
  String get watchAppsRemovabilityDisallowed => 'Ограничено';

  @override
  String get watchAppsRemovabilityNotPossible => 'Системное';

  @override
  String get watchAppsRemovabilityChecking =>
      'Ожидание подтверждения от Apple Watch о возможности удаления этого приложения.';

  @override
  String get watchAppsOfflineCannotModify =>
      'Подключите Apple Watch, чтобы удалять или устанавливать приложения.';

  @override
  String get watchAppsCannotBeRemoved =>
      'Это встроенное приложение необходимо для работы watchOS и не может быть удалено.';

  @override
  String get watchAppsRemovalDisallowed =>
      'Удаление этого приложения сейчас запрещено на Apple Watch.';

  @override
  String get watchAppsBetaTag => 'Бета';

  @override
  String get watchAppsProfileValidatedTag => 'Профиль подтверждён';

  @override
  String get watchAppsStatusQueued => 'Запрос отправлен на Apple Watch…';

  @override
  String get watchAppsStatusConfirmed => 'Подтверждено Apple Watch.';

  @override
  String get watchAppsStatusRejected =>
      'Запрос отклонён. Обновите список приложений и попробуйте снова.';

  @override
  String get watchAppsStatusFailed =>
      'Apple Watch не удалось выполнить запрос.';

  @override
  String watchAppsStatusFailedCode(String code) {
    return 'Apple Watch сообщили об ошибке $code.';
  }

  @override
  String get watchAppsStatusUnavailable =>
      'Apple Watch недоступны. Проверьте подключение и попробуйте снова.';

  @override
  String get watchAppsRefreshButton => 'Обновить';

  @override
  String watchStorageUsedOfCapacity(String used, String capacity) {
    return 'Занято $used из $capacity';
  }

  @override
  String get watchStorageCalculatingBanner => 'Подсчёт хранилища Apple Watch…';

  @override
  String get watchStorageOfflineBanner =>
      'Показаны последние сохранённые данные хранилища. Подключите Apple Watch для обновления или очистки кэша.';

  @override
  String get watchStorageConnectToLoad =>
      'Подключите Apple Watch, чтобы просмотреть использование хранилища.';

  @override
  String get watchStorageAppsSection => 'Приложения';

  @override
  String get watchStorageEmptyApps =>
      'Apple Watch не передали статистику по приложениям.';

  @override
  String get watchStorageAppBreakdownSection => 'Использование хранилища';

  @override
  String get watchStorageAppSize => 'Размер приложения';

  @override
  String get watchStorageDocsAndData => 'Документы и данные';

  @override
  String get watchStoragePurgeableCache => 'Очищаемый кэш';

  @override
  String get watchStorageVendorLabel => 'Разработчик';

  @override
  String get watchStoragePurgeButton => 'Очистить кэш';

  @override
  String watchStoragePurgeConfirmTitle(String appName) {
    return 'Очистить кэш «$appName»?';
  }

  @override
  String watchStoragePurgeConfirmMessage(String appName) {
    return 'На Apple Watch будет отправлен запрос на удаление временных кэшированных файлов «$appName». Само приложение и ваши данные сохранятся.';
  }

  @override
  String get watchStoragePurgeConfirmAction => 'Очистить кэш';

  @override
  String get watchStorageOfflineCannotPurge =>
      'Подключите Apple Watch, чтобы очистить кэш.';

  @override
  String get watchStoragePurgeNotSupported =>
      'Это приложение не поддерживает ручную очистку кэша в watchOS.';

  @override
  String get watchStorageStatusQueued => 'Запрос отправлен на Apple Watch…';

  @override
  String get watchStorageStatusConfirmed =>
      'Данные хранилища обновлены с Apple Watch.';

  @override
  String get watchStorageStatusPurgeConfirmed =>
      'Очистка кэша подтверждена Apple Watch.';

  @override
  String get watchStorageStatusRejected =>
      'Запрос отклонён. Обновите данные хранилища и попробуйте снова.';

  @override
  String get watchStorageStatusFailed =>
      'Apple Watch не удалось выполнить запрос хранилища.';

  @override
  String get watchStorageStatusUnavailable =>
      'Apple Watch недоступны. Проверьте подключение и попробуйте снова.';

  @override
  String watchStoragePurgeErrorBanner(String appName, String code) {
    return 'Не удалось очистить кэш $appName (ошибка $code).';
  }

  @override
  String get watchStorageCategoryApps => 'Приложения';

  @override
  String get watchStorageCategoryPhotos => 'Фото';

  @override
  String get watchStorageCategoryMedia => 'Медиа';

  @override
  String get watchStorageCategoryMessages => 'Сообщения';

  @override
  String get watchStorageCategoryBooks => 'Книги';

  @override
  String get watchStorageCategoryMail => 'Почта';

  @override
  String get watchStorageCategoryCloud => 'iCloud';

  @override
  String get watchStorageCategorySystem => 'watchOS';

  @override
  String get watchStorageCategoryOther => 'Другое';

  @override
  String get watchStorageCategoryUsed => 'Занято';

  @override
  String get appLayoutFeature => 'Раскладка и настройки приложений';

  @override
  String get appStoreTitle => 'App Store';

  @override
  String get appStoreAutomaticDownloadsSection => 'Автоматические загрузки';

  @override
  String get appStoreAutoDownloads => 'Автоматические загрузки';

  @override
  String get appStoreAutoUpdates => 'Автоматические обновления';

  @override
  String get appStoreFooter =>
      'Автоматически загружайте новые приложения, купленные на других устройствах, и устанавливайте обновления приложений watchOS.';

  @override
  String get appStoreAccountNotReadyBanner =>
      'Войдите в App Store на Apple Watch, чтобы настроить автоматические загрузки и обновления.';

  @override
  String get appStoreOfflineBanner =>
      'Показаны последние сохранённые настройки App Store. Подключите Apple Watch для внесения изменений.';

  @override
  String get appStoreConnectToLoad =>
      'Подключите Apple Watch, чтобы просмотреть настройки App Store.';

  @override
  String get appPrefsStatusQueued => 'Сохранение настройки на Apple Watch…';

  @override
  String get appPrefsStatusConfirmed => 'Сохранено на Apple Watch.';

  @override
  String get appPrefsStatusRejected => 'Изменение отклонено Apple Watch.';

  @override
  String get appPrefsStatusFailed =>
      'Apple Watch не удалось применить настройку.';

  @override
  String get appPrefsStatusUnavailable =>
      'Подключите Apple Watch, чтобы изменить эту настройку.';

  @override
  String get appPrefsOfflineBanner =>
      'Показаны последние сохранённые настройки. Подключите Apple Watch для внесения изменений.';

  @override
  String get appSwitcherHeader => 'Переключатель приложений';

  @override
  String get appSwitcherFavorites => 'Избранное';

  @override
  String get appSwitcherRecents => 'Недавние';

  @override
  String get appSwitcherFooter =>
      'Выберите, будет ли переключатель приложений показывать избранные или недавно использованные приложения.';

  @override
  String get appLayoutFavoritesHeader => 'Порядок избранных';

  @override
  String appLayoutFavoritesFooter(int count) {
    return 'В переключателе приложений можно закрепить до $count избранных приложений.';
  }

  @override
  String get appLayoutFavoritesEmpty =>
      'На Apple Watch не выбраны избранные приложения.';

  @override
  String get appLayoutAddFavorite => 'Добавить в избранное';

  @override
  String get appLayoutArrangementHeader => 'Расположение на экране «Домой»';

  @override
  String get appLayoutArrangementFooter =>
      'Измените порядок приложений в сетке на экране Apple Watch.';

  @override
  String get appLayoutArrangementEmpty =>
      'Подключите Apple Watch, чтобы загрузить расположение приложений.';

  @override
  String get appLayoutMoveUp => 'Вверх';

  @override
  String get appLayoutMoveDown => 'Вниз';

  @override
  String get appLayoutRemove => 'Удалить';

  @override
  String get appPrefsSectionHeader => 'Настройки приложения';

  @override
  String get appPrefsReturnToClock => 'Возврат к циферблату';

  @override
  String get appPrefsReturnDefault => 'По умолчанию';

  @override
  String get appPrefsReturnAlwaysInSession => 'Возврат во время сеанса';

  @override
  String get appPrefsAlwaysOnHeader => 'Конфиденциальность Always-On';

  @override
  String get appPrefsHideAppData => 'Скрывать данные приложения';

  @override
  String get appPrefsHideNotifications => 'Скрывать уведомления';

  @override
  String get appPrefsHideLiveActivities => 'Скрывать Live Activities';

  @override
  String get appPrefsLiveActivitiesHeader => 'Live Activities';

  @override
  String get appPrefsAllowLiveActivities => 'Разрешить Live Activities';

  @override
  String get appPrefsAutoLaunchBehavior => 'Автозапуск Live Activities';

  @override
  String get appPrefsAutoLaunchOff => 'Выкл.';

  @override
  String get appPrefsAutoLaunchSmartStack => 'Смарт-стопка';

  @override
  String get appPrefsAutoLaunchApp => 'Приложение';

  @override
  String get appPrefsResetToDefault => 'Сбросить по умолчанию';

  @override
  String get appPrefsNotificationsLink => 'Настройки уведомлений';

  @override
  String get displayAlwaysOnPrivacyHeader =>
      'Приватность Always-On по умолчанию';

  @override
  String get displayAlwaysOnPrivacyFooter =>
      'Скрывайте содержимое приложений, уведомления или Live Activities, когда запястье опущено.';

  @override
  String get displayLiveActivitiesHeader => 'Live Activities по умолчанию';

  @override
  String get displayAutoLaunchLiveActivities => 'Автозапуск Live Activities';

  @override
  String get generalDepthAutoLaunchHeader => 'При погружении под воду';

  @override
  String get generalDepthAutoLaunchBehavior => 'Автозапуск приложения';

  @override
  String get generalDepthBehaviorOff => 'Выкл.';

  @override
  String get generalDepthBehaviorSelectedApp => 'Выбранное приложение';

  @override
  String get generalDepthBehaviorWatchFace => 'Циферблат';

  @override
  String get generalDepthThreshold => 'Порог запуска';

  @override
  String get generalDepthThresholdImmediate => 'Сразу';

  @override
  String get generalDepthThresholdOneMeter => 'На глубине 1 м';

  @override
  String get generalDepthSelectedApp => 'Выбранное приложение';

  @override
  String get generalQuickSwitchHeader => 'Быстрое переключение кнопки действия';

  @override
  String get generalQuickSwitchEnabled => 'Быстрое переключение';

  @override
  String get generalQuickSwitchFooter =>
      'Удерживайте кнопку действия на Apple Watch Ultra для переключения между включёнными действиями.';

  @override
  String get watchAppInstallerFeature => 'Установка приложений и профили';

  @override
  String get watchAppInstallerTitle => 'Установить приложение (.ipa)';

  @override
  String get watchAppInstallerSectionHeader => 'Установка и профили';

  @override
  String get watchAppInstallerPickButton => 'Выбрать пакет .ipa';

  @override
  String get watchAppInstallerPickFooter =>
      'Выберите подписанный архив WatchKit .ipa или .zip (до 128 МиБ) для установки на Apple Watch.';

  @override
  String get watchAppInstallerConnectRequired =>
      'Подключите Apple Watch для установки подписанных приложений WatchKit.';

  @override
  String get watchAppInstallerCancelButton => 'Отменить установку';

  @override
  String get watchAppInstallerStagePreparing => 'Подготовка пакета…';

  @override
  String get watchAppInstallerStageUploading => 'Загрузка пакета…';

  @override
  String get watchAppInstallerStageFinalizing => 'Проверка пакета…';

  @override
  String get watchAppInstallerStageQueued => 'Отправлено на Apple Watch…';

  @override
  String get watchAppInstallerStageOpeningChannel =>
      'Открытие канала AppConduit…';

  @override
  String get watchAppInstallerStagePlaceholder =>
      'Установка заглушки приложения…';

  @override
  String get watchAppInstallerStageTransferring =>
      'Передача приложения на Apple Watch…';

  @override
  String get watchAppInstallerStageInstalling => 'Установка на Apple Watch…';

  @override
  String get watchAppInstallerStageCancelling => 'Отмена установки…';

  @override
  String get watchAppInstallerStageCompleted => 'Установлено на Apple Watch.';

  @override
  String get watchAppInstallerStageCancelled => 'Установка отменена.';

  @override
  String get watchAppInstallerStageFailed => 'Ошибка установки.';

  @override
  String get watchAppInstallerSummaryHeader => 'Сведения о пакете';

  @override
  String get watchAppInstallerBundleIdLabel => 'ID пакета';

  @override
  String get watchAppInstallerVersionLabel => 'Версия';

  @override
  String get watchAppInstallerUdidStatusLabel => 'Профиль обеспечения';

  @override
  String get watchAppInstallerUdidMatched => 'UDID часов совпадает';

  @override
  String get watchAppInstallerUdidMismatch => 'UDID часов не совпадает';

  @override
  String get watchAppInstallerUdidEnterprise => 'Корпоративный профиль';

  @override
  String get watchAppInstallerUdidUnchecked => 'UDID не проверен';

  @override
  String get watchAppInstallerUdidNone => 'Без встроенного профиля';

  @override
  String watchAppInstallerErrorCode(String code) {
    return 'Код ошибки: $code';
  }

  @override
  String watchAppInstallerMisErrorCode(String code) {
    return 'Ошибка MIS: $code';
  }

  @override
  String get watchAppInstallerPackageTooLarge =>
      'Размер пакета приложения превышает 128 МиБ.';

  @override
  String get watchAppInstallerPackageInvalid =>
      'Не удалось прочитать выбранный пакет приложения.';

  @override
  String get watchProfilesTitle => 'Профили обеспечения';

  @override
  String get watchProfilesInstallButton => 'Установить .mobileprovision';

  @override
  String get watchProfilesInstallFooter =>
      'Устанавливайте или удаляйте профили обеспечения Apple Watch (.mobileprovision, до 128 КиБ).';

  @override
  String get watchProfilesConnectRequired =>
      'Подключите Apple Watch для просмотра и управления профилями обеспечения.';

  @override
  String get watchProfilesOfflineBanner =>
      'Показаны последние загруженные профили. Подключите Apple Watch для установки или удаления профилей.';

  @override
  String get watchProfilesEmpty =>
      'На Apple Watch нет установленных профилей обеспечения.';

  @override
  String get watchProfilesCountLabel => 'Установленные профили';

  @override
  String get watchProfilesTeamLabel => 'Команда';

  @override
  String get watchProfilesAppIdLabel => 'ID приложения';

  @override
  String get watchProfilesUuidLabel => 'UUID';

  @override
  String get watchProfilesExpiresLabel => 'Истекает';

  @override
  String get watchProfilesExpiredBadge => 'Истёк';

  @override
  String get watchProfilesEnterpriseBadge => 'Корпоративный';

  @override
  String get watchProfilesRemoveButton => 'Удалить';

  @override
  String get watchProfilesRemoveTitle => 'Удалить профиль обеспечения?';

  @override
  String watchProfilesRemoveMessage(String name) {
    return 'Удалить «$name» с Apple Watch? Подписанные приложения, использующие этот профиль, могут перестать запускаться.';
  }

  @override
  String get watchProfilesStatusQueued => 'Отправка запроса на Apple Watch…';

  @override
  String get watchProfilesStatusConfirmed => 'Обновлено на Apple Watch.';

  @override
  String get watchProfilesStatusRejected => 'Запрос отклонён Apple Watch.';

  @override
  String get watchProfilesStatusFailed =>
      'Apple Watch не удалось выполнить операцию с профилем.';

  @override
  String get watchProfilesStatusUnavailable =>
      'Подключите Apple Watch для управления профилями обеспечения.';

  @override
  String get watchProfilesFileTooLarge =>
      'Размер профиля обеспечения превышает 128 КиБ.';

  @override
  String watchProfilesErrorDetail(String action, String code) {
    return 'Последняя ошибка ($action): $code';
  }

  @override
  String get watchProfilesActionFetch => 'загрузка';

  @override
  String get watchProfilesActionInstall => 'установка';

  @override
  String get watchProfilesActionRemove => 'удаление';

  @override
  String watchProfilesErrorCodeWithMis(String code, String misCode) {
    return '$code (ошибка MIS $misCode)';
  }

  @override
  String get watchConnectivityFeature => 'Плагины WatchConnectivity';

  @override
  String get watchConnectivityTitle => 'Подключение плагинов';

  @override
  String get watchConnectivitySectionHeader =>
      'Мост плагинов (WatchConnectivity)';

  @override
  String get watchConnectivityStatusHeader => 'Состояние службы';

  @override
  String get watchConnectivityDaemonReadyLabel => 'Служба часов (wcd)';

  @override
  String get watchConnectivityDaemonReadyYes => 'Готово';

  @override
  String get watchConnectivityDaemonReadyNo => 'Не готово';

  @override
  String get watchConnectivityFirstUnlockLabel => 'Часы разблокированы';

  @override
  String get watchConnectivityFirstUnlockYes => 'Разблокированы';

  @override
  String get watchConnectivityFirstUnlockNo => 'Заблокированы';

  @override
  String get watchConnectivityEndpointLabel => 'Локальная точка подключения';

  @override
  String get watchConnectivityCopyEndpoint => 'Скопировать адрес';

  @override
  String get watchConnectivityCopiedNotice => 'Скопировано в буфер обмена.';

  @override
  String get watchConnectivityOfflineBanner =>
      'Apple Watch не в сети. Вы всё равно можете разрешать, обновлять токены и отзывать локальные плагины; изменения синхронизируются при подключении.';

  @override
  String get watchConnectivityPairRequired =>
      'Создайте пару с Apple Watch для управления плагинами WatchConnectivity.';

  @override
  String get watchConnectivityReachableHeader =>
      'Доступные приложения на часах';

  @override
  String get watchConnectivityReachableBadge => 'Доступно';

  @override
  String get watchConnectivityDiscoveredHeader =>
      'Обнаруженные приложения на часах';

  @override
  String get watchConnectivityDiscoveredFooter =>
      'Сторонние приложения WatchKit, пытавшиеся связаться с плагином.';

  @override
  String get watchConnectivityTransfersHeader => 'Активные передачи';

  @override
  String get watchConnectivityTransferOutgoing => 'Исходящая';

  @override
  String get watchConnectivityTransferIncoming => 'Входящая';

  @override
  String get watchConnectivityTransferKindFile => 'Файл';

  @override
  String get watchConnectivityTransferKindUserInfo => 'Пользовательские данные';

  @override
  String get watchConnectivityPendingHeader => 'Ожидающие приложения Android';

  @override
  String get watchConnectivityPendingFooter =>
      'Приложения Android, пытавшиеся подключиться к WatchConnectivityPluginService. Нажмите «Разрешить», чтобы проверить подпись и привязать приложение Watch.';

  @override
  String get watchConnectivityBindingsHeader => 'Разрешённые плагины';

  @override
  String get watchConnectivityBindingsFooter =>
      'Только явно разрешённые сторонние приложения могут обмениваться сообщениями, контекстом, userInfo и файлами. Системные ID Apple (com.apple.*) строго запрещены.';

  @override
  String get watchConnectivityBindingsEmpty =>
      'Для этих Apple Watch ещё нет разрешённых плагинов.';

  @override
  String watchConnectivityClientsConnected(int count) {
    return 'Подключено: $count';
  }

  @override
  String get watchConnectivityApproveButton => 'Разрешить плагин';

  @override
  String get watchConnectivityApproveAction => 'Разрешить';

  @override
  String get watchConnectivityRevokeButton => 'Отозвать';

  @override
  String get watchConnectivityRotateButton => 'Сменить токен';

  @override
  String get watchConnectivityRevokeTitle => 'Отозвать доступ плагина?';

  @override
  String watchConnectivityRevokeMessage(String name, String bundleId) {
    return 'Отозвать доступ «$name» ($bundleId)? Активные подключения плагина будут немедленно разорваны.';
  }

  @override
  String get watchConnectivityDialogTitle => 'Разрешить плагин';

  @override
  String get watchConnectivityPluginNameLabel => 'Название плагина';

  @override
  String get watchConnectivityPluginNamePlaceholder => 'Мой плагин';

  @override
  String get watchConnectivityDisplayNameLabel =>
      'Отображаемое имя (необязательно)';

  @override
  String get watchConnectivityAndroidPackageLabel => 'Пакет Android';

  @override
  String get watchConnectivityAndroidPackagePlaceholder =>
      'com.example.androidplugin';

  @override
  String get watchConnectivityCertSha256Label => 'SHA-256 сертификата подписи';

  @override
  String get watchConnectivityCertSha256Placeholder =>
      '64 строчных hex-символа';

  @override
  String get watchConnectivityWatchBundleLabel => 'Bundle ID приложения Watch';

  @override
  String get watchConnectivityWatchBundlePlaceholder =>
      'com.example.MyWatchApp';

  @override
  String get watchConnectivityValidationAppleReserved =>
      'Системные Bundle ID Apple (com.apple.*) строго запрещены.';

  @override
  String get watchConnectivityValidationInvalidBundle =>
      'Введите корректный Bundle ID в формате reverse-DNS (например, com.example.MyApp).';

  @override
  String get watchConnectivityValidationInvalidName =>
      'Введите название плагина (до 80 символов).';

  @override
  String get watchConnectivityValidationInvalidDisplayName =>
      'Отображаемое имя не должно превышать 120 символов.';

  @override
  String get watchConnectivityValidationInvalidPackage =>
      'Введите корректное имя пакета Android.';

  @override
  String get watchConnectivityValidationInvalidCert =>
      'Введите 64 строчных hex-символа SHA-256.';

  @override
  String get watchConnectivityTokenDialogTitle => 'Одноразовый токен плагина';

  @override
  String get watchConnectivityTokenDialogMessage =>
      'Скопируйте токен сейчас. Он не хранится в открытом виде и больше не будет показан после закрытия окна.';

  @override
  String get watchConnectivityCopyToken => 'Скопировать токен';

  @override
  String get watchConnectivityStatusApproved => 'Плагин разрешён.';

  @override
  String get watchConnectivityStatusRevoked => 'Доступ плагина отозван.';

  @override
  String get watchConnectivityStatusRotated => 'Токен плагина обновлён.';

  @override
  String get watchConnectivityStatusRejected => 'Запрос отклонён.';

  @override
  String get watchConnectivityStatusUnavailable =>
      'Управление WatchConnectivity недоступно.';

  @override
  String get appleAccountTitle => 'Аккаунт Apple';

  @override
  String get appleAccountSignedInBadge => 'Вход выполнен';

  @override
  String get appleAccountSignedOutBadge => 'Вход не выполнен';

  @override
  String get appleAccountActionRequiredBadge => 'Требуется действие';

  @override
  String get appleAccountCompanionSection => 'Аккаунт Apple на компаньоне';

  @override
  String get appleAccountCompanionFooter =>
      'Учётные данные хранятся в локальном зашифрованном хранилище и никогда не записываются в журналы или настройки.';

  @override
  String get appleAccountStatusRow => 'Статус';

  @override
  String get appleAccountAuthTypeRow => 'Аутентификация';

  @override
  String get appleAccountAnisetteModeLabel => 'Источник Anisette';

  @override
  String get appleAccountAnisetteWatchHardware => 'Часы (аппаратно)';

  @override
  String get appleAccountAnisetteCompanionProxied => 'Сервер компаньона';

  @override
  String get appleAccountAnisetteUrlLabel => 'URL сервера Anisette';

  @override
  String get appleAccountAnisetteUrlPlaceholder =>
      'https://anisette.example.com';

  @override
  String get appleAccountAnisetteUrlInvalid =>
      'Введите корректный HTTPS URL (например, https://anisette.example.com).';

  @override
  String get appleAccountWatchRequiredForHardwareAnisette =>
      'Подключите Apple Watch для входа через аппаратный Anisette часов или выберите сервер компаньона.';

  @override
  String get appleAccountEmailLabel => 'Аккаунт Apple';

  @override
  String get appleAccountEmailPlaceholder => 'name@example.com';

  @override
  String get appleAccountPasswordLabel => 'Пароль';

  @override
  String get appleAccountPasswordPlaceholder => 'Обязательно';

  @override
  String get appleAccountSignInButton => 'Войти';

  @override
  String get appleAccountSigningIn => 'Выполняется вход…';

  @override
  String get appleAccountVerifyingTwoFactor => 'Проверка кода 2FA…';

  @override
  String get appleAccountTokenReadinessSection =>
      'Готовность токенов хранилища';

  @override
  String get appleAccountTokenMediaPurchases => 'Медиа и покупки';

  @override
  String get appleAccountTokenICloud => 'iCloud';

  @override
  String get appleAccountTokenPassbook => 'Apple Pay (Passbook)';

  @override
  String get appleAccountTokenReady => 'Готов';

  @override
  String get appleAccountTokenMissing => 'Отсутствует';

  @override
  String get appleAccountSignOutButton => 'Выйти';

  @override
  String get appleAccountSignOutDialogTitle => 'Выйти из аккаунта Apple?';

  @override
  String get appleAccountSignOutDialogMessage =>
      'Сохранённые токены аккаунта Apple будут удалены с этого устройства.';

  @override
  String get appleAccountSignOutAlsoRemoveFromWatch =>
      'Также удалить синхронизированные аккаунты с Apple Watch';

  @override
  String get appleAccountTwoFactorTitle => 'Двухфакторная аутентификация';

  @override
  String get appleAccountTwoFactorTrustedDeviceMessage =>
      'Введите 6-значный код подтверждения с одного из ваших доверенных устройств Apple.';

  @override
  String appleAccountTwoFactorSmsMessage(String phone) {
    return 'Введите 6-значный код подтверждения, отправленный по SMS на номер $phone.';
  }

  @override
  String get appleAccountTwoFactorCodePlaceholder => '6-значный код';

  @override
  String get appleAccountTwoFactorVerifyButton => 'Подтвердить';

  @override
  String get appleAccountTwoFactorResendPush =>
      'Отправить повторно на устройства';

  @override
  String get appleAccountTwoFactorUseSms => 'Отправить код по SMS';

  @override
  String get appleAccountTwoFactorSelectPhoneTitle =>
      'Выберите доверенный номер телефона';

  @override
  String get appleAccountTwoFactorInvalidCode =>
      'Неверный код подтверждения. Попробуйте ещё раз.';

  @override
  String get appleAccountTwoFactorCodeMustBeSixDigits =>
      'Введите 6-значный цифровой код.';

  @override
  String get appleAccountEnterTwoFactorCode => 'Ввести код подтверждения';

  @override
  String get appleAccountWatchSection => 'Аккаунты на Apple Watch';

  @override
  String get appleAccountWatchConnectHint =>
      'Подключите Apple Watch для просмотра и синхронизации аккаунтов на часах.';

  @override
  String get appleAccountICloudRow => 'iCloud';

  @override
  String get appleAccountMediaPurchasesRow => 'Медиа и покупки';

  @override
  String get appleAccountWatchPresent => 'Вход выполнен';

  @override
  String get appleAccountWatchNotSignedIn => 'Нет входа';

  @override
  String get appleAccountWatchHardwareSection => 'Готовность аппаратуры часов';

  @override
  String get appleAccountWatchAkDeviceRow => 'Идентификатор часов';

  @override
  String get appleAccountWatchHardwareAnisetteRow => 'Аппаратный Anisette';

  @override
  String get appleAccountWatchAnisetteOnDemand => 'По запросу';

  @override
  String get appleAccountWatchAnisetteUnlockWatch => 'Разблокируйте часы';

  @override
  String get appleAccountRefreshWatchAccounts => 'Обновить аккаунты на часах';

  @override
  String get appleAccountSyncMediaButton => 'Синхронизировать Медиа и покупки';

  @override
  String get appleAccountSyncICloudButton => 'Синхронизировать iCloud';

  @override
  String get appleAccountRemoveFromWatchButton => 'Удалить с часов';

  @override
  String get appleAccountRemoveDialogTitle => 'Удалить аккаунт с Apple Watch?';

  @override
  String get appleAccountRemoveMediaAction => 'Удалить Медиа и покупки';

  @override
  String get appleAccountRemoveICloudAction => 'Удалить iCloud';

  @override
  String get appleAccountRawPasswordDialogTitle =>
      'Требуется одноразовый ввод пароля';

  @override
  String get appleAccountRawPasswordDialogMessage =>
      'Беспарольные токены iCloud (PLT + idmsdata) отсутствуют в хранилище. Введите пароль аккаунта Apple один раз для синхронизации iCloud на Apple Watch. Пароль не сохраняется.';

  @override
  String get appleAccountSyncAction => 'Синхронизировать';

  @override
  String appleAccountPromptBanner(String accountType) {
    return 'Apple Watch запросили подтверждение для $accountType.';
  }

  @override
  String get appleAccountPromptRespondButton => 'Ответить';

  @override
  String get appleAccountPromptDialogTitle => 'Ответ на запрос аккаунта часов';

  @override
  String get appleAccountPromptDialogMessage =>
      'Введите одноразовые учётные данные, запрошенные Apple Watch. Они не сохраняются.';

  @override
  String get appleAccountPromptCredentialPlaceholder =>
      'Пароль или код подтверждения';

  @override
  String get appleAccountPromptSubmitButton => 'Отправить';

  @override
  String get appleAccountSyncStateSyncing =>
      'Синхронизация аккаунта Apple с Apple Watch…';

  @override
  String get appleAccountSyncStateSynced =>
      'Аккаунт Apple синхронизирован с Apple Watch.';

  @override
  String appleAccountSyncStateFailed(String reason) {
    return 'Ошибка синхронизации аккаунта на часах ($reason).';
  }

  @override
  String appleAccountErrorBanner(String code) {
    return 'Ошибка аккаунта Apple: $code';
  }

  @override
  String get appleAccountCommandQueued => 'Запрос отправлен.';

  @override
  String appleAccountCommandRejected(String code) {
    return 'Запрос отклонён ($code).';
  }

  @override
  String get appleAccountCommandUnavailable =>
      'Служба аккаунта Apple недоступна.';

  @override
  String get walletAndApplePayTitle => 'Wallet и Apple Pay';

  @override
  String get walletPassesSectionTitle => 'Карты и билеты Wallet (.pkpass)';

  @override
  String get walletPassesSectionFooter =>
      'Обновление устанавливает базовое состояние синхронизации Wallet и отображает карты, отправленные в текущей сессии, а также обновления с Apple Watch.';

  @override
  String get walletImportPassButton => 'Импортировать .pkpass';

  @override
  String get walletRefreshButton => 'Обновить';

  @override
  String get walletConnectToSyncHint =>
      'Подключите Apple Watch для синхронизации файлов .pkpass.';

  @override
  String get walletNoPassesSynced =>
      'В этой сессии карты ещё не синхронизировались.';

  @override
  String get walletSyncPhaseIdle => 'Ожидание';

  @override
  String get walletSyncPhaseReconciling => 'Сверка состояния…';

  @override
  String get walletSyncPhasePushing => 'Отправка карты…';

  @override
  String get walletSyncPhaseRemoving => 'Удаление карты…';

  @override
  String get walletSyncPhaseSynced => 'Синхронизировано';

  @override
  String get walletSyncPhaseError => 'Ошибка синхронизации';

  @override
  String get walletBaselineReconciled => 'База сверена';

  @override
  String get walletBaselineNotReconciled => 'Ожидается сверка';

  @override
  String walletUploadingPass(String fileName, int percent) {
    return 'Загрузка $fileName ($percent%)…';
  }

  @override
  String walletTransferProgress(int percent) {
    return 'Передача на Apple Watch ($percent%)…';
  }

  @override
  String get walletPassStyleBoardingPass => 'Посадочный талон';

  @override
  String get walletPassStyleCoupon => 'Купон';

  @override
  String get walletPassStyleEventTicket => 'Билет';

  @override
  String get walletPassStyleStoreCard => 'Карта магазина';

  @override
  String get walletPassStyleGeneric => 'Карта';

  @override
  String get walletBadgeNfc => 'NFC';

  @override
  String get walletBadgeBarcode => 'Штрихкод';

  @override
  String walletPassExpires(String date) {
    return 'Действует до $date';
  }

  @override
  String get walletPassRemoveButton => 'Удалить';

  @override
  String get walletPassRemoveDialogTitle => 'Удалить карту с Apple Watch?';

  @override
  String walletPassRemoveDialogMessage(String passName) {
    return 'Удалить «$passName» из Apple Wallet на ваших Apple Watch?';
  }

  @override
  String get walletCommandQueued => 'Запрос Wallet отправлен.';

  @override
  String walletCommandRejected(String code) {
    return 'Запрос Wallet отклонён ($code).';
  }

  @override
  String get walletCommandUnavailable => 'Служба Wallet недоступна.';

  @override
  String get walletRateLimitedBanner =>
      'Подождите несколько секунд перед повторной проверкой готовности.';

  @override
  String get walletReadinessSectionTitle => 'Готовность автономного Apple Pay';

  @override
  String get walletReadinessSectionFooter =>
      'Платёжные карты хранятся в аппаратном модуле Secure Element часов Apple Watch и добавляются непосредственно на часах.';

  @override
  String get walletReadinessAppleAccountRow => 'Аккаунт Apple и токен Wallet';

  @override
  String get walletReadinessAppleAccountReady => 'Готово (токен Wallet)';

  @override
  String get walletReadinessAppleAccountSignedInNoAuth =>
      'Вход выполнен · Нет токена Wallet';

  @override
  String get walletReadinessAppleAccountNotSignedIn => 'Вход не выполнен';

  @override
  String get walletReadinessPasscodeRow => 'Код-пароль часов';

  @override
  String get walletReadinessPasscodeSetUnlocked => 'Задан · Разблокированы';

  @override
  String get walletReadinessPasscodeSetLocked => 'Задан · Заблокированы';

  @override
  String get walletReadinessPasscodeNotSet => 'Не задан (обязателен)';

  @override
  String get walletReadinessPasscodeUnknown => 'Подключите часы для проверки';

  @override
  String get walletReadinessRelayRow => 'Интернет-ретранслятор часов';

  @override
  String walletReadinessRelayActive(int flows) {
    return 'Активен ($flows потоков)';
  }

  @override
  String get walletReadinessRelayLegacyS3 => 'Устаревшее соединение S3';

  @override
  String get walletReadinessRelayStandby => 'Ожидание';

  @override
  String get walletReadinessRelayOffline => 'Часы не подключены';

  @override
  String get walletReadinessApplePayEndpointsRow => 'Серверы Apple Pay и APNs';

  @override
  String get walletReadinessAppStoreEndpointsRow =>
      'Серверы App Store (Bag и CDN)';

  @override
  String get walletReadinessEndpointsReachable => 'Доступны';

  @override
  String get walletReadinessEndpointsDegraded => 'Частично доступны';

  @override
  String get walletReadinessEndpointsUnreachable => 'Недоступны';

  @override
  String get walletReadinessEndpointsNotChecked => 'Ещё не проверялось';

  @override
  String get walletReadinessCheckButton => 'Проверить готовность';

  @override
  String get walletReadinessViaSocks => 'Через SOCKS5-прокси';

  @override
  String get walletAddCardGuideTitle => 'Как добавить карту на Apple Watch';

  @override
  String get walletAddCardGuideSteps =>
      '1. Войдите в аккаунт Apple и синхронизируйте iCloud с Apple Watch.\n2. Убедитесь, что на часах задан код-пароль и они разблокированы.\n3. Откройте Wallet на Apple Watch, нажмите «Добавить карту» (+), введите реквизиты карты и подтвердите её в банке прямо на часах.\n\nКарты записываются напрямую в аппаратный Secure Element часов.';

  @override
  String get appStoreReadinessSectionTitle => 'Готовность App Store на часах';

  @override
  String get appStoreReadinessSectionFooter =>
      'Проверяет статус аккаунта «Медиа и покупки», интернет-ретранслятор часов и серверы App Store (bag.itunes.apple.com, is1-ssl.mzstatic.com).';

  @override
  String get appStoreReadinessAccountRow => 'Аккаунт «Медиа и покупки»';

  @override
  String get appStoreReadinessAccountReady => 'Готово';

  @override
  String get appStoreReadinessAccountMissing => 'Требуется вход';

  @override
  String get watchReadinessCommandQueued => 'Проверка готовности запущена.';

  @override
  String get watchReadinessCommandUnavailable =>
      'Служба проверки готовности недоступна.';

  @override
  String watchReadinessCommandRejected(String code) {
    return 'Не удалось проверить готовность ($code).';
  }

  @override
  String get appleAccountEmailRequired =>
      'Введите адрес электронной почты аккаунта Apple.';

  @override
  String get appleAccountPasswordRequired =>
      'Введите пароль от аккаунта Apple.';

  @override
  String get walletPassFileTooLarge =>
      'Файл карты слишком большой (максимум 8 МиБ).';

  @override
  String get walletPassFileEmpty => 'Выбранный файл карты пуст.';

  @override
  String get walletPassFileInvalid =>
      'Выбранный файл не является корректным файлом Apple Wallet (.pkpass).';

  @override
  String get appleErrorWatchNotConnected => 'Apple Watch не подключены.';

  @override
  String get appleErrorSessionMismatch =>
      'Сессия с часами изменилась. Повторите попытку.';

  @override
  String get appleErrorInvalidAnisetteUrl =>
      'Введите корректный HTTPS-адрес сервера Anisette.';

  @override
  String get appleErrorRateLimited =>
      'Слишком много запросов. Подождите немного и повторите попытку.';

  @override
  String get appleErrorBusy => 'Другая операция уже выполняется. Подождите.';

  @override
  String get appleErrorWalletSyncTimeout =>
      'Истекло время ожидания синхронизации Wallet с Apple Watch.';

  @override
  String get appleErrorInvalidCredentials =>
      'Неверный адрес электронной почты или пароль аккаунта Apple.';

  @override
  String get appleErrorNetworkFailed =>
      'Сетевой запрос не выполнен. Проверьте подключение и повторите попытку.';

  @override
  String get appStoreReadinessVaultOnly => 'Готово к отправке на часы';

  @override
  String get appleAccountAuthTypeHsa2 => 'Двухфакторная аутентификация';

  @override
  String get appleAccountAuthTypeHsa1 => 'Двухэтапная проверка';

  @override
  String get appleAccountAuthTypeSa => 'Стандартный пароль';

  @override
  String get appleAccountAuthTypeManaged => 'Управляемый аккаунт Apple';

  @override
  String get unlockWatchWithPhoneTitle =>
      'Разблокировка Apple Watch с телефона';

  @override
  String get unlockWatchWithPhoneSubtitle =>
      'При разблокировке телефона ваши Apple Watch на запястье разблокируются автоматически.';

  @override
  String get unlockWatchWithPhoneSetupPrompt =>
      'Введите код-пароль на Apple Watch, чтобы завершить настройку разблокировки с телефона.';

  @override
  String get unlockWatchWithPhoneSetupFailed =>
      'Не удалось настроить разблокировку с телефона. Убедитесь, что на Apple Watch задан код-пароль, держите часы рядом и повторите попытку.';

  @override
  String get unlockWatchWhenWornTitle => 'Разблокировать при надевании';

  @override
  String get unlockWatchWhenWornSubtitle =>
      'Разблокировать Apple Watch, когда вы надеваете их при уже разблокированном телефоне.';

  @override
  String get unlockWatchSecurePhoneRequired =>
      'Установите блокировку экрана телефона (PIN, графический ключ или пароль) для разблокировки Apple Watch.';

  @override
  String get unlockPhoneWithWatchTitle =>
      'Разблокировка телефона с Apple Watch';

  @override
  String get unlockPhoneWithWatchReset => 'Сбросить регистрацию разблокировки';

  @override
  String get unlockPhoneWithWatchResetConfirm =>
      'Регистрация разблокировки на этом телефоне будет очищена. Вы сможете настроить её снова без повторного сопряжения Apple Watch.';

  @override
  String get unlockStatusConnectWatch =>
      'Подключите сопряжённые Apple Watch, чтобы продолжить.';

  @override
  String get unlockStatusNeedsPrivilege =>
      'Для разблокировки телефона требуется привилегированный модуль Bridge.';

  @override
  String get unlockStatusUnsupportedAndroid =>
      'Разблокировка телефона с Apple Watch требует Android 14 или новее.';

  @override
  String get unlockStatusCredentialCancelled =>
      'Подтверждение учётных данных телефона отменено. Подтвердите PIN-код, графический ключ или пароль, чтобы продолжить.';

  @override
  String get unlockStatusFailed =>
      'Проверка не удалась. Наденьте разблокированные Apple Watch, поднесите их к телефону и повторите попытку.';

  @override
  String get unlockStatusActive => 'Активно';

  @override
  String get unlockStatusSetupPending => 'Ожидание код-пароля на Apple Watch…';

  @override
  String get unlockStatusPhoneCredentialRequired =>
      'Разблокируйте телефон один раз с помощью PIN-кода, графического ключа или пароля, чтобы активировать разблокировку часами.';

  @override
  String get clockAlarmSnoozeNote =>
      'Нажатие «Повторить» или «Стоп» на Apple Watch передаётся на сработавший будильник телефона. На Apple Watch повтор будильника длится 9 минут.';

  @override
  String get weatherLocationsTitle => 'Города погоды';

  @override
  String get weatherLocationsDescription =>
      'Эти сохранённые города отправляются в приложение «Погода» на Apple Watch. Прогноз часы загружают самостоятельно с серверов Apple.';

  @override
  String get weatherNoCities =>
      'Городов пока нет. Добавьте город, чтобы сформировать список для часов.';

  @override
  String get weatherAddCity => 'Добавить город';

  @override
  String get weatherEditCity => 'Изменить город';

  @override
  String get weatherManualEntryHeader => 'Параметры города';

  @override
  String get weatherCityName => 'Название города';

  @override
  String get weatherCityTimeZone => 'Часовой пояс';

  @override
  String get weatherCityTimeZoneHint => 'Например: America/Chicago';

  @override
  String get weatherCityLatitude => 'Широта';

  @override
  String get weatherCityLongitude => 'Долгота';

  @override
  String get weatherCityInvalid =>
      'Введите название города, широту от -90 до 90, долготу от -180 до 180 и корректный часовой пояс IANA.';

  @override
  String get weatherCityDuplicate =>
      'Город с такими же координатами уже есть в списке.';

  @override
  String get weatherSaveCity => 'Сохранить';

  @override
  String weatherMoveCityUp(String name) {
    return 'Поднять «$name» выше';
  }

  @override
  String weatherMoveCityDown(String name) {
    return 'Опустить «$name» ниже';
  }

  @override
  String weatherDeleteCityAction(String name) {
    return 'Удалить «$name»';
  }

  @override
  String get weatherDeleteAction => 'Удалить';

  @override
  String weatherDeleteCityTitle(String name) {
    return 'Удалить $name?';
  }

  @override
  String get weatherDeleteCityMessage =>
      'Город будет удалён с часов при следующей отправке списка городов.';

  @override
  String get weatherSendCities => 'Отправить на Apple Watch';

  @override
  String get weatherPushQueued => 'Отправка списка городов на Apple Watch…';

  @override
  String get weatherPushConfirmed =>
      'Список городов доставлен на Apple Watch. Проверьте приложение «Погода» на часах.';

  @override
  String get weatherPushRejected =>
      'Список городов отклонён. Проверьте названия, координаты, дубликаты и часовые пояса IANA.';

  @override
  String get weatherPushUnavailable =>
      'Подключите Apple Watch и повторите попытку.';

  @override
  String get weatherPushFailed =>
      'Не удалось доставить список городов на Apple Watch.';

  @override
  String get weatherSaveFailed => 'Не удалось сохранить список городов.';

  @override
  String get weatherClearWatchTitle => 'Очистить список городов на часах?';

  @override
  String get weatherClearWatchMessage =>
      'На часы будет отправлен пустой список, и после синхронизации в приложении «Погода» не останется сохранённых городов.';

  @override
  String get weatherClearWatchAction => 'Очистить список на часах';

  @override
  String get weatherSearchCity => 'Поиск по офлайн-каталогу городов';

  @override
  String get weatherSearchNoResults => 'Подходящие города не найдены.';

  @override
  String get weatherCityDataSource =>
      'Полностью офлайн-поиск по встроенному каталогу GeoNames (CC BY 4.0). Поисковые запросы не покидают устройство.';

  @override
  String updateErrorWithDomain(String domain, String code) {
    return '$domain (ошибка $code)';
  }

  @override
  String updateErrorCode(String code) {
    return 'Ошибка обновления $code';
  }

  @override
  String get updateErrorHintCatalogDownload =>
      'Apple Watch не удалось загрузить каталог обновлений Apple. Подключите Apple Watch к Wi-Fi, проверьте доступ к интернету и повторите проверку.';

  @override
  String get updateErrorHintCompanionVersion =>
      'Для установки этого обновления watchOS требуется более новая версия совместимости компаньона. Обновите приложение Bridge и повторите попытку.';

  @override
  String get updateErrorHintMobileAssetNetwork =>
      'Загрузка обновления прервалась или истекло время ожидания. Подключите Apple Watch к стабильной сети Wi-Fi, оставьте их на зарядке и повторите попытку.';

  @override
  String updateRebootingStatus(String version) {
    return 'Часы перезагружаются для завершения установки watchOS $version — держите их на зарядке и рядом.';
  }

  @override
  String get updateResetCheckpoint => 'Сбросить и проверить снова';

  @override
  String get updateResetCheckpointTitle =>
      'Сбросить незавершённый статус установки?';

  @override
  String get updateResetCheckpointConfirm =>
      'Продолжайте, только если установка на Apple Watch не началась. Не нажимайте, если на экране часов сейчас отображается логотип Apple или кольцо прогресса установки.';

  @override
  String get updateChecklist =>
      'Перед обновлением: положите Apple Watch на зарядку с зарядом не менее 50%, подключите часы к Wi-Fi для более быстрой загрузки и разблокируйте их при запросе.';
}
