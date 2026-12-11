package rtmloadtest;

import java.io.File;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * サーバースレッドのスタックを数ミリ秒おきに覗いて、どこで時間を使っているかを集計する。<br>
 * 結果は「呼び出しの列;…;一番内側 回数」の形 (折りたたみ形式) でファイルに書く。集計は外のスクリプトで行う。
 */
final class Profiler {
    private static volatile boolean running;

    private Profiler() {
    }

    static boolean isRunning() {
        return running;
    }

    /**
     * サーバースレッドから呼ぶこと (呼んだスレッドを覗く)
     */
    static void start(final int seconds, final int intervalMs, final File out) {
        final Thread target = Thread.currentThread();
        running = true;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                Map<String, int[]> stacks = new HashMap<>();
                int samples = 0;
                long end = System.nanoTime() + seconds * 1000000000L;
                StringBuilder sb = new StringBuilder(4096);
                try {
                    while (System.nanoTime() < end) {
                        StackTraceElement[] st = target.getStackTrace();
                        if (st.length > 0) {
                            sb.setLength(0);
                            for (int i = st.length - 1; i >= 0; --i) {
                                sb.append(st[i].getClassName()).append('.').append(st[i].getMethodName());
                                if (i > 0) {
                                    sb.append(';');
                                }
                            }
                            String key = sb.toString();
                            int[] n = stacks.get(key);
                            if (n == null) {
                                stacks.put(key, new int[]{1});
                            } else {
                                ++n[0];
                            }
                            ++samples;
                        }
                        Thread.sleep(intervalMs);
                    }
                    try (Writer w = new OutputStreamWriter(new FileOutputStream(out), StandardCharsets.UTF_8)) {
                        for (Map.Entry<String, int[]> e : stacks.entrySet()) {
                            w.write(e.getKey());
                            w.write(' ');
                            w.write(Integer.toString(e.getValue()[0]));
                            w.write('\n');
                        }
                    }
                    LoadTestMod.LOG.info("[rtmlt] profile done: " + samples + " samples, " + stacks.size() + " stacks -> " + out.getName());
                } catch (InterruptedException | IOException | RuntimeException e) {
                    LoadTestMod.LOG.error("[rtmlt] profile failed", e);
                } finally {
                    running = false;
                }
            }
        }, "rtmlt-profiler");
        t.setDaemon(true);
        t.start();
    }
}
