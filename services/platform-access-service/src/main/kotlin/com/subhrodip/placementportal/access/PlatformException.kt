package com.subhrodip.placementportal.access

import com.subhrodip.placementportal.errors.GovernedException

open class PlatformException @JvmOverloads constructor(
    val error: PlatformError,
    cause: Throwable? = null,
) : GovernedException(error.definition(), cause) {
    fun error(): PlatformError = error
}
