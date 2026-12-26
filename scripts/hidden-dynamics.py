#!/usr/bin/env python3
"""找出 UP 主当天的隐藏动态，作验收样本：匿名请求，只改客户端身份做对照。

用法: hidden-dynamics.py <UP主 mid> [mid...]
只看空间动态第一页。有隐藏动态时退出码 0，没有时 1，参数错误或请求失败时 2。
"""
import base64
import gzip
import re
import secrets
import subprocess
import sys
import tempfile
from pathlib import Path

INTL, SPOOFED = "android_i", "android"
SERVICE = "bilibili.app.dynamic.v2.Dynamic/"
# 宿主 6.11.0 的 versionName 和 versionCode
VERSION, BUILD = "6.11.0", 9240200
BUVID = "XU" + secrets.token_hex(18)[:35].upper()
REJECTED = "源动态已被驳回"
# DynSpace 会随机返回空列表而状态码仍为 0，空结果要重试
EMPTY_RETRIES = 12


class RequestError(Exception):
    pass


def varint(n):
    out = bytearray()
    while n >= 0x80:
        out.append(n & 0x7F | 0x80)
        n >>= 7
    out.append(n)
    return bytes(out)


def num(field, value):
    return varint(field << 3) + varint(value)


def text(field, value):
    raw = value.encode()
    return varint(field << 3 | 2) + varint(len(raw)) + raw


def read_varint(buf, pos):
    result = shift = 0
    while True:
        byte = buf[pos]
        pos += 1
        result |= (byte & 0x7F) << shift
        shift += 7
        if byte < 0x80:
            return result, pos


def fields(buf):
    """protobuf 消息的顶层字段：(字段号, int 或 bytes)"""
    pos = 0
    while pos < len(buf):
        tag, pos = read_varint(buf, pos)
        kind = tag & 7
        if kind == 0:
            value, pos = read_varint(buf, pos)
        else:
            if kind == 2:
                size, pos = read_varint(buf, pos)
            elif kind in (1, 5):
                size = 8 if kind == 1 else 4
            else:
                raise ValueError(f"无法解析的 wire type {kind}")
            value, pos = buf[pos:pos + size], pos + size
        yield tag >> 3, value


def first(buf, field):
    return next((v for f, v in fields(buf) if f == field), b"")


def call(method, body, mobi_app):
    """返回 (bili-status-code, 响应消息)"""
    device = (num(1, 14) + num(2, BUILD) + text(3, BUVID) + text(4, mobi_app) + text(5, "android")
              + text(7, "pink_overseas") + text(10, "16") + text(13, VERSION))
    metadata = text(2, mobi_app) + num(4, BUILD) + text(5, "pink_overseas") + text(6, BUVID) + text(7, "android")
    with tempfile.TemporaryDirectory() as tmp:
        request, headers, reply = (Path(tmp, name) for name in ("request", "headers", "reply"))
        request.write_bytes(b"\0" + len(body).to_bytes(4, "big") + body)
        result = subprocess.run(
            ["curl", "-sS", "--http2", "-m", "20", "-D", headers, "-o", reply,
             "https://app.bilibili.com/" + SERVICE + method,
             "-H", "content-type: application/grpc", "-H", "te: trailers",
             "-H", "grpc-accept-encoding: identity,gzip",
             "-H", f"user-agent: Dalvik/2.1.0 (Linux; U; Android 16) {VERSION} os/android mobi_app/{mobi_app} build/{BUILD}",
             "-H", "x-bili-device-bin: " + base64.b64encode(device).decode().rstrip("="),
             "-H", "x-bili-metadata-bin: " + base64.b64encode(metadata).decode().rstrip("="),
             "--data-binary", f"@{request}"],
            capture_output=True, text=True)
        if result.returncode:
            raise RequestError(f"{method}: {result.stderr.strip()}")
        status = re.search(r"(?im)^bili-status-code: *(-?\d+)", headers.read_text())
        if not status:
            raise RequestError(f"{method}: 响应里没有 bili-status-code：{headers.read_text().splitlines()[:1]}")
        raw = reply.read_bytes() if reply.exists() else b""
    message = raw[5:]
    return int(status[1]), gzip.decompress(message) if raw[:1] == b"\1" else message


def space(mid, mobi_app):
    """空间动态第一页：{动态 id: DynamicItem}"""
    body = num(1, mid) + num(3, 8) + num(4, 1) + text(5, "space")
    for _ in range(EMPTY_RETRIES):
        status, reply = call("DynSpace", body, mobi_app)
        if status:
            raise RequestError(f"DynSpace {mobi_app}: bili-status-code {status}")
        # DynSpaceRsp.list = 1，DynamicItem.extend = 4，Extend.dyn_id_str = 1
        items = {first(first(item, 4), 1).decode(): item for f, item in fields(reply) if f == 1}
        if items:
            return items
    raise RequestError(f"DynSpace {mobi_app}: 连续 {EMPTY_RETRIES} 次返回空列表")


def hidden_reason(dynamic_id):
    """该动态只在国际版身份下看不到时返回原因，否则返回 None"""
    body = text(2, dynamic_id) + num(8, 8)
    if call("DynDetail", body, SPOOFED)[0]:
        return None
    status, reply = call("DynDetail", body, INTL)
    if status:
        return f"打不开（{status}）"
    return "源动态显示已被驳回" if REJECTED in reply.decode(errors="ignore") else None


def main(mids):
    found = False
    for mid in mids:
        intl, spoofed = space(mid, INTL), space(mid, SPOOFED)
        print(f"# {mid}：{INTL} {len(intl)} 条，{SPOOFED} {len(spoofed)} 条")
        for dynamic_id, item in spoofed.items():
            if dynamic_id in intl and REJECTED not in intl[dynamic_id].decode(errors="ignore"):
                continue
            reason = hidden_reason(dynamic_id)
            if not reason:
                continue
            found = True
            # Extend.orig_desc = 6，其中 Description.text = 1
            title = first(first(first(item, 4), 6), 1).decode(errors="replace")
            bvid = re.search(rb"BV1[0-9A-Za-z]{9}", item)
            print(dynamic_id, bvid[0].decode() if bvid else "-", reason, title, sep="\t")
    return 0 if found else 1


if __name__ == "__main__":
    if len(sys.argv) < 2 or not all(arg.isdigit() for arg in sys.argv[1:]):
        print(__doc__, file=sys.stderr)
        sys.exit(2)
    try:
        sys.exit(main([int(arg) for arg in sys.argv[1:]]))
    except RequestError as error:
        print(error, file=sys.stderr)
        sys.exit(2)
