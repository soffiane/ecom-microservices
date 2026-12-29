package com.ecommerce.order.config;

import io.micrometer.observation.ObservationRegistry;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import org.springframework.cloud.client.loadbalancer.LoadBalanced;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.net.http.HttpClient;
import java.time.Duration;

@Configuration
public class ObservatoryConfiguration {

    private final ObservationRegistry observationRegistry;

    private final Tracer tracer;

    private final Propagator propagator;

    public ObservatoryConfiguration(ObservationRegistry observationRegistry, Tracer tracer, Propagator propagator) {
        this.observationRegistry = observationRegistry;
        this.tracer = tracer;
        this.propagator = propagator;
    }

    // builder par défaut, non load-balancé : utilisé notamment par le client Eureka pour s'enregistrer.
    // Sans lui, Eureka prendrait le builder load-balancé et chercherait un service nommé "localhost".
    @Bean
    @Primary
    public RestClient.Builder restClientBuilder() {
        RestClient.Builder builder = RestClient.builder();
        if(observationRegistry != null){
            builder.requestInterceptor(createTracingInterceptor());
        }
        return builder;
    }

    private ClientHttpRequestInterceptor createTracingInterceptor() {
        return ((request, body, execution) -> {
            if(tracer != null && propagator != null && tracer.currentSpan() != null){
                TraceContext context = tracer.currentTraceContext().context();
                if (context != null) {
                    propagator.inject(context,
                            request.getHeaders(),
                            (carrier, key, value) -> {
                                assert carrier != null;
                                carrier.add(key, value);
                            });
                }
            }
            return execution.execute(request, body);
        });
    }

    // builder load-balancé (résolution des noms Eureka), réservé à ProductClient et UserClient.
    // observationRegistry : chaque appel devient un span enfant de la requête en cours et les en-têtes
    // de trace sont propagés, donc order → product/user apparaissent dans la même trace.
    // + transmet le JWT reçu par order (Authorization) : user-service l'exige, même derrière la gateway
    @Bean
    @LoadBalanced
    public RestClient.Builder loadBalancedRestClientBuilder() {
        return RestClient.builder()
                .requestFactory(requestFactory(CONNECT_TIMEOUT, READ_TIMEOUT))
                .observationRegistry(observationRegistry)
                .requestInterceptor(authorizationPropagationInterceptor());
    }

    // délais des appels vers product/user : sans eux, un service lent bloque un thread d'order indéfiniment.
    // Un délai dépassé lève ResourceAccessException, donc réessayé par le @Retry de addToCart (mêmes valeurs que KeycloakAdminService)
    static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);
    static final Duration READ_TIMEOUT = Duration.ofSeconds(5);

    static ClientHttpRequestFactory requestFactory(Duration connectTimeout, Duration readTimeout) {
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(connectTimeout).build());
        requestFactory.setReadTimeout(readTimeout);
        return requestFactory;
    }

    // lit la requête HTTP en cours (même thread : le @Retry de addToCart est synchrone) ; hors requête, rien n'est ajouté
    static ClientHttpRequestInterceptor authorizationPropagationInterceptor() {
        return (request, body, execution) -> {
            if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
                String authorization = attributes.getRequest().getHeader(HttpHeaders.AUTHORIZATION);
                if (authorization != null && !request.getHeaders().containsHeader(HttpHeaders.AUTHORIZATION)) {
                    request.getHeaders().set(HttpHeaders.AUTHORIZATION, authorization);
                }
            }
            return execution.execute(request, body);
        };
    }


}
