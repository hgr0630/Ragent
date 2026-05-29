package com.example.demo.evaluation;

import com.example.demo.evaluation.ComparisonEvaluator;
import com.example.demo.evaluation.EvaluationReport;
import com.example.demo.evaluation.QuestionMetrics;
import com.example.demo.evaluation.RAGEvaluator;
import com.example.demo.evaluation.TestCase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * RAG 评估控制器
 * 提供 RAG 系统评估的 HTTP 接口
 */
@RestController
@RequestMapping("/api/evaluation")
public class EvaluationController {

    private static final Logger log = LoggerFactory.getLogger(EvaluationController.class);

    private final RAGEvaluator ragEvaluator;
    private final VectorStore vectorStore;
    private final ComparisonEvaluator comparisonEvaluator;

    @Autowired
    public EvaluationController(RAGEvaluator ragEvaluator,
                                @Qualifier("vectorStore") VectorStore vectorStore,
                                ComparisonEvaluator comparisonEvaluator) {
        this.ragEvaluator = ragEvaluator;
        this.vectorStore = vectorStore;
        this.comparisonEvaluator = comparisonEvaluator;
    }

    /**
     * 获取当前测试用例数量
     */
    @GetMapping("/stats")
    public ResponseEntity<Map<String, Object>> getStats() {
        Map<String, Object> stats = new HashMap<>();
        stats.put("testCaseCount", ragEvaluator.getTestCaseCount());
        stats.put("timestamp", System.currentTimeMillis());
        return ResponseEntity.ok(stats);
    }

    /**
     * 添加测试用例
     */
    @PostMapping("/testcases")
    public ResponseEntity<Map<String, Object>> addTestCase(@RequestBody TestCase testCase) {
        ragEvaluator.addTestCase(testCase);
        Map<String, Object> response = new HashMap<>();
        response.put("success", true);
        response.put("message", "测试用例添加成功");
        response.put("totalCases", ragEvaluator.getTestCaseCount());
        return ResponseEntity.ok(response);
    }

    /**
     * 批量添加测试用例
     */
    @PostMapping("/testcases/batch")
    public ResponseEntity<Map<String, Object>> addTestCasesBatch(@RequestBody List<TestCase> testCases) {
        for (TestCase tc : testCases) {
            ragEvaluator.addTestCase(tc);
        }
        Map<String, Object> response = new HashMap<>();
        response.put("success", true);
        response.put("message", "批量添加成功");
        response.put("addedCount", testCases.size());
        response.put("totalCases", ragEvaluator.getTestCaseCount());
        return ResponseEntity.ok(response);
    }

    /**
     * 清除所有测试用例
     */
    @DeleteMapping("/testcases")
    public ResponseEntity<Map<String, Object>> clearTestCases() {
        ragEvaluator.clearTestCases();
        Map<String, Object> response = new HashMap<>();
        response.put("success", true);
        response.put("message", "测试用例已清除");
        return ResponseEntity.ok(response);
    }

    /**
     * 标注接口：检索候选文档供人工审核
     * 用法：GET /api/evaluation/annotate?query=你的问题&topK=10
     * 返回候选文档列表（含ID、内容摘要、来源文件），人工勾选相关后提交为测试用例
     */
    @GetMapping("/annotate")
    public ResponseEntity<Map<String, Object>> annotate(
            @RequestParam String query,
            @RequestParam(defaultValue = "10") int topK) {

        log.info("标注检索: query={}, topK={}", query, topK);

        // 执行向量检索
        List<Document> candidates = vectorStore.similaritySearch(
                SearchRequest.builder()
                        .query(query)
                        .topK(topK)
                        .build()
        );

        // 构建返回结果：每个候选包含 id、内容摘要、来源文件
        List<Map<String, Object>> candidateList = new ArrayList<>();
        for (int i = 0; i < candidates.size(); i++) {
            Document doc = candidates.get(i);
            Map<String, Object> item = new HashMap<>();
            item.put("index", i + 1);
            item.put("id", doc.getId());

            // 内容截断显示（前200字）
            String content = doc.getText();
            if (content.length() > 200) {
                content = content.substring(0, 200) + "...";
            }
            item.put("content", content);

            // 来源文件
            Object sourceObj = doc.getMetadata().get("source");
            item.put("source", sourceObj != null ? sourceObj.toString() : "未知");

            candidateList.add(item);
        }

        Map<String, Object> result = new HashMap<>();
        result.put("query", query);
        result.put("totalCandidates", candidateList.size());
        result.put("candidates", candidateList);
        result.put("instruction", "请查看上述候选文档，选择与问题相关的文档ID，然后通过 POST /api/evaluation/testcases 提交测试用例");

        return ResponseEntity.ok(result);
    }

