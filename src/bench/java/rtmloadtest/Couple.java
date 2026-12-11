package rtmloadtest;

import jp.ngt.rtm.entity.train.EntityBogie;
import jp.ngt.rtm.entity.train.EntityTrainBase;
import jp.ngt.rtm.entity.train.util.TrainState;
import jp.ngt.rtm.entity.train.util.TrainState.TrainStateType;
import jp.ngt.rtm.modelpack.ModelPackManager;
import jp.ngt.rtm.modelpack.cfg.TrainConfig;
import jp.ngt.rtm.modelpack.modelset.ModelSetVehicleBase;
import net.minecraft.entity.Entity;
import net.minecraft.world.WorldServer;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 連結の試験: 伯方の線路に 2 編成を置き、片方をもう片方へ当てて連結させ、そのあと走らせる。
 * 隣り合う車両の間隔 (中心間の距離 - 決められた車間) を毎 tick 記録して、めり込みとガクつきを数字で見る。
 * <p>
 * /rtmlt couple [当てる速さ km/h=5] [両数=2] [走らせる速さ km/h=40] [線路上の位置 m=300]
 * <p>
 * 結果は rtmloadtest-couple.txt に追記する。試験用の車両は終わったら消す。
 */
final class Couple {
    private static boolean busy;

    private Couple() {
    }

    static String start(final WorldServer world, final float hitKmh, final int n, final float runKmh, final int site, final String label) {
        if (busy) {
            return "a coupling test is already running";
        }
        if (LineMode.active()) {
            return "test trains exist. run /rtmlt cleanup first";
        }
        final double[][] path = HakataLine.trackPath(world, 0);
        if (path == null) {
            return "no track path";
        }
        final String[] models = HakataLine.models;
        double pitch = 0.0D;
        for (String model : models) {
            ModelSetVehicleBase<TrainConfig> set = ModelPackManager.INSTANCE.getModelSet(TrainConfig.TYPE, model);
            if (set == null || set.isDummy()) {
                return "unknown model " + model;
            }
            pitch = Math.max(pitch, set.getConfig().trainDistance * 2.0D);
        }
        final double gap = 8.0D;
        if (site + pitch * n * 2 + gap + 400 >= path.length) {
            return "site is too close to the end of the track";
        }
        busy = true;
        final Test test = new Test(world, hitKmh / 72.0F, n, runKmh / 72.0F, label);
        int delay = 0;
        for (int g = 0; g < 2; ++g) {
            for (int c = 0; c < n; ++c) {
                double s = site + c * pitch + (g == 0 ? 0.0D : n * pitch + gap);
                final double[] p = path[(int) Math.round(s)];
                final String model = models[(g == 0 ? c : models.length - n + c + models.length) % models.length];
                final boolean first = g == 0 && c == 0;
                LoadTestMod.schedule(++delay, new Runnable() {
                    @Override
                    public void run() {
                        if (first) {
                            FakePlayers.addAt(world, p[0], p[1] + 1.5D, p[2]);
                        }
                        EntityTrainBase train = Trains.spawnCar(world, p[1], p[0], p[2], (float) p[3], model);
                        if (train != null) {
                            test.cars.add(train);
                        }
                    }
                });
            }
        }
        LoadTestMod.schedule(delay + 20, test);
        return "placing " + n + " + " + n + " cars at " + (int) path[site][0] + " " + (int) path[site][1] + " " + (int) path[site][2]
                + ", hit at " + hitKmh + " km/h, then run at " + runKmh + " km/h. result goes to rtmloadtest-couple.txt";
    }

    private static final class Test implements Runnable {
        final WorldServer world;
        final float hitSpeed;
        final int n;
        final float runSpeed;
        final String label;
        final List<EntityTrainBase> cars = new ArrayList<EntityTrainBase>();
        final List<String> log = new ArrayList<String>();
        int phase;
        int ticks;
        int phaseTicks;
        double[] prevErr;
        float speed;
        //まとめ
        double errAtCouple = Double.NaN;
        double errRestMax;
        double jumpJunction;
        double jumpInside;
        int settleTicks = -1;
        double errRunEnd = Double.NaN;
        double insideBefore;
        String failed;

        Test(WorldServer world, float hitSpeed, int n, float runSpeed, String label) {
            this.world = world;
            this.hitSpeed = hitSpeed;
            this.n = n;
            this.runSpeed = runSpeed;
            this.label = label;
        }

