package io.github.xiaoyi0424.hyperflow.adapters.gateway;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 网关路由与灰度引擎内核（纯 JDK）：按路径前缀匹配路由，支持按权重、
 * 租户/请求头灰度的版本分流，以及一键回滚（切换灰度权重）。
 * 生产可对接 ShenYu 等网关，路由与灰度契约不变。
 */
public final class GatewayRouter {
    private final List<Route> routes = new ArrayList<>();
    private final Map<String, Integer> grayWeights = new ConcurrentHashMap<>();

    public void addRoute(String pathPrefix, String stableTarget, String grayTarget) {
        routes.add(new Route(pathPrefix, stableTarget, grayTarget));
    }

    /** 设置某路由的灰度权重（0~100），0 即一键回滚到稳定版本。 */
    public void setGrayWeight(String pathPrefix, int weight) {
        if (weight < 0 || weight > 100) {
            throw new IllegalArgumentException("gray weight must be in [0,100]");
        }
        grayWeights.put(pathPrefix, weight);
    }

    public String route(String path, String tenantId, Map<String, String> headers) {
        for (Route r : routes) {
            if (path.startsWith(r.pathPrefix)) {
                int weight = grayWeights.getOrDefault(r.pathPrefix, 0);
                if (weight > 0 && (tenantId.hashCode() & Integer.MAX_VALUE) % 100 < weight) {
                    return r.grayTarget;
                }
                return r.stableTarget;
            }
        }
        throw new IllegalArgumentException("No route for path: " + path);
    }

    private record Route(String pathPrefix, String stableTarget, String grayTarget) {
    }
}
