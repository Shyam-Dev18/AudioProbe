package com.audioprobe.android

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            AudioProbeApp(
                autoRunMatrix = intent.getBooleanExtra(EXTRA_RUN_MATRIX, false),
                autoRunSpeakerTests = intent.getBooleanExtra(EXTRA_RUN_SPEAKER_TESTS, false),
            )
        }
    }

    companion object {
        const val EXTRA_RUN_MATRIX = "run_recording_matrix"
        const val EXTRA_RUN_SPEAKER_TESTS = "run_speaker_tests"
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AudioProbeApp(autoRunMatrix: Boolean, autoRunSpeakerTests: Boolean) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val device = remember { DeviceDiagnostics.collect(context) }
    val handler = remember { Handler(Looper.getMainLooper()) }
    val executor = remember { Executors.newSingleThreadExecutor() }
    val recordings = remember { mutableStateListOf<RecordingResult>() }
    val trials = remember { mutableStateListOf<AcousticTrial>() }
    val microphoneInfo = remember { mutableStateListOf<MicrophoneSnapshot>() }
    val playbackTests = remember { mutableStateListOf<PlaybackTestResult>() }
    var page by remember { mutableStateOf("Dashboard") }
    var status by remember { mutableStateOf("Ready. No recording has been performed yet.") }
    var isBusy by remember { mutableStateOf(false) }
    var selectedRate by remember { mutableStateOf(48_000) }
    var selectedChannels by remember { mutableStateOf(2) }
    var selectedSource by remember { mutableStateOf(AudioCapture.SOURCE_MIC) }
    var effectsDisabled by remember { mutableStateOf(false) }
    var spacingText by remember { mutableStateOf("") }
    var angleText by remember { mutableStateOf("") }
    var volume by remember { mutableStateOf(0.10f) }
    var latest by remember { mutableStateOf<RecordingResult?>(null) }
    var latestPcm by remember { mutableStateOf<ShortArray?>(null) }
    var latestChannel by remember { mutableStateOf(0) }
    var reportFiles by remember { mutableStateOf<ExportedReport?>(null) }
    var pendingCapture by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var pendingTrialAngle by remember { mutableStateOf<Double?>(null) }
    var permissionGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    fun handleCaptureResult(result: RecordingResult, trialAngle: Double?) {
        isBusy = false
        latest = result
        latestPcm = result.pcm
        latestChannel = 0
        recordings.add(result)
        microphoneInfo.clear()
        microphoneInfo.addAll(recordings.flatMap { it.microphones }.distinctBy { it.id })
        status = if (result.success) {
            "Capture complete: ${result.actualRate} Hz, ${result.actualChannels} channel(s)."
        } else {
            "Capture failed: ${result.error}"
        }
        if (trialAngle != null && result.success && result.pcm != null) {
            val gcc = Dsp.gccPhat(
                result.pcm,
                result.actualChannels ?: result.requestedChannels,
                result.actualRate ?: result.requestedRate,
                spacingText.toDoubleOrNull(),
            )
            val error = gcc?.angleDegrees?.let { wrapAngle(it - trialAngle) }
            trials.add(AcousticTrial(trialAngle, result.copy(gcc = gcc), error))
        }
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        permissionGranted = granted
        val pending = pendingCapture
        if (granted && pending != null) {
            pendingCapture = null
            startCapture(
                context, executor, handler, pending.first, pending.second, selectedSource,
                spacingText.toDoubleOrNull(), effectsDisabled,
                onStart = { isBusy = true; status = "Recording for ${AudioCapture.RECORD_SECONDS} seconds…" },
                onComplete = { result ->
                    handleCaptureResult(result, pendingTrialAngle)
                    pendingTrialAngle = null
                },
            )
        } else if (!granted) {
            pendingCapture = null
            pendingTrialAngle = null
            status = "Microphone permission denied; recording was not started."
        }
    }

    fun requestCapture(rate: Int, channels: Int, trialAngle: Double? = null) {
        if (isBusy) return
        pendingCapture = rate to channels
        pendingTrialAngle = trialAngle
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            pendingCapture = null
            startCapture(
                context, executor, handler, rate, channels, selectedSource,
                spacingText.toDoubleOrNull(), effectsDisabled,
                onStart = { isBusy = true; status = "Recording for ${AudioCapture.RECORD_SECONDS} seconds…" },
                onComplete = { result ->
                    handleCaptureResult(result, trialAngle)
                },
            )
        } else {
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    LaunchedEffect(autoRunMatrix, permissionGranted) {
        if (autoRunMatrix && permissionGranted && !isBusy) {
            val matrixSource = selectedSource
            val matrixSpacing = spacingText.toDoubleOrNull()
            val matrixEffectsDisabled = effectsDisabled
            val previousRecordings = recordings.toList()
            val previousTrials = trials.toList()
            val previousPlaybackTests = playbackTests.toList()
            isBusy = true
            status = "Automated capture matrix started; each test records 10 seconds."
            executor.execute {
                val completed = AudioCapture.configurations.map { (rate, channels) ->
                    handler.post { status = "Testing ${rate} Hz / ${channels} channel(s)…" }
                    AudioCapture.capture(
                        context = context,
                        requestedRate = rate,
                        requestedChannels = channels,
                        source = matrixSource,
                        spacingCm = matrixSpacing,
                        disableEffects = matrixEffectsDisabled,
                    )
                }
                val report = ReportExporter.export(
                    context, device, previousRecordings + completed, previousTrials, previousPlaybackTests,
                )
                File(context.filesDir, "diagnostics/matrix_complete.txt").writeText(
                    "Completed ${completed.size} requested configurations at ${System.currentTimeMillis()}.\n" +
                        "Report: ${report.json.absolutePath}\n",
                )
                handler.post {
                    recordings.addAll(completed)
                    latest = completed.lastOrNull()
                    latestPcm = latest?.pcm
                    microphoneInfo.clear()
                    microphoneInfo.addAll(recordings.flatMap { it.microphones }.distinctBy { it.id })
                    reportFiles = report
                    isBusy = false
                    status = "Automated matrix finished. Report saved; see the app's diagnostics directory."
                }
            }
        }
    }

    LaunchedEffect(autoRunSpeakerTests) {
        if (autoRunSpeakerTests) {
            val previousPlaybackTests = playbackTests.toList()
            val previousRecordings = recordings.toList()
            val previousTrials = trials.toList()
            isBusy = true
            status = "Playing short built-in speaker diagnostics at low digital amplitude…"
            executor.execute {
                val completed = AudioPlayback.runSmokeTest(context)
                val report = ReportExporter.export(
                    context,
                    device,
                    previousRecordings,
                    previousTrials,
                    previousPlaybackTests + completed,
                )
                handler.post {
                    playbackTests.addAll(completed)
                    reportFiles = report
                    isBusy = false
                    status = "Playback sequence finished. Acoustic output was not measured."
                }
            }
        }
    }

    DisposableEffect(executor) {
        onDispose { executor.shutdown() }
    }

    val pageNames = listOf(
        "Dashboard",
        "Microphone",
        "Speaker",
        "Analyzer",
        "Diagnostics",
        "Reports",
        "Settings",
    )
    Scaffold(
        topBar = {
            TopAppBar(title = { Text("AudioProbe") })
        },
        bottomBar = {
            NavigationBar {
                pageNames.forEach { name ->
                    NavigationBarItem(
                        selected = page == name,
                        onClick = { page = name },
                        icon = { Text(name.take(1)) },
                        label = { Text(name) },
                    )
                }
            }
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(status, style = MaterialTheme.typography.bodyMedium)
            when (page) {
                "Dashboard" -> OverviewScreen(device, recordings, microphoneInfo)
                "Microphone" -> {
                    MicrophoneScreen(device, microphoneInfo)
                    RecordingScreen(
                        selectedRate = selectedRate,
                        selectedChannels = selectedChannels,
                        selectedSource = selectedSource,
                        effectsDisabled = effectsDisabled,
                        isBusy = isBusy,
                        recordings = recordings,
                        latest = latest,
                        latestPcm = latestPcm,
                        latestChannel = latestChannel,
                        onRate = { selectedRate = it },
                        onChannels = { selectedChannels = it },
                        onSource = { selectedSource = it },
                        onEffectsDisabled = { effectsDisabled = it },
                        onRecord = { requestCapture(selectedRate, selectedChannels) },
                        onChannel = { latestChannel = it },
                        onShare = { latest?.wavPath?.let { path -> shareFile(context, File(path), "audio/wav") } },
                    )
                }
                "Analyzer" -> AnalyzerScreen(
                    latestPcm = latestPcm,
                    latest = latest,
                    latestChannel = latestChannel,
                    onChannel = { latestChannel = it },
                )
                "Diagnostics" -> AcousticScreen(
                    spacingText = spacingText,
                    angleText = angleText,
                    latest = latest,
                    latestPcm = latestPcm,
                    trials = trials,
                    isBusy = isBusy,
                    onSpacing = { spacingText = it },
                    onAngle = { angleText = it },
                    onRunTrial = {
                        val angle = angleText.toDoubleOrNull()
                        if (angle == null || angle !in -180.0..180.0) {
                            status = "Enter the actual speaker angle from -180 to +180 degrees."
                        } else if (selectedChannels != 2) {
                            status = "Select stereo before recording an acoustic trial."
                            selectedChannels = 2
                        } else {
                            requestCapture(selectedRate, 2, angle)
                        }
                    },
                    onShare = { latest?.wavPath?.let { path -> shareFile(context, File(path), "audio/wav") } },
                )
                "Settings" -> SettingsScreen(
                    isBusy = isBusy,
                    effectsDisabled = effectsDisabled,
                    selectedSource = selectedSource,
                    onEffectsDisabled = { effectsDisabled = it },
                    onSource = { selectedSource = it },
                )
                "Acoustic" -> AcousticScreen(
                    spacingText = spacingText,
                    angleText = angleText,
                    latest = latest,
                    latestPcm = latestPcm,
                    trials = trials,
                    isBusy = isBusy,
                    onSpacing = { spacingText = it },
                    onAngle = { angleText = it },
                    onRunTrial = {
                        val angle = angleText.toDoubleOrNull()
                        if (angle == null || angle !in -180.0..180.0) {
                            status = "Enter the actual speaker angle from -180 to +180 degrees."
                        } else if (selectedChannels != 2) {
                            status = "Select stereo before recording an acoustic trial."
                            selectedChannels = 2
                        } else {
                            requestCapture(selectedRate, 2, angle)
                        }
                    },
                    onShare = { latest?.wavPath?.let { path -> shareFile(context, File(path), "audio/wav") } },
                )
                "Speaker" -> SpeakerScreen(
                    volume = volume,
                    isBusy = isBusy,
                    onVolume = { volume = it },
                    onPlay = { tone, start, end, duration ->
                        if (!isBusy) {
                            val playbackVolume = volume
                            isBusy = true
                            status = "Playing local test audio…"
                            executor.execute {
                                val file = runCatching {
                                    if (tone) {
                                        AudioPlayback.playTone(context, start, playbackVolume)
                                    } else {
                                        AudioPlayback.playChirp(context, start, end, duration, playbackVolume)
                                    }
                                }.getOrElse { error ->
                                    handler.post {
                                        playbackTests.add(
                                            PlaybackTestResult(
                                                name = if (tone) "$start Hz tone" else "$start-$end Hz sweep",
                                                success = false,
                                                sampleRate = AudioPlayback.SAMPLE_RATE,
                                                channels = 1,
                                                durationMs = duration,
                                                filePath = null,
                                                error = error.message,
                                                timestamp = java.time.Instant.now().toString(),
                                            ),
                                        )
                                        isBusy = false
                                        status = "Playback failed: ${error.message}"
                                    }
                                    return@execute
                                }
                                handler.post {
                                    playbackTests.add(
                                        PlaybackTestResult(
                                            name = if (tone) "$start Hz tone" else "$start-$end Hz sweep",
                                            success = true,
                                            sampleRate = AudioPlayback.SAMPLE_RATE,
                                            channels = 1,
                                            durationMs = duration,
                                            filePath = file.absolutePath,
                                            error = null,
                                            timestamp = java.time.Instant.now().toString(),
                                        ),
                                    )
                                    isBusy = false
                                    status = "Playback completed; waveform saved to ${file.name}. Physical response not measured."
                                }
                            }
                        }
                    },
                )
                "Reports" -> ReportScreen(
                    device, recordings, trials, playbackTests, reportFiles, isBusy,
                    onExport = {
                        reportFiles = ReportExporter.export(
                            context, device, recordings.toList(), trials.toList(), playbackTests.toList(),
                        )
                        status = "JSON and TXT reports saved."
                    },
                    onShareJson = { reportFiles?.let { shareFile(context, it.json, "application/json") } },
                    onShareText = { reportFiles?.let { shareFile(context, it.text, "text/plain") } },
                    onRunMatrix = {
                        if (!permissionGranted) {
                            status = "Grant microphone permission, then use Run capture matrix again."
                            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        } else if (!isBusy) {
                            val matrixSource = selectedSource
                            val matrixSpacing = spacingText.toDoubleOrNull()
                            val matrixEffectsDisabled = effectsDisabled
                            val previousRecordings = recordings.toList()
                            val previousTrials = trials.toList()
                            val previousPlaybackTests = playbackTests.toList()
                            isBusy = true
                            executor.execute {
                                val completed = AudioCapture.configurations.map { (rate, channels) ->
                                    handler.post { status = "Testing ${rate} Hz / ${channels} channel(s)…" }
                                    AudioCapture.capture(
                                        context,
                                        rate,
                                        channels,
                                        matrixSource,
                                        matrixSpacing,
                                        matrixEffectsDisabled,
                                    )
                                }
                                val all = previousRecordings + completed
                                val report = ReportExporter.export(
                                    context, device, all, previousTrials, previousPlaybackTests,
                                )
                                File(context.filesDir, "diagnostics/matrix_complete.txt").writeText(
                                    "Completed ${completed.size} configurations. Report: ${report.json.absolutePath}",
                                )
                                handler.post {
                                    recordings.addAll(completed)
                                    latest = completed.lastOrNull()
                                    latestPcm = latest?.pcm
                                    reportFiles = report
                                    microphoneInfo.clear()
                                    microphoneInfo.addAll(recordings.flatMap { it.microphones }.distinctBy { it.id })
                                    isBusy = false
                                    status = "Capture matrix completed."
                                }
                            }
                        }
                    },
                )
            }
        }
    }
}

private fun startCapture(
    context: Context,
    executor: java.util.concurrent.ExecutorService,
    handler: Handler,
    rate: Int,
    channels: Int,
    source: Int,
    spacing: Double?,
    disableEffects: Boolean,
    onStart: () -> Unit,
    onComplete: (RecordingResult) -> Unit,
) {
    onStart()
    executor.execute {
        val result = AudioCapture.capture(context, rate, channels, source, spacing, disableEffects)
        handler.post { onComplete(result) }
    }
}

@Composable
private fun AnalyzerScreen(
    latestPcm: ShortArray?,
    latest: RecordingResult?,
    latestChannel: Int,
    onChannel: (Int) -> Unit,
) {
    var spectrum by remember { mutableStateOf<SpectrumResult?>(null) }
    LaunchedEffect(latestPcm, latest, latestChannel) {
        spectrum = null
        if (latestPcm != null && latest != null) {
            val channels = latest.actualChannels ?: latest.requestedChannels
            val rate = latest.actualRate ?: latest.requestedRate
            spectrum = withContext(Dispatchers.Default) {
                Dsp.spectrum(latestPcm, channels, rate, latestChannel)
            }
        }
    }

    InfoCard("Audio Analyzer") {
        if (latestPcm == null || latest == null) {
            Text("Record or load a WAV sample to inspect it. Analysis is performed locally.")
        } else {
            val channels = latest.actualChannels ?: latest.requestedChannels
            if (channels > 1) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    repeat(channels) { index ->
                        Button(onClick = { onChannel(index) }) { Text("Channel ${index + 1}") }
                    }
                }
            }
            Text("Channel ${latestChannel + 1} of $channels; ${latest.actualRate ?: latest.requestedRate} Hz")
            latest.channelStats.getOrNull(latestChannel)?.let { stats ->
                Text("RMS: %.6f".format(stats.rms))
                Text("Peak: ${stats.peak} / 32768")
                Text("Clipping: %.4f%%".format(stats.clippingPercent))
                Text("DC offset: %.6f".format(stats.dcOffset))
                Text("Estimated noise floor: %.1f dBFS".format(stats.noiseFloorDbfs))
            }
            spectrum?.let { result ->
                Text(
                    "Dominant frequency: " +
                        (result.dominantFrequencyHz?.let { "%.1f Hz".format(it) } ?: "Not available"),
                )
                Text("FFT bin resolution: %.2f Hz".format(result.frequencyResolutionHz))
                SpectrumChart(result)
                Text("Magnitude is shown in dB relative to the normalized FFT window. It is not a calibrated SPL spectrum.")
            }
        }
    }
    if (latestPcm != null) {
        InfoCard("Waveform") {
            val channels = latest?.actualChannels ?: latest?.requestedChannels ?: 1
            Waveform(latestPcm, channels, latestChannel)
        }
    }
}

