import { createApp } from 'vue'
import ElementPlus from 'element-plus'
import 'element-plus/dist/index.css'
import 'highlight.js/styles/github.css'
import App from './App.vue'
import './theme.css'
import './style.css'

const app = createApp(App)
app.use(ElementPlus)
app.mount('#app')
