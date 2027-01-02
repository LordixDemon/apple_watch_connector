// ignore: unused_import
import 'package:intl/intl.dart' as intl;
import 'app_localizations.dart';

// ignore_for_file: type=lint

/// The translations for Chinese (`zh`).
class AppLocalizationsZh extends AppLocalizations {
  AppLocalizationsZh([String locale = 'zh']) : super(locale);

  @override
  String get notificationImages => '包含图片与贴纸';

  @override
  String get nowPlayingEnabled => '正在播放控制';

  @override
  String get weatherMapsCompass => '天气、地图与指南针';

  @override
  String get bluetoothAdapter => '蓝牙适配器';

  @override
  String get bluetoothController => '蓝牙控制器';

  @override
  String get refreshBluetoothAdapters => '刷新适配器';

  @override
  String get bluetoothAdaptersLoading => '正在查找蓝牙适配器…';

  @override
  String get bluetoothAdaptersEmpty => '未找到蓝牙适配器。请接入适配器后刷新列表。';

  @override
  String get bluetoothAdapterChoiceHint => '为手表选择适配器。所选适配器会用于后续连接。';

  @override
  String get bluetoothAdapterDisconnectHint => '更换蓝牙适配器前，请先断开手表连接。';

  @override
  String get bluetoothAdapterMissing => '已保存的适配器不可用';

  @override
  String get bluetoothAdapterMissingHint => '请重新连接已保存的适配器，或改选其他适配器。手表配对关系会保留。';

  @override
  String get bluetoothAdapterDiscoveryFailed =>
      '无法读取蓝牙适配器。请确认 BlueZ 正在运行，然后刷新列表。';

  @override
  String get bluetoothAdapterSaveFailed =>
      '无法读取或保存适配器设置。请检查应用状态文件夹的访问权限，然后重新选择适配器。';

  @override
  String get bluetoothAdapterSaved => '蓝牙适配器已保存。';

  @override
  String get opticalScanTitle => '配对 Apple Watch';

  @override
  String get opticalPairWithCamera => '用相机配对';

  @override
  String get opticalScanHint => '让配对动画保持在取景框内，然后点按“扫描”。读取过程中请保持手机稳定。';

  @override
  String get opticalScan => '扫描';

  @override
  String get opticalNoMatch => '未识别到配对动画。请把相机对准手表后重试。';

  @override
  String get opticalRecognizedTitle => '已找到 Apple Watch';

  @override
  String opticalRecognizedDetail(String name) {
    return '已识别 $name 的配对码。下一步是蓝牙认证。';
  }

  @override
  String opticalReplaceDetail(String name) {
    return '已识别 $name 的配对码。手表需要处于等待新配对的状态。替换前会先备份原有的加密配对。';
  }

  @override
  String get opticalReplacePair => '替换已保存的配对';

  @override
  String get opticalStartPairing => '配对手表';

  @override
  String opticalAnalyzedFrames(int count) {
    return '已分析 $count 帧';
  }

  @override
  String get opticalPairingLab => '光学配对实验室';

  @override
  String get opticalCaptureHint =>
      '让配对动画保持在取景框内。可录制一小段样本以测试光学解码器。识别功能尚未启用。离开此页面时样本会被删除。';

  @override
  String get opticalCameraError => '相机拍摄失败。请检查相机权限后重试。';

  @override
  String opticalFrames(int count) {
    return '已采集 $count 帧';
  }

  @override
  String get opticalCapture => '采集样本';

  @override
  String get opticalRetry => '重试';

  @override
  String get opticalStopCapture => '停止采集';

  @override
  String get backendFeatures => '可用功能';

  @override
  String get backendFeaturesHint =>
      '此处列出的是当前连接后端已实现的服务。连上之后也不代表所有 watchOS 功能、机型或固件版本都受支持。';

  @override
  String get backendFeaturesUnknown => '尚未收到连接服务发来的功能信息。';

  @override
  String get featureNotSupported => '暂不支持';

  @override
  String get phoneFindFeature => '查找手机';

  @override
  String get ok => '好';

  @override
  String get rightWrist => '右手佩戴';

  @override
  String get rotateScreen180 => '屏幕旋转 180°';

  @override
  String get message24Hourtime => '24 小时制';

  @override
  String get readyToConnect => '可以连接';

  @override
  String get workout => '体能训练';

  @override
  String get activity => '活动';

  @override
  String get heartRate => '心率';

  @override
  String get music => '音乐';

  @override
  String get messages => '信息';

  @override
  String get phone => '电话';

  @override
  String get weather => '天气';

  @override
  String get maps => '地图';

  @override
  String get battery => '电池';

  @override
  String get message72Bpm => '72 次/分';

  @override
  String get message21Sunny => '+21° 晴';

  @override
  String get compass => '指南针';

  @override
  String get message124Se182M => '124° 东南 • 182 米';

  @override
  String get outdoorRun => '户外跑步';

  @override
  String get nowPlaying => '正在播放';

  @override
  String get calendar => '日历';

  @override
  String get meetingAt1930 => '19:30 开会';

  @override
  String get custom => '自定';

  @override
  String get imported => '已导入';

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
  String get discover => '发现';

  @override
  String get newInWatchos11 => '手表伴侣';

  @override
  String get appleWatchUltra2OnAndroid => 'Apple Watch 伴侣';

  @override
  String get syncNotificationsCallsWorkoutsAndWatchFacesWithYour =>
      '用手机或电脑连接 Apple Watch。当前连接后端实现了哪些服务，请到“我的手表”里的“可用功能”查看。';

  @override
  String get guidesTips => '指南与技巧';

  @override
  String get gesturesControls => '手势与操作';

  @override
  String get doubleTapDigitalCrownAndActionButton => '互点两下、数码表冠和操作按钮';

  @override
  String get notificationMirroring => '通知镜像';

  @override
  String get setUpSmsCallsAndMessagingApps => '选择要同步提醒到手表的应用';

  @override
  String get resources => '资源';

  @override
  String get halSupportDiagnostics => 'HAL 支持与诊断';

  @override
  String get appleWatchUltra2Controls => 'Apple Watch Ultra 2 操作';

  @override
  String get useDoubleTapTheDigitalCrownAndTheOrange => '可使用互点两下、数码表冠和橙色操作按钮。';

  @override
  String get essentialGestures => '常用手势';

  @override
  String get doubleTap => '互点两下';

  @override
  String get tapYourIndexFingerAndThumbTogetherTwiceTo =>
      '用食指和拇指互点两下，即可接听电话、停止计时器或滚动智能叠放。';

  @override
  String get turnToScrollThroughListsAndZoomOrPress => '转动可滚动列表、缩放画面，按下可返回表盘。';

  @override
  String get orangeActionButton => '橙色操作按钮';

  @override
  String get startAWorkoutMarkAWaypointOrHoldTo => '开始体能训练、标记航点，长按可启动 86 分贝警笛。';

  @override
  String get waterLock => '入水锁定';

  @override
  String get preventsAccidentalTouchesInWaterUseTheDigitalCrown =>
      '防止在水中误触。转动数码表冠可解锁屏幕并排出扬声器里的水。';

  @override
  String get faceGallery => '表盘图库';

  @override
  String get save => '保存';

  @override
  String get reset => '重置';

  @override
  String get nightMode => '夜间模式';

  @override
  String get bezelStyle => '表圈样式';

  @override
  String get seconds => '秒';

  @override
  String get exportWatchfacePackage => '导出 .watchface 包';

  @override
  String get cancel => '取消';

  @override
  String get topSubdial => '上部小表盘';

  @override
  String get topLeft => '左上';

  @override
  String get topRight => '右上';

  @override
  String get center => '中间';

  @override
  String get bottomLeft => '左下';

  @override
  String get bottomRight => '右下';

  @override
  String get bottomSubdial => '下部小表盘';

  @override
  String get bezel => '表圈';

  @override
  String get import => '导入';

  @override
  String get myWatch => '我的手表';

  @override
  String get about => '关于';

  @override
  String get general => '通用';

  @override
  String get name => '名称';

  @override
  String get model => '型号';

  @override
  String get modelNumber => '型号号码';

  @override
  String get watchCase => '表壳';

  @override
  String get watchosVersion => 'watchOS 版本';

  @override
  String get serialNumber => '序列号';

  @override
  String get networkAddresses => '网络地址';

  @override
  String get wiFiAddress => 'Wi-Fi 地址';

  @override
  String get storage => '存储空间';

  @override
  String get available => '可用';

  @override
  String get songs => '歌曲';

  @override
  String get photos => '照片';

  @override
  String get userApps => '用户 App';

  @override
  String get action => '操作';

  @override
  String get stopwatch => '秒表';

  @override
  String get backtrack => '回溯';

  @override
  String get flashlight => '手电筒';

  @override
  String get holdForSiren => '长按警笛';

  @override
  String version(String value0, String value1) {
    return '$value0 • 版本 $value1';
  }

  @override
  String get brightness => '亮度';

  @override
  String get textSize => '文字大小';

  @override
  String get boldText => '粗体文字';

  @override
  String get wakeOnWristRaise => '抬腕唤醒';

  @override
  String get wakeDuration => '唤醒时长';

  @override
  String get fallDetection => '摔倒检测';

  @override
  String get crashDetection => '车祸检测';

  @override
  String get softwareUpdate => '软件更新';

  @override
  String get orientationTime => '方向与时间';

  @override
  String get leftWrist => '左手佩戴';

  @override
  String get notReceived => '未收到';

  @override
  String get backgroundAppRefresh => '后台 App 刷新';

  @override
  String get on => '开启';

  @override
  String get off => '关闭';

  @override
  String get airplaneMode => '飞行模式';

  @override
  String get activityHealth => '活动与健康';

  @override
  String get noHealthDataReceivedFromTheWatchYet => '尚未收到手表发来的健康数据。';

  @override
  String get watchMeasurements => '手表测量数据';

  @override
  String get bpm => '次/分';

  @override
  String get steps => '步数';

  @override
  String km(String value0) {
    return '$value0 公里';
  }

  @override
  String get move => '活动';

  @override
  String kcal(String value0, String value1) {
    return '$value0 / $value1 千卡';
  }

  @override
  String get exercise => '锻炼';

  @override
  String min(String value0, String value1) {
    return '$value0 / $value1 分钟';
  }

  @override
  String get stand => '站立';

  @override
  String hr(String value0, String value1) {
    return '$value0 / $value1 小时';
  }

  @override
  String get activityRings => '活动圆环';

  @override
  String get standReminders => '站立提醒';

  @override
  String get remindsYouToStandAndMove10MinutesBefore => '在每小时结束前 10 分钟提醒你起身活动。';

  @override
  String get dailyCoaching => '每日指导';

  @override
  String get goalCompletions => '目标达成';

  @override
  String get heartBreathing => '心脏与呼吸';

  @override
  String get highHeartRateNotifications => '高心率通知';

  @override
  String bpm2(String value0) {
    return '> $value0 次/分';
  }

  @override
  String get lowHeartRateNotifications => '低心率通知';

  @override
  String bpm3(String value0) {
    return '< $value0 次/分';
  }

  @override
  String get bloodOxygen => '血氧';

  @override
  String get sleepTracking => '睡眠追踪';

  @override
  String get allWatches => '所有手表';

  @override
  String get connected => '已连接';

  @override
  String get disconnected => '未连接';

  @override
  String get notifications => '通知';

  @override
  String get installedOnAppleWatch => '已安装在 Apple Watch 上';

  @override
  String get installed => '已安装';

  @override
  String get hidden => '已隐藏';

  @override
  String get notificationIndicator => '通知指示灯';

  @override
  String get notificationPrivacy => '通知隐私';

  @override
  String get mirrorPhoneAlerts => '镜像手机提醒';

  @override
  String get mail => '邮件';

  @override
  String get sendTestNotification => '发送测试通知';

  @override
  String get testMessage => '测试信息';

  @override
  String get unlockWithPhone => '用手机解锁';

  @override
  String get wristDetection => '手腕检测';

  @override
  String get checkingForUpdates => '正在检查更新…';

  @override
  String get yourAppleWatchSoftwareIsUpToDate => '你的 Apple Watch 软件已是最新版本。';

  @override
  String get checkAgain => '再次检查';

  @override
  String get alertVolume => '提醒音量';

  @override
  String get silentMode => '静音模式';

  @override
  String get hapticAlerts => '触感提醒';

  @override
  String get prominent => '明显';

  @override
  String get crownHaptics => '表冠触感';

  @override
  String get systemHaptics => '系统触感';

  @override
  String get coverToMute => '遮盖静音';

  @override
  String get watchStorage => '手表存储空间';

  @override
  String get reclaimable => '可回收';

  @override
  String get purgeableData => '可清除的数据';

  @override
  String get watchContent => '手表内容';

  @override
  String get pairAppleWatch => '配对 Apple Watch';

  @override
  String get alwaysOnDisplay => '全天候显示';

  @override
  String get exclusiveAppleWatchUltraFacesWithACustomizableBezel =>
      'Apple Watch Ultra 专属表盘，可自定义表圈，支持夜间模式和 8 项复杂功能。';

  @override
  String get modular => '模块';

  @override
  String get largeInformationBlocksAndGraphsForDataAtA => '大块信息与图表，数据一眼可见。';

  @override
  String get classic => '经典';

  @override
  String get traditionalAnalogFacesWithRomanAndArabicNumerals =>
      '传统指针表盘，可选罗马数字和阿拉伯数字。';

  @override
  String get infographAstronomy => '图文与天文';

  @override
  String get detailedAstronomicalAndWeatherDisplays => '详尽的天文和天气显示。';

  @override
  String get activityNike => '活动与 Nike';

  @override
  String get activityRingsWorkoutsAndSportsMetrics => '活动圆环、体能训练和运动数据。';

  @override
  String get wayfinderAlpine => '寻路者 高山';

  @override
  String get wayfinderNightMode => '寻路者 夜间模式';

  @override
  String get modularDuo => '双行模块';

  @override
  String get modularMulticolor => '多色模块';

  @override
  String get california => '加州';

  @override
  String get californiaOcean => '加州 海洋';

  @override
  String get chronographPro => '计时码表 Pro';

  @override
  String get infograph => '图文';

  @override
  String get solarDial => '太阳刻度盘';

  @override
  String get activityAnalog => '活动指针';

  @override
  String get modularUltra => '模块 Ultra';

  @override
  String get activityDigital => '活动数字';

  @override
  String get collectionReceivedFromTheWatch => '已从手表收到表盘合集。';

  @override
  String get connectionChangedRefreshAgain => '连接已变化。请再刷新一次。';

  @override
  String get waitingForTheWatchFaceCollection => '正在等待表盘合集…';

  @override
  String get requestNotSentCheckTheConnection => '请求未发送。请检查连接。';

  @override
  String get newCollectionNotReceivedYetRefreshAgain => '尚未收到新的合集。请再刷新一次。';

  @override
  String get myFaces => '我的表盘';

  @override
  String myFacesCount(int count) {
    String _temp0 = intl.Intl.pluralLogic(
      count,
      locale: localeName,
      other: '我的表盘 · $count',
      zero: '我的表盘 · 0',
    );
    return '$_temp0';
  }

  @override
  String get collectionNotReceivedYet => '尚未收到合集';

  @override
  String get partialCollectionReceived => '已收到部分合集';

  @override
  String get collectionIsEmpty => '合集为空';

  @override
  String face(String value0) {
    return '表盘 $value0';
  }

  @override
  String get selectedOnWatch => '已在手表上选中';

  @override
  String get createCopy => '创建副本';

  @override
  String get refreshFromWatch => '从手表刷新';

  @override
  String get enable => '启用';

  @override
  String get disable => '停用';

  @override
  String get commandSentWaitingForTheWatchResult => '指令已发送。正在等待手表返回结果。';

  @override
  String get commandNotSentCheckTheConnection => '指令未发送。请检查连接。';

  @override
  String get watchSettings => '手表设置';

  @override
  String get valuesComeFromWatchMessagesNotReceivedMeansThe =>
      '这些值来自手表发来的消息。“未收到”表示手表尚未上报该项设置。';

  @override
  String get connectYourWatchToChangeSettings => '连接手表后才能更改设置。';

