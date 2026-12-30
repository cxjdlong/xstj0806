// 兼容层：lx musicSdk 只用到 wy 的搜索/榜单，取链交给 lx 沙箱
export const supportQuality = {
  wy: ['128k', '320k', 'flac'],
}

export const apis = (source) => ({
  getMusicUrl: () => Promise.reject(new Error('music url is handled by lx sandbox')),
})
