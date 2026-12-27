package com.nexabank.transfers;

public record UpiContactView(String id, String name, String upiId, int hue) {

    public static UpiContactView of(UpiContact c) {
        return new UpiContactView(c.getId(), c.getName(), c.getUpiId(), c.getHue());
    }
}
