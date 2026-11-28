# 彭康资料库

岱宗盒子的 Android 插件。在盒子里浏览彭康学导团的课程资料、搜索文件、逐页预览 PDF，也可以把原文件保存到手机。

[下载最新版](https://github.com/guoqiang-sourse/dzhz-plugin-pkxdt/releases/latest) · [岱宗盒子发布帖](https://github.com/xjtu-dzhz/dzhz/discussions/615)

## 安装与更新

需要 Android 12 或以上版本，以及支持 DEX 插件 API v2 的岱宗盒子（宿主版本代码至少 101）。

- **在线市场**　在盒子里打开「插件 → 在线市场」，搜索「彭康资料库」后安装。已有旧版时，刷新目录，点击「可更新」并按提示确认。
- **从文件安装**　在最新版 Release 里下载 `plugin.zip`，然后在盒子里选择「插件 → 设置 → 从文件安装」并导入 ZIP，可覆盖升级。

安装后打开「彭康资料库」，点页面右上角的加号即可添加到盒子首页。

## 浏览与下载

- 输入课程名或文件名搜索。用目录卡片和面包屑在文件夹之间切换。
- 点 PDF 文件可以在插件内翻页预览。点文件行右侧的下载按钮可保存原文件。
- 下载完成后，可以从插件的「下载记录」打开文件，也可以在手机的 `Download/XJTUToolBox` 目录里找。新下载文件的名称以 `【彭康学导团】` 开头。

## 发版

1. 使用原签名私钥打包，更新版本号并递增 `versionCode`。
2. 将 `top.dzhz.plugin.pkxdt-<版本>.zip` 上传到仓库 `main` 分支根目录。[上传版本包](https://github.com/guoqiang-sourse/dzhz-plugin-pkxdt/upload/main)
3. GitHub Actions 验签后发布对应的 Release，附件名为 `plugin.zip`。需要同步到在线市场时，在服务器仓库的 Actions 打开「Sync Pengkang plugin market」，选择「Run workflow」。部署后可在盒子里刷新看到更新。[发版记录](https://github.com/guoqiang-sourse/dzhz-plugin-pkxdt/actions/workflows/publish-pkxdt.yml)

## 作者与资料来源

- 作者 [guoqiang-sourse](https://github.com/guoqiang-sourse)
- 资料来源 [彭康学导团资料库](https://v2.pkxdt.cn/)
- 开发模板 [岱宗盒子原生插件模板](https://github.com/xjtu-dzhz/dzhz-plugin-template)
