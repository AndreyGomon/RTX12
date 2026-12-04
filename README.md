# rtx12 — remoteTX12

Kotlin Multiplatform + Compose Multiplatform: RadioMaster TX12 в USB Joystick Mode → обнаружение приёмников в локальной сети → команды по UDP. Desktop-приложения работают на Linux/Windows; Android поддерживается библиотеками для интеграции в Activity.

## Архитектура

| Модуль | Назначение |
| --- | --- |
| `:core:model` | Общие `RcChannels`, `JoystickDevice`, `JoystickState`, нормализация осей |
| `:core:joystick` | `JoystickSource`, фасад `GamepadReader`, `JoystickStateStore`, поколения подключений |
| `:data:joystick` | KMP: Android `InputManager` + события Activity; Desktop LWJGL/GLFW |
| `:data:udp` | KMP: протокол, PWM-маппинг, startup gate, discovery, Ktor UDP, failsafe; Android Wi-Fi lock |
| `:feature:joystick` | Общий Compose UI: список устройств, оси, кнопки, назначение осей стиков |
| `:apps:transmitter` | Desktop-приложение Linux/Windows, опрос GLFW на основном потоке |
| `:apps:receiver` | Desktop-приёмник команд, маячки присутствия, индикация failsafe |
| `:data:joystick-linux` | Отдельный диагностический адаптер `/dev/input/js*`; не входит в зависимости Transmitter |

Поток данных: платформенный ввод → атомарный `JoystickState` → `RcMapping` / `TransmitterGate` → `RcPacketCodec` → `UdpTransmitter` → `UdpReceiver.state`. Все этапы после платформенного ввода находятся в `commonMain`. `PeerDiscovery.peers` предоставляет найденные адреса без ручного ввода IP.

`GamepadReader` — общий контракт `connectionState`, `rawInputFlow`, `start/stop/close`; `JoystickGamepadReader` адаптирует существующий `JoystickSource`. `RawControllerState` содержит нормализованные `axes`, маску `switches`, признак `valid` и поколение `session`. Передатчик читает исходный атомарный `JoystickState`, чтобы не смешивать два отдельных Flow. HID уже реализован платформенными адаптерами; дублирующий `expect/actual` ему не нужен. `expect/actual` используется для broadcast-адресов интерфейсов, имени устройства и числового адреса входящей датаграммы без обратного DNS. Android `Context` передаётся явно в `AndroidWifiMulticastLease`.

`JoystickGamepadReader` владеет переданным источником: вызывайте его lifecycle на одном потоке и передайте scope с dispatcher этого потока. `session` соответствует `JoystickState.connectionId`, а `valid` появляется после первого снимка подключённого контроллера. Отмена scope останавливает ввод; `stop()` допускает последующий `start()`, `close()` терминален.

`RcChannels` хранит нормализованные оси `−1…1` и кнопки. Массивы копируются на входе и при выдаче наружу, сравниваются по содержимому: изменение внешнего массива не может незаметно изменить уже опубликованный `StateFlow`. Нормализация не вводит deadzone и не заменяет калибровку. Диапазон `0…1` на Android преобразуется в `−1…1`.

`JoystickState` содержит устройство, каналы, число снимков, время последнего снимка, ошибку и `connectionId`. Поколение меняется при переподключении, даже если наблюдатель пропустил промежуточное отключение. `sampleTimeMs` — монотонное время источника, а не Unix-время; до первого события оно `null`. Отключение, ошибка, потеря устройства и закрытие очищают каналы. `close()` терминален. `StateFlow` представляет последнее состояние: короткие нажатия между опросами/наблюдениями могут быть пропущены.

Общий store не запускает потоки: адаптер сериализует его вызовы. Desktop использует основной JVM-поток, Android — Android main, диагностический Linux-адаптер — собственный lock.

## Desktop: Linux и Windows

