#!/usr/bin/env python3
"""把电脑端 Reader 的全量书源并进手机书房。

- 输入：runtime/book-sources-full.json（Reader 导出的全量 Legado 3.0 书源）
- 保留：手机现有的 sources.json（历史成功率在手机本地，键是 url，不能丢）
- 输出：android/assets/book/sources.json（紧凑格式 {n,u,s,r:{s,b,t,c}}）

只收「真能跑」的源：搜索规则 + 详情 + 目录 + 正文齐全。
搜索/目录/正文里带 <js>、@js 的源也收——手机端的 jscompat.js 兼容层会执行
Legado JS（java.ajax / data: 协议 / JSONPath / source.getVariable 等子集），
jsLib 与 header 一起带过去（jl / h 字段）。
"""
import json
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
FULL = os.path.join(ROOT, "runtime", "book-sources-full.json")
PHONE = os.path.join(ROOT, "android", "assets", "book", "sources.json")
OUT = PHONE

TOC_MAP = {"chapterList": "list", "chapterName": "name", "chapterUrl": "url"}

# 这几条是「阅读 App」专用的 JS 协议源（番茄酱 / 大灰狼融合 / 木里），
# 规则里靠 source.getVariable、data:;base64 自定义协议取书，手机端的轻量规则引擎
# 不执行 JS。它们仍然并入清单（用户点名要），但打 x 标记、不参与搜索，
# 免得每次搜索都浪费并发去跑必然失败的源。
EXTRA_NAMES = ["🌙 番茄酱", "🍅大灰狼融合4.11.25(完全版)", "🍅木里聚合s2.11[公益正式]"]


def clean(v):
    if isinstance(v, str):
        return v.strip()
    return v


def slim(d):
    """去掉空字段，省体积。"""
    out = {}
    for k, v in (d or {}).items():
        if v is None:
            continue
        if isinstance(v, str):
            v = v.strip()
            if not v:
                continue
        elif isinstance(v, dict):
            v = slim(v)
            if not v:
                continue
        elif isinstance(v, list) and not v:
            continue
        out[k] = v
    return out


def is_js(u):
    low = (u or "").lower()
    return "<js>" in low or "@js:" in low


def search_url_ok(u):
    return bool(u)


def strip_opts(u):
    s = (u or "").strip()
    m = re.match(r"^(.*?),\s*(\{.*\})\s*$", s, re.S)
    if m and ("method" in m.group(2) or "headers" in m.group(2) or "body" in m.group(2)):
        return m.group(1).strip()
    return s


def convert(x):
    r = x.get("rules") or {}
    s = slim(r.get("search") or {})
    b = slim(r.get("bookInfo") or {})
    t = slim(r.get("toc") or {})
    c = slim(r.get("content") or {})
    tt = {}
    for k, nk in TOC_MAP.items():
        if t.get(k):
            tt[nk] = t[k]
    if not (s.get("bookList") and b.get("name") and tt.get("list") and c.get("content")):
        return None
    raw = (x.get("searchUrl") or "").strip()
    # JS 搜索地址里可能就带 ,{...}，别按请求选项裁掉
    url = raw if is_js(raw) else strip_opts(raw)
    if not search_url_ok(url):
        return None
    name = (x.get("name") or "").strip()
    base = (x.get("url") or "").strip()
    if not name or not base or not url:
        return None
    y = {"n": name, "u": base, "s": url, "r": {"s": s, "b": b, "t": tt, "c": c}}
    if x.get("jsLib"):
        y["jl"] = x["jsLib"]
    if x.get("header"):
        y["h"] = x["header"]
    if name in EXTRA_NAMES:
        y["x"] = 1          # 后端已死的实验源，先别参与搜索
    return y


def main():
    full = json.load(open(FULL, encoding="utf-8")).get("sources") or []
    old = json.load(open(PHONE, encoding="utf-8")).get("sources") or []
    out, seen = [], set()

    def key(x):
        return ((x.get("u") or "").rstrip("/") + "|" + (x.get("n") or "")).lower()

    # 1) 手机现有的先留着（本地健康度是按 url 记的，顺序到运行时再排）
    for x in old:
        if not x.get("n") or not x.get("u"):
            continue
        k = key(x)
        if k in seen:
            continue
        seen.add(k)
        out.append(x)

    # 2) 电脑端全量并进来
    added = 0
    for x in full:
        if x.get("enabled") is False:
            continue
        y = convert(x)
        if not y:
            continue
        k = key(y)
        if k in seen:
            continue
        seen.add(k)
        out.append(y)
        added += 1

    # 3) 用户点名的番茄酱 / 大灰狼融合 / 木里：原样并入，打实验标记
    extra = 0
    by_name = {x.get("name"): x for x in full}
    for nm in EXTRA_NAMES:
        x = by_name.get(nm)
        if not x:
            continue
        k = key({"u": x.get("url"), "n": nm})
        if k in seen:
            continue
        seen.add(k)
        r = x.get("rules") or {}
        tt = {}
        for src_key, dst_key in TOC_MAP.items():
            v = (r.get("toc") or {}).get(src_key)
            if v:
                tt[dst_key] = v
        item = {
            "n": nm,
            "u": (x.get("url") or "").strip(),
            "s": (x.get("searchUrl") or "").strip(),
            "r": {
                "s": slim(r.get("search") or {}),
                "b": slim(r.get("bookInfo") or {}),
                "t": tt,
                "c": slim(r.get("content") or {}),
            },
            "x": 1,
        }
        if x.get("jsLib"):
            item["jl"] = x["jsLib"]
        if x.get("header"):
            item["h"] = x["header"]
        out.append(item)
        extra += 1

    # 4) 番茄：电脑书源库里带番茄字样的源保留在池子里（目前大多是套壳站，
    #    官方正文有字体加密，普通书源读不了）；书房的番茄榜单是另一条可用路径。
    fq = [x for x in out if "番茄" in (x.get("n") or "")]

    tmp = OUT + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump({"v": 1, "n": len(out), "sources": out}, f,
                  ensure_ascii=False, separators=(",", ":"))
    os.replace(tmp, OUT)
    print("phone old=%d full added=%d extra=%d total=%d  fq=%d" % (len(old), added, extra, len(out), len(fq)))
    print("size=%.1fMB" % (os.path.getsize(OUT) / 1048576.0))


if __name__ == "__main__":
    main()
