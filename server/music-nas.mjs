// 飞牛音乐对接（经 music-add :19018）：收藏的歌下载进飞牛曲库 / 加入飞牛音乐歌单
// 账号直接用飞牛音乐账号名（和 NAS 歌曲下载页一样，不需要密码）
const MA = process.env.MUSIC_ADD_BASE || 'http://192.168.10.10:19018'
const sessions = new Map() // username -> cookie

async function login(username) {
  if (sessions.has(username)) return sessions.get(username)
  const r = await fetch(MA + '/api/login', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username }),
  })
  const j = await r.json().catch(() => ({}))
  if (!r.ok) throw new Error(j.detail || ('飞牛账号登录失败 ' + r.status))
  let list = []
  try { list = r.headers.getSetCookie ? r.headers.getSetCookie() : [] } catch (e) {}
  if (!list.length) { const sc = r.headers.get('set-cookie'); if (sc) list = [sc] }
  const ck = list.map(s => String(s).split(';')[0]).join('; ')
  if (!ck) throw new Error('登录未返回会话')
  sessions.set(username, ck)
  return ck
}

async function ma(username, path, opt = {}, retry = true) {
  const cookie = await login(username)
  const r = await fetch(MA + path, { ...opt, headers: { ...(opt.headers || {}), cookie } })
  if (r.status === 401 && retry) { sessions.delete(username); return ma(username, path, opt, false) }
  return r
}

const norm = s => String(s || '').toLowerCase()
  .replace(/[\s\u3000]/g, '')
  .replace(/[（(].*?[)）]/g, '')
  .replace(/[·・.,，。'"“”‘’!！?？\-_~～&+]/g, '')

const VARIANT = /伴奏|伴唱|纯音乐|instrumental|DJ|慢摇|变速|环绕|现场|Live|片段|改编|remix|合唱|女声版|翻唱|cover|抖音|降调|降速/i

function pickBest(items, name, singer) {
  const nn = norm(name), ns = norm(singer)
  if (!nn) return null
  const srcBad = VARIANT.test(String(name || '') + ' ' + String(singer || ''))
  let best = null, bs = 0
  for (const it of items) {
    const tn = norm(it.title), ta = norm(it.artist)
    if (!tn) continue
    let s = 0
    if (tn === nn) s += 8
    else if (tn.includes(nn) || nn.includes(tn)) s += 4
    else continue
    if (ns && (ta.includes(ns) || ns.includes(ta))) s += 5
    if (!srcBad && VARIANT.test(String(it.title || '') + ' ' + String(it.artist || ''))) s -= 6
    if (s > bs) { bs = s; best = it }
  }
  return bs >= 8 ? best : null
}

async function searchMatch(username, name, singer) {
  const q = encodeURIComponent([name, singer].filter(Boolean).join(' '))
  const r = await ma(username, '/api/search?q=' + q)
  if (!r.ok) return null
  const j = await r.json().catch(() => ({}))
  return pickBest(j.items || [], name, singer)
}

/** 收藏的歌 → 下载进飞牛曲库（go-music-dl 落盘 /vol2/1000/video/music，飞牛音乐自动入库） */
export async function nasImport(username, items) {
  username = String(username || '').trim()
  if (!username) throw new Error('请先在音乐设置里填写飞牛音乐账号')
  if (!Array.isArray(items) || !items.length) throw new Error('没有歌曲')
  await login(username)
  const queue = items.slice()
  const results = []
  const workers = Array.from({ length: Math.min(3, queue.length) }, async () => {
    while (queue.length) {
      const it = queue.shift()
      let best = null
      try { best = await searchMatch(username, it.name, it.singer) } catch (e) {}
      results.push({ it, best })
    }
  })
  await Promise.all(workers)
  const tracks = results.filter(x => x.best).map(x => x.best)
  const notFound = results.filter(x => !x.best).map(x => ({ name: (x.it && x.it.name) || '', singer: (x.it && x.it.singer) || '' })).filter(x => x.name)
  let taskIds = []
  if (tracks.length) {
    const r = await ma(username, '/api/download', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ items: tracks, playlistGuid: '', playlistName: '' }),
    })
    const j = await r.json().catch(() => ({}))
    if (!r.ok) throw new Error(j.detail || ('下载请求失败 ' + r.status))
    taskIds = j.taskIds || []
  }
  return { ok: true, queued: tracks.length, notFound, taskIds }
}

