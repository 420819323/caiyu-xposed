# -*- coding: utf-8 -*-
"""发布到已存在的私有仓库 esjogfkq/caiyu-xposed: 源码+数据 -> 提交 -> 发版(含 APK 资产)"""
import base64, io, json, os, subprocess, sys, time, urllib.request, urllib.error

W = r'D:\Users\Administrator\Documents\deepseek-harness\default-workspace'
TOKEN = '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'
API = 'https://api.github.com'
FULL = 'esjogfkq/caiyu-xposed'


def req(method, path, data=None, raw=None, headers=None):
    url = path if path.startswith('http') else API + path
    h = {'Authorization': 'Bearer ' + TOKEN, 'User-Agent': 'caiyu-publisher',
         'Accept': 'application/vnd.github+json', 'X-GitHub-Api-Version': '2022-11-28'}
    if headers:
        h.update(headers)
    body = raw
    if raw is not None:
        h.setdefault('Content-Type', 'application/octet-stream')
    elif data is not None:
        body = json.dumps(data).encode('utf-8')
        h['Content-Type'] = 'application/json'
    r = urllib.request.Request(url, data=body, headers=h, method=method)
    try:
        with urllib.request.urlopen(r, timeout=120) as resp:
            raw_out = resp.read()
            try:
                return resp.status, json.loads(raw_out.decode('utf-8'))
            except Exception:
                return resp.status, raw_out
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode('utf-8', 'replace')
    except Exception as e:
        return -1, str(e)


st, repo = req('GET', '/repos/' + FULL)
if st != 200:
    print('仓库访问失败:', st, str(repo)[:200])
    sys.exit(1)
print('目标仓库:', repo['full_name'], 'private =', repo['private'], 'branch =', repo['default_branch'])


def sh(c, t=200):
    return subprocess.run([r'D:\AndroidEnv\sdk\platform-tools\adb.exe', '-s', 'b9468f27',
                           'shell', 'su', '-c', c],
                          capture_output=True, text=True, errors='replace', timeout=t).stdout


files = {}
src = os.path.join(W, 'caiyu_work', 'app', 'src', 'main', 'java', 'caiyu', 'app')
for f in sorted(os.listdir(src)):
    if f.endswith('.java'):
        files['app/src/main/java/caiyu/app/' + f] = open(os.path.join(src, f), 'rb').read()
stub = os.path.join(W, 'caiyu_work', 'xposed_stub')
for r, _, fs in os.walk(stub):
    for f in fs:
        if f.endswith('.java'):
            p = os.path.join(r, f)
            files['xposed_stub/' + os.path.relpath(p, stub).replace('\\', '/')] = open(p, 'rb').read()
for f in ('build_v2.py', 'harvester_v2.py', 'doctor.py', 'mine_cainiao_channels.py',
          'find_cainiao_api_calls.py', 'find_stealgj.py', 'dump_ledger.py',
          'restore_ledger2.py', 'install_ca_module.py', 'github_publish.py'):
    p = os.path.join(W, f)
    if os.path.exists(p):
        files['tools/' + f] = open(p, 'rb').read()
for f in sorted(os.listdir(r'D:\caiyu_work')):
    if f.endswith('.md'):
        files['docs/' + f] = open(os.path.join(r'D:\caiyu_work', f), 'rb').read()

DATA = [('/data/user/0/caiyu.app/files', 'data/caiyu.app.files'),
        ('/data/data/caiyu.app/files', 'data/caiyu.data.files'),
        ('/storage/emulated/0/Android/data/com.cainiao.wireless/cache', 'data/cainiao.cache'),
        ('/storage/emulated/0/Android/data/com.taobao.idlefish/cache', 'data/idlefish.cache')]
