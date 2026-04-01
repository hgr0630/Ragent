package com.example.demo.controller;

import com.example.demo.config.RateLimit;
import com.example.demo.tools.CalculatorTool;
import com.example.demo.tools.SearchTool;
import com.example.demo.tools.WeatherTool;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientSseClientTransport;
import io.modelcontextprotocol.spec.McpSchema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

import java.util.Map;

@RestController
public class ChatController {

    private static final Logger log = LoggerFactory.getLogger(ChatController.class);

    private final ChatClient.Builder chatClientBuilder;
    private final WeatherTool weatherTool;
    private final CalculatorTool calculatorTool;
    private final SearchTool searchTool;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private volatile ChatClient chatClient;
    private volatile boolean mcpInitialized = false;

    public ChatController(ChatClient.Builder builder, WeatherTool weatherTool, CalculatorTool calculatorTool,
                           SearchTool searchTool) {
        this.chatClientBuilder = builder;
        this.weatherTool = weatherTool;
        this.calculatorTool = calculatorTool;
        this.searchTool = searchTool;
        this.chatClient = builder.build();
    }

    /**
     * 懒加载初始化 MCP Client，连接本地 MCP Server
     * 第一次请求时触发，避免启动顺序问题（Server 需先启动）
     */
    private synchronized void ensureMcpInitialized() {
        if (mcpInitialized) return;
        try {
            // 1. 创建 MCP Client，通过 SSE 连接本地 MCP Server
            HttpClientSseClientTransport transport = HttpClientSseClientTransport.builder("http://localhost:8088/sse").build();
            McpSyncClient mcpClient = McpClient.sync(transport).build();

            // 2. 初始化连接（MCP 握手）
            var initResult = mcpClient.initialize();

            // 3. 从 MCP Server 发现工具
            var tools = mcpClient.listTools();

            // 4. 将 MCP 工具包装为 Spring AI ToolCallback
            ToolCallback[] toolCallbacks = tools.tools().stream()
                    .map(tool -> new McpRemoteToolCallback(mcpClient, tool))
                    .toArray(ToolCallback[]::new);

            // 5. 重建 ChatClient，通过 MCP 协议调用工具
            this.chatClient = chatClientBuilder.defaultToolCallbacks(toolCallbacks).build();
            this.mcpInitialized = true;
            log.info("MCP Client 已连接, Server: {}, 发现工具: {}", initResult.serverInfo().name(),
                    tools.tools().stream().map(McpSchema.Tool::name).toList());
        } catch (Exception e) {
            log.warn("MCP Client 初始化失败，回退到直接调用模式", e);
            this.chatClient = chatClientBuilder.build();
        }
    }


    @RateLimit(maxRequests = 15, windowSeconds = 60)
    @PostMapping(value = "/chat", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<String> chat(@RequestBody Map<String, String> request) {
        ensureMcpInitialized();
        String question = request.getOrDefault("question", "你好，请简单介绍一下你自己");
        if (mcpInitialized) {
            return chatClient.prompt().user(question).stream().content();
        }
        return chatClient.prompt().user(question).tools(weatherTool, calculatorTool, searchTool).stream().content();
    }

    /**
     * MCP 远程工具回调适配器
     * 调用链路：ChatClient → McpRemoteToolCallback → MCP Client → SSE → MCP Server → @Tool 方法
     */
    private class McpRemoteToolCallback implements ToolCallback {
        private final McpSyncClient mcpClient;
        private final McpSchema.Tool tool;

        McpRemoteToolCallback(McpSyncClient mcpClient, McpSchema.Tool tool) {
            this.mcpClient = mcpClient;
            this.tool = tool;
        }

        @Override
        public ToolDefinition getToolDefinition() {
            String schema = "{}";
            try {
                if (tool.inputSchema() != null) {
                    schema = objectMapper.writeValueAsString(tool.inputSchema());
                }
            } catch (Exception ignored) {}
            return ToolDefinition.builder()
                    .name(tool.name())
                    .description(tool.description())
                    .inputSchema(schema)
                    .build();
        }

        @Override
        public String call(String functionInput) {
            try {
                @SuppressWarnings("unchecked")
                Map<String, Object> args = objectMapper.readValue(functionInput, Map.class);
                var result = mcpClient.callTool(new McpSchema.CallToolRequest(tool.name(), args));
                return result.content().stream()
                        .filter(c -> c instanceof McpSchema.TextContent)
                        .map(c -> ((McpSchema.TextContent) c).text())
                        .reduce("", (a, b) -> a + b);
            } catch (Exception e) {
                return "MCP工具调用失败: " + e.getMessage();
            }
        }
    }
}
