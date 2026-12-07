# Strumenti

## roadbook_llm.py — roadbook elaborato con il tuo modello

Prepara un file `.rbk` dal PDF o dalle foto delle pagine usando un modello vision con API compatibile OpenAI (vLLM, Gemini, Claude…). Il file si importa nell'app con **Roadbook → Importa**: l'app ritaglia le vignette con il proprio rilevamento della griglia e controlla la somma dei parziali.

Usa gli **stessi prompt dell'app** (`prompts.json`, generato da `index.html`), quindi conviene lanciarlo da una copia aggiornata del repository.

### Requisiti

```bash
pip install pillow pymupdf      # pymupdf serve solo per i PDF (in alternativa: pdftoppm di poppler-utils)
```

### Uso

```bash
# PDF intero, con il ragionamento disattivato (Qwen su vLLM)
RB_TOKEN=eyJ... python3 tools/roadbook_llm.py roadbook.pdf -o giro.rbk \
    --api https://mio-server/v1 --model Qwen3.8-27B-FP8 --no-think

# foto delle pagine, con i tulipani descritti vignetta per vignetta
python3 tools/roadbook_llm.py p1.jpg p2.jpg p3.jpg --name "Masseris - Cepletischis" \
    --api https://mio-server/v1 --model Qwen3.8-27B-FP8 --token eyJ... --tulipani
```

| Opzione | |
|---|---|
| `--api`, `--model` | URL base (fino a `/v1`) e nome del modello |
| `--token` | token/JWT; in alternativa la variabile `RB_TOKEN` |
| `--style auto\|linee\|bordi` | stile dei disegni; `auto` lo chiede al modello sulla prima pagina |
| `--no-think` | disattiva il ragionamento (`chat_template_kwargs`) |
| `--tulipani` | descrive i tulipani delle vignette senza testo utile (una richiesta per vignetta) |
| `--tulipani-tutte` | come sopra, per tutte le vignette |
| `--dpi` | risoluzione dei PDF (default 200) |
| `--parallel` | richieste contemporanee per i tulipani (default 3) |
| `--json` | scrive il JSON non compresso (leggibile e modificabile) |

Nel file vengono salvate le pagine e, per ogni casella, i dati letti dal modello con il riquadro sulla pagina. I tulipani si possono anche descrivere dopo, nell'app, con **🧭 Tulipani**.

## gen-prompts.mjs

Rigenera `prompts.json` da `index.html`:

```bash
node tools/gen-prompts.mjs          # rigenera
node tools/gen-prompts.mjs --check  # controllo (usato dalla build su GitHub)
```

## Formato `.rbk`

Il file è JSON compresso con gzip (l'app importa anche il JSON non compresso e i vecchi `.roadbook`). Contenuto:

```json
{"format":"roadbook4x4","version":1,"name":"…","style":"auto|linee|bordi",
 "notes":[{"n":61,"km":null,"partial":1.8,"cap":null,"text":"…","danger":0,"page":0,
           "image":"data:image/jpeg;base64,…  (opzionale)",
           "box":{"top":0,"left":0,"bottom":1000,"right":1000}  (opzionale, 0-1000 sulla pagina)}],
 "pages":[{"image":"data:image/jpeg;base64,…","total":12.98}]}
```

Una nota con `image` viene importata così com'è; una nota senza `image` ma con `page` e `box` viene ritagliata dall'app all'importazione.
