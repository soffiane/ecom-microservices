package com.ecommerce.order.config;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import org.springframework.web.client.ResourceAccessException;

import java.io.IOException;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class ObservatoryConfigurationTest {

    @Test
    void loadBalancedRestClientBuilder_shouldObserveCallsAsChildOfCurrentObservation() {
        //given
        List<Observation.Context> started = new ArrayList<>();
        ObservationRegistry registry = ObservationRegistry.create();
        registry.observationConfig().observationHandler(new ObservationHandler<>() {
            @Override
            public void onStart(Observation.Context context) {
                started.add(context);
            }

            @Override
            public boolean supportsContext(Observation.Context context) {
                return true;
            }
        });
        RestClient.Builder builder = new ObservatoryConfiguration(registry, Tracer.NOOP, Propagator.NOOP)
                .loadBalancedRestClientBuilder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://PRODUCT-SERVICE/api/v1/products/1")).andRespond(withSuccess());
        RestClient restClient = builder.build();
        Observation parent = Observation.start("http.server.requests", registry);

        //when
        parent.observe(() -> restClient.get().uri("http://PRODUCT-SERVICE/api/v1/products/1").retrieve().toBodilessEntity());

        //then
        server.verify();
        List<Observation.Context> clientCalls = started.stream()
                .filter(context -> "http.client.requests".equals(context.getName()))
                .toList();
        assertEquals(1, clientCalls.size());
        assertSame(parent, clientCalls.getFirst().getParentObservation());
    }

    @Test
    void loadBalancedRestClientBuilder_shouldForwardAuthorizationHeaderOfCurrentRequest() {
        //given
        RestClient.Builder builder = new ObservatoryConfiguration(ObservationRegistry.NOOP, Tracer.NOOP, Propagator.NOOP)
                .loadBalancedRestClientBuilder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://USER-SERVICE/api/v1/users/1"))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer client-token"))
                .andRespond(withSuccess());
        MockHttpServletRequest incoming = new MockHttpServletRequest();
        incoming.addHeader(HttpHeaders.AUTHORIZATION, "Bearer client-token");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(incoming));

        //when
        try {
            builder.build().get().uri("http://USER-SERVICE/api/v1/users/1").retrieve().toBodilessEntity();
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }

        //then
        server.verify();
    }

    @Test
    void loadBalancedRestClientBuilder_shouldNotAddAuthorizationOutsideHttpRequest() {
        //given
        RestClient.Builder builder = new ObservatoryConfiguration(ObservationRegistry.NOOP, Tracer.NOOP, Propagator.NOOP)
                .loadBalancedRestClientBuilder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://USER-SERVICE/api/v1/users/1"))
                .andExpect(headerDoesNotExist(HttpHeaders.AUTHORIZATION))
                .andRespond(withSuccess());

        //when
        builder.build().get().uri("http://USER-SERVICE/api/v1/users/1").retrieve().toBodilessEntity();

        //then
        server.verify();
    }

    @Test
    void requestFactory_shouldFailWithResourceAccessExceptionWhenServerDoesNotAnswerInTime() throws IOException {
        //given : connexion acceptée (file d'attente du socket) mais aucune réponse
        try (ServerSocket silentServer = new ServerSocket(0)) {
            RestClient restClient = RestClient.builder()
                    .requestFactory(ObservatoryConfiguration.requestFactory(Duration.ofSeconds(1), Duration.ofMillis(200)))
                    .build();
            String uri = "http://localhost:" + silentServer.getLocalPort() + "/api/v1/products/1";

            //when / then : exception réessayée par le @Retry de addToCart (retryExceptions)
            assertThrows(ResourceAccessException.class, () -> restClient.get().uri(uri).retrieve().toBodilessEntity());
        }
    }
}
