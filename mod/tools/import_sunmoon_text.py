#!/usr/bin/env python3
"""
把《日月前事》的原文（你自己从网页复制的）整理好放进模组，替换石板上自带的转述。

  1. 打开网页，选中卷二《日月前事》的正文，Cmd+C：
       中文：https://wiki.biligame.com/ys/白夜国馆藏 （卷二）
       英文：https://genshin-impact.fandom.com/wiki/The_Byakuyakoku_Collection （Vol. 2）
  2. 在 mod 目录执行：
       pbpaste | python3 tools/import_sunmoon_text.py zh_cn      # 中文，写进模组资源（替换转述）
       pbpaste | python3 tools/import_sunmoon_text.py en_us      # 英文
       pbpaste | python3 tools/import_sunmoon_text.py zh_tw      # 其他版本（繁体等）：只当聊天比对的变体，写进 run/config/celestianail/sun_moon/
     也可以 --file 原文.txt 代替 pbpaste；--config <游戏目录> 写进那个游戏目录的 config（不用重新编译）。
  3. 写进模组资源的：重新编译（./gradlew build，或者直接 ./dev.sh 启动开发客户端）后生效。
  恢复成自带的转述：python3 tools/import_sunmoon_text.py zh_cn --restore

整理：网页复制的纯文本、维基源码（<br>、[[链接|文字]]、{{模板}}、|卷2内容= 这种）都认；英文里单独一行加引号的小标题、
"—Before Sun and Moon—" 变成标题（"## "）；【……】这种中文小标题石板界面本来就当标题显示，不动；多余的空行合并；开头没有书名就补一行。
"""
import argparse
import html
import os
import re
import shutil
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
MOD = os.path.dirname(HERE)
RES = os.path.join(MOD, 'src', 'main', 'resources', 'assets', 'celestianail', 'sun_moon')
BACKUP = os.path.join(HERE, 'sunmoon_retelling')          # 自带转述的备份（不进 jar）
BUILTIN = ('zh_cn', 'en_us')                               # 模组资源里只读这两个；其余放 config


def clean(text, lang):
    text = text.replace('\r\n', '\n').replace('\r', '\n').replace('﻿', '')
    # BWIKI 源码：取 "卷N内容=" 后面那一段（到下一个 "|字段=" 为止）
    m = re.search(r'卷\s*2\s*内容\s*=\s*', text) or re.search(r'内容\s*=\s*', text)
    if m:
        rest = text[m.end():]
        end = re.search(r'\n\s*\|[^\n=]{1,20}=', rest)
        text = rest[:end.start()] if end else rest
    # Fandom 源码：取 "Vol. 2" 那一节
    m = re.search(r'==\s*Vol\.\s*2\s*==', text)
    if m:
        rest = text[m.end():]
        end = re.search(r'\n==[^=]', rest)
        text = rest[:end.start()] if end else rest
    text = re.sub(r'<br\s*/?>[ \t]*\n', '\n', text, flags=re.I)        # 源码里 <br> 后面本来就换行
    text = re.sub(r'<br\s*/?>', '\n', text, flags=re.I)
    text = re.sub(r'<[^>]+>', '', text)
    for _ in range(4):                                     # 嵌套的模板
        text = re.sub(r'\{\{[^{}]*\}\}', '', text)
    text = re.sub(r'\[\[([^\]|]+)\|([^\]]+)\]\]', r'\2', text)
    text = re.sub(r'\[\[([^\]]+)\]\]', r'\1', text)
    text = text.replace("'''", '').replace("''", '')
    text = html.unescape(text)
    out = []
    for raw in text.split('\n'):
        line = raw.strip()
        if re.fullmatch(r'=+[^=]+=+', line):                # 残留的维基小节标题
            continue
        m = re.fullmatch(r'["“](.{1,70})["”]', line)        # "When the Doves Held Branches"
        if m and not line.startswith('## '):
            line = '## ' + m.group(1).strip()
        m = re.fullmatch(r'[—–-]{1,3}\s*(.{1,40}?)\s*[—–-]{1,3}', line)   # —Before Sun and Moon—
        if m:
            line = '## ' + m.group(1).strip()
        if not line and (not out or not out[-1] or out[-1].startswith('## ') or re.fullmatch(r'【.{1,30}】', out[-1])):   # 连续空行合并；开头、标题后面不留空行
            continue
        out.append(line)
    while out and not out[-1]:
        out.pop()
    # 英文里漏了引号的小标题（Fandom 上最后一节 The Tenth Year of Sun and Moon 就没加）：前面是空行、后面紧跟正文、
    # 每个实词首字母大写、末尾没有标点的短行
    small = {'a', 'an', 'the', 'of', 'or', 'and', 'after', 'before', 'in', 'on', 'to', 'for', 'by', 'at'}
    for i, line in enumerate(out):
        words = line.split()
        if (not lang.startswith('zh') and not line.startswith('## ') and 2 <= len(words) <= 10 and len(line) <= 60
                and (i == 0 or not out[i - 1]) and i + 1 < len(out) and out[i + 1]
                and not re.search(r'[.!?:;,"”’\')]$', line)
                and all(w[0].isupper() or w.lower() in small for w in words if w[0].isalpha())):
            out[i] = '## ' + line
    title = '日月前事' if lang.startswith('zh') else 'Before Sun and Moon'
    first = out[0] if out else ''
    if title.lower() not in first.lower():
        out = ['## ' + title, ''] + out
    elif not first.startswith('## '):
        out[0] = '## ' + first.strip('—–- ')
    if len(out) > 1 and out[1]:                            # 书名和开篇那段之间空一行（中英文一样）
        out.insert(1, '')
    return '\n'.join(out) + '\n'


