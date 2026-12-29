package io.github.xiaoyi0424.hyperflow.domain.port;

/**
 * 输出端口示例：库存预留。
 * 业务代码通过端口调用，具体实现（本地服务 / RPC / 事件）由适配器决定。
 */
public interface InventoryPort {
    void reserve(String orderId, String sku, int quantity);
}
