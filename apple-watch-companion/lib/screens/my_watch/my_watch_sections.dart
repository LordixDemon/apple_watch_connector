import 'package:flutter/cupertino.dart';
import 'package:flutter/foundation.dart';
import '../../l10n/strings.dart';
import '../../models/watch_connection_state.dart';
import '../../theme/companion_spacing.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/liquid_glass/liquid_glass_surface.dart';
import '../connection/watch_diagnostics_screen.dart';
import 'about_device_screen.dart';
import 'accessibility_screen.dart';
import 'app_store_screen.dart';
import 'app_view_screen.dart';
import 'apple_account_screen.dart';
import 'clock_sync_screen.dart';
import 'display_brightness_screen.dart';
import 'general_settings_screen.dart';
import 'gestures_screen.dart';
import 'health_activity_screen.dart';
import 'installed_apps_screen.dart';
import 'notifications_screen.dart';
import 'desktop_faces_screen.dart';
import 'orientation_screen.dart';
import 'phone_services_screen.dart';
import 'privacy_sensors_screen.dart';
import 'provisioning_profiles_screen.dart';
import 'software_update_screen.dart';
import 'sounds_haptics_screen.dart';
import 'storage_screen.dart';
import 'watch_app_installer_screen.dart';
import 'watch_connectivity_screen.dart';
import 'wallet_and_apple_pay_screen.dart';
import 'watch_unlock_screen.dart';
import 'weather_locations_screen.dart';

class MyWatchSettingsGroups extends StatelessWidget {
  final WatchConnectionState connection;
  final bool updateBadge;
  final ValueChanged<Widget> onPushScreen;

