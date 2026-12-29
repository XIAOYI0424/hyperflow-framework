package io.github.xiaoyi0424.hyperflow.domain.port;

import io.github.xiaoyi0424.hyperflow.domain.model.Order;

import java.util.Optional;

/**
 * 输出端口（Driven Port）：领域层定义契约，Outbound 适配器实现。
 * 业务代码只依赖此接口，不感知数据库或 ORM。
 */
public interface OrderPort {
    Order save(Order order);

    Optional<Order> findById(Long id);
}
