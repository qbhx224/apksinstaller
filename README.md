# APKS 安装器

一个只做一件事的安卓小工具：**把 `.apks` / `.apkm` / `.xapk` 这类拆分包直接装上，不再受系统安装器限制。**

**[⬇ 下载最新版本 APK](https://github.com/qbhx224/apksinstaller/releases/latest)** · 需要 Android 8.0+

系统自带的 `ACTION_VIEW(application/vnd.android.package-archive)` 只接受单个 APK，遇到 `.apks` 会报“解析程序包时出现问题”；而 `PackageInstaller` 的**会话式多分片安装**必须持有 `INSTALL_PACKAGES` 权限，普通应用拿不到。这个项目用 [priv-kit](https://github.com/priv-kit/priv-kit) 拿一个特权通道（Root / 无线 ADB / 手动 Shell），再走 `pm install-create` → `install-write` → `install-commit` 的原生流程，所以：

- 新旧 Android 同一套代码路径，不依赖 `PackageInstaller` 的 Intent 接口；
- 支持任意分片数（base + config.* + 多 ABI/语言/密度）；
- 安装过程完全可控：覆盖、降级、授予权限、先卸载、OBB 落地。

## 功能

| 能力 | 说明 |
| --- | --- |
| 包解析 | 只读 zip 目录 + 抽出 base.apk 读 `PackageManager`，不动整个文件，几十 MB 的包也是秒开 |
| 格式识别 | `.apks` / `.apkm` / `.xapk` / `.apk` / 普通 zip 拆分包的变体 |
| 分片推送 | 通过 priv-kit 的文件代理流式写入 `/data/local/tmp/apks_installer/<时间戳>/`，64 KB 缓冲，实时进度与速率 |
| 会话安装 | `pm install-create -S <总字节> [-r] [-d] [-g]` → 逐分片 `install-write` → `install-commit`，失败自动 `install-abandon` |
| 选项 | 覆盖安装（`-r`）、允许降级（`-d`）、授予运行时权限（`-g`）、安装前卸载、安装 OBB |
| XAPK / OBB | 识别 `Android/obb/<包名>/*.obb`，安装完成后复制到 `/sdcard/Android/obb/<包名>/` |
| 清理 | 安装结束（无论成败）删除暂存目录；缓存包 6 小时后自动清理 |
| 外部调用 | 支持从文件管理器 `VIEW` / 其它应用 `SEND` 打开安装包直接进入分析 |

## 环境要求

- 设备：Android 8.0（API 26）及以上。Android 8/9 上 dex 走 `useLegacyPackaging`，已配置好。
- 构建：JDK 17+、Android SDK Platform 36 + Build-Tools 37.0.0。
- 特权：设备需要 root，**或**能开无线 ADB，**或**能用电脑执行一次启动脚本（见下）。

> 本项目用 `android.experimental.disableCompileSdkChecks=true` 关闭了 AAR 的 `minCompileSdk` 校验：priv-kit 0.25.1 的元数据声明要求 `compileSdk 37.1`，而它的字节码已经是预编译产物，用 36.1 编译不影响本项目的功能。若你本地装了 `platforms;android-37.1`，把 `app/build.gradle.kts` 里的 `release(36) { minorApiLevel = 1 }` 改成 `release(37) { minorApiLevel = 1 }`，并把 `gradle.properties` 里那行关校验的开关删掉即可。

## 构建

```bash
# 首次：写本地 SDK 路径（已在 .gitignore 内）
echo "sdk.dir=/path/to/Android/Sdk" > local.properties

# 使用仓库自带的 Gradle 9.9.2 wrapper
./gradlew assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk
```

## 使用流程

1. **建立特权通道**（只需一次，服务会常驻）
   打开 App → 右上角「特权未连接」→ 选一种方式启动：
   - **Root**：直接点启动，弹出 `su` 授权即可。
   - **无线 ADB**：电脑先执行 `adb tcpip 5555`，App 里填端口 `5555` 连接，手机上勾选「一律允许 USB 调试」。
   - **手动 Shell**：页面会显示一条启动命令，复制到电脑执行（形如 `adb shell sh /data/local/tmp/priv.sh`），执行完回到 App 即变「已连接」。
2. **选包**：点「选择安装包」，选 `.apks` / `.apkm` / `.xapk` / `.apk`。界面显示应用名、包名、版本、分片列表（base 单独标记）与总大小。
3. **按需勾选**：覆盖 / 降级 / 授予权限 / 先卸载 / 安装 OBB。
4. **开始安装**：进度条分两段（推送 → 安装），日志区实时显示 `pm` 的原始输出，失败时直接看日志定位。

## 实现原理

```
SAF 选包
  └─ 复制到 cacheDir/bundles（ZipFile 需要随机读）
  └─ 读 zip 中央目录：*.apk 分片 / *.obb
  └─ 抽 base.apk → getPackageArchiveInfo() → 包名/版本/应用名
安装
  └─ Privilege.file("/data/local/tmp/apks_installer/<ts>") 建目录
  └─ 逐分片 openOutputStream() 流式写入（特权进程落盘，shell 可读）
  └─ /system/bin/sh -c "pm install-create -S <总大小> -r ..."
        ↳ 正则取 "Success: created install session [42]"
  └─ 逐分片 "pm install-write -S <大小> 42 00_base.apk <path>"
  └─ "pm install-commit 42"（超时 15 分钟，足够大包）
        ↳ 失败：pm install-abandon 42
  └─ 需要时复制 OBB → /sdcard/Android/obb/<包名>/
  └─ finally：deleteRecursively() 清暂存
```

关键点在于**文件必须落在特权进程能读的地方**：`/data/local/tmp` 是 shell 可写可读、`pm` 也能读的位置，因此分片不是从 App 的私有目录直接喂给 `pm`，而是先用 priv-kit 的文件代理写过去。

## 项目结构

```
app/src/main/java/com/yg/apksinstaller/
├── App.kt                      # Application：API 28+ 放开 hidden API 限制（priv-kit 需要）
├── archive/
│   ├── BundleInfo.kt           # BundleFormat / SplitEntry / ObbEntry / BundleInfo / LoadedBundle
│   └── BundleReader.kt         # 缓存复制、格式识别、zip 解析、base 探测、包信息读取
├── install/
│   └── PrivilegeInstaller.kt   # 暂存 → install-create/write/commit → OBB → 清理
└── ui/
    ├── MainActivity.kt         # 入口、VIEW/SEND 意图、安装页 ↔ 特权页切换
    ├── InstallerViewModel.kt   # UI 状态机（分析/安装/进度/日志/提示）
    ├── InstallerScreen.kt      # 主页：包信息、选项、进度、日志
    ├── PrivilegeScreen.kt      # priv-kit 的 PrivilegeM3Page
    └── Theme.kt
```

## 已知限制

- 需要特权通道；纯无 root、无 ADB 的设备只能装单 APK（`pm` 会话安装走不通）。
- `pm` 每个命令的输出有上限，超大包若被截断，`install-write` 的进度以 App 日志为准。
- 暂存目录需要约 2 倍包体积的空闲 `/data` 空间（原包在 cache + 分片在 tmp）；安装结束即释放。
- 签名冲突默认不会自动处理，需要手动勾「安装前卸载」（会丢应用数据）。
- OBB 落地路径固定为 `/sdcard/Android/obb/<包名>/`，未处理 scoped storage 的变体目录。

## 依赖

- [priv-kit](https://github.com/priv-kit/priv-kit) `0.25.1`（`priv-ui-m3` / `priv-core` / `priv-external-shizuku`）— 特权服务与文件/命令代理
- Compose Material3 1.5.0、Activity Compose、Lifecycle 2.11.1
- `org.lsposed.hiddenapibypass:6.2`

## 许可

仅用于安装自己合法持有的安装包。