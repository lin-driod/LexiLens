import glob
import xml.etree.ElementTree as ET

total = 0
by_sev = {}
all_issues = []

for f in sorted(glob.glob('**/build/reports/lint-results-debug.xml', recursive=True)):
    try:
        root = ET.parse(f).getroot()
        issues = root.findall('issue')
        sev = {}
        for i in issues:
            s = i.get('severity', '?')
            sev[s] = sev.get(s, 0) + 1
            by_sev[s] = by_sev.get(s, 0) + 1
            all_issues.append((f.split('/')[0] + '/' + f.split('/')[1], s,
                               i.get('id', '?'), i.get('message', '')[:90]))
        total += len(issues)
        mod = '/'.join(f.split('/')[:2])
        print(f'  {mod:24} {len(issues):3} 项  {sev}')
    except Exception as e:
        print(f'  {f}: 解析失败 {e}')

print(f'\n  总计 {total} 项，按严重度: {by_sev}')

if all_issues:
    print('\n=== 按严重度分组明细 ===')
    order = {'Fatal': 0, 'Error': 1, 'Warning': 2, 'Information': 3, 'Ignore': 4}
    for mod, s, iid, msg in sorted(all_issues, key=lambda x: order.get(x[1], 9)):
        if s in ('Fatal', 'Error'):
            print(f'  🔴 [{s}] {mod} {iid}: {msg}')
    warn = [x for x in all_issues if x[1] == 'Warning']
    if warn:
        print(f'\n  ⚠️ Warning 共 {len(warn)} 项，去重 ID:')
        seen = {}
        for mod, s, iid, msg in warn:
            seen.setdefault(iid, []).append(mod)
        for iid, mods in sorted(seen.items(), key=lambda x: -len(x[1])):
            print(f'    {iid}: {len(mods)} 处 ({", ".join(sorted(set(mods)))})')
