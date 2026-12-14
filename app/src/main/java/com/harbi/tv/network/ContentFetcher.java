package com.harbi.tv.network;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import com.harbi.tv.models.MediaItem;
import com.harbi.tv.models.StreamSource;
import org.json.JSONArray;
import org.json.JSONObject;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

public class ContentFetcher {
    private final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .followRedirects(true)
            .build();
    private final LibraryManager libraryManager;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    public interface MediaCallback {
        void onResult(List<MediaItem> items);
        default void onError(String error) {}
    }

    public interface StreamCallback {
        void onStreamsFound(List<StreamSource> streams);
    }

    public interface SeasonCountCallback {
        void onSeasonsLoaded(int numberOfSeasons);
    }

    public ContentFetcher(Context context) {
        this.libraryManager = new LibraryManager(context);
    }

    private String safeString(JSONObject obj, String key, String fallback) {
        if (obj == null || !obj.has(key) || obj.isNull(key)) return fallback;
        String val = obj.optString(key, fallback);
        return "null".equalsIgnoreCase(val) ? fallback : val;
    }

    private List<MediaItem> fetchSinglePageSync(String endpoint, String defaultType, int page) throws Exception {
        String apiKey = libraryManager.getTmdbKey();
        String sep = endpoint.contains("?") ? "&" : "?";
        String url = "https://api.themoviedb.org/3/" + endpoint + sep + "api_key=" + apiKey + "&language=ar-SA&page=" + page;

        Request request = new Request.Builder().url(url).build();
        List<MediaItem> items = new ArrayList<>();
        try (Response response = client.newCall(request).execute()) {
            if (!response.isSuccessful() || response.body() == null) return items;

            JSONObject root = new JSONObject(response.body().string());
            JSONArray results = root.getJSONArray("results");

            for (int i = 0; i < results.length(); i++) {
                JSONObject obj = results.getJSONObject(i);
                String mType = safeString(obj, "media_type", defaultType);
                if ("person".equalsIgnoreCase(mType)) continue;

                MediaItem item = new MediaItem();
                item.id = obj.getInt("id");
                item.mediaType = mType;
                item.title = obj.has("title") ? safeString(obj, "title", "") : safeString(obj, "name", "");
                if (item.title.isEmpty()) continue;

                item.posterPath = safeString(obj, "poster_path", "");
                if (item.posterPath.isEmpty()) continue;

                item.overview = safeString(obj, "overview", "");
                if (item.overview.isEmpty()) {
                    item.overview = "اضغط للمشاهدة واستعراض السيرفرات السحابية المتاحة.";
                }
                item.backdropPath = safeString(obj, "backdrop_path", "");
                item.rating = obj.optDouble("vote_average", 0.0);
                item.releaseDate = obj.has("release_date")
                        ? safeString(obj, "release_date", "")
                        : safeString(obj, "first_air_date", "");
                items.add(item);
            }
        }
        return items;
    }

    public void fetchCategory(String endpoint, String defaultType, boolean sortByNewest, MediaCallback callback) {
        new Thread(() -> {
            try {
                List<MediaItem> combined = new ArrayList<>();
                Set<Integer> seenIds = new HashSet<>();

                for (int p = 1; p <= 2; p++) {
                    for (MediaItem m : fetchSinglePageSync(endpoint, defaultType, p)) {
                        if (seenIds.add(m.id)) {
                            combined.add(m);
                        }
                    }
                }

                if (sortByNewest) {
                    Collections.sort(combined, (a, b) -> {
                        String dA = a.releaseDate != null ? a.releaseDate : "";
                        String dB = b.releaseDate != null ? b.releaseDate : "";
                        return dB.compareTo(dA);
                    });
                }

                mainHandler.post(() -> callback.onResult(combined));
            } catch (Exception e) {
                mainHandler.post(() -> callback.onError(e.getMessage()));
            }
        }).start();
    }

    public void fetchPage(String endpoint, String defaultType, int page, MediaCallback callback) {
        new Thread(() -> {
            try {
                List<MediaItem> items = fetchSinglePageSync(endpoint, defaultType, page);
                mainHandler.post(() -> callback.onResult(items));
            } catch (Exception e) {
                mainHandler.post(() -> callback.onError(e.getMessage()));
            }
        }).start();
    }

