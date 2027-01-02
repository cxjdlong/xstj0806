import http from 'http'
import { Readable } from 'stream'
import fs from 'fs'
import path from 'path'
import { fileURLToPath } from 'url'
import { searchWy, getCharts, getChart, getLyric, CHART_SOURCES } from './music.mjs'
import { getLx } from './lx.mjs'
import { getNas } from './nas.mjs'
import { getWeather } from './weather.mjs'
import { chengduTraffic } from './traffic.mjs'
import { fnLibs, fnLibItems, fnDetail, fnEpisodes, fnPlay, fnContinue, fnRaw, fnHls, imgUrl } from './fnmedia.mjs'
import { nasImport, nasPlaylist, nasTasks, nasRetryFailed, nasDismissFailed, nasLibrary, nasLibraryDelete, nasLibraryDups, nasLibraryDedup, nasLogin, nasPlaylists, nasPlaylistTracks, nasPlaylistDelete, nasResolveKey, nasResolveByName } from './music-nas.mjs'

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

async function handleApi(req, res, url) {
  const p = url.pathname
  try {
    if (p === '/api/health') return sendJson(res, 200, { ok: true, ts: Date.now() })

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
      /* 飞牛曲库曲目：直接给本地流地址（不走在线音源，旧页面也能播） */
      if (source === 'nas') {
        let key = String(songmid).startsWith('nas:') ? String(songmid).slice(4) : ''
        if (!key) {
          const rr = nasResolveByName(q.get('name') || '', q.get('singer') || '')
          if (rr && rr.ok) key = rr.key
        }
        if (!key) return sendJson(res, 404, { ok: false, error: '曲库里没找到这首歌' })
        return sendJson(res, 200, { ok: true, url: '/api/music/nas/stream?key=' + encodeURIComponent(key), source: 'nas', songmid })
      }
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
    /* 飞牛歌单：列表 / 曲目 / 删除（取消同步） */
    if (p === '/api/music/nas/playlists') {
      return sendJson(res, 200, await nasPlaylists(url.searchParams.get('username') || ''))
    }
    if (p === '/api/music/nas/playlist-tracks') {
      return sendJson(res, 200, await nasPlaylistTracks(url.searchParams.get('username') || '', url.searchParams.get('guid') || ''))
    }
    if (p === '/api/music/nas/playlist/delete' && req.method === 'POST') {
      let j = {}
      try { j = JSON.parse((await readBody(req)) || '{}') } catch (e) { return sendJson(res, 400, { ok: false, error: '参数错误' }) }
      return sendJson(res, 200, await nasPlaylistDelete(j.username || '', j.guid || ''))
    }
    /* 曲库文件流（支持 Range，供飞牛歌单/本地曲库直接播放） */
    if (p === '/api/music/nas/stream') {
      let full
      try { full = nasResolveKey(url.searchParams.get('key') || '') } catch (e) { return sendJson(res, 404, { ok: false, error: (e && e.message) || '文件不存在' }) }
      const st = fs.statSync(full)
      const ext = path.extname(full).toLowerCase()
      const ct = MIME[ext] || 'audio/mpeg'
      const range = req.headers.range
      if (range) {
        const m = /bytes=([0-9]*)-([0-9]*)/.exec(range) || []
        let start = m[1] ? parseInt(m[1], 10) : 0
        let end = m[2] ? parseInt(m[2], 10) : st.size - 1
        if (isNaN(start) || start < 0) start = 0
        if (isNaN(end) || end >= st.size) end = st.size - 1
        if (start > end) { res.writeHead(416, { 'Content-Range': `bytes */${st.size}` }); return res.end() }
        res.writeHead(206, {
          'Content-Type': ct,
          'Content-Length': end - start + 1,
          'Content-Range': `bytes ${start}-${end}/${st.size}`,
          'Accept-Ranges': 'bytes',
          'Cache-Control': 'no-store',
        })
        return fs.createReadStream(full, { start, end }).pipe(res)
      }
      res.writeHead(200, { 'Content-Type': ct, 'Content-Length': st.size, 'Accept-Ranges': 'bytes', 'Cache-Control': 'no-store' })
      return fs.createReadStream(full).pipe(res)
    }
    if (p === '/api/music/nas/resolve') {
      return sendJson(res, 200, nasResolveByName(url.searchParams.get('name') || '', url.searchParams.get('singer') || ''))
    }
    if (p === '/api/music/nas/tasks') {
      const out = await nasTasks(url.searchParams.get('username') || '')
      return sendJson(res, 200, out)
    }
    if (p === '/api/music/nas/tasks/retry') {
      if (req.method !== 'POST') return sendJson(res, 405, { ok: false, error: 'method' })
      let body = {}
      try { body = JSON.parse((await readBody(req)) || '{}') } catch (e) { return sendJson(res, 400, { ok: false, error: '参数错误' }) }
      try { return sendJson(res, 200, await nasRetryFailed(body.username || '', { force: !!body.force })) }
      catch (e) { return sendJson(res, 400, { ok: false, error: e.message || String(e) }) }
    }
    if (p === '/api/music/nas/tasks/dismiss') {
      if (req.method !== 'POST') return sendJson(res, 405, { ok: false, error: 'method' })
      let body = {}
      try { body = JSON.parse((await readBody(req)) || '{}') } catch (e) { return sendJson(res, 400, { ok: false, error: '参数错误' }) }
      return sendJson(res, 200, nasDismissFailed(body.username || ''))
    }

    /* ---------- 飞牛影视（手机版） ---------- */
    if (p === '/api/film/libs') {
      return sendJson(res, 200, { ok: true, list: await fnLibs() })
    }
    if (p === '/api/film/lib') {
      const guid = url.searchParams.get('guid') || ''
      const page = Math.max(1, Number(url.searchParams.get('page')) || 1)
      const size = Math.min(100, Number(url.searchParams.get('size')) || 60)
      if (!guid) return sendJson(res, 400, { ok: false, error: '缺少 guid' })
      const d = await fnLibItems(guid, page, size)
      return sendJson(res, 200, { ok: true, ...d, page })
    }
    if (p === '/api/film/item') {
      const guid = url.searchParams.get('guid') || ''
      if (!guid) return sendJson(res, 400, { ok: false, error: '缺少 guid' })
      return sendJson(res, 200, { ok: true, ...(await fnDetail(guid)) })
    }
    if (p === '/api/film/eps') {
      const guid = url.searchParams.get('guid') || ''
      if (!guid) return sendJson(res, 400, { ok: false, error: '缺少 guid' })
      return sendJson(res, 200, { ok: true, list: await fnEpisodes(guid) })
    }
    if (p === '/api/film/play') {
      const guid = url.searchParams.get('guid') || ''
      if (!guid) return sendJson(res, 400, { ok: false, error: '缺少 guid' })
      const d = await fnPlay(guid)
      return sendJson(res, 200, { ok: true, ...d, hls: '/api/film/hls?u=' + encodeURIComponent(d.link) })
    }
    if (p === '/api/film/continue') {
      return sendJson(res, 200, { ok: true, list: await fnContinue() })
    }
    if (p === '/api/film/hls') {
      const u = url.searchParams.get('u') || ''
      if (!u.startsWith('/v/')) return sendJson(res, 400, { ok: false, error: 'bad u' })
      const txt = await fnHls(u)
      res.writeHead(200, { 'Content-Type': 'application/vnd.apple.mpegurl', 'Content-Length': Buffer.byteLength(txt), 'Cache-Control': 'no-store', 'Access-Control-Allow-Origin': '*' })
      return res.end(txt)
    }
    if (p === '/api/film/raw' || p === '/api/film/img') {
      let u = ''
      if (p === '/api/film/img') {
        const pp = url.searchParams.get('p') || ''
        const w = url.searchParams.get('w') || '400'
        if (!pp.startsWith('/')) return sendJson(res, 400, { ok: false, error: 'bad p' })
        u = '/v/api/v1/sys/img' + pp + '?w=' + encodeURIComponent(w)
      } else {
        u = url.searchParams.get('u') || ''
        if (!u.startsWith('/v/')) return sendJson(res, 400, { ok: false, error: 'bad u' })
      }
      const r = await fnRaw(u, req.headers.range)
      const h = { 'Content-Type': r.headers.get('content-type') || 'application/octet-stream', 'Cache-Control': p === '/api/film/img' ? 'public, max-age=86400' : 'no-store', 'Access-Control-Allow-Origin': '*' }
      for (const k of ['content-length', 'content-range', 'accept-ranges']) {
        const v = r.headers.get(k); if (v) h[k] = v
      }
      res.writeHead(r.status, h)
      if (r.body) { const { Readable: R2 } = await import('stream'); R2.fromWeb(r.body).pipe(res) } else res.end()
      return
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

    if (p === '/api/traffic/chengdu') {
      return sendJson(res, 200, await chengduTraffic())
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
