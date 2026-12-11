package rtmloadtest;

import jp.ngt.rtm.entity.train.EntityBogie;
import jp.ngt.rtm.entity.train.EntityTrainBase;
import jp.ngt.rtm.modelpack.ModelPackManager;
import jp.ngt.rtm.modelpack.cfg.TrainConfig;
import jp.ngt.rtm.modelpack.modelset.ModelSetVehicleBase;
import jp.ngt.rtm.rail.TileEntityLargeRailBase;
import jp.ngt.rtm.rail.TileEntityLargeRailCore;
import jp.ngt.rtm.rail.util.RailMap;
import net.minecraft.entity.Entity;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.MathHelper;
import net.minecraft.world.WorldServer;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

/**
 * ワールドに元からある線路の上に編成を並べて走らせる。<br>
 * 試験用の線路は敷かない。置いた車両はUUIDで覚えておき、後片付けではその車両だけを消す。
 */
public final class LineMode {
    private static final String FILE = "rtmloadtest-line.properties";

    public static final class Car {
        public final UUID id;
        public double x, y, z;

        Car(UUID id, double x, double y, double z) {
            this.id = id;
            this.x = x;
            this.y = y;
            this.z = z;
        }
    }

    /**
     * 置いた編成 (各編成は進行方向の先頭から)
     */
    public static final List<List<Car>> FORMATIONS = new ArrayList<>();
    /**
     * 伯方専用の運転での線 (0=北行き, 1=南行き)。それ以外は-1。FORMATIONSと同じ並び
     */
    public static final List<Integer> TRACK = new ArrayList<>();
    static boolean spawning;

    private LineMode() {
    }

    public static boolean active() {
        return spawning || !FORMATIONS.isEmpty();
    }

    //--- 線路をたどる -------------------------------------------------------------------------------------------------

    static int splitOf(RailMap rm) {
        return Math.max(128, (int) (rm.getLength() * 32.0D));
    }

    /**
     * 点の増える向きの単位ベクトル {x, z}
     */
    private static double[] tangentAt(RailMap rm, int split, int index) {
        int i0 = Math.max(0, Math.min(split - 1, index));
        double[] a = rm.getRailPos(split, i0);
        double[] b = rm.getRailPos(split, i0 + 1);
        double tx = b[1] - a[1];
        double tz = b[0] - a[0];
        double n = Math.sqrt(tx * tx + tz * tz);
        return n < 1.0E-9D ? new double[]{0.0D, 1.0D} : new double[]{tx / n, tz / n};
    }

    /**
     * その場所の線路。分岐器のように複数の線形があるときは、(x, z) に一番近いものを返す。
     *
     * @param y この高さから下へ探す
     */
    public static RailMap railMapAt(WorldServer world, double x, double y, double z) {
        TileEntityLargeRailBase rail = TileEntityLargeRailBase.getRailFromCoordinates(world, x, y, z);
        if (rail == null) {
            return null;
        }
        TileEntityLargeRailCore core = rail.getRailCore();
        if (core == null) {
            return null;
        }
        RailMap[] maps = core.getAllRailMaps();
        if (maps == null) {
            return null;
        }
        RailMap best = null;
        double bestSq = Double.MAX_VALUE;
        for (RailMap rm : maps) {
            if (rm == null) {
                continue;
            }
            int split = splitOf(rm);
            double[] p = rm.getRailPos(split, rm.getNearlestPoint(split, x, z));
            double d = (p[1] - x) * (p[1] - x) + (p[0] - z) * (p[0] - z);
            if (d < bestSq) {
                bestSq = d;
                best = rm;
            }
        }
        return best;
    }

    private static final class Walker {
        final WorldServer world;
        RailMap rm;
        int split;
        int index;
        int sign;
        double x, y, z;
        /**
         * 進む向き (単位ベクトル)
         */
        double dx, dz;

        Walker(WorldServer world) {
            this.world = world;
        }

        void set(RailMap rm, int split, int index, int sign) {
            this.rm = rm;
            this.split = split;
            this.index = Math.max(0, Math.min(split, index));
            this.sign = sign;
            double[] p = rm.getRailPos(split, this.index);
            this.x = p[1];
            this.z = p[0];
            this.y = rm.getRailHeight(split, this.index);
            double[] t = tangentAt(rm, split, sign > 0 ? this.index : this.index - 1);
            this.dx = t[0] * sign;
            this.dz = t[1] * sign;
        }

