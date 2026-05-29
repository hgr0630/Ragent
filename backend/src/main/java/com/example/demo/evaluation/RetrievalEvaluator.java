package com.example.demo.evaluation;

import com.example.demo.evaluation.RetrievalMetrics;
import com.example.demo.evaluation.TestCase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.stereotype.Service;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 检索评估服务
 * 评估 RAG 系统中向量检索的质量
 */
@Service
public class RetrievalEvaluator {

    private static final Logger log = LoggerFactory.getLogger(RetrievalEvaluator.class);

    /**
     * 评估检索质量
     *
     * @param query          测试问题
     * @param expectedDocIds 期望被召回的相关文档 ID（人工标注）
     * @param retrievedDocs  实际召回的 Top-K 文档
     * @return 检索评估指标
     */
    public RetrievalMetrics evaluate(String query, 
                                     List<String> expectedDocIds, 
                                     List<Document> retrievedDocs) {
        
        if (retrievedDocs == null || retrievedDocs.isEmpty()) {
            log.debug("无召回文档: query={}", query);
            return RetrievalMetrics.empty();
        }
        
        // 提取召回文档的 ID
        Set<String> retrievedIds = retrievedDocs.stream()
                .map(Document::getId)
                .collect(Collectors.toSet());
        
        // 计算交集（expectedDocIds 可能为空）
        Set<String> expectedSet = (expectedDocIds == null || expectedDocIds.isEmpty())
                ? Set.of()
                : new HashSet<>(expectedDocIds);
        Set<String> intersection = new HashSet<>(expectedSet);
        intersection.retainAll(retrievedIds);
        
        int k = retrievedDocs.size();  // Top-K 中的 K
        
        // Precision@K = |相关且召回| / K
        double precision = (double) intersection.size() / k;
        
        // Recall@K = |相关且召回| / |相关文档总数|
        double recall = expectedSet.isEmpty() ? 0 : 
                (double) intersection.size() / expectedSet.size();
        
        // MRR：第一个相关文档排在第几位
        double mrr = calculateMRR(expectedSet, retrievedDocs);
        
        log.debug("检索评估: query={}, expected={}, retrieved={}, precision={:.3f}, recall={:.3f}, mrr={:.3f}",
                query, expectedSet, retrievedIds, precision, recall, mrr);
        
        return new RetrievalMetrics(precision, recall, mrr);
    }

    /**
     * 计算 MRR（Mean Reciprocal Rank）
     * 第一个相关文档排在第几位，排名越靠前得分越高
     */
    private double calculateMRR(Set<String> expectedDocIds, List<Document> retrievedDocs) {
        if (expectedDocIds.isEmpty()) {
            return 0.0;
        }
        
        for (int i = 0; i < retrievedDocs.size(); i++) {
            if (expectedDocIds.contains(retrievedDocs.get(i).getId())) {
                // 排名从 1 开始，所以是 1 / (i + 1)
                return 1.0 / (i + 1);
            }
        }
        
        return 0.0;  // 没有召回任何相关文档
    }

    /**
     * 计算 NDCG@K（Normalized Discounted Cumulative Gain）
     * 考虑排名位置的相关性得分
     *
     * @param relevanceGrades 每个召回文档的相关性等级（0-3，3=非常相关）
     */
    public double calculateNDCG(List<Integer> relevanceGrades, int k) {
        if (relevanceGrades == null || relevanceGrades.isEmpty()) {
            return 0.0;
        }
        
        // DCG@K = sum(REL_i / log2(i + 1))
        double dcg = 0.0;
        for (int i = 0; i < Math.min(relevanceGrades.size(), k); i++) {
            dcg += (double) relevanceGrades.get(i) / Math.log(i + 2) / Math.log(2);
        }
        
        // IDCG@K：理想状态下的 DCG（按相关性降序排列）
        List<Integer> sortedGrades = relevanceGrades.stream()
                .sorted((a, b) -> b - a)
                .limit(k)
                .collect(Collectors.toList());
        double idcg = 0.0;
        for (int i = 0; i < sortedGrades.size(); i++) {
            idcg += (double) sortedGrades.get(i) / Math.log(i + 2) / Math.log(2);
        }
        
        // NDCG = DCG / IDCG
        return idcg == 0 ? 0.0 : dcg / idcg;
    }
}
