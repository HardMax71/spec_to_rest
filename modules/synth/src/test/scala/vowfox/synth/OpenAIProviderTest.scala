package vowfox.synth

import cats.effect.IO
import cats.effect.Resource
import com.openai.client.okhttp.OpenAIOkHttpClient
import com.sun.net.httpserver.HttpServer
import munit.CatsEffectSuite
import vowfox.synth.providers.OpenAIProvider

import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger

class OpenAIProviderTest extends CatsEffectSuite:

  private def respond(status: Int, json: String): IO[(Either[ProviderError, LlmResponse], Int)] =
    val calls = new AtomicInteger(0)
    val bind  = IO.blocking(HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0))
    Resource.make(bind)(server => IO.blocking(server.stop(0))).use: server =>
      val start = IO.blocking:
        val _ = server.createContext(
          "/v1/chat/completions",
          exchange =>
            try
              val _       = calls.incrementAndGet()
              val _       = exchange.getRequestBody.readAllBytes()
              val payload = json.getBytes(StandardCharsets.UTF_8)
              exchange.getResponseHeaders.add("Content-Type", "application/json")
              exchange.sendResponseHeaders(status, payload.length.toLong)
              exchange.getResponseBody.write(payload)
            finally exchange.close()
        )
        server.start()
      val url = s"http://127.0.0.1:${server.getAddress.getPort}/v1"
      val client =
        OpenAIProvider.resource(OpenAIOkHttpClient.builder().apiKey("local-test").baseUrl(url))
      start *> client.use: provider =>
        provider.complete(LlmRequest("test", "test", "gpt-4o-mini", 10, 0.0))
          .map(result => (result, calls.get()))

  test("a completion without usage leaves the reservation unconfirmed"):
    val reply =
      """{"id":"local","created":1,"model":"gpt-4o-mini","object":"chat.completion","choices":[]}"""
    respond(200, reply).map: (result, calls) =>
      assertEquals(calls, 1)
      assertEquals(result.left.toOption.map(_.message), Some("OpenAI response omitted token usage"))

  test("the SDK does not repeat a rejected request outside the budget"):
    respond(429, """{"error":{"message":"rate limited"}}""").map: (result, calls) =>
      assert(result.isLeft)
      assertEquals(calls, 1)
