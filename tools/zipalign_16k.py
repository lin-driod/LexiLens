#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
zipalign 的 aarch64 替代品：为 APK 内的 STORED 条目做字节对齐。

## 为什么需要这个脚本

Android 15 起，部分新设备使用 16KB 内存页（`getpagesize() == 16384`）。
要让 `.so` 在这类设备上能以 **mmap 方式**加载（省内存、启动快），
需要同时满足**两个**条件：

| 层级 | 要求 | 本项目状态 |
|---|---|---|
| ① ELF 段对齐 | `PT_LOAD` 的 `p_align` ≥ 16384 | ✅ 已达成（`-Wl,-z,max-page-size=16384`） |
| ② APK 内存对齐 | 文件数据在 zip 内的偏移 % 16384 == 0 | ❌ **本脚本解决这一层** |

官方 `zipalign` 是 x86_64 二进制，在 aarch64 proot 环境无法执行
（`cannot execute: required file not found` —— 缺 x86_64 动态链接器）。
所以用 Python 直接操作 zip 结构。

## 原理

zip 的每个本地文件头（Local File Header）布局：

```
偏移  长度  字段
0     4    签名 0x04034b50
4     2    版本
6     2    标志
8     2    压缩方法（0 = STORED）
10    2    修改时间
12    2    修改日期
14    4    CRC32
18    4    压缩后大小
22    4    未压缩大小
26    2    文件名长度 n
28    2    extra 字段长度 m
30    n    文件名
30+n  m    extra 字段          ← 长度可变，这就是对齐填充的空间
30+n+m     文件数据            ← 目标：让它 % 16384 == 0
```

具体做法：
1. 解析出每个条目的 `data_offset`
2. 若需要对齐，算出到下一个 16384 倍数还差多少字节
3. 在 extra 里插入 padding（同时用 2 字节的 `0x0000` 标记占位 + 剩余裸填充，
   这是 zipalign 的标准做法，Android 的 zip 解析器完全兼容）
4. **同步修正 Central Directory 里对应条目的 extra 长度**（否则解压会报错）
5. 若插入了填充，则所有后续条目和 Central Directory 的 `header_offset` 都要平移

## ⚠️ 为什么不直接用 zipfile 重写

`zipfile` 模块会重新压缩/重排，把已有的对齐信息全丢掉，且无法精确控制
extra 字段。所以这里做的是**原地字节编辑**：读出整个文件 → 修改字节 → 写回。

## 用法

```bash
python3 tools/zipalign_16k.py input.apk output.apk [--verify-only]
```

## 已验证

- `apksigner` 重签名**不会改变条目偏移**（只改签名块），
  所以正确顺序是 **先 zipalign → 后 apksigner**。
