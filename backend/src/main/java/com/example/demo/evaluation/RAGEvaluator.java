package com.example.demo.evaluation;

import com.example.demo.evaluation.EvaluationReport;
import com.example.demo.evaluation.GenerationEvaluator;
import com.example.demo.evaluation.QuestionMetrics;
import com.example.demo.evaluation.RetrievalEvaluator;
import com.example.demo.evaluation.RetrievalMetrics;
import com.example.demo.evaluation.TestCase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

/**
 * RAGAS 评估器
 * 整合检索和生成评估，提供完整的 RAG 系统评估
 */
@Service
public class RAGEvaluator {

    private static final Logger log = LoggerFactory.getLogger(RAGEvaluator.class);

    private final ChatClient.Builder chatClientBuilder;
    private final VectorStore vectorStore;
    private final RetrievalEvaluator retrievalEvaluator;
    private final GenerationEvaluator generationEvaluator;

    /** 测试数据集 */
    private final List<TestCase> testCases = new ArrayList<>();

    @Value("${chat.memory.rag-threshold:0.5}")
    private double ragThreshold;

    @Autowired
    public RAGEvaluator(ChatClient.Builder chatClientBuilder,
                        VectorStore vectorStore,
                        RetrievalEvaluator retrievalEvaluator,
                        GenerationEvaluator generationEvaluator) {
        this.chatClientBuilder = chatClientBuilder;
        this.vectorStore = vectorStore;
        this.retrievalEvaluator = retrievalEvaluator;
        this.generationEvaluator = generationEvaluator;
        
        // 初始化默认测试集（如果没有人工标注数据，可以先用 LLM 生成）
        initDefaultTestCases();
    }

    /**
     * 初始化默认测试集
     * 实际项目中应该人工标注，这里用示例数据
     */
    private void initDefaultTestCases() {
        // 示例测试用例（实际项目中需要人工标注 groundTruth 和 relevantDocIds）
        testCases.add(new TestCase(
            "什么是 Spring Boot？",
            "Spring Boot 是一个基于 Spring 框架的快速应用开发框架，它简化了 Spring 应用的配置和部署。",
            List.of("doc_spring_boot_1", "doc_spring_boot_2"),
            "technical"
        ));
        testCases.add(new TestCase(
            "Redis 支持哪些数据结构？",
            "Redis 支持 String、Hash、List、Set、ZSet 五种基本数据结构，还支持 Bitmap、HyperLogLog、Geo 等高级类型。",
            List.of("doc_redis_1"),
            "technical"
        ));
        testCases.add(new TestCase(
            "Kafka 和 RabbitMQ 有什么区别？",
            "Kafka 是分布式流处理平台，适合高吞吐量日志场景；RabbitMQ 是消息队列，适合可靠消息传递场景。",
            List.of("doc_mq_1", "doc_mq_2"),
            "technical"
        ));
    }

    /**
     * 添加测试用例
     */
    public void addTestCase(TestCase testCase) {
        testCases.add(testCase);
    }

    /**
     * 清除所有测试用例
     */
    public void clearTestCases() {
        testCases.clear();
    }

    /**
     * 获取当前测试用例数量
     */
    public int getTestCaseCount() {
        return testCases.size();
    }

    /**
     * 获取所有测试用例（供对比评估使用）
     */
    public List<TestCase> getTestCases() {
        return new ArrayList<>(testCases);
    }

    /**
     * 评估单个测试用例
     */
    public QuestionMetrics evaluateSingle(TestCase testCase) {
        String query = testCase.getQuery();
        
        // 1. 执行 RAG 检索
        List<Document> retrievedDocs = vectorStore.similaritySearch(
            SearchRequest.builder()
                .query(query)
                .topK(5)
                .similarityThreshold(ragThreshold)
                .build()
        );
        
        // 2. 检索评估
        RetrievalMetrics retMetrics = retrievalEvaluator.evaluate(
            query, 
            testCase.getRelevantDocIds(), 
            retrievedDocs
        );
        
        // 3. 如果有检索结果，生成答案并评估
        String generatedAnswer = null;
        double faithfulness = 0.5;
        double answerRelevance = 0.5;
        double answerCorrectness = 0.5;
        
        if (!retrievedDocs.isEmpty()) {
            // 构建 RAG Prompt 并生成答案
            generatedAnswer = generateAnswer(query, retrievedDocs);
            
            // 生成评估（LLM-as-Judge）
            faithfulness = generationEvaluator.evaluateFaithfulness(generatedAnswer, retrievedDocs);
            answerRelevance = generationEvaluator.evaluateAnswerRelevance(query, generatedAnswer);
            answerCorrectness = generationEvaluator.evaluateAnswerCorrectness(
                generatedAnswer, 
                testCase.getGroundTruth()
            );
        }
        
        // 4. 收集召回的文档内容（用于报告）
        List<String> retrievedContexts = retrievedDocs.stream()
            .map(Document::getText)
            .collect(Collectors.toList());
        
        return new QuestionMetrics(
            query,
            retMetrics,
            faithfulness,
            answerRelevance,
            answerCorrectness,
            retrievedContexts,
            generatedAnswer
        );
    }

