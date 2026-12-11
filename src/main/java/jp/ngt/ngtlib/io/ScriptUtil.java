package jp.ngt.ngtlib.io;

import jdk.nashorn.api.scripting.NashornScriptEngineFactory;
import net.minecraft.launchwrapper.Launch;
import net.minecraft.launchwrapper.LaunchClassLoader;
import net.minecraft.util.ResourceLocation;

import javax.script.Bindings;
import javax.script.Compilable;
import javax.script.CompiledScript;
import javax.script.Invocable;
import javax.script.ScriptContext;
import javax.script.ScriptEngine;
import javax.script.ScriptException;
import javax.script.SimpleScriptContext;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

public final class ScriptUtil {
    private static volatile NashornScriptEngineFactory SEM;
    private static volatile ClassLoader SCRIPT_CLASS_LOADER;
    /** falseならクラス探しを覚えない元の動き (比べるためのスイッチ: -Dkaizpatch.scriptClassCache=false) */
    private static final boolean USE_SCRIPT_CLASS_CACHE = !"false".equals(System.getProperty("kaizpatch.scriptClassCache"));
    private static final String[] ENGINE_ARGS = {"-doe", "--language=es6"};

    /**
     * 古いJava 8 (8u51など) のNashornは、エンジンどうしで共有している表 (PropertyMap) を
     * 排他なしで書き換えるので、複数スレッドで同時にスクリプトを動かすと無限ループで固まることがある。
     * そういうJavaでは、モデルパック読み込み中のスクリプトを1本ずつ実行する。
     */
    private static final boolean LEGACY_NASHORN = detectLegacyNashorn();
    private static final Object LEGACY_LOCK = new Object();
    private static volatile boolean packLoading;

    /**
     * スクリプトのコンパイル結果をエンジン間で使い回すか (-Dkaizpatch.sharedScriptContext=true/false)。<br>
     * 既定: クライアントだけ入 (古いJava 8では、共有中はスクリプトの実行をいつも1本ずつにする)。
     */
    private static volatile boolean sharedContextUsable;
    /** falseならコンパイル済みを自前で覚えない (比べるためのスイッチ: -Dkaizpatch.compiledScriptCache=false) */
    private static final boolean USE_COMPILED_CACHE = !"false".equals(System.getProperty("kaizpatch.compiledScriptCache"));
    private static volatile boolean compiledCacheUsable;

    private static final AtomicLong SCRIPT_COUNT = new AtomicLong();
    private static final AtomicLong SCRIPT_NANOS = new AtomicLong();
    /**
     * 呼んだが存在しなかった関数 (エンジンごと)
     */
    private static final Map<ScriptEngine, Set<String>> MISSING_FUNCTIONS = Collections.synchronizedMap(new WeakHashMap<ScriptEngine, Set<String>>());


    /**
     * モデルパックは複数スレッドで読み込まれるので、同時に呼ばれても1回だけ実行する。<br>
     * (LaunchClassLoader の除外リストは HashSet で、同時に追加すると既存の項目
     * (Forge の "com.mojang." など) が消えることがある。消えると authlib のクラスが二重に読まれてサーバーが落ちる)
     */
    private static synchronized void init() {
        if (SEM != null) {
            return;
        }
        LaunchClassLoader loader = Launch.classLoader;
        loader.addClassLoaderExclusion("javax.");
        loader.addClassLoaderExclusion("jdk.nashorn.");
        SCRIPT_CLASS_LOADER = new ScriptClassLoader(loader);
        NashornScriptEngineFactory factory = new NashornScriptEngineFactory();

        String prop = System.getProperty("kaizpatch.sharedScriptContext");
        boolean share = prop != null ? "true".equals(prop)
                : cpw.mods.fml.common.FMLCommonHandler.instance().getSide().isClient();
        if (share) {
            try {
                //コンパイルはContextごとに1本ずつなので、新しいJavaではContextを読み込みスレッドの数だけ用意して並べて進める
                //(古いJavaはどのみち1本ずつ実行するので1つ)
                int contexts = LEGACY_NASHORN ? 1 : Math.max(1, Math.min(16, Runtime.getRuntime().availableProcessors() - 2));
                SharedContext.setup(factory, SCRIPT_CLASS_LOADER, Integer.getInteger("kaizpatch.sharedScriptContexts", contexts));
                sharedContextUsable = true;
            } catch (Throwable e) {
                NGTLog.debug("[ScriptUtil] shared script context is unavailable (%s)", e.toString());
            }
        }
        NGTLog.debug("[ScriptUtil] nashorn: %s, shared context: %s, compiled cache: %s",
                LEGACY_NASHORN ? "legacy (scripts run one by one while loading model packs; a newer Java 8 can run them in parallel)" : "thread-safe",
                sharedContextUsable, compiledCacheUsable);
        SEM = factory;
    }

