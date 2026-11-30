package com.arrheniq.kernel.security;

import com.arrheniq.kernel.tenancy.TenantContext;
import com.arrheniq.kernel.tenancy.TenantContextHolder;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.oauth2.core.oidc.IdTokenClaimNames;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Local development only ({@code local} profile; the bean does not exist anywhere else): runs work as an existing
 * user of a tenant, with that user's real permissions and site scope, exactly as {@link SessionContextFilter} binds
 * them for a request. It lets the demo data go through the real, audited application services as the demo users
 * instead of writing rows directly.
 *
 * <p>{@link #runAs} does not make e-signatures possible: signing needs an interactive session with an ID token and
 * fresh re-authentication ({@code SignatureService}). For the S5 evaluation demo, {@link #runAsDemoSigner} with
 * {@link #demoEvidence} signs as a demo user (decision of 30 Nov 2026): such signatures carry the issuer
 * {@value #DEMO_ISSUER} and the authentication context {@value #DEMO_ACR}, so they can never pass as real ones, and
 * none of this exists outside the {@code local} profile.
 */
@Component
@Profile("local")
public class LocalUserContext {

    /** ID-token issuer of demo signatures (recorded on the signature as {@code idp_issuer}). */
    public static final String DEMO_ISSUER = "https://local-demo.arrheniq.invalid";
    /** Authentication context of demo signatures (recorded as {@code idp_acr}). */
    public static final String DEMO_ACR = "local-demo";

    private final JdbcClient jdbc;
    private final CurrentUserLoader loader;
    private final TransactionTemplate readOnly;

    LocalUserContext(JdbcClient jdbc, CurrentUserLoader loader, PlatformTransactionManager txManager) {
        this.jdbc = jdbc;
        this.loader = loader;
        this.readOnly = new TransactionTemplate(txManager);
        this.readOnly.setReadOnly(true);
    }

    /** Runs {@code work} as the user {@code username} of the tenant (ACTIVE, or INVITED and not signed in yet). */
    public void runAs(UUID tenantId, String username, Runnable work) {
        run(tenantId, username, false, work);
    }

    /** As {@link #runAs}, with a demo ID token so that {@code SignatureService} can sign (local demo data only). */
    public void runAsDemoSigner(UUID tenantId, String username, Runnable work) {
        run(tenantId, username, true, work);
    }

    /** Re-authentication evidence of the current demo user for exactly this record version (single use). */
    public ReauthEvidence demoEvidence(String recordType, UUID recordId, long recordVersion) {
        CurrentUser user = CurrentUserHolder.require();
        Instant now = Instant.now();
        return new ReauthEvidence(user.tenantId(), user.userId(), ReauthRequest.Purpose.SIGN, now, now,
                new SigningIntent(UUID.randomUUID(), recordType, recordId, recordVersion));
    }

    private void run(UUID tenantId, String username, boolean signer, Runnable work) {
        List<Optional<String[]>> found = new ArrayList<>(1);
        TenantContextHolder.runAs(TenantContext.system(tenantId), () -> readOnly.executeWithoutResult(_ -> found.add(
                jdbc.sql("""
                        SELECT t.slug, u.id::text FROM platform.tenant t, app.app_user u
                         WHERE t.id = ? AND u.username = ? AND u.deleted_at IS NULL
                        """)
                    .params(tenantId, username)
                    .query((rs, _) -> new String[] {rs.getString(1), rs.getString(2)})
                    .optional())));
        String[] row = found.getFirst().orElseThrow(() -> new IllegalStateException("no user " + username));
        CurrentUser user = loader.loadForLocalDev(tenantId, row[0], UUID.fromString(row[1]))
                .orElseThrow(() -> new IllegalStateException("user " + username + " is deactivated"));
        SiteScope visible = user.grants().visibleSites();
        SecurityContext previous = SecurityContextHolder.getContext();
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        Object principal = username;
        if (signer) {
            Instant now = Instant.now();
            OidcIdToken token = OidcIdToken.withTokenValue("local-demo").issuer(DEMO_ISSUER)
                    .subject(user.userId().toString()).claim(IdTokenClaimNames.ACR, DEMO_ACR).issuedAt(now)
                    .expiresAt(now.plusSeconds(3600)).build();
            principal = new ArrheniqUser(List.of(), token, null, tenantId, row[0], user.userId(), username,
                    user.displayName());
        }
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(principal, null, List.of()));
        try {
            SecurityContextHolder.setContext(context);
            CurrentUserHolder.set(user);
            TenantContextHolder.runAs(new TenantContext(tenantId, Optional.of(user.userId()), visible.allSites(),
                    visible.siteIds()), work);
        } finally {
            CurrentUserHolder.clear();
            SecurityContextHolder.setContext(previous);
        }
    }
}
