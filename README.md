# 原子化图像压缩器（Atomize — Haoke Community Edition）

> 基于 [Team Wrmndfzzy / Atomize](https://github.com/wrmndfzzy/Atomize)（上游 `GPL-3.0-only`）二次优化与现代化的 Android 离线 PNG / WebP 光学图像压缩器。  
> **官方下载与中文详情页**：[https://www.haoke.org/software/2b0084c050f2806f](https://www.haoke.org/software/2b0084c050f2806f)

---

## 版本信息 / Release Summary

- **当前正式版本**：`1.0.0-haoke.1`（`versionCode: 3`）
- **应用包名**：`com.wrmndfzzy.atomize.haoke`（独立浩科签名包，可与上游原版共存）
- **支持系统与架构**：Android 5.0+（API 21–35），全四架构 `arm64-v8a` / `armeabi-v7a` / `x86` / `x86_64`，原生 16 KB ELF 页对齐
- **许可证**：`GPL-3.0-only`（完整保留上游作者署名与 GPL-3.0 协议，内含全部 `libimagequant 2.18.0` 与 `libpng 1.6.47` C 源码）
- **正式版签名证书 SHA-256**：`8b85e2e34a745418285e0b8c434a4a9548761f1766d8dafe1690bd2f8b5b4985`
- **正式版 APK 校验（`1.0.0-haoke.1`）**：
  - 体积：`5,054,737` 字节（4.82 MB）
  - SHA-256：`04e319c6f71b3323ee27a940ac96a84ffa2bbe5bf3b72c40a6c6f324421233ae`

---

## 核心特性与浩科版增强 / Key Features

1. **原生 64 位压缩引擎现代化**
   - 移除上游过时的 32 位旧版预编译二进制，内置从源码编译的 `libimagequant 2.18.0` + `libpng 1.6.47` 原生 C 引擎，完整支持 64 位与 Android 15 16KB 页对齐。
2. **全新工业精密仪表美学界面（双语 + 浅色/深色）**
   - 以 Braun 精密光学仪器为灵感的轻量扁平化交互，内置简体中文 / 英文实时切换、深色模式自适应、光学取景框与 8 色真实量化色板条。
3. **目标文件体积自动二分逼近**
   - 支持 `不限 / 200KB / 500KB / 1MB / 自定义 KB` 上限，自动二分搜索最优量化品质参数，尽量在限定体积内保留最高清晰度。
4. **5× 双指缩放分屏对比镜**
   - 支持压缩前后同坐标 1:1 分割线拖动对比与双指放大检查，支持棋盘格 / 深色 / 浅色透明底色切换。
5. **多格式魔数导入与 PNG / WebP 双模输出**
   - 支持直接导入 `PNG`、`JPEG`（自动矫正 EXIF 方向）与 `WebP`，可输出 `PNG`、`有损 WebP` 或 `无损 WebP`。
6. **最大边长等比缩放与原生元数据剥离**
   - 支持 `原尺寸 / 1920 / 1280 / 800` 等比缩放，默认安全剥离 `EXIF / XMP / 文本注释块` 以保护隐私并减少无效字节。
7. **一键裁剪四周透明留白**
   - 自动扫描透明通道边界并支持 `0px / 4px / 8px` 安全边距，适合图标、贴纸与 UI 切图无损减重。
8. **原生 5 策略 PNG 极致无损再压榨**
   - 在 JNI 原生层对量化后的 PNG 自动尝试 5 种滤波与 zlib 策略择优，在画质完全不变的前提下进一步压小体积。
9. **整目录批量导入、ZIP 打包与离线历史统计**
   - 基于 Android SAF 支持整文件夹导入、批量原图保护输出、一键打包 ZIP 分享，并内置纯本地离线压缩历史与累计释放空间统计面板。
10. **只读 Ed25519 签名更新核验**
    - 仅向 `https://www.haoke.org/api/client-updates/v2/Android/com.wrmndfzzy.atomize.haoke/stable` 发起只读检查，严格验签公钥、应用包名、签名证书指纹与防回滚检查点，不后台静默下载安装。

---

## 本地构建说明 / Build From Source

### 环境要求
- JDK 17 或 JDK 21
- Android SDK（`compileSdk 35`、`build-tools 35.0.0`、`NDK 28.2.13676358`、`CMake 3.22.1`）

### 构建调试版 / 运行单元测试
```bash
./gradlew testDebugUnitTest assembleDebug
```

### 构建自定义签名正式版
通过环境变量注入您自己的 PKCS#12 签名库信息（仓库内不含任何私钥或口令）：
```bash
export ATOMIZE_KEYSTORE_PATH=/path/to/your-release.p12
export ATOMIZE_KEYSTORE_ALIAS=your-alias
export ATOMIZE_STORE_PASS=...
export ATOMIZE_KEY_PASS=...
./gradlew assembleRelease
```

---

## 致谢与许可证 / Attribution & License

- 上游原项目：[wrmndfzzy/Atomize](https://github.com/wrmndfzzy/Atomize)（Team Wrmndfzzy，基于 commit `73733193`）
- 内置原生开源依赖：`libimagequant 2.18.0`（GPL-3.0-or-later）、`libpng 1.6.47`（libpng license）、`BouncyCastle`（MIT）、`AndroidX` / `Material Components`（Apache-2.0）
- 本仓库按 **GNU General Public License v3.0 only (`GPL-3.0-only`)** 发布，详见 [LICENSE](LICENSE)。
