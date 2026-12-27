package com.nexabank.auth;

import org.springframework.stereotype.Component;

import com.nexabank.common.Ids;
import com.nexabank.config.NexaProperties;
import com.nexabank.security.CryptoService;

/**
 * Six-digit one-time codes. A code is stored only as an HMAC over the challenge id and the code
 * (key not in the database), so a database dump doesn't give away live codes and a code can't
 * be reused on another challenge.
 *
 * <p>In demo mode the demo customer's code is the fixed demo OTP, so the landing page's "try the
 * demo" button works; everyone else always gets a random code.
 */
@Component
public class OtpCodes {

    private final CryptoService crypto;
    private final NexaProperties.Demo demo;

    public OtpCodes(CryptoService crypto, NexaProperties props) {
        this.crypto = crypto;
        this.demo = props.demo();
    }

    public String generate(String email) {
        if (demo.enabled() && demo.otp() != null && demo.otp().matches("[0-9]{6}")
                && demo.email() != null && demo.email().equalsIgnoreCase(email)) {
            return demo.otp();
        }
        return Ids.digits(6);
    }

    public String hash(String challengeId, String code) {
        return crypto.hmacHex("otp", challengeId + ":" + code);
    }

    public boolean matches(String challengeId, String code, String storedHash) {
        return code != null && storedHash != null && CryptoService.constantTimeEquals(hash(challengeId, code), storedHash);
    }

    /**
     * True if customers' codes are returned in API responses (development and the public sandbox
     * only). Staff codes never are; see {@code AuthService}.
     */
    public boolean revealInResponse() {
        return demo.enabled();
    }
}
