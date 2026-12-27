# REDU Downloader

লিংক দিলেই ডাউনলোড — ভিডিও, গান, ছবি। এক ফাইলের ওপেন সোর্স ওয়েব-অ্যাপ, পুরোপুরি বাংলায়, ফোনের জন্য বানানো।

> A one-file, open-source web app (in Bengali) for downloading video, audio and images via a Telegram bot. Direct file links download right in the browser.

## 📱 Android অ্যাপ (APK) — আসল native অ্যাপ

ফোনে বসানোর আসল Android অ্যাপ (Kotlin, বাংলা UI)। **বটে যাওয়া লাগবে না — অ্যাপের ভেতরেই ডাউনলোড হয়।**

- **v1.3 নতুন:** নাম লিখলেই খোঁজা ফাস্ট (লিখতে লিখতেই ফল, cache), **প্লেলিস্ট ডাউনলোড** (সব ভিডিও/গান একে একে, অগ্রগতি, বিরতি/থামানো, একবারে সর্বোচ্চ ৫০টা), **ছবি/থাম্বনেইল** সর্বোচ্চ মানে, **সাবটাইটেল (.srt, বাংলা আগে)**, **ভিডিও অংশ কাটা** (শুরু-শেষ সময়), **GIF** (সর্বোচ্চ ১০ সেকেন্ড), **রিংটোন** (গানের অংশ + fade), **বিরতি/আবার শুরু**, **লাইন (queue)** — একসঙ্গে কয়টা নামবে সেটিংসে, **ফাস্ট ডাউনলোড** (সমান্তরাল chunk), উন্নত সেটিংস (গতি, একসঙ্গে কয়টা, শুধু Wi-Fi, মান পছন্দ, থিম: গাঢ় সবুজ/কালো/হালকা), বড় নিচের বোতাম + ডাউনলোড ব্যাজ।
- **v1.2:** ছবির মতো নতুন ডিজাইন — মানের কার্ড (১০৮০/৭২০/৪৮০/৩৬০), MP3 কার্ড (৩২০/১২৮ kbps), সাম্প্রতিক ডাউনলোড, নিচে হোম/ডাউনলোড/ইতিহাস/সেটিংস নেভিগেশন (সব পর্দা সত্যি কাজ করে)। YouTube 403 ঠিক: video-only stream-ও নেওয়া হয়, শব্দ+ভিডিও জোড়া লাগিয়ে (mux) এক MP4, Range chunk ডাউনলোড, client-এর সঙ্গে মিলিয়ে User-Agent, 403 হলে fresh URL নিয়ে অন্য পথে retry।
- **v1.1:** ভিডিও আগে, গান পরে।
- **নাম খুঁজে ডাউনলোড:** গান/ভিডিওর নাম লিখলে YouTube ফলাফল আসে, বেছে নিলেই ডাউনলোড।
- **Facebook/TikTok/Instagram** লিংক চেষ্টা করা হয় — পাবলিক ভিডিও হলে কখনো চলে, প্রাইভেট/লগইন লাগলে চলবে না।
- গাঢ় সবুজ + সোনালি প্রফেশনাল ডিজাইন, থাম্বনেইল + নাম সুন্দর কার্ডে।
- সরাসরি ফাইলের লিংকও নামে। অগ্রগতি % + গতি + বাতিল বোতাম, ইতিহাস থেকে **খোলা / আবার ডাউনলোড**, পেস্ট/মুছুন বোতাম।
- অন্য অ্যাপ থেকে **Share → REDU Downloader** দিলেও লিংক চলে আসে।
- ফাইল যাবে **Downloads/REDU Downloader** ফোল্ডারে।
- ডাউনলোড ইঞ্জিন: ওপেন সোর্স [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor) (JitPack)।

