package com.example.demo.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;

/**
 * 接管全局 RestClient.Builder，拦截所有 Spring AI 发出的 HTTP 请求
 */
@Configuration
public class HttpLoggingConfig {

    private static final Logger log = LoggerFactory.getLogger(HttpLoggingConfig.class);

    @Bean
    @Primary
    public RestClient.Builder restClientBuilder() {
        return RestClient.builder()
                .requestInterceptor((request, body, execution) -> {
                    String url = request.getURI().toString();
                    boolean isDeepSeek = url.contains("api.deepseek.com");

                    if (isDeepSeek) {
                        log.info("=== DEEPSEEK HTTP {} {} ===", request.getMethod(), url);
                        if (body != null && body.length > 0) {
                            String bodyStr = new String(body, StandardCharsets.UTF_8);
                            boolean hasTools = bodyStr.contains("\"tools\"");
                            log.info("hasTools={}", hasTools);
                            if (hasTools) {
                                // 找到 tools 段的位置并打印周围内容
                                int idx = bodyStr.indexOf("\"tools\"");
                                int start = Math.max(0, idx - 50);
                                int end = Math.min(bodyStr.length(), idx + 500);
                                log.info("Tools 上下文: ...{}...", bodyStr.substring(start, end));
                            } else {
                                log.info("Body 前300字符: {}", bodyStr.substring(0, Math.min(300, bodyStr.length())));
                            }
                        }
                    }
                    return execution.execute(request, body);
                });
    }
}
