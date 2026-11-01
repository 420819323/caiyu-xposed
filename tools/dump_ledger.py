# -*- coding: utf-8 -*-
"""打印菜鸟账本里的所有接口模板(api + data), 用于对照修正 406"""
import json, re, subprocess

ADBr = r'D:\AndroidEnv\sdk\platform-tools\adb.exe'
CN = '/storage/emulated/0/Android/data/com.cainiao.wireless/cache'
IDLE = '/storage/emulated/0/Android/data/com.taobao.idlefish/cache'


def sh(c, t=200):
    return subprocess.run([ADBr, '-s', 'b9468f27', 'shell', 'su', '-c', c],
                          capture_output=True, text=True, errors='replace', timeout=t).stdout


for base, tag in ((CN, '菜鸟'), (IDLE, '闲鱼')):
    raw = sh('cat %s/rh_learn.json 2>/dev/null' % base)
    try:
        apis = json.loads(raw or '{}').get('apis', {})
    except Exception:
        apis = {}
    print('\n===== %s账本 %d 个接口 =====' % (tag, len(apis)))
    for k, v in sorted(apis.items(), key=lambda kv: -kv[1].get('hits', 0)):
        d = (v.get('data') or '')[:260]
        print('  %-62s h=%-3s %s' % (k[:62], v.get('hits'), d))
