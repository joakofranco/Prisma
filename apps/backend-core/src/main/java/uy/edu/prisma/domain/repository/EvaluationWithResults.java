package uy.edu.prisma.domain.repository;

import java.time.OffsetDateTime;
import java.util.UUID;
import uy.edu.prisma.domain.entity.Evaluation;

/** Datos mínimos de una evaluación que tiene resultados de madurez calculados. */
public record EvaluationWithResults(
    UUID id,
    String name,
    Evaluation.Status status,
    OffsetDateTime createdAt,
    OffsetDateTime approvedAt,
    UUID organizationId,
    String organizationName) {}
