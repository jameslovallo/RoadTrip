package dev.freebuff.cardisplay;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

import androidx.core.content.FileProvider;

import org.lsposed.hiddenapibypass.HiddenApiBypass;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import rikka.shizuku.Shizuku;
import rikka.shizuku.ShizukuBinderWrapper;
import rikka.shizuku.SystemServiceHelper;

/**
 * Opens the system package installer through Shizuku with Play Store installer
 * metadata, so Android Auto accepts the Car App Library template entry.
 */
public final class ApkInstaller {
    private static final String TAG = "ApkInstaller";
    private static final String PLAY_STORE = "com.android.vending";
    private static final String AUTHORITY_SUFFIX = ".provider";
    private static final String UPDATE_DIR = "updates";
    private static final String CURRENT_APK = "roadtrip-current.apk";
    private static final String[] INSTALLER_PACKAGES = {
            "com.google.android.packageinstaller",
            "com.android.packageinstaller",
            "com.android.shell"
    };

    private ApkInstaller() {
    }

    public static void ensureShizukuReady() throws Exception {
        if (!Shizuku.pingBinder()) {
            throw new IllegalStateException("Shizuku is not running");
        }
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            throw new IllegalStateException("Shizuku permission is not granted");
        }
    }

    /** Returns true when the app was installed with Play Store installer metadata. */
    @SuppressWarnings("deprecation")
    public static boolean isInstalledAsPlayStore(Context context) {
        PackageManager pm = context.getPackageManager();
        String installer = null;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                installer = pm.getInstallSourceInfo(context.getPackageName())
                        .getInstallingPackageName();
            } else {
                installer = pm.getInstallerPackageName(context.getPackageName());
            }
        } catch (Throwable t) {
            Log.w(TAG, "Install source lookup failed", t);
        }
        return PLAY_STORE.equals(installer);
    }

    public static File updateDir(Context context) throws IOException {
        File dir = new File(context.getFilesDir(), UPDATE_DIR);
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("Could not create update directory");
        }
        return dir;
    }

    public static File copyCurrentApk(Context context) throws IOException {
        File source = new File(context.getApplicationInfo().sourceDir);
        if (!source.isFile()) {
            throw new IOException("Current APK not found");
        }
        File dir = updateDir(context);
        File target = new File(dir, CURRENT_APK);
        File temp = new File(dir, CURRENT_APK + ".part");
        copy(source, temp);
        if (target.exists()) {
            //noinspection ResultOfMethodCallIgnored
            target.delete();
        }
        if (!temp.renameTo(target)) {
            //noinspection ResultOfMethodCallIgnored
            temp.delete();
            throw new IOException("Could not store current APK");
        }
        return target;
    }

    /** Rejects an update that is not this package or is signed with another key. */
    public static void verifyUpdateApk(Context context, File apkFile) throws Exception {
        PackageManager pm = context.getPackageManager();
        PackageInfo archive = pm.getPackageArchiveInfo(apkFile.getAbsolutePath(),
                PackageManager.GET_SIGNING_CERTIFICATES);
        if (archive == null) {
            throw new SecurityException("Invalid APK");
        }
        if (!context.getPackageName().equals(archive.packageName)) {
            throw new SecurityException("Wrong package");
        }
        PackageInfo current = pm.getPackageInfo(context.getPackageName(),
                PackageManager.GET_SIGNING_CERTIFICATES);
        if (!sameSigners(current.signingInfo, archive.signingInfo)) {
            throw new SecurityException("APK signature mismatch");
        }
    }

    private static boolean sameSigners(SigningInfo current, SigningInfo archive)
            throws Exception {
        if (current == null || archive == null) {
            return false;
        }
        Signature[] left = current.getApkContentsSigners();
        Signature[] right = archive.getApkContentsSigners();
        if (left == null || right == null || left.length == 0
                || left.length != right.length) {
            return false;
        }
        return fingerprints(left).equals(fingerprints(right));
    }

    private static List<String> fingerprints(Signature[] signatures) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        List<String> result = new ArrayList<>();
        for (Signature signature : signatures) {
            byte[] hash = digest.digest(signature.toByteArray());
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte value : hash) {
                hex.append(String.format("%02x", value & 0xff));
            }
            result.add(hex.toString());
        }
        Collections.sort(result);
        return result;
    }

    public static void installAsPlayStore(Context context, File apkFile) throws Exception {
        Context app = context.getApplicationContext();
        ensureShizukuReady();
        if (apkFile == null || !apkFile.isFile()) {
            throw new IOException("APK not found");
        }
        try {
            HiddenApiBypass.addHiddenApiExemptions("");
        } catch (Throwable t) {
            Log.w(TAG, "Hidden API exemption failed", t);
        }

        Uri apkUri = FileProvider.getUriForFile(app,
                app.getPackageName() + AUTHORITY_SUFFIX, apkFile);
        for (String pkg : INSTALLER_PACKAGES) {
            try {
                app.grantUriPermission(pkg, apkUri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Throwable ignored) {
            }
        }

        Intent intent = new Intent(Intent.ACTION_INSTALL_PACKAGE);
        intent.setDataAndType(apkUri, "application/vnd.android.package-archive");
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        intent.putExtra(Intent.EXTRA_INSTALLER_PACKAGE_NAME, PLAY_STORE);
        intent.putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true);
        intent.putExtra("installerPackageName", PLAY_STORE);
        intent.putExtra("android.intent.extra.REFERRER_NAME", "android-app://" + PLAY_STORE);
        intent.putExtra(Intent.EXTRA_REFERRER, Uri.parse("android-app://" + PLAY_STORE));
        intent.putExtra("android.intent.extra.ORIGINATING_PACKAGE", PLAY_STORE);
        intent.putExtra(Intent.EXTRA_ORIGINATING_URI, Uri.parse(
                "https://play.google.com/store/apps/details?id=" + app.getPackageName()));
        intent.putExtra("android.content.pm.extra.INSTALL_REASON", 1);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            intent.putExtra("android.content.pm.extra.REQUEST_UPDATE_OWNERSHIP", true);
        }
        startActivityAsShell(intent);
        Log.i(TAG, "Installer opened for " + apkFile.getName());
    }

    private static void startActivityAsShell(Intent intent) throws Exception {
        IBinder binder = SystemServiceHelper.getSystemService("activity_task");
        if (binder == null) {
            binder = SystemServiceHelper.getSystemService("activity");
        }
        if (binder == null) {
            throw new IllegalStateException("Activity service unavailable");
        }
        ShizukuBinderWrapper wrapped = new ShizukuBinderWrapper(binder);
        Class<?> stub = Class.forName("android.app.IActivityTaskManager$Stub");
        Method asInterface = stub.getDeclaredMethod("asInterface", IBinder.class);
        asInterface.setAccessible(true);
        Object manager = asInterface.invoke(null, wrapped);
        if (manager == null) {
            throw new IllegalStateException("Activity service unavailable");
        }

        Method start = findStartActivityAsUser(manager.getClass().getMethods());
        if (start == null) {
            start = findStartActivityAsUser(manager.getClass().getDeclaredMethods());
        }
        if (start == null) {
            throw new NoSuchMethodException("startActivityAsUser");
        }
        start.setAccessible(true);
        Class<?>[] types = start.getParameterTypes();
        Object[] args = new Object[types.length];
        for (int i = 0; i < types.length; i++) {
            Class<?> type = types[i];
            if (type == Intent.class) {
                args[i] = intent;
            } else if (type == String.class && (i == 1 || i == 2)) {
                args[i] = "com.android.shell";
            } else if (type == int.class) {
                args[i] = 0;
            } else {
                args[i] = null;
            }
        }
        start.invoke(manager, args);
    }

    private static Method findStartActivityAsUser(Method[] methods) {
        for (Method method : methods) {
            if ("startActivityAsUser".equals(method.getName())) {
                return method;
            }
        }
        return null;
    }

    private static void copy(File source, File target) throws IOException {
        try (InputStream in = new FileInputStream(source);
             OutputStream out = new FileOutputStream(target)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
        }
    }
}
