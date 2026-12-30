package com.audioprobe.android

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

object Dsp {
    private const val SPEED_OF_SOUND = 343.0
    private const val EPSILON = 1e-12
    private const val MAX_ANALYSIS_SAMPLES = 16_384

    fun analyze(samples: ShortArray, channels: Int, sampleRate: Int, spacingCm: Double?): List<ChannelStats> {
        require(channels > 0 && samples.size % channels == 0)
        val frames = samples.size / channels
        val output = ArrayList<ChannelStats>(channels)
        for (channel in 0 until channels) {
            var sum = 0.0
            var squareSum = 0.0
            var peak = 0
            var clipped = 0
            val values = DoubleArray(frames)
            for (frame in 0 until frames) {
                val value = samples[frame * channels + channel].toInt()
                val normalized = value / 32768.0
                values[frame] = normalized
                sum += normalized
                squareSum += normalized * normalized
                peak = max(peak, abs(value))
                if (abs(value) >= 32760) clipped++
            }
            val mean = if (frames == 0) 0.0 else sum / frames
            val rms = if (frames == 0) 0.0 else sqrt(squareSum / frames)
            output += ChannelStats(
                mean = mean,
                rms = rms,
                peak = peak,
                clippingPercent = if (frames == 0) 0.0 else clipped * 100.0 / frames,
                noiseFloorDbfs = estimateNoiseFloor(values, sampleRate),
                dcOffset = mean,
            )
        }
        return output
    }

    fun correlation(samples: ShortArray, channels: Int): Double? {
        if (channels != 2 || samples.size < 4) return null
        val frames = min(samples.size / 2, 100_000)
        var sumA = 0.0
        var sumB = 0.0
        for (i in 0 until frames) {
            sumA += samples[2 * i]
            sumB += samples[2 * i + 1]
        }
        val meanA = sumA / frames
        val meanB = sumB / frames
        var numerator = 0.0
        var energyA = 0.0
        var energyB = 0.0
        for (i in 0 until frames) {
            val a = samples[2 * i] - meanA
            val b = samples[2 * i + 1] - meanB
            numerator += a * b
            energyA += a * a
            energyB += b * b
        }
        val denominator = sqrt(energyA * energyB)
        return if (denominator <= EPSILON) null else (numerator / denominator).coerceIn(-1.0, 1.0)
    }

    fun channelsExactlyIdentical(samples: ShortArray, channels: Int): Boolean? {
        if (channels != 2 || samples.size < 2 || samples.size % channels != 0) return null
        return (0 until samples.size / channels).all { frame ->
            samples[frame * channels] == samples[frame * channels + 1]
        }
    }

    fun spectrum(
        samples: ShortArray,
        channels: Int,
        sampleRate: Int,
        channel: Int,
    ): SpectrumResult? {
        if (channels <= 0 || channel !in 0 until channels || sampleRate <= 0) return null
        val frames = samples.size / channels
        if (frames < 2) return null
        var fftSize = 1
        while (fftSize < frames && fftSize < 65_536) fftSize *= 2
        if (fftSize < 2) return null
        val real = DoubleArray(fftSize)
        val imaginary = DoubleArray(fftSize)
        val count = min(frames, fftSize)
        for (index in 0 until count) {
            val window = if (count == 1) 1.0 else 0.5 - 0.5 * cos(2.0 * PI * index / (count - 1))
            real[index] = samples[index * channels + channel] / 32768.0 * window
        }
        fft(real, imaginary, inverse = false)
        val bins = fftSize / 2
        val magnitudes = DoubleArray(bins)
        val db = DoubleArray(bins)
        var peakBin = 0
        var peakMagnitude = 0.0
        for (bin in 0 until bins) {
            val magnitude = hypot(real[bin], imaginary[bin]) / fftSize
            magnitudes[bin] = magnitude
            db[bin] = if (magnitude > EPSILON) 20.0 * log10(magnitude) else -120.0
            if (bin > 0 && magnitude > peakMagnitude) {
                peakMagnitude = magnitude
                peakBin = bin
            }
        }
        val resolution = sampleRate.toDouble() / fftSize
        return SpectrumResult(
            binCount = bins,
            frequencyResolutionHz = resolution,
            magnitudes = magnitudes,
            dbMagnitudes = db,
            dominantFrequencyHz = peakBin * resolution,
        )
    }

