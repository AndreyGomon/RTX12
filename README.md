# rtx12 — remoteTX12

Kotlin Multiplatform + Compose Multiplatform: диагностика RadioMaster TX12 в USB Joystick Mode. Desktop-приложение работает через LWJGL/GLFW; Android-адаптер принимает стандартные события контроллера. Управляющие команды и UDP-пакеты пока не отправляются.

## Архитектура

| Модуль | Назначение |
| --- | --- |
| `:core:model` | Общие `RcChannels`, `JoystickDevice`, `JoystickState`, нормализация осей |
| `:core:joystick` | `JoystickSource`, общий `JoystickStateStore`, поколения подключений и сброс данных |
| `:data:joystick` | KMP: Android `InputManager` + события Activity; Desktop LWJGL/GLFW |
| `:feature:joystick` | Общий Compose UI: список устройств, оси, кнопки, назначение осей стиков |
| `:apps:transmitter` | Desktop-приложение Linux/Windows, опрос GLFW на основном потоке |
| `:apps:receiver` | Desktop-заглушка будущего сетевого приёмника |
| `:data:joystick-linux` | Отдельный диагностический адаптер `/dev/input/js*`; не входит в зависимости Transmitter |

Поток данных: платформенный ввод → `RcChannels` → `JoystickStateStore.state` → UI. Будущая упаковка пакетов и транспорт будут потребителями этого состояния. Ни общая модель, ни UI не импортируют Android или GLFW; собственный `expect/actual` для выбора источника не нужен — приложение передаёт реализацию интерфейса.

`RcChannels` хранит нормализованные оси `−1…1` и кнопки. Массивы копируются на входе и при выдаче наружу, сравниваются по содержимому: изменение внешнего массива не может незаметно изменить уже опубликованный `StateFlow`. Нормализация не вводит deadzone и не заменяет калибровку. Диапазон `0…1` на Android преобразуется в `−1…1`.

`JoystickState` содержит устройство, каналы, число снимков, время последнего снимка и ошибку. `sampleTimeMs` — монотонное время источника, а не Unix-время; до первого события оно `null`. Отключение, ошибка, потеря устройства и закрытие очищают каналы. `close()` терминален. `StateFlow` представляет последнее состояние: короткие нажатия между опросами/наблюдениями могут быть пропущены.

Общий store не запускает потоки: адаптер сериализует его вызовы. Desktop использует основной JVM-поток, Android — Android main, диагностический Linux-адаптер — собственный lock.

## Desktop: Linux и Windows

1. Подключите TX12 USB-кабелем и выберите на пульте **USB Joystick**.
2. Запустите Transmitter. При старте выполняется автопоиск TX12; любой другой контроллер можно выбрать в списке вручную.
3. Проверьте оси и кнопки. Назначьте X/Y каждого стика в интерфейсе: нумерация зависит от ОС и драйвера. Выбор действует в текущем UI-сеансе и пока не является сохранённым RC-профилем.

GLFW читает все joystick axes/buttons, а не ограниченный набор стандартного gamepad mapping. Автовыбор использует имя с TX12 или известную сигнатуру VID/PID в GUID; GLFW не предоставляет отдельного переносимого VID/PID API. Ручной ID имеет вид `glfw:N`, это текущий слот, а не постоянная идентичность устройства. При исчезновении выбранного устройства данные сбрасываются; для нового подключения нажмите «Подключиться».

