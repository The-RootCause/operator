package com.platform.api.controller;

import com.platform.application.observability.ObservabilityDestinationService;
import com.platform.application.observability.ObservabilityDestinationService.DestinationInput;
import com.platform.application.observability.ObservabilityDestinationTester;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Request → service input mapping and status codes; validation/auth are covered by the service test and the bootstrap IT. */
class ObservabilityDestinationControllerTest {

    @Test
    void createPassesEveryFieldThrough_andReturns201_deleteReturns204() {
        ObservabilityDestinationService service = mock(ObservabilityDestinationService.class);
        ObservabilityDestinationController controller = new ObservabilityDestinationController(service,
                mock(ObservabilityDestinationTester.class));
        UUID projectId = UUID.randomUUID();
        UUID envId = UUID.randomUUID();
        var request = new ObservabilityDestinationController.DestinationRequest("n", "otlp", "https://c/v1/traces", "grpc",
                "eu", Map.of("apiKey", "k"), Map.of("X-Key", "v"), false, false, List.of(envId), "run-1", null);

        assertThat(controller.create(projectId, request, null).getStatusCode()).isEqualTo(HttpStatus.CREATED);
        ArgumentCaptor<DestinationInput> input = ArgumentCaptor.forClass(DestinationInput.class);
        verify(service).create(eq(projectId), input.capture(), any());
        assertThat(input.getValue()).isEqualTo(new DestinationInput("n", "otlp", "https://c/v1/traces", "grpc", "eu",
                Map.of("apiKey", "k"), Map.of("X-Key", "v"), false, false, List.of(envId), "run-1"));

        assertThat(controller.delete(projectId, UUID.randomUUID(), null).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    }

    @Test
    void draftTestPassesTheDestinationIdAndBodyThrough() {
        ObservabilityDestinationTester tester = mock(ObservabilityDestinationTester.class);
        ObservabilityDestinationController controller = new ObservabilityDestinationController(
                mock(ObservabilityDestinationService.class), tester);
        UUID projectId = UUID.randomUUID();
        UUID destinationId = UUID.randomUUID();
        var response = new ObservabilityDestinationTester.TestResponse("run", true, 200, 5, "HTTP 200 OK",
                new ObservabilityDestinationTester.Details("ok", "fine", "https://c/v1/traces", "http/protobuf",
                        "platform.test_span", "0".repeat(32), null));
        var request = new ObservabilityDestinationController.DestinationRequest(null, "honeycomb", null, null, "eu",
                Map.of("apiKey", "k"), null, null, null, null, null, destinationId);
        when(tester.testDraft(eq(projectId), eq(destinationId), any())).thenReturn(response);

        assertThat(controller.testDraft(projectId, request)).isSameAs(response);
        ArgumentCaptor<DestinationInput> input = ArgumentCaptor.forClass(DestinationInput.class);
        verify(tester).testDraft(eq(projectId), eq(destinationId), input.capture());
        assertThat(input.getValue().region()).isEqualTo("eu");
        assertThat(input.getValue().fields()).containsEntry("apiKey", "k");
    }
}
