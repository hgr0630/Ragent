package com.example.demo.config;

import com.example.demo.tools.CalculatorTool;
import com.example.demo.tools.WeatherTool;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.List;

/**
 * 将 @Tool 注解的方法注册为 ToolCallback Bean
 * MCP Server 自动配置会扫描这些 Bean 并暴露为 MCP 工具
 */
@Configuration
public class McpToolConfig {

    @Bean
    public List<ToolCallback> demoToolCallbacks(WeatherTool weatherTool, CalculatorTool calculatorTool,
                                                 com.example.demo.tools.SearchTool searchTool) {
        List<ToolCallback> callbacks = new ArrayList<>();
        callbacks.addAll(List.of(MethodToolCallbackProvider.builder().toolObjects(weatherTool).build().getToolCallbacks()));
        callbacks.addAll(List.of(MethodToolCallbackProvider.builder().toolObjects(calculatorTool).build().getToolCallbacks()));
        callbacks.addAll(List.of(MethodToolCallbackProvider.builder().toolObjects(searchTool).build().getToolCallbacks()));
        return callbacks;
    }
}
