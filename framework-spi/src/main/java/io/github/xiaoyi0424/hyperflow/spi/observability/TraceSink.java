package io.github.xiaoyi0424.hyperflow.spi.observability;

/**
 * 链路追踪接收端口：StabilityPipeline 中的 TraceStage 通过此端口上报 span，
 * 由可观测适配器（如 TraceRecorder）落库/导出，业务与稳定性层不感知实现。
 */
@FunctionalInterface
public interface TraceSink {
    void record(String name, String traceId, long durationNanos, boolean error);
}
