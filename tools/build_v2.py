# -*- coding: utf-8 -*-
"""构建链 v2: apktool 回编译(带版本号/资源) -> 替换 classes.dex(Java 编译产物) -> zipalign -> 签名
   注意: Xposed API stub 只能以 jar 参与编译, 绝不能进 dex(否则 LSPosed 拒绝加载模块)"""
import io, os, re, shutil, subprocess, sys, zipfile

W = r'D:\Users\Administrator\Documents\deepseek-harness\default-workspace'
BT = r'D:\android-build\sdk\build-tools\34.0.0'
JAVAC = r'C:\jdk17\bin\javac.exe'
JAR = r'C:\jdk17\bin\jar.exe'
ANDROID_JAR = r'D:\android-build\sdk\platforms\android-34\android.jar'
APKTOOL = r'D:\caiyu_work\tools\apktool211.jar'
DECODED = r'D:\caiyu_work\decoded\caiyu_final'
BUILD = os.path.join(W, 'caiyu_work', 'build_java')
SRC = os.path.join(W, 'caiyu_work', 'app', 'src', 'main', 'java')
STUB_SRC = os.path.join(W, 'caiyu_work', 'xposed_stub')
GEN = os.path.join(BUILD, 'gen')
OUT = os.path.join(BUILD, 'classes')
DEX = os.path.join(BUILD, 'dex')
STUB_JAR = os.path.join(BUILD, 'stub.jar')
FINAL = r'D:\caiyu_work\caiyu_fix64_signed.apk'
KS = r'D:\caiyu_work\tools\caiyu.keystore'
env = dict(os.environ, JAVA_HOME=r'C:\jdk17', PATH=r'C:\jdk17\bin;' + os.environ.get('PATH', ''))


def run(cmd, cwd=None):
    r = subprocess.run(cmd, cwd=cwd, capture_output=True, text=True,
                       encoding='utf-8', errors='replace', env=env)
    return r.returncode, (r.stdout or '') + (r.stderr or '')


def files(d, ext):
    out = []
    for r, _, fs in os.walk(d):
        for f in fs:
            if f.endswith(ext):
                out.append(os.path.join(r, f))
    return out


# 1) stub -> jar
stub_classes = os.path.join(BUILD, 'stub')
shutil.rmtree(stub_classes, ignore_errors=True)
os.makedirs(stub_classes, exist_ok=True)
rc, out = run([JAVAC, '-encoding', 'UTF-8', '-source', '8', '-target', '8', '-nowarn',
               '-cp', ANDROID_JAR, '-d', stub_classes] + files(STUB_SRC, '.java'))
if rc != 0:
    print('stub 编译失败:\n' + out[:1500]); sys.exit(1)
if os.path.exists(STUB_JAR):
    os.remove(STUB_JAR)
run([JAR, 'cf', STUB_JAR, '.'], cwd=stub_classes)
print('stub.jar %d bytes (不进 dex)' % os.path.getsize(STUB_JAR))

# 2) 业务源码
shutil.rmtree(OUT, ignore_errors=True)
os.makedirs(OUT, exist_ok=True)
srcs = files(SRC, '.java') + [os.path.join(GEN, 'caiyu', 'app', 'R.java')]
rc, out = run([JAVAC, '-encoding', 'UTF-8', '-source', '8', '-target', '8', '-nowarn',
               '-cp', ANDROID_JAR + os.pathsep + STUB_JAR, '-d', OUT] + srcs)
if rc != 0:
    print('业务编译失败:\n' + out[:2500]); sys.exit(1)
print('class: %d' % len(files(OUT, '.class')))

# 3) dex
app_jar = os.path.join(BUILD, 'app.jar')
if os.path.exists(app_jar):
    os.remove(app_jar)
run([JAR, 'cf', app_jar, '.'], cwd=OUT)
shutil.rmtree(DEX, ignore_errors=True)
os.makedirs(DEX, exist_ok=True)
rc, out = run([os.path.join(BT, 'd8.bat'), '--min-api', '26', '--lib', ANDROID_JAR,
               '--output', DEX, app_jar])
if rc != 0:
    print('d8 失败:\n' + out[:1200]); sys.exit(1)
dexfile = os.path.join(DEX, 'classes.dex')
print('dex %d bytes' % os.path.getsize(dexfile))

# 4) apktool 回编译(取版本号与资源)
dist = os.path.join(DECODED, 'dist')
os.makedirs(dist, exist_ok=True)
rc, out = run([r'C:\jdk17\bin\java.exe', '-jar', APKTOOL, 'b', DECODED, '-o',
               os.path.join(dist, 'unsigned.apk')])
if rc != 0:
    print('apktool b 失败:\n' + out[-1500:]); sys.exit(1)
base_apk = os.path.join(dist, 'unsigned.apk')
print('apktool 产物 %.2f MB' % (os.path.getsize(base_apk) / 1048576.0))

# 5) 替换 classes.dex
tmp = os.path.join(BUILD, 'app_unsigned.apk')
aligned = os.path.join(BUILD, 'app_aligned.apk')
for f in (tmp, aligned):
    if os.path.exists(f):
        os.remove(f)
zin = zipfile.ZipFile(base_apk, 'r')
zout = zipfile.ZipFile(tmp, 'w', zipfile.ZIP_DEFLATED)
for item in zin.infolist():
    if item.filename == 'classes.dex':
        zout.writestr(item, open(dexfile, 'rb').read())
    else:
        zout.writestr(item, zin.read(item.filename))
zout.close(); zin.close()
rc, out = run([os.path.join(BT, 'zipalign.exe'), '-p', '-f', '4', tmp, aligned])
if rc != 0:
    print('zipalign 失败: ' + out[:300]); sys.exit(1)
rc, out = run([os.path.join(BT, 'apksigner.bat'), 'sign', '--ks', KS, '--ks-key-alias', 'caiyu',
               '--ks-pass', 'pass:caiyu123', '--key-pass', 'pass:caiyu123',
               '--out', FINAL, aligned])
if rc != 0:
    print('签名失败: ' + out[:400]); sys.exit(1)
print('产物: %s (%.2f MB)' % (FINAL, os.path.getsize(FINAL) / 1048576.0))
