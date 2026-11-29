package com.p2m.bodyscan.measure

/** Returned as Result.failure when the captured data is too poor to build a model from. */
class MeasurementException(val reason: String, cause: Throwable? = null) : Exception(reason, cause)
