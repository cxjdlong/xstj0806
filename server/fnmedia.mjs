/* 飞牛影视(trim.media, 端口 8005) API 客户端：账号登录 + authx 签名 + 目录/详情/播放/图片/HLS 代理 */
import crypto from 'crypto'
import fs from 'fs'

const BASE = process.env.FNMEDIA_BASE || 'http://192.168.10.10:8005'
const SECRET = 'NDzZTVxnRKP8Z0jXg1VAMonaG8akvh'
const APIKEY = '16CCEB3D-AB42-077D-36A1-F355324E4237'
const USER = process.env.FNMEDIA_USER || 'long'
const PASS = process.env.FNMEDIA_PASS || '123456'
const TOKFILE = '/tmp/hh-fnmedia-tok.json'
const md5 = (s) => crypto.createHash('md5').update(String(s)).digest('hex')

let tok = ''
try { tok = JSON.parse(fs.readFileSync(TOKFILE, 'utf8')).token || '' } catch (e) {}

export async function fnLogin() {
  const r = await fetch(BASE + '/v/api/v1/login', {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username: USER, password: PASS }),
  })
  const d = await r.json().catch(() => null)
  if (!d || !d.data || !d.data.token) throw new Error('飞牛影视登录失败: ' + ((d && d.msg) || r.status))
  tok = d.data.token
  try { fs.writeFileSync(TOKFILE, JSON.stringify({ token: tok, at: Date.now() })) } catch (e) {}
  return tok
}

function buildQuery(params) {
  if (!params) return ''
  return Object.keys(params).filter(k => params[k] != null).sort()
    .map(k => encodeURIComponent(k) + '=' + encodeURIComponent(String(params[k]))).join('&')
}

function authx(method, path, qs, bodyStr) {
  let o
  if (method === 'GET') {
    let a = qs || ''
    try { a = decodeURIComponent(a) } catch (e) {}
    o = md5(a)
  } else {
    o = md5(bodyStr || '')
  }
  const nonce = String(Math.floor(Math.random() * 900000) + 100000)
  const ts = String(Date.now())
  const sign = md5([SECRET, path, nonce, ts, o, APIKEY].join('_'))
  return `nonce=${nonce}&timestamp=${ts}&sign=${sign}`
}

export async function fnApi(method, path, opts = {}) {
  if (!tok) await fnLogin()
  const qs = buildQuery(opts.params)
  const bodyStr = opts.body != null ? JSON.stringify(opts.body) : ''
  let lastErr = null
  for (let attempt = 0; attempt < 2; attempt++) {
    const url = BASE + path + (qs ? '?' + qs : '')
    const headers = { 'Content-Type': 'application/json', authx: authx(method, path, qs, bodyStr), Cookie: 'Trim-MC-token=' + tok }
    let r, txt, d
    try {
      r = await fetch(url, { method, headers, body: method === 'GET' ? undefined : bodyStr })
      txt = await r.text()
      try { d = JSON.parse(txt) } catch (e) { d = null }
    } catch (e) {
      lastErr = e; continue
    }
    if (d && d.code === 0) return d.data
    lastErr = new Error((d && d.msg) || ('接口异常 ' + r.status))
    if (attempt === 0) { await fnLogin(); continue }
  }
  throw lastErr || new Error('飞牛影视接口失败')
}

/* ---------- 数据 ---------- */
const CACHE = new Map()
function ck(key, ttl, fn) {
  const now = Date.now()
  const hit = CACHE.get(key)
  if (hit && now - hit.t < ttl) return hit.p
  const p = fn().catch(e => { CACHE.delete(key); throw e })
  CACHE.set(key, { t: now, p })
  return p
}

export const imgUrl = (p, w) => p ? `/api/film/img?p=${encodeURIComponent(p)}&w=${w || 400}` : ''
const vstr = (v) => (v && String(v) !== '0') ? String(v) : ''

function mapItem(x) {
  let sub = ''
  if (x.type === 'TV') {
    const s = []
    if (x.number_of_seasons) s.push(x.number_of_seasons + ' 季')
    if (x.number_of_episodes) s.push(x.number_of_episodes + ' 集')
    sub = s.join(' · ')
  } else if (x.release_date) sub = x.release_date
  return {
    guid: x.guid,
    title: x.title || x.ancestor_name || x.tv_title || '',
    type: x.type,
    poster: imgUrl(x.poster || x.posters || (x.poster_list || [])[0], 400),
    vote: vstr(x.vote_average),
    year: (x.release_date || '').slice(0, 4),
    sub,
    watched: x.watched || 0,
    ts: Number(x.ts) || 0,
    date: x.air_date || x.release_date || '',
  }
}

export async function fnLibs() {
  return ck('libs', 5 * 60 * 1000, async () => {
    const arr = await fnApi('GET', '/v/api/v1/mediadb/list')
    return (arr || []).map(m => ({
      guid: m.guid, title: m.title, category: m.category,
      poster: imgUrl((m.posters || [])[0], 400),
    }))
  })
}

