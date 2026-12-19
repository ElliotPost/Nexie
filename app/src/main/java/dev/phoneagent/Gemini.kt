package dev.phoneagent

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Minimal Gemini REST client: function calling, audio transcription and Google-grounded search. */
class Gemini(private val apiKey: String, private val model: String) {

    private suspend fun post(body: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        val conn = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
            .openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("x-goog-api-key", apiKey)
            conn.connectTimeout = 20_000
            conn.readTimeout = 90_000
            conn.doOutput = true
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream.bufferedReader().use { it.readText() }
            if (code !in 200..299) throw IOException("Gemini HTTP $code: ${text.take(400)}")
            JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }

    private fun sys(text: String) =
        JSONObject().put("parts", JSONArray().put(JSONObject().put("text", text)))

    private fun textOf(resp: JSONObject): String {
        val parts = resp.optJSONArray("candidates")?.optJSONObject(0)
            ?.optJSONObject("content")?.optJSONArray("parts") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            val p = parts.getJSONObject(i)
            if (!p.optBoolean("thought")) sb.append(p.optString("text"))
        }
        return sb.toString()
    }

    /** The agent turn: always answers with a tool call. */
    suspend fun generate(system: String, contents: JSONArray, tools: JSONArray): JSONObject =
        post(
            JSONObject()
                .put("systemInstruction", sys(system))
                .put("contents", contents)
                .put("tools", tools)
                .put("toolConfig", JSONObject().put("functionCallingConfig", JSONObject().put("mode", "ANY")))
        )

    /** Speech to text using Gemini itself, so it works on phones without Google speech services. */
    suspend fun transcribe(audioAac: ByteArray): String {
        val parts = JSONArray()
            .put(JSONObject().put("text",
                "Transcribe this voice message exactly as spoken, in the language spoken. Output only the transcript. " +
                    "If there is no intelligible speech, output exactly: NO_SPEECH"))
            .put(JSONObject().put("inlineData", JSONObject()
                .put("mimeType", "audio/aac")
                .put("data", Base64.encodeToString(audioAac, Base64.NO_WRAP))))
        val body = JSONObject().put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
        return textOf(post(body)).trim()
    }

    /** Nexie's own internet access: a separate call using Google Search grounding. */
    suspend fun search(query: String): String {
        val body = JSONObject()
            .put("systemInstruction", sys(
                "You are a research helper. Search the web and answer the query concisely (under 150 words) with the key facts, " +
                    "numbers and dates. No preamble, no markdown."))
            .put("contents", JSONArray().put(JSONObject().put("role", "user")
                .put("parts", JSONArray().put(JSONObject().put("text", query)))))
            .put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))
        val resp = post(body)
        var out = textOf(resp).trim().ifEmpty { "No results found." }
        val chunks = resp.optJSONArray("candidates")?.optJSONObject(0)
            ?.optJSONObject("groundingMetadata")?.optJSONArray("groundingChunks")
        if (chunks != null) {
            val titles = (0 until chunks.length()).mapNotNull {
                chunks.getJSONObject(it).optJSONObject("web")?.optString("title")?.takeIf { t -> t.isNotBlank() }
            }.distinct().take(3)
            if (titles.isNotEmpty()) out += "\nSources: " + titles.joinToString("; ")
        }
        return out
    }
}
