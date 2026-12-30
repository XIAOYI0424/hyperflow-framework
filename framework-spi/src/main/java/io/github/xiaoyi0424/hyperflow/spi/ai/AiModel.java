package io.github.xiaoyi0424.hyperflow.spi.ai;

/**
 * 可选大模型适配点：宿主可接入 OpenAI / Ollama / 内部模型服务实现此 SPI。
 *
 * <p>模型输出一律视为不可信草案，必须经过元数据校验、生成物白名单校验与人工 review
 * 才能进入底座，禁止模型直接修改运行期状态。
 */
@FunctionalInterface
public interface AiModel {
    String generate(String prompt);
}
