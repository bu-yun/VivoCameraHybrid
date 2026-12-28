package com.vivo.camera.hybrid;

import android.util.Log;
import android.util.Size;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicInteger;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * V2415A camera hybrid for LSPosed.
 *
 * Base profile: the native PD2419 feature profile is kept active so the camera
 * keeps its PD2419 behaviour, including 4K120 and the advanced video options.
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
 */
public class CameraHybridModule implements IXposedHookLoadPackage {
    private static final String TAG = "CameraHybrid";
    private static final String PKG = "com.android.camera";
    private static final String TARGET_PROFILE = "PD2419";
    private static final String FC_COMMON = "com.android.camera.featureconfig.FeatureConfig_common";
    private static final String FM = "com.android.camera.featureconfig.FeatureManager";
    private static final String LIVE_ADDITION = "com.android.camera.additionnew.livephoto.LivePhotoAddition";
    private static final String EIS_ADDITION = "com.android.camera.additionnew.eis.EisAddition";
    private static final String LIVE_STATE_KEY = "pre_camera_live_photo_ui_state";

    private static boolean sInitialized = false;
    private static final AtomicInteger sCapabilityLogs = new AtomicInteger();
    private static final AtomicInteger sConfigLogs = new AtomicInteger();
    private static final AtomicInteger sSizeLogs = new AtomicInteger();
    private static final AtomicInteger sEisLogs = new AtomicInteger();

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (!PKG.equals(lpparam.packageName)) {
            return;
        }

        final String profile = readSystemProperty("ro.product.model.bbk", "");
        if (!TARGET_PROFILE.equals(profile)) {
            log("skip: ro.product.model.bbk=" + profile + " (module requires " + TARGET_PROFILE + ")");
            return;
        }

        synchronized (CameraHybridModule.class) {
            if (sInitialized) {
                return;
            }
            sInitialized = true;
        }
        log("init pkg=" + lpparam.packageName + " process=" + lpparam.processName + " profile=" + profile);
        final ClassLoader cl = lpparam.classLoader;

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
    }

    private static void hookSafely(String name, Runnable action) {
        try {
            action.run();
        } catch (Throwable t) {
            log("hook " + name + " failed: " + Log.getStackTraceString(t));
        }
    }

    private static void log(String msg) {
        Log.i(TAG, msg);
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
            log("readSystemProperty(" + key + ") failed: " + t);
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
                    log("getLivePhotoConfig hook error: " + Log.getStackTraceString(t));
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
                        log("getLivePhotoRecordSizeV1 hook error: " + Log.getStackTraceString(t));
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
                        log("getEisSessionParam state check error: " + Log.getStackTraceString(t));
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
