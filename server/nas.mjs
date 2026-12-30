// NAS 状态：读宿主只读挂载 /host（compose 把宿主 / 挂到 /host:ro）
import fs from 'fs'
import os from 'os'

const H = process.env.HOST_ROOT || '/host'
const hasHost = fs.existsSync(H + '/sys')

function read(p, def = '') {
  try { return fs.readFileSync(p, 'utf8') } catch (e) { return def }
}

function readNet() {
  // 宿主 /sys/class/net/*/statistics（容器 /proc/net/dev 只是容器自己网卡）
  const base = (hasHost ? H : '') + '/sys/class/net'
  let rx = 0, tx = 0
  let names = []
  try { names = fs.readdirSync(base) } catch (e) {}
  for (const name of names) {
    if (name === 'lo' || /^(docker|veth|br-|virbr|tun|tailscale|wg|zt)/.test(name)) continue
    const r = Number(read(`${base}/${name}/statistics/rx_bytes`, '0')) || 0
    const t = Number(read(`${base}/${name}/statistics/tx_bytes`, '0')) || 0
    rx += r; tx += t
  }
  return { rx, tx }
}

let lastNet = null
function getSpeed() {
  const now = Date.now()
  const cur = readNet()
  if (!lastNet) { lastNet = { t: now, ...cur }; return { rx: 0, tx: 0 } }
  const dt = (now - lastNet.t) / 1000
  if (dt < 1) return { rx: 0, tx: 0 }
  const rx = Math.max(0, Math.round((cur.rx - lastNet.rx) / dt))
  const tx = Math.max(0, Math.round((cur.tx - lastNet.tx) / dt))
  lastNet = { t: now, ...cur }
  return { rx, tx }
}

function getVolumes() {
  const base = hasHost ? H : ''
  let vols = []
  let dirs = []
  try { dirs = fs.readdirSync(base || '/') } catch (e) {}
  for (const d of dirs) {
    if (!/^vol\d+$/.test(d)) continue
    for (const sub of ['', '/1000']) {
      const mp = `${base}/${d}${sub}`
      let st
      try { st = fs.statfsSync(mp) } catch (e) { continue }
      const total = st.blocks * st.bsize
      const free = st.bavail * st.bsize
      if (total < 50 * 1024 ** 3) continue
      const used = total - free
      vols.push({ mount: `/${d}${sub}`, total, used, free })
    }
  }
  // 去重（同一 btrfs 卷的不同子目录）
  vols.sort((a, b) => b.total - a.total)
  const out = []
  for (const v of vols) {
    if (out.some(x => x.total === v.total && Math.abs(x.used - v.used) < 1024 ** 3 * 5)) continue
    out.push(v)
  }
  return out
}

const HWMON_LABEL = {
  coretemp: 'CPU', nvme: 'NVMe', drivetemp: '硬盘', spd5118: '内存',
  i915: '核显', acpitz: '主板', k10temp: 'CPU', nct6775: '主板',
}

function getTemps() {
  const base = (hasHost ? H : '') + '/sys/class/hwmon'
  let dirs = []
  try { dirs = fs.readdirSync(base) } catch (e) { return [] }
  const out = []
  for (const d of dirs) {
    const name = read(`${base}/${d}/name`, '').trim()
    if (!name) continue
    let files = []
    try { files = fs.readdirSync(`${base}/${d}`) } catch (e) { continue }
    const vals = []
    for (const f of files) {
      if (!/^temp\d+_input$/.test(f)) continue
      const v = Number(read(`${base}/${d}/${f}`, '').trim())
      if (v > 0 && v < 200000) vals.push(v / 1000)
    }
    if (!vals.length) continue
    out.push({ name, label: HWMON_LABEL[name] || name, temp: Math.round(Math.max(...vals) * 10) / 10 })
  }
  return out.sort((a, b) => b.temp - a.temp)
}

function getDisks() {
  const base = (hasHost ? H : '') + '/sys/block'
  let dirs = []
  try { dirs = fs.readdirSync(base) } catch (e) {}
  const disks = dirs.filter(x => /^(sd[a-z]+|nvme\d+n\d+|hd[a-z]+)$/.test(x)).map(d => {
    const size = Number(read(`${base}/${d}/size`, '0').trim()) * 512
    const model = read(`${base}/${d}/device/model`, '').trim()
    const rot = read(`${base}/${d}/queue/rotational`, '1').trim()
    return { dev: d, size, model, type: rot === '0' ? 'SSD' : 'HDD' }
  })
  let healthy = true
  const md = read(hasHost ? H + '/proc/mdstat' : '/proc/mdstat', '')
  if (/\[U_+\]|\(F\)|degraded/i.test(md)) healthy = false
  if (/\[U_+\]|\(F\)|degraded/i.test(md)) healthy = false
  return { disks, healthy, raid: md.includes('raid') }
}

let _lastCpu=null
function getCpuPct(){
  try{
    const t=read((hasHost?H:'')+'/proc/stat','')
    const m=t.match(/^cpu\s+(.+)$/m); if(!m) return null
    const a=m[1].trim().split(/\s+/).map(Number)
    const idle=a[3]+(a[4]||0), total=a.reduce((x,y)=>x+y,0)
    if(!_lastCpu){ _lastCpu={idle,total}; return null }
    const dt=total-_lastCpu.total, di=idle-_lastCpu.idle
    _lastCpu={idle,total}
    if(dt<=0) return null
    return Math.max(0,Math.min(100,Math.round((1-di/dt)*100)))
  }catch(e){ return null }
}
function getMem(){
  try{
    const t=read((hasHost?H:'')+'/proc/meminfo','')
    const g=k=>{ const m=t.match(new RegExp('^'+k+':\\s+(\\d+)','m')); return m?Number(m[1])*1024:0 }
    const total=g('MemTotal'), avail=g('MemAvailable')
    return { total, used: Math.max(0,total-avail) }
  }catch(e){ return { total:0, used:0 } }
}

export function getNas() {
  const uptime = Number(read('/proc/uptime', '0').split(' ')[0]) || os.uptime()
  const vols = getVolumes()
  const temps = getTemps()
  const diskInfo = getDisks()
  let total = 0, used = 0
  vols.forEach(v => { total += v.total; used += v.used })
  return {
    online: true,
    uptimeSec: Math.round(uptime),
    speed: getSpeed(),
    volume: { total, used, free: Math.max(0, total - used), count: vols.length },
    volumes: vols,
    disks: diskInfo.disks.length,
    diskList: diskInfo.disks,
    health: diskInfo.healthy ? '健康' : '降级',
    healthy: diskInfo.healthy,
    temps,
    maxTemp: temps.length ? temps[0].temp : null,
    cpu: getCpuPct(),
    mem: getMem(),
    load: (()=>{ try{ return (read((hasHost?H:'')+'/proc/loadavg','').split(' ').slice(0,3).map(Number)) }catch(e){ return [] } })(),
    updated: Date.now(),
  }
}
