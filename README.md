<p align="center">
  <img src="docs/PixPin_2026-06-29_17-42-32.png" alt="Ragent Banner" width="100%">
</p>

<h1 align="center">Ragent</h1>
<p align="center">
  <strong>An AI Agent Platform with Multi-Path RAG, Self-Reflective Reasoning, and Full-Stack Observability</strong>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Java-21-orange" alt="Java 21">
  <img src="https://img.shields.io/badge/Spring%20Boot-3.4.3-brightgreen" alt="Spring Boot 3.4.3">
  <img src="https://img.shields.io/badge/Spring%20AI-1.0.3-blue" alt="Spring AI 1.0.3">
  <img src="https://img.shields.io/badge/Vue-3.4-4FC08D?logo=vue.js" alt="Vue 3.4">
  <img src="https://img.shields.io/badge/License-MIT-blue.svg" alt="MIT License">
</p>

---

## Table of Contents

- [Features](#features)
- [Tech Stack](#tech-stack)
- [Architecture](#architecture)
- [Quick Start](#quick-start)
- [API Reference](#api-reference)
- [Project Structure](#project-structure)
- [Configuration](#configuration)
- [RAG Evaluation](#rag-evaluation)
- [License](#license)

---

## Features

| Category | Capability |
|----------|------------|
| **Multi-Model Chat** | Unified chat interface supporting DeepSeek (generation) and Bailian/Qwen (embedding & rerank) |
| **Agentic RAG** | Self-reflective retrieval with automatic query rewriting and iterative relevance optimization |
| **Multi-Path Retrieval** | Dense (Milvus) + Sparse (BM25) hybrid retrieval with RRF fusion |
| **GraphRAG** | Knowledge graph-based retrieval via Neo4j for relationship-aware context |
| **Conversation Memory** | Token-budget-aware memory with automatic summarization and vector-based recall |
| **Built-in Tools** | Calculator, weather query, and web search provided via MCP tool framework |
| **RAG Evaluation** | Built-in evaluation framework with retrieval metrics (MRR, NDCG, Precision/Recall@K) and generation metrics (BLEU, ROUGE) |
| **LLM Observability** | End-to-end tracing with OpenTelemetry, LangFuse, Prometheus, and Grafana |
| **MCP Integration** | Model Context Protocol client/server for extensible tool calling |
| **Resilience** | Circuit breaker and retry mechanisms via Resilience4j |

---

## Tech Stack

| Layer | Technology |
|-------|-----------|
| **Backend Framework** | Java 21, Spring Boot 3.4.3, Spring AI 1.0.3 |
| **LLM Generation** | DeepSeek API (OpenAI-compatible, `deepseek-v4-flash`) |
| **LLM Embedding** | Bailian/Qwen `text-embedding-v3` (1024 dims) |
| **LLM Reranker** | Bailian `qwen3-rerank` |
| **Vector Store** | Milvus 2.5 |
| **Knowledge Graph** | Neo4j 5.15 |
| **Cache & Session** | Redis 7 |
| **Message Queue** | Kafka 3.8 (KRaft mode) |
| **Resilience** | Resilience4j (Circuit Breaker + Retry) |
| **Observability** | OpenTelemetry, LangFuse, Prometheus, Grafana, Spring Actuator |
| **Frontend** | Vue 3.4, Vite 5, Element Plus 2.7 |
| **Containerization** | Docker, Docker Compose |

---

## Architecture

```
┌──────────────────────────────────────────────────────────┐
│                       Frontend                           │
│                 Vue 3 + Element Plus                     │
└──────────────────────┬───────────────────────────────────┘
                       │ HTTP / SSE
┌──────────────────────▼───────────────────────────────────┐
│                    Backend (Spring Boot :8088)            │
│  ┌─────────────┬──────────────┬──────────────────────┐   │
│  │ Controllers │   Services   │   Evaluation         │   │
│  │ Chat/RAG/   │ AgenticRAG   │ MultiPathRetriever   │   │
│  │ Session/MCP │ Memory/MCP   │ RRF Fusion           │   │
│  └─────────────┴──────────────┴──────────────────────┘   │
└───┬──────┬───────┬────────┬────────┬─────────────────────┘
    │      │       │        │        │
┌───▼──┐ ┌─▼──┐ ┌─▼──┐ ┌──▼──┐ ┌──▼──────────┐
│Milvus│ │Redis│ │Kafka│ │Neo4j│ │Observability │
│Vector│ │Cache│ │Queue│ │Graph│ │OTel+LangFuse │
└──────┘ └────┘ └────┘ └─────┘ └──────────────┘
```

### RAG Pipeline

```
User Query
    │
    ▼
Query Rewriting
    │
    ▼
Multi-Path Retrieval ──┬── Dense (Milvus vector search)
                       ├── Sparse (BM25 keyword search)
                       └── Graph (Neo4j knowledge graph)
    │
    ▼
RRF Fusion (Reciprocal Rank Fusion)
    │
    ▼
Bailian Reranker (qwen3-rerank)
    │
    ▼
Relevance Check ──┬── Score ≥ 7 → Generate Answer
                  └── Score < 7 → Refine Query & Retry (max 3 iterations)
```

---

## Quick Start

### Prerequisites

- **Java** 21+
- **Maven** 3.8+
- **Node.js** 18+
- **Docker** & Docker Compose

### 1. Clone & Configure

```bash
git clone https://github.com/your-org/ragent.git
cd ragent

# Create environment file from template
cp .env.example .env
# Edit .env and fill in your API keys
```

### 2. Start Infrastructure

```bash
docker compose up -d
```

This launches all required services: Redis, Milvus (etcd + MinIO), Neo4j, Kafka, Prometheus, Grafana, LangFuse, and OpenTelemetry Collector.

### 3. Start Backend

```bash
cd backend
mvn spring-boot:run
```

Backend is available at `http://localhost:8088`.

### 4. Start Frontend

```bash
cd frontend
npm install
npm run dev
```

Frontend is available at `http://localhost:5173`.

### 5. Access Services

| Service | URL | Default Credentials |
|---------|-----|---------------------|
| **Frontend** | http://localhost:5173 | — |
| **Backend API** | http://localhost:8088 | — |
| **Grafana** | http://localhost:3000 | admin / admin123 |
| **LangFuse** | http://localhost:3100 | — |
| **Prometheus** | http://localhost:9090 | — |
| **Neo4j** | http://localhost:7474 | neo4j / graphrag123 |
| **MinIO Console** | http://localhost:9001 | minioadmin / minioadmin |

---

## API Reference

### Chat & RAG

| Endpoint | Method | Description |
|----------|--------|-------------|
| `/api/chat/stream` | POST | Streaming chat with optional memory |
| `/api/unified/chat` | POST | Unified chat endpoint |
| `/rag/chat/stream` | POST | Streaming RAG chat with vector retrieval |
| `/rag/documents/upload` | POST | Upload documents to the vector store |
| `/rag/evaluate` | POST | Run RAG evaluation suite |

### Session Management

| Endpoint | Method | Description |
|----------|--------|-------------|
| `/api/sessions` | GET | List active chat sessions |
| `/api/sessions/{id}` | DELETE | Delete a session and its memory |

### MCP (Model Context Protocol)

| Endpoint | Method | Description |
|----------|--------|-------------|
| `/mcp/sse` | GET | MCP Server SSE connection |
| `/mcp/tools` | GET | List available MCP tools |
| `/mcp/demo` | GET | MCP demo endpoint |

---

## Project Structure

```
ragent/
├── backend/                          # Spring Boot Backend
│   ├── pom.xml                       # Maven build config
│   └── src/main/
│       ├── java/com/example/demo/
│       │   ├── DemoApplication.java         # Entry point
│       │   ├── controller/                  # REST controllers
│       │   │   ├── ChatController.java      # Streaming chat
│       │   │   ├── RagChatController.java   # RAG chat
│       │   │   ├── RagDocumentController.java   # Document management
│       │   │   ├── SessionController.java   # Session management
│       │   │   ├── UnifiedChatController.java   # Unified chat
│       │   │   ├── McpDemoController.java   # MCP demo
│       │   │   └── EvaluationController.java    # RAG evaluation
│       │   ├── service/                     # Business logic
│       │   │   ├── AgenticRagService.java   # Self-reflective RAG
│       │   │   ├── ChatMemoryService.java   # Memory management
│       │   │   ├── RerankService.java       # Reranking
│       │   │   ├── VectorMemoryService.java # Vector memory
│       │   │   ├── RagCacheService.java     # RAG caching
│       │   │   └── LlmObservabilityService.java # Observability
│       │   ├── config/                      # Configuration
│       │   │   ├── McpToolConfig.java       # MCP tool registration
│       │   │   ├── VectorMemoryConfig.java  # Vector memory config
│       │   │   ├── RateLimitInterceptor.java    # Rate limiting
│       │   │   ├── GlobalExceptionHandler.java  # Error handling
│       │   │   ├── HttpLoggingConfig.java   # Request logging
│       │   │   └── WebMvcConfig.java        # Web config
│       │   ├── tools/                       # Built-in tools
│       │   │   ├── CalculatorTool.java
│       │   │   ├── WeatherTool.java
│       │   │   └── SearchTool.java
│       │   └── evaluation/                  # Evaluation framework
│       │       ├── RAGEvaluator.java        # Main evaluator
│       │       ├── MultiPathRetriever.java  # Multi-path retrieval
│       │       ├── RetrievalEvaluator.java  # Retrieval metrics
│       │       ├── GenerationEvaluator.java # Generation metrics
│       │       ├── ComparisonEvaluator.java # A/B comparison
│       │       ├── RRFFusion.java           # RRF algorithm
│       │       ├── Reranker.java            # Reranking logic
│       │       ├── EvaluationReport.java    # Report model
│       │       ├── RetentionMetrics.java    # Retrieval metrics model
│       │       ├── QuestionMetrics.java     # Per-question metrics
│       │       └── TestCase.java            # Test case model
│       └── resources/
│           ├── application.yml              # App configuration
│           └── rag-test-dataset.json        # Evaluation test data
├── frontend/                          # Vue 3 Frontend
│   ├── index.html
│   ├── package.json
│   ├── vite.config.js
│   └── src/
│       ├── main.js
│       ├── App.vue
│       ├── style.css
│       └── theme.css
├── docs/                              # Documentation & assets
├── docker-compose.yml                 # Infrastructure orchestration
├── prometheus.yml                     # Prometheus config
├── otel-collector-config.yml          # OpenTelemetry config
├── .env.example                       # Environment template
└── .gitignore
```

---

## Configuration

Set these environment variables in your `.env` file (copy from `.env.example`):

```bash
# LLM API Keys
DEEPSEEK_API_KEY=sk-your-deepseek-key       # DeepSeek chat model
BAILIAN_API_KEY=sk-your-bailian-key         # Bailian embedding + reranker
TAVILY_API_KEY=tvly-your-tavily-key         # Web search

# Redis
REDIS_HOST=localhost
REDIS_PORT=6379
REDIS_PASSWORD=redis123

# LangFuse (LLM observability)
LANGFUSE_PUBLIC_KEY=pk-lf-placeholder
LANGFUSE_SECRET_KEY=sk-lf-placeholder
LANGFUSE_NEXTAUTH_SECRET=my-secret-change-me
LANGFUSE_SALT=my-salt-change-me
```

Key application settings in `application.yml`:

| Setting | Default | Description |
|---------|---------|-------------|
| `agentic.rag.max-iterations` | 3 | Max query refinement rounds |
| `agentic.rag.relevance-threshold` | 7 | Min relevance score (0-10) |
| `agentic.rag.top-k` | 5 | Documents per retrieval round |
| `chat.memory.max-context-tokens` | 6000 | Total context token budget |
| `chat.memory.compress-threshold` | 0.8 | Trigger summarization at 80% usage |
| `server.port` | 8088 | Backend server port |

---

## RAG Evaluation

The built-in evaluation framework supports both retrieval and generation quality assessment.

### Running Evaluation

```bash
# 1. Upload test dataset
curl -X POST http://localhost:8088/rag/documents/upload \
  -F "file=@backend/src/main/resources/rag-test-dataset.json"

# 2. Run evaluation
curl http://localhost:8088/rag/evaluate
```

### Metrics

**Retrieval**: MRR, NDCG, Precision@K, Recall@K
**Generation**: BLEU, ROUGE scores

### Evaluation Endpoints

| Endpoint | Method | Description |
|----------|--------|-------------|
| `/rag/evaluate` | POST | Run full evaluation |
| `/rag/evaluate/compare` | POST | A/B comparison mode |
| `/rag/evaluate/report` | GET | View latest report |

---

## License

[MIT License](LICENSE)

---

<p align="center">
  Built with Spring AI & Vue.js
</p>
