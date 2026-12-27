package co.sportverse.sportverse_backend.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Sends instant alerts to the Android admin app. Signs in as the server's own Google service account, so there is no key
 * file to store. Without a project id, as on a developer's computer, nothing is sent.
 */
@Service
public class FirebaseNotificationService {

    private static final Logger logger = LoggerFactory.getLogger(FirebaseNotificationService.class);
    /** Short, because a customer is waiting for their booking to be accepted. */
    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final ObjectMapper json = new ObjectMapper();
    private final String projectId;
    private final String fcmUrl;
    private final String metadataUrl;
    private String accessToken;
    private Instant accessTokenExpiry = Instant.MIN;

    public FirebaseNotificationService(
            @Value("${FIREBASE_PROJECT_ID:${GOOGLE_CLOUD_PROJECT:}}") String projectId,
            @Value("${firebase.fcm-url:https://fcm.googleapis.com}") String fcmUrl,
            @Value("${firebase.metadata-url:http://metadata.google.internal}") String metadataUrl) {
        this.projectId = projectId;
        this.fcmUrl = fcmUrl;
        this.metadataUrl = metadataUrl;
    }

    /**
     * Sends the same data to every device. The app builds the notification itself, which lets it choose the sound.
     *
     * @return device tokens that no longer exist and should be forgotten
     */
    public List<String> send(List<String> deviceTokens, Map<String, String> data) {
        if (projectId.isBlank() || deviceTokens.isEmpty()) {
            return List.of();
        }
        List<String> gone = new ArrayList<>();
        try {
            String bearer = "Bearer " + accessToken();
            List<CompletableFuture<HttpResponse<String>>> replies = new ArrayList<>();
            for (String token : deviceTokens) {
                String body = json.writeValueAsString(Map.of("message", Map.of(
                        "token", token, "data", data, "android", Map.of("priority", "HIGH"))));
                replies.add(http.sendAsync(HttpRequest.newBuilder(URI.create(fcmUrl + "/v1/projects/" + projectId + "/messages:send"))
                        .timeout(TIMEOUT)
                        .header("Authorization", bearer)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build(), HttpResponse.BodyHandlers.ofString()));
            }
            for (int i = 0; i < replies.size(); i++) {
                try {
                    HttpResponse<String> reply = replies.get(i).join();
                    if (reply.statusCode() == 200) {
                        logger.info("Firebase alert sent");
                    } else if (reply.body().contains("UNREGISTERED")) {
                        gone.add(deviceTokens.get(i));
                    } else {
                        logger.error("Firebase alert failed with {}: {}", reply.statusCode(), reply.body());
                    }
                } catch (RuntimeException e) {
                    logger.error("Firebase alert failed", e);
                }
            }
        } catch (IOException e) {
            logger.error("Firebase alert failed", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return gone;
    }

    private synchronized String accessToken() throws IOException, InterruptedException {
        if (Instant.now().isBefore(accessTokenExpiry)) {
            return accessToken;
        }
        HttpResponse<String> reply = http.send(HttpRequest.newBuilder(
                        URI.create(metadataUrl + "/computeMetadata/v1/instance/service-accounts/default/token"))
                .timeout(TIMEOUT).header("Metadata-Flavor", "Google").build(), HttpResponse.BodyHandlers.ofString());
        if (reply.statusCode() != 200) {
            throw new IOException("No Google sign-in for this server: " + reply.statusCode());
        }
        JsonNode body = json.readTree(reply.body());
        accessToken = body.get("access_token").asText();
        accessTokenExpiry = Instant.now().plusSeconds(body.get("expires_in").asLong() - 60);
        return accessToken;
    }
}
