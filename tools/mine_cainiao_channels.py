# -*- coding: utf-8 -*-
"""从菜鸟 APK 的 dex 里挖出它的请求通道类名(mtop/anet/guoGuo 相关封装)"""
import io, os, re, zipfile, collections

W = r'D:\Users\Administrator\Documents\deepseek-harness\default-workspace'
apk = os.path.join(W, 'caiyu_apk', 'base.apk')
z = zipfile.ZipFile(apk)
dexs = [n for n in z.namelist() if n.endswith('.dex')]
print('dex 文件 %d 个' % len(dexs))

pat = re.compile(rb'L(com/cainiao/[\w/]*?(?:network|http|mtop|api|request|gateway|net)[\w/]*);')
cand = collections.Counter()
namepat = re.compile(rb'L(com/cainiao/[\w/$]{4,90});')
for d in dexs:
    data = z.read(d)
    for m in namepat.finditer(data):
        s = m.group(1).decode('utf-8', 'ignore')
        if s.count('/') <= 9 and any(k in s.lower() for k in
                                     ('network', 'http', 'mtop', 'gateway', 'request', 'api')):
            cand[s] += 1
print('\n=== 菜鸟请求相关类(候选 40) ===')
for s, n in cand.most_common(40):
    print('   %-72s %d' % (s, n))

print('\n=== 关键接口字符串所在类线索 ===')
for key in (b'cncreditmarket', b'interact.sdk.gateway', b'stealgj', b'breed.'):
    hits = []
    for d in dexs:
        data = z.read(d)
        if key in data:
            hits.append(d)
    print('  %-24s 出现在 dex: %s' % (key.decode(), hits[:4]))
