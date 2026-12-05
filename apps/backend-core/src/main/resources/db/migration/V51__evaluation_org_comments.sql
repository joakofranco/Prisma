-- Comentarios propios del Responsable de Organizacion sobre un control o una subcategoria de una
-- evaluacion. Se guardan aparte de las respuestas y de los comentarios del evaluador
-- (evaluation_responses.observations y evaluation_subcategory_comments), que el responsable no
-- puede modificar: no cuentan como respuestas ni entran en el historial ni en la grafica de avance.
-- Cada comentario lo edita o elimina solo su autor.
--
-- author_name conserva el nombre aunque despues se elimine el usuario (author_id queda en NULL).
CREATE TABLE prisma.evaluation_org_comments (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    evaluation_id   UUID NOT NULL REFERENCES prisma.evaluations(id) ON DELETE CASCADE,
    control_id      UUID REFERENCES prisma.catalog_controls(id),
    subcategory_id  UUID REFERENCES prisma.catalog_subcategories(id),
    comment         TEXT NOT NULL,
    author_id       UUID REFERENCES prisma.users(id) ON DELETE SET NULL,
    author_name     VARCHAR(255) NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    -- NULL = nunca se edito.
    updated_at      TIMESTAMPTZ,
    CONSTRAINT chk_org_comment_target CHECK (num_nonnulls(control_id, subcategory_id) = 1)
);

CREATE INDEX idx_org_comments_eval
    ON prisma.evaluation_org_comments(evaluation_id, created_at);
