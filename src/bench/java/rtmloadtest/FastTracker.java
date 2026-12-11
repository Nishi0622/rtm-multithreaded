package rtmloadtest;

import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityTracker;
import net.minecraft.entity.EntityTrackerEntry;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.launchwrapper.Launch;
import net.minecraft.launchwrapper.LaunchClassLoader;
import net.minecraft.util.IntHashMap;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.util.List;

/**
 * 実験用: プレイヤーにチャンクを送るたびに呼ばれる EntityTracker.func_85172_a は、
 * 追跡中の全エンティティを総なめして「このチャンクにいるもの」を探す。
 * 伯方では約 6,000 個 × 1 人あたり毎 tick 4 チャンクほどで、乗客が増えるとここが一番重い。
 * ここではチャンクが持っているエンティティの一覧から引くだけにして、効き目を測り比べる。
 * /rtmlt fasttracker on|off で切り替える（off なら元の処理をそのまま呼ぶ）。
 */
public final class FastTracker extends EntityTracker {
    static volatile boolean enabled;
    private IntHashMap ids;

    private FastTracker(WorldServer world) {
        super(world);
    }

    @Override
    public void func_85172_a(EntityPlayerMP player, Chunk chunk) {
        IntHashMap map = this.ids;
        if (!enabled || map == null) {
            super.func_85172_a(player, chunk);
            return;
        }
        List[] lists = chunk.entityLists;
        for (List list : lists) {
            for (int i = 0; i < list.size(); ++i) {
                Entity entity = (Entity) list.get(i);
                if (entity == player) {
                    continue;
                }
                EntityTrackerEntry entry = (EntityTrackerEntry) map.lookup(entity.getEntityId());
                if (entry != null && entry.myEntity == entity) {
                    entry.tryStartWachingThis(player);
                }
            }
        }
    }

    /**
     * ワールドの EntityTracker を、中身（追跡中の一覧など）を共有したままこのクラスに差し替える。
     *
     * @return 結果の説明
     */
    static String install(WorldServer world) throws Exception {
        EntityTracker old = world.getEntityTracker();
        if (old instanceof FastTracker) {
            return "already installed";
        }
        if (old.getClass() != EntityTracker.class) {
            return "not installed: the tracker is " + old.getClass().getName();
        }
        FastTracker fresh = new FastTracker(world);
        int copied = 0;
        for (Field f : EntityTracker.class.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) {
                continue;
            }
            f.setAccessible(true);
            f.set(fresh, f.get(old));
            ++copied;
            if (f.getType() == IntHashMap.class) {
                fresh.ids = (IntHashMap) f.get(old);
            }
        }
        if (fresh.ids == null) {
            return "not installed: no IntHashMap field in EntityTracker";
        }
        int replaced = 0;
        for (Class<?> c = world.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || f.getType() != EntityTracker.class) {
                    continue;
                }
                f.setAccessible(true);
                if (f.get(world) == old) {
                    f.set(world, fresh);
                    ++replaced;
                }
            }
        }
        if (world.getEntityTracker() != fresh) {
            return "not installed: getEntityTracker still returns the old one (replaced " + replaced + " fields)";
        }
        return "installed (copied " + copied + " fields, replaced " + replaced + ")";
    }

    /**
     * 動いているサーバーで実際に使われているクラス（パッチ・変換後）をファイルに書き出す。調査用。
     */
    static String dumpClass(String name, File dir) throws Exception {
        LaunchClassLoader cl = Launch.classLoader;
        Method un = LaunchClassLoader.class.getDeclaredMethod("untransformName", String.class);
        Method tr = LaunchClassLoader.class.getDeclaredMethod("transformName", String.class);
        Method run = LaunchClassLoader.class.getDeclaredMethod("runTransformers", String.class, String.class, byte[].class);
        un.setAccessible(true);
        tr.setAccessible(true);
        run.setAccessible(true);
        String u = (String) un.invoke(cl, name);
        String t = (String) tr.invoke(cl, name);
        byte[] basic = cl.getClassBytes(u);
        byte[] out = (byte[]) run.invoke(cl, u, t, basic);
        if (out == null) {
            return name + ": no bytes";
        }
        File file = new File(dir, t.replace('.', '/') + ".class");
        file.getParentFile().mkdirs();
        Files.write(file.toPath(), out);
        return name + " (" + u + "): " + out.length + " bytes";
    }
}
