package dev.eddux.clashcapture

data class AwsConfig(val baseUrl: String)

object Session {
    @Volatile var config: AwsConfig = AwsConfig(AwsInferenceClient.DEFAULT_BASE_URL)

    data class Status(
        val serviceActive: Boolean = false,
        val recording: Boolean = false,
        val muted: Boolean = false,
        val awsState: String = "unknown",
        val currentCopies: Int = 0,
        val desiredCopies: Int = 0,
        val lastRecommendation: String = "—",
        val lastInferenceMs: Double? = null,
        val requestsSent: Int = 0,
        val errors: Int = 0,
        val message: String = "Listo para activar el asistente",
    )

    @Volatile var status = Status()
        private set

    @Synchronized
    fun update(change: (Status) -> Status) {
        status = change(status)
    }

    @Synchronized
    fun resetServiceState(message: String) {
        status = status.copy(
            serviceActive = false,
            recording = false,
            message = message,
        )
    }
}
