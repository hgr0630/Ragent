package com.example.demo.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

/**
 * 联网搜索工具 - 基于 Tavily Search API
 * Tavily 是专为 AI Agent 设计的搜索 API，返回结构化结果
 * 免费额度：1000 次/月，注册地址：https://tavily.com
 */
@Component
public class SearchTool {

    private static final Logger log = LoggerFactory.getLogger(SearchTool.class);

    @Value("${tavily.api-key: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}")
    private String apiKey;

    @Value("${tavily.base-url:https://api.tavily.com}")
    private String baseUrl;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    @Tool(description = "搜索互联网获取最新信息。当用户问题涉及实时数据、新闻、最新动态、近期事件，或知识库中没有相关信息时使用此工具。")
    @Retry(name = "searchApi", fallbackMethod = "searchFallback")
    @CircuitBreaker(name = "searchApi", fallbackMethod = "searchFallback")
    public String search(@ToolParam(description = "搜索关键词或完整问题") String query) {
        try {
            Map<String, Object> requestBody = Map.of(
                    "api_key", apiKey,
                    "query", query,
                    "search_depth", "basic",
                    "include_answer", true,
                    "max_results", 5
            );

            String json = objectMapper.writeValueAsString(requestBody);

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/search"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json))
                    .timeout(Duration.ofSeconds(15))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

            if (response.statusCode() != 200) {
                return "搜索失败，HTTP状态码: " + response.statusCode();
            }

            String result = parseSearchResult(response.body());
            log.info("Tavily搜索结果 | query={} | body长度={} | 结果长度={} | 前200字符: {}",
                    query, response.body().length(), result.length(),
                    result.length() > 200 ? result.substring(0, 200) : result);
            return result;
        } catch (Exception e) {
            log.error("搜索失败: query={}", query, e);
            throw new RuntimeException("搜索失败: " + e.getMessage(), e);
        }
    }

    /**
     * 搜索降级方法
     */
    private String searchFallback(String query, Throwable t) {
        log.warn("搜索降级触发: query={}, error={}", query, t.getMessage());
        return "搜索服务暂时不可用，请稍后重试。";
    }

    private String parseSearchResult(String body) throws Exception {
        JsonNode root = objectMapper.readTree(body);
        StringBuilder result = new StringBuilder();

        // Tavily 直接生成的摘要回答
        JsonNode answer = root.get("answer");
        if (answer != null && !answer.asText().isEmpty()) {
            result.append("## 摘要\n").append(answer.asText()).append("\n\n");
        }

        // 搜索结果列表
        JsonNode results = root.get("results");
        if (results != null && results.isArray()) {
            result.append("## 相关来源\n");
            for (int i = 0; i < results.size(); i++) {
                JsonNode item = results.get(i);
                String title = item.has("title") ? item.get("title").asText() : "";
                String content = item.has("content") ? item.get("content").asText() : "";
                String url = item.has("url") ? item.get("url").asText() : "";
                result.append(i + 1).append(". **").append(title).append("**\n");
                result.append("   ").append(content).append("\n");
                result.append("   来源: ").append(url).append("\n\n");
            }
        }

        return result.length() > 0 ? result.toString() : "未找到相关结果";
    }
}
