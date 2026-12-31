# Rawline 1.3.1 → Tazevpn: что перенесено и что осталось

Источник: `github.com/ttrroyy/RawlineMobile`, тег `rawline-1.3.1` (`152f40c`) и ветка `dev` — будущая 1.3.2
(`f8fa9464`, 10 коммитов и 22 файла после тега; новых коммитов в `dev` с тех пор нет). Реестр —
`.sync/rawline-sync-state.json` (84 пункта: 63 перенесено, 16 отклонено, 5 в ожидании).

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

## Сверка тегов 1.2.7 → 1.3.1 (U076–U081)

Отдельная проверка «а точно ли всё»: скачаны деревья `rawline-1.2.7` и `rawline-1.3.1` (codeload), сравнён
`app/src/main` (179 изменённых файлов), затем для каждого изменённого файла, который у нас есть, проверено, какие
функции/строки upstream у нас отсутствуют. Итог: крупные подсистемы на месте (Tailscale, IP-списки, меню строк,
сегментные цепочки, ярлыки), но нашлись пять пробелов — четыре мелких и один крупный; перенесены все, кроме U081 (отклонён).

| Что | Состояние |
|---|---|
| Xray VLESS: проверка ключа ML-KEM-768 по модулю q (FIPS 203) и разбор частей заполнения (порядок, формат, первая часть, суммарный предел 65553) (U076) | перенесено |
| Мастер маршрутов: «приложение идёт мимо VPN» вместо «заблокировано правилом», когда решает per-app guard (U077) | перенесено |
| Мастер маршрутов: выбор IPv4/IPv6 (`ip_version`) (U078) | перенесено вместе с ядром, см. ниже |
| Обновление каталога наборов правил из сети (`RouteRepo.refresh`) (U079) | перенесено: рантайм-копия поверх снапшота, см. ниже |
| **Импорт sing-box с `detour`: цепочки hop'ов внутри профиля (U080)** | **перенесено, см. ниже** |
| Пометки «(в архиве)»/«Группа не найдена» в автовыборе (U081) | отклонено: у нас выбор групп закрыт, автовыбор берёт пул подписки |

**U078 подробнее.** Мастер получил строку «Версия IP» с чипами Любая/IPv4/IPv6; поле уезжает в запрос ключом `ip_version`
и доходит до ядра через `RouteTester.coreRequest`. Ядро — наше (`rawline-core`), поэтому правка сделана вместе с приложением:
в `Request` появился `IPVersion`, `Parse` зовёт `CheckFamily` (чужое семейство у IP-литерала — ошибка) и кладёт
`metadata.IPVersion`, а `resolveStep` фильтрует полученные адреса через `OfFamily` — домен без адреса нужного семейства даёт
ошибку шага «has no IPvN address». Строки `route_tester_ip_any` и `route_tester_other_family` есть в `values` и `values-ru`.

**U079 подробнее.** `RouteRepo` теперь держит рантайм-копию (`filesDir/routeprofiles`), которая перекрывает снапшот из `assets`
файл за файлом: `refresh()` качает `srslist.h` и файлы ветки `profile` через `ruleset_mirror`, пишет их атомарно и сбрасывает кэш
каталога. Пункт меню «Обновить список репозиториев» показывает прогресс и итог, а `RemoteRouteUpdater.update()` обновляет каталог не
чаще раза в 10 минут, чтобы правила, назвавшие новые наборы, не отбрасывались. Источник по умолчанию остаётся прежним — снапшот из
сборки; сеть трогается только по кнопке или при обновлении remote-профиля. Отличие от upstream: если не скачался сам `srslist.h`,
`refresh()` сразу возвращает ошибку и не дёргает остальные файлы.

