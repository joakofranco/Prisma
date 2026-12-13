package uy.edu.prisma.web.controller;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;
import uy.edu.prisma.application.EvaluationSaveService;
import uy.edu.prisma.web.dto.Dto.EvaluationResponseDto;
import uy.edu.prisma.web.dto.Dto.SaveMode;
import uy.edu.prisma.web.dto.Dto.SaveProgressDto;
import uy.edu.prisma.web.dto.Dto.SaveProgressResultDto;
import uy.edu.prisma.web.dto.Dto.SaveResponseDto;
import uy.edu.prisma.web.dto.Dto.SaveSubcategoryCommentDto;
import uy.edu.prisma.web.dto.Dto.SubcategoryCommentDto;

class EvaluationSaveControllerTest {

  @Configuration
  @EnableMethodSecurity
  static class MethodSecurity {}

  private final EvaluationSaveService service = mock(EvaluationSaveService.class);
  private final MockMvc mvc =
      MockMvcBuilders.standaloneSetup(new EvaluationSaveController(service))
          .setMessageConverters(
              new JacksonJsonHttpMessageConverter(
                  JsonMapper.builder().configureForJackson2().build()))
          .build();
  private AnnotationConfigApplicationContext context;
  private EvaluationSaveController secured;

  @BeforeEach
  void setUp() {
    context = new AnnotationConfigApplicationContext();
    context.register(MethodSecurity.class);
    context.registerBean(
        EvaluationSaveController.class, () -> new EvaluationSaveController(service));
    context.refresh();
    secured = context.getBean(EvaluationSaveController.class);
  }

  @AfterEach
  void tearDown() {
    SecurityContextHolder.clearContext();
    context.close();
  }

  private static void loginAs(String role) {
    SecurityContextHolder.getContext()
        .setAuthentication(new TestingAuthenticationToken("usuario", "n/a", "ROLE_" + role));
  }

  @ParameterizedTest
  @ValueSource(strings = {"PRISMA_ADMIN", "INTERNAL_EVALUATOR"})
  void theseRolesSave(String role) {
    loginAs(role);
    SaveProgressDto dto = new SaveProgressDto(SaveMode.AUTO, List.of(), List.of());

    assertDoesNotThrow(() -> secured.save(UUID.randomUUID(), dto));
  }

  @ParameterizedTest
  @ValueSource(strings = {"ORG_RESPONSIBLE", "AUDITOR", "VIEWER"})
  void theOtherRolesCannotSave(String role) {
    loginAs(role);
    SaveProgressDto dto = new SaveProgressDto(SaveMode.AUTO, List.of(), List.of());

    assertThrows(AccessDeniedException.class, () -> secured.save(UUID.randomUUID(), dto));
    assertThrows(
        AccessDeniedException.class,
        () -> secured.saveResponse(UUID.randomUUID(), new SaveResponseDto(null, true, null)));
    assertThrows(
        AccessDeniedException.class,
        () ->
            secured.saveSubcategoryComment(
                UUID.randomUUID(), UUID.randomUUID(), new SaveSubcategoryCommentDto("nota")));
    verifyNoInteractions(service);
  }

  @Test
  void savesABatch() throws Exception {
    UUID id = UUID.randomUUID();
    UUID controlId = UUID.randomUUID();
    when(service.save(eq(id), any())).thenReturn(new SaveProgressResultDto(1, true, List.of()));

    mvc.perform(
            post("/api/evaluations/{id}/save", id)
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"mode\":\"MANUAL\",\"responses\":[{\"controlId\":\""
                        + controlId
                        + "\",\"compliant\":true,\"observations\":\"\",\"expected\":"
                        + "[{\"answered\":false}]}],\"subcategoryComments\":[]}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.changed").value(1))
        .andExpect(jsonPath("$.auditEntryRecorded").value(true));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"responses\":[]}",
        "{\"mode\":\"OTRO\"}",
        "{\"mode\":\"AUTO\",\"responses\":[null]}",
        "{\"mode\":\"AUTO\",\"responses\":[{\"compliant\":true}]}",
        "{\"mode\":\"AUTO\",\"responses\":[{\"controlId\":\"d3b07384-d9a0-4c9b-8f0b-1c2d3e4f5a6b\"}]}"
      })
  void rejectsAnInvalidBatch(String body) throws Exception {
    mvc.perform(
            post("/api/evaluations/{id}/save", UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
        .andExpect(status().isBadRequest());
    verifyNoInteractions(service);
  }

  @Test
  void keepsTheSingleResponseAndCommentEndpoints() throws Exception {
    UUID id = UUID.randomUUID();
    UUID other = UUID.randomUUID();
    when(service.saveResponse(eq(id), any(SaveResponseDto.class)))
        .thenReturn(new EvaluationResponseDto(other, id, other, true, "obs", null, null));
    when(service.saveSubcategoryComment(eq(id), eq(other), any()))
        .thenReturn(new SubcategoryCommentDto(other, "nota", null, null, null));

    mvc.perform(
            post("/api/evaluations/{id}/responses", id)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"controlId\":\"" + other + "\",\"compliant\":true}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.compliant").value(true));
    mvc.perform(
            put("/api/evaluations/{id}/subcategory-comments/{s}", id, other)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"comment\":\"nota\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.comment").value("nota"));
  }
}