**APK:** GitHub Release-এ পাওয়া যাবে — [Releases](https://github.com/reduyanaraf2005-cloud/redu-downloader/releases) (v1.3)।

- বসানোর সময় ফোন **"unknown sources" / অজানা উৎস** থেকে বসানোর অনুমতি চাইতে পারে — অনুমতি দিলেই বসবে।
- এটা **debug-signed** APK, **Play Store-এ নেই**।
- সোর্স: [`android/`](android/) — GitHub Actions workflow (`.github/workflows/build.yml`) push-এ APK build করে Release-এ তোলে।

সৎ সীমা (অ্যাপ): **YouTube + সরাসরি ফাইল** সবচেয়ে ভালো চলে; Facebook/TikTok/Instagram শুধু পাবলিক ভিডিওতে কখনো চলে, প্রাইভেট/লগইন লাগলে চলবে না। সব সাইট চলবে না। YouTube মাঝে মাঝে বাধা দিতে পারে। অংশ কাটা/GIF-এর জন্য পুরো ভিডিও নামিয়ে ফোনেই কাটা হয় (অংশটুকু আলাদা নামানো যায় না), কাটার শুরু কাছের keyframe থেকে আসতে পারে বলে কয়েক সেকেন্ড এদিক-ওদিক হতে পারে। সাবটাইটেল শুধু ভিডিওতে থাকলেই পাওয়া যাবে; অটো সাবটাইটেলে ভুল থাকতে পারে। রিংটোন WAV ফাইল হিসেবে নামে, ফোনের সেটিংস থেকে বসাতে হয়। প্রাইভেট ভিডিও/প্লেলিস্ট নামানো যায় না।

## কীভাবে ব্যবহার করবে (বাংলা)

1. `index.html` ফাইলটা ব্রাউজারে খোলো (অথবা যেখানে হোস্ট করা আছে সেই লিংকে যাও)।
2. ভিডিও / গান / ছবির লিংক বসাও — **পেস্ট** বোতাম চাপলেই কপি করা লিংক বসে যাবে।
3. কী ডাউনলোড করবে বাছো: **ভিডিও / গান / ছবি**, আর মান বাছো: **৩৬০p / ৭২০p / ১০৮০p / 4K**।
4. **ডাউনলোড করো** চাপো।
   - **সরাসরি ফাইলের লিংক** হলে (mp4, mp3, zip, pdf ইত্যাদি) ফাইলটা এই ব্রাউজারেই নামবে।
   - **ওয়েবসাইটের লিংক** হলে (YouTube, Facebook, TikTok ইত্যাদি) লিংকটা কপি হয়ে Telegram বট [@redu_downloader_bot](https://t.me/redu_downloader_bot) খুলবে। সেখানে লিংকটা পেস্ট করে পাঠালেই ফাইল এসে যাবে।

আরও যা আছে:

- **ইতিহাস** — আগের লিংকগুলো এই ফোন/ব্রাউজারেই থাকে (localStorage), এক চাপে আবার ব্যবহার করা যায়। কোথাও পাঠানো হয় না।
- **সেটিংস** — পছন্দের মান ও ধরন, ইতিহাস রাখা চালু/বন্ধ, ইতিহাস মোছা।
- কোনো অ্যাকাউন্ট, সাইন-আপ বা টাকা লাগে না।

## সৎ সীমা (আগে জেনে নাও)

- এই ওয়েব-অ্যাপ **একা সরাসরি ডাউনলোড করতে পারে না**। YouTube, Facebook-এর মতো সাইট থেকে ভিডিও নামাতে একটা সার্ভার লাগে, যা এই এক-ফাইলের অ্যাপে নেই — তাই সেই কাজটা Telegram বট করে।
- ধরন ও মানের বাছাই তোমার পছন্দ হিসেবে অ্যাপে থাকে; বটে ফাইল বাছার সময় মানটা আবার নিশ্চিত করে নিতে হয়।
- **প্রাইভেট** ভিডিও/ছবি নামানো যায় না। নিজের বা অনুমতি আছে এমন কনটেন্টই নামাও, আর প্রতিটি সাইটের নিয়ম মেনে চলো।
- বটের নিজের সীমা আছে (যেমন Telegram-এর ফাইল সাইজের সীমা); বড় ফাইল অংশে অংশে আসতে পারে।
- এই অ্যাপে কোনো টোকেন, পাসওয়ার্ড বা গোপন তথ্য নেই। ইতিহাস শুধু তোমার ব্রাউজারেই থাকে।

## নিজে চালানো / হোস্ট করা

কোনো বিল্ড বা ইনস্টল লাগে না — শুধু একটা ফাইল:

```bash
# ফাইলটা সরাসরি ব্রাউজারে খোলো, অথবা লোকাল সার্ভারে চালাও:
python3 -m http.server 8000
# তারপর ব্রাউজারে যাও: http://localhost:8000
```

GitHub Pages, Netlify, Vercel — যেকোনো স্ট্যাটিক হোস্টিংয়েই `index.html` তুলে দিলেই চলবে।

## প্রযুক্তি

- একটাই ফাইল: `index.html` (HTML + CSS + JavaScript, লোগো ছোট base64 হিসেবে ভেতরেই)
- কোনো লাইব্রেরি বা ফ্রেমওয়ার্ক নেই, কোনো সার্ভার নেই
- ইতিহাস ও সেটিংস: `localStorage`

---

## English

**REDU Downloader** is a free, open-source, single-file web app (UI in Bengali, phone-first) for downloading video, audio and images.

### Android app (APK) — native

A real native Android app (Kotlin, Bengali UI) that downloads **inside the app** — no bot needed. Paste a YouTube link and pick quality (progressive video with audio, higher resolutions without audio, or audio-only), or paste a direct file link. Progress %, cancel button, history, paste button, and share-intent support. Files go to **Downloads/REDU Downloader**. Engine: open-source [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor). APK on the [Releases](https://github.com/reduyanaraf2005-cloud/redu-downloader/releases) page (v1.3); debug-signed, not on the Play Store, installing may require allowing "unknown sources". v1.3: fast search-as-you-type with cache, playlist download (one by one, pause/stop, max 50), best-quality thumbnail/image, subtitles (.srt, Bengali first), clip cutting by start/end time, GIF (max 10s), ringtone with fade, pause/resume, download queue (concurrency in settings), fast parallel-chunk download, better settings (speed, concurrency, Wi-Fi only, quality preference, dark/black/light theme), bigger bottom nav with download badge. v1.2: picture-matched design, quality cards (1080/720/480/360), MP3 card, bottom navigation (Home/Downloads/History/Settings), YouTube 403 fix (video-only streams, mux audio+video, Range-chunk download, client-matched User-Agent, retry with fresh URL). v1.1: video-first big buttons (720p with audio / max quality / song), search by name on YouTube, Facebook/TikTok/Instagram attempted for public videos only, history open/re-download, dark green + gold design. Honest limits: YouTube + direct files work best, social sites only sometimes (public videos), YouTube may sometimes block, clips/GIF download the full video first then cut on the phone (start may snap to a keyframe), subtitles only when the video has them, ringtone is a WAV file set from phone settings, private videos/playlists cannot be downloaded.

### How to use

1. Open `index.html` in a browser (or visit wherever it is hosted).
2. Paste a link to a video, song or image.
3. Pick the type (**video / audio / image**) and quality (**360p / 720p / 1080p / 4K**).
4. Press **Download** (ডাউনলোড করো).
   - A **direct file link** (mp4, mp3, zip, pdf, …) downloads right in the browser.
   - A **website link** (YouTube, Facebook, TikTok, …) is copied to your clipboard and the Telegram bot [@redu_downloader_bot](https://t.me/redu_downloader_bot) opens — paste the link there and the file arrives in chat.

History and settings are stored only in your browser (`localStorage`). No account, no sign-up, no cost.

### Honest limitations

- This web app **cannot download by itself**: fetching media from sites like YouTube or Facebook needs a server, which a single static file does not have. That is why website links go through the Telegram bot.
- The type/quality you pick is saved as your preference; you confirm the quality again when choosing the file in the bot.
- **Private** content cannot be downloaded. Only download content you own or have permission for, and follow each site's terms.
- The bot has its own limits (e.g. Telegram's file-size limit); large files may arrive in parts.
- There are no tokens, passwords or secrets in this app.

### Run it yourself

No build step — it is one file. Open `index.html` directly, serve it locally with `python3 -m http.server 8000`, or deploy it to any static host (GitHub Pages, Netlify, Vercel, …).

## License

[MIT](LICENSE) © 2026 REDUYAN
