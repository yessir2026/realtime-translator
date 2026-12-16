// 极简信令服务器：Node.js + ws。仅转发房间内消息，不存储、不监听内容。
// 启动： npm install ws  &&  node index.js
const { WebSocketServer } = require('ws');

const PORT = 8787;
const wss = new WebSocketServer({ port: PORT });
const rooms = new Map(); // room -> Map<role, ws>

wss.on('connection', (ws) => {
  let room = null;
  let role = null;

  ws.on('message', (raw) => {
    let msg;
    try { msg = JSON.parse(raw.toString()); } catch { return; }

    if (msg.type === 'join') {
      room = msg.room;
      role = msg.from;
      if (!rooms.has(room)) rooms.set(room, new Map());
      rooms.get(room).set(role, ws);
      console.log(`[join] room=${room} role=${role}`);
      return;
    }

    if (room && rooms.has(room)) {
      const target = rooms.get(room).get(msg.to);
      if (target && target.readyState === 1) {
        target.send(JSON.stringify(msg));
      }
    }
  });

  ws.on('close', () => {
    if (room && rooms.has(room) && rooms.get(room).get(role) === ws) {
      rooms.get(room).delete(role);
      console.log(`[leave] room=${room} role=${role}`);
    }
  });
});

console.log(`signaling server listening on ws://0.0.0.0:${PORT}`);
