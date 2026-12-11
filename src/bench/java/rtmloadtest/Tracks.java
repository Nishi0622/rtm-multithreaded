package rtmloadtest;

import jp.ngt.rtm.entity.train.EntityBogie;
import jp.ngt.rtm.entity.train.EntityTrainBase;
import jp.ngt.rtm.entity.train.parts.EntityVehiclePart;
import jp.ngt.rtm.item.ItemRail;
import jp.ngt.rtm.rail.BlockMarker;
import jp.ngt.rtm.rail.TileEntityLargeRailCore;
import jp.ngt.rtm.rail.util.RailPosition;
import jp.ngt.rtm.rail.util.RailProperty;
import net.minecraft.entity.Entity;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;

import java.util.ArrayList;
import java.util.List;

/**
 * 試験用レールの敷設と撤去
 */
public final class Tracks {
    private Tracks() {
    }

    /**
     * 範囲内に既にRTMのレールや車両があれば、その説明を返す (無ければnull)
     */
    public static String findExisting(WorldServer world, Layout l) {
        int[] counts = scan(world, l, null, null);
        if (counts[0] > 0 || counts[1] > 0) {
            return "rail cores=" + counts[0] + ", trains=" + counts[1];
        }
        return null;
    }

    /**
     * @return 敷設に失敗したレールの説明 (成功ならnull)
     */
    public static String build(WorldServer world, Layout l) {
        RailProperty prop = ItemRail.getDefaultProperty();
        int y = l.oy;
        for (int loop = 0; loop < l.loops; ++loop) {
            int x1 = l.loopX(loop);
            int x2 = l.loopX2(loop);
            int zTop = l.oz + l.straight;
            int k = l.k;
            List<RailPosition[]> rails = new ArrayList<>();
            for (int zs = l.oz; zs < zTop; zs += Layout.SEGMENT) {
                rails.add(pair(x1, y, zs, 0, x1, y, zs + Layout.SEGMENT - 1, 4));
                rails.add(pair(x2, y, zs, 0, x2, y, zs + Layout.SEGMENT - 1, 4));
            }
            rails.add(pair(x1, y, zTop, 0, x1 + k, y, zTop + k, 6));
            rails.add(pair(x1 + k + 1, y, zTop + k, 2, x2, y, zTop, 0));
            rails.add(pair(x2, y, l.oz - 1, 4, x1 + k + 1, y, l.oz - k - 1, 2));
            rails.add(pair(x1 + k, y, l.oz - k - 1, 6, x1, y, l.oz - 1, 4));

            for (RailPosition[] rp : rails) {
                List<RailPosition> list = new ArrayList<>();
                list.add(rp[0]);
                list.add(rp[1]);
                boolean ok;
                try {
                    //isCreative=false: 空気以外のブロックがあれば置かない
                    ok = BlockMarker.createRail(world, rp[0].blockX, rp[0].blockY, rp[0].blockZ, list, prop, true, false);
                } catch (RuntimeException e) {
                    LoadTestMod.LOG.error("createRail failed", e);
                    ok = false;
                }
                if (!ok) {
                    return "loop " + loop + " (" + rp[0].blockX + "," + rp[0].blockY + "," + rp[0].blockZ
                            + ")-(" + rp[1].blockX + "," + rp[1].blockY + "," + rp[1].blockZ + ")";
                }
            }
        }
        return null;
    }

    private static RailPosition[] pair(int xs, int ys, int zs, int ds, int xe, int ye, int ze, int de) {
        return new RailPosition[]{new RailPosition(xs, ys, zs, (byte) ds), new RailPosition(xe, ye, ze, (byte) de)};
    }

    /**
     * 範囲内の車両とレールを消す
     *
     * @return {レール(コア)の数, 車両の数}
     */
    public static int[] cleanup(WorldServer world, Layout l) {
        List<int[]> cores = new ArrayList<>();
        List<Entity> entities = new ArrayList<>();
        int[] counts = scan(world, l, cores, entities);
        for (Entity entity : entities) {
            entity.setDead();
        }
        for (int[] pos : cores) {
            TileEntity tile = world.getTileEntity(pos[0], pos[1], pos[2]);
            if (tile instanceof TileEntityLargeRailCore) {
                world.setBlockToAir(pos[0], pos[1], pos[2]);
            }
        }
        return counts;
    }

    /**
     * 範囲内のチャンクを読み込んで、レールのコアと車両を数える
     */
    private static int[] scan(WorldServer world, Layout l, List<int[]> cores, List<Entity> entities) {
        int coreCount = 0;
        int trainCount = 0;
        for (int cx = l.minX() >> 4; cx <= l.maxX() >> 4; ++cx) {
            for (int cz = l.minZ() >> 4; cz <= l.maxZ() >> 4; ++cz) {
                Chunk chunk = world.theChunkProviderServer.loadChunk(cx, cz);
                if (chunk == null) {
                    continue;
                }
                for (Object o : new ArrayList<Object>(chunk.chunkTileEntityMap.values())) {
                    if (o instanceof TileEntityLargeRailCore) {
                        TileEntity tile = (TileEntity) o;
                        if (l.contains(tile.xCoord, tile.yCoord, tile.zCoord)) {
                            ++coreCount;
                            if (cores != null) {
                                cores.add(new int[]{tile.xCoord, tile.yCoord, tile.zCoord});
                            }
                        }
                    }
                }
                for (List list : chunk.entityLists) {
                    for (Object o : new ArrayList<Object>(list)) {
                        Entity entity = (Entity) o;
                        if (!l.contains(entity.posX, entity.posY, entity.posZ)) {
                            continue;
                        }
                        if (entity instanceof EntityTrainBase) {
                            ++trainCount;
                        }
                        if (entities != null && (entity instanceof EntityTrainBase || entity instanceof EntityBogie || entity instanceof EntityVehiclePart)) {
                            entities.add(entity);
                        }
                    }
                }
            }
        }
        return new int[]{coreCount, trainCount};
    }
}
