# -*- coding: utf-8 -*-
"""harvester v2: 扫 rh_resp_<完整api>.json(fix62 起每个接口独立落盘) -> 按商店分类 -> 归档 + UI 缓存"""
import io, json, os, re, subprocess, sys, time

W = os.path.dirname(os.path.abspath(__file__))
ADB = r'D:\AndroidEnv\sdk\platform-tools\adb.exe'
S = 'b9468f27'
CN = '/storage/emulated/0/Android/data/com.cainiao.wireless/cache'
IDLE = '/storage/emulated/0/Android/data/com.taobao.idlefish/cache'
DL = '/storage/emulated/0/Download'
CAIYU = '/data/data/caiyu.app/files'
LOCAL = os.path.join(W, '_h')
# 分身/多开用户的菜鱼私有目录(采集时动态发现)
PRIVATE_DIRS = ['/data/data/caiyu.app/files']
# 设备上的多开/分身用户 id
USER_IDS = ['0', '10', '11', '12', '15', '999']
os.makedirs(LOCAL, exist_ok=True)

# 商店 -> (界面标签, 档案 code, UI 文件 hash)
SHOPS = [
    # v1.3.7 hook 全解锁后学到的真实接口名已并入匹配规则
    ('\u52cb\u7ae0\u5546\u5e97', 'XIANYU_MEDAL', 662350406,
     lambda a: 'mapsearch' in a or 'medal.goods' in a or 'medal.exchange' in a
     or 'medal.shop' in a or 'medal.store' in a or 'medal.mall' in a),
    ('\u91d1\u8c46\u5151\u6362', 'BEAN', 1147248518,
     lambda a: 'dailyredpacket' in a or 'redpacket.goods' in a or 'bean.exchange' in a
     or 'hongbao.exchange' in a or 'coin.exchange' in a),
    ('\u5305\u88f9\u661f\u7403\u5151\u6362', 'PACKAGE_STAR', 1696520585,
     lambda a: 'packagestar' in a or 'orderbundling' in a or 'planet.parcel' in a
     or 'parcel.exchange' in a),
    ('\u83dc\u9e1f\u79d2\u6740', 'SECKILL', 1045518513,
     lambda a: 'seckill' in a or 'flashsale' in a or 'guajiang.shop.goods' in a),
    ('\u88f9\u9171\u5546\u57ce', 'MALL', 1081101536,
     lambda a: 'longquan' in a or 'placecontent' in a or 'freeexchange' in a
     or 'guajiang.redpacket' in a),
    ('\u6bcf\u65e5\u4e00\u5206\u5151', 'XIANYU_BEAN', 515411541,
     lambda a: 'pointbank.shoppingmall' in a or 'shoppingmall' in a),
]
NAME_K = ('showName', 'title', 'name', 'awardName', 'goodsName', 'activityName',
          'prizeName', 'productName', 'subject', 'awardTitle')
ID_K = ('rewardCode', 'benefitId', 'code', 'awardId', 'activityCode', 'itemId', 'goodsId', 'id')
PRICE_K = ('consumePoints', 'price', 'point', 'currentPrice', 'originPrice', 'originalPrice')


def sh(c, t=90):
    try:
        return subprocess.run([ADB, '-s', S, 'shell', 'su', '-c', c],
                              capture_output=True, text=True, errors='replace', timeout=t).stdout
    except Exception:
        return ''


def pull_files(base):
    """拉取该进程 cache 下所有 rh_resp_*.json (含完整 api 名的)"""
    out = {}
    for n in sh('ls %s' % base).split():
        if not n.startswith('rh_resp') or not n.endswith('.json'):
            continue
        if n in ('rh_resp.json', 'rh_resp_count.json', 'rh_resp_shoppingmall.json',
                 'rh_resp_fixedtime.json', 'rh_resp_sync.json', 'rh_resp_unknown.json'):
            continue
        body = sh('cat %s/%s' % (base, n))
        if len(body) < 200:
            continue
        api = None
        m = re.match(r'rh_resp_(.+)\.json$', n)
        if m and '.' in m.group(1):
            api = m.group(1)
        if not api:
            m2 = re.search(r'"api"\s*:\s*"(mtop\.[^"]+)"', body)
            api = m2.group(1) if m2 else None
        if not api:
            continue
        out[api] = body
    return out


