#!/usr/bin/env python3
"""patch-credpunch.py — 把 RMOP Find X3 原版 credpunch 的 K40 适配补丁打上。

用法:
    python3 patch-credpunch.py <original_credpunch> <out_credpunch>

背景:
  RMOP-FindX3-32715-v1.10.apk 载荷里的 credpunch 收尾清理 phase 把
  task->pi_blocked_on 的偏移硬编码为 Find X3 的 0x8e8。K40 的
  task_struct.pi_blocked_on 是 0x8d8，直接跑会清错字段。只需改两条
  AArch64 指令（文件偏移 0x1ec8c / 0x1ec90）:

      mov w9, #0x8e8   编码 0x52811d09  ->  mov w9, #0x8d8   编码 0x52811b09
      mov w1, #0x8e8   编码 0x52811d01  ->  mov w1, #0x8d8   编码 0x52811b01

  补丁后的 K40 版 credpunch 大小 2,273,144 字节，md5:
      1c34a3e8dd7e4dc647a83585824ef502

说明:
  - 原版 credpunch 不随本仓库分发（第三方专有二进制）。请自行从
    RMOP-FindX3-32715-v1.10.apk 解包获得（可参考 payload/ksu2_unpack.py）。
  - 本脚本也会在输入已是 K40 版（目标指令已在）时提示并原样输出。
  - 找不到唯一匹配的指令位置时报错退出（可能不是该版本的 Find X3 credpunch）。
"""
import hashlib
import os
import struct
import sys

OLD_A = 0x52811d09  # mov w9, #0x8e8
OLD_B = 0x52811d01  # mov w1, #0x8e8
NEW_A = 0x52811b09  # mov w9, #0x8d8
NEW_B = 0x52811b01  # mov w1, #0x8d8

EXPECTED_OFF_A = 0x1ec8c
EXPECTED_OFF_B = 0x1ec90
EXPECTED_MD5 = "1c34a3e8dd7e4dc647a83585824ef502"


def find_all(data: bytes, insn: int):
    pat = struct.pack("<I", insn)
    out = []
    i = data.find(pat)
    while i != -1:
        out.append(i)
        i = data.find(pat, i + 1)
    return out


def main() -> int:
    if len(sys.argv) != 3 or sys.argv[1] in ("-h", "--help"):
        print(__doc__.strip())
        return 2 if len(sys.argv) != 3 else 0

    src, dst = sys.argv[1], sys.argv[2]
    try:
        with open(src, "rb") as f:
            data = bytearray(f.read())
    except OSError as e:
        print(f"error: cannot read {src}: {e}", file=sys.stderr)
        return 1

    old_a = find_all(data, OLD_A)
    old_b = find_all(data, OLD_B)
    new_a = find_all(data, NEW_A)
    new_b = find_all(data, NEW_B)

    print(f"input: {src} ({len(data)} bytes)")
    print(f"  0x{OLD_A:08x} at [{', '.join(hex(x) for x in old_a)}]")
    print(f"  0x{OLD_B:08x} at [{', '.join(hex(x) for x in old_b)}]")
    print(f"  0x{NEW_A:08x} at [{', '.join(hex(x) for x in new_a)}]")
    print(f"  0x{NEW_B:08x} at [{', '.join(hex(x) for x in new_b)}]")

    if len(new_a) == 1 and len(new_b) == 1 and not old_a and not old_b:
        print("input already patched for K40 (0x8d8 instructions present); copying as-is")
    elif len(old_a) == 1 and len(old_b) == 1 and not new_a and not new_b:
        if old_a[0] != EXPECTED_OFF_A or old_b[0] != EXPECTED_OFF_B:
            print(
                f"warning: instruction offsets 0x{old_a[0]:x}/0x{old_b[0]:x} differ from "
                f"expected 0x{EXPECTED_OFF_A:x}/0x{EXPECTED_OFF_B:x}; patching anyway",
                file=sys.stderr,
            )
        struct.pack_into("<I", data, old_a[0], NEW_A)
        struct.pack_into("<I", data, old_b[0], NEW_B)
        print(f"patched: 0x{old_a[0]:x} -> 0x{NEW_A:08x}, 0x{old_b[0]:x} -> 0x{NEW_B:08x}")
    else:
        print(
            "error: could not uniquely locate the two #0x8e8 instructions "
            f"(old_a={len(old_a)} old_b={len(old_b)} new_a={len(new_a)} new_b={len(new_b)}). "
            "Is this the RMOP-FindX3-32715-v1.10 credpunch?",
            file=sys.stderr,
        )
        return 1

    tmp = dst + ".tmp"
    with open(tmp, "wb") as f:
        f.write(data)
    os.chmod(tmp, 0o755)
    os.replace(tmp, dst)

    md5 = hashlib.md5(data).hexdigest()
    print(f"output: {dst} ({len(data)} bytes) md5={md5}")
    if md5 == EXPECTED_MD5:
        print(f"OK: md5 matches known K40 credpunch ({EXPECTED_MD5})")
    else:
        print(
            f"WARN: md5 differs from known K40 credpunch ({EXPECTED_MD5}); "
            "source binary may be from a different RMOP version",
            file=sys.stderr,
        )
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
