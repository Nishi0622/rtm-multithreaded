package rtmloadtest;

import jp.ngt.rtm.entity.train.EntityBogie;
import jp.ngt.rtm.entity.train.EntityTrainBase;
import jp.ngt.rtm.modelpack.ModelPackManager;
import jp.ngt.rtm.modelpack.cfg.TrainConfig;
import jp.ngt.rtm.modelpack.modelset.ModelSetVehicleBase;
import net.minecraft.world.WorldServer;

import java.util.ArrayList;
import java.util.List;

/**
 * 伯方ワールド専用: 南北線の新開地〜四州千代田を、上下線を使って循環させる。<br>
 * 西側の線を北行き、東側の線を南行きにする(左側通行)。終点を過ぎた編成は、反対側の線の始発位置に置き直す。
 * 分岐器の向きには頼らない。
 */
public final class HakataLine {
    /**
     * 新開地 / 四州千代田 の駅中心 (z)
     */
    static final double Z_NORTH = 1223.0D;
    static final double Z_SOUTH = 15912.0D;
    /**
     * 四州千代田での本線の位置 {x, y, z}: 0=西側(北行き), 1=東側(南行き)
     */
    private static final double[][] START = {{-1018.5D, 31.0D, 15912.5D}, {-1014.5D, 31.0D, 15912.5D}};
    /**
     * 終点をこれだけ過ぎたら置き直す
     */
    private static final double OVERRUN = 30.0D;

    /**
     * 線路に沿った1ブロックごとの点 (千代田から北へ): [線][i] = {x, y, z, 北行きのyaw}
     */
    private static double[][][] path;
    static String[] models = {"HC13000-1", "HC13000-2", "HC13000-3", "HC13000-4", "HC13000-5", "HC13000-6"};
    static int cars = 6;

    private HakataLine() {
    }

    private static String ensurePath(WorldServer world) {
        if (path != null) {
            return null;
        }
        double[][][] result = new double[2][][];
        for (int t = 0; t < 2; ++t) {
            List<double[]> list = LineMode.samplePath(world, START[t][0], START[t][1], START[t][2], 180.0F, 1.0D, Z_NORTH, 20000);
            if (list == null || list.isEmpty()) {
                return "no rail at Chiyoda (track " + t + ")";
            }
            double[] last = list.get(list.size() - 1);
            if (last[2] > Z_NORTH + 5.0D) {
                return "track " + t + " ended at " + (int) last[0] + "," + (int) last[1] + "," + (int) last[2] + " before Shinkaichi";
            }
            result[t] = list.toArray(new double[0][]);
        }
        path = result;
        return null;
    }

    /**
     * 線路に沿った1ブロックごとの点 (千代田から北へ)。線路が見つからなければnull
     */
    static double[][] trackPath(WorldServer world, int t) {
        return ensurePath(world) == null ? path[t] : null;
    }

    private static double pitchOf(String[] models) {
        double pitch = 0.0D;
        for (String model : models) {
            ModelSetVehicleBase<TrainConfig> modelSet = ModelPackManager.INSTANCE.getModelSet(TrainConfig.TYPE, model);
            if (modelSet == null || modelSet.isDummy()) {
                return -1.0D;
            }
            pitch = Math.max(pitch, modelSet.getConfig().trainDistance * 2.0D - 0.05D);
        }
        return pitch;
    }

    /**
     * 線 t の、後尾が点 s0 にある編成の各車両 {x, y, z, yaw} (1号車=進行方向の先頭から)
     */
    private static double[][] carsAt(int t, double s0, double pitch) {
        double[][] p = path[t];
        double[][] pos = new double[cars][];
        for (int c = 0; c < cars; ++c) {
            //北行きは点の大きい側が先頭, 南行きは小さい側が先頭
            double s = t == 0 ? s0 + (cars - 1 - c) * pitch : s0 - (cars - 1 - c) * pitch;
            int i = Math.max(0, Math.min(p.length - 1, (int) Math.round(s)));
            double yaw = t == 0 ? p[i][3] : p[i][3] + 180.0D;
            if (c == cars - 1 && cars > 1) {
                //最後尾の車両 (HC13000-6 など、運転台が前向きに作られた先頭車) は後ろ向きに置く
                yaw += 180.0D;
            }
            //-180〜180 に直してから渡す (EntityBogie.fixBogieYaw は範囲の外の角度だと向きを取り違える)
            yaw = net.minecraft.util.MathHelper.wrapAngleTo180_double(yaw);
            pos[c] = new double[]{p[i][0], p[i][1], p[i][2], yaw};
        }
        return pos;
    }

    /**
     * 始発位置: 北行きは千代田, 南行きは新開地
     */
    private static double[][] slot(int t, double pitch) {
        return t == 0 ? carsAt(0, 5.0D, pitch) : carsAt(1, path[1].length - 6.0D, pitch);
    }

