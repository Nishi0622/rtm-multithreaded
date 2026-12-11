package rtmloadtest;

import net.minecraft.server.management.PlayerManager;
import net.minecraft.world.WorldServer;

import java.lang.reflect.Field;
import java.util.AbstractQueue;
import java.util.Collections;
import java.util.Iterator;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * 実験用: PlayerManager は「誰かが見ているチャンク」の一覧 (伯方では約 5 万件) を持っていて、
 * チャンクを見ている人がいなくなるたびに、その一覧を先頭から順にたどって 1 件消す
 * (Mohist では ConcurrentLinkedQueue.remove)。列車が走ると毎 tick 100 件ほど消えるので重い。
 * ここでは一覧を「すぐ引ける集合」に差し替えて、効き目を測り比べる。
 * /rtmlt fastwatch on|off
 */
final class FastWatch {
    private FastWatch() {
    }

    /** 追加・削除がすぐ終わる Queue。並び順は持たない (一覧は全件を回す用途にしか使われていない)。 */
    static final class SetQueue extends AbstractQueue<Object> {
        private final Set<Object> set = Collections.newSetFromMap(new ConcurrentHashMap<Object, Boolean>(1 << 16));

        @Override
        public boolean offer(Object o) {
            this.set.add(o);
            return true;
        }

        @Override
        public boolean add(Object o) {
            this.set.add(o);
            return true;
        }

        @Override
        public boolean remove(Object o) {
            return this.set.remove(o);
        }

        @Override
        public boolean contains(Object o) {
            return this.set.contains(o);
        }

        @Override
        public Iterator<Object> iterator() {
            return this.set.iterator();
        }

        @Override
        public int size() {
            return this.set.size();
        }

        @Override
        public boolean isEmpty() {
            return this.set.isEmpty();
        }

        @Override
        public void clear() {
            this.set.clear();
        }

        @Override
        public Object poll() {
            Iterator<Object> it = this.set.iterator();
            if (!it.hasNext()) {
                return null;
            }
            Object o = it.next();
            it.remove();
            return o;
        }

        @Override
        public Object peek() {
            Iterator<Object> it = this.set.iterator();
            return it.hasNext() ? it.next() : null;
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    static String set(WorldServer world, boolean on) throws Exception {
        PlayerManager pm = world.getPlayerManager();
        Field f;
        try {
            f = PlayerManager.class.getDeclaredField("field_111193_e");
        } catch (NoSuchFieldException e) {
            f = PlayerManager.class.getDeclaredField("playerInstanceList");
        }
        f.setAccessible(true);
        Object old = f.get(pm);
        if (!Queue.class.isAssignableFrom(f.getType())) {
            return "not changed: the list is declared as " + f.getType().getName() + " (" + old.getClass().getName() + ")";
        }
        if ((old instanceof SetQueue) == on) {
            return "already " + (on ? "on" : "off") + " (" + ((Queue) old).size() + " watched chunks)";
        }
        Queue fresh = on ? new SetQueue() : new ConcurrentLinkedQueue();
        fresh.addAll((Queue) old);
        f.set(pm, fresh);
        return (on ? "on" : "off") + ": " + fresh.size() + " watched chunks, was " + old.getClass().getSimpleName()
                + ", manager is " + pm.getClass().getName();
    }
}
