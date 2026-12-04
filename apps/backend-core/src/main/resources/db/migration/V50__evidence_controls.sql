-- Una evidencia en varios controles: la relacion evidence.control_id (uno a uno) pasa a ser muchos a
-- muchos. El archivo se sigue guardando una sola vez; una evidencia sin filas aca es una evidencia
-- sin control asignado (global).
--
-- No depende de V48 ni de V49 (ninguna cambia evidence.control_id), asi que vale tanto con ellas
-- aplicadas antes como sin ellas.

CREATE TABLE prisma.evidence_controls (
    evidence_id UUID NOT NULL REFERENCES prisma.evidence(id) ON DELETE CASCADE,
    control_id  UUID NOT NULL REFERENCES prisma.catalog_controls(id),
    linked_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (evidence_id, control_id)
);

CREATE INDEX idx_evidence_controls_control ON prisma.evidence_controls(control_id);

-- Cada evidencia que tenia control conserva su vinculo, fechado en la carga del archivo.
INSERT INTO prisma.evidence_controls (evidence_id, control_id, linked_at)
SELECT id, control_id, uploaded_at
  FROM prisma.evidence
 WHERE control_id IS NOT NULL;

ALTER TABLE prisma.evidence DROP COLUMN control_id;
