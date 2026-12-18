# 检查所有播放器包的常见毛病：python -I 检查.py [名字片段]
import json,re,sys,pathlib
R=pathlib.Path(__file__).resolve().parent; bad=0
SZ={'phonePortrait':(390,844),'phoneLandscape':(844,390),'tabletPortrait':(800,1280),'tabletLandscape':(1280,800)}
def walk(es):
    for e in es:
        yield e; yield from walk(e.get('elements',[])); yield from walk(e.get('item',{}).get('elements',[]))
for d in sorted(R.glob('*/源文件')):
    n=d.parent.name
    if len(sys.argv)>1 and sys.argv[1] not in n: continue
    out=[]; m=json.loads((d/'manifest.json').read_text('utf-8')); raw=json.dumps({k:v for k,v in m.items() if k!='settings'})
    if m['name']!=n: out.append(f'名字与目录不同：{m["name"]}')
    if len(m.get('description',''))>30: out.append('描述太长')
    for k,f in m['layouts'].items():
        l=f if isinstance(f,dict) else json.loads((d/f).read_text('utf-8')); raw+=json.dumps(l); es=list(walk(l['elements'])); ids=[e.get('id') for e in es]
        for i in {i for i in ids if ids.count(i)>1}: out.append(f'{k}：编号重复 {i}')
        if 'baseColor' not in l: out.append(f'{k}：没写 baseColor')
        for e in es:
            if e['type']=='settings': out.append(f'{k}：还有设置按钮')
            if e.get('relativeTo') and e['relativeTo'] not in {*ids, '@screen', '@cutout'}: out.append(f'{k}：{e["id"]} 参照了不存在的 {e["relativeTo"]}')
            if e['type']=='artwork' and e.get('aspectRatio')!=1 and 'width' in e and 'height' in e and not e.get('relativeTo') and not .85<(e['width']*SZ[k][0] if isinstance(e['width'],float) else 0)/(e['height']*SZ[k][1])<1.18: out.append(f'{k}：封面宽高都用比例，会变形')
            for s,v in e.get('states',{}).items():
                if 'curve' in v or 'duration' in v: out.append(f'{k}：{e["id"]}/{s} 自带曲线或时长')
                if 'idle' in s and e['type']!='shape' and 0<v.get('opacity',1)<.6: out.append(f'{k}：{e["id"]} 闲置太淡')
    entry=m.get('runtime',{}).get('entry')
    if entry and (d/entry).resolve().is_relative_to(d.resolve()) and (d/entry).is_file():
        raw+='\n'+(d/entry).read_text('utf-8')
    keys={s['key'] for s in m.get('settings',[])}; used=set(re.findall(r'\$([A-Za-z]\w*)',raw))|{w for w in re.findall(r'"!?([A-Za-z]\w*)"',raw)}
    out+=[f'设置没用到：{k}' for k in keys-used]+[f'用了不存在的设置：{k}' for k in set(re.findall(r'\$([A-Za-z]\w*)',raw))-keys]
    fs={p.relative_to(d).as_posix() for p in d.rglob('*') if p.is_file() and p.parent!=d and p.parent.name!='layouts'}
    ref=set(re.findall(r'assets/[^"]+',raw+json.dumps(m)))
    if entry: ref.add(entry)
    out+=[f'缺少文件：{a}' for a in ref-fs]+[f'多余文件：{a}' for a in fs-ref]
    if any((d/f).stat().st_size>131072 for f in fs if f.lower().endswith(('.ttf','.otf'))): out.append('自带了过大字体')
    bad+=len(out); print(('✗ ' if out else '✓ ')+n,*out,sep='\n    ' if out else '')
sys.exit(bad>0)
