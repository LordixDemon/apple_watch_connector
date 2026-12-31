<p align="center">
  <img src="docs/assets/watch-companion-header.svg" alt="Apple Watch Companion — телефон и компьютер: Android, Linux, Windows и macOS" width="100%">
</p>

<h1 align="center">Apple Watch Companion</h1>

<p align="center">
  <strong>Android · Linux · Windows · macOS</strong><br>
  Подключение Apple Watch без iPhone через нативные протоколы Bluetooth / IDS и единый Flutter Companion.<br>
  BLE · uIKE · IPsec · IDS · Циферблаты · Приложения · Apple Account · Wallet · Flutter · Java · Rust
</p>

<p align="center">
  <a href="README.md"><img src="docs/assets/language-en.svg" alt="English" width="136" height="42"></a>
  &nbsp;
  <a href="README.ru.md"><img src="docs/assets/language-ru.svg" alt="Русский" width="136" height="42"></a>
  &nbsp;
  <a href="README.ko.md"><img src="docs/assets/language-ko.svg" alt="한국어" width="136" height="42"></a>
  &nbsp;
  <a href="https://www.youtube.com/watch?v=5zvBRTuSM30"><img src="docs/assets/video.svg" alt="Видео подключения к Android" width="224" height="42"></a>
  &nbsp;
  <a href="docs/DONATIONS.md"><img src="docs/assets/support.svg" alt="Поддержать разработчика" width="224" height="42"></a>
</p>

<p align="center">
  <a href="#что-нового">Что нового</a> ·
  <a href="#статус-и-дорожная-карта">Статус и чеклист</a> ·
  <a href="#проверенное-оборудование-и-ос">Проверенные устройства</a> ·
  <a href="#быстрый-старт">Быстрый старт</a> ·
  <a href="#документация">Документация</a>
</p>

---

