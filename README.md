<p align="left">
  <img src="docs/icon.png" alt="A-Camera" width="68" height="68" align="left" style="margin-right:16px"/>
</p>

# A-Camera — управление камерой iPhone с Huawei Watch 3 / 4 и Wear OS

[![Сайт и инструкция](https://img.shields.io/badge/Сайт_и_инструкция-ortailss.github.io-2ee58c?style=for-the-badge)](https://ortailss.github.io/a-camera/)
[![Последний релиз](https://img.shields.io/github/v/release/ortailss/a-camera?label=Релиз&color=56a8ff&style=for-the-badge)](https://github.com/ortailss/a-camera/releases/latest)
[![Issues](https://img.shields.io/github/issues/ortailss/a-camera?label=Вопросы_и_идеи&color=ffb433&style=for-the-badge)](https://github.com/ortailss/a-camera/issues)

Живой видоискатель и спуск **родной «Камеры» iPhone** прямо с умных часов — как на Apple Watch, но для **Huawei Watch 3 / 4** и **Wear OS**, с **нулевым софтом на iPhone**, работой **на улице через Режим модема** и **плавающей кнопкой прямо поверх экрана тренировки**.

👉 **Интерактивный подбор часов, превью экрана и установка в 1 команду:** **[https://ortailss.github.io/a-camera/](https://ortailss.github.io/a-camera/)**

---

## Возможности (v0.3.0)

- 📸 **Живой видоискатель родной Камеры iPhone (AirPlay)** — часы поднимают встроенный AirPlay-приёмник **`A-Camera`** с аппаратным H.264-декодером (`384×682 @ 15 fps`). Вы снимаете именно родной «Камерой» Apple (все объективы `0.5x / 1x / 3x`, HDR, ProRAW, 4K60, сохранение сразу в «Фото»).
- 🌳 **Работает и дома, и на улице без роутера** — дома по общему Wi-Fi, а на пробежке/улице через **Режим модема** iPhone (локальный поток, 0 МБ мобильного трафика). А если превью не нужно — Bluetooth-спуск работает вообще без Wi-Fi!
- 🏃 **Плавающий оверлей поверх активной тренировки** — аккуратная перетаскиваемая кнопка **`📷`** прямо поверх экрана тренировки:
  - **Короткий тап** — мгновенный спуск фото или старт/стоп видео с виброоткликом;
  - **Долгий тап (~0.5с)** — разворачивает **живой мини-видоискатель поверх тренировки** с кнопкой таймера, спуском `●`, разворотом на весь экран `⛶` и сворачиванием `—`.
  - Постоянный OpenGL ES 2.0 `VideoPipeline` держит декодер живым — поток **не зависает** при сворачивании и переключениях.
- 🔘 **Фото, Видео, Серия Burst, Таймер и Интервалометр** — спуск работает по **BLE HID (`0x1812`)** прямо поверх существующей пары Bluetooth:
  - Тап — фото или старт/стоп видео;
  - Удержание — серия Burst (в Фото) или запись пока держишь (в Видео);
  - Таймер **`0с → 3с → 5с → 10с → ∞5с`** (интервалометр каждые 5 секунд для таймлапса/тренировок).
- 🎛 **Плавный зум превью коронкой** — старт в оптимальном масштабе **`0.90×`**, вращение коронки плавно меняет масштаб от **«Весь экран iPhone»** до **«Во весь круг»**.
- 🔋 **Экономный расход и честный выход** — аудио AirPlay отключено (музыка в FreeBuds/AirPods не перебивается), `WakeLock` активен только во время стрима, а кнопка **`✕`** прямо на главном экране в 1 тап полностью гасит сервис (0% разряда в простое).

---

## Совместимость часов

| Часы | Система | Поддержка |
|---|---|---|
| **Huawei Watch 3 / 3 Pro / 3 Pro New / 4 / 4 Pro / 4 Pro Space Edition** | HarmonyOS 2–4 (`armeabi-v7a`) | ✓ Полная (установка в 1 команду с iPhone / Windows / macOS / Linux, автовыдача права оверлея) |
| **Wear OS 2 / 3** (TicWatch Pro 3, Fossil Gen 5/6, Oppo Watch, Galaxy Watch 4/5 на Wear OS 3.5) | Wear OS 2–3 (`armeabi-v7a` / `arm64-v8a`) | ✓ Полная (установка в 1 команду) |
| **Wear OS 4 / 5** (Galaxy Watch 4–8 / Ultra, Pixel Watch 1–3, OnePlus Watch 2/3, Xiaomi Watch 2, TicWatch Pro 5) | Wear OS 4–5 (`arm64-v8a`) | ✓ Работает (установка `A-Camera.apk` через `adb pair` / Bugjaeger / Wear Installer 2 + выдача `SYSTEM_ALERT_WINDOW`) |
| Huawei Watch GT 2–6, Watch Fit, Watch Ultimate 1 | LiteOS | ✗ Не поддерживается (RTOS) |
| Huawei Watch 5 / Ultimate 2 | HarmonyOS 5 (NEXT) | ✗ Не поддерживается (нет Android-подсистемы) |

---

## Установка в 1 команду (с проверкой SHA-256 и подписи APK)

Включите на часах **Wi-Fi** и **Настройки → Для разработчиков → Отладка по Wi-Fi** (и **HDC**), затем выполните 1 команду — установщик сам найдёт часы, проверит цифровую подпись APK, установит `A-Camera` и выдаст права на оверлей и фон:

- **iPhone (`a-Shell` / `a-Shell mini` из App Store):**
  ```sh
  python3 -c "import hashlib,urllib.request;d=urllib.request.urlopen('https://github.com/ortailss/a-camera/releases/download/v0.3.0/iphone-install.py').read();assert hashlib.sha256(d).hexdigest()=='812441df865a66351ae30aa4512d43b7a91e5a56c12999be0156ef5ab57ea16d','SHA-256 mismatch';exec(d.decode())"
  ```
- **Windows (PowerShell 5.1 / 7+):**
  ```powershell
  [Net.ServicePointManager]::SecurityProtocol=3072;$b=(New-Object Net.WebClient).DownloadData('https://github.com/ortailss/a-camera/releases/download/v0.3.0/install.ps1');if(([BitConverter]::ToString([Security.Cryptography.SHA256]::Create().ComputeHash($b))-replace'-').ToLower()-ne'f187b376742b457c4272a7d76b6dfe1a75903087515e2471d258d7383fccb0dd'){throw 'SHA-256 mismatch'};iex([Text.Encoding]::UTF8.GetString($b))
  ```
- **macOS / Linux (Терминал):**
  ```sh
  f=$(mktemp) && curl -fsSL https://github.com/ortailss/a-camera/releases/download/v0.3.0/install.sh -o "$f" && [ "$( (sha256sum "$f" 2>/dev/null || shasum -a 256 "$f") | awk '{print $1}')" = "89733015c48c4f57bf544568e7435149b24f98949daea2a7568e24f85c152699" ] && sh "$f" < /dev/tty; rm -f "$f"
  ```

---

## Первый запуск (30 секунд)

1. Откройте **A-Camera** на часах (установщик запустит её автоматически).
2. На iPhone откройте **родную «Камеру»** и нажмите белую кнопку спуска на часах.  
   *Если в самый первый раз затвор не сработал — выключите и снова включите Bluetooth на iPhone 1 раз, чтобы iOS обновила список HID-служб часов.*
3. Для живого превью откройте на iPhone **Пункт управления → Повтор экрана → `A-Camera`** (дома по Wi-Fi или на улице через **Режим модема**).

---

## Приватность, безопасность и лицензия

- **0 облаков, 0 телеметрии, 0 софта на iPhone:** видео и команды спуска ходят строго локально между вашими часами и iPhone по локальному Wi-Fi и Bluetooth.
- Все установщики сверяют **SHA-256** скриптов и криптографический сертификат подписи **APK v2/v3**.
- Исходный код полностью открыт под лицензией **GPL-3.0** (`./build.sh`).
- Встроенный AirPlay-приёмник основан на открытом проекте **[UxPlay](https://github.com/FDH2/UxPlay)** и Android JNI-обёртке **[jqssun/android-airplay-server](https://github.com/jqssun/android-airplay-server)** (GPLv3).

---

## Другие наши открытые проекты для часов

- **💳 [M-Кошелёк](https://ortailss.github.io/mir-wallet-hw3/)** ([GitHub](https://github.com/ortailss/mir-wallet-hw3)) — бесконтактная оплата **Mir Pay** (работает с iPhone и Android) + офлайн скидочные карты 30+ сетей РФ.
- **🎵 [W-Music](https://ortailss.github.io/w-music/)** ([GitHub](https://github.com/ortailss/w-music)) — автономный офлайн-плеер для часов: Яндекс Музыка («Моя волна», плейлисты), Navidrome / Subsonic, SoundCloud и загрузка MP3 по Wi-Fi.
