// 用法: node crop.js <in> <out> <x> <y> <w> <h> <scale>
const path = require('path');
const mod = require(path.join(__dirname, '..', 'tools', 'imgtool', 'node_modules', 'jimp'));
const Jimp = mod.Jimp || mod.default || mod;

(async () => {
  const [inp, outp, x, y, w, h, sc] = process.argv.slice(2);
  const img = await Jimp.read(inp);
  const c = img.clone().crop({ x: +x, y: +y, w: +w, h: +h });
  if (+sc > 1) c.scale(+sc);
  await c.write(outp);
  console.log('ok', c.bitmap.width + 'x' + c.bitmap.height);
})();
