# Анализ изменений Rawline / RawlineMobile: 1.1.8 → 1.1.9

Этап: **только анализ**. Ничего не портировано, файлы приложения и ядра не изменялись, сборки не запускались.

Проверяемые репозитории:

| Репозиторий | Ветка | HEAD на момент анализа | Релиз |
|---|---|---|---|
| `ttrroyy/RawlineMobile` | `dev` | `a8932c646485dba8ae65ecf5b6c1eb0e78e4ad53` (2026-12-05 14:21 UTC) | `rawline-1.1.9` |
| `ttrroyy/Rawline` | `dev` | `5ef3195ac890b4010cfeee659dbcbc75018abc5d` (2026-12-05 14:09 UTC) | `rawline-1.2.3` в разработке (последний тег — `rawline-1.2.2`) |

---

## 1. Точка отсчёта: что у нас есть сейчас (проверено кодом, не по сообщениям коммитов)

Сравнение делалось не «по lock-файлу» (в `native-transports.lock.json` лежат SHA **сборки транспортов** — `8a472e40` / `e5c3c405`, это другой артефакт), а по фактическому содержимому наших файлов:

| Что | Наш снимок | Доказательство |
|---|---|---|
| Приложение | **RawlineMobile 1.1.8** (`a625b71f`) + часть правок 1.1.9 | `RELEASE_NOTES.md` = заметки 1.1.8; `THRONE_AAR_REF=407a68a5` = `coreRef` релиза 1.1.8; 348 файлов из 435 совпадают с 1.1.8 побайтово (после нормализации имени пакета), 7 файлов уже совпадают с 1.1.9 |
| Ядро (вендор `rawline-core/`) | **Rawline 1.2.2** (`2d997689`) | из 1000+ файлов расходятся только `go.mod`, `go.sum` и наличие `third_party/` (наш локальный вендоринг) |
| Сборка AAR | своя: вендоренное ядро + `core-patches/*` через `scripts/patch_mobile_*.py` | `.github/workflows/build.yml`, шаги «Apply mobile patches» |

Уже совпадает с 1.1.9 (переносить не нужно, отмечено для протокола): `outbound/types/Ipsec.kt`, `outbound/types/OpenConnect.kt`, `outbound/config/BuildState.kt`, `outbound/config/GeneratedConfig.kt`, `bg/carrier/NativeCarrier.kt`, `ui/profiles/SubscriptionInfoCard.kt`, `ui/route/RouteProfileActivity.kt`.

Чего у нас нет **никогда не было** (не «пропущено в этот раз», а осознанно отсутствует с момента форка): подсистема VK/MAX-аккаунтов, транспорты MRTT / FreeTurn / qWDTT / WDTT Plus / CSQTT и их серверный деплой — 79 файлов приложения и соответствующие файлы ядра.

**Дельта, которую реально надо рассмотреть: 38 коммитов в RawlineMobile и 24 в Rawline**, из них новых для нас файлов — 18 в приложении + 3 в ядре.

---

## 2. Сводная таблица изменений

Сложность: Н — низкая, С — средняя, В — высокая. Вердикт: ✅ полезно, ❓ требует изучения, ⛔ не нужно.

