package com.local.recorderpixelspoof;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

public final class AudioCompatHook {

    private static final String TAG = "RecorderAudioCompat";
    private static final String LOG_FILE = "audio_compat.log";
    private static final String FORCE_MONO_FLAG = "force_mono";

    private static final AtomicBoolean INSTALLED = new AtomicBoolean(false);
    private static final Object LOG_LOCK = new Object();
    private static final ConcurrentHashMap<Integer, Integer> READ_LOG_COUNTS = new ConcurrentHashMap<>();
    private static final ThreadLocal<Boolean> IN_ATTR_REDIRECT = new ThreadLocal<>();

    private static volatile File filesDir = null;

    private AudioCompatHook() {
    }

    public static void attachContext(Context ctx) {
        if (ctx != null) {
            try {
                filesDir = ctx.getFilesDir();
            } catch (Throwable ignored) {
            }
        }
    }

    public static void install(ClassLoader classLoader) {
        if (!INSTALLED.compareAndSet(false, true)) {
            return;
        }
        hookAudioRecordBuilder();
        hookAudioRecordConstructors();
        hookAudioRecordControls();
        hookAudioRecordReadMonitor();
        hookMediaRecorder();
        hookAudioManagerParams();
        logLine("AudioCompatHook installed (force_mono flag=" + isForceMonoEnabled() + ")");
    }

    private static boolean isForceMonoEnabled() {
        File dir = filesDir;
        return dir != null && new File(dir, FORCE_MONO_FLAG).exists();
    }

