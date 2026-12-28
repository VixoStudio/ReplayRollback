**Replay & Rollback 1.0.1** — технический выпуск: игровой код мода не менялся, обновлена только воспроизводимая сборка встроенного помощника записи звука и jar-файлов.

### Что изменилось
- **Встроенный WASAPI-помощник `rr-audio-capture.exe`** теперь собирается из открытых исходников (`native/rr-audio-capture.cpp`) с закреплёнными версиями зависимостей и детерминированными флагами: PortAudio 19.8 (коммит `628552cae0e9fefc3d035cc86ad93fa7574928cf`, MIT), MinGW-w64 16.2.0, проверка SHA-256 всех архивов, `-Wl,--no-insert-timestamp`, `ar rcsD`, `-ffile-prefix-map`, `-fno-ident`.
- **GitHub Actions** (`.github/workflows/verify-build.yml`) на каждый push собирает помощник и оба jar из исходников, сверяет SHA-256 с закоммиченными файлами и выкладывает артефакты; на теге `v*` прикрепляет их к релизу.
- Сборка воспроизводима: повторная сборка из другого каталога/на CI даёт байт-в-байт те же файлы.

### Файлы и SHA-256
- `replayrollback-1.0.1.jar` (Minecraft 1.21.11) — 1 142 979 Б, SHA-256 `DA55B1FD0F7C2E0F0DE4F5C6B9D086E02376949A48E04AEE18000B8C69BA8B9C`
- `replayrollback-1.0.1-mc1.21.10.jar` (Minecraft 1.21.10) — 1 142 977 Б, SHA-256 `D393F301DE822FD178827E191A25F54876CFF736D75B1C54008A329D3A9FCA3D`
- `rr-audio-capture.exe` (внутри jar) — 365 568 Б, SHA-256 `407E36CC0FC61408D2D4CC5400ED7AF03C3F7C36F99BA37144E26484AA12B3A7`

Исходный код: https://github.com/VixoStudio/ReplayRollback (тег `v1.0.1`).
