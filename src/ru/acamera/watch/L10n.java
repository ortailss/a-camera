package ru.acamera.watch;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Lightweight 5-language localization (EN, RU, ZH, ES, DE) with instant in-app switching.
 * Matches W-Music's architecture so Huawei Watch 3 / 4 switches languages without Activity restarts.
 */
public final class L10n {
    private static final String PREFS = "acamera_lang";
    private static final String KEY_LANG = "lang_code"; // "auto", "en", "ru", "zh", "es", "de"

    public static final String[] LANG_CODES = {"auto", "en", "ru", "zh", "es", "de"};
    public static final String[] LANG_LABELS = {"Auto", "English", "Русский", "中文", "Español", "Deutsch"};

    private static volatile SharedPreferences sp;
    private static volatile String cachedEffective = "en";

    private static final Map<String, String[]> STR = new HashMap<>();
    // Order in array: [0]=en, [1]=ru, [2]=zh, [3]=es, [4]=de
    static {
        add("sec_unit", "s", "с", "秒", "s", "s");
        add("on", "ON", "ВКЛ", "开", "SÍ", "AN");
        add("off", "OFF", "ВЫКЛ", "关", "NO", "AUS");

        // Foreground service notifications
        add("notif_ready", "Ready • BLE + AirPlay", "Готова • BLE + AirPlay", "就绪 • BLE + AirPlay", "Lista • BLE + AirPlay", "Bereit • BLE + AirPlay");
        add("notif_live", "AirPlay preview active", "Превью AirPlay активно", "AirPlay 预览已连接", "Vista AirPlay activa", "AirPlay-Vorschau aktiv");
        add("notif_waiting", "Waiting Screen Mirroring → A-Camera", "Ждёт Повтор экрана → A-Camera", "等待屏幕镜像 → A-Camera", "Esperando Duplicar → A-Camera", "Wartet auf Sync → A-Camera");
        add("notif_ble_only", "Bluetooth shutter only", "Только Bluetooth-спуск", "仅蓝牙快门模式", "Solo disparador Bluetooth", "Nur Bluetooth-Auslöser");

        // Standby & overlays
        add("mini_hint", "AirPlay: A-Camera\n(or tap shutter)", "AirPlay: A-Camera\n(или жми спуск)", "隔空播放: A-Camera\n(或直接按快门)", "AirPlay: A-Camera\n(o pulsa disparo)", "AirPlay: A-Camera\n(oder Auslöser)");
        add("standby_airplay", "Preview: on iPhone open\nScreen Mirroring → A-Camera\n", "Превью: на iPhone открой\n«Повтор экрана» → A-Camera\n", "实时预览：在 iPhone 打开\n屏幕镜像 → A-Camera\n", "Vista: en iPhone abre\nDuplicar pantalla → A-Camera\n", "Vorschau: am iPhone öffnen\nBildschirmsync → A-Camera\n");
        add("standby_no_wifi", "No Wi-Fi mode (battery saver)\n", "Режим без Wi-Fi (экономия)\n", "无 Wi-Fi 省电模式\n", "Modo sin Wi-Fi (ahorro)\n", "Ohne WLAN (Stromsparmodus)\n");
        add("standby_bt_refresh", "Reconnecting Bluetooth...", "Переподключаю Bluetooth...", "正在重连蓝牙...", "Reconectando Bluetooth...", "Verbinde Bluetooth neu...");
        add("standby_bt_ready", "Bluetooth shutter ready", "Bluetooth-спуск готов", "蓝牙快门已就绪", "Disparador Bluetooth listo", "Bluetooth-Auslöser bereit");
        add("standby_bt_hint", "Shutter silent? → ☰ Refresh BT", "Если спуск молчит → ☰ Обновить BT", "快门无反应？→ ☰ 重连蓝牙", "¿Sin disparo? → ☰ Refrescar BT", "Kein Auslöser? → ☰ BT neu");

        // Zoom badge
        add("zoom_fit", "Full screen", "Весь экран", "完整画面", "Pantalla", "Vollbild");
        add("zoom_fill", "Fill circle", "Во весь круг", "铺满屏幕", "Llenar", "Ausfüllen");
        add("trackpad_pill", "↖ Cursor", "↖ Курсор", "↖ 光标", "↖ Cursor", "↖ Cursor");
        add("toast_assistive", "Needs AssistiveTouch ON on iPhone", "Нужен AssistiveTouch на iPhone", "需在 iPhone 开启辅助触控", "Activa AssistiveTouch en iPhone", "AssistiveTouch am iPhone aktivieren");
        add("toast_need_airplay", "Start Screen Mirroring first", "Сначала включите Повтор экрана", "请先开启屏幕镜像", "Activa Duplicar pantalla primero", "Zuerst Bildschirmsync starten");

        // Settings menu
        add("settings_title", "Settings", "Настройки", "设置", "Ajustes", "Einstellungen");
        add("row_overlay", "Floating overlay: %s", "Поверх экрана: %s", "悬浮按钮: %s", "Botón flotante: %s", "Overlay-Button: %s");
        add("toast_overlay_perm", "Grant overlay permission via ADB", "Выдайте право оверлея по ADB", "请通过 ADB 授予悬浮窗权限", "Concede permiso overlay por ADB", "Overlay-Recht per ADB erteilen");
        add("row_airplay", "AirPlay preview: %s", "Превью AirPlay: %s", "AirPlay 预览: %s", "Vista AirPlay: %s", "AirPlay-Vorschau: %s");
        add("row_trackpad", "Cursor / Trackpad: %s", "Курсор / Трекпад: %s", "光标触控板: %s", "Cursor / Trackpad: %s", "Cursor / Trackpad: %s");
        add("row_auto_off", "Idle auto-off: %s", "Автовыход: %s", "空闲退出: %s", "Auto-apagado: %s", "Auto-Aus: %s");
        add("min_fmt", "%dm", "%d мин", "%d 分", "%dm", "%d Min");
        add("row_bt_refresh", "Refresh BT shutter", "Обновить BT-спуск", "刷新蓝牙快门", "Refrescar disparo BT", "BT-Auslöser neu");
        add("row_bt_refreshing", "Refreshing Bluetooth...", "Обновляю Bluetooth...", "正在刷新蓝牙...", "Refrescando Bluetooth...", "Aktualisiere Bluetooth...");
        add("row_bt_ready", "BT shutter: Ready ✓", "BT-спуск: Готов ✓", "蓝牙快门: 就绪 ✓", "Disparo BT: Listo ✓", "BT-Auslöser: Bereit ✓");
        add("toast_bt_refresh", "Refreshing BT shutter...", "Обновляю BT-спуск...", "正在刷新蓝牙快门...", "Refrescando disparo BT...", "Aktualisiere BT-Auslöser...");
        add("row_language", "🌐 Language: %s", "🌐 Язык: %s", "🌐 语言: %s", "🌐 Idioma: %s", "🌐 Sprache: %s");
        add("row_back", "← Back to camera", "← Вернуться к камере", "← 返回相机", "← Volver a cámara", "← Zurück zur Kamera");
        add("row_shutdown", "Stop service (0% drain)", "Выключить сервис (0% разряда)", "彻底退出 (0% 耗电)", "Apagar servicio (0% batería)", "Dienst beenden (0% Akku)");
        add("shots_count", "Shots taken: %d", "Сделано кадров: %d", "已拍摄: %d 张", "Fotos tomadas: %d", "Aufnahmen: %d");

        // Self-updater
        add("upd_check", "⬆ Check for update", "⬆ Проверить обновление", "⬆ 检查更新", "⬆ Buscar actualización", "⬆ Update prüfen");
        add("upd_checking", "Checking GitHub...", "Проверяю GitHub...", "正在检查更新...", "Comprobando GitHub...", "Prüfe GitHub...");
        add("upd_latest", "Up to date (%s) ✓", "Актуально (%s) ✓", "已是最新版 (%s) ✓", "Actualizado (%s) ✓", "Aktuell (%s) ✓");
        add("upd_avail", "⬇ Update to %s", "⬇ Обновить до %s", "⬇ 更新到 %s", "⬇ Actualizar a %s", "⬇ Update auf %s");
        add("upd_prep", "Preparing...", "Подготовка...", "准备中...", "Preparando...", "Vorbereiten...");
        add("upd_in_progress", "Update already running...", "Обновление уже идёт...", "更新正在进行中...", "Actualización en curso...", "Update läuft bereits...");
        add("upd_enable_adb", "Enable Wi-Fi Debugging", "Включите Отладку по Wi-Fi", "请开启 Wi-Fi 调试", "Activa Depuración Wi-Fi", "WLAN-Debugging aktivieren");
        add("upd_downloading", "Downloading APK...", "Скачивание APK...", "下载安装包...", "Descargando APK...", "Lade APK...");
        add("upd_verifying", "Verifying signature...", "Проверка подписи...", "校验签名...", "Verificando firma...", "Prüfe Signatur...");
        add("upd_adb_connect", "Connecting local ADB...", "Подключение к ADB...", "连接本地 ADB...", "Conectando ADB...", "Verbinde ADB...");
        add("upd_adb_allow", "Tap «Allow» on watch", "Нажмите «Разрешить»", "请点击「允许」", "Pulsa «Permitir»", "«Zulassen» tippen");
        add("upd_pushing", "Sending APK (%d%%)...", "Передача APK (%d%%)...", "传输安装包 (%d%%)...", "Enviando APK (%d%%)...", "Sende APK (%d%%)...");
        add("upd_installing", "Installing (~5s)...", "Установка (~5 сек)...", "正在安装 (~5秒)...", "Instalando (~5s)...", "Installiere (~5s)...");
        add("upd_confirm", "Confirm install", "Подтвердите установку", "请确认安装", "Confirma instalación", "Installation bestätigen");
        add("upd_net_err", "No network / retry", "Нет сети — повторить", "无网络，点击重试", "Sin red — reintentar", "Kein Netz — nochmal");
        add("upd_retry_err", "Failed — tap to retry", "Ошибка — повторить", "失败，点击重试", "Error — reintentar", "Fehler — nochmal");
        add("upd_err_prefix", "Error: %s", "Ошибка: %s", "错误: %s", "Error: %s", "Fehler: %s");
        add("upd_done_toast", "A-Camera updated!", "A-Camera обновлён!", "A-Camera 已更新!", "¡A-Camera actualizada!", "A-Camera aktualisiert!");
        add("upd_cancel_toast", "Update cancelled", "Обновление отменено", "已取消更新", "Actualización cancelada", "Update abgebrochen");
    }

