package dev.eddux.clashcapture

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI

data class AwsStatus(
    val status: String,
    val currentCopies: Int,
    val desiredCopies: Int,
    val httpCode: Int,
)

data class PredictionResult(
    val recommendation: String,
    val inferenceMs: Double?,
    val modelVersion: String?,
    val httpCode: Int,
)

object AwsInferenceClient {
    const val DEFAULT_BASE_URL = "https://ereazb2s3b.execute-api.us-east-1.amazonaws.com/dev"

    fun normalizeBaseUrl(raw: String): String = raw.trim().trimEnd('/')

    fun validBaseUrl(value: String): Boolean = runCatching {
        val normalized = normalizeBaseUrl(value)
        val uri = URI(normalized)
        uri.scheme == "https" &&
            !uri.host.isNullOrBlank() &&
            uri.rawUserInfo == null &&
            uri.rawQuery == null &&
            uri.rawFragment == null
    }.getOrDefault(false)

    fun fetchStatus(baseUrl: String): AwsStatus {
        val url = "${normalizeBaseUrl(baseUrl)}/status"
        val (code, body) = requestJson(url, method = "GET", payload = null, readTimeoutMs = 8000)
        val json = runCatching { JSONObject(body) }.getOrNull()
        return AwsStatus(
            status = json?.optString("status")?.takeIf { it.isNotBlank() } ?: if (code == 200) "unknown" else "error",
            currentCopies = json?.optInt("current_copy_count", 0) ?: 0,
            desiredCopies = json?.optInt("desired_copy_count", 0) ?: 0,
            httpCode = code,
        )
    }

    fun triggerWarmup(baseUrl: String): AwsStatus {
        val url = "${normalizeBaseUrl(baseUrl)}/warmup"
        val (code, body) = requestJson(url, method = "POST", payload = "{}", readTimeoutMs = 8000)
        val json = runCatching { JSONObject(body) }.getOrNull()
        return AwsStatus(
            status = json?.optString("status")?.takeIf { it.isNotBlank() }
                ?: if (code in 200..202) "warming_up" else "error",
            currentCopies = json?.optInt("current_copy_count", 0) ?: 0,
            desiredCopies = json?.optInt("desired_copy_count", 0) ?: 0,
            httpCode = code,
        )
    }

    fun predict(baseUrl: String, framesBase64: List<String>, timestampMs: Long): PredictionResult {
        val url = "${normalizeBaseUrl(baseUrl)}/predict"
        val payload = JSONObject().apply {
            put("frames", JSONArray(framesBase64))
            put("timestamp_ms", timestampMs)
        }.toString()

        val (code, body) = requestJson(url, method = "POST", payload = payload, readTimeoutMs = 12000)
        val json = runCatching { JSONObject(body) }.getOrNull()
        val rec = json?.optString("recommendation")?.takeIf { it.isNotBlank() } ?: ""
        val ms = if (json != null && json.has("inference_ms") && !json.isNull("inference_ms")) {
            json.optDouble("inference_ms")
        } else {
            null
        }
        val version = json?.optString("model_version")?.takeIf { it.isNotBlank() }
        return PredictionResult(
            recommendation = rec,
            inferenceMs = ms,
            modelVersion = version,
            httpCode = code,
        )
    }

    private fun requestJson(
        targetUrl: String,
        method: String,
        payload: String?,
        readTimeoutMs: Int,
    ): Pair<Int, String> {
        val http = URI(targetUrl).toURL().openConnection() as HttpURLConnection
        try {
            http.requestMethod = method
            http.instanceFollowRedirects = false
            http.connectTimeout = 8000
            http.readTimeout = readTimeoutMs
            http.setRequestProperty("Accept", "application/json")
            if (payload != null) {
                val bytes = payload.toByteArray(Charsets.UTF_8)
                http.doOutput = true
                http.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                http.setFixedLengthStreamingMode(bytes.size)
                http.outputStream.use { it.write(bytes) }
            }
            val code = http.responseCode
            val stream = if (code in 200..299) http.inputStream else http.errorStream
            val text = stream?.use(::readFully) ?: ""
            return code to text
        } finally {
            http.disconnect()
        }
    }

    private fun readFully(input: InputStream): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > 65536) break
        }
        return out.toString("UTF-8")
    }
}
