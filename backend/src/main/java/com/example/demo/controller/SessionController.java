package com.example.demo.controller;

import com.example.demo.service.ChatMemoryService;
import com.example.demo.service.VectorMemoryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.Message;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.*;

/**
 * 会话管理接口
 * 提供会话列表、历史查看和删除功能
 */
@RestController
@RequestMapping("/api/sessions")
public class SessionController {

    private static final Logger log = LoggerFactory.getLogger(SessionController.class);

    private static final String SESSION_KEY_PREFIX = "chat:memory:";

    private final StringRedisTemplate redisTemplate;
    private final ChatMemoryService memoryService;
    private final VectorMemoryService vectorMemoryService;

    public SessionController(StringRedisTemplate redisTemplate,
                             ChatMemoryService memoryService,
                             VectorMemoryService vectorMemoryService) {
        this.redisTemplate = redisTemplate;
        this.memoryService = memoryService;
        this.vectorMemoryService = vectorMemoryService;
    }

    /**
     * 列出所有活跃会话
     */
    @GetMapping
    public Map<String, Object> listSessions() {
        Map<String, Object> result = new HashMap<>();
        try {
            Set<String> keys = redisTemplate.keys(SESSION_KEY_PREFIX + "*");
            List<Map<String, Object>> sessions = new ArrayList<>();

            if (keys != null) {
                for (String key : keys) {
                    String sessionId = key.substring(SESSION_KEY_PREFIX.length());
                    Long size = redisTemplate.opsForList().size(key);
                    Long ttl = redisTemplate.getExpire(key);

                    Map<String, Object> session = new HashMap<>();
                    session.put("sessionId", sessionId);
                    session.put("messageCount", size != null ? size : 0);
                    session.put("ttlSeconds", ttl != null ? ttl : -1);
                    sessions.add(session);
                }

                // 按 TTL 排序，快要过期的排后面
                sessions.sort(Comparator.comparingLong(s -> {
                    Object t = s.get("ttlSeconds");
                    return t instanceof Long ? (Long) t : Long.MAX_VALUE;
                }));
            }

            result.put("sessions", sessions);
            result.put("total", sessions.size());
            result.put("timestamp", Instant.now().toString());
        } catch (Exception e) {
            log.error("获取会话列表失败", e);
            result.put("error", e.getMessage());
        }
        return result;
    }

    /**
     * 获取指定会话的对话历史
     */
    @GetMapping("/{sessionId}")
    public Map<String, Object> getSessionHistory(@PathVariable String sessionId) {
        Map<String, Object> result = new HashMap<>();
        try {
            List<Message> history = memoryService.getHistory(sessionId);
            List<String> summaries = memoryService.getCompressedSummaries(sessionId);

            List<Map<String, Object>> messages = new ArrayList<>();
            for (Message msg : history) {
                Map<String, Object> item = new HashMap<>();
                item.put("role", getRole(msg));
                item.put("content", msg.getText());
                messages.add(item);
            }

            result.put("sessionId", sessionId);
            result.put("messageCount", messages.size());
            result.put("compressedSummaryCount", summaries.size());
            result.put("messages", messages);
            result.put("compressedSummaries", summaries);
        } catch (Exception e) {
            log.error("获取会话历史失败: sessionId={}", sessionId, e);
            result.put("error", e.getMessage());
        }
        return result;
    }

    /**
     * 删除指定会话（Redis 历史 + 向量记忆 + 缓冲区）
     */
    @DeleteMapping("/{sessionId}")
    public Map<String, String> deleteSession(@PathVariable String sessionId) {
        memoryService.clearHistory(sessionId);
        vectorMemoryService.flushBuffer(sessionId);
        vectorMemoryService.clearVectorMemory(sessionId);
        log.info("会话已删除: sessionId={}", sessionId);
        return Map.of("message", "会话已删除", "sessionId", sessionId);
    }

    private String getRole(Message msg) {
        return switch (msg.getMessageType()) {
            case USER -> "user";
            case ASSISTANT -> "assistant";
            case SYSTEM -> "system";
            default -> "unknown";
        };
    }
}
