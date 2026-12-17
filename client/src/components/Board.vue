<script setup>
import { computed } from 'vue'

const props = defineProps({
  board: { type: Array, required: true },
  selected: { type: Array, default: null },
  targets: { type: Array, default: () => [] },
  hint: { type: Object, default: null },
  lastMove: { type: Object, default: null },
  readonly: { type: Boolean, default: false }
})
const emit = defineEmits(['pick'])

const LABELS = {
  red: { king: '帅', advisor: '仕', elephant: '相', horse: '马', rook: '车', cannon: '炮', pawn: '兵' },
  black: { king: '将', advisor: '士', elephant: '象', horse: '马', rook: '车', cannon: '炮', pawn: '卒' }
}
const X = (x) => 40 + x * 52.5
const Y = (y) => 40 + y * 52.5
const rows = Array.from({ length: 10 }, (_, i) => i)
const cols = Array.from({ length: 9 }, (_, i) => i)

const dots = computed(() => props.targets.filter(t => t.legal).map(t => t.to))
const equals = (a, b) => !!a && !!b && a[0] === b[0] && a[1] === b[1]

function onClick (e) {
  if (props.readonly) return
  const rect = e.currentTarget.getBoundingClientRect()
  const px = (e.clientX - rect.left) / rect.width * 500
  const py = (e.clientY - rect.top) / rect.height * 560
  const x = Math.round((px - 40) / 52.5)
  const y = Math.round((py - 40) / 52.5)
  if (x >= 0 && x <= 8 && y >= 0 && y <= 9) emit('pick', [x, y])
}
</script>

<template>
  <svg class="board" viewBox="0 0 500 560" @click="onClick">
    <rect x="6" y="6" width="488" height="548" rx="6" fill="#e8c98f" stroke="#9a6b35" stroke-width="3"/>
    <rect x="16" y="16" width="468" height="528" fill="#f0d8a8" stroke="#b1834a" stroke-width="1"/>

    <g stroke="#7a5327" stroke-width="1.2">
      <line v-for="y in rows" :key="'h'+y" :x1="X(0)" :y1="Y(y)" :x2="X(8)" :y2="Y(y)"/>
      <line v-for="x in cols" :key="'vl'+x" v-show="x===0||x===8" :x1="X(x)" :y1="Y(0)" :x2="X(x)" :y2="Y(9)"/>
      <line v-for="x in cols" :key="'vu'+x" v-show="x!==0&&x!==8" :x1="X(x)" :y1="Y(0)" :x2="X(x)" :y2="Y(4)"/>
      <line v-for="x in cols" :key="'vd'+x" v-show="x!==0&&x!==8" :x1="X(x)" :y1="Y(5)" :x2="X(x)" :y2="Y(9)"/>
      <line :x1="X(3)" :y1="Y(0)" :x2="X(5)" :y2="Y(2)"/>
      <line :x1="X(5)" :y1="Y(0)" :x2="X(3)" :y2="Y(2)"/>
      <line :x1="X(3)" :y1="Y(7)" :x2="X(5)" :y2="Y(9)"/>
      <line :x1="X(5)" :y1="Y(7)" :x2="X(3)" :y2="Y(9)"/>
    </g>

    <text :x="X(2)" :y="Y(4.5)" font-size="22" fill="#7a5327" text-anchor="middle">楚河</text>
    <text :x="X(6)" :y="Y(4.5)" font-size="22" fill="#7a5327" text-anchor="middle">汉界</text>

    <g v-if="lastMove">
      <circle :cx="X(lastMove.from[0])" :cy="Y(lastMove.from[1])" r="24" fill="none" stroke="#4a90e2" stroke-width="2" stroke-dasharray="4 3"/>
      <circle :cx="X(lastMove.to[0])" :cy="Y(lastMove.to[1])" r="24" fill="none" stroke="#4a90e2" stroke-width="2"/>
    </g>

    <g v-if="hint">
      <circle :cx="X(hint.from[0])" :cy="Y(hint.from[1])" r="26" fill="none" stroke="#e08b1a" stroke-width="3"/>
      <circle :cx="X(hint.to[0])" :cy="Y(hint.to[1])" r="26" fill="none" stroke="#e08b1a" stroke-width="3"/>
    </g>

    <g v-for="d in dots" :key="'d'+d[0]+'-'+d[1]">
      <circle :cx="X(d[0])" :cy="Y(d[1])" r="7" fill="#3f9a4e" opacity="0.85"/>
    </g>

    <g v-for="row in rows" :key="'r'+row">
      <g v-for="col in cols" :key="'c'+row+'-'+col">
        <g v-if="board[row][col]">
          <circle
            :cx="X(col)" :cy="Y(row)" r="22"
            :fill="equals(selected,[col,row]) ? '#ffe6a8' : '#f7e7c4'"
            :stroke="board[row][col].side === 'red' ? '#b3261e' : '#2a2a2a'"
            stroke-width="2.5"/>
          <circle
            v-if="equals(selected,[col,row])"
            :cx="X(col)" :cy="Y(row)" r="26" fill="none" stroke="#e0a92c" stroke-width="2"/>
          <text
            :x="X(col)" :y="Y(row)+8" font-size="25" font-weight="bold" text-anchor="middle"
            :fill="board[row][col].side === 'red' ? '#b3261e' : '#2a2a2a'">
            {{ LABELS[board[row][col].side][board[row][col].type] }}
          </text>
        </g>
      </g>
    </g>
  </svg>
</template>

<style scoped>
.board { width: 100%; max-width: 500px; display: block; margin: 0 auto; border-radius: 6px; }
</style>