    private static void hookAudioRecordBuilder() {
        try {
            XposedHelpers.findAndHookMethod(
                    AudioRecord.Builder.class,
                    "setAudioSource",
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (param.args == null || param.args.length == 0 || !(param.args[0] instanceof Integer)) {
                                return;
                            }
                            int orig = (Integer) param.args[0];
                            if (orig != MediaRecorder.AudioSource.MIC) {
                                param.args[0] = MediaRecorder.AudioSource.MIC;
                                logLine("Builder.setAudioSource: " + orig + " -> MIC(1)");
                            } else {
                                logLine("Builder.setAudioSource: already MIC(1)");
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            logLine("hook Builder.setAudioSource failed: " + t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    AudioRecord.Builder.class,
                    "setAudioAttributes",
                    AudioAttributes.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (Boolean.TRUE.equals(IN_ATTR_REDIRECT.get())) {
                                return;
                            }
                            if (param.args == null || param.args.length == 0 || !(param.args[0] instanceof AudioAttributes)) {
                                return;
                            }
                            AudioAttributes attrs = (AudioAttributes) param.args[0];
                            int preset = -1;
                            try {
                                Object p = XposedHelpers.callMethod(attrs, "getCapturePreset");
                                if (p instanceof Integer) {
                                    preset = (Integer) p;
                                }
                            } catch (Throwable ignored) {
                            }
                            if (preset != MediaRecorder.AudioSource.MIC) {
                                logLine("Builder.setAudioAttributes: capturePreset=" + preset + " -> redirect to MIC(1)");
                                IN_ATTR_REDIRECT.set(Boolean.TRUE);
                                try {
                                    AudioRecord.Builder builder = (AudioRecord.Builder) param.thisObject;
                                    builder.setAudioSource(MediaRecorder.AudioSource.MIC);
                                    param.setResult(builder);
                                } finally {
                                    IN_ATTR_REDIRECT.set(Boolean.FALSE);
                                }
                            } else {
                                logLine("Builder.setAudioAttributes: capturePreset already MIC(1)");
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            logLine("hook Builder.setAudioAttributes failed: " + t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    AudioRecord.Builder.class,
                    "setAudioFormat",
                    AudioFormat.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (param.args == null || param.args.length == 0 || !(param.args[0] instanceof AudioFormat)) {
                                return;
                            }
                            AudioFormat fmt = (AudioFormat) param.args[0];
                            int chCount = fmt.getChannelCount();
                            int chMask = fmt.getChannelMask();
                            int chIdx = fmt.getChannelIndexMask();
                            int sr = fmt.getSampleRate();
                            int enc = fmt.getEncoding();
                            logLine("Builder.setAudioFormat: sr=" + sr + " ch=" + chCount
                                    + " mask=" + chMask + " idxMask=" + chIdx + " enc=" + enc);

                            if (chIdx != 0 || (isForceMonoEnabled() && chCount > 1)) {
                                try {
                                    AudioFormat.Builder fb = new AudioFormat.Builder()
                                            .setEncoding(enc)
                                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO);
                                    if (sr > 0) {
                                        fb.setSampleRate(sr);
                                    }
                                    param.args[0] = fb.build();
                                    logLine("Builder.setAudioFormat -> downgraded to CHANNEL_IN_MONO(16)");
                                } catch (Throwable e) {
                                    logLine("Builder.setAudioFormat downgrade failed: " + e);
                                }
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            logLine("hook Builder.setAudioFormat failed: " + t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    AudioRecord.Builder.class,
                    "build",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            Object res = param.getResult();
                            if (res instanceof AudioRecord) {
                                AudioRecord rec = (AudioRecord) res;
                                logLine("Builder.build -> id=" + System.identityHashCode(rec)
                                        + " state=" + rec.getState()
                                        + " src=" + rec.getAudioSource()
                                        + " sr=" + rec.getSampleRate()
                                        + " ch=" + rec.getChannelCount()
                                        + " cfg=" + rec.getChannelConfiguration()
                                        + " fmt=" + rec.getAudioFormat()
                                        + " session=" + rec.getAudioSessionId());
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            logLine("hook Builder.build failed: " + t);
        }
    }

    private static void hookAudioRecordConstructors() {
        try {
            XposedBridge.hookAllConstructors(AudioRecord.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args != null && param.args.length >= 5 && param.args[0] instanceof Integer) {
                        int origSrc = (Integer) param.args[0];
                        if (origSrc != MediaRecorder.AudioSource.MIC) {
                            param.args[0] = MediaRecorder.AudioSource.MIC;
                            logLine("AudioRecord<init>: src " + origSrc + " -> MIC(1)");
                        }
                        if (isForceMonoEnabled() && param.args[2] instanceof Integer) {
                            int origCh = (Integer) param.args[2];
                            if (origCh != AudioFormat.CHANNEL_IN_MONO) {
                                param.args[2] = AudioFormat.CHANNEL_IN_MONO;
                                logLine("AudioRecord<init>: chCfg " + origCh + " -> MONO(16)");
                            }
                        }
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.thisObject instanceof AudioRecord) {
                        AudioRecord rec = (AudioRecord) param.thisObject;
                        logLine("AudioRecord<init> done: id=" + System.identityHashCode(rec)
                                + " state=" + rec.getState()
                                + " src=" + rec.getAudioSource()
                                + " sr=" + rec.getSampleRate()
                                + " ch=" + rec.getChannelCount());
                    }
                }
            });
        } catch (Throwable t) {
            logLine("hook AudioRecord constructors failed: " + t);
        }
    }

    private static void hookAudioRecordControls() {
        try {
            XposedHelpers.findAndHookMethod(
                    AudioRecord.class,
                    "setPreferredDevice",
                    AudioDeviceInfo.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (param.args == null || param.args.length == 0) {
                                return;
                            }
                            Object arg = param.args[0];
                            if (arg instanceof AudioDeviceInfo) {
                                AudioDeviceInfo info = (AudioDeviceInfo) arg;
                                int type = info.getType();
                                logLine("setPreferredDevice: type=" + type
                                        + " id=" + info.getId()
                                        + " name=" + info.getProductName());
                                // 仅拦截内置麦克风定向绑定（Pixel 双麦/副麦在 vivo HAL 上常输出静音），保留蓝牙/USB外麦
                                if (type == AudioDeviceInfo.TYPE_BUILTIN_MIC) {
                                    param.args[0] = null;
                                    logLine("setPreferredDevice: TYPE_BUILTIN_MIC -> null (default mic)");
                                }
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            logLine("hook setPreferredDevice failed: " + t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    AudioRecord.class,
                    "setPreferredMicrophoneDirection",
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            logLine("setPreferredMicrophoneDirection(" + param.args[0] + ") -> bypassed");
                            param.setResult(Boolean.TRUE);
                        }
                    }
            );
        } catch (Throwable t) {
            logLine("hook setPreferredMicrophoneDirection failed: " + t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    AudioRecord.class,
                    "setPreferredMicrophoneFieldDimension",
                    float.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            logLine("setPreferredMicrophoneFieldDimension(" + param.args[0] + ") -> bypassed");
                            param.setResult(Boolean.TRUE);
                        }
                    }
            );
        } catch (Throwable t) {
            logLine("hook setPreferredMicrophoneFieldDimension failed: " + t);
        }

        try {
            XposedBridge.hookAllMethods(AudioRecord.class, "startRecording", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.thisObject instanceof AudioRecord) {
                        AudioRecord rec = (AudioRecord) param.thisObject;
                        int id = System.identityHashCode(rec);
                        READ_LOG_COUNTS.put(id, 0);
                        logLine("startRecording: id=" + id
                                + " recordingState=" + rec.getRecordingState()
                                + " src=" + rec.getAudioSource()
                                + " sr=" + rec.getSampleRate()
                                + " ch=" + rec.getChannelCount());
                    }
                }
            });
        } catch (Throwable t) {
            logLine("hook startRecording failed: " + t);
        }
    }

    private static void hookAudioRecordReadMonitor() {
        try {
            XposedBridge.hookAllMethods(AudioRecord.class, "read", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.thisObject == null || param.args == null || param.args.length == 0) {
                        return;
                    }
                    int id = System.identityHashCode(param.thisObject);
                    Integer prev = READ_LOG_COUNTS.get(id);
                    int count = (prev == null) ? 0 : prev;
                    if (count >= 3) {
                        return;
                    }
                    if (READ_LOG_COUNTS.size() > 64) {
                        READ_LOG_COUNTS.clear();
                    }
                    READ_LOG_COUNTS.put(id, count + 1);

                    Object res = param.getResult();
                    int n = (res instanceof Integer) ? (Integer) res : -999;
                    Object buf = param.args[0];
                    int maxAmp = -1;
                    String bufType = (buf == null) ? "null" : buf.getClass().getSimpleName();

                    try {
                        if (n > 0 && buf instanceof byte[]) {
                            byte[] arr = (byte[]) buf;
                            int off = (param.args.length > 1 && param.args[1] instanceof Integer)
                                    ? (Integer) param.args[1] : 0;
                            int end = Math.min(arr.length, off + n);
                            maxAmp = 0;
                            for (int i = off; i + 1 < end; i += 2) {
                                short s = (short) ((arr[i] & 0xFF) | ((arr[i + 1] & 0xFF) << 8));
                                int a = Math.abs((int) s);
                                if (a > maxAmp) {
                                    maxAmp = a;
                                }
                            }
                        } else if (n > 0 && buf instanceof short[]) {
                            short[] arr = (short[]) buf;
                            int off = (param.args.length > 1 && param.args[1] instanceof Integer)
                                    ? (Integer) param.args[1] : 0;
                            int end = Math.min(arr.length, off + n);
                            maxAmp = 0;
                            for (int i = off; i < end; i++) {
                                int a = Math.abs((int) arr[i]);
                                if (a > maxAmp) {
                                    maxAmp = a;
                                }
                            }
                        } else if (n > 0 && buf instanceof float[]) {
                            float[] arr = (float[]) buf;
                            int off = (param.args.length > 1 && param.args[1] instanceof Integer)
                                    ? (Integer) param.args[1] : 0;
                            int end = Math.min(arr.length, off + n);
                            maxAmp = 0;
                            for (int i = off; i < end; i++) {
                                int a = Math.round(Math.abs(arr[i]) * 32767.0f);
                                if (a > maxAmp) {
                                    maxAmp = a;
                                }
                            }
                        } else if (n > 0 && buf instanceof ByteBuffer) {
                            ByteBuffer dup = ((ByteBuffer) buf).duplicate();
                            dup.order(ByteOrder.LITTLE_ENDIAN);
                            int end = Math.min(dup.capacity(), n);
                            maxAmp = 0;
                            for (int i = 0; i + 1 < end; i += 2) {
                                int a = Math.abs((int) dup.getShort(i));
                                if (a > maxAmp) {
                                    maxAmp = a;
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    }

                    logLine("read#" + (count + 1) + " id=" + id + " ret=" + n
                            + " type=" + bufType + " maxAmp=" + maxAmp);
                }
            });
        } catch (Throwable t) {
            logLine("hook AudioRecord.read failed: " + t);
        }
    }

    private static void hookMediaRecorder() {
        try {
            XposedHelpers.findAndHookMethod(
                    MediaRecorder.class,
                    "setAudioSource",
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (param.args == null || param.args.length == 0 || !(param.args[0] instanceof Integer)) {
                                return;
                            }
                            int orig = (Integer) param.args[0];
                            if (orig != MediaRecorder.AudioSource.MIC) {
                                param.args[0] = MediaRecorder.AudioSource.MIC;
                                logLine("MediaRecorder.setAudioSource: " + orig + " -> MIC(1)");
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            logLine("hook MediaRecorder.setAudioSource failed: " + t);
        }
    }

    private static void hookAudioManagerParams() {
        try {
            XposedHelpers.findAndHookMethod(
                    AudioManager.class,
                    "setParameters",
                    String.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (param.args != null && param.args.length > 0 && param.args[0] instanceof String) {
                                logLine("AudioManager.setParameters: " + param.args[0]);
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            logLine("hook AudioManager.setParameters failed: " + t);
        }
    }

    private static void logLine(String msg) {
        XposedBridge.log(TAG + ": " + msg);
        File dir = filesDir;
        if (dir == null) {
            return;
        }
        synchronized (LOG_LOCK) {
            FileOutputStream fos = null;
            try {
                File f = new File(dir, LOG_FILE);
                boolean append = !(f.exists() && f.length() > 128 * 1024);
                String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(new Date());
                String line = "[" + ts + "] " + msg + "\n";
                fos = new FileOutputStream(f, append);
                fos.write(line.getBytes(StandardCharsets.UTF_8));
            } catch (Throwable ignored) {
            } finally {
                if (fos != null) {
                    try {
                        fos.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
    }
}
