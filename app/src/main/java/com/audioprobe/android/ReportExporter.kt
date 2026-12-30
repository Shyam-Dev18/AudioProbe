package com.audioprobe.android

import android.content.Context
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.format.DateTimeFormatter

data class ExportedReport(val json: File, val text: File)

object ReportExporter {
    fun export(
        context: Context,
        device: DeviceSnapshot,
        recordings: List<RecordingResult>,
        trials: List<AcousticTrial>,
        playbackTests: List<PlaybackTestResult> = emptyList(),
    ): ExportedReport {
        val directory = File(context.filesDir, "diagnostics/reports").apply { mkdirs() }
        val model = device.model.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val timestamp = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")
            .withZone(java.time.ZoneOffset.UTC)
            .format(Instant.now())
        val jsonFile = File(directory, "${model}_$timestamp.json")
        val textFile = File(directory, "${model}_$timestamp.txt")
        jsonFile.writeText(createJson(device, recordings, trials, playbackTests).toString(2))
        textFile.writeText(createText(device, recordings, trials, playbackTests))
        return ExportedReport(jsonFile, textFile)
    }

    fun createJson(
        device: DeviceSnapshot,
        recordings: List<RecordingResult>,
        trials: List<AcousticTrial>,
        playbackTests: List<PlaybackTestResult> = emptyList(),
    ): JSONObject {
        val stereoRecordings = recordings.filter { it.success && it.actualChannels == 2 }
        val stereoSuccess = stereoRecordings.isNotEmpty()
        val stereoAttempted = recordings.any { it.requestedChannels == 2 }
        val monoSuccess = recordings.any { it.success && it.actualChannels == 1 }
        val duplicateStereo = stereoRecordings.size >= 2 &&
            stereoRecordings.all { it.channelsExactlyIdentical == true }
        val feasibility = when {
            !stereoSuccess && stereoAttempted && monoSuccess ->
                "FAIL"
            duplicateStereo ->
                "FAIL"
            else -> "CONDITIONAL"
        }
        val lastStereo = recordings.lastOrNull { it.success && it.actualChannels == 2 }
        val microphones = recordings.flatMap { it.microphones }.distinctBy { it.id }
        val physicalTestCompleted = trials.size >= 50 &&
            listOf(-60.0, -30.0, 0.0, 30.0, 60.0).all { angle ->
                trials.count { it.referenceAngleDegrees == angle && it.result.success } >= 10
            }

        return JSONObject().apply {
            put("device", JSONObject().apply {
                put("manufacturer", device.manufacturer)
                put("brand", device.brand)
                put("model", device.model)
                put("device", device.device)
                put("android_version", device.androidVersion)
                put("sdk", device.sdk)
                put("build_fingerprint", device.fingerprint)
                put("kernel", device.kernel.jsonValue())
            })
            put("microphones", JSONObject().apply {
                put("reported_count", microphones.size)
                put("count_scope", "Distinct MicrophoneInfo IDs returned by active AudioRecord sessions; not a verified physical count.")
                put(
                    "query_errors",
                    JSONArray().apply {
                        recordings.mapNotNull { it.microphoneQueryError }.distinct().forEach { put(it) }
                    },
                )
                put("details", JSONArray().apply { microphones.forEach { put(it.toJson()) } })
                put("physical_positions_known", microphones.any { it.position != null })
                put("physical_positions_note", "Android metadata positions are not independently measured; Unknown unless reported.")
            })
            put("audio_inputs", JSONObject().apply {
                put("devices", JSONArray().apply { device.inputDevices.forEach { put(it.toJson()) } })
                put("accessible_channels", JSONArray().apply {
                    put(JSONObject().put("channels", 1).put("status", if (monoSuccess) "Actual mono capture succeeded" else "Not demonstrated"))
                    put(JSONObject().put("channels", 2).put("status", if (stereoSuccess) "Actual stereo capture succeeded; independence unverified" else "Not demonstrated"))
                })
                put("supported_configurations", JSONArray().apply {
                    AudioCapture.configurations.forEach { (rate, channels) ->
                        val outcome = recordings.lastOrNull {
                            it.requestedRate == rate && it.requestedChannels == channels
                        }
                        put(JSONObject().apply {
                            put("sample_rate_hz", rate)
                            put("channels", channels)
                            put("status", when {
                                outcome == null -> "Not tested"
                                outcome.success -> "Capture succeeded"
                                else -> "Capture failed"
                            })
                            put("actual_rate_hz", outcome?.actualRate.jsonValue())
                            put("actual_channels", outcome?.actualChannels.jsonValue())
                            put("error", outcome?.error.jsonValue())
                        })
                    }
                })
            })
            put("audio_outputs", JSONObject().apply {
                put("devices", JSONArray().apply { device.outputDevices.forEach { put(it.toJson()) } })
                put("property_output_sample_rate_hz", device.outputPropertyRate.jsonValue())
                put("playback_tests", JSONArray().apply {
                    playbackTests.forEach { put(it.toJson()) }
                })
                put("supported_configurations_note", "Device endpoint profiles are reported by AudioManager; actual acoustic response is not measured.")
            })
            put("recording_tests", JSONArray().apply {
                recordings.forEach { put(it.toJson()) }
            })
            put("channel_analysis", JSONObject().apply {
                put("correlation", lastStereo?.channelCorrelation.jsonValue())
                put("relative_delay_us", lastStereo?.gcc?.delayMicroseconds.jsonValue())
                put("exactly_identical_stereo_captures", stereoRecordings.count { it.channelsExactlyIdentical == true })
                put("independence_status", when {
                    duplicateStereo -> "EXACT_DUPLICATE_STEREO_SAMPLES_IN_REPEATED_CAPTURES; unsuitable for TDOA"
                    lastStereo == null && stereoAttempted -> "NO_STEREO_CAPTURE_DEMONSTRATED"
                    lastStereo != null && lastStereo.channelCorrelation != null &&
                        kotlin.math.abs(lastStereo.channelCorrelation) > 0.999 ->
                        "POSSIBLE_DUPLICATE_OR_STRONGLY_MIXED; actual stimulus required"
                    lastStereo != null -> "INSUFFICIENT_EVIDENCE; spatial acoustic test required"
                    else -> "UNKNOWN"
                })
                put("interpretation", "A stereo PCM stream is not proof of independent physical microphones.")
            })
            put("audio_effects", JSONArray().apply {
                recordings.lastOrNull()?.effects?.forEach { put(it.toJson()) }
            })
            put("gcc_phat", JSONObject().apply {
                put("tested", lastStereo?.gcc != null)
                put("results", JSONArray().apply {
                    recordings.filter { it.gcc != null }.forEach { put(it.gcc!!.toJson()) }
                })
                put("physical_validation", "PHYSICAL VALIDATION PENDING")
            })
            put("physical_testing", JSONObject().apply {
                put("completed", physicalTestCompleted)
                put("results", JSONArray().apply {
                    trials.forEach { trial ->
                        put(JSONObject().apply {
                            put("reference_angle_degrees", trial.referenceAngleDegrees)
                            put("angular_error_degrees", trial.angularErrorDegrees.jsonValue())
                            put("recording", trial.result.toJson())
                        })
                    }
                })
            })
            put("feasibility", JSONObject().apply {
                put("classification", feasibility)
                put("reason", when {
                    duplicateStereo -> "All repeated stereo captures had exactly identical channel samples; the captured channels are unsuitable for TDOA."
                    feasibility == "FAIL" -> "Stereo recording was attempted but not demonstrated."
                    else -> "Multiple channel formats or routes do not establish mic independence, geometry, or stable timing."
                })
                put("physical_validation", "PHYSICAL VALIDATION PENDING")
            })
            put("generated_at", Instant.now().toString())
            put("application_version", "1.0")
            put("android_build_sdk", Build.VERSION.SDK_INT)
        }
    }

