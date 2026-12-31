# MeowX TV（安卓电视 / 盒子）

MeowX 的安卓电视版：手机扫码登录、网页导入、多份配置、换节点、分应用代理、开机自动连接、App 内更新。

- 最低安卓 6（API 23），一个安装包同时带 `armeabi-v7a` 与 `arm64-v8a`
- 与手机和桌面端共用 [meowX-core-rs](https://github.com/mmwx-group/meowX-core-rs) 的 `main` 分支，当前固定到 [`eece42e6`](https://github.com/mmwx-group/meowX-core-rs/tree/eece42e6662af3cc884cb2269eae9ebf1bd74e98)（Rust，子模块 `core/`），跑在单独的 `:core` 进程
- 除内核外不引第三方库，包括 AndroidX：新版默认最低安卓 7

## 编译

取代码要带子模块：`git clone --recurse-submodules https://github.com/mmwx-group/meowX-tv.git`。

已有工作区改用新地址时，先执行 `git submodule sync -- core` 和 `git submodule update --init -- core`。

先编内核（要装 Rust 目标 `armv7-linux-androideabi`、`aarch64-linux-android`，NDK 28.2.13676358）：

```sh
cd core
MEOWX_ANDROID_API=23 MEOWX_ANDROID_ABIS="armeabi-v7a arm64-v8a" bash build.sh
```

再编 App。内核在别的工作树时，把目录写在 `local.properties` 的 `core.dir`：

```sh
./gradlew :app:assembleRelease
```

版本号和更新清单可以在命令行改，发新版时版本号必须变大：

```sh
./gradlew :app:assembleRelease -PtvCode=3 -PtvVersion=0.2.0
./gradlew :app:assembleRelease -PupdateUrl=http://…/latest.json   # 联调更新时用自己的清单
```

本机编的包用调试签名，只能自己测；和发布签名的包互相覆盖不了，换过去要先卸载。

## 用 GitHub Actions 打包

推 tag（`v0.2.0`）或在 Actions 页手动运行 `build`，产物是 `MeowX-TV-<版本>.apk`，挂在本仓库 Releases 页的草稿 `v<版本>` 上（不公开；同版本再跑会覆盖草稿，已发布的版本不许覆盖）。版本号取自 tag，手动运行时取 `app/build.gradle.kts` 里的缺省值；`versionCode` 由版本号算出（0.2.0 → 200）。

第一次用之前跑一次 `scripts/setup-ci.sh`：生成发布签名（存在 `~/.config/meowx/android-tv-release.*`，**一定要备份**），并写进本仓库的 Actions secrets。

升级时，先确认目标提交已在公开仓库 meowX-core-rs 的 `main` 上，再更新 `core/` 的固定提交并同步本页和 NOTICE.md 的源码链接。

## 发布到 CDN

打好的包先挂在草稿 Release 上，核对过再发：

```sh
python3 scripts/publish_cdn.py 0.2.0 --dry-run   # 核对签名、应用 ID、版本、架构，打印清单，不上传
python3 scripts/publish_cdn.py 0.2.0
```

包传到 `dl.miaomiaowux.com/meowx/android-tv/`，再更新各端共用的 `latest.json` 里 `android-tv` 一项。App 内更新和两个下载页（app.meowx.net、miaomiaowux.com/docs）都读这份清单，发新版不用改站点。发过的版本不能换内容，有改动就升版本号。

联调更新时自己写一份清单，安装包必须和清单在同一个站点：

```json
{"platforms": {"android-tv": {"version": "0.2.0", "files": [{"kind": "apk", "url": "…", "sha256": "…", "size": 0}]}}}
```

## 真机测试

电视打开「开发者选项 → 网络 ADB / USB 调试」，电脑与电视在同一个局域网：

```sh
adb connect <电视 IP>:5555
scripts/tv.sh install <电视 IP>:5555
scripts/tv.sh import  <电视 IP>:5555 '<订阅地址>'
```

也可以不用 `import`：用手机上的 MeowX 扫电视上的二维码（安卓手机版要用 `feat/tv-send` 分支编的），或在电视上选「网页导入」，用手机浏览器粘贴订阅地址。然后点「连接」。没有授权弹窗时会显示引导页，先试「一键授权」，在电视弹出的调试确认里勾「一律允许」再同意；不行再运行 `scripts/tv.sh allow <电视 IP>:5555`，电视会自动连上。

先走一遍完整流程：安装 → 扫码 → 连接 → 换节点 → 拔电重启，看会不会自动连上。然后看这几项（在「设置 → 诊断与测速」里）：

1. 「诊断」拍张照。
2. 「加密测速」记下数字。
3. 不连时点一次「下载测速」，连上后再点一次。外网测速点不稳时，用 `scripts/tv.sh speed <电视 IP>:5555 http://…` 换成自己的大文件（明文 HTTP，要公网地址，局域网地址不进隧道）。
4. 连着放 1 小时 4K，回来看「保活记录」：显示「进程被杀」就是没过。被杀后会自动恢复，约 1 秒；一分钟内反复被杀时，系统会把间隔拉长到 4、16、64 秒。
5. 遥控器待机再唤醒、网线换 Wi-Fi 各一次，看还能不能上网。
6. 连着时用手机投屏一次。
7. 「设置 → 分应用代理」里把一个播放器设成不走代理，看它还能不能放片。

做完运行 `scripts/tv.sh report <电视 IP>:5555`，会把系统信息、内存、被系统杀掉的记录和日志存成一个文件。日志里可能带出错节点的名字或地址，发给别人前看一眼。

## 许可

GPL-3.0，见 `LICENSE`。地理库、旗帜图和内核用到的第三方代码见 `NOTICE.md`，这些声明也打进了安装包（`assets/licenses`，0.1.0 之后的版本）。

每个正式版本的源码就是它的 tag，内核是子模块指的那个提交。0.1.0 打包时内核还没公开，对应本仓库的 `b4e7f01` 和 meowX-rust-core 的 `6e45780`：内核与当时用的代码相比，只改了 README、NOTICE、CI 配置和两处测试数据。

本地用 `core.dir` 指向其他工作树时，可把内核提交号、源码获取方法和 AAR 校验值写入该工作树的 `build/core-SOURCE.txt`。构建前核对该文件与本次 AAR 一致。安装包会在 `assets/licenses/` 中附上这份说明。未公开的内核改动需要同时提供源码或可在公开基线上还原源码的补丁。
