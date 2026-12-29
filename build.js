// Ship only the explicit public asset list. Never recursively copy local ledger files.
const fs = require('node:fs');
const path = require('node:path');
const dist = path.join(__dirname, 'dist');
if (fs.existsSync(dist) && fs.lstatSync(dist).isSymbolicLink()) throw Error('Invalid dist');
fs.rmSync(dist, {recursive: true, force: true});
for (const name of ['index.html','manifest.json','sw.js','LICENSE','lib/vue.global.js','lib/vault.js',
  'icons/icon.svg','icons/icon-192.png','icons/icon-512.png']) {
  const dest = path.join(dist, name);
  fs.mkdirSync(path.dirname(dest), {recursive:true});
  fs.copyFileSync(path.join(__dirname,name), dest);
}