1. Подключите TX12 USB-кабелем и выберите на пульте **USB Joystick**.
2. Запустите Transmitter. При старте выполняется автопоиск TX12; любой другой контроллер можно выбрать в списке вручную.
3. Запустите Receiver на другой машине той же подсети (или на этом же компьютере). Он слушает UDP `14550` и объявляет себя на `9999`. Разрешите эти входящие UDP-порты в firewall соответствующего приложения.
4. Выберите найденный приёмник в Transmitter. В «Настроить RC-каналы» проверьте исходные оси, инверсию и канал газа. Профили AETR/TAER предполагают исходные оси `[A, E, T, R, …]`; реальный порядок зависит от прошивки и ОС.
5. Опустите газ до минимума и нажмите «Начать передачу». Передатчик отправляет текущее состояние с номинальной частотой 50 Гц, включая неподвижные стики. Receiver показывает принятые PWM и кнопки.
6. При отключении USB отправка прекращается на ближайшем такте; спустя более 500 мс без допустимых пакетов Receiver очищает команды и показывает FAILSAFE.

Назначения X/Y в диагностических изображениях стиков независимы от RC-маппинга. Настройки пока действуют в текущем сеансе, сохранение профилей не реализовано. Receiver публикует команды в Flow и UI; управление физическими выходами/автопилотом в этот модуль не входит.

GLFW читает все joystick axes/buttons, а не ограниченный набор стандартного gamepad mapping. Автовыбор использует имя с TX12 или известную сигнатуру VID/PID в GUID; GLFW не предоставляет отдельного переносимого VID/PID API. Ручной ID имеет вид `glfw:N`, это текущий слот, а не постоянная идентичность устройства. При исчезновении выбранного устройства данные сбрасываются; для нового подключения нажмите «Подключиться».

