# AleksOS Launcher: контекст проекта

Общаться с владельцем на русском. Владелец не профессиональный программист, объяснять простыми словами.

## Цель
Android-лаунчер (рабочий стол), где **Android-приложения и Windows-программы живут рядом в одной сетке**.
Телефон остаётся обычным Android: звонки, Telegram и т. д. работают как всегда. Windows-программы
открываются по нажатию на иконку, как обычные приложения. Это НЕ виртуальная машина с Windows.

## Целевое устройство
Motorola Edge 40 Pro: Snapdragon 8 Gen 2 (SM8550), GPU Adreno 740, 12 ГБ ОЗУ, ARM64 (ARMv9), Android.
Adreno 7xx хорошо поддерживается драйвером Turnip (Mesa).

## Архитектура (принятые решения)
- **Лаунчер:** Kotlin, без AndroidX и сторонних библиотек, интерфейс строится в коде (без XML-разметки).
  Activity с категориями HOME + LAUNCHER.
- **Движок Windows (этап 2+):** стек как в Winlator: **Wine** (Windows API) + **Box64/Box86** (или FEX)
  для трансляции x86→ARM64 + **DXVK/VKD3D** (DirectX→Vulkan) + **Turnip** (Vulkan на Adreno),
  Linux-окружение через proot/chroot, X-сервер. Не писать с нуля: брать готовые компоненты, можно
  изучать/заимствовать код Winlator (GPL совместима с нашей лицензией GPL-3.0).
- Движок работает в foreground service (постоянное уведомление), держится «прогретым» для быстрого старта.
- **Каждая Windows-программа должна открываться как отдельная задача Android** (своё окно в «недавних»),
  а не в общем окне Windows, как в Winlator. Это ключевая и самая сложная фича.
- Точка входа в движок: `WindowsEngine.kt` (сейчас заглушка, `isAvailable = false`).

## Оформление (решения владельца)
- Рабочий стол «как Windows, но приспособленный под телефон». Расположение привычное (панель задач,
  меню «Пуск», окна с кнопками свернуть/развернуть/закрыть), но **внешний вид свой** (логотип «A»,
  свои цвета и иконки) — не копировать Windows, чтобы не было проблем с авторскими правами.
- Светлая тема: панель задач и «Пуск» — светлое «стекло»; окна — `AosDialog`, цвета в `Ui.kt`.
- Иконки на столе свободно перетаскиваются (`DesktopGrid.kt`), места хранятся в prefs.
- Всё своё AleksOS хранит в `/sdcard/AleksOS/` (Рабочий стол, Документы, Программы; позже «Диск C» для Wine).
  Рабочий стол = папка `AleksOS/Рабочий стол`: её файлы и папки видны на столе.
- Проводник «Этот телефон» — `ExplorerActivity` (своя задача в «недавних», окно можно уменьшить и
  двигать, свёрнутое показывается на панели задач). Нужен доступ «ко всем файлам».
  В нём есть «Диск C: (Windows)» и «AppData» (журналы и настройки программ Windows лежат в личной папке
  приложения, иначе их не достать); FilesProvider отдаёт файлы диска C: только на чтение; в C:\windows
  нельзя удалять, переименовывать и вырезать.
- Самообновление из GitHub Releases (`Updater.kt`): versionCode = номер сборки Actions.
- «Загрузка как настоящая ОС» (`BootScreen.kt`): экран проверки железа + модули движка с кнопкой BIOS →
  заставка владельца (`res/drawable-nodpi/boot_splash.jpg`) → рабочий стол. По умолчанию только после
  включения телефона (не на каждое «Домой»). BIOS (`BiosView.kt`) — стиль UEFI, настройки движка в
  `SystemSettings.kt`; открывается и из «Пуска». BIOS-железа нет — это не ВМ, это настройки AleksOS.
