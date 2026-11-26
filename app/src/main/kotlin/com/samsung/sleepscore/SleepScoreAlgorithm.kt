package com.samsung.sleepscore

/** Exact JNI ABI. Loaded explicitly from the owner's verified private Samsung Health APK. */
internal class SleepScoreAlgorithm {
    external fun getSleepScore(stages: IntArray, startUtcMillis: Long, timezoneOffsetMillis: Long, epochSelector: Int): IntArray?
    external fun getSleepEfficiency(stages: IntArray): Int
}