| ID | Изменение | Сложность | Вердикт |
|---|---|---|---|
| U001 | IPsec/L2TP: доводка до конца (роутер настроек, `sstpRemoteLan`, свежий `ipsec.go`) | Н | ✅ |
| U002 | Готовность Xray перед тестами: `AwaitObservations` + `awaitBox` в DNS-резолвере | Н | ✅ |
| U003 | Мгновенный автовыбор при `tolerance = 0` | С | ❓ |
| U004 | Независимые URL-пробы вместо батчей (пинг заполняется сразу) | Н | ✅ |
| U005 | Этапы подключения carrier в главном экране (`NativeConnectionStatus`) | С | ❓ |
| U006 | Соединения процесса внутри его раскрытой строки | Н–С | ✅ |
| U007 | Мелкие правки UI 1.1.9 (метка задержки, MTU-тест, меню цепочки) | Н | ✅ |
| U008 | Удаление настройки «сворачивать подписку» | Н | ⛔ |
| U009 | `androidx.profileinstaller:1.3.1` | Н | ✅ |
| U010 | Тулчейн сборки: Go 1.27.0 → 1.27.2 | Н | ✅ |
| U011 | Обновление транспортов: MasterDnsVPN `7198b45b`, патч LAN-bypass для olcRTC | С | ✅ частично |
| U012 | Account lab: несколько VK/MAX-аккаунтов | В | ⛔ |
| U013 | MRTT 1.3 / 1.4 / 1.5 (клиент, сервер, admin API, MDTT) | В | ⛔ |
| U014 | FreeTurn 5.0.0, WDTT Plus, qWDTT-bridge на VK-токене | В | ⛔ |
| U015 | Режим хешей (hash-check) для MRTT/CSQTT-ключей | С | ⛔ |
| U016 | Окна VK OAuth/токена + ужесточение правил капчи | С | ❓ (только политика адресов) |
| U017 | Подсистема деплоя серверов (SSH, панель, `jsch`) | В | ⛔ |
| U018 | Транспорт CSQTT (тип, ссылки, epoch) | С | ⛔ |
| U019 | Десктопная часть ядра: `internal/relay`, `internal/rpc`, darwin-правки | — | ⛔ |
| U020 | Переход ядра с локального вендоринга на `throneproj/*`-модули | В | ⛔ (не переносить) |

---

## 3. Подробно по пунктам

### U001. IPsec/L2TP — доводка (✅ полезно, сложность Н)

**Что изменилось в upstream.** IPsec (userspace IKEv2 и L2TP/IPsec через `govpn`) появился в 1.1.9: в ядре — `internal/obfs/ipsec.go` + `ipsec_test.go` и зависимость `github.com/bclswl0827/govpn v0.4.3`; в приложении — профиль `l2tp`/`ikev2`, импорт, `ConfigGenerator`.

**Что у нас.** Работает: `core-patches/obfs/ipsec.go` у нас **идентичен** upstream, `scripts/patch_mobile_obfs.py` тянет `govpn@v0.4.3` и применяет `patch_govpn.py`, регистрация типов в `OutboundFactory.kt` есть.

**Чего не хватает (реальные мелочи, найдены сравнением):**
- `ui/profile/ProfileSettingsRouter.kt` — у нас в нативном списке нет `l2tp` и `ikev2` ⇒ профиль IPsec открывается в старом редакторе настроек;
- `outbound/config/ConfigGenerator.kt` — у нас `sstpRemoteLan = settings.vpnMode && profile.type == "sstp"`, в 1.1.9 — `in listOf("sstp","l2tp","ikev2")` ⇒ для IPsec не работает обход локальной сети;
- upstream 1.1.9 «прибрал» govpn/OpenConnect: удалил `scripts/patch_govpn.py` и `scripts/patch_openconnect.py`, перенеся патчи в оверлей ядра (`aeb5538f`). **Нам это не подходит** — у нас ядро вендорится без этих правок, скрипты нужны.

**Польза:** полноценные IPsec-профили без «полуподдержки». **Риски:** минимальные, две строки в приложении; ядро уже собирается с govpn. **Вердикт:** взять (2 маленькие правки).

---

### U002. Готовность Xray перед тестами (✅ полезно, сложность Н)

**Что изменилось.** Новый `core/internal/xray/observe.go` (+тест): `AwaitObservations()` ждёт (до 5 с) первый health-check балансировщика; вызов добавлен в `core/mobile/test.go` и `internal/rpc/testenv.go`. В `core/internal/xraydns/resolver.go` появился `awaitBox()` — резолвер ждёт появления box (шаг 25 мс, до `lookupTimeout`), а не падает сразу.

