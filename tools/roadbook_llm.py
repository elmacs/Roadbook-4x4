#!/usr/bin/env python3
"""
Prepara un roadbook elaborato (file .rbk, JSON compresso con gzip) dal PDF o dalle foto delle pagine,
usando un modello vision con API compatibile OpenAI (vLLM, Gemini, Claude...).
Il file si importa nell'app Roadbook 4x4 con "Roadbook → Importa": l'app ritaglia
le vignette con il proprio rilevamento della griglia.

I prompt sono gli stessi dell'app (tools/prompts.json, generato da index.html).

Esempi:
  python3 tools/roadbook_llm.py roadbook.pdf -o giro.rbk \
      --api https://mio-server/v1 --model Qwen3.8-27B-FP8 --no-think
  RB_TOKEN=eyJ... python3 tools/roadbook_llm.py p1.jpg p2.jpg --api ... --model ... --tulipani

Dipendenze: Pillow (pip install pillow); per i PDF PyMuPDF (pip install pymupdf)
oppure il comando pdftoppm (pacchetto poppler-utils).
"""
import argparse, base64, gzip, io, json, os, re, shutil, subprocess, sys, tempfile, time, urllib.request, urllib.error
from concurrent.futures import ThreadPoolExecutor

try:
    from PIL import Image
except ImportError:
    sys.exit("Serve Pillow: pip install pillow")

HERE = os.path.dirname(os.path.abspath(__file__))


def load_prompts():
    with open(os.path.join(HERE, "prompts.json"), encoding="utf-8") as f:
        return json.load(f)


# ---------- pagine ----------
def pdf_pages(path, dpi):
    try:
        import fitz  # PyMuPDF
        doc = fitz.open(path)
        out = []
        for page in doc:
            pix = page.get_pixmap(dpi=dpi)
            out.append(Image.open(io.BytesIO(pix.tobytes("png"))).convert("RGB"))
        return out
    except ImportError:
        pass
    if not shutil.which("pdftoppm"):
        sys.exit("Per i PDF serve PyMuPDF (pip install pymupdf) oppure pdftoppm (poppler-utils)")
    with tempfile.TemporaryDirectory() as d:
        subprocess.run(["pdftoppm", "-r", str(dpi), "-jpeg", path, os.path.join(d, "p")], check=True)
        files = sorted(f for f in os.listdir(d) if f.endswith(".jpg"))
        return [Image.open(os.path.join(d, f)).convert("RGB") for f in files]


def load_pages(inputs, dpi):
    pages = []
    for p in inputs:
        if p.lower().endswith(".pdf"):
            pages += pdf_pages(p, dpi)
        else:
            from PIL import ImageOps
            pages.append(ImageOps.exif_transpose(Image.open(p)).convert("RGB"))
    return pages


def resized(img, maxside):
    k = min(1.0, maxside / max(img.size))
    return img if k >= 1 else img.resize((round(img.width * k), round(img.height * k)), Image.LANCZOS)


def data_url(img, maxside, q=85):
    b = io.BytesIO()
    resized(img, maxside).save(b, "JPEG", quality=q)
    return "data:image/jpeg;base64," + base64.b64encode(b.getvalue()).decode()


