package uy.edu.prisma.application;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import uy.edu.prisma.domain.entity.CatalogControl;
import uy.edu.prisma.domain.entity.CommunityProfile;
import uy.edu.prisma.domain.entity.Evaluation;
import uy.edu.prisma.domain.entity.MaturityResult;

/**
 * Fuente única del nivel objetivo y la brecha de cada subcategoría. Toda pantalla o reporte que
 * muestre un objetivo o una brecha tiene que pasar por acá: los valores {@code target_level} y
 * {@code gap} guardados en {@code maturity_results} son los del marco completo.
 *
 * <ul>
 *   <li>Sin perfil comunitario: el máximo del marco (lo guardado).
 *   <li>Con perfil: el nivel más alto alcanzable cumpliendo solo los controles del perfil.
 *   <li>Subcategoría sin ningún control del perfil: «No exigido» (objetivo y brecha {@code null}),
 *       fuera de las brechas y de sus promedios.
 * </ul>
 *
 * <p>Se resuelve al leer, con el perfil que tiene la evaluación: vale igual para las evaluaciones
 * calculadas o aprobadas antes de esta regla, sin reescribir sus resultados. El nivel actual y la
 * madurez global no se tocan.
 */
final class MaturityTargets {

  static final String NOT_REQUIRED = "No exigido";

  /** Un resultado guardado con el objetivo y la brecha que le corresponden a su evaluación. */
  record Result(MaturityResult stored, Integer targetLevel, Integer gap) {

    boolean required() {
      return targetLevel != null;
    }

    boolean hasGap() {
      return gap != null && gap > 0;
    }

    UUID functionId() {
      return stored.getFunctionId();
    }

    String functionName() {
      return stored.getFunctionName();
    }

    UUID categoryId() {
      return stored.getCategoryId();
    }

    String categoryName() {
      return stored.getCategoryName();
    }

    UUID subcategoryId() {
      return stored.getSubcategoryId();
    }

    String subcategoryName() {
      return stored.getSubcategoryName();
    }

    int currentLevel() {
      return stored.getCurrentLevel();
    }
  }

  private MaturityTargets() {}

  /** Los controles del perfil de la evaluación, o {@code null} si no tiene perfil. */
  static Set<UUID> profileControlIds(Evaluation eval) {
    CommunityProfile profile = eval.getCommunityProfile();
    return profile == null
        ? null
        : profile.getControls().stream().map(CatalogControl::getId).collect(Collectors.toSet());
  }

  /**
   * Objetivo de cada subcategoría del catálogo para un perfil; el valor es {@code null} en las que
   * el perfil no exige.
   */
  static Map<UUID, Integer> bySubcategory(
      List<CatalogControl> versionControls, Set<UUID> profileControlIds) {
    Map<UUID, Integer> targets = new HashMap<>();
    for (MaturityCatalogModel.Subcategory sub :
        MaturityCatalogModel.from(versionControls).subcategories()) {
      targets.put(sub.id(), sub.targetFor(profileControlIds));
    }
    return targets;
  }

  /**
   * Los resultados de una evaluación con su objetivo y su brecha, en el mismo orden. Los controles
   * del catálogo solo se piden si la evaluación tiene perfil.
   */
  static List<Result> apply(
      Evaluation eval,
      List<MaturityResult> results,
      Supplier<List<CatalogControl>> versionControls) {
    Set<UUID> profileControlIds = profileControlIds(eval);
    Map<UUID, Integer> targets =
        profileControlIds == null || results.isEmpty()
            ? Map.of()
            : bySubcategory(versionControls.get(), profileControlIds);
    return results.stream().map(r -> resolve(r, targets)).toList();
  }

  private static Result resolve(MaturityResult r, Map<UUID, Integer> targets) {
    // Sin perfil (o una subcategoría que ya no está en el catálogo) vale lo guardado.
    if (r.getSubcategoryId() == null || !targets.containsKey(r.getSubcategoryId())) {
      return new Result(r, r.getTargetLevel(), r.getGap());
    }
    Integer target = targets.get(r.getSubcategoryId());
    return new Result(r, target, target == null ? null : Math.max(0, target - r.getCurrentLevel()));
  }
}
