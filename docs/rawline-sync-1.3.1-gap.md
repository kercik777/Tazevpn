# Rawline 1.3.1 → Tazevpn: что перенесено и что осталось

Источник: `github.com/ttrroyy/RawlineMobile`, тег `rawline-1.3.1`. Реестр — `.sync/rawline-sync-state.json`
(60 пунктов: 42 перенесено, 13 отклонено, 5 в ожидании).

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

## Осталось (по приоритету)

1. **U057 MASQUE / U048 / U049**: регион рукопожатия (`handshake_region`), Psiphon-библиотека и путь к ней — требуют
   новых полей и экспортов в закреплённом ядре (gomobile AAR), поэтому ждут пересборки ядра. Подсистема `WarpCheck`
   (проверка WARP через сервер) в наше ядро переносится вместе с ними.
2. **U011** обновление пинов транспортов и **U032** (NetBird/Sudoku) — тоже ждут ядро/вендоринг.

Отклонено осознанно (13): VK/MAX-аккаунты и account transfer, MRTT 1.3–1.5, FreeTurn/WDTT, hash-check,
окна VK OAuth, деплой серверов (SSH/панель), CSQTT, десктопная часть ядра, переход на `throneproj/*`,
центр обновлений приложения, VMess поверх XHTTP, нативная линейка транспортов.
