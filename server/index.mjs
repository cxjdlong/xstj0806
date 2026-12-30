import http from 'http'
import { Readable } from 'stream'
import fs from 'fs'
import path from 'path'
import { fileURLToPath } from 'url'
import { searchWy, getCharts, getChart, getLyric, CHART_SOURCES } from './music.mjs'
import { getLx } from './lx.mjs'
import { getNas } from './nas.mjs'
import { getWeather } from './weather.mjs'
import { nasImport, nasPlaylist, nasTasks, nasLibrary, nasLibraryDelete, nasLibraryDups, nasLibraryDedup, nasLogin } from './music-nas.mjs'

const DRAMA_BASE = process.env.DRAMA_BASE || 'http://192.168.10.10:19131'

const __dirname = path.dirname(fileURLToPath(import.meta.url))
const WEB = path.join(__dirname, '..', 'web')
const PORT = Number(process.env.PORT || 19020)

const MIME = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'application/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.png': 'image/png',
  '.jpg': 'image/jpeg',
  '.ico': 'image/x-icon',
  '.webmanifest': 'application/manifest+json',
  '.apk': 'application/vnd.android.package-archive',
}

const cache = new Map()
function cached(key, ttl, fn) {
  const now = Date.now()
  const hit = cache.get(key)
  if (hit && now - hit.t < ttl) return hit.p
  const p = fn().catch(err => { cache.delete(key); throw err })
  cache.set(key, { t: now, p })
  return p
}

function sendJson(res, code, data) {
  const body = JSON.stringify(data)
  res.writeHead(code, {
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': Buffer.byteLength(body),
    'Cache-Control': 'no-store',
    'Access-Control-Allow-Origin': '*',
  })
  res.end(body)
}

function readBody(req) {
  return new Promise((resolve) => {
    let d = ''
    req.on('data', (c) => { d += c; if (d.length > 2 * 1024 * 1024) { try { req.destroy() } catch (e) {} } })
    req.on('end', () => resolve(d))
  })
}

const ALARM_LOG = []
const ALARM_LOG_FILE = '/app/alarmlog/alarm-log.jsonl'
function alarmLogAppend(rec) {
  try {
    fs.mkdirSync('/app/alarmlog', { recursive: true })
    fs.appendFileSync(ALARM_LOG_FILE, JSON.stringify(rec) + '\n')
  } catch (e) { }
}
function alarmLogLoad() {
  try {
    if (!fs.existsSync(ALARM_LOG_FILE)) return
    const lines = fs.readFileSync(ALARM_LOG_FILE, 'utf-8').trim().split('\n').filter(Boolean)
    for (const l of lines.slice(-300)) {
      try { ALARM_LOG.push(JSON.parse(l)) } catch (e) { }
    }
  } catch (e) { }
}
alarmLogLoad()