export async function fnLibItems(guid, page = 1, size = 60) {
  const all = await ck('libitems:' + guid, 3 * 60 * 1000, async () => {
    let out = [], p = 1
    for (let i = 0; i < 30; i++) {
      const d = await fnApi('POST', '/v/api/v1/item/list', { body: { ancestor_guid: guid, page: p, size: 100 } })
      const list = (d && d.list) || []
      out = out.concat(list)
      const total = (d && d.total) || 0
      if (!list.length || out.length >= total) break
      p++
    }
    /* 展示排序：最近更新的剧排最前 —— 用「最后一集的上线时间(air_date)」算 */
    const seasonToTv = new Map()
    out.forEach(x => { if (x.type === 'Season' && x.guid) seasonToTv.set(x.guid, x.parent_guid) })
    const latest = new Map()   /* tv guid → 最新一集日期 */
    out.forEach(x => {
      if (x.type !== 'Episode') return
      const tv = seasonToTv.get(x.parent_guid)
      const d = x.air_date || x.release_date || ''
      if (tv && d && (!latest.get(tv) || d > latest.get(tv))) latest.set(tv, d)
    })
    return out.filter(x => x.type !== 'Episode' && x.type !== 'Season').map(x => {
      const it = mapItem(x)
      it.latest = latest.get(x.guid) || it.date || ''
      return it
    }).sort((a, b) => {
      const da = String(a.latest || ''), db = String(b.latest || '')
      if (da !== db) return db.localeCompare(da)
      return (b.ts || 0) - (a.ts || 0)
    })
  })
  const start = (page - 1) * size
  return { total: all.length, list: all.slice(start, start + size) }
}

export async function fnDetail(guid) {
  const d = await fnApi('GET', '/v/api/v1/item/' + encodeURIComponent(guid))
  const out = {
    guid: d.guid, title: d.title || d.tv_title || '', overview: d.overview || '',
    type: d.type, poster: imgUrl(d.posters, 500), backdrop: imgUrl(d.backdrops, 900),
    vote: vstr(d.vote_average), year: (d.release_date || '').slice(0, 4),
    parent_guid: d.parent_guid || '',
    can_play: d.can_play, duration: d.duration || 0,
    seasons: [], none: [],
  }
  if (d.type === 'TV') {
    const s = await fnApi('POST', '/v/api/v1/item/list', { body: { parent_guid: guid, page: 1, size: 50 } })
    out.seasons = ((s && s.list) || []).map(x => ({
      guid: x.guid, title: x.title || ('第 ' + (x.season_number || 1) + ' 季'),
      season: x.season_number || 0,
      episodes: x.number_of_episodes || x.local_number_of_episodes || 0,
    }))
  }
  return out
}

export async function fnEpisodes(guid) {
  const r = await fnApi('POST', '/v/api/v1/item/list', { body: { parent_guid: guid, page: 1, size: 300 } })
  const out = ((r && r.list) || []).map((x, i) => ({
    guid: x.guid,
    title: x.title || ('第 ' + (x.episode_number || (i + 1)) + ' 集'),
    ep: Number(x.episode_number) || (i + 1),
    watched: x.watched || 0,
    duration: x.duration || 0,
  }))
  out.sort((a, b) => a.ep - b.ep)
  return out
}

export async function fnPlay(guid) {
  const sl = await fnApi('GET', '/v/api/v1/stream/list/' + encodeURIComponent(guid))
  const f = ((sl && sl.files) || [])[0]
  if (!f) throw new Error('没有可播放的文件')
  const vs = ((sl && sl.video_streams) || [])[0] || null
  const as = (sl && sl.audio_streams) || []
  /* 优先 AAC 音轨（eac3 多数浏览器解不了），没有再退回默认音轨 */
  const au = as.find(a => /aac/i.test(a.codec_name || '')) || as[0] || null
  /* 必须指定 video_encoder=h264：飞牛预设默认直传原片 HEVC，hls.js(MSE) 解不了会报 FRAG_PARSING_ERROR */
  const body = { media_guid: f.guid, video_encoder: 'h264', audio_encoder: 'aac' }
  if (vs) { body.video_guid = vs.guid; body.video_index = vs.index || 0 }
  if (au) { body.audio_guid = au.guid; body.audio_index = au.index }
  if (vs && (vs.height || 0) >= 1600) body.resolution = '1080p'
  const p = await fnApi('POST', '/v/api/v1/play/play', { body })
  if (!p || !p.play_link) throw new Error('取播放地址失败')
  return { link: p.play_link, file: f.file_name, size: f.size, vcodec: vs && vs.codec_name, acodec: au && au.codec_name }
}

export async function fnContinue(n = 12) {
  try {
    const arr = await fnApi('GET', '/v/api/v1/play/list')
    return (arr || []).slice(0, n).map(x => ({
      guid: x.guid,
      parent_guid: x.parent_guid || '',
      title: x.tv_title || x.title || '',
      episode: x.tv_title ? (x.title || '') : '',
      poster: imgUrl(x.poster || x.posters, 300),
      type: x.type,
    }))
  } catch (e) { return [] }
}

/* ---------- 原始字节代理（图片 / HLS / ts 分片） ---------- */
export async function fnRaw(pathWithQuery, range) {
  if (!tok) await fnLogin()
  const headers = { Cookie: 'Trim-MC-token=' + tok }
  if (range) headers.Range = range
  const r = await fetch(BASE + pathWithQuery, { headers })
  if (!r.ok && r.status !== 206) throw new Error('上游 ' + r.status)
  return r
}

export async function fnHls(u) {
  const r = await fnRaw(u)
  const txt = await r.text()
  const base = u.slice(0, u.lastIndexOf('/') + 1)
  return txt.split('\n').map(line => {
    const l = line.trim()
    if (!l || l.startsWith('#')) return line
    const abs = /^https?:|^\//.test(l) ? l : base + l
    return '/api/film/raw?u=' + encodeURIComponent(abs)
  }).join('\n')
}