        private double[] errors() {
            double[] e = new double[this.cars.size() - 1];
            for (int i = 0; i + 1 < this.cars.size(); ++i) {
                EntityTrainBase a = this.cars.get(i);
                EntityTrainBase b = this.cars.get(i + 1);
                e[i] = Math.sqrt(a.getDistanceSqToEntity(b)) - a.getDefaultDistanceToConnectedTrain(b);
            }
            return e;
        }

        /**
         * 編成の head を、other から遠ざかる向き (away) または近づく向きへ走らせる準備
         */
        private void aim(EntityTrainBase head, EntityTrainBase other, boolean away) {
            for (EntityTrainBase car : this.cars) {
                if (car != head && car.getFormation() == head.getFormation() && car.isControlCar()) {
                    car.setTrainStateData(TrainStateType.State_Direction.id, TrainState.Direction_Center.data);
                }
            }
            EntityBogie near = Trains.nearerBogie(head, other);
            int dir = near.getBogieId();
            if (away) {
                dir = 1 - dir;
            }
            head.setTrainStateData(TrainStateType.State_Direction.id, TrainState.Direction_Front.data);
            head.setTrainDirection(dir);
            head.setNotch(0);
        }

        private void drive(EntityTrainBase head, float v) {
            if (!head.isControlCar()) {
                head.setTrainStateData(TrainStateType.State_Direction.id, TrainState.Direction_Front.data);
            }
            head.setNotch(0);
            head.setSpeed(v);
        }

        private void next() {
            ++this.phase;
            this.phaseTicks = 0;
        }

        @Override
        public void run() {
            try {
                if (!this.step()) {
                    this.finish();
                    return;
                }
            } catch (Throwable t) {
                LoadTestMod.LOG.error("[rtmlt] couple failed", t);
                this.failed = t.toString();
                this.finish();
                return;
            }
            LoadTestMod.schedule(1, this);
        }

