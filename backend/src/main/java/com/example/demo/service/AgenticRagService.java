package com.example.demo.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.stream.Collectors;

/**
 * Agentic RAG Service — Self-Reflective Retrieval Loop
 *
 * Flow:
 *   userQuestion → search → LLM evaluates relevance
 *     → score ≥ threshold → return results
 *     → score < threshold → LLM reformulates query → search again
 *     → max 3 iterations, accumulating unique documents
 *
 * This transforms the one-shot RAG pipeline into an agentic loop
 * where the LLM acts as a retrieval quality evaluator and query optimizer.
 */
@Service
public class AgenticRagService {

    private static final Logger log = LoggerFactory.getLogger(AgenticRagService.class);

    private final VectorStore vectorStore;
    private final RerankService rerankService;
    private final ChatClient.Builder chatClientBuilder;
    private final ObjectMapper objectMapper;

    @Value("${agentic.rag.max-iterations:3}")
    private int maxIterations;

    @Value("${agentic.rag.relevance-threshold:7}")
    private int relevanceThreshold;

    @Value("${agentic.rag.top-k:5}")
    private int topK;

    @Value("${agentic.rag.similarity-threshold:0.5}")
    private double similarityThreshold;

    public AgenticRagService(VectorStore vectorStore,
                             RerankService rerankService,
                             ChatClient.Builder chatClientBuilder,
                             ObjectMapper objectMapper) {
        this.vectorStore = vectorStore;
        this.rerankService = rerankService;
        this.chatClientBuilder = chatClientBuilder;
        this.objectMapper = objectMapper;
    }

    /**
     * Execute the agentic RAG search loop.
     *
     * @param userQuestion the original user question
     * @return AgenticRagResult containing all accumulated documents and metadata
     */
    public AgenticRagResult executeAgenticSearch(String userQuestion) {
        long startTime = System.currentTimeMillis();

        // Deduplicate by document ID across iterations
        Map<String, Document> accumulatedDocs = new LinkedHashMap<>();
        StringBuilder evaluationTrail = new StringBuilder();
        String currentQuery = userQuestion;
        boolean satisfied = false;
        int iterations = 0;

        for (int i = 0; i < maxIterations; i++) {
            iterations = i + 1;
            log.info("[Agentic RAG] Iteration {}/{}: query=\"{}\"", iterations, maxIterations,
                    currentQuery.length() > 60 ? currentQuery.substring(0, 60) + "..." : currentQuery);

            // ① Search
            List<Document> results = search(currentQuery);
            if (results.isEmpty()) {
                log.info("[Agentic RAG] No results found for query, breaking loop");
                evaluationTrail.append(String.format("[轮次%d] 未检索到结果\n", iterations));
                break;
            }

            // ② Rerank
            results = rerankService.rerank(currentQuery, results, topK);

            // ③ Accumulate (deduplicate by ID)
            for (Document doc : results) {
                String docId = doc.getId() != null ? doc.getId() : doc.getText().substring(0, Math.min(40, doc.getText().length()));
                accumulatedDocs.putIfAbsent(docId, doc);
            }

            // ④ Evaluate relevance
            RelevanceEvaluation eval = evaluateRelevance(userQuestion, new ArrayList<>(accumulatedDocs.values()));
            evaluationTrail.append(String.format("[轮次%d] 评分:%d/%d 结论:%s\n",
                    iterations, eval.score(), 10, eval.reasoning()));
            log.info("[Agentic RAG] Evaluation: score={}/10, sufficient={}", eval.score(), eval.sufficient());

            if (eval.sufficient()) {
                satisfied = true;
                break;
            }

            // ⑤ Reformulate query
            String newQuery = reformulateQuery(userQuestion, new ArrayList<>(accumulatedDocs.values()), eval);
            if (newQuery == null || newQuery.isBlank() || newQuery.equals(currentQuery)) {
                log.info("[Agentic RAG] Reformulation produced no new query, breaking loop");
                break;
            }
            currentQuery = newQuery;
        }

        long elapsed = System.currentTimeMillis() - startTime;
        log.info("[Agentic RAG] Completed: iterations={}, docs={}, satisfied={}, elapsed={}ms",
                iterations, accumulatedDocs.size(), satisfied, elapsed);

        return new AgenticRagResult(
                new ArrayList<>(accumulatedDocs.values()),
                iterations,
                evaluationTrail.toString(),
                satisfied
        );
    }

    /**
     * Execute a single vector search iteration.
     */
    private List<Document> search(String query) {
        try {
            return vectorStore.similaritySearch(
                    SearchRequest.builder()
                            .query(query)
                            .topK(topK)
                            .similarityThreshold(similarityThreshold)
                            .build()
            );
        } catch (Exception e) {
            log.error("[Agentic RAG] Search failed", e);
            return List.of();
        }
    }

