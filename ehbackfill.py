#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""ehbackfill — 给 EhViewer 的本地下载库补回 E-Hentai 标签。

EhViewer（白e / 彩e / 绿e）把标签存在 App 自己的数据库里，下载目录里只有
图片和一个隐藏文件 `.ehviewer`（gid + token + 页数）。所以一旦离开 App
（换阅读器、重装、备份到 NAS），标签就断了。

这个工具做三件事：
  1. scan   扫下载目录，从 `.ehviewer` / 目录名里取出 gid + token
  2. fetch  用 gid+token 调 E-Hentai 的 gdata 接口，拿回完整标签（25 个一批）
  3. write  给每本写 ComicInfo.xml（Kavita / Komga / Mihon 通用），
            再生成一个可以按标签筛选的离线索引页 index.html

用法：
  python3 ehbackfill.py all --dir "/path/to/EHViewer/download" --proxy http://127.0.0.1:7897
  python3 ehbackfill.py scan  --dir ... --out gallery.json
  python3 ehbackfill.py fetch --in gallery.json --out meta.json --proxy ...
  python3 ehbackfill.py write --dir ... --meta meta.json --dry-run

只依赖标准库。
"""

from __future__ import annotations

import argparse
import gzip
import html
import json
import os
import re
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import xml.sax.saxutils as saxutils

API_URL = "https://api.e-hentai.org/api.php"
UA = "Mozilla/5.0 (ehbackfill; +https://github.com/WhightePapher/ehviewer-tag-backfill)"
EHV_FILE = ".ehviewer"
NAMESPACES = ["artist", "cosplayer", "character", "female", "group", "language",
              "male", "mixed", "misc", "other", "parody", "reclass", "rows"]
LANG_ISO = {"chinese": "zh", "english": "en", "japanese": "ja", "korean": "ko",
            "russian": "ru", "spanish": "es", "french": "fr", "german": "de",
            "italian": "it", "portuguese": "pt", "thai": "th", "vietnamese": "vi",
            "polish": "pl", "dutch": "nl", "hungarian": "hu"}


# --------------------------------------------------------------------------- scan

def parse_ehviewer(path: str) -> dict | None:
    """解析 .ehviewer（SpiderInfo）。v2: VERSION/startPage/gid/token/mode/previewPages/previewPerPage/pages
    v1: startPage/gid/token/mode/previewPages/pages"""
    try:
        with open(path, "r", encoding="ascii", errors="ignore") as f:
            lines = [ln.rstrip("\r\n") for ln in f]
    except OSError:
        return None
    if len(lines) < 4:
        return None
    try:
        if lines[0].startswith("VERSION"):
            ver = lines[0].split("=", 1)[1].strip()
            if ver != "2":
                return None
            gid, token = int(lines[2]), lines[3].strip()
            pages = int(lines[7]) if len(lines) > 7 else None
        else:  # v1
            gid, token = int(lines[1]), lines[2].strip()
            pages = int(lines[5]) if len(lines) > 5 else None
    except (ValueError, IndexError):
        return None
    if not token:
        return None
    return {"gid": gid, "token": token, "pages": pages}


def scan_db(db_path: str, limit: int | None = None) -> list[dict]:
    """从 EhViewer 导出的数据库里读下载清单。

    兼容两套 schema：
      绿e(Room)     : GALLERIES + DOWNLOADS + DOWNLOAD_DIRNAME
      彩e/白e(greendao): DOWNLOADS + DOWNLOAD_DIRNAME
    """
    import sqlite3
    con = sqlite3.connect(db_path)
    con.row_factory = sqlite3.Row
    tables = {r[0] for r in con.execute("SELECT name FROM sqlite_master WHERE type='table'")}
    has_galleries = "GALLERIES" in tables
    base = "GALLERIES" if has_galleries else "DOWNLOADS"
    cols = {d[1] for d in con.execute('PRAGMA table_info("%s")' % base)}
    sel = ["g.GID", "g.TOKEN", "g.TITLE", "g.TITLE_JPN", "g.CATEGORY", "g.RATING"]
    sel.append("g.PAGES" if "PAGES" in cols else "NULL AS PAGES")
    sel.append("g.SIMPLE_LANGUAGE" if "SIMPLE_LANGUAGE" in cols else "NULL AS SIMPLE_LANGUAGE")
    if has_galleries:
        sel.append("(SELECT min(dirname) FROM DOWNLOAD_DIRNAME WHERE GID = g.GID) AS DIRNAME")
        sel.append("(SELECT label FROM DOWNLOADS WHERE GID = g.GID) AS LABEL")
    else:
        sel += ["(SELECT min(dirname) FROM DOWNLOAD_DIRNAME WHERE GID = g.GID) AS DIRNAME", "g.LABEL AS LABEL"]
    sql = "SELECT %s FROM %s g ORDER BY g.GID" % (", ".join(sel), base)
    if limit:
        sql += " LIMIT %d" % limit
    out = []
    for r in con.execute(sql):
        d = dict(r)
        if not d.get("DIRNAME"):
            continue
        out.append({
            "dirname": d["DIRNAME"], "gid": d["GID"], "token": d["TOKEN"] or None,
            "pages": d.get("PAGES"), "title": d.get("TITLE"), "title_jpn": d.get("TITLE_JPN"),
            "label": d.get("LABEL"), "rating": d.get("RATING"),
            "category": d.get("CATEGORY"), "language": d.get("SIMPLE_LANGUAGE"),
            "source": "db",
        })
    con.close()
    return out


def scan_dir(root: str) -> list[dict]:
    """遍历 EhViewer 下载目录，返回 [{dirname, gid, token, pages, source}]"""
    out = []
    for entry in sorted(os.listdir(root)):
        d = os.path.join(root, entry)
        if not os.path.isdir(d):
            continue
        rec = {"dirname": entry, "gid": None, "token": None, "pages": None, "source": None}
        info = parse_ehviewer(os.path.join(d, EHV_FILE))
        if info:
            rec.update(info, source=EHV_FILE)
        else:
            m = re.match(r"^(\d{3,})-", entry)  # 目录名兜底：gid-标题
            if m:
                rec["gid"] = int(m.group(1))
                rec["source"] = "dirname"
        if rec["gid"]:
            out.append(rec)
    return out


# --------------------------------------------------------------------------- fetch

def _opener(proxy: str | None):
    if not proxy:
        return urllib.request.build_opener()
    return urllib.request.build_opener(
        urllib.request.ProxyHandler({"http": proxy, "https": proxy}))


def fetch_batch(opener, pairs: list[tuple[int, str]]) -> tuple[dict, str | None]:
    body = json.dumps({"method": "gdata", "gidlist": [[g, t] for g, t in pairs], "namespace": 1}).encode()
    req = urllib.request.Request(API_URL, data=body, headers={
        "Content-Type": "application/json", "Accept": "application/json",
        "User-Agent": UA, "Referer": "https://e-hentai.org/"})
    try:
        with opener.open(req, timeout=45) as r:
            data = json.loads(r.read().decode("utf-8", "ignore"))
        meta = {}
        for item in data.get("gmetadata", []):
            if item.get("error"):
                continue
            meta[str(item["gid"])] = item
        return meta, None
    except urllib.error.HTTPError as e:
        return {}, "HTTP %s" % e.code
    except Exception as e:  # 网络/代理错误
        return {}, repr(e)[:160]


def fetch_all(gallery: list[dict], cache: dict, proxy: str | None,
              batch: int = 25, delay: float = 1.2, verbose: bool = True) -> dict:
    """调用 gdata 补标签；结果按 gid 缓存在 cache 里（可重入）。"""
    todo = [g for g in gallery
            if g.get("token") and str(g["gid"]) not in cache]
    if not todo:
        return cache
    opener = _opener(proxy)
    done = 0
    for i in range(0, len(todo), batch):
        chunk = todo[i:i + batch]
        pairs = [(g["gid"], g["token"]) for g in chunk]
        meta, err = fetch_batch(opener, pairs)
        for g in chunk:
            key = str(g["gid"])
            if key in meta:
                cache[key] = meta[key]
                done += 1
            else:
                cache[key] = {"gid": g["gid"], "error": err or "not found"}
        if verbose:
            print("  批次 %d/%d：拿到 %d/%d（累计 %d）%s"
                  % (i // batch + 1, (len(todo) + batch - 1) // batch,
                     len(meta), len(chunk), done, (" 错误: " + err) if err else ""),
                  flush=True)
        if err and "HTTP 5" in str(err):
            time.sleep(delay * 5)
        time.sleep(delay)
    return cache


# --------------------------------------------------------------------------- write

def tag_groups(meta: dict) -> dict[str, list[str]]:
    groups: dict[str, list[str]] = {}
    for raw in meta.get("tags") or []:
        if ":" in raw:
            ns, name = raw.split(":", 1)
        else:
            ns, name = "other", raw
        groups.setdefault(ns.strip(), []).append(name.strip())
    return groups


def comicinfo_xml(rec: dict, meta: dict) -> str:
    groups = tag_groups(meta)
    all_tags = [t for ns in groups for t in ("%s:%s" % (ns, v) for v in groups[ns])]
    artists = groups.get("artist", []) + groups.get("group", [])
    lang = groups.get("language", [])
    iso = LANG_ISO.get(lang[0].lower(), "") if lang else ""
    title = meta.get("title") or rec.get("dirname", "")
    title_jpn = meta.get("title_jpn") or ""
    url = "https://e-hentai.org/g/%s/%s/" % (meta.get("gid", rec.get("gid")), meta.get("token", rec.get("token") or ""))
    summary = "语言: %s\n页数: %s\n评分: %s\n\n标签:\n%s" % (
        ", ".join(lang) or "-", meta.get("filecount") or rec.get("pages") or "-",
        meta.get("rating") or "-", "\n".join(all_tags))
    e = saxutils.escape
    parts = [
        '<?xml version="1.0" encoding="utf-8"?>',
        '<ComicInfo xmlns:xsd="http://www.w3.org/2001/XMLSchema" '
        'xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">',
        "  <Title>%s</Title>" % e(title_jpn and (title + " / " + title_jpn) or title),
        "  <Series>%s</Series>" % e(title),
        "  <Number>%s</Number>" % e(str(meta.get("gid", ""))),
        "  <Summary>%s</Summary>" % e(summary),
        "  <Writer>%s</Writer>" % e(", ".join(dict.fromkeys(artists))),
        "  <Publisher>%s</Publisher>" % e(meta.get("uploader") or ""),
        "  <Genre>%s</Genre>" % e(", ".join(all_tags)),
        "  <Tags>%s</Tags>" % e(", ".join(all_tags)),
        "  <Web>%s</Web>" % e(url),
        "  <PageCount>%s</PageCount>" % e(str(meta.get("filecount") or rec.get("pages") or "")),
        "  <LanguageISO>%s</LanguageISO>" % e(iso),
        "  <Manga>YesAndRightToLeft</Manga>",
        "  <Category>%s</Category>" % e(meta.get("category") or ""),
        "</ComicInfo>",
    ]
    return "\n".join(parts) + "\n"


def build_index(gallery: list[dict], metas: dict, out_path: str) -> None:
    rows = []
    ns_count: dict[str, dict[str, int]] = {}
    for rec in gallery:
        meta = metas.get(str(rec["gid"]))
        if not meta or meta.get("error"):
            continue
        groups = tag_groups(meta)
        for ns, names in groups.items():
            for n in names:
                ns_count.setdefault(ns, {})[n] = ns_count.setdefault(ns, {}).get(n, 0) + 1
        rows.append({
            "gid": rec["gid"], "dir": rec["dirname"],
            "title": meta.get("title") or "", "title_jpn": meta.get("title_jpn") or "",
            "category": meta.get("category") or "", "rating": float(meta.get("rating") or 0),
            "pages": int(meta.get("filecount") or rec.get("pages") or 0),
            "posted": meta.get("posted") or "", "url": "https://e-hentai.org/g/%s/%s/" % (rec["gid"], rec.get("token") or ""),
            "tags": [("%s:%s" % (ns, n)) for ns, names in groups.items() for n in names],
        })
    payload = json.dumps({"rows": rows, "namespaces": ns_count}, ensure_ascii=False)
    tpl = """<!doctype html><html lang="zh"><head><meta charset="utf-8">
