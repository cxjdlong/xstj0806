import wy from './vendor/musicSdk/wy/index.js'

const UA = 'Mozilla/5.0 (Windows NT 10.0; WOW64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/69.0.3497.100 Safari/537.36'

const toSec = (interval) => {
  if (typeof interval === 'number') return interval
  const m = String(interval || '').match(/^(\d+):(\d+)$/)
  if (!m) return 0
  return Number(m[1]) * 60 + Number(m[2])
}
const fmtTime = (sec) => {
  sec = Math.round(sec || 0)
  return `${String(Math.floor(sec / 60)).padStart(2, '0')}:${String(sec % 60).padStart(2, '0')}`
}

const normSong = (s) => {
  const singer = (s.ar || s.artists || []).map(a => a.name).filter(Boolean).join('、')
  const album = s.al || s.album || {}
  const dt = s.dt ? s.dt / 1000 : (s.duration ? s.duration / 1000 : 0)
  const sec = Math.round(dt)
  return {
    source: 'wy',
    songmid: s.id,
    name: s.name || '',
    singer,
    albumName: album.name || '',
    interval: fmtTime(sec),
    seconds: sec,
    img: album.picUrl || (album.picUrl ? album.picUrl : ''),
    fee: s.fee || 0,
  }
}

export async function searchWy(kw, limit = 30) {
  const url = `https://music.163.com/api/cloudsearch/pc?s=${encodeURIComponent(kw)}&type=1&limit=${limit}&offset=0`
  const res = await fetch(url, { headers: { 'User-Agent': UA, Referer: 'https://music.163.com/' } })
  if (!res.ok) throw new Error('网易云搜索接口 ' + res.status)
  const data = await res.json()
  if (!data || !data.result) return { list: [], total: 0 }
  const songs = data.result.songs || []
  return { total: data.result.songCount || songs.length, list: songs.map(normSong) }
}

const MAIN_CHARTS = [
  '19723756', // 飙升榜
  '3778678',  // 热歌榜
  '3779629',  // 新歌榜
  '2884035',  // 原创榜
  '1978921795', // 电音榜
  '71384707', // 古典榜
  '745956260', // 韩语榜
  '5059644681', // 日语榜
]
export async function getCharts() {
  const { list } = await wy.leaderboard.getBoards()
  const byId = new Map(list.map(x => [String(x.bangid), x.name]))
  const preferred = MAIN_CHARTS.filter(id => byId.has(id)).map(id => ({ id, name: byId.get(id) }))
  const rest = list.filter(x => !MAIN_CHARTS.includes(String(x.bangid))).slice(0, 12)
    .map(x => ({ id: String(x.bangid), name: x.name }))
  return { list: preferred.concat(rest) }
}

export async function getChart(bangid) {
  const r = await wy.leaderboard.getList(String(bangid), 1)
  const list = (r.list || []).map(s => ({
    source: 'wy',
    songmid: s.songmid,
    name: s.name || '',
    singer: s.singer || '',
    albumName: s.albumName || '',
    interval: s.interval || '00:00',
    seconds: toSec(s.interval),
    img: s.img || '',
  }))
  return { list, total: list.length }
}
