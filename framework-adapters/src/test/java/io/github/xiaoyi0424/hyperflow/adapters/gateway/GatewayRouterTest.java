package io.github.xiaoyi0424.hyperflow.adapters.gateway;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class GatewayRouterTest {

    @Test
    void grayWeightAndOneClickRollback() {
        GatewayRouter router = new GatewayRouter();
        router.addRoute("/api/order", "order:v1", "order:v2");
        assertEquals("order:v1", router.route("/api/order/1", "tenantA", Map.of()), "默认全量稳定版");

        router.setGrayWeight("/api/order", 100);
        assertEquals("order:v2", router.route("/api/order/1", "tenantA", Map.of()), "100% 灰度");

        router.setGrayWeight("/api/order", 0);
        assertEquals("order:v1", router.route("/api/order/1", "tenantA", Map.of()), "一键回滚");
    }

    @Test
    void unknownRouteAndInvalidWeightRejected() {
        GatewayRouter router = new GatewayRouter();
        assertThrows(IllegalArgumentException.class, () -> router.route("/unknown", "t", Map.of()));
        assertThrows(IllegalArgumentException.class, () -> router.setGrayWeight("/api/order", 101));
    }
}
