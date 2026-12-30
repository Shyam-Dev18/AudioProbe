package com.audioprobe.android

import android.media.audiofx.AudioEffect
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor

object EffectDiagnostics {
    fun inspect(sessionId: Int, disableEffects: Boolean): List<EffectSnapshot> = listOf(
        inspectEffect("Acoustic Echo Canceler", AcousticEchoCanceler.isAvailable(), disableEffects) {
            AcousticEchoCanceler.create(sessionId)
        },
        inspectEffect("Automatic Gain Control", AutomaticGainControl.isAvailable(), disableEffects) {
            AutomaticGainControl.create(sessionId)
        },
        inspectEffect("Noise Suppressor", NoiseSuppressor.isAvailable(), disableEffects) {
            NoiseSuppressor.create(sessionId)
        },
    )

    private fun <T : AudioEffect> inspectEffect(
        name: String,
        available: Boolean,
        disableEffects: Boolean,
        create: () -> T?,
    ): EffectSnapshot {
        if (!available) {
            return EffectSnapshot(name, available = false, enabled = null, disableResult = "Unsupported")
        }
        val effect = runCatching(create).getOrNull()
            ?: return EffectSnapshot(name, available = true, enabled = null, disableResult = "State unknown")
        return try {
            val before = runCatching { effect.enabled }.getOrNull()
            val disableStatus = if (disableEffects && before != false) {
                runCatching { effect.setEnabled(false) }.getOrNull()
            } else {
                null
            }
            val after = runCatching { effect.enabled }.getOrNull()
            EffectSnapshot(
                name = name,
                available = true,
                enabled = after,
                disableResult = when {
                    !disableEffects -> "State observed; no change requested."
                    before == false -> "Already disabled for this session."
                    disableStatus == null -> "Disable request failed; state unknown."
                    disableStatus != AudioEffect.SUCCESS -> "Disable request failed (status $disableStatus)."
                    after == false -> "Disabled and verified for this session."
                    after == true -> "Disable requested but effect remains enabled."
                    else -> "Disable requested; resulting state unknown."
                },
            )
        } finally {
            runCatching { effect.release() }
        }
    }
}
