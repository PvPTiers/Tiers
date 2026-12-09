package com.tiers;

import com.tiers.profile.PlayerProfile;
import com.tiers.profile.Status;
import com.tiers.profile.types.SubtiersProfile;

import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public class PlayerProfileQueue {
    public static final ConcurrentLinkedDeque<PlayerProfile> queue = new ConcurrentLinkedDeque<>();
    private static final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "tiers-profile-queue");
        thread.setDaemon(true);
        return thread;
    });

    private static PlayerProfile currentProfile = null;

    static {
        scheduler.scheduleAtFixedRate(PlayerProfileQueue::processNext, 0, 50, TimeUnit.MILLISECONDS);
        scheduler.scheduleAtFixedRate(PlayerProfileQueue::recoverFailedRequests, 0, 1, TimeUnit.MINUTES);
    }

    public static void enqueue(PlayerProfile playerProfile) {
        queue.add(playerProfile);
    }

    private synchronized static void processNext() {
        if (currentProfile != null && currentProfile.status == Status.SEARCHING)
            return;

        currentProfile = queue.poll();
        if (currentProfile != null)
            currentProfile.buildRequest();
    }

    public synchronized static void putFirstInQueue(PlayerProfile playerProfile) {
        if (currentProfile == playerProfile)
            return;

        queue.remove(playerProfile);
        queue.addFirst(playerProfile);
        SubtiersProfile.sendQueue(playerProfile);
    }

    public synchronized static void putLastInQueue(PlayerProfile playerProfile) {
        if (currentProfile == playerProfile)
            return;

        queue.remove(playerProfile);
        queue.addLast(playerProfile);
    }

    public synchronized static void changeToFirstInQueue(PlayerProfile playerProfile) {
        if (currentProfile == playerProfile)
            return;

        if (queue.contains(playerProfile)) {
            queue.remove(playerProfile);
            queue.addFirst(playerProfile);
            SubtiersProfile.sendQueue(playerProfile);
        }
    }

    public synchronized static void clearQueue() {
        queue.clear();
        currentProfile = null;
    }

    public synchronized static void removeFromQueue(PlayerProfile playerProfile) {
        if (currentProfile == playerProfile)
            currentProfile = null;

        queue.remove(playerProfile);
    }

    private static final int MAX_RECOVERY_ATTEMPTS = 6;

    private static void recoverFailedRequests() {
        long now = System.currentTimeMillis();
        for (PlayerProfile playerProfile : PlayerProfile.failedPlayerProfiles) {
            if (now < playerProfile.nextRetryAt)
                continue;

            PlayerProfile.failedPlayerProfiles.remove(playerProfile);

            // Cap retries with exponential backoff so outages don't generate unbounded API requests; /tiers -clear allows a manual retry.
            if (playerProfile.recoveryAttempts >= MAX_RECOVERY_ATTEMPTS)
                continue;

            playerProfile.recoveryAttempts++;
            playerProfile.nextRetryAt = now + TimeUnit.MINUTES.toMillis(1L << Math.min(playerProfile.recoveryAttempts, 4));
            playerProfile.prepareToRebuild();
            putLastInQueue(playerProfile);
        }
    }
}