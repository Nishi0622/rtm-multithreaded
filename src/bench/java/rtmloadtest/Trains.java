package rtmloadtest;

import jp.ngt.rtm.entity.train.EntityBogie;
import jp.ngt.rtm.entity.train.EntityTrain;
import jp.ngt.rtm.entity.train.EntityTrainBase;
import jp.ngt.rtm.entity.train.util.Formation;
import jp.ngt.rtm.entity.train.util.TrainState;
import jp.ngt.rtm.entity.train.util.TrainState.TrainStateType;
import jp.ngt.rtm.modelpack.ModelPackManager;
import jp.ngt.rtm.modelpack.cfg.TrainConfig;
import jp.ngt.rtm.modelpack.modelset.ModelSetVehicleBase;
import jp.ngt.rtm.rail.util.RailMap;
import net.minecraft.util.MathHelper;
import net.minecraft.world.WorldServer;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * 試験用の編成の生成と走行
 */
public final class Trains {
    /**
     * 直線1本に置く編成の数
     */
    private static final int PER_STRAIGHT = 3;

    public static final class Running {
        public final Formation formation;
        public final EntityTrainBase head;
        public final List<EntityTrainBase> cars;
        final double startX, startZ;
        final double[] tangent;
        final int startTick;
        boolean checked;
        /**
         * 元からある線路を走る編成。止まったり押し返されたりしたら折り返す
         */
        final boolean line;
        int lastReverse;
        /**
         * 伯方専用の運転での線 (0=北行き, 1=南行き), それ以外は-1
         */
        int track = -1;
        /**
         * 各駅停車用: 線路に沿った今の位置、次に停まる位置 (未定はInteger.MIN_VALUE)、停車中か、発車するtick
         */
        int pathIdx = -1;
        int stopAt = Integer.MIN_VALUE;
        boolean dwelling;
        int dwellUntil;
        /**
         * LineMode.FORMATIONS での番号
         */
        int index = -1;
        /**
         * 終点で反対側の線に置き直している最中
         */
        boolean transferring;
        /**
         * 伯方の各駅停車: こちらで決めた今の速さ (負なら未定)。RTM のノッチによる加減速を足し込まないよう、列車の速さではなくこれを元に次を決める
         */
        float cmdSpeed = -1.0F;
        /**
         * 伯方の各駅停車のノッチ運転: 力行中か・停車ブレーキ中か・今のブレーキの段・次にブレーキを弱めてよい tick
         */
        boolean powering, braking, tascActive, waiting;
        int brakeLevel, nextEase;

        Running(Formation formation, EntityTrainBase head, List<EntityTrainBase> cars, double[] tangent, int tick) {
            this(formation, head, cars, tangent, tick, false);
        }

        Running(Formation formation, EntityTrainBase head, List<EntityTrainBase> cars, double[] tangent, int tick, boolean line) {
            this.line = line;
            this.lastReverse = tick;
            this.formation = formation;
            this.head = head;
            this.cars = cars;
            this.startX = head.posX;
            this.startZ = head.posZ;
            this.tangent = tangent;
            this.startTick = tick;
        }
    }

    public static final List<Running> RUNNING = new ArrayList<>();
    /**
     * 目標速度 (ブロック/tick), 0で制御しない
     */
    public static float targetSpeed;
    /**
     * 既存線路で折り返した回数と、最後に折り返した場所
     */
    public static int reverses;
    /**
     * 伯方の上下線で、止まった編成を同じ向きに走り直させた回数
     */
    public static int restarts;
    public static String lastReverseAt = "";

    private Trains() {
    }

    public static int maxFormations(Layout l) {
        return l.loops * 2 * PER_STRAIGHT;
    }

