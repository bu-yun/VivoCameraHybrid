package com.vivo.camera.hybrid;

import android.util.Log;
import android.util.Size;
import android.os.Process;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * V2415A camera hybrid for LSPosed.
 *
 * Base profile: this module supplies the PD2419 feature profile inside the
 * camera process itself, so a separate resetprop/KernelSU property module is
 * no longer required. The spoof only affects Java reads of
 * ro.product.model.bbk in com.android.camera. It keeps the camera's PD2419
 * behaviour, including 4K120 and the advanced video options.
 *
 * On top of that this module ports the PD2454-style 4K Live Photo path to the
 * photo module:
 *
 *   1. advertise the high-spec live photo options (state "2" = 4K);
 *   2. make FeatureManager report state "2" as supported;
 *   3. inject the 15-frame / 24 fps LivePhotoFeatureConfig;
 *   4. route the V1 fallback record size to 3840x2160;
 *   5. force the photo-4K-live EIS session parameter to 0.
 *
 * Why step 5 is needed: the stock 4K live stream is 3840x2880, and with EIS
 * enabled MediaTek's HwDevice::validateCropSize demands a 10/9 crop margin
 * (4266x3200), which is larger than the 4096x3072 sensor active array. The
 * 3840x2160 stream avoids the hard stream-size mismatch, but EIS still asks
 * for the oversized crop, so the session parameter is forced to 0 while this
 * exact mode is active.
 *
 * Trade-off: the motion-photo MP4 is 3840x2160 H.264 but has no EIS. The still
 * photo is unaffected, as are normal photo/video modes and PD2419 video
 * features. Everything here is gated to photo mode + live setting "2".
 *
 * Diagnostics: key events and errors are also appended to a small, bounded
 * file under the camera app's private files directory
 * (files/vivo_camera_hybrid/hybrid.log). The log rotates to one .1 backup,
 * is capped per line and per process, and never records images or file paths
 * from the user's gallery.
 */
public class CameraHybridModule implements IXposedHookLoadPackage {
    private static final String TAG = "CameraHybrid";
    private static final String MODULE_VERSION = "1.1.3";
    private static final String PKG = "com.android.camera";
    private static final String SUPPORTED_MODEL = "V2415A";
    private static final String MODEL_BBK_PROP = "ro.product.model.bbk";
    private static final String TARGET_PROFILE = "PD2419";
    private static final String CAMERA_SYSTEM_PROPERTIES = "com.android.camera.utils.SystemProperties";
    private static final String FC_COMMON = "com.android.camera.featureconfig.FeatureConfig_common";
    private static final String FM = "com.android.camera.featureconfig.FeatureManager";
    private static final String LIVE_ADDITION = "com.android.camera.additionnew.livephoto.LivePhotoAddition";
    private static final String EIS_ADDITION = "com.android.camera.additionnew.eis.EisAddition";
    private static final String LIVE_STATE_KEY = "pre_camera_live_photo_ui_state";

    // Diagnostics are deliberately tiny and bounded: at most two 128 KiB
    // files (current + one backup), at most 512 chars per line, and a
    // per-process line budget so a broken hook loop cannot fill the disk.
    private static final long MAX_LOG_BYTES = 128L * 1024L;
    private static final int MAX_LINE_CHARS = 512;
    private static final int MAX_INFO_LINES_PER_PROCESS = 96;
    private static final int MAX_ERROR_LINES_PER_PROCESS = 96;
    private static final File LOG_DIR = new File("/data/user/" + (Process.myUid() / 100000)
            + "/com.android.camera/files/vivo_camera_hybrid");
    private static final File LOG_FILE = new File(LOG_DIR, "hybrid.log");
    private static final File OLD_LOG_FILE = new File(LOG_DIR, "hybrid.log.1");
    private static final Object FILE_LOCK = new Object();
    private static final AtomicInteger sInfoLines = new AtomicInteger();
    private static final AtomicInteger sErrorLines = new AtomicInteger();

