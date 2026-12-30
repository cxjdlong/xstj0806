// 天气：open-meteo（免 key）。三种定位来源：前端 lat/lon → city 名 → IP 兜底
// 用 wget 取 JSON（容器里 node fetch 连 geocoding-api 会超时）
import { execFileSync } from 'child_process'

const WMO = {0:'晴',1:'晴间多云',2:'多云',3:'阴',45:'雾',48:'雾凇',51:'毛毛雨',53:'小雨',55:'中雨',61:'小雨',63:'中雨',65:'大雨',71:'小雪',73:'中雪',75:'大雪',80:'阵雨',81:'强阵雨',82:'暴雨',95:'雷阵雨',96:'雷阵雨',99:'雷暴'}
const cache = new Map()   // key -> {t, data}
const TTL = 10 * 60 * 1000

function wgetJson(url, timeout = 10000) {
  try {
    const out = execFileSync('wget', ['-q', '-O', '-', '-T', '8', url], { timeout }).toString()
    return JSON.parse(out)
  } catch (e) { return null }
}

async function geocode(city) {
  const u = 'https://geocoding-api.open-meteo.com/v1/search?count=1&language=zh&format=json&name=' + encodeURIComponent(city)
  const j = wgetJson(u)
  const it = j && j.results && j.results[0]
  if (!it) return null
  return { lat: it.latitude, lon: it.longitude, city: it.name || city }
}

function reverseCity(lat, lon) {
  const j = wgetJson(`https://api.bigdatacloud.net/data/reverse-geocode-client?latitude=${lat}&longitude=${lon}&localityLanguage=zh`, 7000)
  return (j && (j.city || j.locality || j.principalSubdivision)) || ''
}

export async function getWeather(q = {}) {
  const now = Date.now()
  let lat = Number(q.lat) || 0, lon = Number(q.lon) || 0
  let city = String(q.city || '').trim()

  if (!lat || !lon) {
    if (city) {
      const g = await geocode(city)
      if (!g) return { ok: false, error: '没找到这个城市：' + city }
      lat = g.lat; lon = g.lon; city = g.city
    } else {
      let ipLat = 30.67, ipLon = 104.06, ipCity = '成都'
      const j = wgetJson('http://ip-api.com/json/?fields=status,lat,lon,city&lang=zh-CN', 6000)
      if (j && j.status === 'success' && j.lat) { ipLat = j.lat; ipLon = j.lon; ipCity = j.city || ipCity }
      lat = ipLat; lon = ipLon; city = ipCity
    }
  }

  const key = lat.toFixed(2) + ',' + lon.toFixed(2)
  const hit = cache.get(key)
  if (hit && now - hit.t < TTL) {
    const d = Object.assign({}, hit.data)
    if (city) d.city = city
    return d
  }

  const u = `https://api.open-meteo.com/v1/forecast?latitude=${lat}&longitude=${lon}&current=temperature_2m,weather_code&daily=weather_code,temperature_2m_max,temperature_2m_min&timezone=Asia%2FShanghai&forecast_days=3`
  const d = wgetJson(u)
  if (d && d.current) {
    const days = (d.daily.time || []).map((t, i) => ({
      date: t, code: d.daily.weather_code[i], text: WMO[d.daily.weather_code[i]] || '—',
      max: Math.round(d.daily.temperature_2m_max[i]), min: Math.round(d.daily.temperature_2m_min[i]),
    }))
    if (!city) city = reverseCity(lat, lon) || '当前位置'
    const out = {
      ok: true, city, lat, lon, temp: Math.round(d.current.temperature_2m),
      code: d.current.weather_code, text: WMO[d.current.weather_code] || '',
      days, updated: Date.now(),
    }
    cache.set(key, { t: now, data: out })
    if (cache.size > 60) { for (const k of cache.keys()) { cache.delete(k); if (cache.size <= 40) break } }
    return out
  }
  if (hit) return hit.data
  return { ok: false, error: '天气获取失败' }
}