/** 歌单（如 我的收藏）→ 飞牛音乐歌单：库里有的直接加，缺的自动下载后入单 */
export async function nasPlaylist(username, playlistName, items) {
  username = String(username || '').trim()
  if (!username) throw new Error('请先在音乐设置里填写飞牛音乐账号')
  const name = String(playlistName || '我的收藏').trim()
  if (!Array.isArray(items) || !items.length) throw new Error('没有歌曲')
  await login(username)

  const plsRes = await ma(username, '/api/playlists')
  const pls = await plsRes.json().catch(() => ({}))
  let target = (pls.items || []).find(p => p && p.source !== 'local' && p.name === name && !p.readonly)

  if (!target) {
    const c = await ma(username, '/api/playlist/create', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ name, syncToFnos: true }),
    })
    const cj = await c.json().catch(() => ({}))
    if (!c.ok) throw new Error(cj.detail || ('新建歌单失败 ' + c.status))
    const pls2 = await (await ma(username, '/api/playlists')).json().catch(() => ({}))
    target = (pls2.items || []).find(p => p && p.source !== 'local' && p.name === name)
    if (!target) throw new Error('新建歌单后没找到该歌单')
  }

  const payloadItems = items.map(x => ({
    title: x.name || '', artist: x.singer || '', duration: Number(x.seconds) || 0,
  })).filter(x => x.title)
  const addRes = await ma(username, '/api/playlist/add', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ playlistGuid: target.guid, items: payloadItems }),
  })
  const addJson = await addRes.json().catch(() => ({}))
  if (!addRes.ok) throw new Error(addJson.detail || ('加歌单失败 ' + addRes.status))

  const missing = addJson.missingTracks || []
  let taskIds = []
  if (missing.length) {
    /* 注意：missingTracks 只带 title/artist，没有 provider/id —— 直接丢给 /api/download 会下载失败（任务卡 running）。
       必须先按歌名+歌手搜一次，拿到带 provider/id 的可下载 Track。 */
    const queue = missing.slice()
    const found = []
    const workers = Array.from({ length: Math.min(3, queue.length) }, async () => {
      while (queue.length) {
        const it = queue.shift()
        let best = null
        try { best = await searchMatch(username, it.title || it.name, it.artist || it.singer || '') } catch (e) {}
        if (best) found.push(best)
      }
    })
    await Promise.all(workers)
    if (found.length) {
      const d = await ma(username, '/api/download', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ items: found, playlistGuid: target.guid, playlistName: name }),
      })
      const dj = await d.json().catch(() => ({}))
      taskIds = dj.taskIds || []
    }
  }
  return {
    ok: true,
    playlistName: target.name || name,
    playlistGuid: target.guid,
    added: (addJson.added || []).length,
    existing: (addJson.existing || []).length,
    downloading: missing.length,
    taskIds,
  }
}

/** 下载任务状态（看哪些还没下完/失败） */
export async function nasTasks(username) {
  username = String(username || '').trim()
  if (!username) throw new Error('请先在音乐设置里填写飞牛音乐账号')
  const r = await ma(username, '/api/tasks')
  const j = await r.json().catch(() => ({}))
  if (!r.ok) throw new Error(j.detail || ('读取任务失败 ' + r.status))
  return {
    ok: true,
    items: (j.items || []).map(t => ({
      id: t.id, status: t.status, title: (t.track || {}).title || '', artist: (t.track || {}).artist || '',
      error: t.error || '',
    })),
  }
}
