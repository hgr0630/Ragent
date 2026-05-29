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

import java.util.*;
import java.util.stream.Collectors;

/**
 * 对比评估器
 * A/B测试：基线（纯向量） vs 优化（多路召回+RRF+Reranker）
 */
@Service
public class ComparisonEvaluator {

    private static final Logger log = LoggerFactory.getLogger(ComparisonEvaluator.class);

    private final ChatClient.Builder chatClientBuilder;
    private final VectorStore vectorStore;
    private final RetrievalEvaluator retrievalEvaluator;
    private final GenerationEvaluator generationEvaluator;
    private final MultiPathRetriever multiPathRetriever;
    private final RRFFusion rrfFusion;
    private final Reranker reranker;

    @Value("${chat.memory.rag-threshold:0.5}")
    private double ragThreshold;

    @Autowired
    public ComparisonEvaluator(
            ChatClient.Builder chatClientBuilder,
            VectorStore vectorStore,
            RetrievalEvaluator retrievalEvaluator,
            GenerationEvaluator generationEvaluator,
            MultiPathRetriever multiPathRetriever,
            RRFFusion rrfFusion,
            Reranker reranker) {
        this.chatClientBuilder = chatClientBuilder;
        this.vectorStore = vectorStore;
        this.retrievalEvaluator = retrievalEvaluator;
        this.generationEvaluator = generationEvaluator;
        this.multiPathRetriever = multiPathRetriever;
        this.rrfFusion = rrfFusion;
        this.reranker = reranker;
    }

    /**
     * 执行A/B对比测试
     *
     * @param testCases 测试用例列表
     * @return 对比报告
     */
    public ComparisonReport runComparison(List<TestCase> testCases) {
        log.info("========== 开始A/B对比测试，共 {} 个用例 ==========", testCases.size());

        List<ComparisonResult> results = new ArrayList<>();

        for (int i = 0; i < testCases.size(); i++) {
            TestCase tc = testCases.get(i);
            log.info("[{}/{}] 评估: {}", i + 1, testCases.size(),
                    tc.getQuery().length() > 30 ? tc.getQuery().substring(0, 30) + "..." : tc.getQuery());

            try {
                // 基线：纯向量检索
                QuestionMetrics baseline = evaluateBaseline(tc);
                // 优化：多路召回 + RRF + Reranker
                QuestionMetrics optimized = evaluateOptimized(tc);

                results.add(new ComparisonResult(tc, baseline, optimized));
            } catch (Exception e) {
                log.error("对比测试失败: {}", tc.getQuery(), e);
            }
        }

        return buildComparisonReport(results);
    }

    /**
     * 基线方案：纯向量检索（当前方案）
     */
    private QuestionMetrics evaluateBaseline(TestCase testCase) {
        String query = testCase.getQuery();

        // 纯向量检索
        List<Document> docs = vectorStore.similaritySearch(
            SearchRequest.builder()
                .query(query)
                .topK(5)
                .similarityThreshold(ragThreshold)
                .build()
        );

        // 检索评估
        RetrievalMetrics retMetrics = retrievalEvaluator.evaluate(query, testCase.getRelevantDocIds(), docs);

        // 生成评估
        return buildMetricsWithGeneration(testCase, docs, retMetrics, "baseline");
    }

    /**
     * 优化方案：多路召回 → RRF融合 → Reranker重排
     */
    private QuestionMetrics evaluateOptimized(TestCase testCase) {
        String query = testCase.getQuery();

        try {
            // Step1: 多路召回（向量 + BM25）
            Map<String, List<MultiPathRetriever.ScoredDocument>> multiPathResults =
                multiPathRetriever.retrieve(query, 10);

            // Step2: RRF融合
            List<RRFFusion.FusedDocument> fusedDocs = rrfFusion.fuse(multiPathResults, 8);

            // Step3: Reranker重排序（使用快速模式避免太慢）
            List<Reranker.RerankedDocument> rerankedDocs = reranker.fastRerank(query, fusedDocs);

            // 取top5用于生成
            List<Document> finalDocs = rerankedDocs.stream()
                .limit(5)
                .map(Reranker.RerankedDocument::document)
                .filter(Objects::nonNull)
                .collect(Collectors.toList());

            // 检索评估（用最终结果计算）
            RetrievalMetrics retMetrics = retrievalEvaluator.evaluate(query, testCase.getRelevantDocIds(), finalDocs);

            // 生成评估
            return buildMetricsWithGeneration(testCase, finalDocs, retMetrics, "optimized");
        } catch (Exception e) {
            log.error("优化路径评估失败，降级为基线路径: query={}, error={}", query, e.getMessage(), e);
            return evaluateBaseline(testCase);  // 降级
        }
    }