  @override
  String get stopNotConfirmed => '停止操作未确认';

  @override
  String get couldNotOpenFlashlightPermission => '无法打开手电筒权限';

  @override
  String get phoneServiceUnavailable => '手机服务不可用';

  @override
  String get alertStatusIsStale => '提醒状态已过期';

  @override
  String get flashlightIsOn => '手电筒已打开';

  @override
  String get soundAndFlashlightAreOn => '声音和手电筒均已打开';

  @override
  String get soundAlertStarted => '声音提醒已启动';

  @override
  String get lastAlertDidNotStart => '上次提醒未能启动';

  @override
  String get requestHadNoSoundOrFlashlight => '请求中没有声音或手电筒';

  @override
  String get alertStopped => '提醒已停止';

  @override
  String get noAlertIsRunning => '当前没有正在运行的提醒';

  @override
  String get findPhoneFromWatch => '从手表查找手机';

  @override
  String get localApkTest => '本地 APK 测试';

  @override
  String get stopping => '正在停止…';

  @override
  String get stopAlert => '停止提醒';

  @override
  String get cameraPermissionIsRequiredToFindYourPhoneWith =>
      '需要用相机权限才能通过手电筒查找手机。';

  @override
  String get allowFlashlight => '允许使用手电筒';

  @override
  String get incline42 => '坡度 42°';

  @override
  String get north124 => '北 124°';

  @override
  String get message182M => '182 米';

  @override
  String get activity2 => '活动';

  @override
  String get message620800Kcal => '620 / 800 千卡';

  @override
  String get today => '今天';

  @override
  String get message1930Meeting => '19:30 开会';

  @override
  String get watchSync => '手表同步';

  @override
  String get message72Bpm5Minago => '72 次/分 • 5 分钟前';

  @override
  String get theWatchHasNotRepliedYetRefreshAgain => '手表尚未响应。请再刷新一次。';

  @override
  String get dataUpdated => '数据已更新';

  @override
  String get couldNotSendRequest => '无法发送请求';

  @override
  String get noWatchDataYet => '尚无手表数据';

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
  String get chargingUnknown => '充电状态未知';

  @override
  String get charging => '正在充电';

  @override
  String get notCharging => '未充电';

  @override
  String get battery2 => '电池：—';

  @override
  String batteryReading(String value0, String value1, String value2) {
    return '$value0：$value1% · $value2';
  }

  @override
  String get noConnectionToWatch => '未连接到手表';

  @override
  String get waitingForWatchReply => '正在等待手表响应…';

  @override
  String get refreshData => '刷新数据';

  @override
  String get updated => '已更新';

  @override
  String get dataIsStale => '数据已过期';

  @override
  String get battery3 => '电池';

  @override
  String get lastBattery => '上次电量';

  @override
  String get live => '实时';

  @override
  String get bluetooth => '蓝牙';

  @override
  String get wiFi => 'Wi-Fi';

  @override
  String get digitalCrown => '数码表冠';

  @override
  String get appleWatch => 'Apple Watch';

  @override
  String get watch => '手表';

  @override
  String get ultra => 'Ultra';

  @override
  String get wayfinder => '寻路者';

  @override
  String get ultraModular => 'Ultra 模块';

  @override
  String get ultraModularTrail => 'Ultra 越野模块';

  @override
  String get nikeBounceVolt => 'Nike Bounce Volt';

  @override
  String get appleMusic => 'Apple Music';

  @override
  String get appleAccount => 'Apple 账户';

  @override
  String get watchConnection => '手表连接';

  @override
  String get savedWatch => '已保存的手表';

  @override
  String get noPairedWatch => '没有已配对的手表';

  @override
  String get noPairedWatchHint => '将手表放在附近并进入配对模式即可开始。';

  @override
  String get bridgeUnavailable => 'Bridge 不可用';

  @override
  String get bridgeUnavailableHint => '请安装对应的 Bridge 后端后再连接手表。';

  @override
  String get identityLoading => '正在读取已保存的配对…';

  @override
  String get identityReadError => '已保存的配对不可用。请先查看诊断信息，再重新配对。';

  @override
  String get connectWatch => '连接';

  @override
  String get disconnectWatch => '断开';

  @override
  String get connectionConnecting => '正在连接…';

  @override
  String get connectionStopping => '正在断开…';

  @override
  String get connectionPermissions => '允许访问蓝牙';

  @override
  String get resumeWatchSetup => '继续设置';

  @override
  String get finishWatchSetup => '完成设置';

  @override
  String get watchStillSettingUp => '我的手表仍显示设置界面';

  @override
  String get resumeWatchSync => '恢复同步';

  @override
  String get resumeWatchSyncHint => '仅在手表仍显示设置界面时使用。如果已经能看到表盘，请改用“完成设置”。';

  @override
  String get confirmWatchFace => '已显示表盘';

  @override
  String get confirmWatchFaceHint => '请等手表显示表盘后再确认。当前的设置连接会被安全断开。';

  @override
  String get confirmWatchFaceQuestion => '手表是否已显示表盘？';

  @override
  String get confirmWatchFaceDetail => '这会将当前已激活的配对保存为正常连接模式。';

  @override
  String get connectionRequestAccepted => '请求已接受。正在等待手表…';

  @override
  String get connectionRequestRejected => '请求未被接受。请检查当前连接和诊断信息。';

  @override
  String get connectionPermissionRequired => '请先允许访问蓝牙，然后重试。';

  @override
  String get connectionBusy => '已有一个连接或设置操作正在进行。';

  @override
  String get syncCurrentWifi => '发送手机 Wi-Fi 网络';

  @override
  String get wifiReceiptHint => '该网络已进入发送队列。请在手表上的“设置”→“Wi-Fi”中确认。';

  @override
  String get watchDiagnostics => '连接诊断';

  @override
  String get bridgeJournal => 'Bridge 日志';

  @override
  String get copyBridgeJournal => '复制日志';

  @override
  String get journalCopied => '日志已复制';

  @override
  String get advancedConnectionTools => '高级连接工具';

  @override
  String get stockBondAudit => '检查系统蓝牙绑定';

  @override
  String get stockBondImport => '导入系统蓝牙绑定';

  @override
  String get stockIdentityAlignment => '对齐系统蓝牙身份';

  @override
  String get stockReconnectProbe => '测试系统重连';

  @override
  String get advancedToolHint => '使用这些工具前，需要先断开连接并关闭系统蓝牙。';

  @override
  String get advancedToolQuestion => '要运行此连接工具吗？';

  @override
  String get advancedToolDetail => '运行前，后端会校验已保存的配对和蓝牙状态。';

  @override
  String get pairingDiscovering => '正在查找手表…';

  @override
  String get pairingConnecting => '正在连接发现的手表…';

  @override
  String get pairingSecurity => '正在建立安全配对…';

  @override
  String get pairingActivation => '正在向 Apple 激活…';

  @override
  String get pairingIds => '正在连接手表服务…';

  @override
  String get pairingRegistry => '正在读取手表配置…';

  @override
  String get pairingConfiguring => '正在应用手表设置…';

  @override
  String get pairingActivated => '手表已激活';

  @override
  String get pairingCheckWatch => '已发送初始同步。请查看手表。';

  @override
  String get pairingVerifyReconnect => '已检测到手表完成设置。连接验证尚未完成。';

  @override
  String get pairingPaused => '设置连接已停止';

  @override
  String get watchActivatedHint => '激活已完成。等手表显示表盘后，在下方确认。';

  @override
  String get confirmWatchFaceActiveDetail => '这会安全断开设置会话，并将此已激活的配对保存为正常连接模式。';

  @override
  String get pairingSync => '正在同步手表设置…';

  @override
  String get pairingVerified => '手表设置完成';

  @override
  String get pairingFailed => '设置会话因错误结束。请查看日志。';

  @override
  String get pairingIdle => '当前没有正在运行的设置会话。';

  @override
  String get pairingStarting => '正在启动手表会话…';

  @override
  String get pairingPinHint => '请输入手表上显示的六位代码。';

  @override
  String get pairingCheckingCode => '正在校验手表代码…';

  @override
  String get pairingCodeVerifiedBondPending => '手表代码已验证。当前版本暂不支持蓝牙绑定。';

  @override
  String get macosPairingBootstrapRestricted =>
      'macOS 限制了手表配对所需的蓝牙通道。详情请见诊断信息。';

  @override
  String get windowsPairingBootstrapRestricted =>
      '蓝牙发现和连接可用。但当前版本中，Windows 未开放 Apple Watch 配对所需的通道。';

  @override
  String get windowsRawHciRequired =>
      '要完整配对 Watch，需要随附的协议运行时和已签名的 UsbDk 1.0.21。1.0.22 版已被禁用，因为它可能导致 Windows 崩溃。请选择一个 USB 蓝牙适配器；会话期间该适配器将专供手表使用。';

  @override
  String get sendWatchPin => '发送代码';

  @override
  String get pairingCodeOnlyHint => '在这台电脑上，请使用手表上显示的六位代码完成配对。';

  @override
  String get findNearbyWatch => '查找手表';

  @override
  String get bluetoothLinkConnected => '蓝牙链路已连接';

  @override
  String get watchPairingUnavailable => '此平台暂不支持手表配对服务。';

  @override
  String get activationOwnerInput => 'Apple 要求机主确认';

  @override
  String get activationCredentialsHint => '凭据仅发送到 Apple 的激活服务，Companion 不会保存。';

  @override
  String get submitActivation => '继续激活';

  @override
  String get retryActivation => '重试激活';

  @override
  String get stopSetup => '停止设置';

  @override
  String get pairedIdentity => '配对 ID';

  @override
  String get hardwareIdentity => '硬件标识符';

  @override
  String get systemBuild => '系统构建版本';

  @override
  String get pendingWatchSetup => '这个已保存的配对尚未完成设置。';

  @override
  String get oneWatchBackend => '后端目前只保存一个配对。断开连接时，已保存的配对会保留。';

  @override
  String get chooseDiscoveredWatch => '选择附近找到的手表。列表中只显示受支持的设置广播。';

  @override
  String get desktopCoreUnavailable => '连接服务无法启动。详情请见诊断信息。';

  @override
  String get manageWatchFaces => '管理表盘';

  @override
  String get nativeFaceChangesConfirmed => '手表已确认更改。';

  @override
  String get nativeFaceWaiting => '正在等待手表确认更改…';

  @override
  String get nativeFaceSaving => '正在保存更改…';

  @override
  String get nativeFaceRetry => '重试';

  @override
  String get nativeFaceEditPending => '更改已保存在本机。正在等待手表…';

  @override
  String get nativeFaceSaveFailed => '无法在本机保存更改。请保持编辑器打开并重试。';

  @override
  String get nativeFaceEditUncertain => '更改已保存在本机，但手表尚未确认。可重试以再次发送。';

  @override
  String get nativeFaceRejected => '更改未发送。请刷新合集后重试。';

  @override
  String get nativeFaceUnknown => '结果未确认。请先刷新，再进行其他修改。';

  @override
  String get nativeFaceCustomization => '自定';

  @override
  String get nativeFaceComplications => '复杂功能';

  @override
  String get nativeFaceSetActive => '设为当前表盘';

  @override
  String get nativeFaceDelete => '删除表盘';

  @override
  String get nativeFaceDeleteQuestion => '要删除这个表盘吗？';

  @override
  String get nativeFaceDeleteDetail => '其余表盘会保留在手表上。最后一个表盘无法删除。';

  @override
  String get nativeFaceMoveEarlier => '前移';

  @override
  String get nativeFaceMoveLater => '后移';

  @override
  String get nativeFaceConfiguration => '原生配置';

  @override
  String get nativeFaceApply => '应用到手表';

  @override
  String get nativeFaceValueHint => '请输入 JSON 值。字符串需加引号，数字和布尔值遵循 JSON 写法。';

  @override
  String get nativeFaceInvalidValue => '配置值无效';

  @override
  String get nativeFaceConfigurationUnavailable =>
      '请更新 Bridge 并刷新合集，以载入此表盘的配置。';

  @override
  String get nativeFaceFileSaved => '表盘文件已保存';

  @override
  String get nativeFaceFileError => '无法打开或保存表盘文件';

  @override
  String get nativeFaceResourceExportUnavailable =>
      '此表盘可能需要照片或其他资源。在完整读取原生包之前，无法导出。';

  @override
  String get nativeFaceComplicationHint =>
      '可从手表目录或现有表盘中选择兼容的复杂功能。已保存的设置和原生 intent 会被保留。';

  @override
  String get nativeFaceComplicationCatalogPartial => '部分描述符不可用。请刷新合集以更新可选项。';

  @override
  String get nativeFaceComplicationVariantsMissing =>
      '这些表盘上的部分复杂功能尚未提供可选变体，但仍可使用当前设置。';

  @override
  String get nativeFaceNoComplication => '无';

  @override
  String get nativeFaceUnknownComplication => '未知复杂功能';

  @override
  String get nativeFaceConflict => '此表盘已更改，或手表重新连接过。请重新打开表盘后再应用修改。';

  @override
  String get nativeFaceTimeStyle => '时间样式';

  @override
  String get nativeFaceDialStyle => '表盘样式';

  @override
  String get nativeFaceWaypoint => '航点';

  @override
  String get nativeFacePink => '粉色';

  @override
  String get nativeFaceNeonGreen => '霓虹绿';

  @override
  String get nativeFaceOrange => '橙色';

  @override
  String get nativeFacePinkSand => '粉 / 沙色';

  @override
  String get nativeFaceNeonGreenCloud => '霓虹绿 / 云白';

  @override
  String get nativeFaceOrangeLightSage => '橙色 / 浅鼠尾草绿';

  @override
  String get nativeFaceLightBlue => '浅蓝色';

  @override
  String get nativeFaceBrightBlue => '亮蓝色';

  @override
  String get nativeFaceTerraCotta => '陶土色';

  @override
  String get nativeFaceTopLeft => '左上';

  @override
  String get nativeFaceTop => '上';

  @override
  String get nativeFaceBottom => '下';

  @override
  String get nativeFaceTopRight => '右上';

  @override
  String get nativeFaceBottomLeft => '左下';

  @override
  String get nativeFaceBottomRight => '右下';

  @override
  String get nativeFaceCenter => '中间';

  @override
  String get nativeFaceNightMode => '夜间模式';

  @override
  String get nativeFaceColor => '颜色';

  @override
  String get nativeFaceAutomatic => '自动';

  @override
  String get nativeFaceLeft => '左';

  @override
  String get nativeFaceRight => '右';

  @override
  String nativeFacePalette(String number) {
    return '配色 $number';
  }

  @override
  String nativeFaceSeasonalPalette(String number) {
    return '季节配色 $number';
  }

  @override
  String get nativeFaceAdvanced => '高级';

  @override
  String get nativeFaceEditHint => '选好设置后，将其应用到手表。';

  @override
  String get nativeFaceCopyHint => '基于手表上的表盘创建新表盘，或导入分享的 .watchface 文件。';

  @override
  String get nativeFaceLocalLibrary => '本地设计库';

  @override
  String get nativeFaceUnsaved => '放弃未保存的更改？';

  @override
  String get nativeFaceDiscard => '放弃';

  @override
  String get nativeFaceImport => '导入表盘';

  @override
  String get nativeFaceSharedPreview => '分享的预览图';

  @override
  String get nativeFaceImportDone => '完成';

  @override
  String get nativeFaceSharedPreviewUnavailable => '此文件没有可用的分享预览图。';

  @override
  String get nativeFaceSharedPreviewHint => '预览图由文件提供。兼容性和能否成功安装由手表确认。';

  @override
  String get nativeFaceDraft => '未保存的更改';

  @override
  String get nativeFaceDigital => '数字';

  @override
  String get nativeFaceAnalog => '指针';

  @override
  String get nativeFaceAdd => '添加表盘';

  @override
  String get nativeFaceAvailable => '可用表盘';

  @override
  String get nativeFaceAddToWatch => '添加到手表';

  @override
  String get nativeFaceDefaultPreview => '默认预览';

  @override
  String get nativeFacePreviewUnavailable => '当前设置无法预览';

  @override
  String get nativeFaceStylePreview => '样式预览';

