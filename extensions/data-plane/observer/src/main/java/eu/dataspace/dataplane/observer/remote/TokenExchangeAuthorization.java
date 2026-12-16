package eu.dataspace.dataplane.observer.remote;

import org.eclipse.edc.iam.oauth2.spi.client.Oauth2Client;
import org.eclipse.edc.iam.oauth2.spi.client.TokenExchangeOauth2CredentialsRequest;
import org.eclipse.edc.spi.result.Result;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * Authorizes the calls to the management API v5 with a token obtained through an OAuth2 Token Exchange (RFC 8693),
 * as issued by <a href="https://github.com/eclipse-cfm/jwtlet">jwtlet</a>: the workload credential (a projected
 * Kubernetes ServiceAccount token) is exchanged for a JWT whose {@code sub} is the participant context.
 * <p>
 * The workload credential is read from its file on every exchange, so that its rotation is picked up, and the
 * exchanged tokens are not cached, as the observer calls the control plane only on its events.
 */
public class TokenExchangeAuthorization implements ManagementApiAuthorization {

    private final Oauth2Client oauth2Client;
    private final String tokenExchangeUrl;
    private final String participantContextId;
    private final String audience;
    private final String scope;
    private final Path subjectTokenPath;

    public TokenExchangeAuthorization(Oauth2Client oauth2Client, String tokenExchangeUrl, String participantContextId,
                                      String audience, String scope, Path subjectTokenPath) {
        this.oauth2Client = oauth2Client;
        this.tokenExchangeUrl = tokenExchangeUrl;
        this.participantContextId = participantContextId;
        this.audience = audience;
        this.scope = scope;
        this.subjectTokenPath = subjectTokenPath;
    }

    @Override
    public Result<Map<String, String>> headers() {
        return subjectToken()
                .map(subjectToken -> TokenExchangeOauth2CredentialsRequest.Builder.newInstance()
                        .url(tokenExchangeUrl)
                        .resource(participantContextId)
                        .audience(audience)
                        .scope(scope)
                        .subjectToken(subjectToken)
                        .build())
                .compose(oauth2Client::requestToken)
                .map(token -> Map.of("Authorization", "Bearer " + token.getToken()));
    }

    private Result<String> subjectToken() {
        try {
            return Result.success(Files.readString(subjectTokenPath).trim());
        } catch (IOException e) {
            return Result.failure("Cannot read the workload credential from '%s': %s".formatted(subjectTokenPath, e.getMessage()));
        }
    }
}
