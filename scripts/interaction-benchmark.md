# 浏览器日常交互基准

仅在可丢弃的 Android 模拟器上运行。测试会打开本地 HTTP 页面并写入模拟器内的浏览记录，使用同一份源码编译的 Debug 应用和测试 APK。先让模拟器完成开机，保持屏幕解锁，测试期间不要并行编译、录屏或操作屏幕。

```sh
./gradlew assembleDebug :app:assembleDebugAndroidTest
adb -s emulator-5586 install -r app/build/outputs/apk/debug/app-debug.apk
adb -s emulator-5586 install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
python3 scripts/interaction-benchmark.py emulator-5586 /tmp/oms-interaction-run-01
```

每次指定新的输出目录。脚本保留测试原始输出、逐次样本和汇总。测试中断、错页、丢失样本会失败。加 `--strict` 可在任一耗时或滚动预算超标时返回非零退出码。App PSS 只记录趋势，未设置自动门槛。

| 指标 | 起止点 | 采样和目标 |
| --- | --- | --- |
| focus_ms | 地址栏点击回调至编辑框获得焦点，不含键盘弹出动画 | 预热 1 次，20 次 P95 ≤ 100 ms |
| go_to_get_ms | 提交本地网址至回环服务器读到请求行 | 同上 |
| grid_ms | 标签按钮点击回调至标签面板所在窗口提交首帧，不含展开动画完成时间 | 同上 |
| switch_ms | 已加载标签被选中至其 WebView 挂载后的窗口帧提交 | 20 个测试标签循环切换 100 次，P95 ≤ 150 ms |
| scroll_frame_ms | 长文上下各滑动 4 次，采集应用窗口 FrameMetrics.TOTAL_DURATION | 总耗时超过单帧预算的比例 < 3%，同时记录丢失的帧报告数 |
| app_pss_kib | 切换前和每 20 次切换后的 Debug.getPss | 6 个采样点，不含独立 WebView 渲染进程 |

四项耗时用单调时钟计算。P95 采用最近秩，20 个样本取第 19 小。切换时校验目标 URL 和活动标签。焦点和首帧通过应用内事件计时，无障碍接口用于驱动操作和检查结果。滚动数据反映应用窗口，不等于网页内容的实际显示帧率。

对比两版时保持 AVD、分辨率、GPU、WebView 版本、构建类型和初始会话相同。软件渲染的数字不能用于预测真机帧率。冷启动恢复使用独立的 [阅读基准](reading-benchmark/README.md)。
