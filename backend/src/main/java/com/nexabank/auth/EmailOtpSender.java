package com.nexabank.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;

import com.nexabank.common.ApiException;
import com.nexabank.common.Masking;

import org.springframework.http.HttpStatus;

/** Sends the code by email over SMTP (STARTTLS required, see application.yml). */
class EmailOtpSender implements OtpSender {

    private static final Logger log = LoggerFactory.getLogger(EmailOtpSender.class);

    private final JavaMailSender mail;
    private final String from;

    EmailOtpSender(JavaMailSender mail, String from) {
        this.mail = mail;
        this.from = from;
    }

    @Override
    public void send(OtpMessage m) {
        SimpleMailMessage msg = new SimpleMailMessage();
        msg.setFrom(from);
        msg.setTo(m.email());
        boolean login = OtpChallenge.LOGIN.equals(m.purpose());
        msg.setSubject(login ? "Your NexaBank sign-in code" : "Verify your email for NexaBank");
        String greeting = m.firstName() == null || m.firstName().isBlank() ? "Hello" : "Hello " + m.firstName();
        msg.setText(greeting + ",\n\n"
                + "Your NexaBank " + (login ? "sign-in" : "verification") + " code is " + m.code() + ".\n"
                + "It expires in " + m.ttl().toMinutes() + " minutes.\n\n"
                + "NexaBank will never ask for this code by phone, chat or email. "
                + "If you didn't ask for it, ignore this email" + (login ? " and change your password." : ".")
                + "\n");
        try {
            mail.send(msg);
        } catch (MailException e) {
            log.error("Could not send the {} code to {}: {}", m.purpose(), Masking.email(m.email()),
                    e.getClass().getSimpleName());
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "OTP_DELIVERY_FAILED",
                    "We couldn't send your code. Please try again in a moment.");
        }
    }
}
