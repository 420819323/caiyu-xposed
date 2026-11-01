# -*- coding: utf-8 -*-
"""补传失败文件 + 替换 Release 的 APK 资产"""
import base64, io, json, os, urllib.request, urllib.error

W = r'D:\Users\Administrator\Documents\deepseek-harness\default-workspace'
TOKEN = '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'
API = 'https://api.github.com'
RID = 1429129324
H = {'Authorization': 'Bearer ' + TOKEN, 'User-Agent': 'caiyu-publisher',
     'Accept': 'application/vnd.github+json', 'X-GitHub-Api-Version': '2022-11-28'}


def req(method, path, data=None, raw=None, headers=None):
    url = path if path.startswith('http') else API + path
    h = dict(H)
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
        with urllib.request.urlopen(r, timeout=180) as resp:
            raw_out = resp.read()
            try:
                return resp.status, json.loads(raw_out.decode('utf-8'))
            except Exception:
                return resp.status, raw_out
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode('utf-8', 'replace')
    except Exception as e:
        return -1, str(e)


# 1) 补传 RhParcel.java
p = os.path.join(W, 'caiyu_work', 'app', 'src', 'main', 'java', 'caiyu', 'app', 'RhParcel.java')
raw = open(p, 'rb').read()
st, blob = req('POST', '/repositories/%s/git/blobs' % RID,
               {'content': base64.b64encode(raw).decode('ascii'), 'encoding': 'base64'})
print('RhParcel blob:', st)
if st in (200, 201):
    st, ref = req('GET', '/repositories/%s/git/ref/heads/main' % RID)
    base_sha = ref['object']['sha']
    st, cm = req('GET', '/repositories/%s/git/commits/%s' % (RID, base_sha))
    st, tree = req('POST', '/repositories/%s/git/trees' % RID,
                   {'base_tree': cm['tree']['sha'],
                    'tree': [{'path': 'app/src/main/java/caiyu/app/RhParcel.java',
                              'mode': '100644', 'type': 'blob', 'sha': blob['sha']}]})
    st, commit = req('POST', '/repositories/%s/git/commits' % RID,
                     {'message': '补充 RhParcel.java', 'tree': tree['sha'], 'parents': [base_sha]})
    st2, _ = req('PATCH', '/repositories/%s/git/refs/heads/main' % RID,
                 {'sha': commit['sha'], 'force': False})
    print('补充提交:', st, '| ref:', st2)

# 2) 替换 APK 资产
st, rel = req('GET', '/repositories/%s/releases/tags/v1.3.7' % RID)
for a in rel.get('assets', []):
    if a['name'] == 'caiyu-module-v1.3.7.apk':
        st, _ = req('DELETE', '/repositories/%s/releases/assets/%s' % (RID, a['id']))
        print('删除旧资产:', st)
apk = r'D:\caiyu_work\caiyu_fix64_signed.apk'
st, rel = req('GET', '/repositories/%s/releases/tags/v1.3.7' % RID)
url = ('https://uploads.github.com/repositories/%s/releases/%s/assets?name=caiyu-module-v1.3.7.apk'
       % (RID, rel['id']))
st, out = req('POST', url, raw=open(apk, 'rb').read(),
              headers={'Content-Type': 'application/octet-stream'})
print('APK 上传:', st, out.get('browser_download_url') if isinstance(out, dict) else str(out)[:120])

st, rel = req('GET', '/repositories/%s/releases/tags/v1.3.7' % RID)
for a in rel.get('assets', []):
    print('  资产:', a['name'], a.get('size'), '字节')
