<template>
  <div class="app-container" :class="{ 'dark-mode': isDark }">
    <!-- 左侧边栏 -->
    <aside class="sidebar" :class="{ collapsed: sidebarCollapsed }">
      <div class="sidebar-header">
        <div class="logo" @click="goHome">
          <div class="logo-icon">R</div>
          <span class="logo-text">Ragent</span>
        </div>
        <button class="menu-btn" @click="sidebarCollapsed = !sidebarCollapsed">
          <el-icon><Fold /></el-icon>
        </button>
      </div>

      <button class="new-chat-btn" @click="startNewChat">
        <el-icon><Plus /></el-icon>
        新建对话
      </button>

      <nav class="sidebar-nav">
        <div class="nav-item" :class="{ active: currentView === 'chat' }" @click="handleNavClick('chat')">
          <el-icon><ChatDotSquare /></el-icon>
          <span>对话</span>
        </div>
        <div class="nav-item" :class="{ active: currentView === 'workflow' }" @click="handleNavClick('workflow')">
          <el-icon><CollectionTag /></el-icon>
          <span>任务工作流</span>
        </div>
        <div class="nav-item" :class="{ active: currentView === 'knowledge' }" @click="handleNavClick('knowledge')">
          <el-icon><SetUp /></el-icon>
          <span>知识库管理</span>
        </div>
        <div class="nav-item" @click="toggleDarkMode">
          <el-icon><Moon /></el-icon>
          <span>深色模式</span>
        </div>
        <div class="nav-item" @click="handleExit">
          <el-icon><SwitchButton /></el-icon>
          <span>退出</span>
        </div>
      </nav>

      <div class="history-section">
        <div class="history-title">历史记录</div>
        <div class="history-list" v-if="chatSessions.length > 0">
          <div
            v-for="sess in chatSessions"
            :key="sess.id"
            class="history-item"
            :class="{ active: sessionId === sess.id }"
            @click="switchSession(sess.id)"
          >
            <el-icon><ChatDotSquare /></el-icon>
            <span class="history-label">{{ sess.title }}</span>
            <button class="delete-btn" @click.stop="deleteSession(sess.id)">
              <el-icon><Close /></el-icon>
            </button>
          </div>
        </div>
        <div class="history-empty" v-else>暂无对话记录</div>
      </div>
    </aside>

    <!-- 主内容区 -->
    <main class="main-content">
      <!-- 聊天模式 -->
      <template v-if="currentView === 'chat'">
        <div class="chat-header" v-if="isChatting">
          <div class="chat-header-left">
            <span class="session-badge">{{ currentSessionTitle }}</span>
            <span class="mode-badge" v-if="currentMode">{{ modeLabel(currentMode) }}</span>
          </div>
          <button class="clear-btn" @click="clearMemory">
            <el-icon><Delete /></el-icon> 清除记忆
          </button>
        </div>

        <div class="messages" ref="messagesContainer" v-if="isChatting">
          <div v-for="(msg, idx) in messages" :key="idx" :class="['msg', msg.role]">
            <div class="bubble">
              <div class="msg-role">{{ msg.role === 'user' ? '你' : 'AI' }}</div>
              <div class="msg-content markdown-body" v-if="msg.role === 'ai'" v-html="msg.rendered || renderMarkdown(msg.content)"></div>
              <div class="msg-content" v-else>{{ msg.content }}</div>
            </div>
          </div>
          <div v-if="streaming" class="msg ai">
            <div class="bubble">
              <div class="msg-role">AI 正在回复...</div>
              <div class="msg-content markdown-body" v-html="renderMarkdown(streamingContent)"></div>
            </div>
          </div>
        </div>

        <div class="welcome-section" v-else>
          <h1 class="welcome-title">有什么我可以帮你的?</h1>
          <p class="welcome-subtitle">我是你的 AI 学习助手，可以回答问题、分析文档、辅助学习</p>

          <div class="feature-cards">
            <div class="feature-card" v-for="card in featureCards" :key="card.title" @click="sendPrompt(card.question)">
              <div class="card-title">{{ card.title }}</div>
              <div class="card-desc">{{ card.desc }}</div>
            </div>
          </div>
        </div>

        <div class="input-section">
          <div class="input-wrapper">
            <textarea
              v-model="inputMessage"
              class="chat-input"
              placeholder="输入你的问题..."
              rows="1"
              @keydown.enter.exact.prevent="sendMessage"
              :disabled="loading"
              ref="inputRef"
            ></textarea>
            <button class="send-btn" @click="sendMessage" :disabled="loading || !inputMessage.trim()">
              <el-icon><Promotion /></el-icon>
            </button>
          </div>
          <p class="input-footer">AI 生成的内容可能包含错误，请仔细甄别。</p>
        </div>
      </template>

      <!-- 工作流视图（占位） -->
      <template v-else-if="currentView === 'workflow'">
        <div class="placeholder-view">
          <el-icon :size="48"><CollectionTag /></el-icon>
          <h2>任务工作流</h2>
          <p>工作流功能开发中...</p>
        </div>
      </template>

      <!-- 知识库管理视图 -->
      <template v-else-if="currentView === 'knowledge'">
        <div class="knowledge-view">
          <div class="knowledge-header">
            <h2>知识库管理</h2>
            <button class="upload-btn" @click="triggerUpload">
              <el-icon><Upload /></el-icon> 上传文档
            </button>
            <input type="file" ref="fileInput" accept=".pdf,.txt,.md" @change="handleFileUpload" style="display:none" />
          </div>

          <div class="knowledge-list" v-if="documents.length > 0">
            <div v-for="doc in documents" :key="doc.source" class="knowledge-item">
              <div class="knowledge-info">
                <el-icon><Document /></el-icon>
                <span class="knowledge-name">{{ doc.source }}</span>
                <span class="knowledge-chunks">{{ doc.chunkCount }} 个分块</span>
              </div>
              <button class="knowledge-delete" @click="deleteDocument(doc.source)">
                <el-icon><Delete /></el-icon>
              </button>
            </div>
          </div>
          <div class="knowledge-empty" v-else>
            <el-icon :size="48"><Folder /></el-icon>
            <p>暂无文档，请上传 PDF/TXT/MD 文件到知识库</p>
          </div>
        </div>
      </template>
    </main>
  </div>
