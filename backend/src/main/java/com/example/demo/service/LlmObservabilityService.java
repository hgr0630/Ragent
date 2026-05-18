package com.example.demo.service;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.concurrent.TimeUnit;

/**
 * LLM 可观测性服务
 * 记录自定义业务指标：对话模式、LLM 调用耗时、估算成本
 *
 * Spring AI 内置的 Micrometer Observation 已自动采集：
 * - spring.ai.chat.client: ChatClient 调用延迟/活跃数
 * - spring.ai.vector.store: VectorStore 操作延迟
 * - http.server.requests: HTTP 请求延迟/P99
 *
 * 本服务补充业务维度的指标
 */
@Service
public class LlmObservabilityService {

    private static final Logger log = LoggerFactory.getLogger(LlmObservabilityService.class);

    /** DeepSeek 模型定价（美元/千Token） */
    private static final double DEEPSEEK_INPUT_COST = 0.001;
    private static final double DEEPSEEK_OUTPUT_COST = 0.002;

    private final Counter ragModeCounter;
    private final Counter toolModeCounter;
    private final Counter llmInputTokenCounter;
    private final Counter llmOutputTokenCounter;
    private final Counter llmCostCounter;
    private final Timer ragRetrievalTimer;
    private final Timer rerankTimer;

    public LlmObservabilityService(MeterRegistry registry) {
        // 对话模式计数
        this.ragModeCounter = Counter.builder("chat.mode.count")
                .description("RAG 模式对话次数")
                .tag("mode", "rag")
                .register(registry);

        this.toolModeCounter = Counter.builder("chat.mode.count")
                .description("工具模式对话次数")
                .tag("mode", "tool")
                .register(registry);

        // LLM Token 使用量
        this.llmInputTokenCounter = Counter.builder("llm.tokens.total")
                .description("LLM 输入 Token 总量")
                .tag("type", "input")
                .tag("model", "deepseek")
                .register(registry);

        this.llmOutputTokenCounter = Counter.builder("llm.tokens.total")
                .description("LLM 输出 Token 总量")
                .tag("type", "output")
                .tag("model", "deepseek")
                .register(registry);

        // LLM 估算成本（美元）
        this.llmCostCounter = Counter.builder("llm.cost.total")
                .description("LLM 调用估算成本（美元）")
                .tag("model", "deepseek")
                .register(registry);

        // RAG 检索耗时
        this.ragRetrievalTimer = Timer.builder("rag.retrieval.duration")
                .description("RAG 向量检索耗时")
                .tag("type", "vector")
                .register(registry);

        // Rerank 耗时
        this.rerankTimer = Timer.builder("rag.rerank.duration")
                .description("Reranker 重排序耗时")
                .register(registry);
    }

    /**
     * 记录对话模式
     */
    public void recordMode(String mode) {
        if ("rag".equals(mode)) {
            ragModeCounter.increment();
        } else {
            toolModeCounter.increment();
        }
    }

    /**
     * 记录 LLM Token 使用量和估算成本
     * @param inputTokens  输入 Token 数
     * @param outputTokens 输出 Token 数
     */
    public void recordTokenUsage(long inputTokens, long outputTokens) {
        llmInputTokenCounter.increment(inputTokens);
        llmOutputTokenCounter.increment(outputTokens);

        // 估算成本
        double cost = (inputTokens / 1000.0) * DEEPSEEK_INPUT_COST
                    + (outputTokens / 1000.0) * DEEPSEEK_OUTPUT_COST;
        llmCostCounter.increment(cost);

        log.debug("LLM Token 使用: input={}, output={}, 估算成本=${:.6f}", inputTokens, outputTokens, cost);
    }

    /**
     * 基于响应长度估算 Token 数（流式模式下无法获取精确 Token 数）
     * 中文约 1.5 字符/Token，英文约 4 字符/Token，取中间值 2.5
     */
    public void recordEstimatedOutputTokens(String response) {
        if (response == null || response.isEmpty()) return;
        long estimatedTokens = (long) (response.length() / 2.5);
        recordTokenUsage(0, estimatedTokens);
    }

    /**
     * 记录 RAG 检索耗时
     */
    public void recordRetrievalDuration(long durationMs) {
        ragRetrievalTimer.record(durationMs, TimeUnit.MILLISECONDS);
    }

    /**
     * 记录 Rerank 耗时
     */
    public void recordRerankDuration(long durationMs) {
        rerankTimer.record(durationMs, TimeUnit.MILLISECONDS);
    }
}
