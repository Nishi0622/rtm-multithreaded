package jp.ngt.rtm.entity.vehicle;

import cpw.mods.fml.common.network.internal.FMLNetworkHandler;
import cpw.mods.fml.relauncher.ReflectionHelper;
import jp.ngt.ngtlib.network.PacketNBT;
import jp.ngt.ngtlib.util.NGTUtil;
import jp.ngt.rtm.RTMCore;
import jp.ngt.rtm.entity.train.EntityBogie;
import jp.ngt.rtm.entity.train.EntityTrainBase;
import jp.ngt.rtm.entity.train.parts.EntityFloor;
import jp.ngt.rtm.entity.train.parts.EntityVehiclePart;
import jp.ngt.rtm.network.PacketVehicleMovement;
import net.minecraft.entity.DataWatcher;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityTracker;
import net.minecraft.entity.EntityTrackerEntry;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.Packet;
import net.minecraft.network.play.server.S12PacketEntityVelocity;
import net.minecraft.network.play.server.S1BPacketEntityAttach;
import net.minecraft.network.play.server.S18PacketEntityTeleport;
import net.minecraft.network.play.server.S1CPacketEntityMetadata;
import net.minecraft.util.IntHashMap;
import net.minecraft.util.MathHelper;
import net.minecraft.world.WorldServer;
import net.minecraftforge.event.ForgeEventFactory;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Set;

public class VehicleTrackerEntry extends EntityTrackerEntry {
    private double posX, posY, posZ;
    private boolean isDataInitialized;
    private Entity rider;
    private boolean ridingEntity;

    /**
     * プレイヤーの追跡開始を調べ直す移動距離の2乗 (バニラのEntityTrackerEntryと同じ4ブロック)
     */
    private static final double RECHECK_DISTANCE_SQ = 16.0D;
    /**
     * 位置が変わっていなくても、この間隔(tick)で1回は位置を送る
     */
    private static final int KEEPALIVE_TICKS = 100;

    /**
     * 最後に送った位置パケット
     */
    private PacketVehicleMovement lastSentMovement;
    private int lastSentTicks;
    private double lastSentMotionX, lastSentMotionY, lastSentMotionZ;
    /**
     * 新しく追跡を始めたプレイヤーがいるので、次は必ず送る
     */
    private boolean forceSendMovement = true;
    /**
     * 部品が車両に付いていたかどうか
     */
    private boolean partAttached;

    private static Field fieldTrackedEntities;
    private static Field fieldTrackedEntityIDs;
    private static boolean trackedEntityIDsUnavailable;

    public VehicleTrackerEntry(EntityTrackerEntry par1, Entity par2) {
        super(par1.myEntity, par1.blocksDistanceThreshold, par1.updateFrequency, false);
        this.trackingPlayers = par1.trackingPlayers;
    }

    @Override
    public boolean equals(Object par1) {
        return par1 instanceof EntityTrackerEntry && ((EntityTrackerEntry) par1).myEntity.getEntityId() == this.myEntity.getEntityId();
    }

    @Override
    public int hashCode() {
        return this.myEntity.getEntityId();
    }

