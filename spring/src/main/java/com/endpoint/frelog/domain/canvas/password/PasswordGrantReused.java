package com.endpoint.frelog.domain.canvas.password;

import com.endpoint.frelog.global.exception.CustomException;
import com.endpoint.frelog.global.exception.ErrorCode;

/** A replaced grant came back, so its password session was revoked. The transaction must still commit. */
public class PasswordGrantReused extends CustomException {
    public PasswordGrantReused(ErrorCode passwordRequired){super(passwordRequired);}
}