@Composable
private fun SpectrumChart(spectrum: SpectrumResult) {
    Canvas(modifier = androidx.compose.ui.Modifier.fillMaxWidth().height(180.dp)) {
        val top = 8.dp.toPx()
        val bottom = size.height - 8.dp.toPx()
        val height = bottom - top
        val step = size.width / spectrum.binCount.coerceAtLeast(1).toFloat()
        var previousX = 0f
        var previousY = bottom
        for (index in 0 until spectrum.binCount) {
            val x = index * step
            val db = spectrum.dbMagnitudes[index].coerceIn(-120.0, 0.0)
            val y = bottom - ((db + 120.0) / 120.0 * height).toFloat()
            drawLine(
                color = androidx.compose.ui.graphics.Color(0xFF4DD0E1),
                start = androidx.compose.ui.geometry.Offset(previousX, previousY),
                end = androidx.compose.ui.geometry.Offset(x, y),
                strokeWidth = 2f,
            )
            previousX = x
            previousY = y
        }
    }
}

@Composable
private fun SettingsScreen(
    isBusy: Boolean,
    effectsDisabled: Boolean,
    selectedSource: Int,
    onEffectsDisabled: (Boolean) -> Unit,
    onSource: (Int) -> Unit,
) {
    InfoCard("Recording settings") {
        Text("Effects disabled for recording session")
        Switch(checked = effectsDisabled, onCheckedChange = onEffectsDisabled)
        Text("Request is passed to supported AudioEffect APIs; resulting state is shown after capture.")
        Text("Input source: ${AudioCapture.sourceName(selectedSource)}")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = !isBusy, onClick = { onSource(MediaRecorder.AudioSource.MIC) }) { Text("MIC") }
            Button(enabled = !isBusy, onClick = { onSource(MediaRecorder.AudioSource.UNPROCESSED) }) { Text("UNPROCESSED") }
            Button(enabled = !isBusy, onClick = { onSource(MediaRecorder.AudioSource.VOICE_RECOGNITION) }) { Text("VOICE RECOGNITION") }
        }
    }
    InfoCard("Privacy") {
        Text("Audio is processed locally. No cloud upload, analytics, advertising, or account is used.")
        Text("Only RECORD_AUDIO is requested. Exported files are controlled by Android sharing.")
    }
    InfoCard("Application") {
        Text("AudioProbe 1.0.0")
        Text("Minimum Android: 9 (API 28)")
    }
}

