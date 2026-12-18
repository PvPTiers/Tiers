package com.tiers.profile.types;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.tiers.TiersClient;
import com.tiers.misc.Mode;
import com.tiers.profile.GameMode;
import com.tiers.profile.PlayerProfile;
import com.tiers.profile.Status;
import net.minecraft.resources.Identifier;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import static com.tiers.TiersClient.httpClient;
import static com.tiers.TiersClient.userAgent;

public class SubtiersProfile extends SuperProfile {
    private static final int MAX_QUEUE_SIZE = 95;
    public static final ConcurrentLinkedDeque<SubtiersProfile> queue = new ConcurrentLinkedDeque<>();
    private static final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "tiers-subtiers-profile-queue");
        thread.setDaemon(true);
        return thread;
    });

    static {
        scheduler.scheduleAtFixedRate(SubtiersProfile::processQueue, 0, 6, TimeUnit.SECONDS);
    }

    public static final Identifier SUBTIERS_IMAGE = Identifier.fromNamespaceAndPath("minecraft", "textures/subtiers_logo.png");

    public SubtiersProfile(String uuid, String ignoredExtra) {
        super();
        addGamemodes();
        buildRequest(uuid);
    }

    public SubtiersProfile(String json) {
        super();
        addGamemodes();
        parseJson(json);
    }

    private void addGamemodes() {
        gameModes.add(new GameMode(Mode.SUBTIERS_MINECART, "minecart"));
        gameModes.add(new GameMode(Mode.SUBTIERS_DIAMOND_VANILLA, "dia_crystal"));
        gameModes.add(new GameMode(Mode.SUBTIERS_DEBUFF, "debuff"));
        gameModes.add(new GameMode(Mode.SUBTIERS_ELYTRA, "elytra"));
        gameModes.add(new GameMode(Mode.SUBTIERS_SPEED, "speed"));
        gameModes.add(new GameMode(Mode.SUBTIERS_CREEPER, "creeper"));
        gameModes.add(new GameMode(Mode.SUBTIERS_MANHUNT, "manhunt"));
        gameModes.add(new GameMode(Mode.SUBTIERS_DIAMOND_SMP, "dia_smp"));
        gameModes.add(new GameMode(Mode.SUBTIERS_BOW, "bow"));
        gameModes.add(new GameMode(Mode.SUBTIERS_BED, "bed"));
        gameModes.add(new GameMode(Mode.SUBTIERS_OG_VANILLA, "og_vanilla"));
        gameModes.add(new GameMode(Mode.SUBTIERS_TRIDENT, "trident"));
    }

    public void buildRequest(String uuid) {
        synchronized (queue) {
            if (uuid == null) {
                status = Status.API_ISSUE;
                return;
            }
            this.uuid = uuid;
            queue.add(this);
        }
    }

    private synchronized static void processQueue() {
        ArrayList<SubtiersProfile> profiles = new ArrayList<>();

        synchronized (queue) {
            if (queue.isEmpty())
                return;

            while (!queue.isEmpty() && profiles.size() < MAX_QUEUE_SIZE)
                profiles.add(queue.poll());
        }

        JsonObject jsonBodyObject = new JsonObject();
        JsonArray uuidArray = new JsonArray();

        for (SubtiersProfile profile : profiles)
            uuidArray.add(profile.uuid);

        jsonBodyObject.add("uuids", uuidArray);
        String jsonBody = jsonBodyObject.toString();

        HttpRequest httpRequest = HttpRequest.newBuilder()
                .uri(URI.create("https://subtiers.net/api/v2/profile/bulk"))
                .header("User-Agent", userAgent)
                .header("Content-Type", "application/json")
                .timeout(Duration.ofSeconds(4))
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                .build();
        
        httpClient.sendAsync(httpRequest, HttpResponse.BodyHandlers.ofString()).thenAccept(response -> {
            int statusCode = response.statusCode();

            if (statusCode == 429) {
                queue.addAll(profiles);
                return;
            }

            if (statusCode != 200) {
                for (SubtiersProfile subtiersProfile : profiles)
                    subtiersProfile.status = Status.API_ISSUE;

                failedSubtiersRequestsLastMinute.incrementAndGet();

                TiersClient.LOGGER.warn("Tiers | Subtiers request failed | Code: {}", statusCode);
                return;
            }

            if (!parseSubtiersProfilesJson(response.body(), profiles)) {
                for (SubtiersProfile subtiersProfile : profiles) {
                    subtiersProfile.status = Status.API_ISSUE;
                    subtiersProfile.failedRequest();
                }
            }
        }).exceptionally(ignored -> {
            for (SubtiersProfile subtiersProfile : profiles) {
                if (subtiersProfile.status == Status.SEARCHING) {
                    subtiersProfile.status = Status.API_ISSUE;
                    subtiersProfile.failedRequest();
                }
            }
            return null;
        }).thenRun(() -> {
            for (SubtiersProfile subtiersProfile : profiles) {
                if (subtiersProfile.status == Status.SEARCHING) {
                    subtiersProfile.status = Status.API_ISSUE;
                    subtiersProfile.failedRequest();
                }
            }
        });
    }

    private static boolean parseSubtiersProfilesJson(String json, ArrayList<SubtiersProfile> subtiersProfiles) {
        JsonObject jsonObject = JsonParser.parseString(json).getAsJsonObject();
        ArrayList<SubtiersProfile> notFound = new ArrayList<>(subtiersProfiles);

        if (jsonObject.has("players")) {
            JsonArray profiles = jsonObject.getAsJsonArray("players");

            for (JsonElement profileElement : profiles) {
                JsonObject profileObj = profileElement.getAsJsonObject();

                if (!profileObj.has("uuid"))
                    continue;

                final String uuid = profileObj.get("uuid").getAsString().replace("-", "");
                SubtiersProfile currentProfile = subtiersProfiles.stream().filter(subtiersProfile -> uuid.equalsIgnoreCase(subtiersProfile.uuid)).findFirst().orElse(null);
                if (currentProfile != null) {
                    currentProfile.parseJson(String.valueOf(profileObj));
                    notFound.remove(currentProfile);
                }
            }

            for (SubtiersProfile subtiersProfile : notFound)
                subtiersProfile.status = Status.NOT_EXISTING;
            return true;
        } else {
            return false;
        }
    }

    @SuppressWarnings("BusyWait")
    public static void sendQueue(PlayerProfile playerProfile) {
        Thread subtiersUuidFetchWait = new Thread(() -> {
            try {
                int sleepCount = 0;
                while (playerProfile.status == Status.SEARCHING && sleepCount < 125) {
                    Thread.sleep(40);
                    sleepCount++;
                }

                if (playerProfile.status == Status.READY) {
                    scheduler.execute(() -> {
                        if (queue.contains(playerProfile.profileSubtiers))
                            SubtiersProfile.processQueue();
                    });
                }
            } catch (InterruptedException interruptedException) {
                Thread.currentThread().interrupt();
                TiersClient.LOGGER.warn("Failed to wait for uuid fetch in subtiers queue");
            }
        });
        subtiersUuidFetchWait.setDaemon(true);
        subtiersUuidFetchWait.setName("SubtiersUuidFetchWait");
        subtiersUuidFetchWait.start();
    }

    public static void clearSubtiersQueue() {
        synchronized (queue) {
            queue.clear();
        }
    }
}