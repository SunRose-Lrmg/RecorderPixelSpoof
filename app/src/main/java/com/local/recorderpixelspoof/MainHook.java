package com.local.recorderpixelspoof;

import android.os.Build;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class MainHook implements IXposedHookLoadPackage {

    private static final String TAG = "RecorderPixelSpoof";
    private static final String RECORDER_PKG = "com.google.android.apps.recorder";

    // Pixel 5 (redfin, 骁龙平台 Android 14)：避开 Tensor / EdgeTPU 硬件独占调用导致闪退
    private static final String SPOOF_MANUFACTURER = "Google";
    private static final String SPOOF_BRAND = "google";
    private static final String SPOOF_MODEL = "Pixel 5";
    private static final String SPOOF_DEVICE = "redfin";
    private static final String SPOOF_PRODUCT = "redfin";
    private static final String SPOOF_BOARD = "redfin";
    private static final String SPOOF_HARDWARE = "redfin";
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
            "com.google.android.feature.EXCHANGE_6_2"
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
        SPOOF_PROPS.put("ro.product.manufacturer", SPOOF_MANUFACTURER);
        SPOOF_PROPS.put("ro.product.system.manufacturer", SPOOF_MANUFACTURER);
        SPOOF_PROPS.put("ro.product.vendor.manufacturer", SPOOF_MANUFACTURER);
        SPOOF_PROPS.put("ro.product.brand", SPOOF_BRAND);
        SPOOF_PROPS.put("ro.product.system.brand", SPOOF_BRAND);
        SPOOF_PROPS.put("ro.product.vendor.brand", SPOOF_BRAND);
        SPOOF_PROPS.put("ro.product.model", SPOOF_MODEL);
        SPOOF_PROPS.put("ro.product.system.model", SPOOF_MODEL);
        SPOOF_PROPS.put("ro.product.vendor.model", SPOOF_MODEL);
        SPOOF_PROPS.put("ro.product.device", SPOOF_DEVICE);
        SPOOF_PROPS.put("ro.product.system.device", SPOOF_DEVICE);
        SPOOF_PROPS.put("ro.product.vendor.device", SPOOF_DEVICE);
        SPOOF_PROPS.put("ro.product.name", SPOOF_PRODUCT);
        SPOOF_PROPS.put("ro.product.system.name", SPOOF_PRODUCT);
        SPOOF_PROPS.put("ro.build.product", SPOOF_PRODUCT);
        SPOOF_PROPS.put("ro.product.board", SPOOF_BOARD);
        SPOOF_PROPS.put("ro.hardware", SPOOF_HARDWARE);
        SPOOF_PROPS.put("ro.build.id", SPOOF_ID);
        SPOOF_PROPS.put("ro.build.fingerprint", SPOOF_FINGERPRINT);
        SPOOF_PROPS.put("ro.system.build.fingerprint", SPOOF_FINGERPRINT);
        SPOOF_PROPS.put("ro.vendor.build.fingerprint", SPOOF_FINGERPRINT);
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!RECORDER_PKG.equals(lpparam.packageName)) {
            return;
        }
        spoofBuildFields();
        spoofSystemProperties(lpparam.classLoader);
        spoofSystemFeatures(lpparam.classLoader);
        XposedBridge.log(TAG + ": spoofed Pixel 5 (redfin) for " + RECORDER_PKG);
    }

    private void spoofBuildFields() {
        setStaticFieldSafe(Build.class, "MANUFACTURER", SPOOF_MANUFACTURER);
        setStaticFieldSafe(Build.class, "BRAND", SPOOF_BRAND);
        setStaticFieldSafe(Build.class, "MODEL", SPOOF_MODEL);
        setStaticFieldSafe(Build.class, "DEVICE", SPOOF_DEVICE);
        setStaticFieldSafe(Build.class, "PRODUCT", SPOOF_PRODUCT);
        setStaticFieldSafe(Build.class, "BOARD", SPOOF_BOARD);
        setStaticFieldSafe(Build.class, "HARDWARE", SPOOF_HARDWARE);
        setStaticFieldSafe(Build.class, "ID", SPOOF_ID);
        setStaticFieldSafe(Build.class, "FINGERPRINT", SPOOF_FINGERPRINT);
        setStaticFieldSafe(Build.class, "TAGS", "release-keys");
        setStaticFieldSafe(Build.class, "TYPE", "user");
    }

    private void setStaticFieldSafe(Class<?> clazz, String fieldName, Object value) {
        try {
            XposedHelpers.setStaticObjectField(clazz, fieldName, value);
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

    private void spoofSystemFeatures(ClassLoader classLoader) {
        Class<?> pmClass = XposedHelpers.findClassIfExists(
                "android.app.ApplicationPackageManager", classLoader
        );
        if (pmClass == null) {
            return;
        }
        XC_MethodHook hook = new XC_MethodHook() {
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
                String upper = feature.toUpperCase(Locale.ROOT);
                for (String kw : DENY_FEATURE_KEYWORDS) {
                    if (upper.contains(kw)) {
                        param.setResult(false);
                        return;
                    }
                }
            }
        };
        try {
            XposedHelpers.findAndHookMethod(pmClass, "hasSystemFeature", String.class, hook);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook hasSystemFeature(String) failed: " + t);
        }
        try {
            XposedHelpers.findAndHookMethod(pmClass, "hasSystemFeature", String.class, int.class, hook);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook hasSystemFeature(String, int) failed: " + t);
        }
    }
}