@Composable
private fun OverviewScreen(
    device: DeviceSnapshot,
    recordings: List<RecordingResult>,
    microphones: List<MicrophoneSnapshot>,
) {
    InfoCard("Device") {
        Text("${device.manufacturer} ${device.model} (${device.device})")
        Text("Android ${device.androidVersion}, SDK ${device.sdk}")
        Text("Brand: ${device.brand}")
        Text("Kernel: ${device.kernel ?: "Unknown"}")
        Text("Build: ${device.fingerprint}")
    }
    val successfulStereo = recordings.any { it.success && it.actualChannels == 2 }
    InfoCard("Feasibility") {
        Text(if (successfulStereo) "CONDITIONAL — stereo capture observed; physical independence pending." else "CONDITIONAL — physical validation pending.")
        Text("Android-reported active microphone IDs in captures: ${microphones.size}; not a physical count.")
        Text("Accessible stereo capture: ${if (successfulStereo) "observed; channel independence unverified" else "not yet demonstrated"}")
        Text("Physical geometry, timing stability, and acoustic response: Unknown.")
    }
    InfoCard("Recording profile") {
        Text("Requested test matrix: 48 kHz mono/stereo; 44.1 kHz mono/stereo; 96 kHz stereo.")
        Text("The displayed device-route profiles are not proof of AudioRecord compatibility.")
    }
    EndpointListCard("Input routes exposed by Android", device.inputDevices)
    EndpointListCard("Output routes exposed by Android", device.outputDevices)
}

