# 木木工具箱 · MumuTools

我把自己常用的工具放在这里，每个工具一个目录，独立构建和发版。

## 木木安装器

微信里收到的 `.apk.1` 可以直接打开。遇到 Google Play 的分包应用，可以把手机里的主包和分包原样导出为一个 `.apks` 文件，在配置兼容的设备上一起安装。

[下载安装器](https://github.com/CherryRum/MumuTools/releases/latest) · [使用方法与构建说明](tools/mumu-installer/) · [报告问题](https://github.com/CherryRum/MumuTools/issues)

支持 Android 9 及以上版本。安装前由系统确认。导出不包含账号或应用数据，原签名也不能替代应用商店授权。

## 目录

- [tools/mumu-installer](tools/mumu-installer/) 包含安装器的 Java 源码、资源、测试和打包脚本。
- [.github/workflows/android.yml](.github/workflows/android.yml) 在安装器改动时打包并测试 APK。

## 关于我

[CherryRum](https://github.com/CherryRum) · [个人网站](https://api.oldletter.cn) · [yulin.1996@foxmail.com](mailto:yulin.1996@foxmail.com)

反馈安装问题时，请写明手机系统版本、文件后缀、打开方式和错误提示。请勿附上聊天记录、账号、密钥或私人安装包。
