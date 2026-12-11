package rtmloadtest;

import jp.ngt.rtm.entity.train.EntityTrainBase;
import jp.ngt.rtm.entity.train.util.Formation;
import jp.ngt.rtm.entity.train.util.FormationEntry;
import jp.ngt.rtm.entity.train.util.FormationManager;
import net.minecraft.entity.Entity;
import net.minecraft.world.WorldServer;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 一部の車両しか読み込まれていない編成 (編成の中に空きの項目がある) を調べる／消す。
 * そういう編成が 1 本でもあると WebCTC の編成一覧 (/api/formations) が失敗して、地図に列車が 1 本も出なくなる。
 * <p>
 * /rtmlt partial               一覧
 * /rtmlt partial kill <編成ID>…  その編成を消す (周りのチャンクを読んで残りの車両も読み込んでから、100 tick 後に消す)
 */
final class Partial {
    /**
     * 残りの車両を探して読み込む範囲 (チャンク)
     */
    private static final int RADIUS = 13;

    private Partial() {
    }

    private static List<EntityTrainBase> liveTrains(Formation f) {
        List<EntityTrainBase> list = new ArrayList<EntityTrainBase>();
        for (int i = 0; i < f.size(); ++i) {
            FormationEntry entry = f.get(i);
            if (entry != null && entry.train != null && !entry.train.isDead) {
                list.add(entry.train);
            }
        }
        return list;
    }

    static List<String> list() {
        List<String> out = new ArrayList<String>();
        Map<Long, Formation> map = FormationManager.getInstance().getFormations();
        int total = 0;
        for (Map.Entry<Long, Formation> e : map.entrySet()) {
            ++total;
            Formation f = e.getValue();
            List<EntityTrainBase> live = liveTrains(f);
            if (live.size() == f.size()) {
                continue;
            }
            String where = "-";
            if (!live.isEmpty()) {
                EntityTrainBase t = live.get(0);
                where = t.getModelName() + " at " + (int) t.posX + " " + (int) t.posY + " " + (int) t.posZ;
            }
            out.add("formation " + e.getKey() + ": " + live.size() + " of " + f.size() + " cars loaded, " + where);
        }
        out.add(0, (out.isEmpty() ? "no" : String.valueOf(out.size())) + " partly loaded formations (of " + total + ")");
        return out;
    }

    static String kill(final WorldServer world, final long id) {
        Formation f = FormationManager.getInstance().getFormation(id);
        if (f == null) {
            return "formation " + id + " does not exist";
        }
        List<EntityTrainBase> live = liveTrains(f);
        //周りを読み込んで、残りの車両があれば編成に入れる
        Set<Long> seen = new HashSet<Long>();
        int loaded = 0;
        for (EntityTrainBase t : live) {
            int cx = ((int) Math.floor(t.posX)) >> 4;
            int cz = ((int) Math.floor(t.posZ)) >> 4;
            for (int x = cx - RADIUS; x <= cx + RADIUS; ++x) {
                for (int z = cz - RADIUS; z <= cz + RADIUS; ++z) {
                    long key = ((long) x << 32) | (z & 0xFFFFFFFFL);
                    if (!seen.add(key)) {
                        continue;
                    }
                    if (!world.theChunkProviderServer.chunkExists(x, z)) {
                        world.theChunkProviderServer.loadChunk(x, z);
                        ++loaded;
                        if (loaded % 50 == 0) {
                            FakePlayers.petWatchdog();
                        }
                    }
                }
            }
        }
        final int before = live.size();
        final int size = f.size();
        //読み込んだばかりの車両は、台車や座席がまだつながっていないので、少し待ってから消す
        LoadTestMod.schedule(100, new Runnable() {
            @Override
            public void run() {
                finish(world, id, before, size);
            }
        });
        return "formation " + id + ": " + before + " of " + size + " cars loaded, read " + loaded + " more chunks. removing in 100 ticks";
    }

    private static void finish(final WorldServer world, long id, int before, int size) {
        FormationManager manager = FormationManager.getInstance();
        Set<Long> known = new HashSet<Long>(manager.getFormations().keySet());
        List<EntityTrainBase> trains = new ArrayList<EntityTrainBase>();
        for (Object o : world.loadedEntityList) {
            if (o instanceof EntityTrainBase) {
                EntityTrainBase t = (EntityTrainBase) o;
                if (!t.isDead && t.getFormation() != null && t.getFormation().id == id) {
                    trains.add(t);
                }
            }
        }
        final List<double[]> spots = new ArrayList<double[]>();
        for (EntityTrainBase t : trains) {
            spots.add(new double[]{t.posX, t.posZ});
            t.setDead();
        }
        //消した後に残る「中身のない編成」(元の編成と、切り離しでできた編成) を一覧から外す
        int dropped = 0;
        for (Long fid : new ArrayList<Long>(manager.getFormations().keySet())) {
            if (fid != id && known.contains(fid)) {
                continue;
            }
            Formation f = manager.getFormation(fid);
            if (f != null && liveTrains(f).isEmpty()) {
                manager.removeFormation(fid);
                ++dropped;
            }
        }
        LoadTestMod.LOG.info("[rtmlt] partial kill " + id + ": removed " + trains.size() + " cars (" + before + " of " + size
                + " were loaded before), dropped " + dropped + " empty formations");
        if (!spots.isEmpty()) {
            LoadTestMod.schedule(80, new Runnable() {
                @Override
                public void run() {
                    int[] n = LineMode.sweepOrphans(world, new java.util.function.Predicate<Entity>() {
                        @Override
                        public boolean test(Entity e) {
                            for (double[] s : spots) {
                                double dx = e.posX - s[0];
                                double dz = e.posZ - s[1];
                                if (dx * dx + dz * dz < 14.0D * 14.0D) {
                                    return true;
                                }
                            }
                            return false;
                        }
                    }, true);
                    LoadTestMod.LOG.info("[rtmlt] partial kill: removed " + n[0] + " leftover bogies and " + n[1] + " leftover parts");
                }
            });
        }
    }
}
