#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
WebView 83 兼容兜底：把 color-mix() 生成等价的 rgba() 静态前置声明

背景（实测量过）：
  MIX 2S 的 WebView 是 83.0.4103.101，不支持 color-mix()（Chromium 111 才有）。
  不支持时整条声明被丢弃 —— assets/assets/dfz-2.css 里有 47 处 color-mix，
  在手机上就是「背景/描边/光晕整条消失」。assets/assets/dfz-m.css 的 .top
  手写了 background:var(--bg) 兜底，其余没写。

做法（不猜颜色）：
  从 CSS 里读出 `--var:#rrggbb` 的真实值，把
      color-mix(in srgb, var(--ok) 12%, transparent)
  折算成
      rgba(r,g,b,0.12)
  其余结构（linear-gradient / radial-gradient / box-shadow）原样保留，
  于是在 83 上视觉接近新版内核，在新内核上因后一条声明覆盖而完全不影响。

不处理 aspect-ratio：需要给容器加 padding-top + height:0，会改变卡片内部
文字布局，风险高于收益（83 上退化成自适应高度本来可接受）。

用法：
  python3 scripts/webview83-css-fallback.py --dry-run     # 只打印样例
  python3 scripts/webview83-css-fallback.py --apply       # 写盘（幂等）
  python3 scripts/webview83-css-fallback.py --focus       # 追加键盘焦点可见性

幂等：已插入的行带 /*wv83fb*/ 标记，重复执行自动跳过。
退出码：0 完成；2 无文件可改。
"""
import argparse
import os
import re
import sys

MARK = '/*wv83fb*/'
MIX = re.compile(
    r'color-mix\(\s*in\s+srgb\s*,\s*var\((--[\w-]+)\)\s*(\d+(?:\.\d+)?)%\s*,\s*transparent\s*\)')
VAR_DEF = re.compile(r'(--[\w-]+)\s*:\s*(#[0-9a-fA-F]{6}|#[0-9a-fA-F]{3})')
DECL = re.compile(r'^\s*([\w-]+)\s*:\s*(.+;)\s*$')


def hex_to_rgb(h):
    h = h.lstrip('#')
    if len(h) == 3:
        h = ''.join(c * 2 for c in h)
    return int(h[0:2], 16), int(h[2:4], 16), int(h[4:6], 16)


def load_vars(paths):
    """收集所有 --var:#hex 定义（含主题块里的覆盖，后出现的覆盖先出现的）。"""
    table = {}
    for p in paths:
        if not os.path.isfile(p):
            continue
        s = open(p, encoding='utf-8').read()
        for name, val in VAR_DEF.findall(s):
            table[name] = val
    return table


def make_fallback(decl_value, table):
    """把一条含 color-mix 的值换算成静态等价；有任一 mix 解不了就返回 None。"""
    def repl(m):
        name, pct = m.group(1), float(m.group(2))
        hx = table.get(name)
        if not hx:
            return m.group(0)          # 留着，交给后面的检测判定为「不可解析」
        r, g, b = hex_to_rgb(hx)
        return f'rgba({r},{g},{b},{pct / 100:.2f})'

    out = MIX.sub(repl, decl_value)
    if 'color-mix(' in out:
        return None
    return out


def process(path, table, apply_changes, samples):
    if not os.path.isfile(path):
        return 0
    src = open(path, encoding='utf-8').read()
    if MARK in src:
        print(f"  [跳过·已补] {path}")
        return 0

    added = 0
    skipped = 0
    out_lines = []
    for line in src.splitlines(True):
        if 'color-mix(' not in line:
            out_lines.append(line)
            continue

        indent = line[:len(line) - len(line.lstrip())]
        body = line.strip()

        if '{' in body:
            # 选择器与声明同在一行：拆出选择器，为每条可解析的声明补一条同名规则
            head, _, rest = body.partition('{')
            decls = [d.strip() for d in rest.rstrip('}').split(';') if d.strip()]
            for d in decls:
                m = re.match(r'([\w-]+)\s*:\s*(.+)$', d)
                if not m:
                    continue
                prop, val = m.group(1), m.group(2)
                if 'color-mix(' not in val:
                    continue          # 只补含 mix 的声明，别把整行其它声明重写一遍
                fb = make_fallback(val, table)
                if fb is None:
                    skipped += 1
                    continue
                out_lines.append(f"{indent}{MARK}{head}{{{prop}:{fb}}}\n")
                added += 1
                if len(samples) < 6:
                    samples.append((path, f"{head}{{{prop}:{fb}}}"))
            out_lines.append(line)
            continue

        m = DECL.match(line)
        if not m:
            skipped += 1
            out_lines.append(line)
            continue
        prop, val = m.group(1), m.group(2)
        fb = make_fallback(val, table)
        if fb is None:
            skipped += 1
            out_lines.append(line)
            continue
        out_lines.append(f"{indent}{MARK}{prop}:{fb}\n")
        added += 1
        if len(samples) < 6:
            samples.append((path, f"{prop}:{fb}"))
        out_lines.append(line)

    if apply_changes and added:
        open(path, 'w', encoding='utf-8').write(''.join(out_lines))
    print(f"  [{os.path.basename(path)}] 补 {added} 条，跳过 {skipped} 条（变量取不到）")
    return added


