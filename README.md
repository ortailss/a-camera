<p align="left">
  <img src="docs/icon.png" alt="A-Camera" width="68" height="68" align="left" style="margin-right:16px"/>
</p>

# A-Camera — iPhone Camera Remote & Live Viewfinder for Huawei Watch 3 / 4

**English** | **[Русский](README.ru.md)**

[![Website & Install Guide](https://img.shields.io/badge/Website_&_Install-ortailss.github.io-2ee58c?style=for-the-badge)](https://ortailss.github.io/a-camera/)
[![Latest Release](https://img.shields.io/github/v/release/ortailss/a-camera?label=Release&color=56a8ff&style=for-the-badge)](https://github.com/ortailss/a-camera/releases/latest)
[![Issues](https://img.shields.io/github/issues/ortailss/a-camera?label=Bugs_&_Ideas&color=ffb433&style=for-the-badge)](https://github.com/ortailss/a-camera/issues)

Live viewfinder and remote shutter for the **native iPhone Camera app** straight from your **Huawei Watch 3 / 4 (HarmonyOS 2–4)** — just like Apple Watch Camera Remote, with **zero apps installed on iPhone**, **outdoor support via iPhone Personal Hotspot**, **5 built-in languages**, and a **floating shutter & mini-viewfinder on top of any watch screen (including active workouts)**.

👉 **Interactive watch compatibility checker, live mockup & 1-line installer:** **[https://ortailss.github.io/a-camera/](https://ortailss.github.io/a-camera/)**

---

## Features (v2.0.1 — Optical Halo)

- ✨ **Optical Halo Round-OLED UI (`CameraUi.java`)** — unified design system with M-Wallet v3 & W-Music v2: pure `#000` AMOLED + subtle radial aura, custom zero-alloc vector glyphs, giant blind tactile shutter in Standby, unified frosted curved bottom dock, full-bezel 360° countdown ring, and a `CurvedScrollView` Settings drawer.
- 🌐 **5 Built-in Languages** with instant in-app switching (`☰ → Language`): **English, Русский, 简体中文, Español, Deutsch** (+ Auto system locale).
- 📸 **100% Native iPhone Camera Live Viewfinder (AirPlay)** — embedded hardware-accelerated H.264 AirPlay receiver (`A-Camera`, `384×682 @ 15 fps`; OFF by default for max battery — 1 tap on the top pill in Standby or `☰ → AirPlay` to turn ON) and **Max Brightness boost** for bright sunlight shoots. Shoot with Apple's native Camera app (`0.5x / 1x / 3x`, HDR, ProRAW, 4K60 — saved straight to Photos).
- 🌳 **Works Indoors & Outdoors (No Router Needed)** — at home over shared Wi-Fi, or outdoors by enabling **Personal Hotspot** on iPhone and connecting the watch to that hotspot via Wi-Fi (local stream, 0 MB cellular data). Need shutter only? Pure Bluetooth works with Wi-Fi off!
- 🏃 **Floating Optical Lens & Mini-Viewfinder Over Any Screen** — draggable frosted lens puck floats above workouts, watch faces, or other apps:
  - **Short tap** — instant photo shutter or video start/stop with haptic feedback;
  - **Long press (~0.5s)** — expands a **frosted live mini-viewfinder** right over your current screen with timer, ring shutter, full-screen, and minimize vector buttons.
  - Persistent OpenGL ES 2.0 `VideoPipeline` keeps the H.264 decoder alive so the preview never freezes when switching screens.
- 🔘 **Photo, Video, Burst, Timer & Intervalometer** — powered by **BLE HID (`0x1812`)** over the existing Bluetooth link:
  - Tap — photo or video start/stop (works even in Standby via the giant blind shutter);
  - Hold — Burst photos or QuickTake video recording;
  - Timer **`0s → 3s → 5s → 10s → ∞5s`** with a smooth 360° amber ring around the watch bezel (never covers your face in the frame!).
- 🎛 **Optical Tick-Mark Crown Zoom & 1-Tap Rotation (`↻`)** — starts at **`0.90×`**, zooms smoothly from **FIT** to **FILL** with optical lens ticks along the right bezel, and rotates **`0° / 90° / 180° / 270°`** for sideways or upside-down tripod mounts.
- 🖱 **BLE HID Cursor / Trackpad Mode (Optional)** — enable **`☰ → Cursor`** (requires AssistiveTouch ON on iPhone) and tap the top status pill: hides the entire bottom dock (zero bottom overlays blocking iPhone's Camera controls!), draws a crisp emerald perimeter rim, auto-pans directly to iPhone's bottom Camera buttons (`0.5x / 1x / 3x`, `Photo / Video`, flip camera), moves the iOS cursor with rotation-aware touch (tap = click/focus, hold = AE/AF Lock), and lets the crown pan up/down along the screen.
- 🔄 **In-App Self-Updates** — via **`☰ → Check update`**: fetches GitHub Releases over strict HTTPS allowlist, verifies APK v2/v3 signing cert SHA-256 + SPKI & anti-downgrade, installs via local ADB (`127.0.0.1:5555`), refreshes watch Bluetooth, and preserves all permissions.
- 🔋 **Battery & Earbuds Friendly** — AirPlay audio stays muted (music in AirPods/FreeBuds keeps playing), configurable **Auto-off** (`OFF / 15m / 30m / 60m`), and the **`✕`** button stops the service completely (**0% idle drain**).

---

## Watch Compatibility

| Watch | OS | Support |
|---|---|---|
| **Huawei Watch 3 / 3 Pro / 3 Pro New** | HarmonyOS 2–4 (`armeabi-v7a`) | ✓ Full support, verified on real hardware (1-line install from iPhone / Windows / macOS / Linux) |
| **Huawei Watch 4 / 4 Pro / Space Edition** | HarmonyOS 3–4 | ✓ Platform-compatible (live reports welcome in Issues) |
| Huawei Watch GT 2–6, Watch Fit, Watch Ultimate 1 | LiteOS | ✗ Not supported (closed RTOS, no APK support) |
| Huawei Watch 5 / Ultimate 2 | HarmonyOS 5 (NEXT) | ✗ Not supported (no Android APK subsystem) |
| Wear OS 3 / 4 / 5 (Galaxy Watch, Pixel, OnePlus, etc.) | Wear OS 3–5 | ✗ Cannot pair with iPhone |

---

## 1-Line Installation (SHA-256 & APK Cert Verified)

Enable **Wi-Fi** and **Settings → Developer options → Debug over Wi-Fi** (and **HDC debugging**) on your watch, then run 1 command — the installer auto-discovers your watch, verifies the APK v2/v3 signing certificate, installs `A-Camera`, and grants overlay & background permissions:

- **iPhone (free `a-Shell` / `a-Shell mini` from App Store):**
  ```sh
  python3 -c "import hashlib,urllib.request;d=urllib.request.urlopen('https://github.com/ortailss/a-camera/releases/download/v2.0.1/iphone-install.py').read();assert hashlib.sha256(d).hexdigest()=='cc0219faf906aa7829b335757cd9cada44751ff13033050d17a099f485c25848','SHA-256 mismatch';exec(d.decode())"
  ```
- **Windows (PowerShell 5.1 / 7+):**
  ```powershell
  [Net.ServicePointManager]::SecurityProtocol=3072;$b=(New-Object Net.WebClient).DownloadData('https://github.com/ortailss/a-camera/releases/download/v2.0.1/install.ps1');if(([BitConverter]::ToString([Security.Cryptography.SHA256]::Create().ComputeHash($b))-replace'-').ToLower()-ne'd05ff6bbf60f90c635e57cbcd030f64e9e391e015c5c2962206c9670083576d5'){throw 'SHA-256 mismatch'};iex([Text.Encoding]::UTF8.GetString($b))
  ```
- **macOS / Linux (Terminal):**
  ```sh
  f=$(mktemp) && curl -fsSL https://github.com/ortailss/a-camera/releases/download/v2.0.1/install.sh -o "$f" && [ "$( (sha256sum "$f" 2>/dev/null || shasum -a 256 "$f") | awk '{print $1}')" = "7f1a11c59aabed45152e87991864642f39ce218d3560335460fce44d7bb4cf8f" ] && sh "$f" < /dev/tty; rm -f "$f"
  ```

---

## First Shot (30 Seconds)

1. Open **A-Camera** on your watch (launched automatically after install).
2. Open the **native Camera app** on your iPhone and tap the **large white shutter button inside the A-Camera app** on your watch.  
   *If the shutter doesn't fire the very first time, toggle Bluetooth OFF and ON once on your iPhone so iOS caches the watch's HID service.*
3. For live preview, swipe iPhone **Control Center → Screen Mirroring → `A-Camera`** (over home Wi-Fi, or outdoors after turning on **Personal Hotspot** on iPhone and connecting your watch to that Wi-Fi hotspot).

---

## Privacy, Security & License

- **Zero cloud, zero telemetry, zero iPhone apps:** video and shutter commands travel strictly locally between your watch and iPhone over LAN Wi-Fi and Bluetooth.
- All installers verify script **SHA-256** and **APK v2/v3 signing certificate** pinning.
- Fully open-source under **GPL-3.0** (pure Android SDK `./build.sh`, no Gradle).
- Embedded AirPlay receiver is based on **[UxPlay](https://github.com/FDH2/UxPlay)** and **[jqssun/android-airplay-server](https://github.com/jqssun/android-airplay-server)** (GPLv3).

---

## Other Open-Source Smartwatch Projects by Us

- **💳 [M-Wallet (M-Кошелёк)](https://ortailss.github.io/mir-wallet-hw3/)** ([GitHub](https://github.com/ortailss/mir-wallet-hw3)) — contactless Mir Pay (works even with iPhone!) + offline loyalty barcode cards for 30+ Russian retail chains.
- **🎵 [W-Music](https://ortailss.github.io/w-music/)** ([GitHub](https://github.com/ortailss/w-music)) — standalone 5-language offline smartwatch music player: Yandex Music (My Wave, playlists), Navidrome / Subsonic, SoundCloud & Wi-Fi MP3 folder uploads.