</template>

<script setup>
import { ref, reactive, nextTick, onMounted, computed } from 'vue'
import { ElMessage } from 'element-plus'
import { marked } from 'marked'
import hljs from 'highlight.js'
import {
  Plus, Fold, CollectionTag, SetUp, Moon, SwitchButton,
  ChatDotSquare, Close, Delete, Promotion, Upload, Document, Folder
} from '@element-plus/icons-vue'

// ========== 配置 ==========
const API_BASE = '/'

// ========== 状态 ==========
const inputMessage = ref('')
const messages = ref([])
const streamingContent = ref('')
const streaming = ref(false)
const loading = ref(false)
const sessionId = ref('')
const currentMode = ref('')
const isDark = ref(false)
const sidebarCollapsed = ref(false)
const currentView = ref('chat')
const inputRef = ref(null)
const fileInput = ref(null)
const documents = ref([])

// SSE 相关
let currentAbortController = null

// 本地会话存储
const chatSessions = ref([])

// Prompt 快捷卡片
const featureCards = [
  { title: 'Prompt 技巧', desc: '如何写好一个 Prompt?', question: '请详细介绍如何写好一个 Prompt 提示词，包括技巧、示例和最佳实践' },
  { title: 'AI 工具', desc: '主流 AI 工具对比介绍', question: '请对比介绍当前主流的 AI 工具，包括它们的特点、适用场景和优缺点' },
  { title: 'AI + 教育', desc: 'AI 在教育领域的应用', question: '请详细介绍 AI 在教育领域的应用场景、优势和挑战' },
  { title: '知识库', desc: '总结知识库核心内容', question: '请总结已上传知识库中的核心内容和关键知识点' }
]

// ========== 计算属性 ==========
const isChatting = computed(() => messages.value.length > 0 || streaming.value || loading.value)
const currentSessionTitle = computed(() => {
  const sess = chatSessions.value.find(s => s.id === sessionId.value)
  return sess ? sess.title : '对话'
})

