package com.example.demo.evaluation;

/**
 * 检索评估指标
 */
public record RetrievalMetrics(
    /** Precision@K：召回的文档中有多少是相关的 */
    double precision,
    
    /** Recall@K：有多少相关文档被召回 */
    double recall,
    
    /** MRR：第一个相关文档的平均排名倒数 */
    double mrr
) {
    public static RetrievalMetrics empty() {
        return new RetrievalMetrics(0.0, 0.0, 0.0);
    }
}
