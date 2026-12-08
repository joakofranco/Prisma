package uy.edu.prisma.web.dto;

import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import uy.edu.prisma.domain.PasswordPolicy;

/**
 * Una contraseña NUEVA tiene que cumplir {@link PasswordPolicy#meetsRequirements}. Null o en blanco
 * pasa: si el campo es obligatorio lo exige {@code @NotBlank}, y en la edición de un usuario en
 * blanco significa «no cambiarla». No usar sobre la contraseña actual: las anteriores a la política
 * siguen siendo válidas.
 */
@Documented
@Constraint(validatedBy = ValidPassword.Validator.class)
@Target({ElementType.FIELD, ElementType.PARAMETER, ElementType.RECORD_COMPONENT})
@Retention(RetentionPolicy.RUNTIME)
public @interface ValidPassword {

  String message() default PasswordPolicy.REQUIREMENTS_MESSAGE;

  Class<?>[] groups() default {};

  Class<? extends Payload>[] payload() default {};

  class Validator implements ConstraintValidator<ValidPassword, String> {
    @Override
    public boolean isValid(String value, ConstraintValidatorContext context) {
      return value == null || value.isBlank() || PasswordPolicy.meetsRequirements(value);
    }
  }
}
