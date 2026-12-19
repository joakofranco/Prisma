"""Exportación de trazas a Phoenix: apagada por defecto y solo en modo investigación."""

from __future__ import annotations

from collections.abc import Iterator
from typing import Any

import pytest

from app.core import tracing


class _MemoryExporter:
    """Exportador falso: guarda los spans en memoria en vez de enviarlos por red."""

    def __init__(self, *args: Any, **kwargs: Any) -> None:
        self.spans: list[Any] = []

    def export(self, spans: Any) -> Any:
        from opentelemetry.sdk.trace.export import SpanExportResult

        self.spans.extend(spans)
        return SpanExportResult.SUCCESS

    def shutdown(self) -> None:
        return None

    def force_flush(self, timeout_millis: int = 30000) -> bool:
        return True


@pytest.fixture
def exporter(monkeypatch: pytest.MonkeyPatch) -> Iterator[_MemoryExporter]:
    """Activa el trazado contra un exportador en memoria y lo deja todo como estaba."""
    pytest.importorskip("openinference.instrumentation.langchain")
    from openinference.instrumentation.langchain import LangChainInstrumentor
    from opentelemetry.exporter.otlp.proto.http import trace_exporter

    memory = _MemoryExporter()
    monkeypatch.setattr(trace_exporter, "OTLPSpanExporter", lambda **kwargs: memory)
    monkeypatch.setenv("PHOENIX_COLLECTOR_ENDPOINT", "http://colector:4318")
    monkeypatch.setattr(tracing, "_provider", None)
    monkeypatch.setattr(tracing, "_tracer", None)
    assert tracing.setup_tracing() is True
    yield memory
    tracing.shutdown_tracing()
    LangChainInstrumentor().uninstrument()


def test_sin_endpoint_el_trazado_queda_apagado(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.delenv("PHOENIX_COLLECTOR_ENDPOINT", raising=False)
    monkeypatch.setattr(tracing, "_tracer", None)

    assert tracing.setup_tracing() is False
    with tracing.research_span(True, "guia", "CHAIN") as span:
        assert span is None


def test_fuera_del_modo_investigacion_no_se_abre_ningun_span(exporter: _MemoryExporter) -> None:
    with tracing.research_span(False, "guia", "CHAIN") as span:
        assert span is None

    tracing.shutdown_tracing()
    assert exporter.spans == []


def test_un_span_fuera_de_research_span_se_descarta(exporter: _MemoryExporter) -> None:
    """Falla cerrado: lo que no nace dentro de un pedido de investigación no se registra."""
    suelto = tracing._tracer.start_span("llamada-suelta")
    assert suelto.is_recording() is False
    suelto.end()

    tracing._provider.force_flush()
    assert exporter.spans == []


def test_en_modo_investigacion_se_exporta_con_sus_atributos(exporter: _MemoryExporter) -> None:
    atributos = {"input.value": "CA.1-1", "omitido": None}
    with (
        tracing.research_span(True, "guia", "CHAIN", atributos),
        tracing.research_span(True, "busqueda", "RETRIEVER"),
    ):
        pass

    tracing._provider.force_flush()
    nombres = sorted(span.name for span in exporter.spans)
    assert nombres == ["busqueda", "guia"]
    guia = next(span for span in exporter.spans if span.name == "guia")
    assert guia.attributes["openinference.span.kind"] == "CHAIN"
    assert guia.attributes["input.value"] == "CA.1-1"
    assert "omitido" not in guia.attributes
    # Al salir del bloque el permiso se retira: lo que venga después se descarta otra vez.
    assert tracing._tracer.start_span("despues").is_recording() is False