    /**
     * 构建带生成评估的完整指标
     */
    private QuestionMetrics buildMetricsWithGeneration(TestCase testCase, List<Document> docs,
                                                        RetrievalMetrics retMetrics, String method) {
        double faithfulness = 0.5;
        double answerRelevance = 0.5;
        double answerCorrectness = 0.5;
        String generatedAnswer = null;

        if (!docs.isEmpty()) {
            generatedAnswer = generateAnswer(testCase.getQuery(), docs);
            faithfulness = generationEvaluator.evaluateFaithfulness(generatedAnswer, docs);
            answerRelevance = generationEvaluator.evaluateAnswerRelevance(testCase.getQuery(), generatedAnswer);
            answerCorrectness = generationEvaluator.evaluateAnswerCorrectness(generatedAnswer, testCase.getGroundTruth());
        }

        List<String> contexts = docs.stream().map(Document::getText).collect(Collectors.toList());
        return new QuestionMetrics(testCase.getQuery(), retMetrics, faithfulness, answerRelevance,
            answerCorrectness, contexts, generatedAnswer);
    }

    private String generateAnswer(String question, List<Document> documents) {
        String context = documents.stream().map(Document::getText).collect(Collectors.joining("\n\n"));
        String prompt = String.format("""
            基于以下参考文档回答用户问题。如果文档中没有相关信息，请说明无法从文档中找到答案。
            
            参考文档：
            %s
            
            用户问题：%s
            
            请给出准确、完整的回答。
            """, context.substring(0, Math.min(4000, context.length())), question);

        try {
            return chatClientBuilder.build().prompt().user(prompt).call().content();
        } catch (Exception e) {
            return "生成失败: " + e.getMessage();
        }
    }

    /**
     * 构建对比报告
     */
    private ComparisonReport buildComparisonReport(List<ComparisonResult> results) {
        if (results.isEmpty()) {
            return new ComparisonReport();
        }

        int n = results.size();

        // 基线平均
        double baselinePrecision = results.stream().mapToDouble(r -> r.baseline().getRetrievalMetrics().precision()).sum() / n;
        double baselineRecall = results.stream().mapToDouble(r -> r.baseline().getRetrievalMetrics().recall()).sum() / n;
        double baselineMrr = results.stream().mapToDouble(r -> r.baseline().getRetrievalMetrics().mrr()).sum() / n;

        double baselineRagasAvg = results.stream()
            .mapToDouble(r -> {
                double avgRet = (r.baseline().getRetrievalMetrics().precision() + r.baseline().getRetrievalMetrics().recall()) / 2.0;
                return (avgRet + r.baseline().getFaithfulness() + r.baseline().getAnswerRelevance()) / 3.0;
            }).average().orElse(0);

        // 优化后平均
        double optPrecision = results.stream().mapToDouble(r -> r.optimized().getRetrievalMetrics().precision()).sum() / n;
        double optRecall = results.stream().mapToDouble(r -> r.optimized().getRetrievalMetrics().recall()).sum() / n;
        double optMrr = results.stream().mapToDouble(r -> r.optimized().getRetrievalMetrics().mrr()).sum() / n;

        double optRagasAvg = results.stream()
            .mapToDouble(r -> {
                double avgRet = (r.optimized().getRetrievalMetrics().precision() + r.optimized().getRetrievalMetrics().recall()) / 2.0;
                return (avgRet + r.optimized().getFaithfulness() + r.optimized().getAnswerRelevance()) / 3.0;
            }).average().orElse(0);

        // 提升幅度
        double precisionImprovement = baselinePrecision > 0 ? ((optPrecision - baselinePrecision) / baselinePrecision * 100) : (optPrecision > 0 ? 100 : 0);
        double recallImprovement = baselineRecall > 0 ? ((optRecall - baselineRecall) / baselineRecall * 100) : (optRecall > 0 ? 100 : 0);
        double mrrImprovement = baselineMrr > 0 ? ((optMrr - baselineMrr) / baselineMrr * 100) : (optMrr > 0 ? 100 : 0);
        double ragasImprovement = baselineRagasAvg > 0 ? ((optRagasAvg - baselineRagasAvg) / baselineRagasAvg * 100) : (optRagasAvg > 0 ? 100 : 0);

        ComparisonReport report = new ComparisonReport();
        report.setTotalCases(n);
        report.setBaselinePrecision(baselinePrecision);
        report.setBaselineRecall(baselineRecall);
        report.setBaselineMrr(baselineMrr);
        report.setBaselineRagasScore(baselineRagasAvg);
        report.setOptimizedPrecision(optPrecision);
        report.setOptimizedRecall(optRecall);
        report.setOptimizedMrr(optMrr);
        report.setOptimizedRagasScore(optRagasAvg);
        report.setPrecisionImprovement(precisionImprovement);
        report.setRecallImprovement(recallImprovement);
        report.setMrrImprovement(mrrImprovement);
        report.setRagasImprovement(ragasImprovement);
        report.setDetails(results);

        return report;
    }

