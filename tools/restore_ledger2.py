# -*- coding: utf-8 -*-
"""合并闲鱼/菜鸟两份历史账本 -> 推回设备, 并列出关键模板"""
import io, json, os, glob, subprocess

W = r'D:\Users\Administrator\Documents\deepseek-harness\default-workspace'
ADBr = r'D:\AndroidEnv\sdk\platform-tools\adb.exe'
S = 'b9468f27'
CN = '/storage/emulated/0/Android/data/com.cainiao.wireless/cache'
IDLE = '/storage/emulated/0/Android/data/com.taobao.idlefish/cache'


def sh(c, t=200):
    return subprocess.run([ADBr, '-s', S, 'shell', 'su', '-c', c],
                          capture_output=True, text=True, errors='replace', timeout=t).stdout


def load(f):
    try:
        j = json.loads(io.open(f, encoding='utf-8-sig', errors='ignore').read() or '{}')
        return j.get('apis', {}) if isinstance(j, dict) else {}
    except Exception:
        return {}


merged = {}
files = ['_learn_idle_now.json', '_learn_idle_fixed.json', '_cnhit_rh_learn.json',
         '_cn_learn4.json', '_cn_learn2.json', '_cn_learn.json', '_learn_idle.json']
for fn in files:
    p = os.path.join(W, fn)
    if not os.path.exists(p):
        continue
    a = load(p)
    for k, v in a.items():
        if k not in merged or v.get('hits', 0) > merged[k].get('hits', 0):
            merged[k] = v
print('合并后 %d 个接口' % len(merged))

print('\n=== 菜鸟相关关键模板 ===')
for k in sorted(merged):
    if any(x in k for x in ('gateway', 'stealgj', 'seckill', 'creditmarket', 'orderbundling',
                            'packageStar', 'dailyredpacket', 'mapsearch')):
        print('  %-64s h=%-3s %s' % (k[:64], merged[k].get('hits'), (merged[k].get('data') or '')[:210]))

for base, tag in ((CN, '菜鸟'), (IDLE, '闲鱼')):
    cur = load_sh = {}
    raw = sh('cat %s/rh_learn.json 2>/dev/null' % base)
    try:
        cur = json.loads(raw or '{}').get('apis', {})
    except Exception:
        cur = {}
    allm = dict(merged)
    for k, v in cur.items():
        allm.setdefault(k, v)
    p = os.path.join(W, '_learn_all_%s.json' % tag)
    io.open(p, 'w', encoding='utf-8').write(json.dumps({'apis': allm}, ensure_ascii=False))
    subprocess.run([ADBr, '-s', S, 'push', p, '/data/local/tmp/_la.json'],
                   capture_output=True, text=True, timeout=120)
    sh('cp /data/local/tmp/_la.json %s/rh_learn.json; chmod 666 %s/rh_learn.json' % (base, base))
    print('%s 账本已推: %d 接口' % (tag, len(allm)))