**Причина (из комментария upstream):** тест, отправленный сразу после старта, читал EOF, потому что балансировщик ещё ничего не выбрал; неудачный первый lookup оставлял балансировщик без живого outbound до следующего раунда.

**Польза:** меньше ложных «сервер не работает» в тесте задержки и в проверке маршрутов. **Риски:** только задержка старта теста ≤5 с. **Сложность:** низкая — 2 файла + 1 строка в `mobile/test.go`. **Вердикт:** ✅ брать первым.

---

### U003. Мгновенный автовыбор (❓ требует изучения, сложность С)

**Что изменилось.** `core/internal/karing/selector.go`: если `options.Tolerance == 0`, вызывается `urlTest.EnableImmediateSelection()`. В приложении парная правка `ConfigGenerator.kt`: `"tolerance" to if (!selector.prioritized() && !selector.balance) 0 else selector.toleranceMs`.

**Подвох.** `EnableImmediateSelection()` — метод **в форке** `throneproj/sing-box`. В нашем вендоренном `third_party/sing-box` его нет, а `core/sing-box-urltest.patch` (у нас идентичен upstream) его не добавляет: upstream больше не патчит sing-box, а берёт свой модуль.

**Польза:** авто-выбор переключается мгновенно, без окна «tolerance». У нас уже есть своя кнопка «сортировать по задержке» и мгновенное применение сортировки — часть эффекта уже достигнута. **Риски:** правка вендоренного форка → конфликт при следующей синхронизации sing-box. **Вердикт:** ❓ изучить, нужен ли эффект после наших правок; если да — реализовать патчем в `third_party/sing-box`, а не переносом кода.

---

### U004. Независимые URL-пробы (✅ полезно, сложность Н)

**Что изменилось.** `bg/test/UrlTestRunner.kt`: вместо `super.run(regular)` — `runIndependentProbes(regular, MAX_PARALLEL_PROBES, { session.cancelled }) { super.run(listOf(it)) }`. `bg/test/TestProbe.kt`: для URL-теста область тегов берётся на один запрос, а не на весь батч. В ядре — `b81eb966` «Isolate profile latency probes and remove batch completion waits».

**Польза:** задержки появляются в списке сразу по мере измерения, без ожидания последнего сервера в батче; отмена теста освобождает слоты немедленно. **Риски:** больше параллельных сокетов — проверить на слабых устройствах и на мобильной сети. **Вердикт:** ✅ брать.

---

### U005. Этапы подключения carrier в UI (❓ требует изучения, сложность С)

**Что изменилось.** Новые `bg/carrier/NativeConnectionStatus.kt` (Writer + `Snapshot`), enum `NativeConnectionStage { PREPARING, AUTHORIZING, CAPTCHA, WAITING_VK, CONNECTING, CONNECTED, RECONNECTING }` в `NativeTransportHealth.kt`, передача статуса из `bg/proto/BoxInstance.kt` (`CarrierPool.acquire(plan, onStatus=…, onWorkers=…)`), приём в `ui/MobileHomeFragment.kt` через `BroadcastReceiver`. Плюс `NativeProbeStartupGate.kt` (21 строка) — не начинать пробы, пока не готов транспорт.

**Польза для нас:** у нас есть carrier-транспорты (olcRTC, MasterDNS, OpenFlux, DSTT/SSTP и др.), и сейчас этап «подготовка/авторизация» в UI не виден — только «подключение». Индикатор этапов + счётчик воркеров заметно улучшает диагностику зависаний.
Комментарий upstream: «Only public lifecycle markers are kept; URLs, hashes and captcha tokens are never status text» — то есть утечки секретов в статус нет.

**Риски:** этап `WAITING_VK` для нас бессмыслен, набор этапов придётся урезать; `MobileHomeFragment.kt` у нас сильно переработан (свой главный экран), слияние вручную; `NativeTransportHealth` у нас уже правился. **Вердикт:** ❓ изучить усечённый вариант (только этапы + воркеры).

---

