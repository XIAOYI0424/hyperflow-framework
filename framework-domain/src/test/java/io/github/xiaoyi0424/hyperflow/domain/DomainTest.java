package io.github.xiaoyi0424.hyperflow.domain;

import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.domain.exception.BizException;
import io.github.xiaoyi0424.hyperflow.domain.exception.ErrorCode;
import io.github.xiaoyi0424.hyperflow.domain.model.Entity;
import io.github.xiaoyi0424.hyperflow.domain.model.Order;
import io.github.xiaoyi0424.hyperflow.domain.result.Result;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class DomainTest {

    @Test
    void resultOkCarriesData() {
        Result<String> ok = Result.ok("value");
        assertTrue(ok.success());
        assertEquals("value", ok.data().orElseThrow());
        assertTrue(ok.errorCode().isEmpty());
    }

    @Test
    void resultFailCarriesErrorCode() {
        ErrorCode code = new ErrorCode() {
            @Override
            public String code() {
                return "ORDER.INVALID";
            }

            @Override
            public String message() {
                return "invalid order";
            }
        };
        Result<Order> fail = Result.fail(code);
        assertFalse(fail.success());
        assertEquals("ORDER.INVALID", fail.errorCode().orElseThrow().code());
        assertTrue(fail.data().isEmpty());
    }

    @Test
    void bizContextAttributesAreImmutable() {
        BizContext ctx = BizContext.of("t1", "u1", "trace1", "req1");
        assertTrue(ctx.attributes().isEmpty());
        assertThrows(UnsupportedOperationException.class,
                () -> ctx.attributes().put("k", "v"));
    }

    @Test
    void orderRejectsNegativeAmount() {
        assertThrows(IllegalArgumentException.class,
                () -> new Order(1L, "t1", "u1", new BigDecimal("-1"), Order.Status.CREATED));
    }

    @Test
    void entityEqualsHashCodeAndNullIdGuard() {
        Order a = new Order(1L, "t1", "u1", BigDecimal.TEN, Order.Status.CREATED);
        Order b = new Order(1L, "t2", "u2", BigDecimal.ONE, Order.Status.PAID);
        assertEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode());
        assertNotEquals(a, null);
        assertNotEquals(a, "other-type");
        assertEquals(1L, a.id());

        Entity<Long> x = new LongEntity(5L);
        Entity<Long> y = new LongEntity(5L);
        assertEquals(x, y);
        assertEquals(x.hashCode(), y.hashCode());
        assertThrows(NullPointerException.class, () -> new LongEntity(null));
    }

    static final class LongEntity extends Entity<Long> {
        LongEntity(Long id) {
            super(id);
        }
    }

    @Test
    void orderAccessorsAndNullGuards() {
        Order order = new Order(7L, "t1", "alice", new BigDecimal("9.9"), Order.Status.SHIPPED);
        assertEquals("t1", order.tenantId());
        assertEquals("alice", order.userId());
        assertEquals(new BigDecimal("9.9"), order.amount());
        assertEquals(Order.Status.SHIPPED, order.status());
        assertThrows(NullPointerException.class,
                () -> new Order(1L, null, "u1", BigDecimal.TEN, Order.Status.CREATED));
        assertThrows(NullPointerException.class,
                () -> new Order(1L, "t1", null, BigDecimal.TEN, Order.Status.CREATED));
        assertThrows(NullPointerException.class,
                () -> new Order(1L, "t1", "u1", null, Order.Status.CREATED));
        assertThrows(NullPointerException.class,
                () -> new Order(1L, "t1", "u1", BigDecimal.TEN, null));
    }

    @Test
    void resultFailWithCustomMessageAndEmptyOptionals() {
        ErrorCode code = new ErrorCode() {
            @Override
            public String code() {
                return "X.Y";
            }

            @Override
            public String message() {
                return "default message";
            }
        };
        Result<String> custom = Result.fail(code, "custom message");
        assertFalse(custom.success());
        assertEquals("custom message", custom.message().orElseThrow());
        Result<String> ok = Result.ok("v");
        assertTrue(ok.message().isEmpty());
        assertThrows(NullPointerException.class, () -> Result.fail((ErrorCode) null));
    }

    @Test
    void bizExceptionCarriesErrorCodeMessageAndCause() {
        ErrorCode code = new ErrorCode() {
            @Override
            public String code() {
                return "STABILITY.X";
            }

            @Override
            public String message() {
                return "stability failure";
            }
        };
        RuntimeException cause = new RuntimeException("root");
        BizException withCause = new BizException(code, cause);
        assertEquals("STABILITY.X", withCause.errorCode().code());
        assertEquals("stability failure", withCause.getMessage());
        assertEquals("root", withCause.getCause().getMessage());

        BizException plain = new BizException(code);
        assertEquals("stability failure", plain.getMessage());
        assertNull(plain.getCause());
    }

    @Test
    void bizContextNullAttributesAndAnonymousDefaults() {
        BizContext ctx = new BizContext("t1", "u1", "tr", "rq", null);
        assertTrue(ctx.attributes().isEmpty());
        BizContext anon = BizContext.anonymous();
        assertEquals("default", anon.tenantId());
        assertEquals("anonymous", anon.userId());
        assertEquals("", anon.traceId());
        assertEquals("", anon.requestId());
        assertEquals("t1", BizContext.of("t1", "u1", "tr", "rq").tenantId());
    }
}
