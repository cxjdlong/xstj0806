// 成都尾号限行：本地规则 + 节假日（api.apihubs.cn 免费）+ 天气网页面校验
// 规则：工作日 7:30-20:00，绕城高速 G4202（不含）以内；周一 1/6、周二 2/7、周三 3/8、周四 4/9、周五 5/0；
// 法定节假日及调休工作日不限行；新能源号牌不限行。
import fs from 'fs'

const CACHE_FILE = process.env.TRAFFIC_CACHE || '/tmp/hh-traffic-cache.json'
const MAP = { 1: [1, 6], 2: [2, 7], 3: [3, 8], 4: [4, 9], 5: [5, 0] }   /* 周一..周五 */
const WEEK_CN = ['', '周一', '周二', '周三', '周四', '周五', '周六', '周日']

/* 内置节假日表（国务院办公厅通知；补齐第三方接口还没收录的年份）
   workday: 1=上班(限行日判定只认周一~周五的工作日) 2=放假 */
const OVERRIDE = {}
function addDays(from, to) {
  const d = new Date(from + 'T00:00:00'); const e = new Date(to + 'T00:00:00')
  while (d <= e) { OVERRIDE[ymd(d)] = 2; d.setDate(d.getDate() + 1) }
}
function addWork(list) { list.forEach(k => { OVERRIDE[k] = 1 }) }
/* 2027 年（国办发明电〔2026〕10号） */
addDays('2027-01-01', '2027-01-03')          /* 元旦 3 天 */
addDays('2027-02-05', '2027-02-13'); addWork(['20270131', '20270214'])   /* 春节 9 天，调休上班 1/31、2/14 */
addDays('2027-04-03', '2027-04-05')          /* 清明 3 天 */
addDays('2027-05-01', '2027-05-05'); addWork(['20270508'])               /* 劳动节 5 天，5/8 上班 */
addDays('2027-06-09', '2027-06-09')          /* 端午 1 天 */
addDays('2027-09-15', '2027-09-15')          /* 中秋 1 天 */
addDays('2027-10-01', '2027-10-07'); addWork(['20270926', '20271009'])   /* 国庆 7 天，9/26、10/9 上班 */

let cache = { holiday: {}, tianqi: { t: 0, today: '', tomorrow: '' }, aqi: { t: 0, v: null } }
try { cache = Object.assign(cache, JSON.parse(fs.readFileSync(CACHE_FILE, 'utf8'))) } catch (e) {}
function saveCache() { try { fs.writeFileSync(CACHE_FILE, JSON.stringify(cache)) } catch (e) {} }

function ymd(d) {
  const p = n => String(n).padStart(2, '0')
  return d.getFullYear() + p(d.getMonth() + 1) + p(d.getDate())
}

/** 节假日/调休（api.apihubs.cn 免费接口，workday: 1=工作日 2=休息日），按天缓存 */
async function holidayOf(d) {
  const key = ymd(d)
  if (OVERRIDE[key] !== undefined) return OVERRIDE[key]
  if (cache.holiday[key] !== undefined) return cache.holiday[key]
  try {
    const r = await fetch('https://api.apihubs.cn/holiday/get?date=' + key, { signal: AbortSignal.timeout(8000) })
    const j = await r.json()
    const it = j && j.data && j.data.list && j.data.list[0]
    const wk = it && (it.workday === 1 ? 1 : 2)
    if (wk) { cache.holiday[key] = wk; saveCache(); return wk }
  } catch (e) { }
  /* 接口挂了就别缓存，退回按周几判断 */
  const wd = d.getDay()
  return (wd === 0 || wd === 6) ? 2 : 1
}

/** 某天是否限行 + 限行尾号（不限行返回 null） */
async function dayRestriction(d) {
  const wd = d.getDay() || 7
  const workday = await holidayOf(d)
  const weekend = wd === 6 || wd === 7
  const isHolidayRest = workday !== 1
  /* 限行只发生在周一~周五，且当天是工作日（法定节假日、调休上班的周末都不限行） */
  const limited = (!weekend && workday === 1) ? (MAP[wd] || null) : null
  return {
    date: ymd(d), week: WEEK_CN[wd], weekday: wd,
    workday: workday === 1, holiday: !!isHolidayRest,
    limited: limited,
    numbers: limited ? limited.join('和') : '',
    text: limited ? ('限行 ' + limited.join('和')) : (weekend ? '周末不限行' : (isHolidayRest ? '节假日不限行' : '今日不限行')),
  }
}

