package com.subhrodip.placementportal.access;

import com.subhrodip.placementportal.errors.GovernedException;

public class PlatformException extends GovernedException {
    private static final long serialVersionUID = 1L;
    private final PlatformError error;

    public PlatformException(PlatformError error) {
        super(error.definition());
        this.error = error;
    }

    public PlatformException(PlatformError error, Throwable cause) {
        super(error.definition(), cause);
        this.error = error;
    }

    public PlatformError error() {
        return error;
    }
}
