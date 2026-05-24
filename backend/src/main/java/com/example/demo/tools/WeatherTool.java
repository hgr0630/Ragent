package com.example.demo.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

@Component
public class WeatherTool {

    private static final Logger log = LoggerFactory.getLogger(WeatherTool.class);

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    @Tool(description = "查询指定城市的实时天气信息，包括天气状况和温度")
    public String weatherFunction(
            @ToolParam(description = "城市名称，如北京、上海、Tokyo、London") String city) {
        try {
            String encoded = URLEncoder.encode(city, StandardCharsets.UTF_8);
            String url = "https://wttr.in/" + encoded + "?format=j1&lang=zh";
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("User-Agent", "curl/7.68.0")
                    .GET()
                    .timeout(Duration.ofSeconds(15))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

            JsonNode root = objectMapper.readTree(response.body());
            JsonNode current = root.path("current_condition").get(0);

            String desc = current.path("lang_zh").get(0).path("value").asText();
            String temp = current.path("temp_C").asText();
            String humidity = current.path("humidity").asText();
            String windSpeed = current.path("windspeedKmph").asText();
            String feelsLike = current.path("FeelsLikeC").asText();

            return city + "当前天气：" + desc +
                    "，温度：" + temp + "°C" +
                    "，体感温度：" + feelsLike + "°C" +
                    "，湿度：" + humidity + "%" +
                    "，风速：" + windSpeed + "km/h";
        } catch (Exception e) {
            log.error("查询天气失败: city={}", city, e);
            return "查询" + city + "天气失败：" + e.getMessage();
        }
    }
}
