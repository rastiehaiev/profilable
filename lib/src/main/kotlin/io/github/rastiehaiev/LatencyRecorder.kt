package io.github.rastiehaiev

import kotlin.time.measureTimedValue

class LatencyRecorder(
    val metricName: String,
    val group: String,
    val source: String,
    val operation: String,
) {
    inline fun <T> record(func: () -> T): T {
        val (result, timeSpent) = measureTimedValue { func() }
        // some real latency recording logic can go here,
        // e.g., writing metrics to Datadog, etc.
        println("[$metricName]\ngroup: $group\nsource: $source\noperation: $operation\nTime spent: '$timeSpent'.")
        return result
    }
}