    private static void add(String key, String en, String ru, String zh, String es, String de) {
        STR.put(key, new String[]{en, ru, zh, es, de});
    }

    private L10n() {}

    public static void init(Context ctx) {
        if (sp == null && ctx != null) {
            sp = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        }
        refreshEffective();
    }

    public static String getSettingCode() {
        return sp == null ? "auto" : sp.getString(KEY_LANG, "auto");
    }

    public static void setLanguageCode(String code) {
        if (sp != null) {
            sp.edit().putString(KEY_LANG, code == null ? "auto" : code).apply();
        }
        refreshEffective();
    }

    public static String cycleLanguage() {
        String cur = getSettingCode();
        int idx = 0;
        for (int i = 0; i < LANG_CODES.length; i++) {
            if (LANG_CODES[i].equals(cur)) { idx = i; break; }
        }
        String next = LANG_CODES[(idx + 1) % LANG_CODES.length];
        setLanguageCode(next);
        return next;
    }

    public static String getCurrentLabel() {
        String cur = getSettingCode();
        for (int i = 0; i < LANG_CODES.length; i++) {
            if (LANG_CODES[i].equals(cur)) {
                return "auto".equals(cur) ? ("Auto (" + cachedEffective.toUpperCase(Locale.US) + ")") : LANG_LABELS[i];
            }
        }
        return "English";
    }

    public static String getEffectiveLang() {
        return cachedEffective;
    }

    private static void refreshEffective() {
        String setting = getSettingCode();
        if (!"auto".equals(setting)) {
            cachedEffective = setting;
            return;
        }
        String sys = Locale.getDefault().getLanguage().toLowerCase(Locale.US);
        if (sys.startsWith("ru") || sys.startsWith("be") || sys.startsWith("kk")) cachedEffective = "ru";
        else if (sys.startsWith("zh")) cachedEffective = "zh";
        else if (sys.startsWith("es")) cachedEffective = "es";
        else if (sys.startsWith("de")) cachedEffective = "de";
        else cachedEffective = "en";
    }

    private static int langIdx() {
        switch (cachedEffective) {
            case "ru": return 1;
            case "zh": return 2;
            case "es": return 3;
            case "de": return 4;
            default: return 0;
        }
    }

    public static String t(String key) {
        String[] vals = STR.get(key);
        if (vals == null) return key;
        int idx = langIdx();
        return idx < vals.length ? vals[idx] : vals[0];
    }

    public static String t(String key, Object... args) {
        try {
            return String.format(Locale.US, t(key), args);
        } catch (Throwable ignored) {
            return t(key);
        }
    }
}