    /**
     * 批量评估所有测试用例
     */
    public EvaluationReport evaluateAll() {
        log.info("开始批量评估，共 {} 个测试用例", testCases.size());
        
        List<QuestionMetrics> allMetrics = new ArrayList<>();
        
        for (TestCase tc : testCases) {
            try {
                QuestionMetrics metrics = evaluateSingle(tc);
                allMetrics.add(metrics);
                log.info("评估完成: query={}, ragas={}", 
                    tc.getQuery().substring(0, Math.min(30, tc.getQuery().length())),
                    String.format("%.3f", metrics.getRagasScore()));
            } catch (Exception e) {
                log.error("评估失败: {}", tc.getQuery(), e);
            }
        }
        
        return buildReport(allMetrics);
    }

    /**
     * 异步批量评估（提高效率）
     */
    public CompletableFuture<EvaluationReport> evaluateAllAsync() {
        return CompletableFuture.supplyAsync(this::evaluateAll);
    }

    /**
     * 根据文档生成测试问题（半自动生成）
     */
    public List<TestCase> generateTestCasesFromDocs(int count) {
        // 从向量库随机采样文档
        List<Document> docs = vectorStore.similaritySearch(
            SearchRequest.builder()
                .query("*")  // 全局查询
                .topK(count)
                .similarityThreshold(0.0)  // 不设阈值，强制返回
                .build()
        );
        
        List<TestCase> generatedCases = new ArrayList<>();
        ChatClient chatClient = chatClientBuilder.build();
        
        for (Document doc : docs) {
            try {
                String prompt = String.format("""
                    根据以下文档内容，生成 2 个用户可能提问的问题。
                    要求：问题要多样化，包含事实性问题和解释性问题。
                    
                    文档内容：
                    %s
                    
                    格式要求（每行一个问句，不要编号）：
                    问题1
                    问题2
                    """, doc.getText().substring(0, Math.min(1000, doc.getText().length())));
                
                String response = chatClient.prompt()
                    .user(prompt)
                    .call()
                    .content();
                
                // 解析生成的问题
                String[] questions = response.split("\n");
                for (String q : questions) {
                    q = q.trim().replaceAll("^[0-9例外式[\\[\\]（）()：:]+", "");
                    if (q.length() > 5) {
                        TestCase tc = new TestCase();
                        tc.setQuery(q);
                        tc.setGroundTruth("请参考文档内容");
                        tc.setRelevantDocIds(List.of(doc.getId()));
                        tc.setCategory("auto_generated");
                        generatedCases.add(tc);
                    }
                }
            } catch (WebClientResponseException e) {
                log.error("LLM 调用失败: {}", e.getMessage());
            } catch (Exception e) {
                log.error("生成测试用例失败", e);
            }
        }
        
        return generatedCases;
    }

    /**
     * 构建评估报告
     */
    private EvaluationReport buildReport(List<QuestionMetrics> metrics) {
        EvaluationReport report = new EvaluationReport();
        report.setQuestionMetrics(metrics);
        report.setTotalCases(metrics.size());
        
        if (metrics.isEmpty()) {
            return report;
        }
        
        // 计算平均值
        double sumPrecision = metrics.stream().mapToDouble(m -> m.getRetrievalMetrics().precision()).sum();
        double sumRecall = metrics.stream().mapToDouble(m -> m.getRetrievalMetrics().recall()).sum();
        double sumMrr = metrics.stream().mapToDouble(m -> m.getRetrievalMetrics().mrr()).sum();
        double sumFaithfulness = metrics.stream().mapToDouble(QuestionMetrics::getFaithfulness).sum();
        double sumRelevance = metrics.stream().mapToDouble(QuestionMetrics::getAnswerRelevance).sum();
        double sumCorrectness = metrics.stream().mapToDouble(QuestionMetrics::getAnswerCorrectness).sum();
        
        int n = metrics.size();
        report.setAvgPrecision(sumPrecision / n);
        report.setAvgRecall(sumRecall / n);
        report.setAvgMrr(sumMrr / n);
        report.setAvgFaithfulness(sumFaithfulness / n);
        report.setAvgAnswerRelevance(sumRelevance / n);
        report.setAvgAnswerCorrectness(sumCorrectness / n);
        
        // RAGAS 综合得分
        double avgRetrieval = (report.getAvgPrecision() + report.getAvgRecall()) / 2.0;
        report.setRagasScore((avgRetrieval + report.getAvgFaithfulness() + report.getAvgAnswerRelevance()) / 3.0);
        
        // 找出最差的 3 个案例
        List<QuestionMetrics> sorted = metrics.stream()
            .sorted(Comparator.comparingDouble(QuestionMetrics::getRagasScore))
            .toList();
        report.setWorstCases(sorted.size() > 3 ? sorted.subList(0, 3) : sorted);
        
        return report;
    }

    /**
     * 使用 RAG 流程生成答案
     */
    private String generateAnswer(String question, List<Document> documents) {
        String context = documents.stream()
            .map(d -> d.getText())
            .collect(Collectors.joining("\n\n"));
        
        String prompt = String.format("""
            基于以下参考文档回答用户问题。如果文档中没有相关信息，请说明无法从文档中找到答案。
            
            参考文档：
            %s
            
            用户问题：%s
            
            请给出准确、完整的回答。
            """, context, question);
        
        try {
            return chatClientBuilder.build()
                .prompt()
                .user(prompt)
                .call()
                .content();
        } catch (Exception e) {
            log.error("生成答案失败", e);
            return "生成答案失败: " + e.getMessage();
        }
    }
}
