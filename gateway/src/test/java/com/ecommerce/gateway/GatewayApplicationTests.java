package com.ecommerce.gateway;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = "spring.security.oauth2.resourceserver.jwt.issuer-uri=http://localhost:8088/realms/ecom-app")
class GatewayApplicationTests {

    @Test
    void contextLoads() {
    }

}