  @override
  String get nativeFaceStylePreviewHint => '示例时间。实时数据和复杂功能会显示在手表上。';

  @override
  String get nativeFaceSearch => '搜索';

  @override
  String get nativePhotoChoose => '选择照片';

  @override
  String get nativePhotoCropHint => '拖动可调整照片构图。双指捏合或使用滑块缩放。';

  @override
  String nativeIntentSettings(String slot) {
    return '$slot 的设置';
  }

  @override
  String nativeIntentParameterSeconds(String name) {
    return '$name（秒）';
  }

  @override
  String nativeIntentDurationValue(String name, String seconds) {
    return '$name：$seconds 秒';
  }

  @override
  String get nativeIntentParameterInvalid => '请输入受支持范围内的有限时长。';

  @override
  String get nativeIntentLocalDraft => '这些设置已保存到草稿。应用表盘后才会发送到手表。';

  @override
  String get nativePhotoZoom => '缩放';

  @override
  String get nativePhotoAspect => '取景框形状';

  @override
  String get nativePhotoKeepCrop => '保留裁剪';

  @override
  String nativePhotoSelected(int count) {
    String _temp0 = intl.Intl.pluralLogic(
      count,
      locale: localeName,
      other: '已选择 $count 张照片',
      one: '已选择 1 张照片',
    );
    return '$_temp0';
  }

  @override
  String get nativePhotoTimeAlignment => '时间对齐';

  @override
  String get nativePhotoLeading => '靠左';

  @override
  String get nativePhotoTrailing => '靠右';

  @override
  String get nativePhotoTimeSize => '时间字号';

  @override
  String get nativePhotoSmall => '小';

  @override
  String get nativePhotoMedium => '中';

  @override
  String get nativePhotoLarge => '大';

  @override
  String get nativePhotoXLarge => '特大';

  @override
  String get nativePhotoRemove => '移除照片';

  @override
  String get nativeFaceShade => '深浅';

  @override
  String get nativeFaceAddColors => '添加颜色';

  @override
  String get nativeFaceColorsDone => '完成';

  @override
  String get nativeFaceColorsSaveError => '无法保存颜色。请重试。';

  @override
  String get nativeFaceColorsPending => '正在等待 Apple Watch 发来颜色设置。';

  @override
  String get nativeFaceColorsAwaiting => '正在把颜色发送到 Apple Watch。';

  @override
  String get nativeFaceColorsUncertain => 'Apple Watch 上报的颜色与所选不一致。';

  @override
  String get nativeFaceColorsSent => '颜色已发送到 Apple Watch。';

  @override
  String get nativeFaceColorsDeliveryUncertain => '无法确认颜色是否送达。';

  @override
  String get nativeFaceColorsRetry => '重试颜色同步';

  @override
  String get nativeFaceMonogram => '字母组合';

  @override
  String get nativeMonogramDone => '完成';

  @override
  String get nativeMonogramInvalid => '这段文字不能用作字母组合。';

  @override
  String get nativeMonogramUnavailable => '连接 Apple Watch 后才能编辑其字母组合。';

  @override
  String get nativeMonogramSaveError => '无法保存字母组合。请重试。';

  @override
  String get nativeMonogramAwaiting => '正在把字母组合发送到 Apple Watch。';

  @override
  String get nativeMonogramDelivered => '字母组合已送达，正在等待 Apple Watch 确认。';

  @override
  String get nativeMonogramUncertain => '无法确认字母组合是否同步。';

  @override
  String get nativeMonogramConfirmed => 'Apple Watch 已确认字母组合。';

  @override
  String get nativeFaceSeeAllWatchFaces => '查看所有表盘';

  @override
  String get nativeFaceAllWatchFaces => '所有表盘';

  @override
  String get nativeFaceLibraryEdit => '编辑';

  @override
  String get nativeFaceLibraryDone => '完成';

  @override
  String nativeFaceLibraryReorder(String face) {
    return '调整 $face 的顺序';
  }

  @override
  String get notificationForwarding => '转发手机通知';

  @override
  String get notificationForwardingDescription =>
      '将 Android 应用的通知转发到你的 Apple Watch。重新连接后会静默恢复现有通知。';

  @override
  String get notificationBridgeUnavailable => '请连接到更新版 Android Bridge 以配置转发。';

  @override
  String get notificationAccessRequired => '请在手机上允许通知使用权。';

  @override
  String get notificationForwardingPaused => '通知转发已暂停。';

  @override
  String get notificationListenerWaiting => '正在等待 Android 通知使用权连接。';

  @override
  String get notificationWatchWaiting => '正在等待 Apple Watch 连接。';

  @override
  String get notificationForwardingReady => '已准备好转发手机通知。';

  @override
  String get notificationAllowAccess => '允许通知使用权';

  @override
  String get notificationManageAccess => '管理通知使用权';

  @override
  String get notificationAccessDescription =>
      '请在 Android 设置中启用 Apple Watch Notification Mirror。';

  @override
  String get notificationAccessFailed => '无法打开通知使用权设置。';

  @override
  String get notificationSettingsFailed => '无法保存通知设置，请重试。';

  @override
  String get notificationAppDiscovery =>
      '已安装的 Android 应用会立即显示在此处，并高亮近期发送过通知的应用。轻点任意应用即可自定义提醒方式、分组和声音。';

  @override
  String get notificationNoApps => '暂未检测到应用';

  @override
  String notificationPending(int count) {
    return '$count 条通知或移除操作正在等待发送。';
  }

  @override
  String get notificationTestDescription => '转发就绪时发送测试提醒。';

  @override
  String get notificationTestBody => '这是一条来自 Watch Companion 的测试通知。';

  @override
  String get notificationQueued => '通知已加入队列';

  @override
  String get notificationQueuedDetails =>
      '测试提醒已加入 Apple Watch 发送队列。请查看手表以确认显示。';

  @override
  String get notificationTestFailed => '通知未能加入队列';

  @override
  String get notificationTestFailedDetails => '无法将测试提醒加入队列。请检查手表连接后重试。';

  @override
  String get notificationOnlyWhenLocked => '仅在手机锁屏时';

  @override
  String get notificationOnlyWhenLockedDescription =>
      '手机解锁且处于活动状态时，不在手表上推送通知提醒。';

  @override
  String get notificationSearchApps => '搜索应用';

  @override
  String get notificationFilterAll => '全部';

  @override
  String get notificationFilterActive => '活跃';

  @override
  String get notificationRetryPending => '重试待发送队列';

  @override
  String get notificationTestAcknowledged =>
      'Apple Watch 已通过 IDS 确认接收。请查看手表屏幕以确认显示。';

  @override
  String get notificationTestDeliveryFailed =>
      '测试提醒未能及时送达 Apple Watch。请检查手表连接后重试。';

  @override
  String get updateUnavailable => '当前连接不支持软件更新。';

  @override
  String get updateConnect => '请连接你的 Apple Watch 以检查更新。';

  @override
  String get updateUnknown => '正在等待手表的更新状态。';

  @override
  String get updateIdle => '当前未选择任何更新。请点击检查更新以查询 Apple 目录。';

  @override
  String get updateAvailable => '有可用更新';

  @override
  String get updatePreparing => '正在 Apple Watch 上下载并准备';

  @override
  String get updateWaitingPreparation => '正在等待准备条件';

  @override
  String get updatePrepared => '准备安装';

  @override
  String get updateWaitingInstallation => '正在等待安装条件';

  @override
  String get updateInstalling => '正在 Apple Watch 上安装';

  @override
  String get updateRestart => '正在等待手表重新启动并确认新版本';

  @override
  String get updateComplete => '手表已确认所安装的版本。';

  @override
  String get updateFailed => '手表报告更新出错。继续前请先刷新状态。';

  @override
  String get updateStalled => '手表报告进度已停滞。';

  @override
  String updateStageProgress(String percent) {
    return '当前阶段进度 $percent%';
  }

  @override
  String get updateRequirements =>
      '请确保手表放在充电器上、电量至少为 50% 并已连接 Wi-Fi，同时将 Companion 放在附近。下载、验证和安装均由手表完成。';

  @override
  String get updateTerms => '请在手表上前往“设置”→“通用”→“软件更新”查看并同意更新协议，然后在此刷新。';

  @override
  String get updateDownload => '下载并准备';

  @override
  String get updateInstall => '安装更新';

  @override
  String get updateRefresh => '刷新状态';

  @override
  String updateConfirm(String version, String build) {
    return '要安装 watchOS $version（$build）吗？手表将会重新启动。在安装完成前，请保持手表放在充电器上。';
  }

  @override
  String get updateQueued => '请求已加入队列，正在等待手表确认。';

  @override
  String get updateNotQueued => '请求未能加入队列。请刷新手表状态后重试。';

  @override
  String get updateUnconfirmed => '送达尚未确认。发送其他命令前请先刷新状态。';

  @override
  String get updateInstallUnconfirmed => '安装请求已提交。请刷新状态或在手表上完成安装。系统不会自动重发该请求。';

  @override
  String updateDownloadSize(String size) {
    return '下载大小：$size';
  }

  @override
  String updateRequiredSpace(String size) {
    return '所需可用空间：$size';
  }

  @override
  String get opticalCameraPermissionDenied => '需要相机权限才能扫描 Apple Watch。';

  @override
  String get opticalNoCamera => '此设备上没有可用相机。';

  @override
  String get filterJournal => '筛选日志';

  @override
  String get jumpToBottom => '底部';

  @override
  String get copiedToClipboard => '已复制';

  @override
  String get noMatchingJournalLines => '没有匹配的日志行';

  @override
  String get watchConnectionSubtitle => '配对、重连以及查看 Bridge 连接状态';

  @override
  String get includeLegacyWatches => '包含旧款 Apple Watch (watchOS 1–11)';

  @override
  String get includeLegacyWatchesSubtitle => '实验性支持旧款手表的配对策略 1–3。';

  @override
  String legacyStrategyBadge(String strategy) {
    return '旧版 $strategy';
  }

  @override
  String get nativeFaceBuiltInSlot => '内置';

  @override
  String get nativeFaceBuiltInSlotHint => '在 Apple Watch 上设置';

  @override
  String get sleepStages => '睡眠阶段';

  @override
  String get sleepAsleep => '睡眠时长';

  @override
  String get sleepAwake => '清醒';

  @override
  String get sleepCore => '核心睡眠';

  @override
  String get sleepDeep => '深度睡眠';

  @override
  String get sleepRem => '快速动眼 (REM)';

  @override
  String get sleepUnspecified => '睡眠（未分级）';

  @override
  String get sleepInBed => '卧床时间';

  @override
  String sleepCoverageGapNote(int minutes) {
    return '睡眠时段内有 $minutes 分钟无记录';
  }

  @override
  String sleepOverlapNote(int minutes) {
    return '已合并 $minutes 分钟重叠阶段记录';
  }

  @override
  String get healthSyncNow => '立即同步';

  @override
  String get healthSyncQueued => '已向 Apple Watch 请求同步健康数据。';

  @override
  String get healthSyncUnavailable => '请连接 Apple Watch 以同步最新健康数据。';

  @override
  String get healthExport => '导出';

  @override
  String get healthExportTitle => '导出健康数据';

  @override
  String get healthExportJson => '导出 JSON';

  @override
  String get healthExportCsv => '导出 CSV';

  @override
  String get healthExportSaved => '健康数据已保存。';

  @override
  String get healthExportFailed => '无法保存健康数据导出。';

  @override
  String get healthCached => '缓存';

  @override
  String get healthToday => '今天';

  @override
  String get healthSevenDays => '7天';

  @override
  String get healthActivitySection => '健身记录';

  @override
  String get healthVitalsSection => '体征';

  @override
  String get healthWorkoutsSection => '最近体能训练';

  @override
  String get healthRestingHr => '静息心率';

  @override
  String get healthWalkingHr => '步行平均心率';

  @override
  String get healthHrRecovery => '心率恢复';

  @override
  String get healthHrv => '心率变异性';

  @override
  String get healthRespiratoryRate => '呼吸频率';

  @override
  String get healthWristTemp => '手腕温度';

  @override
  String get healthBodyTemp => '体温';

  @override
  String get healthVo2Max => '有氧适能';

  @override
  String get healthBloodPressure => '血压';

  @override
  String get healthBreathingDisturbances => '呼吸紊乱';

  @override
  String get healthAudioExposure => '环境音量';

  @override
  String get healthHeadphoneAudio => '耳机音量';

  @override
  String get healthBodyMass => '体重';

  @override
  String get healthBodyFat => '体脂率';

  @override
  String get healthFlights => '已爬楼层';

  @override
  String get healthDistance => '距离';

  @override
  String get healthBasalEnergy => '静息能量';

  @override
  String get healthDaylight => '日光照射';

  @override
  String get healthMindful => '正念分钟';

  @override
  String get healthWater => '饮水量';

  @override
  String get healthStandHoursStrip => '站立小时（24小时）';

  @override
  String healthTodayRange(String min, String max, String avg) {
    return '今天：$min–$max · 平均 $avg';
  }

  @override
  String get healthAlertsSevenDays => '健康提醒（7天）';

  @override
  String healthAvgMaxHr(String avg, String max) {
    return '平均 $avg · 最高 $max 次/分';
  }

  @override
  String healthLastUpdated(String time, int samples) {
    return '更新于 $time · $samples 条记录';
  }

  @override
  String get healthGoalUnobserved => '未报告目标';

  @override
  String get healthThirtyDays => '30天';

  @override
  String get healthRingsPaused => '已暂停';

  @override
  String get healthEcgSection => '心电图记录';

  @override
  String healthEcgLeadLabel(String hz) {
    return 'I 导联 · $hz Hz';
  }

  @override
  String get healthPerformanceSection => 'ULTRA 与运动表现';

  @override
  String get healthRunningPower => '跑步功率';

  @override
  String get healthRunningSpeed => '跑步速度';

  @override
  String get healthStrideLength => '步幅长度';

  @override
  String get healthVerticalOscillation => '垂直振幅';

  @override
  String get healthGroundContact => '触地时间';

  @override
  String get healthCyclingPower => '骑行功率';

  @override
  String get healthCyclingSpeed => '骑行速度';

  @override
  String get healthCyclingCadence => '踏频';

  @override
  String get healthCyclingFtp => '骑行 FTP';

  @override
  String get healthUnderwaterDepth => '水下深度';

  @override
  String get healthWaterTemp => '水温';

  @override
  String get healthWalkingSpeed => '步行速度';

  @override
  String get healthStepLength => '步长';

  @override
  String get healthWalkingSteadiness => '步行稳定性';

  @override
  String get healthWalkingAsymmetry => '步行不对称性';

  @override
  String get healthDoubleSupport => '双脚支撑';

  @override
  String get healthSixMinWalk => '六分钟步行';

  @override
  String get healthAfibBurden => '房颤负荷';

  @override
  String get healthWorkoutEffort => '训练强度';

  @override
  String get healthExportGpx => '导出 GPX';

  @override
  String healthRoutePoints(int count) {
    return '$count 个 GPS 点';
  }

  @override
  String healthElevationGain(String meters) {
    return '↑ $meters 米';
  }

  @override
  String get healthHeight => '身高';

  @override
  String get healthBmi => '身体质量指数';

  @override
  String get healthLeanBodyMass => '去脂体重';

  @override
  String get healthMoveTime => '活动时间';

  @override
  String get healthCyclingDistance => '骑行距离';

  @override
  String get healthSwimmingDistance => '游泳距离';

  @override
  String healthAlertHighHr(int count) {
    return '高心率 ×$count';
  }

  @override
  String healthAlertLowHr(int count) {
    return '低心率 ×$count';
  }

  @override
  String healthAlertIrregularRhythm(int count) {
    return '心律不齐 ×$count';
  }

  @override
  String healthAlertSleepApnea(int count) {
    return '睡眠呼吸暂停 ×$count';
  }

  @override
  String get noMatchingApps => '未找到匹配的应用';

  @override
  String get noMatchingWatchFaces => '未找到匹配的表盘';

  @override
  String get noMatchingItems => '未找到匹配的选项';

  @override
  String get forgetSavedWatch => '移除已保存的手表';

