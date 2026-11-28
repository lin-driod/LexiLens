import zipfile
import sys

apk = sys.argv[1]
z = zipfile.ZipFile(apk)

d = b''.join(z.read(n) for n in z.namelist() if n.endswith('.dex'))
print(f'dex 总大小: {len(d):,} bytes')

targets = [
    '1.8.0-exp2',
    '1.8.0-exp3',
    '实测',             # exp3 新增文案（区分数据来源）
    '估算',
    '纯 prefill 耗时',
    'nativeLastPerf',
]

for s in targets:
    cnt = d.count(s.encode('utf-8'))
    mark = '✅' if cnt > 0 else '  '
    print(f'  {mark} {s!r}: {cnt} 次')

print()
print('=== .so 清单 ===')
so = [n for n in z.namelist() if n.endswith('.so')]
print(f'共 {len(so)} 个:')
for n in so:
    print(f'  {n}  {z.getinfo(n).file_size:,}B')