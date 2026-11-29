package com.p2m.bodyscan.camera

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Which lens the app uses. Front camera (default) suits a person watching the screen; the back camera suits an
 * operator holding the phone while a customer stands in front of it. Read by the camera host (lens selection) and the
 * vision engine (mirroring: only the front camera preview is mirrored). In memory only.
 */
@Singleton
class CameraSettings @Inject constructor() {
    private val _useFront = MutableStateFlow(true)
    val useFront: StateFlow<Boolean> = _useFront.asStateFlow()
    fun setUseFront(front: Boolean) { _useFront.value = front }
}
