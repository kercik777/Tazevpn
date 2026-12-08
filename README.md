# Tazevpn

Android-клиент VPN на ядрах sing-box и Xray. Производная работа от открытых Android-клиентов SagerNet, NekoBoxForAndroid, ThroneForAndroid и RawlineMobile; распространяется по GPL-3.0 (см. [LICENSE](LICENSE) и [AUTHORS](AUTHORS)).

Помимо стандартных протоколов sing-box и Xray поддерживает olcRTC, OpenFlux, OpenFlux Key, DNSTT, VayDNS, SlipStream, MasterDNS, CottenDNS, Soar, S3 Bypass и обфускацию WireGuard (wg-obfuscator, Phobos, wgobfs) - с подписками, тестом пинга и раздельной маршрутизацией.

## Подписка и активация

- Ссылок на подписку в сборке нет: приложение берёт их из онлайн-списка провайдера (`AppConfig.SUBSCRIPTION_LINKS_URL`: `https://bayram9797.github.io/config/config.json`). Список сначала запрашивается напрямую, а если GitHub не отвечает - через переводчик Яндекса. Список сначала запрашивается напрямую, а если провайдер недоступен - через переводчик Яндекса; удачный ответ сохраняется вместе с версией и используется, когда провайдер молчит. Пока список не получен и подписки в приложении ещё нет, серверов нет вовсе - приложение не показывает подписку, которую провайдер не публиковал. Когда список получен, приложение создаёт группу подписки при первом запуске после активации и скачивает подписку, если в ней ещё нет серверов или пришло время автообновления. Автообновление включено по умолчанию: раз в 60 минут, а если сервер подписки присылает свой интервал - по нему; при каждом запуске приложение проверяет, не пора ли обновиться. Последний успешный ответ подписки сохраняется и используется, когда её сервер недоступен.
- Пока серверов нет, на главном экране видно, что происходит: «Обновляем подписку…» с индикатором, а если подписку получить не удалось - надпись об этом и кнопка «Повторить» (она заново просит и список ссылок).
- Серверы каждой ссылки списка приходят так же: сначала напрямую, а если сервер ссылки не отвечает - через переводчик Яндекса. Когда Яндекс просит проверку, она показывается на экране, а если приложение закрыто - уведомлением в шторке; после проверки обновление продолжается само, без повторного нажатия.
- Первым в списке серверов стоит профиль «Авто-Выбор»: он сам выбирает самый быстрый рабочий сервер подписки. Обновление подписки его не затрагивает, и при сортировке списка он остаётся первым.
- Вторым стоит сервер «WARP» самого приложения: он подключается прямо к Cloudflare и работает, когда серверы подписки лежат. Подписка его не касается - ни обновление, ни переименование, ни сортировка, ни удаление недоступных, - а двигают его только собственные действия из меню ⋮ у строки: «Сгенерировать WARP заново», «Изменить», «Удалить». Идентичность WARP приложение регистрирует само при первом запуске, спросив один раз согласие с условиями Cloudflare; удалённый сервер появляется снова при следующем запуске.
- Другую подписку добавить или изменить нельзя: ни в редакторе групп, ни по ссылке или QR-коду, ни из резервной копии. Группа с чужой ссылкой удаляется при следующем запуске, встроенную подписку удалить нельзя.
- Без действующего ключа приложение показывает только экран активации: код устройства, поле ключа, подсказку, где взять ключ, и контакты администратора (Telegram, IMO, WhatsApp, Gmail). Ключ проверяется локально по публичному ключу `AppConfig.PUBLIC_KEY_BASE64`, сеть не нужна.
- У ключа одна дата - до которой он работает. Срока активации нет: когда бы ключ ни активировали, приложение считает оставшееся время до этой даты, а после неё показывает, что ключ истёк. Ключ на месяцы действует до указанного числа включительно, почасовой - до точного времени.
- Проверки ключа: при запуске приложения, при нажатии «Подключить», при старте VPN-сервиса (виджет, плитка, ярлык, автозапуск), не реже раза в минуту, пока приложение открыто или VPN работает, и в тот момент, когда ключ заканчивается.
- Защита времени: дата и часовой пояс должны стоять в автоматическом режиме, а часы не должны отставать от последнего зафиксированного времени. Иначе приложение и VPN блокируются до исправления.
- На главном экране над списком серверов стоит карточка подписки: сколько осталось, до какой даты, полоса срока и кнопка «Активировать ключ». Новый ключ не прибавляется к текущему, а заменяет его, поэтому перед вводом нового ключа показывается предупреждение; если новый ключ заканчивается раньше текущего, остаётся текущий.
- Ключ и служебные данные хранятся в EncryptedSharedPreferences.

