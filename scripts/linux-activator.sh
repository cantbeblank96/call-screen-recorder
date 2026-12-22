#!/usr/bin/env bash
set -u

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
APP_APK="$SCRIPT_DIR/bin/CallScreenRecorder.apk"
SHIZUKU_APK="$SCRIPT_DIR/bin/shizuku.apk"
BUNDLED_ADB="$SCRIPT_DIR/bin/adb"

export ADB_LIBUSB=1

# Prefer bundled x86_64 adb if executable on this host; otherwise fall back to system adb (e.g. ARM64 Linux)
ADB=""
if [[ -x "$BUNDLED_ADB" ]] && "$BUNDLED_ADB" version >/dev/null 2>&1; then
    ADB="$BUNDLED_ADB"
elif command -v adb >/dev/null 2>&1; then
    ADB="$(command -v adb)"
else
    echo "============================================================"
    echo "  [错误] 未检测到可用的 adb 工具"
    echo "============================================================"
    echo "当前系统架构：$(uname -m)"
    echo "若为 ARM64/非 x86_64 Linux，请先安装系统 adb 后重新运行本脚本："
    echo "  Debian/Ubuntu : sudo apt update && sudo apt install -y adb"
    echo "  Fedora/RHEL   : sudo dnf install -y android-tools"
    echo "  Arch/Manjaro  : sudo pacman -S android-tools"
    exit 1
fi

pause_prompt() {
    read -r -p "${1:-按回车键继续...}" _
}

check_device() {
    echo
    echo "[检查] 正在检测已连接的安卓手机..."
    "$ADB" start-server >/dev/null 2>&1 || true
    "$ADB" devices
    echo
    echo "若手机弹出「允许 USB 调试吗？」，请勾选「始终允许」并点确定。"
    echo "若列表显示 unauthorized 或 no permissions，请检查 udev 规则或尝试用 sudo 运行本脚本。"
    pause_prompt "确认列表出现 device 后，按回车键继续..."

    local count
    count="$("$ADB" devices | awk 'NR>1 && $2=="device" {c++} END {print c+0}')"
    if [[ "$count" -lt 1 ]]; then
        echo "[错误] 未检测到处于 device 状态的手机，请检查数据线与 USB 调试开关。"
        return 1
    fi
    return 0
}

install_apks() {
    echo
    echo "[1/2] 正在安装「通话录屏助手」..."
    if ! "$ADB" install -r "$APP_APK"; then
        echo "[错误] 通话录屏助手安装失败，请检查手机是否开启「USB 安装」权限。"
        return 1
    fi
    if [[ -f "$SHIZUKU_APK" ]]; then
        echo
        echo "[2/2] 正在安装官方 Shizuku 辅助组件..."
        if ! "$ADB" install -r "$SHIZUKU_APK"; then
            echo "[警告] Shizuku 安装失败（若手机已安装更高版本可忽略）。"
        fi
    fi
    return 0
}

start_shizuku_on_target() {
    local target_flag=("$@")
    echo
    echo "[启动] 正在启动 Shizuku 服务..."
    "$ADB" "${target_flag[@]}" shell am start -n moe.shizuku.privileged.api/moe.shizuku.manager.MainActivity >/dev/null 2>&1 || true
    sleep 1

    local pkg_path pkg_dir shizuku_bin
    pkg_path="$("$ADB" "${target_flag[@]}" shell pm path moe.shizuku.privileged.api 2>/dev/null | head -n 1 | tr -d '\r' | sed 's/^package://')"
    pkg_dir="${pkg_path%/base.apk}"
    shizuku_bin=""
    if [[ -n "$pkg_dir" ]]; then
        shizuku_bin="$("$ADB" "${target_flag[@]}" shell "find '$pkg_dir' -name 'libshizuku.so' 2>/dev/null | head -n 1" | tr -d '\r')"
    fi

    if [[ -n "$shizuku_bin" ]]; then
        "$ADB" "${target_flag[@]}" shell "$shizuku_bin"
    else
        "$ADB" "${target_flag[@]}" shell "sh /sdcard/Android/data/moe.shizuku.privileged.api/start.sh"
    fi

    echo
    echo "[完成] 正在打开「通话录屏助手」..."
    "$ADB" "${target_flag[@]}" shell am start -n com.callrecorder.screen/.MainActivity >/dev/null 2>&1 || true
    echo
    echo "============================================================"
    echo "  ✅ 激活完成！请回到手机「通话录屏助手」确认 Shizuku 就绪。"
    echo "  💡 华为/荣耀贴士：若拔线后 Shizuku 意外停止，无需重连电脑！"
    echo "     只要手机未重启，直接打开 Shizuku 点界面的「5555」选项即可一键拉起。"
    echo "============================================================"
}

