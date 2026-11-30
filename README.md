# 原子化图像压缩器（Atomize — Haoke Community Edition）

> 基于 [Team Wrmndfzzy / Atomize](https://github.com/wrmndfzzy/Atomize)（上游 `GPL-3.0-only`）二次优化与现代化的 Android 离线 PNG / WebP 光学图像压缩器，全面支持单图精修与万张至十万张级大批量离线压缩。  
> **官方下载与中文详情页**：[https://www.haoke.org/software/2b0084c050f2806f](https://www.haoke.org/software/2b0084c050f2806f)

---

## 版本信息 / Release Summary

- **当前正式版本**：`1.0.0-haoke.2`（`versionCode: 4`）
- **应用包名**：`com.wrmndfzzy.atomize.haoke`（独立浩科签名包，可与上游原版共存，支持从 `1.0.0-haoke.1` 同签覆盖升级）
- **支持系统与架构**：Android 5.0+（API 21–35），全四架构 `arm64-v8a` / `armeabi-v7a` / `x86` / `x86_64`，原生 16 KB ELF 页对齐
- **许可证**：`GPL-3.0-only`（完整保留上游作者署名与 GPL-3.0 协议，内含全部 `libimagequant 2.18.0` 与 `libpng 1.6.47` C 源码）
- **正式版签名证书 SHA-256**：`8b85e2e34a745418285e0b8c434a4a9548761f1766d8dafe1690bd2f8b5b4985`
- **正式版 APK 校验（`1.0.0-haoke.2`）**：
  - 体积：`5,091,249` 字节（4.86 MB）
  - SHA-256：`3912ad9c67eb31e09cb8087d861b1421b0a3bb33cd2444a9306789e2c83e896d`

---

## 1.0.0-haoke.2 本版重点升级 / What's New in 1.0.0-haoke.2

1. **十万张级大批量不崩溃架构（SQLite WAL 持久化队列 + 分页窗口）**
   - 移除导入阶段全量拷入缓存与全量解图，改为零拷贝流式导入并直接写入 SQLite WAL 数据库（`QueueDatabase`），由数据库 `UNIQUE(uri)` 自动去重，单批上限提升至 **200,000 张**，队列内存占用恒定为 $O(1)$。
   - `QueueAdapter` 改为 100 条/页滑动窗口分页加载（内存窗口最多保留 400 条 + 4 MB 缩略图 LruCache），大队列滚动流畅无卡顿。
2. **自适应 1–3 线程并发压缩与异常隔离**
   - `CompressionSession` 根据 CPU 核数与可用堆内存自动启用 1–3 个工作线程并行压缩（独立复用临时文件、批量事务写入数据库与历史），单张损坏或超高分辨率 OOM 严格隔离跳过，不拖垮整批任务；预处理内置 `48,000,000` 像素解码下采样保护。
3. **后台保活进度通知与强杀/重启断点续传**
   - 新增 `CompressionForegroundService`（`dataSync` 前台服务 + 有界 `PARTIAL_WAKE_LOCK` + Android 15+ `onTimeout` 安全退出），切后台或锁屏期间持续显示实时进度与一键取消。
   - 导入整目录时自动申请持久化 SAF 读权限（清空队列时自动释放），进程被强杀或意外中断后，重新打开 App 可一键**「继续压缩剩余 N 张」**，继续写入同一批次目录。
4. **超千张自动分目录输出与大批量命名/分享保护**
   - 单批超过 **1,000 张** 自动按每 1,000 张分目录输出至 `Batch_YYYYMMDD_HHmm/001`、`002`…，避免单目录堆积数万文件拖死系统相册。
   - 同名文件避重算法升级为 $O(\log N)$ 倍增探测 + 二分查找，十万张同名碰撞毫秒级去重；成品超 2,000 张自动隐藏 ZIP 打包防 ZIP32 溢出，分享引导直达输出分目录，彻底避免 `TransactionTooLargeException`。

---

## 核心特性 / Core Features

1. **原生 64 位压缩引擎现代化**：从源码编译内置 `libimagequant 2.18.0` + `libpng 1.6.47`，覆盖全四架构并满足 Android 15 16 KB ELF 页对齐。
2. **工业精密仪表美学界面（双语 + 浅色/深色）**：简体中文 / 英文实时跟随系统首选语言切换、深色模式自适应、光学取景框与 8 色真实量化色板条。
3. **目标文件体积自动二分逼近**：支持 `不限 / 200KB / 500KB / 1MB / 自定义 KB` 上限自动二分寻优。
4. **5× 双指缩放分屏对比镜**：压缩前后 1:1 坐标对齐对比，支持棋盘格 / 深色 / 浅色透明底色切换。
5. **多格式魔数导入与 PNG / WebP 双模输出**：支持 `PNG`、`JPEG`（自动矫正 EXIF 方向）与 `WebP` 导入，支持输出 `PNG`、`有损 WebP`、`无损 WebP`。
6. **最大边长等比缩放、透明留白裁剪、5 策略无损再压榨与元数据剥离**：支持 `原尺寸 / 1920 / 1280 / 800` 缩放、`0px / 4px / 8px` 透明边裁剪与 EXIF/XMP 剥离。
7. **离线历史统计与只读 Ed25519 签名更新核验**：全部图像 100% 本地离线压缩且默认保护原图；唯一联网行为为向 `https://www.haoke.org/api/client-updates/v2/Android/com.wrmndfzzy.atomize.haoke/stable` 发起只读签名版本核验。

---

## 验证摘要 / Verification Summary

- **自动化单测与静态审计**：`testDebugUnitTest` 20/20 全部通过（含 100,000 同名冲突去重、47.68 GB 格式化、自适应并发策略、配置序列化往返与 Ed25519 服务端夹具验签）；`lintRelease` 0 Errors；正式包通过 `apksigner`（V1/V2/V3）、`zipalign -c -P 16 4` 与 64 位 ELF 16 KB 页对齐检查。
- **同源 QA 真机实测（OnePlus PKG110 / Android 17）**：实测 2,500 张 RGBA PNG 流式导入（Java 堆 10.0 MB）、跨页滚动、3 线程并发压缩（约 60–65.8 张/秒，运行态 Java 堆 6.3 MB）、前台保活通知、超 2,000 张分享保护，以及中途 `force-stop` 强杀后冷启动恢复缩略图并一键续传完成 2,500/2,500 张（0 失败，自动分桶至 `Batch_.../001~003`）。
- **已知边界**：实机未直接连续跑完 100,000 张实体 PNG 全程（真机验证了跨越 1,000 分桶与 2,000 ZIP 阈值的 2,500 张全链路及强杀续传）；极少数在强杀瞬间已写入相册但尚未刷入数据库事务窗口的在途图片在续传时会按自动避重命名另存，绝不丢图或覆盖原图。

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
