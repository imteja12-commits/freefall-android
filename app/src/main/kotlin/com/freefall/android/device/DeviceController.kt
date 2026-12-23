/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.device

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import com.freefall.android.agent.VolumeAction
import java.util.concurrent.atomic.AtomicBoolean

class DeviceController(private val context: Context) {

    private val torchStateKnown = AtomicBoolean(false)

    @Volatile
    private var lastTorchOn: Boolean = false

    fun setTorch(desiredOn: Boolean?): Result<String> = runCatching {
        val camManager = context.getSystemService(CameraManager::class.java)
            ?: error("Camera service unavailable")
        val cameraId = camManager.cameraIdList.firstOrNull { id ->
            val chars = camManager.getCameraCharacteristics(id)
            val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            val lensFacing = chars.get(CameraCharacteristics.LENS_FACING)
            hasFlash && lensFacing == CameraCharacteristics.LENS_FACING_BACK
        } ?: camManager.cameraIdList.firstOrNull { id ->
            camManager.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: error("No flashlight available on this device")

        registerTorchListenerOnce(camManager)
        val targetState = desiredOn ?: !lastTorchOn
        camManager.setTorchMode(cameraId, targetState)
        lastTorchOn = targetState
        if (targetState) "Flashlight turned on" else "Flashlight turned off"
    }

    fun adjustVolume(action: VolumeAction): Result<String> = runCatching {
        val audio = context.getSystemService(AudioManager::class.java)
            ?: error("Audio service unavailable")
        val direction = when (action) {
            VolumeAction.UP -> AudioManager.ADJUST_RAISE
            VolumeAction.DOWN -> AudioManager.ADJUST_LOWER
            VolumeAction.MUTE -> AudioManager.ADJUST_MUTE
            VolumeAction.UNMUTE -> AudioManager.ADJUST_UNMUTE
        }
        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
        when (action) {
            VolumeAction.UP -> "Volume up"
            VolumeAction.DOWN -> "Volume down"
            VolumeAction.MUTE -> "Volume muted"
            VolumeAction.UNMUTE -> "Volume unmuted"
        }
    }

    private fun registerTorchListenerOnce(camManager: CameraManager) {
        if (torchStateKnown.compareAndSet(false, true)) {
            camManager.registerTorchCallback(
                object : CameraManager.TorchCallback() {
                    override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
                        lastTorchOn = enabled
                    }
                },
                Handler(Looper.getMainLooper()),
            )
        }
    }
}