  @override
  String get forgetSavedWatchDetail =>
      '将从此设备移除已保存的手表配对记录和密钥，以便重新配对。如果手表端仍显示已配对，请在手表上也取消配对或抹掉。';

  @override
  String get forgetSavedWatchAction => '移除';

  @override
  String get customFaceStudioTitle => '自定义表盘工作室';

  @override
  String get customFaceStudioSubtitle => '3D 景深图层、表圈、照片与动态万花筒';

  @override
  String get customFaceStudioNew => '创建自定义表盘';

  @override
  String get customFaceEnginePhotos3d => '3D 景深表盘';

  @override
  String get customFaceEngineKaleidoscope => '动态万花筒';

  @override
  String get customFaceTabPresets => '预设';

  @override
  String get customFaceTabBackdrop => '背景';

  @override
  String get customFaceTabLayers => '表圈与3D';

  @override
  String get customFaceTabClock => '时钟';

  @override
  String get customFaceTabMotion => '动态';

  @override
  String get customFaceTabComplications => '复杂功能';

  @override
  String get customFaceDepthOverClock => '置于时间前方 (3D)';

  @override
  String get customFaceDepthBadge => '已启用 3D 景深';

  @override
  String get customFaceSavedDrafts => '我的自定义设计';

  @override
  String get customFaceSaveDraft => '保存草稿';

  @override
  String get customFaceDraftSaved => '已保存到我的自定义设计';

  @override
  String get customFaceExportPackage => '导出 .watchface';

  @override
  String get customFaceExported => '已导出 .watchface 文件';

  @override
  String get customFaceAddToWatch => '安装到 Apple Watch';

  @override
  String get customFaceConnectToInstall => '连接手表即可安装（离线也可保存和导出）';

  @override
  String get customFacePickPhoto => '选择照片';

  @override
  String get customFaceAddText => '添加文字';

  @override
  String get customFaceAddEmblem => '添加徽章';

  @override
  String get customFaceDragHint => '在手表屏幕上直接拖动图层位置';

  @override
  String get customFaceCrownPreview => '数码表冠旋转预览';

  @override
  String get customFaceUndo => '撤销';

  @override
  String get customFaceRedo => '重做';

  @override
  String get customFaceSurpriseMe => '随机灵感';

  @override
  String get customFaceRemixImport => '导入编辑 .watchface';

  @override
  String get customFaceAutoTheme => '从照片自动配色';

  @override
  String get customFaceDepthBrush => '3D 景深画笔';

  @override
  String get customFaceBrushErase => '橡皮擦';

  @override
  String get customFaceBrushClear => '清除遮罩';

  @override
  String get customFaceBrushHint => '直接在照片上涂抹，让主体浮现于实时时钟前方';

  @override
  String get customFaceAddSticker => 'PNG 贴纸';

  @override
  String get customFaceMotionLive => '抬腕动态视频';

  @override
  String get customFaceMotionImportVideo => '选择视频';

  @override
  String get customFaceMotionGenerate => '生成动态背景';

  @override
  String get customFaceMotionActive => '动态效果已启用';

  @override
  String get customFaceAllWatchColors => '全部 186 种 watchOS 颜色';

  @override
  String get customFaceStyleColor => '滤镜颜色';

  @override
  String get customFaceNumerals => '数字字形 (15)';

  @override
  String get customFaceAotBrightness => '常亮显示亮度';

  @override
  String get customFaceComplicationPods => '组件边框胶囊';

  @override
  String get customFaceSlides => '多图幻灯片';

  @override
  String get customFaceAddSlide => '添加幻灯片';

  @override
  String get customFaceLayerStack => '图层堆栈';

  @override
  String get wifiCredentialsTitle => '手表 Wi-Fi';

  @override
  String get wifiCredentialsHint =>
      '输入 WPA2 或 WPA3 Wi-Fi 名称和密码。Bridge 会将其加密保存在 Android Keystore 中，并在配对设置和同步时发送给手表。';

  @override
  String get wifiSsidPlaceholder => 'Wi-Fi 名称 (SSID)';

  @override
  String get wifiPasswordPlaceholder => '密码（8–63 位字符）';

  @override
  String get wifiSendToWatch => '保存并发送到手表';

  @override
  String get wifiSaveForSetup => '保存 Wi-Fi';

  @override
  String get wifiSendExisting => '发送已保存 / 手机 Wi-Fi';

  @override
  String get wifiClearSaved => '清除已保存的 Wi-Fi';

  @override
  String wifiSavedSubtitle(String ssid) {
    return '已保存：$ssid';
  }

  @override
  String get wifiSavedHint => 'Wi-Fi 已加密保存在 Bridge 中，将在手表设置或连接时自动发送。';

  @override
  String get wifiClearedHint => '已从 Bridge 中删除保存的 Wi-Fi 凭据。';

  @override
  String get wifiInvalidPasswordHint => '请输入网络名称（1–32 字节）和 ASCII 密码（8–63 位字符）。';

  @override
  String get searchSettings => '搜索设置';

  @override
  String get searchSettingsNoMatches => '未找到匹配的设置';

  @override
  String get healthTab => '健康';

  @override
  String get fitnessMode => '健身';

  @override
  String get healthMode => '健康';

  @override
  String get healthCategories => '健康类别';

  @override
  String get pinnedSection => '已固定';

  @override
  String get trendsSection => '趋势';

  @override
  String get sleepScoreLabel => '睡眠效率（估算）';

  @override
  String get stepCountLabel => '步数';

  @override
  String get stepDistanceLabel => '步行距离';

  @override
  String get newFacesHeroTitle => '新表盘';

  @override
  String get newFacesHeroSubtitle => '最新 Apple Watch 表盘。';

  @override
  String get watchInfoTitle => '关于手表';

  @override
  String get addWatchAction => '添加手表';

  @override
  String get currentFaceBadge => '当前表盘';

  @override
  String get faceColorsTitle => '表盘颜色';

  @override
  String get heartCategory => '心脏';

  @override
  String get sleepCategory => '睡眠';

  @override
  String get vitalsCategory => '生命体征';

  @override
  String get workoutsCategory => '体能训练';

  @override
  String get ultraCategory => 'Ultra 与体能';

  @override
  String get activityDetailTitle => '健身记录圆环';

  @override
  String get viewAllFaces => '查看全部';

  @override
  String get healthSharingSettings => '健康数据共享';

  @override
  String get healthSharingUnavailable => '无法完成请求。';

  @override
  String get healthConnectTitle => '共享到健康平台';

  @override
  String get healthConnectDescription =>
      '将获准的手表数据共享至健康平台。可在 Android 设置中管理访问权限或删除共享记录。';

  @override
  String get healthConnectPermissions => '管理权限';

  @override
  String get healthConnectPermissionRequired => '需要权限';

  @override
  String get healthConnectSharing => '正在共享记录…';

  @override
  String get healthConnectRetry => '需要重试共享';

  @override
  String get healthConnectRetryAction => '重试共享';

  @override
  String get healthConnectUpToDate => '已是最新';

  @override
  String get healthHistoryBackfill => '获取手表历史记录';

  @override
  String get healthHistoryDescription => '请求手表中仍保留的旧记录。手表重新连接后会继续同步。';

  @override
  String get healthHistoryPending => '历史同步已排队';

  @override
  String get healthHistoryComplete => '历史同步完成';

  @override
  String get phoneServices => '电话服务';

  @override
  String get phoneCalls => '通话';

  @override
  String get phoneContacts => '联系人';

  @override
  String get phoneCallHistory => '通话记录';

  @override
  String get phoneSmsSync => '同步短信';

  @override
  String get phoneSmsSend => '从手表发送短信';

  @override
  String get phoneCallReady => '已启用 Android 通话访问';

  @override
  String get phoneCallAccess => '接听手机来电需在 Android 上启用 Bridge 手表通话服务。';

  @override
  String get phoneCallPermission => '允许拨打电话';

  @override
  String get phoneCallNotificationAccess => '允许访问来电通知';

  @override
  String get phoneGrantPermission => '授予 Android 访问权限';

  @override
  String get phoneSyncNow => '立即同步';

  @override
  String get phoneSmsNumber => '接收短信的 SIM 卡号码';

  @override
  String get phoneSaveNumber => '保存接收号码';

  @override
  String get phoneSmsNumberNeeded => '请输入接收短信的 SIM 卡号码。';

  @override
  String get phoneSmsSimNeeded => '请在 Android 设置中选择短信 SIM 卡。';

  @override
  String get phoneSyncRunning => '正在同步…';

  @override
  String get phoneSyncNeedsWatch => '请连接 Apple Watch 以同步。';

  @override
  String get phoneSyncConfirmed => '已同步';

  @override
  String get phoneSyncTransferred => '手表已确认接收';

  @override
  String get phoneSyncRetry => '同步未完成，请重试。';

  @override
  String get phoneSettingsUnavailable => '电话设置不可用，请重试。';

  @override
  String get androidWatchUnlock => '用 Apple Watch 解锁手机';

  @override
  String get androidWatchUnlockDetails =>
      '请在手机附近佩戴已设置密码且已解锁的手表。指纹识别失败后，Android 可以向手表请求新的身份验证。蓝牙信号强度无法测量距离或防止中继攻击。';

  @override
  String get openUnlockSettings => '打开解锁设置';

  @override
  String get clockSyncTitle => '时钟同步';

  @override
  String get clockAlarms => '闹钟';

  @override
  String get clockTimers => '计时器';

  @override
  String get clockCities => '世界时钟';

  @override
  String get clockShareWithAndroid => '与 Android 时钟共享';

  @override
  String get clockSendCities => '将 Android 城市列表发送到手表';

  @override
  String get clockSendNow => '立即发送城市列表';

  @override
  String get clockBridgeUnavailable => 'Bridge 不可用。';

  @override
  String get clockAppUnavailable => '手机共享需要 AOSP 时钟。';

  @override
  String get clockRootRequired => '手机共享需要使用具有 root 权限的 Bridge 连接。';

  @override
  String get clockAlarmAppUnsupported => '此 AOSP 时钟版本不支持闹钟共享。';

  @override
  String get clockWatchUnavailable => '正在等待 Apple Watch。';

  @override
  String get clockSyncing => '正在同步…';

  @override
  String get clockConfirming => '正在等待时钟确认更改。';

  @override
  String get clockRequestFailed => '请重试时钟同步。';

  @override
  String get clockShortPaused => '继续运行已暂停的短计时器以共享它。';

  @override
  String get clockNoCities => '在 Android 时钟中添加城市以发送到手表。';

  @override
  String get clockSynced => '已同步';

  @override
  String clockCitiesSent(int count) {
    return '已发送 $count 个城市';
  }

  @override
  String get clockNewTimer => '新建手表计时器';

  @override
  String get clockTimerLabel => '标签（可选）';

  @override
  String get clockPause => '暂停';

  @override
  String get clockResume => '继续';

  @override
  String get clockStop => '停止';

  @override
  String get clockStart => '开始';

  @override
  String get clockOn => '已开启';

  @override
  String get clockOff => '已关闭';

  @override
  String get healthExportAppleXml => '导出 Apple 健康 XML';

  @override
  String get healthBloodGlucose => '血糖';

  @override
  String get healthBasalBodyTemp => '基础体温';

  @override
  String get healthSoundReduction => '环境降噪';

  @override
  String get healthWaistCircumference => '腰围';

  @override
  String get healthStairAscent => '上楼速度';

  @override
  String get healthStairDescent => '下楼速度';

  @override
  String get healthRowingSpeed => '划船速度';

  @override
  String get healthSkiingSpeed => '越野滑雪速度';

  @override
  String get healthPaddleSpeed => '划桨速度';

  @override
  String get healthPhysicalEffort => '体能消耗';

  @override
  String get healthSwimStrokes => '划水次数';

  @override
  String get healthPushCount => '推动次数';

  @override
  String get healthWheelchairDistance => '轮椅距离';

  @override
  String get healthSnowSportsDistance => '雪上运动';

  @override
  String get healthPaddleDistance => '划桨运动';

  @override
  String get healthRowingDistance => '划船距离';

  @override
  String get healthXcSkiingDistance => '越野滑雪';

  @override
  String get healthSkatingDistance => '滑冰距离';

  @override
  String get healthDietaryEnergy => '膳食能量';

  @override
  String get healthDietaryCaffeine => '咖啡因';

  @override
  String get healthAlertsRecent => '健康提醒';

  @override
  String healthAlertHypertension(int count) {
    return '高血压提醒 (30天) ×$count';
  }

  @override
  String healthAlertLowCardioFitness(int count) {
    return '低心肺适能 (30天) ×$count';
  }

  @override
  String healthAlertAudioExposure(int count) {
    return '高噪音环境 (7天) ×$count';
  }

  @override
  String healthAlertHeadphoneAudio(int count) {
    return '高音量耳机 (7天) ×$count';
  }

  @override
  String healthAlertWalkingSteadiness(int count) {
    return '步行稳定性 (30天) ×$count';
  }

  @override
  String get healthSleepSevenDayTrend => '近 7 晚睡眠趋势';

  @override
  String get healthVitalsSevenDayTrend => '近 7 天生命体征趋势';

  @override
  String get bodyMeasurementsCategory => '身体测量';

  @override
  String get mobilityCategory => '行动能力';

  @override
  String get hearingCategory => '听觉';

  @override
  String get cycleSymptomsCategory => '经期与症状';

  @override
  String get mindfulnessHygieneCategory => '正念与卫生';

  @override
  String get healthWellnessSection => '日常健康与卫生';

  @override
  String get healthHandwashing => '洗手';

  @override
  String get healthToothbrushing => '刷牙';

  @override
  String get healthMenstrualFlow => '经血量';

  @override
  String get healthIntermenstrualBleeding => '经间期出血 (30天)';

  @override
  String get healthOvulationTest => '排卵测试';

  @override
  String get healthCervicalMucus => '宫颈黏液';

  @override
  String get healthRecentSymptoms => '近 7 天症状';

  @override
  String get healthNoObservedCategories =>
      '从 Apple Watch 同步数据后，已记录的健康类别将显示在此处。';

  @override
  String healthWorkoutStrokes(int count) {
    return '$count 次划水';
  }

  @override
  String healthWorkoutFlights(int count) {
    return '$count 层楼';
  }

  @override
  String get notificationWatchSettingsSection => '手表设置';

  @override
  String get notificationWatchSettingsFooter => '与 Apple Watch 原生同步。';

  @override
  String get notificationIndicatorDescription => '有未读通知时在表盘顶部显示红点。';

  @override
  String get notificationShowSummaryWhenLocked => '锁定时显示摘要';

  @override
  String get notificationShowSummaryWhenLockedDescription =>
      'Apple Watch 锁定时显示简短通知摘要。';

  @override
  String get notificationTapToShowFull => '轻点以显示完整通知';

  @override
  String get notificationTapToShowFullDescription => '在手表上轻点提醒前隐藏通知详情。';

  @override
  String get notificationCoverToMuteDescription => '用手掌盖住手表屏幕即可静音提醒。';

  @override
  String get notificationForwardingSection => '手机转发';

  @override
  String get notificationWhenPhoneUnlocked => '手机已解锁时';

  @override
  String get notificationScreenOnAlways => '始终';

  @override
  String get notificationScreenOnQuietly => '静默';

  @override
  String get notificationScreenOnSkip => '跳过';

  @override
  String get notificationScreenOnAlwaysDescription => '即使正在使用手机，也在手表上提醒。';

  @override
  String get notificationScreenOnQuietlyDescription => '使用手机时静默送达手表通知中心。';

  @override
  String get notificationScreenOnSkipDescription => '手机屏幕解锁时不转发新通知。';

  @override
  String get notificationMirrorDnd => '镜像 Android 勿扰模式';

  @override
  String get notificationMirrorDndDescription => '手机开启勿扰模式时抑制手表提醒。';

  @override
  String get notificationFilterQuietOff => '静默与关闭';

  @override
  String get notificationEnableAll => '全部开启';

  @override
  String get notificationDisableAll => '全部关闭';

  @override
  String notificationSummaryCounts(int blocked, int quiet) {
    return '$blocked 关闭 · $quiet 静默';
  }

