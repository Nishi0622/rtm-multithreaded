package jp.ngt.rtm.entity.vehicle;

import cpw.mods.fml.common.network.internal.FMLNetworkHandler;
import cpw.mods.fml.relauncher.ReflectionHelper;
import jp.ngt.ngtlib.network.PacketNBT;
import jp.ngt.ngtlib.util.NGTUtil;
import jp.ngt.rtm.RTMCore;
import jp.ngt.rtm.entity.train.EntityBogie;
import jp.ngt.rtm.entity.train.EntityTrainBase;
import jp.ngt.rtm.entity.train.parts.EntityFloor;
import jp.ngt.rtm.entity.train.util.Formation;
import jp.ngt.rtm.entity.train.parts.EntityVehiclePart;
import jp.ngt.rtm.network.PacketVehicleMovement;
import net.minecraft.entity.DataWatcher;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityTracker;
import net.minecraft.entity.EntityTrackerEntry;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.MinecraftServer;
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
     * 追跡中のプレイヤーの目印を、念のため作り直す間隔(tick)
     */
    private static final int MASK_REBUILD_TICKS = 200;

    /**
     * 同じ編成の車両・台車の位置を、同じtickにそろえて送る (falseなら元の動き。比べるためのスイッチ)
     */
    public static volatile boolean alignFormationSend = true;
    /**
     * サーバーのtickが遅れているとき、車両の位置を送る間隔を詰める (falseなら常に決まった間隔。比べるためのスイッチ)
     */
    public static volatile boolean adaptiveSend = true;
    private static final double ADAPTIVE_SLACK_MS = 2.0D;
    /**
     * 「このプレイヤーは追跡中か」を、まず目印のビットで確かめる (falseなら毎回一覧を引く元の動き。比べるためのスイッチ)
     */
    public static volatile boolean trackingMaskFilter = true;
    /** 追跡を始めた人にだけ車両のデータを送る (falseで元の全員へ。-Dkaizpatch.trainNbtToWatcherOnly=false) */
    public static volatile boolean nbtToWatcherOnly = !"false".equals(System.getProperty("kaizpatch.trainNbtToWatcherOnly"));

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
    /**
     * この台車の車両 (位置を送るtickを編成でそろえるのに使う)
     */
    private EntityTrainBase bogieTrain;
    /**
     * trackingPlayersにいるプレイヤーの目印 (プレイヤーごとに64個のビットのどれか1つ) を重ねたもの。<br>
     * ビットが立っていなければ、そのプレイヤーは確実に追跡中でない。立っていても追跡中とは限らないので、そのときだけ一覧を引く。<br>
     * バニラのEntityTrackerは、動いたプレイヤー1人ごとに全エンティティのこの入れ物を呼ぶ。
     * ほとんどは「範囲外で、追跡もしていない」で終わるのに、そのたびに一覧 (HashSet) を引いていた。
     */
    private long trackingMask;
    /**
     * 見え始めた人へ車両のデータを送り直す予定 {プレイヤー, 送るtick}。<br>
     * クライアントは車両のデータ (PacketNBT) を通信の糸の上ですぐ処理し、その時に車両がまだいなければ捨てる。
     * 出現の合図 (スポーンパケット) はゲームの処理の番まで待たされるので、データが先に着くと捨てられて、車両のモデルが出ないままになる。
     * 元は誰かが見始めるたびに全員へ送っていたので後で埋まっていたが、見え始めた人にだけ送るなら、少し後にもう一度送る。
     */
    private final java.util.ArrayList<Object[]> nbtResend = new java.util.ArrayList<>(2);
    /** 送り直す tick (見え始めてから) */
    private static final int[] NBT_RESEND_TICKS = {10, 40};

    private static Field fieldTrackedEntities;
    private static Field fieldTrackedEntityIDs;
    private static boolean trackedEntityIDsUnavailable;

    public VehicleTrackerEntry(EntityTrackerEntry par1, Entity par2) {
        super(par1.myEntity, par1.blocksDistanceThreshold, par1.updateFrequency, false);
        this.trackingPlayers = par1.trackingPlayers;
        this.rebuildTrackingMask();
    }

    private static long maskBit(EntityPlayerMP player) {
        return 1L << (player.getEntityId() & 63);
    }

    private void resendNbt() {
        synchronized (this.nbtResend) {
            for (java.util.Iterator<Object[]> it = this.nbtResend.iterator(); it.hasNext(); ) {
                Object[] e = it.next();
                if (this.ticks < (Integer) e[1]) {
                    continue;
                }
                it.remove();
                EntityPlayerMP player = (EntityPlayerMP) e[0];
                //まだ見ている人にだけ (見なくなった人や抜けた人には送らない)
                if (!this.myEntity.isDead && this.trackingPlayers.contains(player) && player.playerNetServerHandler != null) {
                    PacketNBT.sendTo(this.myEntity, player);
                }
            }
        }
    }

    private void rebuildTrackingMask() {
        long mask = 0L;
        for (Object o : this.trackingPlayers) {
            mask |= maskBit((EntityPlayerMP) o);
        }
        this.trackingMask = mask;
    }

    /**
     * 追跡中かどうか。目印のビットが立っていないなら、一覧を引かずにfalse
     */
    private boolean isTracking(EntityPlayerMP player) {
        if (trackingMaskFilter && (this.trackingMask & maskBit(player)) == 0L) {
            return false;
        }
        return this.trackingPlayers.contains(player);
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

        //ほかのMODが一覧を直接書き換えても、10秒以内に目印を合わせ直す (エンティティごとにtickをずらす)
        if ((this.ticks + this.myEntity.getEntityId()) % MASK_REBUILD_TICKS == 0) {
            this.rebuildTrackingMask();
        }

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

        if (this.isSendTick())// || this.myEntity.getDataWatcher().hasChanges())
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

        if (!this.nbtResend.isEmpty()) {
            this.resendNbt();
        }

        ++this.ticks;
    }

    /**
     * 位置を送るtickかどうか。<br>
     * 元は車両ごとに「追跡を始めてから何tick目か」で決めていたので、同じ編成でも車両によって送るtickがずれていた。
     * クライアントは届いた位置へ3tickかけて寄せるだけなので、サーバーのtickが遅れると (20TPSを切ると)、
     * 送るtickのずれた隣どうしの車両が、交互に進んで見えて、連結面で食い込んだり離れたりする。<br>
     * 同じ編成の車両と台車は、同じtickに (=同じ瞬間の位置を) 送る。編成ごとにtickはずらして、負荷が1tickに固まらないようにする。
     */
    private boolean isSendTick() {
        if (alignFormationSend) {
            Entity entity = this.myEntity;
            boolean isTrain = entity instanceof EntityTrainBase;
            EntityTrainBase train = null;
            if (isTrain) {
                train = (EntityTrainBase) entity;
            } else if (entity instanceof EntityBogie) {
                //車両のいない台車は、毎tick探し直さない (getTrain()は見つからないとワールドを引き直す)
                train = this.bogieTrain;
                if (train == null || train.isDead) {
                    train = this.ticks % 20 == 0 ? ((EntityBogie) entity).getTrain() : null;
                    this.bogieTrain = train;
                }
            }
            if (train != null) {
                Formation formation = train.getFormation();
                MinecraftServer server = MinecraftServer.getServer();
                if (formation != null && server != null) {
                    int tick = server.getTickCounter();
                    if (isTrain && adaptiveSend) {
                        return isAdaptiveSendTick(formation, tick, this.updateFrequency);
                    }
                    //台車の位置はクライアントが車両の位置から決めるので、台車は決まった間隔のまま
                    return (tick + (formation.id & 0xFFFFL)) % this.updateFrequency == 0;
                }
            }
        }
        return this.ticks % this.updateFrequency == 0;
    }

    private static int clockTick = Integer.MIN_VALUE;
    private static long clockNanos;
    /**
     * サーバーの1tickの長さ(ms)。直近のtickをならした値
     */
    private static double tickMillis = 50.0D;

    /**
     * 車両の位置を送る間隔を、サーバーのtickの長さに合わせて決める。<br>
     * クライアントは位置を受け取ってから3tick (150ms) で寄せ終わるので、次の位置がそれより遅く届くと、車両がその間止まって見える。
     * 20TPSなら3tickごと (元と同じ) で間に合うが、tickが遅れているときは、次のtickまで待つと150msを超えそうなら今送る。
     * 編成の中では全車両が同じ答えになる (編成ごとに1tickに1回だけ決める)。
     */
    private static boolean isAdaptiveSendTick(Formation formation, int tick, int frequency) {
        if (tick != clockTick) {
            long now = System.nanoTime();
            if (clockTick != Integer.MIN_VALUE) {
                double dt = Math.min(500.0D, (double) (now - clockNanos) * 1.0E-6D);
                tickMillis += (dt - tickMillis) * 0.1D;
            }
            clockTick = tick;
            clockNanos = now;
        }

        if (formation.sendDecisionTick != tick) {
            formation.sendDecisionTick = tick;
            boolean send;
            if (!formation.sendInitialized) {
                //編成ごとに始めのtickをずらす
                formation.sendInitialized = true;
                formation.lastSendTick = tick - (int) ((formation.id & 0xFFFFL) % frequency);
                formation.lastSendNanos = clockNanos;
                send = false;
            } else {
                double elapsed = (double) (clockNanos - formation.lastSendNanos) * 1.0E-6D;
                send = tick - formation.lastSendTick >= frequency
                        || elapsed + tickMillis > (double) frequency * 50.0D + ADAPTIVE_SLACK_MS;
            }
            if (send) {
                formation.lastSendTick = tick;
                formation.lastSendNanos = clockNanos;
            }
            formation.sendNow = send;
        }
        return formation.sendNow;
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
            this.rebuildTrackingMask();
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
                if (!this.isTracking(par1) && (this.isPlayerWatchingThisChunk(par1) || this.myEntity.forceSpawn)) {
                    this.trackingPlayers.add(par1);
                    this.trackingMask |= maskBit(par1);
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
                        //見え始めた人にだけ車両のデータを送る
                        //(元は全員へ送っていて、誰かが列車を見始めるたびに、その列車が見えていない人にまで車両 1 両ぶんのデータが届いていた)
                        if (nbtToWatcherOnly) {
                            PacketNBT.sendTo(this.myEntity, par1);
                            synchronized (this.nbtResend) {
                                for (int t : NBT_RESEND_TICKS) {
                                    this.nbtResend.add(new Object[]{par1, this.ticks + t});
                                }
                            }
                        } else {
                            PacketNBT.sendToClient(this.myEntity);
                        }
                    }

                    ForgeEventFactory.onStartEntityTracking(this.myEntity, par1);
                }
            } else if (this.isTracking(par1)) {
                this.trackingPlayers.remove(par1);
                this.rebuildTrackingMask();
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
            this.rebuildTrackingMask();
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