    private static boolean detectLegacyNashorn() {
        String prop = System.getProperty("kaizpatch.scriptLock");
        if (prop != null) {
            return "true".equals(prop);
        }
        try {
            //LaunchClassLoaderからは見えないことがあるので、Java本体側のローダーで探す
            Class<?> clazz = Class.forName("jdk.nashorn.internal.runtime.PropertyMap", false, ClassLoader.getSystemClassLoader());
            for (Method method : clazz.getDeclaredMethods()) {
                if (method.getName().equals("changeProto")) {
                    return !Modifier.isSynchronized(method.getModifiers());
                }
            }
        } catch (Throwable ignored) {
        }
        return true;//分からなければ安全側
    }

    private static boolean scriptLockNeeded() {
        return LEGACY_NASHORN && (packLoading || sharedContextUsable);
    }

    /**
     * モデルパックの読み込みスレッドが、読み込みの始めと終わりに呼ぶ
     */
    public static void setPackLoading(boolean loading) {
        packLoading = loading;
    }

    /**
     * 読み込みログ用: doScriptの回数と合計時間
     */
    public static String scriptStats() {
        return String.format("scripts=%d, script time(sum of threads)=%.1fs, shared context=%s, compiled cache=%s, legacy nashorn=%s",
                SCRIPT_COUNT.get(), SCRIPT_NANOS.get() / 1.0e9, sharedContextUsable, compiledCacheUsable, LEGACY_NASHORN);
    }

    /**
     * スクリプトごとに別のエンジン (グローバル変数は別々) を作りつつ、コンパイラ部分 (Context) は1つを使い回す。<br>
     * 元はスクリプト1本ごとにContextから作り直していたので、同じスクリプト (とmozilla_compat.js) を
     * モデルの数だけコンパイルし直していた。<br>
     * 返すのは本物のNashornScriptEngine (ほかのMODがキャストしたりBindingsを触っても同じに動く)。
     * 公開APIではエンジンを「同じContextで増やす」ことができないので、中の項目を写して作る。
     */
    private static final class SharedContext {
        private static ScriptEngine[] masters;
        /**
         * コンパイル済みのスクリプト (Contextごと。鍵はファイル名+中身)。<br>
         * NashornのContextにも同じ覚え書きがあるが、そちらは引くだけでもContext全体のロックを取るので、
         * ほかのスクリプトのコンパイルが終わるまで待たされる (読み込みスレッドの3割がこの待ちだった)。
         */
        private static ConcurrentHashMap<ScriptKey, CompiledScript>[] compiled;
        /** mozilla_compat.js の中身 (読めなければnullで、元どおりload()で読む) */
        private static String mozillaCompat;
        private static sun.misc.Unsafe unsafe;
        private static Field[] engineFields;
        private static Field globalField;
        private static Field mirrorObjectField;

