#!/usr/bin/env python3
"""RMOP (com.penm00.oneclick) KSU2 载荷容器：校验 + 解密复现脚本。

用法:
  python3 ksu2_unpack.py <libguard.so> <f.bin> <signer_cert_sha256_hex> <out.bin>

signer_cert_sha256_hex 是 APK 签名证书 DER 的 SHA-256（本包为
1614211d7979dd4aafb750fd955ed37f6e0e9d7f0fccd88375d9fa99cd4eda54，
可用 androguard / apksigner 从 APK 提取）。
纯标准库实现（hashlib + hmac），不依赖 androguard。
"""
import hashlib, hmac, struct, sys

def rotl(x, n):
    return ((x << n) | (x >> (32 - n))) & 0xffffffff

def qr(st, a, b, c, d):
    st[a] = (st[a] + st[b]) & 0xffffffff; st[d] ^= st[a]; st[d] = rotl(st[d], 16)
    st[c] = (st[c] + st[d]) & 0xffffffff; st[b] ^= st[c]; st[b] = rotl(st[b], 12)
    st[a] = (st[a] + st[b]) & 0xffffffff; st[d] ^= st[a]; st[d] = rotl(st[d], 8)
    st[c] = (st[c] + st[d]) & 0xffffffff; st[b] ^= st[c]; st[b] = rotl(st[b], 7)

def chacha_block(key, counter, nonce12):
    st = ([0x61707865, 0x3320646e, 0x79622d32, 0x6b206574]
          + list(struct.unpack("<8I", key)) + [counter]
          + list(struct.unpack("<3I", nonce12)))
    w = st[:]
    for _ in range(10):
        qr(w, 0, 4, 8, 12); qr(w, 1, 5, 9, 13); qr(w, 2, 6, 10, 14); qr(w, 3, 7, 11, 15)
        qr(w, 0, 5, 10, 15); qr(w, 1, 6, 11, 12); qr(w, 2, 7, 8, 13); qr(w, 3, 4, 9, 14)
    return b"".join(((w[i] + st[i]) & 0xffffffff).to_bytes(4, "little") for i in range(16))

def main():
    guard, blob_path, cert_hex, out_path = sys.argv[1:5]
    so = open(guard, "rb").read()
    # libguard.so 文件偏移 == vaddr(.rodata 起 0x310)；两段 16 字节常量
    const_a = so[0x630:0x640]
    const_b = so[0x640:0x650]
    sig = bytes.fromhex(cert_hex)

    blob = open(blob_path, "rb").read()
    assert blob[:4] == b"KSU2", "magic 不符"
    flag = blob[4]
    bind = blob[5:37]
    nonce = blob[37:49]
    blen = struct.unpack("<I", blob[49:53])[0]
    tag = blob[53:85]
    body = blob[85:85 + blen]
    assert len(body) == blen and len(blob) == 85 + blen, "长度不符"

    if flag & 1 == 0:
        assert bind == b"\0" * 32, "非绑定包 bind 应为全 0"
    else:
        # flag bit1 选择 android_id 或序列号，bind 非 0 时与设备标识比对（本包 flag=0）
        print("flag=%d（设备绑定包）bind=%s" % (flag, bind.hex()))

    h1 = hashlib.sha256(const_a + sig + const_b + b"blob-v2" + bind).digest()
    h2 = hashlib.sha256(h1 + b"mac").digest()
    calc = hmac.new(h2, blob[:53] + body, hashlib.sha256).digest()
    print("h1 =", h1.hex())
    print("h2 =", h2.hex())
    print("tag 计算 =", calc.hex())
    print("tag 实际 =", tag.hex())
    print("TAG", "MATCH" if calc == tag else "MISMATCH")

    out = bytearray()
    ctr = 1
    for i in range(0, len(body), 64):
        ks = chacha_block(h1, ctr, nonce); ctr += 1
        out += bytes(a ^ b for a, b in zip(body[i:i+64], ks))
    open(out_path, "wb").write(out)
    print("解密输出:", out_path, len(out), "字节", "head=", out[:16])

if __name__ == "__main__":
    main()
