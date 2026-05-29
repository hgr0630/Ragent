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
 * Reranker 重排序服务
 * 使用 LLM 对融合后的结果进行精排，提升最终召回质量
 *
 * 支持两种模式：
 * 1. LLM-based：用LLM对每个文档打分（准确但慢）
 * 2. Score-based：基于已有分数加权（快速）
 */
@Service
public class Reranker {

    private static final Logger log = LoggerFactory.getLogger(Reranker.class);

    private final ChatClient.Builder chatClientBuilder;

    @Autowired
    public Reranker(ChatClient.Builder chatClientBuilder) {
        this.chatClientBuilder = chatClientBuilder;
    }

    /**
     * LLM重排序（精确模式）
     * 用LLM评估每个文档与查询的相关性，返回0-10的分数
     *
     * @param query     用户查询
     * @param documents 待重排文档列表
     * @return 重排后的文档列表
     */
    public List<RerankedDocument> rerankWithLLM(String query, List<RRFFusion.FusedDocument> documents) {
        if (documents.isEmpty()) {
            return List.of();
        }

        log.info("开始LLM重排序: query={}, docs={}", query.substring(0, Math.min(30, query.length())), documents.size());

        ChatClient chatClient = chatClientBuilder.build();

        // 构建批量评分prompt
        StringBuilder promptBuilder = new StringBuilder();
        promptBuilder.append("你是一个搜索相关性评估专家。请为以下每个文档片段与查询问题的相关性打分。\n\n");
        promptBuilder.append("查询问题：").append(query).append("\n\n");
        promptBuilder.append("请对以下").append(documents.size()).append("个文档逐一评分（0-10分）：\n\n");

        for (int i = 0; i < documents.size(); i++) {
            RRFFusion.FusedDocument doc = documents.get(i);
            String content = doc.document() != null ? doc.document().getText() : "(无内容)";
            // 截断过长内容
            if (content.length() > 500) {
                content = content.substring(0, 500) + "...";
            }
            promptBuilder.append(String.format("【文档%d】(ID:%s)\n%s\n\n", i + 1, doc.documentId(), content));
        }

        promptBuilder.append("""
            请以JSON数组格式输出分数，格式如下：
            [分数1, 分数2, ..., 分数N]
            
            评分标准：
            - 9-10分：文档直接回答了问题，信息完整准确
            - 7-8分：文档高度相关，包含大部分所需信息
            - 5-6分：文档部分相关，有一些有用信息
            - 3-4分：文档弱相关，仅提及相关概念
            - 0-2分：文档不相关
            
            只输出JSON数组，不要其他内容。
            """);

        try {
            String response = chatClient.prompt()
                .user(promptBuilder.toString())
                .call()
                .content();

            // 解析LLM返回的分数
            List<Double> scores = parseScores(response);

            if (scores.size() != documents.size()) {
                log.warn("LLM返回分数数量({})不等于文档数量({}), 使用原始RRF分数", scores.size(), documents.size());
                return fallbackRerank(documents);
            }

            // 组合分数：RRF分数作为基础，LLM分数作为调整因子
            List<RerankedDocument> result = new java.util.ArrayList<>();
            for (int i = 0; i < documents.size(); i++) {
                double combinedScore = documents.get(i).rrfScore() * 0.3 + scores.get(i) * 0.7;
                result.add(new RerankedDocument(
                    documents.get(i),
                    scores.get(i),
                    combinedScore,
                    "llm"
                ));
            }

            // 按综合分数降序排列
            result.sort((a, b) -> Double.compare(b.combinedScore(), a.combinedScore()));

            log.info("LLM重排序完成");
            return result;

        } catch (Exception e) {
            log.error("LLM重排序失败，使用fallback: {}", e.getMessage());
            return fallbackRerank(documents);
        }
    }

    /**
     * 快速重排序（基于已有分数加权）
     * 不调用LLM，直接用RRF分数+来源多样性加权
     */
    public List<RerankedDocument> fastRerank(String query, List<RRFFusion.FusedDocument> documents) {
        if (documents.isEmpty()) {
            return List.of();
        }

        return documents.stream()
            .map(doc -> {
                // 综合得分 = RRF分数 * 来源多样性加成
                int sourceCount = doc.sourceScores().size();  // 被几路同时命中
                double diversityBonus = 1.0 + (sourceCount - 1) * 0.1;  // 多路命中加分

                double combinedScore = doc.rrfScore() * diversityBonus;
                return new RerankedDocument(doc, doc.rrfScore(), combinedScore, "fast");
            })
            .sorted((a, b) -> Double.compare(b.combinedScore(), a.combinedScore()))
            .collect(Collectors.toList());
    }

    /**
     * Fallback：当LLM失败时使用原始RRF顺序
     */
    private List<RerankedDocument> fallbackRerank(List<RRFFusion.FusedDocument> documents) {
        return documents.stream()
            .map(doc -> new RerankedDocument(doc, doc.rrfScore(), doc.rrfScore(), "fallback"))
            .collect(Collectors.toList());
    }

    /**
     * 解析LLM返回的分数数组
     */
    private List<Double> parseScores(String response) {
        List<Double> scores = new java.util.ArrayList<>();
        // 提取数字
        java.util.regex.Pattern pattern = java.util.regex.Pattern.compile("(\\d+(?:\\.\\d+)?)");
        java.util.regex.Matcher matcher = pattern.matcher(response);

        while (matcher.find()) {
            try {
                double score = Double.parseDouble(matcher.group(1));
                // 限制在0-10范围
                score = Math.max(0, Math.min(10, score));
                scores.add(score);
            } catch (NumberFormatException ignored) {}
        }
        return scores;
    }

    /**
     * 重排序后的文档
     */
    public record RerankedDocument(
        RRFFusion.FusedDocument fusedDoc,   // 原始融合文档
        double llmScore,                     // LLM打分（或替代分数）
        double combinedScore,                // 最终综合分数
        String method                        // 排序方法: llm / fast / fallback
    ) {
        /** 获取最终的Document对象 */
        public org.springframework.ai.document.Document document() { return fusedDoc.document(); }
        /** 获取文档ID */
        public String id() { return fusedDoc.documentId(); }
    }
}
