package com.rastiehaiev.sample

import io.github.rastiehaiev.IrDump
import io.github.rastiehaiev.LatencyRecorder
import io.github.rastiehaiev.Profilable
import io.github.rastiehaiev.ProfiledCall

fun main() {
    val myService = MyServiceProfilable2()

    val id = "12345"
    myService.create(id)
    println(myService.find(id))
}

@IrDump
class MyService {
    fun create(id: String) {
        println("Creating something with ID=$id")
    }

    fun find(id: String): String = id
}

@IrDump
class MyServiceProfilable1 {
    private val `$latencyRecorder$create` = LatencyRecorder(
        metricName = "com.rastiehaiev.sample.latency",
        group = "general",
        source = "MyServiceProfilable1",
        operation = "create",
    )
    private val `$latencyRecorder$find` = LatencyRecorder(
        metricName = "com.rastiehaiev.sample.latency",
        group = "general",
        source = "MyServiceProfilable1",
        operation = "find",
    )

    fun create(id: String) {
        `$latencyRecorder$create`.record {
            println("Creating something with ID=$id")
        }
    }

    fun find(id: String): String =
        `$latencyRecorder$find`.record {
            id
        }
}

@IrDump
@Profilable
class MyServiceProfilable2 {
    @ProfiledCall
    fun create(id: String) {
        println("Creating something with ID=$id")
    }

    @ProfiledCall
    fun find(id: String): String = id
}




