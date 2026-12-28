package dev.supportplatform.gateway;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * A shop's key is its name and a signature: {@code shop.signature}. The gateway can check it without
 * storing any key. Changing the secret replaces every key.
 */
@Component
class ShopKeys {

    private final GatewayProperties properties;

    ShopKeys(GatewayProperties properties) {
        this.properties = properties;
    }

    String keyFor(String shop) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(properties.secret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return shop + "." + HexFormat.of().formatHex(mac.doFinal(shop.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The shop that owns the key in an Authorization header. */
    String shop(String authorization) {
        String key = authorization != null && authorization.startsWith("Bearer ")
                ? authorization.substring(7).trim() : "";
        int dot = key.lastIndexOf('.');
        String shop = dot > 0 ? key.substring(0, dot) : "";
        boolean valid = MessageDigest.isEqual(
                key.getBytes(StandardCharsets.UTF_8), keyFor(shop).getBytes(StandardCharsets.UTF_8));
        if (!valid || !properties.shops().containsKey(shop)) {
            throw new GatewayException(HttpStatus.UNAUTHORIZED, "invalid_api_key", "This key isn't valid.");
        }
        return shop;
    }
}
