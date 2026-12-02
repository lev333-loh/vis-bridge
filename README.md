# VisBridge

Лёгкий Android-мост для живого аудиовизуализатора в `omalauncher`: передаёт не сам звук, а 24 FFT-полосы (`[0.0..1.0]`) по локальному WebSocket `ws://127.0.0.1:18765`.

## Режимы работы

1. **Visualizer (сессия 0)** — системный `android.media.audiofx.Visualizer(0)`, требует только разрешение на микрофон (`RECORD_AUDIO`), работает без диалога «Запись экрана».
2. **Playback Capture (Android 10+)** — `AudioPlaybackCapture` через `MediaProjection` + встроенный Radix-2 FFT. Запасной вариант, если прошивка (например с Dolby Atmos) обнуляет `Visualizer(0)`.

## Сборка APK через GitHub Actions

1. Создай пустой репозиторий на GitHub (публичный или приватный).
2. Залей туда содержимое этой папки:
   ```bash
   cd /root/vis-bridge
   git init -b main
   git add .
   git commit -m "Initial VisBridge"
   git remote add origin https://github.com/<твой-логин>/<имя-репо>.git
   git push -u origin main
   ```
3. Открой вкладку **Actions** в репозитории → последний запуск **Build Debug APK** → скачай артефакт **`vis-bridge-debug-apk`** (`app-debug.apk`) и установи на телефон.

## Виджет для `omalauncher`

Готовый файл лежит в `visualizer.owl` (уже проверен с живым WebSocket через `owl-check`):
- Тап по полосе открывает текущий плеер (`media("open")`).
- Если мост не запущен, в правом верхнем углу появляется маленький бейдж `WS` — тап по нему открывает `VisBridge`.

Чтобы поставить виджет на рабочий стол, скопируй его в `~/.config/omalauncher/widgets/` (вместо `market-igoruuu-visualizer.owl` или рядом).

## Быстрая проверка виджета с тестовым сервером

```bash
python3 /root/vis-bridge/test_ws.py
```
