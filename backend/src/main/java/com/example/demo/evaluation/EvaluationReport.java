package com.example.demo.evaluation;

import java.util.List;

/**
 * 评估报告
 */
public class EvaluationReport {
    
    /** 平均检索 Precision */
    private double avgPrecision;
    
    /** 平均检索 Recall */
    private double avgRecall;
    
    /** 平均检索 MRR */
    private double avgMrr;
    
    /** 平均忠实度 */
    private double avgFaithfulness;
    
    /** 平均答案相关性 */
    private double avgAnswerRelevance;
    
    /** 平均答案正确性 */
    private double avgAnswerCorrectness;
    
    /** RAGAS 综合得分 */
    private double ragasScore;
    
    /** 评估用例数 */
    private int totalCases;
    
    /** 各维度得分 */
    private List<QuestionMetrics> questionMetrics;
    
    /** 最差的案例（得分最低） */
    private List<QuestionMetrics> worstCases;
    
    /** 评估时间戳 */
    private long timestamp;

    public EvaluationReport() {
        this.timestamp = System.currentTimeMillis();
    }

    public double getAvgPrecision() { return avgPrecision; }
    public void setAvgPrecision(double avgPrecision) { this.avgPrecision = avgPrecision; }

    public double getAvgRecall() { return avgRecall; }
    public void setAvgRecall(double avgRecall) { this.avgRecall = avgRecall; }

    public double getAvgMrr() { return avgMrr; }
    public void setAvgMrr(double avgMrr) { this.avgMrr = avgMrr; }

    public double getAvgFaithfulness() { return avgFaithfulness; }
    public void setAvgFaithfulness(double avgFaithfulness) { this.avgFaithfulness = avgFaithfulness; }

    public double getAvgAnswerRelevance() { return avgAnswerRelevance; }
    public void setAvgAnswerRelevance(double avgAnswerRelevance) { this.avgAnswerRelevance = avgAnswerRelevance; }

    public double getAvgAnswerCorrectness() { return avgAnswerCorrectness; }
    public void setAvgAnswerCorrectness(double avgAnswerCorrectness) { this.avgAnswerCorrectness = avgAnswerCorrectness; }

    public double getRagasScore() { return ragasScore; }
    public void setRagasScore(double ragasScore) { this.ragasScore = ragasScore; }

    public int getTotalCases() { return totalCases; }
    public void setTotalCases(int totalCases) { this.totalCases = totalCases; }

    public List<QuestionMetrics> getQuestionMetrics() { return questionMetrics; }
    public void setQuestionMetrics(List<QuestionMetrics> questionMetrics) { this.questionMetrics = questionMetrics; }

    public List<QuestionMetrics> getWorstCases() { return worstCases; }
    public void setWorstCases(List<QuestionMetrics> worstCases) { this.worstCases = worstCases; }

    public long getTimestamp() { return timestamp; }
    public void setTimestamp(long timestamp) { this.timestamp = timestamp; }
}
