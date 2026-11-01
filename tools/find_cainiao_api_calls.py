# -*- coding: utf-8 -*-
"""在菜鸟反编译 smali 里找它自己如何调用网关族/cncreditmarket 接口(照抄参数)"""
import io, os, re

SM = r'D:\Users\Administrator\Documents\deepseek-harness\default-workspace\cainiao_smali'
KEYS = ['interact.sdk.gateway', 'cncreditmarket', 'stealgj', 'mapSearch', 'packageStar']

hits = {}
for r, _, fs in os.walk(SM):
    for f in fs:
        if not f.endswith('.smali'):
            continue
        p = os.path.join(r, f)
        try:
            s = io.open(p, encoding='utf-8', errors='ignore').read()
        except Exception:
            continue
        for k in KEYS:
            if k in s:
                hits.setdefault(k, []).append(p.replace(SM + os.sep, ''))

for k, v in hits.items():
    print('=== %-22s %d 个文件 ===' % (k, len(v)))
    for x in v[:8]:
        print('    ', x)
