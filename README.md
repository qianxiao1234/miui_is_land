# MIUI is Land（米岛）

一个面向 MIUI 14 / Android 13 的[LSPosed](https://github.com/LSPosed/LSPosed) 模块（API 102），在屏幕前置摄像头挖孔区域实现灵动岛风格的动态交互胶囊，并支持多岛共存。

## 功能

- **多岛共存**：媒体、充电、验证码可同时存在。新验证码弹出时媒体缩成左侧圆形封面小球，点击小球可切换主岛；验证码则缩成右侧绿色「验」小球。
- **音乐与媒体**：收起态显示封面/律动与歌词，展开态为仿控制中心卡片，支持封面点击跳 App、进度条拖动 seek。
- **歌词**：收起态单行歌词按挖孔左右拆分显示；展开态三行滚动歌词，当前行高亮。（见下方依赖说明）
- **充电提示**：接入电源或快充时展示电量与状态。
- **短信验证码**：hook MIUI 自身识别结果，上岛显示并支持一键复制；展开显示识别码与按钮。
- **设置**：内嵌于系统设置「通知与控制中心 → 灵动岛」，包含总开关、各功能开关、尺寸设置、挖孔位置与尺寸校准、恢复默认、调试模式（中心圈、展开后不自动折叠、示例开关）。设置项写值即主动通知生效，不依赖轮询。
- **交互**：收起态左右滑动可暂时收起/再滑恢复，按岛类型独立记录；各岛有独立显示时长规则。

## 歌词功能依赖

灵动岛歌词依赖 [SuperLyric](https://github.com/HChenX/SuperLyric) 提供歌词数据。

**需要歌词功能请先安装 SuperLyric**，并在 LSPosed 中启用、勾选对应作用域。未安装时设置页中「灵动岛歌词」开关会置灰并提示「未安装 SuperLyric 无法启用」，其余功能不受影响。

## 编译

- Gradle 8.11.1 + Android SDK 35，JDK 21。
- 歌词 API 以本地 AAR 形式置于 `app/libs/SuperLyricApi-4.0.aar`，无需联网拉取。

```bash
gradle assembleDebug
```

## 作用域

- `com.android.systemui`
- `com.android.settings`
- `com.android.mms`

## 感谢名单

- [@miaoyu114514-coder](https://github.com/miaoyu114514-coder) —— 所参考的灵动岛源码作者
