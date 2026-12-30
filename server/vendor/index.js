// 兼容层：lx musicSdk 用到的时间/大小格式化工具
export const decodeName = (str = '') => String(str)
  .replace(/&#(\d+);/g, (_, n) => String.fromCharCode(Number(n)))
  .replace(/&amp;/g, '&').replace(/&lt;/g, '<').replace(/&gt;/g, '>')
  .replace(/&quot;/g, '"').replace(/&apos;/g, "'")
export const sizeFormate = (size) => {
  if (!size || size < 1024) return `${size || 0}B`
  const units = ['K', 'M', 'G']
  let i = -1
  do { size /= 1024; i++ } while (size >= 1024 && i < units.length - 1)
  return `${size.toFixed(size < 10 ? 1 : 0)}${units[i]}`
}

export const formatPlayTime = (time) => {
  time = Math.round(time || 0)
  const m = Math.floor(time / 60)
  const s = time % 60
  return `${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`
}

export const formatPlayCount = (count) => {
  count = Number(count) || 0
  if (count >= 100000000) return `${(count / 100000000).toFixed(1)}亿`
  if (count >= 10000) return `${(count / 10000).toFixed(1)}万`
  return String(count)
}

export const dateFormat = (timestamp, format = 'Y-M-D h:m:s') => {
  const d = new Date(timestamp)
  const pad = n => String(n).padStart(2, '0')
  const map = {
    Y: d.getFullYear(), M: pad(d.getMonth() + 1), D: pad(d.getDate()),
    h: pad(d.getHours()), m: pad(d.getMinutes()), s: pad(d.getSeconds()),
  }
  return format.replace(/[YMDhms]/g, k => map[k])
}

export const dateFormat2 = (timestamp) => {
  const d = new Date(timestamp)
  const pad = n => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`
}