<title>EhViewer 本地库索引</title>
<style>
body{font:14px/1.5 -apple-system,"Segoe UI",sans-serif;background:#14161a;color:#d7dbe0;margin:0;padding:18px}
h1{font-size:18px;margin:0 0 12px}
input{width:100%;max-width:420px;padding:8px 10px;border-radius:6px;border:1px solid #333a44;background:#1b1f26;color:#e6e9ee;font-size:14px}
.chips{display:flex;flex-wrap:wrap;gap:6px;margin:12px 0}
.chip{padding:3px 8px;border:1px solid #333a44;border-radius:999px;cursor:pointer;font-size:12px;background:#1b1f26}
.chip.on{background:#2f6feb;border-color:#2f6feb;color:#fff}
.card{display:flex;gap:10px;padding:8px 0;border-bottom:1px solid #222831}
.gid{color:#7d8590;font-variant-numeric:tabular-nums;min-width:64px}
.t{flex:1}.t b{font-weight:600}
.meta{color:#7d8590;font-size:12px}
.tag{color:#8ab4f8;font-size:12px;margin-right:8px;cursor:pointer}
</style></head><body>
<h1>EhViewer 本地库索引 <span class="meta" id="cnt"></span></h1>
<input id="q" placeholder="搜索标题 / 标签 / 作者…（空格分隔多个关键词，全部命中）">
<div class="chips" id="ns"></div>
<div id="list"></div>
<script id="data" type="application/json">__DATA__</script>
<script>
const D=JSON.parse(document.getElementById('data').textContent);
const rows=D.rows, ns=D.namespaces;
let active=new Set();
const q=document.getElementById('q'), list=document.getElementById('list'), cnt=document.getElementById('cnt');
const nsBox=document.getElementById('ns');
Object.keys(ns).sort().forEach(k=>{
  const b=document.createElement('span'); b.className='chip'; b.textContent=k+' ('+Object.keys(ns[k]).length+')';
  b.onclick=()=>{ active.has(k)?active.delete(k):active.add(k); b.classList.toggle('on'); render(); };
  nsBox.appendChild(b);
});
function render(){
  const kw=q.value.trim().toLowerCase().split(/\\s+/).filter(Boolean);
  const out=rows.filter(r=>{
    if(active.size && ![...active].every(k=>r.tags.some(t=>t.startsWith(k+':')))) return false;
    if(!kw.length) return true;
    const hay=(r.title+' '+r.title_jpn+' '+r.tags.join(' ')).toLowerCase();
    return kw.every(k=>hay.includes(k));
  }).sort((a,b)=>b.rating-a.rating);
  cnt.textContent='共 '+rows.length+' 本，筛选出 '+out.length;
  list.innerHTML=out.map(r=>`<div class="card"><div class="gid">${r.gid}</div>
    <div class="t"><b>${esc(r.title)}</b>${r.title_jpn?' <span class="meta">'+esc(r.title_jpn)+'</span>':''}
    <div class="meta">${esc(r.category)} · ${r.pages} 页 · ★${r.rating.toFixed(1)} · ${esc(r.dir)}</div>
    <div>${r.tags.slice(0,40).map(t=>'<span class="tag" data-t="'+esc(t)+'">'+esc(t)+'</span>').join('')}</div></div></div>`).join('');
  list.querySelectorAll('.tag').forEach(el=>el.onclick=()=>{ q.value=el.dataset.t.split(':')[1]; render(); });
}
function esc(s){return (s||'').replace(/[&<>"]/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c]));}
q.oninput=render; render();
</script></body></html>"""
    with open(out_path, "w", encoding="utf-8") as f:
        f.write(tpl.replace("__DATA__", payload))


def write_all(root: str, gallery: list[dict], metas: dict, dry: bool,
              with_index: bool = True) -> tuple[int, int]:
    wrote = skipped = 0
    for rec in gallery:
        meta = metas.get(str(rec["gid"]))
        if not meta or meta.get("error"):
            skipped += 1
            continue
        dest = os.path.join(root, rec["dirname"], "ComicInfo.xml")
        if dry:
            print("[dry] %s" % dest)
            wrote += 1
            continue
        with open(dest, "w", encoding="utf-8") as f:
            f.write(comicinfo_xml(rec, meta))
        wrote += 1
    if with_index and not dry:
        idx = os.path.join(root, "eh-index.html")
        build_index(gallery, metas, idx)
        print("索引页：%s" % idx)
    return wrote, skipped


# --------------------------------------------------------------------------- cli

def load_json(path: str) -> dict | list:
    if not os.path.exists(path):
        return {}
    opener = gzip.open if path.endswith(".gz") else open
    with opener(path, "rt", encoding="utf-8") as f:
        return json.load(f)


def save_json(path: str, obj) -> None:
    opener = gzip.open if path.endswith(".gz") else open
    with opener(path, "wt", encoding="utf-8") as f:
        json.dump(obj, f, ensure_ascii=False, indent=1)


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description="给 EhViewer 本地下载库补回 E-Hentai 标签")
    sub = ap.add_subparsers(dest="cmd", required=True)

    s = sub.add_parser("scan", help="扫描下载目录（或导出的数据库），取出 gid/token")
    s.add_argument("--dir", help="EhViewer/download 目录")
    s.add_argument("--db", help="App 导出的数据库（绿e/彩e/白e 都行）")
    s.add_argument("--limit", type=int, default=None)
    s.add_argument("--out", default="gallery.json")

    f = sub.add_parser("fetch", help="调用 gdata 接口拿标签")
    f.add_argument("--in", dest="inp", default="gallery.json")
    f.add_argument("--out", default="meta.json")
    f.add_argument("--cache", default="meta.json")
    f.add_argument("--proxy", default=os.environ.get("EHBACKFILL_PROXY"))
    f.add_argument("--batch", type=int, default=25)
    f.add_argument("--delay", type=float, default=1.2)

    w = sub.add_parser("write", help="生成 ComicInfo.xml 和索引页")
    w.add_argument("--dir", required=True)
    w.add_argument("--gallery", default="gallery.json")
    w.add_argument("--meta", default="meta.json")
    w.add_argument("--dry-run", action="store_true")
    w.add_argument("--no-index", action="store_true")

    a = sub.add_parser("all", help="scan + fetch + write")
    a.add_argument("--dir", required=True)
    a.add_argument("--proxy", default=os.environ.get("EHBACKFILL_PROXY"))
    a.add_argument("--workdir", default=".")
    a.add_argument("--dry-run", action="store_true")

    args = ap.parse_args(argv)

    if args.cmd == "scan":
        if args.db:
            gallery = scan_db(args.db, args.limit)
        else:
            gallery = scan_dir(args.dir)
            if args.limit:
                gallery = gallery[:args.limit]
        save_json(args.out, gallery)
        miss = [g for g in gallery if not g.get("token")]
        print("扫描 %d 本；有 token %d；只有 gid %d（这些查不了 tag）"
              % (len(gallery), len(gallery) - len(miss), len(miss)))
        return 0

    if args.cmd == "fetch":
        gallery = load_json(args.inp)
        cache = load_json(args.cache) if os.path.exists(args.cache) else {}
        t0 = time.time()
        cache = fetch_all(gallery, cache, args.proxy, args.batch, args.delay)
        save_json(args.out, cache)
        ok = sum(1 for v in cache.values() if not v.get("error"))
        print("完成：%d 条缓存，%d 条成功（%.1fs）" % (len(cache), ok, time.time() - t0))
        return 0

    if args.cmd == "write":
        gallery = load_json(args.gallery)
        metas = load_json(args.meta)
        wrote, skipped = write_all(args.dir, gallery, metas, args.dry_run, not args.no_index)
        print("写入 %d，跳过 %d（无标签或查询失败）" % (wrote, skipped))
        return 0

    if args.cmd == "all":
        work = args.workdir
        os.makedirs(work, exist_ok=True)
        gpath = os.path.join(work, "gallery.json")
        mpath = os.path.join(work, "meta.json")
        gallery = scan_dir(args.dir)
        save_json(gpath, gallery)
        print("扫描到 %d 本" % len(gallery))
        cache = load_json(mpath) if os.path.exists(mpath) else {}
        cache = fetch_all(gallery, cache, args.proxy)
        save_json(mpath, cache)
        wrote, skipped = write_all(args.dir, gallery, cache, args.dry_run)
        print("写入 %d，跳过 %d" % (wrote, skipped))
        return 0

    return 1


if __name__ == "__main__":
    sys.exit(main())