async function handleApi(req, res, url) {
  const p = url.pathname
  try {
    if (p === '/api/health') return sendJson(res, 200, { ok: true, ts: Date.now() })

    /* 闹钟排查日志：手机端备忘录页把关键状态回报上来（POST 记一条，GET 看最近 300 条） */
    if (p === '/api/hh/alarm-log') {
      if (req.method === 'POST') {
        const raw = await readBody(req)
        let j = {}
        try { j = JSON.parse(raw || '{}') } catch (e) { j = { raw: String(raw).slice(0, 500) } }
        const rec = { t: Date.now(), ua: String(req.headers['user-agent'] || '').slice(0, 120), ...j }
        ALARM_LOG.push(rec)
        if (ALARM_LOG.length > 300) ALARM_LOG.splice(0, ALARM_LOG.length - 300)
        alarmLogAppend(rec)
        console.log('[alarm-log]', JSON.stringify(rec))
        return sendJson(res, 200, { ok: true })
      }
      return sendJson(res, 200, { ok: true, list: ALARM_LOG })
    }

    if (p === '/api/music/search') {
      const kw = (url.searchParams.get('kw') || '').trim()
      const limit = Math.min(50, Number(url.searchParams.get('limit')) || 30)
      if (!kw) return sendJson(res, 400, { ok: false, error: '缺少 kw' })
      const data = await cached('s:' + kw + ':' + limit, 5 * 60 * 1000, () => searchWy(kw, limit))
      return sendJson(res, 200, { ok: true, ...data })
    }

    if (p === '/api/music/sources') {
      return sendJson(res, 200, { ok: true, list: CHART_SOURCES })
    }

    if (p === '/api/music/charts') {
      const src = (url.searchParams.get('source') || 'wy').toLowerCase()
      const data = await cached('charts:' + src, 12 * 60 * 60 * 1000, () => getCharts(src))
      return sendJson(res, 200, { ok: true, ...data })
    }

    if (p === '/api/music/chart') {
      const id = (url.searchParams.get('id') || '').trim()
      const src = (url.searchParams.get('source') || 'wy').toLowerCase()
      if (!/^\d+$/.test(id)) return sendJson(res, 400, { ok: false, error: '缺少榜单 id' })
      const data = await cached('c:' + src + ':' + id, 10 * 60 * 1000, () => getChart(id, src))
      return sendJson(res, 200, { ok: true, id, source: src, ...data })
    }

    if (p === '/api/music/url') {
      const q = url.searchParams
      const source = (q.get('source') || 'wy').toLowerCase()
      const songmid = q.get('songmid') || q.get('id') || ''
      const quality = q.get('quality') || '128k'
      if (!songmid) return sendJson(res, 400, { ok: false, error: '缺少 songmid' })
      const lx = getLx()
      const nc = q.get('nc') || ''
      const key = `u:${source}:${songmid}:${quality}:${q.get('hash')||''}`
      const args = {
        source, songmid, quality,
        name: q.get('name') || '',
        singer: q.get('singer') || '',
        interval: q.get('interval') || '',
        albumName: q.get('album') || q.get('albumName') || '',
        hash: q.get('hash') || '',
        strMediaMid: q.get('strmedia') || '',
        albumId: q.get('albumid') || '',
      }
      const u = nc ? await lx.getMusicUrl(args) : await cached(key, 3 * 60 * 1000, () => lx.getMusicUrl(args))
      return sendJson(res, 200, { ok: true, url: u, source, songmid, quality })
    }

    if (p === '/api/music/lyric') {
      const q = url.searchParams
      const data = await cached('l:' + (q.get('source') || 'wy') + ':' + (q.get('songmid') || '') + ':' + (q.get('name') || ''), 12 * 60 * 60 * 1000, () => getLyric({
        source: (q.get('source') || 'wy').toLowerCase(),
        songmid: q.get('songmid') || '',
        name: q.get('name') || '',
        singer: q.get('singer') || '',
      }))
      return sendJson(res, 200, { ok: true, ...data })
    }

    if (p === '/api/music/nas/import' && req.method === 'POST') {
      let j = {}
      try { j = JSON.parse((await readBody(req)) || '{}') } catch (e) { return sendJson(res, 400, { ok: false, error: '参数错误' }) }
      const out = await nasImport(j.username, j.items || [])
      return sendJson(res, 200, out)
    }
    if (p === '/api/music/nas/playlist' && req.method === 'POST') {
      let j = {}
      try { j = JSON.parse((await readBody(req)) || '{}') } catch (e) { return sendJson(res, 400, { ok: false, error: '参数错误' }) }
      const out = await nasPlaylist(j.username, j.name || '我的收藏', j.items || [])
      return sendJson(res, 200, out)
    }
    if (p === '/api/music/nas/login' && req.method === 'POST') {
      let j = {}
      try { j = JSON.parse((await readBody(req)) || '{}') } catch (e) { return sendJson(res, 400, { ok: false, error: '参数错误' }) }
      return sendJson(res, 200, await nasLogin(j.name));
    }
    if (p === '/api/music/nas/library') {
      const q = url.searchParams
      const out = await nasLibrary(Number(q.get('page')) || 1, Number(q.get('size')) || 30, q.get('q') || '', q.get('username') || '')
      return sendJson(res, 200, out)
    }
    if (p === '/api/music/nas/library/delete' && req.method === 'POST') {
      let j = {}
      try { j = JSON.parse((await readBody(req)) || '{}') } catch (e) { return sendJson(res, 400, { ok: false, error: '参数错误' }) }
      const out = await nasLibraryDelete(j.key, !!j.confirm, j.username || '')
      return sendJson(res, 200, out)
    }
    if (p === '/api/music/nas/library/dups') {
      return sendJson(res, 200, await nasLibraryDups(url.searchParams.get('username') || ''))
    }
    if (p === '/api/music/nas/library/dedup' && req.method === 'POST') {
      let j = {}
      try { j = JSON.parse((await readBody(req)) || '{}') } catch (e) {}
      return sendJson(res, 200, await nasLibraryDedup(j.username || ''))
    }
    if (p === '/api/music/nas/tasks') {
      const out = await nasTasks(url.searchParams.get('username') || '')
      return sendJson(res, 200, out)
    }

    if (p.startsWith('/api/drama/')) {
      const rest = p.slice('/api/drama'.length)
      const target = DRAMA_BASE + '/api' + rest + (url.search || '')
      const hdr = { 'Accept-Encoding': 'identity' }
      if (req.headers.range) hdr.Range = req.headers.range
      const r = await fetch(target, { headers: hdr })
      const ct = r.headers.get('content-type') || 'application/octet-stream'
      const isMedia = p.includes('/stream/') || p.includes('/tc/')
      if (!isMedia) {
        const buf = Buffer.from(await r.arrayBuffer())
        res.writeHead(r.status, { 'Content-Type': ct, 'Content-Length': buf.length, 'Access-Control-Allow-Origin': '*', 'Cache-Control': 'no-store' })
        res.end(buf)
        return
      }
      const h = { 'Content-Type': ct, 'Access-Control-Allow-Origin': '*', 'Cache-Control': 'no-store' }
      for (const k of ['content-length', 'content-range', 'accept-ranges']) {
        const v = r.headers.get(k); if (v) h[k] = v
      }
      res.writeHead(r.status, h)
      if (r.body) Readable.fromWeb(r.body).pipe(res); else res.end()
      return
    }

    if (p === '/api/weather') {
      const q = url.searchParams
      return sendJson(res, 200, await getWeather({ lat: q.get('lat'), lon: q.get('lon'), city: q.get('city') || '' }))
    }

    if (p === '/api/nas') {
      return sendJson(res, 200, { ok: true, ...getNas() })
    }

    return sendJson(res, 404, { ok: false, error: '接口不存在' })
  } catch (e) {
    console.error('[api]', p, e && e.message)
    return sendJson(res, 502, { ok: false, error: (e && e.message) || '请求失败' })
  }
}

