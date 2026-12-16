package net.multitask.ffa;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import io.papermc.paper.datacomponent.item.ResolvableProfile;
import java.net.URI;
import java.net.URL;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.profile.PlayerTextures;

/**
 * Turns a direct skin-texture URL into a profile for the NPC entity.
 * The URL is probed asynchronously; every failure path ends in {@code callback.accept(null)} (never an exception).
 */
public final class SkinApplier {

    private final MultiTaskFFA plugin;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    public SkinApplier(MultiTaskFFA plugin) {
        this.plugin = plugin;
    }

    /**
     * @param rawUrl   direct URL of a skin texture (png)
     * @param callback invoked on the main thread with the profile, or null when the URL is bad/unreachable
     */
    public void resolveAsync(String rawUrl, Consumer<ResolvableProfile> callback) {
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            URL parsed = null;
            boolean reachable = false;
            try {
                parsed = URI.create(rawUrl.trim()).toURL();
                String protocol = parsed.getProtocol();
                if ("http".equals(protocol) || "https".equals(protocol)) {
                    HttpRequest request = HttpRequest.newBuilder(parsed.toURI())
                            .timeout(Duration.ofSeconds(6))
                            .GET()
                            .build();
                    HttpResponse<Void> response = http.send(request, HttpResponse.BodyHandlers.discarding());
                    reachable = response.statusCode() >= 200 && response.statusCode() < 300;
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            } catch (Exception ex) {
                plugin.getLogger().warning("Skin URL check failed for '" + rawUrl + "': " + ex.getMessage());
            }

            final URL url = parsed;
            final boolean ok = reachable;
            if (!plugin.isEnabled()) {
                return;
            }
            Bukkit.getScheduler().runTask(plugin, () -> {
                ResolvableProfile result = null;
                if (ok && url != null) {
                    try {
                        result = build(url);
                    } catch (Exception ex) {
                        plugin.getLogger().warning("Could not build skin profile: " + ex.getMessage());
                    }
                } else {
                    plugin.getLogger().warning("Skin URL unreachable or invalid: " + rawUrl);
                }
                callback.accept(result);
            });
        });
    }

    private ResolvableProfile build(URL url) {
        UUID id = UUID.nameUUIDFromBytes(("multitaskffa:" + url).getBytes(StandardCharsets.UTF_8));
        PlayerProfile profile = Bukkit.createProfile(id, "MultiTaskNPC");
        PlayerTextures textures = profile.getTextures();
        textures.setSkin(url);
        profile.setTextures(textures);

        ResolvableProfile.Builder builder = ResolvableProfile.resolvableProfile()
                .uuid(id)
                .name("MultiTaskNPC");
        for (ProfileProperty property : profile.getProperties()) {
            builder.addProperty(property);
        }
        return builder.build();
    }
}
