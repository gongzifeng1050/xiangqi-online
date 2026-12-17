<script setup>
import { ref } from 'vue'
import { useSession } from '../stores/session.js'

const emit = defineEmits(['done'])
const session = useSession()
const tab = ref('login')
const account = ref('')
const password = ref('')
const error = ref('')
const busy = ref(false)

// 演示账号：点击即用固定 ID + 密码登录，便于体验双人对战与大厅
const demoUsers = [
  { id: 'UDEMO00001', name: '弈秋', desc: '稳健起手 · 演示账号' },
  { id: 'UDEMO00002', name: '梅西', desc: '擅长进攻 · 演示账号' },
  { id: 'UDEMO00003', name: 'C罗', desc: '中盘搏杀 · 演示账号' }
]

async function demoLogin (u) {
  error.value = ''
  busy.value = true
  try { emit('done', await session.login(u.id, '123456')) }
  catch (e) { error.value = e.message }
  finally { busy.value = false }
}

async function submit () {
  error.value = ''
  if (!account.value.trim()) { error.value = tab.value === 'register' ? '请填写用户名' : '请填写用户ID'; return }
  if (!/^\d{6}$/.test(password.value)) { error.value = '请输入 6 位数字密码'; return }
  busy.value = true
  try {
    const user = tab.value === 'register'
      ? await session.register(account.value, password.value)
      : await session.login(account.value, password.value)
    emit('done', user)
  } catch (e) { error.value = e.message }
  finally { busy.value = false }
}
</script>

<template>
  <div class="app-center">
    <div class="card" style="width: 380px">
      <h2>楚汉棋局</h2>
      <p class="muted">注册后系统会分配唯一用户ID，登录时使用「用户ID + 密码」。</p>
      <div class="tabs">
        <button :class="{ active: tab === 'login' }" @click="tab = 'login'; error = ''">登录</button>
        <button :class="{ active: tab === 'register' }" @click="tab = 'register'; error = ''">注册</button>
      </div>
      <div class="field">
        <label>{{ tab === 'register' ? '用户名（全局唯一，可修改）' : '用户ID' }}</label>
        <input v-model="account" :maxlength="tab === 'register' ? 16 : 10"
               :placeholder="tab === 'register' ? '例如 弈秋' : '例如 U7K3M9Q2A'"
               @keyup.enter="submit" />
      </div>
      <div class="field">
        <label>6 位数字密码</label>
        <input v-model="password" type="password" inputmode="numeric" maxlength="6"
               autocomplete="current-password" placeholder="例如 123456" @keyup.enter="submit" />
      </div>
      <p v-if="error" class="error">{{ error }}</p>
      <button style="width:100%" :disabled="busy" @click="submit">
        {{ busy ? '处理中…' : (tab === 'register' ? '注册并进入' : '登录并进入') }}
      </button>
      <div class="demo-block">
        <div class="demo-title">演示账号 · 点击直接登录</div>
        <div class="demo-users">
          <button v-for="u in demoUsers" :key="u.id" class="demo-card" :disabled="busy" @click="demoLogin(u)">
            <span class="demo-avatar">{{ u.name.charAt(0) }}</span>
            <span class="demo-info"><b>{{ u.name }}</b><small>{{ u.desc }}</small></span>
          </button>
        </div>
      </div>
      <p class="muted" style="margin-top:16px;font-size:12px">
        用户名全局唯一、可修改，仅作展示；账号唯一性由系统ID保证。密码以加盐哈希存储，不保存明文。
      </p>
    </div>
  </div>
</template>