@Composable
private fun MicrophoneScreen(device: DeviceSnapshot, microphones: List<MicrophoneSnapshot>) {
    InfoCard("Microphone inventory") {
        Text("Android MicrophoneInfo entries are queried during active AudioRecord sessions.")
        Text("HAL endpoints below are logical routes; neither source proves physical capsule count.")
        if (microphones.isEmpty()) {
            Text("No active MicrophoneInfo entries captured yet. Start a recording to query them.")
        } else {
            microphones.forEach { mic ->
                Text("${mic.id}: ${mic.type}, address=${mic.address}, location=${mic.location}")
                Text("Group ${mic.group}, index ${mic.indexInGroup}; position=${mic.position ?: "Not reported"}")
                Text("Orientation=${mic.orientation ?: "Not reported"}; mapping=${mic.channelMapping}")
                Text("Sensitivity=${mic.sensitivityDb ?: "Not reported"} dB; max SPL=${mic.maxSplDb ?: "Not reported"}")
                Text("Directionality=${mic.directionality}; response points=${mic.frequencyResponse.size}")
            }
        }
    }
    EndpointListCard("Logical input routes (not physical mic count)", device.inputDevices)
}

@Composable
private fun RecordingScreen(
    selectedRate: Int,
    selectedChannels: Int,
    selectedSource: Int,
    effectsDisabled: Boolean,
    isBusy: Boolean,
    recordings: List<RecordingResult>,
    latest: RecordingResult?,
    latestPcm: ShortArray?,
    latestChannel: Int,
    onRate: (Int) -> Unit,
    onChannels: (Int) -> Unit,
    onSource: (Int) -> Unit,
    onEffectsDisabled: (Boolean) -> Unit,
    onRecord: () -> Unit,
    onChannel: (Int) -> Unit,
    onShare: () -> Unit,
) {
    InfoCard("Recording configuration") {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(44_100, 48_000, 96_000).forEach { rate ->
                Button(onClick = { onRate(rate) }) { Text("${rate / 1000.0} kHz") }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { onChannels(1) }) { Text("Mono") }
            Button(onClick = { onChannels(2) }) { Text("Stereo") }
        }
        Text("Input source: ${AudioCapture.sourceName(selectedSource)}")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { onSource(MediaRecorder.AudioSource.MIC) }) { Text("MIC") }
            Button(onClick = { onSource(MediaRecorder.AudioSource.UNPROCESSED) }) { Text("UNPROCESSED") }
            Button(onClick = { onSource(MediaRecorder.AudioSource.VOICE_RECOGNITION) }) { Text("VOICE RECOGNITION") }
        }
        Text("Each capture requests exactly 10 seconds. No sample-rate/channel fallback is attempted.")
        Row {
            Text("Request effects disabled for this recording session")
            Switch(checked = effectsDisabled, onCheckedChange = onEffectsDisabled)
        }
        Button(enabled = !isBusy, onClick = onRecord) {
            Text(if (isBusy) "Working…" else "Record 10 seconds")
        }
    }
    if (latest != null) {
        InfoCard("Latest capture") {
            Text("Requested ${latest.requestedRate} Hz/${latest.requestedChannels}ch; ${if (latest.success) "actual ${latest.actualRate} Hz/${latest.actualChannels}ch" else "failed"}")
            Text("Duration: ${latest.durationSeconds}s; PCM buffer: ${latest.bufferBytes ?: "Unknown"} bytes")
            latest.error?.let { Text("Error: $it") }
            latest.channelStats.forEachIndexed { index, stats ->
                Text("Ch ${index + 1}: RMS=${"%.5f".format(stats.rms)}, peak=${stats.peak}, clipping=${"%.4f".format(stats.clippingPercent)}%, noise floor=${"%.1f".format(stats.noiseFloorDbfs)} dBFS, DC=${"%.5f".format(stats.dcOffset)}")
            }
            Text("Channel correlation: ${latest.channelCorrelation?.let { "%.6f".format(it) } ?: "Not available"}")
            latest.effects.forEach { effect ->
                Text("${effect.name}: available=${effect.available}, enabled=${effect.enabled ?: "Unknown"}; ${effect.disableResult}")
            }
            latest.wavPath?.let { Text("WAV: $it") }
            if (latest.channelPaths.isNotEmpty()) Text("Per-channel WAV: ${latest.channelPaths.joinToString()}")
            Button(onClick = onShare) { Text("Share latest WAV") }
        }
    }
    if (latestPcm != null && latest?.actualChannels == 2) {
        InfoCard("Captured waveform") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { onChannel(0) }) { Text("Channel 1") }
                Button(onClick = { onChannel(1) }) { Text("Channel 2") }
            }
            Waveform(latestPcm, 2, latestChannel)
        }
    }
    InfoCard("Test history (${recordings.size})") {
        recordings.takeLast(8).reversed().forEach {
            Text("${it.requestedRate} Hz / ${it.requestedChannels}ch: ${if (it.success) "OK (${it.actualRate} Hz/${it.actualChannels}ch)" else "FAILED (${it.error})"}")
        }
    }
}

