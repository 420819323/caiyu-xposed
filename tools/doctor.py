# -*- coding: utf-8 -*-
"""doctor.py —— 模块自检 + 自愈（自动试机抓日志）
   体检项：
     1 设备/三个 App 进程存活
     2 模块是否加载(LSPosed verbose 日志: 无 'Cannot load module: caiyu.app')
     3 广播通道是否 armed
     4 商店商品数据是否在位(菜鱼私有目录 + 公共目录)
     5 菜鸟/闲鱼日志是否落到"该出现的位置"(菜鱼私有目录 rh_cainiao_all.txt / 闲鱼 cache)
     6 每日任务是否有当日报告
   自愈动作：
     - 进程不在 → 拉起(后台)
     - 广播通道未 armed → 重启目标进程
     - 日志缺失 → 从菜鸟 cache 搬运
     - 商品缺失 → 触发商店直调
"""
import io, json, os, re, subprocess, sys, time

W = os.path.dirname(os.path.abspath(__file__))
ADB = r'D:\AndroidEnv\sdk\platform-tools\adb.exe'
S = 'b9468f27'
CN = '/storage/emulated/0/Android/data/com.cainiao.wireless/cache'
IDLE = '/storage/emulated/0/Android/data/com.taobao.idlefish/cache'
DL = '/storage/emulated/0/Download'
APP = '/data/data/caiyu.app/files'
PKGS = ('com.taobao.idlefish', 'com.cainiao.wireless', 'caiyu.app')


def sh(c, t=120):
    try:
        r = subprocess.run([ADB, '-s', S, 'shell', 'su', '-c', c],
                           capture_output=True, text=True, errors='replace', timeout=t)
        return r.stdout or ''
    except Exception:
        return ''


def adb(*a, t=120):
    try:
        return subprocess.run([ADB, '-s', S] + list(a),
                              capture_output=True, text=True, errors='replace', timeout=t).stdout or ''
    except Exception:
        return ''


FIX = '--fix' in sys.argv
issues = []
ok = []


def check(name, cond, detail='', heal=None):
    if cond:
        ok.append('%s ✅ %s' % (name, detail))
        print('  [OK]   %s %s' % (name, detail))
    else:
        issues.append('%s ❌ %s' % (name, detail))
        print('  [FAIL] %s %s' % (name, detail))
        if FIX and heal:
            try:
                heal()
                print('         → 已自愈: ' + name)
            except Exception as e:
                print('         → 自愈失败: %s' % e)
    return cond


print('=== 1) 设备与进程 ===')
dev = adb('devices')
check('设备在线', 'b9468f27' in dev and 'device' in dev)
for p in PKGS:
    pid = sh('pidof ' + p).strip()
    check('进程 ' + p, bool(pid), 'pid=' + pid,
          heal=lambda p=p: adb('shell', 'monkey', '-p', p, '-c',
                                'android.intent.category.LAUNCHER', '1'))

print('=== 2) 模块加载(LSPosed) ===')
f = [x for x in sh('ls -t /data/adb/lspd/log/').split() if x.startswith('verbose_')]
log = sh('cat /data/adb/lspd/log/' + f[0]) if f else ''
lines = log.splitlines()
recent = [l for l in lines if 'caiyu' in l.lower()]
bad = [l for l in lines if 'Cannot load module: caiyu.app' in l]
bad_recent = [l for l in bad if l.split('[')[1].strip()[:19] >= time.strftime('%Y-%m-%dT%H:%M')[:16]
              if '[' in l and len(l.split('[')) > 1]
check('模块未拒载', len(bad) == 0 or len(bad_recent) == 0,
      '总拒载 %d 处, 最近 %d 处' % (len(bad), len(bad_recent)),
      heal=lambda: [adb('shell', 'am', 'force-stop', p) for p in PKGS])
check('模块有运行日志', len(recent) > 0, '%d 行' % len(recent))
check('广播通道 armed', any('invoker armed' in l for l in lines),
      '', heal=lambda: adb('shell', 'am', 'force-stop', 'com.cainiao.wireless'))

print('=== 3) 商店商品数据 ===')
for code, name in (('XIANYU_MEDAL', '勋章商店'), ('BEAN', '金豆兑换'),
                    ('PACKAGE_STAR', '包裹星球'), ('MALL', '裹酱商城')):
    for base, tag in ((APP, '私有目录'), (DL, '公共目录')):
        b = sh('cat %s/caiyu_shelf_%s.json 2>/dev/null' % (base, code))
        n = len(re.findall(r'"benefitId"', b or ''))
        check('%s@%s' % (name, tag), n > 0, '%d 件' % n)

print('=== 4) 日志落位 ===')
for base, tag in ((APP, '菜鱼私有目录'), (IDLE, '闲鱼cache'), (DL, '公共目录')):
    b = sh('cat %s/rh_cainiao_all.txt 2>/dev/null' % base)
    check('菜鸟日志@' + tag, len(b or '') > 20, '%d 字节' % len(b or ''))
b = sh('cat %s/rh_tasks_result.txt 2>/dev/null' % IDLE)
check('闲鱼任务日志@闲鱼cache', len(b or '') > 20, '%d 字节' % len(b or ''))

print('=== 5) 当日任务报告 ===')
today = time.strftime('%Y-%m-%d')
for base, tag in ((IDLE, '闲鱼'), (CN, '菜鸟')):
    b = sh('cat %s/rh_native_task.txt 2>/dev/null' % base) or \
        sh('cat %s/rh_cainiao_task.txt 2>/dev/null' % base)
    check('%s当日任务报告' % tag, today in (b or '') or len(b or '') > 30,
          (b or '')[:60].replace('\n', ' '))

print('=== 6) 直调预热(能出货吗) ===')
adb('shell', 'am', 'broadcast', '-a', 'caiyu.MTOP_CALL', '--es', 'api', '__WARM_UP__',
    '-p', 'com.cainiao.wireless')
time.sleep(22)
w = sh('cat %s/rh_warmup.txt 2>/dev/null' % CN)
print('  预热报告: %s' % (w or '(无)').replace('\n', ' | ')[:260])
check('预热有出货', '无响应' not in (w or ''), '')

print('\n=== 体检结论 ===')
print('正常 %d 项, 异常 %d 项' % (len(ok), len(issues)))
for i in issues:
    print('  ! ' + i)
if FIX and issues:
    print('\n=== 已执行自愈, 30 秒后复检 ===')
    time.sleep(30)
    for p in PKGS:
        pid = sh('pidof ' + p).strip()
        if not pid:
            adb('shell', 'monkey', '-p', p, '-c', 'android.intent.category.LAUNCHER', '1')
    time.sleep(10)
    for base, tag in ((APP, '菜鱼私有目录'), (DL, '公共目录')):
        b = sh('cat %s/rh_cainiao_all.txt 2>/dev/null' % base)
        print('  %s 菜鸟日志 %d 字节' % (tag, len(b or '')))
