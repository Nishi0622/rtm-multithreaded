package jp.ngt.ngtlib.math;

/**
 * ILine上の点を、配列を作らずに受け取るための入れ物。<br>
 * 同じ線を少しずつずらして調べるとき、前回の探索位置を覚えておいて次の探索を短くする。<br>
 * スレッド間で共有しないこと。
 */
public final class LinePoint {
    /**
     * getPoint()[0] と同じ値
     */
    public double x;
    /**
     * getPoint()[1] と同じ値
     */
    public double y;
    /**
     * 曲線長の表で前回見つけた区間 (BezierArcLength 用)
     */
    public int segment;
}
