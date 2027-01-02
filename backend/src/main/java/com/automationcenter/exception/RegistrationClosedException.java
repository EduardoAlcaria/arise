package com.automationcenter.exception;

public class RegistrationClosedException extends RuntimeException {
    public RegistrationClosedException() {
        super("Registration is closed. Ask an administrator to create your account.");
    }
}
