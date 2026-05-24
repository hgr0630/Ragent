package com.example.demo.tools;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

@Component
public class CalculatorTool {

    @Tool(description = "数学计算器，支持加减乘除运算，输入两个数字和运算符返回计算结果")
    public String calculatorFunction(
            @ToolParam(description = "第一个数字") double a,
            @ToolParam(description = "运算符，支持 + - * /") String operation,
            @ToolParam(description = "第二个数字") double b) {
        double result;
        try {
            result = switch (operation) {
                case "+" -> a + b;
                case "-" -> a - b;
                case "*" -> a * b;
                case "/" -> b != 0 ? a / b : Double.NaN;
                default -> Double.NaN;
            };
        } catch (Exception e) {
            result = Double.NaN;
        }
        return a + " " + operation + " " + b + " = " + result;
    }
}
