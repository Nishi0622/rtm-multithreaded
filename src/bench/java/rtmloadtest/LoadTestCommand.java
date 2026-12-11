package rtmloadtest;

import jp.ngt.rtm.entity.train.EntityTrainBase;
import jp.ngt.rtm.entity.train.util.Formation;
import net.minecraft.command.CommandBase;
import net.minecraft.command.ICommandSender;
import net.minecraft.command.WrongUsageException;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.ChatComponentText;
import net.minecraft.world.WorldServer;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class LoadTestCommand extends CommandBase {
    private static final String USAGE = "/rtmlt setup <x> <y> <z> [loops] | players <n> | trains <formations> [cars] [model[,model2,...]] [chunkLoader] | "
            + "line <formations> [cars] [model[,model2,...]] [gap] (on the existing track you stand on) | "
            + "hakata [formations] [cars] [models] (Shinkaichi - Chiyoda, both tracks) | "
            + "start [km/h] [riders] | stop | measure [seconds] [label] | status | cleanup";

    @Override
    public String getCommandName() {
        return "rtmlt";
    }

    @Override
    public String getCommandUsage(ICommandSender sender) {
        return USAGE;
    }

    @Override
    public int getRequiredPermissionLevel() {
        return 4;
    }

    private static void say(ICommandSender sender, String message) {
        sender.addChatMessage(new ChatComponentText("[rtmlt] " + message));
        LoadTestMod.LOG.info("[rtmlt] " + message);
    }

    private static Layout requireLayout() {
        if (LoadTestMod.layout == null) {
            throw new WrongUsageException("no test track. run: /rtmlt setup <x> <y> <z> [loops]");
        }
        return LoadTestMod.layout;
    }

    @Override
    public void processCommand(ICommandSender sender, String[] args) {
        if (args.length == 0) {
            throw new WrongUsageException(USAGE);
        }
        WorldServer world = MinecraftServer.getServer().worldServerForDimension(0);
        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "setup": {
                if (args.length < 4) {
                    throw new WrongUsageException(USAGE);
                }
                if (LoadTestMod.layout != null) {
                    throw new WrongUsageException("test track already exists. run /rtmlt cleanup first");
                }
                if (LineMode.active()) {
                    throw new WrongUsageException("trains placed by /rtmlt line exist. run /rtmlt cleanup first");
                }
                Layout l = new Layout();
                l.ox = parseInt(sender, args[1]);
                l.oy = parseIntBounded(sender, args[2], 1, 240);
                l.oz = parseInt(sender, args[3]);
                if (args.length >= 5) {
                    l.loops = parseIntBounded(sender, args[4], 1, 12);
                }
                String existing = Tracks.findExisting(world, l);
                if (existing != null) {
                    say(sender, "refused: RTM objects already exist in the area (" + existing + "). choose another place");
                    return;
                }
                try {
                    l.save(world.getSaveHandler().getWorldDirectory());
                } catch (IOException e) {
                    say(sender, "failed to save layout: " + e);
                    return;
                }
                LoadTestMod.layout = l;
                String error = Tracks.build(world, l);
                if (error != null) {
                    say(sender, "failed to place a rail at " + error + " (blocked?). run /rtmlt cleanup");
                    return;
                }
                say(sender, "built " + l.loops + " loops. area x=" + l.minX() + ".." + l.maxX() + " z=" + l.minZ() + ".." + l.maxZ()
                        + " y=" + l.oy + ", up to " + Trains.maxFormations(l) + " formations");
                return;
            }
            case "hakata": {
                //伯方専用: 新開地〜四州千代田の上下線に並べる。/rtmlt hakata [formations] [cars] [models]
                if (LoadTestMod.layout != null || LineMode.active()) {
                    throw new WrongUsageException("test trains already exist. run /rtmlt cleanup first");
                }
                int formations = args.length >= 2 ? parseIntBounded(sender, args[1], 1, 120) : 30;
                int cars = args.length >= 3 ? parseIntBounded(sender, args[2], 1, 20) : 6;
                String[] models = (args.length >= 4 ? args[3] : "HC13000-1,HC13000-2,HC13000-3,HC13000-4,HC13000-5,HC13000-6").split(",");
                String error = HakataLine.spawn(world, formations, cars, models);
                if (error != null) {
                    say(sender, "failed: " + error);
                    return;
                }
                say(sender, "hakata: placing " + formations + " formations x " + cars + " cars between Shinkaichi and Chiyoda. ready in about "
                        + LineMode.plannedSeconds(formations, cars) + " seconds. then /rtmlt start [km/h] [riders]");
                return;
            }
            case "loaders": {
                //調査用: クラスローダーの除外リスト (Forge の "com.mojang." が消えていないか)
                say(sender, "loader exclusions: " + LoadTestMod.loaderExclusions());
                return;
            }
            case "probe": {
                //調査用: /rtmlt probe <x> <y> <z> [radius]
                for (String line : LineMode.probe(world, parseDouble(sender, args[1]), parseDouble(sender, args[2]), parseDouble(sender, args[3]),
                        args.length >= 5 ? parseInt(sender, args[4]) : 12)) {
                    say(sender, line);
                }
                say(sender, "probe done");
                return;
            }
            case "walk": {
                //調査用: /rtmlt walk <x> <y> <z> <yaw> [maxDist] [reportEvery]
                for (String line : LineMode.walk(world, parseDouble(sender, args[1]), parseDouble(sender, args[2]), parseDouble(sender, args[3]),
                        (float) parseDouble(sender, args[4]), args.length >= 6 ? parseDouble(sender, args[5]) : 20000.0D,
                        args.length >= 7 ? parseDouble(sender, args[6]) : 1000.0D)) {
                    say(sender, line);
                }
                say(sender, "walk done");
                return;
            }
            case "line":
            case "lineat": {
                if (LoadTestMod.layout != null) {
                    throw new WrongUsageException("the loop test track exists. run /rtmlt cleanup first");
                }
                double px, py, pz;
                float yaw;
                int a = 1;
                if (sub.equals("lineat")) {
                    //座標と向き(0=南/+z, 90=西/-x, 180=北/-z, 270=東/+x)を指定する。コンソール用
                    if (args.length < 5) {
                        throw new WrongUsageException("/rtmlt lineat <x> <y> <z> <yaw> [formations] [cars] [models] [gap]");
                    }
                    px = parseDouble(sender, args[1]) + 0.5D;
                    py = parseDouble(sender, args[2]);
                    pz = parseDouble(sender, args[3]) + 0.5D;
                    yaw = (float) parseDouble(sender, args[4]);
                    a = 5;
                } else {
                    if (!(sender instanceof EntityPlayerMP) || ((EntityPlayerMP) sender).worldObj != world) {
                        throw new WrongUsageException("run this in the overworld, standing on the track and looking along it");
                    }
                    EntityPlayerMP player = (EntityPlayerMP) sender;
                    px = player.posX;
                    py = player.posY;
                    pz = player.posZ;
                    yaw = player.rotationYaw;
                }
                int formations = args.length > a ? parseIntBounded(sender, args[a], 1, 200) : 1;
                int cars = args.length > a + 1 ? parseIntBounded(sender, args[a + 1], 1, 20) : 6;
                String[] models = (args.length > a + 2 ? args[a + 2] : "223h").split(",");
                double gap = args.length > a + 3 ? parseDoubleBounded(sender, args[a + 3], 5.0D, 5000.0D) : 60.0D;
                String error = LineMode.spawn(world, px, py, pz, yaw, formations, cars, models, gap);
                if (error != null) {
                    say(sender, "failed: " + error);
                    return;
                }
                say(sender, "placing up to " + formations + " formations x " + cars + " cars along this track, 1 car per tick. ready in about "
                        + LineMode.plannedSeconds(formations, cars) + " seconds");
                return;
            }
            case "players": {
                int n = args.length >= 2 ? parseIntBounded(sender, args[1], 1, 200) : 50;
                if (LineMode.active()) {
                    //置いた編成の先頭車のそばに順に立たせる
                    LineMode.updatePositions(world);
                    int added = 0;
                    for (int i = 0; i < n && !LineMode.FORMATIONS.isEmpty(); ++i) {
                        LineMode.Car car = LineMode.FORMATIONS.get(i % LineMode.FORMATIONS.size()).get(0);
                        if (!FakePlayers.addAt(world, car.x, car.y + 1.5D, car.z)) {
                            break;
                        }
                        ++added;
                    }
                    say(sender, "added " + added + " fake players (total " + FakePlayers.PLAYERS.size() + ")");
                    return;
                }
                Layout l = requireLayout();
                int added = FakePlayers.add(world, l, n);
                say(sender, "added " + added + " fake players (total " + FakePlayers.PLAYERS.size() + ")");
                return;
            }
            case "trains": {
                if (LineMode.active()) {
                    throw new WrongUsageException("use /rtmlt line to add trains on the existing track");
                }
                Layout l = requireLayout();
                int formations = args.length >= 2 ? parseIntBounded(sender, args[1], 1, 200) : 30;
                int cars = args.length >= 3 ? parseIntBounded(sender, args[2], 1, 20) : 6;
                //形式はカンマ区切りで号車順に書ける (足りなければ繰り返す)
                String model = args.length >= 4 ? args[3] : "223h";
                String[] models = model.split(",");
                int chunkLoader = args.length >= 5 ? parseIntBounded(sender, args[4], 0, 8) : 0;
                if (!Trains.findFormations(world, l).isEmpty()) {
                    say(sender, "trains already exist on the test track");
                    return;
                }
                String error = Trains.spawn(world, l, formations, cars, models, chunkLoader);
                if (error != null) {
                    say(sender, "failed: " + error);
                    return;
                }
                say(sender, "spawning " + formations + " formations x " + cars + " cars (" + model + "), 1 car per tick. ready in "
                        + ((formations * cars + 20) / 20 + 1) + " seconds");
                return;
            }
            case "start": {
                double kmh = args.length >= 2 ? parseDoubleBounded(sender, args[1], 1.0D, 300.0D) : 90.0D;
                //乗車人数: 合計 (例 60) か、1編成あたりの人数 (例 x3)
                int riders = 0;
                int perFormation = 0;
                if (args.length >= 3) {
                    if (args[2].startsWith("x") || args[2].startsWith("X")) {
                        perFormation = parseIntBounded(sender, args[2].substring(1), 0, 20);
                    } else {
                        riders = parseIntBounded(sender, args[2], 0, 600);
                    }
                }
                if (LineMode.active()) {
                    if (LineMode.spawning) {
                        say(sender, "still placing trains");
                        return;
                    }
                    List<List<EntityTrainBase>> found = LineMode.resolve(world);
                    int count = Trains.startLine(found, (float) (kmh / 72.0D), LoadTestMod.tick);
                    //乗客がいない編成は読み込み範囲の外へ出て止まるので、各編成に最低1人乗せる。
                    //ダミーは全員が乗る。足りなければ足し、多ければ外して、編成に順番に (=均等に) 割り振る
                    int running = Trains.RUNNING.size();
                    int want = Math.min(600, Math.max(running, perFormation > 0 ? perFormation * running : riders));
                    FakePlayers.trimTo(want);
                    long addStart = System.nanoTime();
                    int before = FakePlayers.PLAYERS.size();
                    while (running > 0 && FakePlayers.PLAYERS.size() < want) {
                        EntityTrainBase head = Trains.RUNNING.get(FakePlayers.PLAYERS.size() % running).head;
                        if (!FakePlayers.addAt(world, head.posX, head.posY + 1.5D, head.posZ)) {
                            break;
                        }
                    }
                    FakePlayers.petWatchdog();
                    if (FakePlayers.PLAYERS.size() > before) {
                        say(sender, "added " + (FakePlayers.PLAYERS.size() - before) + " fake players in "
                                + (System.nanoTime() - addStart) / 1000000L + " ms");
                    }
                    int[] assigned = FakePlayers.assignRiders(Trains.RUNNING, want, LoadTestMod.tick);
                    int low = running > 0 ? assigned[0] / running : 0;
                    int high = running > 0 ? (assigned[0] + running - 1) / running : 0;
                    say(sender, "started " + count + " of " + LineMode.FORMATIONS.size() + " formations at " + kmh + " km/h on the existing track, "
                            + assigned[0] + " fake players riding (" + (low == high ? low + "" : low + "-" + high) + " per formation, "
                            + assigned[1] + " seated). trains turn back at the end of the track");
                    return;
                }
                Layout l = requireLayout();
                int count = Trains.start(world, l, (float) (kmh / 72.0D), LoadTestMod.tick);
                int[] assigned = FakePlayers.assignRiders(Trains.RUNNING, perFormation > 0 ? perFormation * count : riders, LoadTestMod.tick);
                say(sender, "started " + count + " formations at " + kmh + " km/h, " + assigned[0] + " fake players riding ("
                        + assigned[1] + " seated)");
                return;
            }
            case "stop": {
                Trains.stop();
                FakePlayers.assignRiders(Trains.RUNNING, 0, LoadTestMod.tick);
                say(sender, "stopped");
                return;
            }
            case "measure": {
                if (TickStats.isMeasuring()) {
                    say(sender, "already measuring");
                    return;
                }
                int seconds = args.length >= 2 ? parseIntBounded(sender, args[1], 1, 3600) : 60;
                String label = args.length >= 3 ? args[2] : "";
                TickStats.begin(seconds * 20, label);
                say(sender, "measuring " + (seconds * 20) + " ticks...");
                return;
            }
            case "sweep": {
                //伯方の上下線に沿ってチャンクを読み込み、残っている列車を数える。/rtmlt sweep kill で消す
                say(sender, HakataLine.sweep(world, args.length >= 2 && args[1].equals("kill")));
                return;
            }
            case "orphans": {
                //伯方の上下線のそばにある、親の車両がいない台車・部品を数える。/rtmlt orphans kill で消す
                final WorldServer w = world;
                boolean kill = args.length >= 2 && args[1].equals("kill");
                int[] n = LineMode.sweepOrphans(world, new java.util.function.Predicate<net.minecraft.entity.Entity>() {
                    @Override
                    public boolean test(net.minecraft.entity.Entity e) {
                        return HakataLine.nearPath(w, e.posX, e.posZ);
                    }
                }, kill);
                say(sender, (kill ? "removed " : "found ") + n[0] + " bogies and " + n[1] + " parts without a train near the Shinkaichi-Chiyoda tracks"
                        + (kill || n[0] + n[1] == 0 ? "" : ". /rtmlt orphans kill removes them"));
                return;
            }
            case "fasttracker": {
                //実験: チャンク送信時の「全エンティティ総なめ」をやめる版に切り替える。/rtmlt fasttracker on|off
                boolean on = args.length < 2 || !args[1].equals("off");
                try {
                    String r = FastTracker.install(world);
                    FastTracker.enabled = on;
                    say(sender, "fasttracker " + (on ? "on" : "off") + ": " + r);
                } catch (Exception e) {
                    LoadTestMod.LOG.error("[rtmlt] fasttracker failed", e);
                    say(sender, "fasttracker failed: " + e);
                }
                return;
            }
            case "fastwatch": {
                //実験: 「誰かが見ているチャンク」の一覧を、1 件消すのに全件たどらない入れ物に替える。/rtmlt fastwatch on|off
                boolean on = args.length < 2 || !args[1].equals("off");
                try {
                    say(sender, "fastwatch " + FastWatch.set(world, on));
                } catch (Exception e) {
                    LoadTestMod.LOG.error("[rtmlt] fastwatch failed", e);
                    say(sender, "fastwatch failed: " + e);
                }
                return;
            }
            case "notchtrace": {
                say(sender, HakataLine.startTrace(args.length > 1 ? Integer.parseInt(args[1]) : 40));
                return;
            }
            case "limits": {
                say(sender, HakataLine.limitsInfo());
                return;
            }
            case "dirs": {
                //読み込まれている編成のうち最初の数本について、各車両のモデル・向き (編成内の dir)・yaw を出す
                int shown = 0, reversedTail = 0, sameTail = 0;
                java.util.Set<Object> seen = new java.util.HashSet<>();
                for (Object o : world.loadedEntityList) {
                    if (!(o instanceof jp.ngt.rtm.entity.train.EntityTrainBase)) continue;
                    jp.ngt.rtm.entity.train.util.Formation f = ((jp.ngt.rtm.entity.train.EntityTrainBase) o).getFormation();
                    if (f == null || !seen.add(f)) continue;
                    StringBuilder sb = new StringBuilder("formation " + f.id + ":");
                    for (jp.ngt.rtm.entity.train.util.FormationEntry e : f.entries) {
                        if (e == null || e.train == null) { sb.append(" ?"); continue; }
                        sb.append(String.format(java.util.Locale.ROOT, " [%s dir=%d yaw=%.0f]", e.train.getModelName(), e.dir, e.train.rotationYaw));
                    }
                    jp.ngt.rtm.entity.train.util.FormationEntry last = f.entries[f.entries.length - 1];
                    if (last != null) {
                        if (last.dir == 1) ++reversedTail; else ++sameTail;
                    }
                    if (++shown <= 3) say(sender, sb.toString());
                }
                say(sender, "dirs: " + (reversedTail + sameTail) + " formations, last car reversed in " + reversedTail + ", same direction in " + sameTail);
                return;
            }
            case "nbtwatcher": {
                //追跡を始めた人にだけ車両のデータを送るか、元の全員へ送るか (比べる用)
                if (args.length > 1) {
                    jp.ngt.rtm.entity.vehicle.VehicleTrackerEntry.nbtToWatcherOnly = "on".equals(args[1]);
                }
                say(sender, "nbtwatcher: " + (jp.ngt.rtm.entity.vehicle.VehicleTrackerEntry.nbtToWatcherOnly ? "on" : "off"));
                return;
            }
            case "datamapskip": {
                //DataMap に同じ値を書いたとき送り直さないか (比べる用)
                if (args.length > 1) {
                    jp.ngt.rtm.modelpack.state.DataMap.skipSameValue = "on".equals(args[1]);
                }
                say(sender, "datamapskip: " + (jp.ngt.rtm.modelpack.state.DataMap.skipSameValue ? "on" : "off"));
                return;
            }
            case "signalfix": {
                //信号機の「同じ強さなら知らせ直さない」を入り切りする (比べる用)
                if (args.length > 1) {
                    jp.ngt.rtm.electric.TileEntitySignal.ONLY_ON_CHANGE = "on".equals(args[1]);
                }
                say(sender, "signalfix: " + (jp.ngt.rtm.electric.TileEntitySignal.ONLY_ON_CHANGE ? "on" : "off"));
                return;
            }
            case "blockupd": {
                //鯖がクライアントへ「ブロックが変わった」と知らせる回数を、種類ごとに数える (何も変えない)
                int seconds = args.length > 1 ? parseIntBounded(sender, args[1], 1, 600) : 10;
                BlockUpdates.start(seconds);
                say(sender, "blockupd: counting for " + seconds + " s");
                return;
            }
            case "phases": {
                //編成ごとに、各車両・台車が位置を送る tick の順番を並べる
                for (String line : Trace.phases(world)) {
                    say(sender, line);
                }
                return;
            }
            case "align": {
                //本体の「同じ編成の車両・台車は同じ tick に位置を送る」を入り切りする (比べる用)
                if (args.length >= 2) {
                    jp.ngt.rtm.entity.vehicle.VehicleTrackerEntry.alignFormationSend = args[1].equals("on");
                }
                say(sender, "align " + (jp.ngt.rtm.entity.vehicle.VehicleTrackerEntry.alignFormationSend ? "on" : "off"));
                return;
            }
            case "trackmask": {
                //本体の「追跡中かどうかを、まず目印のビットで確かめる」を入り切りする (比べる用)
                if (args.length >= 2) {
                    jp.ngt.rtm.entity.vehicle.VehicleTrackerEntry.trackingMaskFilter = args[1].equals("on");
                }
                say(sender, "trackmask " + (jp.ngt.rtm.entity.vehicle.VehicleTrackerEntry.trackingMaskFilter ? "on" : "off"));
                return;
            }
            case "adaptive": {
                //本体の「サーバーが遅れているときは車両の位置を送る間隔を詰める」を入り切りする (比べる用)
                if (args.length >= 2) {
                    jp.ngt.rtm.entity.vehicle.VehicleTrackerEntry.adaptiveSend = args[1].equals("on");
                }
                say(sender, "adaptive " + (jp.ngt.rtm.entity.vehicle.VehicleTrackerEntry.adaptiveSend ? "on" : "off"));
                return;
            }
            case "stops": {
                //伯方の上下線の試験列車を各駅に停める。/rtmlt stops [停車秒数=20 | off]
                if (args.length >= 2 && args[1].equals("off")) {
                    HakataLine.dwellTicks = 0;
                    say(sender, "stops off (" + HakataLine.stationStops + " stops so far)");
                    return;
                }
                try {
                    int sec = args.length >= 2 ? Integer.parseInt(args[1]) : 20;
                    String err = HakataLine.loadStations(world);
                    if (err != null) {
                        say(sender, "stops: " + err);
                        return;
                    }
                    HakataLine.dwellTicks = Math.max(1, Math.min(sec, 600)) * 20;
                    say(sender, "stops on: " + HakataLine.dwellTicks / 20 + " s at each station, " + HakataLine.stationsInfo() + ", " + HakataLine.stationStops + " stops so far");
                } catch (NumberFormatException e) {
                    say(sender, "usage: /rtmlt stops [seconds | off]");
                }
                return;
            }
            case "trace": {
                //クライアントに見える車間を調べる記録。/rtmlt trace [秒=20] [編成=0] [ラベル]
                try {
                    int sec = args.length >= 2 ? Integer.parseInt(args[1]) : 20;
                    int f = args.length >= 3 ? Integer.parseInt(args[2]) : 0;
                    String label = args.length >= 4 ? args[3] : "-";
                    say(sender, "trace: " + Trace.start(world, f, Math.min(sec, 300), label));
                } catch (NumberFormatException e) {
                    say(sender, "usage: /rtmlt trace [seconds] [formation] [label]");
                }
                return;
            }
            case "couple": {
                //連結の試験。/rtmlt couple [当てる速さ km/h=5] [両数=2] [走らせる速さ km/h=40] [線路上の位置 m=300] [ラベル]
                try {
                    float hit = args.length >= 2 ? Float.parseFloat(args[1]) : 5.0F;
                    int n = args.length >= 3 ? Integer.parseInt(args[2]) : 2;
                    float run = args.length >= 4 ? Float.parseFloat(args[3]) : 40.0F;
                    int site = args.length >= 5 ? Integer.parseInt(args[4]) : 300;
                    String label = args.length >= 6 ? args[5] : "-";
                    if (hit <= 0.0F || n < 1 || n > 6 || run <= 0.0F || site < 20) {
                        say(sender, "couple: bad arguments");
                        return;
                    }
                    say(sender, "couple: " + Couple.start(world, hit, n, run, site, label));
                } catch (NumberFormatException e) {
                    say(sender, "usage: /rtmlt couple [hit km/h] [cars] [run km/h] [site m] [label]");
                }
                return;
            }
            case "partial": {
                //一部の車両しか読み込まれていない編成 (WebCTC の編成一覧を失敗させる) を調べる／消す
                //  /rtmlt partial            一覧
                //  /rtmlt partial kill <ID>… その編成を消す
                if (args.length >= 3 && args[1].equals("kill")) {
                    for (int i = 2; i < args.length; ++i) {
                        try {
                            say(sender, "partial kill: " + Partial.kill(world, Long.parseLong(args[i])));
                        } catch (NumberFormatException e) {
                            say(sender, "partial kill: not a formation id: " + args[i]);
                        }
                    }
                } else {
                    for (String line : Partial.list()) {
                        say(sender, "partial: " + line);
                    }
                }
                return;
            }
            case "fastscript": {
                //実験: 車掌システム関数のプレイヤー探しを、全エンティティではなくプレイヤー一覧から行う版に替える。/rtmlt fastscript on|off
                boolean on = args.length < 2 || !args[1].equals("off");
                try {
                    say(sender, "fastscript " + FastScript.set(on));
                } catch (Exception e) {
                    LoadTestMod.LOG.error("[rtmlt] fastscript failed", e);
                    say(sender, "fastscript failed: " + e);
                }
                return;
            }
            case "dumpclass": {
                //調査用: 動いているサーバーのクラスを rtmloadtest-classes/ に書き出す。/rtmlt dumpclass <クラス名>...
                File dir = new File("rtmloadtest-classes");
                for (int i = 1; i < args.length; ++i) {
                    try {
                        say(sender, "dumpclass " + FastTracker.dumpClass(args[i], dir));
                    } catch (Exception e) {
                        say(sender, "dumpclass " + args[i] + " failed: " + e);
                    }
                }
                return;
            }
            case "profile": {
                //どこで時間を使っているかを調べる: /rtmlt profile [seconds] [label]
                if (Profiler.isRunning()) {
                    say(sender, "already profiling");
                    return;
                }
                int seconds = args.length >= 2 ? parseIntBounded(sender, args[1], 1, 600) : 30;
                String name = "rtmloadtest-profile" + (args.length >= 3 ? "-" + args[2].replaceAll("[^A-Za-z0-9_-]", "_") : "") + ".txt";
                Profiler.start(seconds, 2, new java.io.File(name));
                say(sender, "profiling the server thread for " + seconds + " seconds -> " + name);
                return;
            }
            case "status": {
                if (LineMode.active()) {
                    int cars = 0;
                    int loaded = 0;
                    for (List<LineMode.Car> f : LineMode.FORMATIONS) {
                        cars += f.size();
                    }
                    java.util.Set<java.util.UUID> ids = new java.util.HashSet<>();
                    for (Object o : world.loadedEntityList) {
                        if (o instanceof EntityTrainBase) {
                            ids.add(((EntityTrainBase) o).getUniqueID());
                        }
                    }
                    for (List<LineMode.Car> f : LineMode.FORMATIONS) {
                        for (LineMode.Car car : f) {
                            if (ids.contains(car.id)) {
                                ++loaded;
                            }
                        }
                    }
                    int moving = 0;
                    for (Trains.Running r : Trains.RUNNING) {
                        if (!r.head.isDead && Math.abs(r.head.getSpeed()) > 0.01F) {
                            ++moving;
                        }
                    }
                    say(sender, "existing-track mode: formations=" + LineMode.FORMATIONS.size() + " cars=" + cars + " (loaded " + loaded + ") moving=" + moving
                            + " running=" + Trains.RUNNING.size() + " fakePlayers=" + FakePlayers.PLAYERS.size() + " seated=" + FakePlayers.countSeated() + " perFormation=" + FakePlayers.ridersPerFormation()
                            + " loadedChunks=" + world.theChunkProviderServer.getLoadedChunkCount()
                            + " turnbacks=" + HakataLine.turnbacks + (HakataLine.dwellTicks > 0 ? " stops=" + HakataLine.stationStops + " (" + HakataLine.dwellTicks / 20 + "s, overruns " + HakataLine.overruns
                            + ", mean stop error " + String.format(java.util.Locale.ROOT, "%.2f", HakataLine.stopError / Math.max(1, HakataLine.stationStops)) + " blocks, held behind leader " + HakataLine.leaderStops + ") " : "") + " reverses=" + Trains.reverses + " restarts=" + Trains.restarts
                            + (Trains.reverses + Trains.restarts > 0 ? " (last at " + Trains.lastReverseAt + ")" : ""));
                    return;
                }
                Layout l = requireLayout();
                Map<Formation, List<EntityTrainBase>> map = Trains.findFormations(world, l);
                int cars = 0;
                int moving = 0;
                for (List<EntityTrainBase> list : map.values()) {
                    cars += list.size();
                    if (Math.abs(list.get(0).getSpeed()) > 0.01F) {
                        ++moving;
                    }
                }
                say(sender, "formations=" + map.size() + " cars=" + cars + " moving=" + moving + " running=" + Trains.RUNNING.size()
                        + " fakePlayers=" + FakePlayers.PLAYERS.size() + " seated=" + FakePlayers.countSeated() + " loadedChunks=" + world.theChunkProviderServer.getLoadedChunkCount());
                return;
            }
            case "cleanup": {
                boolean line = LineMode.active();
                Layout l = line ? null : requireLayout();
                if (LineMode.spawning) {
                    say(sender, "still placing trains");
                    return;
                }
                Trains.stop();
                FakePlayers.assignRiders(Trains.RUNNING, 0, LoadTestMod.tick);
                //車両を探すのにチャンクの読み込みが要るので、ダミーを外す前に消す
                int[] lineCounts = line ? LineMode.cleanup(world) : null;
                File playerDir = new File(world.getSaveHandler().getWorldDirectory(), "playerdata");
                List<File> dataFiles = new ArrayList<>();
                for (FakePlayers.Fake fake : FakePlayers.PLAYERS) {
                    dataFiles.add(new File(playerDir, fake.player.getUniqueID().toString() + ".dat"));
                }
                //ログアウト時にプレイヤーデータが書かれるので、その後で消す
                int players = FakePlayers.removeAll();
                int files = 0;
                for (File f : dataFiles) {
                    if (f.isFile() && f.delete()) {
                        ++files;
                    }
                }
                if (line) {
                    say(sender, "removed " + players + " fake players (" + files + " data files), " + lineCounts[0] + " cars placed by /rtmlt line"
                            + (lineCounts[1] > 0 ? " (" + lineCounts[1] + " cars were not found)" : "") + ". existing rails and trains are untouched");
                    return;
                }
                int[] counts = Tracks.cleanup(world, l);
                Layout.delete(world.getSaveHandler().getWorldDirectory());
                LoadTestMod.layout = null;
                say(sender, "removed " + players + " fake players (" + files + " data files), " + counts[1] + " cars, " + counts[0] + " rails");
                return;
            }
            default:
                throw new WrongUsageException(USAGE);
        }
    }
}
