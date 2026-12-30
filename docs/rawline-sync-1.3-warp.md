# Rawline 1.3 → Tazevpn: WARP-сканирование настоящим рукопожатием (U040)

Документ фиксирует перенос блока сканирования WARP из RawlineMobile `rawline-1.3.0`
(`dbf8a857b3ffb2e7b98d071fa2e6995afa525b36`, ядро `cd8326412d31c62a70fb85dfbc2dcd64a3b4bc54`) в это дерево, а также
измеренные блокеры остальных трёх пунктов реестра (U032, U039, U011).

Ничего не собиралось и не запускалось: в рабочем окружении нет ни Go, ни JDK, ни Android SDK/NDK. Всё ниже —
результат статического разбора. `gofmt`/`javac`/`go vet`/юнит-тесты не прогонялись.

## 1. Что было не так

Скан вида «WARP» в нашем дереве (`IpScan.Kind.Warp`) отправлял в ядро обычную TCP-проверку (`tcp.enabled=true`,
порт 443/2408). Это проверка доступности порта, а не рукопожатие WARP: результат ничего не говорил о том, принимает ли
узел **ключи профиля**. В upstream 1.2.7–1.3 для этого есть отдельный путь: `bg/scan/WarpFinderRun.kt` +
`core/internal/scan/warp.go` + пакет `core/internal/warpprobe` (в 1.3.0) — ядро строит настоящее рукопожатие
WireGuard профиля из `wg`/`masque`-эндпоинта.

Проверка «любой UDP-ответ = успех» тоже не годится: ответ должен аутентифицироваться под состояние, созданное нашим
рукопожатием. Именно это и перенесено.

## 2. Что перенесено (готово, но не скомпилировано)

### Ядро (Go)

| Файл | Содержание |
| --- | --- |
| `rawline-core/core/internal/warpprobe/noise.go` | Noise_IKpsk2 инициация WireGuard: 148 байт, `mac1` (keyed BLAKE2s-128 по `blake2s("mac1----" ‖ peer_pub)`), `mac2` = нули, TAI64N-таймстамп, проверка ответа (92 байта): три DH, KDF3 с PSK, расшифровка `encrypted_nothing` под итоговый хеш. Порядок микширования повторяет `third_party/wireguard-go/device/noise-protocol.go`, а не собственную схему. |
| `rawline-core/core/internal/warpprobe/warpprobe.go` | `Identity`/`IdentityJSON` (`privateKey`, `publicKey`, `presharedKey`, `reserved`), строгий разбор ключей (std/raw base64, ровно 32 байта, clamp, вывод публичного ключа из приватного), `Prober.Probe` (по умолчанию 3 попытки, максимум 10, медиана RTT, первая не-таймаутная ошибка), каждый сокет создаётся с переданным `control.Func`. |
| `rawline-core/core/internal/scan/warp.go` | `WARPOptions{Enabled, ConfigJSON, Attempts, Timeout, FallbackPort}`, `warpPlan`, `warpTarget`: порт цели → порт эндпоинта профиля → 2408; результат `Sent/Answered/HandshakeMs`; `answered == 0` — провал с фазой `warp` даже без ошибки. |
| `rawline-core/core/internal/scan/engine.go` | поле `WARP` в `ProbeRequest`, `Result.Sent/Answered/HandshakeMs`, ветка плана: фаза WARP **не** совмещается с dns/icmp/tcp/http (иначе ошибка «the warp handshake phase cannot run together with…»), `PhaseWARP` в `lastPhase`/`anyPhase`. |
| `rawline-core/core/internal/scan/session.go` | константа `PhaseWARP = "warp"`. |
| `rawline-core/core/mobile/scan.go` | `sent`, `answered`, `handshakeMs` в JSON-ответе моста. |

Резервные байты WARP кладутся туда, куда их пишет bind wireguard-go: в байты 1..3 четырёхбайтового поля типа
(`[0x01][r0][r1][r2]`), поэтому `mac1` считается уже по ним — так требует приёмная сторона.