activate_wifi_cable_free() {
    local brand model phone_ip wifi_choice
    brand="$("$ADB" shell getprop ro.product.manufacturer 2>/dev/null | tr -d '\r')"
    model="$("$ADB" shell getprop ro.product.model 2>/dev/null | tr -d '\r')"

    while true; do
        echo
        echo "[检测] 正在获取手机 Wi-Fi 局域网 IP..."
        phone_ip="$("$ADB" shell "ip addr show wlan0 2>/dev/null | grep 'inet '" | awk '{print $2}' | cut -d/ -f1 | head -n 1 | tr -d '\r')"

        if [[ -n "$phone_ip" ]]; then
            echo "✅ 已检测到手机局域网 IP：$phone_ip"
            "$ADB" tcpip 5555
            sleep 2
            echo
            echo "============================================================"
            echo "  ★ 关键防拔线掉线步骤（华为/荣耀必做）："
            echo "    请现在【拔掉手机的数据线】！"
            echo "    拔掉数据线后，按回车键通过 Wi-Fi 无线启动 Shizuku..."
            echo "============================================================"
            pause_prompt "已拔掉数据线后，按回车键继续..."

            "$ADB" connect "${phone_ip}:5555"
            sleep 1
            start_shizuku_on_target -s "${phone_ip}:5555"
            "$ADB" disconnect "${phone_ip}:5555" >/dev/null 2>&1 || true
            return 0
        fi

        if echo "$brand" | grep -qiE "huawei|honor"; then
            echo
            echo "============================================================"
            echo "  ⚠️ 重要提醒：检测到你是华为/荣耀手机（${brand} ${model}），"
            echo "     但手机当前尚未连接 Wi-Fi！"
            echo "     如果直接用 USB 启动，拔掉数据线后 Shizuku 会立即停止运行！"
            echo "============================================================"
            echo "  请先让手机连接与本电脑【同一个 Wi-Fi】，然后选择："
            echo "    [1] 我已连好 Wi-Fi，重新检测并走防拔线无线激活（强烈推荐）"
            echo "    [2] 暂不连 Wi-Fi，仍直接用 USB 激活（拔线后会停止）"
            read -r -p "请输入数字 [1/2] 后按回车: " wifi_choice
            if [[ "$wifi_choice" == "1" ]]; then
                continue
            fi
        else
            echo "[提示] 未检测到手机 wlan0 Wi-Fi IP，将改用当前 USB 直接激活。"
        fi

        start_shizuku_on_target
        return 0
    done
}

while true; do
    clear 2>/dev/null || true
    echo "============================================================"
    echo "  通话录屏助手 - Linux 绿色一键安装与防掉线激活工具"
    echo "  使用 ADB: $ADB"
    echo "============================================================"
    echo
    echo "【华为/荣耀手机防拔线停运必查项】"
    echo "  1. 开发者选项开启「USB 调试」与「“仅充电”模式下允许 ADB 调试」"
    echo "  2. 手机与电脑连接同一 Wi-Fi，插线时 USB 模式选「仅充电」"
    echo
    echo "请选择操作："
    echo "  [1] 首次使用：一键安装双 App + 无线防拔线激活 Shizuku（推荐）"
    echo "  [2] 手机重启后：仅快速重新激活 Shizuku（防拔线模式，约 5 秒）"
    echo "  [3] 直接通过 USB 激活 Shizuku（无需同一 Wi-Fi）"
    echo "  [0] 退出"
    echo
    read -r -p "请输入数字 [1/2/3/0] 后按回车: " choice

    case "$choice" in
        1)
            if check_device && install_apks; then
                activate_wifi_cable_free
            fi
            pause_prompt "按回车键返回主菜单..."
            ;;
        2)
            if check_device; then
                activate_wifi_cable_free
            fi
            pause_prompt "按回车键返回主菜单..."
            ;;
        3)
            if check_device; then
                start_shizuku_on_target
            fi
            pause_prompt "按回车键返回主菜单..."
            ;;
        0)
            exit 0
            ;;
        *)
            echo "无效选项，请重新输入。"
            sleep 1
            ;;
    esac
done
