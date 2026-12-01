package com.subhrodip.placementportal.finance;

public final class FinanceException extends RuntimeException {
    private final FinanceError error;

    public FinanceException(FinanceError error) {
        super(error.name());
        this.error = error;
    }

    public FinanceError error() {
        return error;
    }
}
