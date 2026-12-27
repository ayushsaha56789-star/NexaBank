package com.nexabank.auth;

import java.util.Locale;

import com.nexabank.common.ApiException;

/**
 * What an MPIN confirmation (step-up token) is good for. A token works for its purpose only.
 * CARD_CONTROLS: a card change that loosens it (unfreeze, switching a channel on, a higher daily
 * limit); tightening needs none.
 */
public enum StepUpPurpose {
    PAYMENT,
    CARD_REVEAL,
    CARD_BLOCK,
    CARD_CONTROLS;

    public static StepUpPurpose parse(String field, String raw) {
        if (raw != null) {
            String p = raw.strip().toUpperCase(Locale.ROOT);
            for (StepUpPurpose v : values()) {
                if (v.name().equals(p)) {
                    return v;
                }
            }
        }
        throw ApiException.invalidField(field, "Purpose must be PAYMENT, CARD_REVEAL, CARD_BLOCK or CARD_CONTROLS.");
    }
}
