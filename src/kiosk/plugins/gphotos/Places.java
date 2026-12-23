// SPDX-License-Identifier: Apache-2.0
package kiosk.plugins.gphotos;

import java.io.IOException;
import java.net.URLEncoder;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Where a Google Photos item was taken, as the name Google shows in the item's info panel, such as "Paris, France".
 * The album list does not carry it, so it is asked for one item at a time. Albums that do not share locations, and
 * the other services, have none. Worker thread only.
 */
final class Places {
    private static final String RPC_ID = "fDcn4b";
    private static final String RPC_URL = "https://photos.google.com/_/PhotosUi/data/batchexecute?rpcids=" + RPC_ID;
    private static final int MAX_BYTES = 256 * 1024;
    private static final int REMEMBERED = 2000;
    /** The key of the shared album is in the item's page address. */
    private static final Pattern PAGE = Pattern.compile("https://photos\\.google\\.com/share/[^/]+/photo/[^?]+\\?key=([A-Za-z0-9_-]+)");

    private final Http http;
    private final Map<String, String> found = new LinkedHashMap<String, String>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, String> eldest) { return size() > REMEMBERED; }
    };

    Places(Http http) { this.http = http; }

    /** The place name, or empty when there is none. A failed request is also empty, and is tried again next time. */
    String of(Album.Photo photo) {
        if (photo.source != Album.Source.GOOGLE) return "";
        Matcher page = PAGE.matcher(photo.page);
        if (!page.matches()) return "";
        String known = found.get(photo.id);
        if (known != null) return known;
        try {
            String args = "[" + Json.quote(photo.id) + ",null," + Json.quote(page.group(1)) + "]";
            String request = "[[[" + Json.quote(RPC_ID) + "," + Json.quote(args) + ",null,\"generic\"]]]";
            Http.Response response = http.request(RPC_URL, "f.req=" + URLEncoder.encode(request, "UTF-8"), MAX_BYTES);
            if (response.status != 200) return "";
            String place = parse(response.text());
            found.put(photo.id, place);
            return place;
        } catch (IOException | RuntimeException unavailable) {
            return "";
        }
    }

    /** The place name in an item info response, or empty. Throws when the response is not one. */
    static String parse(String body) throws IOException {
        Object payload = Json.parse(Album.rpcPayload(body, RPC_ID));
        // [item, ...], where item[13] is [null, null, [[null, [["name", null, 1]]]]].
        Object name = payload;
        for (int index : new int[] {0, 13, 2, 0, 1, 0, 0}) {
            if (!(name instanceof List) || ((List<?>) name).size() <= index) return "";
            name = ((List<?>) name).get(index);
        }
        return name instanceof String ? ((String) name).trim() : "";
    }

    /**
     * Whether the place is one of the home cities, separated by semicolons. "Springfield, IL" matches only itself, and
     * "Springfield" matches that city in any state or country.
     */
    static boolean isHome(String place, String homes) {
        String full = place.trim().toLowerCase(Locale.ROOT);
        int comma = full.indexOf(',');
        String city = comma < 0 ? full : full.substring(0, comma).trim();
        for (String home : homes.toLowerCase(Locale.ROOT).split("[;\n]")) {
            String wanted = home.trim();
            if (!wanted.isEmpty() && (wanted.equals(full) || wanted.equals(city))) return true;
        }
        return false;
    }
}
