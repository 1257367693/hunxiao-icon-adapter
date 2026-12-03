#!/system/bin/sh
# 开机后：确保 APP 已安装、框架里已启用、默认配置就绪
MODDIR=${0%/*}
APK="$MODDIR/apk/app.apk"
PKG=io.github.naticon
CLI=/data/adb/modules/zygisk_vector/cli

i=0
while [ "$(getprop sys.boot_completed)" != "1" ] && [ $i -lt 120 ]; do
    sleep 2
    i=$((i + 1))
done
sleep 6

# 1) 默认配置
[ -z "$(getprop persist.naticon.mode)" ] && setprop persist.naticon.mode 1
[ -z "$(getprop persist.naticon.fill)" ] && setprop persist.naticon.fill 86

# 2) 补装 APP
if ! pm list packages 2>/dev/null | grep -q "package:$PKG"; then
    pm install -r -g "$APK" >/dev/null 2>&1
    sleep 2
    pm list packages 2>/dev/null | grep -q "package:$PKG" || pm install -r -g "$APK" >/dev/null 2>&1
fi

# 3) 在 Vector / LSPosed 框架中启用并设置作用域
if [ -x "$CLI" ]; then
    "$CLI" modules enable "$PKG" >/dev/null 2>&1
    if ! "$CLI" scope ls "$PKG" 2>/dev/null | grep -q "com.android.systemui"; then
        "$CLI" scope set "$PKG" com.android.systemui/0 >/dev/null 2>&1
    fi
fi

exit 0
