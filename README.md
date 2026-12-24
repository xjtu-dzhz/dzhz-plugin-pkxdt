# 岱宗盒子 · 彭康资料库插件

给 [岱宗盒子](https://github.com/xjtu-dzhz/dzhz) 做的 Android DEX 插件，用来浏览课程资料。资料来源为 [彭康学导团](https://v2.pkxdt.cn/)。页面由宿主渲染，插件通过公开接口读取目录和文件。

[下载最新版](https://github.com/xjtu-dzhz/dzhz-plugin-pkxdt/releases/latest) · [插件发布帖](https://github.com/xjtu-dzhz/dzhz/discussions/615)

## 功能

- 按目录浏览课程资料，支持搜索、卡片与列表视图，以及按名称、时间或大小排序。
- 在盒子里逐页预览 PDF，按需读取并缓存文件片段，也可以下载原文件。支持在平板和展开的折叠屏上左侧浏览资料、右侧查看预览。
- 从插件的「下载记录」查看已下载文件。文件保存在 `Download/XJTUToolBox`，名称以 `【彭康学导团】` 开头。
- 打开插件后，点右上角的加号，就能把「彭康资料库」加到盒子首页。

## 结构

```text
plugin/src/main/java/top/dzhz/plugin/pkxdt/
├── PkxdtPlugin.kt        插件入口
├── PkxdtApi.kt           目录、搜索与预览票据
├── PkxdtHttp.kt          请求和文件传输
├── PdfRangeSource.kt     PDF 分块读取与缓存
├── LibraryPage.kt        目录、搜索和导航
├── LibraryBadges.kt      文件类型和图标
├── LibraryFiles.kt       文件下载和下载记录
├── LibraryPdf.kt         PDF 逐页预览
└── LibraryWindowBack.kt  Android 系统返回手势
```

`plugin-api/` 保存构建所用的宿主 API 副本。文件缺失时 Gradle 会自动获取，需要更新时从[宿主 API](https://github.com/xjtu-dzhz/dzhz/tree/dev/plugin/api)同步。

## 构建

需要 JDK 21、Android SDK 37、Python 3 和 OpenSSL。Windows 下用 `gradlew.bat` 运行相同的 Gradle 任务。

```bash
./gradlew :plugin:assembleDebug
python3 package.py plugin/build/outputs/apk/debug/plugin-debug.apk
```

发布更新时使用原来的插件签名私钥，并递增 `plugin.manifest.json` 里的 `versionCode`。将签名后的 `top.dzhz.plugin.pkxdt-<版本>.zip` 上传到 `main` 根目录，GitHub Actions 验签后生成带 `plugin.zip` 的 Release。

## 安装

需要 Android 12 或以上版本，以及支持 DEX 插件 API v2 的岱宗盒子（宿主版本代码至少 101）。在盒子中打开「插件 → 在线市场」，搜索「彭康资料库」。也可以下载 Release 的 `plugin.zip`，在「插件 → 设置 → 从文件安装」中导入。

作者 [guoqiang-sourse](https://github.com/guoqiang-sourse) · 基于 [岱宗盒子插件模板](https://github.com/xjtu-dzhz/dzhz-plugin-template) · [GPL-3.0](LICENSE)
