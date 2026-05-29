package com.example.demo.evaluation;

import java.util.List;

/**
 * 单个问题的评估指标
 */
public class QuestionMetrics {
    
    private String query;
    
    /** 检索指标 */
    private RetrievalMetrics retrievalMetrics;
    
    /** 答案忠实度（0-1，1=完全忠实，无幻觉） */
    private double faithfulness;
    
    /** 答案相关性（0-1，1=完全相关） */
    private double answerRelevance;
    
    /** 答案正确性（0-1，1=完全正确） */
    private double answerCorrectness;
    
    /** 召回的文档内容 */
    private List<String> retrievedContexts;
    
    /** RAG 系统生成的回答 */
    private String generatedAnswer;
    
    public QuestionMetrics() {}

    public QuestionMetrics(String query, RetrievalMetrics retrievalMetrics, 
                           double faithfulness, double answerRelevance, double answerCorrectness,
                           List<String> retrievedContexts, String generatedAnswer) {
        this.query = query;
        this.retrievalMetrics = retrievalMetrics;
        this.faithfulness = faithfulness;
        this.answerRelevance = answerRelevance;
        this.answerCorrectness = answerCorrectness;
        this.retrievedContexts = retrievedContexts;
        this.generatedAnswer = generatedAnswer;
    }

    public String getQuery() { return query; }
    public void setQuery(String query) { this.query = query; }
    
    public RetrievalMetrics getRetrievalMetrics() { return retrievalMetrics; }
    public void setRetrievalMetrics(RetrievalMetrics retrievalMetrics) { this.retrievalMetrics = retrievalMetrics; }
    
    public double getFaithfulness() { return faithfulness; }
    public void setFaithfulness(double faithfulness) { this.faithfulness = faithfulness; }
    
    public double getAnswerRelevance() { return answerRelevance; }
    public void setAnswerRelevance(double answerRelevance) { this.answerRelevance = answerRelevance; }
    
    public double getAnswerCorrectness() { return answerCorrectness; }
    public void setAnswerCorrectness(double answerCorrectness) { this.answerCorrectness = answerCorrectness; }
    
    public List<String> getRetrievedContexts() { return retrievedContexts; }
    public void setRetrievedContexts(List<String> retrievedContexts) { this.retrievedContexts = retrievedContexts; }
    
    public String getGeneratedAnswer() { return generatedAnswer; }
    public void setGeneratedAnswer(String generatedAnswer) { this.generatedAnswer = generatedAnswer; }
    
    /** RAGAS 综合得分（检索和生成的综合评估） */
    public double getRagasScore() {
        double avgRetrieval = (retrievalMetrics.precision() + retrievalMetrics.recall()) / 2.0;
        return (avgRetrieval + faithfulness + answerRelevance) / 3.0;
    }
}
