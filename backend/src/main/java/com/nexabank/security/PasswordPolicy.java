package com.nexabank.security;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

import org.springframework.stereotype.Component;

import com.nexabank.common.ApiException;

/**
 * Password rules, the same as the app's sign-up strength meter plus checks a meter can't do:
 *
 * <ul>
 *   <li>8 to 128 characters;
 *   <li>at least two of: upper and lower case letters, a digit, a symbol;
 *   <li>not a commonly used password, also once the digits and symbols around a common word are
 *       taken away ("Password@123" is still "password");
 *   <li>does not contain the name or the start of the email address.
 * </ul>
 */
@Component
public class PasswordPolicy {

    public static final int MIN_LENGTH = 8;
    public static final int MAX_LENGTH = 128;

    private final Set<String> common;

    public PasswordPolicy() {
        this.common = load("/security/common-passwords.txt");
    }

    /** Throws a field error for "password" (or {@code field}) if the password breaks a rule. */
    public void check(String field, String password, String email, String firstName, String lastName) {
        if (password == null || password.isEmpty()) {
            throw ApiException.invalidField(field, "Choose a password.");
        }
        int length = password.codePointCount(0, password.length());
        if (length < MIN_LENGTH) {
            throw ApiException.invalidField(field, "Use at least " + MIN_LENGTH + " characters.");
        }
        if (length > MAX_LENGTH) {
            throw ApiException.invalidField(field, "Use at most " + MAX_LENGTH + " characters.");
        }
        if (password.isBlank()) {
            throw ApiException.invalidField(field, "A password can't be only spaces.");
        }
        boolean upper = false;
        boolean lower = false;
        boolean digit = false;
        boolean symbol = false;
        for (int i = 0; i < password.length(); i++) {
            char ch = password.charAt(i);
            if (Character.isUpperCase(ch)) {
                upper = true;
            } else if (Character.isLowerCase(ch)) {
                lower = true;
            } else if (Character.isDigit(ch)) {
                digit = true;
            } else if (!Character.isWhitespace(ch)) {
                symbol = true;
            }
        }
        int classes = (upper && lower ? 1 : 0) + (digit ? 1 : 0) + (symbol ? 1 : 0);
        if (classes < 2) {
            throw ApiException.invalidField(field,
                    "Make it stronger: mix upper and lower case letters, numbers and symbols.");
        }
        String lowered = password.toLowerCase(Locale.ROOT);
        String core = lowered.replaceAll("^[^a-z]+|[^a-z]+$", "");
        if (common.contains(lowered) || common.contains(core) || common.contains(lowered.replaceAll("[^a-z0-9]", ""))) {
            throw ApiException.invalidField(field, "That password is too common. Choose something harder to guess.");
        }
        if (containsPart(lowered, emailLocalPart(email), 4) || containsPart(lowered, firstName, 3)
                || containsPart(lowered, lastName, 3)) {
            throw ApiException.invalidField(field, "Don't use your name or email address in your password.");
        }
    }

    private static boolean containsPart(String lowered, String part, int minLength) {
        if (part == null) {
            return false;
        }
        String p = part.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
        return p.length() >= minLength && lowered.replaceAll("[^\\p{L}\\p{N}]", "").contains(p);
    }

    private static String emailLocalPart(String email) {
        if (email == null) {
            return null;
        }
        int at = email.indexOf('@');
        return at > 0 ? email.substring(0, at) : email;
    }

    private static Set<String> load(String resource) {
        Set<String> words = new HashSet<>();
        try (InputStream in = PasswordPolicy.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("Missing resource " + resource);
            }
            try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    String w = line.trim().toLowerCase(Locale.ROOT);
                    if (!w.isEmpty() && !w.startsWith("#")) {
                        words.add(w);
                    }
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("Can't read " + resource, e);
        }
        return Set.copyOf(words);
    }
}
