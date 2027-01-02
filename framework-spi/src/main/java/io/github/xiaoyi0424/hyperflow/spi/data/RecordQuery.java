package io.github.xiaoyi0424.hyperflow.spi.data;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 受治理业务查询条件：等值过滤、排序与分页。
 *
 * <p>条件由宿主实现在<b>权限过滤之后</b>应用——租户/行级权限永远先行，
 * 查询条件只能进一步缩小结果范围，无法用于越权读取。
 *
 * <p>分页语义：{@code pageNo/pageSize} 均大于 0 时启用分页，
 * 0 表示不分页返回全部（配合统计等聚合场景）。
 */
public record RecordQuery(Map<String, Object> filters, List<Order> orders, int pageNo, int pageSize) {

    public RecordQuery {
        filters = filters == null ? Map.of() : Map.copyOf(filters);
        orders = orders == null ? List.of() : List.copyOf(orders);
        if (pageNo < 0 || pageSize < 0) {
            throw new IllegalArgumentException("pageNo and pageSize must be >= 0 (0 = no paging)");
        }
        if (pageNo > 0 && pageSize <= 0) {
            throw new IllegalArgumentException("pageSize must be > 0 when pageNo is set");
        }
    }

    /** 排序项：按字段升序或降序。数值字段按数值比较，其余按字符串比较。 */
    public record Order(String field, boolean descending) {
        public static Order asc(String field) {
            return new Order(field, false);
        }

        public static Order desc(String field) {
            return new Order(field, true);
        }
    }

    /** 空条件：不过滤、不排序、不分页。 */
    public static RecordQuery none() {
        return new RecordQuery(Map.of(), List.of(), 0, 0);
    }

    /** 追加一个等值过滤条件，返回新条件对象（不可变）。 */
    public RecordQuery withFilter(String field, Object value) {
        Map<String, Object> copy = new LinkedHashMap<>(filters);
        copy.put(field, value);
        return new RecordQuery(copy, orders, pageNo, pageSize);
    }

    /** 追加一个排序项，返回新条件对象（不可变）。 */
    public RecordQuery withOrder(Order order) {
        List<Order> copy = new ArrayList<>(orders);
        copy.add(order);
        return new RecordQuery(filters, copy, pageNo, pageSize);
    }

    /** 设置分页，返回新条件对象（不可变）。 */
    public RecordQuery page(int pageNo, int pageSize) {
        return new RecordQuery(filters, orders, pageNo, pageSize);
    }

    public boolean paged() {
        return pageNo > 0 && pageSize > 0;
    }

    /**
     * 等值匹配语义（引擎与存储下推共用）：数值按数值比较，其余按字符串比较。
     */
    public boolean matches(Map<String, Object> record) {
        for (Map.Entry<String, Object> f : filters.entrySet()) {
            Object actual = record.get(f.getKey());
            Object expected = f.getValue();
            if (expected instanceof Number en && actual instanceof Number an) {
                if (en.doubleValue() != an.doubleValue()) {
                    return false;
                }
            } else if (!java.util.Objects.equals(String.valueOf(actual), String.valueOf(expected))) {
                return false;
            }
        }
        return true;
    }

    /** 依据 orders 生成记录比较器（数值按数值比较，其余按字符串比较）。 */
    public java.util.Comparator<Map<String, Object>> sortComparator() {
        java.util.Comparator<Map<String, Object>> comparator = (a, b) -> 0;
        for (Order order : orders) {
            java.util.Comparator<Map<String, Object>> next = java.util.Comparator.comparing(
                    r -> r.get(order.field()), RecordQuery::compareValues);
            if (order.descending()) {
                next = next.reversed();
            }
            comparator = comparator.thenComparing(next);
        }
        return comparator;
    }

    static int compareValues(Object a, Object b) {
        if (a instanceof Number na && b instanceof Number nb) {
            return Double.compare(na.doubleValue(), nb.doubleValue());
        }
        return String.valueOf(a).compareTo(String.valueOf(b));
    }
}
