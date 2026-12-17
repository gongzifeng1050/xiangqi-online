<script setup>
import { ref, watch, onMounted, onUnmounted } from 'vue'
import { api } from '../api.js'
import { useSession } from '../stores/session.js'

const emit = defineEmits(['play', 'replay'])
const session = useSession()

// 三种对战模式相互独立：人机、双人、残局
const mode = ref('pvp')

// 人机对战
const pveSide = ref('red')
const pveDifficulty = ref('normal')

// 双人对战
const pvpSide = ref('red')
const requireCode = ref(false)   // 默认不需要邀请码，对局在大厅公开
const code = ref('')
const lobby = ref([])

// 残局挑战
const endgame = ref('')
const egDifficulty = ref('normal')
const endgames = ref([])

const history = ref([])
const leaderboard = ref([])   // 积分排行榜 Top5
const error = ref('')
const busy = ref(false)
let timer = null

async function load () {
  const [eg, hi, lo, lb] = await Promise.all([
    api('/endgames', { auth: false }),
    api('/history'),
    api('/games/lobby'),
    api('/points/leaderboard')
  ])
  endgames.value = eg.endgames
  history.value = hi.history
  lobby.value = lo.games
  leaderboard.value = lb.leaderboard
}
onMounted(() => {
  load().catch(e => { error.value = e.message })
  timer = setInterval(() => api('/games/lobby').then(d => { lobby.value = d.games }).catch(() => {}), 10000)
})
// 签到或对局结算使积分变化时，自动刷新排行榜（延迟给 MQ 落库留出时间）
watch(() => session.pointsVersion, () => {
  setTimeout(() => api('/points/leaderboard').then(d => { leaderboard.value = d.leaderboard }).catch(() => {}), 1200)
})
onUnmounted(() => { if (timer) clearInterval(timer) })

async function createPve () {
  error.value = ''
  busy.value = true
  try {
    const data = await api('/games', {
      method: 'POST',
      body: { mode: 'pve', side: pveSide.value, difficulty: pveDifficulty.value }
    })
    emit('play', data)
  } catch (e) { error.value = e.message }
  finally { busy.value = false }
}

async function createPvp () {
  error.value = ''
  busy.value = true
  try {
    const data = await api('/games', {
      method: 'POST',
      body: { mode: 'pvp', side: pvpSide.value, requireCode: requireCode.value }
    })
    emit('play', data)
  } catch (e) { error.value = e.message }
  finally { busy.value = false }
}

async function createEndgame () {
  error.value = ''
  if (!endgame.value) { error.value = '请先选择一个残局'; return }
  busy.value = true
  try {
    const data = await api('/games', {
      method: 'POST',
      body: { mode: 'pve', side: 'red', difficulty: egDifficulty.value, endgame: endgame.value }
    })
    emit('play', data)
  } catch (e) { error.value = e.message }
  finally { busy.value = false }
}

async function joinByCode () {
  error.value = ''
  busy.value = true
  try { emit('play', await api('/games/join', { method: 'POST', body: { code: code.value } })) }
  catch (e) { error.value = e.message }
  finally { busy.value = false }
}

async function joinPublic (g) {
  error.value = ''
  busy.value = true
  try {
    const data = await api('/games/join', { method: 'POST', body: { gameId: g.gameId } })
    emit('play', data)
  } catch (e) { error.value = e.message }
  finally { busy.value = false }
}

async function openReplay (id) {
  const data = await api('/history/' + id)
  emit('replay', data.game)
}
</script>

