# -*- coding: utf-8 -*-
"""1) 看找裹酱/地图寻宝响应内容  2) 在闲鱼进程直调淘系商品/兑换接口(秒杀商品在此)"""
import io, json, os, re, subprocess, time

ADBr = r'D:\AndroidEnv\sdk\platform-tools\adb.exe'
S = 'b9468f27'
CN = '/storage/emulated/0/Android/data/com.cainiao.wireless/cache'
IDLE = '/storage/emulated/0/Android/data/com.taobao.idlefish/cache'
W = r'D:\Users\Administrator\Documents\deepseek-harness\default-workspace'


def sh(c, t=200):
    return subprocess.run([ADBr, '-s', S, 'shell', 'su', '-c', c],
                          capture_output=True, text=True, errors='replace', timeout=t).stdout


def apis_of(base):
    try:
        return json.loads(sh('cat %s/rh_learn.json' % base) or '{}').get('apis', {})
    except Exception:
        return {}


book = dict(apis_of(IDLE))
book.update(apis_of(CN))

print('=== 1) 已借壳成功的三个响应内容 ===')
for api in ('mtop.cainiao.guoguo.user.todo.task.expose.cn',
            'mtop.cainiao.guoguo.user.todo.task.click.cn',
            'mtop.com.cainiao.longquan.place.getpageresourcecontent.cn'):
    b = sh('cat %s/rh_resp_%s.json' % (CN, api)) or sh('cat %s/rh_resp_%s.json' % (IDLE, api)) or ''
    print('\n--- %s (%d B)' % (api, len(b)))
    print('   ', (b or '(空)')[:420])

print('\n=== 2) 闲鱼进程直调淘系商品/兑换接口 ===')
IDLE_APIS = [
    'mtop.taobao.idle.medal.goods.list',
    'mtop.taobao.idle.medal.exchange.list',
    'mtop.taobao.idle.bean.exchange.list',
    'mtop.taobao.idle.coin.exchange.list',
    'mtop.taobao.idle.redpacket.exchange.list',
    'mtop.taobao.idle.planet.parcel.exchange.list',
    'mtop.taobao.idle.medal.shop.goods.list',
    'mtop.taobao.idle.planet.parcel.goods.list',
]
for api in IDLE_APIS:
    tpl = (book.get(api) or {}).get('data') or '{}'
    p = os.path.join(W, '_cdA.json')
    io.open(p, 'w', encoding='utf-8').write(tpl)
    subprocess.run([ADBr, '-s', S, 'push', p, '/data/local/tmp/rh_data.json'],
                   capture_output=True, text=True, timeout=90)
    sh('cp /data/local/tmp/rh_data.json %s/rh_data.json' % IDLE)
    sh('rm -f %s/rh_resp_%s.json' % (IDLE, api))
    sh("am broadcast -a caiyu.MTOP_CALL --es api '%s' --es version '1.0' -p com.taobao.idlefish" % api)
    time.sleep(13)
    b = sh('cat %s/rh_resp_%s.json' % (IDLE, api)) or ''
    cnt = len(re.findall(r'"benefitId"|"showName"|"rewardCode"|"goodsName"|"title"', b or ''))
    ok = 'SUCCESS' in (b or '')
    print('  %-46s %7dB 商品字段=%-4d %s' % (api.replace('mtop.taobao.idle.', '')[:46],
                                            len(b or ''), cnt, 'SUCCESS' if ok else (b or '')[:44]))
    if ok and cnt > 0:
        io.open(os.path.join(W, '_idle_%s.json' % api.replace('.', '_')), 'w',
                encoding='utf-8').write(b)
        print('     -> 已保存; 前 200:', b[:200].replace('\n', ' '))