  const MyWatchSettingsGroups({
    super.key,
    required this.connection,
    required this.updateBadge,
    required this.onPushScreen,
  });

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        // Group 1: Watch interactive surfaces (Notifications, Health, Clock, App View, Installed Apps)
        if (connection.features.notifications ||
            connection.features.watchNotifications ||
            (connection.features.supports('faceSelection') &&
                !connection.features.nativeFaces) ||
            connection.features.health ||
            connection.features.phoneServices ||
            connection.features.appManagement ||
            connection.features.appLayout ||
            connection.features.watchSettings ||
            defaultTargetPlatform == TargetPlatform.android)
          IosListSection(
            margin: const EdgeInsets.fromLTRB(
              CompanionSpacing.pageInset,
              10,
              CompanionSpacing.pageInset,
              8,
            ),
            children: [
              if (connection.features.notifications ||
                  connection.features.watchNotifications)
                IosListTile(
                  icon: CupertinoIcons.bell_fill,
                  iconBackgroundColor: IosColors.systemRed,
                  title: s.notifications,
                  onTap: () => onPushScreen(const NotificationsScreen()),
                ),
              if (connection.features.supports('faceSelection') &&
                  !connection.features.nativeFaces)
                IosListTile(
                  icon: CupertinoIcons.square_grid_2x2_fill,
                  iconBackgroundColor: IosColors.systemOrange,
                  title: s.myFaces,
                  onTap: () => onPushScreen(const DesktopFacesScreen()),
                ),
              if (connection.features.phoneServices)
                IosListTile(
                  icon: CupertinoIcons.phone_fill,
                  iconBackgroundColor: IosColors.systemGreen,
                  title: s.phoneServices,
                  onTap: () => onPushScreen(const PhoneServicesScreen()),
                ),
              if (defaultTargetPlatform == TargetPlatform.android &&
                  (!connection.features.known ||
                      connection.features.watchUnlock))
                IosListTile(
                  icon: CupertinoIcons.lock_fill,
                  iconBackgroundColor: IosColors.systemIndigo,
                  title: s.androidWatchUnlock,
                  onTap: () => onPushScreen(const WatchUnlockScreen()),
                ),
              if (connection.features.health)
                IosListTile(
                  icon: CupertinoIcons.heart_fill,
                  iconBackgroundColor: IosColors.activityRed,
                  title: s.activityHealth,
                  onTap: () => onPushScreen(const HealthActivityScreen()),
                ),
              if (connection.features.watchSettings ||
                  defaultTargetPlatform == TargetPlatform.android)
                IosListTile(
                  icon: CupertinoIcons.clock_fill,
                  iconBackgroundColor: IosColors.systemOrange,
                  title: s.watchClockTitle,
                  onTap: () => onPushScreen(const ClockSyncScreen()),
                ),
              if (connection.features.watchSettings ||
                  defaultTargetPlatform == TargetPlatform.android)
                IosListTile(
                  key: const ValueKey('my_watch_weather_locations_row'),
                  icon: CupertinoIcons.cloud_sun_fill,
                  iconBackgroundColor: IosColors.systemBlue,
                  title: s.weatherLocationsTitle,
                  onTap: () => onPushScreen(const WeatherLocationsScreen()),
                ),
              if (connection.features.watchSettings ||
                  connection.features.appLayout)
                IosListTile(
                  icon: CupertinoIcons.circle_grid_hex_fill,
                  iconBackgroundColor: IosColors.systemBlue,
                  title: s.appViewTitle,
                  onTap: () => onPushScreen(const AppViewScreen()),
                ),
              if (connection.features.appManagement)
                IosListTile(
                  icon: CupertinoIcons.square_stack_3d_up_fill,
                  iconBackgroundColor: IosColors.systemBlue,
                  title: s.installedAppsTitle,
                  trailingText: connection.watchApps.installedCount > 0
                      ? '${connection.watchApps.installedCount}'
                      : null,
                  onTap: () => onPushScreen(const InstalledAppsScreen()),
                ),
            ],
          ),
        // Group 2: System & Watch Preferences (Apple Account, General, Display &
        // Brightness, Sounds & Haptics, Gestures, Accessibility, Privacy &
        // Sensors, Orientation, Updates, Storage)
        if (connection.features.appleAccount ||
            connection.features.watchWallet ||
            connection.features.watchSettings ||
            connection.features.telemetry ||
            connection.features.appStorage ||
            connection.features.appLayout ||
            connection.features.softwareUpdates)
          IosListSection(
            margin: const EdgeInsets.fromLTRB(
              CompanionSpacing.pageInset,
              8,
              CompanionSpacing.pageInset,
              12,
            ),
            children: [
              if (connection.features.appleAccount)
                IosListTile(
                  key: const ValueKey('my_watch_apple_account_row'),
                  icon: CupertinoIcons.person_crop_circle_fill,
                  iconBackgroundColor: IosColors.systemBlue,
                  title: s.appleAccountTitle,
                  trailingText:
                      connection.watchAppleAccount.appleAccountHasPendingPrompt
                      ? null
                      : (connection.watchAppleAccount.appleAccountSignedIn
                            ? s.appleAccountSignedInBadge
                            : null),
                  trailing:
                      connection.watchAppleAccount.appleAccountHasPendingPrompt
                      ? const MyWatchUpdateCountBadge()
                      : null,
                  onTap: () => onPushScreen(const AppleAccountScreen()),
                ),
              if (connection.features.watchWallet)
                IosListTile(
                  key: const ValueKey('my_watch_wallet_row'),
                  icon: CupertinoIcons.creditcard_fill,
                  iconBackgroundColor: IosColors.systemGray4,
                  title: s.walletAndApplePayTitle,
                  trailingText: connection.watchWallet.passCount > 0
                      ? '${connection.watchWallet.passCount}'
                      : null,
                  onTap: () => onPushScreen(const WalletAndApplePayScreen()),
                ),
              if (connection.features.watchSettings ||
                  connection.features.telemetry ||
                  connection.features.appStorage ||
                  connection.features.appLayout ||
                  connection.features.softwareUpdates)
                IosListTile(
                  icon: CupertinoIcons.gear_alt_fill,
                  iconBackgroundColor: IosColors.systemGray,
                  title: s.general,
                  trailing: updateBadge
                      ? const MyWatchUpdateCountBadge()
                      : null,
                  onTap: () => onPushScreen(const GeneralSettingsScreen()),
                ),
              if (connection.features.watchSettings)
                IosListTile(
                  icon: CupertinoIcons.sun_max_fill,
                  iconBackgroundColor: IosColors.systemBlue,
                  title: s.displayBrightnessTitle,
                  onTap: () => onPushScreen(const DisplayBrightnessScreen()),
                ),
              if (connection.features.watchSettings)
                IosListTile(
                  icon: CupertinoIcons.speaker_2_fill,
                  iconBackgroundColor: IosColors.systemPink,
                  title: s.soundsHapticsTitle,
                  onTap: () => onPushScreen(const SoundsHapticsScreen()),
                ),
              if (connection.features.watchSettings)
                IosListTile(
                  icon: CupertinoIcons.hand_raised_fill,
                  iconBackgroundColor: IosColors.systemIndigo,
                  title: s.gesturesTitle,
                  onTap: () => onPushScreen(const GesturesScreen()),
                ),
              if (connection.features.watchSettings)
                IosListTile(
                  icon: CupertinoIcons.person_circle_fill,
                  iconBackgroundColor: IosColors.systemBlue,
                  title: s.accessibilityTitle,
                  onTap: () => onPushScreen(const AccessibilityScreen()),
                ),
              if (connection.features.watchSettings)
                IosListTile(
                  icon: CupertinoIcons.lock_shield_fill,
                  iconBackgroundColor: IosColors.systemBlue,
                  title: s.privacySensorsTitle,
                  onTap: () => onPushScreen(const PrivacySensorsScreen()),
                ),
              if (connection.features.watchSettings)
                IosListTile(
                  icon: CupertinoIcons.arrow_2_circlepath,
                  iconBackgroundColor: IosColors.systemBlue,
                  title: s.watchOrientationTitle,
                  onTap: () => onPushScreen(const OrientationScreen()),
                ),
              if (connection.features.appLayout)
                IosListTile(
                  icon: CupertinoIcons.bag_fill,
                  iconBackgroundColor: IosColors.systemBlue,
                  title: s.appStoreTitle,
                  onTap: () => onPushScreen(const AppStoreScreen()),
                ),
              if (connection.features.softwareUpdates)
                IosListTile(
                  icon: CupertinoIcons.arrow_down_circle_fill,
                  iconBackgroundColor: IosColors.systemIndigo,
                  title: s.softwareUpdate,
                  trailing: updateBadge
                      ? const MyWatchUpdateCountBadge()
                      : null,
                  onTap: () => onPushScreen(const SoftwareUpdateScreen()),
                ),
              if (connection.features.telemetry ||
                  connection.features.appStorage)
                IosListTile(
                  icon: CupertinoIcons.tray_full_fill,
                  iconBackgroundColor: IosColors.systemTeal,
                  title: s.storage,
                  onTap: () => onPushScreen(const StorageScreen()),
                ),
            ],
          ),
      ],
    );
  }
}

