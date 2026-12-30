package io.github.xiaoyi0424.hyperflow.spi.adapter;

/** 外部适配器健康探针：由宿主按中间件实现（连接/连接池/权限探测），故障即 fail-closed。 */
@FunctionalInterface
public interface AdapterHealthProbe {
    boolean healthy();
}
