package com.audioprobe.android

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import java.io.File

object DeviceDiagnostics {
    fun collect(context: Context): DeviceSnapshot {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val inputs = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
            .map { it.toEndpoint() }
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .map { it.toEndpoint() }

        return DeviceSnapshot(
            manufacturer = Build.MANUFACTURER.orUnknown(),
            brand = Build.BRAND.orUnknown(),
            model = Build.MODEL.orUnknown(),
            device = Build.DEVICE.orUnknown(),
            androidVersion = Build.VERSION.RELEASE.orUnknown(),
            sdk = Build.VERSION.SDK_INT,
            fingerprint = Build.FINGERPRINT.orUnknown(),
            kernel = runCatching { File("/proc/version").readText().trim() }
                .getOrNull(),
            inputDevices = inputs,
            outputDevices = outputs,
            outputPropertyRate = audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE),
        )
    }

    private fun AudioDeviceInfo.toEndpoint() = AudioEndpoint(
        id = id,
        type = typeName(type),
        productName = productName.toString().ifBlank { "Unknown" },
        address = address.orEmpty().ifBlank { "Not reported" },
        sampleRates = sampleRates.toList(),
        channelCounts = channelCounts.toList(),
        channelMasks = channelMasks.toList(),
        encodings = encodings.map { encodingName(it) },
    )

    private fun typeName(type: Int): String = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "Built-in earpiece"
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Built-in speaker"
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Built-in microphone"
        AudioDeviceInfo.TYPE_TELEPHONY -> "Telephony"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired headset"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "Wired headphones"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth SCO"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth A2DP"
        AudioDeviceInfo.TYPE_USB_DEVICE -> "USB device"
        AudioDeviceInfo.TYPE_USB_HEADSET -> "USB headset"
        AudioDeviceInfo.TYPE_HDMI -> "HDMI"
        AudioDeviceInfo.TYPE_LINE_ANALOG -> "Analog line"
        AudioDeviceInfo.TYPE_LINE_DIGITAL -> "Digital line"
        AudioDeviceInfo.TYPE_FM_TUNER -> "FM tuner"
        AudioDeviceInfo.TYPE_REMOTE_SUBMIX -> "Remote submix"
        else -> "Audio device type $type"
    }

    private fun encodingName(encoding: Int): String = when (encoding) {
        android.media.AudioFormat.ENCODING_PCM_16BIT -> "PCM 16-bit"
        android.media.AudioFormat.ENCODING_PCM_8BIT -> "PCM 8-bit"
        android.media.AudioFormat.ENCODING_PCM_FLOAT -> "PCM float"
        android.media.AudioFormat.ENCODING_PCM_24BIT_PACKED -> "PCM 24-bit packed"
        android.media.AudioFormat.ENCODING_PCM_32BIT -> "PCM 32-bit"
        else -> "Encoding $encoding"
    }

    private fun String?.orUnknown(): String = this?.takeIf { it.isNotBlank() } ?: "Unknown"
}
