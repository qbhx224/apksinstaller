# APKS 安装器

English documentation: [README.en.md](README.en.md)

一个专注做好一件事的安卓安装工具：**直接安装 `.apks` / `.apkm` / `.xapk` / `.apk`，自动按设备架构筛选兼容分片，同时支持免 Root 系统会话安装与 Root / ADB 特权静默安装。**

**[⬇ 下载最新版本 APK](https://github.com/qbhx224/apksinstaller/releases/latest)** · 需要 Android 8.0+

## 双引擎安装模式

| 能力 | 系统会话模式（默认，免 Root / ADB） | 特权模式（Root / 无线 ADB / 手动 Shell） |
| --- | --- | --- |
| 环境要求 | **无需 Root、无需电脑、无需无线调试**，仅需授予「安装未知应用」权限 | 通过 [priv-kit](https://github.com/priv-kit/priv-kit) 建立 Root / ADB / Shizuku 特权连接 |
| 拆分包安装 | 原生 `PackageInstaller.Session` 多分片写入，弹出系统确认框点一次确认 | `pm install-create` → `install-write` → `install-commit` 静默安装 |
| 智能分片筛选 | 支持（自动按 ABI / DPI / 语言匹配并可手动微调） | 支持 |
| 高级选项 | 受系统 API 限制不可用 | 支持 Google Play 来源伪装（`-i com.android.vending`）、覆盖（`-r`）、降级（`-d`）、授权限（`-g`）、Android 14+ 绕过低目标 SDK 限制、安装前卸载 |
| OBB 数据包 | 提示手动放入 `Android/obb/<包名>/` | 自动写入当前用户 OBB 目录并修正属主、权限与 SELinux 上下文 |

## 功能亮点

| 能力 | 说明 |
| --- | --- |
| 智能分片筛选 | 零外部依赖解析子 APK 二进制 `AndroidManifest.xml` 与 `lib/<abi>/*.so`，按设备 `SUPPORTED_ABIS`、屏幕 DPI、系统语言自动勾选兼容分片，避免多架构混装引发闪退，支持列表内手动微调与「恢复推荐」 |
| 多格式支持 | `.apks`（含 `bundletool` 自动忽略冲突的 `standalones/`）、`.apkm`（解析 `info.json`）、`.xapk`（解析 `manifest.json` 与 OBB）、单 `.apk` 与通用 zip 拆分包 |
| 来源伪装与兼容 | 特权模式默认开启 `-i com.android.vending` 与 `--user current`，规避 Play Integrity / Pairip 来源校验闪退；Android 14+ 默认开启 `--bypass-low-target-sdk-block`（不支持的 ROM 自动回退） |
| 写入校验 | 统计每个分片实际写入字节数并校验 `> 0`，消除异常 zip 头 `size = -1` 导致的 `-S` 参数截断问题 |
| 外部调用 | 支持从文件管理器 `VIEW` / 其它应用 `SEND` 打开安装包直接进入分析 |

## 环境要求

- 设备：Android 8.0（API 26）及以上。Android 8/9 上 dex 走 `useLegacyPackaging`，已配置好。
- 构建：JDK 17+、Android SDK Platform 36 + Build-Tools 37.0.0。
- 权限：
  - **免 Root 模式**：首次安装时按提示开启「允许安装未知应用」即可。
  - **特权模式（可选）**：支持 Root、无线 ADB、Shizuku 或手动 Shell 启动。

> 本项目用 `android.experimental.disableCompileSdkChecks=true` 关闭了 AAR 的 `minCompileSdk` 校验：priv-kit 0.25.1 的元数据声明要求 `compileSdk 37.1`，而它的字节码已经是预编译产物，用 36.1 编译不影响本项目的功能。若你本地装了 `platforms;android-37.1`，把 `app/build.gradle.kts` 里的 `release(36) { minorApiLevel = 1 }` 改成 `release(37) { minorApiLevel = 1 }`，并把 `gradle.properties` 里那行关校验的开关删掉即可。

## 构建

```bash
# 首次：写本地 SDK 路径（已在 .gitignore 内）
echo "sdk.dir=/path/to/Android/Sdk" > local.properties

# 使用仓库自带的 Gradle 9.9.2 wrapper
./gradlew assembleDebug
./gradlew assembleRelease
```

## 使用流程

1. **选包**：点「选择安装包」（或从文件管理器直接用本应用打开），支持 `.apks` / `.apkm` / `.xapk` / `.apk`。
2. **确认分片**：界面自动勾选适配当前设备的 ABI、DPI、语言和特性分片，不兼容架构会高亮提示；需要时可手动勾选微调或点「恢复推荐」。
3. **直接安装（免 Root）**：点「开始安装」，按提示授予「安装未知应用」权限并在系统弹窗中确认即可。
4. **特权模式（可选）**：点顶部状态卡或右上角进入「特权服务」页，通过 Root / 无线 ADB / Shizuku / 手动 Shell 启动后返回主页，即可解锁静默安装、Google Play 来源伪装、降级、授权限与 OBB 自动写入。

## 安全边界

- 安装前会读取 APK 和分片的包名、版本、架构与签名相关信息。应用不会修改 APK 文件内容。
- 选择的安装包会复制到应用私有缓存目录，解析完成或应用退出后会清理。单个输入文件限制为 4 GB，压缩包最多 10,000 个条目，声明的展开体积最多 16 GB。
- 特权模式会执行系统 `pm`、文件和权限命令。请只连接你信任的 Root、无线 ADB、Shizuku 或手动 Shell 服务。
- `-d` 降级、`-g` 授权权限、来源伪装和 OBB 自动写入只在特权模式提供。开启这些选项前请确认安装包来源和用途。
- 本项目只用于安装你合法持有的安装包。发现安全问题请不要公开提交可利用细节，先通过仓库维护者联系渠道报告。

## 实现原理

```
SAF 选包 / VIEW / SEND
  └─ 复制到 cacheDir/bundles（带时间戳前缀防冲突）
  └─ 单 APK 直接解析；拆分包读 zip + manifest.json/info.json + 二进制 AXML + lib/<abi>/
  └─ SplitSelector 按设备 ABI / DPI / 语言推荐兼容分片，UI 允许微调

安装（自动按特权连接状态切换）
  ├─ 未连接特权（系统会话模式）
  │    └─ PackageInstaller.Session(MODE_FULL_INSTALL)
  │    └─ 逐分片 openWrite() + fsync() → commit(显式 PendingIntent)
  │    └─ SessionInstallReceiver 收到 STATUS_PENDING_USER_ACTION → 拉起系统确认框
  │
  └─ 已连接特权（pm 模式）
       └─ 流式推送到 /data/local/tmp/apks_installer/<ts>/ 并统计实际写入字节数
       └─ pm install-create --user current -S <实际总字节> [-r] [-d] [-g] [-i com.android.vending] [--bypass-low-target-sdk-block]
       └─ 逐分片 pm install-write -S <实际分片字节> → pm install-commit（失败自动 install-abandon）
       └─ 需要时写入 /storage/emulated/<userId>/Android/obb/<包名>/ 并修正属主与权限
       └─ finally：清理暂存目录
```

## 项目结构

```
app/src/main/java/com/yg/apksinstaller/
├── App.kt                          # Application：API 28+ 放开 hidden API 限制（priv-kit 需要）
├── archive/
│   ├── ApkManifestParser.kt        # 零依赖二进制 AndroidManifest.xml（AXML）解析器
│   ├── BundleInfo.kt               # 包/分片/OBB 数据模型与分类枚举
│   ├── BundleReader.kt             # 单 APK / 拆分包解析、manifest.json/info.json 与原生库扫描
│   └── SplitSelector.kt            # 基于设备 ABI / DPI / 语言的分片自动筛选器
├── install/
│   ├── PrivilegeInstaller.kt       # 特权模式：暂存 → pm 会话安装 → OBB 写入与权限修复
│   ├── SystemSessionInstaller.kt   # 免 Root 模式：PackageInstaller.Session 多分片安装
│   └── SessionInstallReceiver.kt   # 系统安装会话广播接收器与事件分发
└── ui/
    ├── MainActivity.kt             # 入口、VIEW/SEND 意图、权限与确认弹窗拉起、页面切换
    ├── InstallerViewModel.kt       # UI 状态机（解析/分片选择/双引擎安装/日志）
    ├── InstallerScreen.kt          # 主页：模式状态、包信息、分片微调、选项、进度与日志
    ├── PrivilegeScreen.kt          # priv-kit 特权服务页（含 BackHandler 返回主页）
    └── Theme.kt
```

## 依赖

- [priv-kit](https://github.com/priv-kit/priv-kit) `0.25.1`（`priv-ui-m3` / `priv-core` / `priv-external-shizuku`）— 特权服务与文件/命令代理
- Compose Material3 1.5.0、Activity Compose、Lifecycle 2.11.1
- `org.lsposed.hiddenapibypass:6.2`

## 许可

仅用于安装自己合法持有的安装包。
