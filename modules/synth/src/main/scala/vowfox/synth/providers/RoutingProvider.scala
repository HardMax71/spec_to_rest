package vowfox.synth.providers

import cats.effect.IO
import vowfox.synth.LlmProvider
import vowfox.synth.LlmRequest
import vowfox.synth.LlmResponse
import vowfox.synth.ModelFamily
import vowfox.synth.ProviderError

final class RoutingProvider(byFamily: Map[ModelFamily, LlmProvider]) extends LlmProvider:
  def name: String =
    "routing"

  def complete(req: LlmRequest): IO[Either[ProviderError, LlmResponse]] =
    ModelFamily.of(req.model) match
      case None =>
        IO.pure(
          Left(
            ProviderError(
              s"model '${req.model}' matches no known provider family; " +
                "expected a gpt-* (OpenAI) or claude-* (Anthropic) model name"
            )
          )
        )
      case Some(family) =>
        byFamily.get(family) match
          case Some(p) => p.complete(req)
          case None =>
            IO.pure(
              Left(
                ProviderError(
                  s"model '${req.model}' routes to the $family client, which is not configured " +
                    "for this run; supply its API key or drop the model from the escalation ladder"
                )
              )
            )
