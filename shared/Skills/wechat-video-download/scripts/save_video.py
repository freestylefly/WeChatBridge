#!/usr/bin/env python3
"""下载微信视频号分享链接（weixin.qq.com/sph/xxx）为可播放 mp4。

解析链参考 GitHub codersjj/sph-downloader：sph 短链 → content_id（id##1）
→ sph.miuistore.com /sph/public/quick（需 enc.js 本地 AlgoSign 签名）
→ 返回加密视频流地址 + base64 XOR 密钥 → 下载并把文件头部按密钥 XOR 还原。
依赖：node（生成签名）、ffprobe（可选，用于完整性校验）。
"""
import argparse
import base64
import datetime
import json
import pathlib
import re
import subprocess
import sys
import urllib.error
import urllib.parse
import urllib.request

SIGN_MJS = pathlib.Path(__file__).resolve().parent / "sign.mjs"
API = "https://sph.miuistore.com/sph/public/quick"
UA = ("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 "
      "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
# Leave generous headroom under the 255-byte filename ceiling on macOS/Linux
# (for ".mp4.part" or collision suffixes) and Windows path limits.
MAX_STEM_BYTES = 180


def content_id(url: str) -> str:
    m = re.search(r"/sph/([A-Za-z0-9_-]+)", url) or re.search(r"[?&]id=([A-Za-z0-9_-]+)", url)
    if not m:
        sys.exit(f"无法识别的链接：{url}")
    return m.group(1) + "##1"


def safe_filename_stem(raw_title: str | None, fallback: str, max_bytes: int = MAX_STEM_BYTES) -> str:
    """Sanitize a video title and truncate strictly by UTF-8 byte length."""
    cleaned = re.sub(r'[\\/:*?"<>|\r\n\t]+', "_", (raw_title or "").strip())
    cleaned = re.sub(r"\s+", " ", cleaned).strip(" ._")
    if not cleaned:
        cleaned = re.sub(r"[^A-Za-z0-9_-]+", "_", fallback).strip(" ._") or "wechat_video"
    encoded = cleaned.encode("utf-8")
    if len(encoded) <= max_bytes:
        return cleaned
    # Decode with 'ignore' to avoid splitting a multi-byte UTF-8 character.
    truncated = encoded[:max_bytes].decode("utf-8", errors="ignore").rstrip(" ._")
    return truncated or (re.sub(r"[^A-Za-z0-9_-]+", "_", fallback).strip(" ._") or "wechat_video")


def meta_path_for(outdir: pathlib.Path, cid: str) -> pathlib.Path:
    cid_safe = re.sub(r"[^A-Za-z0-9_-]+", "_", cid).strip("_") or "video"
    return outdir / f"{cid_safe}.meta.json"


def save_metadata(path: pathlib.Path, cid: str, source_url: str, info: dict) -> None:
    payload = {
        "cid": cid,
        "source_url": source_url,
        "resolved_at": datetime.datetime.now(datetime.timezone.utc).isoformat(),
        "url": info.get("url"),
        "_data": info.get("_data") or "",
        "media": info.get("media") or {},
    }
    tmp = path.with_suffix(".json.tmp")
    tmp.write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")
    tmp.replace(path)


def load_cached_metadata(path: pathlib.Path) -> dict | None:
    if not path.is_file():
        return None
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
        if isinstance(data, dict) and data.get("url"):
            return data
    except (OSError, json.JSONDecodeError):
        return None
    return None


def make_sign(cid: str) -> str:
    r = subprocess.run(["node", str(SIGN_MJS), cid], capture_output=True, text=True)
    if r.returncode != 0:
        sys.exit("签名失败：" + r.stderr.strip())
    return r.stdout.strip()


def resolve(cid: str) -> dict:
    q = urllib.parse.urlencode({"id": cid, "sign": make_sign(cid), "_from": "", "title": ""})
    req = urllib.request.Request(f"{API}?{q}", headers={"User-Agent": UA,
                                                       "Referer": "https://sph.miuistore.com/"})
    data = json.loads(urllib.request.urlopen(req, timeout=30).read())
    if data.get("error") != 0 or not data.get("url"):
        sys.exit(f"解析失败：{data.get('message') or data}")
    return data


def download(url: str, key: bytes, out: pathlib.Path) -> int:
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    resp = urllib.request.urlopen(req, timeout=60)
    part = out.with_name(out.name + ".part")
    written = 0
    try:
        with open(part, "wb") as f:
            while chunk := resp.read(1 << 16):
                if written < len(key):
                    n = min(len(key) - written, len(chunk))
                    chunk = bytes(b ^ key[written + i] for i, b in enumerate(chunk[:n])) + chunk[n:]
                f.write(chunk)
                written += len(chunk)
                print(f"\r下载中 {written / 1048576:.1f} MB", end="", flush=True)
        print()
        part.replace(out)
    except BaseException:
        try:
            part.unlink(missing_ok=True)
        except OSError:
            pass
        raise
    return written


def verify(path: pathlib.Path) -> None:
    try:
        r = subprocess.run(["ffprobe", "-v", "error", "-show_entries",
                            "format=duration", "-of", "csv=p=0", str(path)],
                           capture_output=True, text=True)
        print(f"ffprobe 时长: {r.stdout.strip() or '未知'}s" if r.returncode == 0
              else "ffprobe 校验失败：" + r.stderr.strip())
    except FileNotFoundError:
        pass


def parse_args(argv: list[str]) -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description="下载微信视频号分享链接（weixin.qq.com/sph/xxx）为可播放 mp4。"
    )
    parser.add_argument("url", help="视频号分享链接")
    parser.add_argument(
        "outdir",
        nargs="?",
        default=str(pathlib.Path.home() / "Downloads"),
        help="输出目录（默认 ~/Downloads）",
    )
    parser.add_argument(
        "--refresh",
        action="store_true",
        help="忽略本地 .meta.json 缓存，强制重新请求解析接口",
    )
    return parser.parse_args(argv)


def main(argv: list[str] | None = None) -> None:
    args = parse_args(sys.argv[1:] if argv is None else argv)
    outdir = pathlib.Path(args.outdir)
    outdir.mkdir(parents=True, exist_ok=True)
    cid = content_id(args.url)
    meta_file = meta_path_for(outdir, cid)

    cached = None if args.refresh else load_cached_metadata(meta_file)
    if cached is not None:
        info = cached
        print(f"命中本地解析缓存，跳过重解析：{meta_file}")
    else:
        info = resolve(cid)
        save_metadata(meta_file, cid, args.url, info)
        print(f"已保存元数据缓存：{meta_file}")

    stem = safe_filename_stem((info.get("media") or {}).get("title"), cid)
    out = outdir / f"{stem}.mp4"
    key = base64.b64decode(info.get("_data") or "")
    try:
        size = download(info["url"], key, out)
    except urllib.error.HTTPError as err:
        if cached is not None and err.code in (403, 404, 410):
            print(f"缓存直链已失效（HTTP {err.code}），重新解析中...")
            info = resolve(cid)
            save_metadata(meta_file, cid, args.url, info)
            stem = safe_filename_stem((info.get("media") or {}).get("title"), cid)
            out = outdir / f"{stem}.mp4"
            key = base64.b64decode(info.get("_data") or "")
            size = download(info["url"], key, out)
        else:
            raise
    print(f"已保存: {out} ({size / 1048576:.2f} MB)")
    verify(out)


if __name__ == "__main__":
    main()
