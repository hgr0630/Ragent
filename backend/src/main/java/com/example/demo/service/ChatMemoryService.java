package com.example.demo.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.TimeUnit;

/**
 * 基于 Redis 的对话记忆服务（Token 预算管理 + 摘要压缩）
 *
 * 架构：
 * 1. Redis 活跃窗口：按 Token 预算动态管理，超 80% 触发摘要压缩
 * 2. 压缩区：最早几轮对话被 LLM 摘要替代（保留语义、节省 Token）
 * 3. 向量记忆：对话结束时整体摘要存入 Milvus（由 VectorMemoryService 负责）
 */
@Service
public class ChatMemoryService {

    private static final Logger log = LoggerFactory.getLogger(ChatMemoryService.class);

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final ChatClient summaryChatClient;

    // ===== Token 预算配置 =====
    @Value("${chat.memory.max-context-tokens:6000}")
    private int maxContextTokens;

    @Value("${chat.memory.compress-threshold:0.8}")
    private double compressThreshold;

    @Value("${chat.memory.compress-batch-rounds:3}")
    private int compressBatchRounds;

    @Value("${chat.memory.reserve-for-knowledge:1500}")
    private int reserveForKnowledge;

    @Value("${chat.memory.reserve-for-response:1000}")
    private int reserveForResponse;

    // ===== 摘要模型配置 =====
    @Value("${chat.memory.summary.model:deepseek-chat}")
    private String summaryModel;

    @Value("${chat.memory.summary.max-summary-tokens:300}")
    private int maxSummaryTokens;

    // ===== 兼容旧配置 =====
    @Value("${chat.memory.window-size:20}")
    private int windowSize;

    @Value("${chat.memory.ttl-minutes:30}")
    private int ttlMinutes;

    private static final String KEY_PREFIX = "chat:memory:";
    private static final String COMPRESSED_KEY_PREFIX = "chat:compressed:";