    private fun createText(
        device: DeviceSnapshot,
        recordings: List<RecordingResult>,
        trials: List<AcousticTrial>,
        playbackTests: List<PlaybackTestResult>,
    ): String = buildString {
        appendLine("AudioProbe diagnostic report")
        appendLine("Device: ${device.manufacturer} ${device.model} (${device.device})")
        appendLine("Android ${device.androidVersion}, SDK ${device.sdk}")
        appendLine("Build: ${device.fingerprint}")
        appendLine("Kernel: ${device.kernel ?: "Unknown"}")
        appendLine()
        appendLine("Input audio routes:")
        device.inputDevices.forEach { appendLine("- ${it.type} ${it.productName}, id=${it.id}, address=${it.address}") }
        appendLine()
        appendLine("Output audio routes:")
        device.outputDevices.forEach { appendLine("- ${it.type} ${it.productName}, id=${it.id}, address=${it.address}") }
        appendLine("Playback tests:")
        playbackTests.forEach {
            appendLine("- ${it.name}: ${if (it.success) "AudioTrack playback completed" else "FAILED: ${it.error}"}; ${it.sampleRate} Hz/${it.channels}ch; file=${it.filePath}")
        }
        appendLine()
        appendLine("Recording tests:")
        recordings.forEach { result ->
            appendLine(
                "- requested ${result.requestedRate} Hz/${result.requestedChannels}ch: " +
                    if (result.success) {
                        "actual ${result.actualRate} Hz/${result.actualChannels}ch, ${result.durationSeconds}s, ${result.wavPath}"
                    } else {
                        "FAILED: ${result.error}"
                    },
            )
            result.channelStats.forEachIndexed { index, stats ->
                appendLine(
                    "  channel ${index + 1}: RMS=${stats.rms}, peak=${stats.peak}, " +
                        "clipping=${stats.clippingPercent}%, noiseFloor=${stats.noiseFloorDbfs} dBFS, DC=${stats.dcOffset}",
                )
            }
            result.gcc?.let {
                appendLine(
                    "  GCC-PHAT candidate delay=${it.delaySamples} samples (${it.delayMicroseconds} us); " +
                        "quality=${it.quality}; angle=${it.angleDegrees ?: "Unknown"}",
                )
            }
            result.error?.let { appendLine("  error=$it") }
        }
        appendLine()
        appendLine("Physical acoustic trials: ${trials.size}; PHYSICAL VALIDATION PENDING")
        appendLine("Classification: ${createJson(device, recordings, trials, playbackTests).getJSONObject("feasibility").getString("classification")}")
        appendLine("A numeric GCC-PHAT result alone is not evidence of valid localization.")
    }