        static void setup(NashornScriptEngineFactory factory, ClassLoader loader, int contexts) throws Exception {
            String[] args = {"-doe", "--language=es6", "--class-cache-size=16384"};
            ScriptEngine[] engines = new ScriptEngine[Math.max(contexts, 1)];
            engines[0] = factory.getScriptEngine(args, loader);
            if (engines.length > 1) {
                //2つ目からは並べて作る (1つずつだとメインスレッドを1秒ほど止める)
                java.util.stream.IntStream.range(1, engines.length).parallel()
                        .forEach(i -> engines[i] = factory.getScriptEngine(args, loader));
            }
            @SuppressWarnings("unchecked")
            ConcurrentHashMap<ScriptKey, CompiledScript>[] caches = new ConcurrentHashMap[engines.length];
            for (int i = 0; i < caches.length; ++i) {
                caches[i] = new ConcurrentHashMap<>();
            }
            compiled = caches;
            mozillaCompat = USE_COMPILED_CACHE ? readMozillaCompat() : null;
            ScriptEngine engine = engines[0];
            Class<?> clazz = engine.getClass();

            Field theUnsafe = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            theUnsafe.setAccessible(true);
            unsafe = (sun.misc.Unsafe) theUnsafe.get(null);

            List<Field> fields = new ArrayList<>();
            for (Field field : clazz.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) {
                    continue;
                }
                field.setAccessible(true);
                fields.add(field);
                if (field.getName().equals("global")) {
                    globalField = field;
                }
            }
            if (globalField == null) {
                throw new IllegalStateException("unknown NashornScriptEngine layout");
            }
            engineFields = fields.toArray(new Field[0]);

            mirrorObjectField = Class.forName("jdk.nashorn.api.scripting.ScriptObjectMirror").getDeclaredField("sobj");
            mirrorObjectField.setAccessible(true);

            masters = engines;
            //1回作ってみて、動かなければここで例外にする
            String testScript = "function f(a) { return a + kaizpatchTest; } f(1);";
            ScriptEngine test = newEngine(testScript);
            test.put("kaizpatchTest", 1);
            Object result = test.eval(testScript);
            Object result2 = ((Invocable) test).invokeFunction("f", 2);
            if (!(result instanceof Number) || ((Number) result).intValue() != 2
                    || !(result2 instanceof Number) || ((Number) result2).intValue() != 3
                    || engine.get("kaizpatchTest") != null) {
                throw new IllegalStateException("shared context self test failed");
            }

            if (USE_COMPILED_CACHE) {
                //コンパイル済みを別のエンジンで動かしても、変数はそのエンジンのものになることを確かめる
                //(だめなら覚え書きを使わず、毎回エンジンに渡す)
                try {
                    ScriptEngine test2 = newEngine(testScript);
                    test2.put("kaizpatchTest", 10);
                    test.put(ScriptEngine.FILENAME, "<kaizpatch self test>");
                    test2.put(ScriptEngine.FILENAME, "<kaizpatch self test>");
                    Object r1 = eval(test, testScript, "<kaizpatch self test>", testScript);
                    Object r2 = eval(test2, testScript, "<kaizpatch self test>", testScript);
                    Object r3 = ((Invocable) test2).invokeFunction("f", 2);
                    boolean mozillaOk = true;
                    if (mozillaCompat != null) {
                        eval(test2, testScript, "<mozilla_compat>", mozillaCompat);
                        Object r4 = test2.eval("importPackage(java.util); typeof importClass == 'function' && new ArrayList().size() == 0;");
                        mozillaOk = Boolean.TRUE.equals(r4);
                    }
                    compiledCacheUsable = (r1 instanceof Number) && ((Number) r1).intValue() == 2
                            && (r2 instanceof Number) && ((Number) r2).intValue() == 11
                            && (r3 instanceof Number) && ((Number) r3).intValue() == 12
                            && compiled[index(testScript)].size() >= 1;
                    if (!mozillaOk) {
                        mozillaCompat = null;
                    }
                } catch (Throwable e) {
                    compiledCacheUsable = false;
                    NGTLog.debug("[ScriptUtil] compiled script cache is unavailable (%s)", e.toString());
                }
                for (ConcurrentHashMap<ScriptKey, CompiledScript> cache : compiled) {
                    cache.clear();
                }
            }
        }

