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

  async getMusicUrl({ source = 'wy', songmid, name, singer, interval, albumName, quality = '128k', musicInfo, hash }) {
    if (this.err) throw new Error('音源加载失败: ' + this.err.message)
    const handler = this.handlers.request
    if (!handler) throw new Error('音源未注册 request 处理')
    const info = musicInfo || { songmid, name, singer, interval, albumName, source, hash: hash || '', _types: {} }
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

const engine = {
  pool() { return pool || loadPool() },
  async getMusicUrl(args) {
    const insts = this.pool()
    const errs = []
    for (const inst of insts) {
      const srcs = inst.sources || {}
      const dec = srcs[args.source]
      if (dec && dec.actions && !dec.actions.includes('musicUrl')) continue
      try {
        const url = await withTimeout(inst.getMusicUrl(args), 22000)
        if (url) {
          inst._lastOk = Date.now()
          console.log('[lx] ok via', inst.file.split('/').pop(), '|', args.source, args.songmid)
          return url
        }
      } catch (e) {
        errs.push(inst.file.split('/').pop() + '→' + (e && e.message ? String(e.message).slice(0, 120) : e))
      }
    }
    throw new Error('所有音源均失败：' + errs.join(' ｜ '))
  },
}

export function getLx() { return engine }
