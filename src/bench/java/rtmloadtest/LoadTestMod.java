package rtmloadtest;

import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.Mod;
import cpw.mods.fml.common.event.FMLServerStartingEvent;
import cpw.mods.fml.common.event.FMLServerStoppingEvent;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.ChatComponentText;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * RTMの負荷試験用MOD (サーバーにだけ入れる。クライアントには不要)<br>
 * コンソールかOPから /rtmlt で、周回レール・編成・ダミープレイヤーを用意して tick 時間を測る。
 */
@Mod(modid = LoadTestMod.MODID, name = "RTM Load Test", version = "0.1", acceptableRemoteVersions = "*", dependencies = "required-after:RTM")
public final class LoadTestMod {
    public static final String MODID = "rtmloadtest";
    public static final Logger LOG = LogManager.getLogger("rtmloadtest");

    private static final class Task {
        final int due;
        final Runnable run;

        Task(int due, Runnable run) {
            this.due = due;
            this.run = run;
        }
    }

    private static final List<Task> TASKS = new ArrayList<>();
    static int tick;
    static Layout layout;

    @Mod.EventHandler
    public void serverStarting(FMLServerStartingEvent event) {
        layout = Layout.load(event.getServer().worldServerForDimension(0).getSaveHandler().getWorldDirectory());
        LineMode.load(event.getServer().worldServerForDimension(0).getSaveHandler().getWorldDirectory());
        event.registerServerCommand(new LoadTestCommand());
        String exclusions = loaderExclusions();
        if (exclusions.contains("com.mojang.")) {
            LOG.info("[rtmlt] loader exclusions: " + exclusions);
        } else {
            LOG.error("[rtmlt] loader exclusion \"com.mojang.\" is missing: " + exclusions
                    + " (loading a player head or a login will crash the server. restart it)");
        }
        FMLCommonHandler.instance().bus().register(this);
    }

    @Mod.EventHandler
    public void serverStopping(FMLServerStoppingEvent event) {
        //ダミープレイヤーを残したまま止めると、次の起動時に関係ないが、保存処理で例外を出さないよう外しておく
        Trains.RUNNING.clear();
        if (!LineMode.FORMATIONS.isEmpty()) {
            LineMode.save(MinecraftServer.getServer().worldServerForDimension(0));
        }
        FakePlayers.removeAll();
    }

    /**
     * LaunchClassLoader の除外リスト。Forge が入れる "com.mojang." が無いと authlib のクラスが二重に読まれる
     */
    @SuppressWarnings("unchecked")
    static String loaderExclusions() {
        try {
            java.lang.reflect.Field field = net.minecraft.launchwrapper.LaunchClassLoader.class.getDeclaredField("classLoaderExceptions");
            field.setAccessible(true);
            List<String> list = new ArrayList<>((java.util.Set<String>) field.get(net.minecraft.launchwrapper.Launch.classLoader));
            java.util.Collections.sort(list);
            return list.size() + " " + list;
        } catch (Exception e) {
            return "unknown (" + e + ")";
        }
    }

    public static void schedule(int delay, Runnable run) {
        TASKS.add(new Task(tick + delay, run));
    }

    public static void broadcast(String message) {
        LOG.info("[rtmlt] " + message);
        for (String line : message.split("\\r?\\n")) {
            MinecraftServer.getServer().getConfigurationManager().sendChatMsg(new ChatComponentText("[rtmlt] " + line));
        }
    }

    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase == TickEvent.Phase.START) {
            ++tick;
            if (!TASKS.isEmpty()) {
                List<Task> due = new ArrayList<>();
                for (Iterator<Task> it = TASKS.iterator(); it.hasNext(); ) {
                    Task task = it.next();
                    if (task.due <= tick) {
                        it.remove();
                        due.add(task);
                    }
                }
                for (Task task : due) {
                    try {
                        task.run.run();
                    } catch (RuntimeException e) {
                        LOG.error("[rtmlt] task failed", e);
                    }
                }
            }
            //計測に含めるため、開始時刻はこの後で取る
            TickStats.onTickStart();
            Trains.onTick(tick);
            FakePlayers.onTick(tick);
            LineMode.onTick(MinecraftServer.getServer().worldServerForDimension(0), tick);
        } else {
            String nt = HakataLine.onTickEnd();
            if (nt != null) {
                LOG.info("[rtmlt] " + nt);
            }
            if (BlockUpdates.active()) {
                List<String> lines = BlockUpdates.onTickEnd(MinecraftServer.getServer().worldServerForDimension(0));
                if (lines != null) {
                    broadcast(String.join(System.lineSeparator(), lines));
                }
            }
            String report = TickStats.onTickEnd(MinecraftServer.getServer().worldServerForDimension(0), layout);
            if (report != null) {
                broadcast(report);
            }
        }
    }
}
