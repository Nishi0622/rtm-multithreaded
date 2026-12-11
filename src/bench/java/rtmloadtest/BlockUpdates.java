package rtmloadtest;

import net.minecraft.block.Block;
import net.minecraft.server.management.PlayerManager;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.ChunkCoordIntPair;
import net.minecraft.world.WorldServer;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 調べる用: 鯖が「このブロックが変わった」とクライアントへ知らせる (= クライアントで地形の描き直しが起きる) 回数を、
 * ブロック・装置の種類ごとに数える。tick の終わりに PlayerManager の送信待ちの一覧を覗くだけで、何も変えない。
 * /rtmlt blockupd <秒>
 */
final class BlockUpdates {
    private BlockUpdates() {
    }

    private static int remaining;
    private static int ticks;
    private static final Map<String, int[]> COUNTS = new HashMap<>();
    private static final Map<String, String> WHERE = new HashMap<>();
    private static int fullChunks;
    private static int watchedByReal;

    private static Field toUpdate, instTiles, instLocs, instChunk, instPlayers;

    static void start(int seconds) {
        COUNTS.clear();
        WHERE.clear();
        fullChunks = 0;
        watchedByReal = 0;
        ticks = 0;
        remaining = seconds * 20;
    }

    static boolean active() {
        return remaining > 0;
    }

    private static Field field(Class<?> c, String srg, String mcp) throws NoSuchFieldException {
        Field f;
        try {
            f = c.getDeclaredField(srg);
        } catch (NoSuchFieldException e) {
            f = c.getDeclaredField(mcp);
        }
        f.setAccessible(true);
        return f;
    }

    /** tick の終わりに呼ぶ。数え終わったら結果の行を返す */
    static List<String> onTickEnd(WorldServer world) {
        if (remaining <= 0) {
            return null;
        }
        try {
            PlayerManager pm = world.getPlayerManager();
            if (toUpdate == null) {
                toUpdate = field(PlayerManager.class, "field_72697_d", "playerInstancesToUpdate");
            }
            Collection<?> list = (Collection<?>) toUpdate.get(pm);
            for (Object inst : new ArrayList<Object>(list)) {
                if (instTiles == null) {
                    Class<?> ic = inst.getClass();
                    while (ic != null && !ic.getName().contains("PlayerInstance")) {
                        ic = ic.getSuperclass();
                    }
                    if (ic == null) {
                        ic = inst.getClass();
                    }
                    instTiles = field(ic, "field_73262_e", "numberOfTilesToUpdate");
                    instLocs = field(ic, "field_151254_d", "locationOfBlockChange");
                    instChunk = field(ic, "field_73264_c", "chunkLocation");
                    instPlayers = field(ic, "field_73263_b", "playersWatchingChunk");
                }
                int n = instTiles.getInt(inst);
                ChunkCoordIntPair cc = (ChunkCoordIntPair) instChunk.get(inst);
                boolean real = false;
                for (Object p : (Collection<?>) instPlayers.get(inst)) {
                    if (!FakePlayers.isFake(p)) {
                        real = true;
                        break;
                    }
                }
                if (real) {
                    ++watchedByReal;
                }
                if (n >= 64) {
                    ++fullChunks;
                    continue;
                }
                short[] locs = (short[]) instLocs.get(inst);
                for (int i = 0; i < n && i < locs.length; ++i) {
                    int x = cc.chunkXPos * 16 + (locs[i] >> 12 & 15);
                    int z = cc.chunkZPos * 16 + (locs[i] >> 8 & 15);
                    int y = locs[i] & 255;
                    Block block = world.getBlock(x, y, z);
                    TileEntity te = world.getTileEntity(x, y, z);
                    String model = te instanceof jp.ngt.rtm.modelpack.IModelSelector ? " " + ((jp.ngt.rtm.modelpack.IModelSelector) te).getModelName() : "";
                    String key = (te != null ? te.getClass().getSimpleName() : block.getClass().getSimpleName()) + model
                            + (real ? " [seen]" : "");
                    int[] c = COUNTS.get(key);
                    if (c == null) {
                        COUNTS.put(key, c = new int[1]);
                        WHERE.put(key, x + " " + y + " " + z);
                    }
                    ++c[0];
                }
            }
        } catch (Exception e) {
            remaining = 0;
            List<String> err = new ArrayList<>();
            err.add("blockupd failed: " + e);
            return err;
        }
        ++ticks;
        if (--remaining > 0) {
            return null;
        }
        List<String> out = new ArrayList<>();
        out.add(String.format("blockupd: %d ticks, whole-chunk resends %d, chunk entries seen by a real player %d", ticks, fullChunks, watchedByReal));
        List<Map.Entry<String, int[]>> rows = new ArrayList<>(COUNTS.entrySet());
        rows.sort((a, b) -> b.getValue()[0] - a.getValue()[0]);
        for (int i = 0; i < rows.size() && i < 20; ++i) {
            Map.Entry<String, int[]> e = rows.get(i);
            out.add(String.format("  %6d (%.1f/s) %s  e.g. %s", e.getValue()[0], e.getValue()[0] * 20.0 / ticks, e.getKey(), WHERE.get(e.getKey())));
        }
        return out;
    }
}
