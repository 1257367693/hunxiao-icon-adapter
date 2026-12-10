#!/system/bin/sh
# KernelSU『操作』按钮：循环切换显示模式
cur=$(getprop persist.naticon.mode)
if [ -f /sdcard/Android/media/io.github.naticon/mode ]; then
    cur=$(cat /sdcard/Android/media/io.github.naticon/mode)
fi
[ -z "$cur" ] && cur=1

case "$cur" in
1) next=2; desc="单色剪影" ;;
2) next=0; desc="已关闭" ;;
*) next=1; desc="彩色圆角图标" ;;
esac

setprop persist.naticon.mode "$next"
mkdir -p /sdcard/Android/media/io.github.naticon
echo "$next" > /sdcard/Android/media/io.github.naticon/mode
killall com.android.systemui 2>/dev/null

echo "类原生图标适配 · 作者 昏与晓"
echo "当前模式：$desc（mode=$next）"
echo ""
echo "可调项（改完重启系统界面即生效）："
echo "  persist.naticon.debug=1   输出判定日志"
echo "  persist.naticon.fill=86   实心块判定阈值(%)"
echo "  persist.naticon.force=1   忽略判定，全部替换"
echo "  persist.naticon.block=com.a,com.b   跳过指定应用"
echo ""
echo "统计、应用适配清单与最近记录：打开 APP「类原生图标适配」查看"
