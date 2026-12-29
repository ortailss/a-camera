package ru.acamera.watch;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;
import android.util.Log;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * In-app self-updater for A-Camera directly from GitHub Releases.
 * - Zero API rate limits: resolves latest tag via github.com/releases/latest 302 redirect.
 * - Security: HTTPS host allowlist, APK v2/v3 cert[0] SHA-256 + SPKI verification, v3.1/multi-signer rejection,
 *   strict anti-downgrade (newCode > curCode), serialized temp-file handling.
 * - Reliability: detached adbd shell script survives process replacement, ALWAYS re-enables packageinstaller
 *   via trap, re-grants SYSTEM_ALERT_WINDOW & background permissions, cleans temp APK, and relaunches A-Camera.
 */
public final class UpdateManager {
    private static final String TAG = "ACam.Update";
    private static final String REPO = "ortailss/a-camera";
    private static final String LATEST_URL = "https://github.com/" + REPO + "/releases/latest";
    private static final long MAX_APK_BYTES = 25L * 1024 * 1024;
    private static final Pattern SAFE_TAG_RE = Pattern.compile("^v?[0-9]+\\.[0-9]+\\.[0-9]+([.-][A-Za-z0-9]{1,16})?$");
    private static final Set<String> ALLOWED_HOSTS = new HashSet<>(Arrays.asList(
            "github.com",
            "objects.githubusercontent.com",
            "release-assets.githubusercontent.com"
    ));
    private static final AtomicBoolean INSTALL_LOCK = new AtomicBoolean(false);

    public static final class CheckResult {
        public final String currentVersion;
        public final String latestTag;
        public final String apkUrl;
        public final boolean updateAvailable;

        CheckResult(String currentVersion, String latestTag, String apkUrl, boolean updateAvailable) {
            this.currentVersion = currentVersion;
            this.latestTag = latestTag;
            this.apkUrl = apkUrl;
            this.updateAvailable = updateAvailable;
        }
    }

    public interface StatusCallback {
        void onStatus(String message);
    }

    private UpdateManager() {}

    public static CheckResult checkLatest(Context ctx) throws Exception {
        PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
        String curVer = pi.versionName == null ? "0.0.0" : pi.versionName;

        HttpURLConnection c = (HttpURLConnection) new URL(LATEST_URL).openConnection();
        int code;
        String loc;
        try {
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(10_000);
            c.setReadTimeout(10_000);
            c.setRequestProperty("User-Agent", "A-Camera/" + curVer);
            code = c.getResponseCode();
            loc = c.getHeaderField("Location");
        } finally {
            c.disconnect();
        }

        if ((code == 301 || code == 302) && loc != null && loc.contains("/releases/tag/")) {
            String tag = loc.substring(loc.lastIndexOf('/') + 1).trim();
            if (!isValidReleaseTag(tag)) {
                throw new SecurityException("Некорректный тег релиза: " + tag);
            }
            String cleanLatest = tag.startsWith("v") ? tag.substring(1) : tag;
            String apkUrl = "https://github.com/" + REPO + "/releases/download/" + tag + "/A-Camera.apk";
            boolean newer = compareVersions(cleanLatest, curVer) > 0;
            Log.i(TAG, "check cur=" + curVer + " latest=" + tag + " newer=" + newer);
            return new CheckResult(curVer, tag, apkUrl, newer);
        }
        throw new Exception("GitHub HTTP " + code);
    }

