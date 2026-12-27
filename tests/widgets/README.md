# Android 界面回归

这组用例直接运行应用的控件和弹窗。它检查窄屏及常规宽度的导航、标题、操作按钮、连接历史、输入校验、禁用菜单、读屏状态、深浅色对比度和长内容弹窗。测试打开应用设置页，不会建立设备会话或执行 USB 操作。

## 如何运行

使用可丢弃的 Android 8.0 及以上模拟器。需要 JDK 17 或更新版本、Android SDK Platform 35、Build Tools 35.0.0、platform-tools 和 zip。先启动模拟器，再从仓库根目录执行以下命令，将示例序列号替换为自己的测试模拟器。

```sh
export ANDROID_HOME=/path/to/android-sdk
export ANDROID_SERIAL=emulator-5554
export BUILD_DIR=build/ui-refresh
APK_SIGNING_MODE=unsigned bash tools/build-apk.sh
bash tests/widgets/run.sh
```

脚本为本地测试创建独立签名，在指定模拟器上安装或更新应用及测试 APK。已安装其他签名的同包名应用时，Android 会拒绝覆盖。请使用干净的测试模拟器。可通过 `ADB` 和 `ANDROID_ADB_SERVER_PORT` 指定 adb 路径和端口。

运行成功会输出 `WIDGETS_PASSED` 和断言数量。弹窗高度检查使用当前模拟器的实际窗口。导航和标题尺寸检查分别构造不同宽度。短窗口测试把弹窗高度限制在 134dp，并检查应用搜索页在 640 × 134dp、240 × 240dp 和 360 × 600dp 下的结果区与操作按钮。模拟器默认字号与从左到右布局是这组断言的基准。

## 手动复查

- 把字号调到 130%，观察连接页、应用选择和远控设置。配对码或端口错误时，应保留另一个输入框的内容。
- 在分区预设列表打开时切换系统深浅色，选择 boot 或 recovery 后确认只显示当前预设。选择「自定义分区」时应显示输入框，再选预设应收起输入框，清除旧输入和错误提示。此项无需连接设备或刷写。
- 在横屏弹窗中打开软键盘，滚动正文，检查输入框、取消和确认按钮是否可达。
- 在授权测试设备上复核 USB 授权、系统文件选择器、三键导航和手势导航的边距。
