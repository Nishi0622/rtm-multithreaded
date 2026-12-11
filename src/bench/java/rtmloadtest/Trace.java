package rtmloadtest;

import cpw.mods.fml.relauncher.ReflectionHelper;
import jp.ngt.rtm.entity.train.EntityBogie;
import jp.ngt.rtm.entity.train.EntityTrainBase;
import jp.ngt.rtm.entity.train.util.Formation;
import jp.ngt.rtm.entity.train.util.FormationEntry;
import jp.ngt.rtm.entity.vehicle.VehicleTrackerEntry;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityTracker;
import net.minecraft.entity.EntityTrackerEntry;
import net.minecraft.world.WorldServer;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * クライアントに見える車間を調べるための記録。
 * <p>
 * クライアントは、車両ごとに届いた位置へ 3 tick かけて寄せるだけなので、
 * 「どの tick に、どの位置が送られたか」が分かれば、クライアントの画面上の位置を後から計算できる。
 * <p>
 * /rtmlt phases                     編成ごとに、各車両 (と台車) が最後に位置を送ってからの tick 数を並べる (そろっていれば同じ tick に送っている)
 * /rtmlt align [on|off]             本体の「同じ編成は同じ tick に送る」を入り切りする (比べる用)
 * /rtmlt trace [秒=20] [編成=0] [ラベル]  その編成の全車両・台車の位置と「送ったか」を毎 tick 記録する (rtmloadtest-trace.txt)
 */
final class Trace {
    private static Field fieldTrackedEntities;

    private Trace() {
    }

    private static Map<Entity, EntityTrackerEntry> entries(WorldServer world) {
        Map<Entity, EntityTrackerEntry> map = new IdentityHashMap<Entity, EntityTrackerEntry>();
        try {
            if (fieldTrackedEntities == null) {
                fieldTrackedEntities = ReflectionHelper.findField(EntityTracker.class, "trackedEntities", "field_72793_b");
            }
            Set set = (Set) fieldTrackedEntities.get(world.getEntityTracker());
            for (Object o : set) {
                EntityTrackerEntry e = (EntityTrackerEntry) o;
                if (e != null && (e.myEntity instanceof EntityTrainBase || e.myEntity instanceof EntityBogie)) {
                    map.put(e.myEntity, e);
                }
            }
        } catch (Exception e) {
            LoadTestMod.LOG.error("[rtmlt] trace: cannot read the tracker", e);
        }
        return map;
    }

    private static Field fieldLastSentTicks;

    /**
     * 最後に位置を送ってから何 tick たったか (tick の頭で見て 1 なら、直前の tick に送った)。分からなければ -1
     */
    private static int sinceSent(EntityTrackerEntry e) {
        if (!(e instanceof VehicleTrackerEntry)) {
            return -1;
        }
        try {
            if (fieldLastSentTicks == null) {
                Field f = VehicleTrackerEntry.class.getDeclaredField("lastSentTicks");
                f.setAccessible(true);
                fieldLastSentTicks = f;
            }
            return e.ticks - fieldLastSentTicks.getInt(e);
        } catch (Exception ex) {
            return -1;
        }
    }

    /**
     * 走っている車両で、最後に送ってからの tick 数 (1〜周期)。同じ値どうしは同じ tick に送っている。止まっている車両は 9
     */
    private static int phase(EntityTrackerEntry e) {
        int n = sinceSent(e);
        return n < 0 ? -1 : Math.min(n, 9);
    }