        private static String readMozillaCompat() {
            try {
                Class<?> context = Class.forName("jdk.nashorn.internal.runtime.Context", false, ClassLoader.getSystemClassLoader());
                try (java.io.InputStream in = context.getResourceAsStream("resources/mozilla_compat.js")) {
                    if (in == null) {
                        return null;
                    }
                    java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(8192);
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                    }
                    return new String(out.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
                }
            } catch (Throwable e) {
                return null;
            }
        }

        private static int index(String script) {
            return (script.hashCode() & 0x7fffffff) % masters.length;
        }

        /**
         * engine.eval(code) と同じ (コンパイル→このエンジンの変数で実行)。コンパイル済みがあればそれを使う。<br>
         * engine は newEngine(routing) で作ったもの。ファイル名は先に engine.put(FILENAME, fileName) しておくこと。
         */
        static Object eval(ScriptEngine engine, String routing, String fileName, String code) throws ScriptException {
            ConcurrentHashMap<ScriptKey, CompiledScript> cache = compiled[index(routing)];
            ScriptKey key = new ScriptKey(fileName, code);
            CompiledScript script = cache.get(key);
            if (script == null) {
                script = ((Compilable) engine).compile(code);
                CompiledScript prev = cache.putIfAbsent(key, script);
                if (prev != null) {
                    script = prev;
                }
            }
            return script.eval(engine.getContext());
        }

        /**
         * load("nashorn:mozilla_compat.js") の代わり。中身を普通のスクリプトとして (コンパイル済みを使い回して) 実行する
         */
        static boolean evalMozillaCompat(ScriptEngine engine, String routing) throws ScriptException {
            String code = mozillaCompat;
            if (code == null || !compiledCacheUsable) {
                return false;
            }
            eval(engine, routing, "<mozilla_compat>", code);
            return true;
        }