@Composable
private fun AcousticScreen(
    spacingText: String,
    angleText: String,
    latest: RecordingResult?,
    latestPcm: ShortArray?,
    trials: List<AcousticTrial>,
    isBusy: Boolean,
    onSpacing: (String) -> Unit,
    onAngle: (String) -> Unit,
    onRunTrial: () -> Unit,
    onShare: () -> Unit,
) {
    InfoCard("Guided external-speaker test") {
        Text("Keep the phone stationary. Place an external speaker about 1 m away. Enter its actual angle relative to the mic baseline, play the same short chirp, then record 10 s. Repeat at known angles, ideally 10 times per position.")
        Text("Do not infer or auto-fill speaker angles. One recording is exploratory; reliable timing requires repetitions and physical geometry.")
        OutlinedTextField(
            value = spacingText,
            onValueChange = onSpacing,
            label = { Text("Measured microphone spacing (cm)") },
            singleLine = true,
        )
        OutlinedTextField(
            value = angleText,
            onValueChange = onAngle,
            label = { Text("Actual reference angle (-180 to +180 degrees)") },
            singleLine = true,
        )
        Button(enabled = !isBusy, onClick = onRunTrial) { Text("Record stereo trial (10 s)") }
        Text("This action records only. It does not position a source or verify the entered angle.")
    }
    val gcc = if (latestPcm != null && latest?.actualChannels == 2 && latest.actualRate != null) {
        Dsp.gccPhat(latestPcm, 2, latest.actualRate, spacingText.toDoubleOrNull())
    } else null
    InfoCard("GCC-PHAT (candidate measurement)") {
        if (gcc == null) {
            Text("No successful stereo PCM capture is available.")
        } else {
            Text("Delay: ${"%.3f".format(gcc.delaySamples)} samples / ${"%.2f".format(gcc.delayMicroseconds)} µs")
            Text("Peak=${"%.5f".format(gcc.peakStrength)}; secondary=${"%.5f".format(gcc.secondaryPeakStrength)}; ratio=${"%.3f".format(gcc.peakRatio)}")
            Text("Angle relative to entered baseline: ${gcc.angleDegrees?.let { "%.2f°".format(it) } ?: "Unknown; spacing missing or delay impossible"}")
            Text(gcc.quality)
            Text("Sign convention: R = X1 × conjugate(X2); positive delay means channel 1 leads channel 2.")
        }
        if (latestPcm != null && latest?.actualChannels == 2) Waveform(latestPcm, 2, 0)
        Button(onClick = onShare) { Text("Share latest stereo WAV") }
    }
    InfoCard("Physical trial history (${trials.size})") {
        if (trials.isEmpty()) Text("No physical trials recorded.")
        trials.takeLast(30).reversed().forEach { trial ->
            Text("Reference ${trial.referenceAngleDegrees}°; GCC angle=${trial.result.gcc?.angleDegrees?.let { "%.2f°".format(it) } ?: "Unknown"}; angular error=${trial.angularErrorDegrees?.let { "%.2f°".format(it) } ?: "Not computed"}")
        }
    }
    InfoCard("Validation status") {
        Text("Physical validation pending until independent channels, known geometry, repeatable timing, and response to source movement are demonstrated.")
    }
}

