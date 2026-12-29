#!/usr/bin/env sh
# A-Camera 1-line installer for macOS & Linux.
# Zero extra installs needed: uses real Python 3 (avoids macOS Xcode CLT stub) with SHA-256 verification,
# or temporarily fetches pinned Google platform-tools r37.0.4 (SHA-256 + ZipSlip check) and cleans up.
set -eu

REPO="ortailss/a-camera"
PKG="ru.acamera.watch"
RELEASE_TAG="v2.0.1"
PY_URL="${ACAMERA_PY_URL:-https://github.com/${REPO}/releases/download/${RELEASE_TAG}/iphone-install.py}"
PY_SHA256="cc0219faf906aa7829b335757cd9cada44751ff13033050d17a099f485c25848"
APK_URL="${ACAMERA_APK_URL:-https://github.com/${REPO}/releases/download/${RELEASE_TAG}/A-Camera.apk}"
APK_SHA256="f5bcecaa6ef2cc9886651c36b0514461060ddc327d506c97d32fcf8853a5f311"
PT_DARWIN_URL="https://dl.google.com/android/repository/platform-tools_r37.0.4-darwin.zip"
PT_DARWIN_SHA256="afc79bd65189cd57bbd55ee86cecbf5ceac7df986eb44c089fe20b2797112045"
PT_LINUX_URL="https://dl.google.com/android/repository/platform-tools_r37.0.4-linux.zip"
PT_LINUX_SHA256="dc3b78d8707b2163a510bc6a4722515e7735df71282d5112544fceeb96ad9ec8"

echo "=== A-Camera Installer (macOS / Linux) ==="

case "$PY_URL" in
  https://github.com/*|https://objects.githubusercontent.com/*|https://release-assets.githubusercontent.com/*) ;;
  *) echo "ОШИБКА БЕЗОПАСНОСТИ: ACAMERA_PY_URL должен указывать на официальный https://github.com" >&2; exit 1 ;;
esac
case "$APK_URL" in
  https://github.com/*|https://objects.githubusercontent.com/*|https://release-assets.githubusercontent.com/*) ;;
  *) echo "ОШИБКА БЕЗОПАСНОСТИ: ACAMERA_APK_URL должен указывать на официальный https://github.com" >&2; exit 1 ;;
esac
if [ -n "${ACAMERA_PY_URL:-}" ] || [ -n "${ACAMERA_APK_URL:-}" ]; then
  if [ "${ACAMERA_ALLOW_UNPINNED:-0}" != "1" ]; then
    echo "ОШИБКА БЕЗОПАСНОСТИ: кастомные URL без SHA-256 требуют явного ACAMERA_ALLOW_UNPINNED=1" >&2
    exit 1
  fi
fi

if [ ! -r /dev/tty ]; then
  echo "Ошибка: требуется интерактивный терминал (/dev/tty недоступен)." >&2
  exit 1
fi

TMP_DIR="$(mktemp -d "${TMPDIR:-/tmp}/acamera-install.XXXXXX")"
TEMP_ADB=""
ADB=""
TARGET=""
PKG_DISABLED=0
cleanup() {
  if [ "$PKG_DISABLED" -eq 1 ] && [ -n "$ADB" ] && [ -n "$TARGET" ]; then
    "$ADB" -s "$TARGET" shell pm enable com.android.packageinstaller >/dev/null 2>&1 || true
  fi
  if [ -n "$TEMP_ADB" ] && [ -x "$TEMP_ADB" ]; then
    "$TEMP_ADB" kill-server >/dev/null 2>&1 || true
  fi
  rm -rf "$TMP_DIR"
}
trap cleanup EXIT INT TERM

sha256_file() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1" | awk '{print $1}'
  elif command -v shasum >/dev/null 2>&1; then
    shasum -a 256 "$1" | awk '{print $1}'
  elif command -v openssl >/dev/null 2>&1; then
    openssl dgst -sha256 "$1" | awk '{print $NF}'
  else
    echo ""
  fi
}

find_real_python() {
  OS="$(uname -s)"
  for cand in \
    "$(command -v python3 2>/dev/null || true)" \
    /opt/homebrew/bin/python3 \
    /usr/local/bin/python3 \
    /Library/Frameworks/Python.framework/Versions/Current/bin/python3
  do
    [ -n "$cand" ] && [ -x "$cand" ] || continue
    # Avoid macOS /usr/bin/python3 Xcode CLT GUI popup stub when CLT is not installed
    if [ "$OS" = "Darwin" ] && [ "$cand" = "/usr/bin/python3" ]; then
      xcode-select -p >/dev/null 2>&1 || continue
    fi
    if "$cand" -c 'import sys; raise SystemExit(0 if sys.version_info >= (3, 8) else 1)' >/dev/null 2>&1; then
      printf '%s\n' "$cand"
      return 0
    fi
  done
  return 1
}

