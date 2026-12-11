package rtmloadtest;

import jp.ngt.ngtlib.io.ScriptUtil;
import jp.ngt.rtm.modelpack.ModelPackManager;
import jp.ngt.rtm.modelpack.modelset.ModelSetBase;

import javax.script.ScriptEngine;
import java.lang.reflect.Field;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.TreeSet;

/**
 * 実験: 「車掌システム関数」(hi03_server_conductorSystem) のプレイヤー探しを、
 * ワールドの全エンティティ (loadedEntityList) ではなくプレイヤー一覧 (playerEntities) から行う版に差し替える。
 * 元のスクリプトは全エンティティを 1 つずつ見て EntityPlayer だけを拾っているので、結果は同じになるはず。
 * <p>
 * /rtmlt fastscript on|off
 * <p>
 * サーバースクリプトを書き換えた文面で評価し直し、モデルごとのエンジン (serverSE) を入れ替える。
 * off で元のエンジンに戻す。対象の文面が見つからないモデルには触らない。
 */
final class FastScript {
    private static final String MARK = "hi03_server_conductorSystem";
    private static final String FROM = "var loadedEntityList = world.field_72996_f;";
    private static final String TO = "var loadedEntityList = world.field_73010_i;";

    private static final Map<ModelSetBase, ScriptEngine> ORIGINAL = new IdentityHashMap<ModelSetBase, ScriptEngine>();
    private static final Map<ModelSetBase, ScriptEngine> PATCHED = new IdentityHashMap<ModelSetBase, ScriptEngine>();

    private FastScript() {
    }

    @SuppressWarnings("unchecked")
    static String set(boolean on) throws Exception {
        Field f = ModelPackManager.class.getDeclaredField("allModelSetMap");
        f.setAccessible(true);
        Map<String, Map<String, ModelSetBase>> all = (Map<String, Map<String, ModelSetBase>>) f.get(ModelPackManager.INSTANCE);

        int withScript = 0;
        int changed = 0;
        TreeSet<String> paths = new TreeSet<String>();
        for (Map<String, ModelSetBase> map : all.values()) {
            for (ModelSetBase set : map.values()) {
                String path = set.getConfig().serverScriptPath;
                if (path == null || set.serverSE == null) {
                    continue;
                }
                ++withScript;
                if (!on) {
                    ScriptEngine original = ORIGINAL.get(set);
                    if (original != null && set.serverSE != original) {
                        set.serverSE = original;
                        ++changed;
                        paths.add(path);
                    }
                    continue;
                }
                ScriptEngine patched = PATCHED.get(set);
                if (patched == null) {
                    String src = ModelPackManager.INSTANCE.getScript(path);
                    if (!src.contains(MARK) || !src.contains(FROM)) {
                        continue;
                    }
                    patched = ScriptUtil.doScript(src.replace(FROM, TO), path);
                    PATCHED.put(set, patched);
                    ORIGINAL.put(set, set.serverSE);
                }
                if (set.serverSE != patched) {
                    set.serverSE = patched;
                    ++changed;
                    paths.add(path);
                }
            }
        }
        return (on ? "on" : "off") + ": switched " + changed + " of " + withScript + " models with a server script " + paths;
    }
}
