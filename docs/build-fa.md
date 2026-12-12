# ساخت و امضای APK

پیش‌نیازها شامل JDK 17، Android SDK Platform 36 و Android SDK Build Tools 36.0.0 هستند. Wrapper پروژه Gradle 8.14.3 را با بررسی SHA‑256 دریافت می‌کند. Android Studio و Android SDK Manager راه سادهٔ نصب ابزارها هستند. با ابزار خط فرمان نیز می‌توان بسته‌ها را نصب کرد.

```sh
sdkmanager "platforms;android-36" "build-tools;36.0.0" "platform-tools"
sdkmanager --licenses
export ANDROID_HOME="/path/to/Android/Sdk"
./gradlew :app:assembleDebug :app:testDebugUnitTest
```

روی Windows از `gradlew.bat` استفاده کنید. پروژه برای ساخت به کلید YouTube یا فایل `google-services.json` نیاز ندارد. خروجی آزمایشی امضاشده در `app/build/outputs/apk/debug/app-debug.apk` است.

```sh
adb install -r app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:connectedDebugAndroidTest
```

تست رابط را روی یک گوشی آزمایشی یا AVD با نصب تازه اجرا کنید. تست اشتراک‌گذاری یک PIN آزمایشی می‌سازد و ظاهر و زبان برنامه را تغییر می‌دهد. از یک نصب حاوی اطلاعات واقعی خانواده برای این تست استفاده نکنید.

## ساخت نسخهٔ شخصی انتشار

```sh
./gradlew :app:assembleRelease
keytool -genkeypair -keystore nasl-noor-personal.jks -alias nasl-noor \
  -keyalg RSA -keysize 3072 -validity 10000
"$ANDROID_HOME/build-tools/36.0.0/zipalign" -P 16 -f 4 \
  app/build/outputs/apk/release/app-release-unsigned.apk aligned.apk
"$ANDROID_HOME/build-tools/36.0.0/apksigner" sign \
  --ks nasl-noor-personal.jks --ks-key-alias nasl-noor \
  --out Nasl-Noor.apk aligned.apk
"$ANDROID_HOME/build-tools/36.0.0/apksigner" verify --print-certs Nasl-Noor.apk
```

فایل کلید امضا را خصوصی و در جای مطمئن نگه دارید. برای نصب به‌روزرسانی روی همان نصب، اندروید امضای یکسان و شمارهٔ نسخهٔ معتبر می‌خواهد. APK تحویلی با کلید جداگانهٔ انتشار امضا شده است. اگر نسخهٔ خودتان را با کلید تازه ساختید، قبل از جایگزینی نصب قبلی پشتیبان بگیرید.


## کلید پیش‌فرض در APK شخصی

ساخت Release می‌تواند کلید پیش‌فرض YouTube را از متغیر محیطی `NASL_YOUTUBE_API_KEY` دریافت کند. ساخت پیش‌فرض بدون این متغیر، کلید همراه ندارد. کلید تنظیم‌شده روی گوشی اولویت دارد. گزینهٔ حذف کلید در تنظیمات، کلید همراه را هم روی آن نصب غیرفعال می‌کند. کلید همراه از APK قابل استخراج است و APK حاوی آن باید فقط با مخاطب مجاز به اشتراک گذاشته شود.
