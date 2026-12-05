package uy.edu.prisma.web.controller;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import uy.edu.prisma.application.ResponseObservationService;
import uy.edu.prisma.web.dto.Dto.ResponseObservationDto;

class ResponseObservationControllerTest {

  private final ResponseObservationService service = mock(ResponseObservationService.class);

  @Test
  void listsTheObservationsWithTheAuthorsName() throws Exception {
    UUID evaluationId = UUID.randomUUID();
    UUID controlId = UUID.randomUUID();
    when(service.list(evaluationId))
        .thenReturn(List.of(new ResponseObservationDto(controlId, "nota", "Ana Pérez", null)));

    MockMvcBuilders.standaloneSetup(new ResponseObservationController(service))
        .build()
        .perform(get("/api/evaluations/{id}/response-observations", evaluationId))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].controlId").value(controlId.toString()))
        .andExpect(jsonPath("$[0].observations").value("nota"))
        .andExpect(jsonPath("$[0].authorName").value("Ana Pérez"));
  }
}