        /**
         * 線路に沿って dist ブロック進む
         *
         * @return 線路が途切れたらfalse
         */
        boolean advance(double dist) {
            for (int guard = 0; guard < 4000 && dist > 1.0E-6D; ++guard) {
                double len = this.rm.getLength();
                int left = this.sign > 0 ? this.split - this.index : this.index;
                double remain = left * len / this.split;
                if (dist <= remain) {
                    int steps = Math.max(1, (int) Math.round(dist / len * this.split));
                    this.set(this.rm, this.split, this.index + this.sign * Math.min(steps, left), this.sign);
                    return true;
                }
                dist -= remain;
                this.set(this.rm, this.split, this.sign > 0 ? this.split : 0, this.sign);
                if (!this.nextRail()) {
                    return false;
                }
            }
            return dist <= 1.0E-6D;
        }

        /**
         * 今の線路の端から、その先につながる線路へ移る
         */
        private boolean nextRail() {
            for (double step = 0.6D; step <= 3.1D; step += 0.6D) {
                double px = this.x + this.dx * step;
                double pz = this.z + this.dz * step;
                this.world.theChunkProviderServer.loadChunk(MathHelper.floor_double(px) >> 4, MathHelper.floor_double(pz) >> 4);
                TileEntityLargeRailBase rail = TileEntityLargeRailBase.getRailFromCoordinates(this.world, px, this.y + 2.5D, pz);
                if (rail == null) {
                    continue;
                }
                TileEntityLargeRailCore core = rail.getRailCore();
                RailMap[] maps = core == null ? null : core.getAllRailMaps();
                if (maps == null) {
                    continue;
                }
                RailMap best = null;
                int bestSplit = 0;
                int bestIndex = 0;
                int bestSign = 1;
                double bestScore = -Double.MAX_VALUE;
                for (RailMap m : maps) {
                    if (m == null || m == this.rm) {
                        continue;
                    }
                    int sp = splitOf(m);
                    int i = m.getNearlestPoint(sp, this.x, this.z);
                    double[] p = m.getRailPos(sp, i);
                    double dSq = (p[1] - this.x) * (p[1] - this.x) + (p[0] - this.z) * (p[0] - this.z);
                    //下を通る別の路線や、離れた線路は対象外
                    if (Math.abs(m.getRailHeight(sp, i) - this.y) > 2.5D || dSq > 9.0D) {
                        continue;
                    }
                    double[] t = tangentAt(m, sp, i);
                    double dot = t[0] * this.dx + t[1] * this.dz;
                    //交差するだけの線路には移らない
                    if (Math.abs(dot) < 0.5D) {
                        continue;
                    }
                    double score = Math.abs(dot) - dSq * 0.05D;
                    if (score > bestScore) {
                        bestScore = score;
                        best = m;
                        bestSplit = sp;
                        bestIndex = i;
                        bestSign = dot >= 0.0D ? 1 : -1;
                    }
                }
                if (best != null) {
                    this.set(best, bestSplit, bestIndex, bestSign);
                    return true;
                }
            }
            return false;
        }
    }

    /**
     * その場所(近く)の線路から、yawの向きへたどる
     */
    private static Walker startAt(WorldServer world, double posX, double posY, double posZ, float yaw) {
        double lookX = -MathHelper.sin(yaw * (float) Math.PI / 180.0F);
        double lookZ = MathHelper.cos(yaw * (float) Math.PI / 180.0F);
        for (int r = 0; r <= 4; ++r) {
            for (int ox = -r; ox <= r; ++ox) {
                for (int oz = -r; oz <= r; ++oz) {
                    if (Math.max(Math.abs(ox), Math.abs(oz)) != r) {
                        continue;
                    }
                    RailMap rm = railMapAt(world, posX + ox, posY + 1.5D, posZ + oz);
                    if (rm == null) {
                        continue;
                    }
                    int split = splitOf(rm);
                    int index = rm.getNearlestPoint(split, posX, posZ);
                    double h = rm.getRailHeight(split, index);
                    if (h > posY + 2.0D || h < posY - 6.0D) {
                        continue;
                    }
                    double[] t = tangentAt(rm, split, index);
                    Walker w = new Walker(world);
                    w.set(rm, split, index, t[0] * lookX + t[1] * lookZ >= 0.0D ? 1 : -1);
                    return w;
                }
            }
        }
        return null;
    }

