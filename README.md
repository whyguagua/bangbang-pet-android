# 邦邦桌宠 · 安卓版

三只像素小精灵住在手机桌面上，会跳、会换表情，你打字时它会跳上键盘陪你。

> 这是**安卓版**的仓库（源码 + APK 发布）。Windows（Electron）版在 [bangbang-pet](https://github.com/whyguagua/bangbang-pet)。

## 下载

到 [Releases](../../releases/latest) 下载最新 APK 直接安装。首次启动请允许「显示在其他应用上层」（悬浮窗）权限。

## 主要特点

- **三个角色可选**：千早爱音 / 长崎素世 / 丰川祥子。手机屏幕小，一般只放 1 个——三只是用来挑的，不是默认全上。
- **多表情**：每个角色 13 套表情，可以手动指定，也可以每 8 秒自动随机换一次。
- **会跳上键盘**：一弹出输入法，它就跳起来站到键盘上沿陪你打字；双击它会蹦一下。
- **跑跳速度可调**：0.5× ~ 2.0×，觉得闹腾就调慢。
- 地面位置可微调、键盘落位可校准。
- 横屏自动隐藏，不挡视野。

## 系统要求

- Android 8.0（API 26）及以上
- 悬浮窗权限
- 若想让落位自动跟随键盘，需开启「键盘检测」的无障碍服务

---

## 源码

纯原生 Java + Android 框架，没有第三方依赖（无 Gradle、无 AndroidX），用 `build.ps1` 直接调 SDK 工具链出包。

```
AndroidManifest.xml        应用清单：权限、前台服务、无障碍服务声明
build.ps1                  Windows 一键构建（aapt2 → javac → d8 → apksigner）
res/                       图标、无障碍服务描述（xml/ime_watcher.xml）
assets/sheets/c1|c2|c3     三只角色 × 13 套表情雪碧图（每帧 320×320）

src/com/why/bangbangpet/
  MainActivity.java        设置界面（角色勾选、表情、速度、位置）
  PetService.java          前台服务：悬浮窗生命周期、随机表情、横竖屏
  PetView.java             单只桌宠：悬浮窗、物理（重力/弹跳/踩头）、贴图动画
  PetTicker.java           统一帧时钟（Choreographer）
  AvatarView.java          设置页里会动的角色头像
  InsetMetrics.java        屏幕几何：导航栏、地面线、旋转校正
  ImeWatcher.java          无障碍服务：测量键盘上沿
  CalibrateActivity.java   键盘落位校准页
  CalibBridge.java         校准页 ↔ 桌宠 实时回传
  ExprSync.java            表情变更通知设置页
  Prefs.java               偏好存储
  PetData.java             角色 / 表情素材索引与物理常量
```

### 构建

需要 **JDK 17** + **Android SDK**（`build-tools` 34.0.0、`platforms/android-34`），不需要 Gradle。

`build.ps1` 顶部几处路径要改成自己机器上的：

| 变量 | 含义 |
| --- | --- |
| `$Jdk` | JDK 目录 |
| `$Sdk` | Android SDK 目录 |
| `$BuildTools` | build-tools 版本目录 |
| `$Stage` | 编译暂存目录 |
| `$Dest` / `$ApkName` | 产物输出路径与文件名 |

签名用的 `pet.keystore` **不在仓库里**（签名密钥不能公开）。换成自己的 keystore，并同步改脚本里的 `-keystore` / `-alias` 参数。

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File build.ps1
```

> ⚠️ `build.ps1` 是 **UTF-8 with BOM**。如果你用编辑器改写导致 BOM 丢失，PowerShell 5.1 会按 GBK 解析中文注释并抛 `ParserError` —— 把 BOM 加回来即可。

---

## 说明

- 安装包内部版本号沿用开发迭代号，对外发布版本单独记为 1.0，功能一致。
- 角色与像素素材版权归原作者（B 站 UP 主）所有，本项目仅供个人使用与学习，请勿用于商业用途。