### U006. Соединения процесса внутри раскрытой строки (✅ полезно, сложность Н–С)

**Что изменилось.** `ui/CurrentConnectionsFragment.kt` (+43/−9): плоский список соединений заменён группировкой по процессу с раскрытием внутри строки; добавлен `showConnections(rows)` для внешних вызовов; UI-тест `NovemberRegressionTest`.

**Польза:** экран «Соединения» перестаёт быть свалкой при десятках соединений. **Риски:** у нас этот файл расходится с upstream (52 строки), слияние ручное; нужно сохранить наши правки. **Вердикт:** ✅ брать.

---

### U007. Мелкие правки UI 1.1.9 (✅ полезно, сложность Н)

Из 38 коммитов этой группы:
- `43b06ec0` — отдельная метка задержки для активного соединения (в 1.1.9 переименована);
- `eb5400a2` — тест изменённого MTU в настройках подключённого профиля;
- `9d75e51f` — «клиентские фиксы»: `chain_settings_menu.xml` (−2 пункта), `BoxInstance`, `ChainBuilder`, `ConfigGenerator`, `OlcRtc`; часть из них у нас уже есть;
- `4ef901c9` — подпись поля пути сервера OpenConnect («маскировочный секрет»).

**Вердикт:** ✅ брать по мере надобности, каждый пункт самостоятелен.

---

### U008. Удаление настройки «сворачивать подписку» (⛔ не нужно)

`ui/GroupSettingsActivity.kt` (−1 ключ), `res/xml/group_preferences.xml`, `values*/subscription_settings.xml`. У нас `allowCollapse` завязан на нашу собственную логику одиночной подписки (`SubscriptionOptions.allowCollapse`), удаление потребует чистить наш код ради косметики. **Вердикт:** ⛔ не трогать (при желании — отдельной уборкой, не в рамках sync).

---

### U009. `androidx.profileinstaller:1.3.1` (✅ полезно, сложность Н)

Единственное новое изменение зависимостей приложения за весь период (всё остальное — без изменений: Gradle 8.10.2, AGP/Kotlin, Room 2.6.1, okhttp 4.12.0, webkit 1.12.1, snakeyaml 2.5, material 1.8.0). Даёт AOT-профиль при установке → быстрее первый запуск. **Риски:** нет. **Вердикт:** ✅ взять.

---

### U010. Тулчейн сборки (✅ полезно, сложность Н)

- Core/CI: `go-version: '1.27.0'` → **`1.27.2`** (`.github/actions/rawline-core/action.yml`, `ci.yml`);
- FreeTurn собирается на **1.27.4** (`75b842b9`) — нам не нужно, FreeTurn у нас нет;
- ключи кэша шагов carrier переписаны на `scripts/patch_*.py` / `core-patches/*` (glob) — у нас свой кэш, перенос не требуется.

**Вердикт:** ✅ поднять Go в нашем `build.yml` до 1.27.2 (одна строка + проверить, что AAR собирается).

---

### U011. Обновление транспортов (✅ частично, сложность С)

Сравнение `native-transports.lock.json` и `transport-sources.lock.json`:

| Источник | У нас | Upstream dev | Комментарий |
|---|---|---|---|
| olcRTC | `f3ad8fb7` | `f3ad8fb7` | та же ревизия; «0.17.0 / Контур Толк» — это про сборку/провайдеры, не про новый коммит |
| OpenFlux | `f492a1a3` | `f492a1a3` | без изменений |
| CSQTT / VayDNS / Xray-core-fedarisha / slipstream / WDTT-Plus | без изменений | без изменений | — |
| **MasterDnsVPN** | `4052a6b9` | **`7198b45b`** | единственный реальный апгрейд транспорта |
| Архив | `rawline-transports-8a472e40-*` | `rawline-transports-dd1d4611-*` (ядро `75b842b9`) | новый архив содержит qWDTT/MRTT/FreeTurn, которых у нас нет |

