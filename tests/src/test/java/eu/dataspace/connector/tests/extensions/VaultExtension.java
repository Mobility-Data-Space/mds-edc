package eu.dataspace.connector.tests.extensions;

import jakarta.json.Json;
import org.eclipse.edc.spi.system.configuration.Config;
import org.eclipse.edc.spi.system.configuration.ConfigFactory;
import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.testcontainers.vault.VaultContainer;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

import static java.util.Map.entry;

public class VaultExtension implements BeforeAllCallback, AfterAllCallback {

    private final String token = UUID.randomUUID().toString();
    private final VaultContainer<?> vaultContainer = new VaultContainer<>("hashicorp/vault:1.21.0").withVaultToken(token);

    @Override
    public void beforeAll(ExtensionContext context) {
        vaultContainer.start();
    }

    @Override
    public void afterAll(ExtensionContext context) {
        vaultContainer.stop();
    }

    public Config getConfig(String name) {
        var settings = Map.ofEntries(
                entry("edc.vault.hashicorp.url", "http://localhost:" + vaultContainer.getFirstMappedPort()),
                entry("edc.vault.hashicorp.token", token),
                entry("edc.vault.hashicorp.folder", name)
        );

        return ConfigFactory.fromMap(settings);
    }

    /**
     * Store a secret from outside the runtime, the same way an operator would. The key is url-encoded once, as the
     * EDC Hashicorp vault client does: the vault CLI would encode it a second time, breaking keys like DIDs.
     */
    public void storeSecret(String folder, String key, String value) {
        var body = Json.createObjectBuilder()
                .add("data", Json.createObjectBuilder().add("content", value))
                .build().toString();
        var request = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:%d/v1/secret/data/%s/%s".formatted(
                        vaultContainer.getFirstMappedPort(), folder, URLEncoder.encode(key, StandardCharsets.UTF_8))))
                .header("X-Vault-Token", token)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();

        try (var client = HttpClient.newHttpClient()) {
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IllegalStateException("Cannot store secret %s in vault: %d %s".formatted(key, response.statusCode(), response.body()));
            }
        } catch (IOException | InterruptedException e) {
            throw new RuntimeException(e);
        }
    }
}