function serveStatic(res, pathname) {
  let rel = pathname === '/' ? '/shell.html' : pathname
  try { rel = decodeURIComponent(rel) } catch (e) {}
  const full = path.normalize(path.join(WEB, rel))
  if (!full.startsWith(WEB)) { res.writeHead(403); return res.end('forbidden') }
  fs.readFile(full, (err, buf) => {
    if (err) {
      res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8' })
      return res.end('not found')
    }
    const ext = path.extname(full).toLowerCase()
    const headers = {
      'Content-Type': MIME[ext] || 'application/octet-stream',
      'Content-Length': buf.length,
      'Cache-Control': ext === '.html' ? 'no-store, no-cache, must-revalidate' : 'public, max-age=300',
      'Pragma': 'no-cache',
      'Expires': '0',
    }
    /* apk: 直接当附件下载（点链接就存文件，不在浏览器里打开） */
    if (ext === '.apk') {
      headers['Content-Disposition'] = 'attachment; filename="' + path.basename(full) + '"'
      headers['Content-Type'] = 'application/vnd.android.package-archive'
      headers['Cache-Control'] = 'no-store'
    }
    res.writeHead(200, headers)
    res.end(buf)
  })
}

const server = http.createServer((req, res) => {
  const url = new URL(req.url, 'http://localhost')
  /* 一键下载短链：/dl、/download、/apk 直接吐 APK 字节（不跳转，避免反代下相对跳转失效） */
  if (url.pathname === '/dl' || url.pathname === '/download' || url.pathname === '/apk') {
    try {
      const buf = fs.readFileSync(path.join(WEB, 'homehub-nonas.apk'))
      res.writeHead(200, {
        'Content-Type': 'application/vnd.android.package-archive',
        'Content-Length': buf.length,
        'Content-Disposition': 'attachment; filename="homehub-nonas.apk"',
        'Cache-Control': 'no-store',
      })
      return res.end(buf)
    } catch (e) {
      res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8' })
      return res.end('apk not found')
    }
  }
  if (url.pathname.startsWith('/api/')) {
    if (req.method === 'OPTIONS') {
      res.writeHead(204, {
        'Access-Control-Allow-Origin': '*',
        'Access-Control-Allow-Methods': 'GET,POST,OPTIONS',
        'Access-Control-Allow-Headers': 'Content-Type',
      })
      return res.end()
    }
    handleApi(req, res, url)
    return
  }
  serveStatic(res, url.pathname)
})

server.listen(PORT, '0.0.0.0', () => {
  console.log(`homeHub server listening on :${PORT}`)
  // 预热音源
  try { getLx() } catch (e) { console.error(e) }
})
