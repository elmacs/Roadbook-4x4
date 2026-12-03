// Copia la web app in www/ per Capacitor, con Leaflet e pdf.js in locale (offline, niente CDN).
import { cpSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';

const out = 'www';
rmSync(out, { recursive: true, force: true });
mkdirSync(`${out}/lib/leaflet`, { recursive: true });
mkdirSync(`${out}/lib/pdfjs`, { recursive: true });

for (const f of ['manifest.webmanifest', 'icon-192.png', 'icon-512.png', 'icon-maskable-512.png']) cpSync(f, `${out}/${f}`);
cpSync('node_modules/leaflet/dist/leaflet.js', `${out}/lib/leaflet/leaflet.js`);
cpSync('node_modules/leaflet/dist/leaflet.css', `${out}/lib/leaflet/leaflet.css`);
cpSync('node_modules/leaflet/dist/images', `${out}/lib/leaflet/images`, { recursive: true });
cpSync('node_modules/pdfjs-dist/build/pdf.min.js', `${out}/lib/pdfjs/pdf.min.js`);
cpSync('node_modules/pdfjs-dist/build/pdf.worker.min.js', `${out}/lib/pdfjs/pdf.worker.min.js`);
// Runtime JS di Capacitor (registerPlugin): senza questo i plugin nativi non sono raggiungibili
cpSync('node_modules/@capacitor/core/dist/capacitor.js', `${out}/lib/capacitor-core.js`);

const map = {
  'https://cdnjs.cloudflare.com/ajax/libs/leaflet/1.9.4/leaflet.min.js': 'lib/leaflet/leaflet.js',
  'https://cdnjs.cloudflare.com/ajax/libs/leaflet/1.9.4/leaflet.min.css': 'lib/leaflet/leaflet.css',
  'https://cdnjs.cloudflare.com/ajax/libs/pdf.js/3.11.174/pdf.min.js': 'lib/pdfjs/pdf.min.js',
  'https://cdnjs.cloudflare.com/ajax/libs/pdf.js/3.11.174/pdf.worker.min.js': 'lib/pdfjs/pdf.worker.min.js',
};
let html = readFileSync('index.html', 'utf8');
for (const [from, to] of Object.entries(map)) {
  if (!html.includes(from)) throw new Error('URL CDN non trovato in index.html: ' + from);
  html = html.replaceAll(from, to);
}
html = html.replace("'__APP_VERSION__'", JSON.stringify(process.env.RB_VERSION_CODE ? '1.0.' + process.env.RB_VERSION_CODE : 'dev'));
if (!html.includes('</head>')) throw new Error('</head> non trovato');
html = html.replace('</head>', '<script src="lib/capacitor-core.js"></script>\n</head>');
writeFileSync(`${out}/index.html`, html);
console.log('www/ pronto');
