// 落雪音源 js 沙箱（Node vm）：只支持 action=musicUrl
import fs from 'fs'
import path from 'path'
import vm from 'vm'
import crypto from 'crypto'

const __dirname = path.dirname(new URL(import.meta.url).pathname)
const SRC_DIR = path.join(__dirname, '..', 'lx-src')

function md5(str) {
  return crypto.createHash('md5').update(str).digest('hex')
}
function aesEncrypt(buffer, mode, key, iv) {
  const cipher = crypto.createCipheriv(mode, Buffer.from(key), iv ? Buffer.from(iv) : null)
  return Buffer.concat([cipher.update(Buffer.from(buffer)), cipher.final()])
}
const lxUtils = {
  crypto: { md5, aesEncrypt, randomBytes: crypto.randomBytes },
  buffer: {
    from: (s, enc) => Buffer.from(s, enc),
    bufToString: (buf, enc) => Buffer.from(buf).toString(enc),
  },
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
    const lx = {
      EVENT_NAMES: { request: 'request', inited: 'inited' },
      on(name, fn) { self.handlers[name] = fn },
      send(name, data) {
        if (name === 'inited') {
          self.inited = data
          self.sources = (data && data.sources) || {}
          self.ready = true
        }
      },
      request(url, options, callback) {
        const opts = options || {}
        const method = String(opts.method || 'GET').toUpperCase()
        const headers = Object.assign({}, opts.headers || {})
        let body = opts.body
        if (body !== undefined && body !== null && typeof body !== 'string') body = JSON.stringify(body)
        const ctrl = new AbortController()
        const timeout = Number(opts.timeout) > 0 ? Number(opts.timeout) : 15000
        const timer = setTimeout(() => ctrl.abort(), timeout)
        const handle = () => ctrl.abort()
        fetch(url, { method, headers, body, signal: ctrl.signal, redirect: 'manual' })
          .then(async res => {
            const text = await res.text()
            const respHeaders = Object.fromEntries(res.headers.entries())
            let parsed = text
            try { parsed = JSON.parse(text) } catch (_) {}
            clearTimeout(timer)
            if (typeof callback === 'function') {
              callback(null, { statusCode: res.status, headers: respHeaders, body: text, raw: text, bytes: text.length }, parsed)
            }
          })
          .catch(e => {
            clearTimeout(timer)
            if (typeof callback === 'function') callback(e)
          })
        return handle
      },
      utils: lxUtils,
    }
    const sandbox = {
      lx,
      console,
      setTimeout,
      clearTimeout,
      setInterval,
      clearInterval,
      fetch,
      URL,
      URLSearchParams,
      TextEncoder,
      TextDecoder,
      Buffer,
      AbortController,
      crypto,
      atob: s => Buffer.from(s, 'base64').toString('binary'),
      btoa: s => Buffer.from(s, 'binary').toString('base64'),
    }
    sandbox.globalThis = sandbox
    sandbox.window = sandbox
    sandbox.self = sandbox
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
    const url = await handler(event)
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
    const inst = new LxSource(f)
    if (inst.err) console.error('[lx] load error:', f, inst.err.message)
    else { pool.push(inst); console.log('[lx] loaded', f, Object.keys(inst.sources || {}).join(',')) }
  }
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