    /**
     * 線路に沿った点を step ブロックごとに集める。zが zStop 以下になるか、線路が途切れるまで。
     *
     * @return 各点 {x, y, z, 進む向きのyaw}。線路が無ければnull
     */
    public static List<double[]> samplePath(WorldServer world, double px, double py, double pz, float yaw, double step, double zStop, int max) {
        Walker w = startAt(world, px, py, pz, yaw);
        if (w == null) {
            return null;
        }
        List<double[]> list = new ArrayList<>();
        list.add(new double[]{w.x, w.y, w.z, Math.atan2(w.dx, w.dz) * 180.0D / Math.PI});
        while (list.size() < max && w.z > zStop) {
            if (!w.advance(step)) {
                break;
            }
            list.add(new double[]{w.x, w.y, w.z, Math.atan2(w.dx, w.dz) * 180.0D / Math.PI});
        }
        return list;
    }

    static List<Car> record(List<EntityTrainBase> cars) {
        List<Car> record = new ArrayList<>();
        for (EntityTrainBase car : cars) {
            record.add(new Car(car.getUniqueID(), car.posX, car.posY, car.posZ));
        }
        return record;
    }

    /**
     * 調査用: その場所の周りにある線路を、x方向に並べて報告する
     */
    public static List<String> probe(WorldServer world, double px, double py, double pz, int radius) {
        List<String> out = new ArrayList<>();
        List<RailMap> seen = new ArrayList<>();
        for (int ox = -radius; ox <= radius; ++ox) {
            world.theChunkProviderServer.loadChunk(MathHelper.floor_double(px + ox) >> 4, MathHelper.floor_double(pz) >> 4);
            for (int oy = 6; oy >= -6; oy -= 3) {
                RailMap rm = railMapAt(world, px + ox, py + oy, pz);
                if (rm == null || seen.contains(rm)) {
                    continue;
                }
                boolean dup = false;
                for (RailMap o : seen) {
                    if (o == rm) {
                        dup = true;
                    }
                }
                if (dup) {
                    continue;
                }
                seen.add(rm);
                int split = splitOf(rm);
                int i = rm.getNearlestPoint(split, px + ox, pz);
                double[] p = rm.getRailPos(split, i);
                double[] t = tangentAt(rm, split, i);
                out.add(String.format("rail x=%.1f y=%.1f z=%.1f len=%.0f dir=(%.2f,%.2f) class=%s", p[1], rm.getRailHeight(split, i), p[0], rm.getLength(), t[0], t[1], rm.getClass().getSimpleName()));
            }
        }
        return out;
    }

    /**
     * 調査用: 線路をたどって、どこまで行けるかを報告する
     */
    public static List<String> walk(WorldServer world, double px, double py, double pz, float yaw, double maxDist, double report) {
        List<String> out = new ArrayList<>();
        Walker w = startAt(world, px, py, pz, yaw);
        if (w == null) {
            out.add("no rail there");
            return out;
        }
        out.add(String.format("start x=%.1f y=%.1f z=%.1f dir=(%.2f,%.2f)", w.x, w.y, w.z, w.dx, w.dz));
        double d = 0.0D;
        double next = report;
        while (d < maxDist) {
            if (!w.advance(8.0D)) {
                out.add(String.format("track ended at x=%.1f y=%.1f z=%.1f after %.0f blocks", w.x, w.y, w.z, d));
                return out;
            }
            d += 8.0D;
            if (d >= next) {
                next += report;
                out.add(String.format("%.0f: x=%.1f y=%.1f z=%.1f dir=(%.2f,%.2f) %s", d, w.x, w.y, w.z, w.dx, w.dz, w.rm.getClass().getSimpleName()));
            }
        }
        out.add(String.format("reached %.0f blocks at x=%.1f y=%.1f z=%.1f", d, w.x, w.y, w.z));
        return out;
    }

    static boolean occupied(WorldServer world, double x, double y, double z, double r) {
        world.theChunkProviderServer.loadChunk(MathHelper.floor_double(x) >> 4, MathHelper.floor_double(z) >> 4);
        List list = world.getEntitiesWithinAABB(Entity.class, AxisAlignedBB.getBoundingBox(x - r, y - 3.0D, z - r, x + r, y + 5.0D, z + r));
        for (Object o : list) {
            if (o instanceof EntityTrainBase || o instanceof EntityBogie) {
                return true;
            }
        }
        return false;
    }

    //--- 編成を置く ---------------------------------------------------------------------------------------------------