@Composable
private fun SpeakerScreen(
    volume: Float,
    isBusy: Boolean,
    onVolume: (Float) -> Unit,
    onPlay: (Boolean, Double, Double, Int) -> Unit,
) {
    InfoCard("Built-in speaker test") {
        Text("Playback tests whether the audio stack can render the signal. It does not measure acoustic output, frequency response, or distortion.")
        Text("Keep the volume low. The diagnostic caps generated amplitude at 25% full scale.")
        Slider(value = volume, onValueChange = onVolume, valueRange = 0f..0.25f)
        Text("Digital amplitude: ${(volume * 100).toInt()}%")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(500.0, 1_000.0, 2_000.0, 4_000.0).forEach { frequency ->
                Button(enabled = !isBusy, onClick = { onPlay(true, frequency, frequency, 700) }) {
                    Text("${frequency.toInt()} Hz")
                }
            }
        }
        Button(enabled = !isBusy, onClick = { onPlay(false, 500.0, 4_000.0, 500) }) {
            Text("Play 500 Hz–4 kHz chirp")
        }
        Text("A tone/chirp is saved as a WAV in app-private diagnostics storage.")
        Text("When recording the phone's own speaker, acoustic coupling and reflections can invalidate TDOA.")
    }
}

@Composable
private fun ReportScreen(
    device: DeviceSnapshot,
    recordings: List<RecordingResult>,
    trials: List<AcousticTrial>,
    playbackTests: List<PlaybackTestResult>,
    reportFiles: ExportedReport?,
    isBusy: Boolean,
    onExport: () -> Unit,
    onShareJson: () -> Unit,
    onShareText: () -> Unit,
    onRunMatrix: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var libraryRefresh by remember { mutableStateOf(0) }
    val libraryFiles = remember(libraryRefresh, recordings.size) {
        context.filesDir.walkTopDown()
            .filter { it.isFile && it.extension.equals("wav", ignoreCase = true) }
            .sortedByDescending { it.lastModified() }
            .take(100)
            .toList()
    }
    val duplicateStereo = recordings.count { it.success && it.actualChannels == 2 } >= 2 &&
        recordings.filter { it.success && it.actualChannels == 2 }
            .all { it.channelsExactlyIdentical == true }
    val classification = if (duplicateStereo) "FAIL" else "CONDITIONAL"
    InfoCard("Feasibility report") {
        Text("Classification: $classification")
        Text(
            if (duplicateStereo) {
                "Repeated stereo buffers contain exactly identical samples and are unsuitable for TDOA."
            } else {
                "ADB/app profiles or stereo capture do not prove separate acoustic channels."
            },
        )
        Text("Physical test trials saved: ${trials.size}")
        Text("AudioTrack playback attempts: ${playbackTests.count { it.success }}/${playbackTests.size} succeeded; response not measured.")
        Text("External speaker tests remain manual.")
    }
    Button(enabled = !isBusy, onClick = onRunMatrix) { Text("Run complete capture matrix (up to 50 s)") }
    Button(onClick = onExport) { Text("Export JSON and TXT reports") }
    reportFiles?.let { files ->
        Text("JSON: ${files.json.absolutePath}")
        Text("TXT: ${files.text.absolutePath}")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onShareJson) { Text("Share JSON") }
            Button(onClick = onShareText) { Text("Share TXT") }
        }
    }
    InfoCard("Next physical validation steps") {
        Text("1. Measure the actual microphone aperture spacing and orientation.")
        Text("2. Record stereo PCM with a fixed chirp source at known left/right positions.")
        Text("3. Repeat each position and check delay sign reversal and spread.")
        Text("4. Verify channel independence and stable group delay across starts.")
        Text("5. Measure speaker and microphone acoustic response with external equipment.")
        Text("No app-exported report should claim PASS before those tests.")
    }
    InfoCard("Local recording library (${libraryFiles.size})") {
        if (libraryFiles.isEmpty()) {
            Text("No WAV recordings or playback samples are stored yet.")
        } else {
            libraryFiles.take(30).forEach { file ->
                Text(file.name)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { shareFile(context, file, "audio/wav") }) { Text("Share") }
                    Button(onClick = {
                        runCatching { file.delete() }
                        libraryRefresh++
                    }) { Text("Delete") }
                }
            }
        }
    }
    Text("Device: ${device.model}; recordings: ${recordings.size}; trials: ${trials.size}")
}

