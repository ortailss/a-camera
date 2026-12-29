<p align="left">
  <img src="docs/icon.png" alt="A-Camera" width="68" height="68" align="left" style="margin-right:16px"/>
</p>

# A-Camera — управление камерой iPhone с Huawei Watch 3 / 4

**[English](README.md)** | **Русский**

[![Сайт и инструкция](https://img.shields.io/badge/Сайт_и_инструкция-ortailss.github.io-2ee58c?style=for-the-badge)](https://ortailss.github.io/a-camera/)
[![Последний релиз](https://img.shields.io/github/v/release/ortailss/a-camera?label=Релиз&color=56a8ff&style=for-the-badge)](https://github.com/ortailss/a-camera/releases/latest)
[![Issues](https://img.shields.io/github/issues/ortailss/a-camera?label=Вопросы_и_идеи&color=ffb433&style=for-the-badge)](https://github.com/ortailss/a-camera/issues)

Живой видоискатель и спуск **родной «Камеры» iPhone** прямо с умных часов — как на Apple Watch, но для **Huawei Watch 3 / 4 (HarmonyOS 2–4)**, с **нулевым софтом на iPhone**, **5 языками интерфейса**, работой **на улице через Режим модема** и **плавающей кнопкой поверх любых экранов часов (включая тренировку)**.

👉 **Интерактивный подбор часов, превью экрана и установка в 1 команду:** **[https://ortailss.github.io/a-camera/](https://ortailss.github.io/a-camera/)**

---

## Возможности (v2.0.1 — Optical Halo)

- ✨ **Новый дизайн Optical Halo (`CameraUi.java`)** — единая дизайн-система с M-Кошельком v3 и W-Music v2: чистый AMOLED `#000` + мягкая радиальная аура, векторные иконки (0 эмодзи), огромный тактильный «слепой» затвор в Standby, единая стеклянная дуга-док снизу, кольцо таймера на 360° по всему безелю и изогнутое меню настроек `CurvedScrollView`.
- 🌐 **5 встроенных языков** с мгновенным переключением прямо в меню часов (`☰ → Язык`): **Русский, English, 简体中文, Español, Deutsch** (+ Авто по языку системы).
- 📸 **Живой видоискатель родной Камеры iPhone (AirPlay)** — встроенный AirPlay-приёмник **`A-Camera`** с аппаратным H.264-декодером (`384×682 @ 15 fps`; по умолчанию выключен для экономии батареи — включается в 1 тап по верхней пилюле в Standby или в `☰ → Превью AirPlay`) и режим **Яркость MAX** для съёмки на ярком солнце. Снимаете родной «Камерой» Apple (`0.5x / 1x / 3x`, HDR, ProRAW, 4K60, сохранение сразу в «Фото»).
- 🌳 **Работает дома и на улице без роутера** — дома по общему Wi-Fi, а на улице через **Режим модема** iPhone (подключите часы по Wi-Fi к точке доступа iPhone — локальный поток, 0 МБ сотового трафика). Без превью спуск работает по чистому Bluetooth вообще без Wi-Fi!
- 🏃 **Плавающая «линза» и мини-видоискатель поверх любых экранов** — перетаскиваемая стеклянная кнопка-линза остаётся поверх тренировки, циферблата или других приложений:
  - **Короткий тап** — мгновенный спуск фото или старт/стоп видео с виброоткликом;
  - **Долгий тап (~0.5с)** — разворачивает **стеклянный живой мини-видоискатель** с таймером, кольцевым спуском и векторными кнопками разворота/сворачивания.
  - Постоянный OpenGL ES 2.0 `VideoPipeline` держит декодер живым — поток не зависает при переключениях.
- 🔘 **Фото, Видео, Серия Burst, Таймер и Интервалометр** — по **BLE HID (`0x1812`)** поверх существующей пары Bluetooth:
  - Тап — фото или старт/стоп видео (работает даже в Standby по огромному центральному затвору);
  - Удержание — серия Burst (в Фото) или запись QuickTake (в Видео);
  - Таймер **`0с → 3с → 5с → 10с → ∞5с`** с плавным янтарным кольцом по всему безелю часов (не перекрывает лицо в кадре!).
- 🎛 **Оптическая шкала зума коронкой и поворот `↻` в 1 тап** — старт в **`0.90×`**, плавный зум от **«ВЕСЬ»** до **«КРУГ»** с рисками объектива вдоль правого обода и поворот **`0° / 90° / 180° / 270°`** для горизонтальной или перевёрнутой съёмки на штативе.
- 🖱 **Режим BLE-курсора / трекпада (опция в `☰`)** — включите **`☰ → Курсор`** (требует AssistiveTouch на iPhone) и нажмите на верхнюю пилюлю: нижняя панель спуска полностью исчезает (0 надписей и перекрытий интерфейса камеры iPhone!), по ободу появляется зелёная рамка, превью спускается к кнопкам Камеры (`0.5x / 1x / 3x`, `ФОТО / ВИДЕО`, смена камеры), палец водит курсор (тап = клик/фокус, удержание = AE/AF Lock), а коронка двигает область просмотра вверх/вниз.
- 🔄 **Обновление прямо с часов без ПК** — через **`☰ → Обновление`**: проверяет релиз на GitHub, сверяет подпись APK v2/v3 + SPKI и анти-откат, ставит через локальный ADB (`127.0.0.1:5555`), перезапускает Bluetooth для переподхвата HID и сохраняет все права.
- 🔋 **Бережёт заряд и наушники** — звук AirPlay отключён (музыка в наушниках играет дальше), настраиваемый **Автовыход** при простое (`ВЫКЛ / 15м / 30м / 60м`), а кнопка **`✕`** гасит сервис в **0% разряда**.

---

## Совместимость часов

| Часы | Система | Поддержка |
|---|---|---|
| **Huawei Watch 3 / 3 Pro / 3 Pro New** | HarmonyOS 2–4 (`armeabi-v7a`) | ✓ Полная, проверено вживую (установка в 1 команду с iPhone / Windows / macOS / Linux) |
| **Huawei Watch 4 / 4 Pro / Space Edition** | HarmonyOS 3–4 | ✓ Совместимо по платформе (ждём живой отзыв в Issues) |
| Huawei Watch GT 2–6, Watch Fit, Watch Ultimate 1 | LiteOS | ✗ Не поддерживается (RTOS, APK не ставятся) |
| Huawei Watch 5 / Ultimate 2 | HarmonyOS 5 (NEXT) | ✗ Не поддерживается (нет Android-подсистемы) |
| Wear OS 3 / 4 / 5 (Galaxy Watch, Pixel, OnePlus и др.) | Wear OS 3–5 | ✗ Не подключаются к iPhone |

---

## Установка в 1 команду (с проверкой SHA-256 и подписи APK)

Включите на часах **Wi-Fi** и **Настройки → Для разработчиков → Отладка по Wi-Fi** (и **HDC**), затем выполните 1 команду:

- **iPhone (`a-Shell` / `a-Shell mini` из App Store):**
  ```sh
  python3 -c "import hashlib,urllib.request;d=urllib.request.urlopen('https://github.com/ortailss/a-camera/releases/download/v2.0.1/iphone-install.py').read();assert hashlib.sha256(d).hexdigest()=='cc0219faf906aa7829b335757cd9cada44751ff13033050d17a099f485c25848','SHA-256 mismatch';exec(d.decode())"
  ```
- **Windows (PowerShell 5.1 / 7+):**
  ```powershell
  [Net.ServicePointManager]::SecurityProtocol=3072;$b=(New-Object Net.WebClient).DownloadData('https://github.com/ortailss/a-camera/releases/download/v2.0.1/install.ps1');if(([BitConverter]::ToString([Security.Cryptography.SHA256]::Create().ComputeHash($b))-replace'-').ToLower()-ne'd05ff6bbf60f90c635e57cbcd030f64e9e391e015c5c2962206c9670083576d5'){throw 'SHA-256 mismatch'};iex([Text.Encoding]::UTF8.GetString($b))
  ```
- **macOS / Linux (Терминал):**
  ```sh
  f=$(mktemp) && curl -fsSL https://github.com/ortailss/a-camera/releases/download/v2.0.1/install.sh -o "$f" && [ "$( (sha256sum "$f" 2>/dev/null || shasum -a 256 "$f") | awk '{print $1}')" = "7f1a11c59aabed45152e87991864642f39ce218d3560335460fce44d7bb4cf8f" ] && sh "$f" < /dev/tty; rm -f "$f"
  ```

---

## Первый запуск (30 секунд)

1. Откройте **A-Camera** на часах (установщик запустит её автоматически).
2. На iPhone откройте **родную «Камеру»** и нажмите большую белую кнопку спуска в приложении **A-Camera** на часах.  
   *Если в самый первый раз затвор не сработал — выключите и снова включите Bluetooth на iPhone 1 раз, чтобы iOS запомнила HID-службу часов.*
3. Для живого превью откройте на iPhone **Пункт управления → Повтор экрана → `A-Camera`** (дома по общему Wi-Fi, либо на улице — включив **Режим модема** на iPhone и подключив часы к этой точке доступа по Wi-Fi).

---

## Приватность, безопасность и лицензия

- **0 облаков, 0 телеметрии, 0 софта на iPhone:** видео и команды спуска ходят строго локально между вашими часами и iPhone по локальному Wi-Fi и Bluetooth.
- Все установщики сверяют **SHA-256** скриптов и криптографический сертификат подписи **APK v2/v3**.
- Исходный код полностью открыт под лицензией **GPL-3.0** (`./build.sh`).
- Встроенный AirPlay-приёмник основан на **[UxPlay](https://github.com/FDH2/UxPlay)** и **[jqssun/android-airplay-server](https://github.com/jqssun/android-airplay-server)** (GPLv3).

---

## Другие наши открытые проекты для часов

- **💳 [M-Кошелёк](https://ortailss.github.io/mir-wallet-hw3/)** ([GitHub](https://github.com/ortailss/mir-wallet-hw3)) — бесконтактная оплата **Mir Pay** (работает с iPhone и Android) + офлайн скидочные карты 30+ сетей РФ.
- **🎵 [W-Music](https://ortailss.github.io/w-music/)** ([GitHub](https://github.com/ortailss/w-music)) — автономный офлайн-плеер для часов (5 языков): Яндекс Музыка («Моя волна», плейлисты), Navidrome / Subsonic, SoundCloud и загрузка папок MP3 по Wi-Fi.