// ========== 初始化 ==========
onMounted(async () => {
  loadLocalSessions()
  initSession()
  // 从后端同步会话列表
  await fetchServerSessions()
})

function initSession() {
  const saved = localStorage.getItem('ragent_session_id')
  if (saved) {
    sessionId.value = saved
  } else {
    sessionId.value = generateUUID()
    localStorage.setItem('ragent_session_id', sessionId.value)
  }
}

function generateUUID() {
  return 'xxxx-xxxx-4xxx-yxxx-xxxx'.replace(/[xy]/g, c => {
    const r = Math.random() * 16 | 0
    return (c === 'x' ? r : (r & 0x3 | 0x8)).toString(16)
  })
}

// ========== 会话管理（后端同步） ==========
function loadLocalSessions() {
  const saved = localStorage.getItem('ragent_sessions')
  if (saved) {
    try { chatSessions.value = JSON.parse(saved) } catch (e) {}
  }
}

function saveLocalSessions() {
  localStorage.setItem('ragent_sessions', JSON.stringify(chatSessions.value))
}

/**
 * 从后端拉取会话列表，与本地数据合并
 */
async function fetchServerSessions() {
  try {
    const resp = await fetch(`${API_BASE}api/sessions`)
    const data = await resp.json()
    if (!data.sessions) return

    const serverMap = {}
    for (const s of data.sessions) {
      serverMap[s.sessionId] = s
    }

    // 合并：后端有的用后端数据，本地的补充进去
    const merged = []
    const seenIds = new Set()

    for (const s of data.sessions) {
      const local = chatSessions.value.find(l => l.id === s.sessionId)
      merged.push({
        id: s.sessionId,
        title: local?.title || `对话 (${s.messageCount} 条)`,
        messageCount: s.messageCount,
        created: local?.created || Date.now(),
        updated: local?.updated || Date.now()
      })
      seenIds.add(s.sessionId)
    }

    // 保留本地独有的会话（尚未同步到后端的）
    for (const l of chatSessions.value) {
      if (!seenIds.has(l.id)) {
        merged.push(l)
      }
    }

    chatSessions.value = merged
    saveLocalSessions()
  } catch (e) {
    console.warn('无法连接后端同步会话列表，使用本地数据', e)
  }
}

function addOrUpdateSession(title) {
  const existing = chatSessions.value.find(s => s.id === sessionId.value)
  if (existing) {
    // 只有首次命名（title 为默认值或为空时）才更新
    if (existing.title.startsWith('对话 (') || existing.title === '新对话' || existing.title.endsWith('...') ) {
      existing.title = title
    }
    existing.updated = Date.now()
  } else {
    chatSessions.value.unshift({
      id: sessionId.value,
      title: title,
      created: Date.now(),
      updated: Date.now()
    })
  }
  saveLocalSessions()
}

/**
 * 切换会话：从后端拉取历史消息
 */
async function switchSession(id) {
  // 先切到聊天视图（即使 id 相同，也可能从其他页面切回来）
  currentView.value = 'chat'

  if (id === sessionId.value && messages.value.length > 0) return

  sessionId.value = id
  localStorage.setItem('ragent_session_id', id)
  currentMode.value = ''
  loading.value = true

  // 从后端加载历史消息
  try {
    const resp = await fetch(`${API_BASE}api/sessions/${id}`)
    const data = await resp.json()
    if (data.messages && data.messages.length > 0) {
      messages.value = data.messages.map(m => ({
        role: m.role,
        content: m.content,
        rendered: m.role === 'ai' ? renderMarkdown(m.content) : null
      }))
    } else {
      messages.value = []
    }
    await nextTick()
    scrollToBottom()
  } catch (e) {
    console.warn('无法加载会话历史', e)
    messages.value = []
    ElMessage.error('加载会话历史失败，可能已过期')
  } finally {
    loading.value = false
  }
}

/**
 * 删除会话：本地 + 后端同步删除
 */
async function deleteSession(id) {
  chatSessions.value = chatSessions.value.filter(s => s.id !== id)
  saveLocalSessions()

  try {
    await fetch(`${API_BASE}api/sessions/${id}`, { method: 'DELETE' })
  } catch (e) {
    console.warn('后端删除会话失败', e)
  }

  if (sessionId.value === id) {
    startNewChat()
  }
}