  @override
  String get notificationAppStatusOff => '关闭';

  @override
  String get notificationAppStatusQuiet => '静默送达';

  @override
  String get notificationAppStatusRecent => '最近';

  @override
  String get notificationAppAlertDelivery => '提醒方式';

  @override
  String get notificationAppAllowNotifications => '允许通知';

  @override
  String get notificationAppDeliverQuietly => '静默送达';

  @override
  String get notificationAppNotificationsOff => '关闭通知';

  @override
  String get notificationGroupingSection => '通知分组';

  @override
  String get notificationGroupingAuto => '自动';

  @override
  String get notificationGroupingByApp => '按应用';

  @override
  String get notificationGroupingOff => '关闭';

  @override
  String get notificationSoundSection => '声音';

  @override
  String get notificationSoundOff => '静音';

  @override
  String get notificationTestSection => '测试与诊断';

  @override
  String get notificationCustomizeTest => '自定义测试消息';

  @override
  String get notificationTestTitlePlaceholder => '标题（可选）';

  @override
  String get notificationTestMessagePlaceholder => '消息内容（可选）';

  @override
  String get notificationTestDeliveredTitle => '已送达 Apple Watch';

  @override
  String get notificationTestWaiting => '正在等待 Apple Watch 确认…';

  @override
  String get notificationTestTimedOutTitle => '未收到确认';

  @override
  String get notificationTestTimedOutDetails =>
      '通知已加入队列，但 Apple Watch 在 15 秒内未确认收到。';

  @override
  String get notificationDeliveryDiagnostics => '近期送达诊断';

  @override
  String get notificationDiagnosticsEmpty => '暂无近期送达事件记录。';

  @override
  String get notificationDiagnosticsPrivacyNote => '仅记录包名、时间戳和状态码，绝不记录通知文本。';

  @override
  String get notificationLastWatchAlertPlayed => '上次手表提醒：已响铃/亮屏';

  @override
  String get notificationLastWatchAlertSuppressed => '上次手表提醒：静默送达';

  @override
  String get notificationLastWatchAlertNone => '暂无手表提醒遥测数据';

  @override
  String get notificationDiagQueued => '已入队';

  @override
  String get notificationDiagAppAck => '手表已确认';

  @override
  String get notificationDiagLightsPlayed => '手表已提醒';

  @override
  String get notificationDiagLightsSuppressed => '静默送达';

  @override
  String get notificationDiagFailed => '送达失败';

  @override
  String get notificationDiagExpired => '送达超时';

  @override
  String get notificationDiagRejected => '已拒绝';

  @override
  String get notificationDiagDismissed => '已在手表上关闭';

  @override
  String get notificationDiagReplied => '已从手表回复';

  @override
  String get notificationDiagAction => '已从手表执行操作';

  @override
  String get notificationDiagSnoozed => '已在手表上稍后提醒';

  @override
  String get notificationDiagImageAttached => '已附加图片';

  @override
  String get notificationDiagImageDropped => '未附加图片';

  @override
  String get companionServicesSection => '媒体与服务';

  @override
  String get companionServicesFooter => '管理镜像到 Apple Watch 的媒体控制和配套服务。';

  @override
  String get watchSettingStoredOfflineNotice =>
      '已保存在此设备上。Apple Watch 连接后将自动同步更改。';

  @override
  String get watchSettingUnpairedNotice => '配对 Apple Watch 后即可查看和更改手表设置。';

  @override
  String get watchSettingCommandRejected => '此设置更改已被拒绝。请在 Apple Watch 就绪后重试。';

  @override
  String get watchSettingCommandFailed => '无法将设置发送到 Apple Watch。请检查连接后重试。';

  @override
  String get watchSettingDismiss => '关闭';

  @override
  String get displayBrightnessTitle => '显示与亮度';

  @override
  String get displayBrightnessHeader => '亮度';

  @override
  String get displayBrightnessLow => '低';

  @override
  String get displayBrightnessMedium => '中';

  @override
  String get displayBrightnessHigh => '高';

  @override
  String get displayAlwaysOnHideComplications => '隐藏敏感复杂功能';

  @override
  String get displayAlwaysOnFooter =>
      '开启全天候显示后，垂下手腕时表盘仍保持可见。隐藏敏感复杂功能可在屏幕变暗时遮挡个人数据。';

  @override
  String get displayTextSize => '文字大小';

  @override
  String get displayTextSizePreview => '支持动态字体的 App 将调整为你偏好的阅读大小。';

  @override
  String get displayWakeSection => '唤醒';

  @override
  String get displayWakeOnCrownUp => '向上旋转表冠唤醒';

  @override
  String get displayWakeDuration => '唤醒时长';

  @override
  String get displayWakeFor15Seconds => '唤醒 15 秒';

  @override
  String get displayWakeFor70Seconds => '唤醒 70 秒';

  @override
  String get displayWakeDurationFooter => '选择轻点唤醒 Apple Watch 后屏幕保持点亮的时长。';

  @override
  String get appViewTitle => 'App 视图';

  @override
  String get appViewGrid => '网格视图';

  @override
  String get appViewList => '列表视图';

  @override
  String get appViewFooter => '选择在 Apple Watch 上以图标网格视图还是按字母顺序排列的列表视图显示 App。';

  @override
  String get watchOrientationTitle => '手表方向';

  @override
  String get orientationWearWatchOn => '佩戴手腕';

  @override
  String get orientationCrownOnLeft => '数码表冠在左侧';

  @override
  String get orientationCrownOnRight => '数码表冠在右侧';

  @override
  String get orientationFooter =>
      '选择佩戴手腕和数码表冠方向后，Apple Watch 会在抬腕时适时唤醒并正确调整屏幕方向。';

  @override
  String get returnToClockTitle => '返回表盘';

  @override
  String get returnToClockAlways => '始终';

  @override
  String get returnToClockAfter2Minutes => '2 分钟后';

  @override
  String get returnToClockAfter1Hour => '1 小时后';

  @override
  String get returnToClockPressCrown => '按下数码表冠时';

  @override
  String get returnToClockFooter => '选择屏幕熄灭后 Apple Watch 从已打开的 App 返回表盘的时机。';

  @override
  String get generalAutoLaunchSection => '自动启动';

  @override
  String get generalAutoLaunchAudioApps => '自动启动音频 App';

  @override
  String get generalAutoLaunchPhone => '自动启动通话控制';

  @override
  String get generalFeaturesSection => '功能';

  @override
  String get generalNightstandMode => '床头钟模式';

  @override
  String get generalEnableScreenshots => '启用截屏';

  @override
  String get generalBackgroundAppRefresh => '后台 App 刷新';

  @override
  String get generalHandoff => '启用接力';

  @override
  String get generalFocusSection => '专注与勿扰模式';

  @override
  String get generalMirrorDnd => '镜像勿扰模式';

  @override
  String get generalWorkoutDnd => '体能训练勿扰模式';

  @override
  String get generalUnitsSection => '单位与度量';

  @override
  String get generalTemperatureUnit => '温度';

  @override
  String get unitCelsius => '摄氏度 (°C)';

  @override
  String get unitFahrenheit => '华氏度 (°F)';

  @override
  String get generalMeasurementSystem => '度量衡系统';

  @override
  String get unitMetric => '公制';

  @override
  String get unitUS => '美制';

  @override
  String get unitUK => '英制';

  @override
  String get watchClockTitle => '时钟';

  @override
  String get clockWatchSettingsSection => '手表时钟';

  @override
  String get clockSpeakTime => '语音报时';

  @override
  String get clockSpeakTimeControlWithSilent => '随静音模式控制';

  @override
  String get clockSpeakTimeAlways => '始终语音报时';

  @override
  String get clockSpeakTimeCharacterVoice => '卡通角色语音';

  @override
  String get clockChimes => '报时';

  @override
  String get clockChimesSchedule => '定时';

  @override
  String get clockChimesHourly => '每小时';

  @override
  String get clockChimesEvery30Minutes => '每 30 分钟';

  @override
  String get clockChimesEvery15Minutes => '每 15 分钟';

  @override
  String get clockChimesSound => '声音';

  @override
  String get clockChimesBells => '铃声';

  @override
  String get clockChimesBirds => '鸟鸣';

  @override
  String get clockTapticTime => '触感报时';

  @override
  String get clockTapticTimeStyle => '触感报时样式';

  @override
  String get clockTapticTimeDigits => '数字';

  @override
  String get clockTapticTimeTerse => '简短';

  @override
  String get clockTapticTimeMorse => '莫尔斯电码';

  @override
  String get clockTapticTimeSpeed => '触感报时速度';

  @override
  String get clockAndroidSyncSection => 'Android 时钟同步';

  @override
  String get soundsHapticsTitle => '声音与触感';

  @override
  String get soundsHapticsSection => '触感';

  @override
  String get soundsProminentHaptic => '显著触感';

  @override
  String get soundsHapticsFooter =>
      '旋转数码表冠时，“表冠触感”会提供触觉反馈。“显著触感”会在常见提醒到达前预先轻触提示。';

  @override
  String get soundsGesturesSection => '手势与提醒';

  @override
  String get soundsAudioControlTitle => '请在 Apple Watch 上控制';

  @override
  String get soundsAudioControlNotice =>
      '静音模式、提醒音量和触感提醒强度需直接在 Apple Watch 上调整。watchOS 通过独立的 NanoAudioControl 协议而非偏好设置同步来管理实时音频音量。';

  @override
  String get gesturesTitle => '手势';

  @override
  String get gesturesHandSection => '手部手势';

  @override
  String get gesturesAllHandGestures => '所有手部手势';

  @override
  String get gesturesHandFooter => '启用“互点两下”和“轻甩手腕”等单手 watchOS 手势。';

  @override
  String get gesturesDoubleTapPlayback => '播放';

  @override
  String get gesturesDoubleTapPlayPause => '播放 / 暂停';

  @override
  String get gesturesDoubleTapSkip => '跳过';

  @override
  String get gesturesDoubleTapSmartStack => '智能叠放';

  @override
  String get gesturesDoubleTapAdvance => '向下滚动';

  @override
  String get gesturesDoubleTapSelect => '选择';

  @override
  String get gesturesIgnoreVisionPro => '佩戴 Apple Vision Pro 时忽略';

  @override
  String get gesturesDoubleTapFooter => '将食指和拇指互点两下即可控制媒体播放或浏览智能叠放。';

  @override
  String get gesturesWristCoverSection => '手腕与遮盖';

  @override
  String get gesturesWristFlick => '轻甩手腕';

  @override
  String get gesturesWristCoverFooter => '轻甩手腕即可关闭提醒和计时器，或用手掌遮盖表盘将提醒静音。';

  @override
  String get accessibilityTitle => '辅助功能';

  @override
  String get accessibilityVisionSection => '视觉';

  @override
  String get accessibilityZoom => '缩放';

  @override
  String get accessibilityGrayscale => '灰度';

  @override
  String get accessibilityReduceTransparency => '降低透明度';

  @override
  String get accessibilityIncreaseContrast => '增强对比度';

  @override
  String get accessibilityOnOffLabels => '开/关标签';

  @override
  String get accessibilityButtonShapes => '按钮形状';

  @override
  String get accessibilityMinimumBrightness => '最低亮度';

  @override
  String get accessibilityVisionFooter => '“最低亮度”会提高屏幕最暗时的亮度下限，便于在较暗环境中看清文字。';

  @override
  String get accessibilityMotionSection => '动态效果';

  @override
  String get accessibilityReduceMotion => '减弱动态效果';

  @override
  String get accessibilityAutoplayMessageEffects => '自动播放信息效果';

  @override
  String get accessibilityMotionFooter =>
      '减弱动态效果会限制用户界面的动态动画，包括图标视差效果和 App 切换过渡。';

  @override
  String get accessibilityHearingSection => '听觉';

  @override
  String get accessibilityMonoAudio => '单声道音频';

  @override
  String get accessibilityAudioBalance => '音频平衡';

  @override
  String get accessibilityAudioBalanceLeftShort => '左';

  @override
  String get accessibilityAudioBalanceRightShort => '右';

  @override
  String get accessibilityAudioBalanceCenter => '居中';

  @override
  String accessibilityAudioBalanceLeft(int percent) {
    return '左侧 $percent%';
  }

  @override
  String accessibilityAudioBalanceRight(int percent) {
    return '右侧 $percent%';
  }

  @override
  String get accessibilityAudioBalanceFooter =>
      '使用“单声道音频”将左右声道合并播放，或调整左右立体声声道之间的音量平衡。';

  @override
  String get accessibilityMotorSection => '肢体活动';

  @override
  String get accessibilityAssistiveTouch => '辅助触控';

  @override
  String get accessibilityQuickActions => '快速操作';

  @override
  String get accessibilityQuickActionsWhenAssistiveTouch => '开启辅助触控时';

  @override
  String get accessibilityQuickActionsOn => '开';

  @override
  String get accessibilityQuickActionsOff => '关';

  @override
  String get accessibilityMotorFooter =>
      '使用辅助触控和快速操作，无需触碰屏幕即可操控 Apple Watch 并回应提醒。';

  @override
  String get privacySensorsTitle => '隐私与传感器';

  @override
  String get privacyHeartSection => '心脏与通知';

  @override
  String get privacyHighHrThreshold => '高心率阈值';

  @override
  String get privacyLowHrThreshold => '低心率阈值';

  @override
  String privacyHrBpmValue(int bpm) {
    return '$bpm 次/分';
  }

  @override
  String get privacyIrregularRhythmNotifications => '心律不齐通知';

  @override
  String get privacyCardioFitnessNotifications => '有氧适能通知';

  @override
  String get privacyHeartFooter =>
      '当你处于静息状态且心率持续高于或低于所选阈值，或检测到心律不齐、有氧适能偏低时，Apple Watch 可向你发送提醒。';

  @override
  String get privacyHealthSensorsSection => '健康与体能传感器';

  @override
  String get privacyFitnessTracking => '体能跟踪';

  @override
  String get privacyTimeInDaylight => '日光下时间';

  @override
  String get privacyHealthSensorsFooter =>
      '传感器会测量身体活动、睡眠期间的呼吸频率和环境日光照射时长，用于健康与健身记录指标。';

  @override
  String get privacyBloodOxygenMeasurements => '血氧测量';

  @override
  String get privacyBloodOxygenInSleep => '在睡眠专注模式下';

  @override
  String get privacyBloodOxygenInTheater => '在影院模式下';

  @override
  String get privacyBloodOxygenFooter =>
      '允许在睡眠专注模式或影院模式下进行后台血氧测量。在较暗环境中可能会看到传感器发出的红光。';

  @override
  String get privacyLockScreenSection => '锁定屏幕隐私';

  @override
  String get privacyShowComplicationsWhenLocked => '锁定时显示复杂功能数据';

  @override
  String get privacyShowComplicationsLockedFooter =>
      '关闭后，Apple Watch 处于锁定状态时将隐藏表盘复杂功能中的个人数据。';

  @override
  String get updateTermsTitle => '条款与条件';

  @override
  String get updateReadTerms => '阅读条款与条件';

  @override
  String get updateTermsAgree => '同意';

  @override
  String get updateTermsLoadFailed => '无法加载更新协议。请刷新状态后重试。';

  @override
  String get updateTermsReady => '请在下载前先在下方查看并同意 Apple 更新协议。';

  @override
  String get updateTermsLegacyUnavailable =>
      'watchOS 5 手表端没有“软件更新”菜单。正在此处加载 Apple 更新协议 — 请检查网络连接并轻点“刷新状态”重试。';

  @override
  String get pingWatchTitle => '呼叫 Apple Watch';

  @override
  String get pingWatchQueued => '已向 Apple Watch 发送呼叫信号。';

  @override
  String get pingWatchFailed => '无法呼叫 Apple Watch。';

  @override
  String get restartWatchTitle => '重新启动 Apple Watch';

  @override
  String get restartWatchConfirmDetail =>
      '此操作仅对 Apple Watch 执行常规重启，不会抹掉任何数据。每次连接会话仅可请求一次，且在编辑表盘期间不可用。';

  @override
  String get restartWatchAction => '重新启动';

  @override
  String get restartWatchQueued => '已请求重新启动。Apple Watch 即将重启。';

