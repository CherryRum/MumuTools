# 木木安装器

[下载正式 APK](https://github.com/CherryRum/MumuTools/releases/latest) · [构建记录](https://github.com/CherryRum/MumuTools/actions/workflows/android.yml)

用 Java 和 Android 原生控件编写。支持 Android 9 及以上，无需 Root，没有联网权限。

## 使用

![首页、本地搜索和设置的界面设计，数据为示例](design.png)

从首页右上角齿轮进入「设置」。可以修改快捷安装、记录条数和搜索排序，检查权限、清理闲置安装缓存，或查看项目和联系方式。

- **微信和 QQ**　先下载文件，选择「其他应用打开」或「分享」，再选木木安装器。来源没有授予读取权限时，先保存到下载目录。
- **快捷安装**　默认开启。外部打开单个文件时，木木在后台线程读取和验签，通过后直接打开系统确认页。可在首页右上角的设置里关闭。手动选包可先核对应用名称、版本、大小、证书和文件 SHA-256。
- **本地搜索**　按名称、后缀筛选。可选择一个目录授权，也可以在 Android 11 及以上按需允许管理所有文件，在共享存储内查找。聊天应用私有目录和系统保护的路径仍可能无法访问。用完可以在系统设置里撤回权限。
- **导出应用**　搜索已安装的可启动应用，核对包名和版本，选择保存位置。独立 APK 直接复制。分包应用保存为 APKS，包含当前设备已安装的主包和分包，不重新签名。不同机型、地区或商店授权可能影响可用性。
- **安装记录**　默认保留最近 20 条成功记录，设置中可以调整为 10 条、50 条，或关闭记录。它不影响已安装应用。

### 格式和边界

| 文件 | 处理方式 |
| --- | --- |
| APK、APK.1、重复的 .1 后缀 | 按内容验证，无需改名 |
| APKS、同一套 APK 多选 | 核对包名、版本和证书，选择处理器和屏幕配置后一次提交 |
| APKM、XAPK | 仅支持未加密、只包含一套 APK 和常用描述信息的容器 |

不接管普通 ZIP 文件。如果聊天应用把 APKS 仅标成压缩包、未提供文件名，保存到手机上再手动选择。

单次最多 128 个 APK，输入和解压后各不超过 3 GiB。多套设备变体、加密包、需要额外 OBB 数据的游戏包暂不支持。安装时需要为缓存和系统安装会话预留空间。

签名验证通过只说明文件签名有效。更新时如果签名有差异，先向原发布者确认。不要为了绕过签名冲突而卸载带有重要数据的旧应用。

## 代码

| 位置 | 用途 |
| --- | --- |
| `MainActivity.java` | 选包、预览、快捷模式和导出入口 |
| `Dashboard.java` | 首页、安装记录、权限入口、搜索与存储设置 |
| `Sources.java` | 处理外部文件授权和多文件分享，计算文件摘要 |
| `Packages.java` | 解析归档、验证签名、匹配分包和设备配置 |
| `InstallStatus.java` | Android PackageInstaller 会话、系统确认和结果恢复 |
| `LocalSearch.java` | 扫描已授权范围并按文件名和格式过滤 |
| `Export.java` | 复制单 APK，或将已安装分包写入 APKS |

代码位于 [src/cn/pocket/installer](src/cn/pocket/installer/)。为兼容早期版本的覆盖升级，沿用包名 `cn.pocket.installer`。

## 本地构建

需要 JDK 17、Android SDK Platform 36 和 Build Tools 36.0.0。将 `ANDROID_HOME` 指向 SDK，进入当前目录。脚本从 Google Maven 下载 [apksig 8.7.3](https://dl.google.com/dl/android/maven2/com/android/tools/build/apksig/8.7.3/apksig-8.7.3.jar)，校验固定摘要。[第三方许可](libs/LICENSE-apksig.txt)

```bash
# Linux
bash build.sh
```

```powershell
# Windows PowerShell 7
./build.ps1
```

产物写入 `build/`。Linux 默认生成一次性测试签名，Windows 脚本在本机用户目录生成并复用开发签名。两者都无法覆盖由其他密钥签署的版本。请勿提交密钥或密码文件。

## GitHub Actions

推送安装器代码或提交 Pull Request 后，工作流会编译、对齐、临时签名、验签、运行 `tests/ArchiveCheck.java` 并上传测试 APK。临时签名每次不同，不适合长期安装。

若要使用自己的正式签名，可在 GitHub 建立 `mumu-release` 环境，仅允许默认分支部署，并配置以下环境机密。正式构建仅接受默认分支手动触发，输出为 Actions 构建产物，不自动发布。

- `MUMU_KEYSTORE_BASE64` 为 PKCS12 密钥库的 Base64 内容。
- `MUMU_KEYSTORE_PASSWORD` 为密钥库和私钥共用的密码。
- `MUMU_KEY_ALIAS` 为签名别名。

也可始终在本机签名。版本更新需要沿用相同密钥。