validate_local_target() {
  t="$1"
  printf '%s' "$t" | grep -Eq '^[0-9]{1,3}\.[0-9]{1,3}\.[0-9]{1,3}\.[0-9]{1,3}:[0-9]{1,5}$' || return 1
  ip="${t%:*}"
  port="${t#*:}"
  [ "$port" -ge 1 ] && [ "$port" -le 65535 ] || return 1
  OLD_IFS="$IFS"
  IFS='.'
  set -- $ip
  IFS="$OLD_IFS"
  a="$1"; b="$2"; c="$3"; d="$4"
  [ "$a" -le 255 ] && [ "$b" -le 255 ] && [ "$c" -le 255 ] && [ "$d" -le 255 ] || return 1
  if [ "$a" -eq 10 ]; then return 0; fi
  if [ "$a" -eq 192 ] && [ "$b" -eq 168 ]; then return 0; fi
  if [ "$a" -eq 172 ] && [ "$b" -ge 16 ] && [ "$b" -le 31 ]; then return 0; fi
  return 1
}

# Fast path: use real Python 3 (zero ADB download, strict v2/v3 APK cert pinning + auto-discovery)
PY_BIN="$(find_real_python || true)"
if [ -n "$PY_BIN" ]; then
  PY_FILE="$TMP_DIR/iphone-install.py"
  curl --proto '=https' --proto-redir '=https' -fsSL --max-time 30 "$PY_URL" -o "$PY_FILE"
  if [ -z "${ACAMERA_PY_URL:-}" ]; then
    GOT_SHA="$(sha256_file "$PY_FILE")"
    [ -n "$GOT_SHA" ] || GOT_SHA="$("$PY_BIN" -c 'import hashlib,sys;print(hashlib.sha256(open(sys.argv[1],"rb").read()).hexdigest())' "$PY_FILE")"
    if [ "$GOT_SHA" != "$PY_SHA256" ]; then
      echo "ОШИБКА БЕЗОПАСНОСТИ: не совпала контрольная сумма SHA-256 установщика!" >&2
      exit 1
    fi
  fi
  # Run WITHOUT exec so trap cleanup always removes $TMP_DIR
  if [ -n "${ACAMERA_APK_URL:-}" ]; then
    "$PY_BIN" "$PY_FILE" "$APK_URL" < /dev/tty
  else
    "$PY_BIN" "$PY_FILE" < /dev/tty
  fi
  exit $?
fi

# Fallback (e.g. fresh macOS without Python 3 / Xcode CLT): pinned official Google platform-tools
if command -v adb >/dev/null 2>&1; then
  ADB="adb"
else
  OS="$(uname -s)"
  case "$OS" in
    Darwin) PT_URL="$PT_DARWIN_URL"; PT_SHA="$PT_DARWIN_SHA256" ;;
    Linux)  PT_URL="$PT_LINUX_URL";  PT_SHA="$PT_LINUX_SHA256" ;;
    *) echo "Неподдерживаемая ОС: $OS" >&2; exit 1 ;;
  esac
  echo "Загрузка временного Google ADB r37.0.4 (удаляется после установки)..."
  curl --proto '=https' --proto-redir '=https' -fsSL --max-time 120 "$PT_URL" -o "$TMP_DIR/pt.zip"
  GOT_PT="$(sha256_file "$TMP_DIR/pt.zip")"
  if [ -z "$GOT_PT" ] || [ "$GOT_PT" != "$PT_SHA" ]; then
    echo "ОШИБКА БЕЗОПАСНОСТИ: не совпала SHA-256 сумма Google platform-tools!" >&2
    exit 1
  fi
  # ZipSlip protection before extracting
  if unzip -Z1 "$TMP_DIR/pt.zip" | grep -Eq '(^/|^\.\./|/\.\./|/\.\.$)'; then
    echo "ОШИБКА БЕЗОПАСНОСТИ: обнаружен небезопасный путь в архиве!" >&2
    exit 1
  fi
  unzip -q "$TMP_DIR/pt.zip" -d "$TMP_DIR"
  ADB="$TMP_DIR/platform-tools/adb"
  chmod +x "$ADB"
  TEMP_ADB="$ADB"
fi

printf "Введите IP часов (например 192.168.1.121): " > /dev/tty
read -r TARGET < /dev/tty
[ -n "$TARGET" ] || exit 0
case "$TARGET" in
  *:*) ;;
  *) TARGET="$TARGET:5555" ;;
