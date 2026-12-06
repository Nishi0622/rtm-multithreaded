package jp.ngt.ngtlib.math;

/**
 * 線の上に等間隔に並んだ点 (index) の中から、目標に一番合う点を探す。<br>
 * 全点を順に調べたときと必ず同じindexを返す。<br>
 * 「隣り合う点どうしはstep以上離れない」ことを使い、今の最良値より良くなり得ない範囲を飛ばすだけなので、
 * 結果は変わらない。
 */
public final class NearestPointSearch {
    /**
     * これより点が少なければ普通に全点を調べる
     */
    private static final int MIN_COUNT = 48;
    private static final int COARSE_PROBES = 16;
    private static final int FINE_DIVISION = 8;
    /**
     * stepの計算誤差の余裕
     */
    private static final double STEP_MARGIN = 1.000001D;

    public interface Sampler {
        /**
         * indexの点を out に入れる (out.y = X座標, out.x = Z座標)
         */
        void sample(int index, LinePoint out);
    }

    private NearestPointSearch() {
    }

    /**
     * indexMin～indexMaxの点のうち、|点(out.y, py, out.x)と(fx, fy, fz)の距離の2乗 - targetSq| が最小の点を返す。<br>
     * 同じ値の点が複数あれば小さいindex。1つも有効な点がなければdefaultIndex。
     *
     * @param step 隣り合うindexの点どうしの距離の上限。不明(NaN, 0以下, 無限大)なら全点を調べる
     * @param buf  作業用
     */
    public static int search(Sampler sampler, int indexMin, int indexMax,
                             double fx, double fy, double fz, double py, double targetSq,
                             int defaultIndex, double step, LinePoint buf) {
        if (indexMax < indexMin) {
            return defaultIndex;
        }

        double dy = fy - py;
        double dySq = dy * dy;
        double best = Double.MAX_VALUE;
        int bestIndex = defaultIndex;
        boolean found = false;

        int count = indexMax - indexMin + 1;
        boolean prune = count >= MIN_COUNT && step > 0.0D && step < Double.MAX_VALUE;
        if (!prune) {
            for (int i = indexMin; i <= indexMax; ++i) {
                sampler.sample(i, buf);
                double dx = fx - buf.y;
                double dz = fz - buf.x;
                double value = Math.abs(dx * dx + dySq + dz * dz - targetSq);
                if (value < best) {
                    best = value;
                    bestIndex = i;
                }
            }
            return bestIndex;
        }

        //1) 粗く調べて、だいたいの最良値を先に得る (良い値が先に分かるほど後で飛ばせる)
        int coarse = Math.max(1, count / COARSE_PROBES);
        for (int i = indexMin; i <= indexMax; i += coarse) {
            sampler.sample(i, buf);
            double dx = fx - buf.y;
            double dz = fz - buf.x;
            double value = Math.abs(dx * dx + dySq + dz * dz - targetSq);
            if (value < best || (found && value == best && i < bestIndex)) {
                best = value;
                bestIndex = i;
                found = true;
            }
        }

        //2) その周りを少し細かく
        if (found) {
            int fine = Math.max(1, coarse / FINE_DIVISION);
            int from = Math.max(indexMin, bestIndex - coarse);
            int to = Math.min(indexMax, bestIndex + coarse);
            for (int i = from; i <= to; i += fine) {
                sampler.sample(i, buf);
                double dx = fx - buf.y;
                double dz = fz - buf.x;
                double value = Math.abs(dx * dx + dySq + dz * dz - targetSq);
                if (value < best || (value == best && i < bestIndex)) {
                    best = value;
                    bestIndex = i;
                }
            }
        }

        //3) 端から順に。今の最良値より良くなり得ない範囲は飛ばす
        double stepSafe = step * STEP_MARGIN;
        int i = indexMin;
        while (true) {
            sampler.sample(i, buf);
            double dx = fx - buf.y;
            double dz = fz - buf.x;
            double lenSq = dx * dx + dySq + dz * dz;
            double value = Math.abs(lenSq - targetSq);
            if (value < best || (found && value == best && i < bestIndex)) {
                best = value;
                bestIndex = i;
                found = true;
            }

            int skip = 0;
            if (found) {
                //n個先の点までの距離は、今の距離から n*step 以上は変わらない
                double distance = Math.sqrt(lenSq);
                double outer = Math.sqrt(targetSq + best);
                if (distance > outer) {
                    skip = toSkip((distance - outer) / stepSafe);
                } else {
                    double innerSq = targetSq - best;
                    if (innerSq > 0.0D) {
                        double inner = Math.sqrt(innerSq);
                        if (distance < inner) {
                            skip = toSkip((inner - distance) / stepSafe);
                        }
                    }
                }
            }

            if (skip >= indexMax - i) {
                break;
            }
            i += 1 + skip;
        }
        return bestIndex;
    }

    /**
     * 確実に飛ばせる点の数 (1点分の余裕を引く)
     */
    private static int toSkip(double steps) {
        if (!(steps >= 2.0D)) {
            return 0;
        }
        return steps >= 1.0E9D ? 1000000000 : (int) steps - 1;
    }
}
