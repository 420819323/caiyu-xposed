# -*- coding: utf-8 -*-
"""hook 解锁后重测: 菜鸟进程内 Mtop.instance 直调(带正确 session)能否真实出货"""
import io, json, os, re, subprocess, time

ADBr = r'D:\AndroidEnv\sdk\platform-tools\adb.exe'
S = 'b9468f27'
CN = '/storage/emulated/0/Android/data/com.cainiao.wireless/cache'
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


book = dict(apis_of(CN))
TESTS = [
    ('mtop.cainiao.cncreditmarket.stealgj.finishtask.fixedtime.cn', '赚裹酱任务完成'),
    ('mtop.cncreditmarket.credits.queryusercredits.cn', '裹酱余额'),
    ('mtop.cncreditmarket.sign.signin.cn', '每日签到'),
    ('mtop.cncreditmarket.task.getaward.cn', '领奖'),
    ('mtop.cainiao.guoguo.user.todo.task.expose.cn', '找裹酱-曝光'),
    ('mtop.com.cainiao.longquan.place.getpageresourcecontent.cn', '地图寻宝资源'),
]

for api, desc in TESTS:
    tpl = (book.get(api) or {}).get('data') or '{}'
    p = os.path.join(W, '_cdB.json')
    io.open(p, 'w', encoding='utf-8').write(tpl)
    subprocess.run([ADBr, '-s', S, 'push', p, '/data/local/tmp/rh_data.json'],
                   capture_output=True, text=True, timeout=90)
    sh('cp /data/local/tmp/rh_data.json %s/rh_data.json' % CN)
    sh('rm -f %s/rh_resp_%s.json' % (CN, api))
    base = len(log_lines())
    sh("am broadcast -a caiyu.MTOP_CALL --es api '%s' --es version '1.0' -p com.cainiao.wireless" % api)
    time.sleep(14)
    body = sh('cat %s/rh_resp_%s.json' % (CN, api)) or ''
    log = log_lines()[base:]
    warn = [l for l in log if '未进入 mtop 构建层' in l]
    captured = [l for l in log if 'captured ' + api in l]
    print('%-12s %-46s 响应%5dB %s%s'
          % (desc, api.replace('mtop.cainiao.', '').replace('mtop.', '')[:46],
             len(body or ''),
             'SUCCESS' if 'SUCCESS' in (body or '') else (body or '')[:44],
             ' | 构建层未达' if warn else ' | 进构建层OK' if captured else ''))
    if body and 'SUCCESS' in body:
        io.open(os.path.join(W, '_cn_direct_%s.json' % api.replace('.', '_')), 'w',
                encoding='utf-8').write(body)
