package jp.ngt.ngtlib.math;

public interface ILine {
    /**
     * @param par1 分割数
     * @param par2 進める割合
     * @return double[]{x, y}
     */
    double[] getPoint(int par1, int par2);

    /**
     * 曲線長で正規化した位置(0.0～1.0)から座標を取得する。
     */
    default double[] getPoint(double ratio) {
        double value = Math.max(0.0D, Math.min(1.0D, ratio));
        int split = 1000000;
        return this.getPoint(split, (int) Math.round(value * (double) split));
    }

    /**
     * getPoint(ratio) と同じ値を、配列を作らずに out へ入れる。
     */
    default void getPoint(double ratio, LinePoint out) {
        double[] point = this.getPoint(ratio);
        out.x = point[0];
        out.y = point[1];
    }

    /**
     * 割合(0.0～1.0)を1動かしたときに点が動く距離の上限。<br>
     * つまり割合がdだけ違う2点は、必ずこの値×d以下の距離にある。分からなければNaN。
     */
    default double getMaxPointSpeed() {
        return Double.NaN;
    }

    /**
     * @param par1 分割数
     * @param par2 x
     * @param par3 z
     * @return 進める数
     */
    int getNearlestPoint(int par1, double par2, double par3);

    /**
     * @param par1 分割数
     * @param par2 進める割合
     * @return 傾き（ラジアン）
     */
    double getSlope(int par1, int par2);

    /**
     * 曲線長で正規化した位置(0.0～1.0)から傾きを取得する。
     */
    default double getSlope(double ratio) {
        double value = Math.max(0.0D, Math.min(1.0D, ratio));
        int split = 1000000;
        return this.getSlope(split, (int) Math.round(value * (double) split));
    }

    /**
     * @return 線分の長さ
     */
    double getLength();
}