### Приложение (Kotlin)

| Файл | Содержание |
| --- | --- |
| `scan/WarpScanIdentity.kt` (новый) | Идентичность из настроек WARP (`warpPrivateKey`, `warpPublicKey`, `warpReserved`, порт из `warpEp`), `blocker()`: `Masque` — WARP в режиме MASQUE (HTTP/2 или HTTP/3 поверх TLS, не WireGuard), `Missing` — нет ключей/эндпоинта или `reserved` не из трёх байт; короткий SHA-256-дайджест идентичности для отпечатка возобновления. |
| `scan/IpScanProbe.kt` | `WarpSettings` (identity JSON, digest, порт, попытки, таймаут) → поле `warp` запроса; `tcp.enabled` теперь `false` и для WARP-скана; в ответе читаются `sent`/`answered`/`handshakeMs`, задержка результата учитывает `handshakeMs`. |
| `scan/IpScanRunner.kt` | готовит идентичность WARP, отказывает без неё; таймаут по умолчанию 1,5 с, 3 попытки; порт для записей без порта — порт эндпоинта профиля; отпечаток возобновления включает дайджест идентичности (перегенерация профиля не даст «продолжить» старый набор). |
| `ui/IpScansActivity.kt` | вид скана «WARP endpoint · WireGuard handshake»; при создании проверяется `WarpScanIdentity.blocker()` и показывается внятное сообщение вместо создания нерабочего скана. |
| `res/values/strings.xml`, `res/values-ru/strings.xml` | `ipscan_kind_warp_handshake`, `ipscan_warp_missing`, `ipscan_warp_masque`, новый текст `ipscan_tcp_notice`, `ipscan_run` без «TCP». |

Заодно исправлена ошибка компиляции: `ui/IpListsActivity.kt` ссылался на `R.string.iplist_entries_hint`, которой не
было ни в одной локали. Строка добавлена в `values` и `values-ru` (`Entries: CIDR, address or address:port, one per
line`).

### Тесты (написаны, не запускались)

* `internal/warpprobe/noise_test.go`: отказ на битых ключах/`reserved`; инициация 148 байт с `reserved` в байтах 1..3;
  `mac1` пересчитывается и совпадает; приёмная сторона (математика wireguard-go) расшифровывает статический ключ
  ровно профиля и таймстамп; её собственный 92-байтный ответ принимается, а подделанный `encrypted_nothing` или
  чужой `receiver` — нет; реальный UDP-ответчик даёт `Answered=1`, молчащий сокет — `timeout` при `Answered=0`.
* `internal/scan/warp_test.go`: молчащий узел → `FailedPhase=warp`, `error=timeout`, `Sent=2/Answered=0`; пакеты
  «похожие на ответ» успехом не считаются; запись без порта уходит на порт профиля; WARP вместе с TCP — ошибка;
  WARP без идентичности — ошибка.

## 3. Чего в переносе нет и почему

* **Проверка MASQUE-эндпоинтов рукопожатием.** Upstream делает это через `warpmasque.ProbeHandshake` из своего форка
  sing-box (`throneproj/sing-box`). В нашем вендоренном `third_party/sing-box` есть `protocol/warpmasque`, но нет ни
  `ProbeHandshake`, ни `wireguard.ProbeHandshake`; добавлять их — значит править вендоренный форк (у нас это делается
  только оверлеем на сборке) либо тянуть `throneproj/*`, что запрещено. Поэтому MASQUE-профиль честно блокируется в UI.
* **Обфускация AmneziaWG** (junk-пакеты, I1–I5, S1/S2). Рукопожатие уходит обычным WireGuard-потоком; в нашем дереве
  профиль AmneziaWG всё равно пинит стандартные заголовки (`h1..h4 = 1..4`), поэтому байты рукопожатия те же, но
  маскировочные пакеты скан не воспроизводит — это стоит держать в голове при разборе «молчащих» узлов в режиме
  Amnezia.
