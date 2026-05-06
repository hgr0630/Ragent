package com.example.demo.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.util.*;
import java.util.stream.Collectors;

/**
 * 百炼 Reranker 服务
 * 调用 qwen3-rerank 模型对检索结果重排序
 */
@Service
public class RerankService {

    private static final Logger log = LoggerFactory.getLogger(RerankService.class);

    private final RestTemplate restTemplate = new RestTemplate();
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Value("${bailian.rerank.api-key}")
    private String apiKey;

    @Value("${bailian.rerank.base-url}")
    private String baseUrl;

    @Value("${bailian.rerank.model}")
    private String model;

    /**
     * 对文档列表进行重排序
     *
     * @param query     用户查询
     * @param documents 候选文档列表
     * @param topN      返回前 N 个结果
     * @return 重排序后的文档列表
     */
    @Retry(name = "rerankApi", fallbackMethod = "rerankFallback")
    @CircuitBreaker(name = "rerankApi", fallbackMethod = "rerankFallback")
    public List<Document> rerank(String query, List<Document> documents, int topN) {
        if (documents.isEmpty()) return documents;

        try {
            // 构建请求体
            List<String> docTexts = documents.stream()
                    .map(Document::getText)
                    .collect(Collectors.toList());

            Map<String, Object> requestBody = new HashMap<>();
            requestBody.put("model", model);
            requestBody.put("query", query);
            requestBody.put("documents", docTexts);
            requestBody.put("top_n", Math.min(topN, docTexts.size()));
            requestBody.put("return_documents", true);

            // 调用百炼 Rerank API
            var headers = new org.springframework.http.HttpHeaders();
            headers.setContentType(org.springframework.http.MediaType.APPLICATION_JSON);
            headers.setBearerAuth(apiKey);

            String jsonBody = objectMapper.writeValueAsString(requestBody);
            var entity = new org.springframework.http.HttpEntity<>(jsonBody, headers);

            var response = restTemplate.postForEntity(baseUrl, entity, String.class);

            // 解析响应
            JsonNode root = objectMapper.readTree(response.getBody());
            JsonNode results = root.get("results");

            List<Document> rerankedDocs = new ArrayList<>();
            if (results != null && results.isArray()) {
                for (JsonNode result : results) {
                    int index = result.get("index").asInt();
                    double score = result.get("relevance_score").asDouble();
                    Document doc = documents.get(index);
                    doc.getMetadata().put("rerank_score", score);
                    rerankedDocs.add(doc);
                }
            }

            return rerankedDocs;

        } catch (Exception e) {
            log.warn("Reranker 调用失败，返回原始排序", e);
            throw new RuntimeException(e); // 让 Resilience4j 触发重试/熔断
        }
    }

    /**
     * Rerank 降级方法：重试耗尽或熔断开启时返回原始排序
     */
    private List<Document> rerankFallback(String query, List<Document> documents, int topN, Throwable t) {
        log.warn("Rerank 降级触发，返回原始排序: {}", t.getMessage());
        return documents.stream().limit(topN).collect(Collectors.toList());
    }
}
