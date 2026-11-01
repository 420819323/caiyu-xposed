# -*- coding: utf-8 -*-
"""解析包裹动态列表 -> 找 taskKey / 气泡字段 -> 构造一次"找裹酱"点击"""
import io, json, os, re, subprocess, time

ADBr = r'D:\AndroidEnv\sdk\platform-tools\adb.exe'
S = 'b9468f27'
CN = '/storage/emulated/0/Android/data/com.cainiao.wireless/cache'
W = r'D:\Users\Administrator\Documents\deepseek-harness\default-workspace'


def sh(c, t=200):
    return subprocess.run([ADBr, '-s', S, 'shell', 'su', '-c', c],
                          capture_output=True, text=True, errors='replace', timeout=t).stdout


body = sh('cat %s/rh_resp_mtop.cainiao.pcs.packageservice.querypackagedynlist.cn.json' % CN) or ''
print('包裹动态列表 %d 字节' % len(body))
try:
    j = json.loads(body)
    result = (j.get('data') or {}).get('result') or []
    print('条目数:', len(result))
    for it in result[:3]:
        print('\n--- 条目:')
        print(json.dumps(it, ensure_ascii=False)[:900])
    # 收集所有 key
    keys = set()
    for it in result:
        keys.update(it.keys())
        pdi = it.get('packageDynInfo') or {}
        if isinstance(pdi, dict):
            keys.update('pdi.' + k for k in pdi.keys())
    print('\n=== 所有字段 ===')
    print('  ', sorted(keys))
    # 找 taskKey / bubble 相关
    txt = body
    for kw in ('taskKey', 'bubble', 'Bubble', 'income', 'award', 'taskId', 'taskCode'):
        hits = re.findall(r'"[^"]*%s[^"]*"\s*:\s*("[^"]*"|\d+|\{)' % kw, txt)
        print('  %-10s -> %s' % (kw, hits[:6]))
except Exception as e:
    print('解析失败:', e)
    print(body[:600])
