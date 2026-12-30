package com.audioprobe.android

data class DeviceSnapshot(
    val manufacturer: String,
    val brand: String,
    val model: String,
    val device: String,
    val androidVersion: String,
    val sdk: Int,
    val fingerprint: String,
    val kernel: String?,
    val inputDevices: List<AudioEndpoint>,
    val outputDevices: List<AudioEndpoint>,
    val outputPropertyRate: String?,
)

data class AudioEndpoint(
    val id: Int,
    val type: String,
    val productName: String,
    val address: String,
    val sampleRates: List<Int>,
    val channelCounts: List<Int>,
    val channelMasks: List<Int>,
    val encodings: List<String>,
)

data class MicrophoneSnapshot(
    val id: String,
    val type: String,
    val address: String,
    val location: String,
    val group: Int,
    val indexInGroup: Int,
    val position: List<Float>?,
    val orientation: List<Float>?,
    val channelMapping: List<String>,
    val sensitivityDb: Float?,
    val maxSplDb: Float?,
    val directionality: String,
    val frequencyResponse: List<Pair<Float, Float>>,
)

data class ChannelStats(
    val mean: Double,
    val rms: Double,
    val peak: Int,
    val clippingPercent: Double,
    val noiseFloorDbfs: Double,
    val dcOffset: Double,
)

data class SpectrumResult(
    val binCount: Int,
    val frequencyResolutionHz: Double,
    val magnitudes: DoubleArray,
    val dbMagnitudes: DoubleArray,
    val dominantFrequencyHz: Double?,
)

data class GccResult(
    val delaySamples: Double,
    val delayMicroseconds: Double,
    val peakStrength: Double,
    val secondaryPeakStrength: Double,
    val peakRatio: Double,
    val angleDegrees: Double?,
    val physicallyPlausible: Boolean?,
    val quality: String,
)

data class RecordingResult(
    val requestedRate: Int,
    val requestedChannels: Int,
    val success: Boolean,
    val actualRate: Int?,
    val actualChannels: Int?,
    val bufferBytes: Int?,
    val durationSeconds: Double,
    val error: String?,
    val wavPath: String?,
    val channelPaths: List<String>,
    val channelStats: List<ChannelStats>,
    val channelCorrelation: Double?,
    val channelsExactlyIdentical: Boolean?,
    val relativeDelaySamples: Double?,
    val microphones: List<MicrophoneSnapshot>,
    val microphoneQueryError: String?,
    val effects: List<EffectSnapshot>,
    val gcc: GccResult?,
    val timestamp: String,
    @kotlin.jvm.Transient val pcm: ShortArray? = null,
)

data class AcousticTrial(
    val referenceAngleDegrees: Double,
    val result: RecordingResult,
    val angularErrorDegrees: Double?,
)

data class PlaybackTestResult(
    val name: String,
    val success: Boolean,
    val sampleRate: Int,
    val channels: Int,
    val durationMs: Int,
    val filePath: String?,
    val error: String?,
    val timestamp: String,
)

data class EffectSnapshot(
    val name: String,
    val available: Boolean,
    val enabled: Boolean?,
    val disableResult: String,
)