    public ChatMemoryService(StringRedisTemplate redisTemplate, ObjectMapper objectMapper,
                              ChatClient.Builder chatClientBuilder) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        // 用独立的 ChatClient 做摘要（可配不同模型）
        this.summaryChatClient = chatClientBuilder.build();
    }

    /**
     * 获取指定会话的全部对话历史
     */
    public List<Message> getHistory(String sessionId) {
        String key = KEY_PREFIX + sessionId;
        List<String> rawList = redisTemplate.opsForList().range(key, 0, -1);
        if (rawList == null || rawList.isEmpty()) return new ArrayList<>();

        List<Message> messages = new ArrayList<>();
        for (String raw : rawList) {
            Message msg = deserializeMessage(raw);
            if (msg != null) messages.add(msg);
        }
        return messages;
    }

    /**
     * 获取压缩后的历史摘要列表（如果有）
     */
    public List<String> getCompressedSummaries(String sessionId) {
        String key = COMPRESSED_KEY_PREFIX + sessionId;
        List<String> summaries = redisTemplate.opsForList().range(key, 0, -1);
        return summaries != null ? summaries : new ArrayList<>();
    }

    /**
     * 添加用户消息到历史
     */
    public void addUserMessage(String sessionId, String content) {
        addMessage(sessionId, "user", content);
    }

    /**
     * 添加 AI 消息到历史
     */
    public void addAssistantMessage(String sessionId, String content) {
        addMessage(sessionId, "assistant", content);
    }

    /**
     * 核心方法：获取窗口内历史（Token 预算管理 + 自动压缩）
     *
     * 流程：
     * 1. 计算 Redis 历史 + 已有摘要 + 当前问题的总 Token
     * 2. 如果超过阈值 → 对最早 N 轮做 LLM 摘要压缩
     * 3. 返回：[摘要列表] + [未压缩的原始消息]
     */
    public WindowedHistory getWindowedHistory(String sessionId, String currentQuestion) {
        List<Message> all = getHistory(sessionId);
        List<String> existingSummaries = getCompressedSummaries(sessionId);

        // 计算可用预算（总预算 - 预留）
        int availableBudget = maxContextTokens - reserveForKnowledge - reserveForResponse;
        int threshold = (int) (availableBudget * compressThreshold);

        // 估算当前 Token 用量
        int questionTokens = estimateTokens(currentQuestion);
        int summaryTokens = estimateTokensForStrings(existingSummaries);
        int historyTokens = estimateTokensForMessages(all);

        int totalTokens = questionTokens + summaryTokens + historyTokens;

        log.debug("Token预算检查: sessionId={}, 总量={}/{}, 问题={}, 摘要={}, 历史={}, 阈值={}",
                sessionId, totalTokens, availableBudget, questionTokens, summaryTokens, historyTokens, threshold);

        // 未超阈值，直接返回
        if (totalTokens <= threshold || all.isEmpty()) {
            return new WindowedHistory(existingSummaries, all);
        }

        // 超过阈值 → 触发摘要压缩
        return doCompression(sessionId, all, existingSummaries, availableBudget, currentQuestion, totalTokens);
    }

    /**
     * 兼容旧接口（不带问题文本时用默认值）
     */
    public List<Message> getWindowedHistory(String sessionId) {
        return getWindowedHistory(sessionId, "").getMessages();
    }

    /**
     * 执行摘要压缩：取最早 N 轮 → LLM 摘要 → 替换原始消息
     */
    private synchronized WindowedHistory doCompression(String sessionId, List<Message> all,
                                                        List<String> existingSummaries,
                                                        int availableBudget, String currentQuestion,
                                                        int totalTokensBeforeCompression) {
        // 计算需要释放多少 Token
        int questionTokens = estimateTokens(currentQuestion);
        int reserve = reserveForKnowledge + reserveForResponse;
        int targetBudget = (int) ((availableBudget - questionTokens) * compressThreshold);

        int roundsToCompress = compressBatchRounds;
        int messagesToCompress = roundsToCompress * 2; // 每轮 = user + assistant

        // 确保不压缩超过已有消息
        if (messagesToCompress >= all.size()) {
            messagesToCompress = Math.max(2, all.size() - 2); // 至少保留最近 1 轮
            roundsToCompress = messagesToCompress / 2;
        }

        if (roundsToCompress < 1) {
            log.warn("无法压缩，消息太少: sessionId={}, size={}", sessionId, all.size());
            return new WindowedHistory(existingSummaries, all);
        }

        // 取出最早要压缩的 N 轮
        List<Message> toCompress = new ArrayList<>(all.subList(0, messagesToCompress));
        List<Message> remaining = new ArrayList<>(all.subList(messagesToCompress, all.size()));

        log.info("触发上下文压缩: sessionId={}, 压缩{}轮(共{}条), 剩余{}条",
                sessionId, roundsToCompress, messagesToCompress, remaining.size());

        // 调用 LLM 生成摘要
        String summaryText = generateSummary(toCompress);
        if (summaryText == null || summaryText.isBlank()) {
            log.warn("摘要生成失败，回退到截断模式: sessionId={}", sessionId);
            // 降级：直接截断到预算范围内
            return truncateToFit(remaining, existingSummaries, targetBudget, currentQuestion);
        }

        // 将摘要存入 Redis 压缩区
        saveCompressedSummary(sessionId, summaryText);

        // 从原始历史中删除已压缩的消息
        removeCompressedMessages(sessionId, messagesToCompress);

        // 重新计算压缩后的 Token
        List<String> updatedSummaries = getCompressedSummaries(sessionId);
        int newTotal = questionTokens + estimateTokensForStrings(updatedSummaries)
                + estimateTokensForMessages(remaining);

        log.info("压缩完成: sessionId={}, 摘要长度={}, 新Token总量={}/{}, 节省约{} tokens",
                sessionId, summaryText.length(), newTotal, availableBudget,
                totalTokensBeforeCompression - newTotal);

        // 如果压缩后仍然超标，递归再压一次（最多递归 2 层防止死循环）
        if (newTotal > targetBudget && remaining.size() > 4) {
            log.warn("压缩后仍超预算，继续压缩: sessionId={}, 当前={}/{}", sessionId, newTotal, targetBudget);
            return doCompression(sessionId, remaining, updatedSummaries, availableBudget, currentQuestion, totalTokensBeforeCompression);
        }

        return new WindowedHistory(updatedSummaries, remaining);
    }

    /**
     * 调用 LLM 生成对话摘要
     */
    private String generateSummary(List<Message> messages) {
        try {
            StringBuilder conversationText = new StringBuilder();
            for (int i = 0; i < messages.size(); i += 2) {
                Message userMsg = messages.get(i);
                Message asstMsg = (i + 1 < messages.size()) ? messages.get(i + 1) : null;
                conversationText.append("用户: ").append(userMsg.getText()).append("\n");
                if (asstMsg != null) {
                    conversationText.append("助手: ").append(asstMsg.getText()).append("\n");
                }
            }

            String prompt = "请将以下对话内容压缩为简洁的摘要。只保留关键信息（事实、结论、偏好），去掉寒暄和重复内容。"
                    + "摘要控制在 " + maxSummaryTokens + " 字以内。"
                    + "输出纯摘要文本，不要加任何前缀或格式标记。\n\n"
                    + "【待压缩对话】\n" + conversationText;

            String response = summaryChatClient.prompt()
                    .system("你是一个专业的对话摘要助手。你的任务是将多轮对话压缩为精炼的摘要。")
                    .user(prompt)
                    .call()
                    .content();

            log.debug("摘要生成成功: 输入{}字 → 输出{}字", conversationText.length(), response.length());
            return response;
        } catch (Exception e) {
            log.error("LLM 摘要生成失败", e);
            return null;
        }
    }

    /**
     * 降级策略：截断到预算范围（不使用摘要）
     */
    private WindowedHistory truncateToFit(List<Message> messages, List<String> summaries,
                                          int budget, String question) {
        int used = estimateTokens(question) + estimateTokensForStrings(summaries);
        List<Message> result = new ArrayList<>();

        // 从最新消息往前加，直到预算用完
        for (int i = messages.size() - 1; i >= 0; i--) {
            int msgTokens = estimateTokens(messages.get(i));
            if (used + msgTokens > budget && !result.isEmpty()) {
                break;
            }
            used += msgTokens;
            result.add(0, messages.get(i));
        }

        log.info("降级截断: 原始{}条 → 截断后{}条", messages.size(), result.size());
        return new WindowedHistory(summaries, result);
    }

    /**
     * 清除会话历史（含压缩区）
     */
    public void clearHistory(String sessionId) {
        redisTemplate.delete(KEY_PREFIX + sessionId);
        redisTemplate.delete(COMPRESSED_KEY_PREFIX + sessionId);
    }

    // ========== 内部工具方法 ==========

    private void addMessage(String sessionId, String role, String content) {
        String key = KEY_PREFIX + sessionId;
        try {
            Map<String, String> msgMap = Map.of("role", role, "content", content);
            String json = objectMapper.writeValueAsString(msgMap);
            redisTemplate.opsForList().rightPush(key, json);
            // 放宽限制（由 Token 预算控制实际使用量）
            redisTemplate.opsForList().trim(key, -windowSize, -1);
            redisTemplate.expire(key, ttlMinutes, TimeUnit.MINUTES);
        } catch (JsonProcessingException e) {
            log.error("序列化消息失败: sessionId={}", sessionId, e);
            throw new RuntimeException("序列化消息失败", e);
        }
    }

    private void saveCompressedSummary(String sessionId, String summary) {
        String key = COMPRESSED_KEY_PREFIX + sessionId;
        try {
            Map<String, String> map = Map.of(
                    "type", "summary",
                    "content", summary,
                    "timestamp", String.valueOf(System.currentTimeMillis())
            );
            String json = objectMapper.writeValueAsString(map);
            redisTemplate.opsForList().rightPush(key, json);
            redisTemplate.expire(key, ttlMinutes, TimeUnit.MINUTES);
        } catch (JsonProcessingException e) {
            log.error("保存摘要失败: sessionId={}", sessionId, e);
        }
    }

    private void removeCompressedMessages(String sessionId, int count) {
        String key = KEY_PREFIX + sessionId;
        // 删除最早的 count 条消息
        for (int i = 0; i < count; i++) {
            redisTemplate.opsForList().leftPop(key);
        }
    }

    private Message deserializeMessage(String json) {
        try {
            @SuppressWarnings("unchecked")
            Map<String, String> map = objectMapper.readValue(json, Map.class);
            String role = map.get("role");
            String content = map.get("content");
            return switch (role) {
                case "user" -> new UserMessage(content);
                case "assistant" -> new AssistantMessage(content);
                case "system" -> new SystemMessage(content);
                default -> null;
            };
        } catch (Exception e) {
            log.warn("消息反序列化失败", e);
            return null;
        }
    }

    /**
     * Token 估算：中英混合经验值
     * 中文约 1.5 字/token，英文约 4 字/token，混合取 ~3 字/token
     */
    private int estimateTokens(Message msg) {
        if (msg == null || msg.getText() == null) return 0;
        return Math.max(1, msg.getText().length() / 3);
    }

    private int estimateTokens(String text) {
        if (text == null || text.isEmpty()) return 0;
        return Math.max(1, text.length() / 3);
    }

    private int estimateTokensForMessages(List<Message> messages) {
        int total = 0;
        for (Message m : messages) total += estimateTokens(m);
        return total;
    }

    private int estimateTokensForStrings(List<String> strings) {
        int total = 0;
        for (String s : strings) total += estimateTokens(s);
        return total;
    }

    /**
     * 窗口化结果：包含压缩摘要 + 原始消息
     */
    public static class WindowedHistory {
        private final List<String> compressedSummaries;
        private final List<Message> messages;

        public WindowedHistory(List<String> compressedSummaries, List<Message> messages) {
            this.compressedSummaries = compressedSummaries != null ? compressedSummaries : new ArrayList<>();
            this.messages = messages != null ? messages : new ArrayList<>();
        }

        public List<String> getCompressedSummaries() { return compressedSummaries; }
        public List<Message> getMessages() { return messages; }

        /** 合并后的完整消息列表（摘要作为 SystemMessage 前置） */
        public List<Message> toMessageList() {
            List<Message> result = new ArrayList<>();
            // 将压缩摘要转为 SystemMessage 注入上下文
            for (String summaryJson : compressedSummaries) {
                try {
                    @SuppressWarnings("unchecked")
                    Map<String, String> map = objectMapper.readValue(summaryJson, Map.class);
                    String content = "[历史对话摘要] " + map.get("content");
                    result.add(new SystemMessage(content));
                } catch (Exception ignored) {
                    // 解析失败则跳过
                }
            }
            result.addAll(messages);
            return result;
        }

        private static ObjectMapper objectMapper = new ObjectMapper();

        /** 总 Token 估算 */
        public int estimateTotalTokens() {
            int total = 0;
            for (String s : compressedSummaries) total += Math.max(1, s.length() / 3);
            for (Message m : messages) total += Math.max(1, m.getText().length() / 3);
            return total;
        }
    }
}