  @override
  String get restartWatchRejected => '重启请求被拒绝。请等待表盘编辑完成或重新连接。';

  @override
  String get restartWatchUnavailable => '当前无法重新启动。';

  @override
  String get sysdiagnoseSectionTitle => '手表系统诊断 (Sysdiagnose)';

  @override
  String get sysdiagnoseListArchives => '列出手表 Sysdiagnose 归档';

  @override
  String get sysdiagnoseCollect => '收集手表 Sysdiagnose';

  @override
  String get sysdiagnoseCollectConfirmTitle => '收集手表 Sysdiagnose？';

  @override
  String get sysdiagnoseCollectConfirmDetail =>
      '这将在 Apple Watch 上启动非破坏性诊断日志收集。整个过程需要几分钟，不会抹掉任何数据。';

  @override
  String get sysdiagnoseCollectAction => '收集';

  @override
  String get sysdiagnoseRequestQueued => '请求已排队，正在等待手表回复。';

  @override
  String get sysdiagnoseRequestFailed => '无法发送 Sysdiagnose 请求。';

  @override
  String sysdiagnoseArchivesCount(int count) {
    String _temp0 = intl.Intl.pluralLogic(
      count,
      locale: localeName,
      other: 'Apple Watch 上有 $count 个归档',
      zero: 'Apple Watch 上没有 Sysdiagnose 归档',
    );
    return '$_temp0';
  }

  @override
  String get clockNewAlarm => '新建手表闹钟';

  @override
  String get clockEditAlarm => '编辑手表闹钟';

  @override
  String get clockAlarmEditAction => '编辑';

  @override
  String get clockAlarmDeleteAction => '删除';

  @override
  String get clockAlarmSaveAction => '存储';

  @override
  String get clockRepeatNever => '永不';

  @override
  String get clockRepeatEveryDay => '每天';

  @override
  String get clockRepeatWeekdays => '工作日';

  @override
  String get clockRepeatWeekends => '周末';

  @override
  String get weekdayMonShort => '周一';

  @override
  String get weekdayTueShort => '周二';

  @override
  String get weekdayWedShort => '周三';

  @override
  String get weekdayThuShort => '周四';

  @override
  String get weekdayFriShort => '周五';

  @override
  String get weekdaySatShort => '周六';

  @override
  String get weekdaySunShort => '周日';

  @override
  String get clockAppUnavailableDirectOk =>
      '与 Android 时钟同步需要 AOSP 时钟。无需它即可直接管理手表闹钟和计时器。';

  @override
  String get clockRootRequiredDirectOk =>
      '与 Android 时钟同步需要具备 root 权限的 Bridge 连接。无需 root 即可直接管理手表闹钟和计时器。';

  @override
  String get wifiSecurityLabel => '安全性';

  @override
  String get wifiSecurityWpa2 => 'WPA2';

  @override
  String get wifiSecurityWpa2Wpa3 => 'WPA2/3';

  @override
  String get wifiSecurityWpa3 => 'WPA3';

  @override
  String get wifiHiddenNetwork => '隐藏网络';

  @override
  String get healthConnectNewPermissionsHint => '有新的 Health Connect 权限可供授予。';

  @override
  String get desktopFacesConnectToLoad => '连接手表以加载表盘。';

  @override
  String get desktopFacesRefreshForComplete => '刷新以加载完整表盘合集。';

  @override
  String get desktopFacesNoneReported => '未报告已安装的表盘。';

  @override
  String get desktopFacesTapToSelect => '轻点表盘即可设为当前表盘。勾选标记以手表确认为准。';

  @override
  String get desktopFacesRefresh => '刷新表盘';

  @override
  String get desktopFacesAddMakesCurrent => '添加表盘后，它会成为手表上的当前表盘。';

  @override
  String get desktopFacesTemplatesLoadError => '无法加载表盘模板。';

  @override
  String get installedAppsTitle => '已安装的 App';

  @override
  String get watchAppsSearchPlaceholder => '搜索 App';

  @override
  String get watchAppsUserSection => '已安装的 App';

  @override
  String get watchAppsBuiltInSection => '内置 Apple App';

  @override
  String get watchAppsAvailableBuiltInSection => '可安装的内置 App';

  @override
  String get watchAppsOfflineBanner =>
      '当前显示上次连接缓存的 App 列表。连接 Apple Watch 以刷新或管理 App。';

  @override
  String get watchAppsHydratingBanner => '正在从 Apple Watch 同步已安装的 App…';

  @override
  String get watchAppsConnectToLoad => '连接 Apple Watch 以查看已安装的 App。';

  @override
  String get watchAppsEmptyList => 'Apple Watch 未报告任何 App。';

  @override
  String get watchAppsNoMatches => '没有匹配的 App';

  @override
  String get watchAppsInstallingPlaceholder => '正在安装…';

  @override
  String get watchAppsInstallButton => '安装';

  @override
  String get watchAppsUninstallButton => '卸载 App';

  @override
  String watchAppsUninstallConfirmTitle(String appName) {
    return '移除“$appName”？';
  }

  @override
  String watchAppsUninstallConfirmMessage(String appName) {
    return '这将从 Apple Watch 上移除“$appName”及其数据。';
  }

  @override
  String get watchAppsUninstallConfirmAction => '移除';

  @override
  String get watchAppsDetailInfoSection => 'App 信息';

  @override
  String get watchAppsBundleIdLabel => '包标识符';

  @override
  String get watchAppsVersionLabel => '版本';

  @override
  String get watchAppsTypeLabel => '类型';

  @override
  String get watchAppsTypeUser => '用户 App';

  @override
  String get watchAppsTypeSystem => '内置 Apple App';

  @override
  String get watchAppsTypeUnknown => '未知';

  @override
  String get watchAppsModeLabel => '模式';

  @override
  String get watchAppsModeWatchOnly => '仅限手表';

  @override
  String get watchAppsModeIndependent => '独立 App';

  @override
  String get watchAppsModeDependent => '依赖配套 App';

  @override
  String get watchAppsCompanionIdLabel => '配套 App';

  @override
  String get watchAppsRemovabilityLabel => '可移除性';

  @override
  String get watchAppsRemovabilityAllowed => '允许移除';

  @override
  String get watchAppsRemovabilityDisallowed => '已受限';

  @override
  String get watchAppsRemovabilityNotPossible => '系统必需';

  @override
  String get watchAppsRemovabilityChecking => '正在等待 Apple Watch 确认是否可移除此 App。';

  @override
  String get watchAppsOfflineCannotModify => '连接 Apple Watch 后即可移除或安装 App。';

  @override
  String get watchAppsCannotBeRemoved => '此内置 App 为 watchOS 所需，无法移除。';

  @override
  String get watchAppsRemovalDisallowed => 'Apple Watch 当前不允许移除此 App。';

  @override
  String get watchAppsBetaTag => '测试版';

  @override
  String get watchAppsProfileValidatedTag => '已验证描述文件';

  @override
  String get watchAppsStatusQueued => '请求已发送至 Apple Watch…';

  @override
  String get watchAppsStatusConfirmed => 'Apple Watch 已确认。';

  @override
  String get watchAppsStatusRejected => '请求已被拒绝。请刷新 App 列表后重试。';

  @override
  String get watchAppsStatusFailed => 'Apple Watch 无法完成该请求。';

  @override
  String watchAppsStatusFailedCode(String code) {
    return 'Apple Watch 报告错误 $code。';
  }

  @override
  String get watchAppsStatusUnavailable => 'Apple Watch 不可用。请检查连接后重试。';

  @override
  String get watchAppsRefreshButton => '刷新';

  @override
  String watchStorageUsedOfCapacity(String used, String capacity) {
    return '已使用 $used / $capacity';
  }

  @override
  String get watchStorageCalculatingBanner => '正在计算 Apple Watch 储存空间…';

  @override
  String get watchStorageOfflineBanner =>
      '当前显示上次保存的储存空间数据。连接 Apple Watch 后可刷新或清理缓存。';

  @override
  String get watchStorageConnectToLoad => '连接 Apple Watch 以查看储存空间详情。';

  @override
  String get watchStorageAppsSection => 'App';

  @override
  String get watchStorageEmptyApps => 'Apple Watch 未报告各 App 的储存空间占用。';

  @override
  String get watchStorageAppBreakdownSection => '储存空间占用';

  @override
  String get watchStorageAppSize => 'App 大小';

  @override
  String get watchStorageDocsAndData => '文稿与数据';

  @override
  String get watchStoragePurgeableCache => '可清理缓存';

  @override
  String get watchStorageVendorLabel => '开发者';

  @override
  String get watchStoragePurgeButton => '清理缓存';

  @override
  String watchStoragePurgeConfirmTitle(String appName) {
    return '清理“$appName”的缓存？';
  }

  @override
  String watchStoragePurgeConfirmMessage(String appName) {
    return '这将请求 Apple Watch 清除“$appName”的临时缓存文件。App 本身和您的账户数据将会保留。';
  }

  @override
  String get watchStoragePurgeConfirmAction => '清理缓存';

  @override
  String get watchStorageOfflineCannotPurge => '连接 Apple Watch 后即可清理缓存数据。';

  @override
  String get watchStoragePurgeNotSupported => '此 App 在 watchOS 上不支持手动清理缓存。';

  @override
  String get watchStorageStatusQueued => '请求已发送至 Apple Watch…';

  @override
  String get watchStorageStatusConfirmed => '已从 Apple Watch 更新储存空间数据。';

  @override
  String get watchStorageStatusPurgeConfirmed => 'Apple Watch 已确认缓存清理。';

  @override
  String get watchStorageStatusRejected => '请求已被拒绝。请刷新储存空间数据后重试。';

  @override
  String get watchStorageStatusFailed => 'Apple Watch 无法完成储存空间请求。';

  @override
  String get watchStorageStatusUnavailable => 'Apple Watch 不可用。请检查连接后重试。';

  @override
  String watchStoragePurgeErrorBanner(String appName, String code) {
    return '无法清理 $appName 的缓存（错误 $code）。';
  }

  @override
  String get watchStorageCategoryApps => 'App';

  @override
  String get watchStorageCategoryPhotos => '照片';

  @override
  String get watchStorageCategoryMedia => '媒体';

  @override
  String get watchStorageCategoryMessages => '信息';

  @override
  String get watchStorageCategoryBooks => '图书';

  @override
  String get watchStorageCategoryMail => '邮件';

  @override
  String get watchStorageCategoryCloud => 'iCloud';

  @override
  String get watchStorageCategorySystem => 'watchOS';

  @override
  String get watchStorageCategoryOther => '其他';

  @override
  String get watchStorageCategoryUsed => '已用';

  @override
  String get appLayoutFeature => 'App 布局与偏好设置';

  @override
  String get appStoreTitle => 'App Store';

  @override
  String get appStoreAutomaticDownloadsSection => '自动下载';

  @override
  String get appStoreAutoDownloads => '自动下载';

  @override
  String get appStoreAutoUpdates => '自动更新';

  @override
  String get appStoreFooter => '自动下载在其他设备上购买的新 App，并自动安装 watchOS App 更新。';

  @override
  String get appStoreAccountNotReadyBanner =>
      '在 Apple Watch 上登录 App Store 后，即可配置自动下载和自动更新。';

  @override
  String get appStoreOfflineBanner =>
      '当前显示上次保存的 App Store 设置。连接 Apple Watch 后即可更改。';

  @override
  String get appStoreConnectToLoad => '连接 Apple Watch 以查看 App Store 设置。';

  @override
  String get appPrefsStatusQueued => '正在将偏好设置保存到 Apple Watch…';

  @override
  String get appPrefsStatusConfirmed => '已在 Apple Watch 上保存。';

  @override
  String get appPrefsStatusRejected => 'Apple Watch 拒绝了此更改。';

  @override
  String get appPrefsStatusFailed => 'Apple Watch 无法应用该偏好设置。';

  @override
  String get appPrefsStatusUnavailable => '连接 Apple Watch 以更新此偏好设置。';

  @override
  String get appPrefsOfflineBanner => '当前显示上次保存的偏好设置。连接 Apple Watch 后即可更改。';

  @override
  String get appSwitcherHeader => 'App 切换器';

  @override
  String get appSwitcherFavorites => '个人收藏';

  @override
  String get appSwitcherRecents => '最近使用';

  @override
  String get appSwitcherFooter => '选择 App 切换器显示您个人收藏的 App 还是最近使用的 App。';

  @override
  String get appLayoutFavoritesHeader => '个人收藏顺序';

  @override
  String appLayoutFavoritesFooter(int count) {
    return 'App 切换器中最多可固定 $count 个个人收藏 App。';
  }

  @override
  String get appLayoutFavoritesEmpty => 'Apple Watch 上未配置个人收藏 App。';

  @override
  String get appLayoutAddFavorite => '添加个人收藏 App';

  @override
  String get appLayoutArrangementHeader => '主屏幕排列';

  @override
  String get appLayoutArrangementFooter => '调整 App 在 Apple Watch 网格视图中的排列顺序。';

  @override
  String get appLayoutArrangementEmpty => '连接 Apple Watch 以加载主屏幕 App 布局。';

  @override
  String get appLayoutMoveUp => '上移';

  @override
  String get appLayoutMoveDown => '下移';

  @override
  String get appLayoutRemove => '移除';

  @override
  String get appPrefsSectionHeader => 'App 偏好设置';

  @override
  String get appPrefsReturnToClock => '返回表盘';

  @override
  String get appPrefsReturnDefault => '默认';

  @override
  String get appPrefsReturnAlwaysInSession => '会话期间返回 App';

  @override
  String get appPrefsAlwaysOnHeader => '全天候显示隐私';

  @override
  String get appPrefsHideAppData => '隐藏 App 数据';

  @override
  String get appPrefsHideNotifications => '隐藏通知';

  @override
  String get appPrefsHideLiveActivities => '隐藏实时活动';

  @override
  String get appPrefsLiveActivitiesHeader => '实时活动';

  @override
  String get appPrefsAllowLiveActivities => '允许实时活动';

  @override
  String get appPrefsAutoLaunchBehavior => '自动启动实时活动';

  @override
  String get appPrefsAutoLaunchOff => '关闭';

  @override
  String get appPrefsAutoLaunchSmartStack => '智能叠放';

  @override
  String get appPrefsAutoLaunchApp => 'App';

  @override
  String get appPrefsResetToDefault => '恢复默认';

  @override
  String get appPrefsNotificationsLink => '通知设置';

  @override
  String get displayAlwaysOnPrivacyHeader => '全天候显示默认隐私';

  @override
  String get displayAlwaysOnPrivacyFooter => '在放下手腕时隐藏 App 内容、通知或实时活动。';

  @override
  String get displayLiveActivitiesHeader => '实时活动默认设置';

  @override
  String get displayAutoLaunchLiveActivities => '自动启动实时活动';

  @override
  String get generalDepthAutoLaunchHeader => '入水时';

  @override
  String get generalDepthAutoLaunchBehavior => '自动启动 App';

  @override
  String get generalDepthBehaviorOff => '关闭';

  @override
  String get generalDepthBehaviorSelectedApp => '所选 App';

  @override
  String get generalDepthBehaviorWatchFace => '表盘';

  @override
  String get generalDepthThreshold => '启动阈值';

  @override
  String get generalDepthThresholdImmediate => '立即';

  @override
  String get generalDepthThresholdOneMeter => '水深 1 米时';

  @override
  String get generalDepthSelectedApp => '所选 App';

  @override
  String get generalQuickSwitchHeader => '操作按钮快速切换';

  @override
  String get generalQuickSwitchEnabled => '快速切换';

  @override
  String get generalQuickSwitchFooter =>
      '在 Apple Watch Ultra 上按住操作按钮以在已启用的操作间切换。';

  @override
  String get watchAppInstallerFeature => 'App 安装与描述文件';

  @override
  String get watchAppInstallerTitle => '安装手表 App (.ipa)';

  @override
  String get watchAppInstallerSectionHeader => '安装与描述文件';

  @override
  String get watchAppInstallerPickButton => '选择 .ipa 安装包';

  @override
  String get watchAppInstallerPickFooter =>
      '选择已签名的 WatchKit .ipa 或 .zip 安装包（最大 128 MiB）以安装到 Apple Watch。';