* **Отдельные порты 500/4500/1701/53** как набор по умолчанию. Порт берётся из записи списка, иначе из эндпоинта
  профиля, иначе 2408. Мультипорт — задача списка (записи `ip:4500` и т.п.), а не скана.

## 4. Контракт моста

Запрос (`ICoreService.scanProbe(sessionId, requestJson)`, тот же AIDL, новых методов нет):

```json
{
  "spec": {"entries": [{"cidr": "162.159.192.0/24", "port": 0}], "defaultPorts": [], "portMode": "merge",
           "maxHostsPerEntry": 0, "shuffle": true, "seed": 123},
  "cursor": 0, "maxTargets": 128,
  "tcp": {"enabled": false, "timeout": 1500000000, "attempts": 1, "fallbackPort": 2408},
  "warp": {"enabled": true, "configJSON": "{\"privateKey\":\"…\",\"publicKey\":\"…\",\"reserved\":[1,2,3]}",
           "attempts": 3, "timeout": 1500000000, "fallbackPort": 2408},
  "concurrency": 64, "spawnInterval": 2000000
}
```

Ответ — на каждый адрес: `address`, `port`, `probePort`, `passed`, `failedPhase` (`"warp"`), `error` (`"timeout"`,
ошибка сокета, `"no handshake answer"`), `sent`, `answered`, `handshakeMs`, `localFailure`. `passed=true` только при
`answered ≥ 1`.

Ключи в `configJSON` — те же, что в `WireGuard`-профиле WARP: приватный ключ устройства, публичный ключ пира
(`engage.cloudflareclient.com`), `reserved` из регистрации.

## 5. Приёмка: что должен сделать владелец сборки

Новых символов gomobile и новых методов AIDL нет: `mobile.Instance.ScanProbe` уже экспортирован и уже входит в AAR,
`ICoreService.scanProbe(String,String)` не менялся. Значит, отдельного шага «прописать мост в AAR» не требуется — нужна
штатная пересборка ядра из этого дерева:

1. Собрать ядро: CI-job `core` (`.github/workflows/build.yml`, `workflow_dispatch`) вызывает
   `rawline-core/script/build_android.sh` с `DEST=$GITHUB_WORKSPACE/app/libs`; локально — тот же скрипт с
   `DEST=<repo>/app/libs` (нужны Go 1.27.x, NDK, gomobile; `app/libs/` в `.gitignore`). Проверка артефакта в CI:
   `app/libs/RawlineCore.aar` существует, внутри `jni/arm64-v8a/librawline.so`.
2. Собрать приложение (job сборки копирует артефакт `core-aar` → `app/libs/RawlineCore.aar`, дальше `assembleRelease`).
3. Проверить вживую: WARP в режиме **WireGuard**, профиль сгенерирован; VPN запущен (скан требует работающего ядра —
   иначе мост отвечает `scan requires a running core instance`, а без физического интерфейса — `ErrNoEgress`).
   Создать список IP с адресами WARP (`162.159.192.0/24` или `engage.cloudflareclient.com`), затем «Новое
   сканирование» → «WARP endpoint · WireGuard handshake» → запустить. В результатах должны появиться только узлы,
   ответившие рукопожатием, с задержкой `handshakeMs`.
4. Проверить отказы: WARP в режиме MASQUE — сообщение о MASQUE и скан не создаётся; без профиля WARP — сообщение о
   неполной идентичности.

Проверить стоит и то, что скан не «светит» трафик в туннель: рукопожатие создаётся с `control.Func` физического
выхода (`scanEgress.Control()`), при отсутствии биндинга скан падает с `no default interface`, а не идёт через TUN.

## 6. Остальные пункты реестра: измеренные блокеры

### U032 — NetBird/Sudoku (Rawline 1.2.9)

* В нашем вендоренном `third_party/sing-box` (v1.15.0-alpha.13, локальный форк) набор протоколов:
  `anytls block bridge cloudflare direct dns dnstt group http hysteria hysteria2 juicity masque masterdns mieru mixed
  naive openconnect openvpn redirect shadowsocks shadowtls snell socks ssh tailscale tor trojan trusttunnel tuic tun
  vless vmess warpmasque wireguard` — **нет** `netbird` и `sudoku`.
