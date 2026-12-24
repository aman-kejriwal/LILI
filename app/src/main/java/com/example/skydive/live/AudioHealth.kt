package com.example.skydive.live

data class MediaCounters(
    var audioPackets: Long = 0L,
    var videoPackets: Long = 0L,
    var sampledSeconds: Double? = null,
    var energy: Double? = null,
)

enum class AudioHealthStatus {
    PENDING,
    FLOWING,
    QUIET,
    NO_VIDEO,
}

class AudioHealth(private val startedAtMs: Long) {
    private var lastPackets = 0L
    private var lastEnergy = 0.0
    private var flowing = false

    fun update(counters: MediaCounters, nowMs: Long): AudioHealthStatus {
        val elapsedMs = nowMs - startedAtMs
        val packetsGrew = counters.audioPackets > lastPackets
        val energyValue = counters.energy ?: 0.0
        val energyGrew = energyValue > lastEnergy

        lastPackets = counters.audioPackets
        lastEnergy = energyValue

        if (elapsedMs > 8_000L && counters.videoPackets == 0L) {
            return AudioHealthStatus.NO_VIDEO
        }
        if (packetsGrew && (energyGrew || counters.audioPackets > 15)) {
            flowing = true
            return AudioHealthStatus.FLOWING
        }
        if (elapsedMs > 7_000L && !flowing && counters.audioPackets == 0L) {
            return AudioHealthStatus.QUIET
        }
        return if (flowing) AudioHealthStatus.FLOWING else AudioHealthStatus.PENDING
    }
}