def items_of(body):
    try:
        j = json.loads(body)
    except Exception:
        return []
    rows, seen = [], set()

    def walk(o, path=''):
        if isinstance(o, dict):
            nm = None
            for k in NAME_K:
                v = o.get(k)
                if isinstance(v, str) and 1 < len(v) < 60 and '<' not in v:
                    nm = v.strip()
                    break
            iid = None
            for k in ID_K:
                v = o.get(k)
                if v not in (None, '', 0) and str(v) not in seen:
                    iid = str(v)
                    break
            if nm and iid and 'records' not in path:
                pr = ''
                for k in PRICE_K:
                    if o.get(k) not in (None, ''):
                        pr = str(o.get(k))
                        break
                seen.add(iid)
                rows.append({'benefitId': iid, 'title': nm, 'name': nm, 'price': pr,
                             'inventoryRemain': str(o.get('remainInventory') or o.get('inventoryRemain') or ''),
                             'startTimeStamp': str(o.get('activityAwardStartTime') or o.get('startTimeStamp') or ''),
                             'status': '1',
                             'categoryId': str(o.get('activityCode') or o.get('categoryId') or ''),
                             'mainImgUrl': str(o.get('bgImg') or o.get('image') or o.get('imgUrl') or '')})
            for k, v in o.items():
                walk(v, path + '/' + str(k))
        elif isinstance(o, list):
            for v in o:
                walk(v, path + '[]')
    walk(j)
    return rows


def ensure_user_dirs():
    """确保每个用户(含分身)都有 caiyu.app/files 且有档案 —— 分身商品显示的根治点"""
    users = sh('ls /data/user 2>/dev/null').split()
    for u in users:
        d = '/data/user/%s/caiyu.app/files' % u
        sh('mkdir -p %s 2>/dev/null' % d)
    return users


def install(lab, code, h, rows, api):
    # v1.3.7 空结果不覆盖已有档案(曾把 MALL 的 31 件覆盖成 0 件)
    if not rows:
        return
    arch = json.dumps({'api': api, 'ret': ['SUCCESS::调用成功'],
                       'data': {'currentPage': '1', 'data': rows}}, ensure_ascii=False, separators=(',', ':'))
    ui = json.dumps({'api': api, 'source': 'capture', 'ret': 'SUCCESS::调用成功',
                     'count': len(rows), 'items': rows}, ensure_ascii=False, separators=(',', ':'))
    pa, pu = os.path.join(LOCAL, 'a.json'), os.path.join(LOCAL, 'u.json')
    io.open(pa, 'w', encoding='utf-8').write(arch)
    io.open(pu, 'w', encoding='utf-8').write(ui)
    for f, l in ((pa, '/data/local/tmp/_ha.json'), (pu, '/data/local/tmp/_hu.json')):
        subprocess.run([ADB, '-s', S, 'push', f, l], capture_output=True, text=True, timeout=90)
    # 公共目录 + 所有用户(含分身)的 菜鱼私有目录
    targets = [DL]
    for u in USER_IDS:
        targets.append('/data/user/%s/caiyu.app/files' % u)
        targets.append('/data/user/0/%s/caiyu.app/files' % u)
    for base in targets:
        sh('mkdir -p %s 2>/dev/null; cp /data/local/tmp/_hu.json %s/caiyu_shelf_%s.json; chmod 666 %s/caiyu_shelf_%s.json'
           % (base, base, code, base, code))
    # 写入所有用户(含分身)的私有目录 + 各自引擎 cache, 分身里也能看到商品
    dirs = list(PRIVATE_DIRS) + ['/data/data/caiyu.app/files']
    for u in USER_IDS:
        dirs.append('/data/user/%s/caiyu.app/files' % u)
        dirs.append('/data/user/0/%s/caiyu.app/files' % u)
    for d in dirs:
        tgt = '%s/shelf_%d.json' % (d, h)
        sh('mkdir -p %s 2>/dev/null; cp /data/local/tmp/_hu.json %s; chmod 666 %s' % (d, tgt, tgt))
    # 分身里闲鱼/菜鸟引擎的 cache(引擎写这里, 收割器也写, 双保险)
    for u in USER_IDS:
        for pkg in ('com.taobao.idlefish', 'com.cainiao.wireless'):
            d = '/data/user/%s/%s/cache' % (u, pkg)
            sh('mkdir -p %s 2>/dev/null; cp /data/local/tmp/_hu.json %s/caiyu_shelf_%s.json; chmod 666 %s/caiyu_shelf_%s.json'
               % (d, d, code, d, code))



