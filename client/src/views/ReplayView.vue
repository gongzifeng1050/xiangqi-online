<script setup>
import { ref, computed, onUnmounted } from 'vue'
import Board from '../components/Board.vue'

const props = defineProps({ game: { type: Object, required: true } })
const emit = defineEmits(['back'])

const step = ref(0)
const playing = ref(false)
let timer = null

const total = computed(() => props.game.moves.length)
const board = computed(() => step.value === 0
  ? props.game.initialBoard
  : props.game.moves[step.value - 1]?.boardAfter || props.game.initialBoard)
const current = computed(() => step.value === 0 ? null : props.game.moves[step.value - 1])
const lastMove = computed(() => current.value ? { from: current.value.from, to: current.value.to } : null)

function stop () { if (timer) clearInterval(timer); timer = null; playing.value = false }
function toggle () {
  if (playing.value) return stop()
  if (step.value >= total.value) step.value = 0
  playing.value = true
  timer = setInterval(() => {
    if (step.value >= total.value) return stop()
    step.value += 1
  }, 900)
}
onUnmounted(stop)
</script>

<template>
  <div class="grid2">
    <div>
      <div class="row" style="justify-content:space-between">
        <h2>对局回放</h2>
        <div class="muted">第 {{ step }} / {{ total }} 手</div>
      </div>
      <div class="board-wrap">
        <Board :board="board" :last-move="lastMove" readonly />
      </div>
      <input type="range" min="0" :max="total" v-model.number="step" style="width:100%" />
      <div class="row">
        <button @click="stop(); step=0">起始</button>
        <button @click="stop(); step=Math.max(0,step-1)">上一步</button>
        <button @click="toggle">{{ playing ? '暂停' : '自动播放' }}</button>
        <button @click="stop(); step=Math.min(total,step+1)">下一步</button>
        <button @click="stop(); step=total">终局</button>
        <button @click="emit('back')">返回大厅</button>
      </div>
      <p class="status">{{ current ? '第 ' + step + ' 手：' + current.notation : '初始局面' }}</p>
    </div>
    <div class="panel">
      <h3>走子记录</h3>
      <div class="list">
        <div v-for="m in game.moves" :key="m.n" class="list-item"
             :style="{background: m.n === step ? '#f0dfc0' : ''}" @click="stop(); step=m.n">
          <span>{{ m.n }}. {{ m.notation }}</span>
          <span class="muted">{{ m.captured ? '吃' + m.captured : '' }}</span>
        </div>
      </div>
      <p class="muted" style="margin-top:12px">{{ game.result?.label || '对局已结束' }}</p>
    </div>
  </div>
</template>