function startNewChat() {
  sessionId.value = generateUUID()
  localStorage.setItem('ragent_session_id', sessionId.value)
  messages.value = []
  streamingContent.value = ''
  streaming.value = false
  currentMode.value = ''
  currentView.value = 'chat'
  inputMessage.value = ''
  ElMessage.success('已创建新对话')
}

function goHome() {
  currentView.value = 'chat'
}

function handleExit() {
  startNewChat()
}

async function clearMemory() {
  try {
    await fetch(`${API_BASE}api/chat/memory`, {
      method: 'DELETE',
      headers: { 'X-Session-Id': sessionId.value }
    })
  } catch (e) {
    console.warn('清除记忆失败', e)
  }
  messages.value = []
  ElMessage.success('会话记忆已清除')
}

// ========== 导航 ==========
function handleNavClick(view) {
  currentView.value = view
  if (view === 'knowledge') {
    loadDocuments()
  }
}

// ========== 聊天核心逻辑 ==========
async function sendMessage() {
  const text = inputMessage.value.trim()
  if (!text || loading.value) return

  // 取消上一次未完成的请求
  if (currentAbortController) {
    currentAbortController.abort()
  }

  // 添加用户消息
  messages.value.push({ role: 'user', content: text })

  // 用第一条用户消息作为会话标题
  const userMsgs = messages.value.filter(m => m.role === 'user')
  if (userMsgs.length === 1) {
    const title = text.length > 20 ? text.substring(0, 20) + '...' : text
    addOrUpdateSession(title)
  }

  inputMessage.value = ''
  streaming.value = true
  loading.value = true
  streamingContent.value = ''
  currentMode.value = ''

  // 创建 AbortController
  currentAbortController = new AbortController()

  try {
    const response = await fetch(`${API_BASE}api/chat`, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'X-Session-Id': sessionId.value
      },
      body: JSON.stringify({ question: text }),
      signal: currentAbortController.signal
    })

    if (!response.ok) {
      throw new Error(`HTTP ${response.status}`)
    }

    const modeHeader = response.headers.get('X-Response-Mode')
    const reader = response.body.getReader()
    const decoder = new TextDecoder()
    let buffer = ''
    let isFirstChunk = true

    while (true) {
      const { done, value } = await reader.read()
      if (done) break

      buffer += decoder.decode(value, { stream: true })

      // 解析 SSE 行（以 \n\n 分隔）
      const parts = buffer.split('\n\n')
      buffer = parts.pop() || ''

      for (const part of parts) {
        let content = part
        // 去掉所有行的 SSE "data: " 前缀（保留换行等空白字符）
        if (content.startsWith('data:')) {
          content = content.replace(/^data: ?/gm, '')
        }

        if (!content) continue

        // 首行是模式标记
        if (isFirstChunk) {
          if (content === 'rag' || content === 'tool') {
            currentMode.value = content
            isFirstChunk = false
            continue
          }
          isFirstChunk = false
        }

        streamingContent.value += content
      }
    }

    // 使用 header 中的模式标记（如果有的话，覆盖 SSE 首行判断）
    if (modeHeader && (modeHeader === 'rag' || modeHeader === 'tool')) {
      currentMode.value = modeHeader
    }

  } catch (err) {
    if (err.name === 'AbortError') {
      streaming.value = false
      loading.value = false
      return
    }
    console.error('Chat error:', err)
    messages.value.push({ role: 'ai', content: `请求失败: ${err.message}` })
  } finally {
    if (streaming.value) {
      messages.value.push({ role: 'ai', content: streamingContent.value, rendered: renderMarkdown(streamingContent.value) })
    }
    streaming.value = false
    loading.value = false
    currentAbortController = null
    scrollToBottom()
    // 刷新会话列表
    fetchServerSessions()
  }
}

async function sendPrompt(prompt) {
  inputMessage.value = prompt
  await sendMessage()
}

// ========== 消息渲染 ==========
function escapeHtml(text) {
  return text
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
}

