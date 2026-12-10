#!/system/bin/sh
# 类原生图标适配 · KernelSU 安装脚本
ui_print "*******************************"
ui_print "  类原生图标适配"
ui_print "  作者 昏与晓"
ui_print "*******************************"

set_perm_recursive "$MODPATH" 0 0 0755 0644
set_perm "$MODPATH/apk/app.apk" 0 0 0644
set_perm "$MODPATH/service.sh" 0 0 0755
set_perm "$MODPATH/action.sh" 0 0 0755
set_perm "$MODPATH/uninstall.sh" 0 0 0755

if command -v pm >/dev/null 2>&1; then
    if pm install -r -g "$MODPATH/apk/app.apk" >/dev/null 2>&1; then
        ui_print "- APP 已安装，打开『类原生图标适配』查看统计、适配清单与自检"
    else
        ui_print "- 稍后开机自动安装 APP"
    fi
fi

ui_print "- 需要 Vector / LSPosed 框架（Zygisk）保持可用"
ui_print "- 装完重启，或在 KernelSU 点『操作』切换显示模式"
