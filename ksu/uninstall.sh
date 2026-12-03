#!/system/bin/sh
# 卸载时清理
pm uninstall io.github.naticon >/dev/null 2>&1

# 复位配置
setprop persist.naticon.mode 0 2>/dev/null

# 重启系统界面，让图标恢复系统样式
killall com.android.systemui 2>/dev/null

exit 0