@Composable
private fun EndpointListCard(title: String, endpoints: List<AudioEndpoint>) {
    InfoCard(title) {
        if (endpoints.isEmpty()) Text("No routes reported.")
        endpoints.forEach { endpoint ->
            Text("${endpoint.type}: ${endpoint.productName} (ID ${endpoint.id}, ${endpoint.address})")
            Text("Rates=${endpoint.sampleRates.ifEmpty { listOf("Not reported") }}; channels=${endpoint.channelCounts.ifEmpty { listOf("Not reported") }}")
            Text("Masks=${endpoint.channelMasks.ifEmpty { listOf("Not reported") }}; encodings=${endpoint.encodings.ifEmpty { listOf("Not reported") }}")
        }
    }
}

@Composable
private fun InfoCard(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(
            Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
private fun Waveform(samples: ShortArray, channels: Int, channel: Int) {
    val color = MaterialTheme.colorScheme.primary
    Canvas(Modifier.fillMaxWidth().height(110.dp)) {
        if (samples.isEmpty() || channels < 1) return@Canvas
        val frames = samples.size / channels
        if (frames < 2) return@Canvas
        val pointCount = minOf(600, frames)
        val middle = size.height / 2f
        val amplitude = size.height * 0.45f
        for (point in 1 until pointCount) {
            val previousIndex = (point - 1) * (frames - 1) / (pointCount - 1)
            val index = point * (frames - 1) / (pointCount - 1)
            val previous = samples[previousIndex * channels + channel].toFloat() / Short.MAX_VALUE
            val current = samples[index * channels + channel].toFloat() / Short.MAX_VALUE
            drawLine(
                color = color,
                start = androidx.compose.ui.geometry.Offset(
                    (point - 1) * size.width / (pointCount - 1),
                    middle - previous * amplitude,
                ),
                end = androidx.compose.ui.geometry.Offset(
                    point * size.width / (pointCount - 1),
                    middle - current * amplitude,
                ),
                strokeWidth = 1.dp.toPx(),
                cap = StrokeCap.Round,
            )
        }
        drawLine(
            color = androidx.compose.ui.graphics.Color.Gray,
            start = androidx.compose.ui.geometry.Offset(0f, middle),
            end = androidx.compose.ui.geometry.Offset(size.width, middle),
            strokeWidth = 1.dp.toPx(),
        )
    }
}

private fun shareFile(context: Context, file: File, mimeType: String) {
    if (!file.isFile) return
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = mimeType
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, "Export AudioProbe file"))
}

private fun wrapAngle(degrees: Double): Double {
    var angle = degrees % 360.0
    if (angle > 180.0) angle -= 360.0
    if (angle < -180.0) angle += 360.0
    return abs(angle)
}
