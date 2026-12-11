package rtmloadtest;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Properties;

/**
 * 試験用の周回レールの配置。<br>
 * 1周 = +z向きの直線A → 右回りの曲線2つ → -z向きの直線B → 曲線2つ。x方向に loops 個並べる。
 */
public final class Layout {
    private static final String FILE_NAME = "rtmloadtest.properties";

    /**
     * 直線1本あたりのレールの長さ
     */
    public static final int SEGMENT = 64;

    public int ox, oy, oz;
    public int loops = 5;
    /**
     * 直線の長さ (SEGMENTの倍数)
     */
    public int straight = 512;
    /**
     * 曲線の半径 - 0.5
     */
    public int k = 64;
    /**
     * 隣の周回との間隔
     */
    public int spacing = 2 * 64 + 1 + 16;

    public int loopX(int loop) {
        return this.ox + loop * this.spacing;
    }

    public int loopX2(int loop) {
        return this.loopX(loop) + 2 * this.k + 1;
    }

    public double centerX(int loop) {
        return this.loopX(loop) + this.k + 1.0D;
    }

    public double centerZ() {
        return this.oz + this.straight * 0.5D;
    }

    public int minX() {
        return this.ox - 12;
    }

    public int maxX() {
        return this.loopX2(this.loops - 1) + 12;
    }

    public int minZ() {
        return this.oz - this.k - 12;
    }

    public int maxZ() {
        return this.oz + this.straight + this.k + 12;
    }

    public boolean contains(double x, double y, double z) {
        return x >= this.minX() && x <= this.maxX() + 1 && z >= this.minZ() && z <= this.maxZ() + 1
                && y >= this.oy - 4 && y <= this.oy + 12;
    }

    /**
     * 位置から、どの周回の上にいるか
     */
    public int loopAt(double x) {
        int loop = (int) Math.floor((x - (this.ox - this.spacing * 0.5D + this.k)) / this.spacing);
        return Math.max(0, Math.min(this.loops - 1, loop));
    }

    /**
     * その位置での進行方向 (右回り) {x, z}
     */
    public double[] tangent(double x, double z) {
        int loop = this.loopAt(x);
        double rx = x - this.centerX(loop);
        double rz = z - this.centerZ();
        //直線部では中心からの向きより、どちら側の直線かで決める
        if (z >= this.oz && z <= this.oz + this.straight) {
            return new double[]{0.0D, rx < 0.0D ? 1.0D : -1.0D};
        }
        double len = Math.sqrt(rx * rx + rz * rz);
        if (len < 1.0E-6D) {
            return new double[]{0.0D, 1.0D};
        }
        return new double[]{rz / len, -rx / len};
    }

    /**
     * @param dir ワールドのフォルダー (配置はワールドごと)
     */
    public void save(File dir) throws IOException {
        Properties p = new Properties();
        p.setProperty("ox", String.valueOf(this.ox));
        p.setProperty("oy", String.valueOf(this.oy));
        p.setProperty("oz", String.valueOf(this.oz));
        p.setProperty("loops", String.valueOf(this.loops));
        p.setProperty("straight", String.valueOf(this.straight));
        p.setProperty("k", String.valueOf(this.k));
        p.setProperty("spacing", String.valueOf(this.spacing));
        try (OutputStream os = new FileOutputStream(new File(dir, FILE_NAME))) {
            p.store(os, "RTM load test layout");
        }
    }

    public static Layout load(File dir) {
        File file = new File(dir, FILE_NAME);
        if (!file.isFile()) {
            return null;
        }
        Properties p = new Properties();
        try (InputStream is = new FileInputStream(file)) {
            p.load(is);
            Layout l = new Layout();
            l.ox = Integer.parseInt(p.getProperty("ox"));
            l.oy = Integer.parseInt(p.getProperty("oy"));
            l.oz = Integer.parseInt(p.getProperty("oz"));
            l.loops = Integer.parseInt(p.getProperty("loops"));
            l.straight = Integer.parseInt(p.getProperty("straight"));
            l.k = Integer.parseInt(p.getProperty("k"));
            l.spacing = Integer.parseInt(p.getProperty("spacing"));
            return l;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    public static void delete(File dir) {
        new File(dir, FILE_NAME).delete();
    }
}
