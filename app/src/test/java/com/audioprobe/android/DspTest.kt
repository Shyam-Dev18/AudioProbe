package com.audioprobe.android

import java.util.Random
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class DspTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun gccPhatFindsInterChannelDelayWithDocumentedSign() {
        val frames = 4096
        val delay = 7
        val random = Random(81)
        val first = ShortArray(frames) { (random.nextInt(20_001) - 10_000).toShort() }
        val interleaved = ShortArray(frames * 2)
        for (frame in 0 until frames) {
            interleaved[frame * 2] = first[frame]
            interleaved[frame * 2 + 1] = if (frame >= delay) first[frame - delay] else 0
        }

        val result = Dsp.gccPhat(interleaved, 2, 48_000, spacingCm = null)

        requireNotNull(result)
        assertEquals(-delay.toDouble(), result.delaySamples, 0.5)
        assertNull(result.angleDegrees)
        assertNull(result.physicallyPlausible)
    }

    @Test
    fun impossibleDelayIsNotClampedIntoAnAngle() {
        val frames = 4096
        val delay = 30
        val random = Random(82)
        val first = ShortArray(frames) { (random.nextInt(20_001) - 10_000).toShort() }
        val interleaved = ShortArray(frames * 2)
        for (frame in 0 until frames) {
            interleaved[frame * 2] = first[frame]
            interleaved[frame * 2 + 1] = if (frame >= delay) first[frame - delay] else 0
        }

        val result = Dsp.gccPhat(interleaved, 2, 48_000, spacingCm = 0.2)

        requireNotNull(result)
        assertFalse(result.physicallyPlausible ?: true)
        assertNull(result.angleDegrees)
    }

    @Test
    fun identicalStereoSamplesAreExplicitlyDetected() {
        assertEquals(true, Dsp.channelsExactlyIdentical(shortArrayOf(1, 1, 2, 2, -3, -3), 2))
        assertEquals(false, Dsp.channelsExactlyIdentical(shortArrayOf(1, 2, 3, 4), 2))
        assertNull(Dsp.channelsExactlyIdentical(shortArrayOf(1, 2), 1))
    }

    @Test
    fun wavWriterProducesValidMultichannelAndSplitFiles() {
        val samples = shortArrayOf(1, 10, 2, 20, 3, 30, 4, 40)
        val stereo = File(temporaryFolder.root, "stereo.wav")

        WavWriter.write(stereo, samples, sampleRate = 48_000, channels = 2)
        val channels = WavWriter.splitChannels(stereo, samples, sampleRate = 48_000, channels = 2)

        assertTrue(WavWriter.isValidWave(stereo))
        assertEquals(60L, stereo.length())
        assertEquals(2, channels.size)
        assertTrue(channels.all(WavWriter::isValidWave))
        assertArrayEquals(shortArrayOf(1, 2, 3, 4), readPcm16(channels[0]))
        assertArrayEquals(shortArrayOf(10, 20, 30, 40), readPcm16(channels[1]))
    }

    @Test
    fun spectrumFindsA440HzToneAndProvidesDbMagnitudes() {
        val sampleRate = 48_000
        val frames = 4096
        val samples = ShortArray(frames) { index ->
            val value = kotlin.math.sin(2.0 * kotlin.math.PI * 440.0 * index / sampleRate)
            (value * 10_000.0).toInt().toShort()
        }
        val result = Dsp.spectrum(samples, channels = 1, sampleRate = sampleRate, channel = 0)

        requireNotNull(result)
        assertEquals(440.0, result.dominantFrequencyHz ?: 0.0, 12.0)
        assertEquals(frames / 2, result.binCount)
        assertEquals(48_000.0 / frames, result.frequencyResolutionHz, 0.001)
        assertTrue(result.dbMagnitudes.all { it.isFinite() })
    }

    private fun readPcm16(file: File): ShortArray {
        val bytes = file.readBytes().copyOfRange(44, file.length().toInt())
        return ShortArray(bytes.size / 2) { index ->
            ((bytes[index * 2].toInt() and 0xff) or (bytes[index * 2 + 1].toInt() shl 8)).toShort()
        }
    }

    private fun assertArrayEquals(expected: ShortArray, actual: ShortArray) {
        assertEquals(expected.toList(), actual.toList())
    }
}
