package com.pocketbotwin.core.model

import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max

/** Independent arithmetic reconstruction.
 * This is NOT a model selector. Only use after identifying the scale's native method
 * and resistance channel. BIA outputs are estimates, not independent sensor readings.
 */
object FitIndexCalculator {
    enum class Method(val nativeId: Int) { SINGLE_FREQUENCY(2), SINGLE_FREQUENCY_V2(5);
        companion object { fun fromNativeId(id: Int): Method? = entries.firstOrNull { it.nativeId == id } }
    }
    data class Input(val method: Method, val heightCm: Double, val age: Int, val male: Boolean,
        val weightKg: Double, val resistance50: Int, val athlete: Boolean = false,
        val adjustProtein: Boolean = false)
    data class Result(val weightKg: Double, val bmi: Double, val bodyFat: Double,
        val fatFreeMassKg: Double, val subcutaneousFat: Double, val visceralFatRaw: Double,
        val water: Double, val bmr: Int, val skeletalMuscle: Double, val muscleMassKg: Double,
        val boneMassKg: Double, val protein: Double, val score: Double, val bodyAge: Int,
        val bodyShape: Int) {
        // JNI converts the internal visceral index to an integer.
        val visceralFat: Int get() = visceralFatRaw.toInt()
    }

    fun calculate(input: Input): Result {
        require(input.heightCm.isFinite() && input.heightCm in 40.0..240.0)
        require(input.weightKg.isFinite() && input.weightKg in 1.0..300.0)
        require(input.age in 3..80)
        // Missing impedance means missing composition; do not manufacture a fat estimate.
        require(input.resistance50 in 100..1500)
        val h = input.heightCm
        val a = input.age
        val w = round(input.weightKg, 100.0)
        val bmi = round(w / ((h / 100) * (h / 100)))
        val resistance = input.resistance50.toDouble()
        var fat: Double
        var lean: Double
        when (input.method) {
            Method.SINGLE_FREQUENCY -> {
                lean = if (input.male) .0009 * h * h + 2.877 + .392 * input.weightKg - .00095 * resistance - .0693 * a
                    else .00089 * h * h + 1.662 + .39 * input.weightKg - .001 * resistance - 3.3 - .08 * a
                fat = if (lean == 0.0) 0.0 else ((input.weightKg - lean) / input.weightKg * 100).coerceAtMost(75.0)
                if (fat < 5.1) { fat = 5.1; lean = .949 * input.weightKg }
            }
            Method.SINGLE_FREQUENCY_V2 -> {
                val initialBmi = round(input.weightKg / ((h / 100) * (h / 100)))
                fat = ((if (input.male) 1.524 * initialBmi + .103 * a - 21.992
                    else 1.545 * initialBmi + .097 * a - 12.689) - 500.0 / resistance).coerceIn(5.1, 75.0)
                lean = input.weightKg * (1 - fat / 100)
            }
        }
        fat = round(fat)
        lean = round(lean)
        if (input.athlete) {
            fat = (fat / (if (input.male) 3.5 else 3.0) + bmi / (if (input.male) 3.0 else 2.4)).coerceIn(5.1, 75.0)
            lean = w * (1 - fat / 100)
        }
        val visceral: Double
        val bone: Double
        val water: Double
        val subfat: Double
        val skeletal: Double
        val proteinBase: Double
        if (input.male) {
            visceral = (.0082 * fat + .8666 * w / (h * h) * 10000 + .026 * (w - lean) - 14.2692).coerceIn(1.0, 30.0)
            bone = max(1.0, .05 * lean)
            water = ((lean - bone) * .76 / w * 100).coerceIn(10.0, 80.0)
            subfat = .965 * fat - .22 * visceral
            skeletal = (lean - bone) * .68 / w * 100
            proteinBase = 100 - fat
        } else {
            visceral = (.0943 * fat + .8895 * w / (h * h) * 10000 - .0534 * (w - lean) - 16.215).coerceIn(1.0, 30.0)
            bone = max(1.0, .06 * lean)
            water = ((lean - bone) * .73 / w * 100).coerceIn(10.0, 80.0)
            subfat = .983 * fat - .303 * visceral
            skeletal = (lean - bone) * .62 / w * 100
            proteinBase = 100 - (if (input.adjustProtein) 1.0 else 1.05) * fat
        }
        val score = score(w, fat, bmi, h, input.male)
        val thresholds = doubleArrayOf(50.0,60.0,65.0,67.5,70.0,72.5,75.0,80.0,85.0,87.5,90.0,92.5,95.0,96.5,98.0,99.0,101.0)
        val ageOffset = thresholds.indexOfFirst { score < it }
        val bodyAge = max(18, if (ageOffset == -1) a else a + 8 - ageOffset)
        return Result(w, bmi, round(fat), round(lean), round(subfat), visceral, round(water),
            ((100 - fat) * 21.6 / 100 * w + 370).coerceIn(900.0,2500.0).toInt(), round(skeletal),
            round(w * (1 - fat / 100) - bone), round(bone, 100.0),
            round(max(5.0, proteinBase - bone / w * 100 - water)), round(score), bodyAge, shape(fat,bmi,input.male))
    }

