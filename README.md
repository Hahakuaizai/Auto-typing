# AutoTyping · 安卓自动打字

一个基于 Android 无障碍服务（AccessibilityService）的自动打字工具。把准备好的文本一次性投递到任意输入框，支持逐字、逐行、粘贴兜底三种模式，可调间隔与随机抖动，可循环、可倒计时启动、可自动点发送。

## 功能

- **三种打字模式**
  - 逐字：按字符逐个提交，最像真人，兼容对输入事件敏感的 App
  - 逐行：按行提交，长文本更快
  - 粘贴兜底：一次性写入剪贴板再粘贴，适合输入框不接受逐字提交的场景
- **节奏控制**：每字间隔（毫秒）、随机抖动（毫秒，让节奏不机械）、启动倒计时（秒）
- **循环与清空**：可设定循环次数；可选开始前清空输入框原有内容
- **自动发送**：可选自动点击发送按钮，按钮文案关键字可自定义（如「发送」「Send」）
- **悬浮控制条**：可拖动的悬浮面板，随时开始 / 暂停 / 停止，不遮挡输入区
- **预设管理**：常用文本存为预设，一键载入或删除

## 安装

1. 到 [Releases](https://github.com/Hahakuaizai/Auto-typing/releases) 下载最新 `AutoTyping-vX.Y.Z.apk`
2. 允许「安装未知来源应用」后安装
3. 首次打开会提示开启无障碍权限，点「去开启」跳转系统设置
4. 在 设置 → 无障碍 → 已下载的服务 里找到 **AutoTyping**，打开开关并确认

> 部分厂商系统（小米 / 华为 / OPPO / vivo）会额外限制后台与自启动，需在系统管家里给本应用放行，否则打字中途可能被系统掐断。

## 用法

1. 打开 AutoTyping，在文本框里粘贴或输入要打的字
2. 选模式、调间隔、抖动、倒计时、循环次数
3. 点「开始测试」，或在任意 App 的输入框聚焦后，用悬浮控制条点「开始」
4. 倒计时结束即开始投递；中途可点「停止」

悬浮控制条可以拖动到屏幕边缘，长按可关闭。

## 参数说明

| 参数 | 作用 | 建议 |
|---|---|---|
| 每字间隔 | 相邻两次提交之间的基础等待 | 30–80 ms 比较自然 |
| 随机抖动 | 在基础间隔上叠加 0–N ms 的随机值 | 间隔的 30%–60% |
| 启动倒计时 | 点开始后等待几秒再投递 | 留 3 秒切到目标输入框 |
| 循环次数 | 整段文本重复投递几遍 | 1 为不循环 |
| 清空原内容 | 开始前先全选删除输入框里已有的字 | 目标框有残留时打开 |
| 自动点发送 | 打完后自动找发送按钮并点击 | 关键字要和目标 App 一致 |

## 自动编译

推送到 `main` 或打 `v*` 标签会自动触发 GitHub Actions（`.github/workflows/android-release.yml`）：

1. 用 `keytool` 在 runner 上临时生成发布签名密钥（不落仓库、不进 Git 历史）
2. 跑 `testDebugUnitTest` 与 `assembleRelease`
3. 用 `apksigner verify` 校验签名，产出 `AutoTyping-<tag>.apk` 与 `SHA256SUMS.txt`
4. 打 tag 时自动发布到 GitHub Release

本地编译：

```bash
gradle testDebugUnitTest assembleRelease
```

需要 JDK 17 与 Android SDK 34。未设置签名环境变量时，release 会退回 debug 签名，可直接安装但不适合分发。

签名环境变量：`SIGNING_KEYSTORE_PATH`、`SIGNING_STORE_PASSWORD`、`SIGNING_KEY_ALIAS`、`SIGNING_KEY_PASSWORD`；版本号可用 `APP_VERSION_CODE` / `APP_VERSION_NAME` 覆盖。

## 目录

```
app/src/main/java/com/autotyping/app/
├── MainActivity.kt                    主界面
├── model/TypingConfig.kt              配置模型与打字计划器（纯逻辑，可单测）
└── service/AutoTypingAccessibilityService.kt   无障碍打字服务
app/src/test/java/com/autotyping/app/  单元测试
```

## 免责

本工具只做「把文字送进输入框」这一件事，不读取、不上传任何输入内容。请只在你有权操作的设备和应用上使用。