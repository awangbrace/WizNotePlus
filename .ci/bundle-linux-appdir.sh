#!/usr/bin/env bash
# Bundle Qt runtime and non-glibc shared libraries into an AppDir without
# relying on linuxdeployqt (which silently copies nothing on Ubuntu 24.04 CI).
#
# Usage: QTLIBDIR=... QTPLUGINS=... bundle-linux-appdir.sh <AppDir>
set -euo pipefail

APPDIR="${1:?usage: $0 <AppDir>}"
APPDIR="$(cd "$APPDIR" && pwd)"
BIN_DIR="$APPDIR/usr/bin"
LIB_DIR="$APPDIR/usr/lib"
PLUGIN_DIR="$APPDIR/usr/plugins"

QTLIBDIR="${QTLIBDIR:-$(qmake -query QT_INSTALL_LIBS)}"
QTPLUGINS="${QTPLUGINS:-$(qmake -query QT_INSTALL_PLUGINS)}"
echo "QTLIBDIR=$QTLIBDIR"
echo "QTPLUGINS=$QTPLUGINS"

mkdir -p "$LIB_DIR" "$PLUGIN_DIR"

# Qt plugins needed by a Qt Widgets + WebEngine desktop app.
PLUGIN_SUBDIRS=(
  platforms
  xcbglintegrations
  platforminputcontexts
  platformthemes
  imageformats
  iconengines
  printsupport
  sqldrivers
  bearer
  egldeviceintegrations
  wayland-decoration-client
  wayland-graphics-integration-client
  wayland-shell-integration
)
for d in "${PLUGIN_SUBDIRS[@]}"; do
  if [ -d "$QTPLUGINS/$d" ]; then
    mkdir -p "$PLUGIN_DIR/$d"
    cp -a "$QTPLUGINS/$d/." "$PLUGIN_DIR/$d/"
  fi
done

# Print shared library paths required by one ELF file, resolving symlinks.
elf_deps() {
  local f="$1"
  [ -f "$f" ] || return 0
  head -c 4 "$f" 2>/dev/null | grep -q $'\x7fELF' || return 0
  ldd "$f" 2>/dev/null | awk '
    /=>/ && $3 ~ /^\// { print $3 }
    !/=>/ && $1 ~ /^\// { print $1 }
  '
}

# Never bundle the glibc core (it must match the host) nor GPU driver libraries
# (they are loaded by the host's X/DRM stack).
should_skip() {
  local base="$1"
  case "$base" in
    libc.so*|libm.so*|libpthread.so*|libdl.so*|librt.so*|ld-linux*|libresolv.so*|libutil.so*|libnsl.so*|libanl.so*|libthread_db.so*|libBrokenLocale.so*|libc_malloc_debug.so*|libmvec.so*) return 0 ;;
    libGL.so*|libGLX*.so*|libGLdispatch.so*|libEGL.so*|libGLESv*.so*|libOpenGL.so*|libcuda*.so*|libnvidia*.so*) return 0 ;;
  esac
  return 1
}

# Iteratively copy missing dependencies of all ELFs already inside the AppDir.
# Copying a library can pull in further libraries, so loop until nothing changes.
round=0
while :; do
  round=$((round + 1))
  new=0
  while IFS= read -r elf; do
    while IFS= read -r dep; do
      [ -n "$dep" ] || continue
      base="$(basename "$dep")"
      if should_skip "$base"; then continue; fi
      if [ ! -e "$LIB_DIR/$base" ]; then
        cp -L "$dep" "$LIB_DIR/$base"
        echo "bundle: $base <- $dep"
        new=$((new + 1))
      fi
    done < <(elf_deps "$elf" | sort -u)
  done < <(find "$APPDIR/usr" -type f \( -name 'WizNotePlus' -o -name 'QtWebEngineProcess' -o -name '*.so' -o -name '*.so.*' \) | sort)
  if [ "$new" -eq 0 ]; then break; fi
  if [ "$round" -ge 10 ]; then echo "bundle: too many dependency rounds" >&2; exit 1; fi
done

# Qt configuration. Qt resolves these relative to the qt.conf's own directory
# (the app dir): usr/bin/qt.conf Prefix=.. -> usr/, Data=. -> usr/resources.
# QtWebEngineProcess lives in usr/libexec and needs its own qt.conf so it also
# resolves resources and locales inside the AppDir.
cap_qr_tmp="$(mktemp)"
cat > "$cap_qr_tmp" <<'QTCONF'
[Paths]
Prefix=..
Data=.
Libraries=lib
LibraryExecutables=libexec
Plugins=plugins
Translations=translations
QTCONF
cp "$cap_qr_tmp" "$BIN_DIR/qt.conf"
mkdir -p "$APPDIR/usr/libexec"
cp "$cap_qr_tmp" "$APPDIR/usr/libexec/qt.conf"
rm -f "$cap_qr_tmp"

# QtWebEngine resolves resources via QLibraryInfo::DataPath + "/resources" and
# locales via TranslationsPath + "/qtwebengine_locales". Fail loudly if they
# are missing, because the application would start with a broken WebEngine.
for required in \
  "$APPDIR/usr/resources/qtwebengine_resources.pak" \
  "$APPDIR/usr/translations/qtwebengine_locales" \
  "$APPDIR/usr/libexec/QtWebEngineProcess"; do
  if [ ! -e "$required" ]; then
    echo "ERROR: missing bundled QtWebEngine file: $required" >&2
    exit 1
  fi
done

# Ensure the critical Qt runtime is actually present.
for f in libQt5Core.so.5 libQt5Gui.so.5 libQt5Widgets.so.5 libQt5Network.so.5 libQt5Sql.so.5; do
  if [ ! -e "$LIB_DIR/$f" ] && [ -e "$QTLIBDIR/$f" ]; then
    cp -L "$QTLIBDIR/$f" "$LIB_DIR/$f"
    echo "bundle(qt explicit): $f"
  fi
done

if ! ls "$LIB_DIR"/libQt5WebEngine*.so.5 >/dev/null 2>&1; then
  echo "WARNING: no QtWebEngine core library was bundled from ldd; checking QTLIBDIR" >&2
  for f in "$QTLIBDIR"/libQt5WebEngineCore.so.5*; do
    [ -e "$f" ] && cp -L "$f" "$LIB_DIR/$(basename "$(readlink -f "$f")")"
  done
fi

# Verify every ELF resolves its dependencies and Qt comes from inside the AppDir.
fail=0
while IFS= read -r elf; do
  missing=$(LD_LIBRARY_PATH="$LIB_DIR:${LD_LIBRARY_PATH:-}" ldd "$elf" 2>&1 | grep 'not found' || true)
  if [ -n "$missing" ]; then
    echo "ERROR: unresolved deps for $elf:" >&2
    echo "$missing" >&2
    fail=1
  fi
done < <(find "$APPDIR/usr" -type f \( -name 'WizNotePlus' -o -name 'QtWebEngineProcess' -o -name '*.so' -o -name '*.so.*' \) | sort)
if [ "$fail" -ne 0 ]; then exit 1; fi

# Report Qt resolution for the main binary.
echo "--- resolved Qt libs for WizNotePlus ---"
LD_LIBRARY_PATH="$LIB_DIR:${LD_LIBRARY_PATH:-}" ldd "$BIN_DIR/WizNotePlus" | grep -E 'libQt5|libicu|not found' | head -30 || true
echo "bundled libraries: $(ls "$LIB_DIR" | wc -l)"
du -sh "$APPDIR/usr/lib" "$APPDIR/usr/plugins"