Опрос выполняется примерно с частотой 100 Гц. `runBlocking` удерживает цикл GLFW на исходном JVM main thread; `launchApplication` запускает Compose на Swing EDT. UI передаёт команды через очередь. Инициализация, чтение, `glfwPollEvents` и завершение GLFW выполняются одним владельцем. Создавать дополнительное GLFW-окно не требуется. Перенос опроса в `Dispatchers.IO` или Compose `LaunchedEffect` нарушит [потоковые требования GLFW](https://www.glfw.org/docs/3.4/intro_guide.html#thread_safety).

На Linux GLFW использует системные устройства ввода. Root обычно не нужен при корректных ACL/udev, но библиотека не обходит права доступа. Если устройство не видно, проверьте USB Joystick Mode и права пользователя. Не запускайте IDE от root. Подробнее о [joystick API GLFW](https://www.glfw.org/docs/3.4/input_guide.html#joystick).

Сборка выбирает LWJGL natives для Linux/Windows x64/ARM64. Windows и подключение реального TX12 требуют проверки на соответствующем оборудовании; наличие natives не заменяет такую проверку. macOS в этой конфигурации не поддерживается.

## Сборка и запуск

Требуются JDK 17+ и Android SDK API 35: проект конфигурирует Android-target общих библиотек. JVM bytecode target — 17. Версии Kotlin/Compose/AGP остаются в `gradle/libs.versions.toml`; LWJGL закреплён на 3.3.6, Ktor Network — на 3.3.1 (Kotlin 2.2.20 / coroutines 1.10.2, как в проекте).

```bash
./gradlew :apps:transmitter:run
./gradlew :apps:receiver:run
```

На Windows используйте `gradlew.bat`. IDE-конфигурации в `.run`: **RTX12 - Transmitter**, **RTX12 - Receiver**. Это Desktop-приложения; исполняемого Android-приложения в репозитории пока нет.

Проверки:

```bash
./gradlew :core:model:desktopTest :core:joystick:desktopTest :data:joystick:desktopTest :data:joystick-linux:test :data:udp:desktopTest
./gradlew :data:joystick:compileDebugKotlinAndroid :feature:joystick:compileDebugKotlinAndroid :data:udp:compileDebugKotlinAndroid :data:udp:compileCommonMainKotlinMetadata
./gradlew :apps:transmitter:compileKotlin :apps:receiver:compileKotlin
```

HID unit-тесты используют подменяемый backend, поэтому не требуют графической сессии или USB-пульта. UDP-тесты проверяют CRC, счётчик, gate и таймауты, а также реальные сокеты на loopback; тестовые команды не отправляются в LAN. Нативная проверка GLFW и аппаратная проверка выполняются отдельно.

## Интеграция Android

Добавьте `implementation(project(":data:joystick"))` в Android host и создайте `AndroidJoystickSource(this)` в Activity. `InputManager` сообщает об устройствах, а значения доставляет Activity через `MotionEvent` и `KeyEvent`. Делегируйте `dispatch*`, чтобы получить события до Compose/View:

```kotlin
private lateinit var joystick: AndroidJoystickSource
private var resumed = false
private var windowFocused = false

override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    joystick = AndroidJoystickSource(this)
    joystick.onFocusChanged(false)
    joystick.connect()
    // setContent { collect joystick.state/devices and pass them to JoystickScreen }
}

override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean =
    (::joystick.isInitialized && joystick.onGenericMotionEvent(event)) ||
        super.dispatchGenericMotionEvent(event)

override fun dispatchKeyEvent(event: KeyEvent): Boolean =
    (::joystick.isInitialized && joystick.onKeyEvent(event)) || super.dispatchKeyEvent(event)

override fun onResume() {
    super.onResume()
    resumed = true
    updateInputFocus()
}

override fun onPause() {
    resumed = false
    updateInputFocus()
    super.onPause()
}

override fun onWindowFocusChanged(hasFocus: Boolean) {
    super.onWindowFocusChanged(hasFocus)
    windowFocused = hasFocus
    updateInputFocus()
}

private fun updateInputFocus() {
    if (::joystick.isInitialized) joystick.onFocusChanged(resumed && windowFocused)
}

override fun onDestroy() {
    if (::joystick.isInitialized) joystick.close()
    super.onDestroy()
}
```

Адаптер фильтрует выбранное устройство, автоматически ищет VID/PID `1209:4f54`, выдаёт каталог с ID `android:N`, нормализует `MotionRange.min/max` и именует оси/кнопки Android. При потере фокуса каналы очищаются; после возврата нужен новый input event. Android API не позволяет прочитать текущее положение стиков синхронным опросом. События устройств могут восстановить запрошенное соединение; явный `disconnect()` отменяет это желание.

Система обрабатывает HID, поэтому разрешение `UsbManager` не требуется для этого пути. Телефон должен поддерживать подключение USB-контроллера. Основание: [Android controller input](https://developer.android.com/games/sdk/game-controller/controller-input), [InputManager](https://developer.android.com/reference/android/hardware/input/InputManager).

## Диагностический Linux-адаптер

`LinuxJoystickSource` остаётся доступен отдельно для сравнения с `jstest` или диагностики `/dev/input/jsN`. Пустой ID ищет TX12 через sysfs VID/PID, ручной ID — путь к узлу. Он преобразует signed 16-bit оси в общий диапазон, использует общий store и закрываемый `FileChannel`, который прерывает ожидающее чтение. Декодер и sysfs finder не нужны Desktop-приложению и не дублируют его обработку состояния.

## UDP и безопасность команд

`UdpTransmitter.run()`, `PeerDiscovery.runDiscovery()` и `UdpReceiver.run()` — приостанавливаемые циклы: запускайте каждый в собственной дочерней корутине. Отмена или `close()` запускает освобождение сокетов, selector и сетевого lease; дождитесь завершения запущенной корутины (`cancelAndJoin()`), прежде чем переиспользовать порт. Низкоуровневый `UdpTransport.closeAndJoin()` явно ожидает закрытия Ktor-сокета и selector. `close()` терминален. Discovery/Receiver запускаются один раз на экземпляр; для повторного запуска после ошибки создайте новый экземпляр. Ошибки discovery/receiver доступны в `error`, передатчика — в `state.errorMessage`. Передатчик повторяет отправку после сетевой ошибки с задержкой и повторной проверкой газа. Приложения показывают ошибки; после ошибки bind приёмника/обнаружения устраните конфликт порта и перезапустите приложение.

- `RcMapping`: восемь выходных PWM-каналов `1000..2000`, центр `1500`, произвольные исходные оси и инверсия; AETR/TAER. Отсутствующие вспомогательные оси дают `1500`. Отсутствующий канал газа блокирует передачу. Переключатели передаются отдельной маской 32 кнопок.
- До первого валидного кадра и газа `≤1025 PWM` пакеты не отправляются. Смена пульта, RC-маппинга, приёмника, остановка передачи или исчезновение маячков заново закрывает gate. Порог проверяется по **выходному PWM после инверсии и округления**. Это блокировка начала передачи, а не полноценная логика arming автопилота.
- Отсутствие движений не является потерей USB: Android отправляет события при изменениях. Для потери устройства используются системные события/GLFW, а для сетевой связи — время приёма допустимых пакетов.
- Состояние приёмника: `Disconnected` до первого пакета; `Connected` после проверки; `Failsafe`, если нет нового допустимого пакета более `500 мс` либо сокет сломан. Watchdog проверяется каждые `50 мс`. В `Failsafe` и `Disconnected` каналы пусты, `switches=0`; потребитель обязан отключить свои выходы. Нельзя продолжать пользоваться последними PWM.
- Счётчик сравнивается по модульной арифметике UInt: разность `1..0x7fffffff` считается новой. Это корректно обрабатывает rollover, в отличие от буквального `packetId <= lastPacketId`. Повреждённые, повторные и старые пакеты не обновляют watchdog.
- Пока связь активна, приёмник закреплён за парой UDP endpoint + session. Новая сессия/отправитель допускается после таймаута; счётчик новой сессии может снова начинаться с нуля. Последние 32 сменённые сессии отвергаются. CRC и случайный session ID не обеспечивают аутентификацию: протокол рассчитан на доверенную LAN.
- Частоты 50/100 Гц — номинальные, JVM/Android не являются real-time средой. Пропущенные сроки передачи не компенсируются очередью устаревших команд.

### Формат пакета

Собственный бинарный протокол, **38 байт**, big-endian; это не MAVLink/CRSF. В исходное предложение добавлены версия, число каналов и session ID, чтобы отличать перезапуск отправителя от старых пакетов.

| Смещение | Размер | Поле |
| --- | --- | --- |
| 0 | 2 | Magic `AA 55` |
| 2 | 1 | Версия `01` |
| 3 | 1 | Число каналов `08` |
| 4 | 8 | `sessionId`, случайный ULong для запуска передатчика |
| 12 | 4 | `packetId`, UInt |
| 16 | 16 | 8 × uint16 PWM, только `1000..2000` |
| 32 | 4 | 32 бита кнопок |
| 36 | 2 | CRC-16/CCITT-FALSE по байтам 0–35 |

CRC: poly `0x1021`, init `0xffff`, refin/refout false, xorout 0. Контрольная строка `123456789` даёт `0x29b1`. Неверные длина, magic, версия, число каналов, PWM или CRC приводят к отбрасыванию датаграммы.

### Автообнаружение

Receiver начинает рекламу **после успешного bind командного порта**. Каждую секунду он посылает UTF-8 маячок `TX12_BRIDGE_V1|<DeviceName>|<CommandPort>` на UDP `9999`: `255.255.255.255` и IPv4 broadcast-адреса всех активных не-loopback интерфейсов. Адреса пересчитываются на каждом цикле; ошибка одного назначения не мешает остальным. Имя не содержит `|`/управляющих символов, весь маячок не больше 256 байт.

Transmitter берёт IP из адреса отправителя датаграммы, порт — из проверенного маячка. Ключ узла — IP + командный порт. Узлы без маячков более `3500 мс` удаляются (проверка каждые `250 мс`); отправка дополнительно проверяет возраст маячка на каждом такте. Мультиинтерфейсный приёмник может отображаться под несколькими IP — выберите доступный адрес своей подсети.

Broadcast работает в пределах IPv4 broadcast-домена. VPN, client/AP isolation, firewall и маршрутизатор могут его ограничивать. Ktor не снимает эти ограничения. Встроенные приложения используют стандартные порты; библиотека позволяет передать другие порты. На одной машине один слушатель владеет конкретным портом.

[Ktor Network](https://ktor.io/docs/server-sockets.html) используется в `commonMain` для Android/JVM; собственный `expect/actual` для сокетов не требуется. Это утверждение не распространяется на браузерный target.

### Сеть в Android host

Подключите `implementation(project(":data:udp"))`. Манифест библиотеки добавляет:

```xml
<uses-permission android:name="android.permission.INTERNET" />
<uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
<uses-permission android:name="android.permission.ACCESS_WIFI_STATE" />
<uses-permission android:name="android.permission.CHANGE_WIFI_MULTICAST_STATE" />
```

В foreground lifecycle создавайте новые сетевые агенты на каждый запуск. Например, после создания `joystick` в Activity:

```kotlin
lifecycleScope.launch {
    repeatOnLifecycle(Lifecycle.State.RESUMED) {
        val discovery = PeerDiscovery(lease = AndroidWifiMulticastLease(this@MainActivity))
        val transmitter = UdpTransmitter(joystick.state, discovery.peers)
        // Передайте discovery.peers, transmitter.state/settings и методы выбора/старта в UI.
        launch { discovery.runDiscovery() }
        launch { transmitter.run() }
        try {
            awaitCancellation()
        } finally {
            transmitter.close()
            discovery.close()
        }
    }
}
```

Режим приёмника вместо этих двух агентов: создайте `UdpReceiver(lease = AndroidWifiMulticastLease(this@MainActivity))` внутри блока `repeatOnLifecycle` и вызовите `receiver.run()` с `receiver.close()` в `finally`. Для каждого независимо живущего агента нужен свой lease; освобождение выполняется также при неудачном bind. Подключение сетевого слоя не меняет делегирование HID-событий и обработку потери фокуса из примера выше.

[MulticastLock](https://developer.android.com/reference/android/net/wifi/WifiManager.MulticastLock) отключает Wi-Fi-фильтрацию **multicast**, но не гарантирует прохождение broadcast. [CHANGE_WIFI_MULTICAST_STATE](https://developer.android.com/reference/android/Manifest.permission#CHANGE_WIFI_MULTICAST_STATE) — normal permission; runtime-запрос для него не нужен. При повышении target SDK Android host учитывайте [правила доступа к локальной сети](https://developer.android.com/privacy-and-security/local-network-permission): для target ≤36 используется INTERNET; для target ≥37 требуется runtime ACCESS_LOCAL_NETWORK. Эта библиотека собирается с compileSdk 35 и не объявляет permission будущего target.

Удаление HID отслеживается через `InputManager.onInputDeviceRemoved` для выбранного input ID. `UsbManager.ACTION_USB_DEVICE_DETACHED` не дублируется: USB ID и input ID не совпадают, а VID/PID не отличает два одинаковых пульта. Точное событие InputManager уже сбрасывает выбранное соединение и останавливает передачу.

### Права на Linux

GLFW использует устройства ввода ОС и не обходит их права. Проверьте `lsusb`, права `/dev/input/event*` и `getfacl` для узла вашего TX12. Для обычной локальной desktop-сессии можно использовать правило `/etc/udev/rules.d/70-rtx12.rules` (сначала сверьте VID/PID своего пульта):

```udev
SUBSYSTEM=="input", ATTRS{idVendor}=="1209", ATTRS{idProduct}=="4f54", TAG+="uaccess"
```

После `sudo udevadm control --reload-rules` переподключите USB. Для службы без активной локальной сессии настройте отдельную группу и `MODE="0660", GROUP="rtx12"` в правиле только этого устройства. Системная группа `input` тоже может давать доступ, но часто позволяет читать все клавиатуры/мыши; не выдавайте её без необходимости. См. [udev rules](https://www.freedesktop.org/software/systemd/man/latest/udev.html).