# 必须整块包在 <style> 里、且只能插进 <body> 内。
# 第一版把这串裸文本 append 到文件尾（</html> 之后），浏览器当正文渲染，
# 磁力页底部因此多出一坨「/*wv83fb*/focus … outline:2px …」的文字（实机截图确认）。
_FOCUS_CSS = (
    '/*wv83fb*/focus\n'
    '/* WebView 83 没有 :focus-visible；原样式里的 outline:none !important 会把键盘焦点彻底藏掉。\n'
    '   这里用 :focus 近似，只在真正获得焦点时出现，鼠标点击后不会常驻。 */\n'
    'a:focus,button:focus,input:focus,textarea:focus,select:focus,[tabindex]:focus{\n'
    '  outline:2px solid var(--accent,#7EA6E0) !important;outline-offset:2px !important;border-radius:6px}\n'
)
FOCUS_BLOCK = '<style id="wv83fb-focus">\n' + _FOCUS_CSS + '</style>\n'


def add_focus(path, apply_changes):
    """把焦点样式作为 <style> 插进 </body> 之前；没有 </body> 就明确失败，绝不 append。"""
    if not os.path.isfile(path):
        return 0
    s = open(path, encoding='utf-8').read()
    if MARK + 'focus' in s:
        print(f"  [跳过·已补焦点] {os.path.basename(path)}")
        return 0
    if '</body>' not in s:
        print(f"  [拒绝] {os.path.basename(path)} 没有 </body>，不往文件尾追加（会变成可见文字）")
        return -1
    if apply_changes:
        open(path, 'w', encoding='utf-8').write(s.replace('</body>', FOCUS_BLOCK + '</body>', 1))
    print(f"  [焦点] {os.path.basename(path)} 已插入 <style> 到 </body> 之前")
    return 1


def verify_pages(pages):
    """验收必须查结构，不能只查字符串：
       </html> 之后不得残留 wv83fb（否则会被渲染成正文）；
       若补了焦点块，必须被 <style id="wv83fb-focus"> 包裹且位于 </body> 之前。"""
    bad = 0
    for p in pages:
        if not os.path.isfile(p):
            continue
        s = open(p, encoding='utf-8').read()
        name = os.path.dirname(p).rstrip('/').split('/')[-1]
        if '</html>' in s and 'wv83fb' in s[s.rfind('</html>'):]:
            print(f"  ✗ {name}: </html> 之后仍有 wv83fb 裸文本")
            bad += 1
            continue
        if MARK + 'focus' in s:
            if '<style id="wv83fb-focus">' not in s:
                print(f"  ✗ {name}: 焦点样式没有 <style> 包裹")
                bad += 1
                continue
            if s.find('<style id="wv83fb-focus">') > s.find('</body>'):
                print(f"  ✗ {name}: 焦点样式落在 </body> 之后")
                bad += 1
                continue
        print(f"  ✓ {name}: 焦点样式包裹与位置正确")
    return bad


def add_focus(path, apply_changes):
    if not os.path.isfile(path):
        return 0
    s = open(path, encoding='utf-8').read()
    if MARK + 'focus' in s:
        print(f"  [跳过·已补焦点] {os.path.basename(path)}")
        return 0
    if apply_changes:
        with open(path, 'a', encoding='utf-8') as f:
            f.write(FOCUS_BLOCK)
    print(f"  [焦点] {os.path.basename(path)} 追加可见轮廓")
    return 1


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--apply', action='store_true')
    ap.add_argument('--dry-run', action='store_true')
    ap.add_argument('--focus', action='store_true')
    ap.add_argument('--assets', default='android/assets')
    a = ap.parse_args()

    css = [os.path.join(a.assets, 'assets', 'dfz-2.css'),
           os.path.join(a.assets, 'assets', 'dfz-m.css')]
    html = [os.path.join(a.assets, 'home', 'index.html'),
            os.path.join(a.assets, 'music', 'index.html'),
            os.path.join(a.assets, 'magnet', 'index.html'),
            os.path.join(a.assets, 'vod', 'index.html')]

    table = load_vars(css + html)
    print(f"读到 {len(table)} 个颜色变量")
    samples = []
    total = 0
    for p in css:
        total += process(p, table, a.apply, samples)

    if samples:
        print("样例（前 6 条）:")
        for path, line in samples:
            print(f"  {os.path.basename(path)}: {line[:110]}")

    if a.focus:
        for p in html:
            total += add_focus(p, a.apply)

    bad = verify_pages(html)

    if bad:
        print(f"验收失败：{bad} 个页面样式位置不对")
        return 3
    print(f"合计 {total} 处" + ("" if a.apply else "（未写盘）"))
    return 0 if total or a.apply else 2


if __name__ == '__main__':
    sys.exit(main())
