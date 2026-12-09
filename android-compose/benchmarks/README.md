# Android 性能基准

在 `android-compose` 目录使用 CMD。为 `JAVA_HOME` 和 `ANDROID_HOME` 指定本机 JDK 21 与 Android SDK。连接 API 33 或更高的设备，并用 `adb devices -l` 确认目标。

```bat
gradlew.bat :benchmarks:compileBenchmarkKotlin :benchmarks:assembleBenchmark :app:assembleBenchmark --no-daemon
```

只连接目标设备。以下命令采集 Offline Demo 的启动、会话与设置路径，然后运行三项测量。

```bat
gradlew.bat :benchmarks:collectNonMinifiedBenchmarkBaselineProfile -Pandroid.testInstrumentationRunnerArguments.class=com.lumi.agentpocket.benchmarks.BaselineProfileGenerator --no-daemon
gradlew.bat :benchmarks:connectedBenchmarkAndroidTest -Pandroid.testInstrumentationRunnerArguments.androidx.benchmark.enabledRules=Macrobenchmark --no-daemon
```

采集任务生成未混淆 Benchmark 变体的 Baseline Profile。启动测试以首页设置按钮出现为就绪信号，分别使用 `CompilationMode.None` 与 `CompilationMode.Partial`。滚动测试在 Offline Demo 就绪后测量首页列表的帧耗时。采集的 Profile、测量报告与 Perfetto 跟踪位于 `benchmarks/build/outputs/connected_android_test_additional_output`。

Benchmark 安装包使用 `com.pocketcove.app.benchmark` 和调试签名，应用数据与日用 App 隔离。在模拟器上验证用例时，为 Gradle 命令追加 `-Pandroid.testInstrumentationRunnerArguments.androidx.benchmark.suppressErrors=EMULATOR`。实体设备用于性能对比。
