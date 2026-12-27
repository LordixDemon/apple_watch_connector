<p align="center">
  <img src="docs/assets/watch-companion-header.svg" alt="Apple Watch Companion — телефон и компьютер: Android, Linux, Windows и macOS" width="100%">
</p>

<h1 align="center">Apple Watch Companion</h1>

<p align="center">
  <strong>Android · Linux · Windows · macOS</strong><br>
  Подключение Apple Watch без iPhone через нативные протоколы Bluetooth / IDS и единый Flutter Companion.<br>
  BLE · uIKE · IPsec · IDS · Нативные циферблаты · Flutter · Java · Rust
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
> ### Огромное обновление — готовое приложение Apple Watch Companion уже в `main`!
>
> **Apple Watch Companion** больше не просто экспериментальный протокольный мост — **в `main` теперь доступно полноценное, готовое к ежедневному использованию приложение-компаньон** вместе с нативным стеком для **Android, Linux и Windows** (и BLE-сборкой для **macOS**):
>
> - **Полный редизайн iOS 26 Liquid Glass:** Интерфейс уровня оригинального Apple Watch.app во всех вкладках (*Мои часы*, *Галерея циферблатов*, *Здоровье*, *Обзор*) с аутентичной рамкой корпуса Apple Watch вокруг циферблатов, светлой и тёмной темой и 4 языками (`en`, `ru`, `zh`, `ko`).
> - **Watch Face Studio и мгновенные циферблаты:** Обновлённый каталог нативных циферблатов **watchOS 26.2** с графикой усложнений, палитрами и быстрой sharded-декодировкой в пуле изолятов, **локальное кэширование «Моих циферблатов»** (мгновенный показ на главном экране без повторной скачки с часов) и **Watch Face Studio** для создания своих фото- и видео-циферблатов с установкой прямо на часы.
> - **Вкладка «Здоровье» и пульс в реальном времени:** Bento-дашборд в стиле Apple Health/Fitness (пульс, активность, сон, витальные показатели, ЭКГ) с оффлайн-кэшем по парам, экраном live-сердцебиения и пробуждением датчика пульса на часах (`Message ID 8` `workoutPlanData`).
> - **Полный рабочий стек подключения:** Сопряжение камерой и 6-значным PIN, активация Albert, шифрованное переподключение (включая **watchOS 27.0–27.2**), уведомления, передача Wi-Fi, Поиск часов/телефона, Shoes Internet Relay, режим без root через USB-OTG, rootless Shared HCI на Google Pixel ([pixel-carplay-watch-bt](https://github.com/LordixDemon/pixel-carplay-watch-bt)), а также прогресс по Legacy **watchOS 5.3** (`Watch3,4` проходит активацию `ActivationSucceeded` + фикс PairedSync Class-D).
> - **Готовые APK и Magisk ZIP ([v1.0.88-bridge-0.2.431](https://github.com/LordixDemon/apple_watch_connector/releases/tag/v1.0.88-bridge-0.2.431)):** [Скачать Companion 1.0.88 APK](https://github.com/LordixDemon/apple_watch_connector/releases/download/v1.0.88-bridge-0.2.431/apple-watch-companion-1.0.88.apk) · [Bridge 0.2.431 Magisk ZIP](https://github.com/LordixDemon/apple_watch_connector/releases/download/v1.0.88-bridge-0.2.431/apple-watch-bridge-magisk-0.2.431.zip) · [Bridge 0.2.431 APK (без root / Pixel)](https://github.com/LordixDemon/apple_watch_connector/releases/download/v1.0.88-bridge-0.2.431/apple-watch-bridge-0.2.431.apk) · **562/562** Flutter-тестов и сборка Gradle без ошибок.

**Apple Watch Companion** воспроизводит нативный стек сопряжения, активации, шифрованного переподключения, синхронизации настроек, мониторинга здоровья и управления циферблатами Apple Watch на **Android, Linux и Windows** (на **macOS** доступна диагностическая сборка BLE-поиска).

- **Android (Готовый релиз — Companion + Bridge с общей подписью):** [Скачать Companion 1.0.88 APK](https://github.com/LordixDemon/apple_watch_connector/releases/download/v1.0.88-bridge-0.2.431/apple-watch-companion-1.0.88.apk) · [Bridge 0.2.431 Magisk ZIP (Root)](https://github.com/LordixDemon/apple_watch_connector/releases/download/v1.0.88-bridge-0.2.431/apple-watch-bridge-magisk-0.2.431.zip) · [Bridge 0.2.431 APK (без root USB-OTG / Pixel)](https://github.com/LordixDemon/apple_watch_connector/releases/download/v1.0.88-bridge-0.2.431/apple-watch-bridge-0.2.431.apk) · [Инструкция по установке](docs/GETTING_STARTED.md#android-installation-and-first-run)
- **Android (Без root / встроенный Bluetooth через USB-OTG):** [Руководство по USB-OTG Bluetooth-адаптеру](docs/NO_ROOT_USB.md) *(используйте этот режим, если нет root или нужны наушники/автомагнитола на встроенном Bluetooth; см. [эксклюзивность встроенного HCI](docs/ANDROID_HCI_EXCLUSIVITY_PIXEL10PRO.md))*
- **Android (Google Pixel — без root на встроенном Bluetooth + Wireless CarPlay):** [pixel-carplay-watch-bt](https://github.com/LordixDemon/pixel-carplay-watch-bt) *(патчсет AOSP / GrapheneOS 17 QPR2 с `HciBackendMux` + iAP2 RFCOMM SCN 19 для Pixel 6a `bluejay` и Pixel 9a `tegu` — позволяет без root и без USB-адаптера одновременно использовать Apple Watch Companion, беспроводной CarPlay и все штатные профили Bluetooth на одном встроенном контроллере)*
- **Linux / Windows / macOS:** [Установка и сборка с чистой машины](docs/GETTING_STARTED.md#start-from-a-clean-machine)

> **Статус релиза:** Активный релиз-кандидат с проверкой на реальном железе. Версии в исходниках: Bridge **0.2.431 (code 631)** · Companion **1.0.88+89** · Rust workspace **0.1.1**. См. [матрицу поддержки платформ и версий](docs/BUILD_AND_RELEASE.md#candidate-versions-and-support) и [CHANGELOG.md](CHANGELOG.md).

---

## Что нового

Последние ключевые обновления (ноябрь–декабрь 2026):

- **Огромное обновление приложения Companion (iOS 26 Liquid Glass, Watch Face Studio, кэш циферблатов и Live Health):** Полная переработка UI и функционала (150+ файлов кода и обновлённый каталог watchOS 26.2) — интерфейс Liquid Glass, оригинальная рамка корпуса часов, **локальное кэширование «Моих циферблатов»**, sharded-превью и графика усложнений с пулом изолятов (`NativePreviewWorkerPool`), **Watch Face Studio** для создания собственных фото- и видео-циферблатов, **Bento-дашборд Здоровья** с экраном пульса в реальном времени и пробуждением датчика часов (`NativeHealthStartWorkoutCodec`), общий HCI / `H4StreamBluetoothController`, `WifiCredentialEnvelope` (**562/562** Flutter-тестов пройдены).
- **Подтверждены watchOS 27.0.1 и 27.2.0 (`Watch8,2`):** Полный цикл PIN-сопряжения, активации, `confirmSetup` и шифрованного переподключения `BT_CL POST_CAP_RETRANSMIT` (~81–82 мс) проверен в аппаратных прогонах сообщества на **Android 13** (OnePlus 6T) и **Windows 11** (Realtek RTL8852B). Устранён дедлок активации `POST-COMMIT PERMIT HELD` и обновлены метаданные рукопожатия watchOS 27 (`ver=24`).
- **Windows WinUSB и стабилизация UTF-8:** Добавлено автоматическое восстановление OEM RAM-прошивки для **Realtek RTL8852B (`0bda:4853`)** в дополнение к **RTL8821C (`0bda:b00e`)** на стандартных USB Bluetooth-контроллерах (`Class_E0/01/01`); принудительно включён UTF-8 для JVM stdio и очистка Windows `\r\n` между Rust и Java.
- **Фоновый демон Linux, уведомления D-Bus и Health Phase 2:** Добавлен автономный CLI-демон `watch-linux-daemon`, ретрансляция уведомлений рабочего стола Linux через D-Bus / KDE Connect, выбор Bluetooth-адаптера в разделе *Все часы* и декодирование/дашборд Health & Sleep Phase 2 (`LinuxHealthController` + Android).
- **Совместимость Android и режим без root (USB-OTG):** Добавлен fallback для BT 5 Extended LE advertising (для Pixel 9 Pro / контроллеров Exynos), автоматическая поддержка AIDL + HIDL Bluetooth HAL и работа через внешний **USB-OTG Bluetooth-адаптер** ([NO_ROOT_USB.md](docs/NO_ROOT_USB.md)).
- **Companion Internet Relay (Shoes-прокси):** Реализован пользовательский TCP-прокси выхода часов в интернет (`WatchInternetRelaySession` / `ShoesProxyCodec`, IKE `ProxyNotify 0xC60D`, порт `62742`) поверх IPv6/ESP без создания TUN-интерфейса ОС — работает на Android, Linux и Windows.
- **Прогресс по старым watchOS (Legacy):** Экспериментальная **Strategy 3** (сопряжение, активация, переподключение и принятие условий/загрузка OTA) подтверждена на `Watch5,11` (SE 1-го поколения, watchOS 10.3.1); на **watchOS 5.3** (`Watch3,4`, Strategy 2) исправлена фрагментация `0x18(0x15)` OTR (прогон сообщества дошёл до **`ActivationSucceeded`**, `PBBridge type 4`), добавлена маршрутизация `com.apple.private.alloy.preferencessync` с Class-D OTR и возобновление PairedSync при реконнекте.
- **Новые аппаратные измерения:** Добавлены замеры AirTraffic media-sync на `Watch6,1` (Series 6, watchOS `26.6.1`), а также геометрия слотов циферблатов и вывод фаз сна на `Watch7,13` (SE 3, watchOS `26.3 / 23S620`).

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
- [x] **Windows (WinUSB):** Стандартные USB Bluetooth-контроллеры (`Class_E0/01/01`), авто-восстановление OEM RAM-прошивки для Realtek RTL8821C (`0bda:b00e`) и RTL8852B (`0bda:4853`), UAC-аренда контроллера и хранилище ключей DPAPI
- [x] **Экспериментальная Legacy Strategy 3 (watchOS 6–10):** Сопряжение, активация, переподключение и принятие условий/загрузка OTA проверены на `Watch5,11` (watchOS 10.3.1) под Linux *(прикладные сервисы не проверены)*
- [ ] **Экспериментальные Legacy Strategy 1 и 2 (watchOS 1–5):** Завершение активации и настройки по `IDSBTLink` *(в работе — на `Watch3,4` / watchOS 5.3 под Windows 10 WinUSB уже пройдены `ActivationSucceeded` и `PrepareInitialSyncResponse`, фикс PairedSync Class-D залит в `main`)*
- [ ] **Полноценное сопряжение и IDS на macOS:** *(сейчас только поиск BLE и инспекция подключения; штатный CoreBluetooth не даёт низкоуровневый доступ к HCI/L2CAP)*
- [ ] **Стоковый Android без root через встроенный Bluetooth:** *(ограничено API стокового Android и эксклюзивностью HCI без root, USB-OTG или сборки AOSP/GrapheneOS с патчсетом [pixel-carplay-watch-bt](https://github.com/LordixDemon/pixel-carplay-watch-bt))*

### Функции и сервисы часов

- [x] **Телеметрия и настройки:** Батарея, «Об устройстве», выбор запястья, ориентация колёсика и 24-часовой формат времени (Android, Linux и Windows)
- [x] **Нативные циферблаты и Watch Face Studio (Android):** Полное чтение коллекции с локальным кэшированием «Моих циферблатов», оригинальная рамка корпуса, дельта-изменения (добавление/удаление/перестановка/выбор), импорт и экспорт `.watchface`, графика усложнений и sharded-превью watchOS 26.2, циферблат «Фото» и **Watch Face Studio** для фото/видео-циферблатов
- [x] **Кастомизация циферблатов (Android):** Управление палитрами («Добавить цвета»), выбор усложнений и редактор монограмм
- [x] **Передача Wi-Fi (Android Root):** Передача учётных данных WPA2-PSK/CCMP с телефона на часы
- [x] **Уведомления:** Зеркалирование уведомлений на Android и ретрансляция уведомлений Linux через D-Bus / KDE Connect
- [x] **Поиск часов / Поиск телефона:** Поиск часов (`pingWatch`) на Android, Linux и Windows; Поиск телефона (Watch → телефон) на Android
- [x] **Companion Internet Relay (Shoes-прокси):** Пользовательский TCP-прокси доступа часов в интернет поверх IPv6/ESP на Android, Linux и Windows (без TUN ОС)
- [x] **Обновления watchOS (OTA):** Проверка, загрузка/подготовка, принятие лицензии (десктоп) и управление установкой *(физическая приёмка установки в ожидании)*
- [x] **Здоровье, сон, пульс в реальном времени и экспорт (Android, Linux и Windows):** Полный набор проверенных метрик и категорий NanoSync на подтверждённых поколениях watchOS (`5.3`, `10.x`, `11.x`, `26.x`, включая SE 3 и Series 11), исторический backfill по якорям, 3-секундный Live Heart Rate и пробуждение PPG-датчика часов, 7-дневные тренды сна/витальных/активности, 24 права записи Android Health Connect (API 34/36), CSV и Apple Health `export.xml`
- [ ] **Оставшийся паритет HealthKit:** Подтверждение версий протокола для watchOS `6–9` и `27`, двусторонняя запись на часы (профиль/цели/расписание сна) и непроверенные opaque-контейнеры (`Correlation`, `HeartbeatSeries`, `StateOfMind`, `MedicationDoseEvent`)
- [ ] **Паритет сервисов в десктопном UI:** Проброс нативных циферблатов, передачи Wi-Fi и ретрансляции уведомлений Windows через десктопный FFI
- [ ] **Звонки, SMS и аудио:** Маршрутизация вызовов и передача Bluetooth-аудио
- [ ] **Постоянное хранилище StateReplicator QUIC:** Полная файловая синхронизация StateReplicator на watchOS 26+ *(реализованы обнаружение и QUIC-зонд)*
- [ ] **Полная медиа-синхронизация AirTraffic:** Передача музыки и подкастов *(реализован opt-in `AirTrafficSessionController` и задокументированы замеры на Watch6,1)*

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
| **Watch7,5** (Ultra 2) | `26.2` (`23S303`) | Android (OnePlus 13 `CPH2653`) · Linux Mint 22.3 (Intel AX211) · Windows 10 (Realtek `0bda:b00e`) | Камерное и PIN-сопряжение, активация, переподключение, циферблаты, Wi-Fi, батарея, настройки, уведомления, Поиск телефона |
| **Watch7,13** (SE 3) | `26.3` (`23S620`) | Android | Проверка стека протоколов, синхронизация циферблатов и геометрия слотов, вывод фаз сна |
| **Watch6,1** (Series 6) | `26.6.1` (`23U95`) | Linux · Intel AX211 | Сопряжение, переподключение и замеры AirTraffic media-sync |
| **Watch5,11** (SE 1-го пок.) | `10.3.1` (`21S651`) | Linux | Экспериментальное сопряжение Legacy Strategy 3, активация, переподключение и принятие условий/загрузка OTA |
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
- Лицензии сторонних зависимостей указаны в манифестах модулей и файлах уведомлений.
- Все публичные примеры, аппаратные отчёты и тестовые фикстуры содержат анонимизированные идентификаторы устройств и ключей; рабочая идентификация всегда формируется динамически при сопряжении.
- Apple, Apple Watch, watchOS и iPhone являются товарными знаками Apple Inc. Это независимый исследовательский проект совместимости, не связанный с Apple Inc. и не одобренный ею.
