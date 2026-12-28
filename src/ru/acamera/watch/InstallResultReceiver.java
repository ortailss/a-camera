package ru.acamera.watch;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.ResolveInfo;
import android.widget.Toast;

/**
 * Fallback PackageInstaller callback receiver for devices with standard CONFIRM_INSTALL UI.
 */
public final class InstallResultReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        L10n.init(context);
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);

        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null && isTrustedInstallerIntent(context, confirm)) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try {
                    context.startActivity(confirm);
                } catch (Throwable t) {
                    Toast.makeText(context, L10n.t("upd_err_prefix", String.valueOf(t.getMessage())), Toast.LENGTH_LONG).show();
                }
            }
        } else if (status == PackageInstaller.STATUS_SUCCESS) {
            Toast.makeText(context, L10n.t("upd_done_toast"), Toast.LENGTH_SHORT).show();
        } else if (status == PackageInstaller.STATUS_FAILURE_ABORTED) {
            Toast.makeText(context, L10n.t("upd_cancel_toast"), Toast.LENGTH_SHORT).show();
        } else {
            String err = (msg != null && !msg.isEmpty()) ? msg : ("code " + status);
            Toast.makeText(context, L10n.t("upd_err_prefix", err), Toast.LENGTH_LONG).show();
        }
    }

    private static boolean isTrustedInstallerIntent(Context context, Intent confirm) {
        try {
            ResolveInfo ri = context.getPackageManager().resolveActivity(confirm, 0);
            if (ri == null || ri.activityInfo == null || ri.activityInfo.applicationInfo == null) return false;
            boolean isSystem = (ri.activityInfo.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
            String pkg = ri.activityInfo.packageName;
            return isSystem && pkg != null && (pkg.contains("packageinstaller") || pkg.equals("android"));
        } catch (Throwable t) {
            return false;
        }
    }
}
