package com.example.demo.controller;

import com.example.demo.config.RateLimit;
import com.example.demo.service.AgenticRagService;
import com.example.demo.service.ChatMemoryService;
import com.example.demo.service.LlmObservabilityService;
import com.example.demo.service.RagCacheService;
import com.example.demo.service.RerankService;
import com.example.demo.service.VectorMemoryService;
import com.example.demo.tools.CalculatorTool;
import com.example.demo.tools.SearchTool;
import com.example.demo.tools.WeatherTool;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.milvus.v2.client.MilvusClientV2;
import io.milvus.v2.service.vector.request.QueryReq;
import io.milvus.v2.service.vector.response.QueryResp;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Scope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Flux;

import java.util.*;
import java.util.stream.Collectors;

/**
 * 统一对话控制器
 * 核心逻辑：先检索向量库判断相似度 → 高相似度走 RAG → 低相似度走工具调用
 *
 * 流程：
 * 1. 用户提问 → 存入对话记忆（Redis + 向量化）
 * 2. 向量检索对话记忆 → 注入 Prompt 作为历史参考
 * 3. 向量检索知识库 → 检查相似度
 * 4. 相似度 >= 阈值 → RAG 增强（检索+Reranker） → 回答
 * 5. 相似度 < 阈值 → 工具模式（天气/计算器/搜索） → 回答
 * 6. AI 回答 → 存入对话记忆（Redis + 向量化）
 */
@RestController
@RequestMapping("/api")
public class UnifiedChatController {

    private static final Logger log = LoggerFactory.getLogger(UnifiedChatController.class);

    private final ChatClient.Builder chatClientBuilder;
    private final VectorStore vectorStore;
    private final RerankService rerankService;
    private final ChatMemoryService memoryService;
    private final VectorMemoryService vectorMemoryService;
    private final RagCacheService ragCacheService;
    private final LlmObservabilityService observabilityService;
    private final Tracer otelTracer;
    private final WeatherTool weatherTool;
    private final CalculatorTool calculatorTool;
    private final SearchTool searchTool;
    private final AgenticRagService agenticRagService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Autowired(required = false)
    private MilvusClientV2 milvusClient;

    @Value("${spring.ai.vectorstore.milvus.collection-name:vector_store}")
    private String collectionName;

    @Value("${chat.memory.rag-threshold:0.5}")
    private double ragThreshold;

    public UnifiedChatController(ChatClient.Builder chatClientBuilder,
                                 VectorStore vectorStore,
                                 RerankService rerankService,
                                 ChatMemoryService memoryService,
                                 VectorMemoryService vectorMemoryService,
                                 RagCacheService ragCacheService,
                                 LlmObservabilityService observabilityService,
                                 OpenTelemetry openTelemetry,
                                 WeatherTool weatherTool,
                                 CalculatorTool calculatorTool,
                                 SearchTool searchTool,
                                 AgenticRagService agenticRagService) {
        this.chatClientBuilder = chatClientBuilder;
        this.vectorStore = vectorStore;
        this.rerankService = rerankService;
        this.memoryService = memoryService;
        this.vectorMemoryService = vectorMemoryService;
        this.ragCacheService = ragCacheService;
        this.observabilityService = observabilityService;
        this.otelTracer = openTelemetry.getTracer("UnifiedChatController", "1.0.0");
        this.weatherTool = weatherTool;
        this.calculatorTool = calculatorTool;
        this.searchTool = searchTool;
        this.agenticRagService = agenticRagService;
    }

