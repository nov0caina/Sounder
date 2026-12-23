package org.nov0caina.sounder.online.innertube

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InnerTubeClientSearchSuggestionsTest {

    @Test
    fun fetchSearchSuggestions_sendsWebRemixContextAndParsesSuggestions() = runBlocking {
        var capturedUrl: String? = null
        var capturedBody: String? = null

        val fakeClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                capturedUrl = req.url.toString()
                val buf = Buffer()
                req.body?.writeTo(buf)
                capturedBody = buf.readUtf8()

                val json = """
                    {
                      "contents": [
                        {
                          "searchSuggestionsSectionRenderer": {
                            "contents": [
                              {
                                "searchSuggestionRenderer": {
                                  "suggestion": {
                                    "runs": [
                                      { "text": "daft ", "bold": false },
                                      { "text": "punk", "bold": true }
                                    ]
                                  },
                                  "navigationEndpoint": {
                                    "searchEndpoint": { "query": "daft punk" }
                                  }
                                }
                              }
                            ]
                          }
                        }
                      ]
                    }
                """.trimIndent()
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(json.toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()

        val client = InnerTubeClient(baseHttpClient = fakeClient).apply {
            deviceLanguageProvider = { "es" }
            deviceCountryProvider = { "MX" }
        }

        val suggestions = client.fetchSearchSuggestions("  daft  ")

        assertEquals(
            "https://music.youtube.com/youtubei/v1/music/get_search_suggestions",
            capturedUrl
        )
        val payload = JSONObject(requireNotNull(capturedBody))
        assertEquals("daft", payload.getString("input"))
        val clientCtx = payload.getJSONObject("context").getJSONObject("client")
        assertEquals("WEB_REMIX", clientCtx.getString("clientName"))
        assertEquals("es", clientCtx.getString("hl"))
        assertEquals("MX", clientCtx.getString("gl"))

        assertEquals(1, suggestions.queries.size)
        assertEquals("daft punk", suggestions.queries.first().query)
    }

    @Test
    fun fetchSearchSuggestions_degradesSilentlyOnHttpAndIoErrors() = runBlocking {
        val httpErrorClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(503)
                    .message("Service Unavailable")
                    .body("{}".toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()

        val ioErrorClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { throw IOException("Offline") })
            .build()

        assertTrue(InnerTubeClient(baseHttpClient = httpErrorClient).fetchSearchSuggestions("rock").isEmpty)
        assertTrue(InnerTubeClient(baseHttpClient = ioErrorClient).fetchSearchSuggestions("rock").isEmpty)
        assertTrue(InnerTubeClient(baseHttpClient = httpErrorClient).fetchSearchSuggestions("   ").isEmpty)
    }

    @Test
    fun fetchSearchSuggestions_propagatesCoroutineCancellation() = runBlocking {
        val entered = CountDownLatch(1)
        val cancelledCall = AtomicBoolean(false)

        val blockingClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                entered.countDown()
                try {
                    Thread.sleep(5_000)
                } catch (_: InterruptedException) {
                    cancelledCall.set(true)
                    throw IOException("Cancelled")
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("{}".toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()

        val client = InnerTubeClient(baseHttpClient = blockingClient)
        var sawCancellation = false
        val job = async(Dispatchers.Default) {
            try {
                client.fetchSearchSuggestions("coldplay")
            } catch (e: CancellationException) {
                sawCancellation = true
                throw e
            }
        }

        assertTrue(entered.await(2, TimeUnit.SECONDS))
        job.cancelAndJoin()
        assertTrue(sawCancellation)
    }
}
