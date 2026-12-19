package com.screenai.assistant.overlay

import android.graphics.Bitmap
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/** In-process channel from the capture components back to the floating bubble. */
object CaptureBus {
    sealed interface Result {
        class Success(val bitmap: Bitmap) : Result
        class Failure(val message: String) : Result
    }

    private val _events = MutableSharedFlow<Result>(extraBufferCapacity = 4)
    val events: SharedFlow<Result> = _events

    fun emit(result: Result) {
        _events.tryEmit(result)
    }
}
