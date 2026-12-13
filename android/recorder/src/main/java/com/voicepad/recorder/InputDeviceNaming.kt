package com.voicepad.recorder

import android.media.AudioDeviceInfo
import android.os.Build

/**
 * Names an input device the way a person would read it: the phone's own
 * microphone as "Built-in microphone", a headset by its product name, and its
 * address when the platform exposes one. Only what [AudioRecorder] needs for
 * `routedDeviceName` — the list of microphones to choose from stays in the app.
 */
object InputDeviceNaming {
    // Literal values so the list also covers types newer than minSdk.
    private const val TYPE_BLE_HEADSET = 26
    private const val TYPE_REMOTE_SUBMIX = 25

    /**
     * The device's address where the platform exposes one (API 28+). Below that
     * the address isn't part of the public API at all, so devices of the same
     * type can't be told apart on 26/27.
     */
    fun addressOf(device: AudioDeviceInfo): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) device.address else ""

    /**
     * What to show the user. Phones often report their own model name for the
     * built-in mic, and some list several (bottom, back) by address.
     */
    fun name(type: Int, productName: String, address: String): String {
        val kind = kind(type) ?: "Microphone"
        val product = productName.trim()
        return when {
            type == AudioDeviceInfo.TYPE_BUILTIN_MIC ->
                if (address.isNotBlank() && !address.contains(':')) "$kind ($address)" else kind
            product.isEmpty() || product.equals(Build.MODEL, ignoreCase = true) -> kind
            else -> product
        }
    }

    private fun kind(type: Int): String? = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Built-in microphone"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired headset"
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB microphone"
        AudioDeviceInfo.TYPE_USB_HEADSET -> "USB headset"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth headset"
        TYPE_BLE_HEADSET -> "Bluetooth LE headset"
        AudioDeviceInfo.TYPE_LINE_ANALOG -> "Line in"
        AudioDeviceInfo.TYPE_LINE_DIGITAL -> "Digital line in"
        AudioDeviceInfo.TYPE_DOCK -> "Dock microphone"
        AudioDeviceInfo.TYPE_HDMI -> "HDMI input"
        // Telephony, FM tuner, echo reference, remote submix… aren't microphones.
        TYPE_REMOTE_SUBMIX -> null
        else -> null
    }
}
