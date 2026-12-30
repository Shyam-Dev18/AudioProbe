package com.audioprobe.android

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import java.io.File
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.max

object AudioCapture {
    const val RECORD_SECONDS = 10
    const val SOURCE_MIC = MediaRecorder.AudioSource.MIC
    const val SOURCE_UNPROCESSED = MediaRecorder.AudioSource.UNPROCESSED
    const val SOURCE_VOICE_RECOGNITION = MediaRecorder.AudioSource.VOICE_RECOGNITION

    val configurations = listOf(
        48_000 to 1,
        48_000 to 2,
        44_100 to 1,
        44_100 to 2,
        96_000 to 2,
    )

    fun capture(
        context: Context,
        requestedRate: Int,
        requestedChannels: Int,
        source: Int = SOURCE_MIC,
        spacingCm: Double? = null,
        disableEffects: Boolean = false,
    ): RecordingResult {
        val timestamp = DateTimeFormatter.ISO_INSTANT.format(Instant.now())
        var recorder: AudioRecord? = null
        var effectStatus = emptyList<EffectSnapshot>()
        var microphoneQueryError: String? = null
        try {
            require(requestedChannels == 1 || requestedChannels == 2) {
                "Only mono and stereo capture configurations are requested by this diagnostic."
            }
            val channelMask = if (requestedChannels == 1) {
                AudioFormat.CHANNEL_IN_MONO
            } else {
                AudioFormat.CHANNEL_IN_STEREO
            }
            val minimumBuffer = AudioRecord.getMinBufferSize(
                requestedRate,
                channelMask,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minimumBuffer <= 0) {
                throw IllegalArgumentException(
                    "AudioRecord.getMinBufferSize returned $minimumBuffer for " +
                        "${requestedRate}Hz/${requestedChannels}ch; configuration not supported.",
                )
            }
            val bufferBytes = max(minimumBuffer * 2, requestedRate * requestedChannels * 2 / 5)
            recorder = AudioRecord.Builder()
                .setAudioSource(source)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(requestedRate)
                        .setChannelMask(channelMask)
                        .build(),
                )
                .setBufferSizeInBytes(bufferBytes)
                .build()
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                throw IllegalStateException("AudioRecord was not initialized.")
            }
            if (recorder.sampleRate != requestedRate || recorder.channelCount != requestedChannels) {
                throw IllegalStateException(
                    "Requested ${requestedRate}Hz/${requestedChannels}ch, but AudioRecord reports " +
                        "${recorder.sampleRate}Hz/${recorder.channelCount}ch; capture not started.",
                )
            }
            effectStatus = EffectDiagnostics.inspect(
                recorder.audioSessionId,
                disableEffects = disableEffects,
            )
            recorder.startRecording()
            val microphones = if (Build.VERSION.SDK_INT >= 28) {
                try {
                    recorder.activeMicrophones.map { it.toSnapshot() }
                } catch (exception: Exception) {
                    microphoneQueryError = exception.message ?: exception.javaClass.simpleName
                    emptyList()
                }
            } else {
                emptyList()
            }

            val expectedSamples = recorder.sampleRate * recorder.channelCount * RECORD_SECONDS
            val captured = ShortArray(expectedSamples)
            val chunkSamples = ShortArray(minimumBuffer.coerceAtLeast(1024) / 2)
            var offset = 0
            val deadline = SystemClock.elapsedRealtime() + (RECORD_SECONDS + 8) * 1000L
            while (offset < expectedSamples && SystemClock.elapsedRealtime() < deadline) {
                val read = recorder.read(
                    captured,
                    offset,
                    minOf(chunkSamples.size, expectedSamples - offset),
                    AudioRecord.READ_BLOCKING,
                )
                if (read < 0) {
                    throw IllegalStateException("AudioRecord.read failed with status $read.")
                }
                if (read == 0) continue
                offset += read
            }
            if (offset < expectedSamples) {
                throw IllegalStateException(
                    "Capture timed out after ${offset / recorder.channelCount} frames; " +
                        "expected ${expectedSamples / recorder.channelCount}.",
                )
            }
            recorder.stop()