    /**
     * 统一对话接口
     * @param sessionId 会话ID（用于对话记忆隔离）
     * @param request   请求体，包含 question
     */
    @RateLimit(maxRequests = 20, windowSeconds = 60)
    @PostMapping(value = "/chat", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<Flux<String>> chat(@RequestHeader(value = "X-Session-Id", defaultValue = "default") String sessionId,
                             @RequestBody Map<String, String> request) {
        String question = request.getOrDefault("question", "你好");

        // 创建显式 OTel Span，覆盖整个聊天流程（解决 SSE 流式场景下 HTTP Span 提前结束的问题）
        // 注意：Span 定义在 try 块外，以便在 handleRagMode/handleToolMode 中访问
        Span chatSpan = otelTracer.spanBuilder("chat")
                .setAttribute("session.id", sessionId)
                .setAttribute("chat.input", question)
                .startSpan();
        Scope chatScope = chatSpan.makeCurrent();

        try {
        // 1. 存入用户消息到 Redis 记忆
        memoryService.addUserMessage(sessionId, question);

        // 2. 向量检索该用户的历史相关对话
        String recalledHistory = vectorMemoryService.recallRelevantHistory(sessionId, question);

        // 埋点：记录 Embedding 输入（被向量化的查询文本）和召回的历史记忆
        Span embedSpan = otelTracer.spanBuilder("embedding.query").startSpan();
        try {
            embedSpan.setAttribute("embedding.input.text", question);
            embedSpan.setAttribute("embedding.purpose", "vector_search");
        } finally {
            embedSpan.end();
        }
        if (recalledHistory != null && !recalledHistory.isBlank()) {
            chatSpan.setAttribute("chat.recalled.history", recalledHistory.length() > 300 ? recalledHistory.substring(0, 300) + "..." : recalledHistory);
        }

        // 3. 检索知识库（带缓存），判断是否走 RAG（带埋点：记录检索到的文档）
        long retrievalStart = System.currentTimeMillis();
        List<Document> vectorResults = ragCacheService.similaritySearch(question, 5, ragThreshold);
        observabilityService.recordRetrievalDuration(System.currentTimeMillis() - retrievalStart);

        // 埋点：记录 Milvus 检索结果详情
        Span retrievalSpan = otelTracer.spanBuilder("milvus.retrieval").startSpan();
        try {
            retrievalSpan.setAttribute("rag.query", question);
            retrievalSpan.setAttribute("rag.result.count", vectorResults.size());
            StringBuilder docSummary = new StringBuilder();
            for (int i = 0; i < Math.min(vectorResults.size(), 5); i++) {
                Document d = vectorResults.get(i);
                String source = (String) d.getMetadata().getOrDefault("source", "未知");
                Double score = d.getScore();
                String textPreview = d.getText().length() > 100 ? d.getText().substring(0, 100) + "..." : d.getText();
                docSummary.append(String.format("[%d] source=%s score=%.3f text=%s | ", i + 1, source, score != null ? score : 0, textPreview));
            }
            if (!vectorResults.isEmpty()) {
                retrievalSpan.setAttribute("rag.results", docSummary.toString().trim());
            }
        } finally {
            retrievalSpan.end();
        }

        String mode;
        Flux<String> responseFlux;

        if (!vectorResults.isEmpty()) {
            // ===== Agentic RAG 模式 =====
            mode = "agentic-rag";
            observabilityService.recordMode("agentic-rag");
            responseFlux = handleAgenticRagMode(sessionId, question, recalledHistory, chatSpan);
        } else {
            // ===== 工具模式 =====
            mode = "tool";
            observabilityService.recordMode("tool");
            responseFlux = handleToolMode(sessionId, question, recalledHistory);
        }

        // 记录对话模式到 Span
        chatSpan.setAttribute("chat.mode", mode);

        // 4. 流开头发送模式标记，流结束时存入记忆（Redis + 向量化）
        final String modeTag = mode;
        Flux<String> fullFlux = Flux.concat(
                Flux.just(modeTag),
                Flux.create(sink -> {
                    StringBuilder fullResponse = new StringBuilder();
                    responseFlux.subscribe(
                            chunk -> {
                                fullResponse.append(chunk);
                                sink.next(chunk);
                            },
                            error -> {
                                log.error("流式响应错误", error);
                                chatSpan.setAttribute("chat.error", error.getMessage());
                                sink.next("[流式响应出错，请重试]");
                                sink.complete();
                            },
                            () -> {
                                // 存入 Redis 短期记忆
                                memoryService.addAssistantMessage(sessionId, fullResponse.toString());
                                // 追加到 Redis 缓冲区（攒够 N 轮后异步摘要+向量化）
                                vectorMemoryService.appendToBuffer(sessionId, question, fullResponse.toString());
                                // 记录估算 Token 使用量
                                observabilityService.recordEstimatedOutputTokens(fullResponse.toString());
                                // 记录输出到追踪 Span（解决 LangFuse 输出为空的问题）
                                chatSpan.setAttribute("chat.output", fullResponse.toString());
                                // 注意：Span 在 finally 块中统一关闭
                                sink.complete();
                            }
                    );
                })
        );

        return ResponseEntity.ok()
                .header("X-Response-Mode", modeTag)
                .body(fullFlux);
        } finally {
            // 关闭 Scope 和 Span
            chatScope.close();
            chatSpan.end();
        }
    }

    /**
     * Agentic RAG 模式：自反思检索循环
     * LLM 评估检索质量 → 不满足则改写查询重新搜索 → 最多 3 轮 → 生成回答
     */
    private Flux<String> handleAgenticRagMode(String sessionId, String question, String recalledHistory, Span chatSpan) {
        // 1. 执行 Agentic RAG 自反思检索循环
        long agenticStart = System.currentTimeMillis();
        AgenticRagService.AgenticRagResult agenticResult = agenticRagService.executeAgenticSearch(question);
        long agenticDuration = System.currentTimeMillis() - agenticStart;

        chatSpan.setAttribute("agentic.iterations", agenticResult.iterationsUsed());
        chatSpan.setAttribute("agentic.satisfied", agenticResult.satisfied());
        chatSpan.setAttribute("agentic.docs", agenticResult.allDocuments().size());
        chatSpan.setAttribute("agentic.duration_ms", agenticDuration);
        observabilityService.recordRetrievalDuration(agenticDuration);

        // 2. 构建知识库上下文
        StringBuilder context = new StringBuilder();
        agenticResult.allDocuments().forEach(doc -> {
            context.append("---\n");
            context.append("来源: ").append(doc.getMetadata().getOrDefault("source", "知识库")).append("\n");
            Object rscore = doc.getMetadata().get("rerank_score");
            if (rscore != null) {
                context.append("相关度: ").append(String.format("%.2f", rscore)).append("\n");
            }
            context.append(doc.getText()).append("\n");
        });

        // 3. 构建系统提示词
        String baseInstruction = "你是一个智能知识助手。"
                + "请根据以下参考资料回答用户的问题。"
                + "检索过程经过了 " + agenticResult.iterationsUsed() + " 轮自我优化。"
                + (agenticResult.satisfied() ? "检索结果质量良好。" : "部分信息可能不够完整。")
                + "\n\n重要：回答末尾必须以\"参考资料\"为标题，列出本次回答引用的文档来源。";
        String systemPrompt = buildSystemPrompt(baseInstruction, context.toString(), recalledHistory);

        // 埋点
        Span promptSpan = otelTracer.spanBuilder("llm.prompt").startSpan();
        try {
            promptSpan.setAttribute("llm.mode", "agentic-rag");
            promptSpan.setAttribute("llm.agentic.iterations", agenticResult.iterationsUsed());
            promptSpan.setAttribute("llm.system.prompt", systemPrompt.length() > 500 ? systemPrompt.substring(0, 500) + "..." : systemPrompt);
            promptSpan.setAttribute("llm.user.question", question);
        } finally {
            promptSpan.end();
        }

        ChatMemoryService.WindowedHistory windowedHistory = memoryService.getWindowedHistory(sessionId, question);
        List<Message> history = windowedHistory.toMessageList();

        ChatClient chatClient = chatClientBuilder.build();
        log.info("[AgenticRAG] 发送请求到 DeepSeek | tools=searchTool | historySize={} | question={}",
                history.size(), question.length() > 40 ? question.substring(0, 40) + "..." : question);
        return chatClient.prompt()
                .system(systemPrompt)
                .messages(history)
                .user(question)
                .tools(searchTool)
                .stream()
                .content();
    }

    /**
     * RAG 模式：向量检索 + 关键词检索 → RRF 融合 → Reranker → 增强回答
     */
    private Flux<String> handleRagMode(String sessionId, String question, List<Document> vectorResults, String recalledHistory, Span chatSpan) {
        // 关键词检索
        List<Document> keywordResults = keywordSearch(question, 5);

        // RRF 融合
        List<Document> mergedResults = rrfMerge(vectorResults, keywordResults);

        // Reranker 重排序
        long rerankStart = System.currentTimeMillis();
        List<Document> finalResults = rerankService.rerank(question, mergedResults, 3);
        observabilityService.recordRerankDuration(System.currentTimeMillis() - rerankStart);

        // 埋点：记录 Rerank 结果详情
        Span rerankSpan = otelTracer.spanBuilder("rag.rerank").startSpan();
        try {
            rerankSpan.setAttribute("rerank.input.count", mergedResults.size());
            rerankSpan.setAttribute("rerank.output.count", finalResults.size());
            StringBuilder rerankSummary = new StringBuilder();
            for (int i = 0; i < finalResults.size(); i++) {
                Document d = finalResults.get(i);
                String source = (String) d.getMetadata().getOrDefault("source", "未知");
                Object rscore = d.getMetadata().get("rerank_score");
                String textPreview = d.getText().length() > 80 ? d.getText().substring(0, 80) + "..." : d.getText();
                rerankSummary.append(String.format("[%d] source=%s rerank_score=%s text=%s | ", i + 1, source, rscore != null ? rscore : "N/A", textPreview));
            }
            if (!finalResults.isEmpty()) {
                rerankSpan.setAttribute("rerank.results", rerankSummary.toString().trim());
            }
        } finally {
            rerankSpan.end();
        }

        // 构建知识库上下文
        StringBuilder context = new StringBuilder();
        finalResults.forEach(doc -> {
            context.append("---\n");
            context.append("来源: ").append(doc.getMetadata().getOrDefault("source", "知识库")).append("\n");
            if (doc.getMetadata().containsKey("rerank_score")) {
                context.append("相关度: ").append(String.format("%.2f", doc.getMetadata().get("rerank_score"))).append("\n");
            }
            context.append(doc.getText()).append("\n");
        });

        // 构建系统提示词（知识库 + 历史对话）
        String systemPrompt = buildSystemPrompt(
                "你是一个智能知识助手。请根据以下参考资料回答用户的问题。如果参考资料中没有相关信息，请根据你的知识回答，但要说明这不是来自文档。" +
                "\n\n重要：回答末尾必须以\"参考资料\"为标题，列出本次回答引用的文档来源。",
                context.toString(),
                recalledHistory
        );

        // 埋点：记录 RAG 模式下发给 LLM 的完整 Prompt
        Span promptSpan = otelTracer.spanBuilder("llm.prompt").startSpan();
        try {
            promptSpan.setAttribute("llm.mode", "rag");
            promptSpan.setAttribute("llm.system.prompt", systemPrompt.length() > 500 ? systemPrompt.substring(0, 500) + "..." : systemPrompt);
            promptSpan.setAttribute("llm.user.question", question);
            promptSpan.setAttribute("llm.knowledge.context", context.toString().length() > 300 ? context.toString().substring(0, 300) + "..." : context.toString());
            if (recalledHistory != null && !recalledHistory.isBlank()) {
                promptSpan.setAttribute("llm.recalled.history", recalledHistory.length() > 200 ? recalledHistory.substring(0, 200) + "..." : recalledHistory);
            }
        } finally {
            promptSpan.end();
        }

        ChatMemoryService.WindowedHistory windowedHistory = memoryService.getWindowedHistory(sessionId, question);
        List<Message> history = windowedHistory.toMessageList();

        // 埋点：记录上下文压缩信息（如果有摘要）
        if (!windowedHistory.getCompressedSummaries().isEmpty()) {
            chatSpan.setAttribute("chat.compressed.summaries", windowedHistory.getCompressedSummaries().size());
            chatSpan.setAttribute("chat.context.tokens", windowedHistory.estimateTotalTokens());
        }

        ChatClient chatClient = chatClientBuilder.build();
        return chatClient.prompt()
                .system(systemPrompt)
                .messages(history)
                .user(question)
                .stream()
                .content();
    }

    /**
     * 工具模式：LLM 自主选择合适的工具（天气/计算器/搜索）
     */
    private Flux<String> handleToolMode(String sessionId, String question, String recalledHistory) {
        String systemPrompt = buildSystemPrompt(
                "你是一个智能助手，可以通过调用工具来帮助用户。根据用户的问题，选择合适的工具：\n" +
                "- 查询天气信息 → 使用天气工具\n" +
                "- 数学计算 → 使用计算器工具\n" +
                "- 查询最新信息、新闻、实时数据、日期时间 → 使用搜索工具\n" +
                "- 不需要工具的普通问题 → 直接回答\n\n" +
                "重要提示：你的训练数据截止日期较早，可能不包含当前年份信息。\n" +
                "当搜索日期、时间、当前资讯时，不要在搜索词中添加年份假设（如'2025年'），\n" +
                "应使用'今天'、'现在'、'当前'等中性词，或直接用用户原话搜索。",
                null,
                recalledHistory
        );

        // 埋点：记录 Tool 模式下发给 LLM 的完整 Prompt
        Span promptSpan = otelTracer.spanBuilder("llm.prompt").startSpan();
        try {
            promptSpan.setAttribute("llm.mode", "tool");
            promptSpan.setAttribute("llm.system.prompt", systemPrompt.length() > 500 ? systemPrompt.substring(0, 500) + "..." : systemPrompt);
            promptSpan.setAttribute("llm.user.question", question);
            if (recalledHistory != null && !recalledHistory.isBlank()) {
                promptSpan.setAttribute("llm.recalled.history", recalledHistory.length() > 200 ? recalledHistory.substring(0, 200) + "..." : recalledHistory);
            }
            promptSpan.setAttribute("llm.tools.available", "weatherFunction, calculatorFunction, search");
        } finally {
            promptSpan.end();
        }

        ChatMemoryService.WindowedHistory windowedHistory = memoryService.getWindowedHistory(sessionId, question);
        List<Message> history = windowedHistory.toMessageList();

        ChatClient chatClient = chatClientBuilder.build();
        return chatClient.prompt()
                .system(systemPrompt)
                .messages(history)
                .user(question)
                .tools(weatherTool, calculatorTool, searchTool)
                .stream()
                .content();
    }

    /**
     * 构建系统提示词，统一注入知识库上下文和历史对话记忆
     */
    private String buildSystemPrompt(String baseInstruction, String knowledgeContext, String recalledHistory) {
        StringBuilder prompt = new StringBuilder();
        prompt.append(baseInstruction);
        prompt.append("\n请用中文回答，使用 Markdown 格式使回答更清晰。\n");

        // 注入知识库上下文
        if (knowledgeContext != null && !knowledgeContext.isBlank()) {
            prompt.append("\n参考资料：\n").append(knowledgeContext);
        }

        // 注入向量召回的历史对话
        if (recalledHistory != null && !recalledHistory.isBlank()) {
            prompt.append("\n").append(recalledHistory);
            prompt.append("请结合以上历史对话记录来理解用户的意图，保持对话的连贯性。\n");
        }

        return prompt.toString();
    }

    /**
     * 清除会话记忆（Redis + 向量）
     */
    @DeleteMapping("/chat/memory")
    public Map<String, String> clearMemory(@RequestHeader(value = "X-Session-Id", defaultValue = "default") String sessionId) {
        memoryService.clearHistory(sessionId);
        // 先刷盘剩余缓冲，再清除向量记忆
        vectorMemoryService.flushBuffer(sessionId);
        vectorMemoryService.clearVectorMemory(sessionId);
        return Map.of("message", "会话记忆已清除（含缓冲区和向量记忆）");
    }

    // ========== 关键词检索 & RRF 融合 ==========

    private List<Document> keywordSearch(String query, int topK) {
        if (milvusClient == null) return List.of();
        try {
            String[] keywords = query.replaceAll("[\u3001\u3002\uff0c\uff01\uff1f\uff1b\uff1a\u201c\u201d\u2018\u2019\uff08\uff09\u3010\u3011\u300a\u300b,.!?;:()\\[\\]{}<>]", " ")
                    .trim().split("\\s+");
            StringBuilder filter = new StringBuilder();
            for (String kw : keywords) {
                if (kw.length() < 2) continue;
                if (filter.length() > 0) filter.append(" || ");
                filter.append("content like \"%").append(kw).append("%\"");
            }
            if (filter.isEmpty()) return List.of();

            QueryReq queryReq = QueryReq.builder()
                    .collectionName(collectionName)
                    .filter(filter.toString())
                    .outputFields(Arrays.asList("content", "metadata"))
                    .limit((long) topK)
                    .build();

            QueryResp queryResp = milvusClient.query(queryReq);
            List<QueryResp.QueryResult> results = queryResp.getQueryResults();

            List<Document> documents = new ArrayList<>();
            for (QueryResp.QueryResult result : results) {
                Map<String, Object> entity = result.getEntity();
                String content = String.valueOf(entity.getOrDefault("content", ""));
                String metadataStr = String.valueOf(entity.getOrDefault("metadata", "{}"));
                try {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> metadata = objectMapper.readValue(metadataStr, Map.class);
                    documents.add(new Document(content, metadata));
                } catch (Exception e) {
                    documents.add(new Document(content));
                }
            }
            return documents;
        } catch (Exception e) {
            log.error("关键词检索失败", e);
            return List.of();
        }
    }

    private List<Document> rrfMerge(List<Document> vectorResults, List<Document> keywordResults) {
        if (keywordResults.isEmpty()) return vectorResults;
        if (vectorResults.isEmpty()) return keywordResults;

        Map<String, Document> docMap = new LinkedHashMap<>();
        Map<String, Double> scoreMap = new HashMap<>();
        double k = 60.0;

        for (int i = 0; i < vectorResults.size(); i++) {
            String id = vectorResults.get(i).getId();
            docMap.put(id, vectorResults.get(i));
            scoreMap.merge(id, 1.0 / (k + i + 1), Double::sum);
        }

        for (int i = 0; i < keywordResults.size(); i++) {
            String id = keywordResults.get(i).getId();
            docMap.putIfAbsent(id, keywordResults.get(i));
            scoreMap.merge(id, 1.0 / (k + i + 1), Double::sum);
        }

        return scoreMap.entrySet().stream()
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                .map(entry -> docMap.get(entry.getKey()))
                .collect(Collectors.toList());
    }
}
