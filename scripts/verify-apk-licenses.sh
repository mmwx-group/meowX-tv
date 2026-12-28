#!/usr/bin/env bash
# 从 TV 仓库根目录运行，逐项核对 app/build.gradle.kts 打包的正式许可。
set -euo pipefail
apk=${1:?请指定 TV APK}
expected=0

check_license() {
    local name=$1 source=$2
    if [[ ! -s "$source" ]] || ! unzip -p "$apk" "assets/licenses/$name" | cmp -s "$source" -; then
        echo "许可缺失或内容与源码不符：$name" >&2
        exit 1
    fi
    expected=$((expected + 1))
}

check_license LICENSE LICENSE
check_license NOTICE.md NOTICE.md
check_license core-NOTICE.md core/NOTICE.md
check_license core-THIRD_PARTY_LICENSES.txt core/THIRD_PARTY_LICENSES.txt
for src in core/chromium-net/LICENSE core/chromium-net/licenses/*.txt; do
    check_license "${src#core/}" "$src"
done

# 正式包不能混入本地联调的 core-SOURCE.txt 或重复文件。
actual=$(unzip -Z1 "$apk" 'assets/licenses/*' | grep -cv '/$')
[[ "$actual" = "$expected" ]] || { echo "许可数量不符，应有 $expected 份，实际 $actual 份" >&2; exit 1; }
echo "已核对 $actual 份许可"