    @Override
    public void sendLocationToAllClients(List par1) {
        this.playerEntitiesUpdated = false;

        //毎tick全プレイヤーを調べ直すと、走行中の車両数×人数だけ負荷になるので、ある程度動いてから
        if (!this.isDataInitialized || this.myEntity.getDistanceSq(this.posX, this.posY, this.posZ) > RECHECK_DISTANCE_SQ) {
            this.posX = this.myEntity.posX;
            this.posY = this.myEntity.posY;
            this.posZ = this.myEntity.posZ;
            this.isDataInitialized = true;
            this.playerEntitiesUpdated = true;
            this.sendEventsToPlayers(par1);
        }

        if (this.rider != this.myEntity.ridingEntity || this.myEntity.ridingEntity != null && this.ticks % 60 == 0) {
            this.rider = this.myEntity.ridingEntity;
            this.func_151259_a(new S1BPacketEntityAttach(0, this.myEntity, this.myEntity.ridingEntity));
        }

        if (this.ticks % this.updateFrequency == 0)// || this.myEntity.getDataWatcher().hasChanges())
        {
            if (this.myEntity.ridingEntity == null) {
                if (this.myEntity instanceof EntityTrainBase || this.myEntity instanceof EntityBogie) {
                    PacketVehicleMovement packet = new PacketVehicleMovement(this.myEntity);
                    this.lastScaledXPosition = packet.trainX;
                    this.lastScaledYPosition = packet.trainY;
                    this.lastScaledZPosition = packet.trainZ;
                    //this.lastYaw = packet.trainYaw;
                    //this.lastPitch = packet.trainPitch;
                    this.ridingEntity = false;
                    this.sendMovement(packet, false);
                } else if (this.myEntity instanceof EntityVehicle) {
                    PacketVehicleMovement packet = new PacketVehicleMovement(this.myEntity);
                    this.lastScaledXPosition = packet.trainX;
                    this.lastScaledYPosition = packet.trainY;
                    this.lastScaledZPosition = packet.trainZ;
                    this.motionX = this.myEntity.motionX;
                    this.motionY = this.myEntity.motionY;
                    this.motionZ = this.myEntity.motionZ;
                    boolean motionChanged = this.motionX != this.lastSentMotionX || this.motionY != this.lastSentMotionY || this.motionZ != this.lastSentMotionZ;
                    if (this.sendMovement(packet, motionChanged)) {
                        this.lastSentMotionX = this.motionX;
                        this.lastSentMotionY = this.motionY;
                        this.lastSentMotionZ = this.motionZ;
                        this.func_151259_a(new S12PacketEntityVelocity(this.myEntity.getEntityId(), this.motionX, this.motionY, this.motionZ));
                    }

                    /*this.lastScaledXPosition = i;
                    this.lastScaledYPosition = j;
                    this.lastScaledZPosition = k;
                    this.lastYaw = iYaw;
                    this.lastPitch = iPitch;*/
                    this.ridingEntity = false;
                } else if (this.myEntity instanceof EntityVehiclePart) {
                    this.updatePartLocation((EntityVehiclePart) this.myEntity);
                    this.ridingEntity = false;
                }
            } else {
                this.lastScaledXPosition = this.myEntity.myEntitySize.multiplyBy32AndRound(this.myEntity.posX);
                this.lastScaledYPosition = MathHelper.floor_double(this.myEntity.posY * 32.0D);
                this.lastScaledZPosition = this.myEntity.myEntitySize.multiplyBy32AndRound(this.myEntity.posZ);
                this.ridingEntity = true;
            }
        }

        if (this.myEntity.getDataWatcher().hasChanges()) {
            this.sendMetadataToAllAssociatedPlayers();
        }

        ++this.ticks;
    }

    /**
     * 位置パケットを、この車両を追跡中(=クライアント側に車両が存在する)のプレイヤーにだけ送る。<br>
     * 以前はサーバーの全プレイヤーへ、止まっていても毎回送っていた。<br>
     * 前回送った内容から変わっていなければ送らない (一定間隔で念のため送り直す)。
     *
     * @return 送ったらtrue
     */
    private boolean sendMovement(PacketVehicleMovement packet, boolean changed) {
        boolean send = changed || this.forceSendMovement
                || this.lastSentMovement == null
                || !packet.isSameMovement(this.lastSentMovement)
                || this.ticks - this.lastSentTicks >= KEEPALIVE_TICKS;
        if (!send) {
            return false;
        }

        this.lastSentMovement = packet;
        this.lastSentTicks = this.ticks;
        this.forceSendMovement = false;
        if (!this.trackingPlayers.isEmpty()) {
            this.func_151259_a(RTMCore.NETWORK_WRAPPER.getPacketFrom(packet));
        }
        return true;
    }

