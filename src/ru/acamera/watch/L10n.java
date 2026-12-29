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
        add("standby_shoot", "SHOOT", "СНЯТЬ", "拍摄", "FOTO", "FOTO");
        add("standby_bt_wait_ap", "BT · AirPlay", "BT · Жду AirPlay", "蓝牙 · 等待镜像", "BT · AirPlay", "BT · AirPlay");
        add("standby_airplay_sub", "Screen Mirroring → A-Camera", "Повтор экрана → A-Camera", "屏幕镜像 → A-Camera", "Duplicar → A-Camera", "Bildschirmsync → A-Camera");
        add("standby_no_wifi", "BT · AirPlay OFF", "BT · AirPlay ВЫКЛ", "蓝牙 · 镜像已关", "BT · AirPlay NO", "BT · AirPlay AUS");
        add("standby_ap_tap_hint", "Tap top pill for live preview", "Тап сверху — включить превью", "点顶部开启实时预览", "Toca arriba para vista previa", "Oben tippen für Live-Bild");
        add("standby_bt_refresh", "BT reconnecting...", "Обновляю BT...", "蓝牙重连中...", "Reconectando BT...", "BT neu verbinden...");
        add("standby_bt_hint", "Silent shutter? → Menu · BT", "Спуск молчит? → Меню · BT", "快门无反应？→ 菜单重连蓝牙", "¿Sin disparo? → Menú · BT", "Kein Auslöser? → Menü · BT");

        // Zoom & Trackpad pills
        add("zoom_fit", "FIT", "ВЕСЬ", "完整", "TODO", "VOLL");
        add("zoom_fill", "FILL", "КРУГ", "铺满", "LLENO", "KREIS");
        add("trackpad_pill", "Cursor · ✕", "Курсор · ✕", "光标 · ✕", "Cursor · ✕", "Cursor · ✕");
        add("toast_assistive", "Needs AssistiveTouch ON on iPhone", "Нужен AssistiveTouch на iPhone", "需在 iPhone 开启辅助触控", "Activa AssistiveTouch en iPhone", "AssistiveTouch am iPhone aktivieren");
        add("toast_cursor_bt_hint", "Cursor: AssistiveTouch ON + toggle iPhone BT once if needed", "Курсор: AssistiveTouch + вкл/выкл BT на iPhone (если не движется)", "光标：开启辅助触控；若无反应请在 iPhone 开关一次蓝牙", "Cursor: AssistiveTouch + apaga/enciende BT en iPhone si hace falta", "Cursor: AssistiveTouch + ggf. BT am iPhone 1× aus/an");
        add("toast_need_airplay", "Start Screen Mirroring first", "Сначала включите Повтор экрана", "请先开启屏幕镜像", "Activa Duplicar pantalla primero", "Zuerst Bildschirmsync starten");

        // Settings menu (clean titles without emoji — paired with vector glyphs + status pills)
        add("settings_title", "Settings", "Настройки", "设置", "Ajustes", "Einstellungen");
        add("row_overlay_label", "Overlay", "Поверх экрана", "悬浮按钮", "Botón flotante", "Overlay");
        add("toast_overlay_perm", "Grant overlay permission via ADB", "Выдайте право оверлея по ADB", "请通过 ADB 授予悬浮窗权限", "Concede permiso overlay por ADB", "Overlay-Recht per ADB erteilen");
        add("row_airplay_label", "AirPlay", "Превью AirPlay", "AirPlay 预览", "Vista AirPlay", "AirPlay");
        add("row_trackpad_label", "Cursor", "Курсор", "光标触控", "Cursor", "Cursor");
        add("row_bright_label", "Max bright", "Яркость MAX", "最高亮度", "Brillo MAX", "Helligkeit MAX");
        add("row_auto_off_label", "Auto-off", "Автовыход", "空闲退出", "Auto-apagado", "Auto-Aus");
        add("min_fmt", "%dm", "%dм", "%d分", "%dm", "%dm");
        add("row_bt_label", "BT shutter", "BT-спуск", "蓝牙快门", "Disparo BT", "BT-Auslöser");
        add("bt_state_ready", "Ready", "Готов", "就绪", "Listo", "Bereit");
        add("bt_state_refresh", "Reset", "Сброс", "重连", "Reset", "Neu");
        add("bt_state_busy", "...", "...", "...", "...", "...");
        add("toast_bt_refresh", "Refreshing BT shutter...", "Обновляю BT-спуск...", "正在刷新蓝牙快门...", "Refrescar disparo BT...", "Aktualisiere BT-Auslöser...");
        add("row_lang_label", "Language", "Язык", "语言", "Idioma", "Sprache");
        add("row_back", "Back to camera", "Вернуться к камере", "返回相机", "Volver a cámara", "Zurück zur Kamera");
        add("row_shutdown", "Stop service (0%)", "Выключить (0%)", "彻底退出 (0%)", "Apagar (0%)", "Beenden (0%)");
        add("shots_count", "Shots: %d", "Кадров: %d", "已拍: %d", "Fotos: %d", "Fotos: %d");

        // Self-updater
        add("upd_check", "Check update", "Обновление", "检查更新", "Actualización", "Update");
        add("upd_checking", "Checking...", "Проверяю...", "检查中...", "Buscando...", "Prüfe...");
        add("upd_latest", "Up to date (%s)", "Актуально (%s)", "已是最新 (%s)", "Al día (%s)", "Aktuell (%s)");
        add("upd_avail", "Update %s", "Обновить %s", "更新 %s", "Instalar %s", "Update %s");
        add("upd_prep", "Preparing...", "Подготовка...", "准备中...", "Preparando...", "Vorbereiten...");
        add("upd_in_progress", "Updating...", "Идёт обновление...", "更新中...", "Actualizando...", "Läuft...");
        add("upd_enable_adb", "Enable Wi-Fi ADB", "Вкл. Отладку Wi-Fi", "开启 Wi-Fi 调试", "Activa ADB Wi-Fi", "WLAN-ADB an");
        add("upd_downloading", "Downloading...", "Скачивание...", "下载中...", "Descargando...", "Lade APK...");
        add("upd_verifying", "Verifying...", "Подпись...", "校验签名...", "Verificando...", "Prüfe...");
        add("upd_adb_connect", "Local ADB...", "Лок. ADB...", "连接 ADB...", "Conectando ADB...", "ADB...");
        add("upd_adb_allow", "Tap «Allow»", "Жми «Разрешить»", "点击「允许」", "Pulsa Permitir", "«Zulassen»");
        add("upd_pushing", "Sending %d%%", "Передача %d%%", "传输 %d%%", "Enviando %d%%", "Sende %d%%");
        add("upd_installing", "Installing...", "Установка...", "安装中...", "Instalando...", "Installiere...");
        add("upd_confirm", "Confirm", "Подтвердите", "确认安装", "Confirma", "Bestätigen");
        add("upd_net_err", "Retry (no net)", "Нет сети", "无网络", "Sin red", "Kein Netz");
        add("upd_retry_err", "Failed — retry", "Ошибка — повтор", "失败，重试", "Error — reintentar", "Fehler — neu");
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
                return "auto".equals(cur) ? ("Auto · " + cachedEffective.toUpperCase(Locale.US)) : LANG_LABELS[i];
            }
        }
        return "English";
    }

    public static String getShortBadgeLabel() {
        String cur = getSettingCode();
        if ("auto".equals(cur)) return cachedEffective.toUpperCase(Locale.US);
        return cur.toUpperCase(Locale.US);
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