def engine_uid():
    """闲鱼 App 的 uid(引擎读不到 root 属主文件)"""
    out = sh('stat -c %%u /storage/emulated/0/Android/data/com.taobao.idlefish 2>/dev/null').strip()
    return out if out.isdigit() else ''


def app_uid():
    """菜鱼 App 的 uid(目录属主), 写文件要 chown 成它, 否则 App 读不到"""
    out = sh('stat -c %%u /data/user/0/caiyu.app 2>/dev/null').strip()
    return out if out.isdigit() else ''


def sync_daily_logs():
    """v1.3.8 当天全量动作日志搬运: 引擎 cache 的 rh_log_<date>.txt
       -> 公共目录 + 各用户菜鱼私有目录(UI 日志页直读, 一天所有动作都在)"""
    import glob as _g
    import time as _t
    day = _t.strftime('%Y%m%d')
    fname = 'rh_log_%s.txt' % day
    for base in (CN, IDLE):
        b = sh('cat %s/%s 2>/dev/null' % (base, fname))
        if not b or len(b) < 5:
            continue
        local = os.path.join(LOCAL, '_dlog_%s.txt' % os.path.basename(base))
        io.open(local, 'w', encoding='utf-8').write(b)
        subprocess.run([ADB, '-s', S, 'push', local, '/data/local/tmp/_dlog.txt'],
                       capture_output=True, text=True, timeout=90)
        targets = [DL, '/data/data/caiyu.app/files', '/data/user/0/caiyu.app/files']
        for u in USER_IDS:
            targets.append('/data/user/%s/caiyu.app/files' % u)
        uid = app_uid()
        for t in targets:
            # v1.3.8 写进菜鱼私有目录的文件必须 chown 成 App 用户(App 才读得到)
            sh('mkdir -p %s 2>/dev/null; cp /data/local/tmp/_dlog.txt %s/%s; '
               'chmod 666 %s/%s' % (t, t, fname, t, fname))
            if uid and '/caiyu.app/files' in t:
                sh('chown %s:%s %s/%s 2>/dev/null' % (uid, uid, t, fname))
            eid = engine_uid()
            if eid and 'Android/data/com.taobao.idlefish/cache' in t:
                sh('chown %s:%s %s/%s 2>/dev/null' % (eid, eid, t, fname))
            if eid and 'Android/data/com.cainiao.wireless/cache' in t:
                sh('chown %s:%s %s/%s 2>/dev/null' % (eid, eid, t, fname))
        print('[dlog] %s <- %s (%d bytes)' % (fname, base, len(b)), flush=True)




def CAINIAO_SHELF_SYNC():
    """v1.3.9 菜鸟商店档案: 扫菜鸟 cache 里含 items 的响应, 存成 caiyu_shelf_CN_*.json
       菜鸟商城/菜鸟秒杀 之前没有任何档案 -> 列表空白"""
    import re as _re
    cbase = '/storage/emulated/0/Android/data/com.cainiao.wireless/cache'
    names = sh('ls -t %s/rh_resp_*.json 2>/dev/null' % cbase).split()
    uid = app_uid()
    targets = ['/data/user/0/caiyu.app/files']
    for u in USER_IDS:
        targets.append('/data/user/%s/caiyu.app/files' % u)
    made = 0
    for n in names[:80]:
        b = sh('cat %s/%s 2>/dev/null' % (cbase, n))
        if not b or '"items"' not in b:
            continue
        if 'FAIL_SYS' in b or len(b) < 300:
            continue
        api = n[len('rh_resp_'):-len('.json')]
        # 归类: 商城 / 秒杀 / 其它
        low = api.lower()
        if 'seckill' in low or 'miaosha' in low:
            code = 'CN_SECKILL'
        elif 'mall' in low or 'shop' in low or 'guoguo' in low:
            code = 'CN_MALL'
        else:
            code = 'CN_OTHER'
        out = '/data/local/tmp/_cshelf.json'
        subprocess.run([ADB, '-s', S, 'shell', 'su', '-c',
                        'cat > %s' % out], input=b.encode('utf-8'),
                       capture_output=True, timeout=120)
        for t in targets:
            sh('mkdir -p %s 2>/dev/null; cp %s %s/caiyu_shelf_%s.json 2>/dev/null; '
               'chmod 666 %s/caiyu_shelf_%s.json 2>/dev/null' % (t, out, t, code, t, code))
            if uid:
                sh('chown %s:%s %s/caiyu_shelf_%s.json 2>/dev/null' % (uid, uid, t, code))
        made += 1
        if made >= 8:
            break
    if made:
        print('[cshelf] made %d cainiao archives' % made, flush=True)


