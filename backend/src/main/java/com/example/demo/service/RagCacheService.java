package com.example.demo.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * RAG 检索缓存服务
 * 将向量检索结果缓存到 Redis，相同 query 短时间内命中缓存
 * 减少重复 Embedding + Reranker 调用
 */
@Service
public class RagCacheService {

    private static final Logger log = LoggerFactory.getLogger(RagCacheService.class);

    private static final String CACHE_KEY_PREFIX = "rag:cache:";
    private static final Duration DEFAULT_TTL = Duration.ofMinutes(5);

    private final VectorStore vectorStore;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    public RagCacheService(@Qualifier("vectorStore") VectorStore vectorStore,
                           StringRedisTemplate redisTemplate,
                           ObjectMapper objectMapper) {
        this.vectorStore = vectorStore;
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    /**
     * 带缓存的向量相似度搜索
     *
     * @param query     查询文本
     * @param topK      返回数量
     * @param threshold 相似度阈值
     * @return 缓存的检索结果
     */
    public List<Document> similaritySearch(String query, int topK, double threshold) {
        String cacheKey = buildCacheKey(query, topK, threshold);

        // 先查缓存
        try {
            String cached = redisTemplate.opsForValue().get(cacheKey);
            if (cached != null) {
                log.debug("RAG 缓存命中: queryHash={}", sha256(query));
                return deserializeDocuments(cached);
            }
        } catch (Exception e) {
            log.warn("RAG 缓存读取失败，降级直接检索", e);
        }

        // 缓存未命中，执行检索
        List<Document> results = vectorStore.similaritySearch(
                SearchRequest.builder()
                        .query(query)
                        .topK(topK)
                        .similarityThreshold(threshold)
                        .build()
        );

        // 写入缓存
        try {
            String json = serializeDocuments(results);
            redisTemplate.opsForValue().set(cacheKey, json, DEFAULT_TTL);
            log.debug("RAG 缓存写入: queryHash={}, docs={}", sha256(query), results.size());
        } catch (Exception e) {
            log.warn("RAG 缓存写入失败", e);
        }

        return results;
    }

    /**
     * 清除指定 query 的缓存（文档更新后调用，让缓存失效）
     */
    public void invalidate(String query) {
        // 由于缓存 key 包含 topK 和 threshold，这里只能做前缀扫描删除
        // 但 Redis 没有高效的批量前缀删除；实际使用中，上传文档后直接设置缓存标记
        // 使所有缓存短暂失效
        String invalidateMarker = "rag:cache:invalidate";
        redisTemplate.opsForValue().set(invalidateMarker, String.valueOf(System.currentTimeMillis()),
                60, TimeUnit.SECONDS);
        log.info("触发 RAG 缓存全局失效标记");
    }

    /**
     * 缓存状态查询
     */
    public Map<String, Object> getCacheStats() {
        Map<String, Object> stats = new HashMap<>();
        // 扫描缓存 key 数量
        try {
            Set<String> keys = redisTemplate.keys(CACHE_KEY_PREFIX + "*");
            stats.put("cachedQueries", keys != null ? keys.size() : 0);
        } catch (Exception e) {
            stats.put("cachedQueries", "error: " + e.getMessage());
        }
        return stats;
    }

    // ===== 内部方法 =====

    private String buildCacheKey(String query, int topK, double threshold) {
        return CACHE_KEY_PREFIX + sha256(query) + ":" + topK + ":" + String.format("%.2f", threshold);
    }

    private String sha256(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : hash) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString().substring(0, 16);
        } catch (NoSuchAlgorithmException e) {
            return Integer.toHexString(input.hashCode());
        }
    }

    private String serializeDocuments(List<Document> docs) throws JsonProcessingException {
        List<Map<String, Object>> list = docs.stream().map(doc -> {
            Map<String, Object> map = new HashMap<>();
            map.put("id", doc.getId());
            map.put("text", doc.getText());
            Map<String, Object> cleanMeta = new HashMap<>();
            doc.getMetadata().forEach((k, v) -> {
                if (v instanceof String || v instanceof Number || v instanceof Boolean) {
                    cleanMeta.put(k, v);
                }
            });
            map.put("metadata", cleanMeta);
            return map;
        }).collect(Collectors.toList());
        return objectMapper.writeValueAsString(list);
    }

    private List<Document> deserializeDocuments(String json) throws JsonProcessingException {
        List<Map<String, Object>> list = objectMapper.readValue(json,
                new TypeReference<List<Map<String, Object>>>() {});
        return list.stream().map(map -> {
            String id = (String) map.get("id");
            String text = (String) map.get("text");
            @SuppressWarnings("unchecked")
            Map<String, Object> meta = (Map<String, Object>) map.get("metadata");
            return new Document(id, text, meta != null ? meta : Map.of());
        }).collect(Collectors.toList());
    }
}
