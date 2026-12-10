package com.ecommerce.order.service;

import com.ecommerce.order.domain.CartItem;
import com.ecommerce.order.domain.Order;
import com.ecommerce.order.domain.OrderItem;
import com.ecommerce.order.domain.OrderStatus;
import com.ecommerce.order.dto.OrderCreatedEvent;
import com.ecommerce.order.dto.OrderItemDTO;
import com.ecommerce.order.dto.OrderResponse;
import com.ecommerce.order.exception.EmptyCartException;
import com.ecommerce.order.mapper.OrderResponseMapper;
import com.ecommerce.order.repository.OrderRepository;
import org.springframework.cloud.stream.function.StreamBridge;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;

@Service
public class OrderServiceImpl implements OrderService {

    private final OrderRepository orderRepository;
    private final CartService cartService;
    private final OrderResponseMapper orderResponseMapper;
    //private final RabbitTemplate rabbitTemplate;

    private final StreamBridge streamBridge;

//    @Value("${rabbitmq.exchange.name}")
//    private String exchangeName;
//
//    @Value("${rabbitmq.routing.key}")
//    private String orderKey;

    public OrderServiceImpl(OrderRepository orderRepository, CartService cartService, OrderResponseMapper orderResponseMapper, StreamBridge streamBridge/*RabbitTemplate rabbitTemplate*/) {
        this.orderRepository = orderRepository;
        this.cartService = cartService;
        this.orderResponseMapper = orderResponseMapper;
        //this.rabbitTemplate = rabbitTemplate;
        this.streamBridge = streamBridge;
    }

    @Override
    @Transactional
    public OrderResponse placeOrder(String userId) {
        //validate user (via user-service) and cart items: seule vérification distante, faite avant l'enregistrement
        List<CartItem> cartItems = cartService.getUserCartItems(userId).orElseThrow(() -> new EmptyCartException("Cart not found or empty"));
        //calculate total amount
        //save order
        Order order = new Order();
        order.setUserId(userId);
        order.setStatus(OrderStatus.CONFIRMED);
        order.setItems(cartItems.stream()
                .map(cartItem ->
                        new OrderItem(null,
                                cartItem.getProductId(),
                                cartItem.getQuantity(),
                                cartItem.getPrice(),
                                order))
                .toList());
        order.setTotalAmount(cartItems.stream()
                .map(cartItem -> cartItem.getPrice().multiply(BigDecimal.valueOf(cartItem.getQuantity())))
                .reduce(BigDecimal.ZERO, BigDecimal::add));
        Order saved = orderRepository.save(order);
        //clear cart
        cartService.clearCart(userId);
        //send event to rabbitMQ
        // la clé doit correspondre au binding (rabbitmq.routing.key) : sinon RabbitMQ jette le message sans erreur
        OrderCreatedEvent event = new OrderCreatedEvent(order.getId(),
                order.getUserId(),
                order.getStatus(),
                mapToOrderItemDTOs(order.getItems()),
                order.getTotalAmount(),
                order.getCreatedAt()
        );
        //rabbitTemplate.convertAndSend(exchangeName, orderKey, event);
        streamBridge.send("placeOrder-out-0", event);
        return orderResponseMapper.mapToOrderResponse(saved);
    }

    private List<OrderItemDTO> mapToOrderItemDTOs(List<OrderItem> items) {
        return items.stream().map(item -> new OrderItemDTO(
                item.getId(),
                item.getProductId(),
                item.getQuantity(),
                item.getPrice(),
                item.getPrice().multiply(BigDecimal.valueOf(item.getQuantity())))
        ).toList();
    }
}
