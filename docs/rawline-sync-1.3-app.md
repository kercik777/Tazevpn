# Перенос приложения Rawline 1.3 (и 1.2.9) — блок U042–U051

Источник: `github.com/ttrroyy/RawlineMobile`, теги `rawline-1.2.9` (u129) и `rawline-1.3.0`
(`dbf8a857b3ffb2e7b98d071fa2e6995afa525b36`). Сверка пофайловая: diff `u129 → u130` для
`app/src/main/java/io/nekohasekai/sagernet/**` и `app/src/main/res/**`.

Ветка: `arena/5d02246b-tazevpn`. Реестр: `.sync/rawline-sync-state.json` (теперь 51 пункт:
31 перенесено, 13 отклонено, 7 в ожидании).

## Перенесено в этом проходе

| № | Что | Откуда | Файлы Tazevpn | Требует ядро |
|---|-----|--------|---------------|--------------|
| U042 | Раздача VPN по QR-коду | 1.2.9 / 1.3 | `ui/settings/LanSharingSettingsFragment.kt`, `res/xml/settings_tun_combined.xml`, `res/values{,-ru}/sharing.xml` | нет |
| U043 | Адрес сервера в плитке + настройка | 1.3 | `ui/MobileHomeFragment.kt`, `database/DataStore.kt`, `res/xml/settings_appearance.xml`, `res/values{,-ru}/strings.xml` | нет |
| U044 | IP выхода после пинга | 1.3 | `ui/MobileHomeFragment.kt` | нет |
| U045 | Фильтр geoip-rule_set в `dns.rules` | 1.3 | `outbound/config/ConfigGenerator.kt` | нет |
| U046 | Снифинг только UDP/TCP-53 для endpoint-профилей | 1.3 | `outbound/config/ConfigGenerator.kt` | нет |
| U047 | Перезапуск сервиса только при реальном изменении настройки | 1.3 | `ui/settings/SettingsScreenFragment.kt`, `ui/settings/CoreSettingsScreens.kt` | нет |
| U050 | Выбор профиля с поиском и группами + `FirstFrame` | 1.3 | `ui/ProfileSelectActivity.kt`, `ui/FirstFrame.kt` | нет |
| U051 | Размытие подложки диалогов и свайп-снекбара | 1.3 | `ui/ThemedActivity.kt` | нет |

### U042 — раздача VPN по QR

В «Общий доступ (LAN)» появился пункт `sharingQr` → `showShareQr()`:

* если `lanSharingEnabled` выключен — включается, переключатель обновляется, при
  `serviceState.started` вызывается `SagerNet.reloadService()`;
* адрес берётся из первого IPv4 в кэше локальных адресов (`cachedIps`, заполняется в `refresh`),
  порт — `inboundSocksPort`;
* креды добавляются как `Uri.encode(user):Uri.encode(pass)@` при `inboundAuth` или `lanSharingEnabled`;
* ссылка `socks5://…ip:port#<модель>` показывается в `QRCodeDialog` (`zxing-lite` и `QrBitmap`
  уже были в дереве);
* нет адреса — `Toast` со строкой `lan_sharing_no_address`.

Новые строки EN/RU: `lan_sharing_qr`, `lan_sharing_qr_summary`, `lan_sharing_qr_title` (`%1$s:%2$d`).

### U043 — адрес сервера в плитке

`DataStore.showServerAddress` (ключ `showServerAddress`, по умолчанию `true`, хранится в
`configurationStore`). В плитке под названием профиля выводится `profile.displayAddress()`
(11.5 sp, `alpha = 0.85`, одна строка, ellipsize). Переключатель — в «Оформлении»:
`SwitchPreference` с иконкой `ic_mobile_globe` и строкой `show_server_address`. Значение входит в
`tilesKey`, поэтому переключатель перерисовывает список без перезапуска сервиса.

### U044 — IP выхода

После успешного пинга вторая строка результата показывает адрес выхода. `lookupCurrentExitIp()`
опрашивает по очереди `https://ipwho.is/` и `https://ipinfo.io/json` (connect/read 3 с,
`Accept: application/json`), берёт поле `ip`, кэширует на 30 с на текущий профиль, работает в
`Dispatchers.IO`; разбор — своим `JsonInput.parseObject`. Строка живёт 5 с (было 2.5 с) и
обновляется только при подключённом сервисе.

### U045 / U046 — конфигурация ядра

* В `appendDnsRoutingRules` теги `geoip-*` / `geoip:*` больше не попадают в DNS-правило: адресный
  набор не может совпасть с доменом, а sing-box 1.14+ отвергает такие правила как Legacy Address
  Filter Fields и падает на старте. Маршрутные geoip-правила не затронуты.
* При `sniffRouteOnly` и непустых `endpoints` глобальный sniff заменяется двумя узкими
  (`network=udp` и `network=tcp, port=53`), если ни одно правило профиля не требует домена или
  протокола. Помощник `rulesNeedTcpSniff()` рекурсивно смотрит `logical`-правила, учитывает
  `network` (строка или массив), `domain*`, `geosite`, `rule_set`, `client` и `protocol ≠ dns`.

### U047 — перезапуск только при изменении