    /**
     * プレイヤーのいる線路に沿って編成を並べる。編成ごとに、チャンクを読み込ませておくダミープレイヤーを1人付ける。
     *
     * @return エラーの説明 (成功ならnull)
     */
    public static String spawn(final WorldServer world, double posX, double posY, double posZ, float yaw, int formations, final int cars, final String[] models, double gap) {
        if (spawning) {
            return "still placing trains";
        }
        double pitch = 0.0D;
        for (String model : models) {
            ModelSetVehicleBase<TrainConfig> modelSet = ModelPackManager.INSTANCE.getModelSet(TrainConfig.TYPE, model);
            if (modelSet == null || modelSet.isDummy()) {
                return "train model not found: " + model;
            }
            pitch = Math.max(pitch, modelSet.getConfig().trainDistance * 2.0D - 0.05D);
        }
        Walker w = startAt(world, posX, posY, posZ, yaw);
        if (w == null) {
            return "no rail there. stand on the track and look along it";
        }

        //各編成の各車両の {x, y, z, yaw} (たどった順 = 後ろの車両から)
        final List<double[][]> plans = new ArrayList<>();
        int skipped = 0;
        boolean ended = false;
        double walked = 0.0D;
        while (plans.size() < formations && walked < 100000.0D) {
            double[][] pos = new double[cars][];
            boolean free = true;
            for (int c = 0; c < cars; ++c) {
                if (c > 0 && !w.advance(pitch)) {
                    ended = true;
                    break;
                }
                pos[c] = new double[]{w.x, w.y, w.z, Math.atan2(w.dx, w.dz) * 180.0D / Math.PI};
                if (occupied(world, w.x, w.y, w.z, pitch * 0.5D + 1.5D)) {
                    free = false;
                }
            }
            if (ended) {
                break;
            }
            walked += pitch * cars + gap;
            if (free) {
                plans.add(pos);
            } else {
                ++skipped;
            }
            if (!w.advance(pitch + (free ? gap : 0.0D))) {
                ended = true;
                break;
            }
        }
        if (plans.isEmpty()) {
            return "no room on this track" + (skipped > 0 ? " (" + skipped + " places occupied)" : "");
        }

        spawning = true;
        final List<List<EntityTrainBase>> all = new ArrayList<>();
        int delay = 0;
        for (final double[][] pos : plans) {
            final List<EntityTrainBase> list = new ArrayList<>();
            all.add(list);
            for (int c = 0; c < cars; ++c) {
                final int car = c;
                //1号車が進行方向の先頭になるよう、たどった先の位置から置く
                final double[] p = pos[cars - 1 - c];
                LoadTestMod.schedule(++delay, new Runnable() {
                    @Override
                    public void run() {
                        if (car == 0) {
                            //この人の描画距離でチャンクが読み込まれたままになる。走行開始後は乗客になる
                            FakePlayers.addAt(world, p[0], p[1] + 1.5D, p[2]);
                        }
                        EntityTrainBase train = Trains.spawnCar(world, p[1], p[0], p[2], (float) p[3], models[car % models.length]);
                        if (train == null) {
                            LoadTestMod.broadcast("failed to place a car at " + (int) p[0] + "," + (int) p[1] + "," + (int) p[2]);
                        } else {
                            list.add(train);
                        }
                    }
                });
            }
        }

        final int skippedF = skipped;
        final boolean endedF = ended;
        LoadTestMod.schedule(delay + 20, new Runnable() {
            @Override
            public void run() {
                int placedCars = 0;
                int broken = 0;
                for (List<EntityTrainBase> list : all) {
                    if (list.size() != cars) {
                        ++broken;
                        for (EntityTrainBase car : list) {
                            car.setDead();
                        }
                        continue;
                    }
                    for (int c = 0; c + 1 < list.size(); ++c) {
                        EntityTrainBase a = list.get(c);
                        EntityTrainBase b = list.get(c + 1);
                        EntityBogie ba = Trains.nearerBogie(a, b);
                        EntityBogie bb = Trains.nearerBogie(b, a);
                        if (ba != null && bb != null) {
                            a.connectTrain(ba, bb);
                        }
                    }
                    FORMATIONS.add(record(list));
                    TRACK.add(-1);
                    placedCars += list.size();
                }
                spawning = false;
                save(world);
                LoadTestMod.broadcast("placed " + (all.size() - broken) + " formations (" + placedCars + " cars) on the existing track"
                        + (skippedF > 0 ? ", skipped " + skippedF + " occupied places" : "")
                        + (broken > 0 ? ", " + broken + " failed" : "")
                        + (endedF ? ". the track ended before all formations were placed" : ""));
            }
        });
        return null;
    }