* Upstream-модели `outbound/types/{NetBird,Sudoku}.kt` + `ui/profile/{NetBird,Sudoku}SettingsActivity.kt` генерируют
  outbound-типы `netbird`/`sudoku`, т.е. без протокола в ядре они дают нерабочие конфиги — переносить их отдельно
  нельзя (это ровно то, что запрещено: UI без поддержки в ядре).
* Tailscale из того же релиза **уже есть** в дереве: `outbound/types/Tailscale.kt`, `ui/profile/TailscaleSettingsActivity.kt`,
  `outbound/OutboundFactory.kt`, `ConfigGenerator.kt`, `protocol/tailscale` в sing-box и тег `with_tailscale` в
  `rawline-core/script/build_android.sh`.
* Блокер: NetBird требует `sing-netbird` (`throneproj/sing-netbird`), Sudoku — протокол из форка sing-box; и то и другое
  надо вендорить и собирать, а сборку запускает только владелец. Отдельный крупный блок, не «пакетная» правка.

### U039 — root-режим и раздача на hotspot (1.2.7)

Upstream-объём только в ядре: `core/mobile/root_linux.go` 23 672 B, `root_iptables_linux.go` 19 379 B,
`root_rules_linux.go` 18 578 B, `tproxy_linux.go` 14 832 B (плюс `internal/…`), в приложении — `bg/root/RootTunOptions.kt`,
`ui/settings/RootSettingsScreen.kt`, изменения `LanSharingSettingsFragment`, `VpnAppGuard`, `Constants`, ключи
`SettingsRegistry`/`DataStore` и AIDL для root-сессии. В нашем дереве нет ни `root_*.go`/`tproxy_*.go`, ни libsu,
ни `MODE_ROOT`. Это единый lifecycle/security path (su, iptables/nft, TUN от привилегированного процесса, kill-switch
hold/unlock, firewall cleanup): частичный перенос оставил бы висеть root-правила и не маршрутизировал hotspot. Блокер —
объём плюс невозможность проверить на рутированном устройстве здесь.

### U011 — обновление транспортов (olcRTC 0.21.0, MasterDnsVPN 7198b45b)

Измерено в этом проходе:

* Upstream 1.3 собирает olcRTC из `https://github.com/ghostlane-project/olcrtc.git`
  (`script/build_olcrtc.sh`, ревизия `d79316302c56a0515504f28225afb4221bb8a44d`, «Merge PR #101 perf/room-rate»).
  Плюс свой патч `script/olcrtc/patch/hook.py` (VK Teams call) — это исключённое семейство, копировать нельзя.
* Наше дерево хранит **две** разные привязки: `transport-sources.lock.json` — ревизия `f3ad8fb7c0d0…` через локальный
  бандл `https://github.com/kercik777/Tazevpn/releases/download/assets-v1/olcrtc-f3ad8fb7c0d0.bundle`
  (sha256 `c8476fa8…`), а `scripts/build_olcrtc.sh` — ревизию `02ae1fdc…`.
* Совместимость API проверена статически: `git diff 02ae1fd..d793163 -- pkg/olcrtc/client` меняет только тестовые файлы,
  то есть `carriers/olcrtc/main.go` (`client.Config`, `client.New`, `RunWithReady`, `VP8Options`/`SEIOptions`/
  `VideoOptions`) собрался бы без правок; крупный диф (288 файлов, +30 860/−2 919) — внутренности engine/provider.
* Блокер остаётся прежним: чтобы поднять пин, нужен **новый локальный бандл** для новой ревизии (сборка Go+NDK и
  публикация в `assets-v1`), согласованные `transport-sources.lock.json` + `native-transports.lock.json` +
  `scripts/build_olcrtc.sh`, и проверка бандла вашим workflow. Вручную бандлы не создаются, сборку здесь запускать
  нельзя. MasterDnsVPN `7198b45b` — то же самое (нужна пересборка архива транспортов).
