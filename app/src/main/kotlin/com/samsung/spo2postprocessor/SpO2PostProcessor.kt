package com.samsung.spo2postprocessor

/** JNI ABI declarations only; implementation is privately supplied by the device owner's APK.
 * Keep this class and native method names when enabling minification. Never auto-load a library here.
 */
internal class SpO2PostProcessor {
    external fun nativeSpO2PostAlgoInit()
    external fun nativeSpO2PostAlgoDeinit()
    external fun nativeGetPostSpO2Version(output: CharArray)
    external fun nativeGetSecCoverage(): Float
    external fun nativeSpO2PostAlgoRunProc(
        channelValueCount: Int, channelCount: Int, inputTimes: LongArray, inputValues: IntArray,
        secondTimes: LongArray, secondValues: IntArray, secondCount: IntArray,
        minuteTimes: LongArray, minuteMax: IntArray, minuteMin: IntArray, minuteMean: IntArray,
        minuteCount: IntArray, secondsBelow90: IntArray,
    )
}