        private boolean step() {
            int size = this.n * 2;
            if (this.cars.size() != size) {
                this.failed = "placed only " + this.cars.size() + " of " + size + " cars";
                return false;
            }
            for (EntityTrainBase car : this.cars) {
                if (car.isDead) {
                    this.failed = "a car disappeared";
                    return false;
                }
            }
            EntityTrainBase aHead = this.cars.get(this.n - 1);
            EntityTrainBase bRear = this.cars.get(this.n);
            EntityTrainBase bHead = this.cars.get(size - 1);
            ++this.ticks;
            ++this.phaseTicks;

            switch (this.phase) {
                case 0://編成を組む
                    for (int g = 0; g < 2; ++g) {
                        for (int c = 0; c + 1 < this.n; ++c) {
                            EntityTrainBase a = this.cars.get(g * this.n + c);
                            EntityTrainBase b = this.cars.get(g * this.n + c + 1);
                            a.connectTrain(Trains.nearerBogie(a, b), Trains.nearerBogie(b, a));
                        }
                    }
                    this.next();
                    break;
                case 1://待つ
                    if (this.phaseTicks >= 20) {
                        //どちらも北へ少し走らせて、編成の中の車間を落ち着かせる
                        this.aim(aHead, this.n > 1 ? this.cars.get(this.n - 2) : bRear, this.n > 1);
                        this.aim(bHead, this.n > 1 ? this.cars.get(size - 2) : aHead, true);
                        this.next();
                    }
                    break;
                case 2:
                    this.drive(aHead, 0.1F);
                    this.drive(bHead, 0.1F);
                    if (this.phaseTicks >= 80) {
                        this.drive(aHead, 0.0F);
                        this.drive(bHead, 0.0F);
                        this.next();
                    }
                    break;
                case 3://止めて、連結の準備
                    this.drive(aHead, 0.0F);
                    this.drive(bHead, 0.0F);
                    if (this.phaseTicks >= 20) {
                        double[] e = this.errors();
                        for (int i = 0; i < e.length; ++i) {
                            if (i != this.n - 1) {
                                this.insideBefore = Math.max(this.insideBefore, Math.abs(e[i]));
                            }
                        }
                        bHead.setTrainStateData(TrainStateType.State_Direction.id, TrainState.Direction_Center.data);
                        this.aim(aHead, bRear, false);
                        Trains.nearerBogie(aHead, bRear).isActivated = true;
                        Trains.nearerBogie(bRear, aHead).isActivated = true;
                        this.next();
                    }
                    break;
                case 4://当てる
                    if (aHead.getFormation() == bRear.getFormation()) {
                        this.errAtCouple = this.errors()[this.n - 1];
                        this.next();
                    } else {
                        this.drive(aHead, this.hitSpeed);
                        if (this.phaseTicks > 1200) {
                            this.failed = "did not couple in 1200 ticks";
                            return false;
                        }
                    }
                    break;
                case 5://連結したまま止まっている
                    this.errRestMax = Math.max(this.errRestMax, Math.abs(this.errors()[this.n - 1]));
                    if (this.phaseTicks >= 40) {
                        this.aim(bHead, this.cars.get(size - 2), true);
                        this.speed = 0.0F;
                        this.next();
                    }
                    break;
                case 6: {//走らせる (少しずつ加速)
                    this.speed = Math.min(this.runSpeed, this.speed + 0.002F);
                    this.drive(bHead, this.speed);
                    double[] e = this.errors();
                    if (this.prevErr != null && this.phaseTicks > 1) {
                        for (int i = 0; i < e.length; ++i) {
                            double jump = Math.abs(e[i] - this.prevErr[i]);
                            if (i == this.n - 1) {
                                this.jumpJunction = Math.max(this.jumpJunction, jump);
                            } else {
                                this.jumpInside = Math.max(this.jumpInside, jump);
                            }
                        }
                    }
                    if (this.settleTicks < 0 && Math.abs(e[this.n - 1]) < 0.02D) {
                        this.settleTicks = this.phaseTicks;
                    }
                    if (this.phaseTicks >= 300) {
                        this.errRunEnd = e[this.n - 1];
                        return false;
                    }
                    break;
                }
                default:
                    return false;
            }

            double[] e = this.errors();
            StringBuilder sb = new StringBuilder();
            sb.append(this.ticks).append(',').append(this.phase).append(',')
                    .append(String.format(Locale.ROOT, "%.4f", bHead.getSpeed())).append(',')
                    .append(String.format(Locale.ROOT, "%.4f", aHead.getSpeed()));
            for (double v : e) {
                sb.append(',').append(String.format(Locale.ROOT, "%.3f", v));
            }
            this.log.add(sb.toString());
            this.prevErr = e;
            return true;
        }

        private void finish() {
            busy = false;
            String summary;
            if (this.failed != null) {
                summary = "couple " + this.label + ": FAILED: " + this.failed;
            } else {
                summary = String.format(Locale.ROOT,
                        "couple %s: %d+%d cars, hit %.1f km/h, run %.1f km/h | gap error at coupling %+.3f m, while stopped max %.3f m"
                                + " | after start: back to within 0.02 m in %s ticks, biggest change in one tick %.3f m at the joint, %.3f m inside the formations"
                                + " | at the end %+.3f m (inside formations before coupling: max %.3f m)",
                        this.label, this.n, this.n, this.hitSpeed * 72.0F, this.runSpeed * 72.0F, this.errAtCouple, this.errRestMax,
                        this.settleTicks < 0 ? "never (300+)" : String.valueOf(this.settleTicks), this.jumpJunction, this.jumpInside,
                        this.errRunEnd, this.insideBefore);
            }
            LoadTestMod.LOG.info("[rtmlt] " + summary);
            try (PrintWriter out = new PrintWriter(new FileWriter(new File("rtmloadtest-couple.txt"), true))) {
                out.println("=== " + summary);
                out.println("tick,phase,speedB,speedA,gap errors south to north (joint is #" + this.n + ")");
                for (String line : this.log) {
                    out.println(line);
                }
                out.println();
            } catch (Exception e) {
                LoadTestMod.LOG.error("[rtmlt] couple: cannot write the result", e);
            }
            //片付け
            final List<double[]> spots = new ArrayList<double[]>();
            for (EntityTrainBase car : this.cars) {
                spots.add(new double[]{car.posX, car.posZ});
                car.setDead();
            }
            final WorldServer w = this.world;
            LoadTestMod.schedule(80, new Runnable() {
                @Override
                public void run() {
                    LineMode.sweepOrphans(w, new java.util.function.Predicate<Entity>() {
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
                }
            });
        }
    }
}