    /**
     * 車両に付いている部品(座席など)の位置は、クライアントが車両の位置から毎tick計算するので送らない。<br>
     * (以前は走行中、全座席が3tickごとに移動パケットを送り、クライアントはそれを捨てていた)<br>
     * 車両に付いていない部品だけ、動いたときに位置を送る。
     */
    private void updatePartLocation(EntityVehiclePart part) {
        int x = part.myEntitySize.multiplyBy32AndRound(part.posX);
        int y = MathHelper.floor_double(part.posY * 32.0D);
        int z = part.myEntitySize.multiplyBy32AndRound(part.posZ);
        int yaw = MathHelper.floor_float(part.rotationYaw * 256.0F / 360.0F);
        int pitch = MathHelper.floor_float(part.rotationPitch * 256.0F / 360.0F);
        boolean moved = x != this.lastScaledXPosition || y != this.lastScaledYPosition || z != this.lastScaledZPosition
                || yaw != this.lastYaw || pitch != this.lastPitch;
        this.lastScaledXPosition = x;
        this.lastScaledYPosition = y;
        this.lastScaledZPosition = z;
        this.lastYaw = yaw;
        this.lastPitch = pitch;

        boolean attached = part.isAttachedToVehicle();
        if (attached) {
            this.partAttached = true;
            return;
        }

        //車両から外れた直後と、外れている間に動いたとき
        if (moved || this.partAttached || this.forceSendMovement) {
            this.partAttached = false;
            this.forceSendMovement = false;
            this.func_151259_a(new S18PacketEntityTeleport(part.getEntityId(), x, y, z, (byte) yaw, (byte) pitch));
        }
    }

    /**
     * DataWatcherの同期
     */
    private void sendMetadataToAllAssociatedPlayers() {
        DataWatcher datawatcher = this.myEntity.getDataWatcher();

        if (datawatcher.hasChanges()) {
            this.func_151261_b(new S1CPacketEntityMetadata(this.myEntity.getEntityId(), datawatcher, false));
        }
    }

    @Override
    public void informAllAssociatedPlayersOfItemDestruction() {
        for (Object trackingPlayer : this.trackingPlayers) {
            EntityPlayerMP player = (EntityPlayerMP) trackingPlayer;
            player.func_152339_d(this.myEntity);
        }
    }

    @Override
    public void removeFromWatchingList(EntityPlayerMP player) {
        if (this.trackingPlayers.contains(player)) {
            player.func_152339_d(this.myEntity);
            this.trackingPlayers.remove(player);
        }
    }

    /**
     * if the player is more than the distance threshold (typically 64) then the player is removed instead
     */
    @Override
    public void tryStartWachingThis(EntityPlayerMP par1) {
        if (par1 != this.myEntity) {
            double d0 = par1.posX - (double) (this.lastScaledXPosition >> 5);// /32
            double d1 = par1.posZ - (double) (this.lastScaledZPosition >> 5);

            if (d0 >= (double) (-this.blocksDistanceThreshold) && d0 <= (double) this.blocksDistanceThreshold && d1 >= (double) (-this.blocksDistanceThreshold) && d1 <= (double) this.blocksDistanceThreshold) {
                if (!this.trackingPlayers.contains(par1) && (this.isPlayerWatchingThisChunk(par1) || this.myEntity.forceSpawn)) {
                    this.trackingPlayers.add(par1);
                    this.forceSendMovement = true;//スポーンパケットにはロールや速度が入らないので、次の周期で必ず送る
                    Packet packet = FMLNetworkHandler.getEntitySpawningPacket(this.myEntity);
                    par1.playerNetServerHandler.sendPacket(packet);

                    if (!this.myEntity.getDataWatcher().getIsBlank()) {
                        par1.playerNetServerHandler.sendPacket(new S1CPacketEntityMetadata(this.myEntity.getEntityId(), this.myEntity.getDataWatcher(), true));
                    }

                    this.motionX = this.myEntity.motionX;
                    this.motionY = this.myEntity.motionY;
                    this.motionZ = this.myEntity.motionZ;

                    int posX = MathHelper.floor_double(this.myEntity.posX * 32.0D);
                    int posY = MathHelper.floor_double(this.myEntity.posY * 32.0D);
                    int posZ = MathHelper.floor_double(this.myEntity.posZ * 32.0D);
                    if (posX != this.lastScaledXPosition || posY != this.lastScaledYPosition || posZ != this.lastScaledZPosition) {
                        FMLNetworkHandler.makeEntitySpawnAdjustment(this.myEntity, par1, this.lastScaledXPosition, this.lastScaledYPosition, this.lastScaledZPosition);
                    }
                    if (this.myEntity.ridingEntity != null) {
                        par1.playerNetServerHandler.sendPacket(new S1BPacketEntityAttach(0, this.myEntity, this.myEntity.ridingEntity));
                    }

                    if (this.myEntity instanceof EntityTrainBase) {
                        PacketNBT.sendToClient(this.myEntity);
                    }

                    ForgeEventFactory.onStartEntityTracking(this.myEntity, par1);
                }
            } else if (this.trackingPlayers.contains(par1)) {
                this.trackingPlayers.remove(par1);
                par1.func_152339_d(this.myEntity);
                ForgeEventFactory.onStopEntityTracking(myEntity, par1);
            }
        }
    }