<template>
  <div>
    <!-- 三个独立入口 -->
    <div class="mode-grid">
      <div class="mode-card" :style="{ borderColor: mode === 'pve' ? '#8a5a2b' : '#d7c29b' }">
        <div class="mode-icon">♟</div>
        <h3>人机对战</h3>
        <p class="muted">与电脑对弈，可自由选择执棋方与 AI 难度。</p>
        <button :disabled="busy" @click="mode = 'pve'; error = ''">进入人机对战</button>
      </div>
      <div class="mode-card" :style="{ borderColor: mode === 'pvp' ? '#8a5a2b' : '#d7c29b' }">
        <div class="mode-icon">⚔</div>
        <h3>双人对战</h3>
        <p class="muted">与真人对弈，可公开到大厅或凭邀请码私密对局。</p>
        <button :disabled="busy" @click="mode = 'pvp'; error = ''">进入双人对战</button>
      </div>
      <div class="mode-card" :style="{ borderColor: mode === 'endgame' ? '#8a5a2b' : '#d7c29b' }">
        <div class="mode-icon">♜</div>
        <h3>残局挑战</h3>
        <p class="muted">从经典残局起步，挑战在劣势局面中取胜。</p>
        <button :disabled="busy" @click="mode = 'endgame'; error = ''">进入残局挑战</button>
      </div>
    </div>

    <div class="grid2">
      <div>
        <!-- 人机对战 -->
        <div v-if="mode === 'pve'" class="panel">
          <h2>人机对战</h2>
          <div class="row">
            <div class="field" style="flex:1">
              <label>执棋方</label>
              <select v-model="pveSide"><option value="red">红方（先手）</option><option value="black">黑方（后手）</option></select>
            </div>
            <div class="field" style="flex:1">
              <label>AI 难度</label>
              <select v-model="pveDifficulty">
                <option value="easy">简单</option><option value="normal">普通</option><option value="hard">困难</option>
              </select>
            </div>
          </div>
          <button :disabled="busy" @click="createPve">创建人机对局</button>
        </div>

        <!-- 双人对战 -->
        <template v-else-if="mode === 'pvp'">
          <div class="panel">
            <h2>创建双人对局</h2>
            <div class="field">
              <label>执棋方</label>
              <select v-model="pvpSide"><option value="red">红方（先手）</option><option value="black">黑方（后手）</option></select>
            </div>
            <div class="field">
              <label class="switch">
                <input v-model="requireCode" type="checkbox" /> 需要邀请码（关闭则公开到大厅，任何人可直接加入）
              </label>
            </div>
            <button :disabled="busy" @click="createPvp">创建并进入</button>
          </div>

          <div class="panel" style="margin-top:20px">
            <h3>凭邀请码加入</h3>
            <div class="row">
              <input v-model="code" maxlength="6" placeholder="6 位邀请码" @keyup.enter="joinByCode" />
              <button :disabled="busy" @click="joinByCode">加入对局</button>
            </div>
          </div>

          <div class="panel" style="margin-top:20px">
            <div class="row" style="justify-content:space-between">
              <h3 style="margin:0">公开对局大厅</h3>
              <button class="mini" @click="api('/games/lobby').then(d => { lobby = d.games })">刷新</button>
            </div>
            <p class="muted">以下对局无需邀请码，点击即可加入；每局仅容纳两名玩家。</p>
            <div class="list">
              <div v-for="g in lobby" :key="g.gameId" class="lobby-row">
                <div>
                  <div><b>{{ g.creatorName }}</b> <span class="muted">执{{ g.creatorSide === 'red' ? '红' : '黑' }} · 等待对手</span></div>
                  <div class="muted">{{ g.seats }}/2 席 · {{ new Date(g.createdAt).toLocaleTimeString() }}</div>
                </div>
                <button :disabled="busy || g.seats >= 2" @click="joinPublic(g)">加入</button>
              </div>
              <p v-if="!lobby.length" class="muted">当前没有公开对局，可创建一个。</p>
            </div>
          </div>
        </template>

        <!-- 残局挑战 -->
        <div v-else class="panel">
          <h2>残局挑战</h2>
          <div class="field">
            <label>选择残局</label>
            <select v-model="endgame">
              <option value="">请选择残局</option>
              <option v-for="e in endgames" :key="e.id" :value="e.id">{{ e.name }} · {{ e.level }}</option>
            </select>
          </div>
          <div class="field">
            <label>AI 难度</label>
            <select v-model="egDifficulty">
              <option value="easy">简单</option><option value="normal">普通</option><option value="hard">困难</option>
            </select>
          </div>
          <button :disabled="busy" @click="createEndgame">开始挑战</button>
        </div>

        <p v-if="error" class="error">{{ error }}</p>
      </div>

      <div>
        <!-- 积分排行榜 Top5 -->
        <div class="panel">
          <h2>积分排行榜 <span class="muted" style="font-size:13px;font-weight:normal">Top 5</span></h2>
          <p class="muted">按当前积分排名，同分时胜局多者列前。</p>
          <div class="list">
            <div v-for="(u, i) in leaderboard" :key="u.userId" class="rank-row">
              <span class="rank-medal" :class="'rank-' + (i + 1)">{{ i + 1 }}</span>
              <span class="rank-name">{{ u.nickname }}</span>
              <span class="rank-score">{{ u.points }} 分</span>
            </div>
            <p v-if="!leaderboard.length" class="muted">暂无排行数据</p>
          </div>
        </div>

        <div class="panel" style="margin-top:20px">
          <h2>我的历史对局</h2>
          <p class="muted">仅显示你创建或参与过的对局，点击可逐步回放。</p>
          <div class="list">
            <div v-for="g in history" :key="g.id" class="list-item">
              <div>
                <div>{{ g.players.red }} <span class="muted">vs</span> {{ g.players.black }}</div>
                <div class="muted">{{ g.moveCount }} 手 · {{ g.result ? g.result.label : '已结束' }}</div>
              </div>
              <button @click="openReplay(g.id)">回放</button>
            </div>
            <p v-if="!history.length" class="muted">暂无历史对局</p>
          </div>
        </div>
      </div>
    </div>
  </div>
</template>