> [!IMPORTANT]
> ### Огромное обновление в `main` — Apple Account, Wallet `.pkpass`, полная инфраструктура приложений и iOS 26 Companion!
>
> **Apple Watch Companion** больше не просто экспериментальный протокольный мост — **в `main` теперь доступно полноценное, готовое к ежедневному использованию приложение-компаньон** вместе с нативным стеком для **Android, Linux и Windows** (и BLE-сборкой для **macOS**):
>
> - **НОВОЕ в `main` — Apple Account, Wallet `.pkpass` и готовность автономного Apple Pay / App Store (Фазы A1–A5):** Вход в Apple Account прямо на Android и Desktop (`GSA SRP-6a + HSA2 2FA` Trusted Device/SMS, зашифрованное хранилище Keystore/Desktop) через **собственный аппаратный Anisette часов Apple Silicon** (`com.apple.private.alloy.anisette` + опциональный Companion Anisette URL), доставка `iTunesStore` и `AppleAccount` по `com.apple.private.alloy.accountssync`, синхронизация `.pkpass` прямо в Wallet часов (`NPKPassSyncService`, до 8 MiB) и чек-лист готовности автономного Apple Pay / App Store на часах (Passcode, Shoes Internet Relay, доступность сервисов Apple).
> - **НОВОЕ в `main` — Полная инфраструктура приложений часов (Фазы M1–M6):** Каталог установленных приложений (`AppSyncConduit` V1 и V2), удаление пользовательских и переустановка системных приложений Apple, разбивка хранилища часов и безопасная очистка кэша, настройки App Store, per-app настройки и раскладка Home Screen (Сетка/Список), установщик подписанных WatchKit `.ipa` и профилей `.mobileprovision`, а также мост `WatchConnectivity` (`wcd`).
> - **Редизайн iOS 26 Liquid Glass и Watch Face Studio:** Интерфейс уровня Watch.app во всех вкладках (4 языка: `en`, `ru`, `zh`, `ko`), каталог нативных циферблатов **watchOS 26.2** с локальным кэшем *Моих циферблатов*, графикой усложнений, пулом изолятов, **Watch Face Studio** (фото/видео циферблаты) и **управление циферблатами на Windows Desktop**.
> - **Вкладка «Здоровье» и Live Heart Rate:** Пульс (с пробуждением PPG-датчика часов), активность, сон, витальные показатели, ЭКГ, обёрнутый ключ Keystore, экспорт в Android Health Connect и **Health Sync на Legacy Strategy 3 (`watchOS 6–11`)** (подтверждено на Series 6 / watchOS 11).
> - **Полный рабочий стек подключения:** Камерное и 6-значное PIN-сопряжение, активация Albert, шифрованное переподключение (watchOS 6–11 Strategy 3 и watchOS 9–27 Strategy 4), уведомления, Wi-Fi (включая WPA3/скрытые), Поиск часов/телефона, перезагрузка/sysdiagnose, будильники без root, Shoes Internet Relay (с опциональным SOCKS5-прокси по хостам), режим без root USB-OTG, rootless Shared HCI на Pixel ([pixel-carplay-watch-bt](https://github.com/LordixDemon/pixel-carplay-watch-bt)) и Windows WinUSB (**RTL8821C**, **RTL8852B**, **RTL8852CE**).
> - **3,479 автотестов пройдены в `main`** (`2,470` Java Bridge · `30` Android Kotlin · `186` Desktop Rust · `784` Flutter · `9` Linux Desktop Protocol) · **Последний готовый релиз ([v1.0.88-bridge-0.2.431](https://github.com/LordixDemon/apple_watch_connector/releases/tag/v1.0.88-bridge-0.2.431)):** [Скачать Companion 1.0.88 APK](https://github.com/LordixDemon/apple_watch_connector/releases/download/v1.0.88-bridge-0.2.431/apple-watch-companion-1.0.88.apk) · [Bridge 0.2.431 Magisk ZIP](https://github.com/LordixDemon/apple_watch_connector/releases/download/v1.0.88-bridge-0.2.431/apple-watch-bridge-magisk-0.2.431.zip) · [Bridge 0.2.431 APK (без root / Pixel)](https://github.com/LordixDemon/apple_watch_connector/releases/download/v1.0.88-bridge-0.2.431/apple-watch-bridge-0.2.431.apk) *(для Watch Apps M1–M6, Apple Account/Wallet A1–A5 и фиксов watchOS 6–11 S3 собирайте из `main`)*.

**Apple Watch Companion** воспроизводит нативный стек сопряжения, активации, шифрованного переподключения, синхронизации настроек, мониторинга здоровья и управления циферблатами Apple Watch на **Android, Linux и Windows** (на **macOS** доступна диагностическая сборка BLE-поиска).

- **Android (Готовый релиз — Companion + Bridge с общей подписью):** [Скачать Companion 1.0.88 APK](https://github.com/LordixDemon/apple_watch_connector/releases/download/v1.0.88-bridge-0.2.431/apple-watch-companion-1.0.88.apk) · [Bridge 0.2.431 Magisk ZIP (Root)](https://github.com/LordixDemon/apple_watch_connector/releases/download/v1.0.88-bridge-0.2.431/apple-watch-bridge-magisk-0.2.431.zip) · [Bridge 0.2.431 APK (без root USB-OTG / Pixel)](https://github.com/LordixDemon/apple_watch_connector/releases/download/v1.0.88-bridge-0.2.431/apple-watch-bridge-0.2.431.apk) · [Инструкция по установке](docs/GETTING_STARTED.md#android-installation-and-first-run)
- **Android (Без root / встроенный Bluetooth через USB-OTG):** [Руководство по USB-OTG Bluetooth-адаптеру](docs/NO_ROOT_USB.md) *(используйте этот режим, если нет root или нужны наушники/автомагнитола на встроенном Bluetooth; см. [эксклюзивность встроенного HCI](docs/ANDROID_HCI_EXCLUSIVITY_PIXEL10PRO.md))*
- **Android (Google Pixel — без root на встроенном Bluetooth + Wireless CarPlay):** [pixel-carplay-watch-bt](https://github.com/LordixDemon/pixel-carplay-watch-bt) *(патчсет AOSP / GrapheneOS 17 QPR2 с `HciBackendMux` + iAP2 RFCOMM SCN 19 для Pixel 6a `bluejay` и Pixel 9a `tegu` — позволяет без root и без USB-адаптера одновременно использовать Apple Watch Companion, беспроводной CarPlay и все штатные профили Bluetooth на одном встроенном контроллере)*
- **Linux / Windows / macOS:** [Установка и сборка с чистой машины](docs/GETTING_STARTED.md#start-from-a-clean-machine)

> **Статус релиза:** Активный релиз-кандидат с проверкой на реальном железе. Версии в исходниках: Bridge **0.2.431 (code 631)** · Companion **1.0.88+89** · Rust workspace **0.1.1**. См. [матрицу поддержки платформ и версий](docs/BUILD_AND_RELEASE.md#candidate-versions-and-support) и [CHANGELOG.md](CHANGELOG.md).

---

## Что нового

Последние ключевые обновления (ноябрь–декабрь 2026):

- **Apple Account, Apple Wallet `.pkpass` и готовность автономного Apple Pay / App Store (Фазы A1–A5):** Сквозной стек Apple Account на Android, Linux, Windows и Flutter — чтение `AKDevice` + `NSSAccountsInfo` и получение свежего аппаратного `AKAnisetteData` напрямую с Apple Silicon часов по `com.apple.private.alloy.anisette` (с опциональным Companion Anisette URL), вход по RFC 5054 GSA SRP-6a + HSA2 2FA (Trusted Device и SMS) с зашифрованным Keystore AES-GCM / Desktop хранилищем, доставка `iTunesStore` и `AppleAccount` на часы по `com.apple.private.alloy.accountssync`, синхронизация `.pkpass` в Wallet часов по `com.apple.private.alloy.passbook.general` (`NPKPassSyncService`, сегментация по 1 MiB до 8 MiB) и диагностика готовности автономного Apple Pay и App Store (Passcode Type `109` + `continuity.auth`, телеметрия Shoes Internet Relay, проверка доступности хостов Apple).
- **Полная инфраструктура приложений часов (Фазы M1–M6):** Полный жизненный цикл приложений часов через `AppSyncConduit` (V1 и V2), `NSSUsage`, `PairedSync`, `AppConduit` и `WatchConnectivity` (`wcd`) — каталог установленных приложений, удаление пользовательских и переустановка системных приложений Apple, разбивка хранилища и безопасная очистка кэша, настройки App Store, per-app настройки и раскладка Home Screen (Сетка/Список), установщик подписанных WatchKit `.ipa` и профилей `.mobileprovision`, обмен сообщениями и файлами `WatchConnectivity`.
- **Укрепление Legacy Strategy 3 (`watchOS 6–11`) и Health Sync:** Расширена поддержка Legacy S3 на `watchOS 6–11` (включая `watchOS 7.6.2` Terminus v13 + `ChaCha20-Poly1305-IIV`, 73-байтный Ed25519 AUTH, фиксы IKE AEAD/Class-A/LinkDirector/DELETE/IPv6 и защиту от перехвата обнаружения S4→S3); исправлены **Health Sync и замер пульса на Legacy S3** (проверено на Series 6 / watchOS 11 через обучение и сохранение аутентифицированного command-12 IDS UUID часов).
- **Циферблаты на Windows Desktop, RTL8852CE и кроссплатформенные действия:** Добавлено управление нативными циферблатами и усложнениями в Windows Companion; добавлена поддержка WinUSB OEM-прошивки для **Realtek RTL8852CE (`0bda:5852`)** наряду с **RTL8821C (`0bda:b00e`)** и **RTL8852B (`0bda:4853`)**; добавлены кроссплатформенные принятие условий OTA, Поиск часов, перезагрузка/sysdiagnose часов, будильники без root, UI для Wi-Fi WPA3/скрытых сетей, обёрнутый ключ Health Keystore и опциональный SOCKS5-прокси по хостам для Shoes Internet Relay (`-Dwatch.relay.socksProxy` / `-Dwatch.relay.proxyHosts`).
- **Надёжность соединений и новые проверенные устройства:** Добавлены ограниченные повторы `IdsDeviceInfoExchange` и логирование причин разрыва HCI (vivo X80 / watchOS 27), автоматический откат на 1M PHY / 27B DLE при `LE PHY UPDATE COMPLETE status=0x3E` (Intel AX210 + Ultra 1); подтверждены **Series 11 46mm (`Watch7,18`, `23U67`)** на OPPO Find X8 Ultra (Android 17 KernelSU) и **SE 2nd Gen (`MXFR3LL/A`)** на Samsung Galaxy S24 Ultra (USB-OTG RTL8761B без root).
- **Крупное обновление Companion (iOS 26 Liquid Glass, Watch Face Studio и Live Health):** Интерфейс Liquid Glass на 4 языках (`en`, `ru`, `zh`, `ko`), локальный кэш *Моих циферблатов*, sharded-превью watchOS 26.2 + графика усложнений (`NativePreviewWorkerPool`), **Watch Face Studio**, **Bento-дашборд Здоровья** с 3-секундным Live Heart Rate и пробуждением PPG-датчика, а также **3,479 автотестов** во всех 6 тулчейнах.
- **Лицензия:** Добавлена лицензия **PolyForm Noncommercial License 1.0.0** ([LICENSE](LICENSE)) — свободно для личного, учебного, исследовательского и некоммерческого использования.

---

## Статус и дорожная карта

### Транспорт, сопряжение и платформы

- [x] **Современный протокол Strategy 4 (watchOS 9–27):** BLE/FE25 → BT_CL → uIKE → SMP → IPsec/ESP → NetworkRelay → NWSC → IDS
- [x] **Первичное сопряжение и активация:** 6-значный PIN (Android, Linux, Windows), оптическое сопряжение камерой (Android), активация Albert и `confirmSetup`
- [x] **Шифрованное рабочее переподключение:** Переподключение сохранённой пары, включая `BT_CL POST_CAP_RETRANSMIT` для watchOS 27
- [x] **Android Root Bridge:** Модуль Magisk и KernelSU, AIDL + HIDL Bluetooth HAL, fallback BT 5 Extended LE
- [x] **Android без root (USB-OTG):** Внешний USB Bluetooth-адаптер — встроенный Bluetooth телефона остаётся свободным
- [x] **Google Pixel без root (Shared HCI Mux + Wireless CarPlay):** Патчсет AOSP / GrapheneOS 17 QPR2 ([pixel-carplay-watch-bt](https://github.com/LordixDemon/pixel-carplay-watch-bt)) для одновременной работы Apple Watch, беспроводного CarPlay (iAP2) и всех штатных профилей Bluetooth на встроенном контроллере
- [x] **Linux (десктоп и headless-демон):** Нативный HCI USER брокер, запоминание выбранного адаптера и автономный CLI-демон `watch-linux-daemon`
- [x] **Windows (WinUSB):** Стандартные USB Bluetooth-контроллеры (`Class_E0/01/01`), авто-восстановление OEM RAM-прошивки для Realtek RTL8821C (`0bda:b00e`), RTL8852B (`0bda:4853`) и RTL8852CE (`0bda:5852`), UAC-аренда контроллера и хранилище ключей DPAPI
- [x] **Legacy Strategy 3 (watchOS 6–11):** Сопряжение, активация, шифрованное переподключение (`watchOS 7.6.2` Terminus v13 до `watchOS 11`), принятие условий/загрузка OTA и **Health Sync + замер пульса** подтверждены на `Watch5,11` (watchOS 10.3.1) и Series 6 (watchOS 11)
- [ ] **Экспериментальные Legacy Strategy 1 и 2 (watchOS 1–5):** Завершение активации и настройки по `IDSBTLink` *(в работе — на `Watch3,4` / watchOS 5.3 под Windows 10 WinUSB уже пройдены `ActivationSucceeded` и `PrepareInitialSyncResponse`, фикс PairedSync Class-D залит в `main`)*
- [ ] **Полноценное сопряжение и IDS на macOS:** *(сейчас только поиск BLE и инспекция подключения; штатный CoreBluetooth не даёт низкоуровневый доступ к HCI/L2CAP)*
- [ ] **Стоковый Android без root через встроенный Bluetooth:** *(ограничено API стокового Android и эксклюзивностью HCI без root, USB-OTG или сборки AOSP/GrapheneOS с патчсетом [pixel-carplay-watch-bt](https://github.com/LordixDemon/pixel-carplay-watch-bt))*

### Функции и сервисы часов

- [x] **Apple Account и вход на часах (Android, Linux и Windows — новое в `main`):** Watch `AKDevice` + `NSSAccountsInfo`, аппаратный Anisette часов Apple Silicon (`com.apple.private.alloy.anisette` + опциональный Companion Anisette URL), GSA SRP-6a + HSA2 2FA (Trusted Device и SMS), зашифрованное хранилище Keystore/Desktop и доставка по `com.apple.private.alloy.accountssync` (`iTunesStore` + `AppleAccount`) *(приветствуются тесты на реальных устройствах)*
- [x] **Apple Wallet `.pkpass` и готовность автономного Apple Pay / App Store (Android, Linux и Windows — новое в `main`):** Синхронизация `.pkpass` в Wallet часов (`NPKPassSyncService`, до 8 MiB с сегментацией), проверка Passcode (`passbook.provisioning` Type `109` + `continuity.auth`), телеметрия Internet Relay и проверка доступности хостов Apple Pay / APNs / App Store
- [x] **Инфраструктура приложений часов (Android, Linux и Windows — новое в `main`):** Каталог установленных приложений (`AppSyncConduit` V1 и V2), удаление пользовательских и переустановка системных приложений Apple, разбивка хранилища часов и безопасная очистка кэша, настройки App Store, per-app настройки и раскладка Home Screen (Сетка/Список), установщик подписанных WatchKit `.ipa` и профилей `.mobileprovision`, мост `WatchConnectivity` (`wcd`)
- [x] **Телеметрия, настройки и быстрые действия:** Батарея, «Об устройстве», запястье/колёсико/24ч, синхронизация городов погоды (stateful Coherence CRDT v5 + 100% офлайн-каталог GeoNames на Android, Linux и Windows), перезагрузка часов, инвентаризация/сбор sysdiagnose, будильники без root и Поиск часов / Поиск телефона
- [x] **Нативные циферблаты и Watch Face Studio (Android и Windows Desktop):** Полное чтение коллекции с локальным кэшем *Моих циферблатов*, оригинальная рамка корпуса, дельта-изменения, импорт/экспорт `.watchface`, графика усложнений и sharded-превью watchOS 26.2, циферблат «Фото», **Watch Face Studio** (фото/видео) и управление циферблатами на Windows Desktop
- [x] **Кастомизация циферблатов (Android):** Управление палитрами («Добавить цвета»), выбор усложнений и редактор монограмм
- [x] **Передача Wi-Fi (Android Root):** Передача учётных данных WPA2-PSK/CCMP и WPA3/скрытых сетей с телефона на часы
- [x] **Уведомления:** Зеркалирование уведомлений на Android и ретрансляция уведомлений Linux через D-Bus / KDE Connect
- [x] **Companion Internet Relay (Shoes-прокси):** Пользовательский TCP-прокси доступа часов в интернет поверх IPv6/ESP на Android, Linux и Windows (без TUN ОС) с опциональным SOCKS5-прокси по хостам (`-Dwatch.relay.socksProxy` / `-Dwatch.relay.proxyHosts`)
- [x] **Обновления watchOS (OTA):** Проверка, загрузка/подготовка, кроссплатформенное принятие лицензии и управление установкой *(физическая приёмка установки в ожидании)*
- [x] **Здоровье, сон, пульс в реальном времени и экспорт (Android, Linux и Windows):** Полный набор проверенных метрик и категорий NanoSync на подтверждённых поколениях watchOS (`5.3`, `10.x`, `11.x`, `26.x`, включая Legacy S3, SE 3 и Series 11), исторический backfill по якорям, 3-секундный Live Heart Rate и пробуждение PPG-датчика, обёрнутые ключи Keystore, 7-дневные тренды сна/витальных/активности, 24 права записи Android Health Connect (API 34/36), CSV и Apple Health `export.xml`
- [x] **Виджет колец активности на рабочем столе Android:** Масштабируемый виджет 4×2 с кольцами подвижности, упражнений и разминки из дашборда Здоровья, push-обновлениями, однократным фоновым чтением Bridge (`GET_STATE`), состояниями паузы/устаревания/пустых данных, локализацией и переходом на вкладку «Здоровье» по нажатию
- [ ] **Оставшийся паритет HealthKit:** Подтверждение версий протокола для watchOS `6–9` и `27`, двусторонняя запись на часы (профиль/цели/расписание сна) и непроверенные opaque-контейнеры (`Correlation`, `HeartbeatSeries`, `StateOfMind`, `MedicationDoseEvent`)
- [ ] **Оставшийся паритет десктопного UI:** Передача Wi-Fi и ретрансляция уведомлений Windows через десктопный FFI
- [ ] **Звонки, SMS и аудио:** Маршрутизация вызовов и передача Bluetooth-аудио
- [ ] **Постоянное хранилище StateReplicator QUIC:** Полная файловая синхронизация StateReplicator на watchOS 26+ *(реализованы обнаружение и QUIC-зонд)*
- [ ] **Полная медиа-синхронизация AirTraffic:** Передача музыки и подкастов *(реализован opt-in `AirTrafficSessionController`, Class-D handoff и замеры на Watch6,1)*

### Инженерия, сборка и распространение

- [x] **Локализация Flutter Companion:** Английский (`en`), русский (`ru`), китайский (`zh`) и корейский (`ko`)
- [x] **Модульный рантайм и аудит релизов:** Общий Java-модуль `protocol-runtime`, строгие lock-файлы Gradle и воспроизводимый аудит Linux-пакетов
- [x] **Единая подпись релизных Android APK и сборщик Magisk ZIP**
- [ ] **Открытый конвейер сборки оптической камеры:** Сборка Android-приложения с камерным сопряжением без внешних файлов прошивки `VisualPairing` *(PIN-only сборки уже автоматически пропускают оптические ассеты)*
- [ ] **Подписанные публичные сборки:** Автоматические готовые релизы для Android (Bridge + Companion), Linux и Windows

---

## Проверенное оборудование и ОС

| Apple Watch | watchOS | Хост / Контроллер | Что проверено физически |
| --- | --- | --- | --- |
| **Watch8,2** | `27.2.0` | Windows 11 · Realtek RTL8852B (`0bda:4853`) | PIN-сопряжение, активация, `confirmSetup`, шифрованное переподключение (`POST_CAP_RETRANSMIT` 81 мс, сессия 436 с+ — прогон сообщества) |
| **Watch8,2** | `27.0.1` (`24R365`) | Android 13 · OnePlus 6T | Рабочее переподключение (`POST_CAP_RETRANSMIT` 82 мс), `OPERATIONAL IDS READY`, `APP_RESPONSE_RECEIVED` (прогон сообщества) |
| **Watch7,18** (Series 11 46мм) | `23U67` | Android 17 (OPPO Find X8 Ultra, KernelSU) | Первичное сопряжение и активация (отчёт сообщества) |
| **Watch7,5** (Ultra 2) | `26.2` (`23S303`) | Android (OnePlus 13 `CPH2653`) · Linux Mint 22.3 (Intel AX211) · Windows 10 (Realtek `0bda:b00e`) | Камерное и PIN-сопряжение, активация, переподключение, циферблаты, Wi-Fi, батарея, настройки, уведомления, Поиск телефона |
| **Watch6,18** (Ultra 1) | `26.2` | Linux · Intel AX210 | Сопряжение и рабочая синхронизация (по итогам прогона добавлен авто-fallback на 1M PHY/DLE при `0x3E`) |
| **Watch7,13** (SE 3) | `26.3` (`23S620`) | Android | Проверка стека протоколов, синхронизация циферблатов и геометрия слотов, вывод фаз сна |
| **Watch6,x** (SE 2-го пок., `MXFR3LL/A`) | — | Android (Samsung Galaxy S24 Ultra, USB-OTG без root, Realtek RTL8761B) | Сопряжение и работа без root по USB-OTG (отчёт сообщества) |
| **Watch6,1** (Series 6) | `26.6.1` (`23U95`) / `11.x` | Linux (Intel AX211) · Android 13 (Redmi K20 Pro, Legacy S3) | Сопряжение, переподключение, замеры AirTraffic media-sync, Legacy S3 watchOS 11 и фикс Health Sync |
| **Watch5,11** (SE 1-го пок.) | `10.3.1` (`21S651`) | Linux | Legacy Strategy 3: сопряжение, активация, переподключение и принятие условий/загрузка OTA |
| **Watch3,3 / Watch3,4** (Series 3) | `6.1` / `5.3` (`16U569`) | Linux · Windows 10 (WinUSB) | *В работе:* Экспериментальная Legacy Strategy 2 (`IDSBTLink` → Albert HTTP 200, **`ActivationSucceeded`** и `PrepareInitialSyncResponse` подтверждены на `Watch3,4` / watchOS 5.3) |

---

## Быстрый старт

Выберите платформу и перейдите к пошаговой инструкции в **[docs/GETTING_STARTED.md](docs/GETTING_STARTED.md)** *(техническая документация в `docs/` ведётся на английском как единый источник правды)*:

| Платформа | Раздел | Основной путь |
| --- | --- | --- |
| **Android (Root)** | [Установка на Android](docs/GETTING_STARTED.md#android-installation-and-first-run) | Установите Magisk/KernelSU ZIP модуля Bridge, поставьте Companion APK с тем же ключом подписи, выполните сопряжение камерой или PIN-кодом |
| **Android (Без root USB-OTG)** | [USB-OTG инструкция](docs/NO_ROOT_USB.md) | Подключите совместимый USB Bluetooth-адаптер через OTG — root не нужен, встроенный Bluetooth телефона продолжает работать |
| **Android (Pixel без root + CarPlay)** | [pixel-carplay-watch-bt](https://github.com/LordixDemon/pixel-carplay-watch-bt) | Патчсет AOSP / GrapheneOS 17 QPR2 (`HciBackendMux` + iAP2 для Pixel 6a / 9a) — Apple Watch, беспроводной CarPlay и все штатные профили Bluetooth одновременно на встроенном чипе, без root и без USB-донгла |
| **Linux** | [Подключение на Linux](docs/GETTING_STARTED.md#linux-connection) | Выполните `python3 tools/build.py linux`, установите HCI-брокер (`setcap`), запустите Companion (или соберите `watch-linux-daemon` отдельно через Cargo) |
| **Windows** | [Подключение на Windows](docs/GETTING_STARTED.md#windows-connection) | Выполните `python tools/build.py windows`, затем `.\tools\run_windows_companion.ps1` (временно арендует контроллер через WinUSB и возвращает штатный драйвер при выходе) |
| **macOS** | [Диагностика macOS](docs/GETTING_STARTED.md#macos-discovery-build) | `python3 tools/build.py macos` — диагностическая сборка поиска BLE (`operational_ids` пока не реализован) |

Базовые команды проверки и сборки из корня репозитория:

```sh
python3 tools/build.py core        # Тесты Rust workspace и Clippy
python3 tools/build.py linux       # Сборка Linux Companion + HCI broker + Java runtime (на Linux)
python tools/build.py windows      # Сборка Windows Companion + WinUSB broker + Java runtime (на Windows)
```

---

## Документация

Все технические спецификации, схемы протоколов, справочник IPC API, инструкции по сборке и отчёты по оборудованию вынесены в [`docs/`](docs/README.md):

| Документ | Содержание |
| --- | --- |
| **[Индекс документации](docs/README.md)** | Полный каталог всех руководств, архитектурных разборов и аппаратных отчётов |
| **[Установка, сборка и обновления](docs/GETTING_STARTED.md)** | Настройка чистой машины, версии SDK, Android/Linux/Windows/macOS, OTA-обновления, бэкап и откат |
| **[Стек протоколов и сопряжение](docs/PROTOCOL_STACK.md)** | Полный стек BLE → uIKE → SMP → IPsec → NetworkRelay → NWSC → IDS, пошаговое сопряжение, активация, переподключение и маршруты IDS |
| **[Архитектура и IPC API](docs/ARCHITECTURE_AND_API.md)** | Структура репозитория, диаграммы архитектуры, карты вызовов Companion ↔ Watch и полный реестр IPC API |
| **[Функции и сервисы часов](docs/FEATURES_AND_SERVICES.md)** | Нативные циферблаты (дельта-транзакции, `.watchface`, Фото), настройки/палитры/монограммы, уведомления, Wi-Fi, Health Phase 2, QUIC и AirTraffic |
| **[Диагностика и справочник](docs/DIAGNOSTICS_AND_REFERENCE.md)** | Поиск проблемного слоя, сбор логов, операционный whitelist, root stdin/исследовательские команды, карта исходников и глоссарий |
| **[Android без root (USB-OTG)](docs/NO_ROOT_USB.md)** | Работа через внешний USB Bluetooth-адаптер на Android без root или с сохранением встроенного Bluetooth |
| **[Pixel без root: встроенный BT + Wireless CarPlay](https://github.com/LordixDemon/pixel-carplay-watch-bt)** | Патчсет AOSP / GrapheneOS 17 QPR2 (`HciBackendMux` + iAP2) для одновременной работы Apple Watch, беспроводного CarPlay и штатного Bluetooth на Google Pixel без root |
| **[Экспериментальное сопряжение (Legacy)](docs/EXPERIMENTAL_LEGACY_PAIRING.md)** | Legacy Strategy 1 / 2 / 3 (watchOS 1–10): статус и инструкции тестирования |
| **[Сборка и выпуск релизов](docs/BUILD_AND_RELEASE.md)** | Матрица поддержки кандидатов, подпись дистрибутивов и аудит Linux-пакетов |
| **[Локализация](docs/LOCALIZATION.md)** | Добавление и обновление переводов Companion (`en`, `ru`, `zh`, `ko`) |
| **[История изменений (Changelog)](CHANGELOG.md)** | Хронологический журнал релизов, прорывов по протоколам и исправлений |

---

## Лицензия и примечания

- **Лицензия:** Проект распространяется под лицензией **PolyForm Noncommercial License 1.0.0 (`PolyForm-Noncommercial-1.0.0`)** — см. [LICENSE](LICENSE).
  - Разрешено личное, учебное, исследовательское и некоммерческое использование, модификация и распространение при соблюдении условий лицензии.
  - **Любое коммерческое использование строго запрещено** без отдельного письменного коммерческого соглашения с владельцем репозитория.
  - `Required Notice: Copyright (c) 2025-2026 LordixDemon (https://github.com/LordixDemon/apple_watch_connector)`
- **Вклады (Pull Requests):** Отправляя pull request или патч в этот репозиторий, вы предоставляете владельцу репозитория бессрочное, безотзывное, безвозмездное право использовать, изменять, распространять и перелицензировать (включая коммерческие условия) ваш вклад в составе проекта.
- Лицензии сторонних зависимостей и наборов данных указаны в манифестах модулей и [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) (включая встроенный офлайн-каталог городов GeoNames `cities15000` под отдельной лицензией CC BY 4.0).
- Все публичные примеры, аппаратные отчёты и тестовые фикстуры содержат анонимизированные идентификаторы устройств и ключей; рабочая идентификация всегда формируется динамически при сопряжении.
- Apple, Apple Watch, watchOS и iPhone являются товарными знаками Apple Inc. Это независимый исследовательский проект совместимости, не связанный с Apple Inc. и не одобренный ею.
