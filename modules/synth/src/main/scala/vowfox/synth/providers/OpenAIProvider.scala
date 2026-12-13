package vowfox.synth.providers

import cats.effect.IO
import cats.effect.kernel.Resource
import com.openai.client.OpenAIClient
import com.openai.client.okhttp.OpenAIOkHttpClient
import com.openai.errors.OpenAIException
import com.openai.models.ReasoningEffort
import com.openai.models.chat.completions.ChatCompletionCreateParams
import vowfox.synth.LlmProvider
import vowfox.synth.LlmRequest
import vowfox.synth.LlmResponse
import vowfox.synth.ProviderError
import vowfox.synth.TokenUsage

import java.time.Duration
import scala.jdk.CollectionConverters.*
import scala.jdk.OptionConverters.*
import scala.util.control.NonFatal

final class OpenAIProvider(client: OpenAIClient) extends LlmProvider:
  def name: String = "openai"

  def complete(req: LlmRequest): IO[Either[ProviderError, LlmResponse]] =
    IO.blocking {
      val base = ChatCompletionCreateParams
        .builder()
        .model(req.model)
        .maxCompletionTokens(req.maxTokens.toLong)
        .addSystemMessage(req.system)
        .addUserMessage(req.userMessage)
      // Reasoning models burn 20+ minutes per call at their default effort;
      // the CEGIS loop supplies depth through iterations, so low effort per
      // call converges in wall-clock time the dafny feedback loop can use.
      // They also reject non-default temperatures, so the knob only applies
      // to the non-reasoning families.
      val params =
        (if req.model.startsWith("gpt-5") then base.reasoningEffort(ReasoningEffort.LOW)
         else base.temperature(req.temperature)).build()
      val response = client.chat().completions().create(params)
      val text = response.choices().asScala.iterator
        .flatMap(c => c.message().content().toScala.iterator)
        .mkString
      response.usage().toScala.toRight(ProviderError("OpenAI response omitted token usage")).map:
        u =>
          LlmResponse(
            text,
            TokenUsage(u.promptTokens().toInt, u.completionTokens().toInt),
            response.model()
          )
    }.handleErrorWith {
      case e: OpenAIException =>
        IO.pure(Left(ProviderError(s"openai API error: ${e.getMessage}", None)))
      case NonFatal(e) =>
        IO.pure(Left(ProviderError(s"openai call failed: ${e.getMessage}", None)))
    }

object OpenAIProvider:
  // Reasoning models legitimately think for minutes; the SDK default request
  // timeout gives up first and surfaces an opaque "Request failed".
  private val RequestTimeout = Duration.ofMinutes(15)

  def make(apiKey: String): Resource[IO, OpenAIProvider] =
    Resource
      .make(
        IO.blocking[OpenAIClient](
          OpenAIOkHttpClient.builder().apiKey(apiKey).maxRetries(0).timeout(RequestTimeout).build()
        )
      )(c => IO.blocking(c.close()).handleError(_ => ()))
      .map(new OpenAIProvider(_))

  def fromEnv: Resource[IO, OpenAIProvider] =
    Resource
      .make(
        IO.blocking[OpenAIClient](
          OpenAIOkHttpClient.builder().fromEnv().maxRetries(0).timeout(RequestTimeout).build()
        )
      )(c => IO.blocking(c.close()).handleError(_ => ()))
      .map(new OpenAIProvider(_))
