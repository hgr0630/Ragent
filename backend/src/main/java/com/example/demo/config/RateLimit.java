package com.example.demo.config;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 限流注解
 * 标记在 Controller 方法上，通过 Redis 滑动窗口实现请求频率限制
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface RateLimit {
    /** 时间窗口内的最大请求数 */
    int maxRequests() default 10;
    /** 时间窗口（秒） */
    int windowSeconds() default 60;
}