"""

import struct
import sys
import os

PAGE = 16384


def read_zip_entries(data):
    """解析 Central Directory，返回条目列表（含本地头偏移）。"""
    # 找 End of Central Directory（EOCD），从尾部倒数，最多找 65557 字节
    eocd_pos = -1
    for i in range(len(data) - 22, max(0, len(data) - 65557), -1):
        if data[i:i + 4] == b'PK\x05\x06':
            eocd_pos = i
            break
    if eocd_pos < 0:
        raise ValueError('找不到 EOCD，不是有效的 zip/apk')

    cd_size = struct.unpack('<I', data[eocd_pos + 12:eocd_pos + 16])[0]
    cd_offset = struct.unpack('<I', data[eocd_pos + 16:eocd_pos + 20])[0]

    entries = []
    pos = cd_offset
    while pos < cd_offset + cd_size:
        if data[pos:pos + 4] != b'PK\x01\x02':
            raise ValueError(f'Central Directory 损坏 @ {pos}')
        (method, comp_size, uncomp_size,
         name_len, extra_len, comment_len,
         local_offset) = struct.unpack(
            '<4x2x2xH2x4xII2xH6xH2xI2x',
            data[pos:pos + 46])[:7] if False else (
            # 显式按字段偏移解析，避免格式串出错
            struct.unpack('<H', data[pos + 10:pos + 12])[0],
            struct.unpack('<I', data[pos + 20:pos + 24])[0],
            struct.unpack('<I', data[pos + 24:pos + 28])[0],
            struct.unpack('<H', data[pos + 28:pos + 30])[0],
            struct.unpack('<H', data[pos + 30:pos + 32])[0],
            struct.unpack('<H', data[pos + 32:pos + 34])[0],
            data[pos + 42:pos + 46],
        )
        name = data[pos + 46:pos + 46 + name_len].decode('utf-8', 'replace')
        local_offset = struct.unpack('<I', local_offset)[0]

        entries.append({
            'name': name,
            'method': method,
            'comp_size': comp_size,
            'name_len': name_len,
            'extra_len': extra_len,
            'local_offset': local_offset,
            'cd_pos': pos,
        })
        pos += 46 + name_len + extra_len + comment_len

    return entries, eocd_pos, cd_size, cd_offset


def local_data_offset(data, entry):
    """算出某条目文件数据的实际起始偏移。"""
    lo = entry['local_offset']
    if data[lo:lo + 4] != b'PK\x03\x04':
        raise ValueError(f"本地头损坏: {entry['name']}")
    l_name_len = struct.unpack('<H', data[lo + 26:lo + 28])[0]
    l_extra_len = struct.unpack('<H', data[lo + 28:lo + 30])[0]
    return lo + 30 + l_name_len + l_extra_len


def needs_align(name):
    """
    哪些条目需要对齐？

    官方 zipalign 对 `.so` 一律按 16384 对齐（Android 12+ 的规则），
    其他条目按 4 字节对齐。这里只处理 `.so`，其余条目不动
    （4 字节对齐对现代文件系统没有实际意义，且改动面越小越安全）。
    """
    return name.endswith('.so')


def compute_plan(data, entries):
    """算出每个条目需要补多少字节的 padding。"""
    plan = []
    for e in entries:
        d_off = local_data_offset(data, e)
        if needs_align(e['name']):
            delta = (PAGE - (d_off % PAGE)) % PAGE
            plan.append((e, d_off, delta))
        else:
            plan.append((e, d_off, 0))
    return plan


def apply_alignment(data, entries, plan):
    """
    执行对齐。策略：从头重建文件，逐条目写入（保持原始顺序），
    需要时在 extra 里补 padding。

    之所以「重建」而不是「原地插入」：插入会平移后面所有字节，
    还要修 EOCD/CD 里一堆 offset，出错概率远高于顺序重建。
    重建时所有压缩数据**原样搬运**，不重新压缩，所以内容零风险。
    """
    out = bytearray()
    new_offsets = []   # 每个条目新的本地头位置

    # 按本地头在文件中的物理顺序处理（不是 central directory 顺序 ——
    # 两者可能不一致，但本项目 AGP 生成的是一致的；稳妥起见按物理排序）
    order = sorted(range(len(entries)), key=lambda i: entries[i]['local_offset'])

    for idx in order:
        e = entries[idx]
        lo = e['local_offset']
        l_name_len = struct.unpack('<H', data[lo + 26:lo + 28])[0]
        l_extra_len = struct.unpack('<H', data[lo + 28:lo + 30])[0]
        header = bytearray(data[lo:lo + 30])
        name_bytes = data[lo + 30:lo + 30 + l_name_len]
        extra_bytes = bytearray(data[lo + 30 + l_name_len:lo + 30 + l_name_len + l_extra_len])
        payload = data[lo + 30 + l_name_len + l_extra_len:
                       lo + 30 + l_name_len + l_extra_len + e['comp_size']]

        cur_pos = len(out)
        # 文件数据将会落在 cur_pos + 30 + len(name) + len(extra_new)
        need_total_extra = l_extra_len
        if needs_align(e['name']):
            base = cur_pos + 30 + l_name_len
            target_mod = (base + need_total_extra) % PAGE
            delta = (PAGE - target_mod) % PAGE
            if delta > 0:
                # 4 字节对齐填充头（0x0000 标识 + 长度 0），剩余裸填充
                # 官方 zipalign 用的是这种「extra 内部 padding」方案
                need_total_extra = need_total_extra + delta

        # 改写本地头的 extra 长度字段
        struct.pack_into('<H', header, 28, need_total_extra)

        out += header
        out += name_bytes
        out += extra_bytes
        if need_total_extra > l_extra_len:
            pad = need_total_extra - l_extra_len
            # 用合法的 extra 结构填充：头 4 字节 (0x0000 id, 0x0000 len) + 剩余裸 0
            pad_bytes = bytearray(pad)
            if pad >= 4:
                pad_bytes[0] = 0
                pad_bytes[1] = 0
                pad_bytes[2] = 0
                pad_bytes[3] = 0
            out += pad_bytes
        out += payload
        new_offsets.append((idx, e['local_offset'], cur_pos))

        # 校验
        final_data_off = cur_pos + 30 + l_name_len + need_total_extra
        if needs_align(e['name']):
            assert final_data_off % PAGE == 0, \
                f"{e['name']} 对齐失败: {final_data_off} % {PAGE} = {final_data_off % PAGE}"

    # 记录旧→新偏移映射
    off_map = {old: new for (_, old, new) in new_offsets}

    # ---- 写 Central Directory ----
    cd_start_new = len(out)
    entries_sorted_by_cd = sorted(entries, key=lambda e: e['cd_pos'])
    for e in entries_sorted_by_cd:
        p = e['cd_pos']
        # 46 字节固定部分 + name + extra + comment
        fixed = bytearray(data[p:p + 46])
        name_b = data[p + 46:p + 46 + e['name_len']]
        extra_b = bytearray(data[p + 46 + e['name_len']:p + 46 + e['name_len'] + e['extra_len']])
        # 读 comment 长度
        comment_len = struct.unpack('<H', data[p + 32:p + 34])[0]
        comment_b = data[p + 46 + e['name_len'] + e['extra_len']:
                         p + 46 + e['name_len'] + e['extra_len'] + comment_len]

        # 找这个条目新的 extra 长度（跟本地头保持一致）
        new_lo = off_map[e['local_offset']]
        l_extra_len = struct.unpack('<H', out[new_lo + 28:new_lo + 30])[0]

        # CD 里 extra 长度字段在 offset 30
        struct.pack_into('<H', fixed, 30, l_extra_len)
        # CD 里 local header offset 字段在 offset 42
        struct.pack_into('<I', fixed, 42, new_lo)

        # CD 的 extra 也补到同样长度（内容用同样的 padding 规则）
        if l_extra_len > len(extra_b):
            extra_b += bytes(l_extra_len - len(extra_b))

        out += fixed
        out += name_b
        out += extra_b
        out += comment_b

    cd_end_new = len(out)
    cd_size_new = cd_end_new - cd_start_new

    # ---- 写 EOCD ----
    eocd_old = len(data) - 22
    for i in range(len(data) - 22, max(0, len(data) - 65557), -1):
        if data[i:i + 4] == b'PK\x05\x06':
            eocd_old = i
            break
    eocd = bytearray(data[eocd_old:])
    struct.pack_into('<I', eocd, 12, cd_size_new)
    struct.pack_into('<I', eocd, 16, cd_start_new)
    out += eocd

    return bytes(out)


def verify(data, label=''):
    """
    复查所有 .so 的**两层**对齐状态。

    ## ⚠️ 这里有个曾经踩过的坑

    上一轮我用 `zipfile.getinfo(name).extra` 来算数据偏移，得到
    `mod 16384 = 12226`，据此错误地宣布「APK 内存储对齐未完成」。

    **错在哪**：`getinfo().extra` 是 **Central Directory** 里的 extra，
    而文件数据的实际位置由 **Local File Header** 的 extra_len 决定。
    AGP 的 16KB 对齐 padding 只写在 Local Header（CD 里是 0），
    两者可以不同（官方 zipalign 就是这么做的）。

    → **必须读本地头，不能用 getinfo().extra。**
    """
    entries, eocd_pos, cd_size, cd_offset = read_zip_entries(data)
    print(f'  {label}')
    all_ok = True
    for e in entries:
        if not needs_align(e['name']):
            continue
        d_off = local_data_offset(data, e)
        ok = d_off % PAGE == 0
        all_ok = all_ok and ok
        mark = '✅' if ok else '❌'
        print(f'    {mark} {e["name"]:44} off={d_off:>12,}  mod={d_off % PAGE}')
    return all_ok


def report(apk_path):
    """
    完整体检：两层对齐一次报全（本工具的主要用途）。

    第一层读 APK 内 .so 的 ELF 段对齐，第二层读 zip 偏移。
    两层必须都过，16KB 设备上才走 mmap 快路径。
    """
    import tempfile
    import subprocess

    data = open(apk_path, 'rb').read()
    print(f'══ 16KB 兼容性体检 ══')
    print(f'文件: {apk_path}  ({len(data):,} bytes)\n')

    entries, _, _, _ = read_zip_entries(data)

    # 第二层
    print('【第二层】APK 内存储对齐（文件数据偏移 % 16384 == 0）')
    layer2_ok = True
    so_list = []
    for e in entries:
        if not needs_align(e['name']):
            continue
        d_off = local_data_offset(data, e)
        ok = d_off % PAGE == 0
        layer2_ok = layer2_ok and ok
        so_list.append((e['name'], e, d_off, ok))
        mark = '✅' if ok else '❌'
        print(f'  {mark} {e["name"]:44} off={d_off:>12,}  mod={d_off % PAGE}')

    # 第一层：解出 .so 读 ELF 段
    print(f'\n【第一层】ELF 段对齐（PT_LOAD 的 p_align == 0x4000）')
    layer1_ok = True
    tmpd = tempfile.mkdtemp()
    try:
        for name, e, d_off, _ in so_list:
            size = e['comp_size'] if e['method'] == 0 else e['comp_size']
            blob = data[d_off:d_off + size]
            fpath = os.path.join(tmpd, os.path.basename(name))
            open(fpath, 'wb').write(blob)
            try:
                out = subprocess.run(
                    ['readelf', '-lW', fpath],
                    capture_output=True, text=True, timeout=30).stdout
                aligns = set()
                for line in out.splitlines():
                    if ' LOAD ' in line:
                        aligns.add(line.split()[-1])
                ok = (aligns == {'0x4000'})
                layer1_ok = layer1_ok and ok
                mark = '✅' if ok else '❌'
                print(f'  {mark} {name:44} align={sorted(aligns)}')
            except FileNotFoundError:
                print('  ⚠️ 无 readelf，跳过第一层检查')
                return
    finally:
        import shutil
        shutil.rmtree(tmpd, ignore_errors=True)

    print()
    print(f'第一层（ELF 段）: {"✅ 全部通过" if layer1_ok else "❌ 有 4KB 段"}')
    print(f'第二层（APK 存储）: {"✅ 全部通过" if layer2_ok else "❌ 有未对齐条目"}')
    if layer1_ok and layer2_ok:
        print('\n🎉 16KB 页设备完全兼容（可走 mmap 快路径）')
    elif layer1_ok:
        print('\n⚠️ 段对齐 OK → 16KB 设备能加载，但不走 mmap 快路径（稍慢）')
    else:
        print('\n🔴 段对齐未过 → 16KB 设备上 dlopen 可能直接失败')


def main():
    args = [a for a in sys.argv[1:] if not a.startswith('--')]
    verify_only = '--verify-only' in sys.argv
    do_report = '--report' in sys.argv

    if not args:
        print('用法:')
        print('  python3 tools/zipalign_16k.py <apk> --report        # 两层对齐完整体检')
        print('  python3 tools/zipalign_16k.py <apk> --verify-only   # 只查第二层')
        print('  python3 tools/zipalign_16k.py <apk> [out.apk]       # 执行对齐')
        sys.exit(1)

    src = args[0]

    if do_report:
        report(src)
        return
    data = open(src, 'rb').read()

    print(f'输入: {src}  ({len(data):,} bytes)')
    print('--- 对齐前 ---')
    before_ok = verify(data, '当前状态')

    if verify_only:
        print('\n结论:', '✅ 已全部对齐' if before_ok else '❌ 需要对齐')
        sys.exit(0 if before_ok else 1)

    if before_ok:
        print('\n已经全部对齐，无需处理。')
        if len(args) > 1 and args[1] != src:
            open(args[1], 'wb').write(data)
            print(f'已复制到 {args[1]}')
        return

    entries, _, _, _ = read_zip_entries(data)
    new_data = apply_alignment(data, entries, compute_plan(data, entries))

    print(f'\n--- 对齐后 ---')
    after_ok = verify(new_data, '处理结果')
    print(f'\n大小: {len(data):,} → {len(new_data):,} (+{len(new_data) - len(data):,})')

    dst = args[1] if len(args) > 1 else src
    open(dst, 'wb').write(new_data)
    print(f'已写入: {dst}')

    if not after_ok:
        print('❌ 对齐失败')
        sys.exit(1)
    print('✅ 全部 .so 已按 16384 字节对齐')


if __name__ == '__main__':
    main()