    public static void downloadVerifyAndInstall(Context ctx, String apkUrl, StatusCallback cb) throws Exception {
        if (!INSTALL_LOCK.compareAndSet(false, true)) {
            cb.onStatus(L10n.t("upd_in_progress"));
            return;
        }
        File localApk = null;
        try {
            boolean useLocalAdb = LocalAdbClient.isLocalAdbAvailable();
            if (!useLocalAdb && !hasSystemInstallUi(ctx)) {
                cb.onStatus(L10n.t("upd_enable_adb"));
                return;
            }

            localApk = File.createTempFile("acamera_upd_", ".apk", ctx.getCacheDir());
            cb.onStatus(L10n.t("upd_downloading"));
            downloadApkWithAllowlist(apkUrl, localApk);

            cb.onStatus(L10n.t("upd_verifying"));
            verifyApkMatchesInstalledCert(ctx, localApk);

            if (useLocalAdb) {
                installViaLocalAdb(ctx, localApk, cb);
            } else {
                installViaPackageInstaller(ctx, localApk, cb);
            }
        } finally {
            if (localApk != null) {
                try { localApk.delete(); } catch (Throwable ignored) {}
            }
            INSTALL_LOCK.set(false);
        }
    }

    private static void downloadApkWithAllowlist(String startUrl, File dest) throws Exception {
        String current = startUrl;
        for (int hops = 0; hops < 6; hops++) {
            URL u = new URL(current);
            if (!"https".equalsIgnoreCase(u.getProtocol())
                    || u.getHost() == null
                    || !ALLOWED_HOSTS.contains(u.getHost().toLowerCase(Locale.US))) {
                throw new SecurityException("Заблокирован хост: " + u.getHost());
            }
            HttpURLConnection conn = (HttpURLConnection) u.openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(12_000);
            conn.setReadTimeout(25_000);
            conn.setRequestProperty("User-Agent", "A-Camera-Updater/0.4");
            int code = conn.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.isEmpty()) throw new Exception("Пустой редирект");
                current = new URL(u, loc).toString();
                continue;
            }
            if (code != 200) {
                conn.disconnect();
                throw new Exception("Ошибка загрузки HTTP " + code);
            }
            long total = conn.getContentLengthLong();
            if (total > MAX_APK_BYTES) {
                conn.disconnect();
                throw new Exception("APK превышает лимит размера");
            }
            long written = 0L;
            boolean checkedMagic = false;
            try (InputStream is = conn.getInputStream(); FileOutputStream fos = new FileOutputStream(dest)) {
                byte[] buf = new byte[32768];
                int r;
                while ((r = is.read(buf)) != -1) {
                    if (!checkedMagic) {
                        if (r < 4 || buf[0] != 'P' || buf[1] != 'K' || buf[2] != 3 || buf[3] != 4) {
                            throw new Exception("Файл не является APK");
                        }
                        checkedMagic = true;
                    }
                    written += r;
                    if (written > MAX_APK_BYTES) throw new Exception("APK превышает лимит размера");
                    fos.write(buf, 0, r);
                }
            } finally {
                conn.disconnect();
            }
            if (!checkedMagic) throw new Exception("Пустой файл APK");
            return;
        }
        throw new Exception("Слишком много редиректов");
    }

    @SuppressWarnings("deprecation")
    private static void verifyApkMatchesInstalledCert(Context ctx, File apkFile) throws Exception {
        PackageManager pm = ctx.getPackageManager();
        String pkg = ctx.getPackageName();
        int sigFlag = Build.VERSION.SDK_INT >= 28
                ? PackageManager.GET_SIGNING_CERTIFICATES
                : PackageManager.GET_SIGNATURES;

        PackageInfo installed = pm.getPackageInfo(pkg, sigFlag);
        PackageInfo archive = pm.getPackageArchiveInfo(apkFile.getAbsolutePath(), sigFlag);
        if (archive == null) throw new SecurityException("Не удалось разобрать APK");
        if (!pkg.equals(archive.packageName)) {
            throw new SecurityException("Неверный пакет: " + archive.packageName);
        }
        long curCode = Build.VERSION.SDK_INT >= 28 ? installed.getLongVersionCode() : installed.versionCode;
        long newCode = Build.VERSION.SDK_INT >= 28 ? archive.getLongVersionCode() : archive.versionCode;
        if (newCode <= curCode) {
            throw new SecurityException("Откат или повтор версии заблокирован (" + newCode + " <= " + curCode + ")");
        }

        byte[] expectedSha = singleCertSha256(installed);
        if (expectedSha == null) {
            throw new SecurityException("Не удалось прочитать сертификат приложения");
        }
        byte[] actualSha = singleCertSha256(archive);
        // Note: on Android 10 (API 29 / HarmonyOS 3), getPackageArchiveInfo() returns signingInfo=null
        // for v2/v3-only APKs (no v1 JAR sig). When present, enforce match; always enforce verifyApkV2V3CertPin() below.
        if (actualSha != null && !MessageDigest.isEqual(expectedSha, actualSha)) {
            throw new SecurityException("Подпись APK не совпадает!");
        }
        // Always enforce strict v2/v3 APK Signing Block cert[0] + exact X.509 SPKI check; pm install verifies full RSA+digest.
        verifyApkV2V3CertPin(apkFile, expectedSha);
    }

    public static void verifyApkV2V3CertPin(File apkFile, byte[] expectedSha256) throws Exception {
        byte[] block;
        try (RandomAccessFile raf = new RandomAccessFile(apkFile, "r")) {
            long size = raf.length();
            if (size < 64 || size > MAX_APK_BYTES) throw new SecurityException("Недопустимый размер APK");
            int tailLen = (int) Math.min(size, 65557L);
            byte[] tail = new byte[tailLen];
            raf.seek(size - tailLen);
            raf.readFully(tail);
            int eocd = -1;
            for (int i = tailLen - 22; i >= 0; i--) {
                if (tail[i] == 0x50 && tail[i + 1] == 0x4b && tail[i + 2] == 0x05 && tail[i + 3] == 0x06) {
                    int clen = (tail[i + 20] & 0xff) | ((tail[i + 21] & 0xff) << 8);
                    if (i + 22 + clen == tailLen) { eocd = i; break; }
                }
            }
            if (eocd < 0) throw new SecurityException("ZIP EOCD не найден");
            long cdOffset = ByteBuffer.wrap(tail, eocd + 16, 4).order(ByteOrder.LITTLE_ENDIAN).getInt() & 0xffffffffL;
            if (cdOffset < 32 || cdOffset > size) throw new SecurityException("Некорректный Central Directory");

            byte[] footer = new byte[24];
            raf.seek(cdOffset - 24);
            raf.readFully(footer);
            if (!"APK Sig Block 42".equals(new String(footer, 8, 16, StandardCharsets.US_ASCII))) {
                throw new SecurityException("Отсутствует APK Signing Block v2/v3");
            }
            long blockSize = ByteBuffer.wrap(footer, 0, 8).order(ByteOrder.LITTLE_ENDIAN).getLong();
            if (blockSize < 24 || blockSize > 4L * 1024L * 1024L || cdOffset - blockSize - 8 < 0) {
                throw new SecurityException("Некорректный размер APK Sig Block");
            }
            block = new byte[(int) (blockSize + 8)];
            raf.seek(cdOffset - blockSize - 8);
            raf.readFully(block);
            long headSize = ByteBuffer.wrap(block, 0, 8).order(ByteOrder.LITTLE_ENDIAN).getLong();
            if (headSize != blockSize) throw new SecurityException("Повреждённый APK Sig Block");
        }

        ByteBuffer bb = ByteBuffer.wrap(block).order(ByteOrder.LITTLE_ENDIAN);
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        int pos = 8;
        int end = block.length - 24;
        int v2Blocks = 0;
        int v3Blocks = 0;
        while (pos + 12 <= end) {
            long pairLenL = bb.getLong(pos);
            pos += 8;
            if (pairLenL < 4 || pos + pairLenL > end) {
                throw new SecurityException("Повреждённая длина пары в APK Sig Block");
            }
            int pairLen = (int) pairLenL;
            int id = bb.getInt(pos);
            int valOff = pos + 4;
            int valEnd = pos + pairLen;
            pos = valEnd;
            if (id == 0x1b93ad61) {
                throw new SecurityException("Блок v3.1 не поддерживается");
            }
            if (id != 0x7109871a && id != 0xf05368c0) continue;
            if (id == 0x7109871a) v2Blocks++;
            else v3Blocks++;

            if (valOff + 4 > valEnd) throw new SecurityException("Пустой блок подписи");
            int signersLen = bb.getInt(valOff);
            int sp = valOff + 4;
            if (signersLen < 12 || signersLen > valEnd - sp) throw new SecurityException("Повреждён блок signers");
            int sEnd = sp + signersLen;

            int signerCount = 0;
            while (sp < sEnd) {
                if (sp + 4 > sEnd) throw new SecurityException("Повреждён signer");
                int signerLen = bb.getInt(sp);
                sp += 4;
                if (signerLen < 12 || signerLen > sEnd - sp) throw new SecurityException("Некорректный signer");
                int signerEnd = sp + signerLen;

                int sdLen = bb.getInt(sp);
                int sdp = sp + 4;
                if (sdLen < 12 || sdLen > signerEnd - sdp) throw new SecurityException("Некорректный signed_data");
                int sdEnd = sdp + sdLen;

                int digestsLen = bb.getInt(sdp);
                if (digestsLen < 0 || digestsLen > sdEnd - sdp - 8) throw new SecurityException("Некорректный digests");
                int cp = sdp + 4 + digestsLen;

                int certsLen = bb.getInt(cp);
                cp += 4;
                if (certsLen <= 4 || certsLen > sdEnd - cp) throw new SecurityException("Нет сертификата");
                int cEnd = cp + certsLen;

                int certLen = bb.getInt(cp);
                cp += 4;
                if (certLen <= 0 || certLen > cEnd - cp) throw new SecurityException("Повреждён cert[0]");

                byte[] cert0 = Arrays.copyOfRange(block, cp, cp + certLen);
                md.reset();
                if (!MessageDigest.isEqual(expectedSha256, md.digest(cert0))) {
                    throw new SecurityException("Подпись APK не совпадает!");
                }

                // Exact X.509 SPKI public_key match (overflow-safe bounds)
                int sigPos = (id == 0xf05368c0) ? (sdEnd + 8) : sdEnd;
                if (sigPos < sdEnd || sigPos > signerEnd - 4) throw new SecurityException("Отсутствует signatures");
                int sigsLen = bb.getInt(sigPos);
                if (sigsLen < 0 || sigsLen > signerEnd - sigPos - 8) throw new SecurityException("Отсутствует public_key");
                int pkPos = sigPos + 4 + sigsLen;
                int pkLen = bb.getInt(pkPos);
                pkPos += 4;
                if (pkLen <= 0 || pkLen > signerEnd - pkPos) throw new SecurityException("Повреждён public_key");
                byte[] signerSpki = Arrays.copyOfRange(block, pkPos, pkPos + pkLen);
                Certificate parsedCert = CertificateFactory.getInstance("X.509")
                        .generateCertificate(new ByteArrayInputStream(cert0));
                byte[] certSpki = parsedCert.getPublicKey() != null ? parsedCert.getPublicKey().getEncoded() : null;
                if (certSpki == null || !MessageDigest.isEqual(certSpki, signerSpki)) {
                    throw new SecurityException("Ключ подписанта не совпадает с cert[0]");
                }

                signerCount++;
                sp = signerEnd;
            }
            if (signerCount != 1) throw new SecurityException("Недопустимое число подписантов: " + signerCount);
        }
        if (v2Blocks != 1 || v3Blocks > 1) {
            throw new SecurityException("Недопустимая структура подписи v2/v3");
        }
    }

    @SuppressWarnings("deprecation")
    private static byte[] singleCertSha256(PackageInfo pi) throws Exception {
        Signature[] sigs = null;
        if (Build.VERSION.SDK_INT >= 28 && pi.signingInfo != null) {
            if (pi.signingInfo.hasMultipleSigners()) {
                throw new SecurityException("Недопустимо несколько подписантов");
            }
            sigs = pi.signingInfo.getApkContentsSigners();
        }
        if ((sigs == null || sigs.length == 0) && pi.signatures != null) {
            sigs = pi.signatures;
        }
        if (sigs == null || sigs.length == 0) return null;
        if (sigs.length != 1) throw new SecurityException("Недопустимое число подписантов: " + sigs.length);
        return MessageDigest.getInstance("SHA-256").digest(sigs[0].toByteArray());
    }

    private static boolean hasSystemInstallUi(Context ctx) {
        Intent i = new Intent("android.content.pm.action.CONFIRM_INSTALL");
        i.setPackage("com.android.packageinstaller");
        if (ctx.getPackageManager().resolveActivity(i, 0) != null) return true;
        return ctx.getPackageManager().resolveActivity(new Intent("android.content.pm.action.CONFIRM_INSTALL"), 0) != null;
    }

    private static void installViaPackageInstaller(Context ctx, File apkFile, StatusCallback cb) throws Exception {
        long total = apkFile.length();
        PackageInstaller installer = ctx.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params =
                new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        if (total > 0) params.setSize(total);

        int sessionId = installer.createSession(params);
        PackageInstaller.Session session = installer.openSession(sessionId);
        try (InputStream in = new FileInputStream(apkFile);
             OutputStream out = session.openWrite("acamera.apk", 0, total > 0 ? total : -1)) {
            byte[] buf = new byte[32768];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            session.fsync(out);
        } catch (Throwable t) {
            try { session.abandon(); } catch (Throwable ignored) {}
            throw t;
        }
        Intent recv = new Intent(ctx, InstallResultReceiver.class);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? 0x02000000 : 0);
        PendingIntent pi = PendingIntent.getBroadcast(ctx, sessionId, recv, flags);
        session.commit(pi.getIntentSender());
        session.close();
        cb.onStatus(L10n.t("upd_confirm"));
    }

    private static void installViaLocalAdb(Context ctx, File apkFile, StatusCallback cb) throws Exception {
        cb.onStatus(L10n.t("upd_adb_connect"));
        byte[] rnd = new byte[6];
        new SecureRandom().nextBytes(rnd);
        StringBuilder hex = new StringBuilder(12);
        for (byte b : rnd) hex.append(String.format(Locale.US, "%02x", b & 0xff));
        String remotePath = "/data/local/tmp/acamera_upd_" + hex + ".apk";
        String pkg = ctx.getPackageName();
        // Run entire install + trap cleanup + permission re-grant + relaunch inside a detached adbd shell
        // so that when pm install replaces and kills our own process, packageinstaller is ALWAYS re-enabled
        // and overlay/background permissions are restored cleanly!
        // Proven M-Wallet / Huawei Watch 3 self-update pattern:
        // Run synchronously in adb.shell() with `trap '' HUP PIPE TERM` so when `pm install -r`
        // kills our process (closing the ADB socket), the shell ignores HUP/PIPE/TERM, finishes
        // re-enabling packageinstaller, deletes temp APKs, restores appops, and relaunches MainActivity.
        String cmd = "trap '' HUP PIPE TERM; "
                + "trap 'pm enable com.android.packageinstaller >/dev/null 2>&1; rm -f " + remotePath + " >/dev/null 2>&1' EXIT; "
                + "OUT=$(pm install -r '" + remotePath + "' 2>&1); "
                + "case \"$OUT\" in *Success*) ;; *) "
                + "pm disable-user --user 0 com.android.packageinstaller >/dev/null 2>&1; "
                + "OUT=$(pm install -r '" + remotePath + "' 2>&1); "
                + "pm enable com.android.packageinstaller >/dev/null 2>&1;; esac; "
                + "rm -f '" + remotePath + "' >/dev/null 2>&1; "
                + "case \"$OUT\" in *Success*) "
                + "cmd appops set " + pkg + " SYSTEM_ALERT_WINDOW allow >/dev/null 2>&1; "
                + "dumpsys deviceidle whitelist +" + pkg + " >/dev/null 2>&1; "
                + "cmd appops set " + pkg + " RUN_IN_BACKGROUND allow >/dev/null 2>&1; "
                + "cmd appops set " + pkg + " RUN_ANY_IN_BACKGROUND allow >/dev/null 2>&1; "
                + "cmd appops set " + pkg + " WAKE_LOCK allow >/dev/null 2>&1; "
                + "cmd appops set " + pkg + " REQUEST_INSTALL_PACKAGES allow >/dev/null 2>&1; "
                + "(sleep 1; am start -n " + pkg + "/.MainActivity) </dev/null >/dev/null 2>&1 & "
                + "echo Success;; *) echo \"$OUT\";; esac";

        try (LocalAdbClient adb = LocalAdbClient.connectLocal(ctx, cb::onStatus)) {
            cb.onStatus(L10n.t("upd_pushing", 0));
            boolean pushed = false;
            try (InputStream in = new FileInputStream(apkFile)) {
                adb.pushStream(remotePath, in, apkFile.length(), MAX_APK_BYTES, (loaded, tot) -> {
                    int pct = tot > 0 ? (int) Math.min(100L, (loaded * 100L) / tot) : 0;
                    cb.onStatus(L10n.t("upd_pushing", pct));
                });
                pushed = true;
            } finally {
                if (!pushed) {
                    try { adb.shell("rm -f '" + remotePath + "'"); } catch (Throwable ignored) {}
                }
            }
            // Delete local cache file BEFORE triggering process-replacing pm install
            try { apkFile.delete(); } catch (Throwable ignored) {}
            cb.onStatus(L10n.t("upd_installing"));
            String out;
            try {
                out = adb.shell(cmd);
            } catch (IOException e) {
                // If pm install replaced us, Android kills our process with SIGKILL.
                // Wait 1.5s: if we are STILL alive, the connection actually broke without updating.
                try { Thread.sleep(1500L); } catch (InterruptedException ignored) {}
                throw new IOException("ADB disconnected during install: " + e.getMessage());
            }
            Log.i(TAG, "self-update shell out=" + out);
            if (out == null || !out.contains("Success")) {
                throw new IllegalStateException((out == null || out.isEmpty()) ? "pm install failed" : out);
            }
        }
    }

    public static boolean isValidReleaseTag(String tag) {
        return tag != null && SAFE_TAG_RE.matcher(tag).matches();
    }

    /** Semver comparator: pre-release suffixes (e.g. 0.4.0-rc1) sort lower than final release (0.4.0). */
    public static int compareVersions(String a, String b) {
        String aClean = a == null ? "0" : a.trim();
        String bClean = b == null ? "0" : b.trim();
        int aDash = aClean.indexOf('-');
        int bDash = bClean.indexOf('-');
        String aCore = aDash >= 0 ? aClean.substring(0, aDash) : aClean;
        String bCore = bDash >= 0 ? bClean.substring(0, bDash) : bClean;
        String[] pa = aCore.split("\\.");
        String[] pb = bCore.split("\\.");
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            long va = parseSafePart(i < pa.length ? pa[i] : "0");
            long vb = parseSafePart(i < pb.length ? pb[i] : "0");
            if (va != vb) return Long.compare(va, vb);
        }
        boolean aPre = aDash >= 0;
        boolean bPre = bDash >= 0;
        if (aPre != bPre) return aPre ? -1 : 1;
        if (aPre) {
            return aClean.substring(aDash + 1).compareTo(bClean.substring(bDash + 1));
        }
        return 0;
    }

    private static long parseSafePart(String s) {
        if (s == null || s.isEmpty()) return 0L;
        String digits = s.replaceAll("[^0-9]", "");
        if (digits.isEmpty()) return 0L;
        if (digits.length() > 12) digits = digits.substring(0, 12);
        try { return Long.parseLong(digits); } catch (NumberFormatException e) { return 0L; }
    }
}