Дополнительно `066b4ca9`: «upstream olcRTC с обходом локальной сети» — сборка olcRTC переведена на независимый Android-билд с патчем LAN-bypass; у нас olcRTC собирается своим `scripts/build_olcrtc.sh`.

**Польза:** свежий MasterDNS (исправления движка), проверка нашего патча olcRTC на актуальной сборке. **Риски:** архив upstream нам целиком не подходит (лишние бинарники, лишний размер), а `scripts/build_carrier_clients.sh` у них изменён под новые транспорты — придётся сверять. **Вердикт:** ✅ точечно: обновить ревизию MasterDnsVPN и пересобрать наш архив; полный переход на их архив — нет.

---

### U012. Account lab — несколько VK/MAX-аккаунтов (⛔ не нужно)

18 новых файлов `bg/carrier/*`: `AccountLab`, `MaxAccount`, `TurnAccountHelper`, `VkRelayAccount/Login/OAuth/Requests`, `VkTokenRequest`, `HeadlessCaptcha`, `CsqttEpoch`, `WdttPlus*`; UI: `AccountLabFragment`, `MaxLoginActivity`, `VkRelayActivity`, `VkHashesActivity`, `VkTurnScripts`, `VkTurnPayload`, `CaptchaAutoScripts`, `TransportIpPolicy`; ядро: `internal/relay/accounts.go`, `max.go`, `vk.go`.

Назначение — до 9 VK/MAX-аккаунтов на релейные профили (VK-звонки как транспорт). **Не наш сценарий:** у нас нет релеев через VK/MAX. **Вердикт:** ⛔.

---

### U013. MRTT 1.3 → 1.5 (⛔ не нужно)

`outbound/types/Mrtt.kt`, `bg/carrier/WdttPlus*` в связке, `deploy/Mrtt*`, `ui/MrttDeployJobs`, `ui/MrttServerActivity` (в 1.1.9 удалён, заменён деплоем), ядро `internal/relay/deploy_mrtt.go`. Требует VK-аккаунтов, серверного деплоя и админ-API по SSH. **Вердикт:** ⛔.

---

### U014. FreeTurn 5.0.0 / WDTT Plus / qWDTT-bridge (⛔ не нужно)

`outbound/types/{Freeturn,Qwdtt,WdttPlus}.kt`, `carriers/{freeturn,qwdtt}`, `scripts/build_{freeturn,qwdtt145}.sh`, `ui/{FreeturnClientsActivity,WdttPlus*}`, `deploy_freeturn.go`. Всё построено вокруг VK-токена привязанного аккаунта. **Вердикт:** ⛔.

---

### U015. Режим хешей (hash-check) (⛔ не нужно)

`bg/carrier/{CarrierHashCheck,HashCheckProtocol,NativeHashPolicy}.kt`, `ui/{VkHashesActivity,HashTextPreference}.kt` + блок в `NativeTransportSettingsActivity` (там же ручной/авто выбор источника хешей). Относится к ключам MRTT/CSQTT/WDTT. **Вердикт:** ⛔ (вернуться, если появятся такие профили).

---

### U016. VK OAuth/токен-окна и правила капчи (❓ частично)

`VkRelayOAuth/Login/Requests`, `VkTokenRequest`, доработки `ui/MobileCaptchaController.kt` (доверенный origin, доставка токена, «слот» аккаунта), `CaptionAutoScripts`.
**Что может быть полезно само по себе:** проверка `trustedHttps(origin)` перед выдачей токена в webview и явная политика разрешённых адресов капчи (`CaptchaAddressPolicy`) — это общая гигиена безопасности, не только VK. У нас `CaptchaAddressPolicy` даже строже (есть `allowedFreeTurn` для localhost).
**Вердикт:** ❓ изучить только правила доверенных origin/адресов; остальное ⛔.

---

### U017. Подсистема деплоя серверов (⛔ не нужно)

