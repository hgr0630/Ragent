package com.example.demo.controller;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientSseClientTransport;
import io.modelcontextprotocol.spec.McpSchema;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * MCP 流程演示接口
 * 展示完整 MCP 链路：Client → SSE → Server → @Tool 方法
 */
@RestController
@RequestMapping("/mcp")
public class McpDemoController {

    @GetMapping("/discover")
    public Map<String, Object> discover() {
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            // 1. 创建 MCP Client，通过 SSE 连接本地 MCP Server
            HttpClientSseClientTransport transport = HttpClientSseClientTransport.builder("http://localhost:8088/sse").build();
            McpSyncClient client = McpClient.sync(transport).build();

            // 2. 初始化连接（MCP 握手）
            var initResult = client.initialize();
            result.put("1_连接MCP_Server", Map.of(
                    "serverName", initResult.serverInfo().name(),
                    "serverVersion", initResult.serverInfo().version(),
                    "protocolVersion", initResult.protocolVersion()
            ));

            // 3. 发现工具列表
            var toolsResult = client.listTools();
            result.put("2_发现工具", toolsResult.tools().stream()
                    .map(t -> Map.of("name", t.name(), "description", t.description()))
                    .toList());

            // 4. 通过 MCP 协议调用天气工具
            var weatherResult = client.callTool(new McpSchema.CallToolRequest(
                    "weatherFunction", Map.of("city", "北京")));
            result.put("3_调用天气工具", Map.of(
                    "tool", "weatherFunction",
                    "args", Map.of("city", "北京"),
                    "result", weatherResult.content().stream()
                            .filter(c -> c instanceof McpSchema.TextContent)
                            .map(c -> ((McpSchema.TextContent) c).text())
                            .reduce("", (a, b) -> a + b)
            ));

            // 5. 通过 MCP 协议调用计算器工具
            var calcResult = client.callTool(new McpSchema.CallToolRequest(
                    "calculatorFunction", Map.of("a", 123, "operation", "*", "b", 456)));
            result.put("4_调用计算器工具", Map.of(
                    "tool", "calculatorFunction",
                    "args", Map.of("a", 123, "operation", "*", "b", 456),
                    "result", calcResult.content().stream()
                            .filter(c -> c instanceof McpSchema.TextContent)
                            .map(c -> ((McpSchema.TextContent) c).text())
                            .reduce("", (a, b) -> a + b)
            ));
            //
            client.close();
            result.put("status", "MCP 完整流程：Client → SSE → Server → @Tool → 返回结果");
        } catch (Exception e) {
            result.put("error", e.getMessage());
        }
        return result;
    }
}