    /**
     * Use LLM to evaluate the relevance and completeness of retrieved documents.
     */
    private RelevanceEvaluation evaluateRelevance(String query, List<Document> allResults) {
        try {
            StringBuilder docsText = new StringBuilder();
            for (int i = 0; i < allResults.size(); i++) {
                Document doc = allResults.get(i);
                String text = doc.getText().length() > 300
                        ? doc.getText().substring(0, 300) + "..."
                        : doc.getText();
                docsText.append(String.format("[%d] %s\n", i + 1, text));
            }

            String prompt = String.format("""
                    你是一个检索质量评估专家。请评估以下检索结果对用户问题的覆盖程度。

                    用户问题: %s

                    已检索到的文档片段（共%d条）:
                    %s

                    请从0到10打分，并说明理由。
                    - 8-10分：文档充分覆盖了问题，可以高质量回答
                    - 5-7分：部分覆盖，但缺少关键信息
                    - 0-4分：完全不相关或严重不足

                    请严格用JSON格式回复，不要输出其他内容:
                    {"score": 8, "reasoning": "文档涵盖了...", "missingInfo": "缺少关于...的信息", "querySuggestion": "改进后的搜索问题"}
                    """, query, allResults.size(), docsText);

            ChatClient chatClient = chatClientBuilder.build();
            String response = chatClient.prompt()
                    .system("你是一个检索质量评估专家。只输出JSON格式的评估结果。")
                    .user(prompt)
                    .call()
                    .content();

            // Parse JSON response
            String clean = response.trim();
            if (clean.startsWith("```")) {
                clean = clean.replaceAll("```\\w*\\n?", "").replaceAll("```$", "").trim();
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> map = objectMapper.readValue(clean, Map.class);

            int score = map.containsKey("score") ? ((Number) map.get("score")).intValue() : 5;
            String reasoning = (String) map.getOrDefault("reasoning", "无法评估");
            String missingInfo = (String) map.getOrDefault("missingInfo", "");
            String querySuggestion = (String) map.getOrDefault("querySuggestion", "");

            return new RelevanceEvaluation(score, score >= relevanceThreshold, reasoning, missingInfo, querySuggestion);

        } catch (Exception e) {
            log.warn("[Agentic RAG] Relevance evaluation failed, assuming sufficient", e);
            // Graceful degradation: assume results are good enough
            return new RelevanceEvaluation(relevanceThreshold, true,
                    "评估失败，降级使用当前结果", "", "");
        }
    }

    /**
     * Use LLM to reformulate the query based on identified knowledge gaps.
     */
    private String reformulateQuery(String originalQuery, List<Document> allResults,
                                     RelevanceEvaluation eval) {
        try {
            StringBuilder summary = new StringBuilder();
            for (int i = 0; i < Math.min(allResults.size(), 5); i++) {
                Document doc = allResults.get(i);
                String preview = doc.getText().length() > 150
                        ? doc.getText().substring(0, 150) + "..."
                        : doc.getText();
                summary.append(String.format("- %s\n", preview));
            }

            String prompt = String.format("""
                    你是一个搜索优化专家。用户的原始问题是:
                    "%s"

                    当前已检索到的信息摘要:
                    %s

                    评估显示还缺少以下信息:
                    %s

                    请生成1个更精确的中文搜索查询，以补充缺失的信息。
                    要求：
                    - 使用具体的关键词
                    - 聚焦在缺失的信息上
                    - 保持与原始问题的相关性
                    - 回复只需搜索查询本身，不要任何其他内容
                    """, originalQuery, summary, eval.missingInfo());

            ChatClient chatClient = chatClientBuilder.build();
            String newQuery = chatClient.prompt()
                    .system("你是一个专业的搜索查询优化器。只需输出搜索查询文本。")
                    .user(prompt)
                    .call()
                    .content();

            // Clean up: remove quotes, extra whitespace
            newQuery = newQuery.trim().replaceAll("^[\"']|[\"']$", "");

            if (newQuery.isBlank() || newQuery.equals(originalQuery)) {
                return null;
            }

            log.debug("[Agentic RAG] Reformulated query: {}", newQuery);
            return newQuery;

        } catch (Exception e) {
            log.warn("[Agentic RAG] Query reformulation failed", e);
            return null; // Signal to break the loop
        }
    }

    // ===== Data Records =====

    public record AgenticRagResult(
            List<Document> allDocuments,
            int iterationsUsed,
            String evaluationTrail,
            boolean satisfied
    ) {}

    public record RelevanceEvaluation(
            int score,
            boolean sufficient,
            String reasoning,
            String missingInfo,
            String querySuggestion
    ) {}
}
