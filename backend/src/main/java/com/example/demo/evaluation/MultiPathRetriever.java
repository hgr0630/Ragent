package com.example.demo.evaluation;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.stream.Collectors;

/**
 * 多路召回检索器
 * 支持：向量检索 + BM25关键词检索 双路召回
 */
@Service
public class MultiPathRetriever {

    private static final Logger log = LoggerFactory.getLogger(MultiPathRetriever.class);

    private final VectorStore vectorStore;

    /** BM25 索引：文档ID -> 分词后的token列表 */
    private final Map<String, List<String>> bm25Index = new HashMap<>();

    /** 文档ID -> Document 映射（用于BM25检索返回完整文档） */
    private final Map<String, Document> docMap = new HashMap<>();

    /** 文档总数（用于BM25 IDF计算） */
    private int totalDocs = 0;

    /** BM25参数 */
    private static final double K1 = 1.5;  // 词频饱和参数
    private static final double B = 0.75;  // 文档长度归一化参数

    @Autowired
    public MultiPathRetriever(VectorStore vectorStore) {
        this.vectorStore = vectorStore;
        // 懒加载：不在此处构建索引，首次检索时自动构建
    }

    /**
     * 确保BM25索引已构建
     */
    private synchronized void ensureIndexBuilt() {
        if (bm25Index.isEmpty() && !indexBuildAttempted) {
            indexBuildAttempted = true;
            buildBm25Index();
        }
    }

    private boolean indexBuildAttempted = false;

    /**
     * 构建BM25倒排索引
     * 从向量库加载所有文档，分词后建立索引
     */
    public void buildBm25Index() {
        log.info("开始构建BM25索引...");
        long start = System.currentTimeMillis();

        // 从向量库获取所有文档
        List<Document> allDocs;
        try {
            allDocs = vectorStore.similaritySearch(
                SearchRequest.builder()
                    .query("*")
                    .topK(10000)
                    .similarityThreshold(0.0)
                    .build()
            );
        } catch (Exception e) {
            log.warn("向量库不支持全局查询，使用空索引: {}", e.getMessage());
            return;
        }

        bm25Index.clear();
        docMap.clear();
        for (Document doc : allDocs) {
            // 简单中文分词：按标点、空格、中文字符分割
            List<String> tokens = tokenize(doc.getText());
            bm25Index.put(doc.getId(), tokens);
            docMap.put(doc.getId(), doc);
        }
        totalDocs = bm25Index.size();

        long cost = System.currentTimeMillis() - start;
        log.info("BM25索引构建完成，共 {} 篇文档，耗时 {}ms", totalDocs, cost);
    }

    /**
     * 执行多路召回
     * @param query 查询问题
     * @param topK 每路返回数量
     * @return 按路径分类的检索结果
     */
    public Map<String, List<ScoredDocument>> retrieve(String query, int topK) {
        Map<String, List<ScoredDocument>> results = new LinkedHashMap<>();

        // 路径1：向量语义检索（始终可用）
        List<ScoredDocument> vectorResults = vectorSearch(query, topK);
        results.put("vector", vectorResults);

        // 路径2：BM25关键词检索（可能不可用）
        try {
            ensureIndexBuilt();
            List<ScoredDocument> bm25Results = bm25Search(query, topK);
            results.put("bm25", bm25Results);
        } catch (Exception e) {
            log.warn("BM25检索失败，使用纯向量检索: {}", e.getMessage());
            results.put("bm25", Collections.emptyList());
        }

        return results;
    }

    /**
     * 向量语义检索
     */
    private List<ScoredDocument> vectorSearch(String query, int topK) {
        try {
            List<Document> docs = vectorStore.similaritySearch(
                SearchRequest.builder()
                    .query(query)
                    .topK(topK)
                    .build()
            );

            return docs.stream()
                .map(doc -> new ScoredDocument(doc, 1.0)) // 向量相似度由排序隐含
                .collect(Collectors.toList());
        } catch (Exception e) {
            log.error("向量检索失败: {}", e.getMessage());
            return Collections.emptyList();
        }
    }