# v1.3.9 货架码 <- 接口名 映射(之前按固定顺序写, 导致"鱼塘礼品店"里装的是一分兑的商品)
SHELF_CODE_BY_API = [
    ("pointbank.shoppingmall", "XIANYU_BEAN"),
    ("medal.shop.goods.list", "XIANYU_MEDAL"),
    ("medal.goods.list", "XIANYU_MEDAL"),
    ("medal.mall.list", "XIANYU_MEDAL"),
    ("medal.store.list", "XIANYU_MEDAL"),
    ("medal.exchange.list", "XIANYU_MEDAL"),
    ("packagestar", "PACKAGE_STAR"),
    ("packageservice", "PACKAGE_STAR"),
    ("dailyredpacket", "BEAN"),
    ("coin.exchange.list", "BEAN"),
    ("coin.goods.exchange", "BEAN"),
    ("coin.exchange.page", "BEAN"),
    ("fishpond", "FISH_POND_ANT_ENERGY"),
    ("antenergy", "FISH_POND_ANT_ENERGY"),
    ("mall.goods.list", "MALL"),
]


def shelf_code_of(api):
    low = (api or "").lower()
    for k, v in SHELF_CODE_BY_API:
        if k in low:
            return v
    return None

def CAIYU_SHELF_SYNC():
    """v1.3.9 把商品档案(caiyu_shelf_*.json)搬进【菜鱼私有目录】
       公共目录 /sdcard/Download 是 660 root 组权限 -> 菜鱼 App 读不到(EACCES)
       -> 商品列表在 UI 里一直是空的。搬进私有目录(chown 给菜鱼 uid)后 App 就能读。"""
    dl = '/storage/emulated/0/Download'
    names = sh('ls %s/caiyu_shelf_*.json 2>/dev/null' % dl).split()
    if not names:
        return
    uid = app_uid()
    targets = ['/data/user/0/caiyu.app/files']
    for u in USER_IDS:
        targets.append('/data/user/%s/caiyu.app/files' % u)
    # v1.3.9 也搬进【菜鱼外部 cache】(GrabListActivity 的第二条回退路径)
    ext_targets = []
    for u in USER_IDS:
        ext_targets.append('/storage/emulated/0/Android/data/caiyu.app/files')
    for n in names:
        base = os.path.basename(n)
        for t in targets + ext_targets:
            sh('mkdir -p %s 2>/dev/null; cp %s/%s %s/%s 2>/dev/null; chmod 666 %s/%s 2>/dev/null'
               % (t, dl, base, t, base, t, base))
            if uid:
                sh('chown %s:%s %s/%s 2>/dev/null' % (uid, uid, t, base))
    print('[shelf] synced %d archives into %d dirs (+ext cache)' % (len(names), len(targets)), flush=True)