    public static int plannedSeconds(int formations, int cars) {
        return (formations * cars + 20) / 20 + 1;
    }

    //--- 置いた編成を探す ---------------------------------------------------------------------------------------------

    private static Map<UUID, EntityTrainBase> loadedTrains(WorldServer world) {
        Map<UUID, EntityTrainBase> map = new HashMap<>();
        for (Object o : world.loadedEntityList) {
            if (o instanceof EntityTrainBase && !((Entity) o).isDead) {
                map.put(((Entity) o).getUniqueID(), (EntityTrainBase) o);
            }
        }
        return map;
    }

    /**
     * 置いた編成の車両。読み込まれていなければ、覚えている位置のチャンクを読み込んで探す。
     *
     * @return 全車両がそろっている編成 (先頭車から)。そろわない編成はnull
     */
    public static List<List<EntityTrainBase>> resolve(WorldServer world) {
        Map<UUID, EntityTrainBase> map = loadedTrains(world);
        boolean loaded = false;
        for (List<Car> f : FORMATIONS) {
            for (Car car : f) {
                if (!map.containsKey(car.id)) {
                    int cx = MathHelper.floor_double(car.x) >> 4;
                    int cz = MathHelper.floor_double(car.z) >> 4;
                    for (int i = -1; i <= 1; ++i) {
                        for (int j = -1; j <= 1; ++j) {
                            world.theChunkProviderServer.loadChunk(cx + i, cz + j);
                        }
                    }
                    loaded = true;
                }
            }
        }
        if (loaded) {
            map = loadedTrains(world);
        }
        List<List<EntityTrainBase>> result = new ArrayList<>();
        for (List<Car> f : FORMATIONS) {
            List<EntityTrainBase> list = new ArrayList<>();
            for (Car car : f) {
                EntityTrainBase train = map.get(car.id);
                if (train == null) {
                    list = null;
                    break;
                }
                list.add(train);
            }
            result.add(list);
        }
        return result;
    }

    /**
     * 車両の今の位置を覚える
     */
    public static void updatePositions(WorldServer world) {
        if (FORMATIONS.isEmpty()) {
            return;
        }
        Map<UUID, EntityTrainBase> map = loadedTrains(world);
        for (List<Car> f : FORMATIONS) {
            for (Car car : f) {
                EntityTrainBase train = map.get(car.id);
                if (train != null) {
                    car.x = train.posX;
                    car.y = train.posY;
                    car.z = train.posZ;
                }
            }
        }
    }

    public static void onTick(WorldServer world, int tick) {
        if (FORMATIONS.isEmpty() || spawning) {
            return;
        }
        if (tick % 200 == 0) {
            updatePositions(world);
        }
        if (tick % 1200 == 0) {
            save(world);
        }
    }

    /**
     * 置いた車両を消す
     *
     * @return {消した車両, 見つからなかった車両}
     */
    /**
     * 親の車両がいない台車・部品 (置いた車両を消したときの残骸) を数える。kill なら消す。<br>
     * 読み込まれて60tick以上たっても親が見つからないものだけが対象で、where が真の場所に限る。
     *
     * @return {台車, 部品}
     */
    static int[] sweepOrphans(WorldServer world, java.util.function.Predicate<Entity> where, boolean kill) {
        int bogies = 0;
        int parts = 0;
        for (Object o : new ArrayList<Object>(world.loadedEntityList)) {
            Entity e = (Entity) o;
            if (e.isDead || e.ticksExisted < 60) {
                continue;
            }
            if (e instanceof EntityBogie) {
                EntityTrainBase train = ((EntityBogie) e).getTrain();
                if ((train == null || train.isDead) && where.test(e)) {
                    ++bogies;
                    if (kill) {
                        e.setDead();
                    }
                }
            } else if (e instanceof jp.ngt.rtm.entity.train.parts.EntityVehiclePart) {
                jp.ngt.rtm.entity.vehicle.EntityVehicleBase vehicle = ((jp.ngt.rtm.entity.train.parts.EntityVehiclePart) e).getVehicle();
                if ((vehicle == null || vehicle.isDead) && where.test(e)) {
                    //単独で置かれた部品 (車両に付かないもの) は対象外
                    net.minecraft.nbt.NBTTagCompound tag = new net.minecraft.nbt.NBTTagCompound();
                    e.writeToNBT(tag);
                    if (tag.getBoolean("Independent")) {
                        continue;
                    }
                    ++parts;
                    if (kill) {
                        e.setDead();
                    }
                }
            }
        }
        return new int[]{bogies, parts};
    }

