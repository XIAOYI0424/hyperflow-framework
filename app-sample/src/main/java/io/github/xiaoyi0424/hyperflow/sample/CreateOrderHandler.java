package io.github.xiaoyi0424.hyperflow.sample;

import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.domain.model.Order;
import io.github.xiaoyi0424.hyperflow.domain.port.InventoryPort;
import io.github.xiaoyi0424.hyperflow.domain.port.OrderPort;
import io.github.xiaoyi0424.hyperflow.spi.BusinessHandler;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 示例业务处理器：展示「业务代码零框架侵入」。
 *
 * <p>这里没有 @Transactional / @Idempotent / @RateLimit / @Audit，
 * 也没有 Redis / MQ / Spring；全部横切能力由外置稳定性管道提供。
 * 仅依赖 domain 端口接口与 BusinessHandler SPI，可直接 new 出来做单元测试。
 */
public final class CreateOrderHandler implements BusinessHandler<CreateOrderCommand, Order> {
    private static final AtomicLong ID = new AtomicLong(1);

    private final OrderPort orderPort;
    private final InventoryPort inventoryPort;

    public CreateOrderHandler(OrderPort orderPort, InventoryPort inventoryPort) {
        this.orderPort = orderPort;
        this.inventoryPort = inventoryPort;
    }

    @Override
    public Order handle(CreateOrderCommand command, BizContext context) {
        String orderId = String.valueOf(ID.getAndIncrement());
        inventoryPort.reserve(orderId, command.sku(), command.quantity());
        Order order = new Order(
                Long.valueOf(orderId),
                context.tenantId(),
                context.userId(),
                command.amount(),
                Order.Status.CREATED);
        return orderPort.save(order);
    }
}