    /**
     * 评估单个问题（快速测试）
     */
    @PostMapping("/single")
    public ResponseEntity<QuestionMetrics> evaluateSingle(@RequestBody TestCase testCase) {
        log.info("评估单个问题: {}", testCase.getQuery());
        QuestionMetrics metrics = ragEvaluator.evaluateSingle(testCase);
        return ResponseEntity.ok(metrics);
    }

    /**
     * 评估单个问题（通过查询字符串）
     */
    @GetMapping("/single")
    public ResponseEntity<QuestionMetrics> evaluateSingleGet(
            @RequestParam String query,
            @RequestParam(required = false) String groundTruth,
            @RequestParam(required = false) String relevantDocIds,
            @RequestParam(required = false) String category) {
        
        TestCase testCase = new TestCase();
        testCase.setQuery(query);
        testCase.setGroundTruth(groundTruth != null ? groundTruth : "");
        testCase.setRelevantDocIds(relevantDocIds != null && !relevantDocIds.isEmpty() 
            ? List.of(relevantDocIds.split(",")) 
            : List.of());
        testCase.setCategory(category != null ? category : "manual");
        
        log.info("GET 评估单个问题: {}", query);
        QuestionMetrics metrics = ragEvaluator.evaluateSingle(testCase);
        return ResponseEntity.ok(metrics);
    }

    /**
     * 批量评估所有测试用例（同步）
     */
    @PostMapping("/batch")
    public ResponseEntity<EvaluationReport> evaluateAll() {
        log.info("开始批量评估...");
        long startTime = System.currentTimeMillis();
        
        EvaluationReport report = ragEvaluator.evaluateAll();
        
        long duration = System.currentTimeMillis() - startTime;
        report.setTimestamp(duration);
        
        log.info("批量评估完成: {} 个用例，耗时 {}ms, RAGAS={:.3f}", 
            report.getTotalCases(), duration, report.getRagasScore());
        
        return ResponseEntity.ok(report);
    }

    /**
     * 批量评估（异步，返回任务 ID）
     */
    @PostMapping("/batch/async")
    public ResponseEntity<Map<String, Object>> evaluateAllAsync() {
        log.info("开始异步批量评估...");
        long startTime = System.currentTimeMillis();
        
        CompletableFuture<EvaluationReport> future = ragEvaluator.evaluateAllAsync();
        String taskId = "task_" + startTime;
        
        // 注意：实际项目中应该用 @Async + Future 管理任务，这里简化处理
        // 同步等待结果
        EvaluationReport report = future.join();
        long duration = System.currentTimeMillis() - startTime;
        
        Map<String, Object> response = new HashMap<>();
        response.put("taskId", taskId);
        response.put("status", "completed");
        response.put("duration", duration);
        response.put("report", report);
        
        return ResponseEntity.ok(response);
    }

    /**
     * 生成测试用例（从知识库文档自动生成）
     */
    @PostMapping("/generate")
    public ResponseEntity<Map<String, Object>> generateTestCases(
            @RequestParam(defaultValue = "10") int count) {
        
        log.info("从知识库生成 {} 个测试用例...", count);
        
        List<TestCase> generatedCases = ragEvaluator.generateTestCasesFromDocs(count);
        
        // 添加到评估器
        for (TestCase tc : generatedCases) {
            ragEvaluator.addTestCase(tc);
        }
        
        Map<String, Object> response = new HashMap<>();
        response.put("success", true);
        response.put("generatedCount", generatedCases.size());
        response.put("totalCases", ragEvaluator.getTestCaseCount());
        response.put("testCases", generatedCases);
        
        return ResponseEntity.ok(response);
    }