## Настройка перед сборкой

Всё в одном файле: `app/src/main/java/tkm/vitamin/vpn/config/AppConfig.kt`.

| Поле | Что это |
|---|---|
| `SUBSCRIPTION_LINKS_URL` | онлайн-список ссылок подписки (единственный источник ссылок; в сборке их нет) |
| `PUBLIC_KEY_BASE64` | публичный ключ из KeyGen |
| `TELEGRAM_URL`, `IMO_URL`, `WHATSAPP_URL`, `EMAIL` | контакты на экране активации; пока ссылка пустая, кнопка показывает «Ссылка появится позже» |

## KeyGen

Отдельное приложение для выпуска ключей (`keygen/`), собирается тем же workflow (`target: keygen`).

1. Установите KeyGen на своё устройство и нажмите «Сгенерировать новые ключи».
2. «Скопировать публичный ключ» - вставьте в `AppConfig.PUBLIC_KEY_BASE64` и пересоберите приложение.
3. Попросите у пользователя код устройства с экрана активации, введите его в KeyGen, в «Кому» напишите заметку (например, «для мамы») и выберите срок: 1, 3, 6 или 9 часов, 1, 2, 3 или 6 месяцев, год либо произвольное число дней. Нажмите «Выпустить ключ».
4. Отправьте пользователю ключ; он вставляет его на экране активации.

Срок отсчитывается от момента выпуска: месяц от 04.12.2026 - до 04.01.2027 включительно, час от 10:27 - до 11:27. Часы в шапке KeyGen идут в реальном времени: срок ключа считается по ним. «Сохранить всё в файл» выгружает ключи и всю историю выданных ключей, «Загрузить из файла» возвращает их обратно.

Приватный ключ - секрет, которым подписывается каждый выданный ключ. Без него выпускать ключи нельзя, поэтому он нужен и удалять его нельзя; никому не отправляйте его. Публичный ключ в приложении только проверяет подпись. Новые ключи делают уже выданные недействительными, пока приложение не пересобрано с новым публичным ключом.

## Что убрано

Деплой протоколов и управление собственными серверами (панель деплоя, SSH, клиенты, резервные копии) удалены из приложения.

Привязка аккаунта VK и вход в MAX удалены вместе с пунктом «VK и MAX» в настройках. Протоколы MRTT, qWDTT, CSQTT, WDTT Plus и FreeTurn удалены полностью: типы профилей, ссылки, нативные клиенты, проверка хешей звонков и токен. Остались olcRTC, OpenFlux и OpenFlux Key с проверкой Яндекса.

На главном экране скрыты заголовок подписки, чип с её названием и кнопка «+»; действия подписки (обновить, тест, поиск, меню группы) - в быстром меню. Полоса трафика показывается, только если сервер подписки прислал квоту. Скрытое не удалено: за это отвечают константы `MobileHomeLayout.SHOW_GROUP_HEADER`, `SHOW_GROUP_CHIP` и `SHOW_ADD` в `ui/MobileLayoutEditorActivity.kt`.

## Сборка

Сборка только вручную: GitHub Actions - workflow [Build](.github/workflows/build.yml) - Run workflow.

| Параметр | Значения |
|---|---|
| `target` | `all` (приложение и KeyGen), `apk` (только приложение), `keygen` (только KeyGen) |
| `build_type` | `release`, `debug` |
| `sign` | подписать release APK |

Ядро VPN (Go: sing-box, Xray, sing-trusttunnel) собирается в AAR вместе с приложением, отдельной цели для него нет. У приложения один вариант сборки, собирается только `arm64-v8a`.

Готовые файлы - в артефактах запуска: `vitamin-vpn-<type>`, `vitamin-keygen-<type>`, `core-aar`.

Без секретов `SIGNING_KEYSTORE_B64`, `SIGNING_STORE_PASSWORD`, `SIGNING_KEY_ALIAS`, `SIGNING_KEY_PASSWORD` release APK подписывается временным ключом: он устанавливается, но не обновляет APK, подписанный другим ключом. Постоянный ключ хранится в секретах репозитория.

Исходники ядра и его форков лежат в `rawline-core/` (AAR собирает `rawline-core/script/build_android.sh`), профили маршрутизации - в `vendor/routeprofiles/`.

## Протоколы

