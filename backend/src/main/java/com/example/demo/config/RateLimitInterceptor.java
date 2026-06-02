package com.example.demo.config;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.time.Instant;

/**
 * 基于 Redis 滑动窗口的限流拦截器
 */
public class RateLimitInterceptor implements HandlerInterceptor {

    private static final Logger log = LoggerFactory.getLogger(RateLimitInterceptor.class);
    private static final String RATE_LIMIT_KEY_PREFIX = "rate_limit:";

    private final StringRedisTemplate redisTemplate;

    public RateLimitInterceptor(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response,
                             Object handler) throws Exception {
        if (!(handler instanceof HandlerMethod handlerMethod)) {
            return true;
        }

        RateLimit annotation = handlerMethod.getMethodAnnotation(RateLimit.class);
        if (annotation == null) {
            // 方法上没有 @RateLimit，检查类级别
            annotation = handlerMethod.getBeanType().getAnnotation(RateLimit.class);
        }
        if (annotation == null) {
            return true;
        }

        String clientIp = getClientIp(request);
        String endpoint = request.getMethod() + ":" + request.getRequestURI();
        int maxRequests = annotation.maxRequests();
        int windowSeconds = annotation.windowSeconds();

        if (isRateLimited(clientIp, endpoint, maxRequests, windowSeconds)) {
            log.warn("限流触发: ip={}, endpoint={}, limit={}/{}s", clientIp, endpoint, maxRequests, windowSeconds);
            response.setStatus(429);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write(String.format(
                    "{\"error\":\"请求过于频繁，请 %d 秒后重试\",\"status\":429}", windowSeconds));
            return false;
        }

        return true;
    }

    /**
     * 滑动窗口检查：用 Redis Sorted Set 实现
     * Key: rate_limit:{ip}:{endpoint}
     * Score: 毫秒时间戳
     */
    private boolean isRateLimited(String clientIp, String endpoint, int maxRequests, int windowSeconds) {
        try {
            String key = RATE_LIMIT_KEY_PREFIX + clientIp + ":" + endpoint;
            long now = Instant.now().toEpochMilli();
            long windowStart = now - windowSeconds * 1000L;

            // 清理窗口外的旧记录
            redisTemplate.opsForZSet().removeRangeByScore(key, 0, windowStart);

            // 统计窗口内请求数
            Long count = redisTemplate.opsForZSet().count(key, windowStart, now);
            if (count != null && count >= maxRequests) {
                return true;
            }

            // 记录本次请求
            redisTemplate.opsForZSet().add(key, String.valueOf(now), now);
            // 设置过期时间，避免 key 泄漏
            redisTemplate.expire(key, java.time.Duration.ofSeconds(windowSeconds * 2));

            return false;
        } catch (Exception e) {
            // Redis 不可用时降级放行
            log.error("限流检查失败，降级放行", e);
            return false;
        }
    }

    private String getClientIp(HttpServletRequest request) {
        String ip = request.getHeader("X-Forwarded-For");
        if (ip != null && !ip.isBlank()) {
            return ip.split(",")[0].trim();
        }
        ip = request.getHeader("X-Real-IP");
        if (ip != null && !ip.isBlank()) {
            return ip;
        }
        return request.getRemoteAddr();
    }
}
