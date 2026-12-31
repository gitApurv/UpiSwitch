package com.upiswitch.contracts.enums;

public enum ResponseCode {
    SUCCESS("00", "Transaction completed successfully"),
    TXN_NOT_FOUND("U04", "Transaction not found"),
    INVALID_REQUEST("U13", "Invalid payment request"),
    UNKNOWN_PSP_HANDLE("U16", "Unknown or suspended PSP handle"),
    UNKNOWN_BANK_IFSC("U17", "Unknown or suspended bank IFSC prefix"),
    IDEMPOTENCY_CONFLICT("U19", "Transaction ID reused with conflicting payload"),
    PAYEE_VPA_NOT_FOUND("U28", "Payee VPA not found"),
    PAYEE_VPA_INACTIVE("U29", "Payee VPA is inactive"),
    DEBIT_DECLINED("U30", "Debit declined by remitter CBS"),
    CREDIT_DECLINED("U31", "Credit declined by payee CBS"),
    INSUFFICIENT_FUNDS("U51", "Insufficient funds in remitter account"),
    DOWNSTREAM_TIMEOUT("U90", "Downstream timeout or ambiguous outcome; pending reconciliation"),
    PSP_UNAVAILABLE("U91", "Payee PSP unavailable or returned invalid response"),
    CBS_UNREACHABLE("U92", "CBS unreachable before request was sent"),
    REVERSAL_FAILED("U96", "Credit failed and debit reversal did not complete");

    private final String code;
    private final String defaultMessage;

    ResponseCode(String code, String defaultMessage) {
        this.code = code;
        this.defaultMessage = defaultMessage;
    }

    public String getCode() {
        return code;
    }

    public String getDefaultMessage() {
        return defaultMessage;
    }
}