# ---------- API ----------
class Api:
    def __init__(self, a):
        self.url = a.api.rstrip("/") + "/chat/completions"
        self.model, self.token, self.no_think = a.model, a.token, a.no_think
        self.claude = "anthropic.com" in a.api or a.model.lower().startswith("claude")

    def chat(self, system, text, image, max_tokens):
        body = {"model": self.model, "max_tokens": max_tokens,
                "messages": [{"role": "system", "content": system},
                             {"role": "user", "content": [{"type": "text", "text": text},
                                                          {"type": "image_url", "image_url": {"url": image}}]}]}
        if not self.claude:
            body["temperature"] = 0
            if self.no_think:
                body["chat_template_kwargs"] = {"enable_thinking": False}
        h = {"Content-Type": "application/json"}
        if self.token:
            h["Authorization"] = "Bearer " + self.token
        last = None
        for attempt in range(3):
            try:
                req = urllib.request.Request(self.url, json.dumps(body).encode(), h)
                with urllib.request.urlopen(req, timeout=600) as r:
                    j = json.load(r)
                c = j["choices"][0]
                return c["message"].get("content") or "", c.get("finish_reason") or ""
            except urllib.error.HTTPError as e:
                last = "HTTP %d %s" % (e.code, e.read()[:200].decode(errors="replace"))
                if e.code < 500 and e.code != 429:
                    break
            except Exception as e:  # rete
                last = str(e)
            time.sleep(2 * (attempt + 1))
        raise RuntimeError(last)


# ---------- risposte JSON (tollerante come l'app) ----------
def clean(t):
    t = re.sub(r"<think>[\s\S]*?</think>", "", t or "", flags=re.I)
    t = re.sub(r"```(?:json)?", "", t, flags=re.I)
    return t.strip()


def loads_loose(s):
    s = re.sub(r"(:\s*-?)0+(\d)", r"\1\2", s)          # zeri iniziali
    s = re.sub(r"(:\s*-?\d+),(\d+)", r"\1.\2", s)       # virgola decimale
    s = re.sub(r",\s*([}\]])", r"\1", s)                 # virgole finali
    return json.loads(s)


def parse_page(t):
    t = clean(t)
    a, b = t.find("{"), t.rfind("}")
    if a < 0 or b <= a:
        raise ValueError("risposta non in JSON")
    d = loads_loose(t[a:b + 1])
    rows = d.get("rows") or next((v for v in d.values() if isinstance(v, list)), [])
    return rows, d.get("page_total")


def parse_obj(t):
    t = clean(t)
    a, b = t.find("{"), t.rfind("}")
    if a < 0 or b <= a:
        return None
    try:
        return loads_loose(t[a:b + 1])
    except Exception:
        return None


def num(v):
    if v is None or v == "":
        return None
    try:
        return float(str(v).replace(",", "."))
    except ValueError:
        return None


# ---------- tulipani per vignetta (stessa logica di tulipText nell'app) ----------
M = {"dritto": "Dritto", "tenere destra": "Tenere DX", "tenere sinistra": "Tenere SX", "destra": "DX", "sinistra": "SX",
     "tornante destra": "Tornante a DX", "tornante sinistra": "Tornante a SX", "inversione": "Inversione di marcia"}
P = {"alto": "Dritto", "alto-sinistra": "Tenere SX", "alto-destra": "Tenere DX", "sinistra": "SX", "destra": "DX",
     "basso-sinistra": "Tornante a SX", "basso-destra": "Tornante a DX", "basso": "Inversione di marcia"}
OK = {"dritto": ["alto", "alto-sinistra", "alto-destra"], "tenere destra": ["alto", "alto-destra", "destra"],
      "tenere sinistra": ["alto", "alto-sinistra", "sinistra"], "destra": ["destra", "alto-destra", "basso-destra"],
      "sinistra": ["sinistra", "alto-sinistra", "basso-sinistra"], "tornante destra": ["basso-destra", "destra", "basso"],
      "tornante sinistra": ["basso-sinistra", "sinistra", "basso"], "inversione": ["basso", "basso-sinistra", "basso-destra"]}


