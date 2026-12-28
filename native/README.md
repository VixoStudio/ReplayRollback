# Native audio helper (`rr-audio-capture.exe`)

`rr-audio-capture.exe` — вспомогательная программа для записи звука всего ПК через WASAPI loopback (PortAudio). Она встроена в jar мода по пути `assets/replayrollback/native/win-x64/rr-audio-capture.exe`.

## Исходники

- `native/rr-audio-capture.cpp` — собственный код помощника (C++17, Windows API + PortAudio): список устройств (`--list`), запись выбранного устройства или устройства по умолчанию в WAV, преобразование float32 → PCM16 48 кГц стерео, остановка по stdin. Лицензия проекта MIT.
- `native/portaudio-LICENSE.txt` — лицензия PortAudio (MIT), копируется в jar как `assets/replayrollback/licenses/portaudio-LICENSE.txt`.
- `native/build-audio-helper.ps1` — воспроизводимая сборка (Windows x64).

## Закреплённые исходники и инструменты

Все входные данные зафиксированы и проверяются по SHA-256 прямо в `native/build-audio-helper.ps1`:

| Компонент | Версия / коммит | SHA-256 архива |
|---|---|---|
| PortAudio (MIT) | 19.8, коммит `628552cae0e9fefc3d035cc86ad93fa7574928cf` | `86cff1747dcb37f62079d11550dbdffc9689f918258749719fd855a58d229f01` |
| MinGW-w64 (niXman/mingw-builds-binaries, `x86_64-posix-seh-ucrt-rt_v14-rev1`) | GCC 16.2.0 | `26788998d615856a915e1eeacb0854fce87bc608fa9a0c16f96bcbfdcf3415c0` |
| 7-Zip `7zr.exe` (запасной распаковщик, если 7-Zip не установлен) | 26.04 | `256feca8e274e5da655e2a284fabafd9f554365eb164862089dacd4e8276d282` |

Для сборки jar мода в CI дополнительно закреплены Temurin JDK `21.0.13.1+2` (`bbebea1469996b276683c9299c227b294f85c847039c82633218186a4ad4fbf2`) и Gradle 9.5.0 (через `gradle/wrapper/gradle-wrapper.properties`).

## Как собрать

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\native\build-audio-helper.ps1
```

Скрипт сам скачивает закреплённые архивы (или использует кэш `%TEMP%\rr-native-cache`), проверяет SHA-256, собирает `libportaudio.a` из исходников PortAudio и линкует статический `rr-audio-capture.exe` в `src/main/resources/assets/replayrollback/native/win-x64/`. При необходимости можно указать `-OutPath <path>` или свои уже распакованные `-MinGwBin` / `-PortAudioDir`.

Детерминированность сборки обеспечивают:

- фиксированный порядок исходников PortAudio и флаги `-ffile-prefix-map=<путь>=.`, `-fno-ident`;
- детерминированный архив `ar rcsD`;
- статическая линковка со stripping (`-static -s`) и отключённой меткой времени PE (`-Wl,--no-insert-timestamp`);
- закреплённый компилятор MinGW-w64 16.2.0.

Повторная сборка из другого каталога/на другом компьютере даёт тот же файл:

- **`rr-audio-capture.exe`**: 365 568 байт, SHA-256 `407e36cc0fc61408d2d4cc5400ed7af03c3f7c36f99ba37144e26484aa12b3a7`.

## Автоматическая проверка (GitHub Actions)

Workflow `.github/workflows/verify-build.yml` запускается на каждый push/PR и на теги `v*`:

1. собирает `rr-audio-capture.exe` из закреплённых исходников и сверяет его SHA-256 с закоммиченным файлом в `src/main/resources/...`;
2. запускает `gradlew bench` и собирает оба jar (`1.21.11` и `1.21.10`) на закреплённом JDK;
3. сверяет SHA-256 собранных jar с `release/SHA256SUMS.txt` и проверяет, что встроенный в jar помощник совпадает с закоммиченным exe;
4. выкладывает собранные файлы как artifact, а на теге `v*` прикрепляет их к GitHub Release.

Таким образом, файлы, загружаемые в Modrinth, совпадают с результатом прозрачной сборки из открытых исходников.
