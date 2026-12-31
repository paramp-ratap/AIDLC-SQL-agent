/* Learning walkthrough
 * Represents the configured opaque credentials and maps them to application identities.
 * Authentication and job ownership are separate concerns: a valid token does not grant access to another owner's job.
 */
package io.github.jainam2808.fqe.api;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** High-entropy opaque API tokens mapped to stable local user identities. */
final class ApiTokens {
    private final byte[] primary;
    private final byte[] reviewer;

    ApiTokens(String primaryToken, String reviewerToken) {
        if (!valid(primaryToken) || !valid(reviewerToken) || primaryToken.equals(reviewerToken)) {
            throw new IllegalArgumentException("Configure two distinct 64-character hexadecimal API tokens");
        }
        primary = digest(primaryToken);
        reviewer = digest(reviewerToken);
    }

    String identify(String token) {
        if (!valid(token)) return null;
        byte[] supplied = digest(token);
        boolean primaryMatch = MessageDigest.isEqual(primary, supplied);
        boolean reviewerMatch = MessageDigest.isEqual(reviewer, supplied);
        if (primaryMatch) return "jainam";
        if (reviewerMatch) return "reviewer";
        return null;
    }

    private static boolean valid(String token) {
        return token != null && token.matches("[0-9a-fA-F]{64}");
    }

    private static byte[] digest(String token) {
        try { return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII)); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
