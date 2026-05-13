package com.example.demo.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.TimeUnit;

/**
 * 基于向量存储的对话记忆服务（Kafka 版）
 *
 * 核心流程：
 * 1. Redis 缓冲：每轮对话先存 Redis 缓冲区，不立即调 Embedding
 * 2. 合并摘要：缓冲区攒够 N 轮后，发 Kafka 消息
 * 3. Kafka Consumer：消费消息 → LLM 生成摘要 → 向量化写入 Milvus
 * 4. 定时清理：每天凌晨清理过期的向量数据
 */
@Service
public class VectorMemoryService {

    private static final Logger log = LoggerFactory.getLogger(VectorMemoryService.class);

    private final VectorStore chatMemoryVectorStore;
    private final ChatClient.Builder chatClientBuilder;
    private final StringRedisTemplate redisTemplate;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper;

    @Value("${chat.memory.vector.top-k:5}")
    private int topK;

    @Value("${chat.memory.vector.similarity-threshold:0.3}")
    private double similarityThreshold;

    @Value("${chat.memory.vector.buffer-size:5}")
    private int bufferSize;

    @Value("${chat.memory.vector.ttl-days:30}")
    private int ttlDays;

    private static final String BUFFER_KEY_PREFIX = "chat:buffer:";
    private static final String BUFFER_COUNT_PREFIX = "chat:buffer:count:";
    private static final String FLUSH_MARK_PREFIX = "chat:flush:mark:";
    private static final String TOPIC = "chat-memory-flush";

    /**
     * Lua 脚本：原子性地追加缓冲区 + 递增计数器 + 设置过期时间
     * 返回当前计数器值
     */
    private static final String APPEND_BUFFER_SCRIPT = """
            local bufferKey = KEYS[1]
            local countKey = KEYS[2]
            local value = ARGV[1]
            local ttl = tonumber(ARGV[2])
            redis.call('RPUSH', bufferKey, value)
            redis.call('EXPIRE', bufferKey, ttl)
            local count = redis.call('INCR', countKey)
            redis.call('EXPIRE', countKey, ttl)
            return count
            """;

    private final DefaultRedisScript<Long> appendBufferScript;

    public VectorMemoryService(@Qualifier("chatMemoryVectorStore") VectorStore chatMemoryVectorStore,
                               ChatClient.Builder chatClientBuilder,
                               StringRedisTemplate redisTemplate,
                               KafkaTemplate<String, String> kafkaTemplate,
                               ObjectMapper objectMapper) {
        this.chatMemoryVectorStore = chatMemoryVectorStore;
        this.chatClientBuilder = chatClientBuilder;
        this.redisTemplate = redisTemplate;
        this.kafkaTemplate = kafkaTemplate;
        this.objectMapper = objectMapper;

        this.appendBufferScript = new DefaultRedisScript<>();
        this.appendBufferScript.setScriptText(APPEND_BUFFER_SCRIPT);
        this.appendBufferScript.setResultType(Long.class);
    }

    /**
     * 将一轮对话追加到 Redis 缓冲区（原子操作）
     * 缓冲区满 N 轮时，发送 Kafka 消息触发摘要提取 + 向量化写入
     */
    public void appendToBuffer(String sessionId, String userMessage, String assistantMessage) {
        try {
            String bufferKey = BUFFER_KEY_PREFIX + sessionId;
            String countKey = BUFFER_COUNT_PREFIX + sessionId;

            Map<String, String> round = Map.of(
                    "user", userMessage,
                    "assistant", assistantMessage
            );

            // Lua 脚本保证原子性：RPUSH + INCR + EXPIRE 一次完成
            long ttlSeconds = 2 * 60 * 60; // 2小时
            Long count = redisTemplate.execute(
                    appendBufferScript,
                    List.of(bufferKey, countKey),
                    objectMapper.writeValueAsString(round),
                    String.valueOf(ttlSeconds)
            );

            // 达到阈值，发 Kafka 消息
            if (count != null && count >= bufferSize) {
                sendFlushMessage(sessionId);
            }
        } catch (Exception e) {
            log.error("对话缓冲写入失败: sessionId={}", sessionId, e);
        }
    }

