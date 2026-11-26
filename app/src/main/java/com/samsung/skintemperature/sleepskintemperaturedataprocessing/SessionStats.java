package com.samsung.skintemperature.sleepskintemperaturedataprocessing;

/** JNI field ABI only; contains no vendor algorithm. Keep names when shrinking. */
public final class SessionStats {
    private int N;
    public int getN() { return N; }
    public void setN(int value) { N = value; }
    private float T_m1;
    public float getT_m1() { return T_m1; }
    public void setT_m1(float value) { T_m1 = value; }
    private float T_m2;
    public float getT_m2() { return T_m2; }
    public void setT_m2(float value) { T_m2 = value; }
    private float T_stats_min;
    public float getT_stats_min() { return T_stats_min; }
    public void setT_stats_min(float value) { T_stats_min = value; }
    private float T_stats_max;
    public float getT_stats_max() { return T_stats_max; }
    public void setT_stats_max(float value) { T_stats_max = value; }
}