class MyWatchSettingsSearchResults extends StatelessWidget {
  final WatchConnectionState connection;
  final String query;
  final VoidCallback onOpenConnection;
  final VoidCallback onOpenFaceLibrary;
  final ValueChanged<Widget> onPushScreen;

  const MyWatchSettingsSearchResults({
    super.key,
    required this.connection,
    required this.query,
    required this.onOpenConnection,
    required this.onOpenFaceLibrary,
    required this.onPushScreen,
  });

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final entries = <({String title, String keywords, IconData icon, Color color, VoidCallback onTap})>[
      (
        title: s.allWatches,
        keywords:
            'watch pair bluetooth wifi connect disconnect unpair '
            'часы пара подключение отключить разорвать '
            '워치 페어링 블루투스 와이파이 연결 해제 '
            '手表 配对 蓝牙 无线局域网 连接 断开 取消配对',
        icon: CupertinoIcons.link,
        color: IosColors.systemOrange,
        onTap: onOpenConnection,
      ),
      (
        title: s.pingWatchTitle,
        keywords:
            'ping find watch ring locate sound найти часы пинг позвонить '
            '워치 찾기 핑 울리기 查找手表 呼叫手表 响铃',
        icon: CupertinoIcons.bell_fill,
        color: IosColors.systemGreen,
        onTap: onOpenConnection,
      ),
      if (connection.features.nativeFaces)
        (
          title: s.myFaces,
          keywords:
              'faces edit reorder delete циферблаты редактировать порядок удалить '
              '워치 페이스 시계 편집 순서 삭제 表盘 编辑 排序 删除',
          icon: CupertinoIcons.square_grid_2x2_fill,
          color: IosColors.systemOrange,
          onTap: onOpenFaceLibrary,
        ),
      if (connection.features.supports('faceSelection') &&
          !connection.features.nativeFaces)
        (
          title: s.myFaces,
          keywords:
              'faces select add switch циферблаты выбрать добавить переключить '
              '워치 페이스 시계 선택 추가 전환 表盘 选择 添加 切换',
          icon: CupertinoIcons.square_grid_2x2_fill,
          color: IosColors.systemOrange,
          onTap: () => onPushScreen(const DesktopFacesScreen()),
        ),
      if (defaultTargetPlatform == TargetPlatform.android &&
          (!connection.features.known || connection.features.watchUnlock))
        (
          title: s.androidWatchUnlock,
          keywords: 'unlock passcode fingerprint разблокировка 解锁 잠금',
          icon: CupertinoIcons.lock_fill,
          color: IosColors.systemIndigo,
          onTap: () => onPushScreen(const WatchUnlockScreen()),
        ),
      if (connection.features.notifications ||
          connection.features.watchNotifications)
        (
          title: s.notifications,
          keywords:
              'notifications mirror alerts sms indicator previews privacy cover to mute '
              'уведомления индикатор превью конфиденциальность прикрытие '
              '알림 표시기 미리보기 개인정보 가려서 소리 끄기 '
              '通知 指示器 预览 隐私 遮盖静音',
          icon: CupertinoIcons.bell_fill,
          color: IosColors.systemRed,
          onTap: () => onPushScreen(const NotificationsScreen()),
        ),
      if (connection.features.phoneServices)
        (
          title: s.phoneServices,
          keywords:
              'phone calls sms messages contacts recents '
              'телефон звонки вызовы смс сообщения контакты недавние '
              '전화 통화 문자 메시지 연락처 최근 통화 '
              '电话 通话 短信 信息 联系人 最近通话',
          icon: CupertinoIcons.phone_fill,
          color: IosColors.systemGreen,
          onTap: () => onPushScreen(const PhoneServicesScreen()),
        ),
      if (connection.features.health)
        (
          title: s.activityHealth,
          keywords:
              'health fitness rings heart sleep ecg workouts '
              'здоровье фитнес кольца пульс сон экг тренировки '
              '건강 피트니스 활동 링 심박수 수면 심전도 운동 '
              '健康 健身 活动圆环 心率 睡眠 心电图 体能训练',
          icon: CupertinoIcons.heart_fill,
          color: IosColors.activityRed,
          onTap: () => onPushScreen(const HealthActivityScreen()),
        ),
      if (connection.features.watchSettings ||
          defaultTargetPlatform == TargetPlatform.android)
        (
          title: s.watchClockTitle,
          keywords:
              '${s.clockSyncTitle} ${s.clockAlarms} ${s.clockTimers} ${s.clockCities} '
              'clock 24 hour speak time chimes bells birds taptic digits terse morse speed '
              'часы перезвон колокольчики птицы тактильное время проговаривание '
              '시계 차임 탭틱 말하기 모스 24시간 时钟 报时 铃声 鸟鸣 触感 莫尔斯',
          icon: CupertinoIcons.clock_fill,
          color: IosColors.systemOrange,
          onTap: () => onPushScreen(const ClockSyncScreen()),
        ),
      if (connection.features.watchSettings ||
          defaultTargetPlatform == TargetPlatform.android)
        (
          title: s.weatherLocationsTitle,
          keywords:
              'weather cities locations forecast timezone coordinates '
              'погода города прогноз локации часовой пояс '
              '날씨 도시 위치 예보 시간대 '
              '天气 城市 位置 预报 时区',
          icon: CupertinoIcons.cloud_sun_fill,
          color: IosColors.systemBlue,
          onTap: () => onPushScreen(const WeatherLocationsScreen()),
        ),
      if (connection.features.watchSettings || connection.features.appLayout)
        (
          title: s.appViewTitle,
          keywords:
              'app view grid list launcher apps icons switcher dock favorites arrangement '
              'вид приложений сетка список переключатель избранное расположение '
              '앱 보기 격자 목록 전환기 즐겨찾기 배치 '
              'App 视图 网格 列表 切换器 个人收藏 排列',
          icon: CupertinoIcons.circle_grid_hex_fill,
          color: IosColors.systemBlue,
          onTap: () => onPushScreen(const AppViewScreen()),
        ),
      if (connection.features.appManagement)
        (
          title: s.installedAppsTitle,
          keywords:
              'installed apps applications uninstall remove reinstall built-in system app '
              'установленные приложения удалить переустановить встроенные программы '
              '설치된 앱 제거 삭제 재설치 기본 앱 '
              '已安装的 App 应用 卸载 移除 重新安装 内置应用',
          icon: CupertinoIcons.square_stack_3d_up_fill,
          color: IosColors.systemBlue,
          onTap: () => onPushScreen(const InstalledAppsScreen()),
        ),
      if (connection.features.appInstaller) ...[
        (
          title: s.watchAppInstallerTitle,
          keywords:
              'install watch app ipa sideload signed watchkit package archive '
              'установить приложение часы пакет ipa установка сайдлоад '
              '워치 앱 설치 ipa 패키지 사이드로드 '
              '安装 手表 应用 ipa 安装包 侧载',
          icon: CupertinoIcons.arrow_down_doc_fill,
          color: IosColors.systemOrange,
          onTap: () => onPushScreen(const WatchAppInstallerScreen()),
        ),
        (
          title: s.watchProfilesTitle,
          keywords:
              'provisioning profiles mobileprovision certificate developer enterprise udid '
              'профили обеспечения сертификат разработчик корпоративный '
              '프로비저닝 프로파일 인증서 개발자 엔터프라이즈 '
              '描述文件 配置文件 证书 开发者 企业',
          icon: CupertinoIcons.doc_checkmark_fill,
          color: IosColors.systemIndigo,
          onTap: () => onPushScreen(const ProvisioningProfilesScreen()),
        ),
      ],
      if (connection.features.watchConnectivity)
        (
          title: s.watchConnectivityTitle,
          keywords:
              'watchconnectivity plugin sdk wcd bridge token socket pipe ipc authorize revoke '
              'плагины подключение токен сокет мост разрешение отзыв '
              '플러그인 연결 토큰 소켓 브리지 승인 철회 '
              '插件 通信 桥接 令牌 套接字 授权 撤销',
          icon: CupertinoIcons.antenna_radiowaves_left_right,
          color: IosColors.systemTeal,
          onTap: () => onPushScreen(const WatchConnectivityScreen()),
        ),
      if (connection.features.appleAccount)
        (
          title: s.appleAccountTitle,
          keywords:
              'apple account apple id icloud media purchases app store sign in two factor 2fa anisette '
              'аккаунт apple учётная запись учетная запись вход айклауд медиа покупки двухфакторная '
              'apple 계정 아이디 아이클라우드 미디어 구입 로그인 이중 인증 '
              'apple 账户 账号 登录 icloud 媒体 购买 双重认证',
          icon: CupertinoIcons.person_crop_circle_fill,
          color: IosColors.systemBlue,
          onTap: () => onPushScreen(const AppleAccountScreen()),
        ),
      if (connection.features.watchWallet)
        (
          title: s.walletAndApplePayTitle,
          keywords:
              'wallet apple pay pkpass pass boarding pass ticket card contactless nfc readiness '
              'кошелек кошелёк карты оплата пропуск посадочный билет apple pay готовность '
              '지갑 애플 페이 패스 카드 탑승권 티켓 결제 준비 '
              '钱包 苹果支付 卡包 凭证 登机牌 门票 卡片 支付 就绪',
          icon: CupertinoIcons.creditcard_fill,
          color: IosColors.systemGray4,
          onTap: () => onPushScreen(const WalletAndApplePayScreen()),
        ),
      if (connection.features.watchSettings ||
          connection.features.telemetry ||
          connection.features.appStorage ||
          connection.features.softwareUpdates) ...[
        (
          title: s.general,
          keywords:
              'general основные settings now playing media weather maps compass '
              'return to clock auto launch nightstand screenshots background app refresh handoff '
              'focus dnd do not disturb workout temperature celsius fahrenheit units metric us uk '
              'restart reboot перезагрузка перезагрузить 재시동 重启 重新启动 '
              'воспроизведение погода карты компас возврат циферблат автозапуск ночной режим '
              'снимки экрана обновление контента не беспокоить единицы цельсий метрическая '
              '일반 시계로 돌아가기 탁상시계 스크린샷 백그라운드 방해금지 단위 섭씨 화씨 '
              '通用 返回表盘 自动启动 床头钟 截屏 后台刷新 接力 专注 勿扰 温度 单位 公制',
          icon: CupertinoIcons.gear_alt_fill,
          color: IosColors.systemGray,
          onTap: () => onPushScreen(const GeneralSettingsScreen()),
        ),
        (
          title: s.about,
          keywords:
              'about model serial mac wifi seid '
              'об устройстве о часах модель серийный номер '
              '정보 모델 일련번호 맥 와이파이 '
              '关于本机 关于手表 型号 序列号',
          icon: CupertinoIcons.info_circle_fill,
          color: IosColors.systemBlue,
          onTap: () => onPushScreen(const AboutDeviceScreen()),
        ),
      ],
      if (connection.features.watchSettings)
        (
          title: s.displayBrightnessTitle,
          keywords:
              'display brightness always on complications text size bold wake wrist raise crown duration '
              'экран дисплей яркость всегда включено размер текста жирный активация поднятие запястья '
              '디스플레이 밝기 항상 표시 상시표시 텍스트 크기 볼드체 깨우기 손목 '
              '显示 亮度 全天候 文字大小 粗体 抬腕 唤醒 时长',
          icon: CupertinoIcons.sun_max_fill,
          color: IosColors.systemBlue,
          onTap: () => onPushScreen(const DisplayBrightnessScreen()),
        ),
      if (connection.features.watchSettings)
        (
          title: s.soundsHapticsTitle,
          keywords:
              'sounds haptics crown haptic prominent cover to mute audio silent volume alerts '
              'звуки тактильные сигналы отклик колёсико колесико чёткий четкий прикрытие бесшумный громкость '
              '사운드 햅틱 크라운 뚜렷한 가려서 소리 끄기 음량 무음 알림 '
              '声音 触感 表冠 显著触感 遮盖静音 静音 音量 提醒',
          icon: CupertinoIcons.speaker_2_fill,
          color: IosColors.systemPink,
          onTap: () => onPushScreen(const SoundsHapticsScreen()),
        ),
      if (connection.features.watchSettings)
        (
          title: s.gesturesTitle,
          keywords:
              'gestures hand double tap playback play pause skip smart stack advance select vision pro wrist flick cover to mute '
              'жесты рукой двойное сжатие касание воспроизведение пауза пропустить смарт-стопка листать выбрать vision pro взмах запястьем прикрытие '
              '제스처 손 더블 탭 재생 일시 정지 건너뛰기 스마트 스택 다음 선택 손목 돌리기 가려서 소리 끄기 '
              '手势 手部 互点两下 播放 暂停 跳过 智能叠放 向下滚动 选择 轻甩手腕 遮盖静音',
          icon: CupertinoIcons.hand_raised_fill,
          color: IosColors.systemIndigo,
          onTap: () => onPushScreen(const GesturesScreen()),
        ),
      if (connection.features.watchSettings)
        (
          title: s.accessibilityTitle,
          keywords:
              'accessibility zoom grayscale transparency contrast on off labels button shapes minimum brightness reduce motion autoplay message effects mono audio balance stereo assistive touch assistivetouch quick actions '
              'универсальный доступ увеличение оттенки серого прозрачность контраст этикетки фигуры кнопок минимальная яркость уменьшение движения автовоспроизведение моно аудио баланс звука assistivetouch быстрые действия '
              '손쉬운 사용 확대 축소 흑백 음영 투명도 대비 켬 끔 레이블 버튼 모양 최소 밝기 동작 줄이기 메시지 효과 자동 재생 모노 오디오 밸런스 assistivetouch 빠른 동작 '
              '辅助功能 缩放 灰度 降低透明度 增强对比度 开关标签 按钮形状 最低亮度 减弱动态效果 自动播放信息效果 单声道 音频平衡 辅助触控 快速操作',
          icon: CupertinoIcons.person_circle_fill,
          color: IosColors.systemBlue,
          onTap: () => onPushScreen(const AccessibilityScreen()),
        ),
      if (connection.features.watchSettings)
        (
          title: s.privacySensorsTitle,
          keywords:
              'privacy sensors heart rate bpm high low threshold irregular rhythm cardio fitness tracking respiratory rate time in daylight blood oxygen spo2 sleep focus theater mode complications locked '
              'конфиденциальность датчики пульс сердце уд/мин порог высокий низкий нерегулярный ритм кардиовыносливость отслеживание фитнеса частота дыхания дневной свет кислород в крови spo2 режим сна театра расширения блокировка '
              '개인정보 보호 센서 심박수 bpm 고심박수 저심박수 임계값 불규칙한 박동 심폐 피트니스 추적 호흡수 일광 시간 혈중 산소 spo2 수면 극장 컴플리케이션 잠금 '
              '隐私 传感器 心率 高心率 低心率 阈值 次/分 心律不齐 有氧适能 体能跟踪 呼吸频率 日光下时间 血氧 spo2 睡眠 影院 复杂功能 锁定',
          icon: CupertinoIcons.lock_shield_fill,
          color: IosColors.systemBlue,
          onTap: () => onPushScreen(const PrivacySensorsScreen()),
        ),
      if (connection.features.watchSettings)
        (
          title: s.watchOrientationTitle,
          keywords:
              'orientation wrist crown left right положение запястье рука колесико '
              '방향 손목 크라운 왼쪽 오른쪽 方向 手腕 表冠 左 右',
          icon: CupertinoIcons.arrow_2_circlepath,
          color: IosColors.systemBlue,
          onTap: () => onPushScreen(const OrientationScreen()),
        ),
      if (connection.features.appLayout)
        (
          title: s.appStoreTitle,
          keywords:
              'app store automatic downloads updates readiness account relay endpoints '
              'автоматические загрузки обновления приложения готовность аккаунт ретранслятор '
              '앱 스토어 자동 다운로드 업데이트 준비 계정 릴레이 '
              '应用商店 自动下载 自动更新 就绪 账户 中继',
          icon: CupertinoIcons.bag_fill,
          color: IosColors.systemBlue,
          onTap: () => onPushScreen(const AppStoreScreen()),
        ),
      if (connection.features.softwareUpdates)
        (
          title: s.softwareUpdate,
          keywords:
              'software update watchos ota обновление по прошивка '
              '소프트웨어 업데이트 워치os 软件更新 系统更新',
          icon: CupertinoIcons.arrow_down_circle_fill,
          color: IosColors.systemIndigo,
          onTap: () => onPushScreen(const SoftwareUpdateScreen()),
        ),
      if (connection.features.telemetry || connection.features.appStorage)
        (
          title: s.storage,
          keywords:
              'storage capacity memory songs photos apps cache purge '
              'хранилище память кэш приложения 저장 공간 캐시 储存空间 缓存',
          icon: CupertinoIcons.tray_full_fill,
          color: IosColors.systemTeal,
          onTap: () => onPushScreen(const StorageScreen()),
        ),
      (
        title: s.watchDiagnostics,
        keywords:
            'diagnostics logs bridge hal диагностика журнал логи мост '
            '진단 로그 브리지 诊断 日志 桥接',
        icon: CupertinoIcons.waveform_path_ecg,
        color: IosColors.systemGreen,
        onTap: () => onPushScreen(const WatchDiagnosticsScreen()),
      ),
    ];

