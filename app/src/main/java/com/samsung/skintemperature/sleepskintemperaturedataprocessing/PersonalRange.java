package com.samsung.skintemperature.sleepskintemperaturedataprocessing;

/** JNI field ABI only; contains no vendor algorithm. Keep names when shrinking. */
public final class PersonalRange {
    private float T_mean;
    public float getT_mean() { return T_mean; }
    public void setT_mean(float value) { T_mean = value; }
    private float T_sd;
    public float getT_sd() { return T_sd; }
    public void setT_sd(float value) { T_sd = value; }
    private float T_range_lb;
    public float getT_range_lb() { return T_range_lb; }
    public void setT_range_lb(float value) { T_range_lb = value; }
    private float T_range_ub;
    public float getT_range_ub() { return T_range_ub; }
    public void setT_range_ub(float value) { T_range_ub = value; }
}
