package com.local.recorderpixelspoof;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.pm.FeatureInfo;
import android.os.Build;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class MainHook implements IXposedHookLoadPackage {

    private static final String TAG = "RecorderPixelSpoof";
    private static final String RECORDER_PKG = "com.google.android.apps.recorder";
    private static final AtomicBoolean HOOKS_INSTALLED = new AtomicBoolean(false);
    private static final AtomicBoolean CRASH_HANDLER_INSTALLED = new AtomicBoolean(false);

    // Pixel 5 (redfin, 骁龙平台 Android 14)：避开 Tensor / EdgeTPU 硬件独占调用
    private static final String SPOOF_MANUFACTURER = "Google";
    private static final String SPOOF_BRAND = "google";
    private static final String SPOOF_MODEL = "Pixel 5";
    private static final String SPOOF_DEVICE = "redfin";
    private static final String SPOOF_PRODUCT = "redfin";
    private static final String SPOOF_BOARD = "redfin";
    private static final String SPOOF_HARDWARE = "redfin";
    private static final String SPOOF_SKU = "GTT9Q";
    private static final String SPOOF_SOC_MANUFACTURER = "Qualcomm";
    private static final String SPOOF_SOC_MODEL = "SM7250";
    private static final String SPOOF_ID = "UP1A.231105.001.B2";
    private static final String SPOOF_FINGERPRINT =
            "google/redfin/redfin:14/UP1A.231105.001.B2/11260668:user/release-keys";

    private static final Set<String> ALLOW_FEATURES = new HashSet<>(Arrays.asList(
            "com.google.android.feature.PIXEL_EXPERIENCE",
            "com.google.android.feature.PIXEL_2017_EXPERIENCE",
            "com.google.android.feature.PIXEL_2018_EXPERIENCE",
            "com.google.android.feature.PIXEL_2019_EXPERIENCE",
            "com.google.android.feature.PIXEL_2019_MIDYEAR_EXPERIENCE",
            "com.google.android.feature.PIXEL_2020_EXPERIENCE",
            "com.google.android.feature.PIXEL_2020_MIDYEAR_EXPERIENCE",
            "com.google.android.feature.GOOGLE_BUILD",
            "com.google.android.feature.GOOGLE_EXPERIENCE",
            "com.google.android.feature.EXCHANGE_6_2",
            "com.google.android.apps.photos.NEXUS_PRELOAD",
            "com.google.android.apps.photos.nexus_preload"
    ));

    private static final String[] DENY_FEATURE_KEYWORDS = new String[]{
            "PIXEL_2021",
            "PIXEL_2022",
            "PIXEL_2023",
            "PIXEL_2024",
            "PIXEL_2025",
            "PIXEL_2026",
            "TENSOR",
            "EDGETPU",
            "AICORE"
    };

    private static final Map<String, String> SPOOF_PROPS = new HashMap<>();

    static {
        String[] partitions = new String[]{"", "system.", "system_ext.", "product.", "vendor.", "odm."};
        for (String p : partitions) {
            SPOOF_PROPS.put("ro.product." + p + "manufacturer", SPOOF_MANUFACTURER);
            SPOOF_PROPS.put("ro.product." + p + "brand", SPOOF_BRAND);
            SPOOF_PROPS.put("ro.product." + p + "model", SPOOF_MODEL);
            SPOOF_PROPS.put("ro.product." + p + "device", SPOOF_DEVICE);
            SPOOF_PROPS.put("ro.product." + p + "name", SPOOF_PRODUCT);
        }
        SPOOF_PROPS.put("ro.build.product", SPOOF_PRODUCT);
        SPOOF_PROPS.put("ro.product.board", SPOOF_BOARD);
        SPOOF_PROPS.put("ro.hardware", SPOOF_HARDWARE);
        SPOOF_PROPS.put("ro.boot.hardware.sku", SPOOF_SKU);
        SPOOF_PROPS.put("ro.build.id", SPOOF_ID);
        SPOOF_PROPS.put("ro.build.fingerprint", SPOOF_FINGERPRINT);
        SPOOF_PROPS.put("ro.system.build.fingerprint", SPOOF_FINGERPRINT);
        SPOOF_PROPS.put("ro.system_ext.build.fingerprint", SPOOF_FINGERPRINT);
        SPOOF_PROPS.put("ro.product.build.fingerprint", SPOOF_FINGERPRINT);
        SPOOF_PROPS.put("ro.vendor.build.fingerprint", SPOOF_FINGERPRINT);
        SPOOF_PROPS.put("ro.odm.build.fingerprint", SPOOF_FINGERPRINT);
        SPOOF_PROPS.put("ro.com.google.clientidbase", "android-google");
        SPOOF_PROPS.put("ro.soc.manufacturer", SPOOF_SOC_MANUFACTURER);
        SPOOF_PROPS.put("ro.soc.model", SPOOF_SOC_MODEL);
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!RECORDER_PKG.equals(lpparam.packageName)) {
            return;
        }
        if (!HOOKS_INSTALLED.compareAndSet(false, true)) {
            return;
        }

        spoofBuildFields();
        spoofSystemProperties(lpparam.classLoader);
        spoofPackageManager(lpparam.classLoader);
        hookLifecycleAndAutoSync();

        XposedBridge.log(TAG + ": v2.0.0 active (Pixel 5 redfin + AutoSync) for " + lpparam.processName);
    }

    private void spoofBuildFields() {
        setStaticFieldSafe(Build.class, "MANUFACTURER", SPOOF_MANUFACTURER);
        setStaticFieldSafe(Build.class, "BRAND", SPOOF_BRAND);
        setStaticFieldSafe(Build.class, "MODEL", SPOOF_MODEL);
        setStaticFieldSafe(Build.class, "DEVICE", SPOOF_DEVICE);
        setStaticFieldSafe(Build.class, "PRODUCT", SPOOF_PRODUCT);
        setStaticFieldSafe(Build.class, "BOARD", SPOOF_BOARD);
        setStaticFieldSafe(Build.class, "HARDWARE", SPOOF_HARDWARE);
        setStaticFieldSafe(Build.class, "SKU", SPOOF_SKU);
        setStaticFieldSafe(Build.class, "ODM_SKU", SPOOF_SKU);
        setStaticFieldSafe(Build.class, "SOC_MANUFACTURER", SPOOF_SOC_MANUFACTURER);
        setStaticFieldSafe(Build.class, "SOC_MODEL", SPOOF_SOC_MODEL);
        setStaticFieldSafe(Build.class, "ID", SPOOF_ID);
        setStaticFieldSafe(Build.class, "FINGERPRINT", SPOOF_FINGERPRINT);
        setStaticFieldSafe(Build.class, "TAGS", "release-keys");
        setStaticFieldSafe(Build.class, "TYPE", "user");
    }

    private void setStaticFieldSafe(Class<?> clazz, String fieldName, Object value) {
        try {
            if (XposedHelpers.findFieldIfExists(clazz, fieldName) != null) {
                XposedHelpers.setStaticObjectField(clazz, fieldName, value);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": failed to set Build." + fieldName + ": " + t);
        }
    }

    private void spoofSystemProperties(ClassLoader classLoader) {
        Class<?> spClass = XposedHelpers.findClassIfExists("android.os.SystemProperties", classLoader);
        if (spClass == null) {
            return;
        }
        XC_MethodHook hook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (param.args == null || param.args.length == 0 || !(param.args[0] instanceof String)) {
                    return;
                }
                String key = (String) param.args[0];
                String spoofed = SPOOF_PROPS.get(key);
                if (spoofed != null) {
                    param.setResult(spoofed);
                }
            }
        };
        try {
            XposedHelpers.findAndHookMethod(spClass, "get", String.class, hook);
        } catch (Throwable ignored) {
        }
        try {
            XposedHelpers.findAndHookMethod(spClass, "get", String.class, String.class, hook);
        } catch (Throwable ignored) {
        }
    }

    private static boolean isDeniedFeature(String feature) {
        String upper = feature.toUpperCase(Locale.ROOT);
        for (String kw : DENY_FEATURE_KEYWORDS) {
            if (upper.contains(kw)) {
                return true;
            }
        }
        return false;
    }

    private void spoofPackageManager(ClassLoader classLoader) {
        Class<?> pmClass = XposedHelpers.findClassIfExists(
                "android.app.ApplicationPackageManager", classLoader
        );
        if (pmClass == null) {
            return;
        }

        // 1. hasSystemFeature(String) & hasSystemFeature(String, int)
        XC_MethodHook hasFeatureHook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (param.args == null || param.args.length == 0 || !(param.args[0] instanceof String)) {
                    return;
                }
                String feature = (String) param.args[0];
                if (ALLOW_FEATURES.contains(feature)) {
                    param.setResult(true);
                    return;
                }
                if (isDeniedFeature(feature)) {
                    param.setResult(false);
                }
            }
        };
        try {
            XposedHelpers.findAndHookMethod(pmClass, "hasSystemFeature", String.class, hasFeatureHook);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook hasSystemFeature(String) failed: " + t);
        }
        try {
            XposedHelpers.findAndHookMethod(pmClass, "hasSystemFeature", String.class, int.class, hasFeatureHook);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook hasSystemFeature(String, int) failed: " + t);
        }

        // 2. getSystemAvailableFeatures()：补齐 Pixel FeatureInfo 列表并过滤 Tensor/AICore
        try {
            XposedHelpers.findAndHookMethod(pmClass, "getSystemAvailableFeatures", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object res = param.getResult();
                    FeatureInfo[] original = (res instanceof FeatureInfo[])
                            ? (FeatureInfo[]) res
                            : new FeatureInfo[0];
                    List<FeatureInfo> merged = new ArrayList<>(original.length + ALLOW_FEATURES.size());
                    Set<String> existing = new HashSet<>();
                    for (FeatureInfo info : original) {
                        if (info == null) {
                            continue;
                        }
                        if (info.name != null && isDeniedFeature(info.name)) {
                            continue;
                        }
                        merged.add(info);
                        if (info.name != null) {
                            existing.add(info.name);
                        }
                    }
                    for (String feat : ALLOW_FEATURES) {
                        if (!existing.contains(feat)) {
                            FeatureInfo fi = new FeatureInfo();
                            fi.name = feat;
                            merged.add(fi);
                            existing.add(feat);
                        }
                    }
                    param.setResult(merged.toArray(new FeatureInfo[0]));
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook getSystemAvailableFeatures failed: " + t);
        }

        // 3. getInstallerPackageName(String)：侧载包伪装为 Play 商店安装来源
        try {
            XposedHelpers.findAndHookMethod(pmClass, "getInstallerPackageName", String.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args != null && param.args.length > 0 && RECORDER_PKG.equals(param.args[0])) {
                        param.setResult("com.android.vending");
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook getInstallerPackageName failed: " + t);
        }
    }

    private void hookLifecycleAndAutoSync() {
        try {
            XposedHelpers.findAndHookMethod(Application.class, "onCreate", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    Object self = param.thisObject;
                    if (self instanceof Application) {
                        installCrashLogger((Application) self);
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object self = param.thisObject;
                    if (self instanceof Application) {
                        AutoRecorderSync.init((Application) self);
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook Application.onCreate failed: " + t);
        }

        try {
            XposedHelpers.findAndHookMethod(Activity.class, "onResume", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object self = param.thisObject;
                    if (self instanceof Activity) {
                        Context appCtx = ((Activity) self).getApplicationContext();
                        if (appCtx != null) {
                            AutoRecorderSync.requestSyncDebounced(appCtx, 1200L);
                        }
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook Activity.onResume failed: " + t);
        }
    }

    private void installCrashLogger(final Application app) {
        if (!CRASH_HANDLER_INSTALLED.compareAndSet(false, true)) {
            return;
        }
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread thread, Throwable throwable) {
                try {
                    StringWriter sw = new StringWriter();
                    PrintWriter pw = new PrintWriter(sw);
                    String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
                    pw.println("=== RecorderPixelSpoof Crash Dump (" + ts + ") ===");
                    pw.println("Thread: " + thread.getName());
                    throwable.printStackTrace(pw);
                    pw.flush();
                    String dump = sw.toString();

                    XposedBridge.log(TAG + " CRASH:
" + dump);

                    File outFile = new File(app.getFilesDir(), "last_crash.txt");
                    FileOutputStream fos = null;
                    try {
                        fos = new FileOutputStream(outFile, false);
                        fos.write(dump.getBytes(StandardCharsets.UTF_8));
                    } finally {
                        if (fos != null) {
                            try {
                                fos.close();
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
                if (prev != null) {
                    prev.uncaughtException(thread, throwable);
                }
            }
        });
    }
}