def tulip_text(o):
    f = str(o.get("freccia") or "").lower().strip()
    pt = re.sub(r"\s+", "-", str(o.get("punta") or "").lower().strip())
    side = lambda v: "d" if "destr" in v else "s" if "sinis" in v else None
    t, check, swap = M.get(f), False, False
    if pt in P and (not t or pt not in OK.get(f, [])):
        t, check = P[pt], bool(f)
        swap = bool(side(f) and side(pt) and side(f) != side(pt))
    if not t:
        return "vedi disegno" if (f or pt) else None
    lst = lambda v: [str(z).lower() for z in (v if isinstance(v, list) else [v] if v else [])]
    fondo = lambda v: None if not v else "s" if re.search(r"sterr|tratt|punt", str(v).lower()) else "a"
    fa, fu = fondo(o.get("arrivo")), fondo(o.get("uscita"))
    if fu is None and o.get("sterrato") in (True, "true"):
        fu = "s"
    if fa == "s" and fu == "s":
        t += " sullo sterrato"
    elif fa == "s" and fu == "a":
        t += ", fine sterrato"
    elif fu == "s":
        t += ", inizio sterrato" if fa == "a" else " sullo sterrato"
    sim = lst(o.get("simboli"))
    if any("preced" in z for z in sim):
        t += ", dare precedenza"
    if any("stop" in z for z in sim):
        t += ", stop"
    ig = lst(o.get("ignorare"))
    d, sx = any(re.search(r"destr|dx", z) for z in ig), any(re.search(r"sinis|sx", z) for z in ig)
    if swap:
        d, sx = sx, d
    if d and sx:
        t += ", ignorare le strade a DX e SX"
    elif d:
        t += ", ignorare la strada a DX"
    elif sx:
        t += ", ignorare la strada a SX"
    return t + (" (verificare)" if check else "")


def meaningful(t):
    c = re.sub(r"\+?\d[\d\s\-/.]{6,}\w*", " ", str(t or ""))
    c = re.sub(r"\d+[.,]?\d*", " ", c)
    return bool(re.search(r"[A-Za-zÀ-ÿ]{4,}", c) or re.search(r"\b(dx|sx|DX|SX)\b", c))


def box_of(r):
    b = r.get("box")
    if isinstance(b, dict):
        return [num(b.get("left")), num(b.get("top")), num(b.get("right")), num(b.get("bottom"))]
    if isinstance(b, list) and len(b) == 4:
        return [num(v) for v in b]
    return None


def crop_cell(img, r, pad=0.03):
    b = box_of(r)
    if not b or None in b:
        return None
    x0, y0, x1, y1 = [v / 1000 for v in b]
    W, H = img.size
    x0, y0, x1, y1 = max(0, x0 - pad) * W, max(0, y0 - pad) * H, min(1, x1 + pad) * W, min(1, y1 + pad) * H
    if x1 - x0 < 20 or y1 - y0 < 20:
        return None
    c = img.crop((round(x0), round(y0), round(x1), round(y1)))
    L = max(c.size)
    k = 768 / L if L < 768 else 1024 / L if L > 1024 else 1
    return c.resize((round(c.width * k), round(c.height * k)), Image.LANCZOS) if k != 1 else c


