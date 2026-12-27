package com.nexabank.auth;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.mail.javamail.JavaMailSender;

import com.nexabank.config.NexaProperties;

/** Picks the OTP delivery from {@code nexa.otp.delivery}: "log" (development) or "email". */
@Configuration(proxyBeanMethods = false)
class OtpDeliveryConfig {

    @Bean
    OtpSender otpSender(NexaProperties props, ObjectProvider<JavaMailSender> mail, Environment env) {
        String delivery = props.otp().delivery() == null ? "" : props.otp().delivery().trim();
        if ("log".equalsIgnoreCase(delivery)) {
            return new LoggingOtpSender(props.otp().logCodes());
        }
        if ("email".equalsIgnoreCase(delivery)) {
            String host = env.getProperty("spring.mail.host", "");
            String from = props.otp().mailFrom();
            JavaMailSender sender = mail.getIfAvailable();
            if (host.isBlank() || sender == null || from == null || from.isBlank()) {
                throw new IllegalStateException(
                        "NEXA_OTP_DELIVERY=email needs NEXA_SMTP_HOST and NEXA_OTP_MAIL_FROM to be set");
            }
            return new EmailOtpSender(sender, from.trim());
        }
        throw new IllegalStateException("nexa.otp.delivery must be 'log' or 'email', not '" + delivery + "'");
    }
}
