package com.example.demo.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.time.Instant;
import java.util.Map;

/**
 * 全局异常处理器
 * 统一拦截各类异常，返回结构化的错误 JSON 响应
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    /**
     * LLM API 调用超时
     */
    @ExceptionHandler({SocketTimeoutException.class, ResourceAccessException.class})
    public ResponseEntity<Map<String, Object>> handleTimeout(Exception e) {
        log.warn("外部 API 调用超时: {}", e.getMessage());
        return error(HttpStatus.GATEWAY_TIMEOUT, "外部服务调用超时，请稍后重试");
    }

    /**
     * LLM API 返回错误
     */
    @ExceptionHandler(WebClientResponseException.class)
    public ResponseEntity<Map<String, Object>> handleWebClientError(WebClientResponseException e) {
        log.error("LLM API 返回错误: status={}, body={}", e.getStatusCode(), e.getResponseBodyAsString());
        String msg = switch (e.getStatusCode().value()) {
            case 401, 403 -> "API Key 无效或权限不足";
            case 429 -> "请求过于频繁，请稍后重试";
            case 500, 502, 503 -> "AI 服务暂时不可用，请稍后重试";
            default -> "AI 服务异常 (HTTP " + e.getStatusCode().value() + ")";
        };
        return error(HttpStatus.BAD_GATEWAY, msg);
    }

    /**
     * LLM API 连接失败
     */
    @ExceptionHandler({WebClientRequestException.class, ConnectException.class})
    public ResponseEntity<Map<String, Object>> handleConnectionError(Exception e) {
        log.error("无法连接到外部服务: {}", e.getMessage());
        return error(HttpStatus.BAD_GATEWAY, "无法连接到 AI 服务，请检查网络");
    }

    /**
     * REST API 调用异常 (Reranker 等)
     */
    @ExceptionHandler(RestClientException.class)
    public ResponseEntity<Map<String, Object>> handleRestClientError(RestClientException e) {
        log.error("REST 调用失败: {}", e.getMessage());
        return error(HttpStatus.BAD_GATEWAY, "外部服务调用失败: " + e.getMessage());
    }

    /**
     * 文件上传超限
     */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Map<String, Object>> handleFileTooLarge(MaxUploadSizeExceededException e) {
        log.warn("文件上传超限: {}", e.getMessage());
        return error(HttpStatus.PAYLOAD_TOO_LARGE, "文件大小超过限制，请上传小于 10MB 的文件");
    }

    /**
     * 缺少必要请求头
     */
    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<Map<String, Object>> handleMissingHeader(MissingRequestHeaderException e) {
        return error(HttpStatus.BAD_REQUEST, "缺少必要的请求头: " + e.getHeaderName());
    }

    /**
     * 参数校验异常
     */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> handleBadArgument(IllegalArgumentException e) {
        log.warn("参数校验失败: {}", e.getMessage());
        return error(HttpStatus.BAD_REQUEST, "参数错误: " + e.getMessage());
    }

    /**
     * 服务熔断/限流
     */
    @ExceptionHandler(io.github.resilience4j.circuitbreaker.CallNotPermittedException.class)
    public ResponseEntity<Map<String, Object>> handleCircuitBreakerOpen(Exception e) {
        log.warn("熔断器已打开: {}", e.getMessage());
        return error(HttpStatus.SERVICE_UNAVAILABLE, "服务熔断中，请等待 30 秒后重试");
    }

    /**
     * 未分类的其他异常
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> handleUnknown(Exception e) {
        log.error("未预期的异常", e);
        return error(HttpStatus.INTERNAL_SERVER_ERROR, "服务器内部错误");
    }

    // ===== helper =====

    private ResponseEntity<Map<String, Object>> error(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Map.of(
                "error", message,
                "status", status.value(),
                "timestamp", Instant.now().toString()
        ));
    }
}
