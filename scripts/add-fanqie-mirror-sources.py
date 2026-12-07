#!/usr/bin/env python3
"""把「番閱 API」三条番茄书源并进手机书房 sources.json（幂等）。

来源：/Users/wuwu/D盘/番茄小说书源/fanqie_fanyue_sources.json
这三条是标准 Legado 3.0 规则：搜索/详情/目录/正文全走 JSON 接口，
只靠 JSONPath + header（X-API-Token），不需要 jsLib，手机端引擎直接能跑。
"""
import json
import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PHONE = os.path.join(ROOT, "android", "assets", "book", "sources.json")
SRC = "/Users/wuwu/D盘/番茄小说书源/fanqie_fanyue_sources.json"

SEARCH_KEYS = ["bookList", "name", "author", "bookUrl", "coverUrl", "intro", "kind", "lastChapter", "wordCount"]
BOOK_KEYS = ["name", "author", "coverUrl", "intro", "kind", "lastChapter", "tocUrl", "wordCount"]
TOC_KEYS = {"chapterList": "list", "chapterName": "name", "chapterUrl": "url"}


def slim(d):
    out = {}
    for k, v in (d or {}).items():
        if v is None:
            continue
        if isinstance(v, str):
            v = v.strip()
            if not v:
                continue
        out[k] = v
    return out


def compact(x):
    r = x.get("rules") or (x.get("ruleSearch") and {
        "search": x.get("ruleSearch"), "bookInfo": x.get("ruleBookInfo"),
        "toc": x.get("ruleToc"), "content": x.get("ruleContent"),
    }) or {}
    s = slim({k: (r.get("search") or {}).get(k) for k in SEARCH_KEYS if (r.get("search") or {}).get(k)})
    b = slim({k: (r.get("bookInfo") or {}).get(k) for k in BOOK_KEYS if (r.get("bookInfo") or {}).get(k)})
    t = {}
    for sk, dk in TOC_KEYS.items():
        v = (r.get("toc") or {}).get(sk)
        if v:
            t[dk] = v
    c = slim({"content": (r.get("content") or {}).get("content")})
    y = {
        "n": x["bookSourceName"].strip(),
        "u": x["bookSourceUrl"].strip(),
        "s": x["searchUrl"].strip(),
        "r": {"s": s, "b": b, "t": t, "c": c},
    }
    if x.get("header"):
        y["h"] = x["header"]
    return y


def main():
    news = [compact(x) for x in json.load(open(SRC, encoding="utf-8"))]
    d = json.load(open(PHONE, encoding="utf-8"))
    ss = d.get("sources") or []
    by = {x.get("n"): i for i, x in enumerate(ss)}
    added = updated = 0
    for y in news:
        i = by.get(y["n"])
        if i is None:
            ss.append(y)
            by[y["n"]] = len(ss) - 1
            added += 1
        else:
            ss[i] = y
            updated += 1
    d["sources"] = ss
    d["n"] = len(ss)
    tmp = PHONE + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(d, f, ensure_ascii=False, separators=(",", ":"))
    os.replace(tmp, PHONE)
    print("fanqie mirrors added=%d updated=%d total=%d" % (added, updated, len(ss)))


if __name__ == "__main__":
    main()
