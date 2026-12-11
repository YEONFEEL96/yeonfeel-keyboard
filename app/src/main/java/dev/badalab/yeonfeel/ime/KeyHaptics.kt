package dev.badalab.yeonfeel.ime

import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator

/**
 * 키 입력 진동. 키보드와 설정의 세기 미리보기가 같은 효과를 낸다.
 *
 * LRA 기기에서는 Composition 프리미티브 CLICK에 [primitiveScale] 세기를 줘 OEM 튜닝을 유지한다.
 * 미지원 기기는 약한 프리셋 EFFECT_TICK(CLICK보다 가벼움)으로, API 26~28은 [oneShotAmplitude] 세기의
 * 짧은 진동으로, 더 구형은 세기 없는 짧은 진동으로 폴백한다. EFFECT_TICK에는 세기를 줄 수 없다.
 * performHapticFeedback(KEYBOARD_TAP)은 Vivo 등에서 무음이라 쓰지 않는다.
 */
object KeyHaptics {

    private const val MIN_STEP = 1
    private const val MAX_STEP = 5

    private const val DURATION_MS = 10L

    /** 세기 단계를 Composition 프리미티브 scale(0.2~1.0)로 바꾼다. */
    internal fun primitiveScale(step: Int): Float = step.coerceIn(MIN_STEP, MAX_STEP) * 0.2f

    /** 세기 단계를 API 26~28 한 번 진동의 진폭(40~200, 최대 255)으로 바꾼다. */
    internal fun oneShotAmplitude(step: Int): Int = step.coerceIn(MIN_STEP, MAX_STEP) * 40

    fun perform(vibrator: Vibrator, step: Int) {
        runCatching {
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                    vibrator.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_CLICK) ->
                    vibrator.vibrate(
                        VibrationEffect.startComposition()
                            .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, primitiveScale(step))
                            .compose(),
                    )
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
                    vibrator.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.O ->
                    vibrator.vibrate(VibrationEffect.createOneShot(DURATION_MS, oneShotAmplitude(step)))
                else -> {
                    @Suppress("DEPRECATION")
                    vibrator.vibrate(DURATION_MS)
                }
            }
        }
    }
}
