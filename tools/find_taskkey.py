# -*- coding: utf-8 -*-
"""直调候选接口, 找能返回 taskKey / 待办列表的接口"""
import io, json, os, re, subprocess, time

ADBr = r'D:\AndroidEnv\sdk\platform-tools\adb.exe'
S = 'b9468f27'
CN = '/storage/emulated/0/Android/data/com.cainiao.wireless/cache'
W = r'D:\Users\Administrator\Documents\deepseek-harness\default-workspace'


def sh(c, t=200):
    return subprocess.run([ADBr, '-s', S, 'shell', 'su', '-c', c],
                          capture_output=True, text=True, errors='replace', timeout=t).stdout


def apis_of(base):
    try:
        return json.loads(sh('cat %s/rh_learn.json' % base) or '{}').get('apis', {})
    except Exception:
        return {}


book = dict(apis_of(CN))
book.update(apis_of('/storage/emulated/0/Android/data/com.taobao.idlefish/cache'))

CAND = ['mtop.cnactivitycenter.common.task.get',
        'mtop.cainiao.appmember.querypkgtask.getaward.cn',
        'mtop.cainiao.appmember.v3.auto.receive.award.cn',
        'mtop.cainiao.guoguouser.br.send.task.cn',
        'mtop.cainiao.bundle.user.task.report.cn',
        'mtop.cncreditmarket.userbehavior.query',
        'mtop.cainiao.guoguo.user.todo.task.expose.cn',
        'mtop.cainiao.guoguo.user.todo.task.click.cn']
for api in CAND:
    tpl = (book.get(api) or {}).get('data') or '{}'
    p = os.path.join(W, '_cdC.json')
    io.open(p, 'w', encoding='utf-8').write(tpl)
    subprocess.run([ADBr, '-s', S, 'push', p, '/data/local/tmp/rh_data.json'],
                   capture_output=True, text=True, timeout=90)
    sh('cp /data/local/tmp/rh_data.json %s/rh_data.json' % CN)
    sh('rm -f %s/rh_resp_%s.json' % (CN, api))
    sh("am broadcast -a caiyu.MTOP_CALL --es api '%s' --es version '1.0' -p com.cainiao.wireless" % api)
    time.sleep(13)
    b = sh('cat %s/rh_resp_%s.json' % (CN, api)) or ''
    tk = len(re.findall(r'taskKey|"taskId"|"taskCode"', b or ''))
    print('%-48s %6dB taskKey域=%-3d %s' % (api.replace('mtop.cainiao.', '').replace('mtop.', '')[:48],
                                           len(b or ''), tk, (b or '')[:110]))
    if tk:
        m = re.findall(r'"(?:taskKey|taskId|taskCode)"\s*:\s*"([^"]+)"', b)
        print('     提取:', m[:8])
        io.open(os.path.join(W, '_taskkeys_%s.json' % api.replace('.', '_')), 'w',
                encoding='utf-8').write(b)
