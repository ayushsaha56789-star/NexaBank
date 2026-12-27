package com.nexabank.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.nexabank.common.Masking;

/**
 * Development delivery: writes to the application log. The code itself is only logged when
 * {@code nexa.otp.log-codes} is on, which the startup check forbids in production.
 */
class LoggingOtpSender implements OtpSender {

    private static final Logger log = LoggerFactory.getLogger(LoggingOtpSender.class);

    private final boolean logCodes;

    LoggingOtpSender(boolean logCodes) {
        this.logCodes = logCodes;
    }

    @Override
    public void send(OtpMessage m) {
        if (logCodes) {
            log.info("[DEV ONLY] {} code for {}: {}", m.purpose(), Masking.email(m.email()), m.code());
        } else {
            log.info("{} code issued for {}", m.purpose(), Masking.email(m.email()));
        }
    }
}
