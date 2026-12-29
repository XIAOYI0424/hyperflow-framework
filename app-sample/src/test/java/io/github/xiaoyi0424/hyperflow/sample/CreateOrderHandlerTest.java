package io.github.xiaoyi0424.hyperflow.sample;

import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.domain.model.Order;
import io.github.xiaoyi0424.hyperflow.domain.port.InventoryPort;
import io.github.xiaoyi0424.hyperflow.domain.port.OrderPort;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/** 验证业务 handler 可脱离容器、脱离框架直接单元测试。 */
class CreateOrderHandlerTest {

    @Test
    void handlerRunsStandaloneWithInMemoryPorts() {
        Map<Long, Order> store = new HashMap<>();
        OrderPort orderPort = new OrderPort() {
            @Override
            public Order save(Order order) {
                store.put(order.id(), order);
                return order;
            }

            @Override
            public Optional<Order> findById(Long id) {
                return Optional.ofNullable(store.get(id));
            }
        };
        InventoryPort inventoryPort = (orderId, sku, quantity) -> {};
        CreateOrderHandler handler = new CreateOrderHandler(orderPort, inventoryPort);

        CreateOrderCommand cmd = new CreateOrderCommand("SKU-1", 2, new BigDecimal("19.90"), "req-1");
        Order order = handler.handle(cmd, BizContext.of("tenant-1", "user-1", "trace-1", "req-1"));

        assertEquals("tenant-1", order.tenantId());
        assertEquals("user-1", order.userId());
        assertEquals(new BigDecimal("19.90"), order.amount());
        assertEquals(Order.Status.CREATED, order.status());
        assertTrue(store.containsKey(order.id()));
    }
}
