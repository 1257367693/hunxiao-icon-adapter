# 昏与晓-图标适配

**作者：YUXU**

把 **App 的桌面图标**用作状态栏通知图标（彩色、圆角），专治国产 App 通知图标在状态栏被渲染成
**白/黑方块** 的问题；系统已有适配的单色线条图标 **保持原状不动**。

- 已验证环境：Redmi 25053RT47C（onyx）/ Android 17 / HyperOS V816
- 依赖框架：Vector v2.2（Xposed 兼容框架，随 Zygisk Next 运行）
- 注入作用域：`com.android.systemui`（只改状态栏，不进任何 App 进程）
- 当前版本：**v1.2.0**（修复剪影模式把满幅图标压成白块的问题）

---

## 一、效果与判定规则

系统把通知小图标当"单色蒙版"来画，所以彩色/满幅图标必然变成实心方块。模块在图标第一次出现时
渲染成位图做像素分析：

| 原图标特征 | 结果 |
|---|---|
| 带彩色（非灰像素 ≥ 2%） | 会被染成实心块 → **替换为桌面图标** |
| 实心块（不透明像素占包围盒 ≥ 86%） | 已经是方块/实心圆 → **替换为桌面图标** |
| 空图标（无可见像素） | 显示异常 → **替换为桌面图标** |
| 干净的单色线条/剪影 | 已适配 → **保持原样** |

替换用的 Drawable 是自定义实现，会**忽略系统下发的单色滤镜**，所以颜色能保留；
非自适应（老式方形 PNG）图标会补一层圆角遮罩，和系统图标观感统一。

判定结果按「包名 + 资源 ID / 位图指纹」缓存，同一图标不会重复计算。

---

## 二、APP 界面（Material You）

打开「昏与晓-图标适配」可以看到：

- **运行统计**：已适配 / 已替换 / 共扫描（分开计数），支持刷新与清零
- **显示模式**：关闭 / 彩色图标 / 单色剪影，点一下即时切换
- **自检**：一键发送三条测试通知（彩色图标、单色图标、资源图标），直接验证效果
- **最近适配记录**：最近 20 条「应用图标 + 名称 + 包名 + 时间 + 判定标签」

配色取自系统的 Material You 动态色板（`android.R.color.system_*`），跟随壁纸与深浅色模式变化。

统计与记录通过 `/sdcard/Android/media/io.github.naticon/stats.json` 传递，
**APP 侧无需 root 即可读取**；只有切换模式想要"立刻生效"时才需要 su 重启系统界面。

---

## 三、文件清单

| 文件 | 说明 |
|---|---|
| `昏与晓-图标适配-KSU-v1.2.0.zip` | **KernelSU 模块包**（推荐，直接刷入） |
| `昏与晓-图标适配.apk` | 模块本体（Vector/LSPosed 的 Xposed 模块 + 管理界面） |
| `ksu/` | 模块脚本（module.prop / customize.sh / service.sh / action.sh / uninstall.sh） |
| `src/` | Java 源码（MainHook 判定逻辑、MainActivity 界面、FixedBitmapDrawable） |
| `res/` | Material You 界面资源与启动图标 |
| `scripts/` | 构建用 Python 小工具（APK 组包、模块打包、DEX 解析、PNG 裁剪） |
| `testapp/` | 验证用测试 App（三种图标类型一键投放） |
| `build.sh` | 一键构建（aapt2 → javac → d8 → 组包 → 签名） |

模块 zip 内容：

```
module.prop     模块信息（名称：昏与晓-图标适配，作者：YUXU）
customize.sh    刷入时安装 APP、设权限
service.sh      开机后补装 APP、在 Vector 中自动启用并设作用域
action.sh       KernelSU『操作』按钮：循环切换显示模式
uninstall.sh    卸载清理
apk/app.apk     模块本体
```

---

## 四、安装

**方式 A：KernelSU（推荐）**