    final normalizedQuery = query.trim().toLowerCase();
    final matches = entries
        .where(
          (e) =>
              e.title.toLowerCase().contains(normalizedQuery) ||
              e.keywords.toLowerCase().contains(normalizedQuery),
        )
        .toList(growable: false);

    if (matches.isEmpty) {
      return Padding(
        padding: const EdgeInsets.symmetric(horizontal: 24, vertical: 36),
        child: Center(
          child: Text(
            s.searchSettingsNoMatches,
            style: const TextStyle(
              color: IosColors.secondaryLabel,
              fontSize: 16,
            ),
          ),
        ),
      );
    }

    return IosListSection(
      margin: const EdgeInsets.fromLTRB(
        CompanionSpacing.pageInset,
        8,
        CompanionSpacing.pageInset,
        12,
      ),
      children: [
        for (final match in matches)
          IosListTile(
            icon: match.icon,
            iconBackgroundColor: match.color,
            title: match.title,
            onTap: match.onTap,
          ),
      ],
    );
  }
}

class MyWatchSettingsSearchPill extends StatelessWidget {
  final TextEditingController controller;
  final String placeholder;
  final ValueChanged<String> onChanged;

  const MyWatchSettingsSearchPill({
    super.key,
    required this.controller,
    required this.placeholder,
    required this.onChanged,
  });