esac
if ! validate_local_target "$TARGET"; then
  echo "Ошибка: разрешены только локальные IPv4 адреса (192.168.x.x, 10.x.y.z, 172.16-31.x.x)" >&2
  exit 1
fi

echo "Скачивание A-Camera.apk..."
curl --proto '=https' --proto-redir '=https' -fsSL --max-time 60 "$APK_URL" -o "$TMP_DIR/A-Camera.apk"
MAGIC="$(od -An -tx1 -N4 "$TMP_DIR/A-Camera.apk" | tr -d ' \n')"
[ "$MAGIC" = "504b0304" ] || { echo "Ошибка: скачанный файл не является корректным APK" >&2; exit 1; }
if [ -z "${ACAMERA_APK_URL:-}" ]; then
  GOT_APK="$(sha256_file "$TMP_DIR/A-Camera.apk")"
  if [ -z "$GOT_APK" ] || [ "$GOT_APK" != "$APK_SHA256" ]; then
    echo "ОШИБКА БЕЗОПАСНОСТИ: не совпала SHA-256 сумма A-Camera.apk!" >&2
    exit 1
  fi
  echo "✓ Подлинность A-Camera.apk проверена (SHA-256 OK)"
fi

echo "Подключение к $TARGET (подтвердите отладку на экране часов: «Всегда разрешать» → ОК)..."
"$ADB" connect "$TARGET" >/dev/null 2>&1 || true

READY=0
i=0
while [ "$i" -lt 30 ]; do
  if [ "$("$ADB" -s "$TARGET" get-state 2>/dev/null || true)" = "device" ]; then
    READY=1
    break
  fi
  sleep 2
  i=$((i + 1))
done
if [ "$READY" -ne 1 ]; then
  echo "Ошибка: истёк таймаут (60 с) ожидания часов $TARGET. Разбудите экран и подтвердите отладку." >&2
  exit 1
fi

install_apk() {
  OUT="$("$ADB" -s "$TARGET" install -r "$TMP_DIR/A-Camera.apk" 2>&1 || true)"
  case "$OUT" in
    *Success*) ;;
    *)
      PKG_DISABLED=1
      "$ADB" -s "$TARGET" shell pm disable-user --user 0 com.android.packageinstaller >/dev/null 2>&1 || true
      OUT="$("$ADB" -s "$TARGET" install -r "$TMP_DIR/A-Camera.apk" 2>&1 || true)"
      "$ADB" -s "$TARGET" shell pm enable com.android.packageinstaller >/dev/null 2>&1 || true
      PKG_DISABLED=0
      ;;
  esac
}

echo "Установка A-Camera..."
install_apk
case "$OUT" in
  *INSTALL_FAILED_UPDATE_INCOMPATIBLE*)
    printf "На часах установлена сборка с другой подписью. Удалить её и поставить A-Camera? [y/N]: " > /dev/tty
    read -r ANS < /dev/tty
    case "$ANS" in
      y|Y|yes|YES|д|Д|да|ДА)
        "$ADB" -s "$TARGET" uninstall "$PKG" >/dev/null 2>&1 || true
        install_apk
        ;;
      *)
        echo "Установка отменена пользователем." >&2
        exit 1
        ;;
    esac
    ;;
esac

case "$OUT" in
  *Success*) echo "✓ A-Camera установлен!" ;;
  *) echo "Ошибка установки: $OUT" >&2; exit 1 ;;
esac

"$ADB" -s "$TARGET" shell pm enable com.android.packageinstaller >/dev/null 2>&1 || true
"$ADB" -s "$TARGET" shell dumpsys deviceidle whitelist "+$PKG" >/dev/null 2>&1 || true
"$ADB" -s "$TARGET" shell cmd appops set "$PKG" RUN_IN_BACKGROUND allow >/dev/null 2>&1 || true
"$ADB" -s "$TARGET" shell cmd appops set "$PKG" RUN_ANY_IN_BACKGROUND allow >/dev/null 2>&1 || true
"$ADB" -s "$TARGET" shell cmd appops set "$PKG" WAKE_LOCK allow >/dev/null 2>&1 || true
"$ADB" -s "$TARGET" shell cmd appops set "$PKG" SYSTEM_ALERT_WINDOW allow >/dev/null 2>&1 || true
"$ADB" -s "$TARGET" shell cmd appops set "$PKG" REQUEST_INSTALL_PACKAGES allow >/dev/null 2>&1 || true
"$ADB" -s "$TARGET" shell am start -n "$PKG/.MainActivity" >/dev/null 2>&1 || true

echo "✓ Готово! A-Camera запущен на часах."
echo "Совет: выключите «Отладку по Wi-Fi» на часах ради экономии батареи."