    private static boolean sInitialized = false;
    private static final AtomicInteger sCapabilityLogs = new AtomicInteger();
    private static final AtomicInteger sConfigLogs = new AtomicInteger();
    private static final AtomicInteger sSizeLogs = new AtomicInteger();
    private static final AtomicInteger sEisLogs = new AtomicInteger();
    private static final AtomicInteger sSpoofLogs = new AtomicInteger();

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (!PKG.equals(lpparam.packageName)) {
            return;
        }

        // Read the real properties before installing the in-process spoof.
        final String realModel = readSystemProperty("ro.product.model", "");
        final String originalProfile = readSystemProperty(MODEL_BBK_PROP, "");
        final String androidRelease = readSystemProperty("ro.build.version.release", "?");
        if (!realModel.toUpperCase().contains(SUPPORTED_MODEL)) {
            warn("model", "skip: device model=" + realModel + " (module supports " + SUPPORTED_MODEL
                    + " only; camera profile=" + originalProfile + ", android=" + androidRelease + ")");
            return;
        }

        synchronized (CameraHybridModule.class) {
            if (sInitialized) {
                return;
            }
            sInitialized = true;
        }
        log("init module=" + MODULE_VERSION + " pkg=" + lpparam.packageName
                + " process=" + lpparam.processName + " android=" + androidRelease
                + " device=" + realModel + " originalProfile=" + originalProfile
                + " -> injectedProfile=" + TARGET_PROFILE + " log=" + LOG_FILE.getAbsolutePath());
        final ClassLoader cl = lpparam.classLoader;