    private boolean isPlayerWatchingThisChunk(EntityPlayerMP par1) {
        return par1.getServerForPlayer().getPlayerManager().isPlayerWatchingChunk(par1, this.myEntity.chunkCoordX, this.myEntity.chunkCoordZ);
    }

    @Override
    public void sendEventsToPlayers(List list) {
        for (Object o : list) {
            this.tryStartWachingThis((EntityPlayerMP) o);
        }
    }

    @Override
    public void removePlayerFromTracker(EntityPlayerMP player) {
        if (this.trackingPlayers.contains(player)) {
            this.trackingPlayers.remove(player);
            player.func_152339_d(this.myEntity);
        }
    }

    /**
     * @param par1 EntityVehicleBase or EntityBogie or EntityFloor
     */
    public static boolean trackingVehicle(Entity par1) {
        if (!(par1 instanceof EntityVehicleBase || par1 instanceof EntityBogie || par1 instanceof EntityFloor)) {
            return false;
        }

        if (par1.worldObj instanceof WorldServer) {
            EntityTracker tracker = ((WorldServer) par1.worldObj).getEntityTracker();
            Set trackedEntities = getTrackedEntities(tracker);
            if (trackedEntities != null) {
                EntityTrackerEntry trackerEntry = findVanillaEntry(tracker, trackedEntities, par1);

                if (trackerEntry != null) {
                    trackedEntities.remove(trackerEntry);
                    VehicleTrackerEntry tte = new VehicleTrackerEntry(trackerEntry, par1);
                    trackedEntities.add(tte);
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * まだVehicleTrackerEntryに置き換えていない、元のEntityTrackerEntryを探す
     */
    private static EntityTrackerEntry findVanillaEntry(EntityTracker tracker, Set trackedEntities, Entity par1) {
        //ID表から直接引く (全Entityを毎回なめると、Entity数の2乗の負荷になる)
        IntHashMap ids = getTrackedEntityIDs(tracker);
        if (ids != null) {
            Object obj = ids.lookup(par1.getEntityId());
            if (obj instanceof EntityTrackerEntry) {
                EntityTrackerEntry entry = (EntityTrackerEntry) obj;
                if (entry.myEntity == par1 && !(entry instanceof VehicleTrackerEntry)) {
                    return entry;
                }
            }
            return null;
        }

        for (Object trackedEntity : trackedEntities) {
            EntityTrackerEntry entry = (EntityTrackerEntry) trackedEntity;
            if (entry != null && entry.myEntity == par1) {
                return (entry instanceof VehicleTrackerEntry) ? null : entry;
            }
        }
        return null;
    }

    protected static Set getTrackedEntities(EntityTracker tracker) {
        try {
            if (fieldTrackedEntities == null) {
                fieldTrackedEntities = ReflectionHelper.findField(EntityTracker.class, "trackedEntities", "field_72793_b");
            }
            return (Set) fieldTrackedEntities.get(tracker);
        } catch (Exception e) {
            return (Set) NGTUtil.getField(EntityTracker.class, tracker, new String[]{"trackedEntities", "field_72793_b"});
        }
    }

    private static IntHashMap getTrackedEntityIDs(EntityTracker tracker) {
        if (trackedEntityIDsUnavailable) {
            return null;
        }
        try {
            if (fieldTrackedEntityIDs == null) {
                fieldTrackedEntityIDs = ReflectionHelper.findField(EntityTracker.class, "trackedEntityIDs", "field_72794_c");
            }
            return (IntHashMap) fieldTrackedEntityIDs.get(tracker);
        } catch (Exception e) {
            trackedEntityIDsUnavailable = true;
            return null;
        }
    }
}