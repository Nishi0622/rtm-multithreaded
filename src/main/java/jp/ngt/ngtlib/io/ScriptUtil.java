package jp.ngt.ngtlib.io;

import jdk.nashorn.api.scripting.NashornScriptEngineFactory;
import net.minecraft.launchwrapper.Launch;
import net.minecraft.launchwrapper.LaunchClassLoader;
import net.minecraft.util.ResourceLocation;

import javax.script.Invocable;
import javax.script.ScriptEngine;
import javax.script.ScriptException;
import java.io.IOException;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

public final class ScriptUtil {
    private static NashornScriptEngineFactory SEM;
    /**
     * 呼んだが存在しなかった関数 (エンジンごと)
     */
    private static final Map<ScriptEngine, Set<String>> MISSING_FUNCTIONS = Collections.synchronizedMap(new WeakHashMap<ScriptEngine, Set<String>>());


    private static void init() {
        LaunchClassLoader loader = Launch.classLoader;
        loader.addClassLoaderExclusion("javax.");
        loader.addClassLoaderExclusion("jdk.nashorn.");
        SEM = new NashornScriptEngineFactory();
    }

    /**
     * JavaScriptの実行
     */
    public static ScriptEngine doScript(ResourceLocation resource) {
        try {
            String script = NGTText.getText(resource, true);
            return doScript(script, resource.getResourcePath());
        } catch (IOException e) {
            throw new RuntimeException("Script load error : " + resource.getResourcePath(), e);
        }
    }

    public static ScriptEngine doScript(String s) {
        return doScript(s, "<unnamed script>");
    }

    public static ScriptEngine doScript(String s, String fileName) {
        if (SEM == null) {
            init();
        }
        ScriptEngine se = SEM.getScriptEngine("-doe", "--language=es6");
        try {
            se.put(ScriptEngine.FILENAME, fileName);
            if (se.toString().contains("Nashorn")) {
                //Java8ではimportPackage()が使えないので、その対策
                se.eval("load(\"nashorn:mozilla_compat.js\");");
            }

            //se.put("packreg", REGISTER);

            se.eval(s);
            return se;
        } catch (ScriptException e) {
            throw new RuntimeException("Script exec error" + "\n" + s, e);
        }
    }

    public static Object doScriptFunction(ScriptEngine se, String func, Object... args) {
        try {
            return ((Invocable) se).invokeFunction(func, args);
        } catch (NoSuchMethodException | ScriptException e) {
            throw new RuntimeException("Script exec error : " + func, e);
        }
    }

    public static Object doScriptIgnoreError(ScriptEngine se, String func, Object... args) {
        Set<String> missing = MISSING_FUNCTIONS.get(se);
        if (missing != null && missing.contains(func)) {
            return null;
        }

        try {
            return ((Invocable) se).invokeFunction(func, args);
        } catch (NoSuchMethodException e) {
            //スクリプトに関数が無い場合、毎tick例外とスタックトレースを出し続けないよう、1回だけ記録して以後は呼ばない
            synchronized (MISSING_FUNCTIONS) {
                Set<String> set = MISSING_FUNCTIONS.get(se);
                if (set == null) {
                    set = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
                    MISSING_FUNCTIONS.put(se, set);
                }
                set.add(func);
            }
            new RuntimeException("Script exec error : " + func, e).printStackTrace();
            return null;
        } catch (Exception e) {
            new RuntimeException("Script exec error : " + func, e).printStackTrace();
            return null;
        }
    }

    public static Object getScriptField(ScriptEngine se, String fieldName) {
        return se.get(fieldName);
    }

}