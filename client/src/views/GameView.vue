<script setup>
import { ref, computed, onMounted, onUnmounted, nextTick } from 'vue'
import { api, sseUrl } from '../api.js'
import Board from '../components/Board.vue'

const props = defineProps({ gameId: { type: String, required: true } })
const emit = defineEmits(['back', 'replay', 'finished'])
let lastStatus = null // 用于对局结束时通知父组件刷新积分

const state = ref(null)
const selected = ref(null)
const targets = ref([])
const hint = ref(null)
const status = ref('')
const chatText = ref('')
const chatBox = ref(null)
let es = null

const sideName = (s) => s === 'red' ? '红方' : '黑方'

async function load () {
  state.value = await api('/games/' + props.gameId + '/state')
}

function connect () {
  es = new EventSource(sseUrl(props.gameId))
  es.addEventListener('state', async (e) => {
    state.value = JSON.parse(e.data)
    // 对局由进行中变为结束：通知父组件刷新积分（结算经 MQ 异步落库）
    if (lastStatus !== 'finished' && state.value.status === 'finished') {
      emit('finished')
    }
    lastStatus = state.value.status
    await nextTick()
    if (chatBox.value) chatBox.value.scrollTop = chatBox.value.scrollHeight
  })
}

onMounted(async () => {
  await load()
  connect()
})
onUnmounted(() => { if (es) es.close() })

const hintText = computed(() => {
  if (!state.value) return ''
  if (state.value.status === 'finished') return '对局结束：' + (state.value.result?.label || '')
  if (!state.value.you) return '你正在观战'
  return state.value.you === state.value.turn
    ? (state.value.inCheck ? '轮到你走棋，你的将/帅正被将军！' : '轮到你走棋')
    : '等待 ' + sideName(state.value.turn) + ' 落子'
})

async function explain (pos) {
  selected.value = pos
  const data = await api('/games/' + props.gameId + '/explain?x=' + pos[0] + '&y=' + pos[1])
  targets.value = data
  const illegal = data.filter(t => !t.legal)
  status.value = illegal.length ? '提示：' + illegal[0].text : ''
}

async function pick (pos) {
  status.value = ''
  const g = state.value
  if (!g || g.status !== 'playing') return
  if (g.you !== g.turn) { status.value = '还没轮到你走棋'; return }

  if (!selected.value) {
    const p = g.board[pos[1]][pos[0]]
    if (p && p.side === g.you) await explain(pos)
    return
  }

  const target = targets.value.find(t => t.legal && t.to[0] === pos[0] && t.to[1] === pos[1])
  if (target) {
    try {
      const r = await api('/games/' + props.gameId + '/move', {
        method: 'POST', body: { from: selected.value, to: target.to }
      })
      status.value = '走子成功：' + r.notation
      selected.value = null
      targets.value = []
      hint.value = null
    } catch (e) { status.value = e.message }
    return
  }

  const p = g.board[pos[1]][pos[0]]
  if (p && p.side === g.you) await explain(pos)
  else { selected.value = null; targets.value = [] }
}

async function askHint () {
  try {
    hint.value = await api('/games/' + props.gameId + '/hint')
    status.value = '建议走法：' + hint.value.notation + '（搜索 ' + hint.value.nodes + ' 个节点）'
  } catch (e) { status.value = e.message }
}

async function sendChat () {
  if (!chatText.value.trim()) return
  try {
    await api('/games/' + props.gameId + '/chat', { method: 'POST', body: { text: chatText.value } })
    chatText.value = ''
  } catch (e) { status.value = e.message }
}

async function action (name, body = {}) {
  try {
    await api('/games/' + props.gameId + '/' + name, { method: 'POST', body })
    if (name === 'resign' || body.action === 'accept') emit('replay', state.value)
  } catch (e) { status.value = e.message }
}

async function undoMove () {
  try {
    const r = await api('/games/' + props.gameId + '/undo', { method: 'POST', body: {} })
    status.value = '已悔棋，撤回 ' + r.undone + ' 步'
    selected.value = null
    targets.value = []
    hint.value = null
  } catch (e) { status.value = e.message }
}
</script>

<template>
  <div v-if="state" class="grid2">
    <div>
      <div class="row" style="justify-content:space-between">
        <div class="status">{{ hintText }}</div>
        <div class="muted">邀请码 <b>{{ state.inviteCode }}</b></div>
      </div>
      <div class="board-wrap">
        <Board
          :board="state.board"
          :selected="selected"
          :targets="targets"
          :hint="hint"
          :last-move="state.lastMove"
          @pick="pick" />
      </div>
      <p class="status">{{ status }}</p>
      <div class="row">
        <button @click="askHint">智能提示</button>
        <button @click="undoMove" :disabled="!state.moves || state.moves.length === 0">悔棋</button>
        <button @click="selected=null; targets=[]; hint=null">清除选择</button>
        <button @click="action('draw',{action:'offer'})">提和</button>
        <button @click="action('draw',{action:'accept'})">应和</button>
        <button @click="action('resign')">认输</button>
        <button @click="emit('back')">返回大厅</button>
      </div>
      <p class="muted" style="font-size:12px">人机对战悔棋撤回你的上一步与电脑应手；双人对战只能撤回自己刚走的一步。</p>
    </div>

    <div>
      <div class="panel">
        <h3>规则落点提示</h3>
        <p class="muted">点击己方棋子查看全部候选落点与中文规则说明；绿色圆点为合法落点。</p>
        <div v-if="targets.length" class="hint-box">
          <div v-for="(t,i) in targets" :key="i">
            <span class="tag" :style="{background: t.legal ? '#cfe8d2' : '#f2d5d2'}">
              {{ t.legal ? '可走' : '不可走' }}
            </span>
            落点 ({{ t.to[0] }}, {{ t.to[1] }}) — {{ t.text }}
          </div>
        </div>
        <p v-else class="muted">尚未选中棋子</p>
      </div>

      <div class="panel" style="margin-top:20px">
        <h3>对局消息</h3>
        <div ref="chatBox" class="chat">
          <div v-for="(m,i) in state.messages" :key="i" :class="{ sys: m.system }">
            <b v-if="!m.system">{{ m.name }}：</b>{{ m.text }}
          </div>
        </div>
        <div class="row" style="margin-top:8px">
          <input v-model="chatText" placeholder="发送消息" style="flex:1" @keyup.enter="sendChat" />
          <button @click="sendChat">发送</button>
        </div>
      </div>
    </div>
  </div>
</template>