# ---------- main ----------
def main():
    ap = argparse.ArgumentParser(description="Prepara un file .rbk con il tuo modello vision (API compatibile OpenAI).")
    ap.add_argument("inputs", nargs="+", help="PDF e/o immagini delle pagine, nell'ordine")
    ap.add_argument("-o", "--out", help="file di uscita (default: <nome>.rbk)")
    ap.add_argument("--json", action="store_true", help="scrive il JSON non compresso (leggibile; l'app lo importa comunque)")
    ap.add_argument("--api", required=True, help="URL base, es. https://server/v1")
    ap.add_argument("--model", required=True)
    ap.add_argument("--token", default=os.environ.get("RB_TOKEN") or os.environ.get("RB_API_TOKEN"), help="token/JWT (o variabile RB_TOKEN)")
    ap.add_argument("--name", help="nome del roadbook")
    ap.add_argument("--style", choices=["auto", "linee", "bordi"], default="auto", help="stile dei disegni (default: rilevato dal modello)")
    ap.add_argument("--no-think", action="store_true", help="disattiva il ragionamento (Qwen e simili su vLLM)")
    ap.add_argument("--tulipani", action="store_true", help="descrive anche i tulipani vignetta per vignetta (solo vignette senza testo utile)")
    ap.add_argument("--tulipani-tutte", action="store_true", help="come --tulipani ma per tutte le vignette")
    ap.add_argument("--dpi", type=int, default=200, help="risoluzione per i PDF (default 200)")
    ap.add_argument("--parallel", type=int, default=3, help="richieste contemporanee per i tulipani (default 3)")
    a = ap.parse_args()

    prompts = load_prompts()
    api = Api(a)
    name = a.name or os.path.splitext(os.path.basename(a.inputs[0]))[0]
    out = a.out or re.sub(r"[^\w\-À-ÿ ]+", "", name).strip().replace(" ", "-") + ".rbk"

    pages = load_pages(a.inputs, a.dpi)
    if not pages:
        sys.exit("Nessuna pagina")
    print("%d pagine" % len(pages))

    style = a.style
    if style == "auto":
        try:
            t, _ = api.chat(prompts["style_prompt"], "Che stile hanno i disegni?", data_url(pages[0], 1200, 80), 300)
            t = clean(t).lower()
            style = "bordi" if ("bordi" in t and ("linee" not in t or t.index("bordi") < t.index("linee"))) else "linee" if "linee" in t else "linee"
        except Exception as e:
            print("  stile non rilevato (%s): uso 'linee'" % e)
            style = "linee"
    print("stile dei disegni:", style)

    file_pages, notes = [], []
    for i, img in enumerate(pages):
        print("pagina %d/%d…" % (i + 1, len(pages)), end=" ", flush=True)
        rows, total, info = [], None, ""
        for attempt in range(2):
            try:
                t, fin = api.chat(prompts["page_prompt"][style], "Estrai tutte le caselle di questa pagina di roadbook.", data_url(img, 1600), 6000)
                rows, total = parse_page(t)
                info = "%d caselle (%s)" % (len(rows), a.model)
                break
            except Exception as e:
                info = "errore: %s" % e
        print(info)
        file_pages.append({"image": data_url(img, 2400, 85), "status": "", "total": num(total), "info": info})
        for r in rows:
            if not isinstance(r, dict):
                continue
            notes.append({"n": num(r.get("n")), "km": num(r.get("km")), "partial": num(r.get("partial")), "cap": num(r.get("cap")),
                          "text": str(r.get("text") or ""), "danger": int(num(r.get("danger")) or 0), "page": i,
                          "box": r.get("box"), "_img": img})

    if a.tulipani or a.tulipani_tutte:
        todo = [x for x in notes if a.tulipani_tutte or not meaningful(x["text"])]
        print("tulipani: %d vignette…" % len(todo))

        def one(x):
            c = crop_cell(x["_img"], x)
            if c is None:
                return
            for _ in range(2):
                try:
                    t, _ = api.chat(prompts["tulip_cell_prompt"][style], "Vignetta %s." % ("%03d" % x["n"] if x["n"] is not None else "senza numero"), data_url(c, 1024, 90), 400)
                    o = parse_obj(t)
                    if o:
                        s = tulip_text(o)
                        if s:
                            line = "↳ " + s + " (LLM)"
                            x["text"] = x["text"] + "\n" + line if meaningful(x["text"]) else line
                        return
                except Exception as e:
                    print("  vignetta %s: %s" % (x["n"], e))
        with ThreadPoolExecutor(max(1, a.parallel)) as ex:
            list(ex.map(one, todo))

    for x in notes:
        x.pop("_img", None)
    data = json.dumps({"format": "roadbook4x4", "version": 1, "app": "roadbook_llm.py", "name": name, "style": style,
                       "pages": file_pages, "notes": notes}, ensure_ascii=False).encode("utf-8")
    with open(out, "wb") as f:
        f.write(data if a.json else gzip.compress(data, 9))
    print("scritto %s (%d note, %.1f MB): importalo nell'app con Roadbook → Importa" % (out, len(notes), os.path.getsize(out) / 1e6))


if __name__ == "__main__":
    main()
