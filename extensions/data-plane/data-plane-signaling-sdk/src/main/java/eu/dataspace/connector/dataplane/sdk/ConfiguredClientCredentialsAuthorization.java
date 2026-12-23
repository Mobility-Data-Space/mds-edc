package eu.dataspace.connector.dataplane.sdk;

import org.eclipse.dataplane.authorization.oauth2.clientcredentials.Oauth2ClientCredentialsAuthorization;
import org.eclipse.dataplane.domain.Result;
import org.eclipse.dataplane.domain.registration.AuthorizationProfile;

import java.util.function.Supplier;

/**
 * {@code oauth2_client_credentials} authorization whose tokens are always requested with the data plane own
 * credentials, from its configuration, never with the ones of the control plane registration: the operator registers
 * a control plane with the profile type only, so no secret is sent to the data plane nor stored with the registration.
 */
class ConfiguredClientCredentialsAuthorization extends Oauth2ClientCredentialsAuthorization {

    private final String tokenEndpoint;
    private final String clientId;
    private final Supplier<String> clientSecret;

    ConfiguredClientCredentialsAuthorization(String jwksUri, String issuer, String audience,
                                             String tokenEndpoint, String clientId, Supplier<String> clientSecret) {
        super(jwksUri, issuer, audience);
        this.tokenEndpoint = tokenEndpoint;
        this.clientId = clientId;
        this.clientSecret = clientSecret;
    }

    @Override
    public Result<String> authorizationHeader(AuthorizationProfile profile) {
        var configured = new AuthorizationProfile(type())
                .withAttribute("tokenEndpoint", tokenEndpoint)
                .withAttribute("clientId", clientId)
                .withAttribute("clientSecret", clientSecret.get());
        return super.authorizationHeader(configured);
    }
}
