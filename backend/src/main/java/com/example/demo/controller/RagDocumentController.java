package com.example.demo.controller;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.gson.JsonObject;
import io.milvus.client.MilvusServiceClient;
import io.milvus.param.R;
import io.milvus.param.collection.DescribeCollectionParam;
import io.milvus.param.dml.QueryParam;
import io.milvus.param.dml.DeleteParam;
import io.milvus.response.QueryResultsWrapper;
import org.springframework.ai.document.Document;
import org.springframework.ai.reader.TextReader;
import org.springframework.ai.reader.pdf.PagePdfDocumentReader;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 文档管理接口
 * 上传/列表/删除 向量库中的文档
 */
@RestController
@RequestMapping("/rag")
public class RagDocumentController {

    private final VectorStore vectorStore;
    private final MilvusServiceClient milvusClient;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Value("${spring.ai.vectorstore.milvus.collection-name:vector_store}")
    private String collectionName;

    public RagDocumentController(
            @Qualifier("vectorStore") VectorStore vectorStore,
            MilvusServiceClient milvusClient) {
        this.vectorStore = vectorStore;
        this.milvusClient = milvusClient;
    }

    @PostMapping("/upload")
    public Map<String, Object> uploadDocument(@RequestParam("file") MultipartFile file) throws IOException {
        Map<String, Object> result = new HashMap<>();
        String originalFilename = file.getOriginalFilename();
        if (originalFilename == null) {
            result.put("error", "文件名不能为空");
            return result;
        }

        Path tempDir = Files.createTempDirectory("rag-upload");
        File tempFile = tempDir.resolve(originalFilename).toFile();
        file.transferTo(tempFile);

        try {
            List<Document> documents;
            String lowerName = originalFilename.toLowerCase();

            if (lowerName.endsWith(".pdf")) {
                var pdfReader = new PagePdfDocumentReader(new FileSystemResource(tempFile));
                documents = pdfReader.get();
            } else if (lowerName.endsWith(".txt") || lowerName.endsWith(".md")) {
                var textReader = new TextReader(new FileSystemResource(tempFile));
                documents = textReader.get();
            } else {
                result.put("error", "不支持的文件格式，请上传 PDF/TXT/MD 文件");
                return result;
            }

            if (documents.isEmpty()) {
                result.put("error", "文档内容为空");
                return result;
            }

            var splitter = new TokenTextSplitter(800, 100, 5, 10000, true);
            List<Document> splitDocs = splitter.apply(documents);

            if (splitDocs.isEmpty()) {
                result.put("error", "文档分块后为空");
                return result;
            }

            splitDocs.forEach(doc -> doc.getMetadata().put("source", originalFilename));
            vectorStore.add(splitDocs);

            result.put("filename", originalFilename);
            result.put("totalDocuments", documents.size());
            result.put("totalChunks", splitDocs.size());
            result.put("status", "文档已加载并分块存储到向量数据库");
        } catch (Exception e) {
            result.put("error", e.getMessage());
            result.put("exception", e.getClass().getSimpleName());
            if (e.getCause() != null) {
                result.put("cause", e.getCause().getMessage());
            }
        } finally {
            tempFile.delete();
        }

        return result;
    }