- Движок (этап 2): основа — Winlator Cmod (MIT, github.com/coffincolors/winlator). Движок ~260 МБ,
  НЕ встраивать в APK: скачивать один раз в личную папку приложения (`files/engine`), запускать
  оттуда (из /sdcard запуск запрещён). `AleksOS` на /sdcard = диск D: для Windows-программ.
  Стандартные программы Wine (Блокнот, WordPad, cmd, Сапёр…) — в «Пуск → Стандартные».
- **targetSdk = 28** (как у Winlator): с targetSdk ≥ 29 SELinux запрещает исполнять файлы из папки
  приложения, а Wine/Box64 живут там. Из-за этого доступ к файлам — обычное разрешение
  READ/WRITE_EXTERNAL_STORAGE (не «доступ ко всем файлам»), окно рисуется под строкой состояния вручную.
- Пакет движка собирает `.github/workflows/engine.yml` (при изменении `engine/VERSION` или вручную) →
  Release `engine-N` (prerelease, не latest!): `aleksos-engine-N.tar.gz` + `engine-N.json` (размер, sha256).
  Установщик — `EngineManager.kt` (докачка, проверка sha256, свой распаковщик tar, сервис с уведомлением).
  Для проверки на эмуляторе адрес пакета подменяется файлом `files/engine-manifest-url.txt` (через `run-as`).
- Этап 2, шаг 2 (✅ 08.11.2026 Блокнот запустился на телефоне, build-15 + engine-2): код Winlator Cmod (ветка `main`, proot-версия!)
  перенесён в `com.winlator.*` (X-сервер, renderer, xconnector, sysvshm) + `app/src/main/cpp`
  (proot, libproot-loader как статическая программа без libc, libwinlator). Окно программы —
  `WineActivity` (своя задача), запуск: proot → box64 → `wine explorer /desktop=shell,WxH <cmd>`.
  `WineRuntime.kt`: диски (C: внутри, D: = /sdcard/AleksOS, Z: = /), env, журнал `files/engine-log.txt`.
  Пакет движка 2: готовый wineprefix в rootfs/home/xuser/.wine, imagefs_patches (libandroid-sysvshm),
  zink, chmod 755 всем файлам (в образе Winlator нет флагов исполнения). «Пуск → Стандартные Windows».
  На эмуляторе x86 proot стартует, но зависает (ptrace под трансляцией ARM) — проверять только на телефоне.
  Несколько программ: в Wine работает `winhandler.exe` (из Winlator), AleksOS шлёт ему команды по UDP
  (`com.winlator.winhandler.WinHandler`, пакет 64 байта, ShellExecuteA в cp1251; длинный путь → своя буква M:…Y:).
  Отдельный процесс Wine на вторую программу не работал.
  ✅ build-24: несколько программ одновременно работают (Блокнот + Сапёр + Редактор реестра).
  Выключение Windows (`WineProcesses.kt`): proot НЕ ставит PTRACE_O_EXITKILL, поэтому после SIGKILL proot
  программы Wine оставались «зомби» (без proot, держали память и порт 7946), а реестр терялся (wineserver
  пишет его раз в 30 с). Теперь: SIGTERM wineserver (flush_registry + exit) → стоп компонентов → SIGKILL всем
  процессам с UID приложения; новый сеанс ждёт закрытия прошлого и добивает остатки. Окно Windows
  закрывается само по списку процессов winhandler (LIST_PROCESSES=4 → GET_PROCESS=5, как в Winlator):
  нет программ (кроме служебных, в т. ч. start.exe — он иногда висит после запуска .bat) 10 с → закрыть;
  закрылась без окна/за секунды → сообщение о сбое.
  Проверка компонентов: CRT VC++ 2008 у Wine своя той же версии 9.0.30729.6161 (установщик её не заменяет) —
  проверяем MFC90 в winsxs; PhysX 9.13 ставит PhysXLoader.dll в Program Files (x86)\NVIDIA Corporation\PhysX\Common
  и дописывает эту папку в PATH (system.reg).
  Разрешение «Авто» — не меньше 800×600 (Wine 9.2 в виртуальном рабочем столе даёт играм только режимы,
  которые помещаются в X-экран); своё разрешение для программы: ☰ → «Разрешение экрана» (prefs по команде).
  Wine Mono — 9.0.0 (её ждёт Wine 9.2, sha как в appwiz.cpl).
  Android 15+ (у владельца Android 16): if_nameindex() → EACCES (SELinux, netlink RTM_GETLINK), nsiproxy.sys
  Wine 9.2 разыменовывает NULL и держит мьютекс → GetAdaptersInfo/UuidCreateSequential висят вечно (Python 3.12+
  «import uuid» → Layerforge на «Загружаю 3D-движок»; startup.log faulthandler: uuid.py:573 → _uuid exec).
  Исправлено в Wine MR 10628; у нас `applyNetworkAdaptersWorkaround`: служба nsiproxy Start=4 при SDK ≥ 35.
  ✅ build-89: Layerforge 1.5.3 загружается до конца («окно открыто, 3D работает»), но главное окно было чёрным:
  «XComposite is not available, using GLXPixmap hack» — OpenGL в окне с дочерними окнами (Qt) Wine рисует
  через GLX-pixmap, а Mesa xlib в pixmap не выводит. В X-сервер добавлен `CompositeExtension` (как в Xorg:
  QueryVersion 0.4, Redirect/UnredirectWindow → флаг `Window.redirected`, такие окна GLRenderer не рисует,
  Wine сам копирует их XCopyArea в окно программы). libXcomposite.so.1 (aarch64) есть в образе, Box64 её
  оборачивает. CopyArea: 24↔32 бит разрешено (BadMatch Wine считает фатальной), прямоугольник обрезается
  и по источнику.
  Установщики: VAG-COM 4.09 запускается (просит Wine Gecko — скачивается кнопкой «Установить»).
  Репак-установщики Inno Setup со скином (isskin.dll) падают: нет MFC42.DLL (в Wine её нет) — нужен будет
  «Компоненты Windows» (✅ сделано: `WindowsComponents.kt`, «Пуск → Компоненты Windows»; наборы DLL
  собирает `.github/workflows/components.yml` → Release components-N; VC++ 2005/2008/2012/2013/2015–2022, Wine Mono, Wine Gecko, PhysX — официальные установщики в Wine (адреса и sha256 как в winetricks), запускаются по очереди одним .bat (`start /wait`); OpenAL Soft — в components-2; кнопка «Установить всё нужное» ставит всё, кроме новых Box64/Mesa). XNA отдельно не ставим: она есть в Wine Mono (FNA). В интерфейсе движок называется «Windows Kernel» (решение владельца).
