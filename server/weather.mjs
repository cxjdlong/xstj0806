// 天气：open-meteo（免 key）+ ip-api 定位（失败回退成都）
const WMO = {0:'晴',1:'晴间多云',2:'多云',3:'阴',45:'雾',48:'雾凇',51:'毛毛雨',53:'小雨',55:'中雨',61:'小雨',63:'中雨',65:'大雨',71:'小雪',73:'中雪',75:'大雪',80:'阵雨',81:'强阵雨',82:'暴雨',95:'雷阵雨',96:'雷阵雨',99:'雷暴'}
let cache = { t: 0, data: null }

export async function getWeather() {
  const now = Date.now()
  if (cache.data && now - cache.t < 10 * 60 * 1000) return cache.data
  let lat = 30.67, lon = 104.06, city = '成都'
  try {
    const r = await fetch('http://ip-api.com/json/?fields=status,lat,lon,city&lang=zh-CN', { signal: AbortSignal.timeout(4000) })
    const j = await r.json()
    if (j && j.status === 'success' && j.lat) { lat = j.lat; lon = j.lon; city = j.city || city }
  } catch (e) {}
  try {
    const u = `https://api.open-meteo.com/v1/forecast?latitude=${lat}&longitude=${lon}&current=temperature_2m,weather_code&daily=weather_code,temperature_2m_max,temperature_2m_min&timezone=Asia%2FShanghai&forecast_days=3`
    const r = await fetch(u, { signal: AbortSignal.timeout(6000) })
    const d = await r.json()
    const days = (d.daily.time || []).map((t, i) => ({
      date: t, code: d.daily.weather_code[i], text: WMO[d.daily.weather_code[i]] || '—',
      max: Math.round(d.daily.temperature_2m_max[i]), min: Math.round(d.daily.temperature_2m_min[i]),
    }))
    const out = {
      ok: true, city, temp: Math.round(d.current.temperature_2m),
      code: d.current.weather_code, text: WMO[d.current.weather_code] || '',
      days, updated: Date.now(),
    }
    cache = { t: now, data: out }
    return out
  } catch (e) {
    return cache.data || { ok: false, error: '天气获取失败' }
  }
}
