#!/usr/bin/env python3
"""
Builds the portable Linux One-Click Installer & Activator bundle (.tar.gz)
with authentic POSIX +x executable permissions (0755) even when built on Windows.
"""

from __future__ import annotations

import io
import os
import sys
import tarfile
import time
from pathlib import Path

VERSION = "v1.4.0"
ROOT = Path(__file__).resolve().parent.parent
REL_APK = ROOT / "release" / f"CallScreenRecorder-{VERSION}-release.apk"
SHIZUKU_APK = ROOT / "app" / "src" / "main" / "assets" / "shizuku.apk"
LINUX_ADB = ROOT / ".toolchain" / "platform-tools-linux" / "platform-tools" / "adb"
SCRIPT_SRC = ROOT / "scripts" / "linux-activator.sh"
BUNDLE_DIR_NAME = f"CallScreenRecorder-{VERSION}-Linux一键安装激活包"
OUT_TAR_GZ = ROOT / "release" / f"{BUNDLE_DIR_NAME}.tar.gz"


def add_bytes(tar: tarfile.TarFile, arcname: str, data: bytes, mode: int = 0o644) -> None:
    info = tarfile.TarInfo(name=arcname)
    info.size = len(data)
    info.mtime = int(time.time())
    info.mode = mode
    tar.addfile(info, io.BytesIO(data))


def add_file(tar: tarfile.TarFile, src: Path, arcname: str, mode: int = 0o644) -> None:
    data = src.read_bytes()
    add_bytes(tar, arcname, data, mode=mode)


def main() -> int:
    if not REL_APK.exists():
        print(f"[错误] 未找到 {REL_APK}，请先编译 Release APK", file=sys.stderr)
        return 1

    OUT_TAR_GZ.parent.mkdir(parents=True, exist_ok=True)
    if OUT_TAR_GZ.exists():
        OUT_TAR_GZ.unlink()

    # Enforce strict LF for the shell script
    script_text = SCRIPT_SRC.read_text(encoding="utf-8").replace("\r\n", "\n")

    readme_text = (
        f"通话录屏助手 {VERSION} - Linux 绿色一键安装与防掉线激活包\n"
        "==============================================================\n\n"
        "1. 解压压缩包：\n"
        f"   tar -xzf CallScreenRecorder-{VERSION}-Linux一键安装激活包.tar.gz\n"
        f"   cd {BUNDLE_DIR_NAME}\n\n"
        "2. 手机开启开发者选项中的「USB 调试」；华为/荣耀手机请同时开启「“仅充电”模式下允许 ADB 调试」。\n"
        "3. 确保手机和电脑连接在同一个 Wi-Fi 下，用数据线连接电脑并将 USB 选为「仅充电」。\n"
        "4. 在终端执行：\n"
        "   ./一键安装并激活.sh\n"
        "   - 首次使用选 [1]：自动装好两个 App 并完成防拔线掉线激活；\n"
        "   - 以后手机重启选 [2]：几秒钟重新激活 Shizuku；\n"
        "   - 若未连同一 Wi-Fi 可选 [3] 直接通过 USB 激活。\n\n"
        "说明：本包已内置官方 Linux x86_64 adb；若您在 ARM64 Linux（如树莓派/ARM 笔记本）运行，\n"
        "脚本会自动回退调用系统已安装的 adb（如 `sudo apt install adb`）。\n"
    )

    with tarfile.open(OUT_TAR_GZ, "w:gz") as tar:
        add_bytes(tar, f"{BUNDLE_DIR_NAME}/一键安装并激活.sh", script_text.encode("utf-8"), mode=0o755)
        add_bytes(tar, f"{BUNDLE_DIR_NAME}/使用说明.txt", readme_text.encode("utf-8"), mode=0o644)
        add_file(tar, REL_APK, f"{BUNDLE_DIR_NAME}/bin/CallScreenRecorder.apk", mode=0o644)
        if SHIZUKU_APK.exists():
            add_file(tar, SHIZUKU_APK, f"{BUNDLE_DIR_NAME}/bin/shizuku.apk", mode=0o644)
        if LINUX_ADB.exists():
            add_file(tar, LINUX_ADB, f"{BUNDLE_DIR_NAME}/bin/adb", mode=0o755)
            print(f"[信息] 已打包官方 Linux x86_64 adb ({LINUX_ADB.stat().st_size} bytes)")
        else:
            print("[提示] 未找到 .toolchain/platform-tools-linux/.../adb，Linux 包将使用系统 adb")

    print(f"[完成] Linux 绿色便携一键包已生成：{OUT_TAR_GZ}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
