// OpenCode.kt — a remote OpenCode server (V2 HTTP API, `opencode serve` on the computer): list its sessions for the
// in-app picker. Requests use HTTP Basic auth, username always "opencode", password = OPENCODE_PASSWORD or a pairing
// token from GET /auth/connect/<code> (Accept: application/json).
package com.popaspinka.popkawatch.model

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

data class OpenCodeSession(
    val id: String,
    val title: String,
    val directory: String? = null,
    val updated: Long? = null,
)

object OpenCodeApi {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .callTimeout(35, TimeUnit.SECONDS)
        .build()

    fun basicAuth(password: String): String = Credentials.basic("opencode", password)

    fun errorMessage(code: Int, body: String?): String {
        if (!body.isNullOrBlank()) {
            try {
                val o = json.parseToJsonElement(body).jsonObject
                val err = o["error"]
                val msg = when (err) {
                    is JsonObject -> (err["message"] as? JsonPrimitive)?.contentOrNull
                        ?: (err["name"] as? JsonPrimitive)?.contentOrNull
                    is JsonPrimitive -> err.contentOrNull
                    else -> null
                } ?: (o["message"] as? JsonPrimitive)?.contentOrNull
                if (!msg.isNullOrBlank()) return "HTTP $code: $msg"
            } catch (_: Exception) {
            }
            return "HTTP $code: ${body.trim().take(200)}"
        }
        return "HTTP $code"
    }

    suspend fun listSessions(baseUrl: String, password: String): List<OpenCodeSession> = withContext(Dispatchers.IO) {
        val base = baseUrl.trim().trimEnd('/')
        if (base.isBlank()) throw IOException("OpenCode server URL is not set")
        val url = ("$base/api/session?order=desc&limit=50").toHttpUrlOrNull()
            ?: throw IOException("Invalid OpenCode server URL")
        val req = Request.Builder()
            .url(url)
            .header("Authorization", basicAuth(password))
            .header("Accept", "application/json")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            val text = resp.body?.string()
            if (!resp.isSuccessful) throw IOException(errorMessage(resp.code, text))
            val root = try { json.parseToJsonElement(text ?: "").jsonObject } catch (_: Exception) {
                throw IOException("OpenCode: unexpected answer")
            }
            val data = root["data"] as? JsonArray ?: JsonArray(emptyList())
            data.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val id = (o["id"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                val title = (o["title"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                val loc = o["location"] as? JsonObject
                val directory = (loc?.get("directory") as? JsonPrimitive)?.contentOrNull
                val time = o["time"] as? JsonObject
                val updated = (time?.get("updated") as? JsonPrimitive)?.doubleOrNull?.toLong()
                OpenCodeSession(id, title.ifEmpty { id }, directory, updated)
            }
        }
    }

    // The text parts of an assistant message's content array
    fun extractAssistantText(content: JsonArray): String = buildString {
        for (el in content) {
            val o = el as? JsonObject ?: continue
            if ((o["type"] as? JsonPrimitive)?.contentOrNull != "text") continue
            val text = (o["text"] as? JsonPrimitive)?.contentOrNull ?: continue
            append(text)
        }
    }
}
