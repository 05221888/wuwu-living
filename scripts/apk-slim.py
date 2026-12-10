#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
大肥猪 APK 体积分析 + 文本资源压缩瘦身

背景（实测）：build.sh 用 `zip -0 -r` 把所有 assets 以 stored 方式打进 APK，
其中纯文本资源共 7.38 MB 却一个字节都没压缩。assets/ 下最大的三个：
  assets/book/sources.json   4.86 MB   (3015 条书源，纯 JSON)
  assets/vod/hls.min.js      0.39 MB   ┐ 与 assets/hls.min.js 内容完全相同
  assets/hls.min.js          0.39 MB   ┘ （重复一份，纯浪费）
本脚本：① 报告可压缩空间与重复文件；② --apply 时把 build.sh 改成
「二进制仍 stored、文本改 deflate」，不改运行时行为（WebView 经
shouldInterceptRequest 读流，压缩方式对读取透明）。

用法：
  python3 scripts/apk-slim.py                    # 只分析
  python3 scripts/apk-slim.py --apply            # 改 build.sh（幂等）
  python3 scripts/apk-slim.py --apk android/dist/大肥猪.apk   # 指定包

退出码：0 正常；1 参数/文件问题。
"""
import argparse
import hashlib
import os
import sys
import zipfile

TEXT_EXT = ('.html', '.js', '.css', '.json', '.mjs', '.txt', '.svg', '.map')
STORE_MARK = '( cd . && zip -q -0 -r build/unsigned.apk assets )'


def analyze(apk):
    if not os.path.isfile(apk):
        print(f"没有这个 APK：{apk}")
        return 1
    z = zipfile.ZipFile(apk)
    raw_total = 0
    stored_text = []
    digests = {}
    dup = []
    for i in z.infolist():
        if not i.filename.startswith('assets/'):
            continue
        if not i.filename.endswith(TEXT_EXT):
            continue
        raw_total += i.file_size
        if i.compress_type == 0:
            # 估算 deflate 后体积：真实压缩率靠抽样压缩量一次
            stored_text.append((i.file_size, i.filename))
        h = hashlib.sha256(z.read(i.filename)).hexdigest()
        if h in digests and digests[h] != i.filename:
            dup.append((i.file_size, digests[h], i.filename))
        else:
            digests[h] = i.filename
    z.close()

    print(f"APK: {apk}")
    print(f"assets 文本资源合计：{raw_total/1048576:.2f} MB")
    print(f"其中 stored（未压缩）：{sum(s for s, _ in stored_text)/1048576:.2f} MB"
          f" / {len(stored_text)} 个文件")
    print("\n最大的 8 个文本资源：")
    for s, n in sorted(stored_text, reverse=True)[:8]:
        print(f"  {s/1024:9.1f} KB  {n}")
    if dup:
        print("\n重复文件（内容 SHA-256 相同）：")
        for s, a, b in sorted(dup, reverse=True):
            print(f"  {s/1024:9.1f} KB  {a}  ==  {b}")
        print(f"  可省：{sum(s for s, _, _ in dup)/1048576:.2f} MB")
    else:
        print("\n没有重复的文本资源")

    # 抽样实测压缩率：对最大那个做一次 deflate 看能压到多少
    biggest = max(stored_text, default=None)
    stored_sum = sum(s for s, _ in stored_text)
    if not stored_text:
        print("\n文本资源已全部压缩，没有可再压缩的空间")
    elif biggest:
        z = zipfile.ZipFile(apk)
        data = z.read(biggest[1])
        z.close()
        import zlib
        comp = len(zlib.compress(data, 6))
        rate = comp / len(data) if data else 1
        # 只能拿「仍是 stored 的那部分」去估：拿全量 × 单文件压缩比会得出荒谬的 6.70MB→0.01MB
        est = stored_sum * rate
        print(f"\n最大未压缩文件 {biggest[1]} 实测 deflate 比 {rate:.3f}")
        print(f"仍为 stored 的文本：{stored_sum/1024:.1f} KB，改 deflate 预估 "
              f"{est/1024:.1f} KB（省 {(stored_sum-est)/1024:.1f} KB）")
    return 0


def apply_build_sh(src='android'):
    path = os.path.join(src, 'build.sh')
    s = open(path, encoding='utf-8').read()
    if "文本资源改回 deflate" in s:
        print("build.sh 已经改过（幂等跳过）")
        return 0
    if STORE_MARK not in s:
        print("找不到打包锚点，build.sh 结构已变，先人工确认")
        return 1
    patched = s.replace(
        STORE_MARK,
        STORE_MARK + """
# 文本资源改回 deflate：stored 的 7 MB 文本压完只剩一小半，WebView 走流读取不受影响。
# so / tar.gz / 图片仍保持 stored —— 它们要么已压缩，要么需要直接 mmap。
( cd . && zip -q -r build/unsigned.apk \\
    $(find assets \\( -name '*.html' -o -name '*.js' -o -name '*.css' \\
        -o -name '*.json' -o -name '*.mjs' -o -name '*.svg' \\)) )""")
    open(path, 'w', encoding='utf-8').write(patched)
    print("已改 build.sh：文本 assets 重新以 deflate 写入")
    return 0


if __name__ == '__main__':
    ap = argparse.ArgumentParser()
    ap.add_argument('--apk', default='android/dist/大肥猪.apk')
    ap.add_argument('--apply', action='store_true')
    ap.add_argument('--src', default='android')
    a = ap.parse_args()
    rc = analyze(a.apk)
    if a.apply:
        rc = apply_build_sh(a.src) or rc
    sys.exit(rc)
