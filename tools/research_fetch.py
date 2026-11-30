"""Fetch robots.txt / terms pages / official rule pages and store them as plain text.
Runs on CI only (the dev container has no access to these hosts). Output: research/*.txt"""
import html, os, re, sys, urllib.request, urllib.error, subprocess

OUT = sys.argv[1] if len(sys.argv) > 1 else "research"
os.makedirs(OUT, exist_ok=True)
UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"

def fetch(url):
    req = urllib.request.Request(url, headers={"User-Agent": UA, "Accept-Language": "tr-TR,tr;q=0.9,en;q=0.8"})
    try:
        with urllib.request.urlopen(req, timeout=90) as r:
            return r.status, r.headers.get("Content-Type", ""), r.read(), r.geturl()
    except urllib.error.HTTPError as e:
        body = b""
        try: body = e.read()
        except Exception: pass
        return e.code, (e.headers.get("Content-Type", "") if e.headers else ""), body, url
    except Exception as e:
        return -1, "", str(e).encode(), url

def to_text(ct, data):
    if "pdf" in ct or data[:4] == b"%PDF":
        open("/tmp/x.pdf", "wb").write(data)
        try:
            return subprocess.run(["pdftotext", "-layout", "/tmp/x.pdf", "-"], capture_output=True, text=True, timeout=120).stdout
        except Exception as e:
            return f"pdftotext failed: {e}"
    s = data.decode("utf-8", "replace")
    if "html" in ct or "<html" in s[:3000].lower():
        s = re.sub(r"(?is)<(script|style|noscript)[^>]*>.*?</\1>", " ", s)
        links = re.findall(r'(?is)<a[^>]+href="([^"]+)"[^>]*>(.*?)</a>', s)
        s = re.sub(r"(?is)<br\s*/?>|</p>|</div>|</li>|</tr>|</td>|</h\d>", "\n", s)
        s = re.sub(r"(?s)<[^>]+>", " ", s)
        s = html.unescape(s)
        s = re.sub(r"[ \t\r\f\v]+", " ", s)
        s = re.sub(r"\n\s*\n+", "\n", s)
        s += "\n\n=== LINKS ===\n" + "\n".join(f"{re.sub(r'<[^>]+>','',t).strip()[:80]} -> {h}" for h, t in links)
    return s

here = os.path.dirname(os.path.abspath(__file__))
targets = [l.split(None, 1) for l in open(os.path.join(here, "research_urls.txt")) if l.strip() and not l.startswith("#")]
index = []
for name, url in targets:
    url = url.strip()
    st, ct, data, final = fetch(url)
    txt = data.decode("utf-8", "replace") if (st <= 0 or name.endswith("_raw")) else to_text(ct, data)
    with open(os.path.join(OUT, name + ".txt"), "w") as f:
        f.write(f"URL: {url}\nFINAL: {final}\nSTATUS: {st}\nCONTENT-TYPE: {ct}\nBYTES: {len(data)}\n\n{txt[:400000]}")
    index.append(f"{name}\t{st}\t{len(data)}\t{url}")
    print(index[-1], flush=True)
open(os.path.join(OUT, "INDEX.txt"), "w").write("\n".join(index) + "\n")
