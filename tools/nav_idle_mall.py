# -*- coding: utf-8 -*-
"""导航闲鱼 App 到积分商城/勋章页, 触发 medal.goods.list 等接口(秒杀商品在此)"""
import io, json, os, re, subprocess, time

ADBr = r'D:\AndroidEnv\sdk\platform-tools\adb.exe'
S = 'b9468f27'
IDLE = '/storage/emulated/0/Android/data/com.taobao.idlefish/cache'


def sh(c, t=180):
    return subprocess.run([ADBr, '-s', S, 'shell', 'su', '-c', c],
                          capture_output=True, text=True, errors='replace', timeout=t).stdout


def nodes():
    sh('uiautomator dump /sdcard/ui.xml')
    xml = sh('cat /sdcard/ui.xml') or ''
    out = []
    for n in re.findall(r'<node[^>]*>', xml):
        t = re.search(r'text="([^"]*)"', n)
        d = re.search(r'content-desc="([^"]*)"', n)
        b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n)
        label = (t.group(1) if t else '') or (d.group(1) if d else '')
        if label.strip() and b:
            x1, y1, x2, y2 = map(int, b.groups())
            out.append((label.strip(), (x1 + x2) // 2, (y1 + y2) // 2))
    return out


def resp_map():
    return {n[8:-5]: len(sh('cat %s/%s' % (IDLE, n)) or '')
            for n in sh('ls %s' % IDLE).split() if n.startswith('rh_resp_mtop')}


def log_lines():
    f = [x for x in sh('ls -t /data/adb/lspd/log/').split() if x.startswith('verbose_')]
    log = sh('cat /data/adb/lspd/log/' + f[0]) if f else ''
    return log.splitlines()


KEYS = ('积分', '商城', '鱼塘', '勋章', '兑换', '闲鱼币', '任务', '福利', '抽奖', '游戏',
        '签到', '福利中心', '我的')

sh('am force-stop com.taobao.idlefish')
time.sleep(3)
subprocess.run([ADBr, '-s', S, 'shell', 'monkey', '-p', 'com.taobao.idlefish',
                '-c', 'android.intent.category.LAUNCHER', '1'],
               capture_output=True, text=True, timeout=60)
time.sleep(22)

ns = nodes()
print('=== 闲鱼首页可见文本 ===')
seen = set()
for l, x, y in ns:
    if len(l) <= 12 and l not in seen:
        seen.add(l)
        print('   %-22s (%d,%d)' % (l[:22], x, y))

before = resp_map()
base = len(log_lines())

# 依次点带关键词的入口
cands = [(l, x, y) for l, x, y in ns if any(k in l for k in KEYS)]
print('\n候选入口 %d 个' % len(cands))
for l, x, y in cands[:10]:
    print('   tap %-18s (%d,%d)' % (l[:18], x, y))
    sh('input tap %d %d' % (x, y))
    time.sleep(10)
    new = resp_map()
    added = [k for k in new if k not in before]
    if added:
        print('      新增响应: %s' % added[:6])
        for a in added[:4]:
            b = sh('cat %s/rh_resp_%s.json' % (IDLE, a)) or ''
            cnt = len(re.findall(r'"benefitId"|"showName"|"rewardCode"|"goodsName"', b))
            print('         %-52s %7dB 商品字段=%d' % (a[:52], len(b), cnt))
    before = new

log = log_lines()[base:]
hits = [l for l in log if '[mtop-req] api' in l]
print('\n=== 期间闲鱼发出的 mtop 请求(去重) ===')
seen = set()
for l in hits:
    t = l.split('api = ', 1)[-1].strip()
    if t in seen:
        continue
    seen.add(t)
    print('   ', t[:80])
