package com.example.demo.evaluation;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.document.Document;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.stream.Collectors;

/**
 * 生成评估服务（LLM-as-Judge）
 * 使用 LLM 来评估 RAG 系统生成答案的质量
 */
@Service
public class GenerationEvaluator {

    private static final Logger log = LoggerFactory.getLogger(GenerationEvaluator.class);
    
    private final ChatClient chatClient;

    @Autowired
    public GenerationEvaluator(ChatClient.Builder chatClientBuilder) {
        this.chatClient = chatClientBuilder.build();
    }

    /**
     * 评估答案相关性
     * 评估答案和问题之间的相关程度
     *
     * @param question 用户问题
     * @param answer   RAG 系统生成的答案
     * @return 相关性得分 (0-1)
     */
    public double evaluateAnswerRelevance(String question, String answer) {
        if (answer == null || answer.isBlank()) {
            return 0.0;
        }
        
        String prompt = String.format("""
            你是一个答案质量评估员。请评估以下问答的答案相关性。
            
            用户问题：%s
            
            系统生成的答案：%s
            
            请从 0 到 1 给出相关性评分（只回答一个数字，不要其他内容）：
            - 1.0：答案完全针对问题，非常相关
            - 0.7：答案和问题有一定关系，比较相关
            - 0.5：答案和问题有一定关系，但不完整或不准确
            - 0.3：答案和问题关系较弱
            - 0.0：答案和问题完全不相关
            
            只回答一个 0-1 之间的小数，保留3位小数，例如：0.850
            """, question, answer);
        
        try {
            String response = chatClient.prompt()
                    .user(prompt)
                    .call()
                    .content();
            
            double score = parseScore(response);
            log.debug("答案相关性评估: query={}, answer={}..., score={}", 
                    question, answer.substring(0, Math.min(50, answer.length())), score);
            return score;
        } catch (Exception e) {
            log.error("评估答案相关性失败", e);
            return 0.5;  // 降级返回中等分数
        }
    }

    /**
     * 评估答案忠实度（Faithfulness）
     * 检查答案中的陈述是否忠实于检索到的文档，有没有"幻觉"
     *
     * @param answer   RAG 系统生成的答案
     * @param contexts 检索到的文档上下文
     * @return 忠实度得分 (0-1)
     */
    public double evaluateFaithfulness(String answer, List<Document> contexts) {
        if (answer == null || answer.isBlank()) {
            return 0.0;
        }
        
        if (contexts == null || contexts.isEmpty()) {
            // 没有检索到文档，无法评估忠实度
            return 0.5;
        }
        
        String docsContext = contexts.stream()
                .map(d -> "- " + d.getText())
                .collect(Collectors.joining("\n"));
        
        // 截断过长的上下文
        if (docsContext.length() > 3000) {
            docsContext = docsContext.substring(0, 3000) + "...";
        }
        
        String prompt = String.format("""
            你是一个答案质量评估员。请检查答案是否忠实于给定的参考文档。
            
            参考文档（检索到的内容）：
            %s
            
            待评估答案（系统生成的）：
            %s
            
            请检查答案中的每个陈述是否能在参考文档中找到依据。
            评估标准（只回答一个数字，保留3位小数）：
            - 1.000：答案完全忠实于文档，没有任何文档中没有的信息
            - 0.850：答案大部分忠实，有极少量未证实的内容
            - 0.700：答案大部分忠实，有少量未经证实或略微夸大的内容
            - 0.500：答案部分忠实，有相当一部分内容未经证实
            - 0.300：答案存在较多未经证实的推测性内容
            - 0.000：答案严重偏离文档，包含大量未经证实或矛盾的内容
            
            只回答一个 0-1 之间的小数，保留3位小数，例如：0.850
            """, docsContext, answer);
        
        try {
            String response = chatClient.prompt()
                    .user(prompt)
                    .call()
                    .content();
            
            double score = parseScore(response);
            log.debug("答案忠实度评估: answer={}..., score={}", 
                    answer.substring(0, Math.min(50, answer.length())), score);
            return score;
        } catch (Exception e) {
            log.error("评估答案忠实度失败", e);
            return 0.5;
        }
    }

