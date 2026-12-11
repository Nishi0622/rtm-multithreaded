package rtmloadtest;

import com.mojang.authlib.GameProfile;
import cpw.mods.fml.common.network.handshake.NetworkDispatcher;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.concurrent.GenericFutureListener;
import jp.ngt.rtm.entity.train.EntityTrainBase;
import jp.ngt.rtm.entity.train.parts.EntityFloor;
import jp.ngt.rtm.entity.vehicle.EntityVehicleBase;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.NetHandlerPlayServer;
import net.minecraft.network.NetworkManager;
import net.minecraft.network.Packet;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.management.ItemInWorldManager;
import net.minecraft.server.management.ServerConfigurationManager;
import net.minecraft.util.ChatComponentText;
import net.minecraft.util.IChatComponent;
import net.minecraft.world.WorldServer;
import net.minecraft.world.WorldSettings;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 通信相手のいないプレイヤー。<br>
 * サーバーからは普通のプレイヤーに見えるので、チャンクの読み込み・Entityの追跡・パケットの生成が
 * 人数分行われる。送られたパケットは数えて捨てる。
 */
public final class FakePlayers {
    public static final String NAME_PREFIX = "LT_";

    public static final class Fake {
        public final EntityPlayerMP player;
        /**
         * この車両に付いて動く (nullなら立ったまま)
         */
        public EntityTrainBase follow;
        /**
         * 次に座席を探すtick
         */
        int nextSeatTry;

        Fake(EntityPlayerMP player) {
            this.player = player;
        }
    }

    public static final List<Fake> PLAYERS = new ArrayList<>();

    private FakePlayers() {
    }

    /** 負荷試験のダミーか (名前で見分ける) */
    static boolean isFake(Object player) {
        return player instanceof EntityPlayerMP && ((EntityPlayerMP) player).getCommandSenderName().startsWith(NAME_PREFIX);
    }

    /**
     * 受け取ったパケットを数えて捨てるNetworkManager
     */
    public static final class SinkNetworkManager extends NetworkManager {
        private final SocketAddress address;
        private volatile boolean open = true;

        public SinkNetworkManager(int index) {
            super(false);
            this.address = new InetSocketAddress("127.0.0.1", 40000 + (index % 20000));
        }

        @Override
        public void scheduleOutboundPacket(Packet packet, GenericFutureListener... listeners) {
            TickStats.countPacket(packet);
        }

        @Override
        public void processReceivedPackets() {
        }

        @Override
        public SocketAddress getSocketAddress() {
            return this.address;
        }

        @Override
        public boolean isChannelOpen() {
            return this.open;
        }

        @Override
        public void closeChannel(IChatComponent message) {
            this.open = false;
        }

        @Override
        public void disableAutoRead() {
        }
    }