`deploy/` — 17 файлов (`DeployEngine`, `DeployServer`, `PanelSsh`, `PanelCommands`, `MrttAdmin`, `QwdttAdmin`, `WdttPlus*`, `FreeturnAdmin`), UI `DeployActivity/Editor/List`, `PanelDeployActivity`, `PanelWebActivity`, `ServerActivity`, `QwdttAccessActivity`, новая зависимость `com.github.mwiede:jsch:0.2.16`; ядро `internal/relay/{panel,server_admin,deploy,protocol,vault}.go`. **Вердикт:** ⛔ — у нас пользователь не разворачивает серверы.

---

### U018. Транспорт CSQTT (⛔ не нужно)

`outbound/types/Csqtt.kt`, `outbound/link/CsqttLinks.kt`, `bg/carrier/CsqttEpoch.kt`, схема `csqtt://` в манифесте, обработка HTML-страницы `/sub` в `ProfileImport.kt`. **Вердикт:** ⛔.

---

### U019. Десктопная часть ядра (⛔ не нужно)

`internal/relay/*` (0.4 МБ кода деплоя/панели), `internal/rpc/{extra_processes,urltest,testenv}.go`, `internal/process/process_unix.go` (ограничение групп до 16 для darwin `setgroups`), cronet-замены для `darwin_amd64/arm64`, indirect `gvisor`. Всё это не влияет на Android-AAR, кроме, возможно, `process_unix.go` — но правка чисто macOS. **Вердикт:** ⛔.

---

### U020. Переход ядра на `throneproj/*`-модули (⛔ не переносить)

В апстриме `go.mod` заменяет xray-core, sing-box, sing, utls, wireguard-go на `github.com/throneproj/*` (псевдоверсии). Мы вендорим те же форки локально (`rawline-core/core/third_party/`) и патчим их скриптами — это даёт воспроизводимость сборки и контроль над патчами (включая наш `sing-box-urltest.patch`).
**Вердикт:** ⛔ не переносить. При обновлении ядра сверять версии форков и переносить наши патчи, а не менять способ сборки.

---

## 4. RawlineCore: отдельный разбор

### 4.1 Что реально изменилось в ядре (1.2.2 → dev)

Всего 40 расходящихся файлов; на Android влияют:

| Файл | Суть | ID |
|---|---|---|
| `internal/xray/observe.go` (+тест), `mobile/test.go`, `internal/xraydns/resolver.go` | ожидание готовности box/балансировщика перед тестами | U002 |
| `internal/karing/selector.go` | `EnableImmediateSelection()` при `tolerance = 0` | U003 |
| `internal/obfs/ipsec.go` (+тест), `go.mod` → `govpn v0.4.3` | IPsec в ядре (у нас — патчем) | U001 |
| `internal/relay/{accounts,max,vk,panel,server_admin,deploy*,protocol,vault}.go` | деплой и VK/MAX-аккаунты | U012/U013/U017 |
| `internal/rpc/{extra_processes,urltest,testenv}.go` | десктопный RPC | U019 |
| `internal/process/process_unix.go` (+тест) | darwin `setgroups` ≤16 групп | U019 |
| `internal/relay/olcrtc_install.sh` | установка olcRTC на сервер | U017 |
| `go.mod` | +`govpn`, +`gvisor` (indirect), `go-lzo 0.1.0→0.1.1`, bump `golang.zx2c4.com/wireguard`, cronet-замены для darwin | U001/U010 |

**Важно:** «новые» зависимости из прошлых отчётов (`mihomo 1.19.33`, `bine`, `keyring`, `brotli`, `sftp`, `go-ole`, `gorilla/websocket`) у нас **уже есть** — они пришли с 1.2.2. Новых для нас зависимостей ровно две: **`govpn`** (IPsec, уже подтягивается нашим патч-скриптом) и косвенно **`gvisor`**.

### 4.2 Совместимость версий

