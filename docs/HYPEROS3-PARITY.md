# 澎湃 3（HyperOS 3）灵动岛移植说明

目标：把澎湃 3 灵动岛的**外观**与**交互**移植进本模块，同时**保持 K40 校准的收起态几何不变**
（收起态高度、位置、宽度、孔位参数全部沿用 `IslandGeometry.Spec` 的现有值）。

## 一、本轮已落地（离线可确定部分）

| 项 | 改前 | 改后（澎湃 3） | 位置 |
|---|---|---|---|
| 岛体底色 | `argb(238,12,12,14)` 半透明灰黑 | **`rgb(0,0,0)` 纯黑不透明** | `IslandView.BG` |
| 展开卡底色 | `rgb(12,12,14)` | `rgb(8,8,10)` 近黑 | `IslandView.EXPANDED_BG` |
| 展开卡圆角 | 20dp | **26dp** | `EXPANDED_CORNER_DP` |
| 进度条高度 | 3dp | **2dp** | `SeekBar.mTrackH` |
| 进度条轨道色 | `#6A6A70` | **`#40FFFFFF`**（半透明白） | `SeekBar.mTrack` |
| 进度条拖拽点 | 5dp | **4dp** | `SeekBar.mKnobR` |
| 展开态点空白 | 无响应 | **收起** | `mCard.setOnClickListener` |
| 展开 / 收起 | 无触觉 | **CLOCK_TICK / KEYBOARD_TAP** | `haptic()` |

收起态几何（`holeWidth/ holeHeight/ mediaWidth/ chargeWidth/ collapsedHeight/ offsetX/ offsetY`）
**一个都没有改动**，K40 的校准结果保持有效。

## 二、澎湃 3 与当前实现的差距（待补）

| 能力 | 澎湃 3 | 现状 | 建议实现方式 |
|---|---|---|---|
| 通话岛 | 来电/通话中显示号码与挂断 | 无 | `TelephonyManager` + `PhoneStateListener`，模式复用验证码岛 |
| 录音/计时 | 录音时长、计时器 | 无 | `AudioManager` 录音状态 + 自维护计时器 |
| 多岛排队 | 新岛插入时其余缩为小球，可点切换 | 已有（媒体球 / 验证小球） | 基本对齐，缺“第三个岛”的排队策略 |
| 展开卡控制区 | 上一首 / 播放暂停 / 下一首 + 进度 | 已有 | 图标间距与尺寸按澎湃 3 微调 |
| 长按 | 长按岛直接进 App | 仅点击封面跳转 | 加 `setOnLongClickListener` → `openMediaApp()` |
| 手势 | 上滑收起、下滑展开 | 上滑收起；无下滑展开 | 展开态加下滑，收起态加下滑展开 |
| 动画时长 | 展开 ~240ms / 收起 ~320ms 两段式 | 240 / 320 两段式 | 已接近，待真机对比曲线 |
| 触觉 | 展开/收起/切换均有一次 | 仅展开/收起 | 补“切岛”时 `CLOCK_TICK` |

## 三、需要真机验证的项（明天做）

1. 纯黑底色在 MIUI 14 的挖孔区是否出现“黑框边缘”（玻璃贴合问题）
2. 圆角 26dp 展开卡与屏幕四角是否冲突（尤其是横屏）
3. 点空白收起是否误触（卡片内部按钮点击是否被父容器拦截）
4. 触觉反馈是否被系统“触感强度”设置屏蔽
5. 进度条 2dp 在低亮度下是否仍可见

## 四、验证清单

```bash
gradle assembleDebug            # 本地无 Android SDK，未验证编译
adb install -r app/build/outputs/apk/debug/app-debug.apk
# 手动触发：播放音乐 → 点岛展开 → 点空白 → 观察是否收起且有触觉
```

## 五、后续提案

- 把上面表格里的“通话岛 / 计时器岛”各做一个独立 `mode`（复用 `mMode` 分支：1=媒体，2=充电，3=验证码，新增 4=通话，5=计时）
- 手势层统一抽象成 `GestureArbiter`：先判轴（水平 seek / 垂直收起），再判速度（甩动直接提交），最后判阈值