def main():
    ap = argparse.ArgumentParser(description='把复制来的《日月前事》原文整理好放进模组')
    ap.add_argument('lang', help='zh_cn / en_us（替换石板显示的内容），或别的名字（只当比对用的变体）')
    ap.add_argument('--file', help='从文件读（默认从标准输入读，配合 pbpaste）')
    ap.add_argument('--config', metavar='GAME_DIR', help='写进 <游戏目录>/config/celestianail/sun_moon/，不改模组')
    ap.add_argument('--restore', action='store_true', help='把模组资源恢复成自带的转述')
    a = ap.parse_args()
    lang = a.lang.lower().removesuffix('.txt')
    if not re.fullmatch(r'[a-z0-9_\-]{1,32}', lang):
        sys.exit('语言名只能用字母、数字、下划线，例如 zh_cn')

    if a.restore:
        src = os.path.join(BACKUP, lang + '.txt')
        if not os.path.exists(src):
            sys.exit(f'没有 {lang} 的转述备份（{src}）')
        shutil.copyfile(src, os.path.join(RES, lang + '.txt'))
        print(f'已恢复自带的转述：{os.path.join(RES, lang + ".txt")}，重新编译后生效')
        return

    raw = open(a.file, encoding='utf-8').read() if a.file else sys.stdin.read()
    text = clean(raw, lang)
    body = len(re.sub(r'\s', '', text))
    if body < 200:
        sys.exit(f'整理后只有 {body} 个字，不像是整篇《日月前事》（剪贴板里是不是别的东西？）。没有写入。')

    if a.config:
        dst_dir = os.path.join(os.path.expanduser(a.config), 'config', 'celestianail', 'sun_moon')
    elif lang in BUILTIN:
        dst_dir = RES
    else:
        dst_dir = os.path.join(MOD, 'run', 'config', 'celestianail', 'sun_moon')
    os.makedirs(dst_dir, exist_ok=True)
    dst = os.path.join(dst_dir, lang + '.txt')

    # 第一次覆盖模组资源里的转述之前，先备份一份（--restore 用）
    if dst_dir == RES and os.path.exists(dst):
        os.makedirs(BACKUP, exist_ok=True)
        bak = os.path.join(BACKUP, lang + '.txt')
        cur = open(dst, encoding='utf-8').read()
        if not os.path.exists(bak) and ('转述' in cur[:200] or 'retold' in cur[:200]):
            shutil.copyfile(dst, bak)
            print(f'自带的转述备份到 {bak}')

    with open(dst, 'w', encoding='utf-8') as f:
        f.write(text)
    heads = sum(1 for l in text.split('\n') if l.startswith('## ') or (l.startswith('【') and l.endswith('】')))
    print(f'写入 {dst}：{body} 个字，{heads} 个小标题')
    if dst_dir == RES:
        print('重新编译（./gradlew build，或者 ./dev.sh 启动开发客户端）后石板上就是原文，聊天里念原文也会逐字比对。')
    else:
        print('重进世界或执行 /celestianail sunmoon reload 后生效（这个目录里的文件优先于模组自带的）。')


if __name__ == '__main__':
    main()