| Компонент | У нас | Upstream dev | Вывод |
|---|---|---|---|
| Ядро (исходники) | Rawline `2d997689` (1.2.2) | `5ef3195a` | расхождение 24 коммита, из них для Android значимы 3 (U001–U003) |
| `coreRef` для AAR | `407a68a5` (1.1.8) | `75b842b9` | у нас AAR собирается из вендора, но `BuildConfig.THORNE_CORE_REF` надо будет обновить при синхронизации |
| Go (`go.mod`) | `go 1.27` | `go 1.27` | совместимо |
| Go в CI | 1.27.0 | 1.27.2 (ядро/gomobile), 1.27.4 (FreeTurn) | поднять до 1.27.2 |
| Форки sing-box / sing / xray / utls / wireguard | локальный `third_party` | `throneproj/*` псевдоверсии | **рассинхронизация методов** (см. U003): в их форке sing-box есть метод, которого нет в нашем |
| gomobile | `v0.1.13` | `v0.1.13` | без изменений |
| NDK | 28.2.13676358 | 28.2.13676358 | без изменений |
| Java / AGP / Gradle | 17 / без изм. / 8.10.2 | то же | без изменений |
| Транспорты (архив) | `8a472e40` | `dd1d4611` | см. U011 |
| Зависимости приложения | — | `profileinstaller:1.3.1`, `jsch:0.2.16` (только для деплоя) | взять только `profileinstaller` |

**Главный риск совместимости** — не версии как таковые, а то, что upstream теперь собирает приложение **без** патч-скриптов (`patch_govpn.py`/`patch_openconnect.py` удалены, патчи ушли в оверлей ядра) и **с** своим форком sing-box. Если механически переносить их `go.mod`/скрипты, наша сборка AAR сломается. Правильный путь: оставить наш вендоринг, переносить только исходники (U001–U003) и, где нужно, дописывать патчи в `third_party`.

---

## 5. Рекомендации

**Взять в первую очередь (низкий риск, ощутимая польза):**
1. **U002** — ожидание готовности Xray (2 файла ядра + 1 строка).
2. **U004** — независимые URL-пробы.
3. **U001** — доводка IPsec (2 строки в приложении).
4. **U009** — `profileinstaller`.
5. **U010** — Go 1.27.2 в нашем CI.

**Взять следом (UI):** U006 (соединения по процессам), U007 (мелкие правки).

**Изучить отдельно:** U005 (этапы carrier'а — урезанный вариант), U003 (мгновенный автовыбор — через патч `third_party/sing-box`), U016 (только политика доверенных origin).

**Не переносить:** U012–U015, U017–U019 (подсистемы VK/MAX/MRTT/FreeTurn/деплой/CSQTT и десктопная часть), U020 (смена способа сборки ядра), U008 (косметика, задевает наш код).

**Порядок работ, если одобрите:** ядро (U002 → U003-патч) → приложение (U001 → U004) → сборка (U009/U010) → UI (U006/U007/U005).

---

## 6. Что не проверялось / открытые вопросы

- Не проверялось поведение на устройстве: IPsec-подключение, влияние независимых проб на слабых сетях, стадии carrier'а на реальных olcRTC/MasterDNS-профилях.
- Не сверялся drift переводов (`values*/`): в 1.1.9 менялись только строки настроек подписки (U008) и подписи OpenConnect.
- Список коммитов получен через GitHub API с ограничением 500 на репозиторий; дельта 1.1.8→dev (38/24 коммита) получена через `compare` и полная.

## 7. SHA для протокола

```
RawlineMobile dev:  a8932c646485dba8ae65ecf5b6c1eb0e78e4ad53   (rawline-1.1.9, 2026-12-05)
Rawline       dev:  5ef3195ac890b4010cfeee659dbcbc75018abc5d   (2026-12-05)
Наш снимок:         RawlineMobile a625b71f (1.1.8) + Rawline 2d997689 (1.2.2)
coreRef upstream:   75b842b9     |  наш AAR-ref: 407a68a5
```

Статусы изменений — `.sync/rawline-sync-state.json` (все `pending`, ничего не применялось).