    /**
     * 发送刷盘消息到 Kafka
     */
    private void sendFlushMessage(String sessionId) {
        try {
            kafkaTemplate.send(TOPIC, sessionId, sessionId);
        } catch (Exception e) {
            log.error("Kafka 消息发送失败，降级同步刷盘: sessionId={}", sessionId, e);
            // 降级：直接同步刷盘
            doFlushBuffer(sessionId);
        }
    }

    /**
     * 强制刷盘：会话删除/清除时调用
     */
    public void flushBuffer(String sessionId) {
        sendFlushMessage(sessionId);
    }

    /**
     * Kafka Consumer：消费刷盘消息，执行摘要提取 + 向量化写入
     * 幂等性保证：通过 Redis 标记位防止重复处理
     */
    @KafkaListener(topics = TOPIC, groupId = "${spring.kafka.consumer.group-id}")
    public void onFlushMessage(String sessionId) {
        // 幂等性检查：如果该 sessionId 已经在处理中，跳过
        String markKey = FLUSH_MARK_PREFIX + sessionId;
        Boolean acquired = redisTemplate.opsForValue().setIfAbsent(markKey, "1", 30, TimeUnit.SECONDS);
        if (acquired == null || !acquired) {
            log.warn("刷盘消息重复消费，跳过: sessionId={}", sessionId);
            return;
        }
        try {
            doFlushBuffer(sessionId);
        } finally {
            // 处理完成后删除标记位
            redisTemplate.delete(markKey);
        }
    }

    /**
     * 实际的刷盘逻辑：从 Redis 缓冲区取出对话 → LLM 摘要 → 向量化写入 Milvus
     * 安全模式：先取出数据，处理成功后再删除缓冲区，避免数据丢失
     */
    private void doFlushBuffer(String sessionId) {
        String bufferKey = BUFFER_KEY_PREFIX + sessionId;
        String countKey = BUFFER_COUNT_PREFIX + sessionId;

        try {
            // 取出缓冲区所有对话
            List<String> rawList = redisTemplate.opsForList().range(bufferKey, 0, -1);
            if (rawList == null || rawList.isEmpty()) return;

            // 解析对话轮次
            List<Map<String, String>> rounds = new ArrayList<>();
            for (String raw : rawList) {
                @SuppressWarnings("unchecked")
                Map<String, String> round = objectMapper.readValue(raw, Map.class);
                rounds.add(round);
            }

            // 拼接对话原文
            StringBuilder conversationText = new StringBuilder();
            for (Map<String, String> round : rounds) {
                conversationText.append("用户: ").append(round.get("user")).append("\n");
                conversationText.append("助手: ").append(round.get("assistant")).append("\n\n");
            }

            // LLM 生成摘要
            String summary = generateSummary(conversationText.toString());

            // 向量化写入 Milvus
            long expireAt = System.currentTimeMillis() + (long) ttlDays * 24 * 60 * 60 * 1000;
            Document doc = new Document(
                    UUID.randomUUID().toString(),
                    summary,
                    Map.of(
                            "sessionId", sessionId,
                            "type", "conversation_summary",
                            "roundCount", String.valueOf(rounds.size()),
                            "expireAt", String.valueOf(expireAt),
                            "timestamp", String.valueOf(System.currentTimeMillis())
                    )
            );
            chatMemoryVectorStore.add(List.of(doc));

            // 写入成功后才删除缓冲区和计数器（安全模式）
            redisTemplate.delete(bufferKey);
            redisTemplate.delete(countKey);

            log.info("缓冲区刷盘成功: sessionId={}, rounds={}", sessionId, rounds.size());

        } catch (Exception e) {
            log.error("缓冲区刷盘失败: sessionId={}", sessionId, e);
            // 不删除缓冲区，下次会重试
        }
    }

