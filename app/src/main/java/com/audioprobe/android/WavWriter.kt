package com.audioprobe.android

import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.RandomAccessFile

object WavWriter {
    fun write(file: File, samples: ShortArray, sampleRate: Int, channels: Int) {
        require(channels > 0 && sampleRate > 0 && samples.size % channels == 0)
        file.parentFile?.mkdirs()
        val dataBytes = samples.size * 2
        val pcmBytes = ByteArray(dataBytes)
        for (index in samples.indices) {
            val sample = samples[index].toInt()
            pcmBytes[index * 2] = sample.toByte()
            pcmBytes[index * 2 + 1] = (sample ushr 8).toByte()
        }
        FileOutputStream(file).buffered().use { output ->
            output.write("RIFF".toByteArray(Charsets.US_ASCII))
            output.writeIntLE(36 + dataBytes)
            output.write("WAVE".toByteArray(Charsets.US_ASCII))
            output.write("fmt ".toByteArray(Charsets.US_ASCII))
            output.writeIntLE(16)
            output.writeShortLE(1)
            output.writeShortLE(channels)
            output.writeIntLE(sampleRate)
            output.writeIntLE(sampleRate * channels * 2)
            output.writeShortLE(channels * 2)
            output.writeShortLE(16)
            output.write("data".toByteArray(Charsets.US_ASCII))
            output.writeIntLE(dataBytes)
            output.write(pcmBytes)
        }
    }

    fun splitChannels(
        file: File,
        samples: ShortArray,
        sampleRate: Int,
        channels: Int,
    ): List<File> {
        if (channels < 2) return emptyList()
        return (0 until channels).map { channel ->
            val separated = ShortArray(samples.size / channels) { frame ->
                samples[frame * channels + channel]
            }
            val output = File(file.parentFile, "${file.nameWithoutExtension}_ch${channel + 1}.wav")
            write(output, separated, sampleRate, 1)
            output
        }
    }

    fun isValidWave(file: File): Boolean {
        if (!file.isFile || file.length() < 44) return false
        RandomAccessFile(file, "r").use { input ->
            val header = ByteArray(12)
            input.readFully(header)
            return String(header, 0, 4, Charsets.US_ASCII) == "RIFF" &&
                String(header, 8, 4, Charsets.US_ASCII) == "WAVE"
        }
    }

    private fun OutputStream.writeIntLE(value: Int) {
        write(value and 0xff)
        write(value ushr 8 and 0xff)
        write(value ushr 16 and 0xff)
        write(value ushr 24 and 0xff)
    }

    private fun OutputStream.writeShortLE(value: Int) {
        write(value and 0xff)
        write(value ushr 8 and 0xff)
    }
}
