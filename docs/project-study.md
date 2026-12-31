# Tazevpn — изучение проекта от начала до конца

Дата разбора: 30.12.2026 · ветка `arena/5d02246b-tazevpn` · коммит `70b2db1` · версия в `nb4a.properties`: `VERSION_NAME=1.2.8`, `VERSION_CODE=123`

Документ составлен по фактическому коду репозитория (не по заголовкам коммитов и не по памяти), с проверкой ключевых утверждений статическим анализом и теми скриптами репозитория, которые работают без JDK/Android SDK/Go.

---

## 1. Что это за продукт

`Tazevpn` (`tkm.vitamin.vpn`, отображается как **Vitamin Vpn`) — Android-клиент VPN/прокси на двух ядрах (sing-box и Xray), выросший из линии SagerNet → NekoBoxForAndroid → ThroneForAndroid → RawlineMobile. Это не «клон»: у проекта собственные подписка, активация по офлайн-ключу, главный экран, набор нативных транспортов и имя пакета. Лицензия GPL-3.0, апстримы перечислены в `AUTHORS` и README.

Ключевые продуктовые отличия от апстрима:

1. **Одна встроенная подписка**, ссылки на которую приходят из онлайн-списка провайдера (адрес зашифрован в сборке). Добавить чужую подписку нельзя.
2. **Активация ключом** (ECDSA P-256, офлайн-проверка) с отдельным приложением **KeyGen** для выпуска ключей; без ключа приложение показывает только экран активации.
3. **Собственные нативные транспорты** (WebRTC-релеи, DNS-туннели, S3-обход, SSTP, AI-VPN), запускаемые как отдельные процессы с локальным SOCKS5-мостом.
4. **Авто-выбор** (auto-selector), **WARP** со своими режимами, **IP-списки и IP-сканы**, «провайдерская» маршрутизация.

---

## 2. Инвентарь репозитория

| Часть | Что это | Объём |
|---|---|---|
| `app/` | Android-приложение | 506 Kotlin-файлов, **108 637 строк** (`src/main/java`), 1 Java-файл, 13 AIDL (10 — основной контракт `aidl/`) |
| `app/src/test` | JVM-юнит-тесты | 106 файлов, 5 721 строка |
| `app/src/androidTest` | Инструментальные тесты | 7 файлов (эмулятор не запускался) |
| `keygen/` | Приложение-выпуск ключей | 10 Kotlin-файлов |
| `license-core/` | Формат ключа, ECDSA, шифрование адресов — общий модуль для app и keygen | 5 файлов |
| `rawline-core/` | Go-ядро (AAR): `core/mobile` — публичный API для Kotlin | 273 Go-файла, **48 120 строк** (без вендоров) |
| `rawline-core/core/third_party/` | Вендоренные форки sing-box, xray-core, wireguard-go, sing, utls | **2 982 Go-файла** |
| `carriers/` | Go-обёртки сторонних клиентов (Rust/C/Go) | 11 416 строк (.go/.rs/.py) |
| `vendor/routeprofiles/` | Профили маршрутизации + `srslist.h` | ~345 КБ |
| `scripts/` | 31 скрипт: сборка транспортов, патчи ядра, стейджинг ассетов, зеркалирование, CI-подпись, смоук-тесты | — |
| `core-patches/` | Патчи ядра (auto-selection, TUN, obfs, warp, socks, trusttunnel, providergeo, resolve) | — |
| `docs/`, `.sync/` | Документация и реестр синхронизации с апстримом | — |

Общий размер рабочего дерева — ~51 МБ (`rawline-core` 31 МБ, `app` 18 МБ).

**Локали:** 19 языковых каталогов (ar, be, de, es, fa, fr, in, it, ja, ko, nb-rNO, nl, pt-rBR, ru, tr, uk, zh-rCN, zh-rHK, zh-rTW) и ещё 3 неязыковых `values-*` (night, night-v31, v31) — всего 22 каталога `values-*`. Базовый `values/strings.xml` — 2 889 записей, `values-ru` — 2 788; суммарно по всем файлам 3 462 ключа.

---

## 3. Стек и версии

| Компонент | Версия | Где задано |
|---|---|---|
| Gradle | 8.10.2 | `gradle/wrapper/gradle-wrapper.properties` |
| AGP | 8.8.1 | `buildSrc/build.gradle.kts` |
| Kotlin | 2.0.21 (+ KSP 2.0.21-1.0.27) | `buildSrc`, корневой `build.gradle.kts` |
| Java/JVM target | 17 | `Helpers.kt` |
| compileSdk / targetSdk / minSdk | 35 / 35 / **24** | `Helpers.kt` |
| Go (ядро) | 1.27 / 1.27.2 в CI | `rawline-core/core/go.mod`, `build.yml` |
| NDK | 28.2.13676358 | `build.yml` |
| gomobile (форк SagerNet) | v0.1.13 | `build.yml`, `go.mod` |
| sing-box (вендор) | 1.15.0-alpha.13 | `go.mod` + `third_party/sing-box` |
| xray-core (вендор) | 1.260327.1-… | `go.mod` + `third_party/xray-core` |
| Room | 2.6.1, схема **v20** | `database/SagerDatabase.kt` |
| WorkManager | 2.8.1 (`work-multiprocess`) | `app/build.gradle.kts` |

Сборка: один flavor `oss`, один ABI — **arm64-v8a**, R8 только по `-Pminify=true` (вариант `release-r8`); `proguard-rules.pro` содержит `-dontobfuscate`, то есть R8 сжимает/оптимизирует, но не переименовывает.

---

## 4. Архитектура

### 4.1 Слои

```
┌──────────────────────────────────────────────────────────────────────┐
│ UI (main process)                                                    │
│  MainActivity + drawer: MobileHome / Configuration / Group / Route / │
│  Settings / Dashboard / Tools / Logcat / LiveGraphs / About          │
│  Активация, редакторы профилей (35 экранов), маршрутизация, тесты    │
└───────────────▲──────────────────────────────────┬──────────────────┘
                │ AIDL (ISagerNetService,         │ AIDL (ICoreService)
                │ ISubscriptionCallback…)         │
┌───────────────┴──────────────────────────────────▼──────────────────┐
│ :bg process                                                          │
│  BaseService/VpnService/ProxyService + CoreService                  │
│  CoreRuntime → RawlineCore AAR (librawline.so, JNI/gomobile)         │
│  ProxyInstance/BoxInstance → ConfigGenerator → sing-box/Xray         │
│  CarrierProcess → lib*.so (нативные транспорты) → loopback SOCKS5    │
│  TestEngine, AutoSelectorRuntime, TrafficLooper, WarpRegistration    │
└───────────────▲──────────────────────────────────┬──────────────────┘
                │                                  │ TUN fd / SOCKS
┌───────────────┴──────────────┐   ┌───────────────▼──────────────────┐
│ Room (SQLite, v20)           │   │ Ядро Go: sing-box + Xray         │
│ groups/profiles/routes/      │   │ in-process, без gRPC API         │
│ rules/settings/iplists/scans │   └──────────────────────────────────┘
└──────────────────────────────┘
```

Принципиально: **ядро загружается только в процессе `:bg`** (`CoreRuntime.setup`), главный процесс его не тянет — отсюда разделение AIDL-контрактов и отсутствие JNI-крашей в UI.

### 4.2 Поток «нажали Подключить»

1. `MainActivity` (проверки: активация → `ActivationManager.isActive`, доверие часам → `TimeGuard`, онбординг) вызывает `reload()`/`DataStore.selectedProxy`.
2. `BaseService.Interface.reload()` → `startRunner()` → foreground-сервис (`VpnService` или `ProxyService` по `serviceMode`).
3. `BaseService.preInit()`/`startProcesses()`: поднимается сетевой слушатель, проверяется профиль, строится `ProxyInstance`.
4. `BoxInstance.buildConfig()`: свежие loopback-порты (`mkPort`), маршрут группы (`RouteManager.routeFor`), `CoreConfigs.buildMain` → `ConfigGenerator.build()` (1894 строки — порт десктопного `generate.cpp`).
5. `CoreRuntime` → `Mobile.setup(...)` + `Instance.start(config)`; в `VpnService` TUN берётся через `establish()` (адреса `172.19.0.1/24`, `fdfe:dcba:9876::1/96`), fd дублируется для ядра.
6. `ProxyInstance.launch()` → `AutoSelectorRuntime.onStarted`, `TrafficLooper` (учёт трафика), статус в уведомление, виджеты, плитку.
7. Нативные транспорты (если профиль их требует): `CarrierPlan.of()` → свободный loopback-порт + одноразовые креды → `CarrierProcess.start(lib*.so --rawline-config <json>)` → наружу это выглядит как `Socks`-outbound с логином/паролем.
8. Остановка/переключение: `stopRunner(restart=true)` сохраняет сервис и уведомление, ядро закрывается на отдельном `CoreLifecycle`-диспетчере, «стоп во время рестарта» обрабатывается флагом `stopRequested`.

### 4.3 Протоколы → реализация

`outbound/types/` (37 файлов) + `OutboundFactory` (type → класс, 305 строк):

| Тип (в JSON) | Класс | Ядро / транспорт |
|---|---|---|
| `vless`, `vmess`, `trojan`, `shadowsocks`, `shadowsocksr`, `socks`, `http`, `ssh`, `shadowtls`, `anytls`, `snell`, `mieru`, `naive`, `tailscale` | соответствующие `*.kt` | sing-box (+ Xray для `xrayvless`) |
| `hysteria` (hysteria2/hy2), `tuic`, `juicity`, `masque`, `trusttunnel` | `Hysteria`, `Tuic`, `Juicity`, `Masque`, `TrustTunnel` | QUIC-стек sing-box/Xray |
| `wireguard` (+ AmneziaWG, Phobos, wg-obfuscator, wgobfs), `openvpn`, `openconnect`, `l2tp`/`ikev2` (Ipsec), `sstp` | `WireGuard`, `OpenVpn`, `OpenConnect`, `Ipsec`, `Sstp` | sing-box / sing-openvpn / sing-openconnect / `libsstp.so` |
| `olcrtc`, `openflux`, `openfluxkey` | `OlcRtc`, `OpenFlux`, `OpenFluxKey` | `libolcrtc.so`, `libopenflux.so`, `libopenfluxkey.so` |
| `dnstt`, `vaydns`, `slipstream`, `masterdns`, `cottendns`, `soar` | `DnsTunnel` | `libdnstun.so`, `libmasterdns.so`, `libcottendns.so`, `libsoar.so` |
| `s3bypass`, `aivpn` | `S3Bypass`, `Aivpn` | `libs3bypass.so`, `libaivpn.so` |
| `chain`, `autoselector`, `direct`, `custom`, `extracore` (не поддерживается) | `Chain`, `AutoSelector`, `Direct`, `Custom` | сборка конфига |

Импорт ссылок (`outbound/import/ProfileImport.kt`, 1440 строк) понимает схемы: `vless://`, `vmess://`, `trojan://`, `ss://`, `ssr://`, `socks5://`, `http(s)://`, `hysteria2://`/`hy2://`, `tuic://`, `juicity://`, `tt://`, `anytls://`, `mierus://`, `snell://`, `shadowtls`, `wireguard`, `masque`, `openvpn`, `openconnect`, `sstp://`, `aivpn://`, `olcrtc://`, `openflux://`, `dnst://`, `slipnet://`, `masterdns://`, `stormdns://`, `cottendns://`, `soar://`, `phobos://`, `happ://routing/…` (маршрутизация провайдера — **намеренно не импортируется**, см. `ProviderRouting.IMPORT_ALLOWED = false`), плюс JSON-конфиги sing-box и Xray, Clash-YAML, файлы MasterDNS.

---

## 5. Сквозные сценарии

### 5.1 Активация и ключи

- `config/AppConfig.kt` — единственное место настройки сборки: адреса (`SUBSCRIPTION_LINKS_URL`, `GITLAB_SUBSCRIPTION_URL`, `UPDATE_JSON_URL`, `UPDATE_URL_GITLAB`) хранятся не строкой, а парой `SECRET_KEYS` + `SECRET_PARTS` (Base64(XOR(текст, 16-байтный ключ)), разрезанный на 5 частей). Декодер — `license-core/SecretStrings.kt`, тот же код использует KeyGen, поэтому «что сгенерировал инструмент — то и прочитает сборка». Публичный ключ лицензии — `PUBLIC_KEY_BASE64` (ECDSA P-256, X.509 SubjectPublicKeyInfo).
- Формат ключа (`LicenseCodec`): `Base64URL(payload JSON) "." Base64URL(signature)`, алгоритм `SHA256withECDSA`, кривая `secp256r1`. payload: `v,id,aid,exp,at,iat,iatAt`. Ключ привязан к `ANDROID_ID` (или сгенерированному коду, если его нет) и имеет **один срок**, без «периода активации».
- Проверка (`LicenseKeys.verify`): формат → подпись → устройство → срок. Причины отказа различаются (`FORMAT/SIGNATURE/DEVICE/EXPIRED`).
- Хранение: `EncryptedSharedPreferences` (AES256-GCM/SIV), с деградацией к обычным prefs, если keystore недоступен (`ActivationStore`).
- `ActivationManager`: кэш стора в главном процессе, в `:bg` — всегда новый; новый ключ заменяет старый **только если живёт дольше** (`AlreadyActive` иначе).
- `TimeGuard`: `AUTO_TIME`/`AUTO_TIME_ZONE` должны быть включены, а часы не должны откатиться назад больше, чем на 2 минуты от `maxSeenTime`; иначе блокирующий диалог из `onResume` и блокировка VPN при старте сервиса.
- Гейтинг: `MainActivity` (строки 166/315/855) и `BaseService.activationWatch` (перепроверка не реже раза в минуту) — без ключа экран активации, без VPN.
- KeyGen (`keygen/`): `MainActivity` (выпуск: код устройства, заметка «Кому», пресеты 1/3/6/9 ч, 1/2/3/6 мес, год, произвольные дни, точное время), `KeysActivity` (список и сроки), `HistoryActivity`, `SecretsActivity` (генератор блоков `SECRET_KEYS`/`SECRET_PARTS` с обратной расшифровкой каждой записи перед копированием). Приватный ключ — в `EncryptedSharedPreferences`, экспорт/импорт — файлом.

### 5.2 Подписка: три источника и одна группа

Порядок (`group/SubscriptionLinks.kt`):

1. Прямой запрос списка ссылок `config.json` (8 с, `{"version":1,"subscriptions":[{"id","url","enabled","priority"}]}`).
2. Через Яндекс Переводчик (`YandexTranslate`, пары `en-ru`/`en-en`), при капче — `YandexCaptchaSolver` (WebView, показ в шторке, если приложение закрыто).
3. Резерв — предварительно агрегированная подписка из GitLab Raw как один источник (`gitlab-aggregate`).

Ответ хранится в файле с версией (`subscription-links.json`); поддерживается только `version = 1`, более новая не применяется. Пока ничего не получено, используется ссылка уже существующей группы (`adoptedLink`), а не «своя» из сборки — при пустом списке серверов нет вовсе.

Обновление группы (`SubscriptionRefresh.refresh`, 873 строки — порт `GroupUpdater.cpp`):
- свои ссылки и ссылки списка запрашиваются **параллельно** (4 одновременно), у каждой свой таймаут; ответы сливаются, дубликаты убираются, порядок — по списку;
- первому профилю группы соответствует «Авто-Выбор», второму — WARP (их подписка не трогает);
- `Surface.Log/Diff/Report` — куда идут проблемы (лог, дифф-окно, отчёт при первой загрузке);
- переезд на новую первую ссылку скачивается сразу, не ожидая часа.

Планировщик (`SubscriptionScheduler`, 352 строки): WorkManager `RemoteCoroutineWorker` в `:bg`, опрос раз в 15 минут, срок группы = её собственный интервал либо глобальный `sub_auto_update` (минимум 30 минут); интервал провайдера **сознательно игнорируется**; страховка — будильник (`SubscriptionAlarm`, `AlarmManager`) и «наблюдатель», пока профиль подключён. `SubscriptionQueue` (407 строк) сериализует ручные обновления и живёт в `:bg` через `CoreService`.

Криптография подписки (`SubscriptionCrypto`, `ProviderLinks`) — совместимость с Happ/Incy: `crypt5`, `encrypt-tag`, RSA-векторы; покрыто тестом `SubscriptionCryptoTest` на 80 опубликованных векторах из `resources/subscription_crypto/vectors.json`.

### 5.3 WARP

`ui/warp/*` + `bg/WarpRegistration`:
- регистрация в Cloudflare через ядро (`Mobile.warpRegister`, `Instance.warpRegister` для «через текущий туннель»), не более 10 с на хост;
- режимы: `wireguard` (UDP 2408), `amnezia` (та же идентичность как AmneziaWG), `masque` (HTTP/3 поверх UDP с откатом на HTTP/2 по TCP 443 — как Usque);
- `WarpDiagnostics` (режим, адрес, резолв, доступность порта, вердикт генератора), `WarpGenerate` (перегенерация идентичности), согласие с условиями Cloudflare однократно;
- секреты идентичности не пишутся в профиль как «runtime secret» — это отдельный профиль приложения.

### 5.4 Нативные транспорты (carriers)

`bg/carrier/*`:
- `CarrierKind` — 12 видов и их `.so`: `OPENFLUX`, `OPENFLUXKEY`, `OLCRTC`, `DNSTT`, `VAYDNS`, `SLIPSTREAM`, `MASTERDNS`, `COTTENDNS`, `SOAR`, `S3BYPASS`, `AIVPN`, `SSTP`; у части есть флаг `tcpOnly`.
- Запуск: конфиг в приватный каталог → процесс с `--rawline-config` → клиент поднимает **аутентифицированный loopback SOCKS5** с одноразовыми `UUID`-кредами (`CarrierBridgeCredentials.fresh()`), приложение видит его как обычный `Socks`-outbound. Ничего не пишется обратно в профиль.
- Супервизия: `CarrierCaptchaBridge` (капча Яндекса у OpenFlux/OpenFlux Key), `NativeTransportHealth` (перезапуск, «неверный пароль/несовместимый WRAP»), `NativeSessionPolicy` (таймауты старта/остановки), `CarrierPool` (переиспользование по SHA-256 идентичности), `CarrierLogRedactor` (секреты вычищаются из логов), `VpnListenerPolicy` (запрет открытых локальных API/SOCKS без пароля).
- Исходники обёрток — `carriers/*/main.go` (dnstun, olcrtc, openflux, openfluxkey, masterdns, cottendns, soar, s3bypass, aivpn, sstp на своём `go.mod` = SwiftSSTP). Собираются `scripts/build_carrier_clients.sh`, `build_dns_engines.sh`, `build_sstp.sh`, `build_aivpn.sh`, `build_olcrtc.sh` и упаковываются `scripts/stage_native_transports.py` в `deployment/carriers/<abi>/`.

### 5.5 Ядро (Go) и его сборка

- `rawline-core/core/mobile/*` — публичный API для Kotlin: `setup`, `Instance.start/close`, `Mobile.version/xrayVersion`, `warpRegister`, `fetchThroughProxy`, `resolveDomains`, `validateGeoFile`, тесты/скан/диагностика.
- Внутри — `internal/*`: `boxmain`/`boxbox` (создание и запуск экземпляра), `karing` (авто-выбор и immediate selection), `warp`, `obfs` (wg-obfuscator/Phobos), `ssr`, `providergeo`, `resolve`, `routetest`, `probe`, `diagnostics`, `scan`, `xray`/`xraydns`, `netmon`, `pfctl`/`winipcfg` (десктоп), `relay`/`rpc` (десктопная часть, в приложении не используется).
- Сборка AAR: `rawline-core/script/build_android.sh` — `gomobile bind` с тегами `with_gvisor,with_quic,with_wireguard,with_utls,with_clash_api,with_openvpn,with_openconnect,with_naive_outbound,with_tailscale,badlinkname,tfogo_checklinkname0`, цель только `android/arm64`, `-javapkg=app.rawline.core`, `-libname=rawline`.
- Перед сборкой применяется оверлей `script/reality_overlay.py` (копия sing-box в `.rawline/sing-box` + патчи REALITY/X25519MLKEM768, WireGuard-detour, `sing-box-urltest.patch`, immediate selection, Android TUN), а также `scripts/patch_mobile_{trusttunnel,socks,xray_socks,obfs,warp}.py` с проверкой dirhash против опубликованных модулей. Схема sing-box генерируется `cmd/schemagen` в `app/src/main/assets/schema/sing-box.json`.
- CI дополнительно гоняет Go-регрессии: TrustTunnel-коннект, изоляция UDP-источника в локальном SOCKS (sing + xray), совместимость obfs/ssr/providergeo.

### 5.6 Маршрутизация, IP-списки, сканы

- `route/` (16 файлов): профили маршрутов, правила (`RouteRule.kt`, 747 строк), наборы правил (`RuleSets`, `RuleSetCatalog`), DNS-настройки маршрута, шаринг/копирование, «провайдерская» маршрутизация (`ProviderRouting`, `ProviderRouteProfiles`), гео-ассеты (`ProviderGeoAssets`, `XrayGeoAssets`, `GeoAssetScheduler`).
- Готовые профили — в `vendor/routeprofiles/profile/*` (Bypass/Profile Russia, Iran, China, Antizapret, Refilter…), стейджатся `scripts/stage_assets.py` в `assets/routeprofiles/`. Сверху — рантайм-копия `filesDir/routeprofiles`, которую по кнопке «Обновить список репозиториев» (и не чаще раза в 10 минут перед обновлением remote-профиля) заполняет `RouteRepo.refresh()` через `ruleset_mirror`; она перекрывает снапшот файл за файлом, поэтому по умолчанию приложение по-прежнему ничего не скачивает.
- IP-списки и сканы (`scan/`, 2 423 строки): модели и парсер списков (CIDR, диапазоны, домены), репозитории с поколениями (generation-safe транзакции), URL-обновление списков через WorkManager (`IpListUpdater`), `IpScanRunner` — возобновляемые TCP/DNS-пробы пачками по 128 через защищённый физический выход ядра, `IpScanProbe` (контракт запросов в ядро), UI `IpListsActivity`/`IpScansActivity` (создать, обновить, пауза/возобновление, порог находок, удаление).

### 5.7 Тесты и замеры

`bg/test/*` (15 файлов) за AIDL `ICoreService.startTest`: `TestEngine` (одна сессия за раз, `Mutex`, эксклюзивные проходы), `UrlTestRunner` (независимые URL-пробы), `SpeedTestRunner`, `IpTestRunner`, `ServiceTestRunner` (проверка сервисов с причинами сбоев DNS/TLS), `ChainStepRunner` (пошаговый тест цепочки с колбэком в UI), `TestProbe`, `PreparedTransportProbe`, уведомление о прогрессе. UI — `ui/test/*` (панель тестов, гистограмма, спарклайны, чарты скорости).

Авто-выбор (`bg/autoselector/*`): планировщик `AutoSelectorPlanner` + рантайм (`AutoSelectorRuntime`) — ранжирование до старта, пин/авто/перепроверка на живом ядре, монитор статуса, рестарт после обновления подписки, «истощённый пул» → перестройка.

### 5.8 Обновление приложения

`update/AppUpdates.kt`: документ `update.json` (`version` + произвольные ключи-ссылки), прямой запрос → Яндекс → GitLab-зеркало; кэш в prefs, сеть не чаще раза в 3 часа (`checkDue`), найденная версия предлагается при следующих запусках офлайн; `ui/UpdatesSheet.kt` — экран и окно при запуске, «Пропустить» ничего не запоминает (по документации `docs/guide.md`).

---

## 6. Данные

- `database/SagerDatabase.kt`: Room v20, 9 сущностей (группы, профили, профили маршрутов, правила, настройки, маркеры, IP-список, записи списка, IP-скан), мультипроцессная инвалидация (`enableMultiInstanceInvalidation`) и собственный `SupportSQLiteOpenHelper` с фабрикой.
- Миграции: авто 8→9, 12→13, 13→14, 14→15; ручные 9→10, 10→11, 11→12, 15→16, 16→17, 17→18, 18→19, 19→20 (последняя — таблицы IP-списков/сканов).
- Настройки: `SettingsRegistry` — 169 декларативных ключей с типом, дефолтом и валидацией (`decode` отвергает мусор → дефолт); `DataStore` — 156 делегатов `by SettingsRegistry` плюс 49 «ручных» обращений к хранилищу. Скрипт `scripts/check_settings_keys.py` проходит: «Every settings key is in its layout».
- Бэкапы: `database/backup/*` — десктопный формат `.rwlbackup`/`.thrbackup` (`RwlBackup`, `DesktopSchema`, `SqlRows`), экспорт/восстановление с загрузкой IP-списков, WebDAV (`WebDavBackup`, `WebDAVSettingsActivity`).

---

## 7. UI/UX

- `MainActivity` (1017 строк) — drawer + `ToolbarFragment`-стек с кастомными анимациями (`MobileScreenMotion`, `res/anim/*`), «двойной back», TV-режим (`SagerNet.isTv`, `TvControls`), поиск, намертво «спрятанные» входы (например, «Логи» в настройках после пятисекундного нажатия на заголовок).
- Главный экран — `MobileHomeFragment` (2342 строки): карточка лицензии/подписки, список серверов с флагами, свайпы, быстрые действия, меню группы, этапы подключения carrier, drag-and-drop (`MobileGroupDrag`), редактор раскладки (`MobileLayoutEditorActivity` с константами `SHOW_GROUP_HEADER/SHOW_GROUP_CHIP/SHOW_ADD`).
- Настройки — `ui/settings/*` (17 файлов: общие, сеть/TUN, DNS и DNS-правила, маршрутизация, подписки, WARP, Xray Geo, диагностика, LAN-sharing), редакторы профилей — 34 файла `ui/profile/*` (≈30 экранов) за одним роутером `ProfileSettingsRouter`.
- Виджеты и плитка: `appwidget/*` (Status/Toggle, действия, `Widgets.push`, восстановление «Connected» после убитого процесса) + `TileService`.
- Онбординг: `OnboardingPermissionsActivity` (разрешения уведомлений/батареи), `FirstStartPrompts`, уведомление «первое подключение дольше обычного» (`firstConnectNoticeShown`).

---

## 8. Сборка и релиз

`.github/workflows/build.yml` (359 строк, только `workflow_dispatch`):

| Job | Что делает |
|---|---|
| `core` (`target != keygen`) | вендорное дерево → `prepare_mobile_core.py` (пины зависимостей) → патч auto-selection/TUN → Go 1.27.2 → кэш модулей → `patch_mobile_*.py` → оверлей REALITY → NDK → gomobile → проверка протоколов (`go list -deps`) → **сборка AAR** → Go-регрессии → генерация схемы → проверки артефакта (`javap` ищет `fetchThroughProxy`, `resolveDomains`, `validateGeoFile`; AAR обязан содержать `jni/arm64-v8a/librawline.so`) → upload `core-aar` |
| `apk` | скачать `core-aar` → **`scripts/stage_assets.py`** → скачать sing-box-dashboard (пин `d77c2f01…`) + `buildScript/dashboard_css.py` → JDK 17 → Gradle cache → `scripts/ci_signing_key.sh` → `assembleOssRelease` (`-PrawlineAbis=arm64-v8a`, опционально `-Pminify=true`) → upload `vitamin-vpn-<type>` |
| `keygen` | JDK → подпись → `:keygen:assembleRelease` → `vitamin-keygen-<type>` |

Версия: `versionCode = VERSION_CODE * 1000 + build` (в CI build=0), имя — `VERSION_NAME` (+`-pre.N` для preview-канала `-Prawline.channel`). Подпись: секреты `SIGNING_KEYSTORE_B64/STORE_PASSWORD/KEY_ALIAS/KEY_PASSWORD`, иначе — ключ из `signing/signing.properties` (v1+v2+v3+v4), иначе release без подписи. Имя файла — `VitaminVpn-<versionName>-<abi>.apk`.

Второй workflow `mirror-assets.yml` — ручное зеркалирование нативных ассетов апстрима в свой релиз `assets-v1` с двойной проверкой sha256 (скачали → залили → скачали обратно и сверили).

---

## 9. Синхронизация с апстримом

`.sync/rawline-sync-state.json` (schema 1, `updated_at` 2026-12-03) — реестр переносов из `ttrroyy/RawlineMobile@rawline-1.2.9` и `ttrroyy/Rawline@dev`:

- проверенные SHA: RawlineMobile `91e83d7…` (179 коммитов от нашей базы), Rawline `5ef3195…` (24 коммита);
- записи `U001…U041` со статусами `migrated/pending/rejected` и `note` о реально сделанном;
- **осознанно исключено**: VK/MAX-аккаунты, MRTT, FreeTurn qWDTT, WDTT Plus, CSQTT, деплой серверов/панель, hash-check, root-режим, десктопная часть ядра; центр обновлений был отложен, но уже реализован (`update/AppUpdates.kt`);
- **открыто**: `U011` (пины MasterDnsVPN 7198b45b и новый LAN-bypass olcRTC — ждут пересборки архива), `U040` (WARP-специфичные пробы и проверка линковки AAR для сканов; `pending`).

Документация: `docs/guide.md` (286 строк — «где что менять» для владельца сборки: версия, секреты, `update.json`, подпись), `docs/rawline-sync-task.md` (промт-методика синхронизации), `docs/rawline-sync-1.1.9-analysis.md`, `docs/android-localhost-audit.md` (разбор сценариев VLESS-SOCKS5/happ: почему генератор не открывает анонимные слушатели и как это проверяется тестами), чек-листы релизов 2.3/2.4.

---

## 10. Качество кода: сильные стороны и найденные проблемы

### Сильные стороны

- **Плотная доказательная база в комментариях**: почти каждое нетривиальное решение ссылается на исходник десктопа (`GroupUpdater.cpp:465-683`, `generate.cpp:2319-2395`), это делает паритет проверяемым.
- **Многослойная защита процесса**: TUN никогда не остаётся «висящим» (`releasePendingTun`), рестарт не теряет уведомление, остановка ядра вынесена с main-thread, есть трассировка жизненного цикла (`VpnLifecycleTrace`, `ServiceStopTrace`).
- **Безопасность локальных слушателей**: `VpnListenerPolicy` запрещает открытые API/SOCKS без пароля, у мостов случайные креды на каждую генерацию, секреты вычищаются из логов (`CarrierLogRedactor`), есть аудит и тесты.
- **Широкая тестовая база по исходникам** (106 JVM-тестов, включая векторы Happ/Incy, парсеры ссылок, DNS-правила, бэкапы, сканы) и Go-регрессии в CI.
- **Воспроизводимость артефактов**: lock-файлы с sha256, dirhash-проверки патчей, зеркалирование ассетов, генерация схемы ядра в CI.

### Проблемы, найденные при разборе (по приоритету)

**P0 — сборка не пройдёт: отсутствует строковый ресурс.**
`app/src/main/java/tkm/vitamin/vpn/ui/IpListsActivity.kt:123` использует `R.string.iplist_entries_hint`, но такого ключа нет ни в `values/`, ни в одном `values-*` (проверено `grep -r` по всему репозиторию). Это ошибка компиляции Kotlin (unresolved reference), то есть ветка в текущем виде не соберётся. Пропущено при переносе U040 (IP-списки).

**P0/P1 — CI не укладывает нативные транспорты в APK.**
`app/build.gradle.kts:48` добавляет `jniLibs.srcDir("deployment/carriers")`, но:
- каталога `deployment/` в репозитории нет, `.so` в репозитории нет ни одного;
- в `.github/workflows/build.yml` вызывается только `scripts/stage_assets.py` (routeprofiles), а `scripts/stage_native_transports.py` — единственный, кто кладёт `lib*.so` в `deployment/carriers` — **не вызывается нигде** (ни в workflow, ни в других скриптах);
- `scripts/build_carrier_clients.sh`, `build_dns_engines.sh`, `build_sstp.sh`, `build_aivpn.sh`, `build_olcrtc.sh` в CI тоже не запускаются.

Следствие: APK из текущего workflow собирается без `libolcrtc.so`, `libopenflux*.so`, `libdnstun.so`, `libmasterdns.so`, `libcottendns.so`, `libsoar.so`, `libs3bypass.so`, `libaivpn.so`, `libsstp.so` — все WebRTC/DNS-туннельные/S3/AI-VPN/SSTP профили упадут на старте (`CarrierProcess` не найдёт исполняемый файл), хотя остальной клиент (sing-box/Xray) работать будет. Ни один шаг сборки об этом не предупредит: `if-no-files-found: error` стоит только на артефактах.

**P1 — CI не запускает Kotlin-тесты вообще.**
106 юнит-тестов и 7 инструментальных не выполняются: в workflow только `assembleOssRelease`, Go-тесты и проверки артефактов. `lint` (с `warningsAsErrors = true`) тоже не запускается. Итог: любая ошибка компиляции/тестов (см. P0) всплывёт только у владельца при ручном запуске.

**P1 — локализация непоследовательна.**
- `values/strings.xml` — смесь английского (наследие SagerNet) и русского (`activation_*`, `license_*`). Следствия: не-русские локали показывают русский текст экрана активации и карточки лицензии; русская локаль, наоборот, для 101 переводимого ключа (`activation_*`, `license_*`, массивы `mux_*`, `dnstt_*`, `masterdns_*`, `utls_fingerprint_*` и др.) берёт значение из базового файла. Для `activation_*`/`license_*` это безобидно (текст в базе русский), для массивов — значит, что часть подписей в диалогах настроек не переведена.
- `tools/diagnostics/i18n_coverage.py`: **10 474 замечания** по 19 локалям (в основном отсутствующие `*-entry_value` массивы: `mux_mode_entry`, `utls_fingerprint_entry`, `tun_stack_entries` и т. п.), плюс «лишние» ключи в локалях, которых нет в базе.
- Пустой результат `scripts/check_settings_keys.py` — хороший знак: все ключи настроек присутствуют в layout.

**P2 — крупные монолиты и дублирование.**
`outbound/common/XrayStreamSetting.kt` — 2 714 строк; `ui/MobileHomeFragment.kt` — 2 342; `outbound/types/OpenVpn.kt` — 2 044; `outbound/config/ConfigGenerator.kt` — 1 894; `outbound/import/ProfileImport.kt` — 1 440; `ui/route/RouteProfileActivity.kt` — 1 027. Логика расчёта маршрутов/подписок размазана по `group/` (31 файл) и `outbound/config/` (18 файлов) с обилием статических `object`-ов — тестировать и рефакторить тяжело, а параллельная работа над файлами почти гарантирует конфликты.

**P2 — манифест.**
Три почти одинаковых intent-filter на `.rwlbackup`/`.thrbackup` (с `content`, `file`, `mimeType application/octet-stream`), заявлены `QUERY_ALL_PACKAGES`, `GET_INSTALLED_APPS`, `ACCESS_BACKGROUND_LOCATION`, `FOREGROUND_SERVICE_SYSTEM_EXEMPTED` — для VPN-клиента объяснимо, но каждый пункт стоит держать под ручным контролем при обновлениях Play-политик. `allowBackup="false"` + `dataExtractionRules`/`fullBackupContent` одновременно — наследие апстрима.

**P2 — релизный процесс.**
- Release **не минифицируется** по умолчанию; `release-r8` — отдельный вход, и то без переименования.
- Подпись может браться из `signing/signing.properties` в самом репозитории (файл в `.gitignore`, но механизм остаётся: у кого есть копия репозитория с ключом — тот подпишет «как релиз»). Для документации это плюс, для безопасности — риск, который стоит проговорить.
- `versionCode` с шагом 1000 и `build=0` в CI: забытый `VERSION_CODE` даёт «приложение не установлено» у пользователей.

**P3 — архитектурные особенности, о которых стоит помнить.**
- Модель лицензии — офлайн-подпись + локальная проверка: её нельзя «обновить», не пересобрав APK, и она принципиально обходится патчем клиента (это признаёт и `AppConfig`, и `SecretStrings`: «не секретность от читающего код, а разница между адресом в открытом виде и закодированным»).
- Зависимость от Яндекс Переводчика как обязательного обходного канала — функционально удобно (обход блокировок), но добавляет сторонний сервис в цепочку загрузки подписки и обновлений и требует поддержки капчи (сделана через WebView).
- Тяжёлое наследие десктопа: `internal/relay`, `internal/rpc`, `pfctl`, `winipcfg` в вендоренном ядре компилируются в AAR-дерево, хотя мобильной сборке не нужны (исключаются тегами, но остаются в дереве).
- `.sync` фиксирует два незакрытых пункта (`U011`, `U040`) — их стоит либо закрыть, либо явно пометить в README.

---

## 11. Что реально проверено инструментами

Окружение: Python 3.11 есть; **JDK, Gradle, Android SDK и Go отсутствуют**, поэтому компиляция, unit-тесты и Go-тесты не запускались (и по правилам репозитория сборки запускает только владелец).

| Проверка | Результат |
|---|---|
| `python3 scripts/check_settings_keys.py` | `Every settings key is in its layout` — ОК |
| `python3 scripts/test_log_redactor_icu.py` | 2 теста — OK |
| `python3 tools/diagnostics/i18n_coverage.py` | 19 локалей, 10 474 замечания (массивы/лишние ключи) |
| Ссылки `R.string/array/plurals` из Kotlin против всех `values*` | 1 отсутствующий ключ: **`iplist_entries_hint`** (P0) |
| Ссылки `R.drawable/layout/menu/xml/anim/font/color` против каталогов `res` | отсутствующих нет (кроме `android.R`/библиотечных `simple_*`) |
| Классы из `AndroidManifest.xml` против исходников | все найдены (включая `VMess/Vless/TrojanSettingsActivity` в `StandardV2RaySettingsActivity.kt` и receiver'ы в `BootReceiver.kt`/`SubscriptionAlarm.kt`) |
| AIDL `ICoreService` (23 метода) против `CoreService` | 28 `override` — все методы AIDL и колбэки реализованы |
| `@string`-ссылки внутри `values*/…xml` | висячих нет |
| Наличие `.so` в репозитории / вызовов `stage_native_transports.py` | **0 файлов, 0 вызовов** (P0/P1) |
| Наличие Java-тулчейна | `java: command not found` → сборка невозможна в этом окружении |
| Git | 1 коммит (`70b2db1`, merge PR), рабочее дерево чистое, ветка `arena/5d02246b-tazevpn` |

---

## 12. Рекомендации по шагам

1. **Починить `iplist_entries_hint`** — добавить строку в `values/strings.xml` (и `values-ru`), например подсказку «Один адрес или CIDR в строке». После этого ветка снова компилируется.
2. **Вернуть нативные транспорты в сборку**: либо добавить шаг `python3 scripts/stage_native_transports.py` в job `apk` (он скачает подписанные архивы из `assets-v1`, сверит sha256 и разложит `.so`), либо запускать `build_*`-скрипты; и добавить проверку, что в APK есть `lib/arm64-v8a/libolcrtc.so` (аналогично проверке `librawline.so` для AAR) — тогда регресс не пройдёт молча.
3. **Добавить в CI `./gradlew testOssReleaseUnitTest` (или `testOssDebugUnitTest`) и хотя бы `lint`** — 106 тестов уже написаны и сейчас не используются как защита.
4. **Привести локализацию к порядку**: решить, какой язык базовый (сейчас базовый файл смешанный), вынести `activation_*`/`license_*`/`iplist_*` в `values-ru`, добавить отсутствующие массивы в локали; включить `i18n_coverage.py` как информационный отчёт в CI.
5. **Закрыть или задокументировать `U011` и `U040`** в `.sync`, чтобы реестр не расходился с кодом.
6. **Технический долг**: распилить `XrayStreamSetting`, `MobileHomeFragment`, `ConfigGenerator`, `ProfileImport` по швам (генерация по секциям, UI по экранам), иначе любая следующая синхронизация с апстримом будет дороже.
7. **Проверить на телефоне** то, что статикой не проверяется: запуск каждого carrier-профиля (после п. 2), WARP в трёх режимах, DNS-туннели, SSTP, IP-скан с возобновлением, поведение при Always-on VPN и после kill процесса.

---

## 13. Карта «с чего начать»

| Нужно | Файл |
|---|---|
| Точка входа приложения | `app/src/main/java/tkm/vitamin/vpn/SagerNet.kt` |
| Все настройки сборки (адреса, публичный ключ) | `app/src/main/java/tkm/vitamin/vpn/config/AppConfig.kt` |
| Главный экран | `ui/MainActivity.kt` + `ui/MobileHomeFragment.kt` |
| Жизненный цикл VPN | `bg/BaseService.kt`, `bg/VpnService.kt`, `bg/proto/BoxInstance.kt` |
| Генерация конфига ядра | `outbound/config/ConfigGenerator.kt` (+ `CoreConfigs`, `RouteManager`) |
| Мост в Go-ядро | `bg/CoreRuntime.kt`, `rawline-core/core/mobile/mobile.go` |
| Нативные транспорты | `bg/carrier/CarrierProcess.kt`, `CarrierPlan.kt`, `carriers/*/main.go` |
| Подписка | `group/SubscriptionLinks.kt`, `SubscriptionRefresh.kt`, `SubscriptionScheduler.kt` |
| Активация | `activation/*`, `license-core/*`, `config/AppConfig.kt` |
| KeyGen | `keygen/src/main/kotlin/tkm/vitamin/keygen/*` |
| Маршрутизация и IP-списки | `route/*`, `scan/*` |
| Сборка/релиз | `.github/workflows/build.yml`, `buildSrc/src/main/kotlin/Helpers.kt`, `nb4a.properties` |
| Инструкция владельцу | `docs/guide.md` |
| Состояние синхронизации | `.sync/rawline-sync-state.json` |

---

### Итог

Проект зрелый и необычно аккуратно документированный для форка: два ядра в одном AAR, 12 нативных транспортов за аутентифицированным loopback-мостом, офлайн-лицензирование с KeyGen, собственная схема доставки подписки (список → Яндекс → GitLab) и очень широкая тестовая база по исходникам.

При этом текущая ветка содержит один блокирующий дефект компиляции (`iplist_entries_hint`), а сборочный конвейер не укладывает нативные транспорты в APK — то есть «как есть» сборка либо не пройдёт, либо даст приложение без половины заявленных протоколов. Оба пункта локальны и чинятся в одном-двух файлах; после них проект выглядит готовым к ручной проверке на устройстве.
