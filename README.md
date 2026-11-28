# rtx12 — remoteTX12

Kotlin Multiplatform + Compose Multiplatform, проект для диагностики пульта RadioMaster TX12 под Linux.

**Текущий этап:** автоматический поиск TX12 по USB VID/PID и чтение бинарных событий из обнаруженного `/dev/input/js*` и отображение двух стиков, всех обнаруженных осей и кнопок в окне. Никаких управляющих команд дрону не отправляется.

## Структура

- `:core:model` — KMP-модели состояний;
- `:core:joystick` — платформонезависимый контракт `JoystickSource`;
- `:data:joystick-linux` — Linux/JVM чтение `js_event`, декодер, тесты;
- `:feature:joystick` — Compose Multiplatform UI;
- `:apps:transmitter` — Desktop-приложение с живыми показаниями;
- `:apps:receiver` — второе Desktop-приложение, пока заглушка для будущего UDP.

Основа организации: https://github.com/AndreyGomon/weather, но добавлено физическое разделение на Gradle-сабмодули.

## Требования

Ubuntu/Linux, **JDK 17**, Android SDK API 35 (для конфигурации KMP Android-target библиотек), RadioMaster TX12 с USB Joystick Mode. Устройство обнаружено как `1209:4f54 Generic Radiomaster TX12 Joystick` и `/dev/input/js0`.

Команды диагностики:

```bash
lsusb
ls -l /dev/input/js*
sudo apt install joystick
jstest /dev/input/js0
```

## Запуск

В Android Studio откройте корень проекта как Gradle-проект и дождитесь успешного **Gradle Sync**. Это **Desktop JVM**, а не Android application: кнопка Android **Assemble/Run** без выбранной конфигурации не запустит приложение.

В репозитории предусмотрены общие IDE-конфигурации:

- **RTX12 - Transmitter** — запуск `:apps:transmitter:run`;
- **RTX12 - Receiver** — запуск `:apps:receiver:run`.

После `git pull` синхронизируйте Gradle и выберите нужную конфигурацию в верхнем выпадающем меню запуска Android Studio. **Gradle JVM = JDK 21** подходит; Kotlin JVM bytecode target проекта — 17.

Если Android Studio не показывает конфигурации, запустите Gradle-задачу через окно **Gradle** или терминал:


```bash
git clone https://github.com/AndreyGomon/RTX12.git
cd RTX12
chmod +x gradlew
./gradlew :apps:transmitter:run
```

Для второго приложения: `./gradlew :apps:receiver:run`.

Для тестов бинарного декодера: `./gradlew :data:joystick-linux:test`.

Если у пользователя нет доступа на чтение `/dev/input/js0`, проверьте права и соответствующую группу или правила udev. Не запускайте Android Studio от root.

## Автоматическое обнаружение TX12

При запуске Transmitter выполняет **один** поиск (не фоновый мониторинг) устройств `/sys/class/input/js*/device/id/{vendor,product}`. Идентификатор TX12: **1209:4f54**. Для найденного устройства открывается соответствующий `/dev/input/jsN` — это может быть не `js0`, если другие контроллеры уже подключены.

Поле **«Путь вручную (необязательно)»** по умолчанию пустое. При нажатии «Подключиться» с пустым полем устройство снова ищется по VID/PID. Введённый вручную путь (например, `/dev/input/js1`) используется как диагностический обход автопоиска **без проверки VID/PID**. Фактически выбранный путь показывается строкой «Устройство».

Если TX12 отсутствует, будет показан `Error`; после подключения USB можно повторить поиск кнопкой. Автоматическое переподключение после потери USB будет реализовано отдельным этапом.

Для проверки идентификатора вручную:
```bash
for p in /sys/class/input/js*; do
  echo "$p: $(cat "$p/device/id/vendor" 2>/dev/null):$(cat "$p/device/id/product" 2>/dev/null)"
done
```

Тесты обнаружения: `./gradlew :data:joystick-linux:test`.

## Формат Linux Joystick API

Событие занимает ровно 8 байт:

- байты 0–3: время события, unsigned 32-bit, мс;
- байты 4–5: значение, signed 16-bit;
- байт 6: тип: 1 = кнопка, 2 = ось, дополнительный флаг 0x80 = начальное состояние;
- байт 7: номер оси/кнопки.

Источник читает поток последовательно при помощи `DataInputStream.readFully`; декодер использует `ByteOrder.nativeOrder()`. При отключении поток закрывается и чтение останавливается.

Пока сопоставление из предварительного теста: левый стик X=axis3, Y=axis2; правый X=axis0, Y=axis1. Стики не доводились до крайних положений: **калибровка не делалась**, используются сырые значения осей, нормализованные для отрисовки на полный диапазон ±32767.

## Что дальше

Следующий этап — контракт транспортного уровня и UDP/Ethernet sender/receiver, номера пакетов, времена, свежесть сообщений, watchdog/failsafe, тесты для сетевого протокола. Пока проект выполняет только локальную диагностику.

**Ограничение:** сборка и работа с реальным TX12 не проверены автоматически в этой среде. При первом импорте в Android Studio может понадобиться настроенный Android SDK и загрузка Gradle-зависимостей.
