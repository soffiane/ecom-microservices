package com.ecommerce.order.integration;

import com.ecommerce.order.clients.ProductClient;
import com.ecommerce.order.dto.ProductResponse;
import com.ecommerce.order.dto.UserResponse;
import com.ecommerce.order.users.UserClient;
import com.ecommerce.order.domain.CartItem;
import com.ecommerce.order.repository.CartItemRepository;
import com.ecommerce.order.repository.OrderRepository;
import com.ecommerce.order.service.CartService;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.cloud.stream.function.StreamBridge;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.client.ResourceAccessException;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.Optional;

import static org.hamcrest.Matchers.hasSize;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// sans config-server : un config-server lancé en local remplacerait la config du profil test
@SpringBootTest(properties = "spring.cloud.config.enabled=false")
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers
class OrderIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private CartItemRepository cartItemRepository;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoSpyBean
    private CartService cartService;

    // product-service et user-service ne tournent pas pendant les tests
    @MockitoBean
    private ProductClient productClient;

    @MockitoBean
    private UserClient userClient;

    // pas de broker pendant les tests : placeOrder publierait via le binder Spring Cloud Stream
    @MockitoBean
    private StreamBridge streamBridge;

    @Autowired
    private CircuitBreakerRegistry circuitBreakerRegistry;

    @BeforeEach
    void setUp() {
        when(productClient.findByIdAndActiveTrue(anyLong())).thenAnswer(invocation -> Optional.of(ProductResponse.builder()
                .id(invocation.getArgument(0))
                .price(new BigDecimal("1000.00"))
                .stock(100)
                .active(true)
                .build()));
        when(userClient.getUserById(anyString())).thenAnswer(invocation -> Optional.of(UserResponse.builder()
                .id(invocation.getArgument(0))
                .build()));
        cartItemRepository.deleteAll();
        orderRepository.deleteAll();
        // le registre est partagé par les tests du même contexte Spring
        circuitBreakerRegistry.circuitBreaker("productService").reset();
    }

    private static final String CART_ITEM_JSON = """
            {
                "productId": 100,
                "quantity": 2
            }
            """;

    @Test
    void addToCart_shouldReturnServiceUnavailableWhenUserServiceIsDown() throws Exception {
        //given - user-service stopped: the load balancer still targets it, the connection is refused
        when(userClient.getUserById(anyString())).thenThrow(new ResourceAccessException("Connection refused"));

        //when / then - the circuit breaker fallback turns it into 503, not 201
        mockMvc.perform(post("/api/v1/cart")
                        .header("X-User-ID", "10")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(CART_ITEM_JSON))
                .andExpect(status().isServiceUnavailable());
        assertTrue(cartItemRepository.findByUserId("10").orElseThrow().isEmpty());
    }

    @Test
    void addToCart_shouldRetryThreeTimesBeforeReturningServiceUnavailable() throws Exception {
        //given
        when(userClient.getUserById(anyString())).thenThrow(new ResourceAccessException("Connection refused"));

        //when
        mockMvc.perform(post("/api/v1/cart")
                        .header("X-User-ID", "10")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(CART_ITEM_JSON))
                .andExpect(status().isServiceUnavailable());

        //then - retryBreaker.maxAttempts = 3: the whole method is replayed, so each remote call is made 3 times
        verify(productClient, times(3)).findByIdAndActiveTrue(anyLong());
        verify(userClient, times(3)).getUserById("10");
    }

    @Test
    void getMessage_shouldReturnFallbackWhenRateLimitIsExceeded() throws Exception {
        //when / then - rateLimiter.limitForPeriod = 2: the third call of the period is refused at once (timeoutDuration 0s)
        mockMvc.perform(get("/message")).andExpect(status().isOk()).andExpect(content().string("Hello from test"));
        mockMvc.perform(get("/message")).andExpect(status().isOk()).andExpect(content().string("Hello from test"));
        mockMvc.perform(get("/message"))
                .andExpect(status().isTooManyRequests())
                .andExpect(content().string("Service indisponible : RateLimiter 'rateLimiter' does not permit further calls"));
    }

    @Test
    void addToCart_shouldNotCountBusinessErrorsAsCircuitBreakerFailures() throws Exception {
        //given
        when(productClient.findByIdAndActiveTrue(anyLong())).thenReturn(Optional.empty());

        //when
        mockMvc.perform(post("/api/v1/cart")
                        .header("X-User-ID", "10")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(CART_ITEM_JSON))
                .andExpect(status().isNotFound());

        //then - ignoreExceptions: a 404 neither counts as a failure nor can open the circuit for every user
        CircuitBreaker.Metrics metrics = circuitBreakerRegistry.circuitBreaker("productService").getMetrics();
        assertEquals(0, metrics.getNumberOfFailedCalls());
        assertEquals(0, metrics.getNumberOfBufferedCalls());
    }

    @Test
    void addToCart_shouldReturnServiceUnavailableWithoutRemoteCallWhenCircuitIsOpen() throws Exception {
        //given
        circuitBreakerRegistry.circuitBreaker("productService").transitionToOpenState();

        //when / then
        mockMvc.perform(post("/api/v1/cart")
                        .header("X-User-ID", "10")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(CART_ITEM_JSON))
                .andExpect(status().isServiceUnavailable());
        verify(productClient, times(0)).findByIdAndActiveTrue(anyLong());
    }

    @Test
    void addToCart_shouldStillReturnNotFoundWhenProductDoesNotExist() throws Exception {
        //given - a business error must not be swallowed by the circuit breaker fallback
        when(productClient.findByIdAndActiveTrue(anyLong())).thenReturn(Optional.empty());

        //when / then
        mockMvc.perform(post("/api/v1/cart")
                        .header("X-User-ID", "10")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(CART_ITEM_JSON))
                .andExpect(status().isNotFound());
    }

    @Test
    void addToCart_shouldNotRetryWhenProductDoesNotExist() throws Exception {
        //given
        when(productClient.findByIdAndActiveTrue(anyLong())).thenReturn(Optional.empty());

        //when
        mockMvc.perform(post("/api/v1/cart")
                        .header("X-User-ID", "10")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(CART_ITEM_JSON))
                .andExpect(status().isNotFound());

        //then - retryExceptions limited to ResourceAccessException: a business error is not retried
        verify(productClient, times(1)).findByIdAndActiveTrue(100L);
    }

    @Test
    void shouldAddToCartAndPlaceOrder() throws Exception {
        //given
        String userId = "10";
        String cartItemJson = """
                {
                    "productId": 100,
                    "quantity": 2
                }
                """;

        //when - add to cart
        mockMvc.perform(post("/api/v1/cart")
                        .header("X-User-ID", userId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(cartItemJson))
                .andExpect(status().isCreated());

        //then - verify cart item was saved
        assertEquals(1, cartItemRepository.findByUserId(userId).orElseThrow().size());

        //when - place order
        mockMvc.perform(post("/api/v1/orders")
                        .header("X-User-ID", userId))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").exists())
                .andExpect(jsonPath("$.status").value("CONFIRMED"))
                // 2 x mocked product unit price (1000)
                .andExpect(jsonPath("$.totalAmount").value(2000));

        //then - verify order was saved and cart was cleared
        assertEquals(1, orderRepository.count());
        assertTrue(cartItemRepository.findByUserId(userId).orElseThrow().isEmpty());
    }

    @Test
    void shouldGetCartItems() throws Exception {
        //given
        String userId = "10";
        CartItem cartItem = CartItem.builder()
                .userId(userId)
                .productId(100L)
                .quantity(2)
                .price(new BigDecimal("1000.00"))
                .build();
        cartItemRepository.save(cartItem);

        //when & then
        mockMvc.perform(get("/api/v1/cart/items")
                        .header("X-User-ID", userId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isArray())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].productId").value(100))
                .andExpect(jsonPath("$[0].quantity").value(2));
    }

    @Test
    void shouldRemoveFromCart() throws Exception {
        //given
        String userId = "10";
        CartItem cartItem = CartItem.builder()
                .userId(userId)
                .productId(100L)
                .quantity(2)
                .price(new BigDecimal("1000.00"))
                .build();
        cartItemRepository.save(cartItem);

        //when
        mockMvc.perform(delete("/api/v1/cart/items/100")
                        .header("X-User-ID", userId))
                .andExpect(status().isNoContent());

        //then
        assertTrue(cartItemRepository.findByUserId(userId).orElseThrow().isEmpty());
    }

    @Test
    void shouldReturnNoContentForEmptyCart() throws Exception {
        //given
        String userId = "10";

        //when & then
        mockMvc.perform(get("/api/v1/cart/items")
                        .header("X-User-ID", userId))
                .andExpect(status().isNoContent());
    }

    @Test
    void shouldUpdateQuantityWhenAddingExistingProduct() throws Exception {
        //given
        String userId = "10";
        CartItem cartItem = CartItem.builder()
                .userId(userId)
                .productId(100L)
                .quantity(2)
                .price(new BigDecimal("1000.00"))
                .build();
        cartItemRepository.save(cartItem);

        String cartItemJson = """
                {
                    "productId": 100,
                    "quantity": 3
                }
                """;

        //when
        mockMvc.perform(post("/api/v1/cart")
                        .header("X-User-ID", userId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(cartItemJson))
                .andExpect(status().isCreated());

        //then
        CartItem updatedItem = cartItemRepository.findByUserIdAndProductId(userId, 100L).orElseThrow();
        assertEquals(5, updatedItem.getQuantity());
        assertEquals(0, new BigDecimal("1000").compareTo(updatedItem.getPrice()));
    }

    @Test
    void placeOrder_shouldCallUserServiceOnlyOnceBeforeSaving() throws Exception {
        //given
        String userId = "10";
        cartItemRepository.save(CartItem.builder()
                .userId(userId)
                .productId(100L)
                .quantity(2)
                .price(new BigDecimal("1000.00"))
                .build());

        //when
        mockMvc.perform(post("/api/v1/orders").header("X-User-ID", userId))
                .andExpect(status().isCreated());

        //then - no remote call after the order is saved, so a user-service failure cannot roll it back
        verify(userClient, times(1)).getUserById(userId);
        assertEquals(1, orderRepository.count());
        assertTrue(cartItemRepository.findByUserId(userId).orElseThrow().isEmpty());
    }

    @Test
    void placeOrder_shouldReturnNotFoundAndSaveNothingWhenUserNotFound() throws Exception {
        //given
        String userId = "10";
        cartItemRepository.save(CartItem.builder()
                .userId(userId)
                .productId(100L)
                .quantity(2)
                .price(new BigDecimal("1000.00"))
                .build());
        when(userClient.getUserById(userId)).thenReturn(Optional.empty());

        //when
        mockMvc.perform(post("/api/v1/orders").header("X-User-ID", userId))
                .andExpect(status().isNotFound());

        //then
        assertEquals(0, orderRepository.count());
        assertEquals(1, cartItemRepository.findByUserId(userId).orElseThrow().size());
    }

    @Test
    void shouldRollbackOrderWhenClearingCartFails() {
        //given
        String userId = "10";
        cartItemRepository.save(CartItem.builder()
                .userId(userId)
                .productId(100L)
                .quantity(2)
                .price(new BigDecimal("1000.00"))
                .build());
        doThrow(new IllegalStateException("simulated failure")).when(cartService).clearCart(userId);

        //when
        assertThrows(Exception.class, () -> mockMvc.perform(post("/api/v1/orders")
                .header("X-User-ID", userId)));

        //then - order creation is rolled back and the cart is untouched
        assertEquals(0, orderRepository.count());
        assertEquals(1, cartItemRepository.findByUserId(userId).orElseThrow().size());
    }

    @Test
    void shouldRejectDuplicateCartLineForSameUserAndProduct() {
        //given
        String userId = "10";
        cartItemRepository.save(CartItem.builder()
                .userId(userId)
                .productId(100L)
                .quantity(1)
                .price(new BigDecimal("1000.00"))
                .build());

        //when & then
        CartItem duplicateItem = CartItem.builder()
                .userId(userId)
                .productId(100L)
                .quantity(1)
                .price(new BigDecimal("1000.00"))
                .build();
        assertThrows(DataIntegrityViolationException.class, () -> cartItemRepository.save(duplicateItem));
    }

    @Test
    void apiDocs_shouldBeServedWithoutAuthenticationWhenRequested() throws Exception {
        //given - no authenticated user

        //when / then
        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.info.title").value("Order Service API"))
                .andExpect(jsonPath("$.paths['/api/v1/cart/items']").exists());
    }
}
