# -*- coding: utf-8 -*-
"""手写 KernelSU 模块目录(开机注入 mitm CA 到系统证书库) + 重启验证"""
import io, os, subprocess, time

W = r'D:\Users\Administrator\Documents\deepseek-harness\default-workspace'
ADBr = r'D:\AndroidEnv\sdk\platform-tools\adb.exe'
S = 'b9468f27'
MOD = '/data/adb/modules/mitmca'


def sh(c, t=200):
    return subprocess.run([ADBr, '-s', S, 'shell', 'su', '-c', c],
                          capture_output=True, text=True, errors='replace', timeout=t).stdout


def push(local, remote):
    subprocess.run([ADBr, '-s', S, 'push', local, remote],
                   capture_output=True, text=True, timeout=120)


# 1) 本地准备文件
os.makedirs(os.path.join(W, '_ksu'), exist_ok=True)
io.open(os.path.join(W, '_ksu', 'module.prop'), 'w', encoding='utf-8', newline='\n').write(
    "id=mitmca\nname=mitmproxy CA Injector\nversion=v1.1\nversionCode=2\nauthor=local\n"
    "description=boot-time inject mitmproxy CA into system cert store\n")
io.open(os.path.join(W, '_ksu', 'post-fs-data.sh'), 'w', encoding='utf-8', newline='\n').write(
    "#!/system/bin/sh\n"
    "D=/system/etc/security/cacerts/8bbe0e8d.0\n"
    "CERT=/data/adb/modules/mitmca/8bbe0e8d.0\n"
    "[ -f \"$CERT\" ] || exit 0\n"
    "[ -f \"$D\" ] && exit 0\n"
    "cp \"$CERT\" \"$D\" 2>/dev/null\n"
    "chmod 644 \"$D\" 2>/dev/null\n"
    "chown root:root \"$D\" 2>/dev/null\n"
)
io.open(os.path.join(W, '_ksu', 'service.sh'), 'w', encoding='utf-8', newline='\n').write(
    "#!/system/bin/sh\nsleep 60\nD=/system/etc/security/cacerts/8bbe0e8d.0\n"
    "CERT=/data/adb/modules/mitmca/8bbe0e8d.0\n"
    "[ -f \"$D\" ] || { cp \"$CERT\" \"$D\" 2>/dev/null; chmod 644 \"$D\" 2>/dev/null; }\n"
)
ca = os.path.expanduser(r'~\.mitmproxy\mitmproxy-ca-cert.pem')
shutil_src = open(ca, 'rb').read()
io.open(os.path.join(W, '_ksu', '8bbe0e8d.0'), 'wb').write(shutil_src)

# 2) 推上去并建目录
for f in ('module.prop', 'post-fs-data.sh', 'service.sh', '8bbe0e8d.0'):
    push(os.path.join(W, '_ksu', f), '/data/local/tmp/mitm_' + f)
sh('mkdir -p ' + MOD)
for f in ('module.prop', 'post-fs-data.sh', 'service.sh', '8bbe0e8d.0'):
    sh('cp /data/local/tmp/mitm_%s %s/%s; chmod %s %s/%s'
       % (f, MOD, f, '755' if f.endswith('.sh') else '644', MOD, f))
print('=== 模块目录 ===')
print(sh('ls -la ' + MOD))
print(sh('cat %s/post-fs-data.sh' % MOD))

# 3) 立即手动执行一次(验证脚本可用)
print('=== 手动执行一次(不等重启) ===')
sh('sh %s/post-fs-data.sh' % MOD)
print('  证书:', sh('ls -l /system/etc/security/cacerts/8bbe0e8d.0').strip() or '未写入')

# 4) 重启
print('=== 重启手机(让 zygote 重新加载证书库) ===')
subprocess.run([ADBr, '-s', S, 'reboot'], capture_output=True, timeout=60)
time.sleep(30)
for i in range(40):
    d = subprocess.run([ADBr, 'devices'], capture_output=True, text=True, timeout=60).stdout
    if 'b9468f27' in d and 'device' in d:
        print('  设备上线')
        break
    time.sleep(6)
subprocess.run([ADBr, 'kill-server'], capture_output=True, timeout=60)
time.sleep(3)
subprocess.run([ADBr, 'start-server'], capture_output=True, timeout=60)
time.sleep(4)
for i in range(20):
    d = subprocess.run([ADBr, 'devices'], capture_output=True, text=True, timeout=60).stdout
    if 'b9468f27' in d and 'device' in d:
        break
    time.sleep(6)
time.sleep(20)
print('=== 重启后 CA 状态 ===')
print('  ', sh('ls -l /system/etc/security/cacerts/8bbe0e8d.0').strip() or '未注入(仍未生效)')
print('  证书总数:', sh('ls /system/etc/security/cacerts/ | wc -l').strip())
