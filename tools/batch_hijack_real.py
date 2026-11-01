# -*- coding: utf-8 -*-
"""批量借壳实测: 用【真实接口名 + 账本模板】逐个试, 找出能出货的接口(含秒杀/找裹酱/红包/地图)"""
import io, json, os, re, subprocess, time

ADBr = r'D:\AndroidEnv\sdk\platform-tools\adb.exe'
S = 'b9468f27'
CN = '/storage/emulated/0/Android/data/com.cainiao.wireless/cache'
IDLE = '/storage/emulated/0/Android/data/com.taobao.idlefish/cache'
W = r'D:\Users\Administrator\Documents\deepseek-harness\default-workspace'


def sh(c, t=200):
    return subprocess.run([ADBr, '-s', S, 'shell', 'su', '-c', c],
                          capture_output=True, text=True, errors='replace', timeout=t).stdout


def log_lines():
    f = [x for x in sh('ls -t /data/adb/lspd/log/').split() if x.startswith('verbose_')]
    log = sh('cat /data/adb/lspd/log/' + f[0]) if f else ''
    return log.splitlines()


def apis_of(base):
    try:
        return json.loads(sh('cat %s/rh_learn.json' % base) or '{}').get('apis', {})
    except Exception:
        return {}


book = dict(apis_of(IDLE))
book.update(apis_of(CN))

# 候选: (接口名, 说明)
CAND = [
    ('mtop.cainiao.guoguo.user.todo.task.expose.cn', '找裹酱-曝光'),
    ('mtop.cainiao.guoguo.user.todo.task.click.cn', '找裹酱-点击领取'),
    ('mtop.cainiao.redpacket.goods.list.cn', '金豆商品列表'),
    ('mtop.cainiao.bean.exchange.list.cn', '金豆兑换列表'),
    ('mtop.cainiao.hongbao.exchange.list.cn', '红包兑换列表'),
    ('mtop.com.cainiao.longquan.place.getpageresourcecontent.cn', '地图寻宝资源'),
    ('mtop.cainiao.guajiang.shop.goods.list', '裹酱商城/秒杀商品'),
    ('mtop.cainiao.guajiang.redpacket.list.cn', '裹酱红包列表'),
]

results = []
for api, desc in CAND:
    tpl = (book.get(api) or {}).get('data') or '{}'
    payload = json.dumps({'api': api, 'version': '1.0', 'data': tpl,
                          'ts': int(time.time() * 1000)}, ensure_ascii=False)
    p = os.path.join(W, '_pb.json')
    io.open(p, 'w', encoding='utf-8').write(payload)
    subprocess.run([ADBr, '-s', S, 'push', p, '/data/local/tmp/rh_pending.json'],
                   capture_output=True, text=True, timeout=90)
    sh('cp /data/local/tmp/rh_pending.json %s/rh_pending.json; chmod 666 %s/rh_pending.json' % (CN, CN))
    for d in (CN, IDLE):
        sh('rm -f %s/rh_resp_%s.json' % (d, api))
    base = len(log_lines())
    sh('am force-stop com.cainiao.wireless')
    time.sleep(3)
    subprocess.run([ADBr, '-s', S, 'shell', 'monkey', '-p', 'com.cainiao.wireless',
                    '-c', 'android.intent.category.LAUNCHER', '1'],
                   capture_output=True, text=True, timeout=60)
    time.sleep(26)
    body = ''
    for d in (CN, IDLE):
        body = body or (sh('cat %s/rh_resp_%s.json' % (d, api)) or '')
    cnt = len(re.findall(r'"benefitId"|"showName"|"rewardCode"|"goodsName"|"price"|"title"', body or ''))
    ok = 'SUCCESS' in (body or '')
    rep = len([l for l in log_lines()[base:] if 'request replaced' in l.lower()])
    print('%-13s %-46s 借壳%-3d %6dB 商品字段=%-4d %s'
          % (desc, api.replace('mtop.cainiao.', '').replace('mtop.', '')[:46],
             rep, len(body or ''), cnt, 'SUCCESS' if ok else (body or '')[:40]))
    if ok and cnt > 0:
        io.open(os.path.join(W, '_hijack_%s.json' % api.replace('.', '_')), 'w',
                encoding='utf-8').write(body)
        results.append((desc, api, len(body), cnt))

print('\n=== 出货且有商品字段 ===')
for d, a, sz, c in results:
    print('  ✅ %-14s %-50s %dB %d字段' % (d, a, sz, c))