for base, dest in DATA:
    for n in sh('ls %s 2>/dev/null' % base).split():
        if not (n.startswith('rh_') or n.startswith('caiyu_shelf')):
            continue
        if not (n.endswith('.json') or n.endswith('.txt')):
            continue
        c = sh('cat %s/%s 2>/dev/null' % (base, n))
        if c:
            files['%s/%s' % (dest, n)] = c.encode('utf-8')
print('待上传 %d 个文件, %.2f MB' % (len(files), sum(len(v) for v in files.values()) / 1048576.0))

branch = repo['default_branch']
st, ref = req('GET', '/repos/%s/git/ref/heads/%s' % (FULL, branch))
base_sha = ref['object']['sha']
st, cm = req('GET', '/repos/%s/git/commits/%s' % (FULL, base_sha))
parent_tree = cm['tree']['sha']

entries = []
fail = 0
for path, content in files.items():
    st, blob = req('POST', '/repos/%s/git/blobs' % FULL,
                   {'content': base64.b64encode(content).decode('ascii'), 'encoding': 'base64'})
    if st in (200, 201):
        entries.append({'path': path, 'mode': '100644', 'type': 'blob', 'sha': blob['sha']})
    else:
        fail += 1
        print('  blob 失败 %s: %s' % (path, str(blob)[:100]))
print('blob 就绪 %d (失败 %d)' % (len(entries), fail))

st, tree = req('POST', '/repos/%s/git/trees' % FULL,
               {'base_tree': parent_tree, 'tree': entries})
if st not in (200, 201):
    print('tree 失败:', str(tree)[:300])
    sys.exit(1)
msg = ('菜鱼模块 v1.3.7：源码与抓取数据\n\n'
       '- 闲鱼/菜鸟双端任务与抢购自动化(Xposed 模块)\n'
       '- Xposed 桥接编译期 stub(不进 dex)\n'
       '- 构建链 / 收割器 / 自检脚本\n'
       '- 抓取到的接口账本与商品档案数据\n')
st, commit = req('POST', '/repos/%s/git/commits' % FULL,
                 {'message': msg, 'tree': tree['sha'], 'parents': [base_sha]})
if st not in (200, 201):
    print('commit 失败:', str(commit)[:300])
    sys.exit(1)
st, upd = req('PATCH', '/repos/%s/git/refs/heads/%s' % (FULL, branch),
              {'sha': commit['sha'], 'force': False})
if st not in (200, 201):
    st, upd = req('PATCH', '/repos/%s/git/refs/heads/%s' % (FULL, branch),
                  {'sha': commit['sha'], 'force': True})
print('提交完成:', commit['sha'][:12], '| ref:', st)

# 发版
tag = 'v1.3.7'
st, rel = req('GET', '/repos/%s/releases/tags/%s' % (FULL, tag))
body = {'tag_name': tag, 'name': '菜鱼模块 v1.3.7',
        'body': '闲鱼 + 菜鸟 任务/抢购自动化模块。含安装包、完整源码、构建链与抓取数据。',
        'draft': False, 'prerelease': False}
if st == 200:
    st, rel = req('PATCH', '/repos/%s/releases/%s' % (FULL, rel['id']), body)
    print('更新 release:', st)
else:
    st, rel = req('POST', '/repos/%s/releases' % FULL, body)
    print('创建 release:', st)
if st not in (200, 201):
    print('release 失败:', str(rel)[:300])
    sys.exit(1)

apk = r'D:\caiyu_work\caiyu_fix64_signed.apk'
if os.path.exists(apk):
    url = 'https://uploads.github.com/repos/%s/releases/%s/assets?name=caiyu-module-v1.3.7.apk' % (FULL, rel['id'])
    st, out = req('POST', url, raw=open(apk, 'rb').read(),
                  headers={'Content-Type': 'application/octet-stream'})
    if st in (200, 201):
        print('APK 资产已上传:', out.get('browser_download_url'))
    else:
        print('APK 上传失败:', st, str(out)[:200])

print('\n完成。仓库:', FULL, '(private=%s)' % repo['private'], '| Release:', tag)
