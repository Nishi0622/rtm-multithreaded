package rtmloadtest;

import cpw.mods.fml.common.network.internal.FMLProxyPacket;
import jp.ngt.rtm.entity.train.EntityBogie;
import jp.ngt.rtm.entity.train.EntityTrainBase;
import jp.ngt.rtm.entity.train.parts.EntityVehiclePart;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.Packet;
import net.minecraft.world.WorldServer;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * tick時間と、ダミープレイヤー宛てのパケット数の記録
 */
public final class TickStats {
    private static final File RESULT_FILE = new File("rtmloadtest-results.txt");

    private static final Map<String, LongAdder> PACKETS = new ConcurrentHashMap<>();
    private static volatile boolean counting;

    private static long tickStart;
    private static long[] samples;
    private static int sampleCount;
    private static long measureStartNano;
    private static String label = "";

    private TickStats() {
    }

    public static void countPacket(Packet packet) {
        if (!counting) {
            return;
        }
        String name;
        if (packet instanceof FMLProxyPacket) {
            name = "FML:" + ((FMLProxyPacket) packet).channel();
        } else {
            name = packet.getClass().getName();
            name = name.substring(name.lastIndexOf('.') + 1);
        }
        LongAdder adder = PACKETS.get(name);
        if (adder == null) {
            LongAdder created = new LongAdder();
            adder = PACKETS.putIfAbsent(name, created);
            if (adder == null) {
                adder = created;
            }
        }
        adder.increment();
    }

    public static boolean isMeasuring() {
        return samples != null;
    }

    public static void begin(int ticks, String name) {
        PACKETS.clear();
        sampleCount = 0;
        label = name;
        measureStartNano = System.nanoTime();
        samples = new long[ticks];
        counting = true;
    }

    public static void onTickStart() {
        tickStart = System.nanoTime();
    }

    /**
     * @return 計測が終わったときの結果 (それ以外はnull)
     */
    public static String onTickEnd(WorldServer world, Layout layout) {
        long[] buf = samples;
        if (buf == null) {
            return null;
        }
        buf[sampleCount++] = System.nanoTime() - tickStart;
        if (sampleCount < buf.length) {
            return null;
        }
        counting = false;
        samples = null;
        String report = report(buf, world, layout);
        try (Writer w = new OutputStreamWriter(new FileOutputStream(RESULT_FILE, true), StandardCharsets.UTF_8)) {
            w.write(report);
            w.write(System.lineSeparator());
        } catch (IOException e) {
            LoadTestMod.LOG.error("[rtmlt] failed to write result", e);
        }
        return report;
    }

    private static String report(long[] buf, WorldServer world, Layout layout) {
        int n = buf.length;
        double wall = (System.nanoTime() - measureStartNano) / 1.0E9D;
        long[] sorted = buf.clone();
        Arrays.sort(sorted);
        double sum = 0.0D;
        int over50 = 0;
        for (long v : buf) {
            sum += v;
            if (v > 50000000L) {
                ++over50;
            }
        }

        int trains = 0, bogies = 0, parts = 0, moving = 0;
        double speedSum = 0.0D;
        for (Object o : world.loadedEntityList) {
            if (o instanceof EntityTrainBase) {
                EntityTrainBase train = (EntityTrainBase) o;
                if (layout != null && !layout.contains(train.posX, train.posY, train.posZ)) {
                    continue;
                }
                ++trains;
                float speed = Math.abs(train.getSpeed());
                if (speed > 0.01F) {
                    ++moving;
                    speedSum += speed;
                }
            } else if (o instanceof EntityBogie) {
                ++bogies;
            } else if (o instanceof EntityVehiclePart) {
                ++parts;
            }
        }
        int fake = 0, real = 0;
        for (Object o : world.playerEntities) {
            if (o instanceof EntityPlayerMP) {
                if (((EntityPlayerMP) o).getCommandSenderName().startsWith(FakePlayers.NAME_PREFIX)) {
                    ++fake;
                } else {
                    ++real;
                }
            }
        }

        StringBuilder sb = new StringBuilder();
        String nl = System.lineSeparator();
        sb.append("=== rtmloadtest ").append(label).append("  ").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date())).append(nl);
        sb.append(String.format(Locale.ROOT, "ticks=%d wall=%.1fs -> %.2f TPS (target 20)%n", n, wall, Math.min(20.0D, n / wall)));
        sb.append(String.format(Locale.ROOT, "tick ms: mean=%.2f median=%.2f p95=%.2f p99=%.2f max=%.2f  over50ms=%d%n",
                sum / n / 1.0E6D, sorted[n / 2] / 1.0E6D, sorted[(int) (n * 0.95D)] / 1.0E6D,
                sorted[Math.min(n - 1, (int) (n * 0.99D))] / 1.0E6D, sorted[n - 1] / 1.0E6D, over50));
        sb.append(String.format(Locale.ROOT, "trains=%d (moving=%d, avg %.0f km/h) bogies=%d parts=%d  players: fake=%d real=%d  loaded chunks=%d entities=%d%n",
                trains, moving, moving == 0 ? 0.0D : speedSum / moving * 72.0D, bogies, parts, fake, real,
                world.theChunkProviderServer.getLoadedChunkCount(), world.loadedEntityList.size()));

        List<Map.Entry<String, LongAdder>> list = new ArrayList<>(PACKETS.entrySet());
        Collections.sort(list, new Comparator<Map.Entry<String, LongAdder>>() {
            @Override
            public int compare(Map.Entry<String, LongAdder> a, Map.Entry<String, LongAdder> b) {
                return Long.compare(b.getValue().sum(), a.getValue().sum());
            }
        });
        long total = 0L;
        for (Map.Entry<String, LongAdder> e : list) {
            total += e.getValue().sum();
        }
        sb.append(String.format(Locale.ROOT, "packets to fake players: %.1f /tick (total %d)%n", (double) total / n, total));
        for (int i = 0; i < Math.min(10, list.size()); ++i) {
            Map.Entry<String, LongAdder> e = list.get(i);
            sb.append(String.format(Locale.ROOT, "  %-44s %10.1f /tick%n", e.getKey(), (double) e.getValue().sum() / n));
        }
        return sb.toString();
    }
}