  @override
  String get watchAppInstallerConnectRequired =>
      '连接 Apple Watch 以安装已签名的 WatchKit App。';

  @override
  String get watchAppInstallerCancelButton => '取消安装';

  @override
  String get watchAppInstallerStagePreparing => '正在准备安装包…';

  @override
  String get watchAppInstallerStageUploading => '正在上传安装包…';

  @override
  String get watchAppInstallerStageFinalizing => '正在校验安装包…';

  @override
  String get watchAppInstallerStageQueued => '已加入 Apple Watch 安装队列…';

  @override
  String get watchAppInstallerStageOpeningChannel => '正在打开 AppConduit 通道…';

  @override
  String get watchAppInstallerStagePlaceholder => '正在安装应用占位符…';

  @override
  String get watchAppInstallerStageTransferring => '正在将 App 传输到 Apple Watch…';

  @override
  String get watchAppInstallerStageInstalling => '正在 Apple Watch 上安装…';

  @override
  String get watchAppInstallerStageCancelling => '正在取消安装…';

  @override
  String get watchAppInstallerStageCompleted => '已安装到 Apple Watch。';

  @override
  String get watchAppInstallerStageCancelled => '安装已取消。';

  @override
  String get watchAppInstallerStageFailed => '安装失败。';

  @override
  String get watchAppInstallerSummaryHeader => '安装包摘要';

  @override
  String get watchAppInstallerBundleIdLabel => '套装 ID';

  @override
  String get watchAppInstallerVersionLabel => '版本';

  @override
  String get watchAppInstallerUdidStatusLabel => '描述文件';

  @override
  String get watchAppInstallerUdidMatched => '手表 UDID 已匹配';

  @override
  String get watchAppInstallerUdidMismatch => '手表 UDID 不匹配';

  @override
  String get watchAppInstallerUdidEnterprise => '企业描述文件';

  @override
  String get watchAppInstallerUdidUnchecked => '未验证 UDID';

  @override
  String get watchAppInstallerUdidNone => '无内嵌描述文件';

  @override
  String watchAppInstallerErrorCode(String code) {
    return '错误代码：$code';
  }

  @override
  String watchAppInstallerMisErrorCode(String code) {
    return 'MIS 错误：$code';
  }

  @override
  String get watchAppInstallerPackageTooLarge => '手表 App 安装包超出 128 MiB 限制。';

  @override
  String get watchAppInstallerPackageInvalid => '无法读取所选的手表 App 安装包。';

  @override
  String get watchProfilesTitle => '描述文件';

  @override
  String get watchProfilesInstallButton => '安装 .mobileprovision';

  @override
  String get watchProfilesInstallFooter =>
      '安装或移除 Apple Watch 配置文件（.mobileprovision，最大 128 KiB）。';

  @override
  String get watchProfilesConnectRequired => '连接 Apple Watch 以查看或管理描述文件。';

  @override
  String get watchProfilesOfflineBanner =>
      '显示上次加载的描述文件。连接 Apple Watch 以安装或移除描述文件。';

  @override
  String get watchProfilesEmpty => 'Apple Watch 上未安装描述文件。';

  @override
  String get watchProfilesCountLabel => '已安装的描述文件';

  @override
  String get watchProfilesTeamLabel => '团队';

  @override
  String get watchProfilesAppIdLabel => 'App ID';

  @override
  String get watchProfilesUuidLabel => 'UUID';

  @override
  String get watchProfilesExpiresLabel => '过期时间';

  @override
  String get watchProfilesExpiredBadge => '已过期';

  @override
  String get watchProfilesEnterpriseBadge => '企业版';

  @override
  String get watchProfilesRemoveButton => '移除';

  @override
  String get watchProfilesRemoveTitle => '移除描述文件？';

  @override
  String watchProfilesRemoveMessage(String name) {
    return '要从 Apple Watch 移除“$name”吗？依赖此描述文件的已签名 App 可能无法启动。';
  }

  @override
  String get watchProfilesStatusQueued => '正在向 Apple Watch 发送请求…';

  @override
  String get watchProfilesStatusConfirmed => '已在 Apple Watch 上更新。';

  @override
  String get watchProfilesStatusRejected => 'Apple Watch 拒绝了请求。';

  @override
  String get watchProfilesStatusFailed => 'Apple Watch 无法完成描述文件操作。';

  @override
  String get watchProfilesStatusUnavailable => '连接 Apple Watch 以管理描述文件。';

  @override
  String get watchProfilesFileTooLarge => '描述文件超出 128 KiB 限制。';

  @override
  String watchProfilesErrorDetail(String action, String code) {
    return '最近错误（$action）：$code';
  }

  @override
  String get watchProfilesActionFetch => '获取';

  @override
  String get watchProfilesActionInstall => '安装';

  @override
  String get watchProfilesActionRemove => '移除';

  @override
  String watchProfilesErrorCodeWithMis(String code, String misCode) {
    return '$code（MIS 错误 $misCode）';
  }

  @override
  String get watchConnectivityFeature => 'WatchConnectivity 插件';

  @override
  String get watchConnectivityTitle => '插件通信桥接';

  @override
  String get watchConnectivitySectionHeader => '插件桥接（WatchConnectivity）';

  @override
  String get watchConnectivityStatusHeader => '服务状态';

  @override
  String get watchConnectivityDaemonReadyLabel => '手表服务（wcd）';

  @override
  String get watchConnectivityDaemonReadyYes => '就绪';

  @override
  String get watchConnectivityDaemonReadyNo => '未就绪';

  @override
  String get watchConnectivityFirstUnlockLabel => '手表解锁状态';

  @override
  String get watchConnectivityFirstUnlockYes => '已解锁';

  @override
  String get watchConnectivityFirstUnlockNo => '已锁定';

  @override
  String get watchConnectivityEndpointLabel => '本地插件端点';

  @override
  String get watchConnectivityCopyEndpoint => '复制端点';

  @override
  String get watchConnectivityCopiedNotice => '已复制到剪贴板。';

  @override
  String get watchConnectivityOfflineBanner =>
      'Apple Watch 离线。您仍可授权、轮换令牌或撤销本地插件；重新连接后将自动同步。';

  @override
  String get watchConnectivityPairRequired =>
      '请先配对 Apple Watch 以管理 WatchConnectivity 插件。';

  @override
  String get watchConnectivityReachableHeader => '可达的手表 App';

  @override
  String get watchConnectivityReachableBadge => '可达';

  @override
  String get watchConnectivityDiscoveredHeader => '发现的手表 App';

  @override
  String get watchConnectivityDiscoveredFooter => '尝试连接配套插件的第三方 WatchKit App。';

  @override
  String get watchConnectivityTransfersHeader => '进行中的传输';

  @override
  String get watchConnectivityTransferOutgoing => '发送中';

  @override
  String get watchConnectivityTransferIncoming => '接收中';

  @override
  String get watchConnectivityTransferKindFile => '文件';

  @override
  String get watchConnectivityTransferKindUserInfo => '用户信息';

  @override
  String get watchConnectivityPendingHeader => '待授权的 Android 调用方';

  @override
  String get watchConnectivityPendingFooter =>
      '尝试连接 WatchConnectivityPluginService 的 Android 应用。轻点“授权”以核验其签名证书并绑定手表 App。';

  @override
  String get watchConnectivityBindingsHeader => '已授权插件';

  @override
  String get watchConnectivityBindingsFooter =>
      '仅明确授权的第三方应用可交换 WatchConnectivity 消息、上下文、userInfo 或文件。严禁使用 Apple 系统 Bundle ID（com.apple.*）。';

  @override
  String get watchConnectivityBindingsEmpty => '尚未为此 Apple Watch 授权任何插件。';

  @override
  String watchConnectivityClientsConnected(int count) {
    return '已连接 $count 个客户端';
  }

  @override
  String get watchConnectivityApproveButton => '授权插件';

  @override
  String get watchConnectivityApproveAction => '授权';

  @override
  String get watchConnectivityRevokeButton => '撤销';

  @override
  String get watchConnectivityRotateButton => '轮换令牌';

  @override
  String get watchConnectivityRevokeTitle => '撤销插件访问权限？';

  @override
  String watchConnectivityRevokeMessage(String name, String bundleId) {
    return '要撤销“$name”（$bundleId）吗？活动插件连接将立即断开。';
  }

  @override
  String get watchConnectivityDialogTitle => '授权插件';

  @override
  String get watchConnectivityPluginNameLabel => '插件名称';

  @override
  String get watchConnectivityPluginNamePlaceholder => '我的桌面插件';

  @override
  String get watchConnectivityDisplayNameLabel => '显示名称（可选）';

  @override
  String get watchConnectivityAndroidPackageLabel => 'Android 包名';

  @override
  String get watchConnectivityAndroidPackagePlaceholder =>
      'com.example.androidplugin';

  @override
  String get watchConnectivityCertSha256Label => '签名证书 SHA-256';

  @override
  String get watchConnectivityCertSha256Placeholder => '64 位小写十六进制字符';

  @override
  String get watchConnectivityWatchBundleLabel => '手表 App Bundle ID';

  @override
  String get watchConnectivityWatchBundlePlaceholder =>
      'com.example.MyWatchApp';

  @override
  String get watchConnectivityValidationAppleReserved =>
      '严禁授权 Apple 系统 Bundle ID（com.apple.*）。';

  @override
  String get watchConnectivityValidationInvalidBundle =>
      '请输入有效的反向域名 Bundle ID（例如 com.example.MyApp）。';

  @override
  String get watchConnectivityValidationInvalidName => '请输入插件名称（最多 80 个字符）。';

  @override
  String get watchConnectivityValidationInvalidDisplayName =>
      '显示名称不能超过 120 个字符。';

  @override
  String get watchConnectivityValidationInvalidPackage => '请输入有效的 Android 包名。';

  @override
  String get watchConnectivityValidationInvalidCert =>
      '请输入 64 位小写 SHA-256 十六进制摘要。';

  @override
  String get watchConnectivityTokenDialogTitle => '一次性插件令牌';

  @override
  String get watchConnectivityTokenDialogMessage =>
      '请立即复制此客户端令牌。系统不会明文保存，关闭此窗口后将无法再次查看。';

  @override
  String get watchConnectivityCopyToken => '复制令牌';

  @override
  String get watchConnectivityStatusApproved => '插件已授权。';

  @override
  String get watchConnectivityStatusRevoked => '插件权限已撤销。';

  @override
  String get watchConnectivityStatusRotated => '插件令牌已轮换。';

  @override
  String get watchConnectivityStatusRejected => '请求被拒绝。';

  @override
  String get watchConnectivityStatusUnavailable => 'WatchConnectivity 管理不可用。';

  @override
  String get appleAccountTitle => 'Apple 账户';

  @override
  String get appleAccountSignedInBadge => '已登录';

  @override
  String get appleAccountSignedOutBadge => '未登录';

  @override
  String get appleAccountActionRequiredBadge => '需要操作';

  @override
  String get appleAccountCompanionSection => '配套设备 Apple 账户';

  @override
  String get appleAccountCompanionFooter => '凭据加密保存在本地保险库中，绝不会写入日志或应用偏好设置。';

  @override
  String get appleAccountStatusRow => '状态';

  @override
  String get appleAccountAuthTypeRow => '认证方式';

  @override
  String get appleAccountAnisetteModeLabel => 'Anisette 来源';

  @override
  String get appleAccountAnisetteWatchHardware => '手表硬件';

  @override
  String get appleAccountAnisetteCompanionProxied => '配套服务器';

  @override
  String get appleAccountAnisetteUrlLabel => 'Anisette 服务器 URL';

  @override
  String get appleAccountAnisetteUrlPlaceholder =>
      'https://anisette.example.com';

  @override
  String get appleAccountAnisetteUrlInvalid =>
      '请输入有效的 HTTPS URL（例如 https://anisette.example.com）。';

  @override
  String get appleAccountWatchRequiredForHardwareAnisette =>
      '请连接 Apple Watch 以使用手表硬件 Anisette 登录，或切换到配套服务器。';

  @override
  String get appleAccountEmailLabel => 'Apple 账户';

  @override
  String get appleAccountEmailPlaceholder => 'name@example.com';

  @override
  String get appleAccountPasswordLabel => '密码';

  @override
  String get appleAccountPasswordPlaceholder => '必填';

  @override
  String get appleAccountSignInButton => '登录';

  @override
  String get appleAccountSigningIn => '正在登录…';

  @override
  String get appleAccountVerifyingTwoFactor => '正在验证双重认证验证码…';

  @override
  String get appleAccountTokenReadinessSection => '保险库令牌就绪状态';

  @override
  String get appleAccountTokenMediaPurchases => '媒体与购买项目';

  @override
  String get appleAccountTokenICloud => 'iCloud';

  @override
  String get appleAccountTokenPassbook => 'Apple Pay (Passbook)';

  @override
  String get appleAccountTokenReady => '就绪';

  @override
  String get appleAccountTokenMissing => '不可用';

  @override
  String get appleAccountSignOutButton => '退出登录';

  @override
  String get appleAccountSignOutDialogTitle => '退出登录 Apple 账户？';

  @override
  String get appleAccountSignOutDialogMessage => '这将清除此设备上保存的 Apple 账户令牌。';

  @override
  String get appleAccountSignOutAlsoRemoveFromWatch =>
      '同时从 Apple Watch 移除已同步的账户';

  @override
  String get appleAccountTwoFactorTitle => '双重认证';

  @override
  String get appleAccountTwoFactorTrustedDeviceMessage =>
      '请输入您受信任 Apple 设备上显示的 6 位验证码。';

  @override
  String appleAccountTwoFactorSmsMessage(String phone) {
    return '请输入通过短信发送至 $phone 的 6 位验证码。';
  }

  @override
  String get appleAccountTwoFactorCodePlaceholder => '6 位验证码';

  @override
  String get appleAccountTwoFactorVerifyButton => '验证';

  @override
  String get appleAccountTwoFactorResendPush => '重新发送至受信任设备';

  @override
  String get appleAccountTwoFactorUseSms => '通过短信发送验证码';

  @override
  String get appleAccountTwoFactorSelectPhoneTitle => '选择受信任电话号码';

  @override
  String get appleAccountTwoFactorInvalidCode => '验证码不正确，请重试。';

  @override
  String get appleAccountTwoFactorCodeMustBeSixDigits => '请输入 6 位数字验证码。';

  @override
  String get appleAccountEnterTwoFactorCode => '输入验证码';

  @override
  String get appleAccountWatchSection => 'Apple Watch 账户';

  @override
  String get appleAccountWatchConnectHint => '请连接 Apple Watch 以查看或同步手表上的账户。';

  @override
  String get appleAccountICloudRow => 'iCloud';

  @override
  String get appleAccountMediaPurchasesRow => '媒体与购买项目';

  @override
  String get appleAccountWatchPresent => '已登录';

  @override
  String get appleAccountWatchNotSignedIn => '未登录';

  @override
  String get appleAccountWatchHardwareSection => '手表硬件就绪状态';

  @override
  String get appleAccountWatchAkDeviceRow => '手表身份';

  @override
  String get appleAccountWatchHardwareAnisetteRow => '硬件 Anisette';

  @override
  String get appleAccountWatchAnisetteOnDemand => '按需获取';

  @override
  String get appleAccountWatchAnisetteUnlockWatch => '请解锁手表';

  @override
  String get appleAccountRefreshWatchAccounts => '刷新手表账户';

  @override
  String get appleAccountSyncMediaButton => '同步媒体与购买项目';

  @override
  String get appleAccountSyncICloudButton => '同步 iCloud';

  @override
  String get appleAccountRemoveFromWatchButton => '从手表移除';

  @override
  String get appleAccountRemoveDialogTitle => '从 Apple Watch 移除账户？';

  @override
  String get appleAccountRemoveMediaAction => '移除媒体与购买项目';

  @override
  String get appleAccountRemoveICloudAction => '移除 iCloud';

  @override
  String get appleAccountRawPasswordDialogTitle => '需要一次性密码验证';

