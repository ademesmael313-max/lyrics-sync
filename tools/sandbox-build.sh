#!/bin/bash
# Dependency-free build of this app without Gradle (no Android SDK or Maven here).
#
# Needs: a JRE + JDK keytool, and these one-time downloads:
#   aapt2 ................ pip install aapt2            (binary at aapt2/bin/Linux/aapt2)
#   android.jar .......... github.com/Sable/android-platforms -> android-34/android.jar
#   Kotlin 2.5.0 ......... npm pack kotlin-compiler@2.5.0   (lib/kotlin-compiler.jar)
#   d8 + apksigner ....... github.com/screetsec/TheFatRat tools/android-sdk/lib/{d8,apksigner}.jar
#   jdk4py ............... pip install jdk4py            (JRE; keytool for the keystore)
#
# Usage: VERSION_CODE=19 VERSION_NAME=3.5.0 tools/sandbox-build.sh
set -e
JAVA=${JAVA:-java}
AAPT2=${AAPT2:?path to aapt2}
ANDROID_JAR=${ANDROID_JAR:?path to android.jar}
KOTLINC_LIB=${KOTLINC_LIB:?path to the Kotlin lib directory}
D8_JAR=${D8_JAR:?path to d8.jar}
APKSIGNER_JAR=${APKSIGNER_JAR:?path to apksigner.jar}
KS=${KS:-$HOME/debug.keystore}
REPO=$(cd "$(dirname "$0")/.." && pwd)
OUT=${OUT:-$REPO/build/sandbox}
rm -rf "$OUT" && mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex"

# The manifest's package attribute is stripped in the repo (AGP supplies it).
python3 - "$REPO/app/src/main/AndroidManifest.xml" "$OUT/AndroidManifest.xml" <<'PY'
import sys
s = open(sys.argv[1]).read()
if 'package=' not in s.split('>')[0]:
    s = s.replace('<manifest ', '<manifest package="com.lyricssync.app" ', 1)
open(sys.argv[2], 'w').write(s)
PY

"$AAPT2" compile --dir "$REPO/app/src/main/res" -o "$OUT/res.zip"
"$AAPT2" link -o "$OUT/base.apk" -I "$ANDROID_JAR" --manifest "$OUT/AndroidManifest.xml" \
  --java "$OUT/gen" --min-sdk-version 26 --target-sdk-version 36 \
  --version-code "${VERSION_CODE:-19}" --version-name "${VERSION_NAME:-3.5.0}" "$OUT/res.zip"

# R.java -> R.kt: the sandbox JRE has no javac, and R is nothing but int constants.
python3 - "$OUT/gen" "$OUT/gen/R.kt" <<'PY'
import os, re, sys
src = open(os.path.join(sys.argv[1], 'com/lyricssync/app/R.java')).read()
body = src[src.index('{') + 1:src.rindex('}')]
out = ["package com.lyricssync.app", "", "@Suppress(\"unused\")", "object R {"]
for m in re.finditer(r'public static (?:final )?class (\w+)\s*\{(.*?)\}', body, re.S):
    out.append("    object %s {" % m.group(1))
    for c in re.finditer(r'public static (?:final )?int (\w+)\s*=\s*([\w.]+);', m.group(2)):
        out.append("        const val %s = %s" % (c.group(1), c.group(2)))
    out.append("    }")
out.append("}")
open(sys.argv[2], 'w').write("\n".join(out) + "\n")
PY

find "$REPO/app/src/main/java" -name '*.kt' > "$OUT/sources.txt"
echo "$OUT/gen/R.kt" >> "$OUT/sources.txt"
"$JAVA" -Xmx3g -cp "$KOTLINC_LIB/kotlin-compiler.jar" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -no-stdlib -no-reflect -jvm-target 11 -language-version 2.2 -api-version 2.2 \
  -classpath "$ANDROID_JAR:$KOTLINC_LIB/kotlin-stdlib.jar" \
  -d "$OUT/classes" @"$OUT/sources.txt"

"$JAVA" -cp "$D8_JAR" com.android.tools.r8.D8 --release --min-api 26 \
  --lib "$ANDROID_JAR" --output "$OUT/dex" \
  $(find "$OUT/classes" -name '*.class') "$KOTLINC_LIB/kotlin-stdlib.jar"

unzip -o -q "$OUT/base.apk" -d "$OUT/apk"
cp "$OUT/dex/classes.dex" "$OUT/apk/classes.dex"
(cd "$OUT/apk" && zip -q -r -X ../unsigned.apk .)

[ -f "$KS" ] || "$JAVA_HOME/bin/keytool" -genkeypair -keystore "$KS" -storepass android \
  -keypass android -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
  -dname "CN=Android Debug,O=Android,C=US"

"$JAVA" -jar "$APKSIGNER_JAR" sign --ks "$KS" --ks-pass pass:android --key-pass pass:android \
  --ks-key-alias androiddebugkey --min-sdk-version 26 \
  --out "$OUT/signed.apk" "$OUT/unsigned.apk"
"$JAVA" -jar "$APKSIGNER_JAR" verify --min-sdk-version 26 "$OUT/signed.apk"
echo "signed: $OUT/signed.apk"