            val samples = if (offset == captured.size) captured else captured.copyOf(offset)
            val rate = recorder.sampleRate
            val channels = recorder.channelCount
            val directory = File(context.filesDir, "diagnostics/recordings").apply { mkdirs() }
            val timestampToken = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.US)
                .withZone(java.time.ZoneOffset.UTC)
                .format(Instant.now())
            val channelName = if (channels == 1) "mono" else "${channels}ch"
            val model = Build.MODEL.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val wav = File(
                directory,
                "${model}_${rate}Hz_${channelName}_MIC_${timestampToken}.wav",
            )
            WavWriter.write(wav, samples, rate, channels)
            val channelFiles = WavWriter.splitChannels(wav, samples, rate, channels)
            val stats = Dsp.analyze(samples, channels, rate, spacingCm)
            val gcc = Dsp.gccPhat(samples, channels, rate, spacingCm)
            return RecordingResult(
                requestedRate = requestedRate,
                requestedChannels = requestedChannels,
                success = true,
                actualRate = rate,
                actualChannels = channels,
                bufferBytes = recorder.bufferSizeInFrames * channels * 2,
                durationSeconds = samples.size.toDouble() / (rate * channels),
                error = null,
                wavPath = wav.absolutePath,
                channelPaths = channelFiles.map { it.absolutePath },
                channelStats = stats,
                channelCorrelation = Dsp.correlation(samples, channels),
                channelsExactlyIdentical = Dsp.channelsExactlyIdentical(samples, channels),
                relativeDelaySamples = gcc?.delaySamples,
                microphones = microphones,
                microphoneQueryError = microphoneQueryError,
                effects = effectStatus,
                gcc = gcc,
                timestamp = timestamp,
                pcm = samples,
            )
        } catch (exception: Exception) {
            return RecordingResult(
                requestedRate = requestedRate,
                requestedChannels = requestedChannels,
                success = false,
                actualRate = recorder?.takeIf { it.state == AudioRecord.STATE_INITIALIZED }?.sampleRate,
                actualChannels = recorder?.takeIf { it.state == AudioRecord.STATE_INITIALIZED }?.channelCount,
                bufferBytes = null,
                durationSeconds = 0.0,
                error = exception.message ?: exception.javaClass.simpleName,
                wavPath = null,
                channelPaths = emptyList(),
                channelStats = emptyList(),
                channelCorrelation = null,
                channelsExactlyIdentical = null,
                relativeDelaySamples = null,
                microphones = emptyList(),
                microphoneQueryError = microphoneQueryError,
                effects = effectStatus,
                gcc = null,
                timestamp = timestamp,
            )
        } finally {
            runCatching { recorder?.release() }
        }
    }

    fun sourceName(source: Int): String = when (source) {
        SOURCE_MIC -> "MIC"
        SOURCE_UNPROCESSED -> "UNPROCESSED"
        SOURCE_VOICE_RECOGNITION -> "VOICE_RECOGNITION"
        else -> "Audio source $source"
    }
}

private fun android.media.MicrophoneInfo.toSnapshot(): MicrophoneSnapshot {
    fun coordinate(value: android.media.MicrophoneInfo.Coordinate3F?): List<Float>? =
        value?.takeUnless {
            it == android.media.MicrophoneInfo.POSITION_UNKNOWN ||
                it == android.media.MicrophoneInfo.ORIENTATION_UNKNOWN
        }?.let { listOf(it.x, it.y, it.z) }?.takeIf { it.all(Float::isFinite) }

    return MicrophoneSnapshot(
        id = id.toString(),
        type = when (type) {
            android.media.AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Built-in microphone"
            android.media.AudioDeviceInfo.TYPE_TELEPHONY -> "Telephony input"
            android.media.AudioDeviceInfo.TYPE_USB_DEVICE -> "USB microphone"
            android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth SCO microphone"
            else -> "Microphone type $type"
        },
        address = address.ifBlank { "Not reported" },
        location = when (location) {
            android.media.MicrophoneInfo.LOCATION_MAINBODY -> "Main body"
            android.media.MicrophoneInfo.LOCATION_MAINBODY_MOVABLE -> "Movable main body"
            android.media.MicrophoneInfo.LOCATION_PERIPHERAL -> "Peripheral"
            else -> "Unknown"
        },
        group = group,
        indexInGroup = indexInTheGroup,
        position = coordinate(position),
        orientation = coordinate(orientation),
        channelMapping = channelMapping.map { "channel=${it.first}, index=${it.second}" },
        sensitivityDb = sensitivity.takeIf { it.isFinite() && it != android.media.MicrophoneInfo.SENSITIVITY_UNKNOWN },
        maxSplDb = maxSpl.takeIf { it.isFinite() && it != android.media.MicrophoneInfo.SPL_UNKNOWN },
        directionality = when (directionality) {
            android.media.MicrophoneInfo.DIRECTIONALITY_OMNI -> "Omnidirectional"
            android.media.MicrophoneInfo.DIRECTIONALITY_BI_DIRECTIONAL -> "Bi-directional"
            android.media.MicrophoneInfo.DIRECTIONALITY_CARDIOID -> "Cardioid"
            android.media.MicrophoneInfo.DIRECTIONALITY_HYPER_CARDIOID -> "Hyper-cardioid"
            android.media.MicrophoneInfo.DIRECTIONALITY_SUPER_CARDIOID -> "Super-cardioid"
            else -> "Unknown"
        },
        frequencyResponse = frequencyResponse.map { it.first to it.second },
    )
}