- Владелец смотрит работу через Remote Control с телефона: кнопки-вопросы и картинки там не видны,
  поэтому вопросы задавать обычным текстом.

## Этапы
1. ✅ Лаунчер: Android-приложения, поиск, плитка «Добавить .exe», Windows-программы с меткой WIN.
2. 🔶 Движок: Wine + Box64 — Блокнот работает, русский есть. Звук (ALSAServerComponent из Winlator → AAudio, реестр Audio=alsa)
   и DXVK/VKD3D (BIOS «DirectX»: DLL в system32/syswow64, оригиналы в windows/aleksos-wine-dlls, WINEDLLOVERRIDES=n,b)
   добавлены, на телефоне не проверены. Осталось: остальные настройки BIOS (память, ядра, версия Windows).
   Box64 0.4.4 (AVX2, нужен новым играм, напр. Vice City Stories): `.github/workflows/box64.yml` собирает
   из исходников в Debian bullseye arm64 (glibc ≤ 2.29; -DARM64=1, т.к. gcc 10 не знает armv9-a для SD8G2) →
   Release box64-0.4.4; ставится из «Компонентов Windows» в usr/local/bin/box64-0.4.4, BIOS «Версия Box64», BOX64_AVX=2.
   ✅ Vice City Stories (VCSNative.exe, OpenGL) запустилась на Box64 0.4.4, но тормозит (AVX2) и кадр виден частично.
   Графика: в пакете ядра Turnip 24.1 + Zink из Mesa 22.2.5 (libGL.so.1.7.0 «xlib» + zink, как в Winlator).
   Adreno 7xx: TU_DEBUG=noconform,sysmem (без sysmem кадр рисуется кусками). BIOS «Вывод кадров»: «Совместимый»
   (по умолчанию) = MESA_VK_WSI_DEBUG=sw, как «DRI3 выкл» в Winlator. Звук: AAudio без low-latency, запас 150 мс.
   Новая Mesa 25.0.7: `.github/workflows/mesa.yml` (bullseye arm64, libdrm 2.4.124 статически, патч libgl-xlib:
   driver_zink + idep_xmlconfig и include zink_public.h в inline_sw_helper.h) → Release mesa-25.0.7; ставится из
   «Компонентов Windows» в usr/lib/aarch64-linux-gnu/aleksos-mesa-25.0.7, BIOS «Графический драйвер» копирует
   её поверх libGL.so.1.7.0 / libvulkan_freedreno.so (оригиналы в aleksos-mesa-orig). Не проверено на телефоне.
   ✅ Mesa 25.0.7 на телефоне: VCS рисует на весь экран (игра сама рисует через Vulkan GE).
   OpenGL-окна с Mesa 25 были чёрными (Layerforge; с ☰ «Программный OpenGL» = softpipe — видно): в обычной Mesa
   zink выводит кадр только через swapchain Vulkan (kopper), а libGL «xlib» его не создаёт → SwapBuffers ничего не
   делает. В Zink 22 из Winlator это доработано (кадр читается и выводится через sw winsys, XShmPutImage).
   Для Mesa 25 то же делает `components/mesa_xlib_zink.py` (mesa.yml): `zink_sw_display` + контекст дисплея
   (`xmesa_get_context`) при SwapBuffers. Пакет: components/MESA = «25.0.7-2» (версия-сборка), Release mesa-25.0.7-2,
   файл `aleksos-mesa-25.0.7/REVISION`; старая сборка без REVISION считается неустановленной → работает Zink 22.
   Звук: ALSA-сервер (AAudio) хрипел — Wine перезапускал поток (prepare) десятки раз в секунду: AAudio без
   быстрого режима (44100 ≠ 48000) брал порции до 240 мс, а запрос большой capacity делал их ещё больше.
   Поэтому BIOS → Графика → «Звук»: PulseAudio (по умолчанию, `PulseAudioComponent`, libpulseaudio.so и др. в
   jniLibs, модули в assets/pulseaudio, реестр Audio=pulse, PULSE_LATENCY_MSEC=60) или ALSA. Журнал пишет строки «Звук:».
   Программы на Qt 6 / PySide6 требуют системную ICU Windows (icuuc.dll/icuin.dll, функции без номера версии) —
   в Wine 9.2 её нет. `.github/workflows/icu.yml`: ICU 76.1 MinGW x86_64 с U_DISABLE_RENAMING → Release icu-76.1
   (только system32: Qt 6 под Windows только 64-бит), компонент «ICU» в «Компонентах Windows».
   ✅ С ICU Layerforge (PySide6) дошёл до окна, дальше падал на «unimplemented function
   mscms.WcsCreateIccProfile» → `WineStubPatches.kt`: при подготовке ядра в DLL Wine (opt/wine/lib/wine/*-windows,
   system32, syswow64) «ловушки» winebuild заменяются на «вернуть 0» (только если там ловушка), как в Wine MR 11138.
   Layerforge висел на «Загружаю 3D-движок»: OpenBLAS (numpy) создаёт поток на ядро → ядро задаёт
   OPENBLAS_NUM_THREADS=1 / OMP_NUM_THREADS=1. Интернет в Wine: в образе /etc/resolv.conf — битая ссылка на
   systemd → `writeDnsConfig` пишет DNS телефона + 8.8.8.8/1.1.1.1. BIOS «Версия Windows» (XP…11) → user.reg
   [Software\\Wine] "Version". BIOS «Журнал Wine: Подробный» = WINEDEBUG +loaddll,+seh.
   Логотип владельца (знак «A» с дорожками): `res/drawable-nodpi/aleksos_mark.png` (рисует `LogoDrawable`,
   грузит `AleksApp`), иконка — адаптивная `ic_launcher.xml` + `ic_launcher_fg.png`. Загрузка: проверка → логотип целиком (`aleksos_logo_full.png`, 2 с) → фото-заставка → стол.
   Экранное игровое управление: `GameControls.kt` (кнопка 🎮 в заголовке окна).
   Журнал ядра пишет строки X-сервера (`XDebug`): размеры окон и PutImage/ShmPutImage — для поиска обрезки кадра.
3. 🔶 Иконки из .exe (`ExeIcon.kt`), ярлыки .lnk (`LnkFile.kt`: LinkInfo и IDList), установка: setup.exe запускается
   как обычная программа, новые ярлыки из «Пуска» Wine (`InstalledPrograms.kt`) сами добавляются на стол.
   Не проверено на телефоне с настоящим установщиком.
4. ⬜ Отдельное окно Android на каждую Windows-программу.
5. ⬜ Интеграция: общие папки телефона как диск D:, общий буфер обмена, «открыть с помощью».
6. ⬜ USB/COM через OTG для диагностики авто.

## Программы, которые владелец хочет запускать
- Игры: GTA Vice City, GTA San Andreas, C&C Generals / Zero Hour, Red Alert, Казаки.
  Старые диски с защитой SecuROM/SafeDisc не работают; лучше GOG/Steam или no-CD версии.
- **Вася Диагност** (диагностика VAG). Нужен драйвер адаптера. План: своя прослойка `ftd2xx.dll`
  внутри Wine, которая передаёт команды в USB-адаптер через Android USB Host API (OTG).
  Реально для KKL-шнуров на FTDI; оригинальные HEX-V2/HEX-CAN с защищённым протоколом, скорее всего, нет.
- Программы с драйверами ядра и античитами в принципе не запустятся, не тратить на них время.

## Сборка и выпуск
- GitHub: `kalibert801-ctrl/Launcher-Android`, лицензия GPL-3.0.
- GitHub Actions (`.github/workflows/build.yml`) собирает APK на каждый push.
  Из ветки `main` APK публикуется в Releases (тег `build-N`), владелец качает его на телефон оттуда.
- Подпись: сборки на GitHub — release (не отладочная) с ключом `app/aleksos-release.keystore` (alias `aleksos`).
  Файл ключа зашифрован, пароль НЕ в репозитории: секрет GitHub `ALEKSOS_KEY_PASSWORD`, на ПК —
  `signing.properties` (в .gitignore). Публиковать пароль нельзя: иначе кто угодно подпишет поддельное
  обновление. Отладочный ключ `app/debug-signing.keystore` (пароль `android`) — только для локальных
  debug-сборок. Переход с отладочной подписи на release потребовал один раз удалить AleksOS.
  Причина перехода: Play Защита помечала отладочную сборку как «вредоносную» (запуск скачанных программ,
  самообновление, targetSdk 28); заодно убрано лишнее MANAGE_EXTERNAL_STORAGE.
- AGP 8.7.3, Kotlin 2.0.21, Gradle 8.14.3, compileSdk/targetSdk 35, minSdk 26, Java 17.
- Локальная сборка: `./gradlew assembleDebug` (нужен Android SDK / Android Studio).
- Папка проекта у владельца: `C:\Users\kalib\OneDrive\Desktop\Launcher-Android` (синхронизируется
  с OneDrive). Если начнутся проблемы со сборкой из-за блокировки файлов, предложить перенос вне OneDrive.
