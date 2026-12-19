package com.endpoint.frelog.domain.canvas.dto;

import com.endpoint.frelog.global.exception.ErrorCode;

/**
 * Storage keys, JWT access token names and error semantics of a collaborative document.
 */
public enum DocumentScope {
    CANVAS(
            "canvas",
            "canvas-id",
            "canvas-name",
            "canvas-access",
            "canvasId",
            "/api/canvases",
            ErrorCode.CANVAS_NOT_FOUND,
            ErrorCode.CANVAS_ACTIVE,
            ErrorCode.CANVAS_PASSWORD_REQUIRED,
            ErrorCode.CANVAS_PASSWORD_INVALID
    );

    private final String wireName;
    private final String idField;
    private final String nameField;
    private final String jwtSubject;
    private final String jwtIdClaim;
    private final String apiBasePath;
    private final ErrorCode notFoundError;
    private final ErrorCode activeError;
    private final ErrorCode passwordRequiredError;
    private final ErrorCode passwordInvalidError;

    DocumentScope(
            String wireName,
            String idField,
            String nameField,
            String jwtSubject,
            String jwtIdClaim,
            String apiBasePath,
            ErrorCode notFoundError,
            ErrorCode activeError,
            ErrorCode passwordRequiredError,
            ErrorCode passwordInvalidError
    ) {
        this.wireName = wireName;
        this.idField = idField;
        this.nameField = nameField;
        this.jwtSubject = jwtSubject;
        this.jwtIdClaim = jwtIdClaim;
        this.apiBasePath = apiBasePath;
        this.notFoundError = notFoundError;
        this.activeError = activeError;
        this.passwordRequiredError = passwordRequiredError;
        this.passwordInvalidError = passwordInvalidError;
    }

    public String wireName() { return wireName; }
    public String idField() { return idField; }
    public String nameField() { return nameField; }
    public String jwtSubject() { return jwtSubject; }
    public String jwtIdClaim() { return jwtIdClaim; }
    public String apiBasePath() { return apiBasePath; }
    public ErrorCode notFoundError() { return notFoundError; }
    public ErrorCode activeError() { return activeError; }
    public ErrorCode passwordRequiredError() { return passwordRequiredError; }
    public ErrorCode passwordInvalidError() { return passwordInvalidError; }

    public String redisKey(Integer id) {
        return wireName + ":" + id;
    }

    public String representativeImagePath(Integer id) {
        return apiBasePath + "/" + id + "/image";
    }
}