    /**
     * BM25关键词检索
     * 实现简化版BM25算法
     */
    private List<ScoredDocument> bm25Search(String query, int topK) {
        if (bm25Index.isEmpty()) {
            return Collections.emptyList();
        }

        List<String> queryTokens = tokenize(query);
        if (queryTokens.isEmpty()) {
            return Collections.emptyList();
        }

        // 计算每个查询词的DF（文档频率）
        Map<String, Integer> dfMap = new HashMap<>();
        for (String token : queryTokens) {
            int df = 0;
            for (List<String> docTokens : bm25Index.values()) {
                if (docTokens.contains(token)) df++;
            }
            dfMap.put(token, df);
        }

        // 计算每个文档的BM25得分
        Map<String, Double> scores = new HashMap<>();

        for (Map.Entry<String, List<String>> entry : bm25Index.entrySet()) {
            String docId = entry.getKey();
            List<String> docTokens = entry.getValue();

            double score = 0.0;
            int docLen = docTokens.size();
            double avgDocLen = bm25Index.values().stream()
                .mapToInt(List::size)
                .average()
                .orElse(100.0);

            for (String token : queryTokens) {
                // TF：词在文档中的频率
                long tf = docTokens.stream().filter(t -> t.equals(token)).count();
                if (tf == 0) continue;

                int df = dfMap.getOrDefault(token, 0);
                if (df == 0) continue;

                // IDF
                double idf = Math.log(1.0 + (totalDocs - df + 0.5) / (df + 0.5));

                // BM25 TF组件
                double tfComponent = (tf * (K1 + 1)) / (tf + K1 * (1 - B + B * docLen / avgDocLen));

                score += idf * tfComponent;
            }

            if (score > 0) {
                scores.put(docId, score);
            }
        }

        // 按分数降序排列，取topK
        return scores.entrySet().stream()
            .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
            .limit(topK)
            .map(entry -> {
                Document existingDoc = docMap.get(entry.getKey());
                if (existingDoc != null) {
                    return new ScoredDocument(existingDoc, entry.getValue());
                }
                // fallback：用空内容创建
                return new ScoredDocument(new Document(entry.getKey()), entry.getValue());
            })
            .collect(Collectors.toList());
    }

    /**
     * 根据ID查找文档
     */
    public Document findDocumentById(String docId) {
        return docMap.get(docId);
    }

    /**
     * 简单中文分词
     * 支持中文按字/词分割，英文按空格分割，过滤停用词和标点
     */
    private List<String> tokenize(String text) {
        if (text == null || text.isBlank()) {
            return Collections.emptyList();
        }

        Set<String> stopWords = Set.of(
            "的", "了", "在", "是", "我", "有", "和", "就", "不", "人", "都",
            "一", "一个", "上", "也", "很", "到", "说", "要", "去", "你",
            "会", "着", "没有", "看", "好", "自己", "这", "他", "她", "它",
            "们", "那", "什么", "怎么", "如何", "为什么", "哪些", "哪个",
            "the", "a", "an", "is", "are", "was", "were", "be", "been",
            "being", "have", "has", "had", "do", "does", "did", "will",
            "would", "could", "should", "may", "might", "shall", "can",
            "of", "to", "in", "for", "on", "with", "at", "by", "from",
            "as", "into", "through", "during", "before", "after",
            "above", "below", "between", "out", "off", "over", "under",
            "again", "further", "then", "once"
        );

        List<String> tokens = new ArrayList<>();

        // 按非字母数字字符分割
        String[] parts = text.split("[\\s\\p{Punct}]+");

        for (String part : parts) {
            part = part.trim().toLowerCase();
            if (part.isEmpty() || stopWords.contains(part)) {
                continue;
            }

            // 中文按2-3gram切分（简化版bigram）
            if (isChinese(part)) {
                for (int i = 0; i < part.length(); i++) {
                    // 单字
                    String charStr = String.valueOf(part.charAt(i));
                    if (!stopWords.contains(charStr)) {
                        tokens.add(charStr);
                    }
                    // bigram
                    if (i < part.length() - 1) {
                        tokens.add(part.substring(i, i + 2));
                    }
                    // trigram
                    if (i < part.length() - 2) {
                        tokens.add(part.substring(i, i + 3));
                    }
                }
            } else {
                // 英文直接作为token
                if (part.length() > 1) {
                    tokens.add(part);
                }
            }
        }

        return tokens;
    }

    private boolean isChinese(String str) {
        return str.codePoints().anyMatch(cp ->
            cp >= 0x4E00 && cp <= 0x9FFF ||
            cp >= 0x3400 && cp <= 0x4DBF ||
            cp >= 0x20000 && cp <= 0x2A6DF
        );
    }

    /**
     * 带分数的文档包装类
     */
    public static class ScoredDocument {
        private final Document document;
        private final double score;

        public ScoredDocument(Document document, double score) {
            this.document = document;
            this.score = score;
        }

        public Document getDocument() { return document; }
        public double getScore() { return score; }
        public String getId() { return document.getId(); }
    }
}
