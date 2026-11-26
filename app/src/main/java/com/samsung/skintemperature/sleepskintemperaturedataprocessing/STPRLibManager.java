package com.samsung.skintemperature.sleepskintemperaturedataprocessing;

/** Exact inspected JNI symbol declarations. Loading is explicit and digest-pinned. */
public final class STPRLibManager {
    public static native int ST_TMPR_ARRAY_MIN_SIZE();
    public static native int ST_TMPR_ARRAY_MAX_SIZE();
    public static native float ST_MIN_MAX_NA_VAL();
    public static native void stpr_proc(float[] temperatures, int samples, SessionStats[] previous, int sleeps,
        PersonalRange personalRange, SessionStats session, float[] output);
}