/** 天气网今日/明日尾号（只按星期推算，节假日会不准，仅作校验/兜底） */
async function tianqiCheck() {
  if (Date.now() - (cache.tianqi.t || 0) < 30 * 60 * 1000 && cache.tianqi.today) return cache.tianqi
  try {
    const r = await fetch('https://www.tianqi.com/xianxing/chengdu/', {
      headers: { 'User-Agent': 'Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36' },
      signal: AbortSignal.timeout(8000),
    })
    const html = await r.text()
    const pick = (label) => {
      const m = new RegExp('class="tit">' + label + '</p>\\s*<span>([^<]*)</span>\\s*<p class="xxnum">([^<]*)</p>').exec(html)
      return m ? m[2].trim() : ''
    }
    const today = pick('今日限行'), tomorrow = pick('明日限行')
    if (today) {
      cache.tianqi = { t: Date.now(), today, tomorrow }
      saveCache()
    }
    return cache.tianqi
  } catch (e) { return cache.tianqi }
}

/** 空气质量（waqi 免费 demo token，60 分钟缓存）—— 重污染预警时提示/自动单双号 */
function aqiLevel(v) {
  if (v == null) return ''
  if (v <= 50) return '优'
  if (v <= 100) return '良'
  if (v <= 150) return '轻度污染'
  if (v <= 200) return '中度污染'
  if (v <= 300) return '重度污染'
  return '严重污染'
}
async function aqiChengdu() {
  if (Date.now() - (cache.aqi.t || 0) < 60 * 60 * 1000 && cache.aqi.t) return cache.aqi.v
  try {
    const r = await fetch('https://api.waqi.info/feed/chengdu/?token=demo', { signal: AbortSignal.timeout(8000) })
    const j = await r.json()
    const v = j && j.status === 'ok' && j.data && typeof j.data.aqi === 'number' ? j.data.aqi : null
    if (v != null) { cache.aqi = { t: Date.now(), v }; saveCache() }
    return v
  } catch (e) { return cache.aqi.v }
}

/* 2027 年节假日区间（国务院办公厅通知），用于「节假日放假时间」展示，逐年维护 */
const HOLIDAY_SPANS = [
  { name: '元旦', start: '2027-01-01', end: '2027-01-03' },
  { name: '春节', start: '2027-02-05', end: '2027-02-13' },
  { name: '清明节', start: '2027-04-03', end: '2027-04-05' },
  { name: '劳动节', start: '2027-05-01', end: '2027-05-05' },
  { name: '端午节', start: '2027-06-09', end: '2027-06-09' },
  { name: '中秋节', start: '2027-09-15', end: '2027-09-15' },
  { name: '国庆节', start: '2027-10-01', end: '2027-10-07' },
]
function md(dstr) { const p = dstr.split('-'); return Number(p[1]) + '月' + Number(p[2]) + '日' }
function findHolidaySpan(todayKey, tomorrowKey) {
  for (const h of HOLIDAY_SPANS) {
    const s = h.start.replace(/-/g, ''), e = h.end.replace(/-/g, '')
    if ((todayKey >= s && todayKey <= e) || (tomorrowKey >= s && tomorrowKey <= e)) {
      const days = Math.round((new Date(h.end + 'T00:00:00') - new Date(h.start + 'T00:00:00')) / 86400000) + 1
      return {
        name: h.name, start: s, end: e, days,
        text: h.name + ' ' + md(h.start) + (h.start === h.end ? '' : '–' + md(h.end)),
      }
    }
  }
  return null
}

export async function chengduTraffic() {
  const now = new Date()
  const tmr = new Date(now.getTime() + 24 * 3600 * 1000)
  const [today, tomorrow, tq, aqi] = await Promise.all([dayRestriction(now), dayRestriction(tmr), tianqiCheck(), aqiChengdu()])
  const tqNum = (s) => String(s || '').replace(/[^\d]/g, '')
  const match = !!(tq.today && tqNum(tq.today) === tqNum(today.numbers))
  return {
    ok: true,
    ts: Date.now(),
    city: '成都',
    today,
    tomorrow,
    holiday: findHolidaySpan(today.date, tomorrow.date),
    aqi: { value: aqi, level: aqiLevel(aqi), heavy: aqi != null && aqi >= 201 },
    rule: {
      time: '7:30-20:00',
      area: '成都市绕城高速公路(G4202)(不含)以内所有道路',
      map: { 周一: '1和6', 周二: '2和7', 周三: '3和8', 周四: '4和9', 周五: '5和0' },
      note: '周六周日及法定节假日、调休上班的周末不限行；新能源汽车号牌不限行',
    },
    verify: { today: tq.today || '', tomorrow: tq.tomorrow || '', match, note: '校验源（天气网）按星期推算，节假日不准确，以本地规则+节假日接口为准' },
  }
}

/** 尾号：取车牌最后一位阿拉伯数字（如 川A·9K6M8 → 8） */
export function plateTail(plate) {
  const s = String(plate || '').toUpperCase().replace(/[^0-9A-Z]/g, '')
  const digits = s.match(/\d/g)
  if (!digits || !digits.length) return null
  return Number(digits[digits.length - 1])
}
