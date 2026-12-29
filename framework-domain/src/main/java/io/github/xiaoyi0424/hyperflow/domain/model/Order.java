package io.github.xiaoyi0424.hyperflow.domain.model;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * 示例领域实体：订单。
 * 用于验证「业务内核零框架依赖」与示例业务闭环。
 */
public final class Order extends Entity<Long> {
    private final String tenantId;
    private final String userId;
    private final BigDecimal amount;
    private final Status status;

    public enum Status {
        CREATED, PAID, SHIPPED, CANCELLED
    }

    public Order(Long id, String tenantId, String userId, BigDecimal amount, Status status) {
        super(id);
        this.tenantId = Objects.requireNonNull(tenantId, "tenantId");
        this.userId = Objects.requireNonNull(userId, "userId");
        this.amount = Objects.requireNonNull(amount, "amount");
        this.status = Objects.requireNonNull(status, "status");
        if (amount.signum() < 0) {
            throw new IllegalArgumentException("amount must not be negative");
        }
    }

    public String tenantId() {
        return tenantId;
    }

    public String userId() {
        return userId;
    }

    public BigDecimal amount() {
        return amount;
    }

    public Status status() {
        return status;
    }
}
