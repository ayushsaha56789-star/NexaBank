package com.nexabank.cards;

/** The full card details, the app's {@code CardSecrets}: sent only after an MPIN step-up. */
public record CardSecretsView(String number, String cvv, String expiry) {

    @Override
    public String toString() {
        // Never let the number or CVV reach a log through toString().
        return "CardSecretsView[number=•••• " + CardNumbers.last4(number) + ", cvv=•••, expiry=" + expiry + "]";
    }
}
