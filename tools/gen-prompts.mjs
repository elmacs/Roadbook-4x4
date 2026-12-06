#!/usr/bin/env node
// Estrae i prompt dall'app (index.html) e li scrive in tools/prompts.json,
// così lo script roadbook_llm.py usa sempre gli stessi testi dell'app.
// Uso: node tools/gen-prompts.mjs          (rigenera)
//      node tools/gen-prompts.mjs --check  (errore se prompts.json non è aggiornato; usato in CI)
import { readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const html = readFileSync(join(here, '..', 'index.html'), 'utf8');
const names = ['TULIP_RULES', 'BORDI_RULES', 'rulesFor', 'tulipPrompt', 'cellTulipPrompt', 'STYLE_PROMPT', 'promptFor'];

function grab(name) {
  const start = html.indexOf('\nconst ' + name + '=');
  if (start < 0) throw new Error('non trovo ' + name + ' in index.html');
  const from = start + 1;
  // template literal: termina con "`;" a fine riga; altrimenti al primo ";" a fine riga
  const tick = html.indexOf('`', from);
  const eol = html.indexOf('\n', from);
  let end;
  if (tick >= 0 && tick < eol) end = html.indexOf('`;\n', tick + 1) + 2;
  else end = html.indexOf(';\n', from) + 1;
  if (end <= from) throw new Error('fine di ' + name + ' non trovata');
  return html.slice(from, end);
}

const code = names.map(grab).join('\n') + '\nreturn {TULIP_RULES,BORDI_RULES,tulipPrompt,cellTulipPrompt,STYLE_PROMPT,promptFor};';
const P = new Function(code)();
const styles = ['linee', 'bordi'];
const out = {
  _info: "Generato da tools/gen-prompts.mjs a partire da index.html: non modificare a mano.",
  style_prompt: P.STYLE_PROMPT,
  page_prompt: Object.fromEntries([...styles, 'both'].map(s => [s, P.promptFor(s)])),
  tulip_page_prompt: Object.fromEntries(styles.map(s => [s, P.tulipPrompt(s)])),
  tulip_cell_prompt: Object.fromEntries(styles.map(s => [s, P.cellTulipPrompt(s)])),
};
const json = JSON.stringify(out, null, 2) + '\n';
const file = join(here, 'prompts.json');
if (process.argv.includes('--check')) {
  let cur = '';
  try { cur = readFileSync(file, 'utf8'); } catch {}
  if (cur !== json) { console.error('tools/prompts.json non è allineato a index.html: esegui node tools/gen-prompts.mjs'); process.exit(1); }
  console.log('tools/prompts.json aggiornato');
} else {
  writeFileSync(file, json);
  console.log('scritto ' + file);
}
