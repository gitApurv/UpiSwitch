package com.upiswitch.core.payment.support;

import com.upiswitch.contracts.dto.payment.PaymentRequest;
import com.upiswitch.contracts.dto.psp.VpaResolveResponse;
import com.upiswitch.core.payment.model.PaymentTransaction;

import java.util.Locale;
import java.util.regex.Pattern;

public final class PaymentIdentifiers {

    private static final Pattern IFSC_PATTERN = Pattern.compile(PaymentRequest.IFSC_REGEX);

    private PaymentIdentifiers() {
    }

    public static String normalizeLower(String value) {
        return value.trim().toLowerCase(Locale.ROOT);
    }

    public static String normalizeUpper(String value) {
        return value.trim().toUpperCase(Locale.ROOT);
    }

    public static String extractHandle(String vpa) {
        int at = vpa.lastIndexOf('@');
        return at < 0 ? "" : normalizeLower(vpa.substring(at + 1));
    }

    public static String extractBankCode(String ifsc) {
        return normalizeUpper(ifsc).substring(0, 4);
    }

    public static boolean isValidResolvedPayee(VpaResolveResponse body) {
        return !isBlank(body.accountNumber())
                && !isBlank(body.holderName())
                && !isBlank(body.ifsc())
                && IFSC_PATTERN.matcher(body.ifsc().trim()).matches();
    }

    public static boolean isSameAccount(PaymentTransaction txn) {
        return txn.getPayerIfsc().equals(txn.getPayeeIfsc())
                && txn.getPayerAccountNumber().equals(txn.getPayeeAccountNumber());
    }

    public static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    public static String defaultIfBlank(String value, String fallback) {
        return isBlank(value) ? fallback : value;
    }

    public static String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }
}