    public void searchMulti(String query, MediaCallback callback) {
        try {
            String encoded = URLEncoder.encode(query, "UTF-8");
            fetchCategory("search/multi?query=" + encoded, "movie", false, callback);
        } catch (Exception e) {
            mainHandler.post(() -> callback.onError(e.getMessage()));
        }
    }

    public void fetchTvSeasonsCount(int tvId, SeasonCountCallback callback) {
        new Thread(() -> {
            int seasons = 1;
            try {
                String apiKey = libraryManager.getTmdbKey();
                String url = "https://api.themoviedb.org/3/tv/" + tvId + "?api_key=" + apiKey;
                try (Response res = client.newCall(new Request.Builder().url(url).build()).execute()) {
                    if (res.isSuccessful() && res.body() != null) {
                        JSONObject json = new JSONObject(res.body().string());
                        seasons = Math.max(1, json.optInt("number_of_seasons", 1));
                    }
                }
            } catch (Exception ignored) {}
            int finalSeasons = seasons;
            mainHandler.post(() -> callback.onSeasonsLoaded(finalSeasons));
        }).start();
    }

    private String fetchImdbIdSync(MediaItem item) {
        try {
            String apiKey = libraryManager.getTmdbKey();
            String pathType = "tv".equals(item.mediaType) ? "tv" : "movie";
            String extUrl = "https://api.themoviedb.org/3/" + pathType + "/" + item.id + "/external_ids?api_key=" + apiKey;
            try (Response res = client.newCall(new Request.Builder().url(extUrl).build()).execute()) {
                if (res.isSuccessful() && res.body() != null) {
                    JSONObject extJson = new JSONObject(res.body().string());
                    return safeString(extJson, "imdb_id", "");
                }
            }
        } catch (Exception ignored) {}
        return "";
    }

    private List<StreamSource> querySingleAddonSync(String addonBase, String streamType, String idCandidate) {
        List<StreamSource> list = new ArrayList<>();
        if (addonBase == null || addonBase.isEmpty() || addonBase.contains("cinemeta")) return list;

        String cleanBase = addonBase.replace("/manifest.json", "");
        if (cleanBase.endsWith("/")) cleanBase = cleanBase.substring(0, cleanBase.length() - 1);

        String streamEndpoint = cleanBase + "/stream/" + streamType + "/" + idCandidate + ".json";
        Request req = new Request.Builder()
                .url(streamEndpoint)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/122.0.0.0 Safari/537.36")
                .header("Accept", "application/json")
                .build();

        try (Response sRes = client.newCall(req).execute()) {
            if (!sRes.isSuccessful() || sRes.body() == null) return list;

            JSONObject sJson = new JSONObject(sRes.body().string());
            JSONArray streamsArr = sJson.optJSONArray("streams");
            if (streamsArr == null) return list;

            for (int i = 0; i < streamsArr.length(); i++) {
                JSONObject sObj = streamsArr.getJSONObject(i);
                String directUrl = safeString(sObj, "url", "");
                if (directUrl.isEmpty() || (!directUrl.startsWith("http://") && !directUrl.startsWith("https://"))) {
                    continue;
                }

                String rawName = safeString(sObj, "name", "سيرفر سحابي");
                String rawTitle = safeString(sObj, "title", "");
                if (rawTitle.isEmpty()) rawTitle = safeString(sObj, "description", "بث مباشر HD");

                String cleanName = rawName.replace("\n", " ").replaceAll("\\s+", " ").trim();
                String cleanTitle = rawTitle.replace("\n", " | ").replaceAll("\\s+", " ").trim();
                if (cleanTitle.length() > 65) cleanTitle = cleanTitle.substring(0, 62) + "...";

                String quality = "HD";
                String combinedUpper = (cleanName + " " + cleanTitle).toUpperCase();
                if (combinedUpper.contains("2160") || combinedUpper.contains("4K")) quality = "4K";
                else if (combinedUpper.contains("1080")) quality = "1080p";
                else if (combinedUpper.contains("720")) quality = "720p";

                StreamSource source = new StreamSource(cleanName, cleanTitle, directUrl, quality);

                // استخراج الهيدرات (Referer / User-Agent) إن وجدت في استجابة الإضافة
                JSONObject behaviorHints = sObj.optJSONObject("behaviorHints");
                if (behaviorHints != null) {
                    JSONObject proxyHeaders = behaviorHints.optJSONObject("proxyHeaders");
                    if (proxyHeaders != null) {
                        JSONObject reqHeaders = proxyHeaders.optJSONObject("request");
                        if (reqHeaders != null) {
                            source.referer = safeString(reqHeaders, "Referer", safeString(reqHeaders, "referer", ""));
                            source.userAgent = safeString(reqHeaders, "User-Agent", safeString(reqHeaders, "user-agent", ""));
                        }
                    }
                }

                list.add(source);
            }
        } catch (Exception ignored) {}
        return list;
    }

