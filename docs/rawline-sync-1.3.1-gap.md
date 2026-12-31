# Rawline 1.3.1 → Tazevpn: что перенесено и что осталось

Источник: `github.com/ttrroyy/RawlineMobile`, тег `rawline-1.3.1` (`152f40c`) и ветка `dev` — будущая 1.3.2
(`f8fa9464`, 10 коммитов и 22 файла после тега; новых коммитов в `dev` с тех пор нет). Реестр —
`.sync/rawline-sync-state.json` (75 пунктов: 51 перенесён, 14 отклонено, 10 в ожидании).

## Перенесено в проходе U053 (1.3.1 против 1.3.0)

| Что | Файлы Tazevpn |
|---|---|
| Удержание сервера без перетаскивания открывает меню действий (порог 12 dp, `onHoldMenu`) | `ui/MobileReorder.kt` |
| Меню действий сервера: пинг, тест IP, спидтест, service check, закрепление, настройки, удаление | `ui/MobileHomeFragment.kt` (`openProfileMenu`) |
| Строка результата: IP-тест — флаг + адрес, спидтест — `↓/↑`, ширина до 156 dp, обрезка по краю | `ui/MobileHomeFragment.kt` (`updateLatencies`) |
| IP выхода через туннель (`newHttpClient(viaProxy = true)`), с флагом страны, только при подключённом сервисе | `ui/MobileHomeFragment.kt` (`lookupCurrentExitIp`, `countryCodeToFlag`) |
| Отступы списка выбора, отступы категорий и заметок настроек | `ui/MobileSelector.kt`, `ui/MobileSettingsStyle.kt` |
| Тайминги анимации экранов | `ui/MobileScreenMotion.kt` |
| Длинный заголовок тулбара ужимается в одну строку (13–20 sp) | `ui/ThemedActivity.kt`, `ui/SettingsFragment.kt` |
| Отчёт импорта IP-списка: сколько строк без адреса и примеры | `ui/IpListsActivity.kt` |

## Перенесено в проходе U054 (составной тест) и U055 (импорт IP-списков)

| Что | Файлы Tazevpn |
|---|---|
| Диалог составного теста: шаги URL / service check / speed, выбор услуг с категориями, сохранение плана | `ui/test/CompoundTestDialog.kt` |
| Прогон URL → service check (до 100 быстрейших) → speed, отчёт шага клиенту и уведомлению (`onStep`) | `bg/test/TestSession.kt`, `bg/test/TestNotification.kt` |
| Service check только по выбранным услугам (`only`/`Catalog`/`parseCatalog`/`reaches`) | `bg/test/ServiceTestRunner.kt` |
| Каталог услуг через сервис (`describeServiceChecks`), шаг в модели панели | `bg/CoreService.kt`, `ui/test/TestSessionClient.kt`, `ui/test/TestSessionModel.kt`, `ui/test/TestUiState.kt` |
| Вход: «Составной тест» в меню группы | `ui/MobileHomeFragment.kt` |
| Импорт IP-списков из файлов (SAF, отчёт, лимит 16 МБ) | `ui/IpListsActivity.kt` |
| Списки по умолчанию: WARP WireGuard/MASQUE, резолверы Ирана/России, маркеры и миграции семян, восстановление при старте | `scan/DefaultIpLists.kt`, `scan/WarpPresets.kt`, `scan/ScannerStartup.kt`, `ui/IpListsActivity.kt` |

## Перенесено в проходе U056 (Xray balancers)

| Что | Файлы Tazevpn |
|---|---|
| Конфиги с `routing.balancers` работают: observatory для least-ping/least-load, осмысленный `fallbackTag`, мост в правилах | `outbound/config/XrayBalancers.kt`, `outbound/types/Custom.kt` |
| Разбиение конфига с балансировщиками на серверы при импорте (настройка «Разделять конфиги с балансировщиками») | `outbound/import/ProfileImport.kt`, `res/xml/settings_subscriptions.xml` |
| Автовыбор в списке: «Автовыбор · серверов: N» и тип `Xray` | `outbound/types/Custom.kt` |

## Перенесено в проходах U058 (встроенные наборы правил) и U059 (черновик редактора)

| Что | Файлы Tazevpn |
|---|---|
| Встроенные `.srs` из assets распаковываются в каталог ядра, конфиг называет их `initial_path` | `bg/BundledRuleSets.kt`, `outbound/config/ConfigGenerator.kt`, `outbound/config/GeneratorSettings.kt`, `bg/proto/CoreConfigs.kt` |
| Скачивание наборов, которые используют пресеты, при сборке (необязательный шаг CI) | `scripts/fetch_rule_sets.py`, `.github/workflows/build.yml` |
| Восстановление черновика редактора профиля после пересоздания процесса и сообщение о потере | `ui/profile/ProfileSettingsActivity.kt` |

AIDL (`describeServiceChecks`, `onStep`) изменён — нужна пересборка приложения.

