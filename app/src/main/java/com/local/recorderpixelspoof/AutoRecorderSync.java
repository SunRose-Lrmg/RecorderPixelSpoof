package com.local.recorderpixelspoof;

import android.app.Application;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.FileObserver;
import android.os.SystemClock;
import android.provider.MediaStore;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.XposedBridge;

public final class AutoRecorderSync {

    private static final String TAG = "RecorderAutoSync";
    private static final String WATCH_DIR = "/storage/emulated/0/Recordings/Record";
    private static final String LEDGER_FILE = "auto_sync_ledger.txt";
    private static final String LOG_FILE = "auto_sync.log";

    private static final Set<String> AUDIO_EXTS = new HashSet<>(Arrays.asList(
            ".m4a", ".mp4", ".aac", ".mp3", ".wav", ".ogg", ".opus", ".amr", ".3gp", ".flac"
    ));

    private static final AtomicBoolean INITIALIZED = new AtomicBoolean(false);
    private static final AtomicBoolean SYNC_RUNNING = new AtomicBoolean(false);
    private static final Object LOCK = new Object();

    private static final ScheduledExecutorService EXECUTOR = Executors.newSingleThreadScheduledExecutor();
    private static final List<FileObserver> OBSERVERS = new ArrayList<>();
    private static volatile ScheduledFuture<?> pendingTask = null;
    private static volatile long lastSyncAt = 0L;

    private AutoRecorderSync() {
    }

    public static void init(final Application app) {
        if (!INITIALIZED.compareAndSet(false, true)) {
            return;
        }
        final Context appCtx = app.getApplicationContext();
        EXECUTOR.schedule(new Runnable() {
            @Override
            public void run() {
                try {
                    setupFileObservers(appCtx);
                    syncNow(appCtx, "startup");
                } catch (Throwable t) {
                    logLine(appCtx, "init error: " + t);
                }
            }
        }, 2500L, TimeUnit.MILLISECONDS);
    }

    public static void requestSyncDebounced(final Context appCtx, long delayMs) {
        long now = SystemClock.elapsedRealtime();
        if (now - lastSyncAt < 8000L) {
            return;
        }
        scheduleSync(appCtx, delayMs, "resume");
    }

    private static void scheduleSync(final Context appCtx, long delayMs, final String reason) {
        synchronized (LOCK) {
            if (pendingTask != null && !pendingTask.isDone()) {
                pendingTask.cancel(false);
            }
            pendingTask = EXECUTOR.schedule(new Runnable() {
                @Override
                public void run() {
                    try {
                        syncNow(appCtx, reason);
                    } catch (Throwable t) {
                        logLine(appCtx, "sync error (" + reason + "): " + t);
                    }
                }
            }, delayMs, TimeUnit.MILLISECONDS);
        }
    }

    private static void setupFileObservers(final Context appCtx) {
        synchronized (LOCK) {
            for (FileObserver obs : OBSERVERS) {
                try {
                    obs.stopWatching();
                } catch (Throwable ignored) {
                }
            }
            OBSERVERS.clear();

            File root = new File(WATCH_DIR);
            if (!root.exists() || !root.isDirectory()) {
                logLine(appCtx, "watch dir not found yet: " + WATCH_DIR);
                return;
            }
            List<File> dirs = new ArrayList<>();
            collectDirs(root, 0, 3, dirs);
            int mask = FileObserver.CLOSE_WRITE | FileObserver.MOVED_TO | FileObserver.CREATE;
            for (final File dir : dirs) {
                try {
                    FileObserver observer = new FileObserver(dir, mask) {
                        @Override
                        public void onEvent(int event, String path) {
                            if (path == null) {
                                return;
                            }
                            if ((event & FileObserver.CREATE) != 0) {
                                File child = new File(dir, path);
                                if (child.isDirectory()) {
                                    scheduleSync(appCtx, 2000L, "new_dir");
                                    return;
                                }
                            }
                            if (isSupportedAudioName(path)) {
                                scheduleSync(appCtx, 1800L, "file_event:" + path);
                            }
                        }
                    };
                    observer.startWatching();
                    OBSERVERS.add(observer);
                } catch (Throwable t) {
                    logLine(appCtx, "FileObserver failed on " + dir.getAbsolutePath() + ": " + t);
                }
            }
            logLine(appCtx, "FileObserver active on " + OBSERVERS.size() + " dir(s) under " + WATCH_DIR);
        }
    }