def sync_logs():
    """菜鸟日志/任务报告搬运:
       只取【菜鸟进程】产出的文件(不掺闲鱼内容) -> 公共目录 + 菜鱼私有目录(UI 直读)"""
    names = ('rh_native_task.txt', 'rh_cainiao_find.txt', 'rh_cainiao_task.txt',
             'rh_cainiao_lottery.txt', 'rh_cainiao_seckill.txt', 'rh_native_boot.txt',
             'rh_cn_shop_mall.txt', 'rh_cn_shop_seckill.txt',
             # v1.3.9 补: 菜鸟主运行日志(之前没搬 -> 日志页"菜鸟一直是空"的直接原因)
             'rh_cap_cainiao.txt', 'rh_cainiao_run.txt', 'rh_cn_all.txt')
    parts = []
    # 菜鸟日志在 sdcard 的 Android/data 目录(所有用户共用同一路径)
    for base in (CN,):
        for n in names:
            b = sh('cat %s/%s 2>/dev/null' % (base, n))
            if b and len(b) > 5:
                parts.append('===== %s =====\n%s' % (n, b))
    if not parts:
        return
    text = '\n\n'.join(parts)
    p = os.path.join(LOCAL, 'clog.txt')
    io.open(p, 'w', encoding='utf-8').write(text)
    subprocess.run([ADB, '-s', S, 'push', p, '/data/local/tmp/_clog.txt'],
                   capture_output=True, text=True, timeout=60)
    # 公共目录(菜鱼 App 可读) + 各用户菜鱼私有目录 + 兼容旧的闲鱼 cache 路径
    sh('mkdir -p /storage/emulated/0/Download 2>/dev/null')
    sh('cp /data/local/tmp/_clog.txt /storage/emulated/0/Download/rh_cainiao_all.txt; '
       'chmod 666 /storage/emulated/0/Download/rh_cainiao_all.txt; '
       'chmod 777 /storage/emulated/0/Download')
    sh('cp /data/local/tmp/_clog.txt /storage/emulated/0/Download/rh_cainiao_task.txt; '
       'chmod 666 /storage/emulated/0/Download/rh_cainiao_task.txt')
    for d in PRIVATE_DIRS + ['/data/user/%s/caiyu.app/files' % u for u in USER_IDS] \
            + ['/data/user/0/%s/caiyu.app/files' % u for u in USER_IDS]:
        sh('mkdir -p %s 2>/dev/null; cp /data/local/tmp/_clog.txt %s/rh_cainiao_all.txt; '
           'chmod 666 %s/rh_cainiao_all.txt' % (d, d, d))
    sh('cp /data/local/tmp/_clog.txt %s/rh_cainiao_all.txt; chmod 666 %s/rh_cainiao_all.txt'
       % (IDLE, IDLE))


def discover_private_dirs():
    global PRIVATE_DIRS
    found = []
    for u in ('0', '10', '11', '12', '15', '999'):
        for base in ('/data/user/%s/caiyu.app/files' % u, '/data/user/0/%s/caiyu.app/files' % u):
            if base in found:
                continue
            r = sh('ls -d %s 2>/dev/null' % base)
            if base in r:
                found.append(base)
    if found:
        PRIVATE_DIRS = found
    return found


def cycle():
    pool = {}
    for base in (CN, IDLE):
        for api, body in pull_files(base).items():
            rows = items_of(body)
            if not rows:
                continue
            ensure_user_dirs()
    for lab, code, h, fn in SHOPS:
                if fn(api.lower()):
                    pool.setdefault((lab, code, h), {})
                    for r in rows:
                        pool[(lab, code, h)].setdefault(r['benefitId'], r)
                    break
    for (lab, code, h), d in pool.items():
        cur = sh('cat %s/caiyu_shelf_%s.json 2>/dev/null' % (DL, code))
        have = len(re.findall(r'"benefitId"', cur or ''))
        if len(d) >= have:
            api = next((a for a in (list(pull_files(CN).keys()) + list(pull_files(IDLE).keys()))
                        if any(fn(a.lower()) for l, c, hh, fn in SHOPS if l == lab)), '')
            install(lab, code, h, list(d.values()), api)
            print('[shop] %-8s %d 件 -> %s' % (lab, len(d), code), flush=True)
    sync_logs()
    sync_daily_logs()


if __name__ == '__main__':
    print('harvester v2 启动 (fix62 独立响应文件源)', flush=True)
    while True:
        try:
            discover_private_dirs()
            cycle()
        except Exception as e:
            print('[err]', e, flush=True)
        time.sleep(25)
