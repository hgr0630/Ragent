package com.example.demo.controller;

import com.example.demo.config.RateLimit;
import com.example.demo.service.RerankService;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.milvus.v2.client.MilvusClientV2;
import io.milvus.v2.service.vector.request.QueryReq;
import io.milvus.v2.service.vector.response.QueryResp;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

import java.util.*;
import java.util.stream.Collectors;

/**
 * RAG 聊天接口（优化版）
 * 流程：Query Rewriting → 向量检索 + 关键词检索 → RRF 融合 → Reranker 重排序 → AI 回复
 */
@RestController
@RequestMapping("/rag")
public class RagChatController {

    private static final Logger log = LoggerFactory.getLogger(RagChatController.class);

    private final ChatClient chatClient;
    private final VectorStore vectorStore;
    private final RerankService rerankService;

    @Autowired(required = false)
    private MilvusClientV2 milvusClient;

    @Value("${spring.ai.vectorstore.milvus.collection-name:vector_store}")
    private String collectionName;

    private final ObjectMapper objectMapper = new ObjectMapper();

    public RagChatController(ChatClient.Builder builder, VectorStore vectorStore, RerankService rerankService) {
        this.vectorStore = vectorStore;
        this.rerankService = rerankService;
        this.chatClient = builder.build();
    }

    @RateLimit(maxRequests = 20, windowSeconds = 60)
    @PostMapping(value = "/chat", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<String> ragChat(@RequestBody Map<String, String> request) {
        String question = request.getOrDefault("question", "你好");

        // ========== 1. Query Rewriting：改写问题以提升检索效果 ==========
        String rewrittenQuery = rewriteQuery(question);

        // ========== 2. 向量检索（带相似度阈值过滤） ==========
        List<Document> vectorResults = vectorStore.similaritySearch(SearchRequest.builder()
                .query(rewrittenQuery)
                .topK(10)
                .similarityThreshold(0.5)
                .build());

        // ========== 3. 关键词检索（Milvus like 查询） ==========
        List<Document> keywordResults = keywordSearch(question, 10);

        // ========== 4. RRF 融合：向量 + 关键词结果合并 ==========
        List<Document> mergedResults = rrfMerge(vectorResults, keywordResults);

        // ========== 5. Reranker 重排序 ==========
        List<Document> finalResults = rerankService.rerank(question, mergedResults, 3);

        // ========== 6. 构建增强提示词并流式回复 ==========
        StringBuilder context = new StringBuilder();
        finalResults.forEach(doc -> {
            context.append("---\n");
            context.append("来源: ").append(doc.getMetadata().getOrDefault("source", "未知")).append("\n");
            if (doc.getMetadata().containsKey("rerank_score")) {
                context.append("相关度: ").append(String.format("%.2f", doc.getMetadata().get("rerank_score"))).append("\n");
            }
            context.append(doc.getText()).append("\n");
        });

        String systemPrompt = """
                你是一个知识助手。请根据以下参考资料回答用户的问题。
                如果参考资料中没有相关信息，请根据你的知识回答，但要说明这不是来自文档。
                请用中文回答。

                参考资料：
                %s
                """.formatted(context.toString());

        return chatClient.prompt()
                .system(systemPrompt)
                .user(question)
                .stream()
                .content();
    }

    /**
     * Query Rewriting：让 LLM 改写用户问题，使其更适合检索
     */
    private String rewriteQuery(String question) {
        try {
            String rewritePrompt = """
                    请将以下用户问题改写为更适合信息检索的查询语句。
                    要求：
                    1. 提取核心关键词和概念
                    2. 补充必要的上下文信息
                    3. 去除口语化表达
                    4. 只输出改写后的查询，不要解释

                    用户问题：%s
                    """.formatted(question);

            return chatClient.prompt()
                    .user(rewritePrompt)
                    .call()
                    .content();
        } catch (Exception e) {
            log.warn("Query Rewriting 失败，使用原始问题", e);
            return question;
        }
    }

    /**
     * 关键词检索：使用 Milvus 的 like 查询进行关键词匹配
     * 将问题拆分为关键词，在文档内容中搜索匹配
     */
    private List<Document> keywordSearch(String query, int topK) {
        if (milvusClient == null) return List.of();
        try {
            // 拆分关键词（中英文通用）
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

    /**
     * Reciprocal Rank Fusion (RRF) 融合
     * 将向量检索和关键词检索的结果合并，按 RRF 分数排序
     */
    private List<Document> rrfMerge(List<Document> vectorResults, List<Document> keywordResults) {
        if (keywordResults.isEmpty()) return vectorResults;
        if (vectorResults.isEmpty()) return keywordResults;

        Map<String, Document> docMap = new LinkedHashMap<>();
        Map<String, Double> scoreMap = new HashMap<>();
        double k = 60.0; // RRF 常数

        // 向量检索结果打分
        for (int i = 0; i < vectorResults.size(); i++) {
            String id = vectorResults.get(i).getId();
            docMap.put(id, vectorResults.get(i));
            scoreMap.merge(id, 1.0 / (k + i + 1), Double::sum);
        }

        // 关键词检索结果打分
        for (int i = 0; i < keywordResults.size(); i++) {
            String id = keywordResults.get(i).getId();
            docMap.putIfAbsent(id, keywordResults.get(i));
            scoreMap.merge(id, 1.0 / (k + i + 1), Double::sum);
        }

        // 按 RRF 分数降序排列
        return scoreMap.entrySet().stream()
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                .map(entry -> docMap.get(entry.getKey()))
                .collect(Collectors.toList());
    }
}