    private static void collectDirs(File dir, int depth, int maxDepth, List<File> out) {
        out.add(dir);
        if (depth >= maxDepth) {
            return;
        }
        File[] children = dir.listFiles();
        if (children == null) {
            return;
        }
        for (File c : children) {
            if (c != null && c.isDirectory() && !c.getName().startsWith(".")) {
                collectDirs(c, depth + 1, maxDepth, out);
            }
        }
    }

    private static boolean isSupportedAudioName(String name) {
        if (name == null) {
            return false;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        for (String ext : AUDIO_EXTS) {
            if (lower.endsWith(ext)) {
                return true;
            }
        }
        return false;
    }

    private static final class AudioSource {
        final String key;
        final String displayTitle;
        final String ext;
        final long size;
        final long mtimeMs;
        final File directFile;
        final Uri mediaUri;

        AudioSource(String key, String displayTitle, String ext, long size, long mtimeMs, File directFile, Uri mediaUri) {
            this.key = key;
            this.displayTitle = displayTitle;
            this.ext = ext;
            this.size = size;
            this.mtimeMs = mtimeMs;
            this.directFile = directFile;
            this.mediaUri = mediaUri;
        }
    }

    private static void syncNow(Context appCtx, String reason) {
        if (!SYNC_RUNNING.compareAndSet(false, true)) {
            return;
        }
        try {
            lastSyncAt = SystemClock.elapsedRealtime();

            List<AudioSource> sources = discoverAudioSources(appCtx);
            if (sources.isEmpty()) {
                logLine(appCtx, "scan(" + reason + "): 0 audio files readable in " + WATCH_DIR);
                return;
            }

            Set<String> ledger = loadLedger(appCtx);
            List<AudioSource> pending = new ArrayList<>();
            for (AudioSource src : sources) {
                if (!ledger.contains(src.key)) {
                    pending.add(src);
                }
            }
            if (pending.isEmpty()) {
                return;
            }

            File filesDir = appCtx.getFilesDir();
            File sampleM4a = findFirstM4a(filesDir);
            File recDir = (sampleM4a != null && sampleM4a.getParentFile() != null)
                    ? sampleM4a.getParentFile()
                    : new File(filesDir, "recordings");
            if (!recDir.exists()) {
                recDir.mkdirs();
            }

            File dbDir = new File(appCtx.getApplicationInfo().dataDir, "databases");
            TemplateMatch match = findTemplateMatch(dbDir, sampleM4a != null ? sampleM4a.getName() : "");
            if (match == null) {
                logLine(appCtx, "scan(" + reason + "): found " + pending.size()
                        + " new file(s), waiting for 1 template recording in Google Recorder DB first.");
                return;
            }

            int importedCount = importPending(appCtx, pending, recDir, match, ledger);
            if (importedCount > 0) {
                logLine(appCtx, "scan(" + reason + "): imported " + importedCount + " new recording(s) into "
                        + match.dbFile.getName() + "/" + match.tableName);
            }
        } finally {
            SYNC_RUNNING.set(false);
        }
    }

    private static List<AudioSource> discoverAudioSources(Context appCtx) {
        List<AudioSource> result = new ArrayList<>();
        File root = new File(WATCH_DIR);
        boolean directReadable = false;

        if (root.exists() && root.isDirectory()) {
            File[] probe = root.listFiles();
            if (probe != null) {
                directReadable = true;
                List<File> files = new ArrayList<>();
                collectAudioFiles(root, 0, 4, files);
                Collections.sort(files, new Comparator<File>() {
                    @Override
                    public int compare(File a, File b) {
                        return Long.compare(a.lastModified(), b.lastModified());
                    }
                });
                for (File f : files) {
                    String name = f.getName();
                    int dot = name.lastIndexOf('.');
                    String title = dot > 0 ? name.substring(0, dot) : name;
                    String ext = dot > 0 ? name.substring(dot).toLowerCase(Locale.ROOT) : ".m4a";
                    long size = f.length();
                    long mtime = f.lastModified();
                    if (size <= 0L) {
                        continue;
                    }
                    String key = f.getAbsolutePath() + "|" + size + "|" + mtime;
                    result.add(new AudioSource(key, title, ext, size, mtime, f, null));
                }
            }
        }

        if (!directReadable) {
            logLine(appCtx, "direct read blocked on " + WATCH_DIR + ", trying MediaStore fallback");
            collectFromMediaStore(appCtx, result);
        }
        return result;
    }

    private static void collectAudioFiles(File dir, int depth, int maxDepth, List<File> out) {
        File[] children = dir.listFiles();
        if (children == null) {
            return;
        }
        for (File c : children) {
            if (c == null || c.getName().startsWith(".")) {
                continue;
            }
            if (c.isDirectory()) {
                if (depth < maxDepth) {
                    collectAudioFiles(c, depth + 1, maxDepth, out);
                }
            } else if (c.isFile() && c.canRead() && isSupportedAudioName(c.getName())) {
                out.add(c);
            }
        }
    }

    private static void collectFromMediaStore(Context appCtx, List<AudioSource> out) {
        Cursor cursor = null;
        try {
            ContentResolver cr = appCtx.getContentResolver();
            String[] projection = new String[]{
                    MediaStore.Audio.Media._ID,
                    MediaStore.Audio.Media.DISPLAY_NAME,
                    MediaStore.Audio.Media.SIZE,
                    MediaStore.Audio.Media.DATE_MODIFIED,
                    MediaStore.Audio.Media.RELATIVE_PATH
            };
            String selection = MediaStore.Audio.Media.RELATIVE_PATH + " LIKE ?";
            String[] args = new String[]{"Recordings/Record%"};
            cursor = cr.query(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    projection,
                    selection,
                    args,
                    MediaStore.Audio.Media.DATE_MODIFIED + " ASC"
            );
            if (cursor == null) {
                return;
            }
            int idCol = cursor.getColumnIndex(MediaStore.Audio.Media._ID);
            int nameCol = cursor.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME);
            int sizeCol = cursor.getColumnIndex(MediaStore.Audio.Media.SIZE);
            int modCol = cursor.getColumnIndex(MediaStore.Audio.Media.DATE_MODIFIED);
            int relCol = cursor.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH);

            while (cursor.moveToNext()) {
                long id = cursor.getLong(idCol);
                String name = nameCol >= 0 ? cursor.getString(nameCol) : null;
                if (name == null || !isSupportedAudioName(name)) {
                    continue;
                }
                long size = sizeCol >= 0 ? cursor.getLong(sizeCol) : 0L;
                if (size <= 0L) {
                    continue;
                }
                long modSec = modCol >= 0 ? cursor.getLong(modCol) : (System.currentTimeMillis() / 1000L);
                String rel = relCol >= 0 ? cursor.getString(relCol) : "Recordings/Record/";
                int dot = name.lastIndexOf('.');
                String title = dot > 0 ? name.substring(0, dot) : name;
                String ext = dot > 0 ? name.substring(dot).toLowerCase(Locale.ROOT) : ".m4a";
                Uri uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id);
                String key = "ms:" + rel + name + "|" + size + "|" + (modSec * 1000L);
                out.add(new AudioSource(key, title, ext, size, modSec * 1000L, null, uri));
            }
        } catch (Throwable t) {
            logLine(appCtx, "MediaStore query failed: " + t);
        } finally {
            if (cursor != null) {
                try {
                    cursor.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static File findFirstM4a(File dir) {
        if (dir == null || !dir.exists()) {
            return null;
        }
        File[] children = dir.listFiles();
        if (children == null) {
            return null;
        }
        for (File c : children) {
            if (c == null) {
                continue;
            }
            if (c.isFile() && c.getName().toLowerCase(Locale.ROOT).endsWith(".m4a")) {
                return c;
            }
            if (c.isDirectory()) {
                File found = findFirstM4a(c);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static final class ColInfo {
        final String name;
        final String typeUpper;
        final boolean notNull;
        final boolean isPk;

        ColInfo(String name, String typeUpper, boolean notNull, boolean isPk) {
            this.name = name;
            this.typeUpper = typeUpper;
            this.notNull = notNull;
            this.isPk = isPk;
        }
    }

    private static final class CellVal {
        final int fieldType;
        final long intVal;
        final double floatVal;
        final String strVal;
        final byte[] blobVal;

        CellVal(int fieldType, long intVal, double floatVal, String strVal, byte[] blobVal) {
            this.fieldType = fieldType;
            this.intVal = intVal;
            this.floatVal = floatVal;
            this.strVal = strVal;
            this.blobVal = blobVal;
        }
    }

    private static final class TemplateMatch {
        final int score;
        final File dbFile;
        final String tableName;
        final List<ColInfo> cols;
        final List<CellVal> tplRow;
        final String sampleBase;

        TemplateMatch(int score, File dbFile, String tableName, List<ColInfo> cols, List<CellVal> tplRow, String sampleBase) {
            this.score = score;
            this.dbFile = dbFile;
            this.tableName = tableName;
            this.cols = cols;
            this.tplRow = tplRow;
            this.sampleBase = sampleBase;
        }
    }

    private static boolean isSqliteFile(File file) {
        if (!file.isFile() || file.length() < 16) {
            return false;
        }
        FileInputStream fis = null;
        try {
            fis = new FileInputStream(file);
            byte[] header = new byte[16];
            int n = fis.read(header);
            return n == 16 && "SQLite format 3 ".equals(new String(header, StandardCharsets.US_ASCII));
        } catch (Throwable ignored) {
            return false;
        } finally {
            if (fis != null) {
                try {
                    fis.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void setBusyTimeout(SQLiteDatabase db) {
        Cursor c = null;
        try {
            c = db.rawQuery("PRAGMA busy_timeout = 5000", null);
            if (c != null) {
                c.moveToFirst();
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) {
                try {
                    c.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static TemplateMatch findTemplateMatch(File dbDir, String sampleBase) {
        if (dbDir == null || !dbDir.isDirectory()) {
            return null;
        }
        File[] files = dbDir.listFiles();
        if (files == null) {
            return null;
        }
        Arrays.sort(files);
        TemplateMatch best = null;

        for (File dbFile : files) {
            String fname = dbFile.getName();
            if (fname.endsWith("-wal") || fname.endsWith("-shm") || fname.endsWith("-journal")) {
                continue;
            }
            if (!isSqliteFile(dbFile)) {
                continue;
            }
            SQLiteDatabase db = null;
            try {
                db = SQLiteDatabase.openDatabase(dbFile.getAbsolutePath(), null, SQLiteDatabase.OPEN_READONLY);
                setBusyTimeout(db);

                List<String> tables = new ArrayList<>();
                Cursor tc = db.rawQuery(
                        "SELECT name FROM sqlite_master WHERE type='table' "
                                + "AND name NOT LIKE 'sqlite_%' AND name NOT LIKE 'android_%' AND name NOT LIKE 'room_%'",
                        null
                );
                try {
                    while (tc.moveToNext()) {
                        tables.add(tc.getString(0));
                    }
                } finally {
                    tc.close();
                }

                for (String tname : tables) {
                    List<ColInfo> cols = readTableInfo(db, tname);
                    if (cols.isEmpty()) {
                        continue;
                    }
                    Cursor rc = db.rawQuery("SELECT * FROM "" + tname + "" ORDER BY rowid DESC LIMIT 5", null);
                    try {
                        while (rc.moveToNext()) {
                            List<CellVal> rowVals = readRow(rc, cols.size());
                            int score = scoreRow(tname, cols, rowVals, sampleBase);
                            if (score >= 6 && (best == null || score > best.score)) {
                                best = new TemplateMatch(score, dbFile, tname, cols, rowVals, sampleBase);
                            }
                        }
                    } finally {
                        rc.close();
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                if (db != null) {
                    try {
                        db.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return best;
    }

    private static List<ColInfo> readTableInfo(SQLiteDatabase db, String tname) {
        List<ColInfo> cols = new ArrayList<>();
        Cursor c = db.rawQuery("PRAGMA table_info("" + tname + "")", null);
        try {
            while (c.moveToNext()) {
                String cname = c.getString(1);
                String ctype = c.getString(2);
                boolean notNull = c.getInt(3) != 0;
                boolean isPk = c.getInt(5) == 1;
                cols.add(new ColInfo(cname, ctype != null ? ctype.toUpperCase(Locale.ROOT) : "", notNull, isPk));
            }
        } finally {
            c.close();
        }
        return cols;
    }

    private static List<CellVal> readRow(Cursor rc, int colCount) {
        List<CellVal> vals = new ArrayList<>(colCount);
        for (int i = 0; i < colCount; i++) {
            int type = rc.getType(i);
            switch (type) {
                case Cursor.FIELD_TYPE_INTEGER:
                    vals.add(new CellVal(type, rc.getLong(i), 0.0, null, null));
                    break;
                case Cursor.FIELD_TYPE_FLOAT:
                    vals.add(new CellVal(type, 0L, rc.getDouble(i), null, null));
                    break;
                case Cursor.FIELD_TYPE_STRING:
                    vals.add(new CellVal(type, 0L, 0.0, rc.getString(i), null));
                    break;
                case Cursor.FIELD_TYPE_BLOB:
                    vals.add(new CellVal(type, 0L, 0.0, null, rc.getBlob(i)));
                    break;
                default:
                    vals.add(new CellVal(Cursor.FIELD_TYPE_NULL, 0L, 0.0, null, null));
                    break;
            }
        }
        return vals;
    }

    private static int scoreRow(String tname, List<ColInfo> cols, List<CellVal> rowVals, String sampleBase) {
        int score = 0;
        String tl = tname.toLowerCase(Locale.ROOT);
        if (tl.contains("record") || tl.contains("audio")) {
            score += 2;
        }
        boolean matchedSample = false;
        boolean matchedM4a = false;
        for (CellVal cv : rowVals) {
            if (cv.fieldType == Cursor.FIELD_TYPE_STRING && cv.strVal != null) {
                if (sampleBase != null && !sampleBase.isEmpty() && cv.strVal.contains(sampleBase)) {
                    matchedSample = true;
                }
                if (cv.strVal.toLowerCase(Locale.ROOT).contains(".m4a")) {
                    matchedM4a = true;
                }
            }
        }
        if (matchedSample) {
            score += 10;
        } else if (matchedM4a) {
            score += 6;
        }
        boolean hasDur = false;
        boolean hasTitle = false;
        for (ColInfo ci : cols) {
            String cl = ci.name.toLowerCase(Locale.ROOT);
            if (cl.contains("duration")) {
                hasDur = true;
            }
            if (cl.contains("title") || cl.contains("name")) {
                hasTitle = true;
            }
        }
        if (hasDur) {
            score += 2;
        }
        if (hasTitle) {
            score += 1;
        }
        return score;
    }

    private static int importPending(
            Context appCtx,
            List<AudioSource> pending,
            File recDir,
            TemplateMatch match,
            Set<String> ledger
    ) {
        SQLiteDatabase db = null;
        int imported = 0;
        String tsTag = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());

        try {
            db = SQLiteDatabase.openDatabase(match.dbFile.getAbsolutePath(), null, SQLiteDatabase.OPEN_READWRITE);
            setBusyTimeout(db);

            Map<String, Long> maxIntIds = new HashMap<>();
            for (ColInfo ci : match.cols) {
                if (ci.isPk && ci.typeUpper.contains("INT")) {
                    Cursor mc = db.rawQuery(
                            "SELECT COALESCE(MAX("" + ci.name + ""), 0) FROM "" + match.tableName + """,
                            null
                    );
                    try {
                        long maxVal = mc.moveToFirst() ? mc.getLong(0) : 0L;
                        maxIntIds.put(ci.name, maxVal);
                    } finally {
                        mc.close();
                    }
                }
            }

            int seq = 0;
            for (AudioSource src : pending) {
                seq++;
                String targetExt = (".m4a".equals(src.ext) || ".mp4".equals(src.ext) || ".aac".equals(src.ext))
                        ? ".m4a"
                        : src.ext;
                String outName = "autosync_" + tsTag + "_" + String.format(Locale.US, "%03d", seq) + targetExt;
                File destFile = new File(recDir, outName);

                if (!copyAudioSource(appCtx, src, destFile)) {
                    logLine(appCtx, "copy failed: " + src.displayTitle);
                    continue;
                }

                long durMs = readDurationMs(destFile);
                long copiedSize = destFile.length();

                ContentValues cv = buildContentValues(
                        match, maxIntIds, outName, src.displayTitle, durMs, copiedSize, src.mtimeMs
                );

                db.beginTransaction();
                try {
                    db.insertOrThrow(""" + match.tableName + """, null, cv);
                    db.setTransactionSuccessful();
                    imported++;
                    ledger.add(src.key);
                    appendLedger(appCtx, src.key, outName);
                } catch (Throwable t) {
                    logLine(appCtx, "DB insert failed for " + src.displayTitle + ": " + t);
                    try {
                        destFile.delete();
                    } catch (Throwable ignored) {
                    }
                } finally {
                    db.endTransaction();
                }
            }
        } catch (Throwable t) {
            logLine(appCtx, "open/write DB failed: " + t);
        } finally {
            if (db != null) {
                try {
                    db.close();
                } catch (Throwable ignored) {
                }
            }
        }
        return imported;
    }

    private static ContentValues buildContentValues(
            TemplateMatch match,
            Map<String, Long> maxIntIds,
            String outName,
            String title,
            long durMs,
            long fileSize,
            long mtimeMs
    ) {
        ContentValues cv = new ContentValues();
        String newUuid = UUID.randomUUID().toString();
        long mtimeSec = mtimeMs / 1000L;

        for (int i = 0; i < match.cols.size(); i++) {
            ColInfo ci = match.cols.get(i);
            CellVal tpl = match.tplRow.get(i);
            String cname = ci.name;
            String cl = cname.toLowerCase(Locale.ROOT);

            if (ci.isPk && ci.typeUpper.contains("INT")) {
                long nextId = (maxIntIds.containsKey(cname) ? maxIntIds.get(cname) : 0L) + 1L;
                maxIntIds.put(cname, nextId);
                cv.put(cname, nextId);
                continue;
            }

            if ((ci.isPk && !ci.typeUpper.contains("INT"))
                    || "uuid".equals(cl)
                    || "recording_id".equals(cl)
                    || "local_id".equals(cl)
                    || "unique_id".equals(cl)) {
                boolean noDash = tpl.fieldType == Cursor.FIELD_TYPE_STRING
                        && tpl.strVal != null
                        && tpl.strVal.length() >= 16
                        && !tpl.strVal.contains("-");
                cv.put(cname, noDash ? newUuid.replace("-", "") : newUuid);
                continue;
            }

            boolean isAudioRef = (tpl.fieldType == Cursor.FIELD_TYPE_STRING && tpl.strVal != null
                    && (tpl.strVal.toLowerCase(Locale.ROOT).contains(".m4a")
                    || (!match.sampleBase.isEmpty() && tpl.strVal.contains(match.sampleBase))))
                    || "file_name".equals(cl)
                    || "filename".equals(cl)
                    || "audio_file".equals(cl)
                    || "audio_path".equals(cl)
                    || "file_path".equals(cl)
                    || "media_path".equals(cl);
            if (isAudioRef) {
                cv.put(cname, replaceAudioRef(tpl.strVal, match.sampleBase, outName));
                continue;
            }

            if ("title".equals(cl)
                    || "custom_title".equals(cl)
                    || "display_name".equals(cl)
                    || "recording_title".equals(cl)
                    || "name".equals(cl)) {
                cv.put(cname, title);
                continue;
            }

            if (cl.contains("duration") || cl.contains("length")) {
                if (cl.endsWith("_s") || cl.endsWith("_sec") || cl.endsWith("seconds")) {
                    cv.put(cname, Math.max(1L, durMs / 1000L));
                } else {
                    cv.put(cname, durMs);
                }
                continue;
            }

            if ("file_size".equals(cl)
                    || "size".equals(cl)
                    || "audio_size".equals(cl)
                    || "byte_size".equals(cl)
                    || "size_bytes".equals(cl)) {
                cv.put(cname, fileSize);
                continue;
            }

            if (isTimestampColumn(cl) && tpl.fieldType == Cursor.FIELD_TYPE_INTEGER) {
                cv.put(cname, tpl.intVal > 100_000_000_000L ? mtimeMs : mtimeSec);
                continue;
            }

            if (isClearableColumn(cl)) {
                if (ci.typeUpper.contains("INT")) {
                    cv.put(cname, 0L);
                } else if (ci.typeUpper.contains("BLOB")) {
                    if (ci.notNull) {
                        cv.put(cname, new byte[0]);
                    } else {
                        cv.putNull(cname);
                    }
                } else {
                    if (ci.notNull) {
                        cv.put(cname, "");
                    } else {
                        cv.putNull(cname);
                    }
                }
                continue;
            }

            if (isSyncFlagColumn(cl) && ci.typeUpper.contains("INT")) {
                cv.put(cname, 0L);
                continue;
            }

            // 默认保留模板行原值
            switch (tpl.fieldType) {
                case Cursor.FIELD_TYPE_INTEGER:
                    cv.put(cname, tpl.intVal);
                    break;
                case Cursor.FIELD_TYPE_FLOAT:
                    cv.put(cname, tpl.floatVal);
                    break;
                case Cursor.FIELD_TYPE_STRING:
                    cv.put(cname, tpl.strVal);
                    break;
                case Cursor.FIELD_TYPE_BLOB:
                    cv.put(cname, tpl.blobVal);
                    break;
                default:
                    cv.putNull(cname);
                    break;
            }
        }
        return cv;
    }

    private static String replaceAudioRef(String oldVal, String sampleBase, String newFilename) {
        if (oldVal == null) {
            return newFilename;
        }
        if (sampleBase != null && !sampleBase.isEmpty() && oldVal.contains(sampleBase)) {
            return oldVal.replace(sampleBase, newFilename);
        }
        int slash = oldVal.lastIndexOf('/');
        if (slash >= 0 && oldVal.toLowerCase(Locale.ROOT).contains(".m4a")) {
            return oldVal.substring(0, slash + 1) + newFilename;
        }
        return newFilename;
    }

    private static boolean isTimestampColumn(String cl) {
        return cl.contains("create_time")
                || cl.contains("created_time")
                || cl.contains("creation_time")
                || cl.contains("start_time")
                || cl.contains("timestamp")
                || cl.contains("date_added")
                || cl.contains("modified_time")
                || cl.contains("update_time")
                || cl.contains("last_modified");
    }

    private static boolean isClearableColumn(String cl) {
        return cl.contains("cloud_id")
                || cl.contains("remote_id")
                || cl.contains("server_id")
                || cl.contains("drive_id")
                || cl.contains("sync_id")
                || cl.contains("transcript")
                || cl.contains("summary")
                || cl.contains("snippet")
                || cl.contains("speaker");
    }

    private static boolean isSyncFlagColumn(String cl) {
        return cl.contains("sync_state")
                || cl.contains("sync_status")
                || cl.contains("backup_status")
                || cl.contains("is_synced")
                || cl.contains("uploaded");
    }

    private static boolean copyAudioSource(Context appCtx, AudioSource src, File dest) {
        InputStream in = null;
        OutputStream out = null;
        try {
            if (src.directFile != null) {
                in = new FileInputStream(src.directFile);
            } else if (src.mediaUri != null) {
                in = appCtx.getContentResolver().openInputStream(src.mediaUri);
            }
            if (in == null) {
                return false;
            }
            out = new FileOutputStream(dest, false);
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            out.flush();
            return dest.length() > 0L;
        } catch (Throwable t) {
            return false;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
            if (out != null) {
                try {
                    out.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static long readDurationMs(File file) {
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        try {
            mmr.setDataSource(file.getAbsolutePath());
            String dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (dur != null) {
                long parsed = Long.parseLong(dur.trim());
                if (parsed > 0L) {
                    return parsed;
                }
            }
        } catch (Throwable ignored) {
        } finally {
            try {
                mmr.release();
            } catch (Throwable ignored) {
            }
        }
        return 1000L;
    }

    private static Set<String> loadLedger(Context appCtx) {
        Set<String> set = new HashSet<>();
        File f = new File(appCtx.getFilesDir(), LEDGER_FILE);
        if (!f.isFile()) {
            return set;
        }
        BufferedReader br = null;
        try {
            br = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8));
            String line;
            while ((line = br.readLine()) != null) {
                int tab = line.indexOf('	');
                String key = tab > 0 ? line.substring(0, tab) : line.trim();
                if (!key.isEmpty()) {
                    set.add(key);
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (br != null) {
                try {
                    br.close();
                } catch (Throwable ignored) {
                }
            }
        }
        return set;
    }

    private static void appendLedger(Context appCtx, String key, String outName) {
        File f = new File(appCtx.getFilesDir(), LEDGER_FILE);
        FileOutputStream fos = null;
        try {
            fos = new FileOutputStream(f, true);
            fos.write((key + "	" + outName + "
").getBytes(StandardCharsets.UTF_8));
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

    private static void logLine(Context appCtx, String msg) {
        XposedBridge.log(TAG + ": " + msg);
        File f = new File(appCtx.getFilesDir(), LOG_FILE);
        FileOutputStream fos = null;
        try {
            boolean append = !f.exists() || f.length() < 128 * 1024;
            fos = new FileOutputStream(f, append);
            String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
            fos.write(("[" + ts + "] " + msg + "
").getBytes(StandardCharsets.UTF_8));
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
