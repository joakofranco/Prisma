"""Carga y troceo de documentos (PDF/DOCX/texto), compartido entre VectorStore (catalogo MCU
5.0) y EvidenceStore (evidencias subidas por las organizaciones).

Para PDF, cada pagina llega como un Document separado con ``metadata['page']`` (0-indexed, via
pypdf): es la unica fuente real de "pagina" que tenemos, asi que el resto del pipeline la
usa tal cual en vez de inventar paginacion para formatos que no la tienen (DOCX/TXT).

Para la seccion (titulo/encabezado bajo el que cae cada fragmento) no hay una fuente estructurada
equivalente en ninguno de los tres formatos una vez que llegan a texto plano, asi que se detecta
con una heuristica liviana sobre el texto -- ver `_detect_headings`. Para DOCX sí sabemos el
estilo real de cada parrafo (via python-docx), asi que los que son de estilo "Heading"/"Título"
se marcan con prefijo Markdown ("## ") al armar el texto para que esa misma heuristica los
reconozca como el resto de los formatos.
"""

from __future__ import annotations

import logging
import re
from pathlib import Path

from langchain_core.documents import Document
from langchain_text_splitters import RecursiveCharacterTextSplitter

logger = logging.getLogger(__name__)

SUPPORTED_EXTENSIONS = {".pdf", ".txt", ".md", ".markdown", ".docx"}

# Encabezados Markdown ("## Titulo"), numeracion tipo "3.2 Nombre de la seccion" / "3.2.1) Nombre"
# y lineas cortas en MAYUSCULAS (habitual en PDFs institucionales). Ninguno es un parser real de
# estructura -- por eso la seccion detectada es un dato adicional en la cita, nunca el unico
# criterio de ubicacion (la pagina, cuando existe, sigue siendo la referencia principal).
_MD_HEADING_RE = re.compile(r"^#{1,6}[ \t]+(.{2,120}?)[ \t]*$", re.MULTILINE)
_NUMBERED_HEADING_RE = re.compile(
    r"^\d{1,2}(?:\.\d{1,2}){0,3}[\.\)]?[ \t]+([A-ZÁÉÍÓÚÑ][^\n]{2,100}?)[ \t]*$", re.MULTILINE
)
_CAPS_HEADING_RE = re.compile(r"^([A-ZÁÉÍÓÚÑ][A-ZÁÉÍÓÚÑ0-9 ,\-:]{3,79})[ \t]*$", re.MULTILINE)


def load_file(path: Path) -> list[Document]:
    """Carga un archivo soportado. Devuelve una lista vacia si el formato no se soporta o falla
    la lectura (se registra el error, no se propaga: un documento illegible no debe tumbar la
    ingesta del resto)."""
    extension = path.suffix.lower()
    if extension not in SUPPORTED_EXTENSIONS:
        logger.info("Extensión no soportada, se omite: %s", path.name)
        return []
    try:
        if extension == ".pdf":
            return _load_pdf(path)
        if extension in {".txt", ".md", ".markdown"}:
            text = path.read_text(encoding="utf-8", errors="replace")
            return [Document(page_content=text, metadata={"source": str(path)})]
        if extension == ".docx":
            return _load_docx(path)
    except Exception:
        logger.exception("Error leyendo documento %s", path)
    return []


def _load_pdf(path: Path) -> list[Document]:
    from pypdf import PdfReader

    return [
        Document(
            page_content=(page.extract_text() or "").strip(),
            metadata={"source": str(path), "page": number},
        )
        for number, page in enumerate(PdfReader(str(path)).pages)
    ]


def _load_docx(path: Path) -> list[Document]:
    from docx import Document as DocxDocument

    lines: list[str] = []
    for paragraph in DocxDocument(str(path)).paragraphs:
        text = paragraph.text.strip()
        if not text:
            continue
        style_name = (paragraph.style.name if paragraph.style else "") or ""
        # "Heading 1".."Heading 9" en Word en ingles, "Título 1".."Título 9" en Word en español.
        if "heading" in style_name.lower() or "títul" in style_name.lower():
            lines.append(f"## {text}")
        else:
            lines.append(text)
    return [Document(page_content="\n".join(lines), metadata={"source": str(path)})]


