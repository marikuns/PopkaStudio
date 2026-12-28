package com.popaspinka.popkawatch

import com.popaspinka.popkawatch.model.OpenCodeApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

class OpenCodeTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun errorMessageReadsOpenCodeErrorShape() {
        assertEquals(
            "HTTP 401: missing scope",
            OpenCodeApi.errorMessage(401, """{"error":{"name":"Unauthorized","message":"missing scope"}}"""),
        )
        assertEquals("HTTP 409: session is busy", OpenCodeApi.errorMessage(409, """{"message":"session is busy"}"""))
        assertEquals("HTTP 500: boom", OpenCodeApi.errorMessage(500, "boom"))
    }

    @Test
    fun assistantTextSkipsReasoningAndTools() {
        val content = json.parseToJsonElement(
            """[
              {"type":"reasoning","text":"thinking"},
              {"type":"text","text":"Hello "},
              {"type":"tool","id":"t1","name":"bash"},
              {"type":"text","text":"world"}
            ]""",
        ).jsonArray
        assertEquals("Hello world", OpenCodeApi.extractAssistantText(content))
        assertEquals("", OpenCodeApi.extractAssistantText(json.parseToJsonElement("[]").jsonArray))
        // an assistant message from a real answer also parses
        val msg = json.parseToJsonElement("""{"type":"text","text":"ok"}""").jsonObject
        assertEquals("ok", OpenCodeApi.extractAssistantText(json.parseToJsonElement("[${msg}]").jsonArray))
    }
}
