package com.endpoint.frelog.domain.auth.orcid;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.net.URI;

@Component
public record OrcidConfiguration(boolean enabled,String clientId,String clientSecret,String issuer,String redirectUri) {
    /** The second path is the one registered at ORCID before this login belonged to Agora alone. */
    private static final java.util.Set<String> CALLBACKS=java.util.Set.of("/api/auth/orcid/callback","/api/irade/auth/orcid/callback");
    public OrcidConfiguration(
            @Value("${app.orcid.enabled:false}") boolean enabled,
            @Value("${app.orcid.client-id:}") String clientId,
            @Value("${app.orcid.client-secret:}") String clientSecret,
            @Value("${app.orcid.issuer:https://orcid.org}") String issuer,
            @Value("${app.orcid.redirect-uri:https://frelog.p-e.kr/api/irade/auth/orcid/callback}") String redirectUri) {
        this.enabled=enabled;this.clientId=clientId;this.clientSecret=clientSecret;this.issuer=issuer;this.redirectUri=redirectUri;
        if(!issuer.equals("https://orcid.org")&&!issuer.equals("https://sandbox.orcid.org"))throw new IllegalArgumentException("Only official ORCID issuers are supported");
        var uri=URI.create(redirectUri);
        if(!"https".equals(uri.getScheme())||uri.getHost()==null||uri.getUserInfo()!=null||uri.getQuery()!=null||uri.getFragment()!=null||!CALLBACKS.contains(uri.getPath()))throw new IllegalArgumentException("ORCID requires a fixed public HTTPS callback");
        if(enabled&&(clientId.isBlank()||clientSecret.isBlank()))throw new IllegalArgumentException("ORCID enabled without client credentials");
    }
    public String origin(){return URI.create(redirectUri).resolve("/").toString().replaceAll("/$","");}
    @Override public String toString(){return "OrcidConfiguration[enabled="+enabled+", issuer="+issuer+"]";}
}
