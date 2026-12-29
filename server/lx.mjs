// 落雪音源 js 沙箱（Node vm）：只支持 action=musicUrl
import fs from 'fs'
import path from 'path'
import vm from 'vm'
import crypto from 'crypto'

const __dirname = path.dirname(new URL(import.meta.url).pathname)
const SRC_DIR = path.join(__dirname, '..', 'lx-src')

import zlib from 'zlib'

const lxUtils = {
  crypto: {
    md5(str) { return crypto.createHash('md5').update(str).digest('hex') },
    aesEncrypt(buffer, mode, key, iv) {
      const cipher = crypto.createCipheriv(mode, key, iv || null)
      return Buffer.concat([cipher.update(buffer), cipher.final()])
    },
    rsaEncrypt(buffer, key) {
      buffer = Buffer.concat([Buffer.alloc(128 - buffer.length), buffer])
      return crypto.publicEncrypt({ key, padding: crypto.constants.RSA_NO_PADDING }, buffer)
    },
    randomBytes(size) { return crypto.randomBytes(size) },
  },
  buffer: {
    from(...args) { return Buffer.from(...args) },
    bufToString(buf, format) { return Buffer.from(buf, 'binary').toString(format) },
  },
  zlib: {
    inflate(buf) { return new Promise((res, rej) => zlib.inflate(buf, (e, d) => e ? rej(new Error(e.message)) : res(d))) },
    deflate(data) { return new Promise((res, rej) => zlib.deflate(data, (e, b) => e ? rej(new Error(e.message)) : res(b))) },
  },
}

function parseMeta(code) {
  const m = (k) => { const r = new RegExp('@' + k + '\\s+([^\\n\\r*]+)').exec(code); return r ? r[1].trim() : '' }
  return { name: m('name'), description: m('description'), version: m('version'), author: m('author'), homepage: m('homepage') }
}

class LxSource {
  constructor(file) {
    this.file = path.join(SRC_DIR, file)
    this.handlers = {}
    this.inited = null
    this.sources = {}
    this.ready = false
    this.err = null
    this._load()
  }

  _load() {
    const code = fs.readFileSync(this.file, 'utf8')
    const self = this
    const meta = parseMeta(code)
    const lx = {
      EVENT_NAMES: { request: 'request', inited: 'inited', updateAlert: 'updateAlert' },
      version: '2.0.0',
      env: 'desktop',
      currentScriptInfo: Object.assign({ name: path.basename(this.file, '.js'), description: '', version: '', author: '', homepage: '', rawScript: code }, meta),
      on(name, handler) {
        if (name === 'request') { self.handlers.request = handler; return Promise.resolve() }
        return Promise.reject(new Error('The event is not supported: ' + name))
      },
      send(name, data) {
        if (name === 'inited') {
          self.inited = data
          self.sources = (data && data.sources) || {}
          self.ready = true
          return Promise.resolve()
        }
        return Promise.resolve()
      },
      request(url, options, callback) {
        const opts = options || {}
        const method = String(opts.method || 'get').toUpperCase()
        const headers = Object.assign({}, opts.headers || {})
        const ms = (typeof opts.timeout === 'number' && opts.timeout > 0) ? Math.min(opts.timeout, 60000) : 60000
        let payload
        if (opts.body !== undefined && opts.body !== null) {
          payload = typeof opts.body === 'string' ? opts.body : JSON.stringify(opts.body)
          if (!headers['content-type'] && !headers['Content-Type']) headers['Content-Type'] = 'application/json'
        } else if (opts.form) {
          payload = new URLSearchParams(opts.form).toString()
          if (!headers['content-type'] && !headers['Content-Type']) headers['Content-Type'] = 'application/x-www-form-urlencoded'
        }
        const ctrl = new AbortController()
        const timer = setTimeout(() => ctrl.abort(), ms)
        fetch(url, { method, headers, body: payload, signal: ctrl.signal })
          .then(async res => {
            clearTimeout(timer)
            const text = await res.text()
            let parsed = text
            try { parsed = JSON.parse(text) } catch (_) {}
            const resp = {
              statusCode: res.status, statusMessage: res.statusText,
              headers: Object.fromEntries(res.headers.entries()),
              bytes: text.length, raw: text, body: parsed,
            }
            if (typeof callback === 'function') callback.call(lx, null, resp, parsed)
          })
          .catch(e => {
            clearTimeout(timer)
            if (typeof callback === 'function') callback.call(lx, e, null, null)
          })
        return () => ctrl.abort()
      },
      utils: lxUtils,
    }
    const sbConsole = {}
    for (const k of ['log', 'warn', 'error', 'info', 'debug', 'trace']) sbConsole[k] = (...a) => console[k](...a)
    const sandbox = {
      lx, console: sbConsole, setTimeout, clearTimeout, setInterval, clearInterval,
      fetch, URL, URLSearchParams, TextEncoder, TextDecoder, Buffer, AbortController, crypto, zlib,
      atob: s => Buffer.from(s, 'base64').toString('binary'),
      btoa: s => Buffer.from(s, 'binary').toString('base64'),
    }
    sandbox.globalThis = sandbox
    sandbox.window = sandbox
    sandbox.self = sandbox
    this.sandbox = sandbox
    try {
      vm.createContext(sandbox)
      vm.runInContext(code, sandbox, { filename: this.file, timeout: 5000 })
    } catch (e) {
      this.err = e
    }
  }

