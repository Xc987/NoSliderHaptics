package io.github.xc987.nosliderhaptics;

import android.view.View;
import android.widget.SeekBar;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Enumeration;

import dalvik.system.DexFile;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class MainHook implements IXposedHookLoadPackage {

    // Set to true to log the stack of every non-blocked VibratorHelper call
    private static final boolean DEBUG = false;

    private static final String[] FALLBACK_CLASSES = {
            "com.android.systemui.haptics.slider.SliderHapticFeedbackProvider",
            "com.android.systemui.haptics.slider.SeekableSliderHapticPlugin",
            "com.android.systemui.haptics.slider.SeekbarHapticPlugin",
            "com.android.systemui.settings.brightness.BrightnessSliderHapticPlugin"
    };

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (!lpparam.packageName.equals("com.android.systemui")) return;

        XposedBridge.log("NoSliderVibration: active in SystemUI");

        final XC_MethodHook voidNoOp = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                param.setResult(null);
            }
        };

        // 1. Block slider haptic classes at the source (thread-independent)
        hookSliderHapticClasses(lpparam, voidNoOp);

        // 2. View.performHapticFeedback, only when the view is a slider/seekbar
        try {
            XposedBridge.hookAllMethods(View.class, "performHapticFeedback", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    Object v = param.thisObject;
                    if (v instanceof SeekBar
                            || v.getClass().getName().toLowerCase().contains("slider")
                            || v.getClass().getName().toLowerCase().contains("seekbar")) {
                        param.setResult(true);
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log("NoSliderVibration: View hook failed - " + t);
        }

        // 3. Fallback: VibratorHelper, with stack check (runs on caller thread before executor hop)
        try {
            Class<?> helper = XposedHelpers.findClassIfExists(
                    "com.android.systemui.statusbar.VibratorHelper", lpparam.classLoader);
            if (helper != null) {
                XC_MethodHook helperHook = new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        StackTraceElement[] stack = new Throwable().getStackTrace();
                        if (isSliderStack(stack)) {
                            param.setResult(null);
                        } else if (DEBUG) {
                            StringBuilder sb = new StringBuilder("NoSliderVibration passed stack:\n");
                            for (StackTraceElement e : stack) sb.append("  ").append(e).append('\n');
                            XposedBridge.log(sb.toString());
                        }
                    }
                };
                for (Method m : helper.getDeclaredMethods()) {
                    if (m.getName().equals("vibrate") && m.getReturnType() == void.class
                            && !Modifier.isAbstract(m.getModifiers())) {
                        XposedBridge.hookMethod(m, helperHook);
                    }
                }
            }
        } catch (Throwable t) {
            XposedBridge.log("NoSliderVibration: VibratorHelper hook failed - " + t);
        }
    }

    private void hookSliderHapticClasses(XC_LoadPackage.LoadPackageParam lpparam, XC_MethodHook hook) {
        int count = 0;

        // Auto-discover by class name
        try {
            DexFile df = new DexFile(lpparam.appInfo.sourceDir);
            Enumeration<String> entries = df.entries();
            while (entries.hasMoreElements()) {
                String name = entries.nextElement();
                if (!name.startsWith("com.android.systemui") || name.indexOf('$') >= 0) continue;
                String l = name.toLowerCase();
                if (!l.contains("haptic")) continue;
                if (!(l.contains("slider") || l.contains("seekbar")
                        || l.contains("brightness") || l.contains("volume"))) continue;
                count += hookVoidMethods(name, lpparam.classLoader, hook);
            }
        } catch (Throwable t) {
            XposedBridge.log("NoSliderVibration: dex scan failed - " + t);
        }

        // Known names as a safety net (already-hooked methods are harmless to hook twice)
        if (count == 0) {
            for (String name : FALLBACK_CLASSES) {
                count += hookVoidMethods(name, lpparam.classLoader, hook);
            }
        }
        XposedBridge.log("NoSliderVibration: hooked " + count + " slider haptic methods");
    }

    private int hookVoidMethods(String className, ClassLoader cl, XC_MethodHook hook) {
        int n = 0;
        try {
            Class<?> c = XposedHelpers.findClassIfExists(className, cl);
            if (c == null) return 0;
            for (Method m : c.getDeclaredMethods()) {
                if (m.getReturnType() == void.class
                        && !Modifier.isAbstract(m.getModifiers())
                        && !m.isSynthetic()) {
                    XposedBridge.hookMethod(m, hook);
                    n++;
                }
            }
            XposedBridge.log("NoSliderVibration: hooked class " + className);
        } catch (Throwable t) {
            XposedBridge.log("NoSliderVibration: failed " + className + " - " + t);
        }
        return n;
    }

    private boolean isSliderStack(StackTraceElement[] stack) {
        for (StackTraceElement e : stack) {
            String l = e.getClassName().toLowerCase();
            if (l.startsWith("de.robv") || l.startsWith("org.lsposed") || l.startsWith("lsposed")) continue;
            if (l.contains("seekbar") || l.contains("slider")
                    || l.contains("brightnesscontroller") || l.contains("volumedialog")) {
                return true;
            }
        }
        return false;
    }
}