    /**
     * LLM 生成对话摘要
     */
    private String generateSummary(String conversationText) {
        try {
            String prompt = """
                    请将以下对话记录压缩为一段简洁的摘要，保留关键信息、用户偏好和重要结论。
                    要求：
                    1. 保留用户提到的具体事实和偏好（如喜欢吃什么、职业等）
                    2. 保留重要的结论和决策
                    3. 去除寒暄和重复内容
                    4. 用第三人称描述
                    5. 摘要不超过 200 字

                    对话记录：
                    %s
                    """.formatted(conversationText);

            ChatClient chatClient = chatClientBuilder.build();
            return chatClient.prompt()
                    .user(prompt)
                    .call()
                    .content();
        } catch (Exception e) {
            log.warn("摘要生成失败，降级使用原文", e);
            return conversationText.length() > 500
                    ? conversationText.substring(0, 500) + "..."
                    : conversationText;
        }
    }

    /**
     * 检索与当前问题相关的历史对话摘要（按 sessionId 过滤）
     */
    public String recallRelevantHistory(String sessionId, String question) {
        try {
            FilterExpressionBuilder builder = new FilterExpressionBuilder();
            var filter = builder.eq("sessionId", sessionId).build();

            List<Document> results = chatMemoryVectorStore.similaritySearch(
                    SearchRequest.builder()
                            .query(question)
                            .topK(topK)
                            .similarityThreshold(similarityThreshold)
                            .filterExpression(filter)
                            .build()
            );

            if (results.isEmpty()) return "";

            StringBuilder sb = new StringBuilder();
            sb.append("以下是与当前问题相关的历史对话摘要：\n\n");
            for (Document doc : results) {
                sb.append("---\n");
                sb.append(doc.getText()).append("\n");
            }
            sb.append("---\n");
            return sb.toString();
        } catch (Exception e) {
            log.error("对话向量检索失败: sessionId={}", sessionId, e);
            return "";
        }
    }

    /**
     * 清除指定会话的向量记忆 + 缓冲区
     */
    public void clearVectorMemory(String sessionId) {
        // 清除缓冲区
        redisTemplate.delete(BUFFER_KEY_PREFIX + sessionId);
        redisTemplate.delete(BUFFER_COUNT_PREFIX + sessionId);

        // 清除向量数据
        try {
            FilterExpressionBuilder builder = new FilterExpressionBuilder();
            var filter = builder.eq("sessionId", sessionId).build();

            List<Document> results = chatMemoryVectorStore.similaritySearch(
                    SearchRequest.builder()
                            .query("所有对话摘要")
                            .topK(1000)
                            .similarityThreshold(0.0)
                            .filterExpression(filter)
                            .build()
            );

            if (!results.isEmpty()) {
                List<String> ids = results.stream().map(Document::getId).toList();
                chatMemoryVectorStore.delete(ids);
            }
            log.info("清除向量记忆: sessionId={}, deleted={}", sessionId, results.size());
        } catch (Exception e) {
            log.error("清除向量记忆失败: sessionId={}", sessionId, e);
        }
    }

    /**
     * 定时清理过期的向量记忆数据
     * 每天凌晨 3 点执行
     */
    @Scheduled(cron = "${chat.memory.vector.cleanup-cron:0 0 3 * * ?}")
    public void cleanupExpiredVectors() {
        try {
            long now = System.currentTimeMillis();
            FilterExpressionBuilder builder = new FilterExpressionBuilder();
            var filter = builder.eq("type", "conversation_summary").build();

            List<Document> allDocs = chatMemoryVectorStore.similaritySearch(
                    SearchRequest.builder()
                            .query("所有对话摘要")
                            .topK(10000)
                            .similarityThreshold(0.0)
                            .filterExpression(filter)
                            .build()
            );

            List<String> expiredIds = new ArrayList<>();
            for (Document doc : allDocs) {
                String expireAtStr = (String) doc.getMetadata().get("expireAt");
                if (expireAtStr != null) {
                    long expireAt = Long.parseLong(expireAtStr);
                    if (expireAt < now) {
                        expiredIds.add(doc.getId());
                    }
                }
            }

            if (!expiredIds.isEmpty()) {
                chatMemoryVectorStore.delete(expiredIds);
                log.info("[向量记忆清理] 已清理 {} 条过期数据", expiredIds.size());
            }
        } catch (Exception e) {
            log.error("定时清理过期向量失败", e);
        }
    }
}