**U080 подробнее.** `singBox()` раньше разбирал каждый outbound сам по себе и ключ `detour` не читал, поэтому конфиг
«сервер A через сервер B» импортировался как профиль A, подключающийся напрямую — мимо промежуточного узла. Теперь:
`EmbeddedHops` держит hop'ы в памяти за id ниже `-(1L shl 40)`; `Chain.parseFromJson` кладёт туда объектные hop'ы, а
`exportToJson` пишет их обратно как `{type, outbound}`; появились `exportIdentity()` и `stripForeignState()`. Импорт собирает
`byTag`, снимает `detour`, подставляет ShadowTLS `server`/`server_port`, ищет названный hop через `find()` с кэшем и связывает
его через `acceptThrough`/`FrontHop`; если hop'а в документе нет — `validation_import_lost_hop`. Embedded id разрешаются в
`DatabaseProfiles.get` и `ProfileManager.getProfile/getProfiles`, поэтому `ConfigGenerator`/`ChainBuilder` не менялись.
Ограничение: в БД такие hop'ы не сохраняются, после перезапуска профиль показывает `droppedHops`, и цепочку надо пересобрать
в редакторе из существующих профилей.

**U082 подробнее.** `xray()` обходит `outbounds` по `xrayHopTag` (`sockopt.dialerProxy`, старый `proxySettings.tag`), строит
цепочки с защитой от петли и не даёт серверу, через который ходят другие, стать отдельным профилем: цепочка из двух и более
серверов уезжает одним `Custom.fromXrayFullConfig` с одними этими outbounds (без routing Xray отправляет всё в голову цепочки),
а одиночный сервер с висячим `dialerProxy` отклоняется с `validation_import_lost_hop`. `keepsWhole` (#88) остался: один выход
по-прежнему держит весь конфиг.

**Проверено отдельно и уже покрыто.** По файлам, которые 1.3.1 тоже меняла: фильтр `geoip-` наборов из `dns.rules`
(иначе sing-box 1.14+ отказывает конфигу), `rulesNeedTcpSniff` для конфигов с endpoint'ами и балancers-правки
(`XrayBalancers.isBlackholeTag`, пропуск правил внутренних inbound'ов в `pool`) у нас уже есть; дубликат правила по долгому
нажатию (`RouteRuleCopy`) есть с прошлых проходов; MRTT/`InlineSubscriptions` и transfer аккаунтов — отклонены вместе с VK/MAX;
`holdFirstFrame`/`showRowsNow` — их собственная доводка первого кадра, которой у нас соответствуют свои экраны; нативные
транспорты (`NativeSessionPolicy`, `CarrierPlan`, `NativeTransportSettingsActivity`) — отклонённая линейка.

## Осталось (по приоритету)

1. **U083 сделано.** Главный экран читает подписку лёгкими строками (`getWithoutDataByGroup` — id, порядок,
   задержка, трафик), имена берёт отдельно (`getNamesByGroup`), а полные строки (`getEntities`) — только для видимой
   страницы и выбранного сервера, чей адрес называет строка маршрута. Пагинация и отдача кадра каждые 12 строк были
   и раньше; U084 (меню соединения) — тоже.
2. **WARP/MASQUE и Psiphon (U048, U049, U057, U068, U070, U074)**: проверка WARP уже сделана — без пакета `warpprobe`:
   неподключённый WARP кладётся во временную таблицу профилей сервиса (`bg/proto/TestOverrides`), собирается обычным
   тестовым конфигом (`CoreConfigs.buildTest`) и меряется тем же scoped URL-тестом, что и задержки; наружу это
   `ICoreService.checkWarp/stopWarpCheck` и `WarpClient.check`, у которого есть лестница повторов MASQUE (HTTP/2, затем
   порт 8443, плюс имя masque.cloudflareclient.com при пустом SNI). На этом уже работает «Подобрать маскировку AWG»
   (U067), строка «Проверить WARP» в настройках и поиск сервера WARP (U066).
   Что сделано вместо этого: Psiphon поднимается приложением как отдельный туннель (`scripts/build_psiphon.sh` +
   `PsiphonTunnel.kt`, строка «Регион Psiphon» в экране WARP: 29 регионов, остановка, результат — обычный SOCKS5-сервер
   подписки; без собранного бинарника строка скрыта), список WARP-профилей закрыт строками экрана WARP (U074).
   Для WARP через регион правка ядра не нужна вовсе: Psiphon-сервер из строки «Регион Psiphon» ставится перед WARP
   обычной цепочкой (Psiphon SOCKS5 → WARP MASQUE с `http_version=2`), и тогда через выбранный регион идёт всё
   соединение. Осталось из группы: `handshake_region` — рукопожатие MASQUE через Psiphon-регион (U048, U057, U068, U070). Это не
   патч: upstream подменяет вендоренный sing-box своим форком (`throneproj/sing-box@883b2356`) и добивает его
   скриптом `script/patch_masque_handover.py`, которому нужен их `handshake_detour` (свап сокета + DNS-проба), а в
   нашем дереве (`sagernet/sing-box` 1.15.0-alpha.13) такой инфраструктуры нет вовсе. Далее — исходная заметка: это не «пересборка ядра» — ядро у нас своё и собирается в
   CI вместе с приложением, — а два Go-пакета upstream, которых у нас нет вовсе: `core/internal/warpprobe` (проверка WARP-узла,
   ~185 строк) и `core/internal/psiphon` (исполнение Psiphon, ~370 строк + `config.go`), плюс AIDL `ICoreService.checkWarp`,
   через который работает `WarpClient.check`, и `handshake_region` (он живёт в десктопном C++, `src/configs/outbounds/masque.cpp`,
   и доезжает до ядра опцией). Сам MASQUE-эндпоинт в нашем ядре есть (`third_party/sing-box/protocol/warpmasque`, сборка `with_quic`),
   поэтому базовые WARP-профили работают — не хватает именно этих двух пакетов и проверки.
3. **U066 и U067 сделано** — но не как у upstream. Вместо `Mobile.scanURLTest` поиск WARP-сервера идёт тем же
   тестовым билдом, что и обычные задержки: `ICoreService.checkWarpMany` собирает до 48 (WireGuard) или 24 (MASQUE)
   кандидатов в один probe-бокс, а `WarpFinder` перебирает встроенные диапазоны `WarpPresets` с документированными или
   расширенными портами (переключатель в диалоге). Выбор записывает сервер в настройки WARP. U067 — кнопка
   «Подобрать маскировку AWG» в редакторе WireGuard: пресеты QUIC/DNS/STUN/случайные пакеты проверяются
   `WarpClient.check`, первый подключившийся заполняет поля.
4. **U011 отклонено**: пины транспортов ни на что не влияют, пока нативная линейка не собирается — в `core` нет
   `carriers`, `stage_native_transports.py` не вызывается из build.yml.
   **U032**: маскировка `sudoku` в xray-core у нас есть (`transport/internet/finalmask/sudoku`), а NetBird- и Sudoku-выходов
   приложения нет вовсе — нужны сами протоколы в ядре.
   **U074** несколько WARP-идентичностей: UI-часть (строки, диалог регистрации, правка, удаление) переносима отдельным проходом,
   но проверка строки идёт через `WarpClient.check` → `ICoreService.checkWarp`, которого в ядре нет (см. пункт 2).
5. **Тесты** `app/src/test` вне CI-фильтра: `NativeCaptchaPolicyTest`, `InlineSubscriptionsTest`,
   `SubscriptionSettingsTest`, `XrayMuxTest`, `JsonEgressTest`, `RouteFrontProxyTest`, `ProviderGeoTestRulesTest`,
   `RouteSourceTest`, `SimpleRulesTest`, `IpListParseTest` — падают (устарели или требуют Android-контекста).
   Уже приведены в порядок: `ScopedUrlProbeTest` (убраны тесты снятого дедупликатора device/calls), `VpnAppGuardTest`
   (переписан на `allowedUids`/`enforceable`), `CaptchaAutoScriptsTest` удалён вместе с VK-подсистемой.

Отклонено осознанно (16): VK/MAX-аккаунты и account transfer, MRTT 1.3–1.5, FreeTurn/WDTT, hash-check,
окна VK OAuth, деплой серверов (SSH/панель), CSQTT, десктопная часть ядра, переход на `throneproj/*`,
центр обновлений приложения (включая разметку метаданных релиза из 1.3.2), VMess поверх XHTTP, нативная линейка транспортов,
нативные пины транспортов (U011), а также UI-мелочи `MobileSnow`/`MobileRowMenu`/`MobileNavigationStrip`/`WarpMark` (U073) — их роль играет наш собственный UI.
