package com.audioprobe.android

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.io.File
import java.time.Instant
import kotlin.math.max
import kotlin.math.PI
import kotlin.math.sin

object AudioPlayback {
    const val SAMPLE_RATE = 48_000

    fun playTone(
        context: Context,
        frequencyHz: Double,
        volume: Float,
        durationMs: Int = 700,
    ): File {
        require(frequencyHz in 100.0..12_000.0)
        val frames = SAMPLE_RATE * durationMs / 1000
        val samples = ShortArray(frames) { index ->
            val fade = minOf(1.0, index / 240.0, (frames - 1 - index) / 240.0).coerceAtLeast(0.0)
            (sin(2.0 * PI * frequencyHz * index / SAMPLE_RATE) *
                volume.coerceIn(0f, 0.25f) * fade * Short.MAX_VALUE).toInt().toShort()
        }
        playPcm(samples)
        return saveWav(context, samples, "tone_${frequencyHz.toInt()}Hz")
    }

    fun playChirp(
        context: Context,
        startFrequencyHz: Double,
        endFrequencyHz: Double,
        durationMs: Int,
        volume: Float,
    ): File {
        require(startFrequencyHz in 100.0..12_000.0 && endFrequencyHz in 100.0..12_000.0)
        require(durationMs in 40..5_000)
        val frames = SAMPLE_RATE * durationMs / 1000
        val samples = ShortArray(frames)
        val amplitude = volume.coerceIn(0f, 0.25f)
        for (index in samples.indices) {
            val time = index.toDouble() / SAMPLE_RATE
            val duration = frames.toDouble() / SAMPLE_RATE
            val slope = (endFrequencyHz - startFrequencyHz) / duration
            val phase = 2.0 * PI * (startFrequencyHz * time + 0.5 * slope * time * time)
            val fade = minOf(1.0, index / 240.0, (frames - 1 - index) / 240.0).coerceAtLeast(0.0)
            samples[index] = (sin(phase) * amplitude * fade * Short.MAX_VALUE).toInt().toShort()
        }
        playPcm(samples)
        return saveWav(context, samples, "chirp_${startFrequencyHz.toInt()}-${endFrequencyHz.toInt()}Hz")
    }

    fun runSmokeTest(context: Context): List<PlaybackTestResult> {
        val tests = listOf(
            Triple("500 Hz tone", 500.0, null),
            Triple("1 kHz tone", 1_000.0, null),
            Triple("2 kHz tone", 2_000.0, null),
            Triple("4 kHz tone", 4_000.0, null),
            Triple("500 Hz–4 kHz sweep", 500.0, 4_000.0),
        )
        return tests.map { (name, start, end) ->
            val timestamp = Instant.now().toString()
            val duration = if (end == null) 700 else 500
            val result = runCatching {
                if (end == null) {
                    playTone(context, start, 0.06f, duration)
                } else {
                    playChirp(context, start, end, duration, 0.06f)
                }
            }
            PlaybackTestResult(
                name = name,
                success = result.isSuccess,
                sampleRate = SAMPLE_RATE,
                channels = 1,
                durationMs = duration,
                filePath = result.getOrNull()?.absolutePath,
                error = result.exceptionOrNull()?.message,
                timestamp = timestamp,
            )
        }
    }

    private fun playPcm(samples: ShortArray) {
        val minimumBuffer = AudioTrack.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minimumBuffer <= 0) {
            throw IllegalStateException("AudioTrack.getMinBufferSize returned $minimumBuffer.")
        }
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setBufferSizeInBytes(max(minimumBuffer * 2, 4_096))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        try {
            if (track.state != AudioTrack.STATE_INITIALIZED) {
                throw IllegalStateException("AudioTrack could not be initialized.")
            }
            track.play()
            var offset = 0
            while (offset < samples.size) {
                val written = track.write(
                    samples,
                    offset,
                    samples.size - offset,
                    AudioTrack.WRITE_BLOCKING,
                )
                if (written < 0) {
                    throw IllegalStateException("AudioTrack.write failed with status $written.")
                }
                if (written == 0) continue
                offset += written
            }
            Thread.sleep(100L)
            track.stop()
        } finally {
            track.release()
        }
    }

    private fun saveWav(context: Context, samples: ShortArray, prefix: String): File {
        val directory = File(context.filesDir, "diagnostics/playback").apply { mkdirs() }
        val file = File(directory, "${prefix}_${System.currentTimeMillis()}.wav")
        WavWriter.write(file, samples, SAMPLE_RATE, 1)
        return file
    }
}
