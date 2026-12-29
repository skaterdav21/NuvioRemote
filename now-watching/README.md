# Now watching

The small service behind Nuvio Remote's **Now watching** screen (More, then Now watching). It shows what each profile of
your Nuvio account is playing, with a moving time line, at home or away and without ADB.

[![Deploy to Cloudflare](https://deploy.workers.cloudflare.com/button)](https://deploy.workers.cloudflare.com/?url=https://github.com/skaterdav21/NuvioRemote/tree/main/now-watching)

1. Press the button, sign in to Cloudflare and choose **Create and deploy** (the free plan is enough).
2. Open the service with **Visit** and tap **Copy address**.
3. In Nuvio Remote: More, Now watching, paste it and connect. Then switch on the profiles you want.
4. Reopen Nuvio on the TV with that profile.

How it works: Nuvio reports start, pause, seek and stop to any addon that offers `player`. This is that addon and nothing
else, so Nuvio never waits for it. It keeps the last 200 plays for up to 30 days. The addon links can only report;
reading takes a key that stays on the phone. Whoever uses a profile sees the addon "Now Watching" in its addon list: tell
them it's on.

`npm install && npm test` runs it here with the requests Nuvio makes.
