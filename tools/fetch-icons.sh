#!/usr/bin/env bash
#
# 从 Google Material Symbols 官方仓库同步 Android Vector Drawable 图标。
#
# 官方仓库：https://github.com/google/material-design-icons
# 目录约定：symbols/android/<图标名>/materialsymbolsoutlined/<图标名>_24px.xml
# 许可证：Apache-2.0
#
# 官方文件需要三处适配才能进本项目：
#   1. 去掉 android:tint="?attr/colorControlNormal"
#      —— 本项目统一在运行时用 colorFilter 上色，drawable 自带的 tint 会盖掉它
#   2. @android:color/white → #FF000000
#      —— 官方靠 tint 变白；去掉 tint 后白色在浅色背景上不可见
#   3. 补 XML 声明（官方文件直接从 <vector> 开始）
#
# 用法：
#   tools/fetch-icons.sh            按 tools/icon-map.txt 全量同步
#   tools/fetch-icons.sh ic_close   只同步单个（参数是项目内的资源名，不带 .xml）
#
# 网络：默认走 gh-proxy.com 镜像。GitHub 直连可用时设
#   ICON_BASE=https://raw.githubusercontent.com/google/material-design-icons/master
#
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
MAP="$ROOT/tools/icon-map.txt"
OUT_DIR="$ROOT/app/src/main/res/drawable"
BASE="${ICON_BASE:-https://gh-proxy.com/https://raw.githubusercontent.com/google/material-design-icons/master}"

[ -f "$MAP" ] || { echo "找不到映射表：$MAP" >&2; exit 1; }
mkdir -p "$OUT_DIR"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

# 规范化：去 tint、改填充色、补 XML 声明
normalize() {
    local f="$1"
    # 去 tint（可能单行，也可能跟在别的属性后面）
    sed -i -E 's/[[:space:]]*android:tint="[^"]*"//g' "$f"
    sed -i 's|@android:color/white|#FF000000|g' "$f"
    if [ "$(head -c 5 "$f")" != "<?xml" ]; then
        printf '%s\n' '<?xml version="1.0" encoding="utf-8"?>' | cat - "$f" > "$TMP/decl" && mv "$TMP/decl" "$f"
    fi
    # 基本完整性校验
    grep -q '<vector' "$f" && grep -q 'pathData=' "$f" \
        || { echo "  ❌ 规范化后内容异常：$f" >&2; return 1; }
}

fetch_one() {
    local proj="$1" name="$2"
    local url="$BASE/symbols/android/$name/materialsymbolsoutlined/${name}_24px.xml"
    local tmpf="$TMP/$proj.xml"
    if ! curl -sfL --max-time 60 "$url" -o "$tmpf"; then
        echo "  ❌ $proj ← $name（下载失败，检查图标名是否存在）" >&2
        return 1
    fi
    normalize "$tmpf" || return 1
    cp "$tmpf" "$OUT_DIR/$proj.xml"
    echo "  ✅ $proj ← $name"
}

main() {
    local only="${1:-}"
    local ok=0 fail=0
    while read -r proj name; do
        # 跳过空行与注释
        case "$proj" in ''|'#'*) continue ;; esac
        [ -n "$only" ] && [ "$proj" != "$only" ] && continue
        if fetch_one "$proj" "$name"; then ok=$((ok+1)); else fail=$((fail+1)); fi
    done < "$MAP"
    echo "完成：成功 $ok，失败 $fail"
    [ "$fail" -eq 0 ] || exit 1
}

main "${1:-}"