    /**
     * 編成を置く。連結は少し後のtickで行う。
     *
     * @return エラーの説明 (成功ならnull)
     */
    public static String spawn(final WorldServer world, Layout l, int formations, int cars, final String[] models, final int chunkLoader) {
        //号車ごとの形式。車両の間隔は一番長い形式に合わせる
        double carPitch = 0.0D;
        for (String model : models) {
            ModelSetVehicleBase<TrainConfig> modelSet = ModelPackManager.INSTANCE.getModelSet(TrainConfig.TYPE, model);
            if (modelSet == null || modelSet.isDummy()) {
                return "train model not found: " + model;
            }
            carPitch = Math.max(carPitch, modelSet.getConfig().trainDistance * 2.0D - 0.05D);
        }
        if (formations > maxFormations(l)) {
            return "too many formations (max " + maxFormations(l) + ")";
        }
        double slotPitch = (double) l.straight / PER_STRAIGHT;
        if (cars * carPitch > slotPitch - 24.0D) {
            return "formation too long (max " + (int) ((slotPitch - 24.0D) / carPitch) + " cars)";
        }

        //RTMは編成のIDに時刻(ミリ秒)を使うので、同じtickにまとめて置くとIDが重なる。1tickに1両ずつ置く。
        final List<List<EntityTrainBase>> all = new ArrayList<>();
        final boolean[] failed = new boolean[1];
        int delay = 0;
        for (int n = 0; n < formations; ++n) {
            //周回ごとに偏らないよう、周回→直線→位置の順に埋める
            int loop = n % l.loops;
            int rest = n / l.loops;
            int side = rest % 2;
            int slot = rest / 2;
            final double x = (side == 0 ? l.loopX(loop) : l.loopX2(loop)) + 0.5D;
            double zc = l.oz + slotPitch * (slot + 0.5D);
            final float yawHint = side == 0 ? 0.0F : 180.0F;
            final List<EntityTrainBase> list = new ArrayList<>();
            all.add(list);
            for (int c = 0; c < cars; ++c) {
                final double z = zc + (c - (cars - 1) * 0.5D) * carPitch;
                final Layout layout = l;
                final String modelName = models[c % models.length];
                LoadTestMod.schedule(++delay, new Runnable() {
                    @Override
                    public void run() {
                        if (failed[0]) {
                            return;
                        }
                        EntityTrainBase car = spawnCar(world, layout.oy, x, z, yawHint, modelName);
                        if (car == null) {
                            failed[0] = true;
                            LoadTestMod.broadcast("failed to spawn a car at " + x + "," + layout.oy + "," + z);
                            return;
                        }
                        list.add(car);
                    }
                });
            }
        }

        LoadTestMod.schedule(delay + 20, new Runnable() {
            @Override
            public void run() {
                int connected = 0;
                for (List<EntityTrainBase> list : all) {
                    for (int c = 0; c + 1 < list.size(); ++c) {
                        EntityTrainBase a = list.get(c);
                        EntityTrainBase b = list.get(c + 1);
                        EntityBogie ba = nearerBogie(a, b);
                        EntityBogie bb = nearerBogie(b, a);
                        if (ba != null && bb != null) {
                            a.connectTrain(ba, bb);
                            ++connected;
                        }
                    }
                    if (chunkLoader > 0) {
                        for (EntityTrainBase car : list) {
                            car.setTrainStateData(TrainStateType.State_ChunkLoader.id, (byte) chunkLoader);
                        }
                    }
                }
                LoadTestMod.broadcast("connected " + connected + " couplings in " + all.size() + " formations");
            }
        });
        return null;
    }

    /**
     * @param y 線路のおよその高さ
     */
    static EntityTrainBase spawnCar(WorldServer world, double y, double x, double z, float yawHint, String model) {
        int cx = MathHelper.floor_double(x) >> 4;
        int cz = MathHelper.floor_double(z) >> 4;
        for (int i = -1; i <= 1; ++i) {
            for (int j = -1; j <= 1; ++j) {
                world.theChunkProviderServer.loadChunk(cx + i, cz + j);
            }
        }

        RailMap rm = LineMode.railMapAt(world, x, y + 1.0D, z);
        if (rm == null) {
            return null;
        }
        int split = Math.max(128, (int) (rm.getLength() * 32.0D));
        int i0 = rm.getNearlestPoint(split, x, z);
        float yw0 = MathHelper.wrapAngleTo180_float(rm.getRailRotation(split, i0));
        float yaw = EntityBogie.fixBogieYaw(yawHint, yw0);
        float pitch = EntityBogie.fixBogiePitch(rm.getRailPitch(split, i0), yw0, yaw);
        double[] pos = rm.getRailPos(split, i0);
        double posY = rm.getRailHeight(split, i0) + EntityTrainBase.TRAIN_HEIGHT;

        EntityTrainBase train = new EntityTrain(world, "");
        train.setPositionAndRotation(pos[1], posY, pos[0], yaw, pitch);
        train.setModelName(model);
        train.spawnTrain(world);
        train.onModelChanged();
        return train.isDead ? null : train;
    }