| Тип | Протоколы |
|---|---|
| Стандартные | VLESS, VMess, Trojan, Shadowsocks, ShadowsocksR, SOCKS, HTTP(S), SSH |
| QUIC | Hysteria, Hysteria2, TUIC, MASQUE |
| VPN | WireGuard, AmneziaWG, OpenVPN, OpenConnect, SSTP |
| Другие прокси | ShadowTLS, NaïveProxy, AnyTLS, Mieru, Snell, Juicity, TrustTunnel |
| WebRTC | olcRTC, OpenFlux, OpenFlux Key |
| DNS-туннели | DNSTT, VayDNS, SlipStream, MasterDNS (и StormDNS), CottenDNS, Soar |
| Обфускация WireGuard | wg-obfuscator (маскировка STUN и MEDIA под видеозвонок), Phobos (STUN, MEDIA, TLS, режим SOCKS5), wgobfs |
| S3-хранилище | S3 Bypass |

Также поддерживаются пользовательские outbound, полные конфиги sing-box и Xray, цепочки прокси и дополнительные ядра.

## Как добавить профиль

Серверы приходят из встроенной подписки; кнопка «+» на главном экране скрыта. В коде она осталась (`MobileHomeLayout.SHOW_ADD`) и добавляет профиль из буфера обмена, по QR-коду, из файла или вручную. Профили попадают в текущую группу; ссылка на подписку не добавляется. Понимает ссылки всех перечисленных протоколов - в том числе `olcrtc://`, `openflux://`, `dnst://`, `slipnet://`, `masterdns://`, `stormdns://`, `cottendns://`, `soar://` и `phobos://`, - а также JSON-конфиги sing-box и Xray (S3 Bypass импортируется из Xray-конфига с outbound `fedarisha`). Обфускатор WireGuard и ключ Phobos задаются и вручную, в редакторе профиля.

## Лицензия

[GPL-3.0](LICENSE). У клиентов сторонних протоколов свои лицензии - они лежат в приложении рядом с бинарниками (`assets/carrier-licenses`).

## Благодарности

- Ядра: [SagerNet/sing-box](https://github.com/SagerNet/sing-box), [XTLS/Xray-core](https://github.com/XTLS/Xray-core), [RawlineCore](https://github.com/ttrroyy/Rawline)
- Основа клиента: [ThroneForAndroid](https://github.com/throneproj/ThroneForAndroid), [NekoBoxForAndroid](https://github.com/MatsuriDayo/NekoBoxForAndroid), [SagerNet](https://github.com/SagerNet/SagerNet)
- WebRTC: [olcRTC](https://github.com/openlibrecommunity/olcrtc), [OpenFlux](https://github.com/p1neappleXpress/OpenFlux), [openflux-server](https://github.com/wlruscfd/openflux-server)
- DNS-туннели: [dnstt](https://www.bamsoftware.com/software/dnstt/), [VayDNS](https://github.com/net2share/vaydns), [slipstream-rust](https://github.com/Mygod/slipstream-rust), [MasterDnsVPN](https://github.com/masterking32/MasterDnsVPN), [CottenDNS](https://github.com/TaJirax/cottenDNS), [Soar](https://github.com/getlantern/soar), [dnst-url-spec](https://github.com/net2share/dnst-url-spec), [SlipNet](https://github.com/anonvector/SlipNet), [WhiteDNS](https://github.com/WhiteDNS/WhiteDNS-Android)
- S3 Bypass и TrustTunnel: [s3-bypass](https://github.com/SpaceNeuroX/s3-bypass), [Xray-core-fedarisha](https://github.com/Fedarisha/Xray-core-fedarisha), [sing-trusttunnel](https://github.com/xchacha20-poly1305/sing-trusttunnel), [TrustTunnelClient](https://github.com/TrustTunnel/TrustTunnelClient)
- SSTP: [SwiftSSTP](https://github.com/alichdrdzn/swiftsstp)
- Обфускация WireGuard: [wg-obfuscator](https://github.com/ClusterM/wg-obfuscator), [Phobos](https://github.com/Ground-Zerro/Phobos), [xt_wgobfs](https://github.com/infinet/xt_wgobfs), [rs-wgobfs](https://github.com/infinet/rs-wgobfs)
- Прочее: [routeprofiles](https://github.com/throneproj/routeprofiles), [sing-box-dashboard](https://github.com/SagerNet/sing-box-dashboard), [flag-icons](https://github.com/lipis/flag-icons), шрифт [Geologica](https://github.com/monokromskriftforlag/geologisk)
