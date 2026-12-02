// status ping (modern) through minecraft-protocol, and a legacy 0xFE ping on a raw socket
const mc = require('/tmp/mf/node_modules/minecraft-protocol');
const net = require('net');
const [host, port] = [process.argv[2], +process.argv[3]];
mc.ping({host, port}, (err, res) => {
  console.log(JSON.stringify({modernPing: err ? String(err) : {version: res.version, players: res.players && res.players.online}}));
  const s = net.connect(port, host, () => s.write(Buffer.from([0xFE, 0x01])));
  s.on('data', (d) => { console.log(JSON.stringify({legacyPing: d[0] === 0xFF, bytes: d.length})); s.destroy(); });
  s.on('error', (e) => console.log(JSON.stringify({legacyPingError: String(e)})));
  setTimeout(() => process.exit(0), 3000);
});