    static EntityBogie nearerBogie(EntityTrainBase self, EntityTrainBase other) {
        EntityBogie b0 = self.getBogie(0);
        EntityBogie b1 = self.getBogie(1);
        if (b0 == null || b1 == null) {
            return null;
        }
        return b0.getDistanceSqToEntity(other) <= b1.getDistanceSqToEntity(other) ? b0 : b1;
    }

    /**
     * 範囲内の読み込まれている編成
     */
    public static Map<Formation, List<EntityTrainBase>> findFormations(WorldServer world, Layout l) {
        Map<Formation, List<EntityTrainBase>> map = new IdentityHashMap<>();
        for (Object o : world.loadedEntityList) {
            if (o instanceof EntityTrainBase) {
                EntityTrainBase train = (EntityTrainBase) o;
                if (train.isDead || !l.contains(train.posX, train.posY, train.posZ)) {
                    continue;
                }
                Formation f = train.getFormation();
                if (f == null) {
                    continue;
                }
                List<EntityTrainBase> list = map.get(f);
                if (list == null) {
                    list = new ArrayList<>();
                    map.put(f, list);
                }
                list.add(train);
            }
        }
        return map;
    }

    /**
     * 範囲内の全編成を右回りに走らせる
     *
     * @return 走らせた編成の数
     */
    public static int start(WorldServer world, Layout l, float speed, int tick) {
        RUNNING.clear();
        targetSpeed = speed;
        for (Map.Entry<Formation, List<EntityTrainBase>> e : findFormations(world, l).entrySet()) {
            List<EntityTrainBase> cars = e.getValue();
            double mx = 0.0D;
            double mz = 0.0D;
            for (EntityTrainBase car : cars) {
                mx += car.posX;
                mz += car.posZ;
            }
            mx /= cars.size();
            mz /= cars.size();
            double[] t = l.tangent(mx, mz);

            //進行方向の先頭にいる車両
            EntityTrainBase head = null;
            double best = -Double.MAX_VALUE;
            for (EntityTrainBase car : cars) {
                double d = (car.posX - mx) * t[0] + (car.posZ - mz) * t[1];
                if (d > best) {
                    best = d;
                    head = car;
                }
            }
            if (head == null || head.getBogie(0) == null || head.getBogie(1) == null) {
                continue;
            }

            for (EntityTrainBase car : cars) {
                if (car != head && car.isControlCar()) {
                    car.setTrainStateData(TrainStateType.State_Direction.id, TrainState.Direction_Center.data);
                }
            }
            double[] th = l.tangent(head.posX, head.posZ);
            int dir = frontBogie(head, th);
            head.setTrainStateData(TrainStateType.State_Direction.id, TrainState.Direction_Front.data);
            head.setTrainDirection(dir);
            head.setNotch(0);
            head.setSpeed(speed);
            RUNNING.add(new Running(e.getKey(), head, cars, th, tick));
        }
        return RUNNING.size();
    }

    /**
     * 元からある線路に置いた編成を走らせる。各編成は先頭車(1号車)の側へ進み、行き止まりで折り返す。
     *
     * @param formations 編成ごとの車両 (先頭車から)。車両がそろわない編成はnull
     * @return 走らせた編成の数
     */
    public static int startLine(List<List<EntityTrainBase>> formations, float speed, int tick) {
        RUNNING.clear();
        targetSpeed = speed;
        for (int i = 0; i < formations.size(); ++i) {
            Running r = startOne(formations.get(i), speed, tick);
            if (r != null) {
                r.index = i;
                r.track = i < LineMode.TRACK.size() ? LineMode.TRACK.get(i) : -1;
                RUNNING.add(r);
            }
        }
        return RUNNING.size();
    }