        hookSafely("modelProfileSpoof", new Runnable() {
            @Override public void run() { hookModelProfile(cl); }
        });
        hookSafely("isSupportHighSpecsLivePhoto", new Runnable() {
            @Override public void run() { hookHighSpecsLivePhoto(cl); }
        });
        hookSafely("isLiveSupportSat", new Runnable() {
            @Override public void run() { hookLiveSupportSat(cl); }
        });
        hookSafely("getLivePhotoConfig", new Runnable() {
            @Override public void run() { hookLivePhotoConfig(cl); }
        });
        hookSafely("getLivePhotoRecordSizeV1", new Runnable() {
            @Override public void run() { hookLivePhotoRecordSizeV1(cl); }
        });
        hookSafely("getEisSessionParam", new Runnable() {
            @Override public void run() { hookEisSessionParam(cl); }
        });
        log("init complete module=" + MODULE_VERSION);
    }

    /**
     * Make the camera select FeatureConfig_PD2419 without modifying the real
     * system property. The camera's own SystemProperties wrapper and the
     * framework method it invokes are both hooked, so the override also works
     * if a camera build calls android.os.SystemProperties directly.
     */
    private static void hookModelProfile(ClassLoader cl) {
        installModelPropertyHook("android.os.SystemProperties", cl);
        installModelPropertyHook(CAMERA_SYSTEM_PROPERTIES, cl);
    }

    private static void installModelPropertyHook(final String className, ClassLoader cl) {
        try {
            Class<?> cls = XposedHelpers.findClass(className, cl);
            XposedBridge.hookAllMethods(cls, "get", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args == null || param.args.length < 1
                            || !MODEL_BBK_PROP.equals(param.args[0])) {
                        return;
                    }
                    param.setResult(TARGET_PROFILE);
                    if (allow(sSpoofLogs, 4)) {
                        debug("profile spoof: " + className + ".get(" + MODEL_BBK_PROP + ") -> "
                                + TARGET_PROFILE);
                    }
                }
            });
            debug("hooked property provider " + className);
        } catch (Throwable t) {
            error("propertyHook", "hook " + className + " failed", t);
        }
    }

    private static void hookSafely(String name, Runnable action) {
        try {
            action.run();
        } catch (Throwable t) {
            error("hookSetup", "hook " + name + " failed", t);
        }
    }

    private static void log(String msg) {
        Log.i(TAG, msg);
        writeDiag("I", msg);
    }

    private static void warn(String scope, String msg) {
        final String line = "[" + scope + "] " + msg;
        Log.w(TAG, line);
        writeDiag("W", line);
    }

    private static void error(String scope, String msg, Throwable t) {
        final String prefix = "[" + scope + "] " + msg;
        Log.e(TAG, prefix, t);
        writeDiag("E", prefix + (t == null ? "" : " | " + briefThrowable(t)));
    }

    /**
     * Append one bounded diagnostic line. File errors are swallowed to Log.e
     * only: diagnostics must never be able to break the camera process.
     */
    private static void writeDiag(String level, String msg) {
        final boolean errorLevel = "E".equals(level) || "W".equals(level);
        final AtomicInteger budget = errorLevel ? sErrorLines : sInfoLines;
        final int limit = errorLevel ? MAX_ERROR_LINES_PER_PROCESS : MAX_INFO_LINES_PER_PROCESS;
        if (budget.incrementAndGet() > limit) {
            return;
        }
        try {
            final String timestamp = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
                    .format(new Date());
            final String text = timestamp + " " + level + " " + oneLine(msg) + "\n";
            final byte[] data = text.getBytes("UTF-8");
            synchronized (FILE_LOCK) {
                if (!LOG_DIR.isDirectory() && !LOG_DIR.mkdirs()) {
                    return;
                }
                if (LOG_FILE.exists() && LOG_FILE.length() + data.length > MAX_LOG_BYTES) {
                    rotateDiagLocked();
                }
                final FileOutputStream out = new FileOutputStream(LOG_FILE, true);
                try {
                    out.write(data);
                    out.flush();
                } finally {
                    try {
                        out.close();
                    } catch (Throwable ignored) {
                        // Best effort only.
                    }
                }
            }
        } catch (Throwable t) {
            // Never call log()/error() from here: that could recurse forever.
            Log.e(TAG, "diagnostic file write failed", t);
        }
    }

    private static void rotateDiagLocked() {
        try {
            if (OLD_LOG_FILE.exists()) {
                OLD_LOG_FILE.delete();
            }
            if (!LOG_FILE.renameTo(OLD_LOG_FILE)) {
                // Rename can fail on unusual filesystems; dropping the current
                // file still preserves the hard size bound.
                LOG_FILE.delete();
            }
        } catch (Throwable t) {
            Log.e(TAG, "diagnostic log rotation failed", t);
        }
    }

    private static String oneLine(String msg) {
        if (msg == null) {
            return "";
        }
        String flat = msg.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ');
        if (flat.length() > MAX_LINE_CHARS) {
            flat = flat.substring(0, MAX_LINE_CHARS) + "...[truncated]";
        }
        return flat;
    }

    private static String briefThrowable(Throwable t) {
        final StringBuilder sb = new StringBuilder();
        Throwable current = t;
        for (int depth = 0; current != null && depth < 3; depth++) {
            if (depth > 0) {
                sb.append(" <- ");
            }
            sb.append(current.getClass().getName());
            final String message = current.getMessage();
            if (message != null && message.length() > 0) {
                sb.append(": ").append(message);
            }
            current = current.getCause();
        }
        final StackTraceElement[] frames = t.getStackTrace();
        if (frames != null && frames.length > 0) {
            sb.append(" @ ");
            final int shown = Math.min(frames.length, 4);
            for (int i = 0; i < shown; i++) {
                if (i > 0) {
                    sb.append(" < ");
                }
                sb.append(frames[i].toString());
            }
            if (frames.length > shown) {
                sb.append(" < ...");
            }
        }
        return sb.toString();
    }

    /** Runtime events are budgeted so normal camera use does not spam logcat. */
    private static boolean allow(AtomicInteger counter, int limit) {
        return counter.getAndIncrement() < limit;
    }

    private static String readSystemProperty(String key, String def) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Method get = sp.getMethod("get", String.class, String.class);
            Object value = get.invoke(null, key, def);
            return value == null ? def : String.valueOf(value);
        } catch (Throwable t) {
            error("props", "readSystemProperty(" + key + ") failed", t);
            return def;
        }
    }

    /** Publish the high-spec live photo entries (2K / 4K / off) for photo mode only. */
    private static void hookHighSpecsLivePhoto(ClassLoader cl) {
        XposedHelpers.findAndHookMethod(FC_COMMON, cl, "isSupportHighSpecsLivePhoto",
                String.class, String.class, boolean.class, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        Object module = param.args[0];
                        Object level = param.args[1];
                        if ("photo".equals(module) && !"3".equals(level)) {
                            param.setResult(Boolean.TRUE);
                            if (allow(sCapabilityLogs, 16)) {
                                debug("isSupportHighSpecsLivePhoto(photo," + level + ") -> true");
                            }
                        }
                    }
                });
        debug("hooked isSupportHighSpecsLivePhoto");
    }

    /**
     * Make state "2" pass the FeatureManager capability check so the generic
     * profile does not downgrade it to normal Live Photo.
     */
    private static void hookLiveSupportSat(ClassLoader cl) {
        Class<?> fm = XposedHelpers.findClass(FM, cl);
        XposedBridge.hookAllMethods(fm, "isLiveSupportSat", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (param.args != null && param.args.length == 1 && "2".equals(param.args[0])) {
                    param.setResult(Boolean.TRUE);
                    if (allow(sCapabilityLogs, 16)) {
                        debug("isLiveSupportSat(2) -> true");
                    }
                }
            }
        });
        debug("hooked isLiveSupportSat");
    }

    /** Supply the PD2454-style feature config when photo mode requests 4K live. */
    private static void hookLivePhotoConfig(final ClassLoader cl) {
        Class<?> common = XposedHelpers.findClass(FC_COMMON, cl);
        XposedBridge.hookAllMethods(common, "getLivePhotoConfig", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                try {
                    if (param.args == null || param.args.length != 1 || param.args[0] == null) {
                        return;
                    }
                    Object req = param.args[0];
                    Class<?> rc = req.getClass();
                    boolean isLive4k = rc.getField("isLive4k").getBoolean(req);
                    if (!"photo".equals(rc.getField("moduleId").get(req)) || !isLive4k) {
                        return;
                    }
                    param.setResult(buildHighSpecConfig(cl));
                    if (allow(sConfigLogs, 8)) {
                        debug("getLivePhotoConfig: injected 4K live config (cache=15,fps=24,version=1)");
                    }
                } catch (Throwable t) {
                    if (allow(sConfigLogs, 8)) {
                        error("getLivePhotoConfig", "hook error", t);
                    }
                }
            }
        });
        debug("hooked getLivePhotoConfig");
    }

    private static Object buildHighSpecConfig(ClassLoader cl) throws Exception {
        Class<?> cfgClass = Class.forName("com.android.camera.entity.LivePhotoFeatureConfig", true, cl);
        Method builderMethod = cfgClass.getMethod("builder");
        builderMethod.setAccessible(true);
        Object b = builderMethod.invoke(null);
        if (b == null) {
            throw new IllegalStateException("LivePhotoFeatureConfig.builder() returned null");
        }
        b = invokeBuilder(b, "cacheFrameCount", new Class<?>[]{int.class}, new Object[]{15});
        b = invokeBuilder(b, "fps", new Class<?>[]{int.class}, new Object[]{24});
        b = invokeBuilder(b, "forwardDurationFromCacheAndFps", new Class<?>[0], new Object[0]);
        b = invokeBuilder(b, "needConfigLiveStream", new Class<?>[]{boolean.class}, new Object[]{true});
        b = invokeBuilder(b, "needNoCopyVMKScheme", new Class<?>[0], new Object[0]);
        b = invokeBuilder(b, "version", new Class<?>[]{int.class}, new Object[]{1});
        b = invokeBuilder(b, "needLivePhotoSingleCapture", new Class<?>[0], new Object[0]);
        b = invokeBuilder(b, "eisMode", new Class<?>[]{int.class}, new Object[]{0});
        return invokeBuilder(b, "build", new Class<?>[0], new Object[0]);
    }

    /**
     * Version 1 live config takes this fallback instead of the feature-config
     * callback. For photo 4K live, record 3840x2160 rather than 3840x2880.
     */
    private static void hookLivePhotoRecordSizeV1(ClassLoader cl) {
        Class<?> la = XposedHelpers.findClass(LIVE_ADDITION, cl);
        XposedBridge.hookAllMethods(la, "getLivePhotoRecordSizeV1", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (param.args == null || param.args.length != 1) {
                    return;
                }
                try {
                    if (isPhoto4kLive(param.thisObject)) {
                        param.setResult(new Size(3840, 2160));
                        if (allow(sSizeLogs, 12)) {
                            debug("getLivePhotoRecordSizeV1(photo,state=2) -> 3840x2160");
                        }
                    }
                } catch (Throwable t) {
                    if (allow(sSizeLogs, 12)) {
                        error("getLivePhotoRecordSizeV1", "hook error", t);
                    }
                }
            }
        });
        debug("hooked getLivePhotoRecordSizeV1");
    }

    /**
     * MediaTek HAL rejects the EIS-required 4266x3200 crop on this sensor.
     * Disable EIS only for the forced 4K live-photo mode by overriding the
     * session parameter after the stock photo-EIS logic has produced it.
     */
    private static void hookEisSessionParam(ClassLoader cl) {
        Class<?> eis = XposedHelpers.findClass(EIS_ADDITION, cl);
        XposedBridge.hookAllMethods(eis, "getEisSessionParam", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                final boolean live4k;
                try {
                    live4k = isPhoto4kLive(param.thisObject);
                } catch (Throwable t) {
                    if (allow(sEisLogs, 16)) {
                        error("getEisSessionParam", "state check error", t);
                    }
                    return;
                }
                if (!live4k) {
                    return;
                }
                Object original = param.getResult();
                param.setThrowable(null);
                param.setResult(0);
                if (allow(sEisLogs, 16)) {
                    debug("EIS override: original=" + original + " -> 0 (photo 4K live, unstabilized)");
                }
            }
        });
        debug("hooked getEisSessionParam");
    }

    private static void debug(String msg) {
        log(msg);
    }

    private static boolean isPhoto4kLive(Object thisObject) throws Exception {
        Object sm = getFieldValue(thisObject, "mSettingManager");
        Object moduleId = callMethod(
                callMethod(sm, "getCurrentModuleId", new Object[0]), "getModuleId", new Object[0]);
        Object state = callSettingValue(sm, LIVE_STATE_KEY);
        return "photo".equals(moduleId) && "2".equals(String.valueOf(state));
    }

    private static Object getFieldValue(Object target, String name) throws Exception {
        Class<?> c = target.getClass();
        while (c != null) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(target);
            } catch (NoSuchFieldException e) {
                c = c.getSuperclass();
            }
        }
        throw new NoSuchFieldException(name + " on " + target.getClass().getName());
    }

    private static Object callMethod(Object target, String name, Object[] args) throws Exception {
        Class<?> c = target.getClass();
        while (c != null) {
            for (Method m : c.getDeclaredMethods()) {
                if (!m.getName().equals(name) || m.getParameterTypes().length != args.length) {
                    continue;
                }
                m.setAccessible(true);
                return m.invoke(target, args);
            }
            c = c.getSuperclass();
        }
        throw new NoSuchMethodException(name + " on " + target.getClass().getName());
    }

    private static Object callSettingValue(Object settings, String key) throws Exception {
        Class<?> c = settings.getClass();
        while (c != null) {
            for (Method m : c.getDeclaredMethods()) {
                Class<?>[] p = m.getParameterTypes();
                if (m.getName().equals("getSettingValueFromKey") && p.length == 2 && p[0] == String.class) {
                    m.setAccessible(true);
                    return m.invoke(settings, key, new Class[0]);
                }
            }
            c = c.getSuperclass();
        }
        throw new NoSuchMethodException("getSettingValueFromKey on " + settings.getClass().getName());
    }

    private static Object invokeBuilder(Object b, String name, Class<?>[] types, Object[] args) throws Exception {
        Method m = b.getClass().getMethod(name, types);
        m.setAccessible(true);
        return m.invoke(b, args);
    }
}
