# homeHub 个人工作台

浅色简约风个人工作台（移动端竖屏 430 / 9:16）：首页卡片栅格 + 记账 + 音乐 + NAS 状态 + 安卓 WebView 壳。

## 目录结构

```
docker-compose.yml       部署（宿主 /vol2/1000/docker/homeHub，端口 19020）
Dockerfile               node:20-alpine，无第三方依赖
server/
  index.mjs              HTTP 服务：静态页 + /api/*
  music.mjs              网易云搜索（cloudsearch）与榜单（vendor lx musicSdk）
  lx.mjs                 落雪音源 js 沙箱（Node vm），只跑 action=musicUrl
  nas.mjs                读宿主只读挂载 /host：空间/网速/温度/硬盘
  vendor/                musicSdk（Apache-2.0，来自 lyswhut/lx-music-desktop）
lx-src/                  落雪音源 js（可替换 js 换源）
web/
  index.html             首页（hero / AI / 记账 / 音乐 / NAS，栅格拖拽定案）
  ledger.html            记账（记账录入 / 明细 / 分类统计 / 账户，localStorage）
  music.html             音乐（榜单 / 搜索 / 播放 / 喜欢 / 最近播放）
android/                 Android WebView 壳（默认 http://192.168.10.10:19020，可在设置改）
.github/workflows/       云打包 APK + CI
```

## 接口

| 接口 | 说明 |
| --- | --- |
| `GET /api/music/search?kw=&limit=` | 网易云搜索 |
| `GET /api/music/charts` | 榜单列表 |
| `GET /api/music/chart?id=19723756` | 榜单歌曲（默认飙升榜） |
| `GET /api/music/url?source=wy&songmid=&name=&singer=&interval=&album=` | 落雪音源取播放直链 |
| `GET /api/nas` | NAS 状态（空间/网速/温度/硬盘健康） |

## 部署

```bash
cd /vol2/1000/docker/homeHub
docker compose up -d --build
# 访问 http://192.168.10.10:19020/
```

## 本地开发

```bash
cd server && node index.mjs   # 需 Node 20+，直接读 ../web 与 ../lx-src
```

## Android

GitHub Actions `Build APK` 手动触发，产物为 `homehub-apk` artifact；
首启填入服务器地址（默认 `http://192.168.10.10:19020`），菜单键/加载失败可重设。