    static List<String> phases(WorldServer world) {
        Map<Entity, EntityTrackerEntry> map = entries(world);
        Map<Formation, Boolean> formations = new LinkedHashMap<Formation, Boolean>();
        int loose = 0;
        for (Entity e : map.keySet()) {
            if (e instanceof EntityTrainBase) {
                Formation f = ((EntityTrainBase) e).getFormation();
                if (f == null) {
                    ++loose;
                } else {
                    formations.put(f, Boolean.TRUE);
                }
            }
        }
        List<String> out = new ArrayList<String>();
        int aligned = 0, total = 0;
        for (Formation f : formations.keySet()) {
            StringBuilder sb = new StringBuilder();
            int first = -2;
            boolean same = true;
            int cars = 0;
            for (int i = 0; i < f.size(); ++i) {
                FormationEntry entry = f.get(i);
                if (entry == null || entry.train == null || entry.train.isDead) {
                    sb.append(" -");
                    continue;
                }
                ++cars;
                EntityTrainBase t = entry.train;
                int p = phase(map.get(t));
                int b0 = phase(map.get(t.getBogie(0)));
                int b1 = phase(map.get(t.getBogie(1)));
                sb.append(' ').append(p).append('[').append(b0).append(b1).append(']');
                if (first == -2) {
                    first = p;
                }
                if (p != first || b0 != first || b1 != first) {
                    same = false;
                }
            }
            if (cars < 2) {
                continue;
            }
            ++total;
            if (same) {
                ++aligned;
            }
            if (out.size() < 45) {
                out.add((same ? "same " : "MIXED") + sb);
            }
        }
        out.add(0, total + " formations of 2+ cars, " + aligned + " send all cars in the same tick, " + (total - aligned)
                + " do not (car[front bogie, back bogie], ticks since the last send; 9 = not moving)" + (loose > 0 ? ", cars without formation: " + loose : ""));
        return out;
    }

    static String start(final WorldServer world, int formation, int seconds, final String label) {
        List<List<EntityTrainBase>> all = LineMode.resolve(world);
        if (formation < 0 || formation >= all.size() || all.get(formation) == null) {
            return "formation " + formation + " is not available (" + all.size() + " formations)";
        }
        final List<EntityTrainBase> cars = all.get(formation);
        final List<Entity> ents = new ArrayList<Entity>();
        final StringBuilder kinds = new StringBuilder();
        for (EntityTrainBase t : cars) {
            ents.add(t);
            kinds.append('C');
            for (int i = 0; i < 2; ++i) {
                EntityBogie b = t.getBogie(i);
                if (b != null) {
                    ents.add(b);
                    kinds.append(i == 0 ? 'f' : 'b');
                }
            }
        }
        final Map<Entity, EntityTrackerEntry> map = entries(world);
        final int total = Math.max(20, seconds * 20);
        final StringBuilder buf = new StringBuilder(total * ents.size() * 40);
        buf.append("# ").append(label).append(" kinds=").append(kinds).append(" cars=").append(cars.size()).append('\n');
        Runnable r = new Runnable() {
            private int n;

            @Override
            public void run() {
                //ここは tick の頭。位置と追跡エントリーは、直前の tick が終わったときのまま
                buf.append(label).append(',').append(this.n).append(',').append(System.nanoTime());
                for (Entity e : ents) {
                    EntityTrackerEntry te = map.get(e);
                    int sent = sinceSent(te) == 1 ? 1 : 0;
                    buf.append(',').append((float) e.posX).append(',').append((float) e.posY).append(',').append((float) e.posZ).append(',').append(sent);
                }
                buf.append('\n');
                if (++this.n < total) {
                    LoadTestMod.schedule(1, this);
                    return;
                }
                File file = new File("rtmloadtest-trace.txt");
                try (Writer w = new OutputStreamWriter(new FileOutputStream(file, true), StandardCharsets.UTF_8)) {
                    w.write(buf.toString());
                } catch (Exception e) {
                    LoadTestMod.LOG.error("[rtmlt] trace: cannot write", e);
                }
                LoadTestMod.broadcast("trace " + label + ": " + total + " ticks written to " + file.getName());
            }
        };
        LoadTestMod.schedule(1, r);
        return "recording formation " + formation + " (" + cars.size() + " cars) for " + total + " ticks";
    }
}
