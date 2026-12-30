# NOTICE

MeowX TV（安卓电视版）以 GNU General Public License v3.0 发布，完整许可证见 `LICENSE`。

源码：<https://github.com/mmwx-group/meowX-tv>，内核 <https://github.com/mmwx-group/meowX-rust-core/tree/7eb3710b2f80304912bd72a4a666aaf79881a691>（子模块 `core/`）。如包内有 `assets/licenses/core-SOURCE.txt`，请按该文件获取本地联调内核的准确版本。

## 内核

内核 meowX-rust-core 同样以 GPL-3.0 发布。它随附和链接的第三方代码（BoringSSL、Chromium 网络栈的 Rust 移植、smoltcp、hickory-dns 等）的版权声明与许可证正文，见内核仓库的 `NOTICE.md` 与 `THIRD_PARTY_LICENSES.txt`；安装包里是 `assets/licenses/` 下的 `core-NOTICE.md` 与 `core-THIRD_PARTY_LICENSES.txt`。naive 出站使用的 Chromium 网络栈及其依赖的许可正文在 `assets/licenses/chromium-net/`。

## 地理库

`app/src/main/assets/geo` 取自 **MetaCubeX/meta-rules-dat**（<https://github.com/MetaCubeX/meta-rules-dat>，GPL-3.0）：

- `GeoSite.dat` 即其中的 `geosite.dat`，以 v2fly/domain-list-community（MIT）为基础；
- `geoip.metadb` 即其中的 `geoip.metadb`；
- `ASN.mmdb` 即其中的 `GeoLite2-ASN.mmdb`，是 MaxMind 的 GeoLite2 数据，按 GeoLite2 的许可分发：This product includes GeoLite2 data created by MaxMind, available from <https://www.maxmind.com>.

## 旗帜图

`app/src/main/assets/flags` 由 `tools/flags.swift` 从 **Twemoji**（<https://github.com/jdecked/twemoji>）生成，图形按 CC-BY 4.0（<https://creativecommons.org/licenses/by/4.0/>）使用，只改了尺寸与格式。Copyright © Twitter, Inc. and other contributors.
