# shellcheck shell=bash
# Shared helpers for android/build.sh and android/build-release.sh (Gradle native apps).

ms_pick_gradle() {
  if [ -n "${GRADLE:-}" ]; then printf '%s\n' "$GRADLE"; return 0; fi
  if [ -f ./gradlew ]; then printf '%s\n' "./gradlew"; return 0; fi
  if command -v gradle >/dev/null 2>&1; then command -v gradle; return 0; fi
  local d
  for d in /e/gradle-dist/gradle-* /c/gradle-dist/gradle-* /c/Gradle/gradle-* "$HOME"/gradle-*; do
    [ -d "$d/bin" ] || continue
    if [ -f "$d/bin/gradle.bat" ]; then printf '%s\n' "$d/bin/gradle.bat"; return 0; fi
    if [ -x "$d/bin/gradle" ]; then printf '%s\n' "$d/bin/gradle"; return 0; fi
  done
  return 1
}

ms_ensure_local_properties() {
  [ -f local.properties ] && return 0
  local sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}" s
  if [ -z "$sdk" ]; then
    for s in "E:/android-sdk" "F:/SDK" "${LOCALAPPDATA:-/nonexistent}/Android/Sdk" "$HOME/Android/Sdk"; do
      if [ -d "$s" ]; then sdk="$s"; break; fi
    done
  fi
  [ -n "$sdk" ] || return 0
  printf 'sdk.dir=%s\n' "${sdk//\\//}" > local.properties
  echo "已生成 android/local.properties -> $sdk"
}

ms_ensure_keystore() {
  [ -f debug.keystore ] && return 0
  local jh keytool=""
  if [ -n "${JAVA_HOME:-}" ]; then
    if [ -f "$JAVA_HOME/bin/keytool.exe" ]; then keytool="$JAVA_HOME/bin/keytool.exe"
    elif [ -x "$JAVA_HOME/bin/keytool" ]; then keytool="$JAVA_HOME/bin/keytool"; fi
  fi
  if [ -z "$keytool" ]; then
    jh="$(sed -n 's/^org\.gradle\.java\.home=//p' gradle.properties 2>/dev/null | head -1 | sed 's/\\:/:/g')"
    if [ -n "$jh" ]; then
      if [ -f "$jh/bin/keytool.exe" ]; then keytool="$jh/bin/keytool.exe"
      elif [ -x "$jh/bin/keytool" ]; then keytool="$jh/bin/keytool"; fi
    fi
  fi
  [ -n "$keytool" ] || keytool="$(command -v keytool 2>/dev/null || true)"
  if [ -z "$keytool" ]; then
    echo "缺少 android/debug.keystore 且找不到 keytool，请设置 JAVA_HOME 后重试" >&2
    return 0
  fi
  echo "生成调试签名 android/debug.keystore（CN=MetaStream，仅用于本地安装，正式发布请替换）"
  "$keytool" -genkeypair -keystore debug.keystore -storepass android -keypass android \
    -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=MetaStream, OU=Mobile, O=MetaStream, L=Local, C=CN" >/dev/null 2>&1 || true
}

ms_gradle_opts() {
  local opts="${GRADLE_OPTS:-}"
  if [ -n "${PROXY:-}" ]; then
    local hp="${PROXY#*://}" host port
    hp="${hp%%/*}"
    host="${hp%%:*}"
    port="${hp##*:}"
    [ "$port" = "$hp" ] && port=8080
    opts="$opts -Dhttp.proxyHost=$host -Dhttp.proxyPort=$port -Dhttps.proxyHost=$host -Dhttps.proxyPort=$port"
  fi
  case "$opts" in
    *-Dfile.encoding=*) ;;
    *) opts="$opts -Dfile.encoding=UTF-8" ;;
  esac
  printf '%s\n' "${opts# }"
}
