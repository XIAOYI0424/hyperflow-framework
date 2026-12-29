package io.github.xiaoyi0424.hyperflow.spi.observability;

import java.util.Map;

/** 审计接收端口：由可观测适配器实现（日志/ELK/审计库），业务不感知。 */
@FunctionalInterface
public interface AuditSink {
    void record(Map<String, Object> event);
}