1. KernelSU 管理器 → 模块 → 从本地安装 → 选 `昏与晓-图标适配-KSU-v1.2.0.zip`
2. 重启（或点模块『操作』按钮）
3. 无需手动配置：`service.sh` 会自动装 APP、在 Vector 启用模块并把作用域设为 `com.android.systemui`

**方式 B：手动**

1. `adb install 昏与晓-图标适配.apk`
2. Vector / LSPosed 管理器 → 模块 → 勾选「昏与晓-图标适配」
3. 作用域只勾 **系统界面（com.android.systemui）**
4. `adb shell su -c 'killall com.android.systemui'`

---

## 五、配置

改完重启系统界面生效（`killall com.android.systemui`）。

| 属性 / 文件 | 默认 | 说明 |
|---|---|---|
| `persist.naticon.mode` | `1` | `0` 关闭 / `1` 彩色圆角 / `2` 单色剪影（也可用 APP 内按钮） |
| `persist.naticon.debug` | `0` | `1` 输出每个图标的判定日志 |
| `persist.naticon.fill` | `86` | 实心块判定阈值（%），越大越宽容 |
| `persist.naticon.force` | `0` | `1` 忽略判定，全部替换 |
| `persist.naticon.block` | 空 | 跳过的包名，逗号分隔 |
| `persist.naticon.dump` | 空 | 填包名（或 `1`）把最终用的位图导出成 PNG，排查"画出来到底是什么" |

```bash
# 看判定日志
adb logcat | grep NatIcon            # 或
adb shell su -c 'tail -f /data/adb/lspd/log/verbose_*.log | grep NatIcon'
```

---

## 六、已知限制

1. **风格差异**：彩色图标与系统单色状态栏不一样，这是"要彩色"的必然代价。
   剪影模式（`mode=2`）**只作用于背景透明的线条图标**；满幅彩色图标压成剪影会变成整块白色，
   所以会自动回退为彩色——白方块正是这么来的，v1.2.0 已修复。
2. **通知分组**：同一 App 多条通知在状态栏只显示系统提供的"组图标"，不属于 App 自身图标，故不处理。
3. **系统通知不处理**：`android` / `com.android.systemui` 的图标一律跳过，避免影响信号、电量等。
4. **URI 类型图标不处理**：加载需跨进程读取，为不在 UI 线程冒险，保持原样。
5. **跨包取图需要可见性**：Android 11+ 的应用可见性限制会让 `getApplicationIcon` 抛
   `NameNotFoundException`（模块已声明 `QUERY_ALL_PACKAGES`；系统界面本身不受影响）。

---

## 七、紧急关闭 / 卸载

```bash
# 临时关闭（无需重启手机）
adb shell su -c 'setprop persist.naticon.mode 0; killall com.android.systemui'

# 彻底卸载
KernelSU 里删除模块 → 重启
```

所有 hook 都有异常兜底，单个 App 图标异常不会导致系统界面崩溃；模块失效时只会退回系统原图标。

---

## 八、重新编译

不需要 Gradle / Android Studio，直接命令行：

```bash
bash build.sh                                   # 产出 昏与晓-图标适配.apk
cp 昏与晓-图标适配.apk ksu/apk/app.apk
python scripts/mkzip.py ksu 昏与晓-图标适配-KSU-v1.2.0.zip
```

`tools/` 下需自备工具链（未提交到仓库，体积太大）：

```
tools/
├── jdk-17.0.21.1+2/        JDK 17
├── android-14/             build-tools（aapt2 / d8 / zipalign / apksigner）
├── android-35/android.jar  android.jar
└── xposed-api-82.jar       Xposed API（de.robv.android.xposed:api:82）
```

`build.sh` 会自动识别 MSYS/Git Bash 与 Linux/macOS，首次运行若无签名证书会自动生成
`tools/naticon.jks`（debug 用途，请勿用于正式发布）。

---

## 九、开源协议

MIT License © 2026 YUXU — 详见 [LICENSE](LICENSE)。

