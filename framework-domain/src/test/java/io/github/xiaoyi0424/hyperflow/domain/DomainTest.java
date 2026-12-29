package io.github.xiaoyi0424.hyperflow.domain;

import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.domain.exception.ErrorCode;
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
}