    public void resolveStreams(MediaItem item, int season, int episode, StreamCallback callback) {
        new Thread(() -> {
            List<StreamSource> foundStreams = Collections.synchronizedList(new ArrayList<>());
            List<String> addons = libraryManager.getAddons();

            String imdbId = fetchImdbIdSync(item);
            String streamType = "tv".equals(item.mediaType) ? "series" : "movie";

            List<String> idCandidates = new ArrayList<>();
            if (!imdbId.isEmpty()) {
                idCandidates.add("tv".equals(item.mediaType) ? (imdbId + ":" + season + ":" + episode) : imdbId);
            }
            // بعض الإضافات تدعم معرف TMDB مباشرة بصيغة tmdb:12345
            String tmdbCandidate = "tv".equals(item.mediaType)
                    ? ("tmdb:" + item.id + ":" + season + ":" + episode)
                    : ("tmdb:" + item.id);
            idCandidates.add(tmdbCandidate);

            if (!addons.isEmpty() && !idCandidates.isEmpty()) {
                ExecutorService pool = Executors.newFixedThreadPool(Math.min(addons.size(), 5));
                CountDownLatch latch = new CountDownLatch(addons.size());

                for (String addonBase : addons) {
                    pool.submit(() -> {
                        try {
                            for (String candidateId : idCandidates) {
                                List<StreamSource> addonStreams = querySingleAddonSync(addonBase, streamType, candidateId);
                                if (!addonStreams.isEmpty()) {
                                    foundStreams.addAll(addonStreams);
                                    break;
                                }
                            }
                        } finally {
                            latch.countDown();
                        }
                    });
                }

                try {
                    latch.await(11, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {}
                pool.shutdownNow();
            }

            // إزالة الروابط المكررة وترتيب الجودات الأعلى أولاً
            List<StreamSource> uniqueStreams = new ArrayList<>();
            Set<String> seenUrls = new HashSet<>();
            synchronized (foundStreams) {
                for (StreamSource s : foundStreams) {
                    if (seenUrls.add(s.url)) {
                        uniqueStreams.add(s);
                    }
                }
            }

            Collections.sort(uniqueStreams, (a, b) -> qualityScore(b.quality) - qualityScore(a.quality));

            // خيار احتياطي ذكي عبر مشغل الويب المدمج في حال لم تُرجع الإضافات السحابية روابط لهذا العمل
            String embedUrl = "tv".equals(item.mediaType)
                    ? ("https://vidsrc.cc/v2/embed/tv/" + item.id + "/" + season + "/" + episode)
                    : ("https://vidsrc.cc/v2/embed/movie/" + item.id);
            uniqueStreams.add(new StreamSource(
                    "سيرفر الويب الاحتياطي (Auto Embed)",
                    "تشغيل تلقائي مباشر في حال تعذر السيرفرات السحابية",
                    embedUrl,
                    "AUTO WEB"
            ));

            mainHandler.post(() -> callback.onStreamsFound(uniqueStreams));
        }).start();
    }

    private int qualityScore(String q) {
        if (q == null) return 0;
        if (q.contains("4K")) return 4;
        if (q.contains("1080")) return 3;
        if (q.contains("720")) return 2;
        return 1;
    }
}