    /**
     * 获取评估报告（简化版，用于前端展示）
     */
    @GetMapping("/report")
    public ResponseEntity<Map<String, Object>> getSimplifiedReport() {
        log.info("获取评估报告...");
        
        EvaluationReport report = ragEvaluator.evaluateAll();
        
        Map<String, Object> simplified = new HashMap<>();
        simplified.put("ragasScore", String.format("%.3f", report.getRagasScore()));
        simplified.put("precision", String.format("%.3f", report.getAvgPrecision()));
        simplified.put("recall", String.format("%.3f", report.getAvgRecall()));
        simplified.put("mrr", String.format("%.3f", report.getAvgMrr()));
        simplified.put("faithfulness", String.format("%.3f", report.getAvgFaithfulness()));
        simplified.put("answerRelevance", String.format("%.3f", report.getAvgAnswerRelevance()));
        simplified.put("answerCorrectness", String.format("%.3f", report.getAvgAnswerCorrectness()));
        simplified.put("totalCases", report.getTotalCases());
        simplified.put("timestamp", report.getTimestamp());
        
        // 状态评估
        String status = report.getRagasScore() >= 0.8 ? "excellent"
            : report.getRagasScore() >= 0.6 ? "good"
            : report.getRagasScore() >= 0.4 ? "fair" : "poor";
        simplified.put("status", status);

        return ResponseEntity.ok(simplified);
    }

    /**
     * A/B对比测试：基线（纯向量） vs 优化（多路召回+RRF+Reranker）
     * 使用当前已加载的测试用例进行对比
     */
    @PostMapping("/compare")
    public ResponseEntity<Map<String, Object>> runComparison() {
        log.info("========== 开始A/B对比测试 ==========");
        long start = System.currentTimeMillis();

        ComparisonEvaluator.ComparisonReport report = comparisonEvaluator.runComparison(
            ragEvaluator.getTestCases()
        );

        long duration = System.currentTimeMillis() - start;

        Map<String, Object> result = new HashMap<>();
        result.put("summary", buildComparisonSummary(report));
        result.put("baseline", Map.of(
            "precision", round(report.getBaselinePrecision()),
            "recall", round(report.getBaselineRecall()),
            "mrr", round(report.getBaselineMrr()),
            "ragas", round(report.getBaselineRagasScore())
        ));
        result.put("optimized", Map.of(
            "precision", round(report.getOptimizedPrecision()),
            "recall", round(report.getOptimizedRecall()),
            "mrr", round(report.getOptimizedMrr()),
            "ragas", round(report.getOptimizedRagasScore())
        ));
        result.put("improvement", Map.of(
            "precision%", round(report.getPrecisionImprovement()),
            "recall%", round(report.getRecallImprovement()),
            "mrr%", round(report.getMrrImprovement()),
            "ragas%", round(report.getRagasImprovement())
        ));
        result.put("totalCases", report.getTotalCases());
        result.put("durationMs", duration);
        result.put("timestamp", System.currentTimeMillis());

        log.info("对比测试完成: Precision提升{}%, Recall提升{}%, RAGAS提升{}%",
            round(report.getPrecisionImprovement()), round(report.getRecallImprovement()),
            round(report.getRagasImprovement()));

        return ResponseEntity.ok(result);
    }

    private String round(double v) { return String.format("%.3f", v); }

    private String buildComparisonSummary(ComparisonEvaluator.ComparisonReport r) {
        return String.format(
            "基线(RAGAS=%.3f) vs 优化(RAGAS=%.3f) | Precision:%+.1f%% Recall:%+.1f%% MRR:%+.1f%%",
            r.getBaselineRagasScore(), r.getOptimizedRagasScore(),
            r.getPrecisionImprovement(), r.getRecallImprovement(), r.getMrrImprovement()
        );
    }
}
