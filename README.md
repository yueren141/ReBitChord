<div align="center">

# ReBitChord

### BitChord 定制版 · 自定义音源 + 车机歌词

基于 [BitChord](https://github.com/kushagrasinghx/BitChord) 的个人定制分支，不改上游架构，只打补丁。

[![Latest release](https://img.shields.io/github/v/release/yueren141/ReBitChord?style=for-the-badge&labelColor=0d1117&label=%E6%9C%80%E6%96%B0%E7%89%88)](https://github.com/yueren141/ReBitChord/releases)
[![Upstream](https://img.shields.io/badge/%E4%B8%8A%E6%B8%B8-BitChord-blue?style=for-the-badge&labelColor=0d1117)](https://github.com/kushagrasinghx/BitChord)
[![License](https://img.shields.io/github/license/yueren141/ReBitChord?style=for-the-badge&labelColor=0d1117)](LICENSE)

[**下载**](#下载) · [**改了什么**](#改了什么) · [**接入星海音源**](#接入星海音源) · [**车机歌词**](#车机歌词) · [**Google Drive 登录**](#google-drive-登录) · [**自行编译**](#自行编译)

</div>

---

## 下载

**正式版（推荐）**：[ReBitChord.apk](https://github.com/yueren141/ReBitChord/releases/latest/download/ReBitChord.apk)（arm64-v8a，包名 `com.tencent.qqmusic`，应用名 ReBitChord QQ）

所有版本签名一致，新版本可直接覆盖安装，无需卸载旧版。侧载需在系统里允许「安装未知应用」。

## 改了什么

相对上游 BitChord 的全部改动：

| 补丁 | 说明 |
|------|------|
| **模块音源参与搜索** | 插件（QuickJS 自定义模块）音源的结果现在会出现在搜索标签页，上游只认内置插件源 |
| **明文 HTTP 直链自动升级** | 自定义音源返回的 `http://` 直链按白名单（126.net / kugou / kuwo / qq.com 等）自动升级为 `https://`，解决 Android 9+ 禁明文导致无法播放 |
| **车机歌词协议** | 向 MediaSession 写入 ICCOA Carlink（UCOA）歌词键（`ucar.media.metadata.LYRICS_WHOLE / LINE / STATUS` 及 `android.media.metadata.LYRIC`），投屏到车机时尝试驱动歌词模式 |
| **悬浮歌词** | 系统级悬浮歌词气泡，可拖动、位置记忆；配合车机「镜像投屏」即可在车上看歌词（车机未适配包名时的通用方案） |
| **CI 固定签名** | GitHub Actions 构建统一使用仓库 secrets 中的 keystore，签名固定可覆盖安装；不再上传 Wear OS / TV 产物 |

各版本改动细节见 [Releases](https://github.com/yueren141/ReBitChord/releases)。

## 接入星海音源

配套了一个由洛雪「星海音乐源」转换来的 BitChord 模块音源（网易云曲库，含无损、带封面）：

1. 打开 ReBitChord → **插件** → **添加插件**
2. 粘贴音源索引地址：

   ```
   https://raw.githubusercontent.com/yueren141/bitchord-xinghai-source/main/index.json
   ```

3. 启用后，在搜索页即可直接搜出星海源的歌曲（含封面），点击即播
4. 音源更新：在插件列表里停用再启用即会重新拉取索引

音源仓库：[yueren141/bitchord-xinghai-source](https://github.com/yueren141/bitchord-xinghai-source)

## 车机歌词

车机端歌词有四条路线，按推荐程度排序：

1. **悬浮歌词 + 镜像投屏（推荐，通用）**
   - 设置 → 歌词分组 → 打开「悬浮歌词」→ 首次使用按提示授权悬浮窗权限
   - 播放音乐后悬浮气泡显示当前歌词行（无歌词时显示「歌名—歌手」），可拖动到任意位置
   - 车机 Carlink 选择「镜像投屏」，手机画面投到车机即可
2. **蓝牙歌词（蓝牙连接车机时用）**
   - 设置 → 歌词分组 → 打开「蓝牙歌词」（v1.5.2 起该行不再藏在「同步歌词」开关后面，始终可见；悬浮歌词同理）
   - 原理：蓝牙 AVRCP 协议没有歌词字段，App 把当前歌词行作为曲目名（title）推送、真歌名挪到专辑位——车机/带屏音箱的蓝牙音乐界面就能逐行滚动歌词（与酷狗等主流实现一致）
   - 生效条件：手机已连蓝牙音频（A2DP / LE Audio 都认），且当前歌曲能拿到同步歌词（歌词拉取不依赖应用内的「同步歌词」开关，任一歌词功能打开都会自动拉词）
   - 自检：开关打开后，设置页「蓝牙歌词」下面会显示实时状态（没同步歌词 / 已在推送但蓝牙未连 / 正在推送）；手机通知栏标题变成歌词文字即代表手机端已生效。此时车机仍显示歌名 = 车机不刷新播放中的元数据（部分车机只在切歌时刷新，属车机行为，无法从 App 侧解决）
   - 车机互联（Carlink）模式下走第 3 条路线的歌词卡，同样由这条歌词管线供数；「蓝牙标题替换」只在蓝牙音频连接时生效
   - 仅在蓝牙连接时生效，断开蓝牙后曲目名自动还原
3. **Carlink 歌词协议**：App 已按 ICCOA Carlink 协议写入歌词键，若车机后续放开包名门禁即可直接生效
4. **包名伪装（已并入正式包）**：正式包伪装为 `com.tencent.qqmusic`（QQ 音乐），命中车机 Carlink 媒体适配器白名单。注意与手机上的真实 QQ 音乐互斥（同包名不能共存），与官方 BitChord（`com.music.bitchord`）则可并存

## Google Drive 登录

报 `DEVELOPER_ERROR` 是因为 Google 登录按「包名 + 签名 SHA1」匹配 OAuth 客户端，需要在 Google Cloud Console 注册一次：

1. 打开 [console.cloud.google.com](https://console.cloud.google.com)，选择（或新建）项目
2. 「API 和服务 → 库」搜索 **Google Drive API** 并启用
3. 「OAuth 同意屏幕」选 External，测试用户加上自己的 Gmail
4. 「凭据 → 创建凭据 → OAuth 客户端 ID」，类型选 **Android 应用**：
   - 软件包名称：`com.tencent.qqmusic`
   - SHA-1 证书指纹：`EE:FF:65:E4:A5:C1:C2:9A:96:0F:D6:FD:7E:E7:82:4E:0A:1D:C4:05`
5. 手机上重新登录 Google Drive 即可（失败后建议等 1～2 分钟再试，Google 有匹配缓存）

Android 类型客户端注册时 Google 不校验包名所有权，登录时只按调用方包名 + 签名匹配。

## 自行编译

仓库自带 GitHub Actions（`.github/workflows/android.yml`），push 到 `main` 或手动触发即自动出签名 APK（产物含 arm64-v8a / armeabi-v7a / universal / x86_64）。本地编译：

```bash
# 需在 keystore.properties 配置签名（或留空走 unsigned fallback）
./gradlew assembleProdRelease
```

签名密钥指纹（所有发布版本一致）：

- SHA-1：`EE:FF:65:E4:A5:C1:C2:9A:96:0F:D6:FD:7E:E7:82:4E:0A:1D:C4:05`
- SHA-256：`C1:EF:0D:16:C7:47:8C:00:5E:87:0A:ED:C1:9E:A9:99:29:D2:F5:FB:C0:C3:F5:54:54:9A:CD:BD:F8:43:02:BB`

> **发版注意**：本仓库 fork 自 BitChord，上游旧 tag（v1.4.1、v1.5.1、v1.5.2、v1.6～v1.9.1）残留在仓库里。发布撞名版本前先 `git ls-remote --tags origin` 检查，撞了就先删掉远程同名 tag 再建 Release，否则 Release 会挂到上游旧提交上（v1.5.1 已处理过一次）。

## 免责声明

本项目为个人学习用途的 BitChord 定制分支，与上游 BitChord 及其相关方无关。配套音源模块仅供学习研究，请支持正版音乐。使用本项目产生的一切后果由使用者自行承担。

## 致谢

- [kushagrasinghx/BitChord](https://github.com/kushagrasinghx/BitChord) — 上游项目
- [星海音乐源](https://yy.kxwa.top/lx/xinghai-music-sourcev3.2.23.js) — 音源脚本原作者

---

## 许可证

本项目沿用上游的 **GNU General Public License v3.0 (GPLv3)**，详见 [LICENSE](LICENSE)。