  @override
  Widget build(BuildContext context) {
    return SizedBox(
      height: 44,
      child: CupertinoSearchTextField(
        controller: controller,
        onChanged: onChanged,
        placeholder: placeholder,
        placeholderStyle: const TextStyle(
          color: IosColors.secondaryLabel,
          fontSize: 16,
          letterSpacing: -0.32,
        ),
        style: const TextStyle(
          color: IosColors.label,
          fontSize: 16,
          letterSpacing: -0.32,
        ),
        backgroundColor: IosColors.searchFieldBackground,
        borderRadius: BorderRadius.circular(22),
        prefixInsets: const EdgeInsetsDirectional.fromSTEB(14, 0, 6, 0),
        suffixInsets: const EdgeInsetsDirectional.fromSTEB(0, 0, 12, 0),
        itemColor: IosColors.secondaryLabel,
        itemSize: 18,
      ),
    );
  }
}

class MyWatchHeaderBatteryBadge extends StatelessWidget {
  final int level;
  final bool charging;
  final VoidCallback onTap;

  const MyWatchHeaderBatteryBadge({
    super.key,
    required this.level,
    required this.charging,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    final tint = charging
        ? IosColors.systemGreen
        : level <= 20
        ? IosColors.systemRed
        : IosColors.systemGreen;
    return LiquidGlassPillButton(
      label: '$level%',
      leadingIcon: charging
          ? CupertinoIcons.bolt_fill
          : CupertinoIcons.battery_75_percent,
      textColor: tint,
      padding: const EdgeInsets.symmetric(horizontal: 11),
      onPressed: onTap,
    );
  }
}

class MyWatchUpdateCountBadge extends StatelessWidget {
  const MyWatchUpdateCountBadge({super.key});

  @override
  Widget build(BuildContext context) {
    return Row(
      mainAxisSize: MainAxisSize.min,
      children: [
        Container(
          width: 22,
          height: 22,
          alignment: Alignment.center,
          decoration: const BoxDecoration(
            color: IosColors.systemRed,
            shape: BoxShape.circle,
          ),
          child: const Text(
            '1',
            style: TextStyle(
              color: CupertinoColors.white,
              fontSize: 12,
              fontWeight: FontWeight.w700,
            ),
          ),
        ),
        const SizedBox(width: 6),
        const Icon(
          CupertinoIcons.chevron_forward,
          color: IosColors.systemGray2,
          size: 14,
        ),
      ],
    );
  }
}
