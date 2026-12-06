-- RNF-PRV-02 y RNF-PRV-03: aceptación expresa de los términos de uso y la política de privacidad.
-- Una fila por usuario y versión del texto; content_sha256 identifica el texto exacto aceptado.
--
-- user_id va a propósito SIN clave foránea, como la bitácora: la constancia se conserva si se
-- elimina el usuario y no cambia qué usuarios se pueden eliminar.
CREATE TABLE prisma.agreement_acceptances (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id         UUID         NOT NULL,
    version         VARCHAR(20)  NOT NULL,
    content_sha256  VARCHAR(64)  NOT NULL,
    accepted_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_agreement_acceptances_user_version UNIQUE (user_id, version)
);