    /**
     * 单个对比结果
     */
    public record ComparisonResult(
        TestCase testCase,
        QuestionMetrics baseline,
        QuestionMetrics optimized
    ) {}

    /**
     * 对比报告
     */
    public static class ComparisonReport {
        private int totalCases;
        private double baselinePrecision, baselineRecall, baselineMrr, baselineRagasScore;
        private double optimizedPrecision, optimizedRecall, optimizedMrr, optimizedRagasScore;
        private double precisionImprovement, recallImprovement, mrrImprovement, ragasImprovement;
        private List<ComparisonResult> details;

        // getters and setters
        public int getTotalCases() { return totalCases; }
        public void setTotalCases(int v) { this.totalCases = v; }
        public double getBaselinePrecision() { return baselinePrecision; }
        public void setBaselinePrecision(double v) { this.baselinePrecision = v; }
        public double getBaselineRecall() { return baselineRecall; }
        public void setBaselineRecall(double v) { this.baselineRecall = v; }
        public double getBaselineMrr() { return baselineMrr; }
        public void setBaselineMrr(double v) { this.baselineMrr = v; }
        public double getBaselineRagasScore() { return baselineRagasScore; }
        public void setBaselineRagasScore(double v) { this.baselineRagasScore = v; }
        public double getOptimizedPrecision() { return optimizedPrecision; }
        public void setOptimizedPrecision(double v) { this.optimizedPrecision = v; }
        public double getOptimizedRecall() { return optimizedRecall; }
        public void setOptimizedRecall(double v) { this.optimizedRecall = v; }
        public double getOptimizedMrr() { return optimizedMrr; }
        public void setOptimizedMrr(double v) { this.optimizedMrr = v; }
        public double getOptimizedRagasScore() { return optimizedRagasScore; }
        public void setOptimizedRagasScore(double v) { this.optimizedRagasScore = v; }
        public double getPrecisionImprovement() { return precisionImprovement; }
        public void setPrecisionImprovement(double v) { this.precisionImprovement = v; }
        public double getRecallImprovement() { return recallImprovement; }
        public void setRecallImprovement(double v) { this.recallImprovement = v; }
        public double getMrrImprovement() { return mrrImprovement; }
        public void setMrrImprovement(double v) { this.mrrImprovement = v; }
        public double getRagasImprovement() { return ragasImprovement; }
        public void setRagasImprovement(double v) { this.ragasImprovement = v; }
        public List<ComparisonResult> getDetails() { return details; }
        public void setDetails(List<ComparisonResult> v) { this.details = v; }
    }
}
