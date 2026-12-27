package com.nexabank.security;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

/**
 * Encrypts a string column with {@link CryptoService} (AES-256-GCM). Use it with
 * {@code @Convert(converter = EncryptedStringConverter.class)} on PAN and card-number fields.
 *
 * <p>Hibernate gets the instance from Spring (Boot wires Spring's bean container into
 * Hibernate), so the converter is constructed with the service's keys.
 */
@Converter
public class EncryptedStringConverter implements AttributeConverter<String, String> {

    private final CryptoService crypto;

    public EncryptedStringConverter(CryptoService crypto) {
        this.crypto = crypto;
    }

    @Override
    public String convertToDatabaseColumn(String attribute) {
        return attribute == null ? null : crypto.encrypt(attribute);
    }

    @Override
    public String convertToEntityAttribute(String dbData) {
        return dbData == null ? null : crypto.decrypt(dbData);
    }
}