Опрос выполняется примерно с частотой 100 Гц. `runBlocking` удерживает цикл GLFW на исходном JVM main thread; `launchApplication` запускает Compose на Swing EDT. UI передаёт команды через очередь. Инициализация, чтение, `glfwPollEvents` и завершение GLFW выполняются одним владельцем. Создавать дополнительное GLFW-окно не требуется. Перенос опроса в `Dispatchers.IO` или Compose `LaunchedEffect` нарушит [потоковые требования GLFW](https://www.glfw.org/docs/3.4/intro_guide.html#thread_safety).

На Linux GLFW использует системные устройства ввода. Root обычно не нужен при корректных ACL/udev, но библиотека не обходит права доступа. Если устройство не видно, проверьте USB Joystick Mode и права пользователя. Не запускайте IDE от root. Подробнее о [joystick API GLFW](https://www.glfw.org/docs/3.4/input_guide.html#joystick).

Сборка выбирает LWJGL natives для Linux/Windows x64/ARM64. Windows и подключение реального TX12 требуют проверки на соответствующем оборудовании; наличие natives не заменяет такую проверку. macOS в этой конфигурации не поддерживается.

## Сборка и запуск

Требуются JDK 17+ и Android SDK API 35: проект конфигурирует Android-target общих библиотек. JVM bytecode target — 17. Версии Kotlin/Compose/AGP остаются в `gradle/libs.versions.toml`; LWJGL закреплён на 3.3.6.

```bash
./gradlew :apps:transmitter:run
./gradlew :apps:receiver:run
```

На Windows используйте `gradlew.bat`. IDE-конфигурации в `.run`: **RTX12 - Transmitter**, **RTX12 - Receiver**. Это Desktop-приложения; исполняемого Android-приложения в репозитории пока нет.

Проверки:

При запуске Transmitter начинает **автоматический поиск и переподключение** (через интервальный мониторинг) устройств `/sys/class/input/js*/device/id/{vendor,product}`. Идентификатор TX12: **1209:4f54**. Для найденного устройства открывается соответствующий `/dev/input/jsN` — это может быть не `js0`, если другие контроллеры уже подключены.

Поле **«Путь вручную (необязательно)»** по умолчанию пустое. При нажатии «Подключиться» с пустым полем устройство снова ищется по VID/PID. Введённый вручную путь (например, `/dev/input/js1`) используется как диагностический обход автопоиска **без проверки VID/PID**. Фактически выбранный путь показывается строкой «Устройство».

Если TX12 отсутствует, источник находится в состоянии `Disconnected` и повторяет поиск каждые **750 мс**. Когда ядро Linux завершит регистрацию USB-устройства, TX12 подключится автоматически. Пока поток открыт, каждые **500 мс** проверяются наличие исходного устройства в sysfs и его идентичность: смена порта, номера `jsN` или переподключение с тем же `jsN` не должны оставлять устаревшее соединение. При потере устройства значения стиков и кнопок сбрасываются; после появления нового экземпляра начинается чтение заново.

Кнопка **«Отключиться»** отменяет и чтение, и фоновый поиск. После неё подключение возобновляется только по кнопке **«Подключиться»**. При ручном вводе пути переподключение сохраняет этот путь, а автоматический поиск по VID/PID не выполняется.

Сейчас используется лёгкий опрос sysfs, без внешней зависимости от libudev. Это не ускоряет низкоуровневую USB-инициализацию и не гарантирует, что закрытие дескриптора прервёт зависший драйверный ввод-вывод. Различать открытый дескриптор и свежесть входных событий будем отдельно в пункте 3.

Для проверки идентификатора вручную:
```bash
./gradlew :core:model:desktopTest :core:joystick:desktopTest :data:joystick:desktopTest :data:joystick-linux:test
./gradlew :data:joystick:compileDebugKotlinAndroid :feature:joystick:compileDebugKotlinAndroid
./gradlew :apps:transmitter:compileKotlin :apps:receiver:compileKotlin
```

Desktop unit-тесты используют подменяемый backend, поэтому не требуют графической сессии или USB-пульта. Нативная проверка GLFW и аппаратная проверка выполняются отдельно.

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

## Следующий этап: общий протокол и UDP

Это проект решения, транспорт ещё не реализован:

- `:core:protocol/commonMain`: собственный версионированный бинарный пакет — magic/version, sequence, время снимка отправителя, число осей/кнопок, оси int16 и битовая маска кнопок. Явно зафиксировать порядок байтов, предельный размер датаграммы и валидацию длины. Такой формат не объявляется совместимым с MAVLink или CRSF.
- `:data:transport/commonMain`: `io.ktor:ktor-network`, `SelectorManager`, UDP sender/receiver. Для текущих Android/JVM targets отдельный `expect/actual` для сокетов не требуется. Не следует переносить это обещание на браузерные targets; API сырых сокетов имеет платформенные ограничения и помечен экспериментальным. См. [Ktor sockets](https://ktor.io/docs/server-sockets.html).
- Отправка последнего валидного снимка отдельным циклом 50–100 Гц. Нельзя привязывать частоту отправки только к `StateFlow.collect`: Android генерирует события при изменениях. Отсутствие движения само по себе не означает потерю соединения.
- Приёмник проверяет sequence и длину, считает свежесть по своему монотонному времени получения, сбрасывает управление при потере связи. Время отправителя не является локальным временем приёмника.
- Сопоставление каналов, инверсия, калибровка и профиль пульта выполняются до упаковки. Выбор осей в диагностическом UI не подменяет такой профиль.
- Для Android host сети понадобится `android.permission.INTERNET`. Адрес/порт и действие при потере связи должны стать явными настройками приложений.

Процент общего кода заранее не фиксируется: общими будут модель, состояние, профиль, протокол, транспорт и UI; платформенными остаются получение HID-событий и жизненный цикл.
