import sys, zipfile, os
base, out, dex = sys.argv[1:4]
rest = sys.argv[4:]
with zipfile.ZipFile(base) as zin, zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED) as zout:
    for it in zin.infolist():
        zout.writestr(it, zin.read(it.filename))
    zout.write(dex, 'classes.dex')
    for pair in rest:
        if pair == '-':
            continue
        zout.write(pair, 'assets/xposed_init')
print('packed', out, os.path.getsize(out))
