package jp.ngt.rtm.world;

import com.google.common.collect.LinkedListMultimap;
import com.google.common.collect.ListMultimap;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import jp.ngt.ngtlib.io.NGTLog;
import jp.ngt.rtm.RTMCore;
import net.minecraft.entity.Entity;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.ChunkCoordIntPair;
import net.minecraft.world.World;
import net.minecraftforge.common.ForgeChunkManager;
import net.minecraftforge.common.ForgeChunkManager.*;
import net.minecraftforge.event.entity.EntityEvent.EnteringChunk;

import java.util.Collection;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Set;

public class RTMChunkManager implements LoadingCallback, OrderedLoadingCallback, PlayerOrderedLoadingCallback {
    public static final RTMChunkManager INSTANCE = new RTMChunkManager();

    private RTMChunkManager() {
    }

    @SubscribeEvent
    public void entityEnteredChunk(EnteringChunk event) {
        if (event.entity instanceof IChunkLoader) {
            IChunkLoader loader = (IChunkLoader) event.entity;
            if (loader.isChunkLoaderEnable()) {
                loader.forceChunkLoading(event.newChunkX, event.newChunkZ);
            }
        }
    }

    /**
     * 指定範囲のChunkCoordIntPairを新たに取得
     */
    public void getChunksAround(Set<ChunkCoordIntPair> set, int xChunk, int zChunk, int radius) {
        set.clear();
        for (int xx = xChunk - radius; xx <= xChunk + radius; xx++) {
            for (int zz = zChunk - radius; zz <= zChunk + radius; zz++) {
                set.add(new ChunkCoordIntPair(xx, zz));
            }
        }
    }

    /**
     * chunks を順に、最後に myChunk を強制読み込みにする。<br>
     * ForgeChunkManager.forceChunk は既に登録済みのチャンクでも、呼ぶたびにワールド全体の
     * 強制読み込み表を作り直す。毎tick呼ばれるので、呼んでも結果が変わらないときは何もしない。
     */
    public static void forceChunks(Ticket ticket, Collection<ChunkCoordIntPair> chunks, ChunkCoordIntPair myChunk) {
        if (ticket == null) {
            return;
        }

        if (isForcedChunksUpToDate(ticket.getChunkList(), ticket.getChunkListDepth(), chunks, myChunk)) {
            return;
        }

        for (ChunkCoordIntPair chunk : chunks) {
            ForgeChunkManager.forceChunk(ticket, chunk);
        }
        ForgeChunkManager.forceChunk(ticket, myChunk);
    }

    /**
     * forceChunk を同じ順で呼んだ結果を計算し、今のチケットの中身と同じなら true<br>
     * (チケットの中身は登録順に並び、上限 depth を超えると古い順に外される)
     *
     * @param current チケットに今入っているチャンク (登録順)
     */
    public static boolean isForcedChunksUpToDate(Collection<ChunkCoordIntPair> current, int depth, Collection<ChunkCoordIntPair> chunks, ChunkCoordIntPair myChunk) {
        if (!current.contains(myChunk)) {
            return false;
        }

        LinkedHashSet<ChunkCoordIntPair> result = new LinkedHashSet<>(current);
        for (ChunkCoordIntPair chunk : chunks) {
            addWithDepth(result, chunk, depth);
        }
        addWithDepth(result, myChunk, depth);

        if (result.size() != current.size()) {
            return false;
        }
        Iterator<ChunkCoordIntPair> it0 = current.iterator();
        Iterator<ChunkCoordIntPair> it1 = result.iterator();
        while (it0.hasNext()) {
            if (!it0.next().equals(it1.next())) {
                return false;
            }
        }
        return true;
    }

    private static void addWithDepth(LinkedHashSet<ChunkCoordIntPair> set, ChunkCoordIntPair chunk, int depth) {
        if (set.add(chunk) && depth > 0 && set.size() > depth) {
            Iterator<ChunkCoordIntPair> it = set.iterator();
            it.next();
            it.remove();
        }
    }

    public Ticket getNewTicket(World world, Type type) {
        return ForgeChunkManager.requestTicket(RTMCore.instance, world, type);
    }

    @Override
    public List<Ticket> ticketsLoaded(List<Ticket> tickets, World world, int maxTicketCount) {
        Set<Ticket> set = new HashSet<>();
        tickets.forEach(ticket -> {
            if (ticket.getEntity() instanceof IChunkLoader) {
                set.add(ticket);
                return;
            }
            NBTTagCompound nbt = ticket.getModData();
            if (nbt.hasKey("TYPE")) {
                set.add(ticket);
            }
        });
        return new LinkedList<>(set);
    }

    @Override
    public void ticketsLoaded(List<Ticket> tickets, World world) {
        for (Ticket ticket : tickets) {
            IChunkLoader loader = null;
            if (ticket.getEntity() instanceof IChunkLoader) {
                Entity entity = ticket.getEntity();
                loader = (IChunkLoader) entity;
                NGTLog.debug("[RTM] Chunk loader found at " + entity.posX + ", " + entity.posY + ", " + entity.posZ);
            } else if (ticket.getModData().hasKey("TYPE")) {
                TileEntity tile = getTileEntity(world, ticket);
                if (tile instanceof IChunkLoader) {
                    loader = (IChunkLoader) tile;
                    NGTLog.debug("[RTM] Chunk loader found at " + tile.xCoord + ", " + tile.yCoord + ", " + tile.zCoord);
                }
            }

            if (loader != null) {
                loader.setChunkTicket(ticket);
                loader.forceChunkLoading();
            }
        }
    }

    @Override
    public ListMultimap<String, Ticket> playerTicketsLoaded(ListMultimap<String, Ticket> tickets, World world) {
        return LinkedListMultimap.create();
    }

    public static void writeData(Ticket ticket, TileEntity tile) {
        NBTTagCompound nbt = ticket.getModData();
        nbt.setString("TYPE", "TileEntity");
        nbt.setInteger("BlockX", tile.xCoord);
        nbt.setInteger("BlockY", tile.yCoord);
        nbt.setInteger("BlockZ", tile.zCoord);
    }

    public static TileEntity getTileEntity(World world, Ticket ticket) {
        NBTTagCompound nbt = ticket.getModData();
        int x = nbt.getInteger("BlockX");
        int y = nbt.getInteger("BlockY");
        int z = nbt.getInteger("BlockZ");
        return world.getTileEntity(x, y, z);
    }
}