    /**
     * 列出向量库中所有文档（按 source 分组）
     */
    @GetMapping("/documents")
    public Map<String, Object> listDocuments() {
        Map<String, Object> result = new HashMap<>();
        try {
            // 检查 collection 是否存在
            try {
                R<io.milvus.grpc.DescribeCollectionResponse> descResp = milvusClient.describeCollection(
                        DescribeCollectionParam.newBuilder().withCollectionName(collectionName).build());
                if (descResp.getStatus() != R.Status.Success.getCode()) {
                    result.put("documents", Collections.emptyList());
                    result.put("total", 0);
                    return result;
                }
            } catch (Exception e) {
                result.put("documents", Collections.emptyList());
                result.put("total", 0);
                return result;
            }

            // 查询所有文档的 metadata
            QueryParam queryParam = QueryParam.newBuilder()
                    .withCollectionName(collectionName)
                    .withExpr("doc_id != \"\"")
                    .withOutFields(Arrays.asList("doc_id", "metadata"))
                    .withLimit(16384L)
                    .build();

            R<io.milvus.grpc.QueryResults> queryResp = milvusClient.query(queryParam);
            if (queryResp.getStatus() != R.Status.Success.getCode()) {
                result.put("error", "查询失败: " + queryResp.getMessage());
                return result;
            }

            if (queryResp.getData() == null) {
                result.put("documents", Collections.emptyList());
                result.put("total", 0);
                return result;
            }

            QueryResultsWrapper wrapper = new QueryResultsWrapper(queryResp.getData());
            List<QueryResultsWrapper.RowRecord> records = wrapper.getRowRecords();
            if (records == null) records = Collections.emptyList();

            // 按 source 分组统计 + 收集示例 ID
            Map<String, Integer> sourceChunkCount = new LinkedHashMap<>();
            Map<String, List<String>> sourceSampleIds = new LinkedHashMap<>();
            for (QueryResultsWrapper.RowRecord record : records) {
                Object metadataObj = record.get("metadata");
                String source = "未知";
                try {
                    Map<String, Object> metadata = parseMetadata(metadataObj);
                    source = String.valueOf(metadata.getOrDefault("source", "未知"));
                } catch (Exception e) {
                    // 解析失败，用默认值
                }
                sourceChunkCount.merge(source, 1, Integer::sum);
                // 收集该文件的前3个 ID 作为示例
                sourceSampleIds.computeIfAbsent(source, k -> new ArrayList<>());
                if (sourceSampleIds.get(source).size() < 3) {
                    Object docIdObj = record.get("doc_id");
                    if (docIdObj != null) {
                        sourceSampleIds.get(source).add(String.valueOf(docIdObj));
                    }
                }
            }

            List<Map<String, Object>> documents = sourceChunkCount.entrySet().stream()
                    .map(entry -> {
                        Map<String, Object> doc = new HashMap<>();
                        doc.put("source", entry.getKey());
                        doc.put("chunkCount", entry.getValue());
                        doc.put("sampleIds", sourceSampleIds.getOrDefault(entry.getKey(), Collections.emptyList()));
                        return doc;
                    })
                    .sorted((a, b) -> ((Integer) b.get("chunkCount")) - ((Integer) a.get("chunkCount")))
                    .collect(Collectors.toList());

            result.put("documents", documents);
            result.put("total", documents.size());
        } catch (Exception e) {
            result.put("error", e.getMessage());
            result.put("exception", e.getClass().getSimpleName());
            if (e.getCause() != null) {
                result.put("cause", e.getCause().getMessage());
            }
        }
        return result;
    }

    /**
     * 删除向量库中指定 source 的所有文档块
     */
    @DeleteMapping("/documents")
    public Map<String, Object> deleteDocument(@RequestParam("source") String source) {
        Map<String, Object> result = new HashMap<>();
        try {
            String filterExpr = "metadata[\"source\"] == \"" + source + "\"";
            DeleteParam deleteParam = DeleteParam.newBuilder()
                    .withCollectionName(collectionName)
                    .withExpr(filterExpr)
                    .build();

            R<io.milvus.grpc.MutationResult> deleteResp = milvusClient.delete(deleteParam);
            if (deleteResp.getStatus() != R.Status.Success.getCode()) {
                result.put("error", "删除失败: " + deleteResp.getMessage());
            } else {
                result.put("status", "已删除文档: " + source);
            }
        } catch (Exception e) {
            result.put("error", e.getMessage());
            result.put("exception", e.getClass().getSimpleName());
        }
        return result;
    }

    /**
     * 解析 Milvus 返回的 metadata 字段
     * Milvus v1 SDK 返回 JSON 字段为 com.google.gson.JsonObject
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> parseMetadata(Object metadataObj) throws IOException {
        if (metadataObj instanceof Map) {
            return (Map<String, Object>) metadataObj;
        } else if (metadataObj instanceof String) {
            return objectMapper.readValue((String) metadataObj,
                    new TypeReference<Map<String, Object>>() {});
        } else if (metadataObj instanceof JsonObject) {
            // 直接从 JsonObject 提取字段，避免 toString() 的编码问题
            JsonObject jsonObj = (JsonObject) metadataObj;
            Map<String, Object> map = new HashMap<>();
            for (Map.Entry<String, com.google.gson.JsonElement> entry : jsonObj.entrySet()) {
                com.google.gson.JsonElement val = entry.getValue();
                if (val.isJsonPrimitive()) {
                    map.put(entry.getKey(), val.getAsString());
                } else if (val.isJsonNull()) {
                    map.put(entry.getKey(), null);
                } else {
                    map.put(entry.getKey(), val.toString());
                }
            }
            return map;
        }
        return Collections.emptyMap();
    }
}