    fun gccPhat(
        samples: ShortArray,
        channels: Int,
        sampleRate: Int,
        spacingCm: Double?,
    ): GccResult? {
        if (channels != 2 || samples.size < 256 || sampleRate <= 0) return null
        val availableFrames = samples.size / channels
        val frameCount = min(availableFrames, MAX_ANALYSIS_SAMPLES)
        var fftSize = 1
        while (fftSize < frameCount * 2) fftSize = fftSize shl 1
        val left = DoubleArray(fftSize)
        val right = DoubleArray(fftSize)
        var meanLeft = 0.0
        var meanRight = 0.0
        for (i in 0 until frameCount) {
            meanLeft += samples[2 * i]
            meanRight += samples[2 * i + 1]
        }
        meanLeft /= frameCount
        meanRight /= frameCount
        for (i in 0 until frameCount) {
            val window = if (frameCount == 1) 1.0 else 0.5 - 0.5 * cos(2.0 * PI * i / (frameCount - 1))
            left[i] = (samples[2 * i] - meanLeft) * window
            right[i] = (samples[2 * i + 1] - meanRight) * window
        }
        val imagLeft = DoubleArray(fftSize)
        val imagRight = DoubleArray(fftSize)
        fft(left, imagLeft, inverse = false)
        fft(right, imagRight, inverse = false)

        val crossReal = DoubleArray(fftSize)
        val crossImag = DoubleArray(fftSize)
        for (i in 0 until fftSize) {
            val real = left[i] * right[i] + imagLeft[i] * imagRight[i]
            val imaginary = imagLeft[i] * right[i] - left[i] * imagRight[i]
            val magnitude = hypot(real, imaginary)
            crossReal[i] = real / max(magnitude, EPSILON)
            crossImag[i] = imaginary / max(magnitude, EPSILON)
        }
        fft(crossReal, crossImag, inverse = true)

        val maxLag = min(sampleRate / 100, fftSize / 2 - 1)
        var bestLag = 0
        var bestMagnitude = -1.0
        val values = DoubleArray(maxLag * 2 + 1)
        for (lag in -maxLag..maxLag) {
            val index = if (lag < 0) fftSize + lag else lag
            val value = abs(crossReal[index])
            values[lag + maxLag] = value
            if (value > bestMagnitude) {
                bestMagnitude = value
                bestLag = lag
            }
        }
        val peakIndex = bestLag + maxLag
        val refinedLag = if (peakIndex in 1 until values.lastIndex) {
            val before = values[peakIndex - 1]
            val center = values[peakIndex]
            val after = values[peakIndex + 1]
            val denominator = before - 2.0 * center + after
            if (abs(denominator) < EPSILON) bestLag.toDouble()
            else bestLag + (0.5 * (before - after) / denominator).coerceIn(-1.0, 1.0)
        } else {
            bestLag.toDouble()
        }
        var secondary = 0.0
        for (i in values.indices) {
            if (abs(i - peakIndex) > 1) secondary = max(secondary, values[i])
        }
        val ratio = if (secondary <= EPSILON) Double.POSITIVE_INFINITY else bestMagnitude / secondary
        val delayUs = refinedLag * 1_000_000.0 / sampleRate
        val spacingMeters = spacingCm?.takeIf { it > 0.0 }?.div(100.0)
        val normalizedDelay = spacingMeters?.let { SPEED_OF_SOUND * delayUs / 1_000_000.0 / it }
        val plausible = normalizedDelay?.let { abs(it) <= 1.0 }
        val angle = normalizedDelay?.takeIf { abs(it) <= 1.0 }?.let { Math.toDegrees(asin(it)) }
        val quality = when {
            bestMagnitude < 0.05 -> "Weak/ambiguous correlation; no validated delay"
            ratio < 1.15 -> "Ambiguous peak; repeat with a known acoustic stimulus"
            plausible == false -> "Physically impossible for the entered spacing"
            else -> "Candidate delay only; physical validation required"
        }
        return GccResult(
            delaySamples = refinedLag,
            delayMicroseconds = delayUs,
            peakStrength = bestMagnitude,
            secondaryPeakStrength = secondary,
            peakRatio = ratio,
            angleDegrees = angle,
            physicallyPlausible = plausible,
            quality = quality,
        )
    }

    private fun estimateNoiseFloor(samples: DoubleArray, sampleRate: Int): Double {
        val window = max(1, sampleRate / 50)
        if (samples.isEmpty()) return Double.NEGATIVE_INFINITY
        val frameRms = ArrayList<Double>()
        var start = 0
        while (start < samples.size) {
            val end = min(samples.size, start + window)
            var sum = 0.0
            for (i in start until end) sum += samples[i] * samples[i]
            frameRms += sqrt(sum / (end - start))
            start = end
        }
        frameRms.sort()
        val floor = frameRms[(frameRms.size * 0.1).toInt().coerceIn(0, frameRms.lastIndex)]
        return 20.0 * log10(max(floor, EPSILON))
    }

    private fun fft(real: DoubleArray, imaginary: DoubleArray, inverse: Boolean) {
        val size = real.size
        require(size == imaginary.size && size > 0 && size and (size - 1) == 0)
        var j = 0
        for (i in 1 until size) {
            var bit = size shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val realTemp = real[i]
                real[i] = real[j]
                real[j] = realTemp
                val imaginaryTemp = imaginary[i]
                imaginary[i] = imaginary[j]
                imaginary[j] = imaginaryTemp
            }
        }
        var length = 2
        while (length <= size) {
            val angle = 2.0 * PI / length * if (inverse) 1.0 else -1.0
            val rootReal = cos(angle)
            val rootImaginary = sin(angle)
            var block = 0
            while (block < size) {
                var factorReal = 1.0
                var factorImaginary = 0.0
                for (offset in 0 until length / 2) {
                    val even = block + offset
                    val odd = even + length / 2
                    val oddReal = real[odd] * factorReal - imaginary[odd] * factorImaginary
                    val oddImaginary = real[odd] * factorImaginary + imaginary[odd] * factorReal
                    real[odd] = real[even] - oddReal
                    imaginary[odd] = imaginary[even] - oddImaginary
                    real[even] += oddReal
                    imaginary[even] += oddImaginary
                    val nextFactorReal = factorReal * rootReal - factorImaginary * rootImaginary
                    factorImaginary = factorReal * rootImaginary + factorImaginary * rootReal
                    factorReal = nextFactorReal
                }
                block += length
            }
            length = length shl 1
        }
        if (inverse) {
            for (i in 0 until size) {
                real[i] /= size
                imaginary[i] /= size
            }
        }
    }
}
