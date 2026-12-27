# REDU Downloader

লিংক দিলেই ডাউনলোড — ভিডিও, গান, ছবি। এক ফাইলের ওপেন সোর্স ওয়েব-অ্যাপ, পুরোপুরি বাংলায়, ফোনের জন্য বানানো।

> A one-file, open-source web app (in Bengali) for downloading video, audio and images via a Telegram bot. Direct file links download right in the browser.

## 📱 Android অ্যাপ (APK)

ফোনে বসানোর আসল Android অ্যাপও আছে — একই বাংলা অ্যাপ, WebView-তে চলে, বাইরের লিংক (Telegram বট) আসল অ্যাপে খোলে, সরাসরি ফাইলের লিংক ফোনের DownloadManager দিয়ে নামে।

**[⬇️ APK ডাউনলোড করো (v1.0)](https://github.com/reduyanaraf2005-cloud/redu-downloader/releases/download/v1.0/REDU-Downloader-v1.0.apk)**

- বসানোর সময় ফোন **"unknown sources" / অজানা উৎস** থেকে বসানোর অনুমতি চাইতে পারে — অনুমতি দিলেই বসবে।
- এটা **debug-signed** APK, **Play Store-এ নেই**।
- সোর্স: [`android/`](android/) — GitHub Actions (`.github/workflows/build.yml`) প্রতিটি push-এ APK build করে Release-এ তোলে।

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

### Android app (APK)

A real installable Android app (same Bengali UI in a WebView; external links open in the real app/browser, direct file links download via Android's DownloadManager): **[Download APK v1.0](https://github.com/reduyanaraf2005-cloud/redu-downloader/releases/download/v1.0/REDU-Downloader-v1.0.apk)**. It is debug-signed, not on the Play Store, and installing may require allowing "unknown sources". Source is in [`android/`](android/), built by GitHub Actions on every push.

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
