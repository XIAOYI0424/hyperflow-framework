package io.github.xiaoyi0424.hyperflow.adapters.governance;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 阶段 11 · 容量回归预测：对历史 QPS 序列做最小二乘线性回归，
 * 预测下一周期负载并给出扩容/收紧建议，供容量与成本治理决策使用。
 */
public final class CapacityForecaster {
    private final List<Double> history = new ArrayList<>();

    public void recordQps(double qps) {
        if (qps < 0) {
            throw new IllegalArgumentException("qps must be >= 0");
        }
        history.add(qps);
    }

    public Map<String, Object> forecast(int periodsAhead, double headroomFactor) {
        if (history.size() < 2 || periodsAhead < 0 || headroomFactor < 1) {
            throw new IllegalArgumentException("need >=2 samples and valid params");
        }
        int n = history.size();
        double sumX = 0;
        double sumY = 0;
        double sumXY = 0;
        double sumXX = 0;
        for (int i = 0; i < n; i++) {
            double x = i;
            double y = history.get(i);
            sumX += x;
            sumY += y;
            sumXY += x * y;
            sumXX += x * x;
        }
        double denominator = n * sumXX - sumX * sumX;
        double slope = denominator == 0 ? 0 : (n * sumXY - sumX * sumY) / denominator;
        double intercept = (sumY - slope * sumX) / n;
        double predicted = Math.max(0, intercept + slope * (n - 1 + periodsAhead));
        double recommended = predicted * headroomFactor;

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("predictedQps", predicted);
        out.put("recommendedCapacityQps", recommended);
        out.put("trend", slope > 0.5 ? "GROWING" : slope < -0.5 ? "SHRINKING" : "STABLE");
        out.put("action", recommended > history.get(n - 1) * 1.1 ? "SCALE_OUT"
                : slope < -0.5 ? "SCALE_IN" : "HOLD");
        return out;
    }
}