    public static int[] cleanup(final WorldServer world) {
        updatePositions(world);
        int removed = 0;
        int missing = 0;
        List<List<EntityTrainBase>> found = resolve(world);
        Map<UUID, EntityTrainBase> map = loadedTrains(world);
        final List<double[]> spots = new ArrayList<>();
        for (List<Car> f : FORMATIONS) {
            for (Car car : f) {
                EntityTrainBase train = map.get(car.id);
                if (train != null) {
                    spots.add(new double[]{train.posX, train.posZ});
                    train.setDead();
                    ++removed;
                } else {
                    ++missing;
                }
            }
        }
        if (!spots.isEmpty()) {
            //再起動の直後だと、台車や座席がまだ車両とつながっておらず、車両だけ消えて残ることがある。少し待ってから掃除する
            LoadTestMod.schedule(80, new Runnable() {
                @Override
                public void run() {
                    int[] n = sweepOrphans(world, new java.util.function.Predicate<Entity>() {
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
                    if (n[0] + n[1] > 0) {
                        LoadTestMod.LOG.info("[rtmlt] cleanup: removed " + n[0] + " leftover bogies and " + n[1] + " leftover parts");
                    }
                }
            });
        }
        FORMATIONS.clear();
        TRACK.clear();
        File file = new File(world.getSaveHandler().getWorldDirectory(), FILE);
        if (file.isFile()) {
            file.delete();
        }
        return new int[]{removed, missing};
    }

    //--- 保存 ---------------------------------------------------------------------------------------------------------

    public static void save(WorldServer world) {
        updatePositions(world);
        Properties p = new Properties();
        p.setProperty("count", String.valueOf(FORMATIONS.size()));
        p.setProperty("hakataModels", String.join(",", HakataLine.models));
        p.setProperty("hakataCars", String.valueOf(HakataLine.cars));
        for (int i = 0; i < FORMATIONS.size(); ++i) {
            StringBuilder sb = new StringBuilder();
            for (Car car : FORMATIONS.get(i)) {
                if (sb.length() > 0) {
                    sb.append(',');
                }
                sb.append(car.id).append(':').append(car.x).append(':').append(car.y).append(':').append(car.z);
            }
            p.setProperty("f" + i, sb.toString());
            p.setProperty("t" + i, Integer.toString(i < TRACK.size() ? TRACK.get(i).intValue() : -1));
        }
        File file = new File(world.getSaveHandler().getWorldDirectory(), FILE);
        try (OutputStream out = new FileOutputStream(file)) {
            p.store(out, "rtmloadtest: trains placed on the existing track");
        } catch (IOException e) {
            LoadTestMod.LOG.error("[rtmlt] failed to save " + file, e);
        }
    }

    public static void load(File worldDir) {
        FORMATIONS.clear();
        TRACK.clear();
        spawning = false;
        File file = new File(worldDir, FILE);
        if (!file.isFile()) {
            return;
        }
        Properties p = new Properties();
        try (InputStream in = new FileInputStream(file)) {
            p.load(in);
            int count = Integer.parseInt(p.getProperty("count", "0"));
            for (int i = 0; i < count; ++i) {
                List<Car> list = new ArrayList<>();
                for (String s : p.getProperty("f" + i, "").split(",")) {
                    String[] a = s.split(":");
                    if (a.length == 4) {
                        list.add(new Car(UUID.fromString(a[0]), Double.parseDouble(a[1]), Double.parseDouble(a[2]), Double.parseDouble(a[3])));
                    }
                }
                if (!list.isEmpty()) {
                    FORMATIONS.add(list);
                    TRACK.add(Integer.parseInt(p.getProperty("t" + i, "-1")));
                }
            }
            if (p.getProperty("hakataModels") != null) {
                HakataLine.models = p.getProperty("hakataModels").split(",");
                HakataLine.cars = Integer.parseInt(p.getProperty("hakataCars", "6"));
            }
        } catch (IOException | RuntimeException e) {
            LoadTestMod.LOG.error("[rtmlt] failed to read " + file, e);
            FORMATIONS.clear();
            TRACK.clear();
        }
    }
}