    /** Callers supply a verified method and decoded resistance, never a guessed model mapping. */
    fun measurement(observation: ScaleObservation, profile: BiometricProfile, method: Method,
        resistance50: Int, adjustProtein: Boolean = false): BodyMeasurement {
        observation.validate(); profile.validate(); require(observation.stable)
        val age = profile.age(observation.at, ZoneId.of(observation.zone))
        // Adults only until an appropriate child-use validation is available.
        require(age in 18..80)
        val result = calculate(Input(method,profile.heightCm,age,profile.sex == "male",observation.weightKg,
            resistance50,profile.athlete,adjustProtein))
        val version = "independent-qn-${method.nativeId}-v1"
        val qualification = "Bioimpedance estimate using profile and verified scale method; not a direct sensor measurement"
        fun value(v: Double) = BodyValue(v,version,true,qualification)
        val values = linkedMapOf(
            BodyMetric.WEIGHT to BodyValue(observation.weightKg,"reported-weight-v1",false),
            BodyMetric.BMI to value(result.bmi), BodyMetric.BODY_FAT to value(result.bodyFat),
            BodyMetric.FAT_FREE_MASS to value(result.fatFreeMassKg), BodyMetric.SUBCUTANEOUS_FAT to value(result.subcutaneousFat),
            BodyMetric.VISCERAL_FAT to value(result.visceralFat.toDouble()), BodyMetric.WATER to value(result.water),
            BodyMetric.SKELETAL_MUSCLE to value(result.skeletalMuscle), BodyMetric.MUSCLE_MASS to value(result.muscleMassKg),
            BodyMetric.BONE_MASS to value(result.boneMassKg), BodyMetric.PROTEIN to value(result.protein),
            BodyMetric.BMR to value(result.bmr.toDouble()), BodyMetric.METABOLIC_AGE to value(result.bodyAge.toDouble()),
            BodyMetric.FAT_MASS to value(round(observation.weightKg * result.bodyFat / 100,100.0)))
        return BodyMeasurement(observation,profile,values,"Estimated composition calculated locally; method ${method.nativeId}.").also { it.validate() }
    }

    private fun round(value: Double, scale: Double = 10.0) = floor((value + .5 / scale) * scale + if (value >= 0) 1e-7 else -1e-7) / scale
    private fun score(w: Double, fat: Double, bmi: Double, h: Double, male: Boolean): Double {
        val standard = if (male) (h - 80) * .7 else (h * 1.37 - 110) * .45
        val weightScore = when {
            w == standard -> 100.0
            w > standard -> if (w > standard * 1.3) 50.0 else 100 - 50 / (standard * .3) * abs(w-standard)
            w > standard * .7 -> 100 - 50 / (standard * .3) * abs(w-standard)
            w >= standard * .6 -> 50.0; w >= standard * .5 -> 40.0
            w >= standard * .4 -> 30.0; w >= standard * .3 -> 20.0; w < 0 -> 10.0; else -> 0.0
        }
        val ideal = if (male) 16.0 else 26.0
        val fatScore = when {
            fat == ideal -> 100.0
            fat > ideal -> if (fat > 45) 50.0 else 100 - 50 / abs(ideal-45) * abs(ideal-fat)
            fat > 5 -> 100 - 50 / (ideal-5) * abs(ideal-fat)
            fat > 0 -> 10.0; else -> 0.0
        }
        val bmiScore = when {
            bmi == 22.0 -> 100.0
            (bmi > 22 && bmi < 35) || (bmi > 15 && bmi < 22) -> 100 - 50.0/13 * abs(22-bmi)
            bmi >= 35 -> 50.0; bmi >= 10 -> 40.0; bmi >= 5 -> 30.0; bmi >= 0 -> 20.0; else -> 0.0
        }
        return (weightScore+fatScore+bmiScore)/3
    }
    private fun shape(fat: Double, bmi: Double, male: Boolean): Int {
        val low = if (male) 11.0 else 21.0
        val middle = low + 10; val high = middle + 5
        return when {
            (fat > high && bmi < 18.5) || (fat > middle && bmi >= 18.5 && bmi < 25) -> 1
            fat in low..high && bmi < 18.5 -> 2
            fat < low && bmi < 18.5 -> 3
            fat in low..middle && bmi in 18.5..25.0 -> 4
            fat < low && bmi >= 18.5 && bmi < 25 -> 5
            fat > high && bmi >= 25 -> 6
            fat > middle && fat <= high && bmi >= 25 -> 7
            fat <= middle && bmi >= 25 && bmi < 30 -> 8
            fat <= middle && bmi >= 30 -> 9
            else -> 0
        }
    }
}
