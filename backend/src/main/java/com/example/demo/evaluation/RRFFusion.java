package com.example.demo.evaluation;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.stream.Collectors;

/**
 * RRF（Reciprocal Rank Fusion）融合算法
 * 将多路召回结果合并为统一排序列表
 *
 * 公式：score(d) = Σ 1 / (k + rank_i(d))
 * 其中 k 通常取 60，rank_i(d) 是文档在第 i 路结果中的排名
 */
@Service
public class RRFFusion {

    private static final Logger log = LoggerFactory.getLogger(RRFFusion.class);

    /** RRF参数k，用于平滑排名影响，默认60 */
    private static final int K = 60;

    /**
     * 融合多路检索结果
     *
     * @param multiPathResults 多路检索结果 Map<路径名, 带分文档列表>
     * @param finalTopK        融合后返回的最终数量
     * @return 融合后的排序文档列表
     */
    public List<FusedDocument> fuse(Map<String, List<MultiPathRetriever.ScoredDocument>> multiPathResults,
                                     int finalTopK) {
        // 每个文档的RRF得分
        Map<String, Double> rrfScores = new HashMap<>();
        // 记录每个文档在各路中的原始得分（用于调试）
        Map<String, Map<String, Double>> sourceScores = new HashMap<>();

        for (Map.Entry<String, List<MultiPathRetriever.ScoredDocument>> entry : multiPathResults.entrySet()) {
            String pathName = entry.getKey();
            List<MultiPathRetriever.ScoredDocument> docs = entry.getValue();

            for (int rank = 0; rank < docs.size(); rank++) {
                MultiPathRetriever.ScoredDocument scoredDoc = docs.get(rank);
                String docId = scoredDoc.getId();

                // RRF公式: 1 / (k + rank)，rank从0开始
                double rrfContribution = 1.0 / (K + rank + 1);
                rrfScores.merge(docId, rrfContribution, Double::sum);

                // 记录来源分数
                sourceScores.computeIfAbsent(docId, k -> new HashMap<>())
                    .put(pathName, scoredDoc.getScore());
            }
        }

        // 按RRF分数降序排列
        List<FusedDocument> fused = rrfScores.entrySet().stream()
            .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
            .limit(finalTopK)
            .map(entry -> {
                String docId = entry.getKey();
                // 找到对应的Document对象
                DocumentWrapper docWrapper = findDocInPaths(multiPathResults, docId);
                return new FusedDocument(
                    docId,
                    entry.getValue(),
                    sourceScores.getOrDefault(docId, Map.of()),
                    docWrapper != null ? docWrapper.document() : null,
                    docWrapper != null ? docWrapper.path() : "unknown"
                );
            })
            .collect(Collectors.toList());

        log.debug("RRF融合完成: {}路结果 → {}条融合结果", multiPathResults.size(), fused.size());
        return fused;
    }

    /**
     * 加权融合版本
     * 不同路径可以设置不同权重
     *
     * @param multiPathResults 多路检索结果
     * @param weights          各路径权重 Map<路径名, 权重>
     * @param finalTopK        最终返回数量
     * @return 融合后的排序文档列表
     */
    public List<FusedDocument> weightedFuse(
            Map<String, List<MultiPathRetriever.ScoredDocument>> multiPathResults,
            Map<String, Double> weights,
            int finalTopK) {

        Map<String, Double> rrfScores = new HashMap<>();
        Map<String, Map<String, Double>> sourceScores = new HashMap<>();

        for (Map.Entry<String, List<MultiPathRetriever.ScoredDocument>> entry : multiPathResults.entrySet()) {
            String pathName = entry.getKey();
            List<MultiPathRetriever.ScoredDocument> docs = entry.getValue();
            double weight = weights.getOrDefault(pathName, 1.0);

            for (int rank = 0; rank < docs.size(); rank++) {
                MultiPathRetriever.ScoredDocument scoredDoc = docs.get(rank);
                String docId = scoredDoc.getId();

                // 加权RRF
                double rrfContribution = weight / (K + rank + 1);
                rrfScores.merge(docId, rrfContribution, Double::sum);

                sourceScores.computeIfAbsent(docId, k -> new HashMap<>())
                    .put(pathName, scoredDoc.getScore() * weight);
            }
        }

        return rrfScores.entrySet().stream()
            .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
            .limit(finalTopK)
            .map(entry -> {
                String docId = entry.getKey();
                DocumentWrapper dw = findDocInPaths(multiPathResults, docId);
                return new FusedDocument(
                    docId, entry.getValue(),
                    sourceScores.getOrDefault(docId, Map.of()),
                    dw != null ? dw.document() : null,
                    dw != null ? dw.path() : "unknown"
                );
            })
            .collect(Collectors.toList());
    }

    private DocumentWrapper findDocInPaths(
            Map<String, List<MultiPathRetriever.ScoredDocument>> multiPathResults,
            String docId) {
        for (Map.Entry<String, List<MultiPathRetriever.ScoredDocument>> entry : multiPathResults.entrySet()) {
            for (MultiPathRetriever.ScoredDocument sd : entry.getValue()) {
                if (sd.getId().equals(docId)) {
                    return new DocumentWrapper(sd.getDocument(), entry.getKey());
                }
            }
        }
        return null;
    }

    /**
     * 融合后的文档
     */
    public record FusedDocument(
        String documentId,
        double rrfScore,
        Map<String, Double> sourceScores,   // 各路原始分数
        org.springframework.ai.document.Document document,  // 文档内容
        String bestSourcePath               // 最佳匹配来源路径
    ) {}

    private record DocumentWrapper(
        org.springframework.ai.document.Document document,
        String path
    ) {}
}
