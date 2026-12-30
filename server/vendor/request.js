// 兼容层：按 lx-music-desktop 的 httpFetch 接口用原生 fetch 实现
const DEFAULT_UA = 'Mozilla/5.0 (Windows NT 10.0; WOW64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/69.0.3497.100 Safari/537.36'

const doFetch = async (url, options = {}) => {
  const method = (options.method || 'get').toUpperCase()
  const headers = Object.assign({ 'User-Agent': DEFAULT_UA }, options.headers || {})
  let body
  if (options.form && typeof options.form === 'object') {
    const p = new URLSearchParams()
    for (const k of Object.keys(options.form)) p.append(k, options.form[k])
    body = p.toString()
    if (!Object.keys(headers).some(k => k.toLowerCase() === 'content-type')) {
      headers['Content-Type'] = 'application/x-www-form-urlencoded'
    }
  } else if (options.body !== undefined && options.body !== null) {
    body = typeof options.body === 'string' ? options.body : JSON.stringify(options.body)
    if (!Object.keys(headers).some(k => k.toLowerCase() === 'content-type')) {
      headers['Content-Type'] = 'application/json'
    }
  }
  const ctrl = new AbortController()
  const timeout = options.timeout || 15000
  const timer = setTimeout(() => ctrl.abort(), timeout)
  try {
    const res = await fetch(url, { method, headers, body, signal: ctrl.signal, redirect: 'follow' })
    const text = await res.text()
    let parsed = text
    try { parsed = JSON.parse(text) } catch (_) {}
    const resp = { statusCode: res.status, headers: Object.fromEntries(res.headers.entries()), body: parsed }
    resp.raw = text
    return resp
  } finally {
    clearTimeout(timer)
  }
}

export const httpFetch = (url, options = { method: 'get' }) => {
  const obj = {
    isCancelled: false,
    cancelHttp: () => { obj.isCancelled = true },
  }
  obj.promise = doFetch(url, options)
  return obj
}

export const cancelHttp = () => {}

export const httpGet = (url, options = {}) => {
  const o = typeof options === 'function' ? {} : options
  return doFetch(url, Object.assign({}, o, { method: 'get' }))
}

export const httpPost = (url, data, options = {}) => {
  return doFetch(url, Object.assign({}, options, { method: 'post', body: data }))
}
