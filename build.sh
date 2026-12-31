set -e
export JAVA_HOME=$HOME/workspace/tools/android/jdk-17.0.21.1+2
export PATH=$JAVA_HOME/bin:$PATH
SDK=$HOME/workspace/tools/android/sdk
BT=$SDK/build-tools/34.0.0
cd ~/workspace/btpad
python3 validate_descriptor.py
rm -rf build && mkdir -p build/classes build/dex
$BT/aapt2 compile --dir res -o build/res.zip
$BT/aapt2 link -o build/base.apk -I $SDK/platforms/android-34/android.jar --manifest AndroidManifest.xml --min-sdk-version 28 --target-sdk-version 36 build/res.zip
javac -encoding UTF-8 -source 17 -target 17 -cp $SDK/platforms/android-34/android.jar -d build/classes $(find src -name "*.java")
$BT/d8 --lib $SDK/platforms/android-34/android.jar --min-api 28 --output build/dex build/classes/com/priyanshu/btpad/*.class
(cd build/dex && zip -q ../base.apk classes.dex)
cd ~/workspace/btpad
$BT/zipalign -f 4 build/base.apk build/aligned.apk
if [ ! -f debug.keystore ]; then keytool -genkeypair -keystore debug.keystore -storepass android -keypass android -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US"; fi
$BT/apksigner sign --ks debug.keystore --ks-pass pass:android --key-pass pass:android --out ~/workspace/your_files/BTPad.apk build/aligned.apk
$BT/apksigner verify --verbose ~/workspace/your_files/BTPad.apk
$BT/aapt2 dump badging ~/workspace/your_files/BTPad.apk | head -8
ls -lh ~/workspace/your_files/BTPad.apk