    private static boolean free(WorldServer world, double[][] pos, double pitch) {
        double r = pitch * 0.5D + 1.5D;
        for (double[] p : pos) {
            world.theChunkProviderServer.loadChunk(net.minecraft.util.MathHelper.floor_double(p[0]) >> 4, net.minecraft.util.MathHelper.floor_double(p[2]) >> 4);
            double rad = Math.toRadians(p[3]);
            double dx = Math.sin(rad);
            double dz = Math.cos(rad);
            List list = world.getEntitiesWithinAABB(net.minecraft.entity.Entity.class,
                    net.minecraft.util.AxisAlignedBB.getBoundingBox(p[0] - r, p[1] - 3.0D, p[2] - r, p[0] + r, p[1] + 5.0D, p[2] + r));
            for (Object o : list) {
                if (o instanceof EntityTrainBase || o instanceof EntityBogie) {
                    //隣の線の列車は数えない (千代田は上下線が4ブロックしか離れておらず、終点で待つ自分自身が引っかかる)
                    net.minecraft.entity.Entity e = (net.minecraft.entity.Entity) o;
                    double lateral = Math.abs((e.posX - p[0]) * dz - (e.posZ - p[2]) * dx);
                    if (lateral < 2.0D) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /**
     * 上下線に編成を等間隔で並べる
     *
     * @return エラーの説明 (成功ならnull)
     */
    public static String spawn(final WorldServer world, int formations, int carCount, String[] modelNames) {
        if (LineMode.spawning) {
            return "still placing trains";
        }
        final double pitch = pitchOf(modelNames);
        if (pitch < 0.0D) {
            return "train model not found: " + String.join(",", modelNames);
        }
        String error = ensurePath(world);
        if (error != null) {
            return error;
        }
        models = modelNames;
        cars = carCount;

        final List<double[][]> plans = new ArrayList<>();
        final List<Integer> tracks = new ArrayList<>();
        int skipped = 0;
        for (int t = 0; t < 2; ++t) {
            int n = t == 0 ? (formations + 1) / 2 : formations / 2;
            double len = path[t].length - 1;
            double span = (cars - 1) * pitch;
            for (int k = 0; k < n; ++k) {
                double center = (k + 0.5D) * len / n;
                boolean placed = false;
                //元からいる列車と重なるなら、少しずつずらす
                for (int shift = 0; shift < 12 && !placed; ++shift) {
                    double c = center + (shift % 2 == 0 ? 1 : -1) * ((shift + 1) / 2) * (span + pitch);
                    double s0 = t == 0 ? c - span * 0.5D : c + span * 0.5D;
                    if (s0 < span + 2.0D || s0 > len - span - 2.0D) {
                        continue;
                    }
                    double[][] pos = carsAt(t, s0, pitch);
                    if (free(world, pos, pitch)) {
                        plans.add(pos);
                        tracks.add(t);
                        placed = true;
                    }
                }
                if (!placed) {
                    ++skipped;
                }
            }
        }
        if (plans.isEmpty()) {
            return "no room on the line";
        }

        LineMode.spawning = true;
        final List<List<EntityTrainBase>> all = new ArrayList<>();
        int delay = 0;
        for (final double[][] pos : plans) {
            final List<EntityTrainBase> list = new ArrayList<>();
            all.add(list);
            delay = scheduleCars(world, pos, list, delay, true);
        }
        final int skippedF = skipped;
        LoadTestMod.schedule(delay + 20, new Runnable() {
            @Override
            public void run() {
                int placedCars = 0;
                int broken = 0;
                for (int i = 0; i < all.size(); ++i) {
                    List<EntityTrainBase> list = all.get(i);
                    if (!connect(list)) {
                        ++broken;
                        continue;
                    }
                    LineMode.FORMATIONS.add(LineMode.record(list));
                    LineMode.TRACK.add(tracks.get(i));
                    placedCars += list.size();
                }
                LineMode.spawning = false;
                LineMode.save(world);
                LoadTestMod.broadcast("hakata: placed " + (all.size() - broken) + " formations (" + placedCars + " cars) between Shinkaichi and Chiyoda"
                        + (skippedF > 0 ? ", " + skippedF + " had no room" : "") + (broken > 0 ? ", " + broken + " failed" : "")
                        + ". west track runs north, east track runs south");
            }
        });
        return null;
    }

    /**
     * 1tickに1両ずつ置く予約をする
     *
     * @return 最後の車両を置くまでのtick数
     */
    private static int scheduleCars(final WorldServer world, double[][] pos, final List<EntityTrainBase> list, int delay, final boolean anchor) {
        for (int c = 0; c < pos.length; ++c) {
            final int car = c;
            final double[] p = pos[c];
            LoadTestMod.schedule(++delay, new Runnable() {
                @Override
                public void run() {
                    if (anchor && car == 0) {
                        FakePlayers.addAt(world, p[0], p[1] + 1.5D, p[2]);
                    }
                    EntityTrainBase train = Trains.spawnCar(world, p[1], p[0], p[2], (float) p[3], models[car % models.length]);
                    if (train == null) {
                        LoadTestMod.LOG.warn("[rtmlt] failed to place a car at " + (int) p[0] + "," + (int) p[1] + "," + (int) p[2]);
                    } else {
                        list.add(train);
                    }
                }
            });
        }
        return delay;
    }

    /**
     * @return 全車両がそろっていて連結できたらtrue (そろっていなければ置いた車両を消す)
     */
    private static boolean connect(List<EntityTrainBase> list) {
        if (list.size() != cars) {
            for (EntityTrainBase car : list) {
                car.setDead();
            }
            return false;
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
        return true;
    }

    /**
     * 走行中の編成ごとに毎回呼ぶ。
     *
     * @return この編成の通常の制御(速度の維持・折り返し)を飛ばすならtrue
     */
    static boolean onTick(final Trains.Running r, final int tick) {
        if (r == traceR) {
            trace.append(" s").append(r.head.getNotch());
        }
        boolean res = onTick0(r, tick);
        if (r == traceR) {
            trace.append(" a").append(r.head.getNotch()).append(r.dwelling ? "D" : "");
        }
        return res;
    }

    /** notchtrace: 1 編成のノッチを tick の始め (s=試験側の前, a=後) と終わり (e) で記録する */
    static Trains.Running traceR;
    static int traceLeft;
    static final StringBuilder trace = new StringBuilder();

    static String startTrace(int ticks) {
        traceR = null;
        for (Trains.Running r : Trains.RUNNING) {
            if (r.track >= 0 && !r.head.isDead && !r.dwelling && r.head.getSpeed() > 0.5F) {
                traceR = r;
                break;
            }
        }
        if (traceR == null) {
            return "notchtrace: no moving formation";
        }
        trace.setLength(0);
        traceLeft = ticks;
        return "notchtrace: tracing " + traceR.head.getEntityId() + " control=" + traceR.head.isControlCar() + " speed=" + traceR.head.getSpeed() * 72.0F + " for " + ticks + " ticks";
    }

    /** tick の終わりに呼ぶ。終わったら結果を返す */
    static String onTickEnd() {
        if (traceR == null) {
            return null;
        }
        trace.append(" e").append(traceR.head.getNotch()).append(" |");
        if (--traceLeft > 0) {
            return null;
        }
        String out = "notchtrace " + traceR.head.getEntityId() + " speed=" + traceR.head.getSpeed() * 72.0F + ":" + trace;
        traceR = null;
        return out;
    }

    private static boolean onTick0(final Trains.Running r, final int tick) {
        neutralizeAts(r.head);
        //RTM 本体の ATS も止める (赤信号を過ぎると数え始め、確認しないと 5 秒後に非常ブレーキ (ノッチ -8) を入れる)
        for (EntityTrainBase car : r.cars) {
            car.atsCount = 0;
        }
        if (r.transferring) {
            return true;
        }
        final EntityTrainBase head = r.head;
        boolean out = r.track == 0 ? head.posZ < Z_NORTH - OVERRUN : head.posZ > Z_SOUTH + OVERRUN;
        if (!out) {
            return dwellTicks > 0 && stationControl(r, tick);
        }
        //終点を過ぎた。反対側の線の始発位置が空くまで止めておく
        head.setSpeed(0.0F);
        if (tick % 20 != 0) {
            return true;
        }
        final WorldServer world = (WorldServer) head.worldObj;
        if (ensurePath(world) != null) {
            return true;
        }
        final double pitch = pitchOf(models);
        final int to = 1 - r.track;
        final double[][] pos = slot(to, pitch);
        if (pitch < 0.0D || !free(world, pos, pitch)) {
            return true;
        }

        r.transferring = true;
        //乗っていたダミーを先に移して、置き直す場所のチャンクを読み込ませる
        final List<FakePlayers.Fake> riders = new ArrayList<>();
        for (FakePlayers.Fake fake : FakePlayers.PLAYERS) {
            if (fake.follow != null && r.cars.contains(fake.follow)) {
                riders.add(fake);
                if (fake.player.ridingEntity != null) {
                    fake.player.mountEntity(null);
                }
                fake.follow = null;
                fake.player.setPosition(pos[0][0], pos[0][1] + 1.5D, pos[0][2]);
                net.minecraft.server.MinecraftServer.getServer().getConfigurationManager().updatePlayerPertinentChunks(fake.player);
            }
        }
        for (EntityTrainBase car : r.cars) {
            car.setDead();
        }
        final List<EntityTrainBase> list = new ArrayList<>();
        int delay = scheduleCars(world, pos, list, 1, false);
        LoadTestMod.schedule(delay + 10, new Runnable() {
            @Override
            public void run() {
                int index = Trains.RUNNING.indexOf(r);
                if (index < 0) {
                    //止められた後
                    for (EntityTrainBase car : list) {
                        car.setDead();
                    }
                    return;
                }
                if (!connect(list)) {
                    Trains.RUNNING.remove(index);
                    LoadTestMod.LOG.warn("[rtmlt] hakata: failed to turn a formation back at " + (to == 0 ? "Chiyoda" : "Shinkaichi"));
                    return;
                }
                Trains.Running next = Trains.startOne(list, Trains.targetSpeed, LoadTestMod.tick);
                if (next == null) {
                    Trains.RUNNING.remove(index);
                    return;
                }
                next.track = to;
                next.index = r.index;
                Trains.RUNNING.set(index, next);
                if (r.index >= 0 && r.index < LineMode.FORMATIONS.size()) {
                    LineMode.FORMATIONS.set(r.index, LineMode.record(list));
                    LineMode.TRACK.set(r.index, to);
                }
                for (int i = 0; i < riders.size(); ++i) {
                    FakePlayers.Fake fake = riders.get(i);
                    fake.follow = list.get(Math.min(list.size() - 1, i % list.size()));
                    fake.nextSeatTry = LoadTestMod.tick;
                }
                ++turnbacks;
            }
        });
        return true;
    }

    static int turnbacks;

    //---- 各駅停車 ----
    /**
     * 各駅で停まる時間 (tick)。0なら停まらない (/rtmlt stops)
     */
    static int dwellTicks;
    static int stationStops;
    /**
     * 加速・減速 (ブロック/tick^2): 2.5 km/h/s と 3.0 km/h/s
     */
    private static final float ACCEL = 2.5F / 72.0F / 20.0F;
    private static final float DECEL = 3.0F / 72.0F / 20.0F;
    private static final int NO_STOP = Integer.MAX_VALUE;
    /**
     * 駅の中心: [線][n] = 線路に沿った点の番号 (小さい順)
     */
    private static int[][] stations;
    private static final List<String> stationNames = new ArrayList<>();

    /**
     * WebCTCの駅の一覧 (world/data/webctc_waypointcache.dat) から、上下線のそば (30ブロック以内) にある駅を拾う
     */
    static String loadStations(WorldServer world) {
        String err = ensurePath(world);
        if (err != null) {
            return err;
        }
        java.io.File file = new java.io.File(new java.io.File(world.getSaveHandler().getWorldDirectory(), "data"), "webctc_waypointcache.dat");
        if (!file.isFile()) {
            return "no " + file.getName();
        }
        try (java.io.FileInputStream in = new java.io.FileInputStream(file)) {
            net.minecraft.nbt.NBTTagCompound root = net.minecraft.nbt.CompressedStreamTools.readCompressed(in);
            net.minecraft.nbt.NBTTagList list = root.getCompoundTag("data").getTagList("WayPointCache", 10);
            int[][] result = new int[2][];
            stationNames.clear();
            int count = list.tagCount();
            String[] names = new String[count];
            int[][] index = new int[2][count];
            double[][] dist = new double[2][count];
            for (int i = 0; i < count; ++i) {
                com.google.gson.JsonObject json = new com.google.gson.JsonParser().parse(list.getCompoundTagAt(i).getString("json")).getAsJsonObject();
                com.google.gson.JsonObject pos = json.getAsJsonObject("pos");
                names[i] = json.get("identifyName").getAsString();
                double x = pos.get("x").getAsDouble();
                double z = pos.get("z").getAsDouble();
                for (int t = 0; t < 2; ++t) {
                    double[][] p = path[t];
                    int best = -1;
                    double bestD = Double.MAX_VALUE;
                    for (int k = 0; k < p.length; ++k) {
                        double dx = p[k][0] - x;
                        double dz = p[k][2] - z;
                        double d = dx * dx + dz * dz;
                        if (d < bestD) {
                            bestD = d;
                            best = k;
                        }
                    }
                    index[t][i] = best;
                    dist[t][i] = Math.sqrt(bestD);
                }
            }
            for (int t = 0; t < 2; ++t) {
                java.util.TreeMap<Integer, String> found = new java.util.TreeMap<>();
                for (int i = 0; i < count; ++i) {
                    //どちらかの線から30ブロック以内なら駅。もう片方の線は少し離れていても (100ブロックまで) 同じ駅として停める
                    boolean near = Math.min(dist[0][i], dist[1][i]) <= 30.0D;
                    if (near && dist[t][i] <= 100.0D) {
                        found.put(index[t][i], names[i]);
                    }
                }
                result[t] = new int[found.size()];
                int n = 0;
                StringBuilder sb = new StringBuilder();
                for (java.util.Map.Entry<Integer, String> e : found.entrySet()) {
                    result[t][n++] = e.getKey();
                    sb.append(sb.length() == 0 ? "" : " ").append(e.getValue());
                }
                stationNames.add(sb.toString());
            }
            stations = result;
            return null;
        } catch (Exception e) {
            LoadTestMod.LOG.error("[rtmlt] stops: cannot read the stations", e);
            return "cannot read the stations: " + e;
        }
    }

    static String stationsInfo() {
        return stations == null ? "not loaded" : "north-bound " + stations[0].length + " stations [" + stationNames.get(0) + "], south-bound " + stations[1].length + " stations [" + stationNames.get(1) + "]";
    }

    private static int locate(double[][] p, double x, double z, int prev) {
        int from = 0, to = p.length - 1;
        if (prev >= 0) {
            from = Math.max(0, prev - 8);
            to = Math.min(p.length - 1, prev + 8);
        }
        int best = from;
        double bestD = Double.MAX_VALUE;
        for (int k = from; k <= to; ++k) {
            double dx = p[k][0] - x;
            double dz = p[k][2] - z;
            double d = dx * dx + dz * dz;
            if (d < bestD) {
                bestD = d;
                best = k;
            }
        }
        if (prev >= 0 && bestD > 36.0D) {
            return locate(p, x, z, -1);
        }
        return best;
    }

    /**
     * 各駅停車の速度制御。次の駅の停止位置 (編成の真ん中が駅の中心に来る位置) へ向けて減速し、停まって、時間が来たら加速する。
     *
     * @return 速度をここで決めたらtrue
     */
    private static boolean stationControl(Trains.Running r, int tick) {
        if (stations == null || path == null) {
            return false;
        }
        EntityTrainBase head = r.head;
        double[][] p = path[r.track];
        int dir = r.track == 0 ? 1 : -1;
        if (r.dwelling) {
            setNotch(head, NOTCH_BRAKE);//停車中はブレーキをかけたまま (発車でゆるめる)
            if (tick < r.dwellUntil) {
                return true;
            }
            r.dwelling = false;
            r.braking = false;
            r.powering = true;
            r.stopAt = Integer.MIN_VALUE;
        }
        r.pathIdx = locate(p, head.posX, head.posZ, r.pathIdx);
        if (r.stopAt == Integer.MIN_VALUE) {
            //次の駅。30ブロック以内のものは通り過ぎたことにする
            double pitch = pitchOf(models);
            int half = (int) Math.round((r.cars.size() - 1) * Math.max(0.0D, pitch) / 2.0D);
            r.stopAt = NO_STOP;
            int[] st = stations[r.track];
            for (int n = 0; n < st.length; ++n) {
                int c = st[dir > 0 ? n : st.length - 1 - n];
                int stop = Math.max(0, Math.min(p.length - 1, c + dir * half));
                if ((stop - r.pathIdx) * dir > 30) {
                    r.stopAt = stop;
                    break;
                }
            }
        }
        if (!head.isControlCar()) {
            head.setTrainStateData(jp.ngt.rtm.entity.train.util.TrainState.TrainStateType.State_Direction.id, jp.ngt.rtm.entity.train.util.TrainState.Direction_Front.data);
        }
        //ATSAssist には運転させない (onTick で外している。試験列車は制限や信号を守らないので、保安装置が非常ブレーキを入れ続け、ブレーキ音が鳴り続けていた)
        //速さは直接決めず、ノッチ (力行・惰行・ブレーキ) だけを入れて RTM の加速・減速で走らせる
        float sp = Math.abs(head.getSpeed());
        //前の列車: 最後尾から HEADWAY 手前を止まる目標にする (駅の停止位置より手前なら、こちらで停める)
        double gap = gapToLeader(r, dir);
        double dStation = r.stopAt == NO_STOP ? Double.MAX_VALUE : (r.stopAt - r.pathIdx) * dir;
        double dLeader = gap - HEADWAY;
        if (r.waiting) {
            //前が詰まって停まっている。前が HEADWAY + RESTART 以上空いたら発車
            if (dLeader < RESTART || sp > 0.0F && dLeader < 1.0D) {
                setNotch(head, NOTCH_BRAKE);
                return true;
            }
            r.waiting = false;
            r.braking = false;
            r.tascActive = false;
            r.powering = true;
            ++leaderRestarts;
        }
        if (dLeader < dStation) {
            if (dLeader < 1.0D && sp <= 0.0F) {
                r.waiting = true;
                r.braking = false;
                r.tascActive = false;
                ++leaderStops;
                setNotch(head, NOTCH_BRAKE);
                return true;
            }
            if (dLeader < 1.0D) {
                //目標を過ぎても動いている (前が急に止まったなど)。強めのブレーキで止める
                r.braking = true;
                setNotch(head, dLeader < -HEADWAY * 0.5D ? -8 : -7);
                return true;
            }
            int tasc = tascNotch(r, sp * 72.0F, dLeader);
            if (r.braking) {
                setNotch(head, tasc);
                return true;
            }
            //ブレーキの要らない間は、この距離で 0.8 km/h/s で止まれる速さまでで走る
            float cap = (float) (Math.sqrt(0.8D * dLeader * 7.2D * 3.6D) / 72.0D);
            cruise(r, head, sp, Math.min(Trains.targetSpeed, cap));
            return true;
        }
        if (r.stopAt != NO_STOP) {
            //停車は ATSAssist の TASC (TASCController) と同じ計算でノッチを決める。停止位置までの距離は地上子ではなく、こちらで決めた駅の停止位置から出す
            double d = Math.max(-1.0D, (r.stopAt - r.pathIdx) * dir);
            float kmh = sp * 72.0F;
            if (d < 1.0D && sp <= 0.0F) {
                //停止位置で停まった (TASC はここで切れる)
                setNotch(head, NOTCH_BRAKE);
                double err = (r.stopAt - r.pathIdx) * dir;
                if (err < -STOP_TOLERANCE) {
                    ++overruns;
                }
                stopError += Math.abs(err);
                r.dwelling = true;
                r.braking = false;
                r.tascActive = false;
                r.powering = false;
                r.dwellUntil = tick + dwellTicks;
                ++stationStops;
                return true;
            }
            int tasc = tascNotch(r, kmh, d);
            if (r.braking || d < 1.0D) {
                r.tascActive = true;
                setNotch(head, tasc);
                return true;
            }
            if (r.tascActive) {
                //TASC がブレーキを緩めた後は力行せずに惰行で停止位置へ寄せる。手前で停まってしまったら弱い力行で進める
                setNotch(head, sp <= 0.0F ? 1 : 0);
                return true;
            }
        }
        cruise(r, head, sp, Trains.targetSpeed);
        return true;
    }

    /** 前の列車の最後尾までの距離 (ブロック)。前にいなければ十分大きな値 */
    private static double gapToLeader(Trains.Running r, int dir) {
        double best = Double.MAX_VALUE;
        double length = trainLength();
        for (Trains.Running o : Trains.RUNNING) {
            if (o == r || o.track != r.track || o.transferring || o.pathIdx < 0 || o.head.isDead) {
                continue;
            }
            double tail = o.pathIdx - dir * length;
            double g = (tail - r.pathIdx) * dir;
            //頭が自分より前にいるものだけ (自分の後ろの列車は見ない)
            if ((o.pathIdx - r.pathIdx) * dir > 0 && g < best) {
                best = g;
            }
        }
        return best;
    }

    /** 先頭車の中心から最後尾の端まで (ブロック) */
    private static double trainLength() {
        double pitch = pitchOf(models);
        return (cars - 1) * Math.max(0.0D, pitch) + Math.max(0.0D, pitch) * 0.5D;
    }

    /** 前の列車の最後尾から、これだけ手前で停める (ブロック) */
    static double HEADWAY = 100.0D;
    /** 停めた後、さらにこれだけ空いたら発車 (ブロック) */
    private static final double RESTART = 40.0D;
    static int leaderStops, leaderRestarts;

    /** 巡航: 目標より 3 km/h 下がったら力行、目標に着いたら惰行、2 km/h 超えたら弱いブレーキ */
    private static void cruise(Trains.Running r, EntityTrainBase head, float sp, float target) {
        if (r.powering ? sp >= target : sp >= target - 3.0F / 72.0F) {
            r.powering = false;
        } else {
            r.powering = true;
        }
        int notch = r.powering ? powerNotch(head, sp, target) : sp > target + 2.0F / 72.0F ? -1 : 0;
        setNotch(head, notch);
    }

    /**
     * ATSAssist の TASCController.getNeedNotch と同じ: 要る減速 (km/h/s) = 速さ^2 / (停止位置までの距離 * 7.2) / 3.6 から段を決める。
     * 1.0 を超えたらブレーキを始め (-6, 1.2 超 -7, 1.4 超 -8)、かけている間は 0.8 超 -5・0.6 超 -4、0.6 以下で緩める。停止位置 (1 未満) では停まっていれば -7
     */
    private static int tascNotch(Trains.Running r, float kmh, double stopDistance) {
        double req = Math.pow(kmh, 2.0D) / (stopDistance * 7.2D) / 3.6D;
        if (stopDistance < 1.0D) {
            r.braking = true;
            return req <= 0.0D ? -7 : 5;
        }
        if (req > 4.0D) {
            r.braking = true;
            return -8;
        }
        if (req > 1.4D) {
            r.braking = true;
            return -8;
        }
        if (req > 1.2D) {
            r.braking = true;
            return -7;
        }
        if (req > 1.0D) {
            r.braking = true;
            return -6;
        }
        if (req > 0.8D && r.braking) {
            return -5;
        }
        if (req > 0.6D && r.braking) {
            return -4;
        }
        if (req >= 0.0D && r.braking) {
            r.braking = false;
            return 1;
        }
        return r.braking ? -6 : 0;
    }

    /** 停止位置からこれ以内に停まれば停車とみなす (ブロック) */
    private static final double STOP_TOLERANCE = 1.5D;
    /** 停車回数のうち行き過ぎた回数と、停止位置とのずれの合計 (status 用) */
    static int overruns;
    static double stopError;

    /** 目標の速さを出せる一番弱い力行の段 (届かなければ一番強い段) */
    private static int powerNotch(EntityTrainBase head, float sp, float target) {
        float[] max = head.getModelSet().getConfig().maxSpeed;
        for (int n = 1; n <= max.length; ++n) {
            if (max[n - 1] > target && max[n - 1] > sp) {
                return n;
            }
        }
        return max.length;
    }

    private static final int NOTCH_POWER = 4;
    private static final int NOTCH_BRAKE = -4;

    private static void setNotch(EntityTrainBase head, int notch) {
        if (head.getNotch() != notch) {
            head.setNotch(notch);
        }
    }

    /** 走っている編成の速度制限 (km/h) の内訳と、ノッチの内訳 */
    static String limitsInfo() {
        java.util.TreeMap<Integer, Integer> notch = new java.util.TreeMap<>();
        java.util.TreeMap<String, Integer> types = new java.util.TreeMap<>();
        for (Trains.Running r : Trains.RUNNING) {
            if (r.track < 0 || r.head.isDead) continue;
            notch.merge(r.head.getNotch(), 1, Integer::sum);
            String t = "none";
            try {
                Object tp = fTp == null ? null : fTp.get(controller(r.head));
                if (tp != null) t = tp.getClass().getSimpleName();
            } catch (Throwable ignored) {
            }
            types.merge(t, 1, Integer::sum);
        }
        //編成ごとの状態 (止まっているものは場所も)
        java.util.TreeMap<String, Integer> states = new java.util.TreeMap<>();
        StringBuilder stopped = new StringBuilder();
        int shown = 0;
        for (Trains.Running r : Trains.RUNNING) {
            if (r.track < 0 || r.head.isDead) continue;
            boolean out = r.track == 0 ? r.head.posZ < Z_NORTH - OVERRUN : r.head.posZ > Z_SOUTH + OVERRUN;
            String st = r.transferring ? "transferring" : out ? "terminal" : r.dwelling ? "dwelling" : r.waiting ? "waitingLeader" : r.braking ? "tascBraking" : r.tascActive ? "tascCoasting" : r.powering ? "powering" : "cruising";
            boolean still = Math.abs(r.head.getSpeed()) < 0.002F;
            st += still ? "/stopped" : "/moving";
            states.merge(st, 1, Integer::sum);
            if (still && !r.dwelling && shown < 6) {
                ++shown;
                double d = r.stopAt == NO_STOP || r.stopAt == Integer.MIN_VALUE || path == null ? Double.NaN : (r.stopAt - r.pathIdx) * (r.track == 0 ? 1 : -1);
                stopped.append(" [").append(st).append(" ").append((int) r.head.posX).append(",").append((int) r.head.posY).append(",").append((int) r.head.posZ)
                        .append(" track").append(r.track).append(" notch").append(r.head.getNotch()).append(" toStop=").append(Double.isNaN(d) ? "-" : String.valueOf((int) d)).append("]");
            }
        }
        return "notches " + notch + ", protection " + types + ", neutralized " + neutralized + (noAtsAssist ? " (ATSAssist not found)" : "")
                + ", states " + states + (stopped.length() > 0 ? ", stopped:" + stopped : "");
    }

    private static java.lang.reflect.Method getController;
    private static java.lang.reflect.Field fOrders, fLimits, fTp, fEb, fAto, fAccel, fBrake, fCtrl, fTasc;
    private static java.lang.reflect.Method tascDisable;
    private static Class<?> plainTp;
    private static boolean noAtsAssist;
    /** ATSAssist を黙らせた回数 (limits 用) */
    static long neutralized;

    private static java.lang.reflect.Field field(Class<?> k, String name) throws NoSuchFieldException {
        java.lang.reflect.Field f = k.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    private static Object controller(EntityTrainBase head) throws Exception {
        if (getController == null) {
            Class<?> m = Class.forName("jp.kaiz.atsassistmod.controller.TrainControllerManager");
            java.lang.reflect.Method g = m.getMethod("getTrainController", EntityTrainBase.class);
            Class<?> tc = g.getReturnType();
            fOrders = field(tc, "speedOrderList");
            fLimits = field(tc, "speedLimit");
            fTp = field(tc, "tp");
            fEb = field(tc, "emergencyBrake");
            fAto = field(tc, "ATO");
            fAccel = field(tc, "acceleratorControlling");
            fBrake = field(tc, "brakingControlling");
            fCtrl = field(tc, "controllerControl");
            fTasc = field(tc, "tascController");
            tascDisable = fTasc.getType().getMethod("disable");
            plainTp = Class.forName("jp.kaiz.atsassistmod.controller.trainprotection.TrainProtection");
            getController = g;
        }
        return getController.invoke(null, head);
    }

    /**
     * ATSAssist がこの試験列車にかけている保安装置・速度制限・ATO・TASC・非常ブレーキを外す。ATSAssist は tick の始めと終わりに動くので毎 tick 呼ぶ
     */
    static void neutralizeAts(EntityTrainBase head) {
        if (noAtsAssist) {
            return;
        }
        try {
            Object c = controller(head);
            if (c == null) {
                return;
            }
            ((java.util.List<?>) fOrders.get(c)).clear();
            ((java.util.List<?>) fLimits.get(c)).clear();
            Object tp = fTp.get(c);
            if (tp == null || tp.getClass() != plainTp) {
                fTp.set(c, plainTp.newInstance());
            }
            fEb.setBoolean(c, false);
            fAto.setBoolean(c, false);
            fAccel.setBoolean(c, false);
            fBrake.setBoolean(c, false);
            fCtrl.setBoolean(c, false);
            Object tasc = fTasc.get(c);
            if (tasc != null) {
                tascDisable.invoke(tasc);
            }
            ++neutralized;
        } catch (Throwable e) {
            noAtsAssist = true;
            LoadTestMod.LOG.warn("[rtmlt] cannot neutralize ATSAssist, leaving it alone: " + e);
        }
    }

    /**
     * 上下線に沿ってチャンクを読み込み、線路のそばに残っている列車を数える (kill なら消す)。走っている試験列車は除く。
     * 前の起動の試験列車が走った先に残ると、cleanup (記録した位置で探す) では見つからないため
     */
    static String sweep(WorldServer world, boolean kill) {
        String err = ensurePath(world);
        if (err != null) {
            return "sweep: " + err;
        }
        java.util.Set<Long> chunks = new java.util.HashSet<>();
        for (double[][] line : path) {
            for (double[] p : line) {
                int cx = net.minecraft.util.MathHelper.floor_double(p[0]) >> 4;
                int cz = net.minecraft.util.MathHelper.floor_double(p[2]) >> 4;
                for (int dx = -1; dx <= 1; ++dx) {
                    for (int dz = -1; dz <= 1; ++dz) {
                        chunks.add(((long) (cx + dx) << 32) ^ ((cz + dz) & 0xFFFFFFFFL));
                    }
                }
            }
        }
        for (long k : chunks) {
            world.theChunkProviderServer.loadChunk((int) (k >> 32), (int) k);
        }
        java.util.Set<EntityTrainBase> running = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<EntityTrainBase, Boolean>());
        for (Trains.Running r : Trains.RUNNING) {
            running.addAll(r.cars);
        }
        java.util.TreeMap<String, Integer> byModel = new java.util.TreeMap<>();
        java.util.TreeMap<Integer, Integer> bySize = new java.util.TreeMap<>();
        int n = 0;
        StringBuilder where = new StringBuilder();
        for (Object o : new ArrayList<Object>(world.loadedEntityList)) {
            if (!(o instanceof EntityTrainBase)) {
                continue;
            }
            EntityTrainBase t = (EntityTrainBase) o;
            if (t.isDead || running.contains(t) || !nearPath(world, t.posX, t.posZ)) {
                continue;
            }
            ++n;
            byModel.merge(t.getModelName(), 1, Integer::sum);
            bySize.merge(t.getFormation() == null ? 0 : t.getFormation().size(), 1, Integer::sum);
            if (n <= 5) {
                where.append(" ").append((int) t.posX).append(",").append((int) t.posY).append(",").append((int) t.posZ);
            }
            if (kill) {
                t.setDead();
            }
        }
        return "sweep: " + chunks.size() + " chunks along the tracks, " + (kill ? "removed " : "found ") + n + " cars (models " + byModel
                + ", formation size " + bySize + ")" + (n > 0 ? " e.g." + where : "") + (kill ? ". then run /rtmlt orphans kill" : "");
    }

    private static java.util.Set<Long> cells;

    /**
     * 上下線のどちらかから数ブロック以内かどうか
     */
    static boolean nearPath(WorldServer world, double x, double z) {
        if (ensurePath(world) != null) {
            return false;
        }
        if (cells == null) {
            java.util.Set<Long> set = new java.util.HashSet<>();
            for (double[][] line : path) {
                for (double[] p : line) {
                    int cx = net.minecraft.util.MathHelper.floor_double(p[0]) >> 2;
                    int cz = net.minecraft.util.MathHelper.floor_double(p[2]) >> 2;
                    for (int dx = -1; dx <= 1; ++dx) {
                        for (int dz = -1; dz <= 1; ++dz) {
                            set.add(((long) (cx + dx) << 32) ^ ((cz + dz) & 0xFFFFFFFFL));
                        }
                    }
                }
            }
            cells = set;
        }
        int cx = net.minecraft.util.MathHelper.floor_double(x) >> 2;
        int cz = net.minecraft.util.MathHelper.floor_double(z) >> 2;
        return cells.contains(((long) cx << 32) ^ (cz & 0xFFFFFFFFL));
    }
}