  @override
  String get appleAccountRawPasswordDialogMessage =>
      '保险库中缺少无密码 iCloud 令牌（PLT + idmsdata）。请输入一次 Apple 账户密码以将 iCloud 同步至 Apple Watch，系统不会保存该密码。';

  @override
  String get appleAccountSyncAction => '同步';

  @override
  String appleAccountPromptBanner(String accountType) {
    return 'Apple Watch 请求验证 $accountType。';
  }

  @override
  String get appleAccountPromptRespondButton => '响应';

  @override
  String get appleAccountPromptDialogTitle => '响应手表账户提示';

  @override
  String get appleAccountPromptDialogMessage =>
      '请输入 Apple Watch 请求的一次性凭据。系统不会保存该凭据。';

  @override
  String get appleAccountPromptCredentialPlaceholder => '密码或验证码';

  @override
  String get appleAccountPromptSubmitButton => '发送';

  @override
  String get appleAccountSyncStateSyncing => '正在将 Apple 账户同步至 Apple Watch…';

  @override
  String get appleAccountSyncStateSynced => 'Apple 账户已同步至 Apple Watch。';

  @override
  String appleAccountSyncStateFailed(String reason) {
    return '手表账户同步失败（$reason）。';
  }

  @override
  String appleAccountErrorBanner(String code) {
    return 'Apple 账户错误：$code';
  }

  @override
  String get appleAccountCommandQueued => '请求已发送。';

  @override
  String appleAccountCommandRejected(String code) {
    return '请求被拒绝（$code）。';
  }

  @override
  String get appleAccountCommandUnavailable => 'Apple 账户服务不可用。';

  @override
  String get walletAndApplePayTitle => '钱包与 Apple Pay';

  @override
  String get walletPassesSectionTitle => '钱包凭证 (.pkpass)';

  @override
  String get walletPassesSectionFooter =>
      '刷新将建立手表钱包同步基线，并显示本次会话同步的凭证以及 Apple Watch 上报的更新。';

  @override
  String get walletImportPassButton => '导入 .pkpass';

  @override
  String get walletRefreshButton => '刷新';

  @override
  String get walletConnectToSyncHint => '连接 Apple Watch 以同步 .pkpass 凭证。';

  @override
  String get walletNoPassesSynced => '本次会话尚未同步任何凭证。';

  @override
  String get walletSyncPhaseIdle => '空闲';

  @override
  String get walletSyncPhaseReconciling => '正在核对基线…';

  @override
  String get walletSyncPhasePushing => '正在同步凭证…';

  @override
  String get walletSyncPhaseRemoving => '正在移除凭证…';

  @override
  String get walletSyncPhaseSynced => '已同步';

  @override
  String get walletSyncPhaseError => '同步错误';

  @override
  String get walletBaselineReconciled => '基线已同步';

  @override
  String get walletBaselineNotReconciled => '待核对基线';

  @override
  String walletUploadingPass(String fileName, int percent) {
    return '正在上传 $fileName（$percent%）…';
  }

  @override
  String walletTransferProgress(int percent) {
    return '正在同步至 Apple Watch（$percent%）…';
  }

  @override
  String get walletPassStyleBoardingPass => '登机牌';

  @override
  String get walletPassStyleCoupon => '优惠券';

  @override
  String get walletPassStyleEventTicket => '活动门票';

  @override
  String get walletPassStyleStoreCard => '商店卡';

  @override
  String get walletPassStyleGeneric => '凭证';

  @override
  String get walletBadgeNfc => 'NFC';

  @override
  String get walletBadgeBarcode => '条码';

  @override
  String walletPassExpires(String date) {
    return '有效期至 $date';
  }

  @override
  String get walletPassRemoveButton => '移除';

  @override
  String get walletPassRemoveDialogTitle => '从 Apple Watch 移除凭证？';

  @override
  String walletPassRemoveDialogMessage(String passName) {
    return '确定要从 Apple Watch 的 Apple 钱包中移除“$passName”吗？';
  }

  @override
  String get walletCommandQueued => '钱包请求已发送。';

  @override
  String walletCommandRejected(String code) {
    return '钱包请求被拒绝（$code）。';
  }

  @override
  String get walletCommandUnavailable => '钱包服务不可用。';

  @override
  String get walletRateLimitedBanner => '请稍候几秒后再重新检查就绪状态。';

  @override
  String get walletReadinessSectionTitle => '手表独立 Apple Pay 就绪状态';

  @override
  String get walletReadinessSectionFooter =>
      '支付卡片存储在 Apple Watch 的硬件安全隔区（Secure Element）中，必须在手表上直接添加。';

  @override
  String get walletReadinessAppleAccountRow => 'Apple 账户与钱包授权';

  @override
  String get walletReadinessAppleAccountReady => '就绪（钱包授权）';

  @override
  String get walletReadinessAppleAccountSignedInNoAuth => '已登录 · 缺少钱包令牌';

  @override
  String get walletReadinessAppleAccountNotSignedIn => '未登录';

  @override
  String get walletReadinessPasscodeRow => '手表密码';

  @override
  String get walletReadinessPasscodeSetUnlocked => '已设置 · 已解锁';

  @override
  String get walletReadinessPasscodeSetLocked => '已设置 · 已锁定';

  @override
  String get walletReadinessPasscodeNotSet => '未设置（必需）';

  @override
  String get walletReadinessPasscodeUnknown => '连接手表以检查';

  @override
  String get walletReadinessRelayRow => '手表网络中继';

  @override
  String walletReadinessRelayActive(int flows) {
    return '活跃（$flows 条连接）';
  }

  @override
  String get walletReadinessRelayLegacyS3 => '旧版 S3 链路';

  @override
  String get walletReadinessRelayStandby => '待命';

  @override
  String get walletReadinessRelayOffline => '手表离线';

  @override
  String get walletReadinessApplePayEndpointsRow => 'Apple Pay 与 APNs 端点';

  @override
  String get walletReadinessAppStoreEndpointsRow => 'App Store Bag 与 CDN 端点';

  @override
  String get walletReadinessEndpointsReachable => '可访问';

  @override
  String get walletReadinessEndpointsDegraded => '部分可访问';

  @override
  String get walletReadinessEndpointsUnreachable => '不可访问';

  @override
  String get walletReadinessEndpointsNotChecked => '尚未检查';

  @override
  String get walletReadinessCheckButton => '检查就绪状态';

  @override
  String get walletReadinessViaSocks => '经由 SOCKS5 代理';

  @override
  String get walletAddCardGuideTitle => '如何在 Apple Watch 上添加支付卡';

  @override
  String get walletAddCardGuideSteps =>
      '1. 登录 Apple 账户并将 iCloud 同步至 Apple Watch。\n2. 确认手表已设置密码并处于解锁状态。\n3. 在 Apple Watch 上打开“钱包”，轻点“添加卡片”(+)，输入卡号并直接在手表上完成银行验证。\n\n支付卡将直接写入手表的硬件安全隔区（Secure Element）。';

  @override
  String get appStoreReadinessSectionTitle => '手表 App Store 就绪状态';

  @override
  String get appStoreReadinessSectionFooter =>
      '检查媒体与购买项目账户状态、手表网络中继以及 Apple App Store 端点（bag.itunes.apple.com、is1-ssl.mzstatic.com）。';

  @override
  String get appStoreReadinessAccountRow => '媒体与购买项目账户';

  @override
  String get appStoreReadinessAccountReady => '就绪';

  @override
  String get appStoreReadinessAccountMissing => '需要登录';

  @override
  String get watchReadinessCommandQueued => '已开始检查就绪状态。';

  @override
  String get watchReadinessCommandUnavailable => '就绪状态检查服务不可用。';

  @override
  String watchReadinessCommandRejected(String code) {
    return '就绪状态检查失败（$code）。';
  }

  @override
  String get appleAccountEmailRequired => '请输入您的 Apple 账户电子邮件地址。';

  @override
  String get appleAccountPasswordRequired => '请输入您的 Apple 账户密码。';

  @override
  String get walletPassFileTooLarge => '凭证文件过大（最大 8 MiB）。';

  @override
  String get walletPassFileEmpty => '所选凭证文件为空。';

  @override
  String get walletPassFileInvalid => '所选文件不是有效的 Apple 钱包凭证（.pkpass）。';

  @override
  String get appleErrorWatchNotConnected => 'Apple Watch 未连接。';

  @override
  String get appleErrorSessionMismatch => '手表会话已变更，请重试。';

  @override
  String get appleErrorInvalidAnisetteUrl => '请输入有效的 HTTPS Anisette 服务器地址。';

  @override
  String get appleErrorRateLimited => '请求过于频繁，请稍后再试。';

  @override
  String get appleErrorBusy => '另一项操作正在进行中，请稍候。';

  @override
  String get appleErrorWalletSyncTimeout => '与 Apple Watch 同步钱包超时。';

  @override
  String get appleErrorInvalidCredentials => 'Apple 账户电子邮件地址或密码不正确。';

  @override
  String get appleErrorNetworkFailed => '网络请求失败。请检查网络连接后重试。';

  @override
  String get appStoreReadinessVaultOnly => '已准备好同步到手表';

  @override
  String get appleAccountAuthTypeHsa2 => '双重认证';

  @override
  String get appleAccountAuthTypeHsa1 => '两步验证';

  @override
  String get appleAccountAuthTypeSa => '标准密码';

  @override
  String get appleAccountAuthTypeManaged => '管理式 Apple 账户';

  @override
  String get unlockWatchWithPhoneTitle => '用此手机解锁 Apple Watch';

  @override
  String get unlockWatchWithPhoneSubtitle => '解锁手机时，会自动解锁你佩戴着的 Apple Watch。';

  @override
  String get unlockWatchWithPhoneSetupPrompt =>
      '请在 Apple Watch 上输入密码，以完成“用手机解锁”设置。';

  @override
  String get unlockWatchWithPhoneSetupFailed =>
      '无法设置“用手机解锁”。请确认 Apple Watch 已设置密码并将其放在附近，然后重试。';

  @override
  String get unlockWatchWhenWornTitle => '佩戴时自动解锁';

  @override
  String get unlockWatchWhenWornSubtitle => '在手机已解锁的状态下佩戴 Apple Watch 时自动解锁手表。';

  @override
  String get unlockWatchSecurePhoneRequired =>
      '请先为手机设置屏幕锁定（PIN 码、图案或密码），才能解锁 Apple Watch。';

  @override
  String get unlockPhoneWithWatchTitle => '用 Apple Watch 解锁此手机';

  @override
  String get unlockPhoneWithWatchReset => '重置手表解锁注册';

  @override
  String get unlockPhoneWithWatchResetConfirm =>
      '这将清除此手机上的手表解锁注册。无需取消配对 Apple Watch 即可重新注册。';

  @override
  String get unlockStatusConnectWatch => '请先连接已配对的 Apple Watch。';

  @override
  String get unlockStatusNeedsPrivilege => '解锁此手机需要具有特权的 Bridge 模块。';

  @override
  String get unlockStatusUnsupportedAndroid =>
      '用 Apple Watch 解锁手机需要 Android 14 或更高版本。';

  @override
  String get unlockStatusCredentialCancelled =>
      '手机凭据验证已取消。请验证你的 PIN 码、图案或密码以继续。';

  @override
  String get unlockStatusFailed => '验证失败。请佩戴已解锁的 Apple Watch 靠近手机后重试。';

  @override
  String get unlockStatusActive => '已启用';

  @override
  String get unlockStatusSetupPending => '正在等待在 Apple Watch 上输入密码…';

  @override
  String get unlockStatusPhoneCredentialRequired =>
      '请先使用 PIN 码、图案或密码解锁手机一次，以激活手表解锁。';

  @override
  String get clockAlarmSnoozeNote =>
      '在 Apple Watch 上轻点“稍后提醒”或“停止”会同步到手机上正在响铃的闹钟。Apple Watch 的标准稍后提醒时长为 9 分钟。';

  @override
  String get weatherLocationsTitle => '天气城市';

  @override
  String get weatherLocationsDescription =>
      '这些已保存的城市会推送到 Apple Watch 天气应用。手表会自行从 Apple 获取天气预报。';

  @override
  String get weatherNoCities => '还没有城市。添加城市以建立手表列表。';

  @override
  String get weatherAddCity => '添加城市';

  @override
  String get weatherEditCity => '编辑城市';

  @override
  String get weatherManualEntryHeader => '城市详情';

  @override
  String get weatherCityName => '城市名称';

  @override
  String get weatherCityTimeZone => '时区';

  @override
  String get weatherCityTimeZoneHint => '例如 America/Chicago';

  @override
  String get weatherCityLatitude => '纬度';

  @override
  String get weatherCityLongitude => '经度';

  @override
  String get weatherCityInvalid =>
      '请输入城市名称、-90 到 90 的纬度、-180 到 180 的经度以及有效的 IANA 时区。';

  @override
  String get weatherCityDuplicate => '列表中已存在相同坐标的城市。';

  @override
  String get weatherSaveCity => '保存';

  @override
  String weatherMoveCityUp(String name) {
    return '将 $name 上移';
  }

  @override
  String weatherMoveCityDown(String name) {
    return '将 $name 下移';
  }

  @override
  String weatherDeleteCityAction(String name) {
    return '删除 $name';
  }

  @override
  String get weatherDeleteAction => '删除';

  @override
  String weatherDeleteCityTitle(String name) {
    return '删除 $name？';
  }

  @override
  String get weatherDeleteCityMessage => '下次将城市列表发送到手表时，该城市会从手表移除。';

  @override
  String get weatherSendCities => '发送到 Apple Watch';

  @override
  String get weatherPushQueued => '正在将城市列表发送到 Apple Watch…';

  @override
  String get weatherPushConfirmed => '城市列表已送达 Apple Watch。请查看手表上的天气应用。';

  @override
  String get weatherPushRejected => '城市列表已被拒绝。请检查名称、坐标、重复项和 IANA 时区。';

  @override
  String get weatherPushUnavailable => '请连接 Apple Watch 后重试。';

  @override
  String get weatherPushFailed => '无法将城市列表送达 Apple Watch。';

  @override
  String get weatherSaveFailed => '无法保存城市列表。';

  @override
  String get weatherClearWatchTitle => '清空手表城市列表？';

  @override
  String get weatherClearWatchMessage => '这将发送一个空列表，同步后手表天气应用中将没有已保存的城市。';

  @override
  String get weatherClearWatchAction => '清空手表列表';

  @override
  String get weatherSearchCity => '搜索离线城市目录';

  @override
  String get weatherSearchNoResults => '未找到匹配的城市。';

  @override
  String get weatherCityDataSource =>
      '100% 离线城市搜索，使用内置 GeoNames 数据（CC BY 4.0）。搜索仅在本机执行。';

  @override
  String updateErrorWithDomain(String domain, String code) {
    return '$domain（错误 $code）';
  }

  @override
  String updateErrorCode(String code) {
    return '更新错误 $code';
  }

  @override
  String get updateErrorHintCatalogDownload =>
      'Apple Watch 无法下载 Apple 更新目录。请将 Apple Watch 连接到 Wi-Fi，确认网络畅通后再重新检查。';

  @override
  String get updateErrorHintCompanionVersion =>
      '安装此 watchOS 更新需要更新版本的伴侣兼容性支持。请更新伴侣 Bridge 应用后重试。';

  @override
  String get updateErrorHintMobileAssetNetwork =>
      '更新下载中断或超时。请将 Apple Watch 连接到稳定的 Wi-Fi 网络并保持充电状态，然后重试。';

  @override
  String updateRebootingStatus(String version) {
    return '手表正在重启以完成 watchOS $version 安装 — 请将手表放在充电器上并保持在附近。';
  }

  @override
  String get updateResetCheckpoint => '清除并重新检查更新';

  @override
  String get updateResetCheckpointTitle => '清除待确认的更新状态？';

  @override
  String get updateResetCheckpointConfirm =>
      '仅在 Apple Watch 未开始安装时继续。如果手表屏幕当前正在显示 Apple 标志或安装进度环，请勿点击。';

  @override
  String get updateChecklist =>
      '更新前请确保：将 Apple Watch 放在充电器上且电量至少为 50%，将手表连接至 Wi-Fi 以加快下载速度，并在提示时解锁手表。';
}
