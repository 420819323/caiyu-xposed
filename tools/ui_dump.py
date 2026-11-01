# -*- coding: utf-8 -*-
"""uiautomator dump 拿界面元素文本+坐标, 供自动点击原生入口"""
import io, os, re, subprocess, sys, time

ADBr = r'D:\AndroidEnv\sdk\platform-tools\adb.exe'
S = 'b9468f27'


def sh(c, t=120):
    return subprocess.run([ADBr, '-s', S, 'shell', c],
                          capture_output=True, text=True, errors='replace', timeout=t).stdout


KEYS = ['喂小鸟', '小鸟', '任务', '签到', '积分', '闲鱼币', '领券', '红包', '金豆', '裹酱',
        '商城', '兑换', '秒杀', '包裹', '星球', '地图', '寻宝', '我的', '首页', '活动',
        'guojiao', 'task', 'point', 'mall', 'seckill']

sh('uiautomator dump /sdcard/ui.xml')
xml = sh('cat /sdcard/ui.xml')
if not xml or 'hierarchy' not in xml:
    print('dump 失败, 长度', len(xml or ''))
    sys.exit(1)
print('dump 长度:', len(xml))

nodes = re.findall(r'<node[^>]*>', xml)
print('节点数:', len(nodes))
hits = []
for n in nodes:
    txt = ''
    m = re.search(r'text="([^"]*)"', n)
    if m:
        txt = m.group(1)
    desc = ''
    m2 = re.search(r'content-desc="([^"]*)"', n)
    if m2:
        desc = m2.group(1)
    rid = ''
    m3 = re.search(r'resource-id="([^"]*)"', n)
    if m3:
        rid = m3.group(1)
    label = (txt + '|' + desc + '|' + rid).strip('|')
    if not label:
        continue
    if any(k.lower() in label.lower() for k in KEYS):
        b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n)
        if b:
            x1, y1, x2, y2 = map(int, b.groups())
            hits.append((label, (x1 + x2) // 2, (y1 + y2) // 2, (x2 - x1), (y2 - y1)))

print('\n=== 可点击的业务入口 (%d) ===' % len(hits))
for label, cx, cy, w, h in hits[:40]:
    print('   %-52s tap(%d,%d)  %dx%d' % (label[:52], cx, cy, w, h))
