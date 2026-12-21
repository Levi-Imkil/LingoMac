package com.lingomac.android.live

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AudioRouteState(
    val isHeadsetConnected: Boolean = false,
    val label: String = "扬声器"
)

class AudioRouteMonitor(context: Context) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val _routeState = MutableStateFlow(computeCurrentRoute())
    val routeState: StateFlow<AudioRouteState> = _routeState.asStateFlow()

    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            _routeState.value = computeCurrentRoute()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            _routeState.value = computeCurrentRoute()
        }
    }

    fun start() {
        _routeState.value = computeCurrentRoute()
        runCatching {
            audioManager?.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))
        }
    }

    fun stop() {
        runCatching {
            audioManager?.unregisterAudioDeviceCallback(callback)
        }
    }

    private fun computeCurrentRoute(): AudioRouteState {
        val outputs = audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS).orEmpty()
        for (device in outputs) {
            when (device.type) {
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> {
                    return AudioRouteState(true, device.productName?.toString()?.takeIf { it.isNotBlank() } ?: "蓝牙耳机")
                }
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> {
                    return AudioRouteState(true, "有线耳机")
                }
                AudioDeviceInfo.TYPE_USB_HEADSET -> {
                    return AudioRouteState(true, "USB 耳机")
                }
                else -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && device.type == AudioDeviceInfo.TYPE_BLE_HEADSET) {
                        return AudioRouteState(true, device.productName?.toString()?.takeIf { it.isNotBlank() } ?: "LE Audio 耳机")
                    }
                }
            }
        }
        return AudioRouteState(false, "手机扬声器")
    }
}
