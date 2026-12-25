#!/usr/bin/env bash
# 一次性：给 GitHub Actions 配好打包要的密钥，然后触发第一次构建。要求 gh 已登录，且能管理下面两个仓库。
# 重复运行是安全的：已有的签名和部署密钥不会被换掉。
#
# 签名密钥存在 ~/.config/meowx/，请另外备份：丢了就再也发不了能覆盖安装的新版。
set -euo pipefail
umask 077
repo=mmwx-group/meowX-tv
core=mmwx-group/meowX-core-rs
store=$HOME/.config/meowx/android-tv-release.jks
props=${store%.jks}.properties
keytool=${JAVA_HOME:-/opt/homebrew/opt/openjdk@17}/bin/keytool
prop() { sed -n "s/^$1=//p" "$props"; }

if [ ! -e "$store" ]; then
    mkdir -p "$(dirname "$store")"
    PASS=$(openssl rand -hex 24)
    export PASS
    "$keytool" -genkeypair -keystore "$store" -storetype PKCS12 -storepass:env PASS -alias meowx-tv \
        -keyalg RSA -keysize 2048 -sigalg SHA256withRSA -validity 20000 -dname 'CN=MeowX TV, O=MeowX'
    printf 'storePassword=%s\nkeyAlias=meowx-tv\nkeyPassword=%s\n' "$PASS" "$PASS" >"$props"
    echo "新建签名密钥：$store"
fi
[ -s "$props" ] || { echo "有 $store 却没有 $props，不知道密码" >&2; exit 1; }
base64 <"$store" | gh secret set KEYSTORE -R "$repo"
prop keyAlias | tr -d '\n' | gh secret set KEY_ALIAS -R "$repo"
prop storePassword | tr -d '\n' | gh secret set STORE_PASSWORD -R "$repo"
prop keyPassword | tr -d '\n' | gh secret set KEY_PASSWORD -R "$repo"

# 内核是私有仓库：给它加一把只读的部署密钥，私钥只放进 Actions，本机不留
if ! gh secret list -R "$repo" | grep -q '^CORE_DEPLOY_KEY'; then
    tmp=$(mktemp -d)
    trap 'rm -rf "$tmp"' EXIT
    ssh-keygen -q -t ed25519 -N '' -C 'meowX-tv CI' -f "$tmp/key"
    gh repo deploy-key add "$tmp/key.pub" -R "$core" -t 'meowX-tv CI (read-only)'
    gh secret set CORE_DEPLOY_KEY -R "$repo" <"$tmp/key"
fi

gh workflow run build.yaml -R "$repo"
echo "已触发构建：https://github.com/$repo/actions"