    public static UUID uuidOf(String name) {
        return UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 線路脇に count 人を立たせる
     *
     * @return 追加できた人数
     */
    public static int add(WorldServer world, Layout l, int count) {
        MinecraftServer server = MinecraftServer.getServer();
        ServerConfigurationManager scm = server.getConfigurationManager();
        int perLoop = (count + l.loops - 1) / l.loops;
        int perSide = Math.max(1, (perLoop + 1) / 2);
        int added = 0;
        for (int n = 0; n < count; ++n) {
            int loop = n % l.loops;
            int q = n / l.loops;
            int side = q % 2;
            double frac = (q / 2 + 0.5D) / perSide;
            double x = (side == 0 ? l.loopX(loop) - 3 : l.loopX2(loop) + 4) + 0.5D;
            double y = l.oy + 1.0D;
            double z = l.oz + l.straight * frac;
            if (!addAt(world, x, y, z)) {
                break;
            }
            ++added;
        }
        return added;
    }

    /**
     * 指定の場所に1人立たせる
     */
    private static java.lang.reflect.Method watchdogTick;
    private static boolean watchdogMissing;

    /**
     * Spigot の監視スレッドに「まだ動いている」と知らせる。
     * ダミーをまとめて足す 1 tick が長くなると (ログイン時の送信が 1 人あたり 1 秒かかることがある)、
     * 90 秒で「固まった」と見なされてサーバーごと止められるため。
     */
    static void petWatchdog() {
        if (watchdogMissing) {
            return;
        }
        try {
            if (watchdogTick == null) {
                watchdogTick = Class.forName("org.spigotmc.WatchdogThread").getMethod("tick");
            }
            watchdogTick.invoke(null);
        } catch (Throwable t) {
            watchdogMissing = true;
        }
    }

    public static boolean addAt(WorldServer world, double x, double y, double z) {
        petWatchdog();
        MinecraftServer server = MinecraftServer.getServer();
        ServerConfigurationManager scm = server.getConfigurationManager();
        int index = PLAYERS.size();
        String name = NAME_PREFIX + (index < 10 ? "0" : "") + index;
        try {
            GameProfile profile = new GameProfile(uuidOf(name), name);
            EntityPlayerMP player = new EntityPlayerMP(server, world, profile, new ItemInWorldManager(world));
            player.setLocationAndAngles(x, y, z, 0.0F, 0.0F);
            SinkNetworkManager nm = new SinkNetworkManager(index);
            //channelActiveが呼ばれ、NetworkManagerにチャンネルが入る
            new EmbeddedChannel(nm);
            NetworkDispatcher.allocAndSet(nm, scm);
            NetHandlerPlayServer handler = new NetHandlerPlayServer(server, nm, player);
            scm.initializeConnectionToPlayer(nm, player, handler);
            player.theItemInWorldManager.setGameType(WorldSettings.GameType.CREATIVE);
            player.capabilities.disableDamage = true;
            player.capabilities.isFlying = true;
            handler.setPlayerLocation(x, y, z, 0.0F, 0.0F);
            scm.updatePlayerPertinentChunks(player);
            PLAYERS.add(new Fake(player));
            return true;
        } catch (Throwable t) {
            LoadTestMod.LOG.error("[rtmlt] failed to add fake player " + name, t);
            return false;
        }
    }

    /**
     * 先頭から riders 人を編成に割り振り、車両の座席に座らせる。<br>
     * 空いた座席が無い人は、車両に付いて動くだけになる。
     *
     * @return {乗せた人数, そのうち座席に座れた人数}
     */
    public static int[] assignRiders(List<Trains.Running> running, int riders, int tick) {
        int assigned = 0;
        int seated = 0;
        Map<EntityVehicleBase, List<EntityFloor>> seats = null;
        for (int i = 0; i < PLAYERS.size(); ++i) {
            Fake fake = PLAYERS.get(i);
            if (i < riders && !running.isEmpty()) {
                Trains.Running r = running.get(i % running.size());
                fake.follow = r.cars.get(Math.min(r.cars.size() - 1, (i / running.size()) % r.cars.size()));
                ++assigned;
                if (seats == null) {
                    seats = collectSeats(fake.follow);
                }
                fake.nextSeatTry = tick + 20;
                if (sit(fake, seats)) {
                    ++seated;
                }
            } else {
                fake.follow = null;
                if (fake.player.ridingEntity != null) {
                    fake.player.mountEntity(null);
                }
            }
        }
        return new int[]{assigned, seated};
    }

    /**
     * 車両ごとの、人が座れる座席 (運転席以外の部品)
     */
    private static Map<EntityVehicleBase, List<EntityFloor>> collectSeats(Entity any) {
        Map<EntityVehicleBase, List<EntityFloor>> map = new IdentityHashMap<>();
        for (Object o : any.worldObj.loadedEntityList) {
            if (o instanceof EntityFloor) {
                EntityFloor floor = (EntityFloor) o;
                EntityVehicleBase vehicle = floor.getVehicle();
                //種類0は立つための床で、乗れない
                if (floor.isDead || vehicle == null || floor.getSeatType() == 0) {
                    continue;
                }
                List<EntityFloor> list = map.get(vehicle);
                if (list == null) {
                    list = new ArrayList<>();
                    map.put(vehicle, list);
                }
                list.add(floor);
            }
        }
        return map;
    }

    /**
     * 割り当てられた車両の空いた座席に座らせる。満席なら同じ編成の他の車両を探す。
     */
    private static boolean sit(Fake fake, Map<EntityVehicleBase, List<EntityFloor>> seats) {
        EntityPlayerMP player = fake.player;
        if (player.ridingEntity != null) {
            player.mountEntity(null);
        }
        //運転士のいない編成なら運転台 (制御車そのもの) に乗る。
        //パックによっては、どの車両にも直接人が乗っていないまま走ると、デッドマン装置として毎 tick 非常ブレーキを入れる (HC13000 の pck_DSD)
        for (Trains.Running r : Trains.RUNNING) {
            if (r.formation == fake.follow.getFormation()) {
                if (!r.head.isDead && r.head.riddenByEntity == null) {
                    player.mountEntity(r.head);
                    if (player.ridingEntity == r.head) {
                        return true;
                    }
                }
                break;
            }
        }
        EntityFloor seat = freeSeat(seats.get(fake.follow));
        if (seat == null && fake.follow.getFormation() != null) {
            for (Trains.Running r : Trains.RUNNING) {
                if (r.formation == fake.follow.getFormation()) {
                    for (EntityTrainBase car : r.cars) {
                        seat = freeSeat(seats.get(car));
                        if (seat != null) {
                            break;
                        }
                    }
                    break;
                }
            }
        }
        if (seat == null) {
            return false;
        }
        player.mountEntity(seat);
        return player.ridingEntity == seat;
    }

    private static EntityFloor freeSeat(List<EntityFloor> list) {
        if (list == null) {
            return null;
        }
        EntityFloor standing = null;
        for (EntityFloor floor : list) {
            if (floor.isDead || floor.riddenByEntity != null) {
                continue;
            }
            if (floor.shouldRiderSit()) {
                return floor;
            }
            if (standing == null) {
                standing = floor;
            }
        }
        return standing;
    }

    /**
     * 編成ごとの乗車人数の「最少-最多」(そろっていれば1つの数)
     */
    public static String ridersPerFormation() {
        if (Trains.RUNNING.isEmpty()) {
            return "-";
        }
        int min = Integer.MAX_VALUE;
        int max = 0;
        for (Trains.Running r : Trains.RUNNING) {
            int n = 0;
            for (Fake fake : PLAYERS) {
                if (fake.follow != null && r.cars.contains(fake.follow)) {
                    ++n;
                }
            }
            min = Math.min(min, n);
            max = Math.max(max, n);
        }
        return min == max ? Integer.toString(min) : min + "-" + max;
    }

    public static int countSeated() {
        int n = 0;
        for (Fake fake : PLAYERS) {
            if (fake.player.ridingEntity instanceof EntityFloor || fake.player.ridingEntity instanceof EntityTrainBase) {
                ++n;
            }
        }
        return n;
    }

    public static void onTick(int tick) {
        if (PLAYERS.isEmpty()) {
            return;
        }
        ServerConfigurationManager scm = MinecraftServer.getServer().getConfigurationManager();
        Map<EntityVehicleBase, List<EntityFloor>> seats = null;
        for (Fake fake : PLAYERS) {
            EntityPlayerMP player = fake.player;
            if (player.isDead) {
                continue;
            }
            EntityTrainBase car = fake.follow;
            if (car != null && !car.isDead) {
                Entity seat = player.ridingEntity;
                if (seat != null && (seat.isDead || seat.riddenByEntity != player)) {
                    //車両の読み込み直しで座席が作り直された
                    player.mountEntity(null);
                    seat = null;
                }
                if (seat == null && tick >= fake.nextSeatTry) {
                    fake.nextSeatTry = tick + 40;
                    if (seats == null) {
                        seats = collectSeats(car);
                    }
                    if (sit(fake, seats)) {
                        seat = player.ridingEntity;
                    }
                }
                //クライアントが移動パケットを送ってきたときと同じ処理
                if (seat != null) {
                    seat.updateRiderPosition();
                } else {
                    player.setPosition(car.posX, car.posY + 1.0D, car.posZ);
                }
                scm.updatePlayerPertinentChunks(player);
            }
        }
    }

    /**
     * 後ろから外して keep 人にする
     */
    public static void trimTo(int keep) {
        while (PLAYERS.size() > Math.max(0, keep)) {
            Fake fake = PLAYERS.remove(PLAYERS.size() - 1);
            try {
                if (fake.player.ridingEntity != null) {
                    fake.player.mountEntity(null);
                }
                fake.player.playerNetServerHandler.onDisconnect(new ChatComponentText("load test end"));
            } catch (Throwable t) {
                LoadTestMod.LOG.error("[rtmlt] failed to remove fake player", t);
            }
        }
    }

    public static int removeAll() {
        int removed = 0;
        for (Fake fake : PLAYERS) {
            try {
                //乗ったまま抜けると、バニラは乗り物(座席)ごとワールドから外してしまう
                if (fake.player.ridingEntity != null) {
                    fake.player.mountEntity(null);
                }
                fake.player.playerNetServerHandler.onDisconnect(new ChatComponentText("load test end"));
                ++removed;
            } catch (Throwable t) {
                LoadTestMod.LOG.error("[rtmlt] failed to remove fake player", t);
            }
        }
        PLAYERS.clear();
        return removed;
    }
}