Сборка печатает ошибки Gradle аннотациями прогона: лог раннера снаружи недоступен, а без этого причина падения
оставалась невидимой. Из JVM-тестов в сборку включены покрывающие последние правки (`SelectorChainTest`,
`WireGuardConfExportTest`, `ProtocolLabelTest`); остальной `app/src/test` не запускался годами и разошёлся с кодом.

## Перенесено из 1.3.2 (ветка `dev`)

| Что | Файлы Tazevpn |
|---|---|
| MASQUE без SNI: пустой SNI по умолчанию, ключ из API пинится, `consumer-masque.…` больше не подставляется | `outbound/types/Masque.kt`, `database/SettingsRegistry.kt`, `outbound/config/{GeneratorSettings,WarpHop}.kt`, `ui/warp/WarpProfile.kt` |
| Порты MASQUE: `MASQUE_PRIMARY_PORTS` (443/500/1701/4500) и 2408 в общем списке | `scan/WarpPresets.kt` |
| `+` в DNS WireGuard (ссылка и INI) читается как разделитель резолверов | `outbound/types/WireGuard.kt` |
| Экспорт AmneziaWG в `.conf` (Jc…I5, HeaderProtectionKey, Rekey*, RandomTrailers, DisableCookies), `# Reserved`, отдельное имя пункта и файла `amneziawg.conf` | `outbound/types/WireGuard.kt`, `ui/MainActivity.kt`, `ui/profiles/ProfileItemMenu.kt`, `res/values*/strings.xml`, тест `WireGuardConfExportTest` |
| Плотнее отступы настроек: категория 8 dp, заметки 2 dp, обнулён topMargin категории | `ui/MobileSettingsStyle.kt` |
| Сегментные цепочки: несколько авто-селекторов и/или full-Xray сегментов, собственный инстанс Xray на сегмент с `rawline-upstream` | `outbound/config/ConfigGenerator.kt`, `outbound/config/ChainBuilder.kt`, `ui/profile/ChainSettingsActivity.kt`, тест `SelectorChainTest` |

`MASQUE_PRIMARY_PORTS` пока никем не читается: быстрый проход — часть Warp Finder (U066).

## Перенесено в проходе U071 (ярлыки запуска) и U072 (Android 7)

| Что | Файлы Tazevpn |
|---|---|
| Ярлык-переключатель: стоп, если работает выбранный профиль, иначе старт; ярлык, сделанный для профиля, сначала выбирает его (`profile` extra) | `QuickToggleShortcut.kt` |
| Ярлыки «включить»/«выключить» без открытия приложения | `ui/QuickEnableShortcut.kt`, `ui/QuickDisableShortcut.kt` |
| Динамические ярлыки в лончере: toggle / enable / disable / скан QR (только при наличии камеры), перевыпуск при смене подписи, переподпись уже закреплённых | `utils/AppShortcuts.kt`, вызов в `ui/MainActivity.kt` |
| Подпись намерений ключом из AndroidKeyStore: неподписанный вызов спрашивает разрешение, «всегда разрешать» запоминает действие | `utils/ShortcutAuthorization.kt` |
| Ярлык на конкретный профиль из меню редактора (API 26+), `reportShortcutUsed` | `ui/profile/ProfileSettingsActivity.kt`, `res/menu/profile_config_menu.xml` |
| Три активити в манифесте: `exported`, `:bg`, `singleTask`, прозрачная тема | `app/src/main/AndroidManifest.xml` |
| Android 7 (minSdk 24): `PlainBase64` вместо `java.util.Base64`, `Process.running/waitEnd/kill` вместо `waitFor(timeout)`/`destroyForcibly` | `utils/PlainBase64.kt`, `outbound/types/OpenFlux.kt`, `bg/carrier/CarrierProcess.kt` |

Строки (`quick_toggle`, `quick_enable`, `quick_disable`, `create_shortcut`, `shortcut_permission_*`) и иконки
`ic_qu_shadowsocks_launcher`/`ic_qu_camera_launcher` уже были в дереве — добавлены только манифест и меню.

Прогоны CI (Build, `target=apk`, `build_type=release`, `sign=true`), оба зелёные: `52863956008` — 11m19s (ярлыки и
Android 7), `52866166181` — 12m (полный olcRTC-слой вместе с `OlcRtcLinkTest`, `Unit tests` из четырёх классов),
`52867968446` — 13m (список сервисов и правила транспорта в редакторе olcRTC), `52927486290` — 14m
(VK/MAX-сервисы olcRTC убраны осознанно, тест `vkAndMaxProvidersAreLeftOutOnPurpose` в фильтре `Unit tests`).

### olcRTC: тот же натив, отставший Kotlin-слой (U075)