`reloadOn()`/`checkText()` сравнивают новое значение с текущим (`isChecked`, `value`, `text`), а
слушатель уровня логов вызывает `needRestart()` только при другом значении. Повторный выбор того же
пункта больше не перезапускает сервис.

## Перенесено в этом проходе (Rawline 1.3.0, Android arm64)

| № | Что | Где |
|---|-----|-----|
| U039 | Root mode (`MODE_ROOT`): привилегированный хелпер через libsu, root-тун и TPROXY-захват, port lock, tether/hotspot, скрытие интерфейса и VpnService | ядро `rawline-core/core/mobile/root_*.go`, `tproxy_linux.go`, `redirect*.go`, `platform.go`/`context.go`/`service.go`; приложение `bg/RootTunService.kt`, `bg/root/*`, `ui/settings/{RootSettingsScreen,ServiceModes}.kt`, AIDL `IRootService`/`IAutoRedirect*`, `settings_root.xml`, libsu 6.0.0, манифест |
| U052 | Kill switch: блокирующий туннель на время старта/перезапуска/стопа, удержание уведомления и сервиса, действия `KILL_SWITCH_OFF`/`KILL_SWITCH_RELEASE` | `bg/KillSwitch.kt`, `bg/VpnService.kt`, `bg/BaseService.kt`, `SagerNet`, `Constants`, `settings_general.xml` |

Оба пункта проверяются только на рутированном устройстве (запуск/остановка root-режима, очистка правил, работа kill switch).

## Осталось (pending)

| № | Что | Почему не сейчас |
|---|-----|------------------|
| U048 | MASQUE: Psiphon-регионы (`handshake_region`) и перебор портов 2408/4500/500 | поля `handshake_region` в закреплённом `third_party/sing-box` нет; UI без ядра был бы мёртвым переключателем |
| U049 | `Mobile.setPsiphonBinaryPath(nativeLibraryDir)` в `CoreRuntime` | метода нет в ядре; нужен новый экспорт gomobile и пересборка AAR |
| U011 | olcRTC-бандл | транспорт живёт в исключённом VK/relay-семействе (`internal/relay`, `bg/carrier`, `deploy`): запрет ваш, не технический |
| U032 | NetBird / Sudoku | реализованы только в десктопном C++-ядре (`src/configs/outbounds/netbird.cpp`, `sudoku.cpp`); в мобильном Go-ядре типа нет ни у нас, ни у upstream — редактор создавал бы нерабочий профиль |
| U048 | MASQUE Psiphon-регионы (`handshake_region`) | ядро поднимает внешний процесс `psiphon-tunnel-core`; `script/build_psiphon.sh` собирает его только для Windows/macOS/Linux, Android-артефакта нет |
| U049 | `Mobile.setPsiphonBinaryPath` | указатель на `libpsiphon.so`, которого в APK нет по той же причине |

## Приёмка

Новых символов gomobile и методов AIDL в этом проходе нет, поэтому достаточно штатной сборки:

1. Actions → `build.yml` → `workflow_dispatch` на этой ветке: job `core` собирает AAR, job
   `assemble` собирает APK.
2. Установить APK и проверить вручную:
   * «Общий доступ (LAN)» → «Поделиться VPN по QR-коду»: при выключенной раздаче она включается
     сама, QR читается другим телефоном, ссылка ведёт на `socks5://…`;
   * «Оформление» → «Показывать адрес сервера в его плитке»: адрес появляется/исчезает без
     перезагрузки сервиса;
   * пинг сервера: под числом появляется IP выхода, через ~5 с строка сбрасывается;
   * профиль с WARP-эндпоинтом заходит в сеть (снифинг только UDP/TCP-53), доменные правила
     маршрутизации продолжают срабатывать;
   * повторный выбор того же уровня логов и того же значения в настройках не перезапускает сервис.

## Проверки перед сборкой

* `scripts/check_settings_keys.py` — каждый ключ настроек экрана есть в его layout (14 классов, 120 ключей).
  Скрипт смотрел на прежний путь пакета `io/nekohasekai/sagernet` и проходил вхолостую; путь исправлен на
  `tkm/vitamin/vpn`, теперь проверка реальная.
* Сверка ссылок `@string/`, `@drawable/`, `@array/`, `@xml/` в изменённых ресурсах, отсутствие дублей `app:key`,
  наличие каждого `R.string.*` из изменённых файлов в `values`/`values-ru`, баланс скобок в изменённых Kotlin-файлах.
* Go: у новых файлов ядра проверены импорты (неиспользуемых нет), `golang.org/x/crypto` и `x/sys` уже в `go.mod`,
  `control.Func` совместим с `net.Dialer.Control`, JSON-ключи приложения (`enabled`/`configJSON`/`attempts`/
  `timeout`/`fallbackPort`) совпадают с полями `WARP` в `ProbeRequest` (json сопоставляет имена без учёта регистра).

## Ограничения

Локального тулчейна нет (ни Go, ни JDK, ни Android SDK/NDK), поэтому проверка статическая:
балансы скобок, уникальность строковых ключей, разбор XML, наличие используемых API
(`SettingsStore.boolean`, `PreferenceProxy`, `JsonInput.parseObject`, `ProxyEntity.displayAddress`,
`ic_mobile_globe`, `QRCodeDialog`). Сборка и поведение на устройстве не проверялись.
