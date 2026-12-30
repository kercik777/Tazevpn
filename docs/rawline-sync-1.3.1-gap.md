# Rawline 1.3.1 → Tazevpn: что перенесено и что осталось

Источник: `github.com/ttrroyy/RawlineMobile`, тег `rawline-1.3.1`. Реестр — `.sync/rawline-sync-state.json`
(59 пунктов: 36 перенесено, 13 отклонено, 10 в ожидании).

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

## Осталось (по приоритету)

1. **U054 Составной тест** (`COMPOUND_TEST_*`, `TestSpec.compound*`, `TestSession.compoundByResult`,
   `CompoundTestDialog`): один прогон URL + скорость + service check. Средний объём, трогает ядро тестов
   приложения (не Go).
2. **U055 IP-списки**: импорт из файлов через SAF, отчёт об импорте, дефолтные (сид) списки.
3. **U056 Xray balancers**: полные конфиги с `routing.balancers` → серверы и цепочки.
4. **U057 MASQUE**: проба HTTP/2 через TCP:443 перед перебором портов 2408/4500/500; регистрация WARP
   по выбранному региону (требует подсистемы `WarpCheck`).
5. **U058 Bundled rule-sets** (`.srs` в assets + шаг CI).
6. **U059 Черновик редактора профиля** при пересоздании процесса.

Отклонено осознанно (13): VK/MAX-аккаунты и account transfer, MRTT 1.3–1.5, FreeTurn/WDTT, hash-check,
окна VK OAuth, деплой серверов (SSH/панель), CSQTT, десктопная часть ядра, переход на `throneproj/*`,
центр обновлений приложения, VMess поверх XHTTP, нативная линейка транспортов.