Пин нативного переноса в обоих lock-файлах один (`olcrtc-f3ad8fb7c0d0`), а `outbound/types/OlcRtc.kt` был 84 строки против
145: импорт ссылок отбрасывал часть рабочих профилей. Теперь перенесён весь Kotlin-слой, кроме семейства VK/MAX: `bitrix24` и `ktalk` как сервисы комнат, проверка комнаты
Bitrix24, алиасы транспортов `dc`/`data`/`vp8`/`sei`/`video`, нормализация `fps`/`batch` в `vp8-fps`/`vp8-batch` с зажимом в
диапазон, `tcpOnly` с Bitrix24 и разбор ссылки, который не спотыкается о `#fragment` внутри комнаты и о чужие `%device`.
`vkcalls`/`vkteams`/`max` не принимаются осознанно (договорённость «VK/MAX вне приложения»), это закреплено тестом
`vkAndMaxProvidersAreLeftOutOnPurpose`. Блок `RelayImportDefaults` (настроек умолчаний у нас нет) не переносился.
`OlcRtcLinkTest` дополнен 5 случаями и добавлен в фильтр `Unit tests`. Редактор транспорта
(`ui/profile/NativeTransportSettingsActivity.kt`) получил тот же список сервисов и правила автоподбора транспорта.

### Файловая сверка с `dev` ≠ функциональная

`dev` содержит 592 `.kt`, у нас 504: 123 файла отсутствуют по имени. Почти все они либо отклонены (U012–U025, U035:
VK/MAX, MRTT/FreeTurn/WDTT/CSQTT, деплой, обновления), либо уже реализованы своим кодом:

- IP-списки и сканы — `ui/IpListsActivity.kt`, `ui/IpScansActivity.kt`, `scan/DefaultIpLists.kt` (вместо `ui/iplist/*`);
- длинное нажатие в списке соединений с добавлением правила — `ui/CurrentConnectionsFragment.kt` (вместо
  `ui/ConnectionActions.kt` + `ui/MobileRowMenu.kt`);
- нижняя навигация и метка WARP — свой мобильный лэйаут и `ui/warp/WarpProfile.kt` (вместо
  `ui/MobileNavigationStrip.kt`, `ui/warp/WarpMark.kt`);
- сезонный снег (`ui/MobileSnow.kt`) не нужен: декор, а не функция;
- сканирование серверов (`bg/scan/*`, `ui/scan/*`, `scan/*`) — нет `Mobile.scanURLTest` в закреплённом ядре.

## Осталось (по приоритету)

1. **U057/U070 MASQUE / U048 / U049**: регион рукопожатия (`handshake_region`), Psiphon-библиотека и путь к ней — требуют
   новых полей и экспортов в закреплённом ядре (gomobile AAR), поэтому ждут пересборки ядра. Подсистема `WarpCheck`
   (проверка WARP через сервер) в наше ядро переносится вместе с ними.
2. **U066** «Extended ports» в Warp Finder — весь `bg/scan/*` и `ui/scan/*` у нас отсутствует (нет `Mobile.scanURLTest`);
   **U067** автоподбор маскировки AWG и **U068** SNI-фолбэк/регион в проверке WARP — нужен `WarpClient.check` поверх ядра.
3. **U011** обновление пинов транспортов и **U032** (NetBird/Sudoku) — тоже ждут ядро/вендоринг.
   **U074** несколько WARP-идентичностей со своими серверами в экране WARP: проверка строки идёт через
   `WarpClient.check` → `ICoreService.checkWarp` (`CheckWarp` из `warp.cpp`), которого в закреплённом ядре нет;
   UI-часть (строки, диалог новой регистрации, правка, удаление) переносима отдельным проходом после экспорта.
4. **Тесты** `app/src/test` вне CI-фильтра: `NativeCaptchaPolicyTest`, `InlineSubscriptionsTest`,
   `SubscriptionSettingsTest`, `XrayMuxTest`, `JsonEgressTest`, `RouteFrontProxyTest`, `ProviderGeoTestRulesTest`,
   `RouteSourceTest`, `SimpleRulesTest`, `IpListParseTest` — падают (устарели или требуют Android-контекста).
   Уже приведены в порядок: `ScopedUrlProbeTest` (убраны тесты снятого дедупликатора device/calls), `VpnAppGuardTest`
   (переписан на `allowedUids`/`enforceable`), `CaptchaAutoScriptsTest` удалён вместе с VK-подсистемой.

Отклонено осознанно (14): VK/MAX-аккаунты и account transfer, MRTT 1.3–1.5, FreeTurn/WDTT, hash-check,
окна VK OAuth, деплой серверов (SSH/панель), CSQTT, десктопная часть ядра, переход на `throneproj/*`,
центр обновлений приложения (включая разметку метаданных релиза из 1.3.2), VMess поверх XHTTP, нативная линейка транспортов,
а также UI-мелочи `MobileSnow`/`MobileRowMenu`/`MobileNavigationStrip`/`WarpMark` (U073) — их роль играет наш собственный UI.
