# Voinalyzer CMP

**100% 本地离线、隐私优先的跨性别嗓音训练多维声学评估工具 — Kotlin Compose Multiplatform + Material Design 3 原生跨平台版（Android + Desktop JVM）。**

> 桌面 Python/Praat/Tauri 主线仓库见：[ShinoKurosaki/voinalyzer](https://github.com/ShinoKurosaki/voinalyzer)

## 核心特性

- **100% 本地离线 & 零上传**：所有录音采集、DSP 声学计算、ONNX 神经增强与历史记录均在本机完成。
- **纯 Kotlin Multiplatform 声学引擎 (`commonMain`)**：
  - 音高（Pitch）：两遍自适应 + Viterbi 平滑 F0 追踪、目标带命中率、音高跨度
  - 声道尺寸（Size）：Burg LPC 共振峰（F1–F4 & 带宽 B1–B4）、估算声道长度（VTL）、共鸣亮度分
  - 声音重量（Weight）：Iseli-Alwan `H1* - H2*` 共振峰补偿、LTAS Alpha Ratio、自适应频谱倾斜、CPPS、HNR
  - 饱满度平衡（Fullness）：尺寸 × 重量二维象限与自然平衡带
  - 风格、构音与中文语调：清擦音频谱重心（COG）、近似元音空间（VSA）、起音时间、去字调中文宏观语调、气泡音与鼻化度（A1–P0）
  - 稳定性、健康与高阶声学：时间轴漂移、换声断层、波形周期级 Jitter/Shimmer、IAIF 声门开商（OQ/NAQ）、梨状窝零点、Bark 尖锐度、VOT 与呼吸群
- **双端原生音频与可选 ONNX 增强**：
  - Android：`AudioRecord(AudioSource.UNPROCESSED, 48kHz)` 绕过系统美声/降噪；支持 `onnxruntime-android`（Silero VAD v5 / wav2vec2）
  - Desktop JVM：`javax.sound.sampled` 48kHz 原生采集；支持 `onnxruntime-jvm`
- **原生 Material Design 3 UI**：低饱和板岩灰主题、小圆角设计、4 个纯 Compose `Canvas` 交互图表（实时 F0 曲线、饱满度象限、六大支柱雷达图、时间轴漂移曲线）。

## 构建与运行

需要 **JDK 17 / 21** 与 **Android SDK (API 35)**。

```bash
# 运行 Kotlin Multiplatform DSP 单元测试
./gradlew :composeApp:desktopTest

# 编译 Android Debug APK
./gradlew :composeApp:assembleDebug

# 运行 Desktop JVM 预览窗口
./gradlew :composeApp:run
```

## License

MIT License