def build_splitter(chunk_size: int, chunk_overlap: int) -> RecursiveCharacterTextSplitter:
    return RecursiveCharacterTextSplitter(
        chunk_size=chunk_size,
        chunk_overlap=chunk_overlap,
        separators=["\n\n", "\n", " ", ""],
    )


def _detect_headings(text: str) -> list[tuple[int, str]]:
    """Devuelve (offset, titulo) de cada encabezado detectado en `text`, ordenados por offset."""
    headings: list[tuple[int, str]] = []
    for pattern in (_MD_HEADING_RE, _NUMBERED_HEADING_RE, _CAPS_HEADING_RE):
        for match in pattern.finditer(text):
            heading = match.group(1).strip().strip("#").strip()
            if heading:
                headings.append((match.start(), heading))
    headings.sort(key=lambda h: h[0])
    return headings


def _section_at(headings: list[tuple[int, str]], offset: int) -> str | None:
    """Ultimo encabezado detectado en `headings` antes (o en) `offset`, o None si no hay ninguno."""
    section: str | None = None
    for pos, heading in headings:
        if pos > offset:
            break
        section = heading
    return section


def split_with_sections(doc: Document, splitter: RecursiveCharacterTextSplitter) -> list[Document]:
    """Trocea `doc` igual que ``splitter.split_documents([doc])``, pero ademas calcula bajo que
    encabezado (heuristica, ver `_detect_headings`) cae cada fragmento resultante y lo deja en
    ``metadata['section']`` (None si no se detecto ninguno antes del fragmento).

    Se busca el offset de cada fragmento dentro del texto original con un cursor que solo avanza
    hacia adelante -- los fragmentos salen en orden de la fuente, así que no hace falta un
    `find()` global (mas lento y ambiguo si el mismo texto se repite) para ubicarlos.
    """
    text = doc.page_content
    headings = _detect_headings(text)
    chunks: list[Document] = []
    cursor = 0
    for chunk_text in splitter.split_text(text):
        offset = text.find(chunk_text, cursor)
        if offset == -1:
            offset = text.find(chunk_text)
        if offset != -1:
            cursor = offset
        section = _section_at(headings, offset if offset != -1 else cursor)
        chunks.append(
            Document(page_content=chunk_text, metadata={**doc.metadata, "section": section})
        )
    return chunks


# --- Troceo del marco MCU por requisito (req_ctx) ----------------------------------------------
# «### Requisito PS.1» abre un requisito; lo cierra el siguiente requisito o un encabezado de nivel
# 1 o 2 («## 2.2 ...»), para no arrastrar la categoría siguiente al último requisito de la anterior.
_REQUIREMENT_RE = re.compile(
    r"^###[ \t]+Requisito[ \t]+([A-Z]{1,3}\.\d{1,2})[ \t]*\r?$", re.MULTILINE
)
_SECTION_END_RE = re.compile(r"^#{1,2}[ \t]+\S", re.MULTILINE)
_BOLD_TITLE_RE = re.compile(r"^\*\*(.+?)\*\*[ \t]*\r?$", re.MULTILINE)


def split_by_requirement(doc: Document) -> list[Document]:
    """Un fragmento por requisito del marco, con «Requisito XX.N — título» antepuesto.

    El título es la primera línea en negrita bajo el encabezado. Cada fragmento lleva
    ``metadata['requirement']`` (el código, p. ej. ``PS.1``): con él se arma un id estable
    (``<fuente>::req-PS.1``) que no depende de la posición ni del tamaño de los fragmentos.
    Devuelve una lista vacía si el documento no tiene requisitos (se trocea de la forma genérica).
    """
    text = doc.page_content
    matches = list(_REQUIREMENT_RE.finditer(text))
    fragments: list[Document] = []
    for i, match in enumerate(matches):
        code = match.group(1)
        body_start = match.end()
        end = matches[i + 1].start() if i + 1 < len(matches) else len(text)
        section_end = _SECTION_END_RE.search(text, body_start, end)
        if section_end:
            end = section_end.start()
        body = text[body_start:end].strip()
        if not body:
            continue
        title_match = _BOLD_TITLE_RE.search(body)
        title = title_match.group(1).strip() if title_match else ""
        header = f"Requisito {code} — {title}" if title else f"Requisito {code}"
        fragments.append(
            Document(
                page_content=f"{header}\n\n{body}",
                metadata={**doc.metadata, "requirement": code},
            )
        )
    return fragments