        /**
         * 同じ中身のスクリプトはいつも同じContextに行く (コンパイル結果を使い回すため)
         */
        static ScriptEngine newEngine(String script) throws Exception {
            ScriptEngine master = masters[index(script)];
            ScriptEngine engine = (ScriptEngine) unsafe.allocateInstance(master.getClass());
            for (Field field : engineFields) {
                field.set(engine, field.get(master));
            }
            engine.setContext(new SimpleScriptContext());
            //新しいグローバル (このエンジンに結び付く)
            Bindings bindings = engine.createBindings();
            globalField.set(engine, mirrorObjectField.get(bindings));
            engine.setBindings(bindings, ScriptContext.ENGINE_SCOPE);
            return engine;
        }
    }

    private static final class ScriptKey {
        private final String fileName;
        private final String code;
        private final int hash;

        ScriptKey(String fileName, String code) {
            this.fileName = fileName == null ? "" : fileName;
            this.code = code;
            this.hash = this.fileName.hashCode() * 31 + code.hashCode();
        }

        @Override
        public int hashCode() {
            return this.hash;
        }

        @Override
        public boolean equals(Object obj) {
            if (!(obj instanceof ScriptKey)) {
                return false;
            }
            ScriptKey key = (ScriptKey) obj;
            return this.hash == key.hash && this.fileName.equals(key.fileName) && this.code.equals(key.code);
        }
    }

    /**
     * スクリプトからのクラス探し ({@code Java.type} や {@code Packages.jp.ngt...}) の結果を覚えておく。<br>
     * LaunchClassLoader は探すたびに全体へロックを掛けるので、モデルパックを複数スレッドで読むと
     * ここで順番待ちになり、同じロックを使うメインスレッド (ほかのMODの読み込み) まで待たせていた。
     * 見つかったクラスも「無い」という答えも変わらないので、2回目からはロックなしで返す。
     */
    private static final class ScriptClassLoader extends ClassLoader {
        static {
            registerAsParallelCapable();
        }

        private static final Object NOT_FOUND = new Object();
        private final ClassLoader delegate;
        private final ConcurrentHashMap<String, Object> cache = new ConcurrentHashMap<>(1024);

        ScriptClassLoader(ClassLoader delegate) {
            super(delegate);
            this.delegate = delegate;
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            Object cached = this.cache.get(name);
            if (cached == NOT_FOUND) {
                throw new QuietClassNotFoundException(name);
            } else if (cached != null) {
                return (Class<?>) cached;
            }

            try {
                Class<?> clazz = this.delegate.loadClass(name);
                this.cache.put(name, clazz);
                return clazz;
            } catch (ClassNotFoundException e) {
                this.cache.put(name, NOT_FOUND);
                throw e;
            }
        }
    }

    /**
     * 「無い」と分かっている名前用。スタックトレースを作らない
     * ({@code Packages.jp.ngt.rtm.X} は "jp"、"jp.ngt"… と順に試すので、無いのが普通)
     */
    private static final class QuietClassNotFoundException extends ClassNotFoundException {
        QuietClassNotFoundException(String name) {
            super(name);
        }

        @Override
        public synchronized Throwable fillInStackTrace() {
            return this;
        }
    }

    /**
     * 起動時にメインスレッドから呼んで、スクリプトエンジンを先に用意しておく
     */
    public static void prepare() {
        if (SEM == null) {
            init();
        }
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
        long t0 = System.nanoTime();
        try {
            if (scriptLockNeeded()) {
                synchronized (LEGACY_LOCK) {
                    return doScriptImpl(s, fileName);
                }
            }
            return doScriptImpl(s, fileName);
        } finally {
            SCRIPT_COUNT.incrementAndGet();
            SCRIPT_NANOS.addAndGet(System.nanoTime() - t0);
        }
    }

    private static ScriptEngine doScriptImpl(String s, String fileName) {
        ScriptEngine se = null;
        boolean cached = false;
        if (sharedContextUsable) {
            try {
                se = SharedContext.newEngine(s);
                cached = compiledCacheUsable;
            } catch (Throwable e) {
                //中の作りが違うJavaだった。以後は元の作り方に戻す
                sharedContextUsable = false;
                NGTLog.debug("[ScriptUtil] shared script context is unavailable (%s), fallback to separate engines", e.toString());
            }
        }
        if (se == null) {
            se = USE_SCRIPT_CLASS_CACHE
                    ? SEM.getScriptEngine(ENGINE_ARGS, SCRIPT_CLASS_LOADER)
                    : SEM.getScriptEngine(ENGINE_ARGS);
        }

        try {
            if (se.toString().contains("Nashorn")) {
                //Java8ではimportPackage()が使えないので、その対策
                //(名前と中身が同じならコンパイル結果を使い回せるので、ここは決まった名前で実行する)
                se.put(ScriptEngine.FILENAME, "<mozilla_compat>");
                if (!cached || !SharedContext.evalMozillaCompat(se, s)) {
                    se.eval("load(\"nashorn:mozilla_compat.js\");");
                }
            }
            se.put(ScriptEngine.FILENAME, fileName);

            //se.put("packreg", REGISTER);

            if (cached) {
                SharedContext.eval(se, s, fileName, s);
            } else {
                se.eval(s);
            }
            return se;
        } catch (ScriptException e) {
            throw new RuntimeException("Script exec error" + "\n" + s, e);
        }
    }

    public static Object doScriptFunction(ScriptEngine se, String func, Object... args) {
        try {
            if (scriptLockNeeded()) {
                synchronized (LEGACY_LOCK) {
                    return ((Invocable) se).invokeFunction(func, args);
                }
            }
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
            if (scriptLockNeeded()) {
                synchronized (LEGACY_LOCK) {
                    return ((Invocable) se).invokeFunction(func, args);
                }
            }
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