  async getMusicUrl({ source = 'wy', songmid, name, singer, interval, albumName, quality = '128k', musicInfo, hash, strMediaMid, albumId }) {
    if (this.err) throw new Error('音源加载失败: ' + this.err.message)
    const handler = this.handlers.request
    if (!handler) throw new Error('音源未注册 request 处理')
    const info = musicInfo || { songmid, name, singer, interval, albumName, source, hash: hash || '', strMediaMid: strMediaMid || '', albumId: albumId || '', _types: {} }
    const event = { action: 'musicUrl', source, info: { type: quality, musicInfo: info } }
    const url = await handler.call(this.sandbox, event)
    if (typeof url === 'string' && /^https?:\/\//.test(url)) return url
    if (url && typeof url.url === 'string') return url.url
    throw new Error('音源未返回有效链接')
  }
}

let pool = null
function loadPool() {
  const files = fs.readdirSync(SRC_DIR).filter(f => f.endsWith('.js'))
  files.sort((a, b) => (Number(b.includes('pdone')) - Number(a.includes('pdone'))) || a.localeCompare(b))
  pool = []
  for (const f of files) {
    try {
      console.log('[lx] try', f)
      const inst = new LxSource(f)
      if (inst.err) console.error('[lx] load error:', f, inst.err.message)
      else { pool.push(inst); console.log('[lx] loaded', f, Object.keys(inst.sources || {}).join(',')) }
    } catch (e) {
      console.error('[lx] load crash:', f, e && e.message)
    }
  }
  console.log('[lx] pool size', pool.length)
  return pool
}

const withTimeout = (p, ms) => new Promise((resolve, reject) => {
  const t = setTimeout(() => reject(new Error('timeout')), ms)
  Promise.resolve(p).then(v => { clearTimeout(t); resolve(v) }, e => { clearTimeout(t); reject(e) })
})

// 播放前快速校验直链真的可用（Range 探测；排除 html/json 报错页）
async function quickCheck(url) {
  try {
    const ctrl = new AbortController()
    const t = setTimeout(() => ctrl.abort(), 4500)
    const r = await fetch(url, { method: 'GET', headers: { Range: 'bytes=0-1' }, signal: ctrl.signal })
    clearTimeout(t)
    if (!(r.ok || r.status === 206)) return false
    const ct = (r.headers.get('content-type') || '').toLowerCase()
    if (ct.includes('html') || ct.includes('json') || ct.includes('text/')) return false
    try { if (r.body) r.body.cancel() } catch (_) {}
    return true
  } catch (e) { return false }
}

const AGG = 'http://183.66.27.22:48006/index.php'
const AGG_SRC = { wy: 'wy', kw: 'kw', kg: 'kg', mg: 'migu', tx: 'tx' }
async function aggUrl(args) {
  const src = AGG_SRC[args.source]
  if (!src) throw new Error('聚合接口不支持 ' + args.source)
  const id = args.source === 'kg' ? (args.hash || args.songmid)
    : args.source === 'tx' ? (args.strMediaMid || args.songmid)
    : args.songmid
  if (!id) throw new Error('缺少 id')
  const ctrl = new AbortController()
  const t = setTimeout(() => ctrl.abort(), 8000)
  const r = await fetch(`${AGG}?source=${src}&songId=${encodeURIComponent(id)}&quality=${encodeURIComponent(args.quality || '128k')}`, { signal: ctrl.signal })
  clearTimeout(t)
  const d = await r.json().catch(() => null)
  if (d && Number(d.code) === 200 && d.url) return d.url
  throw new Error('聚合: ' + String((d && (d.message || d.msg)) || ('HTTP ' + r.status)).slice(0, 80))
}

const cooldown = new Map()

const engine = {
  pool() { return pool || loadPool() },
  // 逐个尝试（按上一次成功的 js 优先）；失败的 js 对该平台冷却 60s，避免每次重新踩雷
  async getMusicUrl(args) {
    // 1) 先走直连聚合接口（快，~0.3s；与星海同一上游）
    try {
      const u = await aggUrl(args)
      if (u && await quickCheck(u)) {
        console.log('[lx] ok via agg |', args.source, args.songmid)
        return u
      }
    } catch (e) { /* 落到 js 池 */ }
    const insts = this.pool().slice().sort((a, b) => (b._lastOk || 0) - (a._lastOk || 0))
    const now = Date.now()
    const errs = []
    const deadline = now + 25000
    for (const inst of insts) {
      const name = inst.file.split('/').pop()
      const key = name + ':' + args.source
      const srcs = inst.sources || {}
      const dec = srcs[args.source]
      if (dec && dec.actions && !dec.actions.includes('musicUrl')) continue
      if ((cooldown.get(key) || 0) > now) { errs.push(name + '→冷却中'); continue }
      if (Date.now() > deadline) { errs.push(name + '→超时跳过'); break }
      try {
        const url = await withTimeout(inst.getMusicUrl(args), 9000)
        if (!url) throw new Error('未返回链接')
        if (!(await quickCheck(url))) throw new Error('直链不可用')
        inst._lastOk = Date.now()
        console.log('[lx] ok via', name, '|', args.source, args.songmid)
        return url
      } catch (e) {
        cooldown.set(key, Date.now() + 60000)
        errs.push(name + '→' + String(e && e.message ? e.message : e).slice(0, 120))
      }
    }
    throw new Error('所有音源均失败：' + errs.join(' ｜ '))
  },
}

export function getLx() { return engine }
