package com.ecommerce.order.service;

import com.ecommerce.order.domain.CartItem;
import com.ecommerce.order.domain.Order;
import com.ecommerce.order.domain.OrderStatus;
import com.ecommerce.order.dto.OrderCreatedEvent;
import com.ecommerce.order.dto.OrderItemDTO;
import com.ecommerce.order.dto.OrderResponse;
import com.ecommerce.order.exception.EmptyCartException;
import com.ecommerce.order.mapper.OrderResponseMapper;
import com.ecommerce.order.repository.OrderRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.cloud.stream.function.StreamBridge;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class OrderServiceTest {

    @Mock
    private OrderRepository orderRepository;

    @Mock
    private CartService cartService;

    @Mock
    private OrderResponseMapper orderResponseMapper;

    @Mock
    private StreamBridge streamBridge;

    @InjectMocks
    private OrderServiceImpl orderService;

    private CartItem cartItem;
    private Order order;
    private OrderResponse orderResponse;

    @BeforeEach
    void setUp() {
        cartItem = CartItem.builder()
                .id(1L)
                .userId("10")
                .productId(100L)
                .quantity(2)
                .price(new BigDecimal("1000.00"))
                .build();

        order = Order.builder()
                .id(1L)
                .userId("10")
                .status(OrderStatus.CONFIRMED)
                .totalAmount(new BigDecimal("2000.00"))
                .build();

        orderResponse = OrderResponse.builder()
                .id(1L)
                .status(OrderStatus.CONFIRMED)
                .totalAmount(new BigDecimal("2000.00"))
                .build();
    }

    @Test
    void placeOrder_shouldCreateOrderSuccessfully() {
        //given
        String userId = "10";
        when(cartService.getUserCartItems(userId)).thenReturn(Optional.of(List.of(cartItem)));
        when(orderRepository.save(any(Order.class))).thenReturn(order);
        when(orderResponseMapper.mapToOrderResponse(order)).thenReturn(orderResponse);

        //when
        OrderResponse result = orderService.placeOrder(userId);

        //then
        assertNotNull(result);
        assertEquals(1L, result.getId());
        assertEquals(OrderStatus.CONFIRMED, result.getStatus());
        verify(cartService).getUserCartItems(userId);
        verify(orderRepository).save(any(Order.class));
        verify(orderResponseMapper).mapToOrderResponse(order);
        verify(cartService).clearCart(userId);
    }

    @Test
    void placeOrder_shouldPublishOrderEventOnPlaceOrderBinding() {
        //given
        String userId = "10";
        when(cartService.getUserCartItems(userId)).thenReturn(Optional.of(List.of(cartItem)));
        // comme JPA : save attribue l'id à l'instance passée et la renvoie
        when(orderRepository.save(any(Order.class))).thenAnswer(invocation -> {
            Order saved = invocation.getArgument(0);
            saved.setId(1L);
            return saved;
        });

        //when
        orderService.placeOrder(userId);

        //then - binding name must match spring.cloud.stream.bindings.placeOrder-out-0 in order-service.yml
        ArgumentCaptor<OrderCreatedEvent> captor = ArgumentCaptor.forClass(OrderCreatedEvent.class);
        verify(streamBridge).send(eq("placeOrder-out-0"), captor.capture());
        OrderCreatedEvent event = captor.getValue();
        assertEquals(1L, event.getOrderId());
        assertEquals(userId, event.getUserId());
        assertEquals(OrderStatus.CONFIRMED, event.getStatus());
        assertEquals(new BigDecimal("2000.00"), event.getTotalAmount());
        assertEquals(1, event.getItems().size());
        OrderItemDTO item = event.getItems().get(0);
        assertEquals(100L, item.getProductId());
        assertEquals(2, item.getQuantity());
        assertEquals(new BigDecimal("1000.00"), item.getPrice());
        assertEquals(new BigDecimal("2000.00"), item.getSubTotal());
    }

    @Test
    void placeOrder_shouldThrowEmptyCartExceptionWhenCartIsEmpty() {
        //given
        String userId = "10";
        when(cartService.getUserCartItems(userId)).thenReturn(Optional.empty());

        //when & then
        assertThrows(EmptyCartException.class, () -> orderService.placeOrder(userId));
        verify(cartService).getUserCartItems(userId);
        verify(orderRepository, never()).save(any(Order.class));
        verify(cartService, never()).clearCart(userId);
        verifyNoInteractions(streamBridge);
    }

    @Test
    void placeOrder_shouldCalculateTotalAmountFromUnitPriceTimesQuantity() {
        //given - cart item price is a UNIT price
        String userId = "10";
        CartItem item1 = CartItem.builder()
                .id(1L)
                .userId(userId)
                .productId(100L)
                .quantity(2)
                .price(new BigDecimal("1000.00"))
                .build();
        CartItem item2 = CartItem.builder()
                .id(2L)
                .userId(userId)
                .productId(200L)
                .quantity(3)
                .price(new BigDecimal("250.00"))
                .build();

        when(cartService.getUserCartItems(userId)).thenReturn(Optional.of(List.of(item1, item2)));
        when(orderRepository.save(any(Order.class))).thenAnswer(invocation -> {
            Order saved = invocation.getArgument(0);
            saved.setId(1L);
            return saved;
        });
        when(orderResponseMapper.mapToOrderResponse(any(Order.class))).thenAnswer(invocation -> {
            Order savedOrder = invocation.getArgument(0);
            return OrderResponse.builder()
                    .id(savedOrder.getId())
                    .status(savedOrder.getStatus())
                    .totalAmount(savedOrder.getTotalAmount())
                    .build();
        });

        //when
        OrderResponse result = orderService.placeOrder(userId);

        //then
        assertNotNull(result);
        // 2 x 1000 + 3 x 250
        assertEquals(new BigDecimal("2750.00"), result.getTotalAmount());
        verify(cartService).clearCart(userId);
    }

    @Test
    void placeOrder_shouldSetOrderStatusToConfirmed() {
        //given
        String userId = "10";
        when(cartService.getUserCartItems(userId)).thenReturn(Optional.of(List.of(cartItem)));
        when(orderRepository.save(any(Order.class))).thenAnswer(invocation -> {
            Order saved = invocation.getArgument(0);
            saved.setId(1L);
            return saved;
        });
        when(orderResponseMapper.mapToOrderResponse(any(Order.class))).thenAnswer(invocation -> {
            Order savedOrder = invocation.getArgument(0);
            return OrderResponse.builder()
                    .id(savedOrder.getId())
                    .status(savedOrder.getStatus())
                    .totalAmount(savedOrder.getTotalAmount())
                    .build();
        });

        //when
        OrderResponse result = orderService.placeOrder(userId);

        //then
        assertEquals(OrderStatus.CONFIRMED, result.getStatus());
    }
}
