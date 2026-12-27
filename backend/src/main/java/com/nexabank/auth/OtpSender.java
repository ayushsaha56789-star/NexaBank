package com.nexabank.auth;

/** Delivers a one-time passcode to the customer. Called after the challenge is committed. */
public interface OtpSender {

    void send(OtpMessage message);
}
