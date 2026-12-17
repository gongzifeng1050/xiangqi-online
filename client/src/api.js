const TOKEN_KEY = 'xq_token'
const USER_KEY = 'xq_user'
const GAME_KEY = 'xq_active_game'

export function getToken () { return localStorage.getItem(TOKEN_KEY) }
export function setToken (t) { localStorage.setItem(TOKEN_KEY, t) }
export function setUser (u) { localStorage.setItem(USER_KEY, JSON.stringify(u)) }
export function clearAuth () { localStorage.removeItem(TOKEN_KEY); localStorage.removeItem(USER_KEY); clearActiveGame() }
export function savedUser () { try { return JSON.parse(localStorage.getItem(USER_KEY) || 'null') } catch { return null } }

export function saveActiveGame (gameId) { localStorage.setItem(GAME_KEY, JSON.stringify({ gameId })) }
export function savedActiveGame () { try { return JSON.parse(localStorage.getItem(GAME_KEY) || 'null') } catch { return null } }
export function clearActiveGame () { localStorage.removeItem(GAME_KEY) }

export async function api (path, { method = 'GET', body, auth = true } = {}) {
  const headers = { 'Content-Type': 'application/json' }
  if (auth && getToken()) headers.Authorization = 'Bearer ' + getToken()
  const res = await fetch('/api' + path, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body)
  })
  let data = {}
  try { data = await res.json() } catch { /* 空响应 */ }
  if (!res.ok) throw new Error(data.error || ('请求失败 ' + res.status))
  return data
}

export function sseUrl (gameId) {
  return `/api/games/${gameId}/events?token=${encodeURIComponent(getToken() || '')}`
}
