<script setup>
import { ref, onMounted } from 'vue'
import { useSession } from './stores/session.js'
import { api, saveActiveGame, savedActiveGame, clearActiveGame } from './api.js'
import LoginView from './views/LoginView.vue'
import LobbyView from './views/LobbyView.vue'
import GameView from './views/GameView.vue'
import ReplayView from './views/ReplayView.vue'

const session = useSession()
const view = ref('lobby')
const activeGame = ref(null)
const replayGame = ref(null)
const restoring = ref(true)

function play (g) {
  activeGame.value = g
  saveActiveGame(g.gameId)
  view.value = 'game'
}
function replay (g) { replayGame.value = g; view.value = 'replay' }
function lobby () { activeGame.value = null; clearActiveGame(); view.value = 'lobby' }

async function restore () {
  if (!session.loggedIn) { restoring.value = false; return }

  // 优先按 localStorage 记录恢复
  const saved = savedActiveGame()
  if (saved && saved.gameId) {
    try {
      await api('/games/' + saved.gameId + '/state')
      activeGame.value = { gameId: saved.gameId }
      view.value = 'game'
      restoring.value = false
      return
    } catch {
      clearActiveGame()
    }
  }

  // 兜底：从服务端查询当前用户仍在进行中的对局（换设备/清缓存后仍可回到原局）
  try {
    const { game } = await api('/games/active')
    if (game && game.gameId) {
      await api('/games/' + game.gameId + '/state')
      saveActiveGame(game.gameId)
      activeGame.value = { gameId: game.gameId }
      view.value = 'game'
    }
  } catch { /* 无活动对局，停留大厅 */ }
  restoring.value = false
}

function logout () {
  session.logout()
  clearActiveGame()
  view.value = 'lobby'
  activeGame.value = null
}

onMounted(() => {
  if (session.loggedIn) {
    session.loadPoints().catch(() => {})   // 登录后加载积分
    restore().catch(() => { restoring.value = false })
  } else restoring.value = false
})

async function claimPoints () {
  try {
    const data = await session.signin()
    if (data && data.status === 'already') window.alert(data.message || '今日已签到')
    else if (data && data.status === 'accepted') await session.loadPoints().catch(() => {})
  } catch (e) { window.alert(e.message) }
}

function onGameFinished () {
  // MQ 结算异步落库，延迟两次拉取确保拿到最终积分
  setTimeout(() => session.loadPoints().catch(() => {}), 800)
  setTimeout(() => session.loadPoints().catch(() => {}), 2500)
}

async function editNickname () {
  const next = window.prompt('输入新昵称（2-16 字符）', session.user.nickname)
  if (!next) return
  try { await session.changeNickname(next.trim()) }
  catch (e) { window.alert(e.message) }
}
</script>

<template>
  <LoginView v-if="!session.loggedIn" @done="view = 'lobby'" />

  <div v-else-if="!restoring" class="shell">
    <header class="topbar">
      <div class="brand" @click="lobby">楚汉棋局 <small>在线对战</small></div>
      <div class="userbar">
        <span class="nick">{{ session.user.nickname }}</span>
        <span class="uid">{{ session.user.id }}</span>
        <button class="points-badge" :disabled="session.pointsPending || session.signedToday"
          :title="session.signedToday ? '今日已签到，明天再来' : '每日签到 +1 分（经 RocketMQ 异步落库）'" @click="claimPoints">
          {{ session.pointsPending ? '签到中…' : (session.signedToday ? '已签到 ✓' : '签到 +1') }}
        </button>
        <span class="points-total" title="当前积分 / 胜 / 和 / 负">
          积分 {{ session.points }} · {{ session.wins }}胜{{ session.draws }}和{{ session.losses }}负
        </span>
        <button class="mini" @click="editNickname">改昵称</button>
        <button class="mini" @click="logout">退出</button>
      </div>
    </header>

    <LobbyView v-if="view === 'lobby'" @play="play" @replay="replay" />
    <GameView v-else-if="view === 'game'" :game-id="activeGame.gameId" @back="lobby" @replay="replay" @finished="onGameFinished" />
    <ReplayView v-else :game="replayGame" @back="lobby" />
  </div>

  <div v-else class="app-center"><p class="muted">正在恢复对局…</p></div>
</template>
