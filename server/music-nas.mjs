// 飞牛音乐对接（不依赖 music-add）：直连 go-music-dl(:19010) 搜索/下载 + 飞牛音乐 unix socket 建歌单/加歌
import http from 'http'
import fs from 'fs'
import path from 'path'
import { execFileSync } from 'child_process'

const MDL = process.env.MUSICDL_BASE || 'http://192.168.10.10:19010/music'
const SOCK = process.env.FNOS_SOCKET || '/host/run/trim_music.socket'
const MUSIC_DIR = process.env.MUSIC_DIR || '/music'   /* 挂载的曲库目录（可写） */
const MIN_BYTES = 300 * 1024   /* 小于 300KB 的"音频"基本是版权提示/试听片段，直接丢弃 */
const FNOS_DB = process.env.FNOS_DB || '/host/usr/local/apps/@appdata/trim.music/db/music.db'
function userToken(name) {
  const nm = String(name || '').trim()
  if (!nm) return ''
  try {
    const esc = nm.replace(/'/g, "''")
    /* 飞牛音乐 token 存在 user_token 表（一个账号可能多条，取未过期的最新一条） */
    const raw = execFileSync('sqlite3', ['-readonly', '-json', FNOS_DB,
      `SELECT t.token, t.expired_at FROM user_token t JOIN user u ON u.id = t.user_id ` +
      `WHERE u.name = '${esc}' ORDER BY t.id DESC LIMIT 30`], { timeout: 6000 }).toString().trim()
    if (!raw) return ''
    const rows = JSON.parse(raw)
    const now = Date.now()
    for (const r of rows) {
      const ex = String(r.expired_at || '').replace(' ', 'T').replace(/(\.\d{3})\d+/, '$1')
      const ts = Date.parse(ex)
      if (!ex || isNaN(ts) || ts > now) return r.token
    }
    return ''
  } catch (e) { return '' }
}

let FNOS_TOKEN = ''
try { FNOS_TOKEN = fs.readFileSync(new URL('./fnos-token.txt', import.meta.url), 'utf8').trim() } catch (e) {}

const META_DIR = path.join(MUSIC_DIR, '.hh-meta')
const TASKS_FILE = path.join(META_DIR, 'nas-tasks.json')
const tasks = new Map()
try {
  fs.mkdirSync(META_DIR, { recursive: true })
  for (const t of JSON.parse(fs.readFileSync(TASKS_FILE, 'utf8'))) tasks.set(t.id, t)
} catch (e) {}
/* 载入时去掉重复的排队任务（同一歌单同一首歌只留一条） */
function dedupeTasks() {
  const seen = new Map()
  for (const t of [...tasks.values()]) {
    if (t.status !== 'queued' && t.status !== 'running') continue
    const k = (t.playlistGuid || '') + '|' + norm2(t.title)
    const prev = seen.get(k)
    if (prev) { tasks.delete(t.id) } else { seen.set(k, t.id) }
  }
}
function saveTasks() { try { fs.mkdirSync(META_DIR, { recursive: true }); fs.writeFileSync(TASKS_FILE, JSON.stringify([...tasks.values()].slice(-400))) } catch (e) {} }
function newTask(title, artist, playlistGuid, playlistName, token) {
  const id = Math.random().toString(36).slice(2, 10)
  const t = { id, title, artist, status: 'queued', error: '', created: Date.now(),
    playlistGuid: playlistGuid || '', playlistName: playlistName || '', username: token ? '' : '' }
  tasks.set(id, t); saveTasks(); return t
}

/* 下载队列：最多 3 路并发，逐首：搜歌→下载→等飞牛扫到→加入歌单 */
const dlQueue = []
let dlRunning = 0
const DL_MAX = 5
function enqueueTask(t, it, tok) {
  dlQueue.push({ t, it, tok })
  try { if (dlQueue.length === 1 || dlQueue.length % 50 === 0) console.log('[nas] enqueue, queue=' + dlQueue.length + ' running=' + dlRunning) } catch (e) {}
  pumpQueue()
}
function pumpQueue() {
  while (dlRunning < DL_MAX && dlQueue.length) {
    const job = dlQueue.shift()
    dlRunning++
    runPlaylistTask(job.t, job.it, job.tok).catch(() => {}).then(() => { dlRunning--; pumpQueue() })
  }
}
/* 容器重启后把还没跑完的任务重新排上（token 按账号重新查） */
function resumeTasks() {
  dedupeTasks()
  const pending = [...tasks.values()].filter(t => (t.status === 'running' || t.status === 'queued') && t.playlistGuid)
  console.log('[nas] resumeTasks pending=' + pending.length + ' queue=' + dlQueue.length)
  for (const t of pending) {
    const tok = t.username ? userToken(t.username) : ''
    const tk = tok || FNOS_TOKEN
    if (!tk) continue
    t.status = 'queued'
    enqueueTask(t, { name: t.title, singer: t.artist }, tk)
  }
  if (pending.length) saveTasks()
}
const sleep = ms => new Promise(r => setTimeout(r, ms))

function norm2(s) {
  return String(s || '').toLowerCase().replace(/[\s\u3000]/g, '')
    .replace(/[·・.,，。'"“”‘’!！?？\-_~～&+()（）\[\]【】]/g, '')
}
const VARIANT = /伴奏|伴唱|纯音乐|instrumental|DJ|慢摇|变速|环绕|现场|Live|片段|改编|remix|合唱|女声版|翻唱|cover|抖音|降调|降速/i

/* ---------------- 飞牛音乐（unix socket） ---------------- */
function fnosReq(method, path, body, token) {
  return new Promise((resolve, reject) => {
    const data = body != null ? Buffer.from(JSON.stringify(body)) : null
    const req = http.request({
      socketPath: SOCK,
      path: '/music/api/v1' + path,
      method,
      headers: {
        'Content-Type': 'application/json',
        Authorization: (token || FNOS_TOKEN),
        ...(data ? { 'Content-Length': data.length } : {}),
      },
      timeout: 20000,
    }, (res) => {
      let s = ''
      res.setEncoding('utf8')
      res.on('data', c => { s += c })
      res.on('end', () => {
        let j = null
        try { j = JSON.parse(s) } catch (e) { return reject(new Error('飞牛音乐返回非JSON: ' + s.slice(0, 120))) }
        if (j.code && j.code !== 0) return reject(new Error('飞牛音乐 ' + j.code + ': ' + j.msg))
        resolve(j.data)
      })
    })
    req.on('timeout', () => req.destroy(new Error('飞牛音乐接口超时')))
    req.on('error', e => reject(new Error('飞牛音乐接口不可达: ' + e.message)))
    if (data) req.write(data)
    req.end()
  })
}
const fnosPlaylists = (tok) => fnosReq('GET', '/playlist/list', null, tok).then(d => (d && d.list) || [])
const fnosCreatePlaylist = (tok, name) => fnosReq('POST', '/playlist/create', { name }, tok)
const fnosSearchTracks = (tok, q) => fnosReq('GET', '/search/track?q=' + encodeURIComponent(q) + '&page=1&size=20', null, tok).then(d => (d && d.list) || [])
const fnosAddTracks = (tok, guid, trackGuids) => fnosReq('POST', '/playlist/add-track', { guid, trackGUIDs: trackGuids }, tok)
async function fnosPlaylistTracksAll(tok, guid) {
  const out = []
  for (let page = 1; page <= 40; page++) {
    const d = await fnosReq('GET', '/track/playlist-detail/list?playlistGUID=' + encodeURIComponent(guid) + '&page=' + page + '&size=100&sort=', null, tok)
    const list = (d && d.list) || []
    out.push(...list)
    const total = Number((d && d.total) || 0)
    if (!list.length || (total && out.length >= total)) break
  }
  return out
}
const fnosPlaylistTracks = (tok, guid) => fnosPlaylistTracksAll(tok, guid)

function pickFnos(list, name, singer) {
  const nn = norm2(name), ns = norm2(singer)
  if (!nn) return null
  let best = null, bs = 0
  for (const t of list) {
    const title = String(t.title || '')
    const artists = (t.artists || []).map(a => a.name || '').join(' ')
    const raw = title + ' ' + artists
    const tn = norm2(title)
    let s = 0
    if (tn === nn) s += 10
    else if (tn.startsWith(nn) || tn.includes(nn)) s += 6
    else continue
    if (ns && norm2(raw).includes(ns)) s += 5
    if (VARIANT.test(raw) && !VARIANT.test(name + ' ' + (singer || ''))) s -= 8
    if (s > bs) { bs = s; best = t }
  }
  return bs >= 10 ? best : null
}

/* ---------------- go-music-dl ---------------- */
function htmlUnesc(s) {
  return String(s || '').replace(/&#34;|&quot;/g, '"').replace(/&#39;|&#x27;/g, "'")
    .replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&amp;/g, '&')
}
async function mdlSearch(q) {
  const u = MDL + '/search?q=' + encodeURIComponent(q) + '&type=song&sources=netease&sources=qq&sources=kuwo&sources=migu'
  const r = await fetch(u, { headers: { 'User-Agent': 'homehub/1.0' } })
  if (!r.ok) return []
  const html = await r.text()
  const out = []
  const re = /<li\b[^>]*class="[^"]*song-card[^"]*"[^>]*>/g
  let m
  while ((m = re.exec(html))) {
    const map = {}
    m[0].replace(/data-([a-z-]+)=(?:"([^"]*)"|'([^']*)')/g, (_, k, a, b) => { map[k] = htmlUnesc(a != null ? a : b); return '' })
    if (!map.id) continue
    out.push({
      id: map.id, source: map.source || 'netease', name: map.name || '', artist: map.artist || '',
      album: map.album || '', duration: parseInt(String(map.duration || '0').replace(/\D/g, ''), 10) || 0,
      cover: map.cover || '', extra: map.extra || '',
    })
  }
  return out
}
function pickMdl(cards, name, singer) {
  const nn = norm2(name), ns = norm2(singer)
  if (!nn) return null
  const srcBad = VARIANT.test(String(name || '') + ' ' + String(singer || ''))
  let best = null, bs = 0
  for (const c of cards) {
    const tn = norm2(c.name), ta = norm2(c.artist)
    let s = 0
    if (tn === nn) s += 8
    else if (tn && (tn.includes(nn) || nn.includes(tn))) s += 4
    else continue
    if (ns && (ta.includes(ns) || ns.includes(ta) || tn.includes(ns))) s += 5
    if (!srcBad && VARIANT.test((c.name || '') + ' ' + (c.artist || ''))) s -= 6
    if (s > bs) { bs = s; best = c }
  }
  return bs >= 8 ? best : null
}
async function searchMdlBest(name, singer) {
  const q = [name, singer].filter(Boolean).join(' ')
  const cards = await mdlSearch(q)
  return pickMdl(cards, name, singer)
}
function sanitizeName(s) {
  return String(s || '').replace(/[\\/:*?"<>|\r\n\t]/g, ' ').replace(/\s+/g, ' ').trim().slice(0, 120)
}
function extOf(ct) {
  ct = String(ct || '').toLowerCase()
  if (ct.includes('flac')) return '.flac'
  if (ct.includes('mp4') || ct.includes('m4a')) return '.m4a'
  if (ct.includes('wav')) return '.wav'
  if (ct.includes('ogg')) return '.ogg'
  return '.mp3'
}
async function mdlDownload(c) {
  const qs = new URLSearchParams({
    id: c.id, source: c.source, name: c.name, artist: c.artist || '',
    album: c.album || '', cover: c.cover || '', extra: c.extra || '',
  }).toString()
  const r = await fetch(MDL + '/download?' + qs, { headers: { 'User-Agent': 'homehub/1.0' } })
  if (!r.ok) throw new Error('下载失败 ' + r.status)
  const ct = r.headers.get('content-type') || ''
  if (ct.includes('json') || ct.includes('html') || ct.includes('text/')) {
    const t = await r.text().catch(() => '')
    throw new Error('音源返回异常：' + t.slice(0, 80).replace(/\s+/g, ' '))
  }
  const buf = Buffer.from(await r.arrayBuffer())
  if (!buf.length) throw new Error('下载内容为空')
  if (buf.length < MIN_BYTES) throw new Error('文件只有 ' + Math.round(buf.length / 1024) + 'KB，疑似版权提示/试听片段，已丢弃')
  const title = sanitizeName(c.name || '未知歌曲')
  const artist = sanitizeName(c.artist || '')
  const base = (artist ? title + ' - ' + artist : title).slice(0, 150)
  const dir = MUSIC_DIR
  let file = path.join(dir, base + extOf(ct))
  try {
    if (fs.existsSync(file)) return { ok: true, skipped: true, file }
    fs.mkdirSync(dir, { recursive: true })
    /* 先写 .part 再改名，避免飞牛扫到半截文件 */
    const tmp = file + '.part'
    fs.writeFileSync(tmp, buf)
    fs.renameSync(tmp, file)
  } catch (e) {
    throw new Error('写入曲库失败：' + (e.message || e))
  }
  return { ok: true, size: buf.length, file }
}

/* ---------------- 对外接口 ---------------- */

/** 收藏的歌 → 直接下载进 NAS 曲库（go-music-dl 落盘 /vol2/1000/video/music，飞牛音乐自动入库） */
export async function nasLogin(name) {
  const nm = String(name || '').trim()
  if (!nm) return { ok: false, code: 400, error: '请输入飞牛音乐账号' }
  const tok = userToken(nm)
  if (!tok) return { ok: false, code: 401, error: '没有这个飞牛音乐账号' }
  try {
    const pls = await fnosPlaylists(tok)
    return { ok: true, user: nm, playlists: pls.length }
  } catch (e) {
    return { ok: false, code: 401, error: '飞牛音乐校验失败：' + (e.message || e) }
  }
}

export async function nasImport(username, items) {
  if (!Array.isArray(items) || !items.length) throw new Error('没有歌曲')
  let queued = 0
  const notFound = []
  const queue = items.slice()
  const workers = Array.from({ length: Math.min(3, queue.length) }, async () => {
    while (queue.length) {
      const it = queue.shift()
      try {
        const c = await searchMdlBest(it.name, it.singer)
        if (!c) { notFound.push({ name: it.name || '', singer: it.singer || '' }); continue }
        await mdlDownload(c)
        queued++
      } catch (e) {
        notFound.push({ name: it.name || '', singer: it.singer || '' })
      }
    }
  })
  await Promise.all(workers)
  return { ok: true, queued, notFound, taskIds: [] }
}

/* 飞牛歌单里的一条曲目 → 一组归一化 key（兼容「歌名 - 歌手」写法） */
function fnosTrackKeys(t) {
  const title = String(t.title || '').trim()
  const artists = ((t.artists || []).map(a => a.name || '').join(' ')).trim()
  const i = title.lastIndexOf(' - ')
  const base = i > 0 ? title.slice(0, i).trim() : title
  const sing = i > 0 ? title.slice(i + 3).trim() : artists
  const keys = new Set()
  if (title) keys.add(norm2(title))
  if (base) keys.add(norm2(base))
  if (base || sing) { keys.add(norm2(base + sing)); keys.add(norm2(sing + base)) }
  return keys
}
function fnosHasTrack(keys, name, singer) {
  const nm = norm2(name), ns = norm2(singer || '')
  if (!nm) return false
  if (keys.has(nm)) return true
  if (keys.has(norm2(String(name || '') + String(singer || '')))) return true
  for (const k of keys) {
    if (!k) continue
    if (k === nm) return true
    if (k.startsWith(nm) && (!ns || k.includes(ns))) return true
  }
  return false
}

/** 歌单 → 飞牛音乐歌单：曲库已有直接加；缺的后台下载，等飞牛扫到再自动加入 */
export async function nasPlaylist(username, playlistName, items) {
  const name = String(playlistName || '我的收藏').trim()
  if (!Array.isArray(items) || !items.length) throw new Error('没有歌曲')
  const tok = userToken(username)
  if (!tok) throw new Error('请先在音乐设置里登录飞牛音乐账号')
  const pls = await fnosPlaylists(tok)
  let target = pls.find(p => p && p.name === name && !String(p.guid || '').startsWith('online:'))
  if (!target) {
    const c = await fnosCreatePlaylist(tok, name)
    target = { guid: c && c.guid, name: (c && c.name) || name }
    if (!target.guid) throw new Error('新建歌单失败')
  }
  let have = new Set()
  try {
    (await fnosPlaylistTracks(tok, target.guid)).forEach(t => { fnosTrackKeys(t).forEach(k => have.add(k)) })
  } catch (e) {}

  let added = 0
  let existing = 0
  const downloading = []
  const toAdd = []
  for (const it of items) {
    const nm = norm2(it.name)
    if (fnosHasTrack(have, it.name, it.singer)) { existing++; continue }
    let best = null
    try {
      best = pickFnos(await fnosSearchTracks(tok, [it.name, it.singer].filter(Boolean).join(' ')), it.name, it.singer)
    } catch (e) {}
    if (best) { toAdd.push(best.guid); have.add(nm) }
    else downloading.push(it)
  }
  if (toAdd.length) { await fnosAddTracks(tok, target.guid, toAdd); added = toAdd.length }

  /* 去重：同一个歌单里已经在排队/下载中的歌不再重复建任务（多次点「补全」也不会爆队列） */
  const busy = new Map()
  for (const t of tasks.values()) {
    if ((t.status === 'queued' || t.status === 'running') && t.playlistGuid === target.guid) {
      busy.set(norm2(t.title), t.id)
    }
  }
  const taskIds = []
  let skipped = 0
  for (const it of downloading) {
    const k = norm2(it.name || '')
    if (k && busy.has(k)) { skipped++; continue }
    const t = newTask(it.name || '', it.singer || '', target.guid, target.name || name)
    t.username = String(username || '').trim()
    busy.set(k, t.id)
    taskIds.push(t.id)
    enqueueTask(t, it, tok)
  }
  return {
    ok: true, playlistName: target.name || name, playlistGuid: target.guid,
    added, existing, downloading: downloading.length - skipped, queued: taskIds.length, skipped, taskIds,
  }
}

async function runPlaylistTask(t, it, tok) {
  t.status = 'running'; t.attempts = (t.attempts || 0) + 1; saveTasks()
  const playlistGuid = t.playlistGuid
  try {
    const c = await searchMdlBest(it.name, it.singer)
    if (!c) throw new Error('没搜到可下载的音源')
    await mdlDownload(c)
    let best = null
    for (let i = 0; i < 25; i++) {
      await sleep(4000)
      try {
        best = pickFnos(await fnosSearchTracks(tok, [it.name, it.singer].filter(Boolean).join(' ')), it.name, it.singer)
      } catch (e) {}
      if (best) break
    }
    if (!best) throw new Error('下载后飞牛曲库还没扫到（稍后可再导一次）')
    await fnosAddTracks(tok, playlistGuid || '', [best.guid])
    t.status = 'done'
  } catch (e) {
    t.status = 'failed'
    t.error = e.message || String(e)
  }
  saveTasks()
}

/** 后台任务状态（看哪些还没下完/失败） */
export async function nasTasks(username) {
  const items = [...tasks.values()].sort((a, b) => b.created - a.created).slice(0, 80)
    .map(t => ({ id: t.id, status: t.status, title: t.title, artist: t.artist, error: t.error || '',
      attempts: t.attempts || 0,
      playlist: t.playlistName || '', playlistGuid: t.playlistGuid || '', username: t.username || '' }))
  return { ok: true, items }
}

/** 补下失败任务：attempts < maxAttempts 的自动重试；force=true 则清零计数全部重试 */
export async function nasRetryFailed(username, { force = false, maxAttempts = 3 } = {}) {
  const uname = String(username || '').trim()
  if (!uname) throw new Error('缺少账号')
  const tok = userToken(uname) || FNOS_TOKEN
  if (!tok) throw new Error('请先在音乐设置里登录飞牛音乐账号')
  const busy = new Set([...tasks.values()]
    .filter(t => t.status === 'queued' || t.status === 'running')
    .map(t => (t.playlistGuid || '') + '|' + norm2(t.title)))
  let queued = 0, kept = 0, skipped = 0
  for (const t of [...tasks.values()]) {
    if (t.status !== 'failed') continue
    if (t.username && t.username !== uname) continue
    if (!force && (t.attempts || 0) >= maxAttempts) { kept++; continue }
    const k = (t.playlistGuid || '') + '|' + norm2(t.title)
    if (busy.has(k)) { skipped++; continue }
    busy.add(k)
    if (force) t.attempts = 0
    t.username = t.username || uname
    t.status = 'queued'; t.error = ''
    saveTasks()
    enqueueTask(t, { name: t.title, singer: t.artist }, tok)
    queued++
  }
  return { ok: true, queued, stillFailed: kept, skipped }
}

/** 停止重试：删掉失败任务（之后不再提示、不再自动补） */
export function nasDismissFailed(username) {
  const uname = String(username || '').trim()
  let removed = 0
  for (const t of [...tasks.values()]) {
    if (t.status !== 'failed') continue
    if (uname && t.username && t.username !== uname) continue
    tasks.delete(t.id); removed++
  }
  if (removed) saveTasks()
  return { ok: true, removed }
}


/* ---------------- 曲库管理（列出 / 删除保护 / 一键去重） ---------------- */
const AUDIO_EXTS = new Set(['.mp3', '.flac', '.m4a', '.wav', '.ape', '.ogg', '.aac', '.wma'])
let _libCache = { t: 0, list: null }

function normStrict(s) {   /* 去重口径：保留括号内容（版本不同不算重复） */
  return String(s || '').toLowerCase().replace(/[\s\u3000]/g, '')
    .replace(/[·・.,，。'"“”‘’!！?？\-_~～&+]/g, '')
}
function walkAudio(dir, root) {
  const out = []
  let ents = []
  try { ents = fs.readdirSync(dir, { withFileTypes: true }) } catch (e) { return out }
  for (const e of ents) {
    const full = path.join(dir, e.name)
    if (e.isDirectory()) { out.push(...walkAudio(full, root)); continue }
    if (!e.isFile()) continue
    const ext = path.extname(e.name).toLowerCase()
    if (!AUDIO_EXTS.has(ext)) continue
    const rel = path.relative(root, full)
    const parts = rel.split(path.sep)
    let title, artist
    if (parts.length >= 2) { title = path.basename(e.name, path.extname(e.name)); artist = parts[parts.length - 2] }
    else {
      const stem = path.basename(e.name, path.extname(e.name))
      const i = stem.lastIndexOf(' - ')
      if (i > 0) { title = stem.slice(0, i).trim(); artist = stem.slice(i + 3).trim() }
      else { title = stem; artist = '' }
    }
    let size = 0, mtime = 0
    try { const st = fs.statSync(full); size = st.size; mtime = st.mtimeMs } catch (e) {}
    out.push({ key: rel, title, artist, size, mtime })
  }
  return out
}
function scanLibrary(force) {
  const now = Date.now()
  if (!force && _libCache.list && now - _libCache.t < 30000) return _libCache.list
  const list = walkAudio(MUSIC_DIR, MUSIC_DIR)
  _libCache = { t: now, list }
  return list
}

/** 查这首歌出现在哪些账号的哪些歌单里（直接查飞牛音乐 SQLite，和 music-add 的逻辑一致） */
function whoHasTrack(title) {
  if (!title) return {}
  const esc = String(title).replace(/'/g, "''")
  const sql = `SELECT p.name, COALESCE(u.name,'') FROM playlist_track pt ` +
    `JOIN playlist p ON p.id = pt.playlist_id JOIN track t ON t.id = pt.track_id ` +
    `LEFT JOIN user u ON u.id = pt.user_id WHERE t.title = '${esc}'`
  const out = {}
  const raw = execFileSync('sqlite3', ['-readonly', '-json', FNOS_DB, sql], { timeout: 8000 }).toString().trim()
  if (!raw) return out
  let rows = []
  try { rows = JSON.parse(raw) } catch (e) { return out }
  for (const r of rows) {
    const pname = String(r.name || '').trim() || '(未命名)'
    const uname = String(r['COALESCE(u.name,\'\')'] || '').trim() || '未知账号'
    ;(out[uname] = out[uname] || []).push(pname)
  }
  return out
}

/** 删除前的歌单保护：别人歌单里 → 拒绝；自己歌单里 → 需要 confirm */
function guardDelete(title, confirm, owner) {
  const owners = whoHasTrack(title)
  const others = Object.keys(owners).filter(u => u !== owner)
  if (others.length) {
    const detail = others.map(u => `${u} 的歌单「${owners[u].join('、')}」`).join('；')
    return { code: 403, error: '这首歌还在别人的歌单里，不允许删除：' + detail }
  }
  const mine = owners[owner]
  if (mine && mine.length && !confirm) {
    return { code: 409, error: '这首歌在你的歌单「' + mine.join('、') + '」里，确认要删除吗？' }
  }
  return null
}

function needLogin(username) {
  const u = String(username || '').trim()
  if (!u || !userToken(u)) return { ok: false, code: 401, error: '请先在音乐设置里登录飞牛音乐账号' }
  return null
}

export async function nasLibrary(page = 1, size = 30, q = '', username = '') {
  const na = needLogin(username); if (na) return na
  const kw = String(q || '').trim().toLowerCase()
  let rows = scanLibrary(true)
  if (kw) rows = rows.filter(it => it.title.toLowerCase().includes(kw) || (it.artist || '').toLowerCase().includes(kw))
  rows = rows.slice().sort((a, b) => (b.mtime || 0) - (a.mtime || 0))
  const per = Math.max(1, Math.min(100, Number(size) || 30))
  const pg = Math.max(1, Number(page) || 1)
  const start = (pg - 1) * per
  return {
    ok: true, total: rows.length, page: pg, size: per,
    pages: Math.ceil(rows.length / per),
    items: rows.slice(start, start + per).map(it => ({ key: it.key, title: it.title, artist: it.artist })),
  }
}

export async function nasLibraryDelete(key, confirm, username = '') {
  const na = needLogin(username); if (na) return na
  const rel = String(key || '').trim()
  if (!rel || rel.includes('..') || rel.startsWith('/')) throw new Error('非法路径')
  const full = path.resolve(MUSIC_DIR, rel)
  if (!full.startsWith(path.resolve(MUSIC_DIR) + path.sep)) throw new Error('非法路径')
  if (!fs.existsSync(full)) throw new Error('文件不存在')
  const parts = rel.split(path.sep)
  const title = parts.length >= 2 ? path.basename(full, path.extname(full))
    : (() => { const st = path.basename(full, path.extname(full)); const i = st.lastIndexOf(' - '); return i > 0 ? st.slice(0, i).trim() : st })()
  const g = guardDelete(title, !!confirm, String(username || '').trim())
  if (g) return { ok: false, ...g }
  fs.unlinkSync(full)
  try { const lrc = full.replace(/\.[^.]+$/, '.lrc'); if (fs.existsSync(lrc)) fs.unlinkSync(lrc) } catch (e) {}
  try { if (fs.readdirSync(path.dirname(full)).length === 0) fs.rmdirSync(path.dirname(full)) } catch (e) {}
  _libCache = { t: 0, list: null }
  return { ok: true, key: rel }
}

export async function nasLibraryDups(username = '') {
  const na = needLogin(username); if (na) return na
  const list = scanLibrary(true)
  const g = new Map()
  for (const it of list) {
    const k = normStrict(it.title) + '|' + normStrict(it.artist)
    if (!g.has(k)) g.set(k, [])
    g.get(k).push(it)
  }
  const groups = []
  for (const arr of g.values()) {
    if (arr.length < 2) continue
    arr.sort((a, b) => (b.size || 0) - (a.size || 0))
    groups.push({ keep: arr[0], dups: arr.slice(1) })
  }
  return { ok: true, total: groups.reduce((n, x) => n + x.dups.length, 0), groups }
}

function sqlEsc2(s) { return String(s).replace(/'/g, "''").replace(/[\\%_]/g, m => '\\' + m) }
function dbQuery2(sql) {
  try {
    const raw = execFileSync('sqlite3', ['-readonly', '-json', FNOS_DB, sql], { timeout: 8000 }).toString().trim()
    return raw ? JSON.parse(raw) : []
  } catch (e) { return [] }
}
/* 某个曲库文件（相对 key）在飞牛 DB 里对应的 track guid 列表 */
function trackGuidsByKey(key) {
  return dbQuery2(`SELECT t.guid AS tguid FROM track t JOIN audio_file af ON af.id = t.audio_file_id ` +
    `WHERE af.path LIKE '%/${sqlEsc2(key)}' ESCAPE '\\'`)
}
/* 某个曲库文件被哪些飞牛歌单引用 */
function playlistRefsByKey(key) {
  return dbQuery2(`SELECT p.guid AS plguid, p.name AS plname, COALESCE(u.name,'') AS uname ` +
    `FROM playlist_track pt JOIN playlist p ON p.id = pt.playlist_id JOIN track t ON t.id = pt.track_id ` +
    `JOIN audio_file af ON af.id = t.audio_file_id LEFT JOIN user u ON u.id = pt.user_id ` +
    `WHERE af.path LIKE '%/${sqlEsc2(key)}' ESCAPE '\\'`)
}

/** 一键去重：删重复文件前，先把引用它的歌单改指向保留的那首，避免歌单掉歌 */
export async function nasLibraryDedup(username = '') {
  const { groups } = await nasLibraryDups(username)
  if (!groups) return { ok: false, code: 401, error: '请先在音乐设置里登录飞牛音乐账号' }
  let removed = 0
  const skipped = []
  const migrated = []
  for (const grp of groups) {
    const keepKey = grp.keep.key
    let keepGuids = null
    for (const d of grp.dups) {
      try {
        const refs = playlistRefsByKey(d.key)
        if (refs.length) {
          if (!keepGuids) keepGuids = trackGuidsByKey(keepKey).map(r => r.tguid).filter(Boolean)
          if (!keepGuids || !keepGuids.length) {
            skipped.push({ key: d.key, error: '保留的那首在飞牛曲库里还没索引，没动它' })
            continue
          }
          let migOk = true
          for (const r of refs) {
            if (!r.plguid) continue
            const tok = userToken(r.uname) || FNOS_TOKEN
            try { await fnosAddTracks(tok, r.plguid, [keepGuids[0]]) }
            catch (e) { migOk = false; skipped.push({ key: d.key, error: '歌单改指向失败（' + (r.plname || '') + '）：' + (e.message || e) }) }
          }
          if (!migOk) continue
          migrated.push({ key: d.key, refs: refs.length })
        }
        const full = path.resolve(MUSIC_DIR, d.key)
        if (!full.startsWith(path.resolve(MUSIC_DIR) + path.sep)) { skipped.push({ key: d.key, error: '非法路径' }); continue }
        if (!fs.existsSync(full)) { skipped.push({ key: d.key, error: '文件不存在' }); continue }
        fs.unlinkSync(full)
        try { const lrc = full.replace(/\.[^.]+$/, '.lrc'); if (fs.existsSync(lrc)) fs.unlinkSync(lrc) } catch (e) {}
        try { if (fs.readdirSync(path.dirname(full)).length === 0) fs.rmdirSync(path.dirname(full)) } catch (e) {}
        removed++
      } catch (e) { skipped.push({ key: d.key, error: e.message || String(e) }) }
    }
  }
  _libCache = { t: 0, list: null }
  return { ok: true, removed, skipped, migrated }
}

/** 飞牛音乐的歌单列表（带曲目数，detail 里拿不到就用列表给的） */
export async function nasPlaylists(username) {
  const na = needLogin(username); if (na) return na
  const tok = userToken(String(username || '').trim())
  try {
    const pls = await fnosPlaylists(tok)
    const items = []
    for (const p of (pls || [])) {
      const guid = String(p.guid || '')
      if (!guid || guid.startsWith('online:')) continue
      let count = (typeof p.trackCount === 'number') ? p.trackCount : (typeof p.track_count === 'number' ? p.track_count : null)
      if (count == null) {
        try { const d = await fnosReq('GET', '/playlist/detail?guid=' + encodeURIComponent(guid), null, tok); count = d && d.trackCount } catch (e) {}
      }
      items.push({ guid, name: String(p.name || '未命名'), count })
    }
    return { ok: true, items }
  } catch (e) {
    return { ok: false, error: '读取飞牛歌单失败：' + (e.message || e) }
  }
}

/** 某个飞牛歌单里的曲目（带上本地曲库文件 key，能直接播） */
export async function nasPlaylistTracks(username, guid) {
  const na = needLogin(username); if (na) return na
  const tok = userToken(String(username || '').trim())
  const g = String(guid || '').trim()
  if (!g) return { ok: false, error: '缺少歌单 guid' }
  try {
    const raw = await fnosPlaylistTracks(tok, g)
    const lib = scanLibrary(false)
    const loose = (x) => String(x || '').toLowerCase().replace(/\([^)]*\)|（[^）]*）|\[[^\]]*\]/g, '')
      .replace(/[\s\u3000·・.,，。'"“”‘’!！?？\-_~～&+]/g, '')
    const byTitle = new Map()
    const byLoose = new Map()
    const put = (k, it) => { if (k && !byTitle.has(k)) byTitle.set(k, it) }
    const putL = (k, it) => { if (k && !byLoose.has(k)) byLoose.set(k, it) }
    for (const it of lib) {
      put(normStrict(it.title), it)
      put(normStrict(it.title + (it.artist || '')), it)
      /* 文件名常写成「歌名 - 歌手」：两种拼法都建索引，按歌名也能命中 */
      const i = it.title.lastIndexOf(' - ')
      const base = i > 0 ? it.title.slice(0, i) : it.title
      const sing = i > 0 ? it.title.slice(i + 3) : (it.artist || '')
      if (i > 0) { put(normStrict(base), it); put(normStrict(sing + base), it) }
      putL(loose(base), it); putL(loose(base + sing), it); putL(loose(it.title), it)
    }
    const items = (raw || []).map(t => {
      const title = String(t.title || '')
      const artists = (t.artists || []).map(a => a.name || '').join('、')
      const ti = title.lastIndexOf(' - ')
      const baseTitle = ti > 0 ? title.slice(0, ti) : title
      let hit = byTitle.get(normStrict(title)) || byTitle.get(normStrict(title + artists))
        || byTitle.get(normStrict(baseTitle)) || byTitle.get(normStrict(baseTitle + artists))
        || byLoose.get(loose(baseTitle)) || byLoose.get(loose(baseTitle + artists)) || byLoose.get(loose(title))
      if (!hit) {
        /* 最后一步：宽松包含匹配（任一边包含对方即可） */
        const lt = loose(baseTitle)
        if (lt.length >= 2) {
          for (const [k, it] of byLoose) {
            if (k && (k === lt || k.includes(lt) || lt.includes(k))) { hit = it; break }
          }
        }
      }
      hit = hit || null
      return {
        name: title,
        singer: artists,
        key: hit ? hit.key : '',
        seconds: Math.round((t.duration || 0) / 1000),
        guid: t.guid || '',
      }
    })
    return { ok: true, total: items.length, items, playable: items.filter(x => x.key).length }
  } catch (e) {
    return { ok: false, error: '读取飞牛歌单曲目失败：' + (e.message || e) }
  }
}

/** 删除飞牛音乐里的歌单（取消同步用；不动曲库文件） */
export async function nasPlaylistDelete(username, guid) {
  const na = needLogin(username); if (na) return na
  const tok = userToken(String(username || '').trim())
  const g = String(guid || '').trim()
  if (!g) return { ok: false, error: '缺少歌单 guid' }
  try {
    await fnosReq('POST', '/playlist/delete', { guid: g }, tok)
    return { ok: true, guid: g }
  } catch (e) {
    return { ok: false, error: '删除飞牛歌单失败：' + (e.message || e) }
  }
}

/** 曲库文件安全路径（key -> 绝对路径） */
export function nasResolveKey(key) {
  const rel = String(key || '').trim()
  if (!rel || rel.includes('..') || rel.startsWith('/')) throw new Error('非法路径')
  const full = path.resolve(MUSIC_DIR, rel)
  if (!full.startsWith(path.resolve(MUSIC_DIR) + path.sep)) throw new Error('非法路径')
  if (!fs.existsSync(full)) throw new Error('文件不存在')
  return full
}

export const NAS_MUSIC_DIR = MUSIC_DIR

/** 按歌名/歌手在本地曲库反查 key（老数据/缺 key 时兜底播放用） */
export function nasResolveByName(name, singer) {
  const nn = String(name || '').trim()
  if (!nn) return { ok: false, error: '缺少歌名' }
  const lib = scanLibrary(false)
  const target = normStrict(nn)
  const base = target.includes('-') ? target.split('-')[0] : target
  let hit = lib.find(it => normStrict(it.title) === target)
  if (!hit) hit = lib.find(it => normStrict(it.title).includes(target) || target.includes(normStrict(it.title)))
  if (!hit) hit = lib.find(it => { const t = normStrict(it.title); return t && (t.includes(base) || base.includes(t)) })
  if (!hit) return { ok: false, error: '曲库里没找到这首歌' }
  return { ok: true, key: hit.key, title: hit.title, artist: hit.artist }
}

/* 启动时把上次没跑完的下载任务续上 */
try { setTimeout(resumeTasks, 3000) } catch (e) {}
