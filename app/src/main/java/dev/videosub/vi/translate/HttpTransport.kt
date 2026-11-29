package dev.videosub.vi.translate

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

data class HttpRequest(
    val url: String,
    val headers: Map<String, String>,
    val body: String,
)

data class HttpResponse(
    val code: Int,
    val body: String,
)

/**
 * The single outbound HTTP seam. Kept tiny so a provider can be tested against a fake or
 * MockWebServer without a network, and so no provider ever builds its own client or logs a header.
 */
interface HttpTransport {
    suspend fun post(request: HttpRequest): HttpResponse
}

class OkHttpTransport(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .callTimeout(120, TimeUnit.SECONDS)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build(),
) : HttpTransport {

    override suspend fun post(request: HttpRequest): HttpResponse = withContext(Dispatchers.IO) {
        val builder = Request.Builder()
            .url(request.url)
            .header("Content-Type", "application/json")
            .header("User-Agent", "PhuDeViet/0.1")
        request.headers.forEach { (name, value) -> builder.header(name, value) }
        val body = request.body.toRequestBody(JSON)
        client.newCall(builder.post(body).build()).execute().use { response ->
            HttpResponse(code = response.code, body = response.body?.string().orEmpty())
        }
    }

    private companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
    }
}
