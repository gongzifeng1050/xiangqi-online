import { defineStore } from 'pinia'
import { api, getToken, setToken, setUser, clearAuth, savedUser } from '../api.js'

export const useSession = defineStore('session', {
  state: () => ({
    token: getToken(),
    user: savedUser(),
    points: 0,        // 当前积分
    totalSignin: 0,   // 累计签到次数
    wins: 0,          // 胜局数
    draws: 0,         // 和局数
    losses: 0,        // 负局数
    signedToday: false, // 今日是否已签到
    pointsPending: false, // 签到请求处理中
    pointsVersion: 0     // 积分版本号：签到/结算落库后递增，供排行榜等组件联动刷新
  }),
  getters: {
    loggedIn: (s) => !!s.token && !!s.user
  },
  actions: {
    async authenticate (path, field, value, password) {
      const data = await api(path, { method: 'POST', body: { [field]: value, password }, auth: false })
      this.token = data.token
      this.user = { ...data.user, nickname: data.user.username }
      setToken(data.token)
      setUser(this.user)
      return this.user
    },
    async login (id, password) { return this.authenticate('/auth/login', 'id', id, password) },
    async register (username, password) { return this.authenticate('/auth/register', 'username', username, password) },
    async changeNickname (nickname) {
      const data = await api('/users/me/nickname', { method: 'PATCH', body: { nickname } })
      this.user = { ...this.user, nickname: data.user.nickname }
      setUser(this.user)
    },
    // 读取积分与签到状态（Redis 优先、MySQL 兜底，由后端决定）
    async loadPoints () {
      try {
        const data = await api('/points/me')
        // 积分数字变化时递增版本号，触发排行榜等依赖组件刷新
        if (data.points !== this.points) this.pointsVersion++
        this.points = data.points
        this.totalSignin = data.totalSignin ?? 0
        this.wins = data.wins ?? 0
        this.draws = data.draws ?? 0
        this.losses = data.losses ?? 0
        this.signedToday = !!data.signedToday
        return data
      } catch { return null }
    },
    // 每日签到 +1：后端异步发 MQ，返回 accepted 后延迟拉取落库结果
    async signin () {
      if (this.pointsPending || this.signedToday) return false
      this.pointsPending = true
      try {
        const data = await api('/points/signin', { method: 'POST' })
        if (data.status === 'accepted') this.signedToday = true
        // MQ 消费有延迟，两次刷新确保拿到落库后的真值（数字变化会自动递增 pointsVersion）
        setTimeout(() => this.loadPoints().catch(() => {}), 1000)
        setTimeout(() => this.loadPoints().catch(() => {}), 2500)
        return data
      } finally {
        this.pointsPending = false
      }
    },
    async logout () {
      try { await api('/users/logout', { method: 'POST' }) } catch { /* 忽略 */ }
      this.token = null
      this.user = null
      this.points = 0
      this.totalSignin = 0
      this.wins = 0
      this.draws = 0
      this.losses = 0
      this.signedToday = false
      clearAuth()
    }
  }
})
