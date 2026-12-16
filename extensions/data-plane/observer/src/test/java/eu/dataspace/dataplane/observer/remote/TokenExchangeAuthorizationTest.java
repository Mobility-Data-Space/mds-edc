package eu.dataspace.dataplane.observer.remote;

import org.eclipse.edc.iam.oauth2.spi.client.Oauth2Client;
import org.eclipse.edc.iam.oauth2.spi.client.TokenExchangeOauth2CredentialsRequest;
import org.eclipse.edc.spi.iam.TokenRepresentation;
import org.eclipse.edc.spi.result.Result;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.eclipse.edc.junit.assertions.AbstractResultAssert.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class TokenExchangeAuthorizationTest {

    private final Oauth2Client oauth2Client = mock();

    @TempDir
    private Path tempDir;

    @Test
    void shouldExchangeWorkloadCredentialForParticipantContextToken() throws IOException {
        var subjectTokenPath = Files.writeString(tempDir.resolve("token"), "workload-credential\n");
        when(oauth2Client.requestToken(any())).thenReturn(Result.success(TokenRepresentation.Builder.newInstance().token("exchanged").build()));
        var authorization = new TokenExchangeAuthorization(oauth2Client, "http://jwtlet/token", "participant-context-id",
                "edcv", "management", subjectTokenPath);

        var result = authorization.headers();

        assertThat(result).isSucceeded().isEqualTo(Map.of("Authorization", "Bearer exchanged"));
        var captor = ArgumentCaptor.forClass(TokenExchangeOauth2CredentialsRequest.class);
        verify(oauth2Client).requestToken(captor.capture());
        var request = captor.getValue();
        assertThat(request.getUrl()).isEqualTo("http://jwtlet/token");
        assertThat(request.getGrantType()).isEqualTo(TokenExchangeOauth2CredentialsRequest.GRANT_TYPE_TOKEN_EXCHANGE);
        assertThat(request.getSubjectToken()).isEqualTo("workload-credential");
        assertThat(request.getSubjectTokenType()).isEqualTo(TokenExchangeOauth2CredentialsRequest.TOKEN_TYPE_JWT);
        assertThat(request.getResource()).isEqualTo("participant-context-id");
        assertThat(request.getAudience()).isEqualTo("edcv");
        assertThat(request.getScope()).isEqualTo("management");
    }

    @Test
    void shouldReadWorkloadCredentialOnEveryExchange() throws IOException {
        var subjectTokenPath = Files.writeString(tempDir.resolve("token"), "first");
        when(oauth2Client.requestToken(any())).thenReturn(Result.success(TokenRepresentation.Builder.newInstance().token("exchanged").build()));
        var authorization = new TokenExchangeAuthorization(oauth2Client, "http://jwtlet/token", "participant-context-id",
                "edcv", "management", subjectTokenPath);

        authorization.headers();
        Files.writeString(subjectTokenPath, "rotated");
        authorization.headers();

        var captor = ArgumentCaptor.forClass(TokenExchangeOauth2CredentialsRequest.class);
        verify(oauth2Client, times(2)).requestToken(captor.capture());
        assertThat(captor.getAllValues()).extracting(TokenExchangeOauth2CredentialsRequest::getSubjectToken)
                .containsExactly("first", "rotated");
    }

    @Test
    void shouldFail_whenWorkloadCredentialCannotBeRead() {
        var authorization = new TokenExchangeAuthorization(oauth2Client, "http://jwtlet/token", "participant-context-id",
                "edcv", "management", tempDir.resolve("missing"));

        var result = authorization.headers();

        assertThat(result).isFailed().detail().contains("workload credential");
        verifyNoInteractions(oauth2Client);
    }

    @Test
    void shouldFail_whenExchangeFails() throws IOException {
        var subjectTokenPath = Files.writeString(tempDir.resolve("token"), "workload-credential");
        when(oauth2Client.requestToken(any())).thenReturn(Result.failure("unauthorized"));
        var authorization = new TokenExchangeAuthorization(oauth2Client, "http://jwtlet/token", "participant-context-id",
                "edcv", "management", subjectTokenPath);

        var result = authorization.headers();

        assertThat(result).isFailed().detail().contains("unauthorized");
    }
}
