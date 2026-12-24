# StreamFetch — Android Kotlin/XML Video Downloader

Kotlin + XML (ViewBinding) অ্যান্ড্রয়েড অ্যাপ। **NewPipeExtractor v0.27.2** দিয়ে স্ট্রিম লিংক বের করে এবং নিজের লেখা **মাল্টি-কানেকশন HTTP Range ডাউনলোডার** দিয়ে দ্রুত ডাউনলোড করে।

> ⚠️ শুধু নিজের বা অনুমোদিত কনটেন্ট ডাউনলোড করুন। YouTube-এর ToS অনুযায়ী অন্যের ভিডিও ডাউনলোড নিষিদ্ধ; এই অ্যাপ GitHub Releases-এ distribute করার জন্য (Play Store নীতিমালার সাথে সামঞ্জস্যপূর্ণ নয়)। NewPipeExtractor ও এই প্রজেক্ট GPL-3.0।

## ফিচার
- YouTube লিংক থেকে Progressive ভিডিও (ভিডিও+অডিও), HD DASH (MP4+AAC locally merged), এবং অডিও ফরম্যাটের তালিকা
- **Fast Download:** ২–৮ একসাথে HTTP Range কানেকশন (ডিফল্ট ৬), প্রতি চাঙ্ক ৫১২ KB+, সরাসরি `.part` ফাইলে offset-এ লেখা (মার্জ কপি নেই)
- **Pause / Resume:** চাঙ্ক অবস্থান JSON চেকপয়েন্টে সেভ হয়; অ্যাপ বন্ধ হলেও রিজিউম করা যায়
- **Resize/No-range fallback:** সার্ভার Range না মানলে সিঙ্গেল স্ট্রিমে স্বয়ংক্রিয়ভাবে চলে যায়; চাঙ্কে ৪ বার পর্যন্ত রিট্রাই
- **Foregound Service + Notification** (Android 15+ `dataSync` ৬ ঘণ্টা কোটা মানিয়ে `onTimeout`-এ পজ)
- `MediaStore.Downloads` (API 29+) / `Download/StreamFetch` (API <29) এ সেভ, FileProvider দিয়ে "খুলুন"
- Wi-Fi-only অপশন, ডাউনলোড হিস্ট্রি

## বিল্ড
```bash
gradle assembleDebug
# অথবা GitHub Actions: push to main / tag v*
```
JDK 17, Gradle 9.3.1, AGP 9.1.1, Kotlin 2.5.0, compileSdk/targetSdk 36, minSdk 24 (core library desugaring on)।

## প্রধান ফাইল
| ফাইল | কাজ |
|---|---|
| `OkHttpDownloader.kt` | NewPipeExtractor-এর জন্য OkHttp Downloader + cookie jar |
| `VideoExtractor.kt` | স্ট্রিম ফরম্যাট বের করে UI মডেলে রূপান্তর |
| `ParallelRangeDownloader.kt` | মাল্টি-রেঞ্জ ডাউনলোড, স্পিড, চেকপয়েন্ট/রিজিউম |
| `Mp4Muxer.kt` | Android `MediaMuxer` দিয়ে HD DASH video+audio মার্জ (FFmpeg ছাড়াই) |
| `DownloadManager.kt` | কিউ, পজ/রিজিউম/ক্যান্সেল, হিস্ট্রি |
| `DownloadService.kt` | Foreground service ও নোটিফিকেশন |
| `StorageHelper.kt` | MediaStore / FileProvider |

## সীমাবদ্ধতা
- YouTube সময়ে সময়ে সিগনেচার/বট-চেক বদলায় → `NewPipeExtractor` আপডেট করতে হয়; `429` এলে কিছুক্ষণ অপেক্ষা করুন।
- HD (1080p+) মার্জ শুধু MP4/AVC + M4A/AAC স্ট্রিমের জন্য; VP9/WebM-এর জন্য ভবিষ্যতে FFmpegKit যোগ করতে হবে।
- লাইসেন্স: GPL-3.0-or-later (NewPipeExtractor-এর শর্ত)।
