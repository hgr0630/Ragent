package com.example.demo.evaluation;

import java.util.List;

/**
 * RAG 评估测试用例
 */
public class TestCase {
    
    /** 测试问题 */
    private String query;
    
    /** 标准答案（ground truth） */
    private String groundTruth;
    
    /** 期望被召回的相关文档 ID（人工标注） */
    private List<String> relevantDocIds;
    
    /** 问题类别 */
    private String category;
    
    public TestCase() {}
    
    public TestCase(String query, String groundTruth, List<String> relevantDocIds, String category) {
        this.query = query;
        this.groundTruth = groundTruth;
        this.relevantDocIds = relevantDocIds;
        this.category = category;
    }

    public String getQuery() { return query; }
    public void setQuery(String query) { this.query = query; }
    
    public String getGroundTruth() { return groundTruth; }
    public void setGroundTruth(String groundTruth) { this.groundTruth = groundTruth; }
    
    public List<String> getRelevantDocIds() { return relevantDocIds; }
    public void setRelevantDocIds(List<String> relevantDocIds) { this.relevantDocIds = relevantDocIds; }
    
    public String getCategory() { return category; }
    public void setCategory(String category) { this.category = category; }
}