function renderMarkdown(text) {
  if (!text) return ''
  try {
    // 修复 DeepSeek 输出: ###标题 → ### 标题 (标准 Markdown 要求空格)
    const normalized = text.replace(/^(#{1,6})([^\s#])/gm, '$1 $2')
    return marked.parse(normalized, { breaks: true, gfm: true, async: false })
  } catch (e) {
    console.error('Markdown 渲染失败:', e)
    return escapeHtml(text).replace(/\n/g, '<br>')
  }
}

function modeLabel(mode) {
  if (mode === 'agentic-rag') return 'Agentic RAG'
  if (mode === 'rag') return '知识库模式'
  if (mode === 'tool') return '工具模式'
  return ''
}

function scrollToBottom() {
  nextTick(() => {
    const container = document.querySelector('.messages')
    if (container) {
      container.scrollTop = container.scrollHeight
    }
  })
}

// ========== 知识库管理 ==========
function triggerUpload() {
  fileInput.value.click()
}

async function handleFileUpload(e) {
  const file = e.target.files[0]
  if (!file) return

  const formData = new FormData()
  formData.append('file', file)

  try {
    const response = await fetch(`${API_BASE}rag/upload`, {
      method: 'POST',
      body: formData
    })
    const result = await response.json()
    if (result.error) {
      ElMessage.error(`上传失败: ${result.error}`)
    } else {
      ElMessage.success(`文档 "${result.filename}" 已上传，${result.totalChunks} 个分块已入库`)
      loadDocuments()
    }
  } catch (err) {
    ElMessage.error(`上传失败: ${err.message}`)
  } finally {
    fileInput.value.value = ''
  }
}

async function loadDocuments() {
  try {
    const response = await fetch(`${API_BASE}rag/documents`)
    const data = await response.json()
    documents.value = data.documents || []
  } catch (err) {
    console.error('加载文档列表失败:', err)
  }
}

async function deleteDocument(source) {
  try {
    const response = await fetch(`${API_BASE}rag/documents?source=${encodeURIComponent(source)}`, {
      method: 'DELETE'
    })
    const result = await response.json()
    if (result.error) {
      ElMessage.error(`删除失败: ${result.error}`)
    } else {
      ElMessage.success(`文档 "${source}" 已删除`)
      loadDocuments()
    }
  } catch (err) {
    ElMessage.error(`删除失败: ${err.message}`)
  }
}

// ========== 深色模式 ==========
function toggleDarkMode() {
  isDark.value = !isDark.value
  localStorage.setItem('ragent_dark_mode', isDark.value ? '1' : '0')
}
</script>

<style scoped>
/* ========== CSS Variables ========== */
:root {
  --c-bg: #fdfbf7;
  --c-sidebar-bg: #f5f0e8;
  --c-sidebar-border: #e8e0d5;
  --c-primary: #c17f59;
  --c-primary-hover: #b0724f;
  --c-text: #1a1a1a;
  --c-text-secondary: #888;
  --c-text-muted: #aaa;
  --c-card-bg: #fff;
  --c-card-border: #e8e0d5;
  --c-hover-bg: #ebe5dc;
  --c-input-bg: #f5f0e8;
  --c-bubble-user: #c17f59;
  --c-bubble-ai: #f5f0e8;
}

.dark-mode {
  --c-bg: #1e1e2e;
  --c-sidebar-bg: #181825;
  --c-sidebar-border: #313244;
  --c-text: #cdd6f4;
  --c-text-secondary: #a6adc8;
  --c-text-muted: #6c7086;
  --c-card-bg: #313244;
  --c-card-border: #45475a;
  --c-hover-bg: #313244;
  --c-input-bg: #313244;
  --c-bubble-user: #c17f59;
  --c-bubble-ai: #313244;
}

/* ========== Layout ========== */
.app-container {
  display: flex;
  height: 100vh;
  background-color: var(--c-bg);
  color: var(--c-text);
  font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, 'Noto Sans SC', sans-serif;
  transition: background-color 0.3s, color 0.3s;
}

/* ========== Sidebar ========== */
.sidebar {
  width: 260px;
  background-color: var(--c-sidebar-bg);
  border-right: 1px solid var(--c-sidebar-border);
  padding: 16px;
  display: flex;
  flex-direction: column;
  transition: width 0.2s, background-color 0.3s;
  flex-shrink: 0;
}
.sidebar.collapsed {
  width: 0;
  padding: 0;
  overflow: hidden;
}

.sidebar-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 20px;
}

.logo {
  display: flex;
  align-items: center;
  gap: 10px;
  cursor: pointer;
}
.logo-icon {
  width: 36px;
  height: 36px;
  background: var(--c-primary);
  color: #fff;
  border-radius: 8px;
  display: flex;
  align-items: center;
  justify-content: center;
  font-weight: 700;
  font-size: 18px;
  font-family: Georgia, serif;
}
.logo-text {
  font-size: 20px;
  font-weight: 600;
  color: var(--c-text);
  font-family: Georgia, serif;
}

.menu-btn {
  background: none;
  border: none;
  color: var(--c-text-secondary);
  cursor: pointer;
  font-size: 18px;
  display: flex;
  align-items: center;
  padding: 4px;
  border-radius: 6px;
}
.menu-btn:hover { background: var(--c-hover-bg); }

.new-chat-btn {
  width: 100%;
  padding: 12px;
  background-color: var(--c-primary);
  border: none;
  color: #fff;
  border-radius: 8px;
  cursor: pointer;
  font-size: 15px;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  margin-bottom: 24px;
  transition: background-color 0.2s;
}
.new-chat-btn:hover { background-color: var(--c-primary-hover); }

.sidebar-nav {
  margin-bottom: 24px;
}

.nav-item {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 10px 12px;
  border-radius: 8px;
  cursor: pointer;
  color: var(--c-text-secondary);
  font-size: 14px;
  transition: background-color 0.2s;
}
.nav-item:hover { background-color: var(--c-hover-bg); }
.nav-item.active { background-color: var(--c-hover-bg); color: var(--c-primary); }
.nav-item .el-icon { font-size: 18px; }

.history-section {
  flex: 1;
  overflow-y: auto;
}

.history-title {
  font-size: 12px;
  color: var(--c-text-muted);
  margin-bottom: 12px;
  padding-left: 12px;
}

.history-list {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.history-item {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 12px;
  border-radius: 6px;
  cursor: pointer;
  color: var(--c-text-secondary);
  font-size: 13px;
  transition: background-color 0.2s;
}
.history-item:hover { background-color: var(--c-hover-bg); }
.history-item.active { background-color: var(--c-hover-bg); color: var(--c-text); }
.history-item .el-icon { font-size: 15px; flex-shrink: 0; }
.history-label {
  flex: 1;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.delete-btn {
  background: none;
  border: none;
  color: var(--c-text-muted);
  cursor: pointer;
  display: flex;
  padding: 2px;
  border-radius: 4px;
  opacity: 0;
  transition: opacity 0.15s;
  flex-shrink: 0;
}
.history-item:hover .delete-btn { opacity: 1; }
.delete-btn:hover { color: #e74c3c; background: rgba(231, 76, 60, 0.1); }

.history-empty {
  font-size: 13px;
  color: var(--c-text-muted);
  padding: 12px;
  text-align: center;
}

/* ========== Main Content ========== */
.main-content {
  flex: 1;
  display: flex;
  flex-direction: column;
  min-width: 0;
}

/* ========== Chat Header ========== */
.chat-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 12px 24px;
  border-bottom: 1px solid var(--c-sidebar-border);
  background: var(--c-bg);
}
.chat-header-left {
  display: flex;
  align-items: center;
  gap: 12px;
}
.session-badge {
  font-size: 13px;
  color: var(--c-text-secondary);
}
.mode-badge {
  font-size: 11px;
  padding: 2px 10px;
  border-radius: 10px;
  background: #fdf0e5;
  color: var(--c-primary);
  font-weight: 500;
}
.clear-btn {
  display: flex;
  align-items: center;
  gap: 4px;
  padding: 6px 12px;
  background: none;
  border: 1px solid var(--c-card-border);
  border-radius: 6px;
  color: var(--c-text-secondary);
  cursor: pointer;
  font-size: 12px;
}
.clear-btn:hover { background: var(--c-hover-bg); }

/* ========== Messages ========== */
.messages {
  flex: 1;
  overflow-y: auto;
  padding: 24px;
  max-width: 800px;
  width: 100%;
  margin: 0 auto;
}

.msg {
  display: flex;
  margin-bottom: 20px;
}
.msg.user { justify-content: flex-end; }

.bubble {
  max-width: 80%;
  padding: 12px 16px;
  border-radius: 12px;
  line-height: 1.7;
}
.msg.user .bubble {
  background: var(--c-bubble-user);
  color: #fff;
  border-bottom-right-radius: 4px;
}
.msg.ai .bubble {
  background: var(--c-bubble-ai);
  color: var(--c-text);
  border-bottom-left-radius: 4px;
  border: 1px solid var(--c-card-border);
}

.msg-role {
  font-size: 12px;
  font-weight: 600;
  margin-bottom: 4px;
  opacity: 0.6;
}

.msg-content {
  font-size: 14px;
  white-space: pre-wrap;
  word-break: break-word;
}

/* Markdown 样式 */
.markdown-body :deep(p) { margin-bottom: 8px; }
.markdown-body :deep(strong) { font-weight: 600; }
.markdown-body :deep(code) {
  background: rgba(0,0,0,0.06);
  padding: 2px 6px;
  border-radius: 4px;
  font-size: 13px;
}
.markdown-body :deep(pre) {
  background: rgba(0,0,0,0.06);
  padding: 12px 16px;
  border-radius: 8px;
  overflow-x: auto;
  margin: 8px 0;
}
.markdown-body :deep(pre code) { background: none; padding: 0; }
.markdown-body :deep(ul), .markdown-body :deep(ol) { padding-left: 20px; margin-bottom: 8px; }
.markdown-body :deep(li) { margin-bottom: 4px; }
.markdown-body :deep(h2) { font-size: 18px; margin: 16px 0 8px; }
.markdown-body :deep(h3) { font-size: 16px; margin: 12px 0 6px; }
.markdown-body :deep(blockquote) {
  border-left: 3px solid var(--c-primary);
  padding-left: 12px;
  margin: 8px 0;
  color: var(--c-text-secondary);
}
.markdown-body :deep(a) { color: var(--c-primary); }
.markdown-body :deep(hr) { border: none; border-top: 1px solid var(--c-card-border); margin: 16px 0; }
.markdown-body :deep(table) {
  border-collapse: collapse;
  width: 100%;
  margin: 8px 0;
}
.markdown-body :deep(th), .markdown-body :deep(td) {
  border: 1px solid var(--c-card-border);
  padding: 6px 12px;
  text-align: left;
}
.markdown-body :deep(th) { background: var(--c-hover-bg); }

/* Dark mode markdown adjustments */
.dark-mode .markdown-body :deep(code) { background: rgba(255,255,255,0.08); }
.dark-mode .markdown-body :deep(pre) { background: rgba(255,255,255,0.06); }

/* Dark mode highlight.js overrides */
.dark-mode .hljs { background: #1a1a2e; color: #cdd6f4; }
.dark-mode .hljs-keyword { color: #cba6f7; }
.dark-mode .hljs-string { color: #a6e3a1; }
.dark-mode .hljs-number { color: #fab387; }
.dark-mode .hljs-comment { color: #6c7086; font-style: italic; }
.dark-mode .hljs-function { color: #89b4fa; }
.dark-mode .hljs-title { color: #89b4fa; }
.dark-mode .hljs-type { color: #f9e2af; }
.dark-mode .hljs-attr { color: #89dceb; }
.dark-mode .hljs-built_in { color: #f38ba8; }
.dark-mode .hljs-literal { color: #fab387; }
.dark-mode .hljs-meta { color: #fab387; }
.dark-mode .hljs-selector-tag { color: #cba6f7; }
.dark-mode .hljs-selector-class { color: #89dceb; }
.dark-mode .hljs-section { color: #89b4fa; }
.dark-mode .hljs-params { color: #f9e2af; }

/* ========== Welcome ========== */
.welcome-section {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  padding: 40px;
}

.welcome-title {
  font-size: 36px;
  font-weight: 500;
  color: var(--c-text);
  margin-bottom: 16px;
  font-family: Georgia, 'Times New Roman', serif;
}

.welcome-subtitle {
  font-size: 16px;
  color: var(--c-text-secondary);
  margin-bottom: 48px;
}

.feature-cards {
  display: grid;
  grid-template-columns: repeat(2, 1fr);
  gap: 16px;
  max-width: 600px;
  width: 100%;
}

.feature-card {
  background-color: var(--c-card-bg);
  border: 1px solid var(--c-card-border);
  border-radius: 12px;
  padding: 20px;
  cursor: pointer;
  transition: all 0.2s;
}
.feature-card:hover {
  box-shadow: 0 4px 12px rgba(0, 0, 0, 0.08);
  border-color: var(--c-primary);
}

.card-title {
  font-size: 16px;
  font-weight: 600;
  color: var(--c-text);
  margin-bottom: 6px;
}
.card-desc {
  font-size: 14px;
  color: var(--c-text-secondary);
}

/* ========== Input ========== */
.input-section {
  padding: 16px 40px 24px;
  background: var(--c-bg);
}

.input-wrapper {
  max-width: 800px;
  margin: 0 auto;
  display: flex;
  align-items: flex-end;
  gap: 8px;
  background: var(--c-input-bg);
  border: 1px solid var(--c-card-border);
  border-radius: 16px;
  padding: 8px 12px 8px 16px;
  box-shadow: 0 2px 8px rgba(0, 0, 0, 0.04);
}

.chat-input {
  flex: 1;
  border: none;
  background: transparent;
  outline: none;
  font-size: 15px;
  font-family: inherit;
  color: var(--c-text);
  resize: none;
  padding: 8px 0;
  min-height: 24px;
  max-height: 120px;
}
.chat-input::placeholder { color: var(--c-text-muted); }

.send-btn {
  width: 36px;
  height: 36px;
  border: none;
  background: var(--c-primary);
  color: #fff;
  border-radius: 50%;
  cursor: pointer;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 16px;
  flex-shrink: 0;
  transition: background-color 0.2s;
}
.send-btn:hover:not(:disabled) { background: var(--c-primary-hover); }
.send-btn:disabled { opacity: 0.4; cursor: not-allowed; }

.input-footer {
  text-align: center;
  font-size: 12px;
  color: var(--c-text-muted);
  margin-top: 10px;
}

/* ========== Placeholder Views ========== */
.placeholder-view {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  color: var(--c-text-muted);
  gap: 12px;
}
.placeholder-view h2 { color: var(--c-text); margin-top: 12px; font-weight: 500; }
.placeholder-view p { color: var(--c-text-secondary); }

/* ========== Knowledge View ========== */
.knowledge-view {
  flex: 1;
  padding: 24px;
  overflow-y: auto;
  max-width: 800px;
  width: 100%;
  margin: 0 auto;
}
.knowledge-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 24px;
}
.knowledge-header h2 {
  font-size: 20px;
  font-weight: 600;
  color: var(--c-text);
}
.upload-btn {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 8px 16px;
  background: var(--c-primary);
  border: none;
  color: #fff;
  border-radius: 8px;
  cursor: pointer;
  font-size: 14px;
  transition: background-color 0.2s;
}
.upload-btn:hover { background: var(--c-primary-hover); }

.knowledge-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.knowledge-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 12px 16px;
  background: var(--c-card-bg);
  border: 1px solid var(--c-card-border);
  border-radius: 8px;
}
.knowledge-info {
  display: flex;
  align-items: center;
  gap: 10px;
}
.knowledge-name {
  font-size: 14px;
  font-weight: 500;
  color: var(--c-text);
}
.knowledge-chunks {
  font-size: 12px;
  color: var(--c-text-muted);
}
.knowledge-delete {
  background: none;
  border: none;
  color: var(--c-text-muted);
  cursor: pointer;
  padding: 4px;
  border-radius: 4px;
  display: flex;
}
.knowledge-delete:hover { color: #e74c3c; background: rgba(231, 76, 60, 0.1); }

.knowledge-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  padding: 60px;
  color: var(--c-text-muted);
  gap: 12px;
}
.knowledge-empty p { color: var(--c-text-secondary); }
</style>
