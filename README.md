# DoubaoIme Monet

给豆包输入法（`com.bytedance.android.doubaoime`）加上 Android 动态取色（Material You / Monet）的 LSPosed 模块。

![浅色与深色模式效果预览](docs/preview.jpg)

## 主要特点

- 跟随系统壁纸自动取色，支持浅色、深色双模式
- 字母键、功能键、顶栏、候选词条、底部导航栏以及深色模式下的候选词高亮胶囊统一适配
- 实测支持豆包输入法 `1.5.5` ~ `1.5.9`

## 使用要求

- Android 12 及以上（推荐 Android 14+，可拿到完整的 Material You 容器色板；Android 12-13 会自动使用对应系统色板）
- 官方原版豆包输入法（实测 `1.5.5` ~ `1.5.9`）
- LSPosed 框架（支持 `libxposed API 100+`）

## 安装与启用

1. 下载并安装模块 APK（也可以按下面的步骤自己编译）。
2. 打开 LSPosed 管理器，启用 **DoubaoIme Monet (LSPosed)**，作用域勾选 **豆包输入法**。
3. 到系统应用信息里强行停止“豆包输入法”，再重新调出键盘就能生效。

安装后点击桌面上的模块图标，可以查看当前系统实时提取出来的浅色/深色色卡。

## 自行编译

在 `lsp_module` 目录下执行：

```bash
# macOS / Linux
./gradlew assembleRelease

# Windows PowerShell
.\gradlew.bat assembleRelease
```

编译产物位于 `lsp_module/app/build/outputs/apk/release/app-release.apk`。

默认使用 debug 签名打包。如果需要自定义正式签名，可以在 `lsp_module/local.properties`（已加入 `.gitignore`）中配置：

```properties
sdk.dir=/path/to/Android/Sdk
signing.storeFile=your-release.jks
signing.storePassword=your_store_password
signing.keyAlias=your_key_alias
signing.keyPassword=your_key_password
```

也可以通过环境变量 `KEYSTORE_FILE`、`KEYSTORE_PASSWORD`、`KEY_ALIAS`、`KEY_PASSWORD` 传入。

## 目录结构

```text
.
├── docs/
│   └── preview.jpg            # 浅色与深色效果演示图
├── lsp_module/                # LSPosed 模块 Android / Kotlin 工程
│   └── app/src/main/java/com/monet/doubaoime/lsp/
│       ├── ModuleMain.kt         # libxposed 入口与生命周期挂载
│       ├── SkinOverlayManager.kt # ResourcesLoader 挂载管理
│       ├── ArscPatcher.kt        # 运行时最小覆盖 ARSC 构建器
│       ├── MonetPalette.kt       # 系统实时 Monet 调色板读取
│       └── MainActivity.kt       # 模块说明与当前系统色卡预览页
├── LICENSE
└── README.md
```

## 免责声明与开源协议

- 本仓库只包含开源 LSPosed 模块源码，不包含任何豆包输入法原版安装包或私有签名文件。
- 项目仅供学习研究 Android `ResourcesLoader`、资源表结构与 Material You 动态取色之用。
- 源码采用 [MIT License](LICENSE) 开源。
