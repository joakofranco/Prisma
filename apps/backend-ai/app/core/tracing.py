"""Exportación de trazas a Arize Phoenix (prueba de concepto, apagada por defecto).

Solo se activa con ``PHOENIX_COLLECTOR_ENDPOINT`` definido. Falla cerrado: el muestreador
descarta todo span salvo los que nacen dentro de ``research_span(True, ...)``, es decir, un
pedido que backend-core marcó con ``trace`` porque la organización tiene activo el modo
investigación.
"""

from __future__ import annotations

import logging
import os
from collections.abc import Iterator
from contextlib import contextmanager
from contextvars import ContextVar
from typing import Any

logger = logging.getLogger(__name__)

_allowed: ContextVar[bool] = ContextVar("phoenix_trace_allowed", default=False)
_provider: Any = None
_tracer: Any = None


def setup_tracing() -> bool:
    """Configura el exportador si hay endpoint. Nunca impide que el servicio arranque."""
    global _provider, _tracer
    endpoint = os.getenv("PHOENIX_COLLECTOR_ENDPOINT", "").rstrip("/")
    if not endpoint:
        return False
    try:
        from openinference.instrumentation.langchain import LangChainInstrumentor
        from opentelemetry.exporter.otlp.proto.http.trace_exporter import OTLPSpanExporter
        from opentelemetry.sdk.resources import Resource
        from opentelemetry.sdk.trace import TracerProvider
        from opentelemetry.sdk.trace.export import BatchSpanProcessor
        from opentelemetry.sdk.trace.sampling import Decision, Sampler, SamplingResult

        class OnlyResearch(Sampler):
            def should_sample(
                self,
                parent_context: Any,
                trace_id: int,
                name: str,
                kind: Any = None,
                attributes: Any = None,
                links: Any = None,
                trace_state: Any = None,
            ) -> Any:
                if _allowed.get():
                    return SamplingResult(Decision.RECORD_AND_SAMPLE, attributes, trace_state)
                return SamplingResult(Decision.DROP)

            def get_description(self) -> str:
                return "OnlyResearch"

        project = os.getenv("PHOENIX_PROJECT_NAME", "prisma-ai")
        provider = TracerProvider(
            sampler=OnlyResearch(),
            resource=Resource.create(
                {"service.name": "prisma-backend-ai", "openinference.project.name": project}
            ),
        )
        provider.add_span_processor(
            BatchSpanProcessor(OTLPSpanExporter(endpoint=f"{endpoint}/v1/traces"))
        )
        LangChainInstrumentor().instrument(tracer_provider=provider)
        _provider = provider
        _tracer = provider.get_tracer(__name__)
        logger.info("Trazas hacia Phoenix activas (%s), solo en modo investigación", endpoint)
        return True
    except Exception:
        logger.exception("No se pudo configurar Phoenix; el servicio sigue sin trazas externas")
        return False


def shutdown_tracing() -> None:
    """Envía lo pendiente antes de apagar."""
    if _provider is not None:
        _provider.shutdown()


@contextmanager
def research_span(
    enabled: bool, name: str, kind: str, attributes: dict[str, Any] | None = None
) -> Iterator[Any]:
    """Abre un span solo si el pedido es de modo investigación; si no, entrega ``None``."""
    if _tracer is None or not enabled:
        yield None
        return
    token = _allowed.set(True)
    try:
        with _tracer.start_as_current_span(name) as span:
            span.set_attribute("openinference.span.kind", kind)
            for key, value in (attributes or {}).items():
                if value is not None:
                    span.set_attribute(key, value)
            yield span
    finally:
        _allowed.reset(token)
