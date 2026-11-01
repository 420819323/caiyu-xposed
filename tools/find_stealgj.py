# -*- coding: utf-8 -*-
"""在菜鸟反编译 smali 里找 stealgj / finishtask 的请求类与参数"""
import io, os, re

SM = r'D:\Users\Administrator\Documents\deepseek-harness\default-workspace\cainiao_smali'
KEYS = ('stealgj', 'finishtask', 'guojiang', 'task.getaward', 'creditmarket.task')


def scan(keys):
    out = []
    for r, _, fs in os.walk(SM):
        for f in fs:
            if not f.endswith('.smali'):
                continue
            p = os.path.join(r, f)
            try:
                s = io.open(p, encoding='utf-8', errors='ignore').read()
            except Exception:
                continue
            hit = [k for k in keys if k.lower() in s.lower()]
            if hit:
                out.append((p.replace(SM + os.sep, ''), hit, s))
    return out


res = scan(KEYS)
print('命中文件 %d 个' % len(res))
for p, hit, s in res[:14]:
    print('  %-78s %s' % (p[:78], hit))

# 对最像"请求类"的(类名含 Request)读参数
print('\n=== 请求类参数 ===')
for p, hit, s in res:
    if 'Request' not in p:
        continue
    print('\n--- %s' % p)
    lines = s.splitlines()
    for i, l in enumerate(lines):
        if re.search(r'const-string.*(mtop\.|bizCode|asac|domain|models|abilityCode|subType)', l):
            print('   ', l.strip()[:150])
        elif 'iput-object' in l and ('API_NAME' in l or 'bizCode' in l or 'asac' in l or 'models' in l or 'VERSION' in l):
            print('   ', l.strip()[:150])
