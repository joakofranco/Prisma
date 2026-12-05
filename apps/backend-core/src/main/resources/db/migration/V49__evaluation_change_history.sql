-- Historial de cambios de la autoevaluacion (guardado por lote, autoguardado y bitacora).
-- Una fila por cambio real: respuesta de un control o comentario de una subcategoria. La usan la
-- grafica de avance (antes reconstruida solo con los SAVE_RESPONSE de la bitacora, que se siguen
-- leyendo) y el detalle de la entrada de bitacora de cada guardado manual: recorded_at queda en
-- NULL mientras el cambio (por ejemplo, de un autoguardado) todavia no entro en ninguna entrada.
--
-- changed_by y previous_changed_by no tienen clave foranea, igual que audit.audit_logs.user_id:
-- el historial no debe impedir la baja de un usuario.
CREATE TABLE prisma.evaluation_change_history (
    id                  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    evaluation_id       UUID NOT NULL REFERENCES prisma.evaluations(id) ON DELETE CASCADE,
    control_id          UUID REFERENCES prisma.catalog_controls(id),
    subcategory_id      UUID REFERENCES prisma.catalog_subcategories(id),
    -- Solo para controles. previous_compliant NULL = el control no tenia respuesta.
    previous_compliant  BOOLEAN,
    compliant           BOOLEAN,
    -- Observacion del control o texto del comentario, antes y despues.
    previous_text       TEXT,
    new_text            TEXT,
    -- Autor y fecha del valor anterior, para no perderlos al pisar la respuesta.
    previous_changed_by UUID,
    previous_changed_at TIMESTAMPTZ,
    changed_by          UUID,
    changed_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    recorded_at         TIMESTAMPTZ,
    -- El cambio lo produjo la marca automatica por Requisito (RF-EVA-05). En un control,
    -- compliant NULL = se retiro esa marca y el control volvio a quedar sin respuesta.
    automatic           BOOLEAN NOT NULL DEFAULT FALSE,
    CONSTRAINT chk_change_history_target CHECK (num_nonnulls(control_id, subcategory_id) = 1)
);

CREATE INDEX idx_change_history_eval
    ON prisma.evaluation_change_history(evaluation_id, changed_at);

CREATE INDEX idx_change_history_pending
    ON prisma.evaluation_change_history(evaluation_id) WHERE recorded_at IS NULL;

-- Marca automatica «No cumple» por Requisito (RF-EVA-05). Con automatic = TRUE, compliant es FALSE
-- y own_* conserva la respuesta que habia dado una persona (NULL = el control no tenia respuesta),
-- para restaurarla, con su autor y fecha, cuando la marca deja de corresponder.
ALTER TABLE prisma.evaluation_responses
    ADD COLUMN automatic         BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN own_compliant     BOOLEAN,
    ADD COLUMN own_responded_by  UUID REFERENCES prisma.users(id) ON DELETE SET NULL,
    ADD COLUMN own_responded_at  TIMESTAMPTZ;
