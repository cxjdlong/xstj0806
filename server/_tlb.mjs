import kw from './vendor/musicSdk/kw/index.js'
import kg from './vendor/musicSdk/kg/index.js'
import tx from './vendor/musicSdk/tx/index.js'
const mods = { kw: kw.leaderboard, kg: kg.leaderboard, tx: tx.leaderboard }
for (const [name, lb] of Object.entries(mods)) {
  try {
    const b = await lb.getBoards()
    console.log(name, 'boards', b.list.length, b.list.slice(0,3).map(x=>x.name).join(','))
  } catch (e) { console.log(name, 'getBoards ERR', e.message) }
}
for (const [name, lb] of Object.entries(mods)) {
  try {
    const l = await lb.getList(lb.list[0].bangid, 1)
    console.log(name, 'list', l.list.length, JSON.stringify(l.list[0]).slice(0,260))
  } catch (e) { console.log(name, 'getList ERR', e.message) }
}
