# Third-party notices / Сторонние компоненты и лицензии

Проект **Replay & Rollback** (`dev.replayrollback`, jar `replayrollback-*.jar`) распространяется по лицензии **MIT** (© 2026 Replay & Rollback contributors, файл `LICENSE`).

Ниже перечислены сторонние компоненты, которые используются в проекте или входят в состав jar, и условия их лицензий. Полные тексты лицензий приложены в `src/main/resources/assets/replayrollback/licenses/` и в `src/main/resources/assets/replayrollback/fonts/OFL.txt`, а также копируются в jar.

---

## 1. Шрифты Inter — SIL Open Font License 1.1

- Файлы: `src/main/resources/assets/replayrollback/fonts/sans-regular.ttf`, `sans-medium.ttf`, `sans-semibold.ttf`.
- Шрифт **Inter** (The Inter Project Authors, https://github.com/rsms/inter), лицензия **SIL OFL 1.1**.
- Полный текст лицензии: `src/main/resources/assets/replayrollback/fonts/OFL.txt` (входит в jar).

---

## 2. PortAudio (захват звука всего компьютера) — MIT

- Компонент: `src/main/resources/assets/replayrollback/native/win-x64/rr-audio-capture.exe` — вспомогательная программа для захвата звука, который воспроизводится на устройстве вывода Windows (WASAPI loopback): игра, голосовой чат, музыка, браузер. Поддерживает список устройств (`--list`), выбор устройства по имени (`--device <имя>`; аргументы читаются через `CommandLineToArgvW` и переводятся в UTF-8, WAV открывается через `_wfopen`) и откат на устройство по умолчанию.
- Исходники и сборка: `native/rr-audio-capture.cpp`, `native/build-audio-helper.ps1` (воспроизводимая сборка из закреплённого PortAudio 19.8, коммит `628552cae0e9fefc3d035cc86ad93fa7574928cf`, и MinGW-w64 16.2.0 с проверкой SHA-256; см. `native/README.md`); лицензия PortAudio приложена в `native/portaudio-LICENSE.txt` и дублируется в jar: `assets/replayrollback/licenses/portaudio-LICENSE.txt`.
- Что используется: PortAudio (https://github.com/PortAudio/portaudio, лицензия **MIT**) — статически слинкованные функции инициализации, перечисления устройств и WASAPI loopback-ввода (`src/common/*`, `src/os/win/*`, `src/hostapi/wasapi/pa_win_wasapi.c`). Собственный код helper'а: выбор устройства, преобразование float32 → PCM16 48 кГц стерео, запись WAV и остановка по stdin. Oboe/ASIO/DirectSound части PortAudio не собираются (`PA_USE_ASIO=0`, `PA_USE_DS=0`, `PA_USE_WDMKS=0`, `PA_USE_WMME=0`).
- Copyright (c) 1999-2023 Ross Bencina, Phil Burk и участники PortAudio.

---

## 3. Шаблон интерфейса — MIT

- Часть оформления интерфейса (палитра, структура экранов и общие элементы ClickGUI/просмотрщика) основана на собственном MIT-шаблоне автора проекта.
- Copyright (c) 2026 VixoStudio. Текст лицензии: `src/main/resources/assets/replayrollback/licenses/gui-template-LICENSE.txt` (входит в jar).

---

## 4. Прочие зависимости (не встраиваются в jar как код)

- **Fabric Loader** (`net.fabricmc:fabric-loader:0.20.1`) и **Fabric API** (`0.141.7+1.21.11` / `0.138.4+1.21.10`) — Apache License 2.0; обязательный мод Fabric API в рантайме, в jar не встраивается.
- **Minecraft / Mojang mappings / Yarn mappings** — собственность Mojang/Microsoft; jar не содержит ассетов или кода Minecraft.
- **Gradle Wrapper / Fabric Loom** — инструменты сборки (Apache-2.0 / MIT), в артефакт не входят.
- **ffmpeg** — внешняя программа; мод либо использует уже установленный ffmpeg, либо по команде пользователя скачивает портативную сборку в папку конфигов. ffmpeg не распространяется вместе с модом; лицензия зависит от сборки (LGPL/GPL).
- **JDK: `javax.imageio` (JPEG/PNG) и `javax.sound.sampled` (воспроизведение WAV)** — стандартная библиотека Java (не встраивается в jar); используется встроенным просмотрщиком/редактором клипов.

---

## 5. Итог по лицензиям в составе jar

| Компонент | Лицензия | Присутствует в jar |
|---|---|---|
| Код Replay & Rollback (`dev.replayrollback.*`) | MIT (© 2026 Replay & Rollback contributors) | да |
| Шаблон интерфейса (палитра/структура, MIT) | MIT (© 2026 VixoStudio) | да (переработанный код + текст лицензии) |
| Шрифт Inter (`sans-*.ttf`) + `OFL.txt` | SIL OFL 1.1 | да |
| PortAudio (`rr-audio-capture.exe` + лицензия) | MIT | да (исполняемый файл захвата звука + текст лицензии) |
| Fabric API | Apache-2.0 | нет (зависимость) |
| ffmpeg | внешняя программа (LGPL/GPL) | нет (скачивается/используется отдельно) |