    /**
     * @param cars 先頭車(1号車)から
     */
    static Running startOne(List<EntityTrainBase> cars, float speed, int tick) {
        if (cars == null || cars.isEmpty()) {
            return null;
        }
        EntityTrainBase head = cars.get(0);
        if (head.getBogie(0) == null || head.getBogie(1) == null || head.getFormation() == null) {
            return null;
        }
        for (EntityTrainBase car : cars) {
            if (car != head && car.isControlCar()) {
                car.setTrainStateData(TrainStateType.State_Direction.id, TrainState.Direction_Center.data);
            }
        }
        //2両目から遠い側の台車が前
        int dir = 0;
        if (cars.size() > 1) {
            EntityTrainBase next = cars.get(1);
            dir = head.getBogie(0).getDistanceSqToEntity(next) >= head.getBogie(1).getDistanceSqToEntity(next) ? 0 : 1;
        }
        head.setTrainStateData(TrainStateType.State_Direction.id, TrainState.Direction_Front.data);
        head.setTrainDirection(dir);
        head.setNotch(0);
        head.setSpeed(speed);
        return new Running(head.getFormation(), head, cars, new double[]{0.0D, 1.0D}, tick, true);
    }

    private static int frontBogie(EntityTrainBase head, double[] t) {
        EntityBogie b0 = head.getBogie(0);
        EntityBogie b1 = head.getBogie(1);
        double d0 = (b0.posX - head.posX) * t[0] + (b0.posZ - head.posZ) * t[1];
        double d1 = (b1.posX - head.posX) * t[0] + (b1.posZ - head.posZ) * t[1];
        return d0 >= d1 ? 0 : 1;
    }

    public static void stop() {
        for (Running r : RUNNING) {
            if (!r.head.isDead) {
                r.head.setSpeed(0.0F);
                r.head.setTrainStateData(TrainStateType.State_Direction.id, TrainState.Direction_Center.data);
            }
        }
        RUNNING.clear();
        targetSpeed = 0.0F;
    }

    /**
     * 毎tick: 惰行で落ちた速度を戻す。走り始めに向きを確かめ、逆なら直す。
     */
    public static void onTick(int tick) {
        if (targetSpeed == 0.0F || RUNNING.isEmpty()) {
            return;
        }
        for (Running r : RUNNING) {
            EntityTrainBase head = r.head;
            if (head.isDead || r.transferring) {
                continue;
            }
            if (r.line) {
                if (r.track >= 0 && HakataLine.onTick(r, tick)) {
                    continue;
                }
                if ((tick + (int) (r.formation.id & 3L)) % 4 == 0) {
                    if (!head.isControlCar()) {
                        head.setTrainStateData(TrainStateType.State_Direction.id, TrainState.Direction_Front.data);
                    }
                    if (head.getNotch() < 0) {
                        head.setNotch(0);
                    }
                    float sp = head.getSpeed();
                    if (sp <= 0.0F && tick - r.lastReverse >= 20) {
                        //行き止まり・車止め・他の列車に当たった
                        r.lastReverse = tick;
                        lastReverseAt = (int) head.posX + "," + (int) head.posY + "," + (int) head.posZ;
                        if (r.track >= 0) {
                            //伯方の上下線: 向きは変えない (前の列車や保安装置で止まっただけなので、同じ向きに走り直す)
                            ++restarts;
                        } else {
                            ++reverses;
                            head.setTrainDirection(1 - head.getTrainDirection());
                        }
                        head.setSpeed(targetSpeed);
                    } else if (sp > 0.0F && Math.abs(sp - targetSpeed) > 1.0E-4F) {
                        head.setSpeed(targetSpeed);
                    }
                }
                continue;
            }
            if (!r.checked && tick - r.startTick >= 40) {
                r.checked = true;
                double moved = (head.posX - r.startX) * r.tangent[0] + (head.posZ - r.startZ) * r.tangent[1];
                if (moved < -1.0D) {
                    LoadTestMod.LOG.warn("[rtmlt] formation " + r.formation.id + " ran backwards, reversing");
                    head.setSpeed(0.0F);
                    head.setTrainDirection(1 - head.getTrainDirection());
                }
            }
            if ((tick + (int) (r.formation.id & 3L)) % 4 == 0) {
                if (!head.isControlCar()) {
                    head.setTrainStateData(TrainStateType.State_Direction.id, TrainState.Direction_Front.data);
                }
                if (head.getNotch() < 0) {
                    head.setNotch(0);
                }
                if (Math.abs(head.getSpeed() - targetSpeed) > 1.0E-4F) {
                    head.setSpeed(targetSpeed);
                }
            }
        }
    }
}
