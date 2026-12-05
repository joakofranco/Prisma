package uy.edu.prisma.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import uy.edu.prisma.application.AgreementDocument;

/** Texto vigente de los términos de uso y la política de privacidad. */
@Configuration
public class AgreementConfig {

  @Bean
  AgreementDocument agreementDocument(
      @Value("${prisma.agreement.location:classpath:agreement/agreement.md}") Resource location) {
    return AgreementDocument.load(location);
  }
}
