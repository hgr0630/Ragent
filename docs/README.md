<p align="center">
  <img src="PixPin_2026-06-29_17-42-32.png" alt="Ragent Banner" width="100%">
</p>

<p align="center">
  <a href="#features">Features</a> •
  <a href="#tech-stack">Tech Stack</a> •
  <a href="#architecture">Architecture</a> •
  <a href="#quick-start">Quick Start</a> •
  <a href="#project-structure">Structure</a> •
  <a href="#license">License</a>
</p>

---

# Ragent

> An AI Agent platform built with Spring AI, featuring multi-path RAG retrieval, self-reflective reasoning, and full-stack observability.

[![Java](https://img.shields.io/badge/Java-21-orange)](https://www.oracle.com/java/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.4.3-brightgreen)](https://spring.io/projects/spring-boot)
[![Vue](https://img.shields.io/badge/Vue-3.4-4FC08D?logo=vue.js)](https://vuejs.org/)
[![License](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

## Features

- **Multi-Model Chat** — Unified chat interface supporting DeepSeek and Bailian models
- **Agentic RAG** — Self-reflective retrieval with automatic query rewriting and multi-round optimization
- **Multi-Path Retrieval** — Dense + Sparse hybrid retrieval with RRF (Reciprocal Rank Fusion) re-ranking
- **MCP Integration** — Model Context Protocol client/server for extensible tool calling
- **LLM Observability** — End-to-end tracing with OpenTelemetry, LangFuse, Prometheus, and Grafana
- **Conversation Memory** — Token-budget-aware memory with automatic summarization and vector recall
- **RAG Evaluation** — Built-in evaluation framework with retrieval metrics (MRR, NDCG) and generation assessment
- **Built-in Tools** — Calculator, weather query, and web search capabilities

## Tech Stack

| Layer | Technology |
|-------|-----------|
| **Backend** | Java 21, Spring Boot 3.4.3, Spring AI 1.0.3 |
| **LLM** | DeepSeek (Chat), Bailian/Qwen (Embedding & Rerank) |
| **Vector Store** | Milvus 2.5 |
| **Knowledge Graph** | Neo4j 5.15 |
| **Cache & Memory** | Redis 7 |
| **Message Queue** | Kafka 3.8 (KRaft mode) |
| **Resilience** | Resilience4j (Circuit Breaker + Retry) |
| **Observability** | OpenTelemetry, LangFuse, Prometheus, Grafana |
| **Frontend** | Vue 3, Vite 5, Element Plus |
| **Container** | Docker, Docker Compose |

## Architecture

```
┌──────────────────────────────────────────────────────────┐
│                       Frontend                           │
│                 Vue 3 + Element Plus                     │
└──────────────────────┬───────────────────────────────────┘
                       │ HTTP/SSE
┌──────────────────────▼───────────────────────────────────┐
│                    Backend (Spring Boot)                  │
│  ┌─────────────┬──────────────┬──────────────────────┐   │
│  │ Controllers │   Services   │   Evaluation         │   │
│  │  Chat/RAG/  │  AgenticRAG  │  MultiPathRetriever  │   │
│  │  Session    │  Memory/MCP  │  RRF Fusion          │   │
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
User Query → Query Rewriting → Multi-Path Retrieval
                                   ├── Dense (Milvus)
                                   ├── Sparse (BM25)
                                   └── GraphRAG (Neo4j)
                                        ↓
                                   RRF Fusion
                                        ↓
                                   Reranker (Bailian)
                                        ↓
                                   Relevance Check
                                   ↙              ↘
                           Score ≥ 7          Score < 7
                        Generate Answer    Refine Query & Retry
```

## Quick Start

### Prerequisites

- Java 21+
- Maven 3.8+
- Node.js 18+
- Docker & Docker Compose

### 1. Clone & Configure

```bash
git clone https://github.com/your-org/ragent.git
cd ragent

# Copy and edit environment variables
cp .env.example .env
# Edit .env with your API keys
```

### 2. Start Infrastructure

```bash
docker-compose up -d
```

This starts: Redis, Milvus (with etcd + MinIO), Neo4j, Kafka, Prometheus, Grafana, LangFuse, and OpenTelemetry Collector.

### 3. Start Backend

```bash
cd backend
mvn spring-boot:run
```

Backend listens on `http://localhost:8088`.

### 4. Start Frontend

```bash
cd frontend
npm install
npm run dev
```

Frontend listens on `http://localhost:5173`.

### 5. Access Services

| Service | URL | Default Credentials |
|---------|-----|---------------------|
| **Frontend** | http://localhost:5173 | — |
| **Grafana** | http://localhost:3000 | admin / admin123 |
| **LangFuse** | http://localhost:3100 | — |
| **Prometheus** | http://localhost:9090 | — |


## API Overview

### Chat & RAG

| Endpoint | Method | Description |
|----------|--------|-------------|
| `/api/chat/stream` | POST | Streaming chat with context |
| `/rag/chat/stream` | POST | Streaming RAG chat |
| `/rag/documents/upload` | POST | Upload documents to vector store |
| `/rag/evaluate` | POST | Run RAG evaluation |

### Session & Memory

| Endpoint | Method | Description |
|----------|--------|-------------|
| `/api/sessions` | GET | List active sessions |
| `/api/sessions/{id}` | DELETE | Clear a session |

### MCP (Model Context Protocol)

| Endpoint | Method | Description |
|----------|--------|-------------|
| `/mcp/sse` | GET | MCP Server SSE endpoint |
| `/mcp/tools` | GET | List available MCP tools |

## Project Structure

```
ragent/
├── backend/                          # Java Spring Boot Backend
│   ├── pom.xml                       # Maven build configuration
│   ├── src/main/java/com/example/demo/
│   │   ├── controller/               # REST API controllers
│   │   │   ├── ChatController.java           # Chat endpoint
│   │   │   ├── RagChatController.java        # RAG chat endpoint
│   │   │   ├── RagDocumentController.java    # Document management
│   │   │   ├── SessionController.java        # Session management
│   │   │   └── UnifiedChatController.java    # Unified chat API
│   │   ├── service/                  # Business logic layer
│   │   │   ├── AgenticRagService.java        # Self-reflective RAG
│   │   │   ├── ChatMemoryService.java        # Conversation memory
│   │   │   ├── RerankService.java            # Reranking service
│   │   │   ├── VectorMemoryService.java      # Vector memory
│   │   │   └── LlmObservabilityService.java  # LLM observability
│   │   ├── config/                   # Configuration classes
│   │   │   ├── VectorMemoryConfig.java       # Vector memory config
│   │   │   ├── McpToolConfig.java            # MCP tools config
│   │   │   ├── RateLimitInterceptor.java     # Rate limiting
│   │   │   └── WebMvcConfig.java             # Web MVC config
│   │   ├── tools/                    # Built-in AI tools
│   │   │   ├── CalculatorTool.java
│   │   │   ├── WeatherTool.java
│   │   │   └── SearchTool.java
│   │   └── evaluation/               # RAG evaluation framework
│   │       ├── RAGEvaluator.java             # Main evaluator
│   │       ├── MultiPathRetriever.java       # Multi-path retrieval
│   │       ├── RetrievalEvaluator.java       # Retrieval metrics
│   │       ├── GenerationEvaluator.java      # Generation metrics
│   │       └── RRFFusion.java                # RRF fusion algorithm
│   ├── src/main/resources/
│   │   ├── application.yml           # Application configuration
│   │   └── rag-test-dataset.json     # Test dataset for evaluation
│   └── graphrag-agent/               # Python GraphRAG Agent
│       ├── main.py
│       ├── config.py
│       ├── requirements.txt
│       └── agents/                   # GraphRAG processing agents
├── frontend/                         # Vue.js Frontend
│   ├── src/
│   │   ├── App.vue                   # Root component
│   │   ├── main.js                   # Entry point
│   │   ├── style.css                 # Global styles
│   │   └── theme.css                 # Element Plus theme
│   ├── index.html
│   ├── package.json
│   └── vite.config.js                # Vite configuration
├── docs/                             # Documentation
│   ├── README.md
│   └── PixPin_2026-06-29_17-42-32.png
├── docker-compose.yml                # Docker Compose orchestration
├── prometheus.yml                    # Prometheus configuration
├── otel-collector-config.yml         # OpenTelemetry configuration
├── .env.example                      # Environment variables template
└── .gitignore
```

## Configuration

Key environment variables (set in `.env`):

```bash
# LLM API Keys
DEEPSEEK_API_KEY=sk-your-key-here
BAILIAN_API_KEY=sk-your-key-here
TAVILY_API_KEY=tvly-your-key-here

# Redis
REDIS_HOST=localhost
REDIS_PORT=6379
REDIS_PASSWORD=redis123

# LangFuse
LANGFUSE_PUBLIC_KEY=pk-lf-your-key
LANGFUSE_SECRET_KEY=sk-lf-your-key
```

## Observability

Ragent provides end-to-end observability for LLM operations:

- **OpenTelemetry** — Distributed tracing of chat requests through the entire pipeline
- **LangFuse** — LLM-specific observability (token usage, latency, cost tracking)
- **Prometheus + Grafana** — System metrics, API performance, and custom RAG metrics
- **Spring Actuator** — Health checks at `/actuator/health`

## RAG Evaluation

The built-in evaluation framework measures RAG quality:

```bash
# Upload test dataset
curl -X POST http://localhost:8088/rag/documents/upload \
  -F "file=@src/main/resources/rag-test-dataset.json"

# Run evaluation
curl http://localhost:8088/rag/evaluate
```

Metrics include MRR, NDCG, Precision@K, Recall@K for retrieval, and BLEU/ROUGE scores for generation.

## License

MIT License

---

<p align="center">
  Made with Spring AI + Vue.js
</p>
