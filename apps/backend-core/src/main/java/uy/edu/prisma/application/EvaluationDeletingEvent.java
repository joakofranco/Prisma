package uy.edu.prisma.application;

import java.util.UUID;

/** Se publica dentro de la transacción, justo antes de eliminar una evaluación. */
public record EvaluationDeletingEvent(UUID evaluationId) {}