    private fun AudioEndpoint.toJson() = JSONObject().apply {
        put("id", id)
        put("type", type)
        put("product_name", productName)
        put("address", address)
        put("sample_rates_hz", sampleRates.toJsonArray())
        put("channel_counts", channelCounts.toJsonArray())
        put("channel_masks", channelMasks.toJsonArray())
        put("encodings", encodings.toJsonArray())
    }

    private fun MicrophoneSnapshot.toJson() = JSONObject().apply {
        put("id", id)
        put("type", type)
        put("address", address)
        put("location", location)
        put("group_id", group)
        put("index_in_group", indexInGroup)
        put("position", position?.toJsonArray() ?: JSONObject.NULL)
        put("orientation", orientation?.toJsonArray() ?: JSONObject.NULL)
        put("channel_mapping", channelMapping.toJsonArray())
        put("sensitivity_db", sensitivityDb.jsonValue())
        put("maximum_spl_db", maxSplDb.jsonValue())
        put("directionality", directionality)
        put("frequency_response", JSONArray().apply {
            frequencyResponse.forEach { (frequency, level) ->
                put(JSONObject().put("frequency_hz", frequency).put("level_db", level))
            }
        })
    }

    private fun RecordingResult.toJson() = JSONObject().apply {
        put("requested_sample_rate_hz", requestedRate)
        put("requested_channels", requestedChannels)
        put("success", success)
        put("actual_sample_rate_hz", actualRate.jsonValue())
        put("actual_channels", actualChannels.jsonValue())
        put("buffer_bytes", bufferBytes.jsonValue())
        put("duration_seconds", durationSeconds)
        put("error", error.jsonValue())
        put("wav_path", wavPath.jsonValue())
        put("channel_wav_paths", channelPaths.toJsonArray())
        put("channel_stats", JSONArray().apply {
            channelStats.forEach { stats ->
                put(JSONObject().apply {
                    put("mean", stats.mean)
                    put("rms", stats.rms)
                    put("peak_pcm", stats.peak)
                    put("clipping_percent", stats.clippingPercent)
                    put("noise_floor_dbfs", stats.noiseFloorDbfs)
                    put("dc_offset", stats.dcOffset)
                    put("snr_db", JSONObject.NULL)
                })
            }
        })
        put("channel_correlation", channelCorrelation.jsonValue())
        put("channels_exactly_identical", channelsExactlyIdentical.jsonValue())
        put("relative_delay_samples", relativeDelaySamples.jsonValue())
        put("microphones_reported_during_session", JSONArray().apply {
            microphones.forEach { put(it.toJson()) }
        })
        put("microphone_query_error", microphoneQueryError.jsonValue())
        put("audio_effects", JSONArray().apply { effects.forEach { put(it.toJson()) } })
        put("gcc_phat", gcc?.toJson() ?: JSONObject.NULL)
        put("timestamp", timestamp)
        put("snr_note", "No acoustic reference signal was supplied; SNR is not calculated.")
    }

    private fun GccResult.toJson() = JSONObject().apply {
        put("delay_samples", delaySamples)
        put("delay_microseconds", delayMicroseconds)
        put("peak_strength", peakStrength)
        put("secondary_peak_strength", secondaryPeakStrength)
        put("peak_to_secondary_ratio", peakRatio.takeIf { it.isFinite() }.jsonValue())
        put("angle_degrees", angleDegrees.jsonValue())
        put("physically_plausible_for_entered_spacing", physicallyPlausible.jsonValue())
        put("quality", quality)
        put("sign_convention", "R = X1 * conjugate(X2); positive delay means channel 1 leads channel 2.")
    }

    private fun EffectSnapshot.toJson() = JSONObject().apply {
        put("name", name)
        put("available", available)
        put("enabled", enabled.jsonValue())
        put("disable_result", disableResult)
    }

    private fun PlaybackTestResult.toJson() = JSONObject().apply {
        put("name", name)
        put("success", success)
        put("sample_rate_hz", sampleRate)
        put("channels", channels)
        put("duration_ms", durationMs)
        put("file_path", filePath.jsonValue())
        put("error", error.jsonValue())
        put("timestamp", timestamp)
        put("acoustic_response_measured", false)
    }

    private fun List<*>.toJsonArray() = JSONArray().apply { forEach { put(it) } }
    private fun Double?.jsonValue(): Any = this?.takeIf { it.isFinite() } ?: JSONObject.NULL
    private fun Float?.jsonValue(): Any = this?.takeIf { it.isFinite() } ?: JSONObject.NULL
    private fun Int?.jsonValue(): Any = this ?: JSONObject.NULL
    private fun Boolean?.jsonValue(): Any = this ?: JSONObject.NULL
    private fun String?.jsonValue(): Any = this ?: JSONObject.NULL
}