    /**
     * 评估答案正确性
     * 将生成答案与标准答案（ground truth）对比
     *
     * @param generatedAnswer 系统生成的答案
     * @param groundTruth    标准答案（人工标注）
     * @return 正确性得分 (0-1)
     */
    public double evaluateAnswerCorrectness(String generatedAnswer, String groundTruth) {
        if (generatedAnswer == null || generatedAnswer.isBlank()) {
            return groundTruth == null || groundTruth.isBlank() ? 1.0 : 0.0;
        }
        if (groundTruth == null || groundTruth.isBlank()) {
            return generatedAnswer.isBlank() ? 1.0 : 0.5;
        }
        
        String prompt = String.format("""
            你是一个问答质量评估员。请对比两个答案的语义相似度和正确性。
            
            标准答案（人工标注的正确答案）：
            %s
            
            系统生成的答案（待评估）：
            %s
            
            评估标准（只回答一个数字，保留3位小数）：
            - 1.000：答案完全正确，和标准答案含义一致
            - 0.850：答案基本正确，包含主要信息，只有细微差别
            - 0.700：答案大部分正确，包含主要信息但有遗漏
            - 0.500：答案部分正确，包含部分信息但有明显错误或遗漏
            - 0.300：答案只有少量正确信息
            - 0.000：答案完全错误，和标准答案含义不符
            
            只回答一个 0-1 之间的小数，保留3位小数，例如：0.850
            """, groundTruth, generatedAnswer);
        
        try {
            String response = chatClient.prompt()
                    .user(prompt)
                    .call()
                    .content();
            
            double score = parseScore(response);
            log.debug("答案正确性评估: gt={}..., gen={}..., score={}", 
                    groundTruth.substring(0, Math.min(50, groundTruth.length())),
                    generatedAnswer.substring(0, Math.min(50, generatedAnswer.length())), score);
            return score;
        } catch (Exception e) {
            log.error("评估答案正确性失败", e);
            return 0.5;
        }
    }

    /**
     * 评估上下文相关性（Context Precision）
     * 评估每个召回文档对于回答问题的相关性
     *
     * @param question 用户问题
     * @param contexts 召回的文档列表
     * @return 上下文相关性得分 (0-1)
     */
    public double evaluateContextPrecision(String question, List<Document> contexts) {
        if (contexts == null || contexts.isEmpty()) {
            return 0.0;
        }
        
        String docsText = contexts.stream()
                .map(d -> "[文档" + (contexts.indexOf(d) + 1) + "] " + d.getText())
                .collect(Collectors.joining("\n\n"));
        
        if (docsText.length() > 2500) {
            docsText = docsText.substring(0, 2500) + "...";
        }
        
        String prompt = String.format("""
            你是一个检索质量评估员。请评估召回的文档对于回答用户问题的相关性。
            
            用户问题：%s
            
            召回的文档：
            %s
            
            请评估每个文档对于回答这个问题的帮助程度，然后给出整体得分。
            评估标准（只回答一个数字，保留3位小数）：
            - 1.000：所有召回的文档都和问题高度相关，对回答问题很有帮助
            - 0.800：大部分文档相关，只有个别文档略微偏离
            - 0.600：部分文档相关，其他文档关系较弱
            - 0.400：只有少数文档相关，大部分文档不太相关
            - 0.200：几乎没有文档和问题相关
            - 0.000：召回的文档和问题完全无关
            
            只回答一个 0-1 之间的小数，保留3位小数，例如：0.850
            """, question, docsText);
        
        try {
            String response = chatClient.prompt()
                    .user(prompt)
                    .call()
                    .content();
            
            return parseScore(response);
        } catch (Exception e) {
            log.error("评估上下文相关性失败", e);
            return 0.5;
        }
    }

    /**
     * 解析 LLM 返回的分数
     */
    private double parseScore(String response) {
        if (response == null || response.isBlank()) {
            return 0.5;
        }
        
        // 提取数字
        String cleaned = response.replaceAll("[^0-9.]", "").trim();
        try {
            double score = Double.parseDouble(cleaned);
            // 确保分数在 0-1 范围内
            return Math.max(0.0, Math.min(1.0, score));
        } catch (NumberFormatException e) {
            // 尝试提取第一个数字
            String[] parts = response.split("[^0-9.]+");
            for (String part : parts) {
                if (!part.isEmpty()) {
                    try {
                        double score = Double.parseDouble(part);
                        return Math.max(0.0, Math.min(1.0, score));
                    } catch (NumberFormatException ignored) {}
                }
            }
            log.warn("无法解析分数: {}", response);
            return 0.5;
        }
    }
}
